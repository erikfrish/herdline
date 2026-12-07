//! The contract every [`Backend`] keeps, written once and run against each
//! backend's own fake host: each backend's tests build a [`Rig`] over it and
//! call these. A rule the UI relies on (input lands whole or not at all, an
//! unchanged view costs the phone nothing, a restart never types into a
//! draft, a disconnect ends the link's uploads, a watch follows the read's
//! source) fails here for whichever backend breaks it.

#![allow(clippy::unwrap_used)]

use super::{Backend, Source};
use crate::{
    Error,
    composer::tests::ONE_LINE,
    session::UiEvent,
    transcript::{self, Identity},
};
use serde_json::{Value, json};
use std::time::{Duration, Instant};

/// How long a contract waits for a fake host to catch up.
const WAIT: Duration = Duration::from_secs(20);

/// One backend over a fake host, as the contract drives it.
pub(crate) trait Rig {
    fn backend(&self) -> &dyn Backend;
    /// The pane the contract types into, draws and restarts.
    fn pane(&self) -> String;
    /// Stop the host taking commands off the queue, as on a slow link; the
    /// text typed to get it stuck, if any had to be.
    fn stall(&self) -> String;
    /// Let the host take everything queued. Idempotent.
    fn release(&self);
    /// All text the host received for the pane, in order, as one string (a
    /// host may take several inputs in one write).
    fn typed(&self) -> String;
    /// Whether input queued while stalled reaches the host once released;
    /// classic Herdr refuses what was queued before its first snapshot.
    fn stalled_input_lands(&self) -> bool {
        true
    }
    /// Have the stalled host take exactly one queued command, freeing one
    /// slot; false where the host cannot be stepped one command at a time.
    fn take_one(&self) -> bool {
        false
    }
    /// Draw `screen` as the pane on the phone's frame, and wait until it is.
    fn show(&self, screen: &str);
    /// The lines a restart typed into the pane, so far.
    fn restart_lines(&self) -> Vec<String>;
    /// Have the backend's own pump publish its view again, unchanged. Only
    /// rigs whose pump runs over a fake host have one.
    fn publish_view(&self) {
        panic!("this rig's pump needs a real host to publish a view");
    }
    /// An upload start for the pane, on this link's own session and boot.
    fn begin(&self) -> String;
    /// Confirm an agent instance in `pane` and return it; `None` where the
    /// backend's host names the agent on every read itself (classic Herdr).
    fn claim(&self, pane: &str) -> Option<Identity>;
}

/// A confirmed OMP instance in `pane`, as a pump publishes one.
pub(crate) fn instance(pane: &str) -> transcript::Core {
    transcript::Core {
        identity: Identity {
            pane_id: pane.to_owned(),
            terminal_id: format!("t-{pane}"),
            pid: Some(4242),
            path: "/home/u/.omp/agent/sessions/w/a.jsonl".to_owned(),
            ..Identity::default()
        },
        session_id: "a".to_owned(),
        argv: vec!["omp".to_owned()],
        status: "idle".to_owned(),
        session: "s".to_owned(),
        run: None,
        host_state: None,
        resolved: None,
    }
}

/// Poll `done` until it holds, draining the UI's events meanwhile so no pump
/// blocks on a full queue.
fn until(backend: &dyn Backend, what: &str, mut done: impl FnMut() -> bool) {
    let deadline = Instant::now() + WAIT;
    while !done() {
        assert!(Instant::now() < deadline, "never: {what}");
        let _ = backend.next_event(Duration::from_millis(20));
    }
}

/// What the user typed reaches the pane as a prefix, never with a hole: from
/// the first input refused on a full queue every later one is refused, until
/// the queue drained; then typing goes in again, after all that landed.
pub(crate) fn typing_on_a_full_queue_lands_as_a_prefix_without_gaps(rig: &impl Rig) {
    let backend = rig.backend();
    let pane = rig.pane();
    let mut queued = rig.stall();
    let said: Vec<bool> = (0..1000)
        .map(|i| backend.text_input(Some(&pane), &format!("k{i:03}")).is_ok())
        .collect();
    let accepted = said.iter().take_while(|ok| **ok).count();
    assert!(accepted > 0 && accepted < 1000, "the queue never filled");
    assert!(
        said[accepted..].iter().all(|ok| !ok),
        "a keystroke went in past the gap: {said:?}"
    );
    queued.extend((0..accepted).map(|i| format!("k{i:03}")));
    // One slot free, but the queue not drained: a keystroke there would land
    // past the ones already refused.
    if rig.take_one() {
        assert!(
            backend.text_input(Some(&pane), "gap").is_err(),
            "a keystroke went in past the gap once one slot freed"
        );
    }
    rig.release();
    until(backend, "typing accepted again", || {
        backend.text_input(Some(&pane), "after").is_ok()
    });
    until(backend, "the host got the text", || {
        rig.typed().ends_with("after")
    });
    let typed = rig.typed();
    let landed = typed.strip_suffix("after").unwrap_or_default();
    if rig.stalled_input_lands() {
        assert_eq!(landed, queued);
    } else {
        // What landed is still in order and whole from where it starts.
        assert!(
            queued.ends_with(landed),
            "{landed:?} is not a tail of {queued:?}"
        );
    }
}

