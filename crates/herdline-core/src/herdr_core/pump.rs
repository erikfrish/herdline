//! The `herdline-core` thread: connects, then owns the link's writer, the
//! document, the terminal records and every libghostty terminal.

use super::docindex::DocIndex;
use super::{
    Command, Shared,
    detect::{Outcome, Target, Why},
    doc::{self, Edit},
    identity::{self, Claim, NativeSession, Verdict},
    link::{self, Incoming, Link},
    lock,
    modes::Tracker,
    omp_guard::Guard,
    restart,
    wire::{self, Frame, Kind},
};
use crate::{
    Error, Result,
    composer::Registry,
    screen::Reader,
    session::{UiEvent, connector_refusal},
    ssh::{self, Route},
    theme::Theme,
};
use crossbeam_channel::{Receiver, Sender, bounded, select};
use herdr_client::ConnectOptions;
use libghostty_vt::{Terminal, terminal::Options};
use serde_json::{Value, json};
use std::{
    collections::{HashMap, HashSet},
    sync::{Arc, atomic::Ordering},
    time::{Duration, Instant},
};

/// Frames the reader may run ahead of the pump.
const INCOMING_CAPACITY: usize = 256;
/// Host checks waiting to be applied.
const VERIFIED_CAPACITY: usize = 64;
/// How often deadlines are looked at with nothing else to do.
const TICK: Duration = Duration::from_millis(500);
/// How often an unlabelled omp-native host's state file is read while it
/// names no confirmed session (the host itself looks every 5 s).
const NATIVE_EVERY: Duration = Duration::from_secs(5);
/// How long the link may stay silent after a liveness check before it counts
/// as dead: a phone just woken behind a VPN can take several seconds to pass
/// anything, and a link ended too early only reconnects for nothing.
const LIVENESS: Duration = Duration::from_secs(20);
/// Longest event line kept while its newline has not arrived.
const LINE_LIMIT: usize = 4 << 20;
/// Frames for a channel whose attach is not answered yet.
const EARLY_FRAMES: usize = 64;
/// Channels with such frames.
const EARLY_CHANNELS: usize = 32;
/// Scrollback rows each phone-side terminal keeps.
const SCROLLBACK: usize = 10_000;
/// Scrollback the core repaints on attach.
const HISTORY: usize = 1000;

/// One terminal this phone draws.
pub(super) struct Term {
    pub vt: Terminal<'static, 'static>,
    pub tracker: Tracker,
    /// Drops the modes omp's unsanitized previews leak, for omp terminals.
    pub guard: Guard,
    pub channel: Option<u32>,
    pub observe: bool,
    /// The core ended its stream; it is attached again only after
    /// `restarted`, `created` or a fresh snapshot.
    pub ended: bool,
    /// Rows scrolled back from the live bottom, locally.
    pub offset: usize,
    /// The size last sent while interactive.
    pub sent: (u16, u16),
}

impl Term {
    /// One data frame of the terminal's stream: a first paint starts from a
    /// blank screen, and an omp terminal's bytes pass its guard.
    fn feed(&mut self, payload: &[u8], omp: bool) {
        if first_paint(payload) {
            self.vt.reset();
            self.tracker.reset();
            self.offset = 0;
        }
        if omp {
            let mut bytes = Vec::new();
            self.guard.filter(payload, &mut bytes);
            self.vt.vt_write(&bytes);
            self.tracker.feed(&bytes);
        } else {
            self.guard.reset();
            self.vt.vt_write(payload);
            self.tracker.feed(payload);
        }
    }
}

/// Whether `terminal` runs omp, by its hook's claim or its foreground.
fn runs_omp(claims: &Claims, records: &HashMap<String, Value>, terminal: &str) -> bool {
    claims
        .current
        .get(terminal)
        .map(|(_, claim)| claim.identity.agent)
        .or_else(|| records.get(terminal).and_then(restart::agent_in))
        == Some(crate::agent::Agent::Omp)
}

/// One edit the phone makes, from the UI's request to its answer.
#[derive(Debug, Clone)]
pub(super) struct Flow {
    pub ui: String,
    pub edit: Edit,
    /// The terminal `terminal.run` made for it, once answered.
    pub created: Option<String>,
    /// What the edit acts on in the document it was first applied to.
    pub target: Option<Value>,
    pub retried: bool,
    /// The explicit refusal waiting on a fresh document before it is
    /// answered: cleanup is decided against that document only.
    pub refusal: Option<(String, String)>,
    pub focus: bool,
}

pub(super) enum Pending {
    Subscribe,
    Status {
        startup: bool,
    },
    Doc(Option<Flow>),
    Run(Flow),
    Set {
        flow: Flow,
        value: Value,
        removed: Vec<String>,
    },
    Attach {
        terminal: String,
        observe: bool,
        /// Interactive attaches are fenced to the pane and process they asked for.
        target: Option<(String, u64)>,
    },
    Send {
        receipt: String,
    },
    /// Composer DATA written before this call: any answer means the core
    /// took it, not that the program read it.
    Typed {
        receipt: String,
    },
    /// A core call answered as is under the UI's `id`.
    Plain {
        ui: String,
    },
    Kill,
}

/// Phone-private focus and zoom.
#[derive(Debug, Default)]
pub(super) struct Focus {
    pub space: Option<String>,
    /// Active tab by space.
    pub tabs: HashMap<String, String>,
    /// Focused pane by tab.
    pub panes: HashMap<String, String>,
    /// Zoomed pane by tab.
    pub zoomed: HashMap<String, String>,
}

/// Agent claims and what the host found for them, by terminal.
#[derive(Debug, Default)]
pub(super) struct Claims {
    pub current: HashMap<String, (String, Claim)>,
    pub verdicts: HashMap<String, Verdict>,
    pub inflight: HashSet<String>,
    pub again: HashSet<String>,
    /// The agent process of each terminal no hook labelled, as last proved,
    /// and why the host refused its session (None while it proved one).
    pub targets: HashMap<String, (Target, Option<Why>)>,
}

/// What a host check came back with, by terminal: a hook's claim and its
/// verdict, or the session the host proved for an agent process.
pub(super) enum Verified {
    Hook(String, Claim, Option<Verdict>),
    Proved(String, Target, Outcome),
    /// What an omp-native host's state file (the second field) named for
    /// its OMP no hook labelled.
    Native(String, String, Option<NativeSession>),
}

pub(super) struct Pump {
    pub shared: Arc<Shared>,
    pub link: Link,
    pub exec: ssh::Exec,
    pub theme: Theme,
    pub reader: Reader,
    pub server_version: String,
    pub boot: String,
    /// The core run: its id, pid and uptime at the last `server.status`.
    pub server: Option<(String, u64, u64)>,
    pub core_run: Option<String>,
    pub doc: Value,
    /// `doc` plus a workspace per machine for the terminals it does not place; `None` while it adds none.
    shown: Option<Value>,
    doc_loaded: bool,
    pub version: u64,
    pub fetching: bool,
    pub records: HashMap<String, Value>,
    pub terms: HashMap<String, Term>,
    pub channels: HashMap<u32, String>,
    pub closing: HashSet<u32>,
    pub attaching: HashSet<String>,
    pub events_channel: Option<u32>,
    pub line: Vec<u8>,
    pub early: HashMap<u32, Vec<Frame>>,
    pub pending: HashMap<u64, Pending>,
    pub liveness: Option<(u64, Instant)>,
    /// When unlabelled omp-native hosts' state files are read again.
    native_due: Instant,
    pub focus: Focus,
    /// Interactive terminal by pane.
    pub interactive: HashMap<String, String>,
    pub visible_terminal: Option<String>,
    /// One attempt per visible terminal and process. Losing a stream never steals it back in a loop.
    pub attempted_terminal: Option<(String, u64)>,
    pub docs: DocIndex,
    pub claims: Claims,
    /// Workspace colours from the host's herdr app file, read once on connect.
    pub space_colors: HashMap<String, String>,
    pub verified: Sender<Verified>,
    pub size: (u16, u16),
    pub cell: (u32, u32),
    pub revision: u64,
    /// The last view published, at revision 0: an equal one is not sent again.
    pub last_view: String,
    pub dirty_view: bool,
    pub dirty_frame: bool,
    pub dirty_sync: bool,
    pub ended: bool,
}

