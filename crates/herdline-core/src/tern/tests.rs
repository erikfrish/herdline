use super::{
    Core, Incoming, LocalRunner, Runner, host,
    model::{self, Inspect, Node},
    view::{self, Focus, Input},
};
use crate::{
    render::Rect,
    session::{self, UiEvent},
    theme::Theme,
};
use crossbeam_channel::bounded;
use serde_json::{Value, json};
use std::{
    collections::{HashMap, HashSet},
    path::{Path, PathBuf},
    sync::Arc,
    time::{Duration, Instant},
};

fn fixtures() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("src/tern/fixtures")
}

fn read(name: &str) -> String {
    std::fs::read_to_string(fixtures().join(name)).unwrap()
}

fn inspect() -> Inspect {
    serde_json::from_str(&read("inspect.json")).unwrap()
}

fn build(foreground: &HashMap<String, Option<model::Process>>, files: &HashSet<String>) -> Value {
    let inspect = inspect();
    let seqs = HashMap::new();
    let focus = Focus::default();
    let view = view::build(
        &Input {
            inspect: &inspect,
            foreground,
            omp_files: files,
            seqs: &seqs,
            focus: &focus,
            boot: "boot",
        },
        1,
    );
    serde_json::to_value(view).unwrap()
}

fn pane<'a>(view: &'a Value, id: &str) -> &'a Value {
    view["panes"]
        .as_array()
        .unwrap()
        .iter()
        .find(|pane| pane["id"] == id)
        .unwrap()
}

const OMP: &str = "103079215106";
const ALPHA_SPLIT: &str = "51539607554";

#[test]
fn the_recorded_listing_parses_with_its_ids_as_text() {
    let inspect = inspect();
    let names: Vec<_> = inspect.sessions.iter().map(|s| s.name.as_str()).collect();
    assert_eq!(names, ["alpha", "beta", "delta", "eos"]);
    assert_eq!(inspect.sessions[0].id.0, "51539607553");
    assert_eq!(inspect.panes.len(), 12);
    let plain: Inspect = serde_json::from_str(&read("ls.json")).unwrap();
    assert_eq!(plain.sessions.len(), 4);
    assert!(plain.panes.is_empty());
    let empty: Inspect = serde_json::from_str(&read("ls-empty.json")).unwrap();
    assert!(empty.sessions.is_empty());
}

#[test]
fn unknown_fields_and_string_ids_are_tolerated() {
    let inspect: Inspect = serde_json::from_str(
        r#"{"sessions":[{"id":"s1","name":"x","future":1,"tabs":[{"id":7,"blocks":[{"id":"b1","cols":3,"novel":{"a":1}}],"splits":{"Tiled":[]}}]}],"extra":true}"#,
    )
    .unwrap();
    let tab = &inspect.sessions[0].tabs[0];
    assert_eq!(tab.id.0, "7");
    assert_eq!(tab.blocks[0].id.0, "b1");
    assert_eq!(model::layout(&tab.splits), None);
}

#[test]
fn the_split_tree_keeps_its_shape_and_axes() {
    let inspect = inspect();
    let tab = &inspect.sessions[0].tabs[0];
    let Some(Node::Split { axis, ratio, a, b }) = model::layout(&tab.splits) else {
        panic!("a split");
    };
    assert_eq!((axis, ratio), (model::Axis::Row, 0.5));
    assert!(matches!(*b, Node::Leaf(ref id) if id == "77309411329"));
    let Node::Split {
        a: first,
        b: second,
        ..
    } = *a
    else {
        panic!("nested split");
    };
    assert_eq!(
        (*first, *second),
        (
            Node::Leaf("51539607555".into()),
            Node::Leaf("81604378625".into())
        )
    );
}

#[test]
fn versions_come_from_the_cli_banner() {
    assert_eq!(model::version("tern 0.9.36 (7123a24)"), Some((0, 9, 36)));
    assert_eq!(model::version("tern 1.2"), Some((1, 2, 0)));
    assert_eq!(model::version("no number"), None);
}

