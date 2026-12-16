//! T3 Code thread transcripts (`GET /api/orchestration/threads/{id}/transcript`)
//! as Herdline [`Entry`]s, and the pending questions and approvals of a thread
//! as Chat dialogs.

use crate::transcript::{
    Block, Entry, FormAnswer, FormAnswerOption, Identity, Kind, Marker, Read, Steer,
};
use serde_json::{Value, json};

/// Entries one transcript page returns.
const PAGE: usize = 100;
const MAX_FIELDS: usize = 50;
const MAX_OPTIONS: usize = 100;
const MAX_TEXT: usize = 4_000;

/// The transcript items, oldest first. Only items the app can show are kept
/// at their server position, so an entry's offset is its place in this list
/// and stays put as the thread grows.
pub(crate) fn items(body: &Value) -> Vec<&Value> {
    let mut items: Vec<&Value> = body["items"].as_array().into_iter().flatten().collect();
    items.sort_by_key(|i| {
        (
            i["item"]["ordinal"].as_u64().unwrap_or(0),
            i["position"].as_u64().unwrap_or(0),
        )
    });
    items
}

/// One transcript page of `items` for `read`.
pub(crate) fn page(items: &[&Value], read: Read, identity: Option<Identity>) -> Value {
    let size = items.len();
    let (reset, start, end) = match read {
        Read::Tail => (true, size.saturating_sub(PAGE), size),
        Read::After { offset } => {
            let from = usize::try_from(offset).unwrap_or(usize::MAX);
            if from > size {
                (true, size.saturating_sub(PAGE), size)
            } else {
                (false, from, size)
            }
        }
        Read::Before { offset } => {
            let to = usize::try_from(offset).unwrap_or(usize::MAX).min(size);
            (false, to.saturating_sub(PAGE), to)
        }
    };
    let entries: Vec<Entry> = (start..end).filter_map(|i| entry(items[i], i)).collect();
    json!({
        "outcome": "ok",
        "identity": identity,
        "reset": reset,
        "size": size,
        "start": start,
        "end": end,
        "has_older": start > 0,
        "entries": entries,
    })
}

fn text_of(v: &Value, key: &str) -> String {
    v[key].as_str().unwrap_or_default().to_owned()
}

fn text(s: impl Into<String>) -> Block {
    Block::Text {
        text: s.into(),
        truncated: false,
    }
}

fn call(id: &str, name: &str, args: String) -> Block {
    Block::ToolCall {
        call_id: id.to_owned(),
        name: name.to_owned(),
        args,
        intent: None,
        truncated: false,
    }
}

fn result(
    id: &str,
    name: &str,
    text: String,
    is_error: bool,
    exit_code: Option<i64>,
    answers: Vec<FormAnswer>,
) -> Block {
    Block::ToolResult {
        call_id: id.to_owned(),
        name: name.to_owned(),
        text,
        is_error,
        images: Vec::new(),
        truncated: false,
        exit_code,
        answers,
        timed_out: false,
        subagents: Vec::new(),
    }
}

fn json_string(v: &Value) -> String {
    v.as_str().map_or_else(|| v.to_string(), str::to_owned)
}

/// A value an answer holds, as text.
fn answer_text(v: &Value) -> String {
    match v {
        Value::Array(a) => a.iter().map(answer_text).collect::<Vec<_>>().join(", "),
        other => json_string(other),
    }
}

