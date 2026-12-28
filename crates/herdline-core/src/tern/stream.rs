//! One live pane over the daemon's socket. A connection says hello, waits for
//! the instance token, sizes the pane to the phone, subscribes, and then is
//! one snapshot followed by the pane's raw output, every chunk acknowledged.
//! [`PaneStream`] is that conversation as a state machine with no I/O of its
//! own: it takes decoded messages and answers with the bytes to send back and
//! what the screen must do. [`open`] is the I/O around it.

use super::{
    Runner,
    snapshot::{self, Painted, Run},
    wire::{self, In},
};
use crate::{Error, Result};
use crossbeam_channel::Sender;
use herdr_client::protocol::{
    ClientKeyCode, ClientKeyKind, ClientMouseButton, ClientMouseKind, ClientPaneInputEvent,
};
use std::{io::Write, os::unix::net::UnixStream, sync::Arc, thread, time::Duration};

/// How long a daemon may take to answer a probe's hello.
const PROBE_WAIT: Duration = Duration::from_secs(5);
/// A write the host does not take within this ends the connection.
const WRITE_WAIT: Duration = Duration::from_secs(3);

/// A pane's size and the pixel size of one cell, as the phone shows it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(super) struct Size {
    pub cols: u16,
    pub rows: u16,
    pub cell: (u32, u32),
}

impl Size {
    fn cells(self) -> (u16, u16) {
        (self.cols, self.rows)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
enum Phase {
    /// Hello sent.
    Welcome,
    /// Welcomed; the token follows.
    Token,
    /// Subscribed; the snapshot and its status follow.
    Snapshot,
    Live,
    Refused,
}

/// What a message did to the pane's screen.
#[derive(Debug, PartialEq, Eq)]
pub(super) enum Event<'a> {
    Nothing,
    /// Start over from this screen.
    Reset(Painted),
    /// Program output to feed to the terminal.
    Bytes(&'a [u8]),
    /// Delta-replay succeeded and caught up to live (even with 0 missed frames).
    Replayed,
    /// Output was missed: the screen can no longer be trusted. Connect again
    /// for a fresh snapshot.
    Resync,
    /// The daemon will not stream this pane.
    Refused,
    /// The status of a snapshot: how many lines of scrollback the pane holds,
    /// and whether the output after it follows straight on from the last chunk
    /// fed (`continued`), so a string cut by the snapshot is still open.
    Lines {
        total: u64,
        epoch: u64,
        continued: bool,
    },
    /// A scrollback page: the lines after the first `start` ones.
    Page {
        start: u64,
        rows: Vec<Vec<Run>>,
    },
    /// Live attention update across all daemon panes.
    Attention(Vec<wire::PaneAttention>),
}

/// Durable cursor of a pane mirror for flicker-free delta replay on reconnect.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(super) struct SyncCursor {
    /// Daemon run epoch (`In::Token`).
    pub token: u64,
    /// Last applied output sequence (`next - 1`).
    pub seq: u64,
    /// Terminal dimensions of the retained screen.
    pub shown: (u16, u16),
}

/// The conversation on one connection for one pane.
#[derive(Debug)]
pub(super) struct PaneStream {
    pane: u64,
    phase: Phase,
    /// The size this connection asks the pane to take; `None` follows the pane.
    imposed: Option<Size>,
    /// The size of the screen last read from a snapshot.
    shown: Option<(u16, u16)>,
    /// The last output the snapshot already holds.
    floor: u64,
    /// The next output number expected.
    next: u64,
    /// The daemon's instance token, echoed in every subscribe.
    token: u64,
    /// Another client's size is the pane's now; typing here takes it back.
    followed: bool,
    /// A subscribe is out and its snapshot has not arrived.
    awaiting: bool,
    /// Prior cursor offered on reconnect for delta replay.
    resume: Option<SyncCursor>,
    /// True after sending `Sync { have: Some(..) }` while waiting for replay frames or fallback snapshot.
    resuming: bool,
}

impl PaneStream {
    pub(super) fn new(pane: u64, imposed: Option<Size>) -> Self {
        Self {
            pane,
            phase: Phase::Welcome,
            imposed,
            shown: None,
            floor: 0,
            next: 1,
            token: 0,
            followed: false,
            awaiting: false,
            resume: None,
            resuming: false,
        }
    }

