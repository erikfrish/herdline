//! The daemon's socket protocol: framing and encoding against the recorded
//! captures, snapshots against what the same bytes do to a terminal, and the
//! conversation's state machine.

use super::{
    live::{COOLDOWN, GIVE_UP, HELD_COOLDOWN, Live, RESUBSCRIBE, RESUBSCRIBES, Scroll, history},
    snapshot,
    stream::{self, Event, PaneStream, Size, SyncCursor, Wire},
    wire::{self, In},
};
use crate::{render::RenderFrame, screen::Reader, theme::Theme};
use herdr_client::protocol::{
    ClientKeyCode, ClientKeyKind, ClientMouseButton, ClientMouseKind, ClientMousePosition,
    ClientPaneInputEvent,
};
use libghostty_vt::{Terminal, terminal::Options};
use std::{
    path::{Path, PathBuf},
    sync::Arc,
    time::{Duration, Instant},
};

fn dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("src/tern/fixtures/wire")
}

fn hex(text: &str) -> Vec<u8> {
    let text: String = text.split_whitespace().collect();
    (0..text.len())
        .step_by(2)
        .map(|at| u8::from_str_radix(&text[at..at + 2], 16).unwrap())
        .collect()
}

/// The body of a frame whose bytes (length prefix included) are `text`.
fn recorded(text: &str) -> Vec<u8> {
    let bytes = hex(text);
    let len = u32::from_le_bytes(bytes[..4].try_into().unwrap()) as usize;
    assert_eq!(len, bytes.len() - 4);
    bytes[4..].to_vec()
}

// ---- framing and encoding, from the recorded captures ----------------------

#[test]
fn hello_is_what_the_stock_viewer_sent() {
    // 04-viewer: Hello {1: 67, 3: 1} as the first frame of a live viewer.
    let mut out = Vec::new();
    wire::hello(&mut out);
    // field 1 = HELLO_LEVEL (88 = 0x58), field 3 = KIND_VIEWER (1), field 6 = every (1)
    assert_eq!(out, hex("08000000 0a06085818013001"));
}

#[test]
fn subscribe_ack_input_and_resize_encode_as_recorded() {
    let mut out = Vec::new();
    wire::subscribe(&mut out, 3, 9937764672704360910);
    assert_eq!(out, hex("10000000 da030d080310cee3e0cf938a82f58901"));
    out.clear();
    wire::ack(&mut out, 3, 3918);
    assert_eq!(out, hex("08000000 da0405080310ce1e"));
    out.clear();
    wire::input(&mut out, 3, b"typed");
    assert_eq!(out, hex("0b000000 1a09080312057479706564"));
    // 02-cli-input-verbs: Enter, Ctrl+C as key `c` with 4, paste.
    out.clear();
    wire::send_key(&mut out, 3, "Enter", 0);
    assert_eq!(out, hex("0c000000 92010908031205456e746572"));
    out.clear();
    wire::send_key(&mut out, 3, "c", 4);
    assert_eq!(out, hex("0a000000 92010708031201631804"));
    out.clear();
    wire::paste(&mut out, 3, "pasted");
    assert_eq!(out, hex("0d000000 a2010a08031206706173746564"));
    // 05-resize: events mask 1023 is `{1: 1023}` in type 21.
    out.clear();
    wire::subscribe_events(&mut out, 1023);
    assert_eq!(out, hex("06000000 aa010308ff07"));
}

#[test]
fn mouse_messages_are_the_recorded_press_release_and_wheel() {
    let mut out = Vec::new();
    wire::send_mouse(&mut out, 3, wire::MouseAction::Press, 1, 4, 2, 0);
    assert_eq!(out, hex("0d000000 9a010a08031001180120042802"));
    let frame = &out[4..];
    let envelope = wire::Fields::parse(frame).unwrap();
    let mouse = envelope.message(19).unwrap().unwrap();
    assert_eq!(
        (mouse.num(2), mouse.num(3), mouse.num(4), mouse.num(5)),
        (Some(1), Some(1), Some(4), Some(2))
    );
}

#[test]
fn no_builder_can_send_the_message_that_stops_a_daemon() {
    let mut buf = Vec::new();
    wire::hello(&mut buf);
    wire::subscribe(&mut buf, 1, 2);
    wire::ack(&mut buf, 1, 2);
    wire::input(&mut buf, 1, b"x");
    wire::paste(&mut buf, 1, "x");
    wire::send_key(&mut buf, 1, "a", 0);
    wire::send_mouse(&mut buf, 1, wire::MouseAction::Press, 1, 0, 0, 0);
    wire::resize(&mut buf, 1, 80, 24, (9, 18));
    wire::active(&mut buf);
    wire::subscribe_events(&mut buf, wire::MASK_PANE_RESIZED);
    let kinds = kinds(&buf);
    assert!(!kinds.contains(&28), "{kinds:?}");
    assert_eq!(kinds, [1, 59, 75, 3, 20, 18, 19, 4, 9, 21]);
}

#[test]
fn frames_are_read_by_length_and_a_truncated_one_is_an_error() {
    let mut bytes = hex("06000000 0a0408431801 05000000 fa01020803");
    bytes.extend(hex("0a000000 0a04"));
    let mut cursor = std::io::Cursor::new(bytes);
    assert_eq!(
        wire::read_frame(&mut cursor).unwrap().unwrap(),
        hex("0a0408431801")
    );
    assert_eq!(
        wire::read_frame(&mut cursor).unwrap().unwrap(),
        hex("fa01020803")
    );
    assert!(wire::read_frame(&mut cursor).is_err());
    assert!(
        wire::read_frame(&mut std::io::Cursor::new(Vec::new()))
            .unwrap()
            .is_none()
    );
    assert!(wire::read_frame(&mut std::io::Cursor::new(hex("ffffffff"))).is_err());
}

#[test]
fn recorded_daemon_messages_decode() {
    // Welcome (level 67), token, snapshot end, status, credit marker, output.
    let mut welcome = Vec::new();
    // `{1: id seed, 5: 5, 7: 67}` inside type 1.
    let body = [0x08, 0x81, 0x80, 0x80, 0x80, 0x10, 0x28, 0x05, 0x38, 0x43];
    welcome.extend([0x0a, body.len() as u8]);
    welcome.extend(body);
    assert_eq!(wire::decode(&welcome).unwrap(), In::Welcome { level: 67 });
    assert_eq!(
        wire::decode(&recorded("11000000 fa020e08cee3e0cf938a82f58901120103")).unwrap(),
        In::Token(9937764672704360910)
    );
    assert_eq!(
        wire::decode(&recorded("05000000 fa01020803")).unwrap(),
        In::SnapshotEnd(3)
    );
    assert_eq!(
        wire::decode(&recorded("07000000 82030408031003")).unwrap(),
        In::Status {
            pane: 3,
            refused: false,
            replayed: false,
            floor: 3,
            lines: 0,
            epoch: 0,
        }
    );
    // The snapshot's credit marker carries no sequence number.
    assert_eq!(
        wire::decode(&recorded("07000000 2205080320ce1e")).unwrap(),
        In::Output {
            pane: 3,
            data: b"",
            seq: 0,
            credit: 3918
        }
    );
    // Live output: sequence 4, cost 512.
    assert_eq!(
        wire::decode(&recorded("11000000 220f0803180430800412066c6976652d31")).unwrap(),
        In::Output {
            pane: 3,
            data: b"live-1",
            seq: 4,
            credit: 512
        }
    );
    // pane_resized event (05-resize): pane 3 is now 50x12.
    assert_eq!(
        wire::decode(&recorded("0b000000 820108220608031032180c")).unwrap(),
        In::PaneResized {
            pane: 3,
            cols: 50,
            rows: 12
        }
    );
    // A refusal is `{1: pane, 5: 1}`; unknown types are left alone.
    assert_eq!(
        wire::decode(&recorded("07000000 8203040803 2801")).unwrap(),
        In::Status {
            pane: 3,
            refused: true,
            replayed: false,
            floor: 0,
            lines: 0,
            epoch: 0,
        }
    );
    assert_eq!(
        wire::decode(&recorded("05000000 ea03020800")).unwrap(),
        In::Other(61)
    );
}

