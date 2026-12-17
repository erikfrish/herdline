//! Maps Orca's worktrees, chat tabs and agent states into Herdline's
//! `ShellView` JSON: a worktree is a workspace, an agent-session tab is a tab
//! with one synthetic chat pane whose id is the session id.

use serde_json::{Map, Value, json};
use std::collections::HashMap;

const UNSUPPORTED: &str = "unsupported_backend";

#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Workspace {
    pub(crate) id: String,
    pub(crate) label: String,
    pub(crate) path: String,
    pub(crate) branch: String,
    pub(crate) color: Option<String>,
}

#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Chat {
    pub(crate) session: String,
    pub(crate) worktree: String,
    pub(crate) title: String,
    /// `idle`, `working`, `blocked` or `done`, as `AgentStatus` parses it.
    pub(crate) status: &'static str,
    pub(crate) agent: String,
}

#[derive(Debug, Clone, Default, PartialEq)]
pub(crate) struct Snapshot {
    pub(crate) workspaces: Vec<Workspace>,
    pub(crate) chats: Vec<Chat>,
}

/// Phone-local focus.
#[derive(Debug, Default, Clone)]
pub(crate) struct Focus {
    pub(crate) pane: Option<String>,
}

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
        "chat.attachments": UNSUPPORTED,
        "notifications": Value::Null,
        "herdr.setup": "core_managed",
    })
}

fn text<'a>(v: &'a Value, key: &str) -> Option<&'a str> {
    v[key].as_str().filter(|s| !s.is_empty())
}

fn status_of(state: &str) -> &'static str {
    match state {
        "working" => "working",
        "blocked" | "waiting" => "blocked",
        "done" => "done",
        _ => "idle",
    }
}

