//! The session daemon's socket protocol: a `u32` little-endian length, then
//! one protobuf message whose only field is the message type and whose value
//! is the message itself. Only what the live terminal needs is spoken, and
//! type 28 (which stops a daemon) has no builder here and never will.

use crate::{Error, Result};
use std::io::{ErrorKind, Read};

/// The oldest daemon protocol level this client accepts.
pub(super) const LEVEL: u64 = 67;
/// The protocol level advertised in `Hello`, so connecting from mobile never
/// downgrades desktop Tern's OMP surface capabilities (`jobs`, `inline`, `hold`, `links`).
pub(super) const HELLO_LEVEL: u64 = 88;
/// A viewer that gets live output and holds no exclusive claim on a pane.
pub(super) const KIND_VIEWER: u64 = 1;
/// The most a frame may carry, matching Tern daemon's `MAX_FRAME`.
const FRAME_LIMIT: usize = 256 << 20;
/// Explicit byte budget for scrollback page requests (`HistoryPage.max`, field 3).
const SCROLLBACK_PAGE_MAX: u64 = 256 << 10;

/// Client to daemon message types.
mod to {
    pub const HELLO: u32 = 1;
    pub const INPUT: u32 = 3;
    pub const RESIZE: u32 = 4;
    pub const ACTIVE: u32 = 9;
    pub const SEND_KEY: u32 = 18;
    pub const SEND_MOUSE: u32 = 19;
    pub const PASTE: u32 = 20;
    pub const SUBSCRIBE_EVENTS: u32 = 21;
    pub const SUBSCRIBE: u32 = 59;
    pub const SCROLLBACK: u32 = 60;
    pub const ATTENTION: u32 = 64;
    pub const ACK: u32 = 75;
}

/// Daemon to client message types.
mod from {
    pub const WELCOME: u32 = 1;
    pub const SNAPSHOT: u32 = 2;
    pub const SCROLLBACK_PAGE: u32 = 3;
    pub const OUTPUT: u32 = 4;
    pub const EVENT: u32 = 16;
    pub const SNAPSHOT_END: u32 = 31;
    pub const TOKEN: u32 = 47;
    pub const STATUS: u32 = 48;
    pub const ATTENTION: u32 = 51;
}

/// The `pane_resized` event's number in an event push, and its mask bit.
const EVENT_PANE_RESIZED: u32 = 4;
pub(super) const MASK_PANE_RESIZED: u64 = 1 << (EVENT_PANE_RESIZED - 1);

// ---- protobuf -------------------------------------------------------------

fn put_varint(buf: &mut Vec<u8>, mut value: u64) {
    while value >= 0x80 {
        buf.push((value & 0x7f) as u8 | 0x80);
        value >>= 7;
    }
    buf.push(value as u8);
}

/// A varint field; zero is left out, as proto3 does.
fn put_num(buf: &mut Vec<u8>, field: u32, value: u64) {
    if value != 0 {
        put_varint(buf, u64::from(field) << 3);
        put_varint(buf, value);
    }
}

/// An explicit proto3 optional varint field (present even when zero).
fn put_opt_num(buf: &mut Vec<u8>, field: u32, value: u64) {
    put_varint(buf, u64::from(field) << 3);
    put_varint(buf, value);
}

fn put_bytes(buf: &mut Vec<u8>, field: u32, bytes: &[u8]) {
    put_varint(buf, u64::from(field) << 3 | 2);
    put_varint(buf, bytes.len() as u64);
    buf.extend_from_slice(bytes);
}

/// What one field of a message holds.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(super) enum Value<'a> {
    Varint(u64),
    Bytes(&'a [u8]),
    /// A fixed32 or fixed64.
    Fixed(u64),
}

fn varint(buf: &[u8], pos: &mut usize) -> Result<u64> {
    let mut value = 0u64;
    for shift in (0..64).step_by(7) {
        let byte = *buf.get(*pos).ok_or_else(|| bad("a varint is cut off"))?;
        *pos += 1;
        value |= u64::from(byte & 0x7f) << shift;
        if byte & 0x80 == 0 {
            return Ok(value);
        }
    }
    Err(bad("a varint is too long"))
}

pub(super) fn bad(what: &str) -> Error {
    Error::TernProtocol(what.to_owned())
}

/// The fields of a message, in order; a repeated field appears once per value.
#[derive(Debug, Clone, Default)]
pub(super) struct Fields<'a>(Vec<(u32, Value<'a>)>);

