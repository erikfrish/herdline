//! A pane snapshot as the VT bytes that rebuild it. The daemon sends its
//! screen as a cell grid with the cursor, modes, scroll region and tab
//! stops; the live stream after it is raw program output. Writing the bytes
//! made here into a fresh libghostty terminal of the snapshot's size leaves
//! it in the state the stream continues from.

use super::wire::{self, Fields, bad};
use crate::Result;
use std::fmt::Write as _;

const ESC: &str = "\x1b";

/// A cell colour.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
enum Color {
    #[default]
    Default,
    Index(u8),
    Rgb(u8, u8, u8),
}

/// The attributes of a run of cells, or of the cursor's pen.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
struct Style {
    /// Bold 1, faint 2, italic 4, blink 8, strikethrough 16, inverse 32, invisible 64.
    attrs: u8,
    /// None 0, single 1, double 2, curly 3, dotted 4, dashed 5.
    underline: u8,
    fg: Color,
    bg: Color,
    ul: Color,
}

impl Style {
    /// `ESC[0;…m` that sets exactly this style.
    fn sgr(&self, out: &mut String) {
        out.push_str(ESC);
        out.push_str("[0");
        for (bit, code) in [(1, 1), (2, 2), (4, 3), (8, 5), (32, 7), (64, 8), (16, 9)] {
            if self.attrs & bit != 0 {
                let _ = write!(out, ";{code}");
            }
        }
        if self.underline != 0 {
            let _ = write!(out, ";4:{}", self.underline);
        }
        for (color, base) in [(self.fg, 38), (self.bg, 48), (self.ul, 58)] {
            match color {
                Color::Default => {}
                Color::Index(index) => {
                    let _ = write!(out, ";{base};5;{index}");
                }
                Color::Rgb(r, g, b) => {
                    let _ = write!(out, ";{base};2;{r};{g};{b}");
                }
            }
        }
        out.push('m');
    }
}

/// One run of a row: text, and the style it is drawn in.
#[derive(Debug, PartialEq, Eq)]
pub(super) struct Run {
    style: Style,
    /// One character per cell (wide characters once); NUL for a cell never written.
    pub text: String,
}

fn varint(buf: &[u8], pos: &mut usize) -> Result<u64> {
    let mut value = 0u64;
    for shift in (0..64).step_by(7) {
        let byte = *buf.get(*pos).ok_or_else(|| bad("a grid is cut off"))?;
        *pos += 1;
        value |= u64::from(byte & 0x7f) << shift;
        if byte & 0x80 == 0 {
            return Ok(value);
        }
    }
    Err(bad("a grid varint is too long"))
}

fn count(buf: &[u8], pos: &mut usize) -> Result<usize> {
    usize::try_from(varint(buf, pos)?).map_err(|_| bad("a grid count is too big"))
}

fn byte(buf: &[u8], pos: &mut usize) -> Result<u8> {
    let value = *buf.get(*pos).ok_or_else(|| bad("a grid is cut off"))?;
    *pos += 1;
    Ok(value)
}

fn slice<'a>(buf: &'a [u8], pos: &mut usize, len: usize) -> Result<&'a [u8]> {
    let end = pos
        .checked_add(len)
        .filter(|end| *end <= buf.len())
        .ok_or_else(|| bad("a grid run is cut off"))?;
    let out = &buf[*pos..end];
    *pos = end;
    Ok(out)
}

fn grid_color(buf: &[u8], pos: &mut usize) -> Result<Color> {
    Ok(match byte(buf, pos)? {
        0 => Color::Default,
        1 => Color::Index(byte(buf, pos)?),
        2 => Color::Rgb(byte(buf, pos)?, byte(buf, pos)?, byte(buf, pos)?),
        _ => return Err(bad("a grid colour is unknown")),
    })
}

fn grid_style(buf: &[u8], pos: &mut usize) -> Result<Style> {
    Ok(Style {
        attrs: byte(buf, pos)?,
        underline: byte(buf, pos)?,
        fg: grid_color(buf, pos)?,
        bg: grid_color(buf, pos)?,
        ul: grid_color(buf, pos)?,
    })
}

fn char_of(code: u64) -> Result<char> {
    u32::try_from(code)
        .ok()
        .and_then(char::from_u32)
        .ok_or_else(|| bad("a grid code point is invalid"))
}