/// What a connect failure tells the UI.
fn failure(error: &Error) -> UiEvent {
    match error {
        Error::CoreMissing => UiEvent::CoreMissing,
        Error::CoreGeneration(generation) => UiEvent::VersionMismatch {
            daemon_outdated: *generation < 1,
            server_version: None,
        },
        Error::CoreLacks(_) => UiEvent::VersionMismatch {
            daemon_outdated: true,
            server_version: None,
        },
        _ => connector_refusal(error).unwrap_or_else(|| UiEvent::Disconnected {
            reason: error.to_string(),
        }),
    }
}

fn open(
    shared: &Shared,
    route: Route,
    prompter: ssh::Prompter,
) -> Result<(Link, std::os::unix::net::UnixStream, ssh::Exec, link::Hello)> {
    let (mut stream, exec) = ssh::open_command(
        route,
        link::command(&shared.session),
        &shared.stop,
        Some(prompter),
    )?;
    let hello = link::hello(&mut stream)?;
    let reader = stream.try_clone()?;
    *lock(&shared.closer) = Some(stream.try_clone()?);
    Ok((Link::new(stream)?, reader, exec, hello))
}

pub(super) fn run(
    shared: Arc<Shared>,
    route: Route,
    options: ConnectOptions,
    theme: Theme,
    commands: Receiver<Command>,
    prompter: ssh::Prompter,
) {
    let (link, stream, exec, hello) = match open(&shared, route, prompter) {
        Ok(opened) => opened,
        Err(error) => {
            shared.emit(failure(&error));
            return;
        }
    };
    tracing::debug!(version = %hello.version, features = ?hello.features, "herdr-core hello");
    let (incoming_tx, incoming) = bounded(INCOMING_CAPACITY);
    let (verified, verified_rx) = bounded(VERIFIED_CAPACITY);
    let reader = match Reader::new() {
        Ok(reader) => reader,
        Err(error) => {
            link.close();
            shared.emit(failure(&error));
            return;
        }
    };
    if let Err(error) = link::reader(stream, incoming_tx) {
        link.close();
        shared.emit(failure(&error));
        return;
    }
    *lock(&shared.exec) = Some(exec.clone());
    crate::attach::sweep(exec.clone());
    let space_colors = exec
        .run(
            super::colors::COMMAND.to_owned(),
            super::colors::TIMEOUT,
            super::colors::LIMIT,
        )
        .map(|out| super::colors::parse(&out.tail))
        .unwrap_or_default();
    let mut pump = Pump::new(
        shared,
        link,
        exec,
        theme,
        reader,
        hello.version,
        &options,
        verified,
        space_colors,
    );
    if let Err(error) = pump.call("events.subscribe", json!({}), Pending::Subscribe) {
        pump.end(error.to_string());
        return;
    }
    pump.run(incoming, commands, verified_rx);
}

impl Pump {
    #[allow(clippy::too_many_arguments)]
    fn new(
        shared: Arc<Shared>,
        link: Link,
        exec: ssh::Exec,
        theme: Theme,
        reader: Reader,
        server_version: String,
        options: &ConnectOptions,
        verified: Sender<Verified>,
        space_colors: HashMap<String, String>,
    ) -> Self {
        Self {
            boot: String::new(),
            shared,
            link,
            exec,
            theme,
            reader,
            server_version,
            server: None,
            core_run: None,
            doc: Value::Null,
            shown: None,
            doc_loaded: false,
            version: 0,
            fetching: false,
            records: HashMap::new(),
            terms: HashMap::new(),
            channels: HashMap::new(),
            closing: HashSet::new(),
            attaching: HashSet::new(),
            events_channel: None,
            line: Vec::new(),
            early: HashMap::new(),
            pending: HashMap::new(),
            liveness: None,
            native_due: Instant::now() + NATIVE_EVERY,
            focus: Focus::default(),
            interactive: HashMap::new(),
            visible_terminal: None,
            attempted_terminal: None,
            docs: DocIndex::default(),
            claims: Claims::default(),
            space_colors,
            verified,
            size: (
                options.surface_size.cols.max(1),
                options.surface_size.rows.max(1),
            ),
            cell: (options.cell_width_px, options.cell_height_px),
            revision: 0,
            last_view: String::new(),
            dirty_view: false,
            dirty_frame: false,
            dirty_sync: false,
            ended: false,
        }
    }

    fn run(
        &mut self,
        incoming: Receiver<Incoming>,
        commands: Receiver<Command>,
        verified: Receiver<Verified>,
    ) {
        while !self.ended {
            if self.shared.stop.load(Ordering::Acquire) {
                self.end("disconnected".to_owned());
                break;
            }
            let step = select! {
                recv(incoming) -> message => match message {
                    Ok(Incoming::Frame(frame)) => self.frame(frame),
                    Ok(Incoming::Ended(reason)) => Err(Error::CoreError {
                        kind: "link".to_owned(),
                        message: reason.unwrap_or_else(|| "disconnected".to_owned()),
                    }),
                    Err(_) => Err(Error::CoreProtocol("the reader stopped")),
                },
                recv(commands) -> command => match command {
                    Ok(command) => self.command(command),
                    // The UI dropped its Core.
                    Err(_) => Err(Error::CoreError {
                        kind: "link".to_owned(),
                        message: "disconnected".to_owned(),
                    }),
                },
                recv(verified) -> result => {
                    if let Ok(result) = result {
                        self.verified(result);
                    }
                    Ok(())
                },
                default(TICK) => self.tick(),
            };
            // Whatever else already arrived is applied before one render.
            let step = step.and_then(|()| {
                for _ in 0..INCOMING_CAPACITY {
                    match incoming.try_recv() {
                        Ok(Incoming::Frame(frame)) => self.frame(frame)?,
                        Ok(Incoming::Ended(reason)) => {
                            return Err(Error::CoreError {
                                kind: "link".to_owned(),
                                message: reason.unwrap_or_else(|| "disconnected".to_owned()),
                            });
                        }
                        Err(_) => break,
                    }
                }
                self.flush()
            });
            if let Err(error) = step {
                let reason = match error {
                    Error::CoreError { kind, message } if kind == "link" => message,
                    error => error.to_string(),
                };
                self.end(reason);
            }
        }
    }

    pub(super) fn call(&mut self, method: &str, params: Value, pending: Pending) -> Result<()> {
        let id = self.link.id();
        self.pending.insert(id, pending);
        self.link.call(id, method, params)
    }

    pub(super) fn emit(&self, event: UiEvent) {
        self.shared.emit(event);
    }

