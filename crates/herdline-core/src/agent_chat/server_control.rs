//! Chat's model controls for OpenCode, Kilo and a Codex attached to the shared
//! app-server (`codex_ctl.py`: model/list, thread/settings/update and the
//! rollout's token counts), the ones OMP answers through
//! its ingress control line: the model list and picker, the effort, and the
//! context meter. They go through the same host gate and control script as
//! the dialogs (`opencode_ctl.py`: `models`, `set_model`, `set_thinking`,
//! `context`) and come back in OMP's own shapes, `{"ok": true, ...result}` or
//! `{"ok": false, "reason"}`, so Kotlin reads one reply.
//!
//! Kilo has no route that switches a session's model: its `set_model` is kept
//! on the host and rides the next prompt (`kilo_ctl.py`). OpenCode switches
//! the session's model with its own route.

use super::{
    Engine, codex_command, control_step, engine, host_gate, sendable_session, valid_request_id,
};
use crate::{
    Result,
    ingress::{Control, ControlOp, control_failed as failed},
    ssh::Exec,
    transcript::BackendSource,
};
use serde_json::{Value, json};

/// Longest provider, model or effort name passed on.
const NAME_MAX: usize = 256;

/// One model-control call to the pane's OpenCode or Kilo server, as JSON
/// (see the module docs). Blocks on the host: call it from a background
/// thread.
pub fn control(exec: &Exec, source: BackendSource<'_>, request: Control) -> Result<String> {
    let engine = engine(&request.instance);
    if !matches!(engine, Engine::OpenCode | Engine::Kilo | Engine::Codex) {
        return Ok(failed("unsupported"));
    }
    if !valid_request_id(&request.id) {
        return Ok(failed("bad_request"));
    }
    if !sendable_session(&request.instance) {
        return Ok(failed("instance_changed"));
    }
    let name = |value: &Option<String>| {
        value
            .as_deref()
            .filter(|v| !v.is_empty() && v.len() <= NAME_MAX && !v.contains(char::is_control))
            .map(str::to_owned)
    };
    let (op, payload) = match request.op {
        ControlOp::Models => ("models", json!({})),
        ControlOp::Context => ("context", json!({})),
        ControlOp::SetModel => {
            let (Some(provider), Some(model)) = (name(&request.provider), name(&request.model))
            else {
                return Ok(failed("bad_request"));
            };
            ("set_model", json!({"provider": provider, "model": model}))
        }
        ControlOp::SetThinking => {
            let Some(level) = name(&request.level) else {
                return Ok(failed("bad_request"));
            };
            ("set_thinking", json!({"level": level}))
        }
        // The dialogs of these agents are the ingress dialogs, not asks.
        _ => return Ok(failed("unsupported")),
    };
    let changes = matches!(request.op, ControlOp::SetModel | ControlOp::SetThinking);
    let payload = payload.to_string();
    let step = if engine == Engine::Codex {
        codex_command(
            op,
            &request.instance,
            &request.id,
            "auto",
            "",
            &[],
            &payload,
        )
    } else {
        control_step(engine, op, &request.instance, &payload, false)
    };
    match host_gate(exec, source, &request.instance, &step, None) {
        Ok(line) => Ok(reply(&line, request.op).to_string()),
        Err(error) => {
            tracing::warn!(%error, op, "server control not confirmed");
            Ok(failed(if changes { "uncertain" } else { "unavailable" }))
        }
    }
}

