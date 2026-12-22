//! The `herdline-tern` thread: owns the poll schedule, the view, the
//! captured screens and every libghostty terminal. Tern's CLI answers one
//! question per call, so the thread asks only when something may have
//! changed: on an event hint (debounced), on a timer that backs off while
//! nothing changes, and for screens only while the app shows a terminal.
//! After input the screen is read again at once and in a short burst, so a
//! keystroke shows within a read or two.
//!
//! Where the daemon's own socket can be reached (over the route's SSH
//! session) the visible panes are live instead: each one is a connection
//! speaking the daemon's protocol, [`Live`], and the CLI only lists, edits and
//! reads the panes that have no ready connection.

use super::{
    Command, Incoming, Shared,
    host::{self, Runner},
    live::Live,
    model::{self, Inspect, Process},
    stream::{self, Size, Wire},
    view::{self, Focus, Input, View},
};
use crate::{
    Error, Result,
    composer::PaneScroll,
    herdr_core::layout::{self, Part},
    render::{Rect, RenderFrame},
    screen::{self, Reader},
    session::UiEvent,
    ssh::{self, Route},
    theme::Theme,
    util::lock,
};
use crossbeam_channel::{Receiver, bounded, select};
use herdr_client::{ConnectOptions, protocol::ClientPaneInputEvent};
use libghostty_vt::{Terminal, terminal::Options};
use serde_json::{Value, json};
use std::{
    collections::{HashMap, HashSet},
    sync::{Arc, atomic::Ordering},
    time::{Duration, Instant},
};

/// How long the host may take to say hello (the CLI's version).
const HELLO_WAIT: Duration = Duration::from_secs(20);
/// The first and the slowest gap between polls with no event.
const POLL_FAST: Duration = Duration::from_secs(2);
const POLL_SLOW: Duration = Duration::from_secs(4);
/// An event hint waits this long for the burst it belongs to.
const DEBOUNCE: Duration = Duration::from_millis(200);
/// Polls never run closer than this, whatever the events say.
const MIN_GAP: Duration = Duration::from_millis(400);
/// Screen polls while a pane is visible: busy, and after it stayed the same.
const CAPTURE_FAST: Duration = Duration::from_millis(500);
const CAPTURE_SLOW: Duration = Duration::from_millis(1500);
const CAPTURE_QUIET: u32 = 4;
/// After input: screens are read this often, for this many reads.
const CAPTURE_BURST: Duration = Duration::from_millis(100);
const BURST_READS: u32 = 10;
/// Frames re-sent after the panes shown change.
const REPAINTS: u32 = 3;
/// Panes captured in one call, the most the phone can lay out anyway.
const CAPTURE_PANES: usize = 8;
/// Consecutive failed polls before the link counts as lost.
const FAILURES: u32 = 3;
const SCROLLBACK: usize = 0;
/// Event lines waiting for the pump.
const LINES: usize = 256;

/// What decides whether a pane's foreground process must be read again.
#[derive(Debug, Clone, PartialEq, Eq)]
struct Signature {
    program: Option<String>,
    title: Option<String>,
    exited: Option<i64>,
    /// omp moving to another session file is often another omp process.
    omp_session_file: Option<String>,
    /// Waking or hibernating changes whether a live foreground process exists.
    hibernated: bool,
}

/// The session id in an omp session file's name (`<time>_<id>.jsonl`).
fn session_of(file: &str) -> Option<&str> {
    file.rsplit('/')
        .next()
        .and_then(|name| name.strip_suffix(".jsonl"))
        .and_then(|name| name.rsplit_once('_').map(|(_, id)| id))
        .filter(|id| crate::transcript::session_id(id))
}

/// A foreground that sent Tern surfaces in its own output: where its
/// environment could not be read, that proves an omp native, held until the
/// foreground changes. An environment read wins, as a classic omp may paint a
/// transcript's escape bytes raw. Whether it changed.
pub(super) fn surfaced_native(process: Option<&mut Process>) -> bool {
    match process {
        Some(process) if host::base(&process.name) == "omp" && process.screen.is_none() => {
            process.screen = Some(model::Screen {
                native: true,
                choice: None,
            });
            true
        }
        _ => false,
    }
}

struct Screen {
    text: String,
    frame: RenderFrame,
}

pub(super) struct Pump {
    shared: Arc<Shared>,
    runner: Arc<dyn Runner>,
    theme: Theme,
    reader: Reader,
    size: (u16, u16),
    /// The pixel size of one cell, which a live pane is told.
    cell: (u32, u32),
    /// The panes' own connections, when the host's daemon can be spoken to.
    live: Option<Live>,
    wire: Receiver<Wire>,
    boot: String,
    /// The daemon's identity on the host; a different one is a restart.
    token: String,
    version: String,
    inspect: Inspect,
    foreground: HashMap<String, (Signature, Option<Process>)>,
    omp_files: HashSet<String>,
    seqs: HashMap<String, u64>,
    states: HashMap<String, &'static str>,
    changes: u64,
    focus: Focus,
    view: Option<View>,
    revision: u64,
    visible: bool,
    screens: HashMap<String, Screen>,
    failures: u32,
    interval: Duration,
    next_poll: Instant,
    last_poll: Instant,
    hint: Option<Instant>,
    next_capture: Instant,
    quiet_captures: u32,
    /// Reads left of the quick burst that follows input.
    burst: u32,
    /// Frames still to be sent although the screens did not change: the app may
    /// not be showing the pane it just switched to when the first one lands.
    repaint: u32,
    /// Panes whose agent finished a turn since the phone last looked at them.
    finished: HashSet<String>,
    /// The agent panes working at the last listing.
    was_working: HashSet<String>,
    shown: Vec<String>,
    ended: bool,
}

fn failure(error: &Error, version: &str) -> UiEvent {
    match error {
        Error::TernMissing => UiEvent::TernMissing,
        Error::TernNotRunning => UiEvent::Disconnected {
            reason: "tern_not_running".to_owned(),
        },
        // Tern answered in a shape this build does not read: update the app.
        Error::TernProtocol(_) => UiEvent::VersionMismatch {
            daemon_outdated: false,
            server_version: Some(version.to_owned()),
        },
        error => {
            crate::session::connector_refusal(error).unwrap_or_else(|| UiEvent::Disconnected {
                reason: error.to_string(),
            })
        }
    }
}

