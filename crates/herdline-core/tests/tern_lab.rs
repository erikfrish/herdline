//! End to end against a real Tern daemon, opt-in: it needs the sandboxed lab
//! of `scripts/tern-lab-e2e.sh`, which sets `HERDLINE_TERN_LAB_ENTER` (the
//! program that runs a command inside the lab) and fills the daemon with
//! three sessions, a split tab, exited panes and an omp pane. Without that
//! variable the test does nothing. It reads only; never point it at a daemon
//! you care about.
#![allow(clippy::unwrap_used, clippy::expect_used)]

use herdline_core::{
    session,
    session::UiEvent,
    session::Session,
    tern::LocalRunner,
    theme::Theme,
};
use serde_json::Value;
use std::time::{Duration, Instant};

fn wait(core: &Session, what: &str, mut accept: impl FnMut(&UiEvent) -> bool) {
    let deadline = Instant::now() + Duration::from_secs(60);
    while Instant::now() < deadline {
        if let Some(event) = core.next_event(Duration::from_millis(200)) {
            if accept(&event) {
                return;
            }
            if let UiEvent::Disconnected { reason } = &event {
                panic!("disconnected while waiting for {what}: {reason}");
            }
        }
    }
    panic!("no {what} in 60 s");
}

#[test]
fn the_labs_sessions_tabs_splits_and_panes_are_mapped() {
    let Ok(enter) = std::env::var("HERDLINE_TERN_LAB_ENTER") else {
        eprintln!("HERDLINE_TERN_LAB_ENTER not set: skipped");
        return;
    };
    let runner = LocalRunner {
        env: None,
        wrapper: Some(vec![enter]),
        no_socket: false,
    };
    let core = Session::tern_local(runner, session::options(100, 40, 9, 18), Theme::DARK).unwrap();
    wait(&core, "connected", |e| {
        matches!(e, UiEvent::Connected { .. })
    });
    wait(&core, "snapshot", |e| matches!(e, UiEvent::Snapshot));
    let view: Value = serde_json::from_str(&core.take_view().unwrap()).unwrap();
    println!("{}", serde_json::to_string_pretty(&view).unwrap());
    let spaces: Vec<&str> = view["workspaces"]
        .as_array()
        .unwrap()
        .iter()
        .map(|space| space["label"].as_str().unwrap())
        .collect();
    assert_eq!(spaces, ["alpha", "beta", "gamma"]);
    let panes = view["panes"].as_array().unwrap();
    let by = |pred: &dyn Fn(&Value) -> bool| panes.iter().filter(|pane| pred(pane)).count();
    assert!(by(&|p| p["tern"]["exited"] == 3) == 1, "exit 3 pane");
    assert!(by(&|p| p["tern"]["exited"] == 5) == 1, "exit 5 pane");
    assert!(
        by(&|p| p["tern"]["keep_open"] == true) >= 1,
        "keep-open pane"
    );
    let omp = panes
        .iter()
        .find(|pane| {
            view["agents"]
                .as_array()
                .unwrap()
                .iter()
                .any(|a| a["pane"] == pane["id"] && a["agent"] == "omp")
        })
        .expect("the omp pane is an agent named omp");
    // Reported by Tern before omp wrote it; absent from the view until it exists.
    println!("omp pane: {omp}");
    let split = view["tabs"]
        .as_array()
        .unwrap()
        .iter()
        .find(|tab| tab["layout"]["split"].is_object())
        .expect("a split tab");
    assert!(split["layout"]["split"]["a"].is_object());
    core.set_visible(true);
    wait(&core, "frame", |e| matches!(e, UiEvent::Frame));
    let frame = core.take_frame().unwrap();
    assert!(frame.cols > 0 && !frame.panes.is_empty());
    core.disconnect();
}

