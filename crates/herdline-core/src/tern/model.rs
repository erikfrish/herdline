//! Tern's `--json` documents, as far as Herdline reads them. Every struct is
//! tolerant: unknown fields are ignored and every field but a record's id has
//! a default, so a newer Tern that adds or drops a field changes nothing here.
//! Shapes follow Tern 0.9.36 (see `fixtures/`, recorded from a sandboxed daemon).

use serde::{Deserialize, Deserializer};
use serde_json::Value;

/// Tern's ids are numbers (`u64`, tab and block ids are `n<<32|k`); Herdline
/// keeps them as text so a different Tern that writes strings still parses.
#[derive(Debug, Clone, PartialEq, Eq, Hash, Default)]
pub struct Id(pub String);

impl<'de> Deserialize<'de> for Id {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        #[derive(Deserialize)]
        #[serde(untagged)]
        enum Raw {
            Number(u64),
            Text(String),
        }
        Ok(Self(match Raw::deserialize(deserializer)? {
            Raw::Number(number) => number.to_string(),
            Raw::Text(text) => text,
        }))
    }
}

/// One block (pane) of a tab, as `tern ls` lists it.
#[derive(Debug, Clone, Deserialize)]
pub struct Block {
    pub id: Id,
    #[serde(default)]
    pub title: Option<String>,
    #[serde(default)]
    pub cwd: Option<String>,
    #[serde(default)]
    pub program: Option<String>,
    #[serde(default)]
    pub command: Option<String>,
    #[serde(default)]
    pub cols: u16,
    #[serde(default)]
    pub rows: u16,
    /// The exit status of a program that ended; `null` while it runs.
    #[serde(default)]
    pub exited: Option<i64>,
    #[serde(default)]
    pub keep_open: bool,
    /// True while Tern has put this idle pane to sleep (`tern hibernate`); wakes on input or `tern wake`.
    #[serde(default)]
    pub hibernated: bool,
    #[serde(default)]
    pub focused: bool,
    /// False for non-terminal Tern blocks (browser, git, sqlite, file, workplane).
    #[serde(default = "default_true")]
    pub live: bool,
}

fn default_true() -> bool {
    true
}

/// True when `block` is a hibernated Tern pane whose saved command runs `omp`.
pub fn is_hibernated_omp(block: &Block) -> bool {
    if !block.hibernated || block.exited.is_some() {
        return false;
    }
    let Some(cmd) = block.command.as_deref() else {
        return false;
    };
    let first = cmd.split_whitespace().next().unwrap_or_default();
    first.rsplit('/').next() == Some("omp")
}

/// The `--resume=<path>` (or `--resume <path>`) session file of a hibernated OMP pane.
pub fn hibernated_omp_file(block: &Block) -> Option<&str> {
    if !is_hibernated_omp(block) {
        return None;
    }
    let cmd = block.command.as_deref()?;
    let mut tokens = cmd.split_whitespace();
    while let Some(tok) = tokens.next() {
        if let Some(rest) = tok.strip_prefix("--resume=") {
            let trimmed = rest.trim_matches(|c| c == '\'' || c == '"');
            if trimmed.starts_with('/') && trimmed.ends_with(".jsonl") {
                return Some(trimmed);
            }
        } else if tok == "--resume"
            && let Some(next) = tokens.next()
        {
            let trimmed = next.trim_matches(|c| c == '\'' || c == '"');
            if trimmed.starts_with('/') && trimmed.ends_with(".jsonl") {
                return Some(trimmed);
            }
        }
    }
    None
}

#[derive(Debug, Clone, Deserialize)]
pub struct Tab {
    pub id: Id,
    #[serde(default)]
    pub number: usize,
    /// `null` until the tab is renamed.
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub shown: bool,
    #[serde(default)]
    pub zoomed: bool,
    #[serde(default)]
    pub blocks: Vec<Block>,
    /// The layout tree, see [`layout`]; kept raw so an unknown node shape
    /// costs only the layout, never the tab.
    #[serde(default)]
    pub splits: Value,
}

#[derive(Debug, Clone, Deserialize)]
pub struct Session {
    pub id: Id,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub shown: bool,
    #[serde(default)]
    pub tabs: Vec<Tab>,
}