/// The first line the host printed that is the connect command's own.
fn hello(lines: &Receiver<Incoming>, shared: &Shared) -> Result<String> {
    let deadline = Instant::now() + HELLO_WAIT;
    loop {
        if shared.stop.load(Ordering::Acquire) {
            return Err(Error::Cancelled);
        }
        let left = deadline.saturating_duration_since(Instant::now());
        if left.is_zero() {
            return Err(Error::Timeout);
        }
        match lines.recv_timeout(left.min(Duration::from_millis(250))) {
            Ok(Incoming::Line(line)) => {
                if line.contains(host::NOT_INSTALLED) {
                    return Err(Error::TernMissing);
                }
                if let Some(version) = line.strip_prefix(host::HELLO) {
                    return Ok(version.trim().to_owned());
                }
            }
            Ok(Incoming::Ended) | Err(crossbeam_channel::RecvTimeoutError::Disconnected) => {
                return Err(Error::SshClosed);
            }
            Err(crossbeam_channel::RecvTimeoutError::Timeout) => {}
        }
    }
}

pub(super) fn run(
    shared: Arc<Shared>,
    route: Route,
    options: ConnectOptions,
    theme: Theme,
    commands: Receiver<Command>,
    prompter: ssh::Prompter,
) {
    let opened = ssh::open_command(route, host::connect_command(), &shared.stop, Some(prompter));
    let (stream, exec) = match opened {
        Ok(opened) => {
            crate::attach::sweep(opened.1.clone());
            opened
        }
        Err(error) => {
            shared.emit(failure(&error, ""));
            return;
        }
    };
    let (lines_tx, lines) = bounded(LINES);
    let reader = match stream.try_clone() {
        Ok(reader) => reader,
        Err(error) => {
            shared.emit(failure(&error.into(), ""));
            return;
        }
    };
    *lock(&shared.closer) = Some(stream);
    if let Err(error) = super::read_lines(reader, lines_tx) {
        shared.emit(failure(&error, ""));
        return;
    }
    let runner: Arc<dyn Runner> = Arc::new(exec);
    drive(shared, runner, lines, commands, options, theme);
}

/// The backend over any [`Runner`] and a stream of event lines: what `run`
/// does once SSH is up, and what the tests drive without it.
pub(super) fn drive(
    shared: Arc<Shared>,
    runner: Arc<dyn Runner>,
    lines: Receiver<Incoming>,
    commands: Receiver<Command>,
    options: ConnectOptions,
    theme: Theme,
) {
    let said = match hello(&lines, &shared) {
        Ok(said) => said,
        Err(error) => {
            shared.emit(failure(&error, ""));
            return;
        }
    };
    let version = model::version(&said)
        .map(|(major, minor, patch)| format!("{major}.{minor}.{patch}"))
        .unwrap_or(said);
    let reader = match Reader::new() {
        Ok(reader) => reader,
        Err(error) => {
            shared.emit(failure(&error, &version));
            return;
        }
    };
    let now = Instant::now();
    let mut pump = Pump {
        shared,
        runner,
        theme,
        reader,
        size: (
            options.surface_size.cols.max(1),
            options.surface_size.rows.max(1),
        ),
        cell: (options.cell_width_px, options.cell_height_px),
        live: None,
        wire: crossbeam_channel::never(),
        boot: String::new(),
        token: String::new(),
        version,
        inspect: Inspect::default(),
        foreground: HashMap::new(),
        omp_files: HashSet::new(),
        seqs: HashMap::new(),
        states: HashMap::new(),
        changes: 0,
        focus: Focus::default(),
        view: None,
        revision: 0,
        visible: false,
        screens: HashMap::new(),
        failures: 0,
        interval: POLL_FAST,
        next_poll: now,
        last_poll: now,
        hint: None,
        next_capture: now,
        quiet_captures: 0,
        burst: 0,
        repaint: 0,
        finished: HashSet::new(),
        was_working: HashSet::new(),
        shown: Vec::new(),
        ended: false,
    };
    if let Err(error) = pump.start() {
        pump.shared.emit(failure(&error, &pump.version));
        return;
    }
    pump.run(&lines, &commands);
}

impl Pump {
    /// The first poll, which decides whether there is a Tern to show.
    fn start(&mut self) -> Result<()> {
        let (token, inspect) = host::inspect(&*self.runner)?;
        let mut epoch = [0; 16];
        getrandom::fill(&mut epoch).map_err(Error::Random)?;
        // Pane ids restart with the daemon: the boot names its run, and the
        // epoch keeps a draft of an earlier link of this phone from matching.
        self.boot = format!("tern-{token}-{:032x}", u128::from_le_bytes(epoch));
        self.token = token;
        *lock(&self.shared.boot) = Some(self.boot.clone());
        *lock(&self.shared.runner) = Some(self.runner.clone());
        *lock(&self.shared.exec) = self.runner.exec();
        self.choose_transport();
        self.shared.emit(UiEvent::Connected {
            server_version: self.version.clone(),
            backend: "tern",
            capabilities: super::capabilities(self.live.is_some()),
        });
        self.apply(inspect)
    }

    /// Protocol first, CLI as the fallback: the daemon's socket is used when the
    /// host has one this client can say hello to. Says which in the log.
    fn choose_transport(&mut self) {
        let reason = match host::socket(&*self.runner) {
            Ok(Some(path)) => match stream::probe(&*self.runner, &path) {
                Ok(()) => {
                    tracing::info!(socket = %path, "tern transport: protocol (live panes over the daemon socket)");
                    let live = Live::new(self.runner.clone(), path);
                    self.wire = live.receiver();
                    self.live = Some(live);
                    return;
                }
                Err(error) => format!("the daemon socket did not answer: {error}"),
            },
            Ok(None) => "the host has no daemon socket to reach".to_owned(),
            Err(error) => format!("the socket could not be looked up: {error}"),
        };
        tracing::info!(%reason, "tern transport: CLI (screens read with `tern capture`)");
    }

    fn run(&mut self, lines: &Receiver<Incoming>, commands: &Receiver<Command>) {
        let wire = self.wire.clone();
        self.run_loop(lines, commands, &wire);
        if let Some(live) = &mut self.live {
            live.shutdown();
        }
    }

