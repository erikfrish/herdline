//! The `herdline-tern` thread: owns the poll schedule, the view, the
//! captured screens and every libghostty terminal. Tern's CLI answers one
//! question per call, so the thread asks only when something may have
//! changed: on an event hint (debounced), on a timer that backs off while
//! nothing changes, and for screens only while the app shows a terminal.

use super::{
    Command, Incoming, Shared,
    host::{self, Runner},
    model::{self, Inspect, Process},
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
use herdr_client::ConnectOptions;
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
) {
    let (stream, exec) = match ssh::open_command(route, host::connect_command(), &shared.stop) {
        Ok(opened) => opened,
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
        self.shared.emit(UiEvent::Connected {
            server_version: self.version.clone(),
            backend: "tern",
            capabilities: super::capabilities(),
        });
        self.apply(inspect)
    }

    fn run(&mut self, lines: &Receiver<Incoming>, commands: &Receiver<Command>) {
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
                    Ok(command) => self.command(command),
                    Err(_) => self.end("disconnected".to_owned()),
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
        if self.visible && Instant::now() >= self.next_capture {
            self.capture();
        }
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
        for info in &inspect.panes {
            let id = info.pane.0.as_str();
            if !live.contains(id) {
                continue;
            }
            let signature = Signature {
                program: info.program.clone(),
                title: info.title.clone(),
                exited: info.exited,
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
        // omp reports its session file before it has created it.
        let unknown: Vec<String> = inspect
            .panes
            .iter()
            .filter_map(|info| info.omp_session_file.clone())
            .filter(|file| !self.omp_files.contains(file))
            .collect();
        if !unknown.is_empty() {
            self.omp_files
                .extend(host::existing(&*self.runner, &unknown)?);
        }
        self.inspect = inspect;
        self.publish();
        Ok(())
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
                let word = view::status(info, info.and_then(|info| info.exited).or(block.exited))
                    .unwrap_or("unknown");
                if self.states.insert(block.id.0.clone(), word) != Some(word) {
                    moved = true;
                    self.changes += 1;
                    self.seqs.insert(block.id.0.clone(), self.changes);
                }
            }
        }
        let next = view::build(
            &Input {
                inspect: &self.inspect,
                foreground: &foreground,
                omp_files: &self.omp_files,
                seqs: &self.seqs,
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
        match host::captures(&*self.runner, &ids) {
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
        } else {
            self.quiet_captures = self.quiet_captures.saturating_add(1);
        }
        self.next_capture = Instant::now()
            + if self.quiet_captures >= CAPTURE_QUIET {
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
        // No cursor: the mirror is read-only.
        bytes.extend_from_slice(b"\x1b[?25l\x1b[0m\x1b[2J\x1b[H");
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
            .map(|(id, rect)| Part {
                pane: id,
                rect: *rect,
                screen: self.screens.get(id).map(|screen| &screen.frame),
                focused: focused.as_deref() == Some(id.as_str()),
                mouse_reporting: false,
                alternate_screen: false,
                scrolled: false,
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
                        scrolled: false,
                        rows: u64::from(rect.height),
                    },
                )
            })
            .collect();
        self.shared.out.shown().publish(frame, scroll);
        self.shared.out.announce_frame();
    }

    fn command(&mut self, command: Command) {
        match command {
            Command::Request { id, method, params } => self.request(&id, &method, &params),
            Command::Resize(size) => {
                self.size = size;
                if self.visible {
                    self.next_capture = Instant::now();
                }
            }
            Command::Visible(visible) => self.show(visible),
            Command::Theme(theme) => {
                self.theme = theme;
                // Screens keep their old colours until their text changes.
                self.screens.clear();
                if self.visible {
                    self.next_capture = Instant::now();
                }
            }
            Command::Liveness => {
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
            self.next_capture = Instant::now();
            self.quiet_captures = 0;
        }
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
            _ => return self.refuse(id, "unsupported", "unsupported_backend"),
        }
        self.publish();
        self.next_capture = Instant::now();
        self.answer(id, json!({}));
    }
}