    pub(super) fn answer(&self, id: &str, result: Value) {
        self.shared.respond(id, json!({"id": id, "result": result}));
    }

    pub(super) fn refuse(&self, id: &str, kind: &str, message: &str) {
        self.shared.respond(
            id,
            json!({"id": id, "error": {"kind": kind, "reason": kind, "message": message}}),
        );
    }

    fn tick(&mut self) -> Result<()> {
        if let Some((_, deadline)) = self.liveness
            && Instant::now() > deadline
        {
            return Err(Error::CoreError {
                kind: "link".to_owned(),
                message: "timeout".to_owned(),
            });
        }
        if Instant::now() > self.native_due {
            self.native_due = Instant::now() + NATIVE_EVERY;
            self.reread_native();
        }
        Ok(())
    }

    /// The link is gone. Every unanswered edit is uncertain: nothing is
    /// retried or cleaned up, since any of it may have taken effect.
    pub(super) fn end(&mut self, reason: String) {
        if self.ended {
            return;
        }
        self.ended = true;
        for (_, pending) in self.pending.drain().collect::<Vec<_>>() {
            let ui = match pending {
                Pending::Run(flow) | Pending::Set { flow, .. } | Pending::Doc(Some(flow)) => {
                    flow.ui
                }
                Pending::Plain { ui: id } => id,
                // A send left unanswered stays held until the user settles it.
                _ => continue,
            };
            self.refuse(&ui, "uncertain", "uncertain");
        }
        self.link.close();
        *lock(&self.shared.exec) = None;
        *lock(&self.shared.closer) = None;
        *lock(&self.shared.registry) = Registry::default();
        {
            let mut index = lock(&self.shared.index);
            index.instances.clear();
            index.hookless.clear();
            index.waiting.clear();
            index.terminals.clear();
            index.interactive.clear();
        }
        self.shared.emit(UiEvent::Disconnected { reason });
    }

    fn command(&mut self, command: Command) -> Result<()> {
        match command {
            Command::Request { id, method, params } => self.request(id, &method, &params),
            Command::Input { pane, events } => self.input(pane, &events),
            Command::Touch {
                pane,
                kind,
                column,
                row,
                lines,
            } => self.touch(&pane, kind, column, row, lines),
            Command::Resize(options) => {
                self.size = (
                    options.surface_size.cols.max(1),
                    options.surface_size.rows.max(1),
                );
                self.cell = (options.cell_width_px, options.cell_height_px);
                self.dirty_frame = true;
                self.dirty_sync = true;
                Ok(())
            }
            Command::Theme(theme) => {
                self.theme = theme;
                for term in self.terms.values_mut() {
                    if let Err(error) = theme.apply(&mut term.vt) {
                        tracing::warn!(%error, "theme not applied");
                    }
                }
                // Programs read their colours from the core: report the new ones on every stream we drive.
                let driven: Vec<u32> = self
                    .terms
                    .values()
                    .filter(|term| !term.observe)
                    .filter_map(|term| term.channel)
                    .collect();
                for channel in driven {
                    self.send_facts(channel)?;
                }
                self.dirty_frame = true;
                Ok(())
            }
            Command::Send {
                receipt,
                pane,
                text,
            } => {
                let Some(terminal) = self.docs.terminal_of.get(&pane).cloned() else {
                    // Nothing went: the answer releases the hold.
                    crate::hold::holds().answered(self.shared.link, &receipt);
                    self.refuse(&receipt, "missing", "pane_missing");
                    return Ok(());
                };
                self.call(
                    "terminal.send",
                    json!({"terminal": terminal, "text": text}),
                    Pending::Send { receipt },
                )
            }
            Command::Typed {
                receipt,
                target,
                pane,
                events,
            } => self.typed(receipt, &target, &pane, &events),
            Command::Answered { receipt } => {
                self.answer(&receipt, json!({}));
                Ok(())
            }
            Command::Call {
                id,
                method,
                params,
                fence,
            } => {
                if let Some((pane, terminal)) = fence
                    && self.docs.terminal_of.get(&pane) != Some(&terminal)
                {
                    self.refuse(&id, "pane_changed", "pane_changed");
                    return Ok(());
                }
                self.call(method, params, Pending::Plain { ui: id })
            }
            Command::Liveness => {
                if self.liveness.is_some() {
                    return Ok(());
                }
                let id = self.link.id();
                self.pending.insert(id, Pending::Status { startup: false });
                self.liveness = Some((id, Instant::now() + LIVENESS));
                self.link.call(id, "server.status", json!({}))
            }
            Command::Disconnect => {
                self.end("disconnected".to_owned());
                Ok(())
            }
        }
    }

    fn frame(&mut self, frame: Frame) -> Result<()> {
        // Anything arriving proves the link alive; the status reply need not be first in line.
        self.liveness = None;
        let channel = frame.channel;
        if channel == wire::CONTROL {
            if frame.kind == Some(Kind::Data) {
                self.control(&frame.payload)?;
            }
            return Ok(());
        }
        if Some(channel) == self.events_channel {
            return match frame.kind {
                Some(Kind::Data) => {
                    self.credit(channel, frame.payload.len())?;
                    self.lines(&frame.payload)
                }
                Some(Kind::Close) => Err(Error::CoreProtocol("the core ended the event stream")),
                _ => Ok(()),
            };
        }
        if self.closing.contains(&channel) {
            if frame.kind == Some(Kind::Close) {
                self.closing.remove(&channel);
            } else if frame.kind == Some(Kind::Data) {
                self.credit(channel, frame.payload.len())?;
            }
            return Ok(());
        }
        let Some(terminal) = self.channels.get(&channel).cloned() else {
            if self.early.len() < EARLY_CHANNELS || self.early.contains_key(&channel) {
                let frames = self.early.entry(channel).or_default();
                if frames.len() < EARLY_FRAMES {
                    frames.push(frame);
                    return Ok(());
                }
            }
            tracing::warn!(channel, "frame for an unknown channel dropped");
            if frame.kind == Some(Kind::Data) {
                self.credit(channel, frame.payload.len())?;
            }
            return Ok(());
        };
        self.stream(&terminal, frame)
    }

    pub(super) fn credit(&self, channel: u32, len: usize) -> Result<()> {
        let len = u32::try_from(len).unwrap_or(u32::MAX);
        self.link.frame(channel, Kind::Credit, &len.to_le_bytes())
    }

    /// One frame of `terminal`'s attach stream.
    fn stream(&mut self, terminal: &str, frame: Frame) -> Result<()> {
        let channel = frame.channel;
        match frame.kind {
            Some(Kind::Data) => {
                let omp = runs_omp(&self.claims, &self.records, terminal);
                if let Some(term) = self.terms.get_mut(terminal) {
                    term.feed(&frame.payload, omp);
                    self.dirty_frame = true;
                }
                self.credit(channel, frame.payload.len())
            }
            Some(Kind::Resize) => {
                if let Some((cols, rows)) = wire::parse_size(&frame.payload) {
                    self.resize_vt(terminal, cols, rows);
                }
                Ok(())
            }
            Some(Kind::Close) => {
                self.channels.remove(&channel);
                if let Some(term) = self.terms.get_mut(terminal) {
                    term.channel = None;
                    term.ended = true;
                }
                self.drop_interactive(terminal);
                self.dirty_view = true;
                self.dirty_frame = true;
                Ok(())
            }
            _ => Ok(()),
        }
    }