    fn run_loop(
        &mut self,
        lines: &Receiver<Incoming>,
        commands: &Receiver<Command>,
        wire: &Receiver<Wire>,
    ) {
        while !self.ended {
            if self.shared.stop.load(Ordering::Acquire) {
                self.end("disconnected".to_owned());
                break;
            }
            select! {
                recv(lines) -> incoming => match incoming {
                    Ok(Incoming::Line(line)) => self.line(&line),
                    Ok(Incoming::Ended) | Err(_) => {
                        let stopped = self.runner_says_stopped();
                        self.end(if stopped { "tern_not_running" } else { "disconnected" }.to_owned());
                    }
                },
                recv(commands) -> command => match command {
                    Ok(command) => self.take(command, commands),
                    Err(_) => self.end("disconnected".to_owned()),
                },
                recv(wire) -> message => {
                    if let Ok(message) = message {
                        self.wire_in(message, wire);
                    }
                },
                default(Duration::from_millis(100)) => {}
            }
            if self.ended {
                break;
            }
            self.tick();
        }
    }

    /// Whether the stream ended because the daemon did: Tern's own last line.
    fn runner_says_stopped(&self) -> bool {
        self.shared.daemon_stopped.load(Ordering::Acquire)
    }

    fn end(&mut self, reason: String) {
        if !self.ended {
            self.ended = true;
            self.shared.emit(UiEvent::Disconnected { reason });
        }
    }

    /// One line of `tern events`: a change hint, a bell, or the CLI's last words.
    fn line(&mut self, line: &str) {
        if line.contains("the session daemon stopped") {
            self.shared.daemon_stopped.store(true, Ordering::Release);
            return;
        }
        match model::event_kind(line).as_deref() {
            None | Some("client_connected" | "client_left" | "pane_resized") => {}
            Some("bell") => self.shared.emit(UiEvent::Bell),
            Some(_) => {
                if self.hint.is_none() {
                    self.hint = Some(Instant::now() + DEBOUNCE);
                }
            }
        }
    }

    fn tick(&mut self) {
        let now = Instant::now();
        let hinted = self.hint.is_some_and(|due| now >= due);
        if (hinted || now >= self.next_poll) && now.duration_since(self.last_poll) >= MIN_GAP {
            self.hint = None;
            self.poll();
        }
        if self.ended {
            return;
        }
        self.keep_live();
        if self.visible && Instant::now() >= self.next_capture {
            self.capture();
        }
    }

    /// Connect the panes the phone shows, and let go of the rest.
    fn keep_live(&mut self) {
        if self.live.is_none() {
            return;
        }
        let wanted: Vec<(String, (u16, u16))> = if self.visible {
            let placed = self.placed();
            placed
                .iter()
                .take(CAPTURE_PANES)
                .map(|(id, _)| {
                    let size = self
                        .inspect
                        .panes
                        .iter()
                        .find(|info| info.pane.0 == *id)
                        .map_or((80, 24), |info| (info.cols, info.rows));
                    (id.clone(), size)
                })
                .collect()
        } else {
            Vec::new()
        };
        let now = Instant::now();
        let Some(live) = self.live.as_mut() else {
            return;
        };
        live.sync(
            &wanted,
            Size {
                cols: self.size.0,
                rows: self.size.1,
                cell: self.cell,
            },
            self.visible,
            now,
        );
        let lost = live.tick(now);
        self.lost(lost);
    }

    /// Connections that ended: the CLI reads those panes meanwhile.
    fn lost(&mut self, lost: Vec<super::live::Lost>) {
        if lost.is_empty() {
            return;
        }
        for lost in &lost {
            tracing::warn!(pane = %lost.pane, why = %lost.why, "tern live pane lost; reading it with the CLI");
        }
        if self.live.as_ref().is_some_and(|live| !live.on()) {
            tracing::info!("tern transport: CLI (the daemon socket kept failing)");
        }
        self.next_capture = Instant::now();
        self.quiet_captures = 0;
    }

    /// One message from a pane's connection, and whatever else is already waiting.
    fn wire_in(&mut self, first: Wire, wire: &Receiver<Wire>) {
        let now = Instant::now();
        let mut lost = Vec::new();
        let Some(live) = self.live.as_mut() else {
            return;
        };
        let mut next = Some(first);
        for _ in 0..256 {
            let Some(message) = next.take() else { break };
            lost.extend(live.handle(message, &self.theme, now));
            next = wire.try_recv().ok();
        }
        // More than a batch waiting: handled on the next turn of the loop.
        if let Some(message) = next {
            lost.extend(live.handle(message, &self.theme, now));
        }
        let surfaced = live.surfaced();
        let attention = live.take_attention();
        self.lost(lost);
        let mut changed = false;
        for id in surfaced {
            if let Some((_, process)) = self.foreground.get_mut(&id) {
                changed |= surfaced_native(process.as_mut());
            }
        }
        if let Some(panes) = attention {
            for item in panes {
                let id = item.pane.to_string();
                let next_state = match item.state {
                    2 => Some("working"),
                    3 => Some("blocked"),
                    4 => Some("done"),
                    5 => Some("error"),
                    1 => Some("idle"),
                    _ => None,
                };
                if let Some(word) = next_state
                    && self.states.get(&id).copied() != Some(word)
                {
                    self.states.insert(id, word);
                    changed = true;
                    if self.hint.is_none() {
                        self.hint = Some(Instant::now() + Duration::from_millis(50));
                    }
                }
            }
        }
        if changed {
            self.publish();
        }
        self.show_live();
    }

    /// Draw the live panes whose terminal changed.
    fn show_live(&mut self) {
        // Terminals keep up with the stream while nothing is on screen; a frame is
        // read when the phone looks again.
        if !self.visible {
            return;
        }
        let Some(live) = self.live.as_mut() else {
            return;
        };
        let frames = live.frames(&mut self.reader, &self.theme);
        if frames.is_empty() {
            return;
        }
        for (id, frame) in frames {
            self.screens.insert(
                id,
                Screen {
                    text: String::new(),
                    frame,
                },
            );
        }
        self.quiet_captures = 0;
        let placed = self.placed();
        self.render(&placed);
    }