    /// Reconnect with a retained screen at `cursor`: asks the daemon to replay
    /// only missed output frames when the daemon run epoch and size still match.
    pub(super) fn resume(pane: u64, imposed: Option<Size>, cursor: SyncCursor) -> Self {
        Self {
            pane,
            phase: Phase::Welcome,
            imposed,
            shown: Some(cursor.shown),
            floor: cursor.seq,
            next: cursor.seq.saturating_add(1),
            token: 0,
            followed: false,
            awaiting: false,
            resume: Some(cursor),
            resuming: false,
        }
    }

    /// Current sync cursor when the stream has reached Live with a known screen.
    pub(super) fn cursor(&self) -> Option<SyncCursor> {
        if self.phase != Phase::Live || self.token == 0 {
            return None;
        }
        let shown = self.shown?;
        Some(SyncCursor {
            token: self.token,
            seq: self.next.saturating_sub(1),
            shown,
        })
    }

    /// The first bytes to send on a new connection.
    pub(super) fn hello(&self) -> Vec<u8> {
        let mut out = Vec::new();
        wire::hello(&mut out);
        out
    }

    /// Whether snapshots and output are flowing for the pane.
    pub(super) fn live(&self) -> bool {
        self.phase == Phase::Live
    }

    /// Ask the pane to take `size` now, and for a snapshot of it at that size.
    pub(super) fn resize(&mut self, size: Size, out: &mut Vec<u8>) {
        self.imposed = Some(size);
        self.followed = false;
        if self.phase >= Phase::Snapshot {
            impose(out, self.pane, size);
            // A snapshot at the new size replaces what reflowing here guessed.
            self.resubscribe(out);
        }
    }

    /// Whether this connection has sized the pane, so a restore is owed.
    pub(super) fn imposed(&self) -> bool {
        self.imposed.is_some() && self.phase >= Phase::Snapshot
    }

    /// Typing makes this client the one whose size the pane follows again.
    pub(super) fn reclaim(&mut self, out: &mut Vec<u8>) {
        if self.followed {
            self.followed = false;
            wire::active(out);
        }
    }

    /// Whether the pane is at another client's size, which a restore must not undo.
    pub(super) fn followed(&self) -> bool {
        self.followed
    }

    /// Ask for a fresh snapshot: output was missed.
    pub(super) fn resync(&mut self, out: &mut Vec<u8>) {
        self.resubscribe(out);
    }

    /// Whether a snapshot was asked for and has not come.
    pub(super) fn awaiting(&self) -> bool {
        self.awaiting
    }

    /// Ask again for the snapshot, which the daemon ignores while it still
    /// counts a chunk of ours as unacknowledged.
    pub(super) fn retry(&mut self, out: &mut Vec<u8>) {
        if self.awaiting {
            let have = self.resuming.then(|| self.next.saturating_sub(1));
            wire::subscribe_since(out, self.pane, self.token, have);
        }
    }

    fn resubscribe(&mut self, out: &mut Vec<u8>) {
        self.resuming = false;
        self.resume = None;
        self.awaiting = true;
        wire::subscribe(out, self.pane, self.token);
    }