#[test]
fn every_recorded_event_line_reads_or_is_noise() {
    let mut kinds = HashSet::new();
    for line in read("events.txt").lines() {
        if let Some(kind) = model::event_kind(line) {
            kinds.insert(kind);
        }
    }
    for kind in [
        "client_connected",
        "client_left",
        "pane_spawned",
        "pane_exited",
        "layout_changed",
        "title_changed",
        "cwd_changed",
    ] {
        assert!(kinds.contains(kind), "{kind}");
    }
    assert_eq!(
        model::event_kind("tern events: the session daemon stopped"),
        None
    );
}

#[test]
fn sessions_tabs_and_panes_become_the_apps_workspaces_tabs_and_panes() {
    let view = build(&HashMap::new(), &HashSet::new());
    let spaces = view["workspaces"].as_array().unwrap();
    assert_eq!(spaces.len(), 4);
    assert_eq!(spaces[0]["label"], "alpha");
    assert_eq!(spaces[0]["focused"], true, "the shown session is focused");
    assert_eq!(spaces[0]["active_tab"], "103079215105");
    assert_eq!(view["tabs"].as_array().unwrap().len(), 10);
    assert_eq!(view["panes"].as_array().unwrap().len(), 12);
    assert_eq!(view["focused_tab"], "103079215105");
    assert_eq!(view["focused_pane"], OMP);
    let tab = view["tabs"]
        .as_array()
        .unwrap()
        .iter()
        .find(|tab| tab["id"] == ALPHA_SPLIT)
        .unwrap();
    assert_eq!(tab["label"], "my tab");
    assert_eq!(tab["layout"]["split"]["axis"], "row");
    assert_eq!(tab["layout"]["split"]["b"]["leaf"], "77309411329");
}

#[test]
fn an_exited_pane_says_how_it_ended_and_is_not_an_agent() {
    let view = build(&HashMap::new(), &HashSet::new());
    let ended = pane(&view, "85899345922");
    assert_eq!(ended["tern"]["exited"], 3);
    assert_eq!(ended["unsupported"], "terminal_finished");
    assert_eq!(ended["label"], "sh -c 'echo bye; exit 3' · exit 3");
    assert!(
        view["agents"]
            .as_array()
            .unwrap()
            .iter()
            .all(|agent| agent["pane"] != "85899345922")
    );
    let kept = pane(&view, "90194313218");
    assert_eq!(kept["tern"]["exited"], 0);
    assert_eq!(kept["tern"]["keep_open"], true);
    assert_eq!(pane(&view, "55834574851")["unsupported"], Value::Null);
}

#[test]
fn working_panes_are_agents_and_the_rest_idle() {
    let view = build(&HashMap::new(), &HashSet::new());
    let agents = view["agents"].as_array().unwrap();
    // Only the omp pane reports work; shells and exited panes are no agents.
    assert_eq!(agents.len(), 1);
    assert_eq!(agents[0]["pane"], OMP);
    assert_eq!(agents[0]["status"], "working");
    // The tab and session above it carry the status.
    let workspace = &view["workspaces"][0];
    assert_eq!(workspace["status"], "working");
    assert_eq!(view["workspaces"][1]["status"], "idle");
}

fn process(name: &str, cwd: &str) -> model::Process {
    model::Process {
        pid: 9,
        name: name.to_owned(),
        argv: vec![name.to_owned()],
        cwd: Some(cwd.to_owned()),
    }
}

#[test]
fn the_foreground_program_names_the_agent_and_gives_the_cwd() {
    let foreground = HashMap::from([
        (OMP.to_owned(), Some(process("omp", "/work/omp"))),
        ("51539607555".to_owned(), Some(process("claude", "/work/c"))),
    ]);
    let view = build(&foreground, &HashSet::new());
    let agents = view["agents"].as_array().unwrap();
    let omp = agents.iter().find(|agent| agent["pane"] == OMP).unwrap();
    assert_eq!(omp["agent"], "omp");
    let claude = agents
        .iter()
        .find(|agent| agent["pane"] == "51539607555")
        .unwrap();
    assert_eq!(claude["agent"], "claude");
    assert_eq!(claude["status"], "idle");
    assert_eq!(pane(&view, OMP)["cwd"], "/work/omp");
}

