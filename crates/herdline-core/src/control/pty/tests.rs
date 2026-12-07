use super::*;
use crate::agent::Agent;
use crate::composer::tests::rows;
use crate::transcript::Kind;

const W: Option<AgentStatus> = Some(AgentStatus::Working);

// OMP 18.18.3's empty box (composer fixture) under a working status row.
const OMP_WORKING: &str = "\
⠋ Working… (esc to interrupt)

╭── π  dia-proxy/claude-opus-5-5  bellterm-lab/work ────8%──╮
╰─                                                          ─╯
";

const OMP_DRAFT: &str = "\
╭── π  dia-proxy/claude-opus-5-5  bellterm-lab/work ────8%──╮
╰─ draft line one                                           ─╯
";

const PI_WORKING: &str = "\
─────────────────────────────────────────────

─────────────────────────────────────────────
/tmp/pi-obs/work
0.0%/0 (auto)                                                                            unknown
";

// Claude's mode row under its empty box, as Herdr's working rule reads it.
const CLAUDE_WORKING: &str = "\
✻ Thinking… (3s)
────────────────────────────────────────
❯
────────────────────────────────────────
  ⏵⏵ accept edits on (shift+tab to cycle) · esc to interrupt
";

// A permission dialog in place of the box: `esc to cancel` is its own.
const CLAUDE_DIALOG: &str = "\
────────────────────────────────────────
❯  Do you want to proceed? › Yes
────────────────────────────────────────
  ⏵⏵ accept edits on · esc to interrupt
";

const CODEX_WORKING: &str = "\
• Working (1m 02s • esc to interrupt)

› Ask Codex to do anything
";

const CODEX_REMAPPED: &str = "\
• Working (12s • ctrl+g to interrupt)

› Ask Codex to do anything
";

// Gemini 0.68.0 in a Herdr pane, read while it responds (rows cut short).
const GEMINI_WORKING: &str = "\
✦ tick 0 tick 1 tick 2 tick 3


 ⠙ Thinking... (esc to cancel, 4s)                     ? for shortcuts
────────────────────────────────────────
 Shift+Tab to accept edits
▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄
 >   Type your message or @path/to/file
▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀
 workspace (/directory)        sandbox        /model
 /tmp/dg1/work                 no sandbox     Auto
";

fn entry(role: &str, stop: Option<&str>) -> Entry {
    Entry {
        id: None,
        parent_id: None,
        offset: 0,
        end: 1,
        kind: Kind::Message,
        role: Some(role.to_owned()),
        blocks: Vec::new(),
        timestamp: None,
        usage: None,
        stop_reason: stop.map(str::to_owned),
        steer: None,
        subagent_ends: Vec::new(),
        model: None,
        provider: None,
    }
}

#[test]
fn only_a_working_agent_is_stopped() {
    for status in [
        None,
        Some(AgentStatus::Idle),
        Some(AgentStatus::Blocked),
        Some(AgentStatus::Done),
        Some(AgentStatus::Unknown),
    ] {
        assert_eq!(
            decide(Agent::Omp, status, &rows(OMP_WORKING)),
            Err(Refusal::NotWorking)
        );
    }
    assert_eq!(decide(Agent::Omp, W, &rows(OMP_WORKING)), Ok(Key::Esc));
}

#[test]
fn pinned_esc_needs_the_runtime_own_empty_box() {
    assert_eq!(decide(Agent::Pi, W, &rows(PI_WORKING)), Ok(Key::Esc));
    // Typed text or another view would take Esc first.
    assert_eq!(
        decide(Agent::Omp, W, &rows(OMP_DRAFT)),
        Err(Refusal::ScreenNotStoppable)
    );
    assert_eq!(
        decide(Agent::Omp, W, &rows("Select a model\n> one\n")),
        Err(Refusal::ScreenNotStoppable)
    );
}

#[test]
fn a_hint_presses_esc_only_as_the_runtime_draws_it_while_working() {
    assert_eq!(
        decide(Agent::Claude, W, &rows(CLAUDE_WORKING)),
        Ok(Key::Esc)
    );
    assert_eq!(
        decide(Agent::Claude, W, &rows(CLAUDE_DIALOG)),
        Err(Refusal::NoStopKey)
    );
    assert_eq!(decide(Agent::Codex, W, &rows(CODEX_WORKING)), Ok(Key::Esc));
    // A remapped key is not Esc; this core never presses another one.
    assert_eq!(
        decide(Agent::Codex, W, &rows(CODEX_REMAPPED)),
        Err(Refusal::NoStopKey)
    );
    // The words in a transcript row are not the live timer.
    assert_eq!(
        decide(Agent::Codex, W, &rows("press esc to interrupt)\n")),
        Err(Refusal::NoStopKey)
    );
}

#[test]
fn runtimes_without_a_read_screen_or_ref_get_no_key() {
    for agent in [Agent::Kimi, Agent::Hermes, Agent::OpenCode] {
        assert_eq!(
            decide(agent, W, &rows(CLAUDE_WORKING)),
            Err(Refusal::NoStopKey),
            "{agent:?}"
        );
    }
}