/// The runs of `rows` rows of `grid`. A run without a style of its own keeps
/// the previous run's, and each row starts from the default.
fn rows_of(grid: &[u8], rows: usize) -> Result<Vec<Vec<Run>>> {
    let mut pos = 0;
    let mut out = Vec::with_capacity(rows);
    for _ in 0..rows {
        out.push(row_at(grid, &mut pos)?);
    }
    Ok(out)
}

/// Every row `grid` holds: a scrollback page has no row count of its own.
fn all_rows(grid: &[u8]) -> Result<Vec<Vec<Run>>> {
    let mut pos = 0;
    let mut out = Vec::new();
    while pos < grid.len() {
        out.push(row_at(grid, &mut pos)?);
    }
    Ok(out)
}

/// The row of `grid` that starts at `pos`.
fn row_at(grid: &[u8], pos: &mut usize) -> Result<Vec<Run>> {
    {
        let header = byte(grid, pos)?;
        // Shell-integration marks come before the column count: one extra byte,
        // and a length-prefixed prompt document (seen on a pane running zsh with Tern's hooks).
        if header & 8 != 0 {
            byte(grid, pos)?;
        }
        if header & 16 != 0 {
            let len = count(grid, pos)?;
            slice(grid, pos, len)?;
        }
        let cols = count(grid, pos)?;
        let mut runs = Vec::new();
        let (mut seen, mut style) = (0usize, Style::default());
        while seen < cols {
            let tag = byte(grid, pos)?;
            if tag & 2 != 0 {
                style = grid_style(grid, pos)?;
            }
            if tag & 4 != 0 {
                varint(grid, pos)?;
            }
            let (cells, text) = if tag & 1 != 0 {
                let cells = count(grid, pos)?;
                let len = count(grid, pos)?;
                let text = String::from_utf8_lossy(slice(grid, pos, len)?).into_owned();
                (cells, text)
            } else {
                let cells = count(grid, pos)?;
                let mut text = String::new();
                for _ in 0..cells {
                    match byte(grid, pos)? {
                        1 => text.push(char_of(varint(grid, pos)?)?),
                        2 => {
                            byte(grid, pos)?;
                        }
                        4 | 5 => {
                            text.push(char_of(varint(grid, pos)?)?);
                            let len = count(grid, pos)?;
                            text.push_str(&String::from_utf8_lossy(slice(grid, pos, len)?));
                        }
                        _ => return Err(bad("a grid cell is unknown")),
                    }
                }
                (cells, text)
            };
            if cells == 0 {
                return Err(bad("a grid run has no cells"));
            }
            seen += cells;
            runs.push(Run { style, text });
        }
        Ok(runs)
    }
}

/// Paint `rows` at the top-left with autowrap off: each row placed by itself.
fn paint(rows: &[Vec<Run>], out: &mut String) {
    for (y, runs) in rows.iter().enumerate() {
        // A tail of cells nobody wrote or styled is what the screen already is.
        let end = runs
            .iter()
            .rposition(|run| !(run.style == Style::default() && blank(&run.text)))
            .map_or(0, |last| last + 1);
        if end == 0 {
            continue;
        }
        let _ = write!(out, "{ESC}[{};1H", y + 1);
        let mut pen = Style::default();
        out.push_str(ESC);
        out.push_str("[0m");
        for run in &runs[..end] {
            if run.style != pen {
                run.style.sgr(out);
                pen = run.style;
            }
            out.extend(run.text.chars().map(|c| if c == '\0' { ' ' } else { c }));
        }
        out.push_str(ESC);
        out.push_str("[0m");
    }
}

/// The rows of a scrollback page (`S→C 3`'s inflated rows).
pub(super) fn page(rows: &[u8]) -> Result<Vec<Vec<Run>>> {
    all_rows(rows)
}