#[test]
fn malformed_messages_are_errors_not_panics() {
    for bad in [
        hex("0a"),
        hex("0a05 0801"),
        hex("0a 02 0880"),
        hex("0f"),
        hex("0a02 0b01"),
        Vec::new(),
    ] {
        assert!(wire::decode(&bad).is_err(), "{bad:02x?}");
    }
}

// ---- snapshots -------------------------------------------------------------

fn terminal(cols: u16, rows: u16) -> Terminal<'static, 'static> {
    let mut terminal = Terminal::new(Options {
        cols,
        rows,
        max_scrollback: 0,
    })
    .unwrap();
    Theme::DARK.apply(&mut terminal).unwrap();
    terminal
}

fn frame_of(terminal: &Terminal<'static, 'static>) -> RenderFrame {
    Reader::new().unwrap().read(terminal).unwrap()
}

/// What the daemon sent for `name`, as the terminal it rebuilds, beside the
/// terminal the program's own bytes make: they must draw the same screen.
fn rebuilt(name: &str) -> (RenderFrame, RenderFrame, Terminal<'static, 'static>) {
    let body = hex(std::fs::read_to_string(dir().join(format!("{name}.snap")))
        .unwrap()
        .trim());
    let painted = snapshot::vt(&body).unwrap();
    let size = std::fs::read_to_string(dir().join(format!("{name}.size"))).unwrap();
    let size: Vec<u16> = size
        .split_whitespace()
        .map(|n| n.parse().unwrap())
        .collect();
    assert_eq!((painted.cols, painted.rows), (size[0], size[1]), "{name}");
    let mut from_snapshot = terminal(painted.cols, painted.rows);
    from_snapshot.vt_write(&painted.vt);
    let mut from_program = terminal(size[0], size[1]);
    from_program.vt_write(&std::fs::read(dir().join(format!("{name}.in"))).unwrap());
    (
        frame_of(&from_snapshot),
        frame_of(&from_program),
        from_snapshot,
    )
}

fn assert_same_screen(name: &str) -> Terminal<'static, 'static> {
    let (got, want, terminal) = rebuilt(name);
    assert_eq!(got.runs, want.runs, "{name}: cells");
    assert_eq!(got.cursor, want.cursor, "{name}: cursor");
    terminal
}

#[test]
fn a_styled_snapshot_redraws_every_cell_as_the_program_drew_it() {
    assert_same_screen("styled");
}

#[test]
fn a_snapshot_keeps_the_cursor_where_the_program_left_it() {
    let (got, want, _) = rebuilt("hidden");
    assert!(!got.cursor.visible);
    assert_eq!(got.cursor, want.cursor);
    let (got, _, _) = rebuilt("styled");
    assert!(got.cursor.visible);
}

#[test]
fn autowrap_that_the_program_turned_off_stays_off() {
    let (_, _, mut terminal) = rebuilt("hidden");
    let mut want = terminal_with_input("hidden");
    for t in [&mut terminal, &mut want] {
        t.vt_write(&[b'w'; 100]);
    }
    assert_eq!(frame_of(&terminal).runs, frame_of(&want).runs);
}

#[test]
fn a_pending_wrap_survives_so_the_next_character_wraps() {
    let (_, _, mut terminal) = rebuilt("wrap");
    terminal.vt_write(b"Z");
    let mut want = terminal_with_input("wrap");
    want.vt_write(b"Z");
    assert_eq!(frame_of(&terminal).runs, frame_of(&want).runs);
    assert_eq!(frame_of(&terminal).cursor, frame_of(&want).cursor);
}

fn terminal_with_input(name: &str) -> Terminal<'static, 'static> {
    let mut want = terminal(80, 24);
    want.vt_write(&std::fs::read(dir().join(format!("{name}.in"))).unwrap());
    want
}

#[test]
fn modes_title_region_and_charset_are_restored() {
    let (_, _, t) = rebuilt("modes");
    let want = terminal_with_input("modes");
    for mode in [
        libghostty_vt::terminal::Mode::DECCKM,
        libghostty_vt::terminal::Mode::BRACKETED_PASTE,
        libghostty_vt::terminal::Mode::ORIGIN,
        libghostty_vt::terminal::Mode::FOCUS_EVENT,
    ] {
        assert_eq!(t.mode(mode).unwrap(), want.mode(mode).unwrap(), "{mode:?}");
    }
    assert!(t.is_mouse_tracking().unwrap());
    assert_eq!(t.title().unwrap(), "a title");
    // The scroll region and the DEC line drawing set survive: text continues alike.
    let (mut a, mut b) = (t, want);
    for terminal in [&mut a, &mut b] {
        terminal.vt_write(b"\x1b[1;1H\x1b[2J\x1b[1;1Hq\x1b[4;1H1\r\n2\r\n3\r\n4");
    }
    assert_eq!(frame_of(&a).runs, frame_of(&b).runs);
}

#[test]
fn an_alternate_screen_snapshot_keeps_the_primary_screen_behind_it() {
    let mut t = assert_same_screen("alt");
    assert_eq!(
        t.active_screen().unwrap(),
        libghostty_vt::screen::Screen::Alternate
    );
    // Leaving the alternate screen shows what was there before it.
    let mut want = terminal_with_input("alt");
    t.vt_write(b"\x1b[?1049l");
    want.vt_write(b"\x1b[?1049l");
    assert_eq!(frame_of(&t).runs, frame_of(&want).runs);
}

#[test]
fn a_pane_of_another_size_is_read_at_its_own_size() {
    assert_same_screen("small");
    assert_same_screen("scrolled");
}

#[test]
fn a_prompt_row_with_shell_integration_marks_is_read() {
    // Recorded from a zsh pane with Tern's prompt hooks: the marks (an extra
    // byte and a prompt document) precede the row's column count.
    assert_same_screen("prompt");
}

#[test]
fn a_snapshot_that_cannot_be_read_is_an_error() {
    assert!(snapshot::vt(&[]).is_err());
    let body = hex(std::fs::read_to_string(dir().join("styled.snap"))
        .unwrap()
        .trim());
    for cut in [10, 40, body.len() / 2, body.len() - 5] {
        // A cut message may fail or decode partly; it must never panic.
        let _ = snapshot::vt(&body[..cut]);
    }
}

// ---- the conversation ------------------------------------------------------

const PANE: u64 = 3;
const TOKEN: u64 = 77;

fn size() -> Size {
    Size {
        cols: 50,
        rows: 12,
        cell: (9, 18),
    }
}

fn snapshot_body() -> Vec<u8> {
    hex(std::fs::read_to_string(dir().join("styled.snap"))
        .unwrap()
        .trim())
}

fn kinds(out: &[u8]) -> Vec<u32> {
    let mut kinds = Vec::new();
    let mut at = 0;
    while at < out.len() {
        let len = u32::from_le_bytes(out[at..at + 4].try_into().unwrap()) as usize;
        kinds.push(
            wire::Fields::parse(&out[at + 4..at + 4 + len])
                .unwrap()
                .first_field(),
        );
        at += 4 + len;
    }
    kinds
}

fn output(seq: u64, data: &[u8]) -> In<'_> {
    In::Output {
        pane: PANE,
        data,
        seq,
        credit: 512,
    }
}

