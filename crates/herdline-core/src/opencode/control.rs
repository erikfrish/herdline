//! Chat's model controls for an OpenCode v2 session, straight over the
//! server's HTTP API (no host script): `models`, `context`, `set_model` and
//! `set_thinking`, answered in the shape OMP's control line uses, which
//! Kotlin's `OmpControlJson` reads: `{"ok": true, ...}` or
//! `{"ok": false, "reason"}`.
//!
//! Routes (OpenCode v2.5.1): `GET /api/model?location[directory]=` (every
//! model: `providerID`, `id`, `name`, `variants`, `limit.context`,
//! `enabled`), `GET /api/model/default`, the session's own `model` ref from
//! `GET /api/session/{id}`, `POST /api/session/{id}/model {model}` (204) and
//! `GET /api/session/{id}/message?type=assistant&order=desc` for the tokens
//! of the last turn.

use super::{client, valid_id};
use crate::{Result, ingress::ControlOp, ssh::Exec};
use serde_json::{Value, json};

const NO_EFFORT: &str = "default";
const NAME_MAX: usize = 160;
const MAX_VARIANTS: usize = 16;
/// Most bytes of model list one answer carries (the current model leads).
/// Multi-provider setups (e.g. prism-home + openai + google) easily exceed 48 KB
/// and reach ~400 KB across ~1,800 models; 2 MiB keeps every provider visible.
const MODELS_FIT: usize = 2 * 1024 * 1024;
const MAX_COMMANDS: usize = 256;

fn failed(reason: &str) -> Value {
    json!({"ok": false, "reason": reason})
}

/// `provider`, `id`, `variant` of a model reference the server named.
type Ref = (String, String, Option<String>);

fn ref_of(value: &Value) -> Option<Ref> {
    let provider = value
        .get("providerID")?
        .as_str()
        .filter(|s| !s.is_empty())?;
    let id = value
        .get("id")
        .or_else(|| value.get("modelID"))?
        .as_str()
        .filter(|s| !s.is_empty())?;
    let variant = value
        .get("variant")
        .and_then(Value::as_str)
        .filter(|v| !v.is_empty() && *v != NO_EFFORT)
        .map(str::to_owned);
    Some((provider.to_owned(), id.to_owned(), variant))
}

fn fits(s: &str) -> bool {
    s.chars().count() <= NAME_MAX
}

fn clipped(s: &str) -> String {
    s.chars().take(NAME_MAX).collect()
}

/// Every enabled chat model of `data` (the server's `/api/model` list), as
/// OMP's model objects plus the effort `variants` each has.
fn catalog(data: &Value) -> Vec<Value> {
    let mut items = Vec::new();
    for entry in data.as_array().into_iter().flatten() {
        let (Some(provider), Some(id)) = (
            entry["providerID"].as_str().filter(|s| !s.is_empty()),
            entry["id"].as_str().filter(|s| !s.is_empty()),
        ) else {
            continue;
        };
        if !fits(provider) || !fits(id) || entry["enabled"] == json!(false) {
            continue;
        }
        let variants: Vec<String> = entry["variants"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|v| v["id"].as_str())
            .filter(|v| *v != NO_EFFORT && fits(v))
            .take(MAX_VARIANTS)
            .map(str::to_owned)
            .collect();
        let mut item = json!({
            "provider": provider,
            "id": id,
            "name": entry["name"].as_str().map_or_else(|| clipped(id), clipped),
            "reasoning": entry["capabilities"]["reasoning"]
                .as_bool()
                .unwrap_or(!variants.is_empty()),
            "variants": variants,
        });
        if let Some(window) = entry["limit"]["context"].as_u64().filter(|w| *w > 0) {
            item["contextWindow"] = json!(window);
        }
        items.push(item);
    }
    items
}

fn find<'a>(items: &'a [Value], provider: &str, id: &str) -> Option<&'a Value> {
    items
        .iter()
        .find(|m| m["provider"] == provider && m["id"] == id)
}

