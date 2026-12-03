//! OMP's current todo list: the newest `todo_hud_state` entry's fingerprint
//! (a JSON string of `[{name, tasks:[{content,status}]}]`), or the newest
//! `todo` tool result's `details.phases` when that is newer. Display only.

use super::subagents::clean;
use serde::Serialize;
use serde_json::Value;

const MAX_PHASES: usize = 16;
const MAX_TASKS: usize = 64;
const NAME_LIMIT: usize = 200;
const TASK_LIMIT: usize = 400;

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Phase {
    pub name: String,
    pub tasks: Vec<Task>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Task {
    pub content: String,
    /// `pending`, `in_progress`, `completed` or `abandoned`; anything else reads as `pending`.
    pub status: &'static str,
}

/// The list in the newest todo-carrying line of `lines`; `None` when no line has one.
pub(super) fn latest(lines: &[u8]) -> Option<Vec<Phase>> {
    lines.rsplit(|&byte| byte == b'\n').find_map(|line| {
        let hud = contains(line, b"todo_hud_state");
        let tool = contains(line, b"\"todo\"") && contains(line, b"\"phases\"");
        if !hud && !tool {
            return None;
        }
        let value: Value = serde_json::from_slice(line).ok()?;
        if hud {
            if value["customType"] != "todo_hud_state" {
                return None;
            }
            let fingerprint: Value =
                serde_json::from_str(value["data"]["fingerprint"].as_str()?).ok()?;
            return Some(phases(&fingerprint));
        }
        let message = &value["message"];
        if message["role"] != "toolResult" || message["toolName"] != "todo" {
            return None;
        }
        Some(phases(&message["details"]["phases"]))
    })
}

fn contains(haystack: &[u8], needle: &[u8]) -> bool {
    haystack
        .windows(needle.len())
        .any(|window| window == needle)
}

fn phases(value: &Value) -> Vec<Phase> {
    value
        .as_array()
        .into_iter()
        .flatten()
        .take(MAX_PHASES)
        .map(|phase| Phase {
            name: clean(phase["name"].as_str().unwrap_or(""), NAME_LIMIT).unwrap_or_default(),
            tasks: phase["tasks"]
                .as_array()
                .into_iter()
                .flatten()
                .take(MAX_TASKS)
                .filter_map(|task| {
                    Some(Task {
                        content: clean(task["content"].as_str()?, TASK_LIMIT)?,
                        status: match task["status"].as_str() {
                            Some("in_progress") => "in_progress",
                            Some("completed") => "completed",
                            Some("abandoned") => "abandoned",
                            _ => "pending",
                        },
                    })
                })
                .collect(),
        })
        .collect()
}

#[cfg(test)]
#[allow(clippy::expect_used)]
mod tests {
    use super::*;

    const HUD: &str = r#"{"type":"custom","customType":"todo_hud_state","data":{"sourceEntryId":"a","fingerprint":"[{\"name\":\"P1\",\"tasks\":[{\"content\":\"one\",\"status\":\"completed\"},{\"content\":\"two\",\"status\":\"in_progress\"},{\"content\":\"odd\",\"status\":\"weird\"}]}]"}}"#;
    const TOOL: &str = r#"{"type":"message","message":{"role":"toolResult","toolName":"todo","content":[],"details":{"op":"done","phases":[{"name":"P2","tasks":[{"content":"x","status":"pending"}]}]}}}"#;

    #[test]
    fn reads_hud_fingerprint() {
        let got = latest(format!("{{}}\n{HUD}\n").as_bytes()).expect("todo list");
        assert_eq!(got.len(), 1);
        assert_eq!(got[0].name, "P1");
        let statuses: Vec<_> = got[0].tasks.iter().map(|t| t.status).collect();
        assert_eq!(statuses, ["completed", "in_progress", "pending"]);
    }

    #[test]
    fn newest_line_wins_and_tool_result_is_a_source() {
        let got = latest(format!("{HUD}\n{TOOL}\n").as_bytes()).expect("todo list");
        assert_eq!(got[0].name, "P2");
        let got = latest(format!("{TOOL}\n{HUD}\n").as_bytes()).expect("todo list");
        assert_eq!(got[0].name, "P1");
        assert!(latest(b"{\"type\":\"message\"}\n").is_none());
    }

    #[test]
    fn bounds_phases_and_tasks() {
        let tasks: Vec<_> = (0..100)
            .map(|i| serde_json::json!({"content": format!("t{i}"), "status": "pending"}))
            .collect();
        let phases: Vec<_> = (0..40)
            .map(|i| serde_json::json!({"name": format!("p{i}"), "tasks": tasks}))
            .collect();
        let line = serde_json::json!({"type":"message","message":{"role":"toolResult","toolName":"todo","details":{"phases":phases}}});
        let got = latest(format!("{line}\n").as_bytes()).expect("todo list");
        assert_eq!(got.len(), MAX_PHASES);
        assert_eq!(got[0].tasks.len(), MAX_TASKS);
    }
}
