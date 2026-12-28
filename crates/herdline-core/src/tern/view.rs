//! The shell view of a Tern daemon as the phone sees it: the same JSON the
//! other backends publish (`crate::view`, `herdr_core::view`), so the app's
//! mapper reads it unchanged. Tern session → workspace, tab → tab,
//! block → pane. Focus and zoom are the phone's own.
//!
//! Beyond the shared fields, each tab carries its `layout` tree and each
//! pane a `tern` object (see [`Extra`]); readers that do not know them skip them.

use super::model::{self, Axis, Inspect, Node, PaneInfo, Process};
use crate::{agent::Agent, herdr_core::view as shared, render::Rect};
use serde::Serialize;
use std::collections::{HashMap, HashSet};

/// The phone's own focus, never written to Tern.
#[derive(Debug, Default, Clone)]
pub struct Focus {
    pub space: Option<String>,
    /// Active tab by space.
    pub tabs: HashMap<String, String>,
    /// Focused pane by tab.
    pub panes: HashMap<String, String>,
    /// Zoomed pane by tab.
    pub zoomed: HashMap<String, String>,
}

/// Why Chat cannot read a pane: it runs no omp, or the host did not confirm the
/// session file omp reports (outside omp's roots, or a header naming another session).
pub const CHAT_OFF: &str = "identity_unknown";
/// Output within this long counts as recent activity.
const ACTIVE_MS: u64 = 3000;

#[derive(Debug, Serialize, PartialEq)]
pub struct View {
    pub revision: u64,
    pub boot: String,
    pub focused_workspace: Option<String>,
    pub focused_tab: Option<String>,
    pub focused_pane: Option<String>,
    pub update_available: Option<String>,
    pub workspaces: Vec<Workspace>,
    pub tabs: Vec<Tab>,
    pub panes: Vec<Pane>,
    pub agents: Vec<AgentRow>,
}

#[derive(Debug, Serialize, PartialEq)]
pub struct Workspace {
    pub id: String,
    pub number: usize,
    pub label: String,
    pub branch: Option<String>,
    pub ahead: Option<usize>,
    pub behind: Option<usize>,
    pub worktree: Option<String>,
    pub linked_worktree: bool,
    pub active_tab: String,
    pub focused: bool,
    pub status: &'static str,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub color: Option<String>,
}

#[derive(Debug, Serialize, PartialEq)]
pub struct Tab {
    pub id: String,
    pub workspace: String,
    pub number: usize,
    pub label: String,
    pub zoomed: bool,
    pub focused: bool,
    pub status: &'static str,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub color: Option<String>,
    /// The tab's split tree: `{"leaf": pane}` or
    /// `{"split": {"axis": "row"|"column", "ratio": f, "a": …, "b": …}}`;
    /// `null` when Tern's tree was not understood.
    pub layout: Option<Layout>,
}

#[derive(Debug, Serialize, PartialEq)]
#[serde(rename_all = "snake_case")]
pub enum Layout {
    Leaf(String),
    Split {
        axis: &'static str,
        ratio: f64,
        a: Box<Layout>,
        b: Box<Layout>,
    },
}

impl From<&Node> for Layout {
    fn from(node: &Node) -> Self {
        match node {
            Node::Leaf(id) => Self::Leaf(id.clone()),
            Node::Split { axis, ratio, a, b } => Self::Split {
                axis: match axis {
                    Axis::Row => "row",
                    Axis::Column => "column",
                },
                ratio: *ratio,
                a: Box::new(Self::from(&**a)),
                b: Box::new(Self::from(&**b)),
            },
        }
    }
}

/// What only Tern says about a pane.
#[derive(Debug, Serialize, PartialEq)]
pub struct Extra {
    /// The program Tern started in the pane.
    pub program: Option<String>,
    /// The exit status once it ended.
    pub exited: Option<i64>,
    pub keep_open: bool,
    pub cols: u16,
    pub rows: u16,
    /// Its output was recent (within three seconds).
    pub active: bool,
    /// omp's session file, only once it exists on the host.
    pub omp_session_file: Option<String>,
}