/// Opt-in: against a real daemon (`HERDLINE_TERN_LIVE=1`), create an `hl-` session, type into
/// it through the backend and time how long a keystroke takes to show in a frame. The
/// session is closed at the end; nothing else of the daemon is touched.
#[test]
fn typing_shows_in_a_frame_within_a_moment_on_a_live_daemon() {
    if std::env::var("HERDLINE_TERN_LIVE").is_err() {
        eprintln!("HERDLINE_TERN_LIVE not set: skipped");
        return;
    }
    let tern = std::env::var("HOME").unwrap() + "/.local/bin/tern";
    let made = std::process::Command::new(&tern)
        .args(["new", "session", "hl-latency", "--json"])
        .output()
        .unwrap();
    let made: Value = serde_json::from_slice(&made.stdout).unwrap();
    let (session, block) = (made["session"].to_string(), made["block"].to_string());
    let core = Session::tern_local(
        LocalRunner::default(),
        session::options(100, 40, 9, 18),
        Theme::DARK,
    )
    .unwrap();
    wait(&core, "snapshot", |e| matches!(e, UiEvent::Snapshot));
    core.set_visible(true);
    core.request("pane.focus", serde_json::json!({"pane_id": block}))
        .unwrap();
    wait(&core, "frame", |e| matches!(e, UiEvent::Frame));
    std::thread::sleep(Duration::from_secs(2));
    let mut times = Vec::new();
    for n in 0..8 {
        let word = format!("k{n}x{}", "z".repeat(n));
        while core.take_frame().is_some() && core.next_event(Duration::from_millis(1)).is_some() {}
        let started = Instant::now();
        core.text_input(Some(&block), &word).unwrap();
        loop {
            wait(&core, "frame", |e| matches!(e, UiEvent::Frame));
            let frame = core.take_frame().unwrap();
            let text: String = frame.runs.iter().map(|run| run.text.as_str()).collect();
            if text.contains(&word) {
                times.push(started.elapsed().as_millis());
                break;
            }
        }
        std::thread::sleep(Duration::from_millis(700));
    }
    core.disconnect();
    let _ = std::process::Command::new(&tern)
        .args(["kill", "session", &session])
        .output();
    println!("keystroke to frame, ms: {times:?}");
    assert!(times.iter().all(|ms| *ms < 3000), "{times:?}");
}

// ---- the daemon-socket transport, against the sandbox daemon ------------------

fn lab() -> Option<(String, std::path::PathBuf)> {
    let enter = std::env::var("HERDLINE_TERN_LAB_ENTER").ok()?;
    let dir = std::path::Path::new(&enter).parent()?.to_path_buf();
    Some((enter, dir))
}

fn lab_tern(dir: &std::path::Path, args: &[&str]) -> String {
    let out = std::process::Command::new(dir.join("tern.sh"))
        .args(args)
        .output()
        .unwrap();
    String::from_utf8_lossy(&out.stdout).into_owned()
}

fn pane_size(dir: &std::path::Path, block: &str) -> (u64, u64) {
    let all: Value = serde_json::from_str(&lab_tern(dir, &["inspect", "--json"])).unwrap();
    let pane = all["panes"]
        .as_array()
        .unwrap()
        .iter()
        .find(|pane| pane["pane"] == block.parse::<u64>().unwrap())
        .unwrap();
    (
        pane["cols"].as_u64().unwrap(),
        pane["rows"].as_u64().unwrap(),
    )
}

/// What the phone draws: its text, its size and whether its cursor shows.
struct Drawn {
    text: String,
    size: (u16, u16),
    cursor: bool,
}

fn screen_text(core: &Session) -> Drawn {
    let Some(frame) = core.take_frame() else {
        return Drawn {
            text: String::new(),
            size: (0, 0),
            cursor: false,
        };
    };
    let text = (0..frame.rows)
        .map(|row| frame.text((0, row), (frame.cols.saturating_sub(1), row)))
        .collect::<Vec<_>>()
        .join("\n");
    Drawn {
        text,
        size: (frame.cols, frame.rows),
        cursor: frame.cursor.visible,
    }
}

fn until(core: &Session, what: &str, mut done: impl FnMut(&Drawn) -> bool) {
    let deadline = Instant::now() + Duration::from_secs(20);
    let mut last = String::new();
    while Instant::now() < deadline {
        core.next_event(Duration::from_millis(5));
        let drawn = screen_text(core);
        if !drawn.text.is_empty() {
            if done(&drawn) {
                return;
            }
            last = drawn.text;
        }
    }
    panic!("no {what} in 20 s; last screen:\n{last}");
}

