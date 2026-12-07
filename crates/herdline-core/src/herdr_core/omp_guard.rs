//! Terminal modes an omp terminal never set itself, kept off the phone's
//! screen. omp 19.4.x paints tool previews (a written file, an edit) without
//! stripping control characters, so a preview holding raw escape bytes
//! switches the terminal to the alternate screen, origin mode, a hidden
//! cursor or mouse tracking. herdr-core keeps that state and replays it on
//! every attach and history repaint, leaving the session without scrollback
//! or cursor.
//!
//! omp draws every row it paints between `?7l` and `?7h` (autowrap off), and
//! never changes a mode there; a mode change inside such a span is preview
//! content and is dropped.
//!
//! herdr-core's first paint of an attach starts at its `CAN`, which can follow
//! a few queries in the same frame, and replays the modes the core's screen
//! holds as one cluster. A cluster that turns on origin mode (`?6h`), which
//! omp never does, is a leak recorded earlier: its alternate screen, origin
//! mode, scroll region, hidden cursor and mouse tracking are dropped. The
//! cluster's `?1049h` comes before its `?6h`, so suspect modes are held until
//! `?6h` decides, or until a row, text or the hold's size says no leak. A
//! full-screen omp paint has no `?6h` and passes unchanged. A repair ends
//! with the cluster, at the first text or row after it: omp's own later
//! modes (a full-screen view, a hidden cursor) are its own again.

/// Longest escape sequence held while its end has not arrived; a longer one
/// is passed through as is.
const MAX_SEQUENCE: usize = 4096;
/// Most text a held cluster may span before it is let through unchanged.
const MAX_HELD_TEXT: usize = 256;
/// Most sequences a held cluster may hold.
const MAX_HELD: usize = 64;

/// Where a first paint is in deciding whether it carries a leak.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
enum Paint {
    /// No first paint, or one already decided.
    #[default]
    Settled,
    /// After `CAN`, before any suspect mode.
    Open,
    /// Suspect modes seen; `pending` holds them and what followed.
    Holding,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
enum State {
    #[default]
    Ground,
    Escape,
    Csi,
    /// OSC, DCS, APC, PM or SOS: until ST or BEL.
    String,
    StringEscape,
}

#[derive(Debug, Clone, Default)]
pub struct Guard {
    state: State,
    held: Vec<u8>,
    /// Inside a row span: after `?7l`, before `?7h`.
    row: bool,
    /// The leak cluster of the current paint is being repaired: until the
    /// first text or row after it.
    repair: bool,
    paint: Paint,
    /// Held while [`Paint::Holding`]: sequences and text runs, in order.
    pending: Vec<Vec<u8>>,
    pending_text: usize,
}

impl Guard {
    pub fn reset(&mut self) {
        *self = Self::default();
    }

    /// `bytes` without the modes omp never sets, appended to `out`.
    pub fn filter(&mut self, bytes: &[u8], out: &mut Vec<u8>) {
        out.reserve(bytes.len());
        for &byte in bytes {
            self.step(byte, out);
        }
    }

    /// herdr-core's `CAN`: a first paint starts, undecided.
    fn start_paint(&mut self, out: &mut Vec<u8>) {
        self.settle(false, out);
        self.state = State::Ground;
        self.held.clear();
        self.row = false;
        self.repair = false;
        self.paint = Paint::Open;
        out.push(0x18);
    }

    /// Text or a whole sequence, in order with what is held.
    fn emit(&mut self, bytes: &[u8], out: &mut Vec<u8>) {
        if self.paint != Paint::Holding {
            if bytes.first() != Some(&0x1b) {
                self.repair = false;
            }
            out.extend_from_slice(bytes);
            return;
        }
        if bytes.first() == Some(&0x1b) {
            self.pending.push(bytes.to_vec());
        } else {
            self.pending_text += bytes.len();
            match self.pending.last_mut() {
                Some(last) if last.first() != Some(&0x1b) => last.extend_from_slice(bytes),
                _ => self.pending.push(bytes.to_vec()),
            }
        }
        if self.pending_text > MAX_HELD_TEXT || self.pending.len() > MAX_HELD {
            self.settle(false, out);
        }
    }

    /// The held cluster is decided: repaired (`?6h` seen) or let through.
    fn settle(&mut self, repair: bool, out: &mut Vec<u8>) {
        if self.paint == Paint::Settled {
            return;
        }
        self.paint = Paint::Settled;
        self.repair = repair;
        for item in std::mem::take(&mut self.pending) {
            if item.first() != Some(&0x1b) || self.keep(&item) {
                out.extend_from_slice(&item);
            }
        }
        self.pending_text = 0;
    }

