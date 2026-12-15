//! The shell view of a herdr-app document as the phone sees it: the same
//! JSON the Herdr backend publishes (`crate::view`), plus per-pane `kind`,
//! `chat`, `unsupported` and `interactive`. Focus and zoom are this
//! phone's own; the document carries neither.

use serde::Serialize;
use std::borrow::Cow;

/// `title` without the spinner frames agents animate in it while they work (Braille dots, the
/// star and circle spinners): every title the phone shows drops them (Kotlin `readableTitle`),
/// and with them gone a working agent's title no longer changes the view many times a second,
/// so an idle screen draws no frames for it.
pub fn still_title(title: &str) -> Cow<'_, str> {
    if title.chars().any(spinner) {
        Cow::Owned(title.chars().filter(|&c| !spinner(c)).collect())
    } else {
        Cow::Borrowed(title)
    }
}

/// The spinner frames `readableTitle` drops (`ReadableTitle.kt` BRAILLE and SPINNERS).
fn spinner(c: char) -> bool {
    matches!(
        u32::from(c),
        0x2800..=0x28FF
            | 0x2722
            | 0x2733
            | 0x2736
            | 0x273B
            | 0x273D
            | 0x25D0..=0x25D3
            | 0x25F4..=0x25F7
    )
}

#[derive(Debug, Serialize)]
pub struct ShellView<'a> {
    pub revision: u64,
    pub boot: &'a str,
    pub focused_workspace: Option<&'a str>,
    pub focused_tab: Option<&'a str>,
    pub focused_pane: Option<&'a str>,
    pub update_available: Option<&'a str>,
    pub workspaces: Vec<Workspace<'a>>,
    pub tabs: Vec<Tab<'a>>,
    pub panes: Vec<Pane<'a>>,
    pub agents: Vec<Agent<'a>>,
}

#[derive(Debug, Serialize)]
pub struct Workspace<'a> {
    pub id: &'a str,
    pub number: usize,
    pub label: &'a str,
    pub branch: Option<&'a str>,
    pub ahead: Option<usize>,
    pub behind: Option<usize>,
    pub worktree: Option<&'a str>,
    pub linked_worktree: bool,
    pub active_tab: &'a str,
    pub focused: bool,
    pub status: &'static str,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub color: Option<&'a str>,
}

#[derive(Debug, Serialize)]
pub struct Tab<'a> {
    pub id: &'a str,
    pub workspace: &'a str,
    pub number: usize,
    pub label: &'a str,
    pub zoomed: bool,
    pub focused: bool,
    pub status: &'static str,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub color: Option<&'a str>,
}

#[derive(Debug, Serialize)]
pub struct Pane<'a> {
    pub id: &'a str,
    pub workspace: &'a str,
    pub tab: &'a str,
    pub label: Option<&'a str>,
    pub cwd: Option<&'a str>,
    pub focused: bool,
    /// `terminal`, or `mod` for content the phone cannot draw.
    pub kind: &'static str,
    /// `null` when Chat may read and send to the pane's agent, else why not.
    pub chat: Option<&'static str>,
    /// A hookless OMP's pid where the core's restart would take it as it
    /// stands (OMP by its command line, idle or done, started from a shell):
    /// the process a Restart with Chat offer is for; `null` where none is.
    pub restartable: Option<u64>,
    /// A claim is being checked for this pane; its Chat capability is not decided yet.
    pub chat_pending: bool,
    /// Why the pane has no running terminal ([`unsupported`]); `null` for one.
    pub unsupported: Option<&'static str>,
    /// The phone holds an interactive stream: it owns the terminal's size.
    pub interactive: bool,
}

#[derive(Debug, Serialize)]
pub struct Agent<'a> {
    pub pane: &'a str,
    pub workspace: &'a str,
    pub tab: &'a str,
    pub name: Option<&'a str>,
    pub agent: Option<&'a str>,
    pub title: Option<Cow<'a, str>>,
    pub status: &'static str,
    pub state_seq: Option<u64>,
    pub focused: bool,
}

/// Why an omp-native block shows nothing: no host runs its OMP any more.
pub const NATIVE_ENDED: &str = "native_ended";

/// Why a pane of `kind` whose terminal `record` the pump holds has no
/// running terminal, or `None` when its program runs. A record missing
/// is `terminal_lost`. A `finished` record ended for good. A `live` one
/// with no pid waits for the core to start or restart its kept program.
/// A mod panel is always one the phone cannot draw; an omp-native one
/// (`native`) without its host's record has nothing running it any more.
pub fn unsupported(
    kind: &str,
    native: bool,
    record: Option<&serde_json::Value>,
) -> Option<&'static str> {
    if kind == "mod" {
        return Some(if native && record.is_none() {
            NATIVE_ENDED
        } else {
            "mod_panel"
        });
    }
    let Some(record) = record else {
        return Some("terminal_lost");
    };
    if record["state"] != "live" {
        Some("terminal_finished")
    } else if record["pid"].as_u64().is_none() {
        Some("terminal_starting")
    } else {
        None
    }
}

/// The core's OSC 7501 root state in the view's words; `error` has no word
/// there and reads as unknown, never as idle.
pub fn status(state: Option<&str>) -> &'static str {
    match state {
        Some("idle") => "idle",
        Some("working") => "working",
        Some("blocked") => "blocked",
        Some("done") => "done",
        _ => "unknown",
    }
}

/// The status a workspace or tab shows for its panes: the most urgent.
pub fn aggregate<'a>(statuses: impl IntoIterator<Item = &'a str>) -> &'static str {
    let rank = |status: &str| match status {
        "blocked" => 4,
        "working" => 3,
        "done" => 2,
        "idle" => 1,
        _ => 0,
    };
    let best = statuses
        .into_iter()
        .max_by_key(|s| rank(s))
        .unwrap_or("unknown");
    status(Some(best))
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests;

#[cfg(test)]
mod color_tests {
    use super::Workspace;

    fn space(color: Option<&str>) -> String {
        serde_json::to_string(&Workspace {
            id: "w",
            number: 1,
            label: "l",
            branch: None,
            ahead: None,
            behind: None,
            worktree: None,
            linked_worktree: false,
            active_tab: "t",
            focused: false,
            status: "idle",
            color,
        })
        .unwrap_or_default()
    }

    #[test]
    fn workspace_color_is_serialized_only_when_set() {
        assert!(space(Some("blue")).contains(r#""color":"blue""#));
        assert!(!space(None).contains("color"));
    }
}