    /// Handle one message from the daemon, appending what to send in answer to `out`.
    pub(super) fn on<'a>(&mut self, message: In<'a>, out: &mut Vec<u8>) -> Result<Event<'a>> {
        Ok(match message {
            In::Welcome { level } => {
                if level < wire::LEVEL {
                    return Err(wire::bad(&format!(
                        "the daemon speaks protocol level {level}, this app needs {}",
                        wire::LEVEL
                    )));
                }
                self.phase = Phase::Token;
                Event::Nothing
            }
            In::Token(token) if self.phase == Phase::Token => {
                self.token = token;
                wire::subscribe_events(out, wire::MASK_PANE_RESIZED);
                if let Some(size) = self.imposed {
                    impose(out, self.pane, size);
                }
                let can_replay = self.resume.filter(|cursor| {
                    cursor.token == token
                        && self.imposed.is_none_or(|size| size.cells() == cursor.shown)
                });
                if let Some(cursor) = can_replay {
                    self.resuming = true;
                    self.floor = cursor.seq;
                    self.next = cursor.seq.saturating_add(1);
                    wire::subscribe_since(out, self.pane, token, Some(cursor.seq));
                } else {
                    self.resuming = false;
                    self.resume = None;
                    wire::subscribe(out, self.pane, token);
                }
                wire::attention(out, true);
                self.awaiting = true;
                self.phase = Phase::Snapshot;
                Event::Nothing
            }
            In::Snapshot { pane, body } if pane == self.pane && self.phase >= Phase::Snapshot => {
                let painted = snapshot::vt(body)?;
                self.awaiting = false;
                self.resuming = false;
                self.resume = None;
                self.shown = Some((painted.cols, painted.rows));
                // Until its status says which output it holds, nothing is live.
                self.phase = Phase::Snapshot;
                Event::Reset(painted)
            }
            In::Status {
                pane,
                refused,
                replayed,
                floor,
                lines,
                epoch,
            } if pane == self.pane => {
                if refused {
                    self.resuming = false;
                    self.phase = Phase::Refused;
                    return Ok(Event::Refused);
                }
                if self.phase == Phase::Snapshot
                    && replayed
                    && self.resuming
                    && self.shown.is_some()
                {
                    self.awaiting = false;
                    self.resuming = false;
                    self.resume = None;
                    if floor.saturating_add(1) == self.next {
                        self.floor = floor;
                        self.phase = Phase::Live;
                        return Ok(Event::Replayed);
                    }
                    // Replay had a sequence gap: fall back to a full snapshot.
                    return Ok(Event::Resync);
                }
                if self.phase == Phase::Snapshot && !replayed && self.shown.is_some() {
                    let continued = floor + 1 == self.next;
                    self.awaiting = false;
                    self.resuming = false;
                    self.resume = None;
                    self.floor = floor;
                    self.next = floor + 1;
                    self.phase = Phase::Live;
                    return Ok(Event::Lines {
                        total: lines,
                        epoch,
                        continued,
                    });
                }
                Event::Nothing
            }
            In::Page { pane, start, rows } if pane == self.pane && self.phase == Phase::Live => {
                Event::Page {
                    start,
                    rows: snapshot::page(&rows)?,
                }
            }
            In::Attention(panes) => Event::Attention(panes),
            In::Output {
                pane,
                data,
                seq,
                credit,
            } if pane == self.pane => {
                // Every chunk is acknowledged, whatever is done with it: the
                // daemon stops sending to a client that does not.
                if credit > 0 {
                    wire::ack(out, self.pane, credit);
                }
                let accepting =
                    self.phase == Phase::Live || (self.phase == Phase::Snapshot && self.resuming);
                if seq == 0 || !accepting || seq < self.next {
                    // The snapshot's credit marker, or output already applied.
                    Event::Nothing
                } else if seq > self.next {
                    Event::Resync
                } else {
                    self.next = seq + 1;
                    if data.is_empty() {
                        Event::Nothing
                    } else {
                        Event::Bytes(data)
                    }
                }
            }
            In::PaneResized { pane, cols, rows } if pane == self.pane => match self.shown {
                Some(shown) if self.phase == Phase::Live && shown != (cols, rows) => {
                    self.shown = Some((cols, rows));
                    self.followed = self
                        .imposed
                        .is_some_and(|size| size.cells() != (cols, rows));
                    self.resubscribe(out);
                    Event::Nothing
                }
                _ => Event::Nothing,
            },
            _ => Event::Nothing,
        })
    }
}