/// Worktrees, their repos' colours, the chat tabs of every worktree
/// (`session.tabs.listAll`) and each agent's state (`agent.list`).
pub(crate) fn parse_snapshot(
    repos: &Value,
    worktrees: &Value,
    tabs: &Value,
    agents: &Value,
) -> Snapshot {
    let colors: HashMap<&str, &str> = repos["repos"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(|r| Some((text(r, "id")?, text(r, "badgeColor")?)))
        .collect();
    let workspaces: Vec<Workspace> = worktrees["worktrees"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|w| w["isArchived"] != true)
        .filter_map(|w| {
            let path = text(w, "path").unwrap_or_default();
            Some(Workspace {
                id: text(w, "id")?.to_owned(),
                label: text(w, "displayName")
                    .or_else(|| path.rsplit('/').find(|p| !p.is_empty()))
                    .unwrap_or("Orca")
                    .to_owned(),
                path: path.to_owned(),
                branch: text(w, "branch").unwrap_or_default().to_owned(),
                color: text(w, "repoId")
                    .and_then(|r| colors.get(r))
                    .map(|c| (*c).to_owned()),
            })
        })
        .collect();
    let states: HashMap<&str, &str> = agents["agents"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(|a| Some((text(a, "orcaSessionId")?, text(a, "state")?)))
        .collect();
    let mut chats = Vec::new();
    for snap in tabs["snapshots"].as_array().into_iter().flatten() {
        let Some(worktree) = text(snap, "worktree") else {
            continue;
        };
        if !workspaces.iter().any(|w| w.id == worktree) {
            continue;
        }
        let order: Vec<&str> = snap["tabGroups"]
            .as_array()
            .into_iter()
            .flatten()
            .flat_map(|g| g["tabOrder"].as_array().into_iter().flatten())
            .filter_map(Value::as_str)
            .collect();
        let mut found: Vec<(usize, Chat)> = snap["tabs"]
            .as_array()
            .into_iter()
            .flatten()
            .filter(|t| t["type"] == "agent-session")
            .filter_map(|t| {
                let session = text(t, "sessionId")?;
                let id = text(t, "id")?;
                Some((
                    order.iter().position(|o| *o == id).unwrap_or(usize::MAX),
                    Chat {
                        session: session.to_owned(),
                        worktree: worktree.to_owned(),
                        title: text(t, "title").unwrap_or("Chat").to_owned(),
                        status: status_of(states.get(session).copied().unwrap_or("")),
                        agent: text(t, "agent").unwrap_or("agent").to_owned(),
                    },
                ))
            })
            .collect();
        found.sort_by_key(|(i, _)| *i);
        chats.extend(found.into_iter().map(|(_, c)| c));
    }
    Snapshot { workspaces, chats }
}

/// Herdline's `ShellView` JSON for `snapshot` and the phone's `focus`.
pub(crate) fn render(boot: &str, revision: u64, snapshot: &Snapshot, focus: &mut Focus) -> String {
    if focus
        .pane
        .as_deref()
        .is_none_or(|p| !snapshot.chats.iter().any(|c| c.session == p))
    {
        focus.pane = snapshot.chats.first().map(|c| c.session.clone());
    }
    let focused_pane = focus.pane.clone();
    let (mut workspaces, mut tabs, mut panes, mut agents) = (vec![], vec![], vec![], vec![]);
    let (mut focused_workspace, mut focused_tab) = (None, None);

    for (w_idx, ws) in snapshot.workspaces.iter().enumerate() {
        let (mut ws_focused, mut ws_active, mut ws_status) = (false, None, "idle");
        let mut first = None;
        for (t_idx, c) in snapshot
            .chats
            .iter()
            .filter(|c| c.worktree == ws.id)
            .enumerate()
        {
            first.get_or_insert_with(|| c.session.clone());
            let is_focused = focused_pane.as_deref() == Some(c.session.as_str());
            if is_focused {
                ws_focused = true;
                ws_active = Some(c.session.clone());
                focused_workspace = Some(ws.id.clone());
                focused_tab = Some(c.session.clone());
            }
            ws_status = match (ws_status, c.status) {
                ("blocked", _) | (_, "blocked") => "blocked",
                ("working", _) | (_, "working") => "working",
                ("done", _) | (_, "done") => "done",
                _ => "idle",
            };
            tabs.push(json!({
                "id": c.session, "workspace": ws.id, "number": t_idx + 1, "label": c.title,
                "custom": true, "zoomed": false, "focused": is_focused, "status": c.status,
            }));
            panes.push(json!({
                "id": c.session, "workspace": ws.id, "tab": c.session, "label": c.title,
                "cwd": if ws.path.is_empty() { Value::Null } else { json!(ws.path) },
                "focused": is_focused, "kind": "chat", "chat": Value::Null, "unsupported": Value::Null,
            }));
            agents.push(json!({
                "pane": c.session, "workspace": ws.id, "tab": c.session, "name": c.title,
                "agent": c.agent, "title": c.title, "status": c.status,
                "state_seq": revision, "focused": is_focused,
            }));
        }
        let mut workspace = json!({
            "id": ws.id, "number": w_idx + 1, "label": ws.label,
            "branch": if ws.branch.is_empty() { Value::Null } else { json!(ws.branch) },
            "ahead": Value::Null, "behind": Value::Null,
            "worktree": if ws.path.is_empty() { Value::Null } else { json!(ws.path) },
            "linked_worktree": false,
            "active_tab": ws_active.or(first).unwrap_or_default(),
            "focused": ws_focused, "status": ws_status,
        });
        if let Some(color) = &ws.color {
            workspace["color"] = json!(color);
        }
        workspaces.push(workspace);
    }

    let mut view = Map::new();
    view.insert("revision".into(), json!(revision));
    view.insert("boot".into(), json!(boot));
    view.insert("focused_workspace".into(), json!(focused_workspace));
    view.insert("focused_tab".into(), json!(focused_tab));
    view.insert("focused_pane".into(), json!(focused_pane));
    view.insert("update_available".into(), Value::Null);
    view.insert("workspaces".into(), Value::Array(workspaces));
    view.insert("tabs".into(), Value::Array(tabs));
    view.insert("panes".into(), Value::Array(panes));
    view.insert("agents".into(), Value::Array(agents));
    Value::Object(view).to_string()
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    fn inputs() -> (Value, Value, Value, Value) {
        let repos = json!({"repos": [{"id": "r1", "badgeColor": "#737373"}]});
        let worktrees = json!({"worktrees": [
            {"id": "r1::/a", "repoId": "r1", "path": "/a", "displayName": "a", "branch": "main", "isArchived": false},
            {"id": "r1::/b", "repoId": "r1", "path": "/b", "displayName": "b", "branch": "", "isArchived": false},
            {"id": "r1::/old", "repoId": "r1", "path": "/old", "displayName": "old", "isArchived": true},
        ]});
        let tabs = json!({"snapshots": [
            {"worktree": "r1::/a",
             "tabGroups": [{"tabOrder": ["t1", "agent-session:s2", "agent-session:s1"]}],
             "tabs": [
                {"type": "terminal", "id": "t1", "title": "~"},
                {"type": "agent-session", "id": "agent-session:s1", "sessionId": "s1", "title": "One", "agent": "omp"},
                {"type": "agent-session", "id": "agent-session:s2", "sessionId": "s2", "title": "Two", "agent": "claude"},
             ]},
            {"worktree": "gone", "tabs": [{"type": "agent-session", "id": "agent-session:s9", "sessionId": "s9"}]},
        ]});
        let agents = json!({"agents": [{"orcaSessionId": "s1", "state": "blocked"}, {"orcaSessionId": "s2", "state": "working"}]});
        (repos, worktrees, tabs, agents)
    }

    #[test]
    fn snapshot_keeps_chat_tabs_in_tab_order_with_states() {
        let (r, w, t, a) = inputs();
        let s = parse_snapshot(&r, &w, &t, &a);
        assert_eq!(s.workspaces.len(), 2);
        assert_eq!(s.workspaces[0].color.as_deref(), Some("#737373"));
        let ids: Vec<_> = s
            .chats
            .iter()
            .map(|c| (c.session.as_str(), c.status))
            .collect();
        assert_eq!(ids, [("s2", "working"), ("s1", "blocked")]);
    }

    #[test]
    fn render_matches_what_shell_view_parse_reads() {
        let (r, w, t, a) = inputs();
        let s = parse_snapshot(&r, &w, &t, &a);
        let mut focus = Focus::default();
        let v: Value = serde_json::from_str(&render("orca-7", 4, &s, &mut focus)).unwrap();
        assert_eq!(v["boot"], "orca-7");
        assert_eq!(v["revision"], 4);
        assert_eq!(v["focused_pane"], "s2");
        assert_eq!(v["focused_tab"], "s2");
        assert_eq!(v["focused_workspace"], "r1::/a");
        for key in ["workspaces", "tabs", "panes", "agents"] {
            assert!(v[key].is_array(), "{key}");
        }
        let ws = &v["workspaces"][0];
        for key in [
            "id",
            "number",
            "label",
            "branch",
            "worktree",
            "linked_worktree",
            "active_tab",
            "focused",
            "status",
        ] {
            assert!(ws.get(key).is_some(), "workspace.{key}");
        }
        assert_eq!(ws["active_tab"], "s2");
        assert_eq!(ws["status"], "blocked");
        assert_eq!(ws["color"], "#737373");
        assert_eq!(v["workspaces"][1]["active_tab"], "");
        assert!(v["workspaces"][1].get("color").is_some());
        let tab = &v["tabs"][0];
        assert_eq!(
            (
                tab["id"].as_str(),
                tab["number"].as_u64(),
                tab["status"].as_str()
            ),
            (Some("s2"), Some(1), Some("working"))
        );
        assert_eq!(v["tabs"][1]["number"], 2);
        let pane = &v["panes"][0];
        assert_eq!(
            (
                pane["id"].as_str(),
                pane["tab"].as_str(),
                pane["kind"].as_str()
            ),
            (Some("s2"), Some("s2"), Some("chat"))
        );
        assert!(pane["chat"].is_null() && pane["unsupported"].is_null());
        let agent = &v["agents"][1];
        assert_eq!(
            (
                agent["pane"].as_str(),
                agent["agent"].as_str(),
                agent["status"].as_str()
            ),
            (Some("s1"), Some("omp"), Some("blocked"))
        );
        assert!(agent["state_seq"].is_u64());
    }

    #[test]
    fn focus_follows_the_phone_and_falls_back_when_gone() {
        let (r, w, t, a) = inputs();
        let s = parse_snapshot(&r, &w, &t, &a);
        let mut focus = Focus {
            pane: Some("s1".into()),
        };
        let v: Value = serde_json::from_str(&render("b", 0, &s, &mut focus)).unwrap();
        assert_eq!(v["focused_pane"], "s1");
        assert_eq!(v["tabs"][1]["focused"], true);
        focus.pane = Some("nope".into());
        let v: Value = serde_json::from_str(&render("b", 0, &s, &mut focus)).unwrap();
        assert_eq!(v["focused_pane"], "s2");
    }

    #[test]
    fn empty_snapshot_has_no_focus() {
        let v: Value =
            serde_json::from_str(&render("b", 0, &Snapshot::default(), &mut Focus::default()))
                .unwrap();
        assert!(v["focused_pane"].is_null() && v["focused_workspace"].is_null());
    }

    #[test]
    fn capabilities_mark_terminal_unsupported_and_chat_supported() {
        let caps = capabilities();
        assert_eq!(caps["terminal.view"], UNSUPPORTED);
        assert_eq!(caps["chat.send"], Value::Null);
        assert_eq!(caps["tab.create"], Value::Null);
    }
}