#[test]
fn gemini_is_stopped_only_with_its_timer_over_its_own_empty_box() {
    assert_eq!(
        decide(Agent::Gemini, W, &rows(GEMINI_WORKING)),
        Ok(Key::Esc)
    );
    let long = GEMINI_WORKING.replace("cancel, 4s)", "cancel, 1h 2m 3s)");
    assert_eq!(decide(Agent::Gemini, W, &rows(&long)), Ok(Key::Esc));
    // Only the default empty box is read as its own: shell mode and vim own
    // Esc, and a draft is not read as the box Esc passes through.
    for box_row in [
        " > ping one",
        " ! Type your shell command",
        " >   Press 'i' for INSERT mode.",
    ] {
        let screen = GEMINI_WORKING.replace(" >   Type your message or @path/to/file", box_row);
        assert_eq!(
            decide(Agent::Gemini, W, &rows(&screen)),
            Err(Refusal::NoStopKey),
            "{box_row}"
        );
    }
    // No timer: idle, or a confirmation dialog.
    let idle = GEMINI_WORKING.replace("⠙ Thinking... (esc to cancel, 4s)", "");
    assert_eq!(
        decide(Agent::Gemini, W, &rows(&idle)),
        Err(Refusal::NoStopKey)
    );
    let words = GEMINI_WORKING.replace("cancel, 4s)", "cancel, soon)");
    assert_eq!(
        decide(Agent::Gemini, W, &rows(&words)),
        Err(Refusal::NoStopKey)
    );
    // A focusable embedded shell may hold Esc; a waiting queue would be sent.
    let shell = GEMINI_WORKING.replace(
        "✦ tick 0 tick 1 tick 2 tick 3",
        "│ ⊷  Shell sleep 9 (Tab to focus)",
    );
    assert_eq!(
        decide(Agent::Gemini, W, &rows(&shell)),
        Err(Refusal::NoStopKey)
    );
    let queued = GEMINI_WORKING.replace(
        "✦ tick 0 tick 1 tick 2 tick 3",
        "  Queued (press ↑ to edit):\n    queued two",
    );
    assert_eq!(
        decide(Agent::Gemini, W, &rows(&queued)),
        Err(Refusal::NoStopKey)
    );
    assert!(!confirms(Agent::Gemini));
}

#[test]
fn only_an_aborted_assistant_turn_records_the_stop() {
    assert!(shows_stop(&[
        entry("user", None),
        entry("assistant", Some("aborted"))
    ]));
    assert!(!shows_stop(&[
        entry("assistant", Some("stop")),
        entry("assistant", Some("error"))
    ]));
    assert!(!shows_stop(&[entry("user", Some("aborted"))]));
    assert!(!shows_stop(&[]));
    assert!(confirms(Agent::Omp) && confirms(Agent::Pi));
    assert!(!confirms(Agent::Claude) && !confirms(Agent::Codex));
}

// QA X1: Chat reads OMP in w1:p1 while Herdr's shared surface (the desktop's
// tab) holds w1:p2. The stop decides on w1:p1's own `pane.read` screen.
#[test]
fn a_chat_stop_off_the_shared_surface_decides_on_the_panes_own_read_screen() {
    use crate::composer::Surface;
    use crate::composer::tests::{frame, registry, scroll};
    let working = registry(Some("omp"), W);
    let live = scroll(false, 40);
    let elsewhere = frame("w1:p2", OMP_WORKING);
    let off_tab = || Surface {
        frame: Some(&elsewhere),
        scroll: Some(&live),
        ..Surface::default()
    };
    assert!(!on_surface(&off_tab(), "w1:p1"));
    // `herdr pane read w1:p1 --source visible --format text`, as printed.
    let read = screen_rows(OMP_WORKING.as_bytes()).unwrap();
    assert_eq!(read, rows(OMP_WORKING));
    assert_eq!(
        admit(
            &working,
            &off_tab(),
            "boot-1",
            "w1:p1",
            Agent::Omp,
            Some(&read)
        ),
        Ok(Key::Esc)
    );
    // Every fence still holds over the read screen.
    assert_eq!(
        admit(&working, &off_tab(), "boot-1", "w1:p1", Agent::Omp, None),
        Err(Refusal::NotVisible)
    );
    assert_eq!(
        admit(
            &working,
            &off_tab(),
            "boot-2",
            "w1:p1",
            Agent::Omp,
            Some(&read)
        ),
        Err(Refusal::BootChanged)
    );
    assert_eq!(
        admit(
            &working,
            &off_tab(),
            "boot-1",
            "w1:p1",
            Agent::Pi,
            Some(&read)
        ),
        Err(Refusal::AgentChanged)
    );
    assert_eq!(
        admit(
            &working,
            &Surface {
                popup_open: true,
                ..off_tab()
            },
            "boot-1",
            "w1:p1",
            Agent::Omp,
            Some(&read)
        ),
        Err(Refusal::PopupOpen)
    );
    let back = scroll(true, 40);
    assert_eq!(
        admit(
            &working,
            &Surface {
                scroll: Some(&back),
                ..off_tab()
            },
            "boot-1",
            "w1:p1",
            Agent::Omp,
            Some(&read)
        ),
        Err(Refusal::Scrolled)
    );
    let idle = registry(Some("omp"), Some(AgentStatus::Idle));
    assert_eq!(
        admit(
            &idle,
            &off_tab(),
            "boot-1",
            "w1:p1",
            Agent::Omp,
            Some(&read)
        ),
        Err(Refusal::NotWorking)
    );
    let output = rows(&"output one\noutput two\n".repeat(6));
    assert_eq!(
        admit(
            &working,
            &off_tab(),
            "boot-1",
            "w1:p1",
            Agent::Omp,
            Some(&output)
        ),
        Err(Refusal::ScreenNotStoppable)
    );
    // No reply, or one cut at the read's room, is no screen.
    assert_eq!(screen_rows(b""), None);
    assert_eq!(screen_rows(&vec![b'a'; 64 * 1024 + 1]), None);
    // On the surface the frame decides, as before.
    let shown = frame("w1:p1", OMP_WORKING);
    let here = Surface {
        frame: Some(&shown),
        scroll: Some(&live),
        ..Surface::default()
    };
    assert!(on_surface(&here, "w1:p1"));
    assert_eq!(
        admit(&working, &here, "boot-1", "w1:p1", Agent::Omp, None),
        Ok(Key::Esc)
    );
}