/// Opt-in (needs the lab daemon): a pane shown through the daemon's socket is
/// live. Typing reaches it as keys and text, output streams back without any
/// `tern capture`, a full-screen program draws with its cursor, and the phone's
/// own size becomes the pane's, then the pane's old size is put back. Keystroke
/// to frame latency is printed.
#[test]
fn a_pane_over_the_daemon_socket_is_live_sized_and_fast() {
    let Some((enter, dir)) = lab() else {
        eprintln!("HERDLINE_TERN_LAB_ENTER not set: skipped");
        return;
    };
    let made: Value = serde_json::from_str(&lab_tern(
        &dir,
        &[
            "new",
            "session",
            &format!("hl-live-{}", std::process::id()),
            "--json",
            "--",
            "sh",
            "-c",
            "stty -echo -icanon; exec cat",
        ],
    ))
    .unwrap();
    let (session, block) = (made["session"].to_string(), made["block"].to_string());
    assert_eq!(pane_size(&dir, &block), (80, 24));
    let runner = LocalRunner {
        env: None,
        wrapper: Some(vec![enter]),
        no_socket: false,
    };
    let core = Session::tern_local(runner, session::options(61, 17, 9, 18), Theme::DARK).unwrap();
    wait(&core, "snapshot", |e| matches!(e, UiEvent::Snapshot));
    core.request("pane.focus", serde_json::json!({"pane_id": block}))
        .unwrap();
    core.set_visible(true);
    // The phone's 61x17 is the pane's size now, not Tern's 80x24.
    let started = Instant::now();
    while pane_size(&dir, &block) != (61, 17) {
        assert!(
            started.elapsed() < Duration::from_secs(20),
            "pane not sized"
        );
        std::thread::sleep(Duration::from_millis(50));
    }
    let mut times = Vec::new();
    // Let the snapshot land, then type words and time each to its frame.
    std::thread::sleep(Duration::from_millis(800));
    for n in 0..20 {
        let word = format!("k{n}w{}", "q".repeat(n % 7));
        let _ = screen_text(&core);
        let sent = Instant::now();
        core.text_input(Some(&block), &word).unwrap();
        until(&core, "typed word", |d| d.text.contains(&word));
        times.push(sent.elapsed().as_micros());
        core.text_input(Some(&block), "\n").unwrap();
    }
    times.sort_unstable();
    println!(
        "keystroke to frame over the socket, us: min {} median {} max {} ({times:?})",
        times[0],
        times[times.len() / 2],
        times[times.len() - 1]
    );
    assert!(times[times.len() / 2] < 150_000, "{times:?}");

    // The phone rotates: the pane follows.
    core.resize(session::options(70, 20, 9, 18)).unwrap();
    let started = Instant::now();
    while pane_size(&dir, &block) != (70, 20) {
        assert!(
            started.elapsed() < Duration::from_secs(20),
            "resize not applied"
        );
        std::thread::sleep(Duration::from_millis(50));
    }
    until(&core, "frame at the new size", |d| d.size == (70, 20));

    // A full-screen program: vim draws its tildes and shows its cursor.
    let vim = lab_tern(
        &dir,
        &[
            "new", "tab", &session, "--json", "--", "vim", "-u", "NONE", "-i", "NONE", "-n",
        ],
    );
    let vim: Value = serde_json::from_str(&vim).unwrap();
    let vim_block = vim["block"].to_string();
    // The listing learns of the new tab from the daemon's event.
    std::thread::sleep(Duration::from_millis(1500));
    core.request("pane.focus", serde_json::json!({"pane_id": vim_block}))
        .unwrap();
    until(&core, "vim", |d| {
        d.text.lines().filter(|line| line.starts_with('~')).count() > 10 && d.cursor
    });
    core.text_input(Some(&vim_block), "ihello from vim")
        .unwrap();
    until(&core, "vim insert", |d| d.text.contains("hello from vim"));
    assert_eq!(pane_size(&dir, &vim_block), (70, 20));

    core.disconnect();
    // The pane is left as it was found.
    let started = Instant::now();
    while pane_size(&dir, &block) != (80, 24) {
        assert!(
            started.elapsed() < Duration::from_secs(10),
            "size not restored"
        );
        std::thread::sleep(Duration::from_millis(100));
    }
    lab_tern(&dir, &["kill", "session", &session]);
}

/// Opt-in: with the socket withheld the same backend runs on the CLI, and
/// keeps the size Tern gave the pane.
#[test]
fn without_the_socket_the_cli_transport_still_shows_the_pane() {
    let Some((enter, dir)) = lab() else {
        eprintln!("HERDLINE_TERN_LAB_ENTER not set: skipped");
        return;
    };
    let made: Value = serde_json::from_str(&lab_tern(
        &dir,
        &[
            "new",
            "session",
            &format!("hl-cli-{}", std::process::id()),
            "--json",
            "--",
            "sh",
            "-c",
            "stty -echo -icanon; exec cat",
        ],
    ))
    .unwrap();
    let (session, block) = (made["session"].to_string(), made["block"].to_string());
    let runner = LocalRunner {
        env: None,
        wrapper: Some(vec![enter]),
        no_socket: true,
    };
    let core = Session::tern_local(runner, session::options(61, 17, 9, 18), Theme::DARK).unwrap();
    wait(&core, "snapshot", |e| matches!(e, UiEvent::Snapshot));
    core.request("pane.focus", serde_json::json!({"pane_id": block}))
        .unwrap();
    core.set_visible(true);
    std::thread::sleep(Duration::from_millis(600));
    let mut times = Vec::new();
    for n in 0..5 {
        let word = format!("cli{n}x");
        let _ = screen_text(&core);
        let sent = Instant::now();
        core.text_input(Some(&block), &word).unwrap();
        until(&core, "typed text", |d| d.text.contains(&word));
        times.push(sent.elapsed().as_millis());
        core.text_input(Some(&block), "\n").unwrap();
        std::thread::sleep(Duration::from_millis(700));
    }
    println!("keystroke to frame over the CLI, ms: {times:?}");
    assert_eq!(pane_size(&dir, &block), (80, 24));
    core.disconnect();
    lab_tern(&dir, &["kill", "session", &session]);
}