impl<'a> Fields<'a> {
    pub(super) fn parse(buf: &'a [u8]) -> Result<Self> {
        let mut fields = Vec::with_capacity(8);
        let mut pos = 0;
        while pos < buf.len() {
            let key = varint(buf, &mut pos)?;
            let number = u32::try_from(key >> 3).map_err(|_| bad("a field number is too big"))?;
            let value = match key & 7 {
                0 => Value::Varint(varint(buf, &mut pos)?),
                1 => Value::Fixed(u64::from_le_bytes(take(buf, &mut pos)?)),
                5 => Value::Fixed(u64::from(u32::from_le_bytes(take(buf, &mut pos)?))),
                2 => {
                    let len = usize::try_from(varint(buf, &mut pos)?)
                        .map_err(|_| bad("a field is too long"))?;
                    let end = pos
                        .checked_add(len)
                        .filter(|end| *end <= buf.len())
                        .ok_or_else(|| bad("a field runs past its message"))?;
                    let bytes = &buf[pos..end];
                    pos = end;
                    Value::Bytes(bytes)
                }
                _ => return Err(bad("a field has an unknown wire type")),
            };
            fields.push((number, value));
        }
        Ok(Self(fields))
    }

    /// The number of the first field: a frame's message type.
    #[cfg(test)]
    pub(super) fn first_field(&self) -> u32 {
        self.0.first().map_or(0, |(number, _)| *number)
    }

    pub(super) fn num(&self, field: u32) -> Option<u64> {
        self.0.iter().find_map(|(number, value)| match value {
            Value::Varint(value) | Value::Fixed(value) if *number == field => Some(*value),
            _ => None,
        })
    }

    pub(super) fn bytes(&self, field: u32) -> Option<&'a [u8]> {
        self.0.iter().find_map(|(number, value)| match value {
            Value::Bytes(bytes) if *number == field => Some(*bytes),
            _ => None,
        })
    }

    /// Every value of a repeated length-delimited field, in order.
    pub(super) fn all_bytes(&self, field: u32) -> impl Iterator<Item = &'a [u8]> + '_ {
        self.0
            .iter()
            .filter_map(move |(number, value)| match value {
                Value::Bytes(bytes) if *number == field => Some(*bytes),
                _ => None,
            })
    }

    pub(super) fn message(&self, field: u32) -> Result<Option<Fields<'a>>> {
        self.bytes(field).map(Fields::parse).transpose()
    }
}

fn take<const N: usize>(buf: &[u8], pos: &mut usize) -> Result<[u8; N]> {
    let end = pos
        .checked_add(N)
        .filter(|end| *end <= buf.len())
        .ok_or_else(|| bad("a fixed field is cut off"))?;
    let mut out = [0; N];
    out.copy_from_slice(&buf[*pos..end]);
    *pos = end;
    Ok(out)
}

/// The packed varints of a field, as the daemon writes lists of ids and tab stops.
pub(super) fn packed(buf: &[u8]) -> Result<Vec<u64>> {
    let mut pos = 0;
    let mut out = Vec::new();
    while pos < buf.len() {
        out.push(varint(buf, &mut pos)?);
    }
    Ok(out)
}

// ---- frames ---------------------------------------------------------------

/// Read one frame's message. `Ok(None)` is the peer closing between frames.
pub(super) fn read_frame(from: &mut impl Read) -> Result<Option<Vec<u8>>> {
    let mut len = [0u8; 4];
    match from.read_exact(&mut len) {
        Ok(()) => {}
        Err(error) if error.kind() == ErrorKind::UnexpectedEof => return Ok(None),
        Err(error) => return Err(error.into()),
    }
    let len = u32::from_le_bytes(len) as usize;
    if len > FRAME_LIMIT {
        return Err(bad("a frame is far larger than the daemon sends"));
    }
    let mut body = vec![0; len];
    from.read_exact(&mut body)?;
    Ok(Some(body))
}

/// Append one frame: `kind` holding what `fill` writes.
fn frame(buf: &mut Vec<u8>, kind: u32, fill: impl FnOnce(&mut Vec<u8>)) {
    let mut inner = Vec::new();
    fill(&mut inner);
    let mut envelope = Vec::with_capacity(inner.len() + 8);
    put_bytes(&mut envelope, kind, &inner);
    buf.extend_from_slice(&(envelope.len() as u32).to_le_bytes());
    buf.extend_from_slice(&envelope);
}

// ---- client to daemon -----------------------------------------------------

pub(super) fn hello(buf: &mut Vec<u8>) {
    frame(buf, to::HELLO, |m| {
        put_num(m, 1, HELLO_LEVEL);
        put_num(m, 3, KIND_VIEWER);
        // `every = true` (level 70): hear panes across all desktop windows instead of only window "".
        put_num(m, 6, 1);
    });
}

/// Ask for a pane's snapshot and live output; `token` is the daemon's
/// instance token (run epoch).
pub(super) fn subscribe(buf: &mut Vec<u8>, pane: u64, token: u64) {
    subscribe_since(buf, pane, token, None);
}

