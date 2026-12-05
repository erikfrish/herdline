use super::*;
use libghostty_vt::{Terminal, screen::Screen, terminal::Options};

fn filtered(bytes: &[u8]) -> Vec<u8> {
    let mut out = Vec::new();
    Guard::default().filter(bytes, &mut out);
    out
}

fn screen(bytes: &[u8]) -> Terminal<'static, 'static> {
    let mut vt = Terminal::new(Options {
        cols: 80,
        rows: 24,
        max_scrollback: 100,
    })
    .unwrap();
    vt.vt_write(bytes);
    vt
}

#[test]
fn omp_own_paints_pass_unchanged() {
    for raw in [
        include_bytes!("inline.raw").as_slice(),
        include_bytes!("fullscreen.raw"),
    ] {
        assert_eq!(filtered(raw), raw);
    }
}

#[test]
fn a_leaked_paint_stays_on_the_primary_screen_with_a_cursor() {
    let raw = include_bytes!("leaked-paint.raw");
    assert_eq!(screen(raw).active_screen().unwrap(), Screen::Alternate);
    let vt = screen(&filtered(raw));
    assert_eq!(vt.active_screen().unwrap(), Screen::Primary);
    let out = filtered(raw);
    for gone in [b"\x1b[?1049h".as_slice(), b"\x1b[?6h"] {
        assert!(!out.windows(gone.len()).any(|w| w == gone));
    }
    // The leak cluster's hidden cursor is dropped with it; the core's own
    // prelude before it stays as the core reported it.
    let tail = &out[out.windows(10).position(|w| w == b"row before").unwrap()..];
    assert!(!tail.windows(6).any(|w| w == b"\x1b[?25l"));
    // The text itself is still drawn.
    assert!(out.windows(10).any(|w| w == b"row before"));
}

#[test]
fn modes_inside_a_row_span_are_dropped_across_chunks() {
    let mut guard = Guard::default();
    let mut out = Vec::new();
    for chunk in [
        &b"a\x1b[?7lb\x1b[?10"[..],
        b"49hc\x1b]2;t\x07\x1b[4;18r\x1b[1m",
        b"d\x1b[?7h\x1b[?2004h",
    ] {
        guard.filter(chunk, &mut out);
    }
    assert_eq!(out, b"a\x1b[?7lbc\x1b[1md\x1b[?7h\x1b[?2004h");
}

#[test]
fn a_real_attach_paint_with_a_leak_after_queries_is_repaired() {
    // herdr-core's attach to the stuck session: queries, then CAN, the
    // screen, then the core's mode cluster replaying the leak (?1049h before ?6h).
    let raw = include_bytes!("attach-leak.raw");
    let mut vt = screen(raw);
    assert_eq!(vt.active_screen().unwrap(), Screen::Alternate);
    let out = filtered(raw);
    vt = screen(&out);
    assert_eq!(vt.active_screen().unwrap(), Screen::Primary);
    for gone in [b"\x1b[?1049h".as_slice(), b"\x1b[?6h"] {
        assert!(!out.windows(gone.len()).any(|w| w == gone));
    }
    // The queries ahead of CAN still reach the terminal.
    assert!(out.starts_with(b"\x1b]10;?"));
}

#[test]
fn the_repair_holds_wherever_the_paint_is_split_into_frames() {
    let raw = include_bytes!("attach-leak.raw");
    let whole = filtered(raw);
    for cut in (0..raw.len()).step_by(37) {
        let mut guard = Guard::default();
        let mut out = Vec::new();
        guard.filter(&raw[..cut], &mut out);
        guard.filter(&raw[cut..], &mut out);
        assert_eq!(out, whole, "split at {cut}");
    }
}

#[test]
fn a_full_screen_paint_after_can_keeps_its_modes() {
    // A legit full-screen omp: CAN, then the alt screen and a hidden cursor, no ?6h.
    let raw = b"\x18\x1b[?1049h\x1b[?25l\x1b[Hhello\x1b[?7lrow\x1b[?7h";
    assert_eq!(filtered(raw), raw);
}