/// A conversation brought to the point where the snapshot's status is in.
fn live(imposed: Option<Size>) -> (PaneStream, Vec<u8>) {
    let mut machine = PaneStream::new(PANE, imposed);
    let mut out = Vec::new();
    assert_eq!(
        machine.on(In::Welcome { level: 67 }, &mut out).unwrap(),
        Event::Nothing
    );
    assert!(out.is_empty());
    machine.on(In::Token(TOKEN), &mut out).unwrap();
    let body = snapshot_body();
    let event = machine
        .on(
            In::Snapshot {
                pane: PANE,
                body: &body,
            },
            &mut out,
        )
        .unwrap();
    assert!(matches!(event, Event::Reset(_)));
    machine.on(In::SnapshotEnd(PANE), &mut out).unwrap();
    assert!(!machine.live());
    machine
        .on(
            In::Status {
                pane: PANE,
                refused: false,
                replayed: false,
                floor: 0,
                lines: 0,
                epoch: 0,
            },
            &mut out,
        )
        .unwrap();
    assert!(machine.live());
    (machine, out)
}

#[test]
fn the_token_starts_the_subscription_after_sizing_the_pane() {
    let (_, out) = live(Some(size()));
    // events mask, resize, "I am the active client", subscribe, attention push.
    assert_eq!(kinds(&out), [21, 4, 9, 59, 64]);
    let (_, out) = live(None);
    assert_eq!(kinds(&out), [21, 59, 64]);
}

#[test]
fn attention_reply_decodes_pane_states() {
    // Reply.Attention (field 51) containing two PaneSummary entries: pane 7 working (2), pane 9 waiting (3).
    let mut p1 = Vec::new();
    p1.extend_from_slice(&[0x08, 7, 0x30, 2]); // field 1 = 7, field 6 = 2
    let mut p2 = Vec::new();
    p2.extend_from_slice(&[0x08, 9, 0x30, 3]); // field 1 = 9, field 6 = 3
    let mut body = Vec::new();
    body.push(0x0a);
    body.push(p1.len() as u8);
    body.extend_from_slice(&p1);
    body.push(0x0a);
    body.push(p2.len() as u8);
    body.extend_from_slice(&p2);
    // Envelope field 51 wire type 2 => (51 << 3) | 2 = 410 => varint [0x9a, 0x03].
    let mut frame = vec![0x9a, 0x03, body.len() as u8];
    frame.extend_from_slice(&body);
    assert_eq!(
        wire::decode(&frame).unwrap(),
        In::Attention(vec![
            wire::PaneAttention { pane: 7, state: 2 },
            wire::PaneAttention { pane: 9, state: 3 },
        ])
    );
}

#[test]
fn nothing_is_sent_before_the_token_and_a_stale_daemon_is_refused() {
    let mut machine = PaneStream::new(PANE, None);
    let mut out = Vec::new();
    assert_eq!(
        machine
            .on(
                In::Snapshot {
                    pane: PANE,
                    body: &snapshot_body()
                },
                &mut out
            )
            .unwrap(),
        Event::Nothing
    );
    assert!(machine.on(In::Welcome { level: 60 }, &mut out).is_err());
    assert!(out.is_empty());
}

#[test]
fn every_chunk_is_acknowledged_with_its_own_cost_and_fed_in_order() {
    let (mut machine, _) = live(None);
    let mut out = Vec::new();
    // The snapshot's credit marker is acknowledged and feeds nothing.
    let marker = In::Output {
        pane: PANE,
        data: b"",
        seq: 0,
        credit: 3918,
    };
    assert_eq!(machine.on(marker, &mut out).unwrap(), Event::Nothing);
    assert_eq!(out, hex("08000000 da0405080310ce1e"));
    out.clear();
    assert_eq!(
        machine.on(output(1, b"ab"), &mut out).unwrap(),
        Event::Bytes(b"ab")
    );
    assert_eq!(
        machine.on(output(2, b"cd"), &mut out).unwrap(),
        Event::Bytes(b"cd")
    );
    assert_eq!(kinds(&out), [75, 75]);
}

#[test]
fn output_the_snapshot_already_holds_is_acknowledged_and_dropped() {
    let mut machine = PaneStream::new(PANE, None);
    let mut out = Vec::new();
    machine.on(In::Welcome { level: 67 }, &mut out).unwrap();
    machine.on(In::Token(TOKEN), &mut out).unwrap();
    let body = snapshot_body();
    machine
        .on(
            In::Snapshot {
                pane: PANE,
                body: &body,
            },
            &mut out,
        )
        .unwrap();
    machine
        .on(
            In::Status {
                pane: PANE,
                refused: false,
                replayed: false,
                floor: 5,
                lines: 0,
                epoch: 0,
            },
            &mut out,
        )
        .unwrap();
    out.clear();
    assert_eq!(
        machine.on(output(5, b"old"), &mut out).unwrap(),
        Event::Nothing
    );
    assert_eq!(kinds(&out), [75]);
    assert_eq!(
        machine.on(output(6, b"new"), &mut out).unwrap(),
        Event::Bytes(b"new")
    );
}

#[test]
fn a_gap_in_the_output_asks_for_a_fresh_snapshot() {
    let (mut machine, _) = live(None);
    let mut out = Vec::new();
    assert_eq!(
        machine.on(output(1, b"a"), &mut out).unwrap(),
        Event::Bytes(b"a")
    );
    out.clear();
    assert_eq!(
        machine.on(output(3, b"c"), &mut out).unwrap(),
        Event::Resync
    );
    // The chunk is still acknowledged: an unacknowledged one blocks the new snapshot.
    assert_eq!(kinds(&out), [75]);
    machine.resync(&mut out);
    assert_eq!(kinds(&out), [75, 59]);
    assert!(machine.awaiting());
}

#[test]
fn a_snapshot_on_a_live_pane_replaces_the_screen() {
    let (mut machine, _) = live(None);
    let mut out = Vec::new();
    machine.on(output(1, b"a"), &mut out).unwrap();
    let body = snapshot_body();
    let event = machine
        .on(
            In::Snapshot {
                pane: PANE,
                body: &body,
            },
            &mut out,
        )
        .unwrap();
    assert!(matches!(event, Event::Reset(_)));
    // Until its status arrives the next output is not trusted either.
    assert!(!machine.live());
    machine
        .on(
            In::Status {
                pane: PANE,
                refused: false,
                replayed: false,
                floor: 1,
                lines: 0,
                epoch: 0,
            },
            &mut out,
        )
        .unwrap();
    assert_eq!(
        machine.on(output(2, b"b"), &mut out).unwrap(),
        Event::Bytes(b"b")
    );
}

#[test]
fn a_refused_pane_is_reported_and_not_live() {
    let mut machine = PaneStream::new(PANE, None);
    let mut out = Vec::new();
    machine.on(In::Welcome { level: 67 }, &mut out).unwrap();
    machine.on(In::Token(TOKEN), &mut out).unwrap();
    let event = machine
        .on(
            In::Status {
                pane: PANE,
                refused: true,
                replayed: false,
                floor: 0,
                lines: 0,
                epoch: 0,
            },
            &mut out,
        )
        .unwrap();
    assert_eq!(event, Event::Refused);
    assert!(!machine.live());
}

#[test]
fn messages_for_other_panes_are_ignored() {
    let (mut machine, _) = live(None);
    let mut out = Vec::new();
    let other = In::Output {
        pane: 99,
        data: b"x",
        seq: 1,
        credit: 512,
    };
    assert_eq!(machine.on(other, &mut out).unwrap(), Event::Nothing);
    assert!(out.is_empty());
}

#[test]
fn the_phone_sizes_the_pane_and_follows_a_size_someone_else_gives_it() {
    let (mut machine, _) = live(Some(size()));
    let mut out = Vec::new();
    machine.resize(
        Size {
            cols: 60,
            rows: 20,
            cell: (9, 18),
        },
        &mut out,
    );
    // Resize, active, and a snapshot of the new size.
    assert_eq!(kinds(&out), [4, 9, 59]);
    assert!(machine.imposed());
    out.clear();
    // The pane takes the size the phone asked for: nothing is followed.
    let ours = In::PaneResized {
        pane: PANE,
        cols: 60,
        rows: 20,
    };
    machine.on(ours, &mut out).unwrap();
    assert!(!machine.followed());
    // A desktop window resizes it: the phone shows that, and typing takes it back.
    out.clear();
    let theirs = In::PaneResized {
        pane: PANE,
        cols: 120,
        rows: 40,
    };
    machine.on(theirs, &mut out).unwrap();
    assert!(machine.followed());
    assert_eq!(kinds(&out), [59]);
    out.clear();
    machine.reclaim(&mut out);
    assert_eq!(kinds(&out), [9]);
    out.clear();
    machine.reclaim(&mut out);
    assert!(out.is_empty());
}