    /// Read the structure again and publish what changed.
    fn poll(&mut self) {
        self.last_poll = Instant::now();
        let result = host::inspect(&*self.runner).and_then(|(token, inspect)| {
            if token != self.token {
                return Err(Error::CoreError {
                    kind: "link".to_owned(),
                    message: "core_restarted".to_owned(),
                });
            }
            self.apply(inspect)
        });
        match result {
            Ok(()) => self.failures = 0,
            Err(Error::CoreError { kind, message }) if kind == "link" => self.end(message),
            Err(error @ (Error::SshClosed | Error::TernMissing | Error::Cancelled)) => {
                self.end(error.to_string());
            }
            Err(Error::TernNotRunning) => self.end("tern_not_running".to_owned()),
            Err(error) => {
                self.failures += 1;
                tracing::warn!(%error, failures = self.failures, "tern poll failed");
                if self.failures >= FAILURES {
                    self.end(error.to_string());
                } else {
                    self.next_poll = Instant::now() + POLL_FAST;
                }
            }
        }
    }

    /// Take a fresh listing: refresh what depends on it, rebuild the view.
    fn apply(&mut self, inspect: Inspect) -> Result<()> {
        let panes: Vec<_> = inspect
            .sessions
            .iter()
            .flat_map(|session| &session.tabs)
            .flat_map(|tab| &tab.blocks)
            .map(|block| block.id.0.clone())
            .collect();
        let live: HashSet<&str> = panes.iter().map(String::as_str).collect();
        self.foreground.retain(|id, _| live.contains(id.as_str()));
        self.screens.retain(|id, _| live.contains(id.as_str()));
        self.seqs.retain(|id, _| live.contains(id.as_str()));
        self.states.retain(|id, _| live.contains(id.as_str()));
        // Which panes' foreground process to read again.
        let mut stale = Vec::new();
        let hibernated_ids: HashSet<&str> = inspect
            .sessions
            .iter()
            .flat_map(|s| s.tabs.iter())
            .flat_map(|t| t.blocks.iter())
            .filter(|b| b.hibernated)
            .map(|b| b.id.0.as_str())
            .collect();
        for info in &inspect.panes {
            let id = info.pane.0.as_str();
            if !live.contains(id) {
                continue;
            }
            let signature = Signature {
                program: info.program.clone(),
                title: info.title.clone(),
                exited: info.exited,
                omp_session_file: info.omp_session_file.clone(),
                hibernated: hibernated_ids.contains(id),
            };
            match self.foreground.get(id) {
                Some((held, _)) if *held == signature => {}
                _ => {
                    if info.exited.is_some() {
                        self.foreground.insert(id.to_owned(), (signature, None));
                    } else {
                        stale.push((id.to_owned(), signature));
                    }
                }
            }
        }
        if !stale.is_empty() {
            let ids: Vec<String> = stale.iter().map(|(id, _)| id.clone()).collect();
            let mut found = host::processes(&*self.runner, &ids)?;
            for (id, signature) in stale {
                let process = found.remove(&id).flatten();
                self.foreground.insert(id, (signature, process));
            }
        }
        // Sessions Chat may read, checked once per file on the host. omp names its file
        // at start and writes it only with the first turn: an unwritten one counts too.
        // Hibernated OMP panes keep their `omp_session_file` on `PaneInfo` (and/or
        // `--resume=<file>` in `block.command`) while asleep.
        let mut unknown: Vec<(String, String, Vec<String>)> = inspect
            .panes
            .iter()
            .filter(|info| info.exited.is_none())
            .filter_map(|info| {
                let file = info.omp_session_file.as_deref()?;
                if self.omp_files.contains(file) {
                    return None;
                }
                let argv = match self.foreground.get(&info.pane.0) {
                    Some((_, Some(process))) if host::base(&process.name) == "omp" => {
                        process.argv.clone()
                    }
                    _ if info.hibernated => vec!["omp".to_owned()],
                    _ => return None,
                };
                Some((file.to_owned(), session_of(file)?.to_owned(), argv))
            })
            .collect();
        for session in &inspect.sessions {
            for tab in &session.tabs {
                for block in &tab.blocks {
                    if let Some(file) = model::hibernated_omp_file(block)
                        && !self.omp_files.contains(file)
                        && !unknown.iter().any(|(seen, _, _)| seen == file)
                        && let Some(sid) = session_of(file)
                    {
                        unknown.push((file.to_owned(), sid.to_owned(), vec!["omp".to_owned()]));
                    }
                }
            }
        }
        if !unknown.is_empty() {
            self.omp_files
                .extend(host::readable_sessions(&*self.runner, &unknown)?);
        }
        self.inspect = inspect;
        self.publish();
        Ok(())
    }