/// Ask for a pane's delta replay since `have` (when the daemon still holds
/// every frame after `have` for run `token`), falling back to a snapshot.
pub(super) fn subscribe_since(buf: &mut Vec<u8>, pane: u64, token: u64, have: Option<u64>) {
    frame(buf, to::SUBSCRIBE, |m| {
        put_num(m, 1, pane);
        put_num(m, 2, token);
        if let Some(seq) = have {
            put_opt_num(m, 3, seq);
        }
    });
}

/// Ask for the scrollback page that holds line `line` (1-based from the
/// oldest line), cut at it; a line past the end gets the last page.
///
/// `epoch` is the status's scrollback epoch (`S→C 48.6`, 0 while absent): the
/// daemon answers a page only for the epoch it is at, and otherwise sends a
/// fresh snapshot instead.
pub(super) fn scrollback(buf: &mut Vec<u8>, pane: u64, line: u64, epoch: u64) {
    frame(buf, to::SCROLLBACK, |m| {
        put_num(m, 1, pane);
        put_num(m, 2, line);
        put_num(m, 3, SCROLLBACK_PAGE_MAX);
        put_num(m, 4, epoch);
    });
}

/// Give back the credit of what was received. Unacked output stops the daemon.
pub(super) fn ack(buf: &mut Vec<u8>, pane: u64, cost: u64) {
    frame(buf, to::ACK, |m| {
        put_num(m, 1, pane);
        put_num(m, 2, cost);
    });
}

pub(super) fn input(buf: &mut Vec<u8>, pane: u64, bytes: &[u8]) {
    frame(buf, to::INPUT, |m| {
        put_num(m, 1, pane);
        put_bytes(m, 2, bytes);
    });
}

pub(super) fn paste(buf: &mut Vec<u8>, pane: u64, text: &str) {
    frame(buf, to::PASTE, |m| {
        put_num(m, 1, pane);
        put_bytes(m, 2, text.as_bytes());
    });
}

/// A key by name (`Enter`, `Up`, `F5`, or one character) with Tern's modifier
/// bits (shift 1, alt 2, ctrl 4, meta 8): the daemon encodes it for the
/// pane's keyboard mode.
pub(super) fn send_key(buf: &mut Vec<u8>, pane: u64, key: &str, modifiers: u8) {
    frame(buf, to::SEND_KEY, |m| {
        put_num(m, 1, pane);
        put_bytes(m, 2, key.as_bytes());
        put_num(m, 3, u64::from(modifiers));
    });
}

/// What a mouse message does.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(super) enum MouseAction {
    Press = 1,
    Release = 2,
    Move = 3,
}

/// A mouse event at a 0-based cell. Buttons: 1 left, 2 middle, 3 right,
/// 4 and 5 wheel up and down, 6 and 7 wheel left and right.
pub(super) fn send_mouse(
    buf: &mut Vec<u8>,
    pane: u64,
    action: MouseAction,
    button: u8,
    column: u16,
    row: u16,
    modifiers: u8,
) {
    frame(buf, to::SEND_MOUSE, |m| {
        put_num(m, 1, pane);
        put_num(m, 2, action as u64);
        put_num(m, 3, u64::from(button));
        put_num(m, 4, u64::from(column));
        put_num(m, 5, u64::from(row));
        put_num(m, 6, u64::from(modifiers));
    });
}

/// Size the pane to `cols` x `rows`. The daemon keeps one size per client and
/// applies the one of whoever was last [`active`]; nothing is answered.
pub(super) fn resize(buf: &mut Vec<u8>, pane: u64, cols: u16, rows: u16, cell: (u32, u32)) {
    frame(buf, to::RESIZE, |m| {
        put_num(m, 1, pane);
        put_num(m, 2, u64::from(cols));
        put_num(m, 3, u64::from(rows));
        put_num(m, 4, u64::from(cell.0) * u64::from(cols));
        put_num(m, 5, u64::from(cell.1) * u64::from(rows));
    });
}

/// "This client is the one in use": the PTY takes this client's size.
pub(super) fn active(buf: &mut Vec<u8>) {
    frame(buf, to::ACTIVE, |_| {});
}

pub(super) fn subscribe_events(buf: &mut Vec<u8>, mask: u64) {
    frame(buf, to::SUBSCRIBE_EVENTS, |m| put_num(m, 1, mask));
}

/// Ask the daemon for live `Reply.Attention` pushes across all panes (level 48+).
pub(super) fn attention(buf: &mut Vec<u8>, on: bool) {
    frame(buf, to::ATTENTION, |m| put_num(m, 1, u64::from(on)));
}

/// One pane's summary from `Reply.Attention`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(super) struct PaneAttention {
    pub pane: u64,
    pub state: u64,
}

// ---- daemon to client -----------------------------------------------------

