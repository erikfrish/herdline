//! Maps OpenCode v2 sessions + active statuses into Herdline's [`ShellView`]
//! JSON, with phone-local focus and OpenCode's capability map.

use serde_json::{Map, Value, json};
use std::collections::{BTreeMap, HashSet};

const UNSUPPORTED: &str = "unsupported_backend";

/// One top-level OpenCode session projected into a tab + pane.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct SessionItem {
    pub(crate) id: String,
    pub(crate) project_id: String,
    pub(crate) title: String,
    pub(crate) directory: String,
    pub(crate) status: String,
    pub(crate) updated_ms: u64,
    pub(crate) archived: bool,
    pub(crate) archived_ms: u64,
}

/// Project metadata from `GET /api/project` (`icon.{override,color,url}`, `name`).
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub(crate) struct ProjectMeta {
    pub(crate) name: Option<String>,
    pub(crate) color: Option<String>,
    /// Data URI (`data:image/...`) or built-in marker when `override`/`url` is an inline image.
    pub(crate) icon: Option<String>,
}

const MAX_INLINE_ICON_BYTES: usize = 64 * 1024;

/// Parse `GET /api/project` into lookup maps keyed by project id and normalized directory.
pub(crate) fn parse_projects(
    projects_json: &Value,
) -> (BTreeMap<String, ProjectMeta>, BTreeMap<String, ProjectMeta>) {
    let mut by_id = BTreeMap::new();
    let mut by_dir = BTreeMap::new();
    let list = projects_json
        .get("data")
        .and_then(Value::as_array)
        .or_else(|| projects_json.as_array());
    let Some(list) = list else {
        return (by_id, by_dir);
    };
    for item in list {
        let icon_obj = item.get("icon").and_then(Value::as_object);
        let override_src = icon_obj
            .and_then(|o| o.get("override"))
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty());
        let color = icon_obj
            .and_then(|o| o.get("color"))
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_owned);
        let url_src = icon_obj
            .and_then(|o| o.get("url"))
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty());
        // Precedence matching opencode-android ProjectMark.avatarSource:
        // 1. override, 2. color tile (suppresses url), 3. url. Only inline data:image/ URIs are forwarded.
        let chosen = override_src.or_else(|| if color.is_some() { None } else { url_src });
        let icon = chosen
            .filter(|s| {
                s.len() <= MAX_INLINE_ICON_BYTES
                    && s.to_ascii_lowercase().starts_with("data:image/")
            })
            .map(str::to_owned);
        let name = item
            .get("name")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_owned);
        if name.is_none() && color.is_none() && icon.is_none() {
            continue;
        }
        let meta = ProjectMeta { name, color, icon };
        if let Some(id) = item
            .get("id")
            .and_then(Value::as_str)
            .filter(|s| !s.is_empty() && *s != "global")
        {
            by_id.entry(id.to_owned()).or_insert_with(|| meta.clone());
        }
        for key in ["directory", "worktree"] {
            if let Some(dir) = item
                .get(key)
                .and_then(Value::as_str)
                .map(|s| s.trim_end_matches('/'))
                .filter(|s| !s.is_empty())
            {
                by_dir.entry(dir.to_owned()).or_insert_with(|| meta.clone());
            }
        }
    }
    (by_id, by_dir)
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
        "tab.unarchive": Value::Null,
        "tab.rename": Value::Null,
        "tab.fork": Value::Null,
        "tab.delete": Value::Null,
        "workspace.create": UNSUPPORTED,
        "workspace.rename": Value::Null,
        "workspace.color": Value::Null,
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

