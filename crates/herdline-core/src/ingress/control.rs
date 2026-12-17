//! Chat's controls for an ordinary OMP, the ones Tern draws from its own
//! protocol: slash commands for autocomplete, the model list and picker,
//! the thinking level and the context meter. They go through the same
//! `herdline-ingress` endpoint as a send, found and fenced the same way, to
//! the extension's control requests (`commands`, `models`, `set_model`,
//! `set_thinking`, `context`), which need only OMP's public extension API,
//! not the hooks a send needs. An OMP the omp-native host runs has TSP
//! instead: it answers `tsp`.
//!
//! One answer shape: `{"ok": true, ...result}` or `{"ok": false, "reason"}`.
//! `unsupported` is a pane with no endpoint, an extension of an older
//! version, or an OMP lacking the public call; `uncertain` a change that may
//! have reached OMP without an answer.

use super::{Discovery, Endpoint, Exchange, Wait, discover, exchange, token, valid_id};
use crate::{
    Error, Result,
    ssh::Exec,
    transcript::{self, Identity},
};
use serde::Deserialize;
use serde_json::{Map, Value, json};

const NAME_MAX: usize = 256;
/// Longest command name and its argument line, as the extension takes them.
const COMMAND_NAME_MAX: usize = 64;
const COMMAND_ARGS_MAX: usize = 8192;
const SDP_MAX: usize = 65536;
const VOICE_MAX: usize = 64;
const DETAIL_MAX: usize = 300;
/// Most questions one ask carries.
const MAX_ANSWERS: usize = 64;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ControlOp {
    Commands,
    Models,
    SetModel,
    SetThinking,
    Context,
    /// The `ask` dialogs waiting for an answer.
    Dialogs,
    /// The answers to one of them.
    Answer,
    /// Closing one of them as Esc does.
    Cancel,
    /// The control caps the extension advertises now.
    Caps,
    /// A slash command of OMP's list, run by OMP's own dispatcher.
    RunCommand,
    /// Native Live voice: the phone's WebRTC offer, the host's signaling.
    LiveStart,
    LiveStop,
    LiveState,
    /// Rewind the session to just before a user message (by its entry/message id).
    Rewind,
}

impl ControlOp {
    /// The extension's op and capability name.
    fn name(self) -> &'static str {
        match self {
            Self::Commands => "commands",
            Self::Models => "models",
            Self::SetModel => "set_model",
            Self::SetThinking => "set_thinking",
            Self::Context => "context",
            // Not `dialogs` and `dialog_submit`: those are the hook-based
            // ops of a send-capable OMP.
            Self::Dialogs => "ask_dialogs",
            Self::Answer => "ask_answer",
            Self::Cancel => "ask_cancel",
            Self::Caps => "caps",
            Self::RunCommand => "run_command",
            Self::LiveStart => "live_start",
            Self::LiveStop => "live_stop",
            Self::LiveState => "live_state",
            Self::Rewind => "rewind",
        }
    }

    fn changes(self) -> bool {
        matches!(
            self,
            Self::SetModel
                | Self::SetThinking
                | Self::Answer
                | Self::Cancel
                | Self::RunCommand
                | Self::LiveStart
                | Self::LiveStop
                | Self::Rewind
        )
    }
}

/// One control call as Kotlin asks for it.
#[derive(Debug, Clone, Deserialize)]
pub struct Control {
    pub op: ControlOp,
    pub session: String,
    pub boot: String,
    pub pane: String,
    /// The agent instance the view was made for; only that one's endpoint is used.
    pub instance: Identity,
    /// A fresh request id (a lowercase UUID).
    pub id: String,
    /// `set_model`: the model's provider and its own id.
    #[serde(default)]
    pub provider: Option<String>,
    #[serde(default)]
    pub model: Option<String>,
    /// `set_thinking`: one of OMP's levels.
    #[serde(default)]
    pub level: Option<String>,
    /// `answer` and `cancel`: the dialog's id (from `dialogs`); `answer` also one answer per question:
    /// `[{id, selected: [label...], other?, note?}]`.
    #[serde(default)]
    pub dialog: Option<String>,
    #[serde(default)]
    pub answers: Option<Value>,
    /// `run_command`: the command's name as the list gives it (`new`, `skill:tdd`), without the slash.
    #[serde(default)]
    pub name: Option<String>,
    /// `run_command`: its arguments, one plain line.
    #[serde(default)]
    pub args: Option<String>,
    /// `live_start`: the phone's SDP offer.
    #[serde(default, rename = "sdpOffer")]
    pub sdp_offer: Option<String>,
    /// `live_start`: the voice token.
    #[serde(default)]
    pub voice: Option<String>,
    /// `live_stop`: the session token `live_start` answered; a stale one stops nothing.
    #[serde(default)]
    pub token: Option<String>,
    /// `live_state`: only transcripts after this sequence number.
    #[serde(default)]
    pub since: Option<u64>,
    /// `rewind`: the user message/entry id to rewind to (just before it).
    #[serde(default)]
    pub entry: Option<String>,
}

