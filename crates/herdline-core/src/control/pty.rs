//! X1: Stop a working agent through its own terminal, with one key.
//!
//! No blind Ctrl-C or Esc. A key goes only where a pinned source names it
//! as that runtime's cancel while it works, or where the runtime's own
//! frame shows its hint for it right now (Herdr's detection manifests name
//! those hints). The frame is the one on the surface at the tap, or, for a
//! pane off it, Herdr's own `pane.read` of that pane's visible screen; the
//! instance is fenced by the caller before and checked again after. A pane
//! off the surface gets its key from Herdr's `pane.send_keys` for that
//! pane, never from the client's surface input.
//!
//! The key is pressed at most once. It is never a receipt: Stop counts as
//! done only when Herdr's status leaves working **and** the same session's
//! history records the stop (an assistant message ended `aborted`). A
//! runtime whose history this core cannot read for a stop is answered as
//! unconfirmed, never as stopped.

use crate::agent::Agent;
use crate::composer::{
    Editor, Registry, Surface, claude_blocker, claude_editor, lit_pane_rows, omp_editor, pane_rows,
    pi_editor,
};
use crate::ssh::Exec;
use crate::transcript::Entry;
use crate::util::{find_herdr_or_exit, sh};
use herdr_client::{protocol::AgentStatus, shell_quote};
use serde::Serialize;
use std::time::Duration;

/// One short host command: the CLI's own request to the local server.
const SCREEN_WAIT: Duration = Duration::from_secs(10);

/// How far up from the pane's last drawn row a hint may stand: Herdr's
/// claude working rule reads `bottom_non_empty_lines(12)`.
const HINT_ROWS: usize = 12;

/// The one key a stop presses.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Key {
    Esc,
}

/// Why no key is pressed. The codes are stable: Kotlin names them.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Refusal {
    BootChanged,
    PaneMissing,
    /// Herdr names another program in the pane than the instance's.
    AgentChanged,
    PopupOpen,
    /// Only a working agent is stopped; idle, blocked or done is not.
    NotWorking,
    /// The pane is not on the surface: its frame cannot be read at the tap.
    NotVisible,
    /// The pane is scrolled back: the frame is not the live bottom.
    Scrolled,
    /// No pinned key for this runtime, and its frame shows no stop hint.
    NoStopKey,
    /// The runtime's own box is not on screen as it is while it works (a
    /// dialog, list or panel takes the key first).
    ScreenNotStoppable,
    /// A delivery or steer to this pane is unsettled.
    Unsettled,
    /// The pane is off the surface and Herdr's own read of its screen
    /// failed or could not be read as one.
    ScreenUnread,
    /// The pane is off the surface and Herdr answered the key for that
    /// pane with an error (or no Herdr CLI was found): nothing went.
    KeyUnsent,
}

#[derive(Clone, Copy)]
enum Rule {
    /// Esc while it works, pinned in its source; its own empty box must be
    /// on screen, so no panel, dialog or typed text takes the key first.
    Pinned(fn(&[String]) -> bool),
    /// Esc only while its frame shows the runtime's own working hint.
    Hint(fn(&[String]) -> bool),
}

fn rule(agent: Agent) -> Option<Rule> {
    match agent {
        // omp 18.18.8 input-controller.ts:526-640 `editor.onEscape`: panels,
        // maintenance, loop and a focused subagent take Esc first; only then
        // does it abort the turn, ended `stopReason: "aborted"`.
        Agent::Omp => Some(Rule::Pinned(|rows| omp_editor(rows) == Ok(Editor::Empty))),
        // pi interactive-mode.js:2523-2526: Esc while streaming aborts.
        Agent::Pi => Some(Rule::Pinned(|rows| pi_editor(rows) == Ok(Editor::Empty))),
        // Herdr manifests/claude.toml:20-23 `live_turn_working`: its mode
        // row directly under Claude's own empty prompt box, which a dialog
        // replaces, and no other row a dialog draws.
        Agent::Claude => Some(Rule::Hint(|rows| {
            footer_rows(rows).any(|at| {
                claude_hint(&rows[at])
                    && claude_editor(&rows[..at]) == Ok(Editor::Empty)
                    && !rows[at + 1..].iter().any(|row| claude_blocker(row))
            })
        })),
        // Herdr manifests/codex.toml:112-115: the hint names the key, which
        // the user may remap; only the `(… • esc to interrupt)` timer, as
        // codex draws it while it works, presses Esc.
        Agent::Codex => Some(Rule::Hint(|rows| footer(rows).any(|row| codex_hint(row)))),
        // gemini 0.68.0 (bundle interactiveCli-ZJ2ZELJM.js): Esc cancels the
        // turn while it responds, unless an embedded shell has focus
        // (:28634-28645); the input box passes it on only with no search,
        // suggestion list or shell mode open (:22012-22057); the
        // `(esc to cancel, …)` timer is drawn only while it responds (:23274).
        Agent::Gemini => Some(Rule::Hint(gemini_stoppable)),
        // kimi pins Esc (editor-keyboard.ts:273-290), but this core reads no
        // kimi screen: a btw panel or a compaction would take it unseen.
        _ => None,
    }
}

