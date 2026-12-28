//! The panes the phone shows, live: one daemon connection and one libghostty
//! terminal for each, fed by [`PaneStream`]. Owned by the pump's thread
//! (libghostty terminals are `!Send`). A pane with no ready connection is the
//! pump's to read through the CLI, so a refused, lost or slow connection costs
//! only liveness, never the pane.

use super::{
    Runner,
    snapshot::{self, Run},
    stream::{self, Event, PaneStream, Size, SyncCursor, Wire},
    wire,
};
use crate::{render::RenderFrame, screen::Reader, theme::Theme};
use crossbeam_channel::{Receiver, Sender, bounded};
use herdr_client::protocol::{ClientMouseKind, ClientPaneInputEvent};
use libghostty_vt::{Terminal, terminal::Options};
use std::{
    collections::{BTreeMap, HashMap, HashSet},
    io::Write,
    os::unix::net::UnixStream,
    sync::Arc,
    time::{Duration, Instant},
};

/// Frames and closings of connections waiting for the pump.
const QUEUE: usize = 256;
/// A pane whose connection failed is read through the CLI for this long.
pub(super) const COOLDOWN: Duration = Duration::from_secs(5);
/// A pane another window holds is looked at again after this long.
pub(super) const HELD_COOLDOWN: Duration = Duration::from_secs(20);
/// What a refused subscription is reported as; it is no failure of the link.
const HELD: &str = "the pane is held by another window";
/// Connections failing this many times in a row, with no snapshot between,
/// turn the protocol off for the link.
pub(super) const GIVE_UP: u32 = 3;
/// The daemon ignores a subscribe while it counts unacknowledged output;
/// a snapshot not seen within this is asked for again (>= 1s to avoid duplicate
/// snapshot resets on mobile SSH latency).
pub(super) const RESUBSCRIBE: Duration = Duration::from_millis(1000);
/// Asked this many times, the connection is made afresh.
pub(super) const RESUBSCRIBES: u32 = 8;
/// While the phone shows no terminal, panes stay connected this long.
const IDLE: Duration = Duration::from_secs(30);

/// A pane scrolled back into the daemon's history. The view's top is line
/// `total - offset` of the document `history ++ screen`.
pub(super) struct Scroll {
    /// Lines above the live screen's top row the view is scrolled by.
    pub offset: u64,
    /// Lines of history the pane held at its last snapshot; the view is
    /// only drawn once a snapshot has told it (`fresh`).
    pub total: u64,
    pub epoch: u64,
    pub fresh: bool,
    /// Pages received, by the 0-based line each starts at.
    pub pages: BTreeMap<u64, Vec<Vec<Run>>>,
    /// Lines a page was already asked for, so a line no page holds is not
    /// asked for again.
    pub asked: HashSet<u64>,
}

impl Scroll {
    fn line(&self, at: u64) -> Option<&Vec<Run>> {
        let (start, rows) = self.pages.range(..=at).next_back()?;
        rows.get(usize::try_from(at - start).ok()?)
    }

    /// The lines of history in view in a screen of `rows` rows.
    fn shown(&self, rows: u64) -> std::ops::Range<u64> {
        let top = self.total.saturating_sub(self.offset);
        top..top + rows.min(self.offset)
    }
}

/// Drops omp's `tsp` APC strings (`ESC _ tsp; … ESC \`) from a pane's output.
/// omp in a Tern pane sends its UI as such envelopes for Tern's own window;
/// libghostty prints the non-ASCII bytes of such a string instead of skipping
/// it, so the phone would show the JSON. Any other APC string (Kitty graphics,
/// `ESC _ G…`) is the terminal's and passes through. A string may be cut
/// between two chunks.
#[derive(Debug, Default)]
pub(super) struct ApcFilter {
    state: ApcState,
    /// A `tsp` string went by since [`Live::surfaced`] last asked: the program
    /// draws Tern surfaces.
    seen: bool,
}

/// What marks an APC string as omp's.
const TSP: &[u8] = b"tsp;";