// ---- input -----------------------------------------------------------------

fn key(code: ClientKeyCode, modifiers: u8) -> ClientPaneInputEvent {
    ClientPaneInputEvent::Key {
        code,
        modifiers,
        kind: ClientKeyKind::Press,
        repeat_count: 1,
        shifted_codepoint: None,
        generated_text: None,
        tracks_release: false,
        physical_key_id: None,
        windows_record: None,
    }
}

/// `(type, fields)` of each message in `out`, the two that matter to input.
fn sent(out: &[u8]) -> Vec<(u32, Vec<u8>, Option<String>, u64)> {
    let mut messages = Vec::new();
    let mut at = 0;
    while at < out.len() {
        let len = u32::from_le_bytes(out[at..at + 4].try_into().unwrap()) as usize;
        let envelope = wire::Fields::parse(&out[at + 4..at + 4 + len]).unwrap();
        let kind = envelope.first_field();
        let body = envelope.message(kind).unwrap().unwrap();
        messages.push((
            kind,
            body.bytes(2).unwrap_or_default().to_vec(),
            body.bytes(2)
                .and_then(|b| String::from_utf8(b.to_vec()).ok()),
            body.num(3).unwrap_or(0),
        ));
        at += 4 + len;
    }
    messages
}

#[test]
fn typed_text_keys_and_pastes_keep_their_order() {
    let mut out = Vec::new();
    stream::input(
        PANE,
        &[
            ClientPaneInputEvent::TextCommit("ls ".into()),
            ClientPaneInputEvent::TextCommit("-l".into()),
            key(ClientKeyCode::Enter, 0),
            key(ClientKeyCode::Char('c'), 2),
            key(ClientKeyCode::BackTab, 0),
            key(ClientKeyCode::Char('x'), 6),
            key(ClientKeyCode::Esc, 0),
            key(ClientKeyCode::Char(' '), 0),
            key(ClientKeyCode::F(5), 0),
            ClientPaneInputEvent::Paste("a\nb".into()),
            ClientPaneInputEvent::TextCommit("z".into()),
        ],
        &mut out,
    );
    let got: Vec<_> = sent(&out)
        .into_iter()
        .map(|(kind, _, text, modifiers)| (kind, text.unwrap(), modifiers))
        .collect();
    let want = [
        (3, "ls -l", 0),
        (18, "Enter", 0),
        (18, "c", 4),
        (18, "Tab", 1),
        // ctrl (phone 2) and alt (phone 4) become Tern's ctrl 4 and alt 2.
        (18, "x", 6),
        (18, "Escape", 0),
        (18, "Space", 0),
        (18, "F5", 0),
        (20, "a\nb", 0),
        (3, "z", 0),
    ];
    assert_eq!(
        got,
        want.map(|(kind, text, modifiers)| (kind, text.to_owned(), modifiers))
    );
}

#[test]
fn key_releases_and_keys_with_no_name_send_nothing() {
    let mut out = Vec::new();
    let mut release = key(ClientKeyCode::Enter, 0);
    if let ClientPaneInputEvent::Key { kind, .. } = &mut release {
        *kind = ClientKeyKind::Release;
    }
    stream::input(
        PANE,
        &[
            release,
            key(ClientKeyCode::Null, 0),
            key(ClientKeyCode::F(40), 0),
        ],
        &mut out,
    );
    assert!(out.is_empty());
}

#[test]
fn taps_and_wheels_become_mouse_messages_at_their_cell() {
    let mut out = Vec::new();
    let at = ClientMousePosition::Cell { column: 4, row: 2 };
    let mouse = |kind, lines| ClientPaneInputEvent::Mouse {
        kind,
        position: at,
        geometry: None,
        modifiers: 0,
        lines,
    };
    stream::input(
        PANE,
        &[
            mouse(ClientMouseKind::Down(ClientMouseButton::Left), 1),
            mouse(ClientMouseKind::Up(ClientMouseButton::Left), 1),
            mouse(ClientMouseKind::ScrollUp, 3),
        ],
        &mut out,
    );
    let envelope = |at: usize| {
        let len = u32::from_le_bytes(out[at..at + 4].try_into().unwrap()) as usize;
        (
            len,
            wire::Fields::parse(&out[at + 4..at + 4 + len]).unwrap(),
        )
    };
    let (mut at_byte, mut got) = (0, Vec::new());
    while at_byte < out.len() {
        let (len, fields) = envelope(at_byte);
        let m = fields.message(19).unwrap().unwrap();
        got.push((m.num(2), m.num(3), m.num(4), m.num(5)));
        at_byte += 4 + len;
    }
    assert_eq!(
        got,
        [
            (Some(1), Some(1), Some(4), Some(2)),
            (Some(2), Some(1), Some(4), Some(2)),
            (Some(1), Some(4), Some(4), Some(2)),
            (Some(1), Some(4), Some(4), Some(2)),
            (Some(1), Some(4), Some(4), Some(2)),
        ]
    );
}

// ---- the backend over a daemon socket, against a stand-in daemon -------------

mod backend {
    use super::*;
    use crate::{
        backend::Backend as _,
        session::{self, UiEvent},
        tern::Core,
    };
    use std::{
        io::Write,
        os::unix::net::UnixListener,
        sync::{Arc, Mutex},
        time::{Duration, Instant},
    };

    fn envelope(kind: u32, fill: impl FnOnce(&mut Vec<u8>)) -> Vec<u8> {
        let mut body = Vec::new();
        fill(&mut body);
        let mut message = Vec::new();
        let mut key = kind << 3 | 2;
        while key >= 0x80 {
            message.push((key & 0x7f) as u8 | 0x80);
            key >>= 7;
        }
        message.push(key as u8);
        // Lengths here stay under 16 KiB.
        let mut len = body.len();
        while len >= 0x80 {
            message.push((len & 0x7f) as u8 | 0x80);
            len >>= 7;
        }
        message.push(len as u8);
        message.extend(body);
        let mut frame = (message.len() as u32).to_le_bytes().to_vec();
        frame.extend(message);
        frame
    }

    fn varint(out: &mut Vec<u8>, field: u32, mut value: u64) {
        out.push((field << 3) as u8);
        while value >= 0x80 {
            out.push((value & 0x7f) as u8 | 0x80);
            value >>= 7;
        }
        out.push(value as u8);
    }

    /// What the stand-in daemon was sent, as (type, pane, text, number).
    type Seen = Arc<Mutex<Vec<(u32, u64, Vec<u8>, u64)>>>;

