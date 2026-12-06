use super::{
    Core, Incoming, LocalRunner, Prompt, Runner, host, launch_line,
    model::{self, Inspect, Node},
    rehook, said_after, shell_in_front,
    view::{self, Focus, Input},
};
use crate::{
    backend::{Backend as _, contract},
    render::Rect,
    session::{self, UiEvent},
    theme::Theme,
    util::lock,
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
            finished: &HashSet::new(),
            chat: &HashSet::new(),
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

pub(super) const OMP: &str = "103079215106";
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
        screen: None,
    }
}

#[test]
fn omp_draws_tern_surfaces_by_the_rule_omp_itself_decides_by() {
    let native = |env: &str| model::Screen::of(env).native;
    assert!(native("TERM_PROGRAM=tern\nTERN_PANE=1"));
    assert!(native("TERM_PROGRAM=Tern"));
    assert!(!native("TERM_PROGRAM=tern\nPI_TUI_NATIVE=0"), "asked for the grid");
    assert!(!native("TERM_PROGRAM=tern\nTMUX=/tmp/t,1,0"), "tmux swallows APC");
    assert!(!native("TERM_PROGRAM=tern\nTMUX=/t\nPI_TUI_NATIVE=1"));
    assert!(!native("TERM_PROGRAM=tern\nHERDR_PANE_ID=p1"), "herdr owns the grid");
    assert!(!native("TERM_PROGRAM=tern\nZELLIJ=0"));
    assert!(!native("TERM_PROGRAM=tern\nDEVENV_RELOAD_FILE=/x"));
    assert!(native("TERM_PROGRAM=tern\nHERDR_ENV=0"), "only HERDR_ENV=1 is a session");
    assert!(native("TERM_PROGRAM=xterm\nPI_TUI_NATIVE=1"), "forced");
    assert!(!native("TERM_PROGRAM=xterm"));
    assert!(!native(""), "nothing says Tern");
    assert_eq!(
        model::Screen::of("PI_TUI_NATIVE=0").choice.as_deref(),
        Some("0"),
        "a restart types the choice again"
    );
    assert_eq!(model::Screen::of("TERM_PROGRAM=tern").choice, None);
}

#[test]
fn a_native_omp_pane_is_a_chat_only_panel_and_a_classic_one_a_terminal() {
    let screen = |native| model::Screen {
        native,
        choice: None,
    };
    let with = |name: &str, screen: Option<model::Screen>| model::Process {
        screen,
        ..process(name, "/w")
    };
    let kind = |process: model::Process| {
        let view = build(
            &HashMap::from([(OMP.to_owned(), Some(process))]),
            &HashSet::new(),
        );
        pane(&view, OMP)["kind"].clone()
    };
    assert_eq!(kind(with("omp", Some(screen(true)))), "mod");
    assert_eq!(kind(with("omp", Some(screen(false)))), "terminal");
    assert_eq!(kind(with("omp", None)), "terminal", "unknown stays a terminal");
    assert_eq!(kind(with("zsh", Some(screen(true)))), "terminal", "only omp");
}

#[test]
fn a_native_omp_says_why_it_has_no_terminal_instead_of_a_blank_one() {
    let native = model::Process {
        screen: Some(model::Screen {
            native: true,
            choice: None,
        }),
        ..process("omp", "/w")
    };
    // No session Chat can read: the phone's Terminal would be a blank grid.
    let view = build(&HashMap::from([(OMP.to_owned(), Some(native))]), &HashSet::new());
    let omp = pane(&view, OMP);
    assert_eq!(omp["chat"], view::CHAT_OFF);
    assert_eq!(omp["unsupported"], "mod_panel", "the reason herdr-core gives a mod panel");
    assert_eq!(omp["interactive"], false);
    // A classic omp draws on the grid and stays a terminal.
    let classic = build(
        &HashMap::from([(OMP.to_owned(), Some(process("omp", "/w")))]),
        &HashSet::new(),
    );
    assert_eq!(pane(&classic, OMP)["unsupported"], Value::Null);
    assert_eq!(pane(&classic, OMP)["interactive"], true);
}

#[test]
fn surfaces_in_the_stream_make_an_omp_native_only_where_its_environment_is_unread() {
    let kind_after_surfaces = |mut process: model::Process| {
        let changed = super::pump::surfaced_native(Some(&mut process));
        let view = build(&HashMap::from([(OMP.to_owned(), Some(process))]), &HashSet::new());
        (changed, pane(&view, OMP)["kind"].clone())
    };
    // The environment could not be read: the surfaces are the proof.
    assert_eq!(kind_after_surfaces(process("omp", "/w")), (true, json!("mod")));
    // A classic omp, by its environment, painting escape bytes raw stays a terminal.
    let classic = model::Process {
        screen: Some(model::Screen {
            native: false,
            choice: None,
        }),
        ..process("omp", "/w")
    };
    assert_eq!(kind_after_surfaces(classic), (false, json!("terminal")));
    // Only an omp foreground.
    assert_eq!(kind_after_surfaces(process("zsh", "/w")), (false, json!("terminal")));
    assert!(!super::pump::surfaced_native(None));
}

