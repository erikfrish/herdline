//! What a connection publishes to the UI, the same for every backend: rare
//! events through a small bounded queue, and the newest frame and shell view
//! through mailboxes the UI takes from, so a slow UI coalesces them instead
//! of queueing them.

use super::EVENT_CAPACITY;
use crate::{composer, render::RenderFrame, session::UiEvent, shown::Shown, util::lock};
use crossbeam_channel::{Receiver, Sender, bounded};
use std::{
    sync::{
        Arc, Mutex, MutexGuard,
        atomic::{AtomicBool, Ordering},
    },
    time::Duration,
};

#[derive(Debug)]
pub(crate) struct Outbox {
    events: Sender<UiEvent>,
    /// The frame, its surface's scroll and the client grid, as one.
    shown: Mutex<Shown>,
    frame_fresh: AtomicBool,
    view: Mutex<Option<String>>,
    view_fresh: AtomicBool,
}

impl Outbox {
    /// An outbox for a grid of `cols` by `rows`, and the UI's end of its event queue.
    pub(crate) fn channel(cols: u16, rows: u16) -> (Self, Receiver<UiEvent>) {
        let (events, received) = bounded(EVENT_CAPACITY);
        let out = Self {
            events,
            shown: Mutex::new(Shown::opened(cols, rows)),
            frame_fresh: AtomicBool::default(),
            view: Mutex::default(),
            view_fresh: AtomicBool::default(),
        };
        (out, received)
    }

    /// Queue a rare event; one the UI cannot take within a second is dropped.
    pub(crate) fn emit(&self, event: UiEvent) {
        if self
            .events
            .send_timeout(event, Duration::from_secs(1))
            .is_err()
        {
            tracing::warn!("ui event dropped");
        }
    }

    /// The frame, its scroll and the grid, locked as one.
    pub(crate) fn shown(&self) -> MutexGuard<'_, Shown> {
        lock(&self.shown)
    }

    /// Tell the UI a new frame waits, unless it was told and has not taken it.
    pub(crate) fn announce_frame(&self) {
        if !self.frame_fresh.swap(true, Ordering::AcqRel) {
            self.emit(UiEvent::Frame);
        }
    }

    /// Replace the shell view and tell the UI, as for a frame. The very view the UI already holds is
    /// not sent again: an unchanged view costs the phone no parse, no recomposition and no frame.
    pub(crate) fn publish_view(&self, view: String) {
        {
            let mut held = lock(&self.view);
            if held.as_deref() == Some(view.as_str()) {
                return;
            }
            *held = Some(view);
        }
        if !self.view_fresh.swap(true, Ordering::AcqRel) {
            self.emit(UiEvent::Snapshot);
        }
    }

    pub(crate) fn take_frame(&self) -> Option<Arc<RenderFrame>> {
        self.frame_fresh.store(false, Ordering::Release);
        self.shown().frame().cloned()
    }

    pub(crate) fn take_view(&self) -> Option<String> {
        self.view_fresh.store(false, Ordering::Release);
        lock(&self.view).clone()
    }

    /// Text of the last frame between two cells, for copying a selection.
    pub(crate) fn text(&self, start: (u16, u16), end: (u16, u16)) -> String {
        self.shown()
            .frame()
            .as_ref()
            .map(|frame| frame.text(start, end))
            .unwrap_or_default()
    }

    /// `pane`'s rows as the last frame draws them, lit text only (no ghost
    /// text); `None` when the frame does not show it.
    pub(crate) fn pane_rows(&self, pane: &str) -> Option<Vec<String>> {
        let frame = self.shown().frame().cloned()?;
        composer::lit_pane_rows(&frame, pane)
    }
}

#[cfg(test)]
mod tests {
    #![allow(clippy::unwrap_used)]
    use super::*;

    #[test]
    fn the_view_the_ui_holds_is_not_sent_again() {
        let (out, received) = Outbox::channel(80, 24);
        let snapshots = || {
            received
                .try_iter()
                .filter(|e| matches!(e, UiEvent::Snapshot))
                .count()
        };
        out.publish_view("{\"a\":1}".to_owned());
        assert_eq!(out.take_view().as_deref(), Some("{\"a\":1}"));
        assert_eq!(snapshots(), 1);
        // A working agent republishing the same view: no event, nothing new to take.
        out.publish_view("{\"a\":1}".to_owned());
        assert_eq!(snapshots(), 0);
        out.publish_view("{\"a\":2}".to_owned());
        assert_eq!(snapshots(), 1);
        assert_eq!(out.take_view().as_deref(), Some("{\"a\":2}"));
    }
}