#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
enum ApcState {
    #[default]
    Text,
    /// An ESC that may start `ESC _`.
    Escape,
    /// `ESC _` and this many bytes of [`TSP`], held until it is known whose string it is.
    Prefix(usize),
    /// Inside a `tsp` string.
    Inside,
    /// An ESC inside a `tsp` string: `\` ends it.
    InsideEscape,
}

impl ApcFilter {
    /// `bytes` without the `tsp` strings in them.
    pub(super) fn filter(&mut self, bytes: &[u8]) -> Vec<u8> {
        let mut out = Vec::with_capacity(bytes.len());
        for &byte in bytes {
            self.state = match (self.state, byte) {
                (ApcState::Text, 0x1b) => ApcState::Escape,
                (ApcState::Text, _) => {
                    out.push(byte);
                    ApcState::Text
                }
                (ApcState::Escape, b'_') => ApcState::Prefix(0),
                (ApcState::Escape, 0x1b) => {
                    out.push(0x1b);
                    ApcState::Escape
                }
                (ApcState::Escape, _) => {
                    out.extend([0x1b, byte]);
                    ApcState::Text
                }
                (ApcState::Prefix(held), _) if byte == TSP[held] => {
                    if held + 1 == TSP.len() {
                        self.seen = true;
                        ApcState::Inside
                    } else {
                        ApcState::Prefix(held + 1)
                    }
                }
                // Another program's APC string: the terminal's to read, as it came.
                (ApcState::Prefix(held), _) => {
                    out.extend([0x1b, b'_']);
                    out.extend(&TSP[..held]);
                    out.push(byte);
                    ApcState::Text
                }
                (ApcState::Inside | ApcState::InsideEscape, 0x1b) => ApcState::InsideEscape,
                (ApcState::InsideEscape, b'\\') => ApcState::Text,
                (ApcState::Inside | ApcState::InsideEscape, _) => ApcState::Inside,
            };
        }
        out
    }
}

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
    scroll: Option<Scroll>,
    apc: ApcFilter,
}

impl LivePane {
    /// Ask for the page of the lowest line in view that is not here. A page
    /// reply holds the lines from its page start up to the asked line, so the
    /// highest missing line brings the most; its arrival asks for what is left.
    fn want(&mut self, rows: u16, out: &mut Vec<u8>) {
        let Some(scroll) = self.scroll.as_mut().filter(|scroll| scroll.fresh) else {
            return;
        };
        let missing = scroll
            .shown(u64::from(rows))
            .rev()
            .find(|at| scroll.line(*at).is_none());
        if let Some(at) = missing
            && scroll.asked.insert(at)
        {
            wire::scrollback(out, self.id, at + 1, scroll.epoch);
        }
    }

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

/// One pane's conversation and terminal driven by daemon frames, for tests.
#[cfg(test)]
pub(super) struct TestPane(LivePane);

#[cfg(test)]
impl TestPane {
    /// A pane `id` whose writes go to `writer`, sized to nothing yet.
    pub(super) fn new(id: u64, writer: UnixStream) -> Self {
        Self(LivePane {
            id,
            conn: 1,
            stream: PaneStream::new(id, None),
            writer: Some(writer),
            terminal: None,
            dirty: false,
            asked: Instant::now(),
            asks: 0,
            mouse: false,
            alternate: false,
            scroll: None,
            apc: ApcFilter::default(),
        })
    }

    pub(super) fn feed(&mut self, data: &[u8]) -> Result<(), String> {
        let mut attention = None;
        frame(
            &mut self.0,
            data,
            &Theme::DARK,
            Instant::now(),
            &mut attention,
        )
    }

    pub(super) fn scroll(&self) -> Option<&Scroll> {
        self.0.scroll.as_ref()
    }

    pub(super) fn set_scroll(&mut self, scroll: Scroll) {
        self.0.scroll = Some(scroll);
    }