#[test]
fn an_omp_session_file_is_reported_only_once_it_exists() {
    let file = inspect()
        .panes
        .iter()
        .find_map(|info| info.omp_session_file.clone())
        .unwrap();
    assert!(!file.contains("erikfrish"));
    let absent = build(&HashMap::new(), &HashSet::new());
    assert_eq!(pane(&absent, OMP)["tern"]["omp_session_file"], Value::Null);
    let present = build(&HashMap::new(), &HashSet::from([file.clone()]));
    assert_eq!(pane(&present, OMP)["tern"]["omp_session_file"], file);
}

#[test]
fn a_bad_pane_id_never_reaches_a_shell() {
    struct Panics;
    impl Runner for Panics {
        fn run(&self, _: String, _: Duration, _: usize) -> crate::Result<crate::ssh::Output> {
            panic!("no command may run");
        }
    }
    let ids = ["1; rm -rf /".to_owned(), "$(x)".to_owned(), String::new()];
    assert!(host::processes(&Panics, &ids).unwrap().is_empty());
    assert!(host::captures(&Panics, &ids).unwrap().is_empty());
}

#[test]
fn only_the_focused_pane_of_a_split_tab_is_placed_at_the_top_left() {
    // The recorded tab has three panes side by side; composing them into the
    // phone's grid left each neighbour's clipped prompt beside the pane read.
    let inspect = inspect();
    let tab = &inspect.sessions[0].tabs[0];
    assert!(tab.blocks.len() > 1);
    let area = Rect {
        x: 0,
        y: 0,
        width: 40,
        height: 50,
    };
    let placed = view::place(tab, &Focus::default(), area);
    assert_eq!(placed.len(), 1);
    assert_eq!(placed[0].1, area);
    let mut chosen = Focus::default();
    chosen.panes.insert(tab.id.0.clone(), "81604378625".into());
    assert_eq!(view::place(tab, &chosen, area)[0].0, "81604378625");
    // Zoom picks the same single pane.
    let mut zoomed = chosen.clone();
    zoomed.zoomed.insert(tab.id.0.clone(), "77309411329".into());
    assert_eq!(view::place(tab, &zoomed, area)[0].0, "77309411329");
}

// ---- the host layer, over a fake `tern` on PATH --------------------------

/// A host whose `tern` serves the recorded fixtures, as the account an SSH
/// command would run as: a HOME, a PATH and a runtime directory only.
struct Host {
    dir: tempfile::TempDir,
}

impl Host {
    fn new() -> Self {
        let dir = tempfile::tempdir().unwrap();
        let bin = dir.path().join("bin");
        std::fs::create_dir_all(&bin).unwrap();
        let script = format!(
            r#"#!/bin/sh
F={fixtures}
case "$1" in
  --version) echo "tern 0.9.36 (7123a24)";;
  inspect) [ -f "$HOME/down" ] && {{ echo "tern inspect: no Tern is running (no session daemon on x)" >&2; exit 1; }}
           cat "${{HOME}}/inspect.json" 2>/dev/null || cat "$F/inspect.json";;
  process) cat "$F/process/$2.json" 2>/dev/null || {{ echo "no such block" >&2; exit 1; }};;
  capture) f="$F/capture/$2.ansi.txt"; [ "$3" = --surfaces ] && f="$F/capture/$2.surfaces.txt"
           cat "$f" 2>/dev/null;;
  events) cat "$F/events.txt" | head -20; [ -f "$HOME/stay" ] && while [ -f "$HOME/stay" ]; do sleep 0.1; done;;
  *) echo "unknown $1" >&2; exit 2;;