fn voice_name(voice: &str) -> bool {
    (1..=VOICE_MAX).contains(&voice.len())
        && voice
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

pub(crate) fn failed(reason: &str) -> String {
    json!({"ok": false, "reason": reason}).to_string()
}

fn command_name(name: &str) -> bool {
    (1..=COMMAND_NAME_MAX).contains(&name.len())
        && name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"_:.-".contains(&b))
}

fn name(value: &Option<String>) -> Option<&str> {
    value
        .as_deref()
        .filter(|value| !value.is_empty() && value.len() <= NAME_MAX)
}

/// The extension's request line, or `None` for a request that names
/// nothing it could act on.
pub(super) fn line(request: &Control, endpoint: &Endpoint) -> Option<String> {
    let mut line = Map::new();
    line.insert("v".into(), json!(1));
    line.insert("id".into(), json!(request.id));
    line.insert("op".into(), json!(request.op.name()));
    line.insert(
        "instance".into(),
        json!({
            "sessionId": endpoint.session_id,
            "sessionFile": endpoint.session_file,
            "pid": endpoint.pid,
            "nonce": endpoint.nonce,
        }),
    );
    match request.op {
        ControlOp::SetModel => {
            line.insert("provider".into(), json!(name(&request.provider)?));
            line.insert("model".into(), json!(name(&request.model)?));
        }
        ControlOp::SetThinking => {
            // Which levels exist is OMP's to say (its models answer lists them, the
            // extension checks the current model's); only the token is checked here.
            let level = request.level.as_deref().filter(|level| token(level, 1))?;
            line.insert("level".into(), json!(level));
        }
        ControlOp::Cancel => {
            line.insert("dialog".into(), json!(name(&request.dialog)?));
        }
        ControlOp::Answer => {
            line.insert("dialog".into(), json!(name(&request.dialog)?));
            let answers = request.answers.as_ref().and_then(Value::as_array)?;
            if answers.is_empty()
                || answers.len() > MAX_ANSWERS
                || !answers.iter().all(Value::is_object)
            {
                return None;
            }
            line.insert("answers".into(), Value::Array(answers.clone()));
        }
        ControlOp::RunCommand => {
            // The extension checks the name against OMP's lists; only what could never be one is stopped here.
            let command = request.name.as_deref().filter(|name| command_name(name))?;
            line.insert("name".into(), json!(command));
            let args = request.args.as_deref().unwrap_or_default();
            if args.len() > COMMAND_ARGS_MAX || args.chars().any(char::is_control) {
                return None;
            }
            if !args.is_empty() {
                line.insert("args".into(), json!(args));
            }
        }
        ControlOp::LiveStart => {
            let offer = request
                .sdp_offer
                .as_deref()
                .filter(|offer| !offer.is_empty() && offer.len() <= SDP_MAX)?;
            line.insert("sdpOffer".into(), json!(offer));
            if let Some(voice) = &request.voice {
                if !voice_name(voice) {
                    return None;
                }
                line.insert("voice".into(), json!(voice));
            }
        }
        ControlOp::LiveStop => {
            if let Some(session) = &request.token {
                if !token(session, 1) {
                    return None;
                }
                line.insert("token".into(), json!(session));
            }
        }
        ControlOp::LiveState => {
            if let Some(since) = request.since {
                line.insert("since".into(), json!(since));
            }
        }
        ControlOp::Rewind => {
            let entry = request.entry.as_deref().filter(|id| token(id, 1))?;
            line.insert("entry".into(), json!(entry));
        }
        ControlOp::Commands
        | ControlOp::Models
        | ControlOp::Context
        | ControlOp::Dialogs
        | ControlOp::Caps => {}
    }
    Some(Value::Object(line).to_string())
}

type Required = &'static [(&'static str, fn(&Value) -> bool)];

fn is_object_or_null(value: &Value) -> bool {
    value.is_object() || value.is_null()
}