/// Kotlin's reply for one line of the control script. A word said before
/// any change was asked is a definite refusal; a change that may have
/// reached the server and is not confirmed is `uncertain`.
fn reply(line: &str, op: ControlOp) -> String {
    let changes = matches!(op, ControlOp::SetModel | ControlOp::SetThinking);
    let (word, payload) = line.split_once('\t').unwrap_or((line, ""));
    let parsed: Option<Value> = serde_json::from_str(payload).ok();
    let ok = |mut result: Value| {
        result["ok"] = json!(true);
        result.to_string()
    };
    match (word, op) {
        ("models" | "models_more", ControlOp::Models) => match parsed {
            Some(Value::Object(mut found))
                if found["items"].is_array()
                    && found["levels"].is_array()
                    && (found["current"].is_object() || found["current"].is_null()) =>
            {
                found.retain(|key, _| {
                    matches!(
                        key.as_str(),
                        "current" | "thinking" | "levels" | "items" | "total"
                    )
                });
                ok(Value::Object(found))
            }
            _ => failed("bad_answer"),
        },
        ("context", ControlOp::Context) => match parsed {
            Some(context) if context.is_object() || context.is_null() => {
                ok(json!({"context": context}))
            }
            _ => failed("bad_answer"),
        },
        ("model_set", ControlOp::SetModel) => ok(json!({})),
        ("thinking", ControlOp::SetThinking) => match parsed {
            Some(Value::String(level)) => ok(json!({"thinking": level})),
            _ => failed("bad_answer"),
        },
        ("no_server", _) => failed("needs_server"),
        // A Codex whose TUI is not attached to the shared app-server
        // (started by hand, not `codex --remote`): nothing here reaches it.
        ("nodaemon" | "cli" | "notloaded", _) => failed("codex_not_attached"),
        ("daemon" | "error", _) => failed("unavailable"),
        ("auth", _) => failed("server_auth"),
        ("discovery", _) => failed("server_discovery"),
        ("gone" | "refused_changed", _) => failed("instance_changed"),
        ("refused_unknown", _) => failed("instance_unknown"),
        ("invalid", _) => failed("invalid"),
        ("local", _) => failed("unavailable"),
        _ if changes => failed("uncertain"),
        _ => failed("bad_answer"),
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    fn read(line: &str, op: ControlOp) -> Value {
        serde_json::from_str(&reply(line, op)).unwrap()
    }

    #[test]
    fn the_model_list_reads_as_omps_and_a_cut_one_is_still_the_list() {
        let body = r#"{"current":{"provider":"a","id":"b","name":"B","reasoning":true,"variants":["low"]},"thinking":"low","levels":["default","low"],"items":[],"total":9,"junk":1}"#;
        for word in ["models", "models_more"] {
            let found = read(&format!("{word}\t{body}"), ControlOp::Models);
            assert_eq!(found["ok"], true);
            assert_eq!(found["total"], 9);
            assert_eq!(found["levels"], json!(["default", "low"]));
            assert!(found.get("junk").is_none());
        }
        assert_eq!(
            read("models\t{\"items\":1,\"levels\":[]}", ControlOp::Models)["reason"],
            "bad_answer"
        );
    }

    #[test]
    fn context_wraps_the_numbers_or_null_and_changes_never_read_as_done_unless_said() {
        let found = read(
            "context\t{\"tokens\":5,\"contextWindow\":10,\"percent\":50.0}",
            ControlOp::Context,
        );
        assert_eq!(found["context"]["percent"], 50.0);
        assert_eq!(
            read("context\tnull", ControlOp::Context)["context"],
            Value::Null
        );
        assert_eq!(read("model_set", ControlOp::SetModel)["ok"], true);
        assert_eq!(
            read("thinking\t\"high\"", ControlOp::SetThinking)["thinking"],
            "high"
        );
        // An unreadable answer to a change may hide it: uncertain, not failed.
        assert_eq!(read("doubt", ControlOp::SetModel)["reason"], "uncertain");
        assert_eq!(read("doubt", ControlOp::Models)["reason"], "bad_answer");
        assert_eq!(read("invalid", ControlOp::SetThinking)["reason"], "invalid");
        assert_eq!(
            read("no_server", ControlOp::Models)["reason"],
            "needs_server"
        );
    }

    #[test]
    fn a_codex_off_the_shared_server_says_so_and_the_server_words_read_as_the_others() {
        for word in ["nodaemon", "cli", "notloaded"] {
            for op in [ControlOp::Models, ControlOp::Context, ControlOp::SetModel] {
                assert_eq!(read(word, op)["reason"], "codex_not_attached");
            }
        }
        assert_eq!(read("daemon", ControlOp::Models)["reason"], "unavailable");
        assert_eq!(
            read("error", ControlOp::SetThinking)["reason"],
            "unavailable"
        );
        // The effort is the server's own word, a model switch only says done.
        assert_eq!(
            read("thinking\t\"high\"", ControlOp::SetThinking)["thinking"],
            "high"
        );
        assert_eq!(read("model_set", ControlOp::SetModel)["ok"], true);
    }
}