    /// What Chat and the composer read, from the listing: each pane's status and
    /// agent, and for a pane whose omp reports a session file that exists, the
    /// instance Chat reads. Answers the panes Chat reads.
    fn publish_index(&mut self) -> HashSet<String> {
        let mut chat = HashSet::new();
        let mut index = lock(&self.shared.index);
        index.status.clear();
        index.agents.clear();
        let mut instances = HashMap::new();
        let mut working = HashSet::new();
        let blocks: HashMap<&str, &model::Block> = self
            .inspect
            .sessions
            .iter()
            .flat_map(|s| s.tabs.iter())
            .flat_map(|t| t.blocks.iter())
            .map(|b| (b.id.0.as_str(), b))
            .collect();
        for info in &self.inspect.panes {
            let id = info.pane.0.as_str();
            let block = blocks.get(id).copied();
            let process = self
                .foreground
                .get(id)
                .and_then(|(_, process)| process.as_ref());
            let word = view::status(Some(info), info.exited, self.finished.contains(id));
            if let Some(word) = word {
                index.status.insert(id.to_owned(), word);
            }
            if matches!(word, Some("working" | "blocked")) && info.omp_session_file.is_some() {
                working.insert(id.to_owned());
            }
            if let Some(file) = info
                .omp_session_file
                .as_deref()
                .filter(|file| self.omp_files.contains(*file))
                && let Some(process) = process.filter(|process| {
                    host::base(&process.name) == "omp" && process.pid > 0 && info.exited.is_none()
                })
                && let Some(session_id) = session_of(file)
                && let Ok(pid) = u32::try_from(process.pid)
            {
                index.agents.insert(id.to_owned(), "omp".to_owned());
                chat.insert(id.to_owned());
                instances.insert(
                    id.to_owned(),
                    crate::transcript::Core {
                        identity: crate::transcript::Identity {
                            pane_id: id.to_owned(),
                            terminal_id: id.to_owned(),
                            pid: Some(pid),
                            path: file.to_owned(),
                            agent: crate::agent::Agent::Omp,
                            source: "herdline-tern:omp".to_owned(),
                            kind: "path".to_owned(),
                            start: None,
                        },
                        session_id: session_id.to_owned(),
                        argv: process.argv.clone(),
                        status: word.unwrap_or("unknown").to_owned(),
                        session: self.shared.session.clone(),
                        run: None,
                        host_state: None,
                        resolved: None,
                    },
                );
            } else if info.exited.is_none()
                && ((info.hibernated && info.omp_session_file.is_some())
                    || block.is_some_and(model::is_hibernated_omp))
            {
                index.agents.insert(id.to_owned(), "omp".to_owned());
                let file = info
                    .omp_session_file
                    .as_deref()
                    .or_else(|| block.and_then(model::hibernated_omp_file));
                if let Some(file) = file.filter(|file| self.omp_files.contains(*file))
                    && let Some(session_id) = session_of(file)
                {
                    chat.insert(id.to_owned());
                    instances.insert(
                        id.to_owned(),
                        crate::transcript::Core {
                            identity: crate::transcript::Identity {
                                pane_id: id.to_owned(),
                                terminal_id: id.to_owned(),
                                pid: None,
                                path: file.to_owned(),
                                agent: crate::agent::Agent::Omp,
                                source: "herdline-tern:omp:hibernated".to_owned(),
                                kind: "path".to_owned(),
                                start: None,
                            },
                            session_id: session_id.to_owned(),
                            argv: vec!["omp".to_owned()],
                            status: "idle".to_owned(),
                            session: self.shared.session.clone(),
                            run: None,
                            host_state: None,
                            resolved: None,
                        },
                    );
                }
            }
        }
        index.instances = instances;
        drop(index);
        // A turn that ended while the phone was elsewhere reads as done until it looks or types.
        for id in self.was_working.difference(&working) {
            if self
                .inspect
                .panes
                .iter()
                .any(|info| info.pane.0 == *id && info.exited.is_none())
            {
                self.finished.insert(id.clone());
            }
        }
        self.finished.retain(|id| !working.contains(id));
        self.was_working = working;
        chat
    }

    /// Rebuild the view from what is held; publish it when it differs.
    fn publish(&mut self) {
        let foreground: HashMap<String, Option<Process>> = self
            .foreground
            .iter()
            .map(|(id, (_, process))| (id.clone(), process.clone()))
            .collect();
        // The order of status changes: a pane's number is the change count
        // at which it last moved.
        let mut moved = false;
        for tab in self
            .inspect
            .sessions
            .iter()
            .flat_map(|session| &session.tabs)
        {
            for block in &tab.blocks {
                let info = self.inspect.panes.iter().find(|info| info.pane == block.id);
                let word = view::status(
                    info,
                    info.and_then(|info| info.exited).or(block.exited),
                    self.finished.contains(&block.id.0),
                )
                .unwrap_or("unknown");
                if self.states.insert(block.id.0.clone(), word) != Some(word) {
                    moved = true;
                    self.changes += 1;
                    self.seqs.insert(block.id.0.clone(), self.changes);
                }
            }
        }
        let chat = self.publish_index();
        let next = view::build(
            &Input {
                inspect: &self.inspect,
                foreground: &foreground,
                omp_files: &self.omp_files,
                seqs: &self.seqs,
                finished: &self.finished,
                chat: &chat,
                focus: &self.focus,
                boot: &self.boot,
            },
            self.revision,
        );
        let changed = self.view.as_ref() != Some(&next);
        if changed {
            self.revision += 1;
            let mut next = next;
            next.revision = self.revision;
            match serde_json::to_string(&next) {
                Ok(json) => self.shared.out.publish_view(json),
                Err(error) => tracing::warn!(%error, "tern view not encoded"),
            }
            self.view = Some(next);
        }
        // Back off while nothing changes; any change starts over.
        self.interval = if changed || moved {
            POLL_FAST
        } else {
            (self.interval + Duration::from_secs(1)).min(POLL_SLOW)
        };
        self.next_poll = Instant::now() + self.interval;
        if changed && self.visible {
            self.next_capture = Instant::now();
        }
    }

    /// The panes the phone shows now, in the phone's grid.
    fn placed(&self) -> Vec<(String, Rect)> {
        let Some(tab) = view::focused_tab(&self.inspect, &self.focus) else {
            return Vec::new();
        };
        let area = Rect {
            x: 0,
            y: 0,
            width: self.size.0,
            height: self.size.1,
        };
        view::place(tab, &self.focus, area)
    }

    /// Read the visible panes' screens, and draw them.
    fn capture(&mut self) {
        let placed = self.placed();
        let ids: Vec<String> = placed
            .iter()
            .take(CAPTURE_PANES)
            .map(|(id, _)| id.clone())
            .collect();
        let was_shown = std::mem::replace(&mut self.shown, ids.clone());
        let mut changed = was_shown != ids;
        // A pane with a ready connection is drawn from the stream, not read.
        let read: Vec<String> = ids
            .iter()
            .filter(|id| !self.live.as_ref().is_some_and(|live| live.ready(id)))
            .cloned()
            .collect();
        let captured = if read.is_empty() {
            Ok(HashMap::new())
        } else {
            host::captures(&*self.runner, &read)
        };
        match captured {
            Ok(texts) => {
                self.failures = 0;
                for id in &ids {
                    let Some(text) = texts.get(id) else { continue };
                    if self
                        .screens
                        .get(id)
                        .is_some_and(|screen| screen.text == *text)
                    {
                        continue;
                    }
                    let Some(info) = self.inspect.panes.iter().find(|info| info.pane.0 == *id)
                    else {
                        continue;
                    };
                    match self.draw(text, info.cols, info.rows) {
                        Ok(frame) => {
                            self.screens.insert(
                                id.clone(),
                                Screen {
                                    text: text.clone(),
                                    frame,
                                },
                            );
                            changed = true;
                        }
                        Err(error) => tracing::warn!(%error, "tern screen not drawn"),
                    }
                }
            }
            Err(error @ (Error::SshClosed | Error::Cancelled)) => {
                self.end(error.to_string());
                return;
            }
            Err(error) => tracing::debug!(%error, "tern capture failed"),
        }
        if changed {
            self.quiet_captures = 0;
            self.render(&placed);
        } else if self.repaint > 0 {
            self.render(&placed);
            self.quiet_captures = self.quiet_captures.saturating_add(1);
        } else {
            self.quiet_captures = self.quiet_captures.saturating_add(1);
        }
        self.burst = self.burst.saturating_sub(1);
        self.repaint = self.repaint.saturating_sub(1);
        self.next_capture = Instant::now()
            + if self.burst > 0 {
                CAPTURE_BURST
            } else if self.quiet_captures >= CAPTURE_QUIET {
                CAPTURE_SLOW
            } else {
                CAPTURE_FAST
            };
    }

