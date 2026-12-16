//! Maps T3 Code's shell snapshot (`GET /api/orchestration/shell`) into
//! Herdline's `ShellView` JSON: projects are workspaces, threads are tabs
//! with one synthetic chat pane (`pane == threadId`).

use serde_json::{Map, Value, json};
use std::collections::HashSet;

const UNSUPPORTED: &str = "unsupported_backend";

/// One project of the snapshot.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Project {
    pub(crate) id: String,
    pub(crate) title: String,
    pub(crate) root: String,
    pub(crate) default_model: Option<Value>,
}

/// One live thread of the snapshot.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Thread {
    pub(crate) id: String,
    pub(crate) project: String,
    pub(crate) title: String,
    /// `idle`, `working`, `blocked` or `done`, as `AgentStatus` parses it.
    pub(crate) status: &'static str,
    pub(crate) updated_ms: u64,
    pub(crate) active_run: Option<String>,
    pub(crate) pending_request: Option<String>,
    pub(crate) model: Value,
    pub(crate) runtime_mode: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq)]
pub(crate) struct Snapshot {
    pub(crate) sequence: u64,
    pub(crate) projects: Vec<Project>,
    pub(crate) threads: Vec<Thread>,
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

pub(crate) fn epoch_ms(stamp: &Value) -> Option<u64> {
    let at = chrono::DateTime::parse_from_rfc3339(stamp.as_str()?).ok()?;
    u64::try_from(at.timestamp_millis()).ok()
}

fn str_of<'a>(v: &'a Value, key: &str) -> Option<&'a str> {
    v[key].as_str().filter(|s| !s.is_empty())
}

/// A thread's status for the phone: a pending request or a waiting run needs
/// the user; a live run works; a finished one is done.
fn status_of(thread: &Value) -> &'static str {
    if thread["pendingRuntimeRequest"].is_object() {
        return "blocked";
    }
    match thread["activityRunStatus"]
        .as_str()
        .or_else(|| thread["status"].as_str())
    {
        Some("waiting") => "blocked",
        Some("preparing" | "queued" | "starting" | "running") => "working",
        Some("completed") => "done",
        _ => "idle",
    }
}

/// Live threads and projects of a shell snapshot, newest thread first.
pub(crate) fn parse_snapshot(shell: &Value) -> Snapshot {
    let projects = shell["projects"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|p| p["archivedAt"].is_null())
        .filter_map(|p| {
            Some(Project {
                id: str_of(p, "id")?.to_owned(),
                title: str_of(p, "title").unwrap_or("T3 Code").to_owned(),
                root: str_of(p, "workspaceRoot").unwrap_or_default().to_owned(),
                default_model: p["defaultModelSelection"]
                    .is_object()
                    .then(|| p["defaultModelSelection"].clone()),
            })
        })
        .collect::<Vec<_>>();
    let known: HashSet<&str> = projects.iter().map(|p| p.id.as_str()).collect();
    let mut threads = shell["threads"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|t| t["archivedAt"].is_null() && t["deletedAt"].is_null())
        .filter_map(|t| {
            let project = str_of(t, "projectId").filter(|p| known.contains(p))?;
            Some(Thread {
                id: str_of(t, "id")?.to_owned(),
                project: project.to_owned(),
                title: str_of(t, "title")
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .unwrap_or("T3 Code")
                    .to_owned(),
                status: status_of(t),
                updated_ms: epoch_ms(&t["updatedAt"]).unwrap_or(0),
                active_run: str_of(t, "activeRunId").map(str::to_owned),
                pending_request: t["pendingRuntimeRequest"]["id"].as_str().map(str::to_owned),
                model: t["modelSelection"].clone(),
                runtime_mode: str_of(t, "runtimeMode").map(str::to_owned),
            })
        })
        .collect::<Vec<_>>();
    threads.sort_by(|a, b| {
        b.updated_ms
            .cmp(&a.updated_ms)
            .then_with(|| a.id.cmp(&b.id))
    });
    Snapshot {
        sequence: shell["snapshotSequence"].as_u64().unwrap_or(0),
        projects,
        threads,
    }
}

pub(crate) fn workspace_id(project: &str) -> String {
    format!("ws:{project}")
}

/// The project a workspace id (or a bare project id) names.
pub(crate) fn project_of(workspace: &str) -> &str {
    workspace.strip_prefix("ws:").unwrap_or(workspace)
}