#[derive(Debug, Serialize, PartialEq)]
pub struct Pane {
    pub id: String,
    pub workspace: String,
    pub tab: String,
    pub label: Option<String>,
    pub cwd: Option<String>,
    pub focused: bool,
    pub kind: &'static str,
    pub chat: Option<&'static str>,
    pub chat_pending: bool,
    pub unsupported: Option<&'static str>,
    pub interactive: bool,
    pub tern: Extra,
}

#[derive(Debug, Serialize, PartialEq)]
pub struct AgentRow {
    pub pane: String,
    pub workspace: String,
    pub tab: String,
    pub name: Option<String>,
    pub agent: Option<String>,
    pub title: Option<String>,
    pub status: &'static str,
    pub state_seq: Option<u64>,
    pub focused: bool,
}

/// What the pump knows besides the daemon's own listing.
pub struct Input<'a> {
    pub inspect: &'a Inspect,
    /// The foreground process of each pane the host was asked about.
    pub foreground: &'a HashMap<String, Option<Process>>,
    /// omp session files the host confirmed for Chat: written with their id, or not yet.
    pub omp_files: &'a HashSet<String>,
    /// The poll at which each pane's status last changed.
    pub seqs: &'a HashMap<String, u64>,
    /// Panes whose agent finished a turn the phone has not looked at yet.
    pub finished: &'a HashSet<String>,
    /// Panes Chat reads (a confirmed omp instance).
    pub chat: &'a HashSet<String>,
    pub focus: &'a Focus,
    pub boot: &'a str,
}

/// omp marks a run that waits on the user in its title: `π ! label`.
fn attention(title: Option<&str>) -> bool {
    title.is_some_and(|title| title == "\u{3c0} !" || title.starts_with("\u{3c0} ! "))
}

/// A pane's status word: `None` for an ended program, which has none.
/// `working` is Tern's (the program reports it over OSC 7501); omp's own
/// words refine it: its title says `blocked`, and a turn that ended while
/// the phone was away is `done`.
pub fn status(
    info: Option<&PaneInfo>,
    exited: Option<i64>,
    finished: bool,
) -> Option<&'static str> {
    if exited.is_some() {
        return None;
    }
    Some(if info.is_some_and(|info| info.working) {
        if attention(info.and_then(|info| info.title.as_deref())) {
            "blocked"
        } else {
            "working"
        }
    } else if finished {
        "done"
    } else {
        "idle"
    })
}

/// Why `exited` ended the pane, in words for a label.
fn ended(command: Option<&str>, program: Option<&str>, status: i64) -> String {
    let what = command
        .filter(|command| !command.is_empty())
        .or(program)
        .unwrap_or("program");
    format!("{what} · exit {status}")
}

fn file_name(path: &str) -> &str {
    path.rsplit('/').next().unwrap_or(path)
}

/// Whether `process` is an omp drawing its UI as Tern surfaces: Chat is all
/// the phone can show of it, as of herdr-core's omp-native panel (`mod`).
pub fn native(process: &Process) -> bool {
    file_name(&process.name) == Agent::Omp.name()
        && process.screen.as_ref().is_some_and(|screen| screen.native)
}

/// The agent a pane runs: the foreground program when Herdline knows it as
/// one, omp when Tern reports an omp session file, else a program that
/// reports its work (`working`) under its own name.
fn agent_of(
    info: Option<&PaneInfo>,
    foreground: Option<&Process>,
    omp_reported: bool,
) -> Option<String> {
    let named = foreground
        .and_then(|process| Agent::parse_ignore_case(file_name(&process.name)))
        .map(|agent| agent.name().to_owned());
    named
        .or_else(|| omp_reported.then(|| Agent::Omp.name().to_owned()))
        .or_else(|| {
            info.filter(|info| info.working).and_then(|info| {
                foreground
                    .map(|process| file_name(&process.name).to_owned())
                    .or_else(|| info.program.as_deref().map(|p| file_name(p).to_owned()))
            })
        })
}