/// `rows` as VT text, joined by line breaks: written into a terminal with
/// autowrap off they fill its rows from the top.
pub(super) fn lines_vt(rows: &[Option<&Vec<Run>>], out: &mut String) {
    out.push_str("\x1b[?7l\x1b[?25l");
    for (at, runs) in rows.iter().enumerate() {
        if at > 0 {
            out.push_str("\r\n");
        }
        let Some(runs) = runs else { continue };
        let end = runs
            .iter()
            .rposition(|run| !(run.style == Style::default() && blank(&run.text)))
            .map_or(0, |last| last + 1);
        let mut pen = Style::default();
        out.push_str(ESC);
        out.push_str("[0m");
        for run in &runs[..end] {
            if run.style != pen {
                run.style.sgr(out);
                pen = run.style;
            }
            out.extend(run.text.chars().map(|c| if c == '\0' { ' ' } else { c }));
        }
    }
}

fn blank(text: &str) -> bool {
    text.chars().all(|c| c == '\0' || c == ' ')
}

fn color(message: &Fields<'_>, field: u32) -> Result<Color> {
    let Some(color) = message.message(field)? else {
        return Ok(Color::Default);
    };
    Ok(if let Some(index) = color.num(1) {
        Color::Index(u8::try_from(index).unwrap_or(0))
    } else if let Some(rgb) = color.num(2) {
        Color::Rgb((rgb >> 16) as u8, (rgb >> 8) as u8, rgb as u8)
    } else {
        Color::Default
    })
}

/// A cursor message: where it is, whether a wrap is pending, and its pen.
struct Cursor {
    row: usize,
    col: usize,
    pending: bool,
    pen: Style,
}

fn cursor(message: Option<Fields<'_>>) -> Result<Cursor> {
    let Some(message) = message else {
        return Ok(Cursor {
            row: 0,
            col: 0,
            pending: false,
            pen: Style::default(),
        });
    };
    let pen = match message.message(3)? {
        Some(pen) => Style {
            fg: color(&pen, 1)?,
            bg: color(&pen, 2)?,
            ul: color(&pen, 3)?,
            attrs: pen.num(4).unwrap_or(0) as u8,
            underline: pen.num(5).unwrap_or(0) as u8,
        },
        None => Style::default(),
    };
    Ok(Cursor {
        row: message.num(1).unwrap_or(0) as usize,
        col: message.num(2).unwrap_or(0) as usize,
        pending: message.num(4) == Some(1),
        pen,
    })
}

/// The last character of a row and its style, for a cursor waiting to wrap.
fn last_cell(runs: &[Vec<Run>], row: usize) -> Option<(Style, char)> {
    let run = runs.get(row)?.last()?;
    let ch = run.text.chars().next_back()?;
    (ch != '\0').then_some((run.style, ch))
}

/// A mouse tracking value from the modes message as the DEC mode that sets it.
fn mouse_tracking(value: u64) -> Option<u16> {
    match value {
        1 => Some(1000),
        2 => Some(1002),
        3 => Some(1003),
        _ => None,
    }
}

fn mouse_encoding(value: u64) -> Option<u16> {
    match value {
        1 => Some(1005),
        2 => Some(1006),
        3 => Some(1015),
        _ => None,
    }
}

/// What reading a snapshot gives: the size to make the terminal, and the
/// bytes that fill it.
#[derive(Debug, PartialEq, Eq)]
pub(super) struct Painted {
    pub cols: u16,
    pub rows: u16,
    pub vt: Vec<u8>,
}