esac
"#,
            fixtures = fixtures().display()
        );
        let tern = bin.join("tern");
        std::fs::write(&tern, script).unwrap();
        std::fs::set_permissions(&tern, std::os::unix::fs::PermissionsExt::from_mode(0o755))
            .unwrap();
        Self { dir }
    }

    fn path(&self) -> &Path {
        self.dir.path()
    }

    fn runner(&self) -> LocalRunner {
        LocalRunner {
            env: Some(vec![
                ("HOME".into(), self.path().display().to_string()),
                (
                    "PATH".into(),
                    format!("{}:/usr/bin:/bin", self.path().join("bin").display()),
                ),
                (
                    "TERN_DAEMON_SOCKET".into(),
                    self.path().join("daemon.sock").display().to_string(),
                ),
            ]),
            wrapper: None,
        }
    }
}

#[test]
fn inspect_runs_the_hosts_tern_and_names_the_daemon_run() {
    let host = Host::new();
    let runner = host.runner();
    let (token, inspect) = host::inspect(&runner).unwrap();
    assert_eq!(token, "none", "no socket file: no token");
    assert_eq!(inspect.sessions.len(), 4);
    std::fs::write(host.path().join("daemon.sock"), "").unwrap();
    let (token, _) = host::inspect(&runner).unwrap();
    assert_ne!(token, "none");
    assert_eq!(
        host::inspect(&runner).unwrap().0,
        token,
        "stable while it runs"
    );
}

#[test]
fn a_host_without_tern_or_a_daemon_says_which() {
    let host = Host::new();
    let mut runner = host.runner();
    runner.env = Some(vec![
        ("HOME".into(), host.path().display().to_string()),
        ("PATH".into(), "/nonexistent".into()),
    ]);
    // `sh` itself is found by absolute path; tern is not.
    assert!(matches!(
        host::inspect(&runner),
        Err(crate::Error::TernMissing)
    ));
    let runner = host.runner();
    std::fs::write(host.path().join("down"), "").unwrap();
    assert!(matches!(
        host::inspect(&runner),
        Err(crate::Error::CoreError { .. }) | Err(crate::Error::TernNotRunning)
    ));
}

#[test]
fn processes_and_captures_come_back_per_pane() {
    let host = Host::new();
    let runner = host.runner();
    let ids = [
        OMP.to_owned(),
        "85899345922".to_owned(),
        "55834574851".to_owned(),
    ];
    let found = host::processes(&runner, &ids).unwrap();
    assert_eq!(found[OMP].as_ref().unwrap().name, "omp");
    assert!(
        found["85899345922"].is_none(),
        "an exited pane has no foreground"
    );
    assert_eq!(found["55834574851"].as_ref().unwrap().name, "zsh");
    let shots = host::captures(&runner, &ids).unwrap();
    assert!(
        shots[OMP].contains("hello mock"),
        "omp is read through --surfaces"
    );
    assert!(shots["55834574851"].contains("labhost"));
}

fn lines(host: &Host) -> crossbeam_channel::Receiver<Incoming> {
    let (tx, rx) = bounded(64);
    tx.send(Incoming::Line("HERDLINE_TERN tern 0.9.36 (7123a24)".into()))
        .unwrap();
    // The recorded stream, as the connect command prints it.
    for line in read("events.txt").lines().take(8) {
        tx.send(Incoming::Line(line.to_owned())).unwrap();
    }
    std::mem::forget(tx);
    let _ = host;
    rx
}

fn wait_for(core: &Core, what: &str, mut accept: impl FnMut(&UiEvent) -> bool) -> UiEvent {
    let deadline = Instant::now() + Duration::from_secs(20);
    while Instant::now() < deadline {
        if let Some(event) = core.next_event(Duration::from_millis(100))
            && accept(&event)
        {
            return event;
        }
    }
    panic!("no {what}");
}