fn form_answers(item: &Value) -> Vec<FormAnswer> {
    let answers = &item["questionAnswer"]["answers"];
    item["questions"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(|q| {
            let id = q["id"].as_str()?;
            let given = &answers[id];
            let chosen: Vec<String> = match given {
                Value::Null => Vec::new(),
                Value::Array(a) => a.iter().map(answer_text).collect(),
                other => vec![answer_text(other)],
            };
            let options = q["options"]
                .as_array()
                .into_iter()
                .flatten()
                .map(|o| {
                    let label = text_of(o, "label");
                    let value = o["value"].as_str().unwrap_or(&label);
                    FormAnswerOption {
                        selected: chosen.iter().any(|c| c == value || *c == label),
                        label,
                    }
                })
                .collect();
            Some(FormAnswer {
                name: id.to_owned(),
                question: text_of(q, "question"),
                answer: chosen.join(", "),
                options,
            })
        })
        .collect()
}

/// A finished item's status as a failure.
fn failed(item: &Value) -> bool {
    item["status"] == "failed"
}

/// The item as one entry; `None` for items Chat has nothing to show of.
fn entry(wrapper: &Value, idx: usize) -> Option<Entry> {
    let item = &wrapper["item"];
    let kind_name = item["type"].as_str()?;
    let call_id = item["id"].as_str().unwrap_or_default();
    let (mut kind, mut role) = (Kind::Message, Some("assistant"));
    let mut steer = None;
    let mut blocks = Vec::new();
    match kind_name {
        "user_message" => {
            role = Some("user");
            if matches!(
                item["inputIntent"].as_str(),
                Some("steer" | "promoted_queued_to_steer")
            ) {
                steer = Some(Steer::Steering);
            }
            blocks.push(text(text_of(item, "text")));
        }
        "assistant_message" => blocks.push(text(text_of(item, "text"))),
        "reasoning" => blocks.push(Block::Thinking {
            text: text_of(item, "text"),
            truncated: false,
        }),
        "proposed_plan" => blocks.push(text(text_of(item, "markdown"))),
        "todo_list" => {
            if let Some(e) = item["explanation"].as_str() {
                blocks.push(text(e));
            }
            for step in item["steps"].as_array().into_iter().flatten() {
                blocks.push(Block::Marker {
                    marker: Marker::ToDo,
                    text: text_of(step, "text"),
                    truncated: false,
                });
            }
        }
        "command_execution" => {
            blocks.push(call(call_id, "command", text_of(item, "input")));
            if !matches!(
                item["status"].as_str(),
                Some("pending" | "running" | "waiting")
            ) {
                let exit = item["exitCode"].as_i64();
                let bad = failed(item)
                    || exit.is_some_and(|c| c != 0)
                    || item["outputIndicatesFailure"] == true;
                blocks.push(result(
                    call_id,
                    "command",
                    text_of(item, "output"),
                    bad,
                    exit,
                    Vec::new(),
                ));
            }
        }
        "file_change" => {
            let name = text_of(item, "fileName");
            blocks.push(call(call_id, "file_change", name.clone()));
            if item["status"] == "completed" || failed(item) {
                let diff = item["diffStr"]
                    .as_str()
                    .map(str::to_owned)
                    .unwrap_or_else(|| {
                        format!(
                            "+{} −{}",
                            item["additions"].as_u64().unwrap_or(0),
                            item["deletions"].as_u64().unwrap_or(0)
                        )
                    });
                blocks.push(result(
                    call_id,
                    "file_change",
                    diff,
                    failed(item),
                    None,
                    Vec::new(),
                ));
            }
        }
        "dynamic_tool" => {
            let name = item["toolName"].as_str().unwrap_or("tool");
            blocks.push(call(call_id, name, json_string(&item["input"])));
            if !item["output"].is_null() {
                blocks.push(result(
                    call_id,
                    name,
                    json_string(&item["output"]),
                    failed(item),
                    None,
                    Vec::new(),
                ));
            }
        }
        "web_search" | "file_search" => {
            let args = item["patterns"]
                .as_array()
                .map(|p| p.iter().map(answer_text).collect::<Vec<_>>().join("\n"))
                .or_else(|| item["pattern"].as_str().map(str::to_owned))
                .unwrap_or_default();
            blocks.push(call(call_id, kind_name, args));
            let found: Vec<String> = item["results"]
                .as_array()
                .into_iter()
                .flatten()
                .map(|r| {
                    ["title", "url", "fileName", "preview"]
                        .iter()
                        .filter_map(|k| r[*k].as_str())
                        .collect::<Vec<_>>()
                        .join(" ")
                })
                .collect();
            if !found.is_empty() {
                blocks.push(result(
                    call_id,
                    kind_name,
                    found.join("\n"),
                    failed(item),
                    None,
                    Vec::new(),
                ));
            }
        }
        "subagent" => {
            blocks.push(call(call_id, "subagent", text_of(item, "prompt")));
            if let Some(r) = item["result"].as_str() {
                blocks.push(result(
                    call_id,
                    "subagent",
                    r.to_owned(),
                    failed(item),
                    None,
                    Vec::new(),
                ));
            }
        }
        "user_input_request" => {
            blocks.push(call(call_id, "user_input", json_string(&item["questions"])));
            if item["questionAnswer"].is_object() {
                blocks.push(result(
                    call_id,
                    "user_input",
                    String::new(),
                    false,
                    None,
                    form_answers(item),
                ));
            }
        }
        "approval_request" => {
            let prompt = item["prompt"]
                .as_str()
                .or_else(|| item["reason"].as_str())
                .unwrap_or_default();
            blocks.push(call(call_id, "approval", prompt.to_owned()));
            if !matches!(
                item["status"].as_str(),
                Some("pending" | "running" | "waiting")
            ) {
                let said = item["status"].as_str().unwrap_or("completed").to_owned();
                blocks.push(result(
                    call_id,
                    "approval",
                    said,
                    failed(item),
                    None,
                    Vec::new(),
                ));
            }
        }
        "error" => {
            blocks.push(Block::Marker {
                marker: Marker::Failed,
                text: item["failure"]["message"]
                    .as_str()
                    .unwrap_or("error")
                    .to_owned(),
                truncated: false,
            });
        }
        "run_interrupt_result" => {
            blocks.push(Block::Marker {
                marker: Marker::StoppedByYou,
                text: String::new(),
                truncated: false,
            });
        }
        "system_notice" => {
            role = Some("system");
            blocks.push(text(text_of(item, "message")));
        }
        "notification" => {
            role = Some("system");
            blocks.push(text(text_of(item, "summary")));
        }
        "compaction" => {
            kind = Kind::Compaction;
            role = None;
            if let Some(s) = item["summary"].as_str() {
                blocks.push(text(s));
            }
        }
        _ => return None,
    }
    blocks.retain(|b| !matches!(b, Block::Text { text, .. } | Block::Thinking { text, .. } if text.is_empty()));
    if blocks.is_empty() && kind == Kind::Message {
        return None;
    }
    let pos = idx as u64;
    Some(Entry {
        id: item["id"].as_str().map(str::to_owned),
        parent_id: item["parentItemId"].as_str().map(str::to_owned),
        offset: pos,
        end: pos + 1,
        kind,
        role: role.map(str::to_owned),
        blocks,
        timestamp: super::view::epoch_ms(&item["startedAt"])
            .or_else(|| super::view::epoch_ms(&item["updatedAt"])),
        usage: None,
        stop_reason: None,
        steer,
        subagent_ends: Vec::new(),
        model: None,
        provider: None,
    })
}

// ---- Dialogs: pending approvals (`approval_request`) and questions (`user_input_request`) ----

const DEFAULT_DECISIONS: [(&str, &str); 3] = [
    ("accept", "Allow once"),
    ("acceptForSession", "Allow for session"),
    ("decline", "Decline"),
];

fn clip(s: &str) -> String {
    s.chars().take(MAX_TEXT).collect()
}

fn spans(s: &str) -> Value {
    json!([{"text": clip(s)}])
}

/// A pending request's item in a thread projection.
fn request_item<'a>(projection: &'a Value, id: &str) -> Option<&'a Value> {
    projection["turnItems"].as_array()?.iter().find(|i| {
        i["requestId"] == id
            && matches!(
                i["type"].as_str(),
                Some("approval_request" | "user_input_request")
            )
    })
}