fn variants_of(item: &Value) -> Vec<&str> {
    item["variants"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(Value::as_str)
        .collect()
}

/// The `models` answer: the current model leads, the list is cut to fit.
fn models_reply(items: &[Value], now: Option<&Ref>) -> Value {
    let current = now.map(|(provider, id, _)| {
        find(items, provider, id).cloned().unwrap_or_else(|| {
            json!({
                "provider": provider,
                "id": id,
                "name": clipped(id),
                "reasoning": false,
                "variants": [],
            })
        })
    });
    let levels: Vec<String> = match &current {
        Some(c) if !variants_of(c).is_empty() => std::iter::once(NO_EFFORT)
            .chain(variants_of(c))
            .map(str::to_owned)
            .collect(),
        _ => Vec::new(),
    };
    // The current model leads, so a cut list never loses it.
    let lead = current.as_ref().filter(|c| items.contains(c));
    let mut shown = Vec::new();
    let mut size = 0;
    for item in lead
        .into_iter()
        .chain(items.iter().filter(|m| lead.is_none_or(|l| *m != l)))
    {
        size += item.to_string().len() + 1;
        if size > MODELS_FIT {
            break;
        }
        shown.push(item.clone());
    }
    json!({
        "ok": true,
        "current": current,
        "thinking": (!levels.is_empty()).then(|| now
            .and_then(|(_, _, v)| v.clone())
            .unwrap_or_else(|| NO_EFFORT.to_owned())),
        "levels": levels,
        "items": shown,
        "total": items.len(),
    })
}

/// The last turn's tokens against the model's window, or null while no
/// assistant turn with tokens ran. `messages` is newest first.
fn context_reply(
    messages: &Value,
    revert: Option<&str>,
    items: &[Value],
    now: Option<&Ref>,
) -> Value {
    let mut last: Option<(&str, u64, Option<Ref>)> = None;
    for message in messages.as_array().into_iter().flatten() {
        if message["type"] != "assistant" {
            continue;
        }
        let id = message["id"].as_str().unwrap_or_default();
        if revert.is_some_and(|r| !id.is_empty() && id >= r) {
            continue;
        }
        let tokens = &message["tokens"];
        let cache = &tokens["cache"];
        let used: u64 = [
            &tokens["input"],
            &tokens["output"],
            &tokens["reasoning"],
            &cache["read"],
            &cache["write"],
        ]
        .iter()
        .filter_map(|n| n.as_u64())
        .sum();
        if used > 0 && last.as_ref().is_none_or(|(best, _, _)| id > *best) {
            last = Some((id, used, ref_of(&message["model"])));
        }
    }
    let Some((_, used, model)) = last else {
        return json!({"ok": true, "context": null});
    };
    let mut context = json!({"tokens": used});
    let window = model
        .as_ref()
        .or(now)
        .and_then(|(p, m, _)| find(items, p, m))
        .and_then(|m| m["contextWindow"].as_u64());
    if let Some(window) = window {
        context["contextWindow"] = json!(window);
        context["percent"] = json!((used as f64 * 1000.0 / window as f64).round() / 10.0);
    }
    json!({"ok": true, "context": context})
}

/// What `set_model` or `set_thinking` asks for, checked against the
/// server's own list; `None` when it names nothing usable.
fn chosen(
    op: ControlOp,
    items: &[Value],
    now: Option<&Ref>,
    provider: Option<&str>,
    model: Option<&str>,
    level: Option<&str>,
) -> Option<Ref> {
    let (entry, wanted, explicit) = if op == ControlOp::SetModel {
        let entry = find(items, provider?, model?)?;
        (entry, now.and_then(|(_, _, v)| v.clone()), false)
    } else {
        let (p, m, _) = now?;
        (find(items, p, m)?, Some(level?.to_owned()), true)
    };
    let wanted = wanted.filter(|l| l != NO_EFFORT);
    let (p, m) = (
        entry["provider"].as_str()?.to_owned(),
        entry["id"].as_str()?.to_owned(),
    );
    match wanted {
        None => Some((p, m, None)),
        Some(l) if variants_of(entry).contains(&l.as_str()) => Some((p, m, Some(l))),
        // An effort kept over a model change only where that model has it.
        Some(_) if !explicit => Some((p, m, None)),
        Some(_) => None,
    }
}

pub(super) fn encode(s: &str) -> String {
    use std::fmt::Write;
    s.bytes().fold(String::new(), |mut out, b| {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~' | b'/') {
            out.push(char::from(b));
        } else {
            let _ = write!(out, "%{b:02X}");
        }
        out
    })
}

