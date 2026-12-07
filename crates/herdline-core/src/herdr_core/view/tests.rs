use super::*;

#[test]
fn aggregate_prefers_the_most_urgent_status() {
    assert_eq!(aggregate(["idle", "blocked", "working"]), "blocked");
    assert_eq!(aggregate(["done", "idle"]), "done");
    assert_eq!(aggregate(["unknown", "idle"]), "idle");
    assert_eq!(aggregate([]), "unknown");
}

#[test]
fn an_error_state_is_never_shown_as_idle() {
    assert_eq!(status(Some("error")), "unknown");
    assert_eq!(status(None), "unknown");
}

#[test]
fn a_pane_says_whether_its_program_runs_waits_or_ended() {
    use serde_json::json;
    let running = json!({"state": "live", "pid": 970});
    let waiting = json!({"state": "live", "pid": null, "reason": "stopped_by_restart"});
    let ended = json!({"state": "finished", "pid": 970, "reason": "stopped_by_restart"});
    assert_eq!(unsupported("terminal", false, Some(&running)), None);
    assert_eq!(
        unsupported("terminal", false, Some(&waiting)),
        Some("terminal_starting")
    );
    assert_eq!(
        unsupported("terminal", false, Some(&ended)),
        Some("terminal_finished")
    );
    assert_eq!(unsupported("terminal", false, None), Some("terminal_lost"));
    assert_eq!(unsupported("mod", false, Some(&running)), Some("mod_panel"));
    assert_eq!(unsupported("mod", false, None), Some("mod_panel"));
    // An omp-native block reads through its host; with none left it says its OMP ended,
    // never a desktop-only panel the phone has no use for.
    assert_eq!(unsupported("mod", true, Some(&running)), Some("mod_panel"));
    assert_eq!(unsupported("mod", true, None), Some(NATIVE_ENDED));
}

#[test]
fn a_working_agents_spinner_frames_leave_its_title() {
    // OMP's title while it works: "π", a Braille spinner frame, the session.
    let frames: Vec<_> = ["π ⠼ work", "π ⠇ work", "π ✻ work", "π ◐ work"]
        .iter()
        .map(|t| still_title(t))
        .collect();
    assert!(
        frames.windows(2).all(|pair| pair[0] == pair[1]),
        "{frames:?}"
    );
    // A title without one is passed on as it is, its marks and text kept.
    assert!(matches!(still_title("π ! work"), Cow::Borrowed("π ! work")));
}