fn claude_hint(row: &str) -> bool {
    let row = row.trim_start();
    (row.starts_with('⏸') || row.starts_with('⏵'))
        && row.match_indices("esc to interrupt").any(|(at, hint)| {
            row[at + hint.len()..]
                .chars()
                .next()
                .is_none_or(|c| c.is_whitespace() || c == '·')
        })
}

fn codex_hint(row: &str) -> bool {
    let Some(end) = row.find(" • esc to interrupt)") else {
        return false;
    };
    // `(1m 2s • …`: a live timer ending in seconds opens the hint.
    let Some(open) = row[..end].rfind('(') else {
        return false;
    };
    let timer = &row[open + 1..end];
    timer.ends_with('s')
        && timer.split(' ').all(|part| {
            part.len() > 1
                && part[..part.len() - 1].bytes().all(|b| b.is_ascii_digit())
                && part.ends_with(['h', 'm', 's'])
        })
}

/// Gemini's empty input row: its prompt and the default placeholder, which
/// vim and shell mode replace (interactiveCli-ZJ2ZELJM.js:24246).
const GEMINI_EMPTY: &str = " >   Type your message or @path/to/file";

/// Gemini's own empty box is the pane's last one, its working timer stands
/// above it, no shell it may hand Esc to is focusable and no queue waits.
fn gemini_stoppable(rows: &[String]) -> bool {
    // A focused embedded shell always shows `(… to unfocus)` and takes Esc
    // itself (chunk-UWDUE2FI.js:53637-53663). A waiting queue, headed
    // whenever it holds a message (interactiveCli-ZJ2ZELJM.js:23893-23900),
    // is sent as the next turn as soon as the cancel leaves it idle
    // (:32131-32136): that Esc would start a turn, not stop one.
    if rows.iter().any(|row| {
        row.contains(" to unfocus)")
            || row.contains(" to focus)")
            || row.trim() == "Queued (press ↑ to edit):"
    }) {
        return false;
    }
    let border = |row: &str, stroke: char| {
        let row = row.trim_end();
        !row.is_empty() && row.chars().all(|c| c == stroke)
    };
    let Some(bottom) = rows.iter().rposition(|row| border(row, '▀')) else {
        return false;
    };
    let Some(top) = bottom.checked_sub(2) else {
        return false;
    };
    border(&rows[top], '▄')
        && rows[top + 1].trim_end() == GEMINI_EMPTY
        && footer_rows(rows).any(|at| at < top && gemini_hint(&rows[at]))
}

/// `(esc to cancel, 4s)`, or past a minute `(esc to cancel, 1h 2m 3s)`
/// with zero parts left out (chunk-UWDUE2FI.js:51945-51975).
fn gemini_hint(row: &str) -> bool {
    const OPEN: &str = "(esc to cancel, ";
    row.match_indices(OPEN).any(|(at, _)| {
        let rest = &row[at + OPEN.len()..];
        rest.find(')').is_some_and(|end| {
            let timer = &rest[..end];
            !timer.is_empty()
                && timer.split(' ').all(|part| {
                    part.len() > 1
                        && part[..part.len() - 1].bytes().all(|b| b.is_ascii_digit())
                        && part.ends_with(['h', 'm', 's'])
                })
        })
    })
}