// ---- the same, over real SSH -------------------------------------------------

/// Opt-in: `HERDLINE_TERN_SSH_PORT` (and `_KEY`, `_USER`, `_FINGERPRINT`) name an
/// SSH server whose account reaches the lab daemon's socket (the lab's
/// `scripts/tern-ssh-e2e.sh` starts two: one that allows stream-local
/// forwarding and one that forbids it). Types into a pane through the russh
/// session and reports which transport carried it by whether the pane could be
/// sized, plus keystroke-to-frame latency over the SSH channel.
fn live_over_ssh(port_var: &str) {
    let (Ok(port), Ok(key), Ok(user), Ok(fingerprint), Some((_, dir))) = (
        std::env::var(port_var),
        std::env::var("HERDLINE_TERN_SSH_KEY"),
        std::env::var("HERDLINE_TERN_SSH_USER"),
        std::env::var("HERDLINE_TERN_SSH_FINGERPRINT"),
        lab(),
    ) else {
        eprintln!("{port_var} (or its companions) not set: skipped");
        return;
    };
    let made: Value = serde_json::from_str(&lab_tern(
        &dir,
        &[
            "new",
            "session",
            &format!("hl-ssh-{}", std::process::id()),
            "--json",
            "--",
            "sh",
            "-c",
            "stty -echo -icanon; exec cat",
        ],
    ))
    .unwrap();
    let (session, block) = (made["session"].to_string(), made["block"].to_string());
    let route = herdline_core::ssh::Route {
        hops: vec![herdline_core::ssh::Hop {
            host: "127.0.0.1".into(),
            port: port.parse().unwrap(),
            user,
            credential: herdline_core::ssh::Credential::Key {
                private: zeroize::Zeroizing::new(std::fs::read_to_string(key).unwrap()),
                certificate: None,
            },
            pinned: Some(fingerprint),
        }],
        session: "default".into(),
        keepalive: Some(Duration::from_secs(15)),
    };
    let core = Session::connect(session::Config {
        backend: session::Backend::Tern,
        route,
        options: session::options(58, 15, 9, 18),
        theme: Theme::DARK,
        leave_herdr_config: false,
    })
    .unwrap();
    let mut live = false;
    wait(&core, "connected", |e| {
        if let UiEvent::Connected { capabilities, .. } = e {
            live = capabilities["terminal.resize"].is_null();
        }
        matches!(e, UiEvent::Connected { .. })
    });
    wait(&core, "snapshot", |e| matches!(e, UiEvent::Snapshot));
    assert!(live, "the pane's socket was not reached over SSH");
    core.request("pane.focus", serde_json::json!({"pane_id": block}))
        .unwrap();
    core.set_visible(true);
    let started = Instant::now();
    while pane_size(&dir, &block) != (58, 15) {
        assert!(
            started.elapsed() < Duration::from_secs(20),
            "pane not sized over SSH"
        );
        std::thread::sleep(Duration::from_millis(50));
    }
    std::thread::sleep(Duration::from_millis(800));
    let mut times = Vec::new();
    for n in 0..15 {
        let word = format!("s{n}w{}", "q".repeat(n % 5));
        let _ = screen_text(&core);
        let sent = Instant::now();
        core.text_input(Some(&block), &word).unwrap();
        until(&core, "typed word", |d| d.text.contains(&word));
        times.push(sent.elapsed().as_micros());
        core.text_input(Some(&block), "\n").unwrap();
    }
    times.sort_unstable();
    println!(
        "{port_var}: keystroke to frame over SSH, us: min {} median {} max {} ({times:?})",
        times[0],
        times[times.len() / 2],
        times[times.len() - 1]
    );
    core.disconnect();
    let started = Instant::now();
    while pane_size(&dir, &block) != (80, 24) {
        assert!(
            started.elapsed() < Duration::from_secs(10),
            "size not restored"
        );
        std::thread::sleep(Duration::from_millis(100));
    }
    lab_tern(&dir, &["kill", "session", &session]);
}

#[test]
fn over_ssh_with_stream_local_forwarding_the_pane_is_live() {
    live_over_ssh("HERDLINE_TERN_SSH_PORT");
}

#[test]
fn over_ssh_that_forbids_forwarding_the_relay_makes_it_live_too() {
    live_over_ssh("HERDLINE_TERN_SSH_NOFWD_PORT");
}