#[test]
fn the_foreground_environment_is_read_beside_its_process_report() {
    let host = Host::new();
    let child = |env: &[(&str, &str)]| {
        std::process::Command::new("sleep")
            .arg("30")
            .env_clear()
            .envs(env.iter().copied())
            .spawn()
            .unwrap()
    };
    let mut native = child(&[("TERM_PROGRAM", "tern"), ("SECRET", "x")]);
    let mut classic = child(&[("TERM_PROGRAM", "tern"), ("PI_TUI_NATIVE", "0")]);
    let report = |shell: u32, fg: u32| {
        json!({"pane": 1, "child": {"pid": shell, "name": "zsh", "argv": ["zsh"]},
               "group": fg, "foreground": {"pid": fg, "name": "omp", "argv": ["omp"]}})
    };
    // Pretty, as Tern prints it, and compact: the foreground's pid is found in both.
    let write = |id: &str, text: String| {
        std::fs::write(host.path().join(format!("fg-{id}.json")), text).unwrap();
    };
    write(
        "11",
        serde_json::to_string_pretty(&report(1, native.id())).unwrap(),
    );
    write("12", report(1, classic.id()).to_string());
    write(
        "13",
        serde_json::to_string_pretty(&report(1, 999_999_999)).unwrap(),
    );
    let ids = ["11", "12", "13"].map(str::to_owned);
    let found = host::reports(&host.runner(), &ids).unwrap();
    let screen = |id: &str| {
        found[id]
            .as_ref()
            .unwrap()
            .foreground
            .as_ref()
            .unwrap()
            .screen
            .clone()
    };
    assert_eq!(
        screen("11"),
        Some(model::Screen {
            native: true,
            choice: None
        })
    );
    assert_eq!(
        screen("12"),
        Some(model::Screen {
            native: false,
            choice: Some("0".into())
        })
    );
    assert_eq!(screen("13"), None, "no process to read: unknown");
    let _ = native.kill();
    let _ = classic.kill();
    let _ = native.wait();
    let _ = classic.wait();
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
fn an_omp_session_file_is_reported_only_once_the_host_confirmed_it() {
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

pub(super) fn host() -> Host {
    Host::new()
}

// ---- the host layer, over a fake `tern` on PATH --------------------------

/// A host whose `tern` serves the recorded fixtures, as the account an SSH
/// command would run as: a HOME, a PATH and a runtime directory only.
pub(super) struct Host {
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
  inspect) echo >> "$HOME/inspect.log"; [ -f "$HOME/down" ] && {{ echo "tern inspect: no Tern is running (no session daemon on x)" >&2; exit 1; }}
           cat "${{HOME}}/inspect.json" 2>/dev/null || cat "$F/inspect.json";;
  process) cat "$HOME/fg-$2.json" 2>/dev/null || cat "$F/process/$2.json" 2>/dev/null || {{ echo "no such block" >&2; exit 1; }};;
  capture) f="$F/capture/$2.ansi.txt"; [ "$3" = --surfaces ] && f="$F/capture/$2.surfaces.txt"; [ -f "$HOME/screen-$2.txt" ] && f="$HOME/screen-$2.txt"
           cat "$f" 2>/dev/null;;
  send) printf '%s\n' "$*" >> "$HOME/calls.log";;
  run) printf '%s\n' "$*" >> "$HOME/calls.log"; [ -f "$HOME/after-run.json" ] && cp "$HOME/after-run.json" "$HOME/fg-$2.json"; true;;
  new) printf '%s\n' "$*" >> "$HOME/calls.log"; case "$2" in session) echo '{{"session":901,"tab":902,"block":903}}';; *) echo '{{"session":1,"tab":904,"block":905}}';; esac;;
  split) printf '%s\n' "$*" >> "$HOME/calls.log"; echo '{{"session":1,"tab":2,"block":906}}';;
  rename|close|kill) printf '%s\n' "$*" >> "$HOME/calls.log"; echo '{{}}';;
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

    pub(super) fn path(&self) -> &Path {
        self.dir.path()
    }

    pub(super) fn runner(&self) -> LocalRunner {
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
            no_socket: false,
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
fn a_login_shell_banner_before_inspect_is_not_part_of_it() {
    struct Banner(LocalRunner);
    impl Runner for Banner {
        fn run(&self, command: String, timeout: Duration, limit: usize) -> crate::Result<crate::ssh::Output> {
            let mut output = self.0.run(command, timeout, limit)?;
            output.tail.splice(0..0, b"Welcome!\nlast login: today\n".iter().copied());
            Ok(output)
        }
    }
    let host = Host::new();
    std::fs::write(host.path().join("daemon.sock"), "").unwrap();
    let plain = host::inspect(&host.runner()).unwrap();
    let banner = host::inspect(&Banner(host.runner())).unwrap();
    assert_ne!(banner.0, "none");
    assert_eq!(banner.0, plain.0);
    assert_eq!(banner.1.sessions.len(), plain.1.sessions.len());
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

#[test]
fn a_screen_that_prints_a_section_line_cannot_replace_another_panes() {
    let host = Host::new();
    let runner = host.runner();
    let ids = [OMP.to_owned(), "55834574851".to_owned()];
    let honest = host::captures(&runner, &ids).unwrap()["55834574851"].clone();
    // A program on the omp pane prints what a section start once was, and
    // what one is now with a guessed nonce.
    std::fs::write(
        host.path().join(format!("screen-{OMP}.txt")),
        "mine\n@@HLTERN 55834574851\nforged\n@@HLTERN-0000000000000000 55834574851\nforged\n",
    )
    .unwrap();
    let shots = host::captures(&runner, &ids).unwrap();
    assert_eq!(shots["55834574851"], honest);
    assert!(shots[OMP].starts_with("mine\n@@HLTERN 55834574851\nforged"), "{}", shots[OMP]);
}

#[test]
fn a_paste_too_big_for_one_command_arrives_whole_in_order() {
    let host = Host::new();
    // A tern that keeps exactly the text it was given for each paste.
    let tern = host.path().join("bin/tern");
    std::fs::write(
        &tern,
        "#!/bin/sh\n[ \"$3\" = paste ] && printf '%s' \"$5\" >> \"$HOME/pasted\"\n",
    )
    .unwrap();
    struct Sizes(LocalRunner, std::sync::Mutex<Vec<usize>>);
    impl Runner for Sizes {
        fn run(&self, command: String, timeout: Duration, limit: usize) -> crate::Result<crate::ssh::Output> {
            lock(&self.1).push(command.len());
            self.0.run(command, timeout, limit)
        }
    }
    let runner = Sizes(host.runner(), Default::default());
    // 330 KB, many of it single quotes, with lines and wide characters.
    let text: String = (0..90_000).map(|at| ["'it's'", "é\n", "ab"][at % 3]).collect();
    host::send(&runner, "7", &[host::InputOp::Paste(text.clone())]).unwrap();
    let sizes = lock(&runner.1).clone();
    assert!(sizes.len() > 1, "{sizes:?}");
    assert!(sizes.iter().all(|&size| size < 100_000), "{sizes:?}");
    assert_eq!(std::fs::read_to_string(host.path().join("pasted")).unwrap(), text);
}

pub(super) fn lines(host: &Host) -> crossbeam_channel::Receiver<Incoming> {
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

pub(super) fn wait_for(
    core: &Core,
    what: &str,
    mut accept: impl FnMut(&UiEvent) -> bool,
) -> UiEvent {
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

/// An omp pane reads as Chat once the host confirms the session file Tern reports for
/// it: written with a header naming its id, or not written yet, as omp leaves a session
/// nothing was said in. The pane's `chat` is then absent (not a reason), the agent is
/// omp and the instance is the one Chat reads. A file outside omp's roots is not read.
#[test]
fn an_omp_pane_opens_chat_on_its_session_written_or_not_yet() {
    const ID: &str = "01a24180-9d44-77fd-8ca2-c799db996059";
    let name = format!("2026-12-04T14-41-17-636Z_{ID}.jsonl");
    let opens = |place: &str, header: Option<&str>| -> Value {
        let host = Host::new();
        let dir = host.path().join(place);
        std::fs::create_dir_all(&dir).unwrap();
        let file = dir.join(&name);
        if let Some(header) = header {
            std::fs::write(&file, header).unwrap();
        }
        let listing = read("inspect.json").replace(
            &format!("/home/user/lab/home/.omp/agent/sessions/--tmp-herdline-lab-labhost-work--/{name}"),
            &file.display().to_string(),
        );
        std::fs::write(host.path().join("inspect.json"), listing).unwrap();
        let core = connected(&host);
        let view: Value = serde_json::from_str(&core.take_view().unwrap()).unwrap();
        core.disconnect();
        let omp = pane(&view, OMP).clone();
        let agent = view["agents"]
            .as_array()
            .unwrap()
            .iter()
            .any(|a| a["pane"] == OMP && a["agent"] == "omp");
        assert!(agent, "{view}");
        // A pane that runs no omp stays Terminal, with the reason.
        assert_eq!(pane(&view, SHELL_PANE)["chat"], "identity_unknown");
        json!({"chat": omp["chat"], "file": omp["tern"]["omp_session_file"], "path": file.display().to_string()})
    };
    let sessions = ".omp/agent/sessions/-tmp";
    let header = format!("{{\"type\":\"session\",\"id\":\"{ID}\"}}\n");
    for written in [Some(header.as_str()), None] {
        let seen = opens(sessions, written);
        assert_eq!(seen["chat"], Value::Null, "{written:?}: {seen}");
        assert_eq!(seen["file"], seen["path"]);
    }
    // Outside omp's session roots, or a header naming another session: Terminal.
    let elsewhere = opens("elsewhere", Some(&header));
    assert_eq!(elsewhere["chat"], "identity_unknown");
    assert_eq!(elsewhere["file"], Value::Null);
    let other = opens(sessions, Some("{\"type\":\"session\",\"id\":\"other\"}\n"));
    assert_eq!(other["chat"], "identity_unknown");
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
    assert_eq!(capabilities["terminal.input"], Value::Null);
    assert_eq!(capabilities["tab.create"], Value::Null);
    assert_eq!(capabilities["terminal.resize"], "unsupported_backend");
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
    // A resize (the keyboard opening) is answered with a frame of the new grid at once,
    // although the host's screen text is unchanged: the phone never keeps a blank one.
    core.resize(session::options(80, 10, 9, 18)).unwrap();
    wait_for(&core, "resized frame", |e| matches!(e, UiEvent::Frame));
    let frame = core.take_frame().unwrap();
    assert_eq!(frame.rows, 10);
    // The cursor sits where the screen's text ends, so a tall pane's prompt stays in view.
    assert!(frame.cursor.visible);
    let text: String = frame.runs.iter().map(|run| run.text.as_str()).collect();
    assert!(text.contains("hellomock"), "{text}");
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

pub(super) fn calls(host: &Host) -> Vec<String> {
    std::fs::read_to_string(host.path().join("calls.log"))
        .unwrap_or_default()
        .lines()
        .map(str::to_owned)
        .collect()
}

fn connected(host: &Host) -> Core {
    let core = Core::connect_with(
        Arc::new(host.runner()),
        lines(host),
        session::options(80, 24, 9, 18),
        Theme::DARK,
    )
    .unwrap();
    wait_for(&core, "snapshot", |e| matches!(e, UiEvent::Snapshot));
    core
}

fn answer(core: &Core, what: &str) -> Value {
    let UiEvent::Response { response, .. } =
        wait_for(core, what, |e| matches!(e, UiEvent::Response { .. }))
    else {
        unreachable!()
    };
    response
}

#[test]
fn input_reaches_the_pane_in_order_and_keeps_dashes_out_of_the_cli() {
    use herdr_client::protocol::ClientPaneInputEvent as E;
    let key = |code, modifiers| E::Key {
        code,
        modifiers,
        kind: herdr_client::protocol::ClientKeyKind::Press,
        repeat_count: 1,
        shifted_codepoint: None,
        generated_text: None,
        tracks_release: false,
        physical_key_id: None,
        windows_record: None,
    };
    use herdr_client::protocol::ClientKeyCode as K;
    let ops = host::input_ops(&[
        E::TextCommit("-rf x".into()),
        key(K::Char('c'), 2),
        key(K::Esc, 0),
        key(K::BackTab, 0),
        key(K::Char('x'), 6),
        key(K::F(5), 0),
        E::Paste("a\nb".into()),
    ]);
    assert_eq!(
        ops,
        vec![
            host::InputOp::Text("-rf x".into()),
            host::InputOp::Keys(vec![
                "ctrl+c".into(),
                "Escape".into(),
                "shift+Tab".into(),
                "ctrl+alt+x".into(),
                "F5".into()
            ]),
            host::InputOp::Paste("a\nb".into()),
        ]
    );
    let script = host::send_bodies("7", &ops);
    assert_eq!(script.len(), 1, "{script:?}");
    assert!(script[0].contains("send 7 text -- '-rf x'"), "{script:?}");
    assert!(script[0].contains("send 7 paste -- 'a"), "{script:?}");
}

#[test]
fn typing_and_edits_go_to_tern_and_answer_after_the_listing_is_read() {
    let host = Host::new();
    let core = connected(&host);
    assert!(core.key(Some(OMP), 66, 0, None, false).unwrap());
    core.text_input(Some(OMP), "ls -l").unwrap();
    // A held key and fast typing are merged into few calls, never reordered.
    let deadline = Instant::now() + Duration::from_secs(10);
    while calls(&host).len() < 2 && Instant::now() < deadline {
        std::thread::sleep(Duration::from_millis(50));
    }
    let sent = calls(&host);
    assert!(
        sent.iter()
            .any(|c| c.contains(&format!("send {OMP} keys Enter"))),
        "{sent:?}"
    );
    assert!(sent.iter().any(|c| c.contains("text -- ls -l")), "{sent:?}");
    // A new tab in a session, named, becomes the answer's ids.
    core.request(
        "tab.create",
        json!({"workspace_id": "51539607553", "label": "build", "focus": true}),
    )
    .unwrap();
    let reply = answer(&core, "tab.create");
    assert_eq!(reply["result"]["root_pane"]["pane_id"], "905");
    let sent = calls(&host);
    assert!(
        sent.iter()
            .any(|c| c == "new tab 51539607553 --json" || c.starts_with("new tab 51539607553")),
        "{sent:?}"
    );
    assert!(
        sent.iter().any(|c| c.starts_with("rename 905 build")),
        "{sent:?}"
    );
    core.request(
        "pane.split",
        json!({"target_pane_id": OMP, "direction": "down"}),
    )
    .unwrap();
    assert_eq!(answer(&core, "split")["result"]["pane"]["pane_id"], "906");
    core.request("workspace.close", json!({"workspace_id": "51539607553"}))
        .unwrap();
    answer(&core, "kill");
    assert!(
        calls(&host)
            .iter()
            .any(|c| c.starts_with("kill session 51539607553"))
    );
    core.request("pane.rename", json!({"pane_id": OMP, "label": "x"}))
        .unwrap();
    assert_eq!(answer(&core, "refusal")["error"]["reason"], "unsupported");
    // Input to a pane that has ended goes nowhere.
    let before = calls(&host).len();
    core.text_input(Some("85899345922"), "nope").unwrap();
    std::thread::sleep(Duration::from_millis(400));
    assert_eq!(calls(&host).len(), before);
    core.disconnect();
}

#[test]
fn a_composer_insert_is_a_paste_and_a_submit_is_chats_alone() {
    let host = Host::new();
    let core = connected(&host);
    let check: Value = serde_json::from_str(&core.composer_check(OMP, None).unwrap()).unwrap();
    assert_eq!(check["insert"]["ok"], true);
    assert_eq!(check["send"]["ok"], false);
    let check: Value = serde_json::from_str(&core.composer_check("nope", None).unwrap()).unwrap();
    assert_eq!(check["insert"]["reason"], "pane_missing");
    assert!(core.request("nope", json!({})).is_err());
    core.disconnect();
}

#[test]
fn omp_title_and_a_finished_turn_refine_working() {
    let mut info: model::PaneInfo =
        serde_json::from_value(json!({"pane": 1, "working": true, "title": "π ! fix it"})).unwrap();
    assert_eq!(view::status(Some(&info), None, false), Some("blocked"));
    info.title = Some("π : fix it".into());
    assert_eq!(view::status(Some(&info), None, false), Some("working"));
    info.working = false;
    assert_eq!(view::status(Some(&info), None, true), Some("done"));
    assert_eq!(view::status(Some(&info), None, false), Some("idle"));
    assert_eq!(view::status(Some(&info), Some(0), true), None);
}

fn report(process: &str, inspect: &str, args: [&str; 4]) -> (Option<i32>, String) {
    use std::io::Write;
    let mut child = std::process::Command::new("python3")
        .arg("-c")
        .arg(crate::host_assets::TRANSCRIPT_TERN_REPORT)
        .args(args)
        .stdin(std::process::Stdio::piped())
        .stdout(std::process::Stdio::piped())
        .spawn()
        .unwrap();
    child
        .stdin
        .take()
        .unwrap()
        .write_all(format!("{process}\n@@inspect\n{inspect}").as_bytes())
        .unwrap();
    let out = child.wait_with_output().unwrap();
    (out.status.code(), String::from_utf8(out.stdout).unwrap())
}

#[test]
fn a_pane_is_reported_only_while_it_is_still_the_confirmed_omp() {
    let process = r#"{"foreground":{"pid":42,"name":"omp"}}"#;
    let inspect = r#"{"panes":[{"pane":7,"exited":null,"omp_session_file":"/h/s_1.jsonl","working":true,"title":"π ! x"}]}"#;
    let (code, out) = report(process, inspect, ["omp", "/h/s_1.jsonl", "42", "7"]);
    assert_eq!(code, Some(0));
    let (pane, rest) = out.split_once("\n@@proc\n").unwrap();
    let pane: Value = serde_json::from_str(pane).unwrap();
    assert_eq!(pane["result"]["pane"]["agent_status"], "blocked");
    assert_eq!(
        pane["result"]["pane"]["agent_session"]["value"],
        "/h/s_1.jsonl"
    );
    assert!(rest.contains("\"pid\": 42"));
    // Another process, another file or an ended pane are not the claim.
    assert_eq!(
        report(process, inspect, ["omp", "/h/s_1.jsonl", "43", "7"]).0,
        Some(3)
    );
    assert_eq!(
        report(process, inspect, ["omp", "/h/s_2.jsonl", "42", "7"]).0,
        Some(3)
    );
    let ended = inspect.replace("null", "0");
    assert_eq!(
        report(process, &ended, ["omp", "/h/s_1.jsonl", "42", "7"]).0,
        Some(3)
    );
}

const SHELL_PANE: &str = "55834574851";

fn start(core: &Core, kind: &str, pane: &str) -> Value {
    let boot = lock(&core.shared.boot).clone().unwrap();
    let request = json!({"boot": boot, "kind": kind, "pane": pane, "tab": "1", "terminal": pane, "name": "x"});
    serde_json::from_str(&core.start_agent(&request.to_string()).unwrap()).unwrap()
}

fn fake_agent(host: &Host, name: &str) {
    let bin = host.path().join("bin").join(name);
    std::fs::write(&bin, "#!/bin/sh\n").unwrap();
    std::fs::set_permissions(&bin, std::os::unix::fs::PermissionsExt::from_mode(0o755)).unwrap();
}

#[test]
fn a_program_is_typed_into_the_new_tabs_shell_and_confirmed_by_its_foreground() {
    let host = Host::new();
    fake_agent(&host, "claude");
    let core = connected(&host);
    // After the line is typed the pane's foreground is the program.
    let shell = read(&format!("process/{SHELL_PANE}.json"));
    std::fs::write(
        host.path().join("after-run.json"),
        shell.replace("\"name\": \"zsh\"", "\"name\": \"claude\""),
    )
    .unwrap();
    let reply = start(&core, "claude", SHELL_PANE);
    assert_eq!(reply["started"], true, "{reply}");
    let typed: Vec<_> = calls(&host)
        .into_iter()
        .filter(|call| call.starts_with("run "))
        .collect();
    assert_eq!(typed.len(), 1, "{typed:?}");
    assert!(typed[0].contains("claude"), "{typed:?}");
    core.disconnect();
}

#[test]
fn a_launch_that_does_not_happen_says_why() {
    let host = Host::new();
    let core = connected(&host);
    // A program the host does not have.
    let reply = start(&core, "nonesuch", SHELL_PANE);
    assert_eq!(
        (reply["started"].clone(), reply["reason"].clone()),
        (json!(false), json!("not_found"))
    );
    // A pane whose foreground is a program is never typed over.
    fake_agent(&host, "claude");
    let reply = start(&core, "claude", OMP);
    assert_eq!(reply["reason"], "pane_busy", "{reply}");
    assert!(calls(&host).iter().all(|call| !call.starts_with("run ")));
    core.disconnect();
}

#[test]
fn omp_is_one_launcher_that_starts_with_chat() {
    let host = Host::new();
    fake_agent(&host, "omp");
    fake_agent(&host, "claude");
    let core = connected(&host);
    let listed: Value = serde_json::from_str(&core.agent_launchers().unwrap()).unwrap();
    let launchers = listed["launchers"].as_array().unwrap();
    let omp: Vec<_> = launchers
        .iter()
        .filter(|launcher| {
            launcher["label"]
                .as_str()
                .is_some_and(|label| label.eq_ignore_ascii_case("omp"))
        })
        .collect();
    assert_eq!(omp.len(), 1, "{launchers:?}");
    // Where the bundled runtime can be staged (an SSH session) the one choice is
    // omp with Chat; this runner has none, so it is the program itself.
    assert_eq!(omp[0]["label"], "omp");
    core.disconnect();
}

#[test]
fn a_shell_that_has_not_drawn_its_prompt_is_not_typed_into() {
    let mut prompt = Prompt::default();
    assert!(!prompt.settled(""), "a blank screen is no prompt");
    assert!(!prompt.settled("last login"), "a screen that just changed");
    assert!(!prompt.settled("last login"));
    assert!(prompt.settled("last login"), "the same screen twice more");
    assert!(
        !prompt.settled("last login\n% "),
        "output again starts over"
    );
}

#[test]
fn a_prompt_with_a_clock_on_its_last_line_still_settles() {
    let mut prompt = Prompt::default();
    let reads = [
        "motd\nuser@host ~ 12:00:01",
        "motd\nuser@host ~ 12:00:02",
        "motd\nuser@host ~ 12:00:03",
    ];
    let settled: Vec<bool> = reads.iter().map(|screen| prompt.settled(screen)).collect();
    assert_eq!(settled, [false, false, true]);
}

#[test]
fn a_login_shell_or_a_less_common_one_is_a_shell_to_type_into() {
    let report = |name: &str| model::ProcessReport {
        child: Some(model::Process {
            pid: 10,
            name: name.to_owned(),
            argv: vec![],
            cwd: None,
            screen: None,
        }),
        foreground: Some(model::Process {
            pid: 10,
            name: name.to_owned(),
            argv: vec![],
            cwd: None,
            screen: None,
        }),
    };
    for shell in ["-zsh", "/bin/bash", "ksh", "nu", "xonsh"] {
        assert!(shell_in_front(&report(shell)), "{shell}");
    }
    assert!(!shell_in_front(&report("omp")));
    assert!(!shell_in_front(&report("vim")));
}

#[test]
fn a_failed_launch_quotes_the_pane_only_when_it_said_something_new() {
    assert_eq!(
        said_after("% ", "% omp\nzsh: command not found: omp\n% "),
        Some("zsh: command not found: omp".to_owned())
    );
    assert_eq!(said_after("% ", "% omp"), None);
    assert_eq!(said_after("user@host ~ %", "user@host ~ %"), None);
}

#[test]
fn a_restart_types_the_omps_own_screen_choice_again() {
    assert_eq!(
        launch_line(Some("0"), Some("/run/x"), "omp -c"),
        "PI_TUI_NATIVE='0' XDG_RUNTIME_DIR='/run/x' omp -c"
    );
    assert_eq!(launch_line(None, None, "omp -c"), "omp -c");
}

#[test]
fn a_restart_keeps_the_command_line_and_loads_the_staged_hook() {
    let argv = |words: &[&str]| {
        words
            .iter()
            .map(|word| word.to_string())
            .collect::<Vec<_>>()
    };
    let old = argv(&[
        "/h/.bun/bin/omp",
        "-e",
        "/h/.herdline-chat/aa/herdline-core.ts",
        "-e",
        "/h/.herdline-chat/aa/herdline-ingress.ts",
        "--resume=/s/x.jsonl",
    ]);
    assert_eq!(
        rehook(
            &old,
            "/h/.herdline-chat/bb/herdline-core.ts",
            "/h/.herdline-chat/bb/herdline-ingress.ts"
        ),
        argv(&[
            "/h/.bun/bin/omp",
            "-e",
            "/h/.herdline-chat/bb/herdline-core.ts",
            "-e",
            "/h/.herdline-chat/bb/herdline-ingress.ts",
            "--resume=/s/x.jsonl"
        ]),
    );
    // A bare omp comes back with Chat; the user's own extensions stay.
    let bare = argv(&["omp", "-e", "/mine/ext.ts", "--model", "m"]);
    assert_eq!(
        rehook(&bare, "/c/core.ts", "/c/ingress.ts"),
        argv(&[
            "omp",
            "-e",
            "/c/core.ts",
            "-e",
            "/c/ingress.ts",
            "-e",
            "/mine/ext.ts",
            "--model",
            "m"
        ]),
    );
}

#[test]
fn a_restart_is_refused_with_its_reason_where_it_cannot_be_done() {
    let host = Host::new();
    let core = connected(&host);
    let said =
        |pane: &str| -> Value { serde_json::from_str(&core.restart_agent(pane).unwrap()).unwrap() };
    // A shell is not omp.
    assert_eq!(said(SHELL_PANE)["reason"], "not_omp");
    // omp started by bun is not a command a restart can type again.
    assert_eq!(said("not a pane")["reason"], "not_omp");
    core.disconnect();
}

/// A host whose commands wait while the gate is shut: the pump stuck in one.
struct Gated {
    host: LocalRunner,
    open: std::sync::Mutex<bool>,
    turn: std::sync::Condvar,
    /// A command is waiting at the shut gate.
    held: std::sync::atomic::AtomicBool,
}

impl Runner for Gated {
    fn run(
        &self,
        command: String,
        timeout: Duration,
        limit: usize,
    ) -> crate::Result<crate::ssh::Output> {
        let mut open = self.open.lock().unwrap();
        while !*open {
            self.held.store(true, std::sync::atomic::Ordering::Release);
            open = self.turn.wait(open).unwrap();
        }
        drop(open);
        self.host.run(command, timeout, limit)
    }
}

impl Gated {
    fn set(&self, open: bool) {
        *self.open.lock().unwrap() = open;
        self.turn.notify_all();
    }
}

/// Tern over the fake `tern` host, behind a [`Gated`] runner, its omp pane an
/// idle omp started from a shell: everything a restart asks of it but the box.
struct Fake {
    core: Core,
    host: Host,
    gate: Arc<Gated>,
    events: crossbeam_channel::Sender<Incoming>,
}

impl Fake {
    fn new() -> Self {
        let host = Host::new();
        let mut listing: Value = serde_json::from_str(&read("inspect.json")).unwrap();
        for info in listing["panes"].as_array_mut().unwrap() {
            if info["pane"].as_u64() == OMP.parse().ok() {
                info["working"] = json!(false);
            }
        }
        std::fs::write(host.path().join("inspect.json"), listing.to_string()).unwrap();
        let report = json!({"pane": 1, "child": {"pid": 100, "name": "zsh", "argv": ["zsh"]},
            "group": 200, "foreground": {"pid": 200, "name": "omp", "argv": ["omp"], "cwd": "/w"}});
        std::fs::write(host.path().join(format!("fg-{OMP}.json")), report.to_string()).unwrap();
        let gate = Arc::new(Gated {
            host: host.runner(),
            open: std::sync::Mutex::new(true),
            turn: std::sync::Condvar::new(),
            held: std::sync::atomic::AtomicBool::new(false),
        });
        let (events, lines) = bounded(64);
        events
            .send(Incoming::Line("HERDLINE_TERN tern 0.9.36 (7123a24)".into()))
            .unwrap();
        for line in read("events.txt").lines().take(8) {
            events.send(Incoming::Line(line.to_owned())).unwrap();
        }
        let core = Core::connect_with(
            gate.clone(),
            lines,
            session::options(80, 24, 9, 18),
            Theme::DARK,
        )
        .unwrap();
        Self {
            core,
            host,
            gate,
            events,
        }
    }

    /// The daemon run the pump read, once it has.
    fn boot(&self) -> String {
        let deadline = Instant::now() + Duration::from_secs(20);
        loop {
            if let Some(boot) = lock(&self.core.shared.boot).clone() {
                return boot;
            }
            assert!(Instant::now() < deadline, "never connected");
            std::thread::sleep(Duration::from_millis(20));
        }
    }

    fn listings(&self) -> usize {
        std::fs::read_to_string(self.host.path().join("inspect.log"))
            .unwrap_or_default()
            .len()
    }
}

impl contract::Rig for Fake {
    fn backend(&self) -> &dyn crate::backend::Backend {
        &self.core
    }

    fn pane(&self) -> String {
        OMP.to_owned()
    }

    /// The pump stuck in a host command a keystroke made it run.
    fn stall(&self) -> String {
        self.boot();
        self.gate.set(false);
        self.core.text_input(Some(OMP), "k").unwrap();
        let deadline = Instant::now() + Duration::from_secs(20);
        while !self.gate.held.load(std::sync::atomic::Ordering::Acquire) {
            assert!(Instant::now() < deadline, "the pump never ran a command");
            std::thread::sleep(Duration::from_millis(20));
        }
        "k".to_owned()
    }

    fn release(&self) {
        self.gate.set(true);
    }

    fn typed(&self) -> String {
        calls(&self.host)
            .iter()
            .filter_map(|call| call.strip_prefix(&format!("send {OMP} text -- ")))
            .collect()
    }

    /// Tern's own capture of the pane, drawn while a terminal view is on screen.
    fn show(&self, screen: &str) {
        std::fs::write(self.host.path().join(format!("screen-{OMP}.txt")), screen).unwrap();
        self.core.set_visible(true);
        let mark = screen
            .lines()
            .rfind(|line| line.chars().any(char::is_alphanumeric))
            .unwrap()
            .trim_matches(|c: char| !c.is_alphanumeric());
        let deadline = Instant::now() + Duration::from_secs(20);
        while Instant::now() < deadline {
            if self.core.next_event(Duration::from_millis(100)).is_some()
                && let Some(frame) = self.core.take_frame()
                && frame.text((0, 0), (frame.cols - 1, frame.rows - 1)).contains(mark)
            {
                return;
            }
        }
        panic!("{mark} never shown");
    }

    fn restart_lines(&self) -> Vec<String> {
        calls(&self.host)
            .into_iter()
            .filter(|call| call.starts_with("send ") || call.starts_with("run "))
            .collect()
    }

    /// The pump's first listing is the connection's own; later ones are asked
    /// for by an event and waited for.
    fn publish_view(&self) {
        let before = self.listings();
        if before == 0 {
            return;
        }
        self.events
            .send(Incoming::Line(r#"{"event":"layout_changed","by":1}"#.into()))
            .unwrap();
        let deadline = Instant::now() + Duration::from_secs(20);
        while self.listings() == before {
            assert!(Instant::now() < deadline, "the pump never listed again");
            std::thread::sleep(Duration::from_millis(20));
        }
        std::thread::sleep(Duration::from_millis(300));
    }

    /// Uploads need the command channel, which a local runner has none of:
    /// one is given once the pump has connected.
    fn begin(&self) -> String {
        let boot = self.boot();
        *lock(&self.core.shared.exec) = Some(crate::ssh::Exec::local(vec![
            ("HOME".to_owned(), self.host.path().display().to_string()),
            ("PATH".to_owned(), "/usr/bin:/bin".to_owned()),
        ]));
        contract::begin("default", &boot, OMP)
    }

    fn claim(&self, pane: &str) -> Option<crate::transcript::Identity> {
        let core = contract::instance(pane);
        lock(&self.core.shared.index)
            .instances
            .insert(pane.to_owned(), core.clone());
        Some(core.identity)
    }
}

#[test]
fn typing_on_a_full_queue_lands_as_a_prefix_without_gaps() {
    contract::typing_on_a_full_queue_lands_as_a_prefix_without_gaps(&Fake::new());
}

#[test]
fn an_unchanged_view_is_not_announced_again() {
    contract::an_unchanged_view_is_not_announced_again(&Fake::new());
}

#[test]
fn a_restart_types_nothing_into_a_box_that_holds_a_draft() {
    contract::a_restart_types_nothing_into_a_box_that_holds_a_draft(&Fake::new());
}

#[test]
fn a_disconnect_cancels_the_links_uploads() {
    contract::a_disconnect_cancels_the_links_uploads(&Fake::new());
}

#[test]
fn a_watch_follows_the_source_its_read_does() {
    contract::a_watch_follows_the_source_its_read_does(&Fake::new());
}

/// Once the box is empty the draft no longer refuses: this host stages no
/// runtime, so the restart stops there, still before anything is typed.
#[test]
fn an_emptied_box_restarts_up_to_staging_the_runtime() {
    use crate::composer::tests::EMPTY;
    use contract::Rig as _;
    let fake = Fake::new();
    fake.show(EMPTY);
    let said: Value = serde_json::from_str(&fake.core.restart_agent(OMP).unwrap()).unwrap();
    assert_eq!(said["reason"], "did_not_start");
    assert!(fake.restart_lines().is_empty(), "{:?}", fake.restart_lines());
}
