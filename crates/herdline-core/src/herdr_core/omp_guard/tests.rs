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
    for gone in [
        b"\x1b[?1049h".as_slice(),
        b"\x1b[?6h",
        b"\x1b[?25l",
        b"\x1b[?1002h",
    ] {
        assert!(!out.windows(gone.len()).any(|w| w == gone));
    }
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