    /// `text` (ANSI, as `capture` prints it) in a terminal of the pane's
    /// own size, read back as style runs.
    fn draw(&mut self, text: &str, cols: u16, rows: u16) -> Result<RenderFrame> {
        let mut terminal = Terminal::new(Options {
            cols: cols.max(1),
            rows: rows.max(1),
            max_scrollback: SCROLLBACK,
        })?;
        self.theme.apply(&mut terminal)?;
        let mut bytes = Vec::with_capacity(text.len() + 32);
        // The cursor stays where the text ends, a shell's own place for it: the phone's
        // viewport follows it, so a pane taller than the view never hides its prompt.
        bytes.extend_from_slice(b"\x1b[?25h\x1b[0m\x1b[2J\x1b[H");
        for (index, line) in text.split('\n').enumerate() {
            if index > 0 {
                bytes.extend_from_slice(b"\r\n");
            }
            bytes.extend_from_slice(line.trim_end_matches('\r').as_bytes());
        }
        terminal.vt_write(&bytes);
        self.reader.read(&terminal)
    }

    /// Compose the held screens into the phone's frame and announce it.
    fn render(&mut self, placed: &[(String, Rect)]) {
        let focused = view::focused_tab(&self.inspect, &self.focus)
            .and_then(|tab| view::focused_pane_of(tab, &self.focus));
        let parts: Vec<Part<'_>> = placed
            .iter()
            .map(|(id, rect)| {
                let (mouse_reporting, alternate_screen) = self
                    .live
                    .as_ref()
                    .map_or((false, false), |live| live.flags(id));
                Part {
                    pane: id,
                    rect: *rect,
                    screen: self.screens.get(id).map(|screen| &screen.frame),
                    focused: focused.as_deref() == Some(id.as_str()),
                    mouse_reporting,
                    alternate_screen,
                    scrolled: self.live.as_ref().is_some_and(|live| live.scrolled(id)),
                }
            })
            .collect();
        let colors = (
            screen::argb(self.theme.foreground),
            screen::argb(self.theme.background),
            screen::argb(self.theme.cursor),
        );
        let frame = layout::compose(self.size.0, self.size.1, colors, &parts);
        let scroll: HashMap<String, PaneScroll> = placed
            .iter()
            .map(|(id, rect)| {
                (
                    id.clone(),
                    PaneScroll {
                        scrolled: self.live.as_ref().is_some_and(|live| live.scrolled(id)),
                        rows: u64::from(rect.height),
                    },
                )
            })
            .collect();
        self.shared.out.shown().publish(frame, scroll);
        self.shared.out.announce_frame();
    }

    /// `command`, with the input queued right behind it for the same pane
    /// sent in the same host call: a held key or a fast typist costs one
    /// round trip, not one each.
    fn take(&mut self, command: Command, commands: &Receiver<Command>) {
        let Command::Input { pane, mut events } = command else {
            return self.command(command);
        };
        let mut after = None;
        while let Ok(next) = commands.try_recv() {
            match next {
                Command::Input {
                    pane: next_pane,
                    events: more,
                } if next_pane == pane => events.extend(more),
                other => {
                    after = Some(other);
                    break;
                }
            }
        }
        self.command(Command::Input { pane, events });
        if let Some(other) = after {
            self.command(other);
        }
    }

    /// The pane input goes to: the one named, else the focused one; never
    /// one that has ended or is not listed.
    fn live_pane(&self, pane: Option<&str>) -> Option<String> {
        let id = match pane {
            Some(id) => id.to_owned(),
            None => view::focused_tab(&self.inspect, &self.focus)
                .and_then(|tab| view::focused_pane_of(tab, &self.focus))?,
        };
        let exited = self
            .inspect
            .panes
            .iter()
            .find(|info| info.pane.0 == id)
            .map(|info| info.exited.is_some())?;
        (!exited).then_some(id)
    }

    /// Send input to a pane and start the quick screen reads that follow it.
    fn send_input(&mut self, pane: &str, events: &[ClientPaneInputEvent]) -> Result<()> {
        // Over the pane's own connection the answer comes back as output, with no read to ask for.
        if self
            .live
            .as_mut()
            .is_some_and(|live| live.input(pane, events))
        {
            self.finished.remove(pane);
            return Ok(());
        }
        let ops = host::input_ops(events);
        let sent = host::send(&*self.runner, pane, &ops);
        // Read the screen at once, and in a burst while it settles.
        self.next_capture = Instant::now();
        self.burst = BURST_READS;
        self.quiet_captures = 0;
        if sent.is_ok() {
            // Whatever a finished turn wanted to say, the user is here now.
            self.finished.remove(pane);
        }
        sent
    }