/// Herdline's `ShellView` JSON for `snapshot` and the phone's `focus`.
pub(crate) fn render(boot: &str, snapshot: &Snapshot, focus: &mut Focus) -> String {
    if focus
        .pane
        .as_deref()
        .is_none_or(|p| !snapshot.threads.iter().any(|t| t.id == p))
    {
        focus.pane = snapshot.threads.first().map(|t| t.id.clone());
    }
    let focused_pane = focus.pane.clone();
    let (mut workspaces, mut tabs, mut panes, mut agents) = (vec![], vec![], vec![], vec![]);
    let (mut focused_workspace, mut focused_tab) = (None, None);

    for (w_idx, project) in snapshot.projects.iter().enumerate() {
        let ws_id = workspace_id(&project.id);
        let (mut ws_focused, mut ws_active, mut ws_status) = (false, None, "idle");
        let mut first = None;
        for (t_idx, t) in snapshot
            .threads
            .iter()
            .filter(|t| t.project == project.id)
            .enumerate()
        {
            first.get_or_insert_with(|| t.id.clone());
            let is_focused = focused_pane.as_deref() == Some(t.id.as_str());
            if is_focused {
                ws_focused = true;
                ws_active = Some(t.id.clone());
                focused_workspace = Some(ws_id.clone());
                focused_tab = Some(t.id.clone());
            }
            ws_status = match (ws_status, t.status) {
                ("blocked", _) | (_, "blocked") => "blocked",
                ("working", _) | (_, "working") => "working",
                ("done", _) | (_, "done") => "done",
                _ => "idle",
            };
            tabs.push(json!({
                "id": t.id, "workspace": ws_id, "number": t_idx + 1, "label": t.title,
                "custom": true, "zoomed": false, "focused": is_focused, "status": t.status,
            }));
            panes.push(json!({
                "id": t.id, "workspace": ws_id, "tab": t.id, "label": t.title,
                "cwd": if project.root.is_empty() { Value::Null } else { json!(project.root) },
                "focused": is_focused, "kind": "chat", "chat": Value::Null, "unsupported": Value::Null,
            }));
            agents.push(json!({
                "pane": t.id, "workspace": ws_id, "tab": t.id, "name": t.title,
                "agent": "t3code", "title": t.title, "status": t.status,
                "state_seq": t.updated_ms, "focused": is_focused,
            }));
        }
        workspaces.push(json!({
            "id": ws_id, "number": w_idx + 1, "label": project.title,
            "branch": Value::Null, "ahead": Value::Null, "behind": Value::Null,
            "worktree": if project.root.is_empty() { Value::Null } else { json!(project.root) },
            "linked_worktree": false,
            "active_tab": ws_active.or(first).unwrap_or_default(),
            "focused": ws_focused, "status": ws_status,
        }));
    }

    let mut view = Map::new();
    view.insert("revision".into(), json!(snapshot.sequence));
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

    fn shell() -> Value {
        json!({
            "schemaVersion": 2, "snapshotSequence": 26,
            "projects": [
                {"id": "p1", "title": "proj", "workspaceRoot": "/work/a", "archivedAt": null,
                 "defaultModelSelection": {"instanceId": "codex", "model": "gpt-5.5"}},
                {"id": "p2", "title": "empty", "workspaceRoot": "/work/b", "archivedAt": null, "defaultModelSelection": null},
                {"id": "p3", "title": "gone", "workspaceRoot": "/work/c", "archivedAt": "2026-01-01T00:00:00.000Z"},
            ],
            "threads": [
                {"id": "t-old", "projectId": "p1", "title": "Old", "status": "idle", "activityRunStatus": null,
                 "updatedAt": "2026-12-16T09:00:00.000Z", "archivedAt": null, "deletedAt": null,
                 "modelSelection": {"instanceId": "codex", "model": "m"}, "runtimeMode": "approval-required",
                 "pendingRuntimeRequest": null, "activeRunId": null},
                {"id": "t-run", "projectId": "p1", "title": "  Running ", "status": "running", "activityRunStatus": "running",
                 "updatedAt": "2026-12-16T10:00:00.000Z", "archivedAt": null, "deletedAt": null,
                 "pendingRuntimeRequest": null, "activeRunId": "run-1"},
                {"id": "t-ask", "projectId": "p1", "title": "", "status": "running", "activityRunStatus": "running",
                 "updatedAt": "2026-12-16T08:00:00.000Z", "archivedAt": null, "deletedAt": null,
                 "pendingRuntimeRequest": {"id": "req-1", "kind": "user_input"}, "activeRunId": "run-2"},
                {"id": "t-archived", "projectId": "p1", "title": "A", "updatedAt": "2026-12-16T11:00:00.000Z", "archivedAt": "2026-12-16T11:00:00.000Z"},
                {"id": "t-orphan", "projectId": "nope", "title": "O", "updatedAt": "2026-12-16T11:00:00.000Z", "archivedAt": null, "deletedAt": null},
            ],
        })
    }

    #[test]
    fn parses_live_threads_newest_first_with_status() {
        let s = parse_snapshot(&shell());
        assert_eq!(s.sequence, 26);
        assert_eq!(
            s.projects.iter().map(|p| p.id.as_str()).collect::<Vec<_>>(),
            ["p1", "p2"]
        );
        let ids: Vec<_> = s.threads.iter().map(|t| t.id.as_str()).collect();
        assert_eq!(ids, ["t-run", "t-old", "t-ask"]);
        assert_eq!(s.threads[0].status, "working");
        assert_eq!(s.threads[0].title, "Running");
        assert_eq!(s.threads[0].active_run.as_deref(), Some("run-1"));
        assert_eq!(s.threads[2].status, "blocked");
        assert_eq!(s.threads[2].title, "T3 Code");
        assert_eq!(s.threads[2].pending_request.as_deref(), Some("req-1"));
        assert_eq!(
            s.projects[0].default_model.as_ref().unwrap()["model"],
            "gpt-5.5"
        );
        assert_eq!(
            s.threads[1].runtime_mode.as_deref(),
            Some("approval-required")
        );
    }

    #[test]
    fn render_matches_the_shell_view_contract() {
        let s = parse_snapshot(&shell());
        let mut focus = Focus::default();
        let v: Value = serde_json::from_str(&render("t3-9", &s, &mut focus)).unwrap();
        for key in [
            "revision",
            "boot",
            "focused_workspace",
            "focused_tab",
            "focused_pane",
            "update_available",
            "workspaces",
            "tabs",
            "panes",
            "agents",
        ] {
            assert!(v.get(key).is_some(), "{key}");
        }
        assert_eq!(v["revision"], 26);
        assert_eq!(v["boot"], "t3-9");
        assert_eq!(v["focused_pane"], "t-run");
        assert_eq!(v["focused_tab"], "t-run");
        assert_eq!(v["focused_workspace"], "ws:p1");
        assert_eq!(v["update_available"], Value::Null);

        let ws = v["workspaces"].as_array().unwrap();
        assert_eq!(ws.len(), 2);
        assert_eq!(ws[0]["id"], "ws:p1");
        assert_eq!(ws[0]["label"], "proj");
        assert_eq!(ws[0]["worktree"], "/work/a");
        assert_eq!(ws[0]["active_tab"], "t-run");
        assert_eq!(ws[0]["focused"], true);
        assert_eq!(ws[0]["status"], "blocked");
        assert_eq!(ws[0]["linked_worktree"], false);
        // An empty project is still a place to create a thread in.
        assert_eq!(ws[1]["id"], "ws:p2");
        assert_eq!(ws[1]["active_tab"], "");
        assert_eq!(ws[1]["focused"], false);

        let tabs = v["tabs"].as_array().unwrap();
        assert_eq!(tabs.len(), 3);
        assert_eq!(tabs[0]["id"], "t-run");
        assert_eq!(tabs[0]["number"], 1);
        assert_eq!(tabs[2]["number"], 3);
        assert_eq!(tabs[0]["workspace"], "ws:p1");
        assert_eq!(tabs[0]["zoomed"], false);
        assert_eq!(tabs[0]["custom"], true);
        assert_eq!(tabs[0]["focused"], true);
        assert_eq!(tabs[0]["status"], "working");

        let pane = &v["panes"][0];
        assert_eq!(pane["id"], "t-run");
        assert_eq!(pane["tab"], "t-run");
        assert_eq!(pane["workspace"], "ws:p1");
        assert_eq!(pane["kind"], "chat");
        assert_eq!(pane["cwd"], "/work/a");
        assert_eq!(pane["chat"], Value::Null);
        assert_eq!(pane["unsupported"], Value::Null);

        let agent = &v["agents"][0];
        assert_eq!(agent["pane"], "t-run");
        assert_eq!(agent["agent"], "t3code");
        assert_eq!(agent["status"], "working");
        assert!(agent["state_seq"].is_u64());
    }

    #[test]
    fn focus_follows_the_phone_and_falls_back_when_the_thread_is_gone() {
        let s = parse_snapshot(&shell());
        let mut focus = Focus {
            pane: Some("t-old".into()),
        };
        let v: Value = serde_json::from_str(&render("b", &s, &mut focus)).unwrap();
        assert_eq!(v["focused_pane"], "t-old");
        assert_eq!(v["workspaces"][0]["active_tab"], "t-old");
        focus.pane = Some("vanished".into());
        let v: Value = serde_json::from_str(&render("b", &s, &mut focus)).unwrap();
        assert_eq!(v["focused_pane"], "t-run");
        let v: Value =
            serde_json::from_str(&render("b", &Snapshot::default(), &mut focus)).unwrap();
        assert_eq!(v["focused_pane"], Value::Null);
        assert_eq!(v["workspaces"], json!([]));
    }

    #[test]
    fn workspace_ids_round_trip() {
        assert_eq!(project_of(&workspace_id("p1")), "p1");
        assert_eq!(project_of("p1"), "p1");
    }

    #[test]
    fn terminal_features_are_unsupported_and_chat_is_supported() {
        let caps = capabilities();
        assert_eq!(caps["terminal.view"], UNSUPPORTED);
        assert_eq!(caps["chat.send"], Value::Null);
        assert_eq!(caps["tab.create"], Value::Null);
    }
}