/// The key to press for `agent` in `pane_rows`, while Herdr reports
/// `status`; the caller has checked boot, pane, program, popup and scroll.
pub fn decide(agent: Agent, status: Option<AgentStatus>, rows: &[String]) -> Result<Key, Refusal> {
    if status != Some(AgentStatus::Working) {
        return Err(Refusal::NotWorking);
    }
    match rule(agent).ok_or(Refusal::NoStopKey)? {
        Rule::Pinned(own_box) if own_box(rows) => Ok(Key::Esc),
        Rule::Pinned(_) => Err(Refusal::ScreenNotStoppable),
        Rule::Hint(shown) if shown(rows) => Ok(Key::Esc),
        Rule::Hint(_) => Err(Refusal::NoStopKey),
    }
}

/// The key a stop of `agent` in `pane` presses, under the delivery locks.
/// The rows are the pane's on the surface the phone holds now, Herdr's
/// shared view (the tab the desktop shows); for a pane not on it (Chat reads
/// a pane apart from the desktop's tab), `read`, its own visible screen from
/// [`read_screen`]. Neither is `NotVisible`, never pressed blind.
pub fn admit(
    registry: &Registry,
    surface: &Surface<'_>,
    boot: &str,
    pane: &str,
    agent: Agent,
    read: Option<&[String]>,
) -> Result<Key, Refusal> {
    let status = fenced(registry, surface, boot, pane, agent)?;
    // OMP's dim predicted prompt behind an empty box is not a draft.
    let shown = surface.frame.and_then(|frame| {
        if agent == Agent::Omp {
            lit_pane_rows(frame, pane)
        } else {
            pane_rows(frame, pane)
        }
    });
    let rows = shown.as_deref().or(read).ok_or(Refusal::NotVisible)?;
    if surface
        .scroll
        .and_then(|scroll| scroll.get(pane))
        .is_some_and(|scroll| scroll.scrolled)
    {
        return Err(Refusal::Scrolled);
    }
    decide(agent, status, rows)
}

/// [`admit`] on `live`, the program's own live screen as herdr-core reads it
/// from the terminal itself (the bottom of its screen, full width), with the
/// key going to that terminal, never through a client's view. The phone's
/// frame of the pane is not consulted: it may be cut to the phone's width or
/// scrolled back, which hides the box without making Esc unsafe.
pub fn admit_live(
    registry: &Registry,
    surface: &Surface<'_>,
    boot: &str,
    pane: &str,
    agent: Agent,
    live: &[String],
) -> Result<Key, Refusal> {
    let status = fenced(registry, surface, boot, pane, agent)?;
    decide(agent, status, live)
}

/// The checks both admissions share: the same daemon run, the same program
/// in the pane, no popup over it; its Herdr status.
fn fenced(
    registry: &Registry,
    surface: &Surface<'_>,
    boot: &str,
    pane: &str,
    agent: Agent,
) -> Result<Option<AgentStatus>, Refusal> {
    if registry.boot.as_deref() != Some(boot) {
        return Err(Refusal::BootChanged);
    }
    let facts = registry.panes.get(pane).ok_or(Refusal::PaneMissing)?;
    if !facts
        .agent
        .as_deref()
        .is_some_and(|now| now.eq_ignore_ascii_case(agent.name()))
    {
        return Err(Refusal::AgentChanged);
    }
    if surface.popup_open {
        return Err(Refusal::PopupOpen);
    }
    Ok(facts.status)
}

/// Whether `pane` is drawn on Herdr's shared surface the phone holds.
pub fn on_surface(surface: &Surface<'_>, pane: &str) -> bool {
    surface
        .frame
        .is_some_and(|frame| frame.panes.iter().any(|area| area.id == pane))
}

/// Longest screen a read takes: a phone-sized or desktop pane is far less.
const SCREEN_ROOM: usize = 64 * 1024;