/// A view republished unchanged is neither announced nor sent again: the
/// phone parses and recomposes nothing for it.
pub(crate) fn an_unchanged_view_is_not_announced_again(rig: &impl Rig) {
    let backend = rig.backend();
    rig.release();
    rig.publish_view();
    // The connection's own first views, until it has settled on one.
    let mut quiet = Instant::now();
    let deadline = Instant::now() + WAIT;
    let mut seen = false;
    while !seen || quiet.elapsed() < Duration::from_secs(2) {
        assert!(Instant::now() < deadline, "the view never settled");
        if let Some(UiEvent::Snapshot) = backend.next_event(Duration::from_millis(50)) {
            seen = true;
            quiet = Instant::now();
        }
    }
    let view = backend.take_view();
    assert!(view.is_some());
    rig.publish_view();
    let window = Instant::now() + Duration::from_millis(1500);
    while Instant::now() < window {
        let event = backend.next_event(Duration::from_millis(50));
        assert!(
            !matches!(event, Some(UiEvent::Snapshot)),
            "an unchanged view was announced again"
        );
    }
    assert_eq!(backend.take_view(), view);
}

/// A restart refuses while the agent's box holds a draft, and types nothing:
/// the quit command would become part of the draft.
pub(crate) fn a_restart_types_nothing_into_a_box_that_holds_a_draft(rig: &impl Rig) {
    let backend = rig.backend();
    rig.release();
    let pane = rig.pane();
    rig.show(ONE_LINE);
    let said: Value = serde_json::from_str(&backend.restart_agent(&pane).unwrap()).unwrap();
    assert_eq!(said["reason"], "editor_not_empty", "{said}");
    assert!(rig.restart_lines().is_empty(), "{:?}", rig.restart_lines());
}

/// A disconnect ends every upload over the link, whose owners may never get
/// to cancel them.
pub(crate) fn a_disconnect_cancels_the_links_uploads(rig: &impl Rig) {
    let backend = rig.backend();
    rig.release();
    let reply: Value =
        serde_json::from_str(&backend.attachment_begin(&rig.begin()).unwrap()).unwrap();
    let upload = reply["upload"]
        .as_i64()
        .unwrap_or_else(|| panic!("no upload: {reply}"));
    assert!(crate::attach::uploading(upload));
    backend.disconnect();
    assert!(!crate::attach::uploading(upload));
}

/// A watch follows exactly the source its read does: the claimed instance's,
/// and none (nothing watched, no host read) for a pane without one.
pub(crate) fn a_watch_follows_the_source_its_read_does(rig: &impl Rig) {
    let backend = rig.backend();
    let pane = rig.pane();
    let elsewhere = "w9:p9";
    let Some(claimed) = rig.claim(&pane) else {
        // The host's own reports name the agent of any pane on every read.
        for pane in [pane.as_str(), elsewhere] {
            let source = backend.transcript_source(pane, None).unwrap();
            assert!(
                matches!(&source, Some(Source::Herdr(session)) if session == backend.session()),
                "{source:?}"
            );
        }
        return;
    };
    let source = backend.transcript_source(&pane, Some(&claimed)).unwrap();
    let identity = match &source {
        Some(Source::Core(core) | Source::Tern(core)) => &core.identity,
        other => panic!("not the claim: {other:?}"),
    };
    assert_eq!(identity, &claimed);
    let mut other = claimed.clone();
    other.pane_id = elsewhere.to_owned();
    assert!(matches!(
        backend.transcript_source(elsewhere, Some(&other)),
        Err(Error::NoTranscript)
    ));
    assert!(matches!(
        backend.watch_path(elsewhere, &other),
        Err(Error::NoTranscript)
    ));
}

/// An upload start for `pane` of `session` in daemon run `boot`.
pub(crate) fn begin(session: &str, boot: &str, pane: &str) -> String {
    json!({
        "node": "n", "session": session, "boot": boot, "pane": pane,
        "instance": null, "name": "notes.txt", "kind": "file",
    })
    .to_string()
}
