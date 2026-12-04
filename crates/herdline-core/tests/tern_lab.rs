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
    tern::{Core, LocalRunner},
    theme::Theme,
};
use serde_json::Value;
use std::time::{Duration, Instant};

fn wait(core: &Core, what: &str, mut accept: impl FnMut(&UiEvent) -> bool) {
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
    };
    let core = Core::connect_local(runner, session::options(100, 40, 9, 18), Theme::DARK).unwrap();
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