/// What an answer must carry for `op`: its required keys with their shape
/// check, then the optional keys. Nothing else is passed on.
fn shape(op: ControlOp) -> (Required, &'static [&'static str]) {
    match op {
        ControlOp::Commands => (&[("commands", Value::is_array)], &[]),
        ControlOp::Models => (
            &[("items", Value::is_array), ("levels", Value::is_array)],
            &["current", "thinking", "total"],
        ),
        ControlOp::Context => (&[("context", is_object_or_null)], &[]),
        ControlOp::Dialogs => (&[("dialogs", Value::is_array)], &[]),
        ControlOp::Caps => (&[("caps", Value::is_array)], &[]),
        ControlOp::Answer | ControlOp::Cancel => (&[], &[]),
        ControlOp::SetModel => (&[], &[]),
        ControlOp::SetThinking => (&[], &["thinking"]),
        ControlOp::RunCommand => (&[], &[]),
        ControlOp::LiveStart => (&[("sdpAnswer", Value::is_string)], &["voice", "token"]),
        ControlOp::LiveStop => (&[], &[]),
        ControlOp::LiveState => (&[("live", Value::is_object)], &[]),
        ControlOp::Rewind => (&[], &[]),
    }
}

/// Kotlin's reply for the extension's `answer` to `op`.
pub(super) fn answer_reply(op: ControlOp, answer: &Value) -> String {
    if answer["ok"] != true {
        let reason = answer["reason"].as_str().filter(|reason| token(reason, 1));
        let reason = reason.unwrap_or("refused");
        return match answer["detail"].as_str() {
            Some(detail) => json!({
                "ok": false,
                "reason": reason,
                "detail": detail.chars().take(DETAIL_MAX).collect::<String>(),
            })
            .to_string(),
            None => failed(reason),
        };
    }
    let (required, optional) = shape(op);
    let mut reply = Map::new();
    reply.insert("ok".into(), json!(true));
    for (key, valid) in required {
        match answer.get(*key) {
            Some(value) if valid(value) => {
                reply.insert((*key).into(), value.clone());
            }
            _ => return failed("bad_answer"),
        }
    }
    for key in optional {
        if let Some(value) = answer.get(*key) {
            reply.insert((*key).into(), value.clone());
        }
    }
    Value::Object(reply).to_string()
}

/// Run one control call on the host; the JSON of the module docs.
/// `source` reports the pane's instance as for [`super::run`]. Blocks on
/// the host: call it from a background thread.
pub fn control(
    exec: &Exec,
    source: transcript::BackendSource<'_>,
    request: Control,
) -> Result<String> {
    if !valid_id(&request.id) {
        return Err(Error::BadReply);
    }
    if let transcript::BackendSource::Core(core) = source
        && core.host_state.is_some()
    {
        return Ok(failed("tsp"));
    }
    let Some(pid) = request
        .instance
        .pid
        .filter(|_| request.instance.agent.has_endpoint())
    else {
        return Ok(failed("unsupported"));
    };
    let endpoint = match discover(exec, source, &request.pane, pid, &request.instance) {
        Discovery::Found(endpoint) | Discovery::Partial(endpoint, _) => endpoint,
        Discovery::Absent | Discovery::Unsupported(_) => return Ok(failed("unsupported")),
        Discovery::Unusable(_) => return Ok(failed("unavailable")),
        Discovery::Refused(_) => return Ok(failed("instance_changed")),
    };
    // `caps` is the one request every extension answers.
    if request.op != ControlOp::Caps && !endpoint.caps.iter().any(|cap| cap == request.op.name()) {
        return Ok(failed("unsupported"));
    }
    let Some(line) = line(&request, &endpoint) else {
        return Ok(failed("bad_request"));
    };
    let silent = if request.op.changes() {
        "uncertain"
    } else {
        "no_answer"
    };
    let wait = if request.op == ControlOp::LiveState {
        Wait::Short
    } else {
        Wait::Long
    };
    let exchange = match exchange(exec, &endpoint, &line, &request.id, None, wait) {
        Ok(exchange) => exchange,
        Err(error) => {
            tracing::warn!(%error, op = request.op.name(), "ingress control not answered");
            Exchange::NoAnswer
        }
    };
    Ok(match exchange {
        Exchange::Stale | Exchange::Unreachable | Exchange::Unclaimed => failed("unavailable"),
        Exchange::NoAnswer => failed(silent),
        Exchange::Answer(answer) => answer_reply(request.op, &answer),
    })
}