    pub(super) fn resize_vt(&mut self, terminal: &str, cols: u16, rows: u16) {
        let (cell_width, cell_height) = self.cell;
        if cols == 0 || rows == 0 {
            return;
        }
        if let Some(term) = self.terms.get_mut(terminal) {
            let now = (term.vt.cols().unwrap_or(0), term.vt.rows().unwrap_or(0));
            if now != (cols, rows) {
                if let Err(error) = term.vt.resize(cols, rows, cell_width, cell_height) {
                    tracing::warn!(%error, "terminal not resized");
                }
                self.dirty_frame = true;
            }
        }
    }

    /// No pane holds `terminal` interactively any more.
    pub(super) fn drop_interactive(&mut self, terminal: &str) {
        let panes: Vec<String> = self
            .interactive
            .iter()
            .filter(|(_, held)| held.as_str() == terminal)
            .map(|(pane, _)| pane.clone())
            .collect();
        if panes.is_empty() {
            return;
        }
        let mut shared = lock(&self.shared.index);
        for pane in panes {
            self.interactive.remove(&pane);
            shared.interactive.remove(&pane);
        }
        self.dirty_view = true;
    }

    /// Stop drawing `terminal`: its stream is closed and its screen dropped.
    pub(super) fn close_term(&mut self, terminal: &str) -> Result<()> {
        self.drop_interactive(terminal);
        if let Some(term) = self.terms.remove(terminal)
            && let Some(channel) = term.channel
        {
            self.channels.remove(&channel);
            self.closing.insert(channel);
            self.link.frame(channel, Kind::Close, &[])?;
        }
        self.dirty_frame = true;
        Ok(())
    }

    pub(super) fn new_vt(&self, cols: u16, rows: u16) -> Result<Terminal<'static, 'static>> {
        let mut vt = Terminal::new(Options {
            cols: cols.max(1),
            rows: rows.max(1),
            max_scrollback: SCROLLBACK,
        })?;
        self.theme.apply(&mut vt)?;
        Ok(vt)
    }

    /// Attach as an observer or for the visible pane's current process.
    pub(super) fn attach(
        &mut self,
        terminal: &str,
        observe: bool,
        (cols, rows): (u16, u16),
        target: Option<(String, u64)>,
    ) -> Result<()> {
        self.attaching.insert(terminal.to_owned());
        self.call(
            "terminal.attach",
            json!({
                "terminal": terminal, "observe": observe, "resize_notifications": true,
                "history": HISTORY, "cols": cols.max(1), "rows": rows.max(1),
            }),
            Pending::Attach {
                terminal: terminal.to_owned(),
                observe,
                target,
            },
        )
    }

    /// This viewer's display (core `Display`): the scheme's colours and, once known, the cell size.
    fn send_facts(&self, channel: u32) -> Result<()> {
        let hex = |c: libghostty_vt::style::RgbColor| format!("#{:02x}{:02x}{:02x}", c.r, c.g, c.b);
        let mut facts = json!({
            "fg": hex(self.theme.foreground),
            "bg": hex(self.theme.background),
            "cursor": hex(self.theme.cursor),
        });
        if self.cell.0 > 0 && self.cell.1 > 0 {
            facts["cell"] = json!([self.cell.0, self.cell.1]);
        }
        self.link
            .frame(channel, Kind::Facts, facts.to_string().as_bytes())
    }

    fn attached(
        &mut self,
        terminal: String,
        observe: bool,
        target: Option<(String, u64)>,
        reply: std::result::Result<Value, (String, String)>,
    ) -> Result<()> {
        self.attaching.remove(&terminal);
        self.dirty_sync = true;
        let current = target.as_ref().is_none_or(|(pane, pid)| {
            self.visible_terminal.as_ref() == Some(pane)
                && self.docs.terminal_of.get(pane) == Some(&terminal)
                && self
                    .records
                    .get(&terminal)
                    .and_then(|record| record["pid"].as_u64())
                    == Some(*pid)
                && self.placed().iter().any(|part| part.pane == *pane)
        });
        let result = match reply {
            Ok(result) => result,
            Err((kind, message)) => {
                tracing::warn!(%kind, %message, "attach refused");
                if target.is_some() {
                    if current {
                        self.emit(UiEvent::Rejected {
                            request_id: None,
                            reason: message,
                        });
                    }
                    return Ok(());
                }
                if let Some(term) = self.terms.get_mut(&terminal) {
                    term.ended = true;
                } else if let Ok(vt) = self.new_vt(1, 1) {
                    // Remember the refusal, so it is not asked again until
                    // the terminal changes.
                    self.terms.insert(
                        terminal.clone(),
                        Term {
                            vt,
                            tracker: Tracker::default(),
                            guard: Guard::default(),
                            channel: None,
                            observe: true,
                            ended: true,
                            offset: 0,
                            sent: (0, 0),
                        },
                    );
                }
                return Ok(());
            }
        };
        let Some(channel) = result
            .get("channel")
            .and_then(Value::as_u64)
            .and_then(|channel| u32::try_from(channel).ok())
        else {
            return Err(Error::CoreProtocol("attach answered no channel"));
        };
        if !current {
            self.early.remove(&channel);
            self.closing.insert(channel);
            return self.link.frame(channel, Kind::Close, &[]);
        }
        // An observing attach answered after an interactive one took the
        // terminal: the interactive stream stays.
        if observe
            && self
                .terms
                .get(&terminal)
                .is_some_and(|term| !term.observe && term.channel.is_some())
        {
            self.closing.insert(channel);
            return self.link.frame(channel, Kind::Close, &[]);
        }
        let size = |key: &str| {
            result["terminal"][key]
                .as_u64()
                .and_then(|n| u16::try_from(n).ok())
                .unwrap_or(1)
        };
        let (cols, rows) = (size("cols"), size("rows"));
        // An interactive stream replaces the observing one.
        if let Some(old) = self.terms.get(&terminal).and_then(|term| term.channel) {
            self.channels.remove(&old);
            self.closing.insert(old);
            self.link.frame(old, Kind::Close, &[])?;
        }
        let vt = self.new_vt(cols, rows)?;
        self.terms.insert(
            terminal.clone(),
            Term {
                vt,
                tracker: Tracker::default(),
                guard: Guard::default(),
                channel: Some(channel),
                observe,
                ended: false,
                offset: 0,
                sent: if observe { (0, 0) } else { (cols, rows) },
            },
        );
        self.channels.insert(channel, terminal.clone());
        if let Some((pane, _)) = target {
            self.interactive.insert(pane.clone(), terminal.clone());
            lock(&self.shared.index).interactive.insert(pane);
            self.dirty_view = true;
        }
        // A program asking its terminal for colours (OSC 10/11) is answered by the core from the
        // active viewer's facts: report ours, so a light scheme is not taken for the core's dark default.
        if !observe {
            self.send_facts(channel)?;
        }
        if let Some(frames) = self.early.remove(&channel) {
            for frame in frames {
                self.stream(&terminal, frame)?;
            }
        }
        self.dirty_frame = true;
        Ok(())
    }

    /// One JSON-RPC message on the control channel.
    fn control(&mut self, payload: &[u8]) -> Result<()> {
        let message: Value = match serde_json::from_slice(payload) {
            Ok(message) => message,
            Err(_) => return Err(Error::CoreProtocol("a control message is not JSON")),
        };
        let Some(id) = message.get("id").and_then(Value::as_u64) else {
            return Ok(());
        };
        let Some(pending) = self.pending.remove(&id) else {
            return Ok(());
        };
        let reply = match message.get("error") {
            Some(error) => Err((
                error["data"]["kind"].as_str().unwrap_or("error").to_owned(),
                error["message"].as_str().unwrap_or_default().to_owned(),
            )),
            None => Ok(message.get("result").cloned().unwrap_or(Value::Null)),
        };
        self.replied(pending, reply)
    }

