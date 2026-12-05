//! The panes the phone shows, live: one daemon connection and one libghostty
//! terminal for each, fed by [`PaneStream`]. Owned by the pump's thread
//! (libghostty terminals are `!Send`). A pane with no ready connection is the
//! pump's to read through the CLI, so a refused, lost or slow connection costs
//! only liveness, never the pane.

use super::{
    Runner,
    stream::{self, Event, PaneStream, Size, Wire},
    wire,
};
use crate::{render::RenderFrame, screen::Reader, theme::Theme};
use crossbeam_channel::{Receiver, Sender, bounded};
use herdr_client::protocol::ClientPaneInputEvent;
use libghostty_vt::{Terminal, terminal::Options};
use std::{
    collections::HashMap,
    io::Write,
    os::unix::net::UnixStream,
    sync::Arc,
    time::{Duration, Instant},
};

/// Frames and closings of connections waiting for the pump.
const QUEUE: usize = 256;
/// A pane whose connection failed is read through the CLI for this long.
const COOLDOWN: Duration = Duration::from_secs(5);
/// A pane another window holds is looked at again after this long.
const HELD_COOLDOWN: Duration = Duration::from_secs(20);
/// What a refused subscription is reported as; it is no failure of the link.
const HELD: &str = "the pane is held by another window";
/// Connections failing this many times in a row, with no snapshot between,
/// turn the protocol off for the link.
const GIVE_UP: u32 = 3;
/// The daemon ignores a subscribe while it counts unacknowledged output;
/// a snapshot not seen within this is asked for again.
const RESUBSCRIBE: Duration = Duration::from_millis(250);
/// Asked this many times, the connection is made afresh.
const RESUBSCRIBES: u32 = 20;
/// While the phone shows no terminal, panes stay connected this long.
const IDLE: Duration = Duration::from_secs(30);

struct LivePane {
    id: u64,
    conn: u64,
    stream: PaneStream,
    writer: Option<UnixStream>,
    terminal: Option<Terminal<'static, 'static>>,
    dirty: bool,
    asked: Instant,
    asks: u32,
    /// The program in the pane reads the mouse, and which screen it draws on.
    mouse: bool,
    alternate: bool,
}

impl LivePane {
    /// Write `bytes`; false when the connection cannot take them.
    fn send(&mut self, bytes: &[u8]) -> bool {
        if bytes.is_empty() {
            return true;
        }
        self.writer
            .as_mut()
            .is_some_and(|writer| writer.write_all(bytes).is_ok())
    }

    fn ready(&self) -> bool {
        self.writer.is_some() && self.stream.live() && self.terminal.is_some()
    }
}

/// A connection that ended, and why.
pub(super) struct Lost {
    pub pane: String,
    pub why: String,
}

pub(super) struct Live {
    runner: Arc<dyn Runner>,
    path: String,
    tx: Sender<Wire>,
    rx: Receiver<Wire>,
    panes: HashMap<String, LivePane>,
    next: u64,
    /// Failed connections since a snapshot last arrived.
    failures: u32,
    off: bool,
    /// Panes not to connect to again before the time.
    cooldown: HashMap<String, Instant>,
    /// The size each pane had before the phone sized it, restored when it lets go.
    originals: HashMap<String, (u16, u16)>,
    idle: Option<Instant>,
}

impl Live {
    pub(super) fn new(runner: Arc<dyn Runner>, path: String) -> Self {
        let (tx, rx) = bounded(QUEUE);
        Self {
            runner,
            path,
            tx,
            rx,
            panes: HashMap::new(),
            next: 1,
            failures: 0,
            off: false,
            cooldown: HashMap::new(),
            originals: HashMap::new(),
            idle: None,
        }
    }

    pub(super) fn receiver(&self) -> Receiver<Wire> {
        self.rx.clone()
    }

    /// Whether the protocol is still in use for this link.
    pub(super) fn on(&self) -> bool {
        !self.off
    }

    /// `pane` is drawn from its own live terminal: the CLI need not read it.
    pub(super) fn ready(&self, pane: &str) -> bool {
        self.panes.get(pane).is_some_and(LivePane::ready)
    }

    /// Whether the program in `pane` reads the mouse, and whether it is on the alternate screen.
    pub(super) fn flags(&self, pane: &str) -> (bool, bool) {
        self.panes
            .get(pane)
            .map_or((false, false), |live| (live.mouse, live.alternate))
    }