    fn command(&mut self, command: Command) {
        match command {
            Command::Input { pane, events } => {
                let Some(pane) = self.live_pane(pane.as_deref()) else {
                    return;
                };
                if let Err(error) = self.send_input(&pane, &events) {
                    tracing::warn!(%error, "tern input not sent");
                    self.shared.emit(UiEvent::Rejected {
                        request_id: None,
                        reason: error.to_string(),
                    });
                }
            }
            Command::Typed {
                receipt,
                pane,
                events,
            } => {
                let sent = match self.live_pane(Some(&pane)) {
                    Some(pane) => self.send_input(&pane, &events),
                    None => Err(Error::PaneGone),
                };
                crate::hold::holds().answered(self.shared.link, &receipt);
                match sent {
                    Ok(()) => self.answer(&receipt, json!({})),
                    Err(error) => self.refuse(&receipt, "missing", &error.to_string()),
                }
            }
            Command::Request { id, method, params } => self.request(&id, &method, &params),
            Command::Resize(size, cell) => {
                self.size = size;
                self.cell = cell;
                if let Some(live) = self.live.as_mut() {
                    // The panes take the phone's size: no more fixed 80x24.
                    let lost = live.resize(
                        Size {
                            cols: size.0,
                            rows: size.1,
                            cell,
                        },
                        Instant::now(),
                    );
                    self.lost(lost);
                }
                if self.visible {
                    // The held screens fit the new grid now: the phone gets a frame
                    // of that size even when the host's text has not changed.
                    let placed = self.placed();
                    self.render(&placed);
                    self.next_capture = Instant::now();
                }
            }
            Command::Touch { pane, events } => {
                // A tap or a wheel reaches only a pane with its own connection: the
                // CLI has no way to scroll, and a tap on a shell means nothing.
                if let Some(live) = self.live.as_mut() {
                    if live.scroll(&pane, &events, Instant::now()) {
                        self.show_live();
                    } else {
                        live.input(&pane, &events);
                    }
                }
            }
            Command::Visible(visible) => self.show(visible),
            Command::Theme(theme) => {
                self.theme = theme;
                // Screens keep their old colours until their text changes.
                self.screens.clear();
                if let Some(live) = self.live.as_mut() {
                    live.set_theme(&self.theme);
                }
                self.show_live();
                if self.visible {
                    self.next_capture = Instant::now();
                }
            }
            Command::Liveness => {
                self.next_poll = Instant::now();
                self.last_poll = Instant::now() - MIN_GAP;
            }
            Command::Reread(pane) => {
                self.foreground.remove(&pane);
                self.next_poll = Instant::now();
                self.last_poll = Instant::now() - MIN_GAP;
            }
            Command::Disconnect => self.end("disconnected".to_owned()),
        }
    }

    fn show(&mut self, visible: bool) {
        if visible && !self.visible {
            self.next_capture = Instant::now();
        }
        if !visible {
            self.shown.clear();
        }
        self.visible = visible;
        if visible {
            // Screens held before the phone looked away may be older than the terminals.
            if let Some(live) = self.live.as_mut() {
                live.touch_all();
            }
            self.show_live();
            self.next_capture = Instant::now();
            self.quiet_captures = 0;
            self.repaint = REPAINTS;
            self.burst = self.burst.max(REPAINTS);
            // The phone is looking: a finished turn is seen.
            if let Some(pane) = self.live_pane(None) {
                self.finished.remove(&pane);
            }
        }
    }

    /// One of the app's edits as the Tern verb that does it. The listing is
    /// read again before the answer, so the app finds what it made.
    fn edit(&mut self, id: &str, method: &str, params: &Value) {
        let word = |key: &str| params[key].as_str().unwrap_or_default().to_owned();
        let focus = params["focus"].as_bool().unwrap_or(true);
        let runner = self.runner.clone();
        let done = |outcome: Result<Value>| outcome;
        let outcome: Result<Value> = match method {
            "workspace.create" => {
                let name = Some(word("label"))
                    .filter(|name| !name.trim().is_empty())
                    .unwrap_or_else(|| self.fresh_session_name());
                let launch = host::Launch {
                    cwd: Some(word("cwd")),
                    command: Vec::new(),
                };
                host::new_session(&*runner, name.trim(), &launch).and_then(|made| {
                    let (Some(session), Some(tab), Some(block)) = (made.session, made.tab, made.block)
                    else {
                        return Err(Error::TernProtocol("new session answered no ids".into()));
                    };
                    if focus {
                        self.focus.space = Some(session.0.clone());
                        self.focus.tabs.insert(session.0.clone(), tab.0.clone());
                        self.focus.panes.insert(tab.0.clone(), block.0.clone());
                    }
                    Ok(json!({
                        "workspace": {"workspace_id": session.0, "label": name.trim(), "focused": focus},
                        "tab": {"tab_id": tab.0},
                        "root_pane": {"pane_id": block.0, "terminal_id": block.0},
                    }))
                })
            }
            "workspace.rename" => {
                host::rename(&*runner, &word("workspace_id"), word("label").trim())
                    .map(|()| json!({}))
            }
            "workspace.close" => {
                host::kill_session(&*runner, &word("workspace_id")).map(|()| json!({}))
            }
            "tab.create" => {
                let space = word("workspace_id");
                host::new_tab(&*runner, &space, &host::Launch::default()).and_then(|made| {
                    let (Some(tab), Some(block)) = (made.tab, made.block) else {
                        return Err(Error::TernProtocol("new tab answered no ids".into()));
                    };
                    let label = word("label");
                    if !label.trim().is_empty() {
                        host::rename(&*runner, &block.0, label.trim())?;
                    }
                    if focus {
                        self.focus.space = Some(space.clone());
                        self.focus.tabs.insert(space, tab.0.clone());
                        self.focus.panes.insert(tab.0.clone(), block.0.clone());
                    }
                    Ok(json!({
                        "tab": {"tab_id": tab.0},
                        "root_pane": {"pane_id": block.0, "terminal_id": block.0},
                    }))
                })
            }
            "tab.rename" => {
                let tab = word("tab_id");
                match self.first_block_of(&tab) {
                    Some(block) => {
                        host::rename(&*runner, &block, word("label").trim()).map(|()| json!({}))
                    }
                    None => return self.refuse(id, "missing", "missing"),
                }
            }
            "tab.close" => {
                let tab = word("tab_id");
                let blocks = self.blocks_of(&tab);
                if blocks.is_empty() {
                    return self.refuse(id, "missing", "missing");
                }
                blocks
                    .iter()
                    .try_for_each(|block| host::close(&*runner, block))
                    .map(|()| json!({}))
            }
            "pane.close" => host::close(&*runner, &word("pane_id")).map(|()| json!({})),
            _ => {
                let pane = word("target_pane_id");
                host::split(
                    &*runner,
                    &pane,
                    &word("direction"),
                    &host::Launch::default(),
                )
                .and_then(|made| {
                    let Some(block) = made.block else {
                        return Err(Error::TernProtocol("split answered no block".into()));
                    };
                    if focus && let Some((space, tab)) = self.place_of(&pane) {
                        self.focus.zoomed.remove(&tab);
                        self.focus.tabs.insert(space.clone(), tab.clone());
                        self.focus.space = Some(space);
                        self.focus.panes.insert(tab, block.0.clone());
                    }
                    Ok(json!({"pane": {"pane_id": block.0}}))
                })
            }
        };
        match done(outcome) {
            Ok(result) => {
                // The listing as it is now, so the view holds the change before the answer.
                self.last_poll = Instant::now();
                if let Err(error) =
                    host::inspect(&*self.runner).and_then(|(_, inspect)| self.apply(inspect))
                {
                    tracing::warn!(%error, "tern listing not read after an edit");
                }
                self.next_capture = Instant::now();
                self.answer(id, result);
            }
            Err(error) => {
                tracing::warn!(%error, method, "tern edit refused");
                let message = match &error {
                    Error::CoreError { message, .. } => message.clone(),
                    other => other.to_string(),
                };
                self.refuse(id, "refused", &message);
            }
        }
    }

