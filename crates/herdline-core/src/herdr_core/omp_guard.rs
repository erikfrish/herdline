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
//! content and is dropped. A first paint (`CAN` first) that turns on origin
//! mode (`?6h`), which omp never does, carries a leak recorded earlier: its
//! alternate screen, origin mode, scroll region and hidden cursor are dropped.
//! A full-screen omp paint has no `?6h` and passes unchanged.

/// Longest escape sequence held while its end has not arrived; a longer one
/// is passed through as is.
const MAX_SEQUENCE: usize = 4096;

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
    /// The current paint is repaired.
    repair: bool,
}

impl Guard {
    pub fn reset(&mut self) {
        *self = Self::default();
    }

    /// `bytes` without the modes omp never sets, appended to `out`.
    pub fn filter(&mut self, bytes: &[u8], out: &mut Vec<u8>) {
        if bytes.first() == Some(&0x18) {
            self.reset();
            self.repair = bytes.windows(5).any(|w| w == b"\x1b[?6h");
        }
        out.reserve(bytes.len());
        for &byte in bytes {
            self.step(byte, out);
        }
    }

    fn step(&mut self, byte: u8, out: &mut Vec<u8>) {
        match self.state {
            State::Ground => {
                if byte == 0x1b {
                    self.held.push(byte);
                    self.state = State::Escape;
                } else {
                    out.push(byte);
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
            _ if byte == 0x18 || byte == 0x1a => {
                self.flush(out);
                out.push(byte);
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
        out.append(&mut self.held);
        self.state = State::Ground;
    }

    /// A complete sequence: kept or dropped.
    fn end(&mut self, out: &mut Vec<u8>) {
        self.state = State::Ground;
        let seq = std::mem::take(&mut self.held);
        if self.keep(&seq) {
            out.extend_from_slice(&seq);
        }
        // The buffer is kept for the next sequence.
        self.held = seq;
        self.held.clear();
    }

    fn keep(&mut self, seq: &[u8]) -> bool {
        match seq {
            b"\x1b[?7l" => {
                self.row = true;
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
            return !match private_mode(seq) {
                Some((modes, on)) => modes.iter().any(|mode| match mode {
                    47 | 1047 | 1049 | 6 | 9 | 1000 | 1002 | 1003 => on,
                    25 => !on,
                    _ => false,
                }),
                None => scroll_region(seq),
            };
        }
        true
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