    /// Connect the panes in `wanted` that are not, and let the others go,
    /// putting back the size they had. While `showing` is false the connections
    /// are kept for a while, so a glance at Chat does not resize the pane twice.
    pub(super) fn sync(
        &mut self,
        wanted: &[(String, (u16, u16))],
        size: Size,
        showing: bool,
        now: Instant,
    ) {
        if self.off {
            return;
        }
        if showing {
            self.idle = None;
        } else {
            let since = *self.idle.get_or_insert(now);
            if now.duration_since(since) < IDLE {
                return;
            }
        }
        let keep = |id: &str| showing && wanted.iter().any(|(wanted, _)| wanted == id);
        let drop: Vec<String> = self.panes.keys().filter(|id| !keep(id)).cloned().collect();
        for id in drop {
            self.release(&id);
        }
        if !showing {
            return;
        }
        for (id, current) in wanted {
            if self.panes.contains_key(id)
                || self.cooldown.get(id).is_some_and(|until| now < *until)
            {
                continue;
            }
            let Ok(number) = id.parse::<u64>() else {
                continue;
            };
            self.originals.entry(id.clone()).or_insert(*current);
            let conn = self.next;
            self.next += 1;
            let stream = PaneStream::new(number, Some(size));
            stream::open(
                self.runner.clone(),
                self.path.clone(),
                conn,
                stream.hello(),
                self.tx.clone(),
            );
            self.panes.insert(
                id.clone(),
                LivePane {
                    id: number,
                    conn,
                    stream,
                    writer: None,
                    terminal: None,
                    dirty: false,
                    asked: now,
                    asks: 0,
                    mouse: false,
                    alternate: false,
                },
            );
        }
    }

    /// Let go of `id`: its size is put back unless somebody else has taken it.
    fn release(&mut self, id: &str) {
        let Some(mut live) = self.panes.remove(id) else {
            return;
        };
        let original = self.originals.remove(id);
        if let (true, false, Some((cols, rows))) =
            (live.stream.imposed(), live.stream.followed(), original)
        {
            let mut out = Vec::new();
            let cell = (0, 0);
            wire::resize(&mut out, live.id, cols, rows, cell);
            wire::active(&mut out);
            live.send(&out);
        }
        if let Some(writer) = &live.writer {
            let _ = writer.shutdown(std::net::Shutdown::Both);
        }
    }

    /// Let go of every pane.
    pub(super) fn shutdown(&mut self) {
        let ids: Vec<String> = self.panes.keys().cloned().collect();
        for id in ids {
            self.release(&id);
        }
    }

    /// Take one thing a connection thread reported; the connections that ended.
    pub(super) fn handle(&mut self, message: Wire, theme: &Theme, now: Instant) -> Vec<Lost> {
        let Some((id, live)) = self
            .panes
            .iter_mut()
            .find(|(_, live)| live.conn == conn_of(&message))
            .map(|(id, live)| (id.clone(), live))
        else {
            // A connection already let go of: close it if it just opened.
            if let Wire::Opened { writer, .. } = message {
                let _ = writer.shutdown(std::net::Shutdown::Both);
            }
            return Vec::new();
        };
        let outcome: Result<(), String> = match message {
            Wire::Opened { writer, .. } => {
                live.writer = Some(writer);
                Ok(())
            }
            Wire::Closed { error, .. } => Err(error.unwrap_or_else(|| "closed".to_owned())),
            Wire::Frame { data, .. } => frame(live, &data, theme, now),
        };
        match outcome {
            Ok(()) => {
                if live.stream.live() && self.failures > 0 {
                    self.failures = 0;
                }
                Vec::new()
            }
            Err(why) => vec![self.lose(&id, why, now)],
        }
    }

    fn lose(&mut self, id: &str, why: String, now: Instant) -> Lost {
        if let Some(live) = self.panes.remove(id)
            && let Some(writer) = live.writer
        {
            let _ = writer.shutdown(std::net::Shutdown::Both);
        }
        self.originals.remove(id);
        if why == HELD {
            self.cooldown.insert(id.to_owned(), now + HELD_COOLDOWN);
        } else {
            self.failures += 1;
            self.cooldown.insert(id.to_owned(), now + COOLDOWN);
            if self.failures >= GIVE_UP {
                self.off = true;
            }
        }
        Lost {
            pane: id.to_owned(),
            why,
        }
    }