/// Size the pane and make this client the one whose size the PTY follows.
fn impose(out: &mut Vec<u8>, pane: u64, size: Size) {
    wire::resize(out, pane, size.cols, size.rows, size.cell);
    wire::active(out);
}

// ---- input ------------------------------------------------------------------

/// Tern's modifier bits (shift 1, alt 2, ctrl 4, super 8, hyper 16, meta 32) from
/// the phone's (shift 1, ctrl 2, alt 4, super 8, hyper 16, meta 32).
fn modifiers(bits: u8) -> u8 {
    let mut out = bits & 1;
    for (from, to) in [(2, 4), (4, 2), (8, 8), (16, 16), (32, 32)] {
        if bits & from != 0 {
            out |= to;
        }
    }
    out
}

/// A key as the daemon names it, with the modifier bits it adds.
fn key_name(code: &ClientKeyCode) -> Option<(String, u8)> {
    let name = match code {
        ClientKeyCode::Backspace => "Backspace".to_owned(),
        ClientKeyCode::Enter => "Enter".to_owned(),
        ClientKeyCode::Left => "Left".to_owned(),
        ClientKeyCode::Right => "Right".to_owned(),
        ClientKeyCode::Up => "Up".to_owned(),
        ClientKeyCode::Down => "Down".to_owned(),
        ClientKeyCode::Home => "Home".to_owned(),
        ClientKeyCode::End => "End".to_owned(),
        ClientKeyCode::PageUp => "PageUp".to_owned(),
        ClientKeyCode::PageDown => "PageDown".to_owned(),
        ClientKeyCode::Tab => "Tab".to_owned(),
        // The daemon has no name for it: it is Tab with Shift.
        ClientKeyCode::BackTab => return Some(("Tab".to_owned(), 1)),
        ClientKeyCode::Delete => "Delete".to_owned(),
        ClientKeyCode::Insert => "Insert".to_owned(),
        ClientKeyCode::Esc => "Escape".to_owned(),
        ClientKeyCode::Char(' ') => "Space".to_owned(),
        ClientKeyCode::Char(c) if !c.is_control() => c.to_string(),
        ClientKeyCode::Char(_) | ClientKeyCode::Null => return None,
        ClientKeyCode::F(n) if (1..=24).contains(n) => format!("F{n}"),
        ClientKeyCode::F(_) => return None,
    };
    Some((name, 0))
}

/// What the pane's input events are on the wire, in order. Text is typed as
/// bytes, keys are named for the daemon to encode in the pane's keyboard mode,
/// a paste is the daemon's to bracket, and the mouse is its to report.
pub(super) fn input(pane: u64, events: &[ClientPaneInputEvent], out: &mut Vec<u8>) {
    let mut typed = String::new();
    let flush = |typed: &mut String, out: &mut Vec<u8>| {
        if !typed.is_empty() {
            wire::input(out, pane, typed.as_bytes());
            typed.clear();
        }
    };
    for event in events {
        match event {
            ClientPaneInputEvent::TextCommit(text) => typed.push_str(text),
            ClientPaneInputEvent::Key {
                code,
                modifiers: bits,
                kind,
                ..
            } => {
                if *kind == ClientKeyKind::Release {
                    continue;
                }
                let Some((name, extra)) = key_name(code) else {
                    continue;
                };
                flush(&mut typed, out);
                wire::send_key(out, pane, &name, modifiers(*bits) | extra);
            }
            ClientPaneInputEvent::Paste(text) if !text.is_empty() => {
                flush(&mut typed, out);
                wire::paste(out, pane, text);
            }
            ClientPaneInputEvent::Mouse {
                kind,
                position,
                modifiers: bits,
                lines,
                ..
            } => {
                let (column, row) = match position {
                    herdr_client::protocol::ClientMousePosition::Cell { column, row }
                    | herdr_client::protocol::ClientMousePosition::Pixels { column, row, .. } => {
                        (*column, *row)
                    }
                };
                let button = |button: &ClientMouseButton| match button {
                    ClientMouseButton::Left => 1,
                    ClientMouseButton::Middle => 2,
                    ClientMouseButton::Right => 3,
                };
                let (action, button, repeat) = match kind {
                    ClientMouseKind::Down(b) => (wire::MouseAction::Press, button(b), 1),
                    ClientMouseKind::Up(b) => (wire::MouseAction::Release, button(b), 1),
                    ClientMouseKind::Drag(b) => (wire::MouseAction::Move, button(b), 1),
                    ClientMouseKind::Moved => (wire::MouseAction::Move, 0, 1),
                    ClientMouseKind::ScrollUp => (wire::MouseAction::Press, 4, (*lines).max(1)),
                    ClientMouseKind::ScrollDown => (wire::MouseAction::Press, 5, (*lines).max(1)),
                    ClientMouseKind::ScrollLeft => (wire::MouseAction::Press, 6, (*lines).max(1)),
                    ClientMouseKind::ScrollRight => (wire::MouseAction::Press, 7, (*lines).max(1)),
                };
                flush(&mut typed, out);
                for _ in 0..repeat {
                    wire::send_mouse(out, pane, action, button, column, row, modifiers(*bits));
                }
            }
            ClientPaneInputEvent::Paste(_) => {}
        }
    }
    flush(&mut typed, out);
}