/// `pane`'s own visible screen, read from Herdr by `pane.read` (source
/// `visible`, plain text) for exactly that pane, whatever tab it is on.
/// Its `revision` is always 0, so it fences nothing: the caller still checks
/// boot, instance, status, holds and steers. Nothing is focused or resized.
pub fn read_screen(exec: &Exec, session: &str, pane: &str) -> Result<Vec<String>, Refusal> {
    let script = format!(
        r#"exec 2>/dev/null
{find}exec "$herdr" --session {session} pane read {pane} --source visible --format text </dev/null"#,
        find = find_herdr_or_exit(4),
        session = shell_quote(session),
        pane = shell_quote(pane),
    );
    let output = exec
        .run(sh(&script), SCREEN_WAIT, SCREEN_ROOM + 1)
        .map_err(|error| {
            tracing::warn!(%error, "pane screen not read for stop");
            Refusal::ScreenUnread
        })?;
    if output.exit_status != Some(0) {
        return Err(Refusal::ScreenUnread);
    }
    screen_rows(&output.tail).ok_or(Refusal::ScreenUnread)
}

/// How pressing the stop key on a pane off the surface went.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Press {
    Pressed,
    /// Herdr refused it or never got it: no key went.
    Unsent,
    /// The host channel failed or gave no exit status: the key may have gone.
    Unknown,
}

/// The host script pressing `key` in exactly `pane` by Herdr's
/// `pane.send_keys` (`herdr pane send-keys`, key `esc`: Herdr's
/// `parse_key_combo` reads `esc`), whatever tab the pane is on. It never
/// goes through the headless client's surface input.
fn press_script(session: &str, pane: &str, key: Key) -> String {
    let Key::Esc = key;
    format!(
        r#"exec 2>/dev/null
{find}exec "$herdr" --session {session} pane send-keys {pane} esc </dev/null"#,
        find = find_herdr_or_exit(4),
        session = shell_quote(session),
        pane = shell_quote(pane),
    )
}

/// Press `key` once in `pane` off the surface; see [`press_script`].
pub fn press(exec: &Exec, session: &str, pane: &str, key: Key) -> Press {
    let script = press_script(session, pane, key);
    match exec.run(sh(&script), SCREEN_WAIT, 4096) {
        Ok(output) => {
            let pressed = press_outcome(output.exit_status);
            // The phone's own record of the send-keys answer (QA saw no Herdr log line for a press that worked).
            tracing::info!(?pressed, status = ?output.exit_status, "stop key send-keys answered");
            pressed
        }
        Err(error) => {
            tracing::warn!(%error, "stop key not sent to pane");
            Press::Unknown
        }
    }
}

/// The CLI exits 0 once Herdr accepted the key, 1 when Herdr answered an
/// error (`pane_not_found`, `invalid_key`, `pane_send_failed`), 2 on usage
/// and the script 4 with no Herdr: those sent nothing. Anything else is not
/// known.
fn press_outcome(status: Option<u32>) -> Press {
    match status {
        Some(0) => Press::Pressed,
        Some(1 | 2 | 4) => Press::Unsent,
        _ => Press::Unknown,
    }
}

/// The rows of `herdr pane read`'s output (the reply's `read.text`, printed
/// as is): one per line, trailing blanks dropped as the frame's rows are
/// read. Empty, cut at [`SCREEN_ROOM`], or not UTF-8 is no
/// screen.
pub fn screen_rows(text: &[u8]) -> Option<Vec<String>> {
    if text.is_empty() || text.len() > SCREEN_ROOM {
        return None;
    }
    let text = std::str::from_utf8(text).ok()?;
    let text = text.strip_suffix('\n').unwrap_or(text);
    Some(
        text.split('\n')
            .map(|row| row.trim_end().to_owned())
            .collect(),
    )
}

/// The pane's last [`HINT_ROWS`] drawn rows.
fn footer(rows: &[String]) -> impl Iterator<Item = &String> {
    footer_rows(rows).map(|at| &rows[at])
}

/// Where in `rows` the last [`HINT_ROWS`] drawn rows stand.
fn footer_rows(rows: &[String]) -> impl Iterator<Item = usize> + '_ {
    (0..rows.len())
        .rev()
        .filter(|&at| !rows[at].trim().is_empty())
        .take(HINT_ROWS)
}

/// Whether this core reads `agent`'s history for a stop at all.
pub fn confirms(agent: Agent) -> bool {
    agent.path_ref()
}

/// Whether `entries`, appended after the tap, record a stopped turn.
pub fn shows_stop(entries: &[Entry]) -> bool {
    entries.iter().any(|entry| {
        entry.role.as_deref() == Some("assistant")
            && entry.stop_reason.as_deref() == Some("aborted")
    })
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests;