/// One message from the daemon, borrowing the frame it was read from.
#[derive(Debug, PartialEq, Eq)]
pub(super) enum In<'a> {
    Welcome {
        /// The daemon's protocol level.
        level: u64,
    },
    Token(u64),
    /// A pane's whole screen; `body` is read by [`super::snapshot`].
    Snapshot {
        pane: u64,
        body: &'a [u8],
    },
    SnapshotEnd(u64),
    Status {
        pane: u64,
        /// Another window holds the pane, or there is no such pane: no stream follows.
        refused: bool,
        /// True when the daemon replayed missed output frames instead of sending a snapshot.
        replayed: bool,
        /// The last output sequence the snapshot or replay covers.
        floor: u64,
        /// Lines of scrollback the pane holds.
        lines: u64,
        /// The scrollback epoch: it changes when a resize reflows the history.
        epoch: u64,
    },
    Output {
        pane: u64,
        data: &'a [u8],
        /// This chunk's number, per pane; `0` on a credit marker.
        seq: u64,
        /// What to acknowledge: the chunk's cost, or the snapshot's marker cost.
        credit: u64,
    },
    PaneResized {
        pane: u64,
        cols: u16,
        rows: u16,
    },
    /// A scrollback page: the rows after `start` lines, in the grid row encoding.
    Page {
        pane: u64,
        start: u64,
        rows: Vec<u8>,
    },
    /// Live attention summary across all daemon panes (`Reply.Attention`).
    Attention(Vec<PaneAttention>),
    /// Any other message; ignoring what is not understood is the protocol's rule.
    Other(u32),
}

pub(super) fn decode(frame: &[u8]) -> Result<In<'_>> {
    let envelope = Fields::parse(frame)?;
    let Some((kind, Value::Bytes(body))) = envelope.0.first().copied() else {
        return Err(bad("a frame has no message"));
    };
    let m = Fields::parse(body)?;
    Ok(match kind {
        from::WELCOME => In::Welcome {
            level: m.num(7).unwrap_or(0),
        },
        from::TOKEN => In::Token(m.num(1).unwrap_or(0)),
        from::SNAPSHOT => In::Snapshot {
            pane: m.num(1).unwrap_or(0),
            body,
        },
        from::SNAPSHOT_END => In::SnapshotEnd(m.num(1).unwrap_or(0)),
        from::STATUS => In::Status {
            pane: m.num(1).unwrap_or(0),
            refused: m.num(5) == Some(1),
            replayed: m.num(4) == Some(1),
            floor: m.num(2).unwrap_or(0),
            lines: m.num(3).unwrap_or(0),
            epoch: m.num(6).unwrap_or(0),
        },
        from::OUTPUT => In::Output {
            pane: m.num(1).unwrap_or(0),
            data: m.bytes(2).unwrap_or_default(),
            seq: m.num(3).unwrap_or(0),
            credit: m.num(6).or_else(|| m.num(4)).unwrap_or(0),
        },
        from::SCROLLBACK_PAGE => In::Page {
            pane: m.num(1).unwrap_or(0),
            start: m.num(4).unwrap_or(0),
            rows: inflate(&m)?,
        },
        from::ATTENTION => {
            let mut panes = Vec::new();
            for &(field, value) in &m.0 {
                if field == 1
                    && let Value::Bytes(raw) = value
                {
                    let summary = Fields::parse(raw)?;
                    if let Some(pane) = summary.num(1) {
                        panes.push(PaneAttention {
                            pane,
                            state: summary.num(6).unwrap_or(0),
                        });
                    }
                }
            }
            In::Attention(panes)
        }
        from::EVENT => match m.message(EVENT_PANE_RESIZED)? {
            Some(resized) => In::PaneResized {
                pane: resized.num(1).unwrap_or(0),
                cols: u16::try_from(resized.num(2).unwrap_or(0)).unwrap_or(0),
                rows: u16::try_from(resized.num(3).unwrap_or(0)).unwrap_or(0),
            },
            None => In::Other(kind),
        },
        other => In::Other(other),
    })
}

/// The rows of a scrollback page: each block is raw deflate, a sealed full
/// page in field 3 or the open tail in field 5 (its line count, field 4,
/// is implied by the rows themselves).
fn inflate(page: &Fields<'_>) -> Result<Vec<u8>> {
    use std::io::Read as _;
    let mut out = Vec::new();
    for block in page.all_bytes(3) {
        let block = Fields::parse(block)?;
        for compressed in block.all_bytes(3).chain(block.all_bytes(5)) {
            flate2::read::DeflateDecoder::new(compressed)
                .take(PAGE_LIMIT)
                .read_to_end(&mut out)
                .map_err(|_| bad("a scrollback page does not inflate"))?;
        }
    }
    Ok(out)
}

/// The most one block may inflate to.
const PAGE_LIMIT: u64 = 8 << 20;