// QA X1 off tab: desktop on w2:t1, Chat stops OMP in w4:p2. The key goes to
// w4:p2 by id, as Herdr's key name `esc`, and an error answer is no key.
#[test]
fn an_off_surface_stop_presses_esc_in_that_pane_and_an_error_sends_nothing() {
    let script = press_script("s1", "w4:p2", Key::Esc);
    let line = script.lines().last().unwrap();
    assert_eq!(
        line,
        r#"exec "$herdr" --session 's1' pane send-keys 'w4:p2' esc </dev/null"#
    );
    assert_eq!(press_outcome(Some(0)), Press::Pressed);
    for unsent in [1, 2, 4] {
        assert_eq!(press_outcome(Some(unsent)), Press::Unsent);
    }
    for unknown in [None, Some(124), Some(137)] {
        assert_eq!(press_outcome(unknown), Press::Unknown);
    }
}

// OMP 19.4.2 at work in a herdr-core terminal, 200 columns, as the core reads
// its live screen (`terminal.read`): its pinned band, the hint at the right.
const OMP_19_4_WORKING: &str = "\
 hello real


 ⎋ Working…
 ⠇ 9s > ⬢ QA mock (synthetic, not a model) > 📁 …me/erikfrish/.cache/herdline-hc-p1/work ▶─────5%──────────────────────────────────────────────────────────────────────────────────┃───────────────200K─
╰─                                                                                                                                                                          ⇧⇥ to change thinking effort
";

// A herdr-core Stop decides on the terminal's own live screen: the phone's
// frame of that pane, cut to the phone's width and scrolled back, hides the
// box but does not make Esc unsafe there.
#[test]
fn a_core_stop_decides_on_the_live_screen_not_the_phones_cut_or_scrolled_frame() {
    use crate::composer::Surface;
    use crate::composer::tests::{frame, registry, scroll};
    let working = registry(Some("omp"), W);
    let cut = frame("w1:p1", " hello real\n\n ⎋ Working…\n");
    let back = scroll(true, 40);
    let phone = Surface {
        frame: Some(&cut),
        scroll: Some(&back),
        ..Surface::default()
    };
    // The phone's view alone refuses, as it should for a key sent through it.
    assert_eq!(
        admit(&working, &phone, "boot-1", "w1:p1", Agent::Omp, None),
        Err(Refusal::Scrolled)
    );
    let live = rows(OMP_19_4_WORKING);
    assert_eq!(
        admit_live(&working, &phone, "boot-1", "w1:p1", Agent::Omp, &live),
        Ok(Key::Esc)
    );
    // The live screen still guards the key: a draft, another run, a popup.
    assert_eq!(
        admit_live(
            &working,
            &phone,
            "boot-1",
            "w1:p1",
            Agent::Omp,
            &rows(OMP_DRAFT)
        ),
        Err(Refusal::ScreenNotStoppable)
    );
    assert_eq!(
        admit_live(&working, &phone, "boot-2", "w1:p1", Agent::Omp, &live),
        Err(Refusal::BootChanged)
    );
    let popup = Surface {
        popup_open: true,
        ..Surface::default()
    };
    assert_eq!(
        admit_live(&working, &popup, "boot-1", "w1:p1", Agent::Omp, &live),
        Err(Refusal::PopupOpen)
    );
    let idle = registry(Some("omp"), Some(AgentStatus::Idle));
    assert_eq!(
        admit_live(&idle, &phone, "boot-1", "w1:p1", Agent::Omp, &live),
        Err(Refusal::NotWorking)
    );
}