#[test]
fn the_backend_publishes_the_view_and_the_screens_of_visible_panes_only() {
    let host = Host::new();
    let core = Core::connect_with(
        Arc::new(host.runner()),
        lines(&host),
        session::options(80, 24, 9, 18),
        Theme::DARK,
    )
    .unwrap();
    let UiEvent::Connected {
        backend,
        server_version,
        capabilities,
    } = wait_for(&core, "connect", |e| matches!(e, UiEvent::Connected { .. }))
    else {
        unreachable!()
    };
    assert_eq!((backend, server_version.as_str()), ("tern", "0.9.36"));
    assert_eq!(capabilities["terminal.input"], "unsupported_backend");
    assert_eq!(capabilities["pane.focus"], Value::Null);
    wait_for(&core, "snapshot", |e| matches!(e, UiEvent::Snapshot));
    let view: Value = serde_json::from_str(&core.take_view().unwrap()).unwrap();
    assert_eq!(view["workspaces"].as_array().unwrap().len(), 4);
    assert!(view["boot"].as_str().unwrap().starts_with("tern-"));
    // omp's foreground came from `process`, its file is absent on this host.
    assert_eq!(pane(&view, OMP)["tern"]["omp_session_file"], Value::Null);
    // Nothing is on screen: no frame is read.
    assert!(core.take_frame().is_none());
    core.set_visible(true);
    wait_for(&core, "frame", |e| matches!(e, UiEvent::Frame));
    let frame = core.take_frame().unwrap();
    let text: String = frame.runs.iter().map(|run| run.text.as_str()).collect();
    assert!(text.contains("hellomock"), "{text}");
    // One pane per frame, whatever the tab's split: no neighbours' fragments.
    assert_eq!(frame.panes.len(), 1);
    // Focus is the phone's: another tab's panes are shown next.
    let id = core
        .request("tab.focus", json!({"tab_id": "64424509441"}))
        .unwrap();
    let UiEvent::Response {
        request_id,
        response,
    } = wait_for(&core, "answer", |e| matches!(e, UiEvent::Response { .. }))
    else {
        unreachable!()
    };
    assert_eq!((request_id, response["result"].clone()), (id, json!({})));
    // The view is published before the answer.
    let view: Value = serde_json::from_str(&core.take_view().unwrap()).unwrap();
    assert_eq!(view["focused_tab"], "64424509441");
    // A change to Tern is refused, never sent.
    core.request("tab.close", json!({"tab_id": "64424509441"}))
        .unwrap();
    let UiEvent::Response { response, .. } =
        wait_for(&core, "refusal", |e| matches!(e, UiEvent::Response { .. }))
    else {
        unreachable!()
    };
    assert_eq!(response["error"]["reason"], "unsupported");
    core.disconnect();
}

#[test]
fn a_restarted_daemon_ends_the_link_instead_of_mixing_two_runs() {
    let host = Host::new();
    let socket = host.path().join("daemon.sock");
    std::fs::write(&socket, "").unwrap();
    let core = Core::connect_with(
        Arc::new(host.runner()),
        lines(&host),
        session::options(80, 24, 9, 18),
        Theme::DARK,
    )
    .unwrap();
    wait_for(&core, "snapshot", |e| matches!(e, UiEvent::Snapshot));
    // A new socket file is a new inode: Tern started over.
    std::fs::remove_file(&socket).unwrap();
    std::fs::write(&socket, "").unwrap();
    core.check_liveness();
    let UiEvent::Disconnected { reason } = wait_for(&core, "disconnect", |e| {
        matches!(e, UiEvent::Disconnected { .. })
    }) else {
        unreachable!()
    };
    assert_eq!(reason, "core_restarted");
}

#[test]
fn every_call_that_would_change_tern_is_refused_read_only() {
    let host = Host::new();
    let core = Core::connect_with(
        Arc::new(host.runner()),
        lines(&host),
        session::options(80, 24, 9, 18),
        Theme::DARK,
    )
    .unwrap();
    assert!(!core.key(None, 29, 0, Some('a'), false).unwrap());
    assert!(core.paste(None, "x").is_err());
    let refused = core.composer_deliver("{}").unwrap();
    assert!(refused.contains("read_only"), "{refused}");
    let check: Value = serde_json::from_str(&core.composer_check("1", None).unwrap()).unwrap();
    assert_eq!(check["send"]["ok"], false);
    assert!(core.request("pane.split", json!({})).is_ok());
    assert!(core.request("nope", json!({})).is_err());
}