    fn replied(
        &mut self,
        pending: Pending,
        reply: std::result::Result<Value, (String, String)>,
    ) -> Result<()> {
        match pending {
            Pending::Subscribe => {
                let result = reply.map_err(|_| Error::CoreProtocol("events.subscribe refused"))?;
                self.events_channel = result
                    .get("channel")
                    .and_then(Value::as_u64)
                    .and_then(|channel| u32::try_from(channel).ok());
                if self.events_channel.is_none() {
                    return Err(Error::CoreProtocol("events.subscribe opened no stream"));
                }
                self.replace_records(&result["terminals"]);
                self.call(
                    "server.status",
                    json!({}),
                    Pending::Status { startup: true },
                )
            }
            Pending::Status { startup } => self.status(startup, reply),
            Pending::Doc(flow) => self.doc_fetched(flow, reply),
            Pending::Run(flow) => self.ran(flow, reply),
            Pending::Set {
                flow,
                value,
                removed,
            } => self.set(flow, value, removed, reply),
            Pending::Attach {
                terminal,
                observe,
                target,
            } => self.attached(terminal, observe, target, reply),
            Pending::Send { receipt } => {
                crate::hold::holds().answered(self.shared.link, &receipt);
                match reply {
                    Ok(result) => self.answer(&receipt, result),
                    Err((kind, message)) => self.refuse(&receipt, &kind, &message),
                }
                Ok(())
            }
            Pending::Typed { receipt } => {
                crate::hold::holds().answered(self.shared.link, &receipt);
                self.answer(&receipt, json!({}));
                Ok(())
            }
            Pending::Plain { ui } => {
                match reply {
                    Ok(result) => self.answer(&ui, result),
                    Err((kind, message)) => self.refuse(&ui, &kind, &message),
                }
                Ok(())
            }
            Pending::Kill => {
                if let Err((kind, message)) = reply {
                    tracing::warn!(%kind, %message, "terminal not killed");
                }
                Ok(())
            }
        }
    }

    /// The core run this link reaches: its id, pid and uptime. Another pid,
    /// or an uptime that went back, is another run: the link ends.
    fn status(
        &mut self,
        startup: bool,
        reply: std::result::Result<Value, (String, String)>,
    ) -> Result<()> {
        if !startup {
            self.liveness = None;
        }
        let result = reply.map_err(|_| Error::CoreProtocol("server.status refused"))?;
        let id = result["core"]["id"].as_str().unwrap_or_default().to_owned();
        let pid = result["pid"].as_u64().unwrap_or(0);
        let uptime = result["uptime_ms"].as_u64().unwrap_or(0);
        if let Some((was_id, was_pid, was_uptime)) = &self.server
            && (*was_id != id || *was_pid != pid || uptime < *was_uptime)
        {
            return Err(Error::CoreError {
                kind: "link".to_owned(),
                message: "core_restarted".to_owned(),
            });
        }
        self.server = Some((id.clone(), pid, uptime));
        if startup {
            self.core_run = crate::transcript::core_run(&self.exec, &self.shared.session, &id, pid);
            // Persisted drafts outlive the phone process and its link counter.
            let mut epoch = [0; 16];
            getrandom::fill(&mut epoch).map_err(Error::Random)?;
            let epoch = u128::from_le_bytes(epoch);
            self.boot = match self.core_run.as_deref() {
                Some(run) => format!("core-{id}-{pid}+{run}-{epoch}"),
                None => format!("core-{id}-{pid}-{epoch}"),
            };
            lock(&self.shared.registry).boot = Some(self.boot.clone());
            self.emit(UiEvent::Connected {
                server_version: self.server_version.clone(),
                backend: "herdr_core",
                capabilities: super::capabilities(true),
            });
            self.fetch_doc(None)?;
        }
        Ok(())
    }

    pub(super) fn fetch_doc(&mut self, flow: Option<Flow>) -> Result<()> {
        if flow.is_none() {
            if self.fetching {
                return Ok(());
            }
            self.fetching = true;
        }
        self.call("doc.get", json!({"name": doc::NAME}), Pending::Doc(flow))
    }

    /// Take a fresh document; with `flow`, continue that edit against it.
    fn doc_fetched(
        &mut self,
        flow: Option<Flow>,
        reply: std::result::Result<Value, (String, String)>,
    ) -> Result<()> {
        if flow.is_none() {
            self.fetching = false;
        }
        match reply {
            Ok(result) => {
                let version = result["version"].as_u64().unwrap_or(0);
                if flow.is_some() || version >= self.version {
                    self.doc = result.get("value").cloned().unwrap_or(Value::Null);
                    self.version = version;
                    self.doc_loaded = true;
                    self.document_changed();
                }
                match flow {
                    Some(flow) => self.continue_flow(flow),
                    None => Ok(()),
                }
            }
            Err((kind, message)) => {
                tracing::warn!(%kind, %message, "document not read");
                if !self.doc_loaded {
                    return Err(Error::CoreError { kind, message });
                }
                // The refusal stands, but nothing proves the created
                // terminal unreferenced: it is left running.
                if let Some(flow) = flow {
                    let (kind, message) = flow
                        .refusal
                        .clone()
                        .unwrap_or_else(|| ("conflict".to_owned(), "conflict".to_owned()));
                    self.refuse(&flow.ui, &kind, &message);
                }
                Ok(())
            }
        }
    }

    /// The document changed: indexes, claims, attachments and the view
    /// follow.
    pub(super) fn document_changed(&mut self) {
        self.refresh_shown();
        // A pane that left the document is no longer held.
        let gone: Vec<String> = self
            .interactive
            .iter()
            .filter(|(pane, terminal)| self.docs.terminal_of.get(*pane) != Some(*terminal))
            .map(|(_, terminal)| terminal.clone())
            .collect();
        for terminal in gone {
            if let Err(error) = self.close_term(&terminal) {
                tracing::warn!(%error, "stream not closed");
            }
        }
        self.reclaim_all();
        self.dirty_view = true;
        self.dirty_frame = true;
        self.dirty_sync = true;
    }

    /// The document the phone sees: herdr-app's, and for the live terminals
    /// of other machines it does not place, one workspace per machine with a
    /// tab each (`doc.set` never writes these).
    pub(super) fn view_doc(&self) -> &Value {
        self.shown.as_ref().unwrap_or(&self.doc)
    }

    pub(super) fn refresh_shown(&mut self) {
        self.shown = with_machines(&self.doc, &self.records);
        self.docs.rebuild(self.shown.as_ref().unwrap_or(&self.doc));
        self.index_hosts();
    }

    /// Pair each omp-native block with the live terminal labelled with its
    /// session, as records and the document change.
    pub(super) fn index_hosts(&mut self) {
        self.docs.pair_hosts(&self.records);
        let mut index = lock(&self.shared.index);
        index.hosts.clone_from(&self.docs.host_of);
        index.natives.clear();
        index.natives.extend(
            self.docs
                .native_of
                .iter()
                .map(|(session, pane)| (pane.clone(), session.clone())),
        );
    }