/// Extract top-level sessions from `GET /api/session` + `GET /api/session/active`
/// + the set of session IDs currently waiting on a pending form or permission.
pub(crate) fn parse_sessions(
    sessions_json: &Value,
    active_json: &Value,
    blocked_ids: &HashSet<String>,
) -> Vec<SessionItem> {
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
        let project_id = item
            .get("projectID")
            .and_then(Value::as_str)
            .or_else(|| item.pointer("/location/projectID").and_then(Value::as_str))
            .unwrap_or("")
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
        let archived_ms = item
            .pointer("/time/archived")
            .and_then(Value::as_u64)
            .unwrap_or(updated_ms);
        let status = if blocked_ids.contains(id) {
            "blocked"
        } else {
            match active_map.and_then(|m| m.get(id)) {
                Some(entry) => match entry.get("type").and_then(Value::as_str) {
                    Some("permission" | "form" | "blocked") => "blocked",
                    _ => "working",
                },
                None => "idle",
            }
        }
        .to_owned();
        out.push(SessionItem {
            id: id.to_owned(),
            project_id,
            title,
            directory,
            status,
            updated_ms,
            archived: false,
            archived_ms,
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
pub(crate) fn render(
    boot: &str,
    sessions: &[SessionItem],
    archived: &[SessionItem],
    projects_by_id: &BTreeMap<String, ProjectMeta>,
    projects_by_dir: &BTreeMap<String, ProjectMeta>,
    focus: &mut Focus,
) -> String {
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
        let norm_dir = dir.trim_end_matches('/');
        let meta = items
            .iter()
            .find_map(|s| {
                (!s.project_id.is_empty() && s.project_id != "global")
                    .then(|| projects_by_id.get(&s.project_id))
                    .flatten()
            })
            .or_else(|| projects_by_dir.get(norm_dir));
        let label = meta.and_then(|m| m.name.clone()).unwrap_or_else(|| {
            dir.rsplit('/')
                .find(|part| !part.is_empty())
                .unwrap_or("OpenCode")
                .to_owned()
        });
        let mut ws_focused = false;
        let mut ws_active_tab: Option<String> = None;
        let mut ws_status = "idle";
        for (t_idx, s) in items.iter().enumerate() {
            let is_focused = focused_pane.as_deref() == Some(s.id.as_str());
            if is_focused {
                ws_focused = true;
                ws_active_tab = Some(s.id.clone());
                focused_workspace = Some(ws_id.clone());
                focused_tab = Some(s.id.clone());
            }
            ws_status = match (ws_status, s.status.as_str()) {
                ("blocked", _) | (_, "blocked") => "blocked",
                ("working", _) | (_, "working") => "working",
                _ => "idle",
            };
            tabs.push(json!({
                "id": s.id,
                "workspace": ws_id,
                "number": t_idx + 1,
                "label": s.title,
                "custom": true,
                "zoomed": false,
                "focused": is_focused,
                "status": s.status,
                "updated_ms": s.updated_ms,
            }));
            panes.push(json!({
                "id": s.id,
                "workspace": ws_id,
                "tab": s.id,
                "label": s.title,
                "cwd": if s.directory.is_empty() { Value::Null } else { json!(s.directory) },
                "focused": is_focused,
                "kind": "chat",
                "chat": Value::Null,
                "unsupported": Value::Null,
            }));
            agents.push(json!({
                "pane": s.id,
                "workspace": ws_id,
                "tab": s.id,
                "name": s.title,
                "agent": "opencode",
                "title": s.title,
                "status": s.status,
                "state_seq": s.updated_ms,
                "focused": is_focused,
            }));
        }
        let active_tab = ws_active_tab
            .or_else(|| items.first().map(|s| s.id.clone()))
            .unwrap_or_default();
        workspaces.push(json!({
            "id": ws_id,
            "number": w_idx + 1,
            "label": label,
            "branch": Value::Null,
            "ahead": Value::Null,
            "behind": Value::Null,
            "worktree": if dir == "default" { Value::Null } else { Value::String(dir) },
            "linked_worktree": false,
            "active_tab": active_tab,
            "focused": ws_focused,
            "status": ws_status,
            "color": meta.and_then(|m| m.color.clone()),
            "icon": meta.and_then(|m| m.icon.clone()),
        }));
    }

    let mut view = Map::new();
    view.insert("revision".into(), json!(0));
    view.insert("boot".into(), json!(boot));
    view.insert("focused_workspace".into(), json!(focused_workspace));
    view.insert("focused_tab".into(), json!(focused_tab));
    view.insert("focused_pane".into(), json!(focused_pane));
    view.insert("update_available".into(), Value::Null);
    view.insert("workspaces".into(), Value::Array(workspaces));
    view.insert("tabs".into(), Value::Array(tabs));
    view.insert("panes".into(), Value::Array(panes));
    view.insert("agents".into(), Value::Array(agents));
    let archived: Vec<Value> = archived
        .iter()
        .map(|s| {
            let dir = s.directory.trim_end_matches('/');
            let meta = (!s.project_id.is_empty() && s.project_id != "global")
                .then(|| projects_by_id.get(&s.project_id))
                .flatten()
                .or_else(|| projects_by_dir.get(dir));
            let ws = if s.directory.is_empty() {
                "default"
            } else {
                &s.directory
            };
            let label = meta.and_then(|m| m.name.clone()).unwrap_or_else(|| {
                ws.rsplit('/')
                    .find(|part| !part.is_empty())
                    .unwrap_or("OpenCode")
                    .to_owned()
            });
            json!({
                "id": s.id,
                "workspace": format!("ws:{ws}"),
                "workspace_label": label,
                "title": s.title,
                "updated_ms": s.updated_ms,
                "archived_ms": s.archived_ms,
                "color": meta.and_then(|m| m.color.clone()),
                "icon": meta.and_then(|m| m.icon.clone()),
            })
        })
        .collect();
    view.insert("archived".into(), Value::Array(archived));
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
        let items = parse_sessions(&sessions, &active, &HashSet::new());
        assert_eq!(items.len(), 2);
        assert_eq!(items[0].id, "ses_2");
        assert_eq!(items[0].status, "working");
        assert_eq!(items[1].id, "ses_1");
        assert_eq!(items[1].status, "idle");
        let blocked_active =
            json!({"data": {"ses_1": {"type": "permission"}, "ses_2": {"type": "running"}}});
        let blocked_items = parse_sessions(&sessions, &blocked_active, &HashSet::new());
        let mut focus_b = Focus::default();
        let raw_b = render(
            "oc-42",
            &blocked_items,
            &[],
            &BTreeMap::new(),
            &BTreeMap::new(),
            &mut focus_b,
        );
        let vb: Value = serde_json::from_str(&raw_b).unwrap();
        let ws_a = vb["workspaces"]
            .as_array()
            .unwrap()
            .iter()
            .find(|w| w["id"] == "ws:/work/a")
            .unwrap();
        assert_eq!(ws_a["status"], "blocked");

        let mut focus = Focus::default();
        let projects = json!([
            {
                "id": "proj_a",
                "worktree": "/work/a",
                "icon": {"url": "data:image/svg+xml;base64,PHN2Zz48L3N2Zz4="}
            },
            {
                "id": "proj_b",
                "worktree": "/work/b",
                "icon": {"color": "cyan", "url": "data:image/svg+xml;base64,PHN2Zz48L3N2Zz4="}
            }
        ]);
        let (by_id, by_dir) = parse_projects(&projects);
        let raw = render("oc-42", &items, &[], &by_id, &by_dir, &mut focus);
        let v: Value = serde_json::from_str(&raw).unwrap();
        assert_eq!(v["focused_pane"], "ses_2");
        assert_eq!(v["focused_tab"], "ses_2");
        assert_eq!(v["focused_workspace"], "ws:/work/b");
        assert_eq!(v["workspaces"][0]["active_tab"], "ses_1");
        assert_eq!(v["tabs"][0]["workspace"], "ws:/work/a");
        assert_eq!(v["tabs"][0]["label"], "Main");
        assert_eq!(v["panes"][0]["tab"], "ses_1");
        assert_eq!(v["agents"][0]["pane"], "ses_1");
        assert_eq!(v["workspaces"].as_array().unwrap().len(), 2);
        assert_eq!(
            v["workspaces"][0]["icon"],
            "data:image/svg+xml;base64,PHN2Zz48L3N2Zz4="
        );
        assert_eq!(v["workspaces"][0]["color"], Value::Null);
        assert_eq!(v["workspaces"][1]["color"], "cyan");
        assert_eq!(v["workspaces"][1]["icon"], Value::Null);
        assert_eq!(v["panes"].as_array().unwrap().len(), 2);
        assert_eq!(v["tabs"][0]["updated_ms"], 100);
        assert_eq!(v["archived"], json!([]));
    }

    #[test]
    fn archived_sessions_stay_out_of_active_tabs() {
        let active = parse_sessions(
            &json!([{"id": "ses_1", "projectID": "p", "location": {"directory": "/w"}, "time": {"updated": 5}}]),
            &json!({}),
            &HashSet::new(),
        );
        let mut gone = parse_sessions(
            &json!([
                {"id": "ses_old", "title": "Old", "projectID": "p", "location": {"directory": "/w"}, "time": {"updated": 3, "archived": 9}},
                {"id": "ses_nt", "location": {"directory": "/w"}, "time": {"updated": 4}},
            ]),
            &json!({}),
            &HashSet::new(),
        );
        for s in &mut gone {
            s.archived = true;
        }
        assert_eq!(
            gone.iter().find(|s| s.id == "ses_old").unwrap().archived_ms,
            9
        );
        assert_eq!(
            gone.iter().find(|s| s.id == "ses_nt").unwrap().archived_ms,
            4
        );
        let (by_id, by_dir) = parse_projects(&json!([
            {"id": "p", "worktree": "/w", "name": "Proj", "icon": {"color": "cyan"}}
        ]));
        let raw = render("b", &active, &gone, &by_id, &by_dir, &mut Focus::default());
        let v: Value = serde_json::from_str(&raw).unwrap();
        assert_eq!(v["tabs"].as_array().unwrap().len(), 1);
        let arch = v["archived"].as_array().unwrap();
        assert_eq!(arch.len(), 2);
        let old = arch.iter().find(|a| a["id"] == "ses_old").unwrap();
        assert_eq!(old["color"], "cyan");
        assert_eq!(old["workspace_label"], "Proj");
        assert_eq!(old["archived_ms"], 9);
    }

    #[test]
    fn pending_form_or_permission_marks_running_session_blocked() {
        let sessions = json!([
            {"id": "ses_1", "title": "Ask", "location": {"directory": "/work/a"}, "time": {"updated": 200}},
            {"id": "ses_2", "title": "Run", "location": {"directory": "/work/a"}, "time": {"updated": 100}},
        ]);
        // OpenCode v2.5 /api/session/active reports only {"type":"running"} even while a question form waits.
        let active = json!({"data": {"ses_1": {"type": "running"}, "ses_2": {"type": "running"}}});
        let blocked: HashSet<String> = ["ses_1".to_owned()].into_iter().collect();
        let items = parse_sessions(&sessions, &active, &blocked);
        assert_eq!(items[0].status, "blocked");
        assert_eq!(items[1].status, "working");
    }

    #[test]
    fn capabilities_mark_terminal_unsupported_and_chat_supported() {
        let caps = capabilities();
        assert_eq!(caps["terminal.view"], "unsupported_backend");
        assert_eq!(caps["chat.transcript"], Value::Null);
        assert_eq!(caps["chat.send"], Value::Null);
        assert_eq!(caps["tab.create"], Value::Null);
        assert_eq!(caps["tab.unarchive"], Value::Null);
    }
}