    /// A daemon on `path` that welcomes, hands out a token, answers a subscribe with the
    /// recorded snapshot of an 80x24 screen, and echoes every Input as numbered output.
    fn daemon(path: &Path) -> Seen {
        let listener = UnixListener::bind(path).unwrap();
        let seen: Seen = Arc::default();
        let log = seen.clone();
        let snapshot = snapshot_body();
        std::thread::spawn(move || {
            for stream in listener.incoming() {
                let Ok(mut stream) = stream else { return };
                let (log, snapshot) = (log.clone(), snapshot.clone());
                std::thread::spawn(move || {
                    let mut seq = 0;
                    let mut reader = stream.try_clone().unwrap();
                    while let Ok(Some(frame)) = wire::read_frame(&mut reader) {
                        let envelope_in = wire::Fields::parse(&frame).unwrap();
                        let kind = envelope_in.first_field();
                        let body = envelope_in.message(kind).unwrap().unwrap();
                        let pane = body.num(1).unwrap_or(0);
                        log.lock().unwrap().push((
                            kind,
                            pane,
                            body.bytes(2).unwrap_or_default().to_vec(),
                            body.num(3).unwrap_or(0),
                        ));
                        let mut out = Vec::new();
                        match kind {
                            1 => {
                                out.extend(envelope(1, |m| {
                                    varint(m, 5, 1);
                                    varint(m, 7, 67);
                                }));
                                out.extend(envelope(47, |m| varint(m, 1, 77)));
                            }
                            59 => {
                                // The recorded screen, in a snapshot of the pane asked for.
                                let screen = wire::Fields::parse(&snapshot)
                                    .unwrap()
                                    .bytes(6)
                                    .unwrap()
                                    .to_vec();
                                out.extend(envelope(2, |m| {
                                    varint(m, 1, pane);
                                    m.push(0x32);
                                    let mut len = screen.len();
                                    while len >= 0x80 {
                                        m.push((len & 0x7f) as u8 | 0x80);
                                        len >>= 7;
                                    }
                                    m.push(len as u8);
                                    m.extend(&screen);
                                }));
                                out.extend(envelope(31, |m| varint(m, 1, pane)));
                                out.extend(envelope(48, |m| varint(m, 1, pane)));
                                out.extend(envelope(4, |m| {
                                    varint(m, 1, pane);
                                    varint(m, 4, 3918);
                                }));
                            }
                            3 => {
                                seq += 1;
                                let text = body.bytes(2).unwrap_or_default().to_vec();
                                out.extend(envelope(4, |m| {
                                    varint(m, 1, pane);
                                    m.push(0x12);
                                    m.push(text.len() as u8);
                                    m.extend(&text);
                                    varint(m, 3, seq);
                                    varint(m, 6, 512);
                                }));
                            }
                            _ => {}
                        }
                        if stream.write_all(&out).is_err() {
                            return;
                        }
                    }
                });
            }
        });
        seen
    }

    fn text_of(core: &Core) -> (String, (u16, u16)) {
        match core.take_frame() {
            Some(frame) => (
                (0..frame.rows)
                    .map(|row| frame.text((0, row), (frame.cols - 1, row)))
                    .collect::<Vec<_>>()
                    .join("\n"),
                (frame.cols, frame.rows),
            ),
            None => (String::new(), (0, 0)),
        }
    }

    fn wait_text(core: &Core, what: &str, mut ok: impl FnMut(&str, (u16, u16)) -> bool) {
        let deadline = Instant::now() + Duration::from_secs(20);
        let mut last = String::new();
        while Instant::now() < deadline {
            core.next_event(Duration::from_millis(10));
            let (text, size) = text_of(core);
            if !text.is_empty() {
                if ok(&text, size) {
                    return;
                }
                last = text;
            }
        }
        panic!("no {what}; last screen:\n{last}");
    }

    #[test]
    fn a_visible_pane_is_drawn_from_the_daemons_snapshot_and_typing_is_echoed_by_the_stream() {
        let host = super::super::tests::host();
        let path = host.path().join("daemon.sock");
        let seen = daemon(&path);
        let core = Core::connect_with(
            Arc::new(host.runner()),
            super::super::tests::lines(&host),
            session::options(61, 17, 9, 18),
            Theme::DARK,
        )
        .unwrap();
        let UiEvent::Connected { capabilities, .. } =
            super::super::tests::wait_for(&core, "connect", |e| {
                matches!(e, UiEvent::Connected { .. })
            })
        else {
            unreachable!()
        };
        // The pane can be sized only over the protocol.
        assert_eq!(capabilities["terminal.resize"], serde_json::Value::Null);
        super::super::tests::wait_for(&core, "snapshot", |e| matches!(e, UiEvent::Snapshot));
        core.set_visible(true);
        // The recorded snapshot (not the fake CLI's capture of this pane) is on screen.
        wait_text(&core, "snapshot", |text, _| text.contains("bold red"));
        core.text_input(Some(super::super::tests::OMP), "echoed")
            .unwrap();
        wait_text(&core, "echo", |text, _| text.contains("echoed"));
        // The phone's grid was sent as the pane's size, and every output was acknowledged.
        let log = seen.lock().unwrap().clone();
        let resize = log.iter().find(|m| m.0 == 4).unwrap();
        let fields = |kind: u32| {
            log.iter()
                .filter(|m| m.0 == kind)
                .map(|m| m.1)
                .collect::<Vec<_>>()
        };
        assert_eq!(resize.1.to_string(), super::super::tests::OMP);
        assert!(!fields(9).is_empty(), "the phone is made the active client");
        std::thread::sleep(Duration::from_millis(200));
        let acks: Vec<_> = seen
            .lock()
            .unwrap()
            .iter()
            .filter(|m| m.0 == 75)
            .map(|m| m.1)
            .collect();
        assert!(
            acks.len() >= 2,
            "the snapshot's credit and the echo are acknowledged"
        );
        // No CLI send was needed for the typing.
        assert!(
            !super::super::tests::calls(&host)
                .iter()
                .any(|c| c.starts_with("send"))
        );
        // Rotating the phone sizes the pane again.
        core.resize(session::options(70, 20, 9, 18)).unwrap();
        std::thread::sleep(Duration::from_millis(300));
        let resizes = seen.lock().unwrap().iter().filter(|m| m.0 == 4).count();
        assert_eq!(resizes, 2);
        core.disconnect();
    }

    #[test]
    fn a_host_with_no_daemon_socket_stays_on_the_cli_and_keeps_the_panes_size() {
        let host = super::super::tests::host();
        let core = Core::connect_with(
            Arc::new(host.runner()),
            super::super::tests::lines(&host),
            session::options(61, 17, 9, 18),
            Theme::DARK,
        )
        .unwrap();
        let UiEvent::Connected { capabilities, .. } =
            super::super::tests::wait_for(&core, "connect", |e| {
                matches!(e, UiEvent::Connected { .. })
            })
        else {
            unreachable!()
        };
        assert_eq!(capabilities["terminal.resize"], "unsupported_backend");
        core.disconnect();
    }
}

// ---- scrollback pages --------------------------------------------------------

/// A page the daemon sent for `seq 1 500` on an 80x24 pane (`rec.py` style
/// recordings): asked at line 300 it holds lines 257..=300.
fn page_reply(name: &str) -> Vec<u8> {
    let message = hex(std::fs::read_to_string(dir().join(name)).unwrap().trim());
    // Type 3 holding the message: key, length varint, body.
    let mut envelope = vec![0x1a];
    let mut len = message.len();
    while len >= 0x80 {
        envelope.push((len & 0x7f) as u8 | 0x80);
        len >>= 7;
    }
    envelope.push(len as u8);
    envelope.extend(message);
    envelope
}

fn texts(rows: &[Vec<snapshot::Run>]) -> Vec<String> {
    rows.iter()
        .map(|runs| {
            runs.iter()
                .map(|run| run.text.replace('\0', " "))
                .collect::<String>()
                .trim_end()
                .to_owned()
        })
        .collect()
}

#[test]
fn a_scrollback_page_inflates_to_the_lines_it_starts_at() {
    let frame = page_reply("page300.reply");
    let In::Page { pane, start, rows } = wire::decode(&frame).unwrap() else {
        panic!("not a page");
    };
    assert_eq!((pane != 0, start), (true, 256));
    let rows = snapshot::page(&rows).unwrap();
    let lines = texts(&rows);
    // Lines 257..=300 of `seq 1 500` (the 23 lines still on screen are not history).
    assert_eq!(lines.len(), 44);
    assert_eq!(lines.first().unwrap(), "257");
    assert_eq!(lines.last().unwrap(), "300");
}