    fn replace_records(&mut self, terminals: &Value) {
        self.records.clear();
        for record in terminals.as_array().map(Vec::as_slice).unwrap_or_default() {
            if let Some(address) = record.get("address").and_then(Value::as_str) {
                self.records.insert(address.to_owned(), record.clone());
            }
        }
        self.refresh_shown();
    }

    /// Event lines from the event stream, reassembled across frames.
    fn lines(&mut self, payload: &[u8]) -> Result<()> {
        self.line.extend_from_slice(payload);
        while let Some(end) = self.line.iter().position(|byte| *byte == b'\n') {
            let line: Vec<u8> = self.line.drain(..=end).collect();
            match serde_json::from_slice::<Value>(&line[..end]) {
                Ok(message) => self.notification(&message)?,
                Err(_) => tracing::warn!("event line is not JSON"),
            }
        }
        if self.line.len() > LINE_LIMIT {
            return Err(Error::CoreProtocol("an event line is too long"));
        }
        Ok(())
    }

    fn notification(&mut self, message: &Value) -> Result<()> {
        let params = &message["params"];
        match message["method"].as_str() {
            Some("event") => self.event(params),
            Some("missed") => {
                // A fresh snapshot: every stream starts over with it.
                self.replace_records(&params["terminals"]);
                let terminals: Vec<String> = self.terms.keys().cloned().collect();
                for terminal in terminals {
                    self.close_term(&terminal)?;
                }
                self.reclaim_all();
                self.dirty_sync = true;
                self.dirty_view = true;
                self.fetch_doc(None)
            }
            _ => Ok(()),
        }
    }

    fn event(&mut self, params: &Value) -> Result<()> {
        let kind = params["type"].as_str().unwrap_or_default();
        let data = &params["data"];
        if kind == "doc" {
            // Another machine's herdr-app is not this one: its versions are its own.
            if !params["machine"].is_string()
                && data["name"].as_str() == Some(doc::NAME)
                && data["version"].as_u64().unwrap_or(0) > self.version
            {
                self.fetch_doc(None)?;
            }
            return Ok(());
        }
        let Some(terminal) = params["terminal"].as_str().map(str::to_owned) else {
            return Ok(());
        };
        let before = self
            .records
            .get(&terminal)
            .and_then(|record| state(record).map(str::to_owned));
        match kind {
            "created" | "restarted" => {
                self.records.insert(terminal.clone(), data.clone());
                // The old stream ended with the old program.
                self.close_term(&terminal)?;
                self.dirty_sync = true;
            }
            "lost" => {
                if let Some(record) = self.records.get_mut(&terminal) {
                    merge(record, data);
                    record["pid"] = Value::Null;
                    if let Some(object) = record.as_object_mut() {
                        object.remove("foreground");
                    }
                }
                self.drop_interactive(&terminal);
            }
            "finished" => {
                if let Some(record) = self.records.get_mut(&terminal) {
                    merge(record, data);
                    record["state"] = json!("finished");
                    if let Some(object) = record.as_object_mut() {
                        object.remove("foreground");
                    }
                }
                self.drop_interactive(&terminal);
            }
            "removed" => {
                self.records.remove(&terminal);
                self.close_term(&terminal)?;
            }
            "foreground" => {
                if let Some(record) = self.records.get_mut(&terminal) {
                    record["foreground"] = data.clone();
                }
            }
            "labels" => match self.records.get_mut(&terminal) {
                Some(record) => record["labels"] = data["labels"].clone(),
                None => {
                    if data.get("record").is_some_and(Value::is_object) {
                        self.records
                            .insert(terminal.clone(), data["record"].clone());
                    }
                }
            },
            "size" => {
                if let Some(record) = self.records.get_mut(&terminal) {
                    merge(record, data);
                }
                let size = |key: &str| data[key].as_u64().and_then(|n| u16::try_from(n).ok());
                if let (Some(cols), Some(rows)) = (size("cols"), size("rows")) {
                    self.resize_vt(&terminal, cols, rows);
                }
            }
            "turn" => {
                if let Some(record) = self.records.get_mut(&terminal) {
                    apply_metadata(record, kind, data);
                }
            }
            "status" | "title" | "keep" => {
                if let Some(record) = self.records.get_mut(&terminal) {
                    apply_metadata(record, kind, data);
                }
            }
            _ => return Ok(()),
        }
        let after = self
            .records
            .get(&terminal)
            .and_then(|record| state(record).map(str::to_owned));
        if kind == "status" && before != after {
            self.status_changed(&terminal, after.as_deref());
        }
        if matches!(
            kind,
            "created"
                | "restarted"
                | "lost"
                | "finished"
                | "removed"
                | "foreground"
                | "labels"
                | "status"
        ) {
            if matches!(
                kind,
                "created" | "restarted" | "finished" | "removed" | "labels"
            ) {
                self.index_hosts();
            }
            self.reclaim(
                &terminal,
                matches!(kind, "status" | "labels" | "foreground"),
            );
        }
        if identity::remote(&terminal)
            && matches!(
                kind,
                "created" | "restarted" | "finished" | "lost" | "removed"
            )
        {
            self.document_changed();
        }
        self.dirty_view = true;
        Ok(())
    }

    /// A pane's status moved: notify for a finish, a block or an error.
    fn status_changed(&mut self, terminal: &str, now: Option<&str>) {
        if let Some(pane) = self.docs.pane_of.get(terminal)
            && let Some(core) = lock(&self.shared.index).instances.get_mut(pane)
        {
            core.status = super::view::status(now).to_owned();
        }
        let Some(now) = now.filter(|now| matches!(*now, "done" | "blocked" | "error")) else {
            return;
        };
        let title = self
            .records
            .get(terminal)
            .and_then(|record| record["title"].as_str())
            .filter(|title| !title.is_empty())
            .unwrap_or("Terminal")
            .to_owned();
        self.emit(UiEvent::Notification {
            title,
            body: Some(now.to_owned()),
            attention: matches!(now, "blocked" | "error"),
            pane: self.docs.pane_of.get(terminal).cloned(),
        });
    }

    /// Ask the core to end `terminal`'s program.
    pub(super) fn kill(&mut self, terminal: &str) -> Result<()> {
        self.call(
            "terminal.kill",
            json!({"terminal": terminal}),
            Pending::Kill,
        )
    }

    /// Attach what the focused tab shows, close what it no longer shows,
    /// then publish whatever changed.
    fn flush(&mut self) -> Result<()> {
        if self.ended {
            return Ok(());
        }
        if self.dirty_sync {
            self.dirty_sync = false;
            self.sync()?;
        }
        if self.doc_loaded && self.dirty_view {
            self.dirty_view = false;
            self.publish_view();
        }
        if self.dirty_frame {
            self.dirty_frame = false;
            self.render()?;
        }
        Ok(())
    }