pub fn build(input: &Input<'_>, revision: u64) -> View {
    let Input {
        inspect,
        foreground,
        omp_files,
        seqs,
        finished,
        chat,
        focus,
        boot,
    } = input;
    let info: HashMap<&str, &PaneInfo> = inspect
        .panes
        .iter()
        .map(|pane| (pane.pane.0.as_str(), pane))
        .collect();
    let focused_space = focus
        .space
        .as_deref()
        .filter(|id| inspect.sessions.iter().any(|s| s.id.0 == *id))
        .or_else(|| {
            inspect
                .sessions
                .iter()
                .find(|session| session.shown)
                .or_else(|| inspect.sessions.first())
                .map(|session| session.id.0.as_str())
        })
        .map(str::to_owned);
    let mut view = View {
        revision,
        boot: (*boot).to_owned(),
        focused_workspace: focused_space.clone(),
        focused_tab: None,
        focused_pane: None,
        update_available: None,
        workspaces: Vec::new(),
        tabs: Vec::new(),
        panes: Vec::new(),
        agents: Vec::new(),
    };
    for (s, session) in inspect.sessions.iter().enumerate() {
        let space = session.id.0.as_str();
        let active = active_tab(session, focus);
        let mut space_statuses = Vec::new();
        for tab in &session.tabs {
            let tab_id = tab.id.0.as_str();
            let focused_tab = Some(space) == focused_space.as_deref() && Some(tab_id) == active;
            let tree = model::layout(&tab.splits);
            let on_screen = focused_pane_of(tab, focus);
            let mut tab_statuses = Vec::new();
            for block in &tab.blocks {
                let id = block.id.0.as_str();
                let pane_info = info.get(id).copied();
                let exited = pane_info.and_then(|info| info.exited).or(block.exited);
                let process = foreground.get(id).and_then(Option::as_ref);
                let hibernated_omp = model::is_hibernated_omp(block);
                let omp_file = pane_info
                    .and_then(|info| info.omp_session_file.as_deref())
                    .or_else(|| model::hibernated_omp_file(block))
                    .filter(|file| omp_files.contains(*file));
                let word = status(pane_info, exited, finished.contains(id));
                let focused = focused_tab && on_screen.as_deref() == Some(id);
                if focused {
                    view.focused_pane = Some(id.to_owned());
                }
                if let Some(word) = word {
                    tab_statuses.push(word);
                }
                let program = pane_info
                    .and_then(|info| info.program.clone())
                    .or_else(|| block.program.clone());
                let title = pane_info
                    .and_then(|info| info.title.as_deref())
                    .or(block.title.as_deref())
                    .filter(|title| !title.is_empty());
                let label = match exited {
                    Some(code) => Some(ended(
                        block.command.as_deref(),
                        program.as_deref().map(file_name),
                        code,
                    )),
                    None => title.map(str::to_owned),
                };
                let cwd = process
                    .and_then(|process| process.cwd.clone())
                    .or_else(|| pane_info.and_then(|info| info.cwd.clone()))
                    .or_else(|| block.cwd.clone())
                    .filter(|cwd| !cwd.is_empty());
                // A native omp (or a hibernated Tern omp pane, which resumes
                // natively via TSP surfaces) draws nothing on the grid: like
                // herdr-core's mod panel, it hides the Chat/Terminal toggle.
                let hibernated_panel = process.is_none()
                    && (hibernated_omp
                        || pane_info.is_some_and(|info| {
                            info.hibernated && info.omp_session_file.is_some()
                        }));
                let panel = exited.is_none() && (process.is_some_and(native) || hibernated_panel);
                view.panes.push(Pane {
                    id: id.to_owned(),
                    workspace: space.to_owned(),
                    tab: tab_id.to_owned(),
                    label,
                    cwd,
                    focused,
                    kind: if panel || !block.live {
                        "mod"
                    } else {
                        "terminal"
                    },
                    chat: (!chat.contains(id)).then_some(CHAT_OFF),
                    chat_pending: false,
                    unsupported: if panel || !block.live {
                        Some("mod_panel")
                    } else {
                        exited.map(|_| "terminal_finished")
                    },
                    interactive: exited.is_none() && !panel && block.live,
                    tern: Extra {
                        program,
                        exited,
                        keep_open: block.keep_open,
                        cols: pane_info.map_or(block.cols, |info| info.cols),
                        rows: pane_info.map_or(block.rows, |info| info.rows),
                        active: pane_info
                            .and_then(|info| info.quiet_ms)
                            .is_some_and(|quiet| quiet < ACTIVE_MS),
                        omp_session_file: omp_file.map(str::to_owned),
                    },
                });
                if let (Some(word), Some(agent)) = (
                    word,
                    agent_of(pane_info, process, omp_file.is_some() || hibernated_omp),
                ) {
                    view.agents.push(AgentRow {
                        pane: id.to_owned(),
                        workspace: space.to_owned(),
                        tab: tab_id.to_owned(),
                        name: None,
                        agent: Some(agent),
                        title: title.map(str::to_owned),
                        status: word,
                        state_seq: seqs.get(id).copied(),
                        focused,
                    });
                }
            }
            let zoomed = (tab.zoomed || focus.zoomed.contains_key(tab_id)) && on_screen.is_some();
            view.tabs.push(Tab {
                id: tab_id.to_owned(),
                workspace: space.to_owned(),
                number: tab.number.max(1),
                label: tab.name.clone().unwrap_or_default(),
                zoomed,
                focused: focused_tab,
                status: shared::aggregate(tab_statuses.iter().copied()),
                color: None,
                layout: tree.as_ref().map(Layout::from),
            });
            if focused_tab {
                view.focused_tab = Some(tab_id.to_owned());
            }
            space_statuses.extend(tab_statuses);
        }
        view.workspaces.push(Workspace {
            id: space.to_owned(),
            number: s + 1,
            label: if session.name.is_empty() {
                format!("session {}", s + 1)
            } else {
                session.name.clone()
            },
            branch: None,
            ahead: None,
            behind: None,
            worktree: None,
            linked_worktree: false,
            active_tab: active.unwrap_or_default().to_owned(),
            focused: Some(space) == focused_space.as_deref(),
            status: shared::aggregate(space_statuses.iter().copied()),
            color: None,
        });
    }
    view
}