    /// Ask again for the snapshot of panes that are still waiting for it.
    pub(super) fn tick(&mut self, now: Instant) -> Vec<Lost> {
        let mut lost = Vec::new();
        let waiting: Vec<String> = self
            .panes
            .iter()
            .filter(|(_, live)| {
                live.writer.is_some()
                    && live.stream.awaiting()
                    && now.duration_since(live.asked) >= RESUBSCRIBE
            })
            .map(|(id, _)| id.clone())
            .collect();
        for id in waiting {
            let Some(live) = self.panes.get_mut(&id) else {
                continue;
            };
            live.asks += 1;
            live.asked = now;
            let mut out = Vec::new();
            live.stream.retry(&mut out);
            if live.asks > RESUBSCRIBES || !live.send(&out) {
                lost.push(self.lose(&id, "no snapshot".to_owned(), now));
            }
        }
        lost
    }

    /// Every held terminal is drawn again by the next [`Live::frames`].
    pub(super) fn touch_all(&mut self) {
        for live in self.panes.values_mut() {
            live.dirty = live.terminal.is_some();
        }
    }

    /// The frames of the panes whose terminal changed since last asked.
    pub(super) fn frames(&mut self, reader: &mut Reader) -> Vec<(String, RenderFrame)> {
        let mut out = Vec::new();
        for (id, live) in &mut self.panes {
            if !std::mem::take(&mut live.dirty) {
                continue;
            }
            let Some(terminal) = &live.terminal else {
                continue;
            };
            match reader.read(terminal) {
                Ok(frame) => out.push((id.clone(), frame)),
                Err(error) => tracing::warn!(%error, "tern live screen not read"),
            }
        }
        out
    }

    /// Send `events` to `pane` over its connection; false when it has none ready.
    pub(super) fn input(&mut self, pane: &str, events: &[ClientPaneInputEvent]) -> bool {
        let Some(live) = self.panes.get_mut(pane).filter(|live| live.ready()) else {
            return false;
        };
        let mut out = Vec::new();
        live.stream.reclaim(&mut out);
        stream::input(live.id, events, &mut out);
        live.send(&out)
    }

    /// New colours for the terminals held; what they show is redrawn by the next output.
    pub(super) fn set_theme(&mut self, theme: &Theme) {
        for live in self.panes.values_mut() {
            if let Some(terminal) = &mut live.terminal {
                let _ = theme.apply(terminal);
                live.dirty = true;
            }
        }
    }

    /// Size every live pane to the phone's grid.
    pub(super) fn resize(&mut self, size: Size, now: Instant) -> Vec<Lost> {
        let mut lost = Vec::new();
        let ids: Vec<String> = self.panes.keys().cloned().collect();
        for id in ids {
            let Some(live) = self.panes.get_mut(&id) else {
                continue;
            };
            let mut out = Vec::new();
            live.stream.resize(size, &mut out);
            live.asked = now;
            live.asks = 0;
            if !live.send(&out) {
                lost.push(self.lose(&id, "write failed".to_owned(), now));
            }
        }
        lost
    }
}

fn conn_of(message: &Wire) -> u64 {
    match message {
        Wire::Opened { conn, .. } | Wire::Frame { conn, .. } | Wire::Closed { conn, .. } => *conn,
    }
}

/// Run one frame from the daemon through the pane's conversation and terminal.
fn frame(live: &mut LivePane, data: &[u8], theme: &Theme, now: Instant) -> Result<(), String> {
    let message = wire::decode(data).map_err(|error| error.to_string())?;
    let mut out = Vec::new();
    let event = live
        .stream
        .on(message, &mut out)
        .map_err(|error| error.to_string())?;
    match event {
        Event::Nothing => {}
        Event::Reset(painted) => {
            let mut terminal = Terminal::new(Options {
                cols: painted.cols,
                rows: painted.rows,
                max_scrollback: 0,
            })
            .map_err(|error| error.to_string())?;
            theme
                .apply(&mut terminal)
                .map_err(|error| error.to_string())?;
            terminal.vt_write(&painted.vt);
            live.terminal = Some(terminal);
            live.asks = 0;
            live.dirty = true;
        }
        Event::Bytes(bytes) => {
            if let Some(terminal) = &mut live.terminal {
                terminal.vt_write(bytes);
                live.dirty = true;
            }
        }
        Event::Resync => {
            live.asked = now;
            live.asks = 0;
            live.stream.resync(&mut out);
        }
        Event::Refused => return Err(HELD.to_owned()),
    }
    if let Some(terminal) = &live.terminal {
        live.mouse = terminal.is_mouse_tracking().unwrap_or(false);
        live.alternate =
            terminal.active_screen().ok() == Some(libghostty_vt::screen::Screen::Alternate);
    }
    if live.send(&out) {
        Ok(())
    } else {
        Err("write failed".to_owned())
    }
}