/// The snapshot message `body` (`S→C 2`) as VT for a freshly reset terminal.
pub(super) fn vt(body: &[u8]) -> Result<Painted> {
    let message = Fields::parse(body)?;
    let screen = message
        .message(6)?
        .ok_or_else(|| bad("a snapshot has no screen"))?;
    let size = |field: u32| {
        screen
            .num(field)
            .or_else(|| message.num(field + 1))
            .and_then(|n| u16::try_from(n).ok())
            .filter(|n| *n > 0)
            .ok_or_else(|| bad("a snapshot has no size"))
    };
    let (cols, rows) = (size(1)?, size(2)?);
    let height = usize::from(rows);
    // While synchronized output is on, the last presented frame is what to show.
    let grid = match screen.message(50)? {
        Some(frame) => frame.bytes(1),
        None => screen.bytes(3),
    }
    .unwrap_or_default();
    let visible = rows_of(grid, height)?;
    let mut out = String::with_capacity(grid.len() * 2 + 256);
    // Paint without wrapping or scrolling; the real modes come last.
    out.push_str("\x1b[?7l\x1b[?25l");
    if let Some(primary) = screen.bytes(4) {
        // On the alternate screen the primary one is kept behind it.
        paint(&rows_of(primary, height)?, &mut out);
        let saved = cursor(
            screen
                .message(6)?
                .map(|saved| saved.message(1))
                .transpose()?
                .flatten(),
        )?;
        let _ = write!(out, "{ESC}[{};{}H", saved.row + 1, saved.col + 1);
        out.push_str("\x1b[?1049h");
    }
    paint(&visible, &mut out);

    let place = cursor(screen.message(5)?)?;
    let modes = screen.message(10)?;
    let mode = |field: u32, absent: bool| {
        modes
            .as_ref()
            .map_or(absent, |modes| modes.num(field).is_some_and(|v| v != 0))
    };
    let letter = |on: bool| if on { 'h' } else { 'l' };
    let top = screen.num(8).unwrap_or(0) as usize;
    let bottom = screen
        .num(9)
        .map_or(height - 1, |bottom| bottom as usize)
        .min(height - 1);
    if top > 0 || bottom + 1 < height {
        let _ = write!(out, "{ESC}[{};{}r", top + 1, bottom + 1);
    }
    if let Some(stops) = screen.bytes(11) {
        out.push_str("\x1b[3g");
        for col in wire::packed(stops)? {
            let _ = write!(out, "{ESC}[{}G{ESC}H", col + 1);
        }
    }
    if let Some(title) = screen.bytes(15) {
        let title: String = String::from_utf8_lossy(title)
            .chars()
            .filter(|c| !c.is_control())
            .collect();
        let _ = write!(out, "{ESC}]2;{title}\x07");
    }
    // Origin mode first (it homes the cursor), then autowrap, so the last
    // column can be written to leave a wrap pending as the daemon's cursor had.
    let origin = mode(5, false);
    let _ = write!(out, "{ESC}[?6{}", letter(origin));
    let _ = write!(out, "{ESC}[?7h");
    let row = if origin {
        place.row.saturating_sub(top)
    } else {
        place.row
    };
    if place.pending
        && place.col + 1 == usize::from(cols)
        && let Some((style, ch)) = last_cell(&visible, place.row)
    {
        let _ = write!(out, "{ESC}[{};{}H", row + 1, place.col + 1);
        style.sgr(&mut out);
        out.push(ch);
    } else {
        let _ = write!(out, "{ESC}[{};{}H", row + 1, place.col + 1);
    }
    place.pen.sgr(&mut out);
    let _ = write!(out, "{ESC}[?7{}", letter(mode(4, true)));
    let _ = write!(out, "{ESC}[?1{}", letter(mode(1, false)));
    let _ = write!(out, "{ESC}[?2004{}", letter(mode(3, false)));
    let _ = write!(out, "{ESC}[?5{}", letter(mode(8, false)));
    let _ = write!(out, "{ESC}[?1004{}", letter(mode(14, false)));
    let _ = write!(out, "{ESC}[4{}", letter(mode(6, false)));
    let _ = write!(out, "{ESC}[20{}", letter(mode(7, false)));
    let _ = write!(out, "{ESC}[?12{}", letter(mode(11, false)));
    if let Some(modes) = &modes {
        if let Some(code) = modes.num(12).and_then(mouse_tracking) {
            let _ = write!(out, "{ESC}[?{code}h");
        }
        if let Some(code) = modes.num(13).and_then(mouse_encoding) {
            let _ = write!(out, "{ESC}[?{code}h");
        }
    }
    if screen.num(21) == Some(1) {
        // DECSCUSR: 1 blinking block, 3 blinking underline, 5 blinking bar; one more is steady.
        let base = match screen.num(20) {
            Some(1) => 3,
            Some(2) => 5,
            _ => 1,
        };
        let _ = write!(out, "{ESC}[{} q", base + u8::from(!mode(11, false)));
    }
    if screen.num(12) == Some(1) {
        out.push_str("\x1b(0");
    }
    if screen.num(13) == Some(1) {
        out.push_str("\x1b)0");
    }
    if screen.num(14) == Some(1) {
        out.push('\x0e');
    }
    let _ = write!(out, "{ESC}[?25{}", letter(mode(2, true)));
    Ok(Painted {
        cols,
        rows,
        vt: out.into_bytes(),
    })
}