/// The tab `session` shows: this phone's choice while it exists, else Tern's.
fn active_tab<'a>(session: &'a model::Session, focus: &'a Focus) -> Option<&'a str> {
    focus
        .tabs
        .get(&session.id.0)
        .and_then(|tab| session.tabs.iter().find(|t| t.id.0 == *tab))
        .or_else(|| session.tabs.iter().find(|tab| tab.shown))
        .or_else(|| session.tabs.first())
        .map(|tab| tab.id.0.as_str())
}

/// The pane `tab` focuses: this phone's choice, else Tern's, else the first.
pub fn focused_pane_of(tab: &model::Tab, focus: &Focus) -> Option<String> {
    let has = |id: &str| tab.blocks.iter().any(|block| block.id.0 == id);
    focus
        .panes
        .get(&tab.id.0)
        .filter(|id| has(id))
        .cloned()
        .or_else(|| {
            tab.blocks
                .iter()
                .find(|block| block.focused)
                .or_else(|| tab.blocks.first())
                .map(|block| block.id.0.clone())
        })
}

/// The active tab of the focused space, as the pump needs it to place panes.
pub fn focused_tab<'a>(inspect: &'a Inspect, focus: &Focus) -> Option<&'a model::Tab> {
    let session = focus
        .space
        .as_deref()
        .and_then(|id| inspect.sessions.iter().find(|s| s.id.0 == id))
        .or_else(|| inspect.sessions.iter().find(|s| s.shown))
        .or_else(|| inspect.sessions.first())?;
    let id = active_tab(session, focus)?;
    session.tabs.iter().find(|tab| tab.id.0 == id)
}

/// What `tab` shows in `area`: its focused pane alone, drawn from the
/// area's top-left at the pane's own width. The phone shows one pane at a
/// time (the others are one tap away); composing the split tree into a
/// phone-sized grid would clip each neighbour mid-line and leave their
/// fragments beside the pane being read. A zoomed pane is the focused one.
pub fn place(tab: &model::Tab, focus: &Focus, area: Rect) -> Vec<(String, Rect)> {
    focus
        .zoomed
        .get(&tab.id.0)
        .filter(|id| tab.blocks.iter().any(|block| block.id.0 == **id))
        .cloned()
        .or_else(|| focused_pane_of(tab, focus))
        .map(|id| vec![(id, area)])
        .unwrap_or_default()
}