/// `Err(status)` for a non-2xx answer.
fn fetch(
    exec: &Exec,
    ep: &client::Endpoint,
    path: &str,
) -> Result<std::result::Result<Value, u16>> {
    let res = client::request(exec, ep, "GET", path, None)?;
    if !(200..300).contains(&res.status) {
        return Ok(Err(res.status));
    }
    Ok(Ok(res.json()?))
}

fn get(exec: &Exec, ep: &client::Endpoint, path: &str) -> Result<Option<Value>> {
    Ok(fetch(exec, ep, path)?.ok())
}

/// Slash commands from `GET /api/command` plus OpenCode's built-in `compact`.
fn commands_reply(data: &Value) -> Value {
    let mut out = Vec::new();
    let mut seen = std::collections::HashSet::new();
    for entry in data.as_array().into_iter().flatten() {
        if out.len() >= MAX_COMMANDS {
            break;
        }
        let Some(name) = entry["name"]
            .as_str()
            .map(str::trim)
            .filter(|s| !s.is_empty() && fits(s))
        else {
            continue;
        };
        if !seen.insert(name.to_owned()) {
            continue;
        }
        let mut item = json!({"name": name, "source": "command"});
        if let Some(desc) = entry["description"]
            .as_str()
            .map(str::trim)
            .filter(|s| !s.is_empty())
        {
            item["description"] = json!(clipped(desc));
        }
        out.push(item);
    }
    if seen.insert("compact".to_owned()) && out.len() < MAX_COMMANDS {
        out.push(json!({
            "name": "compact",
            "description": "Summarize the conversation to free context",
            "source": "builtin",
        }));
    }
    json!({"ok": true, "commands": out})
}

