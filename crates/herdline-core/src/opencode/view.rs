//! Maps OpenCode v2 sessions + active statuses into Herdline's [`ShellView`]
//! JSON, with phone-local focus and OpenCode's capability map.

use serde_json::{Map, Value, json};
use std::collections::{BTreeMap, HashSet};

const UNSUPPORTED: &str = "unsupported_backend";

/// One top-level OpenCode session projected into a tab + pane.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct SessionItem {
    pub(crate) id: String,
    pub(crate) title: String,
    pub(crate) directory: String,
    pub(crate) status: String,
    pub(crate) updated_ms: u64,
}

/// Phone-local focus for OpenCode sessions.
#[derive(Debug, Default, Clone)]
pub(crate) struct Focus {
    pub(crate) pane: Option<String>,
}

/// OpenCode's capability map for `UiEvent::Connected`.
pub(crate) fn capabilities() -> Value {
    json!({
        "terminal.view": UNSUPPORTED,
        "terminal.input": UNSUPPORTED,
        "terminal.resize": UNSUPPORTED,
        "terminal.paste": UNSUPPORTED,
        "pane.split": UNSUPPORTED,
        "pane.close": UNSUPPORTED,
        "pane.zoom": UNSUPPORTED,
        "pane.rename": UNSUPPORTED,
        "pane.focus": Value::Null,
        "tab.create": Value::Null,
        "tab.close": Value::Null,
        "tab.rename": Value::Null,
        "workspace.create": UNSUPPORTED,
        "workspace.rename": UNSUPPORTED,
        "workspace.close": UNSUPPORTED,
        "agent.start": UNSUPPORTED,
        "chat.transcript": Value::Null,
        "chat.send": Value::Null,
        "chat.steer": Value::Null,
        "chat.attachments": Value::Null,
        "notifications": Value::Null,
        "herdr.setup": "core_managed",
    })
}

/// Extract top-level sessions from `GET /api/session` + `GET /api/session/active`.
pub(crate) fn parse_sessions(sessions_json: &Value, active_json: &Value) -> Vec<SessionItem> {
    let active_map = active_json
        .get("data")
        .and_then(Value::as_object)
        .or_else(|| active_json.as_object());
    let list = sessions_json
        .get("data")
        .and_then(Value::as_array)
        .or_else(|| sessions_json.as_array());
    let Some(list) = list else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for item in list {
        if item
            .get("parentID")
            .and_then(Value::as_str)
            .is_some_and(|p| !p.is_empty())
        {
            continue;
        }
        let Some(id) = item
            .get("id")
            .and_then(Value::as_str)
            .filter(|s| !s.is_empty())
        else {
            continue;
        };
        let title = item
            .get("title")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("OpenCode")
            .to_owned();
        let directory = item
            .pointer("/location/directory")
            .and_then(Value::as_str)
            .or_else(|| item.get("directory").and_then(Value::as_str))
            .unwrap_or("")
            .to_owned();
        let updated_ms = item
            .pointer("/time/updated")
            .and_then(Value::as_u64)
            .or_else(|| item.get("updated").and_then(Value::as_u64))
            .unwrap_or(0);
        let status = match active_map.and_then(|m| m.get(id)) {
            Some(entry) => match entry.get("type").and_then(Value::as_str) {
                Some("permission" | "form" | "blocked") => "blocked",
                _ => "working",
            },
            None => "idle",
        }
        .to_owned();
        out.push(SessionItem {
            id: id.to_owned(),
            title,
            directory,
            status,
            updated_ms,
        });
    }
    out.sort_by(|a, b| {
        b.updated_ms
            .cmp(&a.updated_ms)
            .then_with(|| a.id.cmp(&b.id))
    });
    out
}