/// The request ids still waiting for an answer.
pub(crate) fn pending_ids(projection: &Value) -> Vec<&str> {
    projection["runtimeRequests"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|r| r["status"] == "pending")
        .filter_map(|r| r["id"].as_str())
        .collect()
}

fn decisions(item: &Value) -> Vec<(String, String)> {
    let given: Vec<(String, String)> = item["options"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(|o| {
            Some((
                o["decision"].as_str()?.to_owned(),
                o["label"].as_str()?.to_owned(),
            ))
        })
        .collect();
    if given.is_empty() {
        DEFAULT_DECISIONS
            .iter()
            .map(|(v, l)| ((*v).to_owned(), (*l).to_owned()))
            .collect()
    } else {
        given
    }
}

fn permission_dialog(id: &str, item: &Value) -> Value {
    let mut blocks = Vec::new();
    for key in ["prompt", "reason"] {
        if let Some(s) = item[key].as_str().filter(|s| !s.is_empty()) {
            blocks.push(json!({"kind": "text", "spans": spans(s)}));
        }
    }
    blocks.push(json!({"kind": "field", "field": {"name": "decision"}}));
    let options: Vec<Value> = decisions(item)
        .iter()
        .map(|(value, label)| json!({"value": value, "label": spans(label)}))
        .collect();
    json!({
        "dialogId": id,
        "kind": "permission",
        "title": clip(item["requestKind"].as_str().unwrap_or("approval")).chars().take(200).collect::<String>(),
        "submittable": true,
        "form": {
            "sections": [{"title": [], "blocks": blocks}],
            "fields": [{"kind": "choice", "name": "decision", "label": [], "required": true, "options": options}],
            "hidden": [],
        },
    })
}

fn option_value(o: &Value) -> Option<&str> {
    o["value"].as_str().or_else(|| o["label"].as_str())
}

fn question_field(q: &Value) -> Option<Value> {
    let id = q["id"].as_str()?;
    let label = q["question"]
        .as_str()
        .or_else(|| q["header"].as_str())
        .unwrap_or(id);
    let mut field = json!({"name": id, "label": spans(label), "required": q["required"] != false});
    let options = q["options"].as_array().filter(|o| !o.is_empty());
    match options {
        Some(options) if options.len() <= MAX_OPTIONS => {
            field["kind"] = json!("choice");
            field["multi"] = json!(q["multiSelect"] == true);
            field["other"] = json!(q["allowCustomAnswer"] == true);
            field["options"] = options
                .iter()
                .map(|o| {
                    let value = option_value(o)?;
                    let label = o["label"].as_str().unwrap_or(value);
                    let label = match o["description"].as_str().filter(|d| !d.is_empty()) {
                        Some(d) => json!([{"text": clip(label)}, {"text": format!(" — {}", clip(d)), "style": "em"}]),
                        None => spans(label),
                    };
                    Some(json!({"value": value, "label": label, "checked": false}))
                })
                .collect::<Option<Vec<_>>>()
                .map(Value::Array)?;
        }
        Some(_) => return None,
        None => {
            field["kind"] = json!("text");
            field["type"] = json!("text");
            field["value"] = json!(q["initialAnswer"].as_str().unwrap_or_default());
            field["placeholder"] = json!("");
        }
    }
    Some(field)
}

fn form_dialog(id: &str, item: &Value) -> Value {
    let questions = item["questions"]
        .as_array()
        .filter(|q| !q.is_empty() && q.len() <= MAX_FIELDS);
    let fields: Option<Vec<Value>> =
        questions.and_then(|q| q.iter().map(question_field).collect::<Option<_>>());
    let mut dialog = json!({
        "dialogId": id, "kind": "form", "title": "Question", "submittable": false, "cancellable": true,
    });
    match fields {
        Some(fields) => {
            let blocks: Vec<Value> = fields
                .iter()
                .map(|f| json!({"kind": "field", "field": {"name": f["name"]}}))
                .collect();
            dialog["submittable"] = json!(true);
            dialog["form"] = json!({"sections": [{"title": [], "blocks": blocks}], "fields": fields, "hidden": []});
        }
        None => dialog["unsupported"] = json!({"reason": "field", "subject": ""}),
    }
    dialog
}

/// Every pending request of the thread as a dialog.
pub(crate) fn dialogs(projection: &Value) -> Value {
    let all: Vec<Value> = pending_ids(projection)
        .into_iter()
        .filter_map(|id| {
            let item = request_item(projection, id)?;
            Some(if item["type"] == "user_input_request" {
                form_dialog(id, item)
            } else {
                permission_dialog(id, item)
            })
        })
        .collect();
    json!({"endpoint": "live", "dialogs": all, "more": false})
}

/// How a dialog answer maps onto T3's `runtime-request.respond`/dismiss.
#[derive(Debug, PartialEq)]
pub(crate) enum Reply {
    /// Fields of the `runtime-request.respond` command.
    Respond(Value),
    Dismiss,
    /// The answer cannot be sent as it is.
    Invalid,
    NotOpen,
}

/// The command a phone's `answer` (or a decline) becomes for dialog `id`.
pub(crate) fn reply(projection: &Value, id: &str, answer: Option<&Value>, submit: bool) -> Reply {
    if !pending_ids(projection).contains(&id) {
        return Reply::NotOpen;
    }
    let Some(item) = request_item(projection, id) else {
        return Reply::Invalid;
    };
    if item["type"] != "user_input_request" {
        let decision = if submit {
            let Some(d) = answer.and_then(|a| a["decision"].as_str()) else {
                return Reply::Invalid;
            };
            if !decisions(item).iter().any(|(v, _)| v == d) {
                return Reply::Invalid;
            }
            d.to_owned()
        } else {
            "cancel".to_owned()
        };
        return Reply::Respond(json!({"decision": decision}));
    }
    if !submit {
        return Reply::Dismiss;
    }
    let Some(data) = answer.and_then(Value::as_object) else {
        return Reply::Invalid;
    };
    let questions = item["questions"].as_array().cloned().unwrap_or_default();
    if data
        .keys()
        .any(|k| !questions.iter().any(|q| q["id"] == k.as_str()))
    {
        return Reply::Invalid;
    }
    let mut answers = serde_json::Map::new();
    for q in &questions {
        let Some(qid) = q["id"].as_str() else {
            continue;
        };
        let given = match data.get(qid) {
            Some(Value::String(s)) if !s.is_empty() => Some(vec![s.clone()]),
            Some(Value::Array(a)) if !a.is_empty() => a
                .iter()
                .map(|v| v.as_str().map(str::to_owned))
                .collect::<Option<Vec<_>>>(),
            Some(Value::Null | Value::String(_) | Value::Array(_)) | None => None,
            Some(_) => return Reply::Invalid,
        };
        let Some(given) = given else {
            if q["required"] != false {
                return Reply::Invalid;
            }
            continue;
        };
        let options = q["options"].as_array().filter(|o| !o.is_empty());
        let multi = q["multiSelect"] == true;
        if (!multi && given.len() > 1)
            || options.is_some_and(|o| {
                q["allowCustomAnswer"] != true
                    && given
                        .iter()
                        .any(|g| !o.iter().any(|o| option_value(o) == Some(g)))
            })
        {
            return Reply::Invalid;
        }
        let value = if multi { json!(given) } else { json!(given[0]) };
        answers.insert(qid.to_owned(), value);
    }
    Reply::Respond(json!({"answers": answers}))
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    fn wrap(position: u64, item: Value) -> Value {
        let mut item = item;
        item["ordinal"] = json!(1_000_000 + position);
        json!({"position": position, "visibility": "local", "item": item})
    }

    fn body(items: Vec<Value>) -> Value {
        json!({"threadId": "t", "title": "T", "items": items})
    }

    fn entries(body: &Value) -> Vec<Entry> {
        let items = items(body);
        (0..items.len())
            .filter_map(|i| entry(items[i], i))
            .collect()
    }

    #[test]
    fn live_t3_transcript_shapes_become_entries() {
        let b = body(vec![
            wrap(
                0,
                json!({"id": "turn-item:message:m-11", "type": "user_message", "text": "say hi", "inputIntent": "turn_start", "startedAt": "2026-12-16T09:37:29.807Z", "updatedAt": "2026-12-16T09:37:29.807Z"}),
            ),
            wrap(
                1,
                json!({"id": "n1", "type": "system_notice", "message": "MCP client failed"}),
            ),
            wrap(
                2,
                json!({"id": "e1", "type": "error", "status": "failed", "failure": {"class": "provider_error", "message": "model not supported", "code": "x", "retryable": null}}),
            ),
        ]);
        let e = entries(&b);
        assert_eq!(e.len(), 3);
        assert_eq!(e[0].role.as_deref(), Some("user"));
        assert_eq!(e[0].id.as_deref(), Some("turn-item:message:m-11"));
        assert_eq!(e[0].timestamp, Some(1_797_413_849_807));
        assert!(matches!(&e[0].blocks[0], Block::Text { text, .. } if text == "say hi"));
        assert_eq!(e[1].role.as_deref(), Some("system"));
        assert!(
            matches!(&e[2].blocks[0], Block::Marker { marker: Marker::Failed, text, .. } if text == "model not supported")
        );
    }

    #[test]
    fn items_read_in_run_order_whatever_the_array_order() {
        let b = body(vec![
            wrap(
                1,
                json!({"id": "b", "type": "assistant_message", "text": "second"}),
            ),
            wrap(
                0,
                json!({"id": "a", "type": "user_message", "text": "first"}),
            ),
        ]);
        let e = entries(&b);
        assert_eq!(e[0].id.as_deref(), Some("a"));
        assert_eq!(e[1].id.as_deref(), Some("b"));
        assert_eq!((e[1].offset, e[1].end), (1, 2));
    }

    #[test]
    fn tools_thinking_steers_and_answers_map_to_blocks() {
        let b = body(vec![
            wrap(
                0,
                json!({"id": "u", "type": "user_message", "text": "go", "inputIntent": "steer"}),
            ),
            wrap(1, json!({"id": "r", "type": "reasoning", "text": "hmm"})),
            wrap(
                2,
                json!({"id": "c", "type": "command_execution", "status": "completed", "input": "ls", "output": "a\nb", "exitCode": 2}),
            ),
            wrap(
                3,
                json!({"id": "c2", "type": "command_execution", "status": "running", "input": "sleep 9"}),
            ),
            wrap(
                4,
                json!({"id": "d", "type": "dynamic_tool", "toolName": "mcp_x", "status": "completed", "input": {"q": 1}, "output": "ok"}),
            ),
            wrap(
                5,
                json!({"id": "q", "type": "user_input_request", "requestId": "req", "questions": [{"id": "k", "question": "Which?", "options": [{"label": "A", "description": "a"}, {"label": "B"}]}], "questionAnswer": {"requestId": "req", "answers": {"k": "B"}}}),
            ),
            wrap(
                6,
                json!({"id": "plan", "type": "todo_list", "steps": [{"id": "1", "text": "do", "status": "pending"}]}),
            ),
            wrap(7, json!({"id": "cp", "type": "checkpoint"})),
            wrap(
                8,
                json!({"id": "empty", "type": "assistant_message", "text": ""}),
            ),
        ]);
        let e = entries(&b);
        assert_eq!(e.len(), 7);
        assert_eq!(e[0].steer, Some(Steer::Steering));
        assert!(matches!(&e[1].blocks[0], Block::Thinking { text, .. } if text == "hmm"));
        assert!(
            matches!(&e[2].blocks[0], Block::ToolCall { name, args, .. } if name == "command" && args == "ls")
        );
        assert!(
            matches!(&e[2].blocks[1], Block::ToolResult { is_error: true, exit_code: Some(2), text, .. } if text == "a\nb")
        );
        assert_eq!(e[3].blocks.len(), 1, "a running command has no result yet");
        assert!(
            matches!(&e[4].blocks[0], Block::ToolCall { name, args, .. } if name == "mcp_x" && args == r#"{"q":1}"#)
        );
        let Block::ToolResult { answers, .. } = &e[5].blocks[1] else {
            panic!()
        };
        assert_eq!(answers[0].answer, "B");
        assert_eq!(answers[0].question, "Which?");
        assert_eq!(
            answers[0]
                .options
                .iter()
                .map(|o| o.selected)
                .collect::<Vec<_>>(),
            [false, true]
        );
        assert!(
            matches!(&e[6].blocks[0], Block::Marker { marker: Marker::ToDo, text, .. } if text == "do")
        );
        // Skipped items keep their place in the offsets.
        assert_eq!(e[6].offset, 6);
    }

    #[test]
    fn page_contract_matches_the_app() {
        let b = body((0..250).map(|i| wrap(i, json!({"id": format!("m{i}"), "type": "assistant_message", "text": format!("t{i}")}))).collect());
        let it = items(&b);
        let tail = page(&it, Read::Tail, None);
        assert_eq!(tail["outcome"], "ok");
        assert_eq!(
            (
                tail["size"].as_u64(),
                tail["start"].as_u64(),
                tail["end"].as_u64()
            ),
            (Some(250), Some(150), Some(250))
        );
        assert_eq!(tail["has_older"], true);
        assert_eq!(tail["reset"], true);
        assert_eq!(tail["entries"].as_array().unwrap().len(), 100);
        assert_eq!(tail["entries"][0]["offset"], 150);
        assert_eq!(tail["identity"], Value::Null);
        let after = page(&it, Read::After { offset: 240 }, None);
        assert_eq!(
            (after["start"].as_u64(), after["reset"].clone()),
            (Some(240), json!(false))
        );
        assert_eq!(after["entries"].as_array().unwrap().len(), 10);
        assert_eq!(page(&it, Read::After { offset: 999 }, None)["reset"], true);
        let before = page(&it, Read::Before { offset: 150 }, None);
        assert_eq!(
            (
                before["start"].as_u64(),
                before["end"].as_u64(),
                before["has_older"].clone()
            ),
            (Some(50), Some(150), json!(true))
        );
        let all = page(&items(&body(vec![])), Read::Tail, None);
        assert_eq!(
            (
                all["size"].clone(),
                all["has_older"].clone(),
                all["entries"].clone()
            ),
            (json!(0), json!(false), json!([]))
        );
    }

    fn projection() -> Value {
        json!({
            "runtimeRequests": [
                {"id": "ap", "status": "pending", "kind": "command"},
                {"id": "q1", "status": "pending", "kind": "user_input"},
                {"id": "old", "status": "resolved", "kind": "command"},
            ],
            "turnItems": [
                {"type": "approval_request", "requestId": "ap", "requestKind": "command", "prompt": "Run rm -rf?", "options": [{"decision": "accept", "label": "Yes"}, {"decision": "decline", "label": "No"}]},
                {"type": "user_input_request", "requestId": "q1", "questions": [
                    {"id": "pick", "question": "Pick", "options": [{"label": "A"}, {"label": "B", "value": "bee"}], "multiSelect": false},
                    {"id": "many", "question": "Many", "options": [{"label": "X"}, {"label": "Y"}], "multiSelect": true, "required": false},
                    {"id": "free", "question": "Say", "required": false},
                ]},
            ],
        })
    }

    #[test]
    fn pending_requests_are_dialogs() {
        let d = dialogs(&projection());
        let list = d["dialogs"].as_array().unwrap();
        assert_eq!(list.len(), 2);
        assert_eq!(list[0]["kind"], "permission");
        assert_eq!(list[0]["dialogId"], "ap");
        assert_eq!(
            list[0]["form"]["fields"][0]["options"][0]["value"],
            "accept"
        );
        assert_eq!(list[1]["kind"], "form");
        assert_eq!(list[1]["submittable"], true);
        let fields = list[1]["form"]["fields"].as_array().unwrap();
        assert_eq!(fields[0]["kind"], "choice");
        assert_eq!(fields[0]["options"][1]["value"], "bee");
        assert_eq!(fields[1]["multi"], true);
        assert_eq!(fields[2]["kind"], "text");
        assert_eq!(fields[2]["required"], false);
    }

    #[test]
    fn answers_map_to_runtime_request_respond() {
        let p = projection();
        assert_eq!(
            reply(&p, "ap", Some(&json!({"decision": "decline"})), true),
            Reply::Respond(json!({"decision": "decline"}))
        );
        assert_eq!(
            reply(&p, "ap", Some(&json!({"decision": "acceptAlways"})), true),
            Reply::Invalid
        );
        assert_eq!(
            reply(&p, "ap", None, false),
            Reply::Respond(json!({"decision": "cancel"}))
        );
        assert_eq!(reply(&p, "old", None, false), Reply::NotOpen);
        assert_eq!(reply(&p, "q1", None, false), Reply::Dismiss);
        let ok = reply(
            &p,
            "q1",
            Some(&json!({"pick": "bee", "many": ["X", "Y"], "free": ""})),
            true,
        );
        assert_eq!(
            ok,
            Reply::Respond(json!({"answers": {"pick": "bee", "many": ["X", "Y"]}}))
        );
        // A required question must be answered, with one of its options.
        assert_eq!(
            reply(&p, "q1", Some(&json!({"many": ["X"]})), true),
            Reply::Invalid
        );
        assert_eq!(
            reply(&p, "q1", Some(&json!({"pick": "nope"})), true),
            Reply::Invalid
        );
        assert_eq!(
            reply(&p, "q1", Some(&json!({"pick": "A", "many": "X"})), true),
            Reply::Respond(json!({"answers": {"pick": "A", "many": ["X"]}}))
        );
        assert_eq!(
            reply(&p, "q1", Some(&json!({"pick": "A", "stray": "x"})), true),
            Reply::Invalid
        );
    }
}