/// One control call for session `sid`, as the JSON Kotlin reads.
#[allow(clippy::too_many_arguments)]
pub(super) fn run(
    exec: &Exec,
    ep: &client::Endpoint,
    sid: &str,
    op: ControlOp,
    provider: Option<&str>,
    model: Option<&str>,
    level: Option<&str>,
    command_name: Option<&str>,
    command_args: Option<&str>,
    entry_id: Option<&str>,
) -> Value {
    if !valid_id(sid) {
        return failed("bad_request");
    }
    if op == ControlOp::Caps {
        return json!({"ok": true, "caps": ["models", "set_model", "set_thinking", "context", "commands", "run_command", "rewind"]});
    }
    let changes = matches!(
        op,
        ControlOp::SetModel | ControlOp::SetThinking | ControlOp::RunCommand | ControlOp::Rewind
    );
    if !matches!(
        op,
        ControlOp::Models
            | ControlOp::Context
            | ControlOp::SetModel
            | ControlOp::SetThinking
            | ControlOp::Commands
            | ControlOp::RunCommand
            | ControlOp::Rewind
    ) {
        return failed("unsupported");
    }
    let outcome = (|| -> Result<Value> {
        let session = match fetch(exec, ep, &format!("/api/session/{sid}"))? {
            Ok(session) => session,
            Err(404) => return Ok(failed("instance_changed")),
            Err(_) => return Ok(failed("unavailable")),
        };
        let session = &session["data"];
        if op == ControlOp::Rewind {
            let Some(message_id) = entry_id.filter(|s| valid_id(s)) else {
                return Ok(failed("bad_request"));
            };
            let res = client::request(
                exec,
                ep,
                "POST",
                &format!("/api/session/{sid}/revert/stage"),
                Some(&json!({"messageID": message_id})),
            )?;
            if !(200..300).contains(&res.status) {
                return Ok(if res.status == 409 {
                    failed("agent_working")
                } else if res.status == 404 {
                    failed("not_found")
                } else {
                    failed("unavailable")
                });
            }
            let commit = client::request(
                exec,
                ep,
                "POST",
                &format!("/api/session/{sid}/revert/commit"),
                Some(&json!({})),
            )?;
            return Ok(if (200..300).contains(&commit.status) {
                json!({"ok": true})
            } else {
                failed("unavailable")
            });
        }
        let query = session["location"]["directory"]
            .as_str()
            .filter(|d| !d.is_empty())
            .map(|d| format!("?location%5Bdirectory%5D={}", encode(d)))
            .unwrap_or_default();
        if op == ControlOp::Commands {
            let cmds = match get(exec, ep, &format!("/api/command{query}"))? {
                Some(v) => v["data"].clone(),
                None => return Ok(failed("unavailable")),
            };
            return Ok(commands_reply(&cmds));
        }
        if op == ControlOp::RunCommand {
            let Some(name) = command_name.filter(|s| !s.is_empty() && fits(s)) else {
                return Ok(failed("invalid"));
            };
            let res = if name == "compact" {
                client::request(
                    exec,
                    ep,
                    "POST",
                    &format!("/api/session/{sid}/compact"),
                    Some(&json!({})),
                )?
            } else {
                client::request(
                    exec,
                    ep,
                    "POST",
                    &format!("/api/session/{sid}/command"),
                    Some(&json!({
                        "name": name,
                        "text": command_args.unwrap_or(""),
                    })),
                )?
            };
            return Ok(if (200..300).contains(&res.status) {
                json!({"ok": true})
            } else if res.status == 404 {
                failed("instance_changed")
            } else {
                failed("unavailable")
            });
        }
        let items = match get(exec, ep, &format!("/api/model{query}"))? {
            Some(models) => catalog(&models["data"]),
            None => return Ok(failed("unavailable")),
        };
        let now = match ref_of(&session["model"]) {
            Some(now) => Some(now),
            None => get(exec, ep, &format!("/api/model/default{query}"))?
                .and_then(|d| ref_of(&d["data"])),
        };
        Ok(match op {
            ControlOp::Models => models_reply(&items, now.as_ref()),
            ControlOp::Context => {
                let path = format!("/api/session/{sid}/message?type=assistant&order=desc&limit=4");
                let messages = get(exec, ep, &path)?.unwrap_or(Value::Null);
                context_reply(
                    &messages["data"],
                    session["revert"]["messageID"].as_str(),
                    &items,
                    now.as_ref(),
                )
            }
            _ => {
                let Some((p, m, variant)) =
                    chosen(op, &items, now.as_ref(), provider, model, level)
                else {
                    return Ok(failed("invalid"));
                };
                let mut model_ref = json!({"providerID": p, "id": m});
                if let Some(v) = &variant {
                    model_ref["variant"] = json!(v);
                }
                let res = client::request(
                    exec,
                    ep,
                    "POST",
                    &format!("/api/session/{sid}/model"),
                    Some(&json!({"model": model_ref})),
                )?;
                if !(200..300).contains(&res.status) {
                    return Ok(failed(if res.status == 404 {
                        "instance_changed"
                    } else {
                        "unavailable"
                    }));
                }
                if op == ControlOp::SetModel {
                    json!({"ok": true})
                } else {
                    json!({"ok": true, "thinking": variant.unwrap_or_else(|| NO_EFFORT.to_owned())})
                }
            }
        })
    })();
    outcome.unwrap_or_else(|_| failed(if changes { "uncertain" } else { "unavailable" }))
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    fn list() -> Vec<Value> {
        catalog(&json!([
            {"id": "a", "providerID": "p", "name": "A", "enabled": true,
             "limit": {"context": 1000}, "variants": [{"id": "low"}, {"id": "high"}],
             "capabilities": {"reasoning": true}},
            {"id": "b", "providerID": "p", "enabled": true, "variants": []},
            {"id": "off", "providerID": "p", "enabled": false},
        ]))
    }

    fn at(p: &str, m: &str, v: Option<&str>) -> Ref {
        (p.into(), m.into(), v.map(str::to_owned))
    }

    #[test]
    fn catalog_skips_disabled_and_models_lead_with_current() {
        let items = list();
        assert_eq!(items.len(), 2);
        let reply = models_reply(&items, Some(&at("p", "b", None)));
        assert_eq!(reply["current"]["id"], "b");
        assert_eq!(reply["items"][0]["id"], "b");
        assert_eq!(reply["items"][1]["id"], "a");
        assert_eq!(reply["levels"], json!([]));
        assert_eq!(reply["thinking"], Value::Null);
        assert_eq!(reply["total"], 2);
        let reply = models_reply(&items, Some(&at("p", "a", Some("low"))));
        assert_eq!(reply["levels"], json!(["default", "low", "high"]));
        assert_eq!(reply["thinking"], "low");
        assert_eq!(reply["current"]["contextWindow"], 1000);
    }

    #[test]
    fn a_current_model_missing_from_the_list_is_still_named() {
        let reply = models_reply(&list(), Some(&at("x", "gone", None)));
        assert_eq!(reply["current"]["id"], "gone");
        assert_eq!(reply["items"].as_array().unwrap().len(), 2);
    }

    #[test]
    fn set_model_keeps_the_effort_only_where_the_model_has_it() {
        let items = list();
        let now = at("p", "a", Some("high"));
        let kept = chosen(
            ControlOp::SetModel,
            &items,
            Some(&now),
            Some("p"),
            Some("a"),
            None,
        );
        assert_eq!(kept, Some(at("p", "a", Some("high"))));
        let dropped = chosen(
            ControlOp::SetModel,
            &items,
            Some(&now),
            Some("p"),
            Some("b"),
            None,
        );
        assert_eq!(dropped, Some(at("p", "b", None)));
        assert_eq!(
            chosen(
                ControlOp::SetModel,
                &items,
                Some(&now),
                Some("p"),
                Some("nope"),
                None
            ),
            None
        );
        let level = chosen(
            ControlOp::SetThinking,
            &items,
            Some(&now),
            None,
            None,
            Some("low"),
        );
        assert_eq!(level, Some(at("p", "a", Some("low"))));
        let none = chosen(
            ControlOp::SetThinking,
            &items,
            Some(&now),
            None,
            None,
            Some("default"),
        );
        assert_eq!(none, Some(at("p", "a", None)));
        let bad = chosen(
            ControlOp::SetThinking,
            &items,
            Some(&now),
            None,
            None,
            Some("max"),
        );
        assert_eq!(bad, None);
    }

    #[test]
    fn context_is_the_newest_turns_tokens_over_the_window() {
        let messages = json!([
            {"type": "idle", "id": "msg_9"},
            {"type": "assistant", "id": "msg_5", "model": {"providerID": "p", "id": "a"},
             "tokens": {"input": 100, "output": 50, "reasoning": 0, "cache": {"read": 50, "write": 0}}},
            {"type": "assistant", "id": "msg_2", "tokens": {"input": 1}},
        ]);
        let reply = context_reply(&messages, None, &list(), None);
        assert_eq!(reply["context"]["tokens"], 200);
        assert_eq!(reply["context"]["contextWindow"], 1000);
        assert_eq!(reply["context"]["percent"], 20.0);
        let reverted = context_reply(&messages, Some("msg_5"), &list(), None);
        assert_eq!(reverted["context"]["tokens"], 1);
        assert_eq!(
            context_reply(&json!([]), None, &list(), None)["context"],
            Value::Null
        );
    }

    #[test]
    fn directory_is_percent_encoded_for_the_query() {
        assert_eq!(encode("/tmp/a b&c"), "/tmp/a%20b%26c");
    }

    #[test]
    fn commands_reply_maps_server_commands_and_adds_compact() {
        let reply = commands_reply(&json!([
            {"name": "review", "description": "Review changes"},
            {"name": "init", "description": ""},
            {"name": "review", "description": "Duplicate"},
            {"name": ""},
        ]));
        assert_eq!(reply["ok"], true);
        let cmds = reply["commands"].as_array().unwrap();
        assert_eq!(cmds.len(), 3);
        assert_eq!(cmds[0]["name"], "review");
        assert_eq!(cmds[0]["description"], "Review changes");
        assert_eq!(cmds[1]["name"], "init");
        assert_eq!(cmds[2]["name"], "compact");
    }
}