/// What `tern inspect --json` adds to `ls`: one record per pane.
#[derive(Debug, Clone, Deserialize)]
pub struct PaneInfo {
    pub pane: Id,
    #[serde(default)]
    pub program: Option<String>,
    #[serde(default)]
    pub cwd: Option<String>,
    #[serde(default)]
    pub cols: u16,
    #[serde(default)]
    pub rows: u16,
    #[serde(default)]
    pub exited: Option<i64>,
    #[serde(default)]
    pub title: Option<String>,
    /// The omp session file of the omp running here, reported before omp
    /// has created it.
    #[serde(default)]
    pub omp_session_file: Option<String>,
    /// Milliseconds since the pane last printed.
    #[serde(default)]
    pub quiet_ms: Option<u64>,
    /// The pane's program says it is working (OSC 7501), not "printed lately".
    #[serde(default)]
    pub working: bool,
    /// True while the daemon has hibernated this pane's program.
    #[serde(default)]
    pub hibernated: bool,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct Inspect {
    #[serde(default)]
    pub sessions: Vec<Session>,
    #[serde(default)]
    pub panes: Vec<PaneInfo>,
}

/// A process of `tern process --json`.
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
pub struct Process {
    #[serde(default)]
    pub pid: u64,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub argv: Vec<String>,
    #[serde(default)]
    pub cwd: Option<String>,
    /// How the process draws its UI, read from its environment beside the
    /// report; `None` where the host could not read it.
    #[serde(skip)]
    pub screen: Option<Screen>,
}

/// How an omp in a Tern pane draws: as Tern surfaces over APC (`native`, no
/// grid for the phone to show), or on the pane's grid (the classic TUI).
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Screen {
    pub native: bool,
    /// Its own `PI_TUI_NATIVE`, which a restart types again so it keeps its mode.
    pub choice: Option<String>,
}

/// The environment variables [`Screen::of`] reads.
pub const SCREEN_ENV: &[&str] = &[
    "TERM_PROGRAM",
    "PI_TUI_NATIVE",
    "TMUX",
    "STY",
    "ZELLIJ",
    "HERDR_ENV",
    "HERDR_PANE_ID",
    "HERDR_TAB_ID",
    "HERDR_WORKSPACE_ID",
    "CMUX_WORKSPACE_ID",
    "CMUX_SURFACE_ID",
    "CMUX_REMOTE_TRANSPORT",
    "WMUX",
    "WMUX_SURFACE_ID",
    "DEVENV_RELOAD_FILE",
];

impl Screen {
    /// What omp decides from `env` (`NAME=value` lines) before it offers Tern
    /// its surfaces: `PI_TUI_NATIVE=0` keeps the grid; tmux swallows APC; `=1`
    /// forces surfaces; otherwise a Tern pane (`TERM_PROGRAM=tern`) not inside
    /// another multiplexer's session, nor devenv's reloading shell, gets them.
    pub fn of(env: &str) -> Self {
        let get = |name: &str| {
            env.lines()
                .filter_map(|line| line.split_once('='))
                .find(|(key, _)| *key == name)
                .map(|(_, value)| value)
                .filter(|value| !value.is_empty())
        };
        let choice = get("PI_TUI_NATIVE");
        let native = match choice {
            Some("0") => false,
            _ if get("TMUX").is_some() => false,
            Some("1") => true,
            _ => {
                get("TERM_PROGRAM").is_some_and(|program| program.eq_ignore_ascii_case("tern"))
                    && get("HERDR_ENV") != Some("1")
                    && SCREEN_ENV[3..]
                        .iter()
                        .filter(|name| **name != "HERDR_ENV")
                        .all(|name| get(name).is_none())
            }
        };
        Self {
            native,
            choice: choice.map(str::to_owned),
        }
    }
}

/// `tern process BLOCK --json`; both are `null` for an exited pane.
#[derive(Debug, Deserialize)]
pub struct ProcessReport {
    /// The pane's own program, the shell a program is typed into.
    #[serde(default)]
    pub child: Option<Process>,
    #[serde(default)]
    pub foreground: Option<Process>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Axis {
    /// Side by side.
    Row,
    /// Stacked.
    Column,
}

/// A tab's layout tree.
#[derive(Debug, Clone, PartialEq)]
pub enum Node {
    Leaf(String),
    Split {
        axis: Axis,
        /// The share of the first child, `0..1`.
        ratio: f64,
        a: Box<Node>,
        b: Box<Node>,
    },
}

const MAX_DEPTH: usize = 64;

/// `{"Leaf": id}` or `{"Split": {"axis": "Row"|"Column", "ratio": f, "a": …, "b": …}}`;
/// `None` for any other shape.
pub fn layout(value: &Value) -> Option<Node> {
    node(value, 0)
}

fn node(value: &Value, depth: usize) -> Option<Node> {
    if depth > MAX_DEPTH {
        return None;
    }
    if let Some(leaf) = value.get("Leaf") {
        let Id(id) = serde_json::from_value(leaf.clone()).ok()?;
        return Some(Node::Leaf(id));
    }
    let split = value.get("Split")?;
    let axis = match split.get("axis").and_then(Value::as_str) {
        Some("Column") => Axis::Column,
        _ => Axis::Row,
    };
    let ratio = split
        .get("ratio")
        .and_then(Value::as_f64)
        .filter(|ratio| ratio.is_finite() && *ratio > 0.0 && *ratio < 1.0)
        .unwrap_or(0.5);
    Some(Node::Split {
        axis,
        ratio,
        a: Box::new(node(split.get("a")?, depth + 1)?),
        b: Box::new(node(split.get("b")?, depth + 1)?),
    })
}

/// The `(major, minor, patch)` in `tern --version` output (`tern 0.9.36 (7123a24)`).
pub fn version(text: &str) -> Option<(u32, u32, u32)> {
    let word = text
        .split_whitespace()
        .find(|word| word.starts_with(|c: char| c.is_ascii_digit()) && word.contains('.'))?;
    let mut parts = word.split('.').map(|part| {
        part.chars()
            .take_while(char::is_ascii_digit)
            .collect::<String>()
            .parse::<u32>()
            .ok()
    });
    Some((
        parts.next()??,
        parts.next()??,
        parts.next().flatten().unwrap_or(0),
    ))
}

/// The kind of one `tern events` line, `None` for text that is no event
/// (the CLI's own `the session daemon stopped`).
pub fn event_kind(line: &str) -> Option<String> {
    let value: Value = serde_json::from_str(line).ok()?;
    value.get("event")?.as_str().map(str::to_owned)
}