    fn step(&mut self, byte: u8, out: &mut Vec<u8>) {
        match self.state {
            State::Ground => {
                if byte == 0x1b {
                    self.held.push(byte);
                    self.state = State::Escape;
                } else if byte == 0x18 {
                    self.start_paint(out);
                } else {
                    self.emit(&[byte], out);
                }
                return;
            }
            State::String | State::StringEscape if byte == 0x07 => {
                self.held.push(byte);
                return self.end(out);
            }
            State::StringEscape if byte == b'\\' => {
                self.held.push(byte);
                return self.end(out);
            }
            State::String | State::StringEscape => {}
            // CAN and SUB cancel a sequence, ESC starts another.
            _ if byte == 0x18 => {
                self.flush(out);
                self.start_paint(out);
                return;
            }
            _ if byte == 0x1a => {
                self.flush(out);
                self.emit(&[byte], out);
                return;
            }
            _ if byte == 0x1b => {
                self.flush(out);
                self.held.push(byte);
                self.state = State::Escape;
                return;
            }
            _ => {}
        }
        self.held.push(byte);
        self.state = match (self.state, byte) {
            (State::Escape, b'[') => State::Csi,
            (State::Escape, b']' | b'P' | b'_' | b'^' | b'X') => State::String,
            (State::Escape, 0x20..=0x2f) => State::Escape,
            (State::Escape, _) => return self.end(out),
            (State::Csi, 0x40..=0x7e) => return self.end(out),
            (State::Csi, _) => State::Csi,
            (State::String | State::StringEscape, 0x1b) => State::StringEscape,
            (State::String | State::StringEscape, _) => State::String,
            (State::Ground, _) => State::Ground,
        };
        if self.held.len() > MAX_SEQUENCE {
            self.flush(out);
        }
    }

    /// Pass what is held through unchanged.
    fn flush(&mut self, out: &mut Vec<u8>) {
        let held = std::mem::take(&mut self.held);
        self.emit(&held, out);
        self.state = State::Ground;
    }

    /// A complete sequence: kept or dropped.
    fn end(&mut self, out: &mut Vec<u8>) {
        self.state = State::Ground;
        let seq = std::mem::take(&mut self.held);
        match self.paint {
            Paint::Open | Paint::Holding if seq.as_slice() == b"\x1b[?6h" => {
                self.pending.push(seq.clone());
                self.settle(true, out);
            }
            Paint::Open | Paint::Holding if seq.as_slice() == b"\x1b[?7l" => {
                self.settle(false, out);
                if self.keep(&seq) {
                    out.extend_from_slice(&seq);
                }
            }
            Paint::Open if alt_on(&seq) => {
                self.paint = Paint::Holding;
                self.pending.push(seq.clone());
            }
            Paint::Holding => self.emit(&seq, out),
            _ => {
                if self.keep(&seq) {
                    out.extend_from_slice(&seq);
                }
            }
        }
        // The buffer is kept for the next sequence.
        self.held = seq;
        self.held.clear();
    }

    fn keep(&mut self, seq: &[u8]) -> bool {
        match seq {
            b"\x1b[?7l" => {
                self.row = true;
                self.repair = false;
                return true;
            }
            b"\x1b[?7h" => {
                self.row = false;
                return true;
            }
            _ => {}
        }
        if self.row {
            // Inside a row: preview content, whatever it changes.
            return !(private_mode(seq).is_some() || scroll_region(seq) || title(seq));
        }
        if self.repair {
            return !suspect(seq);
        }
        true
    }
}

/// The alternate screen turned on: where a leak cluster starts.
fn alt_on(seq: &[u8]) -> bool {
    private_mode(seq)
        .is_some_and(|(modes, on)| on && modes.iter().any(|m| matches!(m, 47 | 1047 | 1049)))
}

/// A mode a leak cluster sets: one that a repaired paint drops.
fn suspect(seq: &[u8]) -> bool {
    match private_mode(seq) {
        Some((modes, on)) => modes.iter().any(|mode| match mode {
            47 | 1047 | 1049 | 6 | 9 | 1000 | 1002 | 1003 => on,
            25 => !on,
            _ => false,
        }),
        None => scroll_region(seq),
    }
}

/// The modes of a `CSI ? … h|l` and whether it sets them.
fn private_mode(seq: &[u8]) -> Option<(Vec<u32>, bool)> {
    let body = seq.strip_prefix(b"\x1b[?")?;
    let (&last, params) = body.split_last()?;
    let on = match last {
        b'h' => true,
        b'l' => false,
        _ => return None,
    };
    let modes = std::str::from_utf8(params)
        .ok()?
        .split(';')
        .map(|p| p.parse::<u32>().ok())
        .collect::<Option<Vec<_>>>()?;
    Some((modes, on))
}

/// DECSTBM, `CSI top;bottom r`.
fn scroll_region(seq: &[u8]) -> bool {
    seq.strip_prefix(b"\x1b[")
        .and_then(|body| body.split_last())
        .is_some_and(|(&last, params)| {
            last == b'r' && params.iter().all(|b| b.is_ascii_digit() || *b == b';')
        })
}

/// OSC 0, 1 or 2: a window title.
fn title(seq: &[u8]) -> bool {
    [b"\x1b]0;".as_slice(), b"\x1b]1;", b"\x1b]2;"]
        .iter()
        .any(|prefix| seq.starts_with(prefix))
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests;