    fn fresh_session_name(&self) -> String {
        (self.inspect.sessions.len() + 1..)
            .map(|n| format!("session {n}"))
            .find(|name| self.inspect.sessions.iter().all(|s| s.name != *name))
            .unwrap_or_else(|| "session".to_owned())
    }

    fn blocks_of(&self, tab: &str) -> Vec<String> {
        self.inspect
            .sessions
            .iter()
            .flat_map(|session| &session.tabs)
            .filter(|t| t.id.0 == tab)
            .flat_map(|t| t.blocks.iter().map(|block| block.id.0.clone()))
            .collect()
    }

    fn first_block_of(&self, tab: &str) -> Option<String> {
        self.blocks_of(tab).into_iter().next()
    }

    fn place_of(&self, pane: &str) -> Option<(String, String)> {
        self.inspect.sessions.iter().find_map(|session| {
            session
                .tabs
                .iter()
                .find(|tab| tab.blocks.iter().any(|block| block.id.0 == pane))
                .map(|tab| (session.id.0.clone(), tab.id.0.clone()))
        })
    }

    fn answer(&self, id: &str, result: Value) {
        self.shared.emit(UiEvent::Response {
            request_id: id.to_owned(),
            response: json!({"id": id, "result": result}),
        });
    }

    fn refuse(&self, id: &str, kind: &str, message: &str) {
        self.shared.emit(UiEvent::Response {
            request_id: id.to_owned(),
            response: json!({"id": id, "error": {"kind": kind, "reason": kind, "message": message}}),
        });
    }

    /// The phone-private methods: focus and zoom. Everything else is a
    /// change to Tern, which this backend never makes.
    fn request(&mut self, id: &str, method: &str, params: &Value) {
        let word = |key: &str| params[key].as_str().unwrap_or_default().to_owned();
        let session_of = |inspect: &Inspect, tab: &str| {
            inspect
                .sessions
                .iter()
                .find(|session| session.tabs.iter().any(|t| t.id.0 == tab))
                .map(|session| session.id.0.clone())
        };
        let place_of = |inspect: &Inspect, pane: &str| {
            inspect.sessions.iter().find_map(|session| {
                session
                    .tabs
                    .iter()
                    .find(|tab| tab.blocks.iter().any(|block| block.id.0 == pane))
                    .map(|tab| (session.id.0.clone(), tab.id.0.clone()))
            })
        };
        match method {
            "workspace.focus" => {
                let space = word("workspace_id");
                if !self.inspect.sessions.iter().any(|s| s.id.0 == space) {
                    return self.refuse(id, "missing", "missing");
                }
                self.focus.space = Some(space);
            }
            "tab.focus" => {
                let tab = word("tab_id");
                let Some(space) = session_of(&self.inspect, &tab) else {
                    return self.refuse(id, "missing", "missing");
                };
                self.focus.tabs.insert(space.clone(), tab);
                self.focus.space = Some(space);
            }
            "pane.focus" => {
                let pane = word("pane_id");
                let Some((space, tab)) = place_of(&self.inspect, &pane) else {
                    return self.refuse(id, "missing", "missing");
                };
                if self
                    .focus
                    .zoomed
                    .get(&tab)
                    .is_some_and(|zoomed| *zoomed != pane)
                {
                    self.focus.zoomed.remove(&tab);
                }
                self.focus.tabs.insert(space.clone(), tab.clone());
                self.focus.space = Some(space);
                self.focus.panes.insert(tab, pane);
            }
            "pane.zoom" => {
                let pane = word("pane_id");
                let Some((space, tab)) = place_of(&self.inspect, &pane) else {
                    return self.refuse(id, "missing", "missing");
                };
                let zoomed = self.focus.zoomed.get(&tab) == Some(&pane);
                let zoom = match params["mode"].as_str() {
                    Some("on" | "zoom" | "zoomed") => true,
                    Some("off" | "unzoom" | "unzoomed") => false,
                    _ => !zoomed,
                };
                if zoom {
                    self.focus.zoomed.insert(tab.clone(), pane.clone());
                } else {
                    self.focus.zoomed.remove(&tab);
                }
                self.focus.tabs.insert(space.clone(), tab.clone());
                self.focus.space = Some(space);
                self.focus.panes.insert(tab, pane);
                self.publish();
                self.next_capture = Instant::now();
                return self.answer(id, json!({"zoomed": zoom}));
            }
            "workspace.create" | "workspace.rename" | "workspace.close" | "tab.create"
            | "tab.rename" | "tab.close" | "pane.split" | "pane.close" => {
                return self.edit(id, method, params);
            }
            _ => return self.refuse(id, "unsupported", "unsupported_backend"),
        }
        self.publish();
        self.next_capture = Instant::now();
        self.repaint = REPAINTS;
        self.burst = self.burst.max(REPAINTS);
        self.answer(id, json!({}));
    }
}