#[test]
fn a_sealed_page_is_a_whole_128_lines_and_the_first_starts_at_zero() {
    let frame = page_reply("page128.reply");
    let In::Page { start, rows, .. } = wire::decode(&frame).unwrap() else {
        panic!("not a page");
    };
    assert_eq!(start, 0);
    let lines = texts(&snapshot::page(&rows).unwrap());
    assert_eq!(
        (lines.len(), lines[0].as_str(), lines[127].as_str()),
        (128, "1", "128")
    );
}

#[test]
fn a_page_is_delivered_only_to_a_live_pane_and_asked_by_line() {
    let (mut machine, _) = live(None);
    let mut out = Vec::new();
    let frame = page_reply("page300.reply");
    let In::Page { start, rows, .. } = wire::decode(&frame).unwrap() else {
        panic!("not a page");
    };
    // The recording is of another pane: its messages are ignored here.
    let other = In::Page {
        pane: PANE + 1,
        start,
        rows: rows.clone(),
    };
    assert_eq!(machine.on(other, &mut out).unwrap(), Event::Nothing);
    let mine = In::Page {
        pane: PANE,
        start,
        rows,
    };
    let event = machine.on(mine, &mut out).unwrap();
    let Event::Page { start, rows } = event else {
        panic!("{event:?}");
    };
    assert_eq!((start, rows.len()), (256, 44));
    assert!(out.is_empty());
    // C→S 60 {1 pane, 2 line}.
    wire::scrollback(&mut out, 3, 300, 2);
    assert_eq!(kinds(&out), [60]);
    let sent = wire::Fields::parse(&out[4..])
        .unwrap()
        .message(60)
        .unwrap()
        .unwrap();
    assert_eq!(
        (sent.num(1), sent.num(2), sent.num(4)),
        (Some(3), Some(300), Some(2))
    );
}

#[test]
fn the_status_tells_how_many_lines_of_history_the_pane_holds() {
    let mut machine = PaneStream::new(PANE, None);
    let mut out = Vec::new();
    machine.on(In::Welcome { level: 67 }, &mut out).unwrap();
    machine.on(In::Token(TOKEN), &mut out).unwrap();
    let body = snapshot_body();
    machine
        .on(
            In::Snapshot {
                pane: PANE,
                body: &body,
            },
            &mut out,
        )
        .unwrap();
    let status = In::Status {
        pane: PANE,
        refused: false,
        replayed: false,
        floor: 0,
        lines: 477,
        epoch: 2,
    };
    assert_eq!(
        machine.on(status, &mut out).unwrap(),
        Event::Lines {
            total: 477,
            epoch: 2,
            // The first snapshot: nothing was fed before it to run on from, nor missed.
            continued: true,
        }
    );
}

#[test]
fn history_lines_are_drawn_above_the_live_screen_whole_rows_at_a_time() {
    let frame = page_reply("page300.reply");
    let In::Page { start, rows, .. } = wire::decode(&frame).unwrap() else {
        panic!("not a page");
    };
    let rows = snapshot::page(&rows).unwrap();
    let mut screen = terminal(20, 5);
    screen.vt_write(b"live 1\r\nlive 2");
    let live_frame = frame_of(&screen);
    let mut reader = Reader::new().unwrap();
    // Use the page we hold: pretend the pane holds 302 lines, so the view starts at line 299.
    let mut scroll = Scroll {
        offset: 3,
        total: 302,
        epoch: 0,
        fresh: true,
        pages: std::collections::BTreeMap::new(),
        asked: std::collections::HashSet::new(),
    };
    scroll.pages.insert(start, rows);
    let merged = history(&mut reader, &Theme::DARK, &scroll, &live_frame).unwrap();
    let row_text = |frame: &RenderFrame, y: u16| {
        frame
            .runs
            .iter()
            .filter(|run| run.row == y)
            .map(|run| run.text.as_str())
            .collect::<String>()
            .replace(' ', "")
    };
    // Only line 300 (0-based 299) of the three is held; 300 and 301 are not: blank rows.
    assert_eq!(row_text(&merged, 0).trim(), "300");
    assert_eq!(row_text(&merged, 3), "live1");
    assert_eq!(row_text(&merged, 4), "live2");
    assert_eq!(merged.rows, 5);
    assert!(!merged.cursor.visible);
}

// ---- omp's APC surfaces ----------------------------------------------------

#[test]
fn omp_surface_strings_never_reach_the_screen_even_when_cut_between_chunks() {
    let mut filter = super::live::ApcFilter::default();
    let mut screen = terminal(40, 3);
    // As recorded from an omp pane in Tern: a hello, then a frame carrying non-ASCII text.
    let stream = "\x1b[?2004hbefore\x1b_tsp;q;{\"q\":\"hello\"}\x1b\\\x1b_tsp;f;{\"t\":\"\u{201c}quoted\u{201d} \u{4e2d}\"}\x1b\\after";
    for chunk in stream.as_bytes().chunks(7) {
        screen.vt_write(&filter.filter(chunk));
    }
    let text: String = frame_of(&screen)
        .runs
        .iter()
        .map(|run| run.text.as_str())
        .collect();
    assert_eq!(text, "beforeafter");
    // An escape that does not start an APC passes through whole.
    let mut filter = super::live::ApcFilter::default();
    assert_eq!(filter.filter(b"a\x1b[1mb"), b"a\x1b[1mb");
    assert_eq!(filter.filter(b"\x1b"), b"");
    assert_eq!(filter.filter(b"[0m"), b"\x1b[0m");
}

#[test]
fn other_apc_strings_such_as_kitty_graphics_reach_the_terminal() {
    let mut filter = super::live::ApcFilter::default();
    let kitty = b"a\x1b_Gf=24,s=1,v=1;AAAA\x1b\\b";
    let mut passed = Vec::new();
    for chunk in kitty.chunks(3) {
        passed.extend(filter.filter(chunk));
    }
    assert_eq!(passed, kitty);
    // A string that starts like omp's and is not passes whole too.
    assert_eq!(filter.filter(b"\x1b_tsx\x1b\\"), b"\x1b_tsx\x1b\\");
    assert_eq!(filter.filter(b"\x1b_tsp;x\x1b\\c"), b"c");
}

// ---- a live pane driven by daemon frames -----------------------------------

fn put_varint(buf: &mut Vec<u8>, mut value: u64) {
    while value >= 0x80 {
        buf.push((value & 0x7f) as u8 | 0x80);
        value >>= 7;
    }
    buf.push(value as u8);
}

/// A daemon frame body: message `kind` holding varint fields `nums` and bytes fields `bytes`.
fn daemon(kind: u32, nums: &[(u32, u64)], bytes: &[(u32, &[u8])]) -> Vec<u8> {
    let mut inner = Vec::new();
    for (field, value) in nums {
        put_varint(&mut inner, u64::from(*field) << 3);
        put_varint(&mut inner, *value);
    }
    for (field, value) in bytes {
        put_varint(&mut inner, u64::from(*field) << 3 | 2);
        put_varint(&mut inner, value.len() as u64);
        inner.extend_from_slice(value);
    }
    let mut out = Vec::new();
    put_varint(&mut out, u64::from(kind) << 3 | 2);
    put_varint(&mut out, inner.len() as u64);
    out.extend(inner);
    out
}

/// The recorded snapshot `name`, as a frame for pane [`PANE`].
fn snapshot_frame(name: &str) -> Vec<u8> {
    let body = hex(std::fs::read_to_string(dir().join(format!("{name}.snap")))
        .unwrap()
        .trim());
    // Field 1, the pane, comes first: put ours in its place.
    assert_eq!(body[0], 0x08);
    let mut at = 1;
    while body[at] & 0x80 != 0 {
        at += 1;
    }
    let mut mine = vec![0x08];
    put_varint(&mut mine, PANE);
    mine.extend_from_slice(&body[at + 1..]);
    let mut out = Vec::new();
    put_varint(&mut out, 2 << 3 | 2);
    put_varint(&mut out, mine.len() as u64);
    out.extend(mine);
    out
}