// ---- connections --------------------------------------------------------------

/// What a connection's threads tell the pump.
pub(super) enum Wire {
    /// The socket is open and hello is sent; this is the end to write to.
    Opened { conn: u64, writer: UnixStream },
    /// One frame the daemon sent.
    Frame { conn: u64, data: Vec<u8> },
    /// The connection could not be opened, or ended.
    Closed { conn: u64, error: Option<String> },
}

/// Open a connection to the daemon at `path` on its own thread: connect, say
/// hello, then read frames until it ends, each one handed to `to`. The pump
/// never waits on the host.
pub(super) fn open(
    runner: Arc<dyn Runner>,
    path: String,
    conn: u64,
    hello: Vec<u8>,
    to: Sender<Wire>,
) {
    let spawned = thread::Builder::new()
        .name("herdline-tern-stream".into())
        .spawn({
            let to = to.clone();
            move || {
                let outcome = (|| -> Result<()> {
                    let mut stream = runner.connect_socket(&path)?;
                    stream.set_write_timeout(Some(WRITE_WAIT))?;
                    let mut writer = stream.try_clone()?;
                    writer.write_all(&hello)?;
                    if to.send(Wire::Opened { conn, writer }).is_err() {
                        return Ok(());
                    }
                    while let Some(data) = wire::read_frame(&mut stream)? {
                        if to.send(Wire::Frame { conn, data }).is_err() {
                            break;
                        }
                    }
                    Ok(())
                })();
                let _ = to.send(Wire::Closed {
                    conn,
                    error: outcome.err().map(|error| error.to_string()),
                });
            }
        });
    if let Err(error) = spawned {
        let _ = to.send(Wire::Closed {
            conn,
            error: Some(error.to_string()),
        });
    }
}

/// Whether the daemon at `path` answers a hello with a protocol level this
/// client speaks. Blocks for at most a few seconds.
pub(super) fn probe(runner: &dyn Runner, path: &str) -> Result<()> {
    let mut stream = runner.connect_socket(path)?;
    stream.set_read_timeout(Some(PROBE_WAIT))?;
    stream.set_write_timeout(Some(WRITE_WAIT))?;
    let mut hello = Vec::new();
    wire::hello(&mut hello);
    stream.write_all(&hello)?;
    let frame = wire::read_frame(&mut stream)
        .map_err(|error| match error {
            Error::Io(error)
                if matches!(
                    error.kind(),
                    std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut
                ) =>
            {
                Error::Timeout
            }
            other => other,
        })?
        .ok_or_else(|| wire::bad("the daemon closed the connection on hello"))?;
    let mut machine = PaneStream::new(0, None);
    machine.on(wire::decode(&frame)?, &mut Vec::new())?;
    let _ = stream.shutdown(std::net::Shutdown::Both);
    Ok(())
}