    pub(super) fn terminal(&self) -> Option<&Terminal<'static, 'static>> {
        self.0.terminal.as_ref()
    }
}

/// A pane mirror kept after a connection drops so reconnect can ask for delta replay.
struct RetainedPane {
    cursor: SyncCursor,
    terminal: Terminal<'static, 'static>,
    apc: ApcFilter,
    mouse: bool,
    alternate: bool,
}

/// Maximum retained pane mirrors kept for reconnect replay.
const RETAINED_MAX: usize = 8;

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
    /// Recently disconnected pane mirrors eligible for delta replay on reconnect.
    retained: HashMap<String, RetainedPane>,
    next: u64,
    /// Failed connections since a snapshot last arrived.
    failures: u32,
    off: bool,
    /// Panes not to connect to again before the time.
    cooldown: HashMap<String, Instant>,
    /// The size each pane had before the phone sized it, restored when it lets go.
    originals: HashMap<String, (u16, u16)>,
    /// Latest `Reply.Attention` summary pushed by the daemon.
    attention: Option<Vec<wire::PaneAttention>>,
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
            retained: HashMap::new(),
            next: 1,
            failures: 0,
            off: false,
            cooldown: HashMap::new(),
            originals: HashMap::new(),
            attention: None,
            idle: None,
        }
    }

    /// The newest daemon attention push since this was last asked.
    pub(super) fn take_attention(&mut self) -> Option<Vec<wire::PaneAttention>> {
        self.attention.take()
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

    /// Whether `pane` is scrolled back into its history.
    pub(super) fn scrolled(&self, pane: &str) -> bool {
        self.panes
            .get(pane)
            .is_some_and(|live| live.scroll.as_ref().is_some_and(|scroll| scroll.fresh))
    }

    /// Whether the program in `pane` reads the mouse, and whether it is on the alternate screen.
    pub(super) fn flags(&self, pane: &str) -> (bool, bool) {
        self.panes
            .get(pane)
            .map_or((false, false), |live| (live.mouse, live.alternate))
    }

    /// The panes whose program sent Tern surfaces since this was last asked.
    pub(super) fn surfaced(&mut self) -> Vec<String> {
        self.panes
            .iter_mut()
            .filter_map(|(id, live)| std::mem::take(&mut live.apc.seen).then(|| id.clone()))
            .collect()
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
            let retained = self.retained.remove(id);
            let (stream, terminal, apc, mouse, alternate) = match retained {
                Some(held) => (
                    PaneStream::resume(number, Some(size), held.cursor),
                    Some(held.terminal),
                    held.apc,
                    held.mouse,
                    held.alternate,
                ),
                None => (
                    PaneStream::new(number, Some(size)),
                    None,
                    ApcFilter::default(),
                    false,
                    false,
                ),
            };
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
                    terminal,
                    dirty: false,
                    asked: now,
                    asks: 0,
                    mouse,
                    alternate,
                    scroll: None,
                    apc,
                },
            );
        }
    }

    /// Save `live`'s terminal and cursor if it reached Live at a known screen, so a reconnect can replay deltas.
    fn retain(&mut self, id: &str, live: LivePane) {
        if let (Some(cursor), Some(terminal)) = (live.stream.cursor(), live.terminal) {
            if self.retained.len() >= RETAINED_MAX
                && !self.retained.contains_key(id)
                && let Some(victim) = self.retained.keys().next().cloned()
            {
                self.retained.remove(&victim);
            }
            self.retained.insert(
                id.to_owned(),
                RetainedPane {
                    cursor,
                    terminal,
                    apc: live.apc,
                    mouse: live.mouse,
                    alternate: live.alternate,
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
        let restored_size = if let (true, false, Some((cols, rows))) =
            (live.stream.imposed(), live.stream.followed(), original)
        {
            let mut out = Vec::new();
            let cell = (0, 0);
            wire::resize(&mut out, live.id, cols, rows, cell);
            wire::active(&mut out);
            live.send(&out);
            true
        } else {
            false
        };
        if let Some(writer) = &live.writer {
            let _ = writer.shutdown(std::net::Shutdown::Both);
        }
        // Only retain for delta replay when we didn't just ask the daemon to resize it away.
        if !restored_size {
            self.retain(id, live);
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
            Wire::Frame { data, .. } => {
                let mut pushed = None;
                let res = frame(live, &data, theme, now, &mut pushed);
                if pushed.is_some() {
                    self.attention = pushed;
                }
                res
            }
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
        if let Some(mut live) = self.panes.remove(id) {
            if let Some(writer) = live.writer.take() {
                let _ = writer.shutdown(std::net::Shutdown::Both);
            }
            if why != HELD {
                self.retain(id, live);
            }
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

    /// The frames of the panes whose terminal changed since last asked. A pane
    /// scrolled into its history draws the lines in view above the live screen.
    pub(super) fn frames(
        &mut self,
        reader: &mut Reader,
        theme: &Theme,
    ) -> Vec<(String, RenderFrame)> {
        let mut out = Vec::new();
        for (id, live) in &mut self.panes {
            if !std::mem::take(&mut live.dirty) {
                continue;
            }
            let Some(terminal) = &live.terminal else {
                continue;
            };
            let mut frame = match reader.read(terminal) {
                Ok(frame) => frame,
                Err(error) => {
                    tracing::warn!(%error, "tern live screen not read");
                    continue;
                }
            };
            if let Some(scroll) = live.scroll.as_ref().filter(|scroll| scroll.fresh) {
                match history(reader, theme, scroll, &frame) {
                    Ok(merged) => frame = merged,
                    Err(error) => tracing::warn!(%error, "tern history not drawn"),
                }
            }
            out.push((id.clone(), frame));
        }
        out
    }

    /// Scroll `pane` by the wheel steps in `events` when the program does not
    /// read the wheel itself; false when it does (or there is no pane), and
    /// the events are the program's.
    pub(super) fn scroll(
        &mut self,
        pane: &str,
        events: &[ClientPaneInputEvent],
        now: Instant,
    ) -> bool {
        let Some(live) = self.panes.get_mut(pane).filter(|live| live.ready()) else {
            return false;
        };
        if live.mouse || live.alternate {
            return false;
        }
        let steps: Vec<(bool, u64)> = events
            .iter()
            .filter_map(|event| match event {
                ClientPaneInputEvent::Mouse {
                    kind: ClientMouseKind::ScrollUp,
                    lines,
                    ..
                } => Some((true, u64::from(*lines).max(1))),
                ClientPaneInputEvent::Mouse {
                    kind: ClientMouseKind::ScrollDown,
                    lines,
                    ..
                } => Some((false, u64::from(*lines).max(1))),
                _ => None,
            })
            .collect();
        if steps.is_empty() {
            return false;
        }
        let mut out = Vec::new();
        for (up, lines) in steps {
            match (&mut live.scroll, up) {
                // The pane's line count is only known from a snapshot: ask for a fresh one.
                (None, true) => {
                    live.scroll = Some(Scroll {
                        offset: lines,
                        total: 0,
                        epoch: 0,
                        fresh: false,
                        pages: BTreeMap::new(),
                        asked: HashSet::new(),
                    });
                    live.asked = now;
                    live.asks = 0;
                    live.stream.resync(&mut out);
                }
                (None, false) => {}
                (Some(scroll), up) => {
                    scroll.offset = if up {
                        let more = scroll.offset.saturating_add(lines);
                        if scroll.fresh {
                            more.min(scroll.total)
                        } else {
                            more
                        }
                    } else {
                        scroll.offset.saturating_sub(lines)
                    };
                    if scroll.offset == 0 {
                        live.scroll = None;
                    }
                }
            }
        }
        live.dirty = true;
        let rows = live
            .terminal
            .as_ref()
            .and_then(|t| t.rows().ok())
            .unwrap_or(0);
        live.want(rows, &mut out);
        live.send(&out);
        true
    }

    /// Send `events` to `pane` over its connection; false when it has none ready.
    pub(super) fn input(&mut self, pane: &str, events: &[ClientPaneInputEvent]) -> bool {
        let Some(live) = self.panes.get_mut(pane).filter(|live| live.ready()) else {
            return false;
        };
        let mut out = Vec::new();
        // Typing, a key or a paste brings the live screen back; a tap does not.
        let typed = events
            .iter()
            .any(|event| !matches!(event, ClientPaneInputEvent::Mouse { .. }));
        if typed && live.scroll.take().is_some() {
            live.dirty = true;
        }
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
        for held in self.retained.values_mut() {
            let _ = theme.apply(&mut held.terminal);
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
fn frame(
    live: &mut LivePane,
    data: &[u8],
    theme: &Theme,
    now: Instant,
    attention: &mut Option<Vec<wire::PaneAttention>>,
) -> Result<(), String> {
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
            // A snapshot at another size (a resize, the keyboard going away) reflowed the history:
            // the view keeps its distance from the bottom and stays drawn, its lines blank until
            // the snapshot's status says how many there are now and they are asked again. One at
            // the same size (asked again while waiting) leaves the view as it is.
            let resized = live.terminal.as_ref().is_some_and(|held| {
                (held.cols().ok(), held.rows().ok()) != (Some(painted.cols), Some(painted.rows))
            });
            if resized && let Some(scroll) = live.scroll.as_mut() {
                scroll.pages.clear();
                scroll.asked.clear();
            }
            live.terminal = Some(terminal);
            live.asks = 0;
            live.dirty = true;
        }
        Event::Bytes(bytes) => {
            let bytes = live.apc.filter(bytes);
            if let Some(terminal) = &mut live.terminal {
                terminal.vt_write(&bytes);
                live.dirty = true;
            }
        }
        Event::Replayed => {
            // Even with 0 missed frames, mark dirty so the live terminal replaces any CLI fallback frame.
            live.asks = 0;
            live.dirty = true;
        }
        Event::Resync => {
            live.asked = now;
            live.asks = 0;
            live.stream.resync(&mut out);
        }
        Event::Refused => return Err(HELD.to_owned()),
        Event::Lines {
            total,
            epoch,
            continued,
        } => {
            // The output after this snapshot follows on from the last chunk fed only when no
            // chunk was missed between; otherwise a `tsp` string the filter is inside may have
            // ended unseen.
            if !continued {
                live.apc = ApcFilter::default();
            }
            let rows = live
                .terminal
                .as_ref()
                .and_then(|t| t.rows().ok())
                .unwrap_or(0);
            if let Some(scroll) = live.scroll.as_mut() {
                scroll.total = total;
                if scroll.epoch != epoch {
                    scroll.pages.clear();
                    scroll.asked.clear();
                }
                scroll.epoch = epoch;
                scroll.offset = scroll.offset.min(total);
                scroll.fresh = true;
                live.dirty = true;
                if scroll.offset == 0 {
                    live.scroll = None;
                }
                live.want(rows, &mut out);
            }
        }
        Event::Page { start, rows } => {
            let height = live
                .terminal
                .as_ref()
                .and_then(|t| t.rows().ok())
                .unwrap_or(0);
            if let Some(scroll) = live.scroll.as_mut() {
                // The same page asked at another line comes shorter or longer: keep the longer.
                if scroll
                    .pages
                    .get(&start)
                    .is_none_or(|held| held.len() < rows.len())
                {
                    scroll.pages.insert(start, rows);
                }
                live.dirty = true;
                live.want(height, &mut out);
            }
        }
        Event::Attention(panes) => {
            *attention = Some(panes);
        }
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

/// `frame` (the live screen) with the history lines in view drawn above it.
pub(super) fn history(
    reader: &mut Reader,
    theme: &Theme,
    scroll: &Scroll,
    frame: &RenderFrame,
) -> crate::Result<RenderFrame> {
    let shown = scroll.shown(u64::from(frame.rows));
    let held = u16::try_from(shown.end - shown.start).unwrap_or(frame.rows);
    let mut merged = RenderFrame {
        cursor: crate::render::Cursor::default(),
        runs: Vec::new(),
        ..frame.clone()
    };
    if held > 0 {
        let rows: Vec<Option<&Vec<Run>>> = shown.map(|at| scroll.line(at)).collect();
        let mut terminal = Terminal::new(Options {
            cols: frame.cols.max(1),
            rows: held,
            max_scrollback: 0,
        })?;
        theme.apply(&mut terminal)?;
        let mut vt = String::new();
        snapshot::lines_vt(&rows, &mut vt);
        terminal.vt_write(vt.as_bytes());
        merged.runs = reader.read(&terminal)?.runs;
    }
    merged.runs.extend(frame.runs.iter().filter_map(|run| {
        let row = run.row.checked_add(held)?;
        (row < frame.rows).then(|| crate::render::Run { row, ..run.clone() })
    }));
    Ok(merged)
}