fn status_frame(floor: u64, lines: u64, epoch: u64) -> Vec<u8> {
    daemon(48, &[(1, PANE), (2, floor), (3, lines), (6, epoch)], &[])
}

fn output_frame(seq: u64, data: &[u8]) -> Vec<u8> {
    daemon(4, &[(1, PANE), (3, seq), (6, 1)], &[(2, data)])
}

/// A pane through welcome and token to a live `name` snapshot, and the daemon's end of its socket.
fn live_pane(
    name: &str,
    lines: u64,
    epoch: u64,
) -> (super::live::TestPane, std::os::unix::net::UnixStream) {
    let (ours, theirs) = std::os::unix::net::UnixStream::pair().unwrap();
    theirs.set_nonblocking(true).unwrap();
    let mut pane = super::live::TestPane::new(PANE, ours);
    pane.feed(&daemon(1, &[(7, 67)], &[])).unwrap();
    pane.feed(&daemon(47, &[(1, TOKEN)], &[])).unwrap();
    pane.feed(&snapshot_frame(name)).unwrap();
    pane.feed(&status_frame(0, lines, epoch)).unwrap();
    drain(&theirs);
    (pane, theirs)
}

/// What the pane sent since last drained.
fn drain(theirs: &std::os::unix::net::UnixStream) -> Vec<u8> {
    use std::io::Read as _;
    let mut got = Vec::new();
    let mut buf = [0u8; 4096];
    loop {
        match (&*theirs).read(&mut buf) {
            Ok(0) => break,
            Ok(n) => got.extend_from_slice(&buf[..n]),
            Err(_) => break,
        }
    }
    got
}

fn screen_text(pane: &super::live::TestPane) -> String {
    frame_of(pane.terminal().unwrap())
        .runs
        .iter()
        .map(|run| run.text.as_str())
        .collect()
}

#[test]
fn a_resize_keeps_the_view_scrolled_back_and_asks_its_lines_again() {
    let (mut pane, theirs) = live_pane("styled", 200, 1);
    let mut scroll = Scroll {
        offset: 10,
        total: 200,
        epoch: 1,
        fresh: true,
        pages: std::collections::BTreeMap::new(),
        asked: std::collections::HashSet::new(),
    };
    scroll
        .pages
        .insert(128, (0..72).map(|_| Vec::new()).collect());
    pane.set_scroll(scroll);
    // The keyboard goes away: the pane is 40 x 10 now, and its history reflowed.
    pane.feed(&snapshot_frame("small")).unwrap();
    // Still scrolled back after the resize.
    let held = pane.scroll().unwrap();
    assert_eq!(held.offset, 10);
    assert!(held.pages.is_empty(), "pages of the old width are dropped");
    pane.feed(&status_frame(0, 150, 2)).unwrap();
    let held = pane.scroll().unwrap();
    assert_eq!(
        (held.offset, held.total, held.epoch, held.fresh),
        (10, 150, 2, true)
    );
    // The lowest line in view, 0-based 149, is asked of the new epoch.
    let sent = drain(&theirs);
    assert_eq!(kinds(&sent), [60]);
    let asked = wire::Fields::parse(&sent[4..])
        .unwrap()
        .message(60)
        .unwrap()
        .unwrap();
    assert_eq!((asked.num(2), asked.num(4)), (Some(150), Some(2)));
}

#[test]
fn a_resize_into_less_history_than_the_offset_stops_at_its_top() {
    let (mut pane, _theirs) = live_pane("styled", 200, 1);
    pane.set_scroll(Scroll {
        offset: 120,
        total: 200,
        epoch: 1,
        fresh: true,
        pages: std::collections::BTreeMap::new(),
        asked: std::collections::HashSet::new(),
    });
    pane.feed(&snapshot_frame("small")).unwrap();
    pane.feed(&status_frame(0, 90, 2)).unwrap();
    assert_eq!(pane.scroll().map(|scroll| scroll.offset), Some(90));
}

#[test]
fn an_omp_string_cut_by_a_snapshot_stays_hidden_when_the_output_runs_on() {
    let (mut pane, _theirs) = live_pane("small", 0, 0);
    pane.feed(&output_frame(1, b"\x1b_tsp;{\"a\":")).unwrap();
    // A snapshot that holds exactly what was fed: the output after it runs on.
    pane.feed(&snapshot_frame("small")).unwrap();
    pane.feed(&status_frame(1, 0, 0)).unwrap();
    pane.feed(&output_frame(2, b"1}\x1b\\after")).unwrap();
    let text = screen_text(&pane);
    assert!(text.contains("after"), "{text}");
    assert!(!text.contains("1}"), "{text}");
}

#[test]
fn a_snapshot_past_missed_output_starts_the_filter_over() {
    let (mut pane, _theirs) = live_pane("small", 0, 0);
    pane.feed(&output_frame(1, b"\x1b_tsp;{\"a\":")).unwrap();
    // Output 2 (which ended the string) was missed; the snapshot holds up to 3.
    pane.feed(&snapshot_frame("small")).unwrap();
    pane.feed(&status_frame(3, 0, 0)).unwrap();
    pane.feed(&output_frame(4, b"after")).unwrap();
    assert!(screen_text(&pane).contains("after"));
}

// ---- the connections of a link: lost, retried, given up --------------------

/// A host whose daemon socket opens every time; the daemon's ends are kept.
#[derive(Default)]
struct Sockets(std::sync::Mutex<Vec<std::os::unix::net::UnixStream>>);

impl super::Runner for Sockets {
    fn run(&self, _: String, _: Duration, _: usize) -> crate::Result<crate::ssh::Output> {
        Err(crate::Error::InvalidRequest("no commands here"))
    }

    fn connect_socket(&self, _: &str) -> crate::Result<std::os::unix::net::UnixStream> {
        let (ours, theirs) = std::os::unix::net::UnixStream::pair()?;
        theirs.set_nonblocking(true)?;
        self.0.lock().unwrap().push(theirs);
        Ok(ours)
    }
}

impl Sockets {
    /// What the newest connection sent since last asked.
    fn sent(&self) -> Vec<u8> {
        drain(self.0.lock().unwrap().last().unwrap())
    }
}

fn pane_id() -> String {
    PANE.to_string()
}

/// Ask for [`PANE`] at `now` and take its connection through welcome and
/// token; its id. Nothing happens when the pane is cooling down.
fn connect(live: &mut Live, sockets: &Sockets, now: Instant) -> Option<u64> {
    live.sync(&[(pane_id(), (80, 24))], size(), true, now);
    // The socket opens on a thread of its own; one not asked for never says so.
    let rx = live.receiver();
    let conn = loop {
        let message = rx.recv_timeout(Duration::from_millis(500)).ok()?;
        let opened = match &message {
            Wire::Opened { conn, .. } => Some(*conn),
            _ => None,
        };
        assert!(live.handle(message, &Theme::DARK, now).is_empty());
        if let Some(conn) = opened {
            break conn;
        }
    };
    for data in [daemon(1, &[(7, 67)], &[]), daemon(47, &[(1, TOKEN)], &[])] {
        assert!(
            live.handle(Wire::Frame { conn, data }, &Theme::DARK, now)
                .is_empty()
        );
    }
    sockets.sent();
    Some(conn)
}

fn live_link() -> (Live, Arc<Sockets>) {
    let sockets = Arc::new(Sockets::default());
    (
        Live::new(sockets.clone(), "/run/tern.sock".to_owned()),
        sockets,
    )
}