/// Build Herdline's `ShellView` JSON from `sessions` and phone-local `focus`.
pub(crate) fn render(boot: &str, sessions: &[SessionItem], focus: &mut Focus) -> String {
    let ids: HashSet<&str> = sessions.iter().map(|s| s.id.as_str()).collect();
    if focus.pane.as_deref().is_none_or(|p| !ids.contains(p)) {
        focus.pane = sessions.first().map(|s| s.id.clone());
    }
    let focused_pane = focus.pane.clone();

    let mut by_dir: BTreeMap<String, Vec<&SessionItem>> = BTreeMap::new();
    for s in sessions {
        let key = if s.directory.is_empty() {
            "default".to_owned()
        } else {
            s.directory.clone()
        };
        by_dir.entry(key).or_default().push(s);
    }

    let mut workspaces = Vec::new();
    let mut tabs = Vec::new();
    let mut panes = Vec::new();
    let mut agents = Vec::new();
    let mut focused_workspace = None;
    let mut focused_tab = None;

    for (w_idx, (dir, items)) in by_dir.into_iter().enumerate() {
        let ws_id = format!("ws:{dir}");
        let label = dir
            .rsplit('/')
            .find(|part| !part.is_empty())
            .unwrap_or("OpenCode")
            .to_owned();
        let mut ws_tabs = Vec::new();
        for (t_idx, s) in items.iter().enumerate() {
            let is_focused = focused_pane.as_deref() == Some(s.id.as_str());
            if is_focused {
                focused_workspace = Some(ws_id.clone());
                focused_tab = Some(s.id.clone());
            }
            ws_tabs.push(s.id.clone());
            tabs.push(json!({
                "id": s.id,
                "workspace_id": ws_id,
                "number": t_idx + 1,
                "title": s.title,
                "focused_pane_id": s.id,
                "pane_ids": [s.id],
                "zoomed": false,
            }));
            panes.push(json!({
                "id": s.id,
                "tab_id": s.id,
                "workspace_id": ws_id,
                "title": s.title,
                "cwd": s.directory,
                "kind": "chat",
                "agent": "opencode",
                "status": s.status,
                "chat": Value::Null,
                "unsupported": Value::Null,
            }));
            agents.push(json!({
                "pane_id": s.id,
                "tab_id": s.id,
                "workspace_id": ws_id,
                "agent": "opencode",
                "title": s.title,
                "status": s.status,
                "cwd": s.directory,
            }));
        }
        workspaces.push(json!({
            "id": ws_id,
            "number": w_idx + 1,
            "label": label,
            "worktree": if dir == "default" { Value::Null } else { Value::String(dir) },
            "tab_ids": ws_tabs,
            "focused_tab_id": items.first().map(|s| s.id.as_str()),
        }));
    }

    let mut view = Map::new();
    view.insert("boot".into(), json!(boot));
    view.insert("workspaces".into(), Value::Array(workspaces));
    view.insert("tabs".into(), Value::Array(tabs));
    view.insert("panes".into(), Value::Array(panes));
    view.insert("agents".into(), Value::Array(agents));
    view.insert("focused_workspace_id".into(), json!(focused_workspace));
    view.insert("focused_tab_id".into(), json!(focused_tab));
    view.insert("focused_pane_id".into(), json!(focused_pane));
    Value::Object(view).to_string()
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    #[test]
    fn groups_top_level_sessions_by_directory_and_skips_children() {
        let sessions = json!({
            "data": [
                {"id": "ses_1", "title": "Main", "location": {"directory": "/work/a"}, "time": {"updated": 100}},
                {"id": "ses_child", "parentID": "ses_1", "title": "Sub", "location": {"directory": "/work/a"}, "time": {"updated": 200}},
                {"id": "ses_2", "title": "Second", "location": {"directory": "/work/b"}, "time": {"updated": 150}},
            ]
        });
        let active = json!({"data": {"ses_2": {"type": "running"}}});
        let items = parse_sessions(&sessions, &active);
        assert_eq!(items.len(), 2);
        assert_eq!(items[0].id, "ses_2");
        assert_eq!(items[0].status, "working");
        assert_eq!(items[1].id, "ses_1");
        assert_eq!(items[1].status, "idle");

        let mut focus = Focus::default();
        let raw = render("oc-42", &items, &mut focus);
        let v: Value = serde_json::from_str(&raw).unwrap();
        assert_eq!(v["focused_pane_id"], "ses_2");
        assert_eq!(v["workspaces"].as_array().unwrap().len(), 2);
        assert_eq!(v["panes"].as_array().unwrap().len(), 2);
    }

    #[test]
    fn capabilities_mark_terminal_unsupported_and_chat_supported() {
        let caps = capabilities();
        assert_eq!(caps["terminal.view"], "unsupported_backend");
        assert_eq!(caps["chat.transcript"], Value::Null);
        assert_eq!(caps["chat.send"], Value::Null);
        assert_eq!(caps["tab.create"], Value::Null);
    }
}