    fn sync(&mut self) -> Result<()> {
        let placed = self.placed();
        let wanted: HashMap<String, (u16, u16)> = placed
            .iter()
            .filter_map(|placed| {
                placed
                    .terminal
                    .clone()
                    .map(|terminal| (terminal, (placed.rect.width, placed.rect.height)))
            })
            .collect();
        let target = placed.iter().find_map(|part| {
            let pane = self
                .visible_terminal
                .as_ref()
                .filter(|pane| pane.as_str() == part.pane)?;
            let terminal = part.terminal.as_ref()?;
            let record = self.records.get(terminal)?;
            let pid = record["pid"]
                .as_u64()
                .filter(|_| record["state"] == "live")?;
            Some((pane.clone(), terminal.clone(), pid))
        });
        let stale = self.interactive.iter().find_map(|(pane, terminal)| {
            (!target
                .as_ref()
                .is_some_and(|(p, t, _)| p == pane && t == terminal))
            .then(|| terminal.clone())
        });
        if let Some(terminal) = stale {
            self.close_term(&terminal)?;
        }
        if let Some((pane, terminal, pid)) = target {
            let attempt = (terminal.clone(), pid);
            if self.attempted_terminal.as_ref() != Some(&attempt)
                && !self.attaching.contains(&terminal)
            {
                self.attempted_terminal = Some(attempt);
                let size = wanted[&terminal];
                self.attach(&terminal, false, size, Some((pane, pid)))?;
            }
        }
        let unwanted: Vec<String> = self
            .terms
            .keys()
            .filter(|terminal| !wanted.contains_key(*terminal))
            .cloned()
            .collect();
        for terminal in unwanted {
            self.close_term(&terminal)?;
        }
        for (terminal, size) in wanted {
            if self.terms.contains_key(&terminal) || self.attaching.contains(&terminal) {
                continue;
            }
            let attachable = self.records.get(&terminal).is_some_and(|record| {
                record["state"].as_str() == Some("live") && !record["pid"].is_null()
            });
            if attachable {
                self.attach(&terminal, true, size, None)?;
            }
        }
        Ok(())
    }
}

/// `doc` plus, for the live terminals of other machines it does not place, a
/// workspace per machine with a tab each; `None` when there are none.
pub(super) fn with_machines(doc: &Value, records: &HashMap<String, Value>) -> Option<Value> {
    let placed: HashSet<String> = doc::space_list(doc)
        .iter()
        .flat_map(doc::tabs)
        .filter_map(|tab| tab.get("root"))
        .flat_map(doc::terminals)
        .collect();
    let mut loose: Vec<&String> = records
        .iter()
        .filter(|(address, record)| {
            identity::remote(address) && record["state"] == "live" && !placed.contains(*address)
        })
        .map(|(address, _)| address)
        .collect();
    if loose.is_empty() {
        return None;
    }
    loose.sort();
    let mut value = if doc.is_object() {
        doc.clone()
    } else {
        json!({})
    };
    let mut spaces = match value["spaces"].take() {
        Value::Array(spaces) => spaces,
        _ => Vec::new(),
    };
    let mut added: Vec<(&str, Vec<Value>)> = Vec::new();
    for address in loose {
        let machine = address.split_once('/').map_or("", |(machine, _)| machine);
        let tab = json!({
            "id": format!("tab:{address}"), "name": address,
            "root": {"id": format!("pane:{address}"), "type": "block",
                "content": {"terminal": address}},
        });
        match added.last_mut().filter(|(name, _)| *name == machine) {
            Some((_, tabs)) => tabs.push(tab),
            None => added.push((machine, vec![tab])),
        }
    }
    spaces.extend(added.into_iter().map(|(machine, tabs)| {
        json!({"id": format!("machine:{machine}"), "name": machine, "tabs": tabs})
    }));
    value["spaces"] = Value::Array(spaces);
    Some(value)
}

pub(super) fn state(record: &Value) -> Option<&str> {
    record
        .get("status")
        .and_then(|status| status.get("state"))
        .and_then(Value::as_str)
}

fn merge(record: &mut Value, data: &Value) {
    if let (Some(record), Some(data)) = (record.as_object_mut(), data.as_object()) {
        for (key, value) in data {
            record.insert(key.clone(), value.clone());
        }
    }
}

/// Core event fields belong to their event, not the whole terminal record.
fn apply_metadata(record: &mut Value, kind: &str, data: &Value) {
    let fields: &[&str] = match kind {
        "turn" => &["turn"],
        "status" => &["status", "records", "reported", "status_ms"],
        "title" => &["title"],
        "keep" => &["keep"],
        _ => &[],
    };
    for field in fields {
        if let Some(value) = data.get(*field) {
            record[*field] = value.clone();
        }
    }
}

#[cfg(test)]
mod event_tests {
    use super::*;

    #[test]
    fn completed_turn_keeps_live_agent_identity() {
        let mut record = json!({"state":"live", "turn":2, "address":"t7", "pid":970,
            "foreground":{"pid":970}, "labels":{"herdline.pid":"970"}});
        let identity = record.clone();
        apply_metadata(&mut record, "turn", &json!({"turn":3,"state":"done"}));
        assert_eq!(record["turn"], 3);
        for key in ["state", "address", "pid", "foreground", "labels"] {
            assert_eq!(record[key], identity[key], "turn event corrupted {key}");
        }
    }

    #[test]
    fn live_status_updates_activity_time_without_inventing_it() {
        let mut record = json!({"status_ms": 10});
        apply_metadata(&mut record, "status", &json!({"status_ms": 20}));
        assert_eq!(record["status_ms"], 20);
        apply_metadata(&mut record, "status", &json!({"status": null}));
        assert_eq!(record["status_ms"], 20);
        apply_metadata(&mut record, "status", &json!({"status_ms": null}));
        assert_eq!(record.get("status_ms"), Some(&Value::Null));
    }
}

/// Whether a frame holds herdr-core's first paint: a `CAN` after nothing but
/// whole escape sequences (the queries the core sends ahead of it).
fn first_paint(payload: &[u8]) -> bool {
    let Some(at) = payload.iter().position(|&b| b == 0x18) else {
        return false;
    };
    let head = &payload[..at];
    let mut i = 0;
    while i < head.len() {
        if head[i] != 0x1b || i + 1 >= head.len() {
            return false;
        }
        i += 2;
        match head[i - 1] {
            // CSI: parameters, then one final byte.
            b'[' => {
                while i < head.len() && !(0x40..=0x7e).contains(&head[i]) {
                    i += 1;
                }
                i += 1;
            }
            // OSC and friends: until BEL or ST.
            b']' | b'P' | b'_' | b'^' => loop {
                match head.get(i) {
                    None => return false,
                    Some(0x07) => {
                        i += 1;
                        break;
                    }
                    Some(0x1b) if head.get(i + 1) == Some(&b'\\') => {
                        i += 2;
                        break;
                    }
                    Some(_) => i += 1,
                }
            },
            _ => {}
        }
    }
    i == head.len()
}

#[cfg(test)]
mod first_paint_tests {
    use super::first_paint;

    #[test]
    fn a_can_after_the_cores_queries_is_a_first_paint() {
        assert!(first_paint(b"\x18\x1b[H"));
        assert!(first_paint(
            b"\x1b]10;?\x1b\\\x1b]11;?\x07\x1b[16t\x1b[c\x1b[?1004h\x18\x1b[!p"
        ));
    }