#[test]
fn a_snapshot_that_never_comes_is_asked_again_then_the_pane_goes_back_to_the_cli() {
    let (mut live, sockets) = live_link();
    let start = Instant::now();
    connect(&mut live, &sockets, start).unwrap();
    let mut now = start;
    for _ in 0..RESUBSCRIBES {
        // Too soon: nothing is asked.
        assert!(live.tick(now + RESUBSCRIBE / 2).is_empty());
        assert!(sockets.sent().is_empty());
        now += RESUBSCRIBE;
        assert!(live.tick(now).is_empty());
        assert_eq!(kinds(&sockets.sent()), [59], "one subscribe again");
    }
    now += RESUBSCRIBE;
    let lost = live.tick(now);
    assert_eq!(lost.len(), 1);
    assert_eq!(
        (lost[0].pane.as_str(), lost[0].why.as_str()),
        (PANE.to_string().as_str(), "no snapshot")
    );
    assert!(!live.ready(&pane_id()), "the CLI reads it meanwhile");
    // It cools down before it is connected again.
    let ms = Duration::from_millis(1);
    assert_eq!(connect(&mut live, &sockets, now + COOLDOWN - ms), None);
    assert!(connect(&mut live, &sockets, now + COOLDOWN).is_some());
    assert!(live.on());
}

#[test]
fn failing_connections_turn_live_off_and_a_held_pane_does_not_count() {
    let (mut live, sockets) = live_link();
    let mut now = Instant::now();
    // Another window holds the pane: a longer wait, no failure of the link.
    let conn = connect(&mut live, &sockets, now).unwrap();
    let refused = daemon(48, &[(1, PANE), (5, 1)], &[]);
    let lost = live.handle(
        Wire::Frame {
            conn,
            data: refused,
        },
        &Theme::DARK,
        now,
    );
    assert_eq!(lost.len(), 1);
    assert_eq!(connect(&mut live, &sockets, now + COOLDOWN), None);
    now += HELD_COOLDOWN;
    for failure in 1..=GIVE_UP {
        let conn = connect(&mut live, &sockets, now).unwrap();
        let closed = Wire::Closed { conn, error: None };
        assert_eq!(live.handle(closed, &Theme::DARK, now).len(), 1);
        assert_eq!(live.on(), failure < GIVE_UP, "after {failure} failures");
        now += COOLDOWN;
    }
    // Off for the link: nothing connects again, the CLI reads every pane.
    assert_eq!(connect(&mut live, &sockets, now + HELD_COOLDOWN), None);
    assert!(!live.ready(&pane_id()));
}

#[test]
fn surfaces_in_a_panes_output_are_reported_once() {
    let (mut live, sockets) = live_link();
    let now = Instant::now();
    let conn = connect(&mut live, &sockets, now).unwrap();
    for data in [snapshot_frame("small"), status_frame(0, 0, 0)] {
        assert!(
            live.handle(Wire::Frame { conn, data }, &Theme::DARK, now)
                .is_empty()
        );
    }
    assert!(live.ready(&pane_id()));
    let output = |seq, bytes: &[u8]| Wire::Frame {
        conn,
        data: output_frame(seq, bytes),
    };
    // Kitty graphics are another program's APC: no surface.
    live.handle(output(1, b"\x1b_Gf=24;AAAA\x1b\\"), &Theme::DARK, now);
    assert!(live.surfaced().is_empty());
    live.handle(output(2, b"\x1b_tsp;q;{}\x1b\\"), &Theme::DARK, now);
    assert_eq!(live.surfaced(), [pane_id()]);
    assert!(live.surfaced().is_empty(), "reported once");
}

#[test]
fn subscribe_since_encodes_optional_have_including_zero() {
    let mut out = Vec::new();
    wire::subscribe_since(&mut out, 3, TOKEN, Some(0));
    let envelope = wire::Fields::parse(&out[4..]).unwrap();
    let sync = envelope.message(59).unwrap().unwrap();
    assert_eq!(sync.num(1), Some(3));
    assert_eq!(sync.num(2), Some(TOKEN));
    assert_eq!(sync.num(3), Some(0));

    out.clear();
    wire::subscribe_since(&mut out, 3, TOKEN, Some(42));
    let envelope = wire::Fields::parse(&out[4..]).unwrap();
    let sync = envelope.message(59).unwrap().unwrap();
    assert_eq!(sync.num(3), Some(42));
}

#[test]
fn resume_replays_missed_deltas_without_snapshot_when_epoch_matches() {
    let cursor = SyncCursor {
        token: TOKEN,
        seq: 5,
        shown: (80, 24),
    };
    let mut machine = PaneStream::resume(PANE, None, cursor);
    let mut out = Vec::new();
    machine.on(In::Welcome { level: 67 }, &mut out).unwrap();
    machine.on(In::Token(TOKEN), &mut out).unwrap();
    // Sent Subscribe with have = 5.
    let mut pos = 0;
    let mut saw_have = None;
    while pos + 4 <= out.len() {
        let len = u32::from_le_bytes(out[pos..pos + 4].try_into().unwrap()) as usize;
        let env = wire::Fields::parse(&out[pos + 4..pos + 4 + len]).unwrap();
        if let Some(sync) = env.message(59).unwrap() {
            saw_have = sync.num(3);
        }
        pos += 4 + len;
    }
    assert_eq!(saw_have, Some(5));
    out.clear();

    // Daemon replays seq 6 and 7 before Synced(replayed=true, floor=7).
    assert_eq!(
        machine.on(output(6, b"hi "), &mut out).unwrap(),
        Event::Bytes(b"hi ")
    );
    assert_eq!(
        machine.on(output(7, b"there"), &mut out).unwrap(),
        Event::Bytes(b"there")
    );
    assert!(!machine.live());
    assert_eq!(
        machine
            .on(
                In::Status {
                    pane: PANE,
                    refused: false,
                    replayed: true,
                    floor: 7,
                    lines: 0,
                    epoch: 0,
                },
                &mut out,
            )
            .unwrap(),
        Event::Replayed
    );
    assert!(machine.live());
    assert_eq!(
        machine.cursor(),
        Some(SyncCursor {
            token: TOKEN,
            seq: 7,
            shown: (80, 24)
        })
    );
    // Subsequent live output flows seamlessly.
    assert_eq!(
        machine.on(output(8, b"!"), &mut out).unwrap(),
        Event::Bytes(b"!")
    );
}

#[test]
fn resume_falls_back_to_snapshot_when_daemon_epoch_changes_or_evicts_replay() {
    let cursor = SyncCursor {
        token: TOKEN,
        seq: 5,
        shown: (80, 24),
    };
    // Different daemon epoch -> omits have and expects a fresh snapshot.
    let mut machine = PaneStream::resume(PANE, None, cursor);
    let mut out = Vec::new();
    machine.on(In::Welcome { level: 67 }, &mut out).unwrap();
    machine.on(In::Token(TOKEN + 1), &mut out).unwrap();
    let mut pos = 0;
    let mut saw_have = Some(999);
    while pos + 4 <= out.len() {
        let len = u32::from_le_bytes(out[pos..pos + 4].try_into().unwrap()) as usize;
        let env = wire::Fields::parse(&out[pos + 4..pos + 4 + len]).unwrap();
        if let Some(sync) = env.message(59).unwrap() {
            saw_have = sync.num(3);
        }
        pos += 4 + len;
    }
    assert_eq!(saw_have, None);

    // Same daemon epoch, but daemon evicted history and sends Snapshot + Status(replayed=false).
    let mut machine = PaneStream::resume(PANE, None, cursor);
    out.clear();
    machine.on(In::Welcome { level: 67 }, &mut out).unwrap();
    machine.on(In::Token(TOKEN), &mut out).unwrap();
    let body = snapshot_body();
    assert!(matches!(
        machine
            .on(
                In::Snapshot {
                    pane: PANE,
                    body: &body
                },
                &mut out
            )
            .unwrap(),
        Event::Reset(_)
    ));
    assert!(matches!(
        machine
            .on(
                In::Status {
                    pane: PANE,
                    refused: false,
                    replayed: false,
                    floor: 12,
                    lines: 0,
                    epoch: 0,
                },
                &mut out,
            )
            .unwrap(),
        Event::Lines { .. }
    ));
    assert!(machine.live());
    assert_eq!(machine.cursor().map(|c| c.seq), Some(12));
}