    #[test]
    fn a_can_after_text_or_none_is_not() {
        assert!(!first_paint(b"hello\x18"));
        assert!(!first_paint(b"\x1b[1mbold\x18"));
        assert!(!first_paint(b"\x1b[H plain output"));
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod stream_tests {
    use super::*;
    use libghostty_vt::screen::Screen;

    const LEAK: &[u8] = include_bytes!("omp_guard/attach-leak.raw");

    fn term() -> Term {
        Term {
            vt: Terminal::new(Options {
                cols: 80,
                rows: 24,
                max_scrollback: 100,
            })
            .unwrap(),
            tracker: Tracker::default(),
            guard: Guard::default(),
            channel: Some(1),
            observe: true,
            ended: false,
            offset: 0,
            sent: (0, 0),
        }
    }

    fn records(argv: &[&str]) -> HashMap<String, Value> {
        HashMap::from([("t1".to_owned(), json!({"foreground": {"argv": argv}}))])
    }

    /// `payload` fed as the pump feeds a data frame of terminal `t1`.
    fn feed(term: &mut Term, records: &HashMap<String, Value>, payload: &[u8]) {
        term.feed(payload, runs_omp(&Claims::default(), records, "t1"));
    }

    fn text(term: &Term) -> String {
        let frame = Reader::new().unwrap().read(&term.vt).unwrap();
        frame.text((0, 0), (frame.cols - 1, frame.rows - 1))
    }

    #[test]
    fn a_leaked_attach_is_repaired_only_for_an_omp_terminal() {
        // An omp named only by its foreground, no hook claim.
        let mut omp = term();
        feed(&mut omp, &records(&["omp"]), LEAK);
        assert_eq!(omp.vt.active_screen().unwrap(), Screen::Primary);
        // A full-screen program's own modes are never filtered.
        let mut vim = term();
        feed(&mut vim, &records(&["vim", "notes"]), LEAK);
        assert_eq!(vim.vt.active_screen().unwrap(), Screen::Alternate);
    }

    #[test]
    fn a_terminal_that_stops_running_omp_is_not_filtered_any_more() {
        let mut term = term();
        feed(&mut term, &records(&["omp"]), b"\x1b[?7l");
        // Inside an omp row a mode change is preview content...
        feed(&mut term, &records(&["omp"]), b"\x1b[?1049h");
        assert_eq!(term.vt.active_screen().unwrap(), Screen::Primary);
        // ...but once a shell holds the terminal, the same span is its own.
        feed(
            &mut term,
            &records(&["zsh"]),
            b"\x1b[?7l\x1b[?1049h\x1b[?7h",
        );
        assert_eq!(term.vt.active_screen().unwrap(), Screen::Alternate);
    }

    #[test]
    fn a_first_paint_starts_from_a_blank_screen() {
        let mut term = term();
        let omp = records(&["omp"]);
        feed(&mut term, &omp, b"old screen\r\n");
        term.offset = 5;
        feed(&mut term, &omp, b"\x1b]10;?\x1b\\\x18\x1b[Hnew");
        let shown = text(&term);
        assert!(shown.contains("new"), "{shown:?}");
        assert!(!shown.contains("old"), "{shown:?}");
        assert_eq!(term.offset, 0);
        // Output that is not a first paint draws over what is there.
        feed(&mut term, &omp, b" more");
        assert!(text(&term).contains("new more"));
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod machine_tests {
    use super::*;
    use std::os::unix::net::UnixStream;

    fn pump() -> Pump {
        let options = ConnectOptions::default();
        let (shared, _events) = Shared::new("s".into(), 1, &options);
        let (ours, _theirs) = UnixStream::pair().unwrap();
        let (verified, _) = bounded(1);
        Pump::new(
            shared,
            Link::new(ours).unwrap(),
            ssh::Exec::local(Vec::new()),
            Theme::DARK,
            Reader::new().unwrap(),
            String::new(),
            &options,
            verified,
            HashMap::new(),
        )
    }

    fn event(pump: &mut Pump, kind: &str, terminal: &str, data: Value) {
        let machine = terminal.split_once('/').map(|(machine, _)| machine);
        pump.event(&json!({"type": kind, "terminal": terminal, "machine": machine, "data": data}))
            .unwrap();
    }

    fn view(pump: &mut Pump) -> Value {
        pump.publish_view();
        serde_json::from_str(&pump.last_view).unwrap()
    }

    #[test]
    fn remote_terminal_events_are_kept() {
        let mut pump = pump();
        let record = json!({"address": "vps/t1", "state": "live", "pid": 7});
        event(&mut pump, "created", "vps/t1", record);
        assert_eq!(pump.records["vps/t1"]["pid"], 7);
        event(
            &mut pump,
            "status",
            "vps/t1",
            json!({"status": {"state": "working"}}),
        );
        assert_eq!(pump.records["vps/t1"]["status"]["state"], "working");
        event(&mut pump, "finished", "vps/t1", json!({}));
        assert_eq!(pump.records["vps/t1"]["state"], "finished");
        event(&mut pump, "removed", "vps/t1", json!({}));
        assert!(!pump.records.contains_key("vps/t1"));
    }

    #[test]
    fn a_remote_document_event_does_not_refetch_ours() {
        let mut pump = pump();
        let params =
            json!({"type": "doc", "machine": "vps", "data": {"name": doc::NAME, "version": 9}});
        pump.event(&params).unwrap();
        assert!(!pump.fetching);
    }

    #[test]
    fn an_unplaced_remote_terminal_gets_a_workspace_named_after_its_machine() {
        let mut pump = pump();
        pump.doc = json!({"spaces": [{"id": "sp1", "name": "home", "tabs": [{"id": "tb1", "name": "",
            "root": {"id": "p1", "type": "block", "content": {"terminal": "t1"}}}]}]});
        event(
            &mut pump,
            "created",
            "vps/t1",
            json!({"address": "vps/t1", "state": "live", "pid": 7}),
        );
        event(
            &mut pump,
            "created",
            "vps/t2",
            json!({"address": "vps/t2", "state": "finished"}),
        );
        let view = view(&mut pump);
        let labels: Vec<&str> = view["workspaces"]
            .as_array()
            .unwrap()
            .iter()
            .map(|space| space["label"].as_str().unwrap())
            .collect();
        assert_eq!(labels, ["home", "vps"]);
        let panes = view["panes"].as_array().unwrap();
        assert_eq!(panes.len(), 2, "{panes:?}");
        assert_eq!(pump.docs.pane_of["vps/t1"], "pane:vps/t1");
        // Never written to herdr-app's document.
        assert_eq!(doc::space_list(&pump.doc).len(), 1);
    }

    #[test]
    fn a_remote_terminal_placed_in_herdr_app_is_shown_where_it_is_placed() {
        let mut pump = pump();
        pump.doc = json!({"spaces": [{"id": "sp1", "name": "home", "tabs": [{"id": "tb1", "name": "",
            "root": {"id": "p1", "type": "block", "content": {"terminal": "vps/t1"}}}]}]});
        event(
            &mut pump,
            "created",
            "vps/t1",
            json!({"address": "vps/t1", "state": "live", "pid": 7}),
        );
        let view = view(&mut pump);
        assert_eq!(view["workspaces"].as_array().unwrap().len(), 1);
        assert_eq!(view["panes"][0]["id"], "p1");
        assert_eq!(pump.docs.pane_of["vps/t1"], "p1");
    }

    #[test]
    fn a_remote_terminal_is_never_claimed_as_a_local_agent() {
        let mut pump = pump();
        let record = json!({"address": "vps/t1", "state": "live", "pid": 7,
            "foreground": {"pid": 4242, "name": "omp", "argv": ["omp"], "cwd": "/w"},
            "labels": {"herdline.agent": "omp", "herdline.session_file": "/home/u/.omp/agent/sessions/x/a.jsonl",
                "herdline.session_id": "abc-1", "herdline.pid": "4242"}});
        event(&mut pump, "created", "vps/t1", record);
        assert!(pump.claims.current.is_empty());
        assert!(pump.claims.targets.is_empty());
        let view = view(&mut pump);
        assert_eq!(view["panes"][0]["chat"], "identity_unknown");
    }
}
