//! The `tern` backend: the Tern daemon on the host (Tern, Stencil's
//! multiplexing terminal), driven through its CLI over the route's SSH
//! session. Nothing is installed on the host: the backend runs `tern
//! inspect`, `process` and `capture` to read, `send`, `new`, `split`,
//! `rename`, `close` and `kill` to act, and keeps one `tern events` stream
//! open as a hint that something changed. Every verb lives in [`host`], so
//! the transport can be swapped without touching the rest.
//!
//! A Tern session is a workspace, a tab a tab, a block a pane. Where the
//! host's daemon socket can be reached over the route's SSH session (a
//! `direct-streamlocal` channel, or a `python3` relay on hosts that forbid
//! forwarding), the panes on screen are live: each is a connection speaking
//! the daemon's own protocol ([`wire`], [`stream`]), a snapshot followed by the
//! pane's raw output fed to a libghostty terminal, and the phone's own
//! columns and rows are the pane's size. Otherwise, and for any pane without
//! a ready connection, panes are drawn from `capture --ansi` snapshots polled
//! only while the app says a terminal is on screen ([`Core::set_visible`]), and
//! fast for a moment after input; there a pane keeps the size Tern gave it.
//! The pump logs which transport a link uses. Chat reads an omp pane's session
//! file and sends through omp's own ingress endpoint, as on herdr-core. Focus
//! and zoom are the phone's own and never touch the desktop window.

pub(crate) mod host;
mod live;
mod model;
mod pump;
mod snapshot;
mod stream;
mod view;
mod wire;

pub(crate) use host::FIND;
pub use host::{LocalRunner, Runner};

use crate::{
    Error, Result, attach,
    chat::{self, ChatHost},
    composer::{Check, Editor, Gate, Program, Refusal},
    delivery, hold, ingress,
    input::{self, Modifiers, Touch},
    launchers,
    render::RenderFrame,
    reply::{NoEndpoint, Stop},
    session::{Config, UiEvent, outbox::Outbox},
    shown::Shown,
    ssh::Exec,
    theme::Theme,
    transcript,
    util::{lock, sh},
};
use crossbeam_channel::{Receiver, Sender, TrySendError, bounded};
use herdr_client::shell_quote;
use herdr_client::{ConnectOptions, protocol::ClientPaneInputEvent};
use serde_json::{Map, Value, json};
use std::collections::HashMap;
use std::{
    io::Read,
    net::Shutdown,
    os::unix::net::UnixStream,
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
    },
    thread,
    time::Duration,
};

/// Rare events waiting for the UI; frames and views never queue here.
const EVENT_CAPACITY: usize = 64;
/// Commands from the UI waiting for the pump; past it they are refused.
const COMMAND_CAPACITY: usize = 64;
/// Longest event line kept while its newline has not arrived.
const LINE_LIMIT: usize = 1 << 20;
/// The reason a call Tern has no verb for is refused with.
const UNSUPPORTED: &str = "unsupported_backend";
/// How long the UI's blocking host calls wait.
const READ_WAIT: Duration = Duration::from_secs(15);
/// A stop waits this long for the status to leave working.
const STOP_WAIT: Duration = Duration::from_secs(10);
/// A launched program is looked for in the pane's foreground this long.
const START_WAIT: Duration = Duration::from_secs(12);
/// A new pane's shell is given this long to draw its prompt before the
/// command is typed anyway, and must show the same screen this many reads in a row.
const SHELL_WAIT: Duration = Duration::from_secs(20);
const SHELL_QUIET: u32 = 2;
/// How long a restart waits for omp to quit, and then to be back.
const RESTART_EXIT_WAIT: Duration = Duration::from_secs(10);
const RESTART_START_WAIT: Duration = Duration::from_secs(20);

fn queue_full() -> Error {
    Error::CoreError {
        kind: "busy".to_owned(),
        message: "queue_full".to_owned(),
    }
}

/// The line typed into a pane's shell to run `command`: with the omp's own
/// `PI_TUI_NATIVE` when it had one (`choice`), so it keeps its screen, and with
/// the staged runtime's `XDG_RUNTIME_DIR` when there is one.
fn launch_line(choice: Option<&str>, runtime: Option<&str>, command: &str) -> String {
    let mut line = String::new();
    if let Some(choice) = choice {
        line.push_str(&format!("PI_TUI_NATIVE={} ", shell_quote(choice)));
    }
    if let Some(runtime) = runtime {
        line.push_str(&format!("XDG_RUNTIME_DIR={} ", shell_quote(runtime)));
    }
    line.push_str(command);
    line
}

/// Whether the pane's shell is in front, so a command typed reaches its
/// prompt: nothing in front, or a process named as a shell (a login shell's
/// `-zsh` too). The pane's own child is no proof: a pane can be started on
/// omp itself.
fn shell_in_front(report: &model::ProcessReport) -> bool {
    report
        .foreground
        .as_ref()
        .is_none_or(|foreground| launchers::is_shell(host::base(&foreground.name)))
}

/// A screen's last non-blank line, trimmed.
fn last_line(screen: &str) -> Option<&str> {
    screen
        .lines()
        .rev()
        .map(str::trim)
        .find(|line| !line.is_empty())
}

/// What a pane said after a launch that did not show: its last line that is
/// neither the prompt it showed before the command was typed nor the typed
/// command echoed after that prompt, which say nothing about why.
fn said_after(before: &str, after: &str) -> Option<String> {
    let prompt = last_line(before).unwrap_or_default();
    after
        .lines()
        .rev()
        .map(str::trim)
        .find(|line| !line.is_empty() && (prompt.is_empty() || !line.starts_with(prompt)))
        .map(str::to_owned)
}

/// `argv` with Herdline's staged hook files replaced by `entry` and `ingress`:
/// the same command line, loading the current hook.
fn rehook(argv: &[String], entry: &str, ingress: &str) -> Vec<String> {
    let mut rest = Vec::with_capacity(argv.len());
    let mut at = 1;
    while at < argv.len() {
        let staged = argv[at] == "-e"
            && argv
                .get(at + 1)
                .is_some_and(|file| file.contains("/.herdline-chat/"));
        if staged {
            at += 2;
        } else {
            rest.push(argv[at].clone());
            at += 1;
        }
    }
    let mut out = vec![argv[0].clone()];
    out.extend(["-e", entry, "-e", ingress].map(str::to_owned));
    out.extend(rest);
    out
}

/// Whether `report` shows the pane's shell alone in the foreground (`shell`),
/// or the planned agent running again from that same shell.
fn restart_state(
    report: &model::ProcessReport,
    plan: &crate::herdr_core::restart::Plan,
    shell: bool,
) -> bool {
    let (Some(child), Some(foreground)) = (report.child.as_ref(), report.foreground.as_ref())
    else {
        return false;
    };
    if child.pid != plan.shell {
        return false;
    }
    if shell {
        foreground.pid == plan.shell
    } else {
        foreground.pid != plan.shell
            && foreground
                .argv
                .first()
                .is_some_and(|first| host::base(first) == plan.agent.name())
    }
}

/// A new pane's shell, watched until it has drawn its prompt: a shell still
/// starting throws away what is typed into it.
#[derive(Debug, Default)]
struct Prompt {
    /// The last read's line count and its lines above the last one.
    last: Option<(usize, String)>,
    same: u32,
}

impl Prompt {
    /// Whether `screen` holds text and has not changed for [`SHELL_QUIET`]
    /// reads, its last line aside: a prompt with a clock or a spinner redraws
    /// that line on every read, and what is above it has settled all the same.
    /// A new line is output, and starts over.
    fn settled(&mut self, screen: &str) -> bool {
        let drawn = !screen.trim().is_empty();
        let kept = screen.trim_end();
        let lines = kept.lines().count();
        // A one-line screen is all prompt: it must hold still whole.
        let above = kept.rsplit_once('\n').map_or(kept, |(above, _)| above);
        let same = self
            .last
            .as_ref()
            .is_some_and(|(count, held)| *count == lines && held == above);
        self.same = if drawn && same { self.same + 1 } else { 0 };
        self.last = Some((lines, above.to_owned()));
        self.same >= SHELL_QUIET
    }
}

/// What the UI thread hands the pump.
pub(crate) enum Command {
    Request {
        id: String,
        method: String,
        params: Value,
    },
    /// A composer insert answered under `receipt` once it has been sent.
    Typed {
        receipt: String,
        pane: String,
        events: Vec<ClientPaneInputEvent>,
    },
    /// Input to `pane` (the focused one when `None`), in order.
    Input {
        pane: Option<String>,
        events: Vec<ClientPaneInputEvent>,
    },
    /// The phone's grid in cells, and one cell in pixels.
    Resize((u16, u16), (u32, u32)),
    /// A tap or a wheel step at a cell of `pane`, for a live pane to take.
    Touch {
        pane: String,
        events: Vec<ClientPaneInputEvent>,
    },
    Visible(bool),
    Theme(Theme),
    Liveness,
    /// A pane's foreground changed behind the listing's back (a restart's new
    /// omp under the same title): read it again with the next listing, now.
    Reread(String),
    Disconnect,
}

/// What the event reader hands the pump.
pub enum Incoming {
    Line(String),
    Ended,
}

/// What the pump publishes for Chat and the composer, behind one lock.
#[derive(Debug, Default)]
pub(crate) struct PaneIndex {
    /// Confirmed omp instances by pane: Chat reads and sends only these.
    instances: HashMap<String, transcript::Core>,
    /// Each pane's status word, which the composer and a stop read.
    status: HashMap<String, &'static str>,
    /// Each pane's agent name.
    agents: HashMap<String, String>,
}

struct Shared {
    out: Outbox,
    /// The daemon run the connection last saw.
    boot: Mutex<Option<String>>,
    /// The Herdr session name of the route, which Chat's calls name.
    session: String,
    /// Numbers this link, so a receipt answered on one never releases a hold of another.
    link: u64,
    /// The SSH command channel, for Chat's reads; `None` over a local runner.
    exec: Mutex<Option<Exec>>,
    /// The host layer, for the calls the UI blocks on.
    runner: Mutex<Option<Arc<dyn Runner>>>,
    index: Mutex<PaneIndex>,
    /// A second handle on the SSH stream, so a disconnect from the UI ends it.
    closer: Mutex<Option<UnixStream>>,
    stop: AtomicBool,
    /// Tern's own last line was `the session daemon stopped`.
    daemon_stopped: AtomicBool,
    /// Input was refused on a full queue: every later input is refused too
    /// until the pump has drained it, so no keystroke lands past a gap.
    refusing: AtomicBool,
}

impl Shared {
    fn emit(&self, event: UiEvent) {
        self.out.emit(event);
    }
}

/// Read `stream` as lines until it ends, on a thread of its own.
fn read_lines(mut stream: UnixStream, to: Sender<Incoming>) -> Result<()> {
    stream.set_read_timeout(None)?;
    thread::Builder::new()
        .name("herdline-tern-read".into())
        .spawn(move || {
            let mut line = Vec::new();
            let mut chunk = [0u8; 4096];
            loop {
                let read = match stream.read(&mut chunk) {
                    Ok(0) | Err(_) => break,
                    Ok(read) => read,
                };
                for &byte in &chunk[..read] {
                    if byte == b'\n' {
                        let text = String::from_utf8_lossy(&line).trim_end().to_owned();
                        line.clear();
                        if to.send(Incoming::Line(text)).is_err() {
                            return;
                        }
                    } else if line.len() < LINE_LIMIT {
                        line.push(byte);
                    }
                }
            }
            let _ = to.send(Incoming::Ended);
        })?;
    Ok(())
}

/// What this backend can do, by capability key: `null` when it can, else
/// the reason code the UI shows. Focus and zoom are the phone's own; Tern has
/// no pane names apart from its tabs. `live` is whether the panes are spoken
/// to over the daemon's protocol, which is the only way to size one: over
/// the CLI a pane keeps the size Tern gave it.
pub fn capabilities(live: bool) -> Value {
    const KEYS: [&str; 22] = [
        "workspace.create",
        "workspace.rename",
        "workspace.close",
        "tab.create",
        "tab.rename",
        "tab.close",
        "pane.split",
        "pane.close",
        "pane.focus",
        "pane.zoom",
        "pane.rename",
        "terminal.view",
        "terminal.input",
        "terminal.resize",
        "terminal.paste",
        "agent.start",
        "chat.transcript",
        "chat.send",
        "chat.steer",
        "chat.attachments",
        "herdr.setup",
        "notifications",
    ];
    let mut out = Map::new();
    for key in KEYS {
        let reason = match key {
            "herdr.setup" => Some("core_managed"),
            "pane.rename" => Some(UNSUPPORTED),
            "terminal.resize" if !live => Some(UNSUPPORTED),
            _ => None,
        };
        out.insert(key.to_owned(), reason.map_or(Value::Null, Value::from));
    }
    Value::Object(out)
}

/// One connection to Tern as the Kotlin UI sees it.
pub struct Core {
    shared: Arc<Shared>,
    events: Receiver<UiEvent>,
    commands: Sender<Command>,
}

impl std::fmt::Debug for Core {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("tern::Core").finish_non_exhaustive()
    }
}

impl Core {
    /// Start connecting. Returns at once; progress and failure arrive as
    /// [`UiEvent`]s.
    pub fn connect(config: Config) -> Result<Self> {
        let Config {
            route,
            options,
            theme,
            ..
        } = config;
        let session = route.session.trim().to_owned();
        let (shared, events, commands, commands_rx) = Self::parts(&options, &session);
        let pump_shared = shared.clone();
        thread::Builder::new()
            .name("herdline-tern".into())
            .spawn(move || pump::run(pump_shared, route, options, theme, commands_rx))?;
        Ok(Self {
            shared,
            events,
            commands,
        })
    }

    /// The backend over `runner` and a stream of `tern events` lines, with
    /// no SSH: for tests and the lab.
    pub fn connect_with(
        runner: Arc<dyn Runner>,
        lines: Receiver<Incoming>,
        options: ConnectOptions,
        theme: Theme,
    ) -> Result<Self> {
        let (shared, events, commands, commands_rx) = Self::parts(&options, "default");
        let pump_shared = shared.clone();
        thread::Builder::new()
            .name("herdline-tern".into())
            .spawn(move || pump::drive(pump_shared, runner, lines, commands_rx, options, theme))?;
        Ok(Self {
            shared,
            events,
            commands,
        })
    }

    /// The backend against a Tern on this machine, reached through `runner`
    /// instead of SSH: the same commands, the same event stream. The lab and
    /// the opt-in end-to-end test use it.
    pub fn connect_local(
        runner: LocalRunner,
        options: ConnectOptions,
        theme: Theme,
    ) -> Result<Self> {
        let mut child = runner
            .command(&host::connect_command())
            .stdin(std::process::Stdio::null())
            .stdout(std::process::Stdio::piped())
            .stderr(std::process::Stdio::null())
            .spawn()?;
        let stdout = child.stdout.take().ok_or(Error::SshClosed)?;
        let (tx, lines) = bounded(256);
        thread::Builder::new()
            .name("herdline-tern-read".into())
            .spawn(move || {
                for line in std::io::BufRead::lines(std::io::BufReader::new(stdout)) {
                    let Ok(line) = line else { break };
                    if tx.send(Incoming::Line(line)).is_err() {
                        return;
                    }
                }
                let _ = tx.send(Incoming::Ended);
            })?;
        let core = Self::connect_with(Arc::new(runner), lines, options, theme)?;
        let shared = core.shared.clone();
        thread::Builder::new()
            .name("herdline-tern-reap".into())
            .spawn(move || {
                while !shared.stop.load(Ordering::Acquire) {
                    if child.try_wait().is_ok_and(|status| status.is_some()) {
                        return;
                    }
                    thread::sleep(Duration::from_millis(100));
                }
                let _ = child.kill();
                let _ = child.wait();
            })?;
        Ok(core)
    }

    #[allow(clippy::type_complexity)]
    fn parts(
        options: &ConnectOptions,
        session: &str,
    ) -> (
        Arc<Shared>,
        Receiver<UiEvent>,
        Sender<Command>,
        Receiver<Command>,
    ) {
        let (events_tx, events) = bounded(EVENT_CAPACITY);
        let (commands, commands_rx) = bounded(COMMAND_CAPACITY);
        let shared = Arc::new(Shared {
            out: Outbox::new(
                events_tx,
                Shown::opened(options.surface_size.cols, options.surface_size.rows),
            ),
            boot: Mutex::default(),
            exec: Mutex::default(),
            runner: Mutex::default(),
            index: Mutex::default(),
            session: session.to_owned(),
            link: crate::session::LINKS.fetch_add(1, Ordering::Relaxed),
            closer: Mutex::default(),
            stop: AtomicBool::default(),
            daemon_stopped: AtomicBool::default(),
            refusing: AtomicBool::default(),
        });
        (shared, events, commands, commands_rx)
    }

    fn send(&self, command: Command) -> Result<()> {
        match self.commands.try_send(command) {
            Ok(()) => Ok(()),
            Err(TrySendError::Full(_)) => Err(queue_full()),
            Err(TrySendError::Disconnected(_)) => Err(Error::NotReady),
        }
    }

    pub fn next_event(&self, timeout: Duration) -> Option<UiEvent> {
        self.events.recv_timeout(timeout).ok()
    }

    pub fn take_frame(&self) -> Option<Arc<RenderFrame>> {
        self.shared.out.take_frame()
    }

    pub fn take_view(&self) -> Option<String> {
        self.shared.out.take_view()
    }

    pub fn text(&self, start: (u16, u16), end: (u16, u16)) -> String {
        self.shared.out.text(start, end)
    }

    pub fn set_theme(&self, theme: Theme) {
        let _ = self.commands.try_send(Command::Theme(theme));
    }

    /// A terminal view is on screen (`true`), or none is: screens are read
    /// from the host only while one is.
    pub fn set_visible(&self, visible: bool) {
        let _ = self.commands.try_send(Command::Visible(visible));
    }

    pub fn check_liveness(&self) {
        let _ = self.commands.try_send(Command::Liveness);
    }

    pub fn disconnect(&self) {
        self.shared.stop.store(true, Ordering::Release);
        if let Ok(exec) = self.exec() {
            attach::cancel_link(&exec);
        }
        if let Some(stream) = lock(&self.shared.closer).as_ref() {
            let _ = stream.shutdown(Shutdown::Both);
        }
        let _ = self.commands.try_send(Command::Disconnect);
    }

    pub fn resize(&self, options: ConnectOptions) -> Result<()> {
        let size = options.surface_size;
        self.send(Command::Resize(
            (size.cols.max(1), size.rows.max(1)),
            (options.cell_width_px, options.cell_height_px),
        ))
    }

    /// Queue one of the Kotlin app's methods; its answer arrives as a
    /// `Response` carrying the returned ID.
    pub fn request(&self, method: &str, params: Value) -> Result<String> {
        if !crate::herdr_core::METHODS.contains(&method) {
            return Err(Error::UnknownMethod(method.to_owned()));
        }
        let id = format!(
            "tern-r{}-{}",
            self.shared.link,
            NEXT.fetch_add(1, Ordering::Relaxed)
        );
        self.send(Command::Request {
            id: id.clone(),
            method: method.to_owned(),
            params,
        })?;
        Ok(id)
    }

    fn exec(&self) -> Result<Exec> {
        lock(&self.shared.exec).clone().ok_or(Error::NotReady)
    }

    fn runner(&self) -> Result<Arc<dyn Runner>> {
        lock(&self.shared.runner).clone().ok_or(Error::NotReady)
    }

    /// The confirmed omp instance in `pane`: the session file Tern reports
    /// for it, once the host confirmed it (written or not yet).
    fn instance(&self, pane: &str) -> Option<transcript::Core> {
        lock(&self.shared.index).instances.get(pane).cloned()
    }

    /// The instance as the host proves it now: the same omp process in the
    /// pane's foreground, on the same session file. One that is not (omp
    /// restarted in the pane, under the same title) has the pane read again.
    fn current_identity(&self, pane: &str) -> Option<transcript::Identity> {
        let core = self.instance(pane)?;
        let current = transcript::tern_instance(&self.exec().ok()?, &core).ok()?;
        if current.as_ref() != Some(&core.identity) {
            self.reread(pane);
        }
        current.filter(|current| *current == core.identity)
    }

    fn check_instance(
        &self,
        pane: &str,
        expected: &transcript::Identity,
    ) -> std::result::Result<(), Refusal> {
        crate::composer::same_instance(expected, self.current_identity(pane).as_ref())
    }

    /// A chat view of an omp pane's transcript. Blocks on the host.
    pub fn transcript(&self, request: &str) -> Result<String> {
        let exec = self.exec()?;
        let request: transcript::Request = serde_json::from_str(request)?;
        let core = self.instance(&request.pane).ok_or(Error::NoTranscript)?;
        let response = transcript::fetch(&exec, transcript::BackendSource::Tern(&core), &request)
            .inspect_err(|error| {
                // The pane no longer runs that omp: the next listing names the one it runs.
                if matches!(error, Error::PaneGone) {
                    self.reread(&request.pane);
                }
            })?;
        Ok(serde_json::to_string(&response)?)
    }

    /// The link [`crate::watch`] watches this connection's session files over.
    pub fn watch_exec(&self) -> Result<Exec> {
        self.exec()
    }

    /// The session file a read of `expect` in `pane` comes from; see
    /// [`transcript::watch_path`]. Blocks on the host.
    pub fn watch_path(
        &self,
        pane: &str,
        expect: &transcript::Identity,
    ) -> Result<Option<crate::watch::Target>> {
        let core = self.instance(pane).ok_or(Error::NoTranscript)?;
        transcript::watch_path(&self.exec()?, transcript::BackendSource::Tern(&core), pane, expect)
    }

    pub fn ingress(&self, request: &str) -> Result<String> {
        chat::ingress(self, serde_json::from_str(request)?)
    }

    pub fn omp_control(&self, request: &str) -> Result<String> {
        chat::omp_control(self, serde_json::from_str(request)?)
    }

    pub fn host_files(&self, request: &str) -> Result<String> {
        chat::host_files(self, request)
    }

    pub fn omp_chat_integration(&self, action: &str) -> Result<String> {
        crate::herdr_core::omp_discovery::run(
            &self.exec()?,
            crate::herdr_core::omp_discovery::Action::parse(action)?,
        )
    }

    pub fn claude_chat_integration(&self, action: &str) -> Result<String> {
        crate::herdr_core::claude_hook::run(
            &self.exec()?,
            crate::herdr_core::claude_hook::Action::parse(action)?,
        )
    }

    pub fn gemini_chat_integration(&self, action: &str) -> Result<String> {
        crate::herdr_core::gemini_launcher::run(
            &self.exec()?,
            crate::herdr_core::gemini_launcher::Action::parse(action)?,
        )
    }

    pub fn composer_instance(&self, pane: &str) -> Result<String> {
        Ok(json!({"instance": self.current_identity(pane)}).to_string())
    }

    /// Input is refused from the first that finds the queue full until the
    /// pump has drained it: what the user typed reaches the pane whole up to
    /// the first refusal, never with a hole in the middle.
    fn input(&self, pane: Option<&str>, events: Vec<ClientPaneInputEvent>) -> Result<()> {
        if events.is_empty() {
            return Ok(());
        }
        let refusing = &self.shared.refusing;
        if refusing.load(Ordering::Acquire) {
            if !self.commands.is_empty() {
                return Err(queue_full());
            }
            refusing.store(false, Ordering::Release);
        }
        match self.commands.try_send(Command::Input {
            pane: pane.map(str::to_owned),
            events,
        }) {
            Ok(()) => Ok(()),
            Err(TrySendError::Full(_)) => {
                refusing.store(true, Ordering::Release);
                Err(queue_full())
            }
            Err(TrySendError::Disconnected(_)) => Err(Error::NotReady),
        }
    }

    pub fn key(
        &self,
        pane: Option<&str>,
        code: i32,
        meta: i32,
        unicode: Option<char>,
        repeat: bool,
    ) -> Result<bool> {
        let Some(event) = input::key(code, Modifiers::from_meta_state(meta), unicode, repeat)
        else {
            return Ok(false);
        };
        self.input(pane, vec![event])?;
        Ok(true)
    }

    pub fn chord(&self, pane: Option<&str>, ch: char, meta: i32) -> Result<()> {
        let events = input::chord(ch, Modifiers::from_meta_state(meta))
            .into_iter()
            .collect();
        self.input(pane, events)
    }

    pub fn text_input(&self, pane: Option<&str>, text: &str) -> Result<()> {
        self.input(pane, input::text(text))
    }

    pub fn paste(&self, pane: Option<&str>, text: &str) -> Result<()> {
        self.input(pane, vec![ClientPaneInputEvent::Paste(text.to_owned())])
    }

    /// The composer's checks for `pane`. Tern gives no screen to read an
    /// omp box from, so a box on screen is never claimed: a paste goes in
    /// where the pane exists and is not asking something, and a submit goes
    /// only through omp's own endpoint (Chat), never as Enter.
    pub fn composer_check(&self, pane: &str, _viewport: Option<&str>) -> Result<String> {
        let (known, agent, status) = {
            let index = lock(&self.shared.index);
            (
                index.status.contains_key(pane),
                index.agents.get(pane).cloned(),
                index.status.get(pane).copied(),
            )
        };
        let boot = lock(&self.shared.boot).clone();
        let program = Program::of(agent.as_deref());
        let gate = |result: std::result::Result<(), Refusal>| match result {
            Ok(()) => Gate {
                ok: true,
                reason: None,
            },
            Err(reason) => Gate {
                ok: false,
                reason: Some(reason),
            },
        };
        let insert = if boot.is_none() {
            Err(Refusal::NotConnected)
        } else if !known {
            Err(Refusal::PaneMissing)
        } else if status == Some("blocked") {
            Err(Refusal::AgentBlocked)
        } else {
            Ok(())
        };
        let send = insert.and(Err(Refusal::UnsupportedProgram));
        let check = Check {
            boot,
            pane_exists: known,
            visible: known,
            agent,
            status: status.map(|status| match status {
                "working" => "working",
                "blocked" => "blocked",
                _ => "idle",
            }),
            program,
            editor: Editor::NotApplicable,
            editor_span: None,
            insert: gate(insert),
            send: gate(send),
            chat_send: gate(send),
            steer: gate(send),
            chat_steer: gate(send),
            phone: gate(Ok(())),
        };
        Ok(serde_json::to_string(&check)?)
    }

    /// Insert composer text into exactly the pane it names, as a paste with
    /// no Enter. A submit is refused: Chat sends through omp's endpoint.
    pub fn composer_deliver(&self, request: &str) -> Result<String> {
        let mut request: crate::composer::Request = serde_json::from_str(request)?;
        request.text = crate::composer::clean(&request.text);
        let boot = lock(&self.shared.boot).clone();
        if request.session != self.shared.session || boot.as_deref() != Some(request.boot.as_str())
        {
            return Ok(delivery::refused(Refusal::BootChanged));
        }
        if request.submit {
            return Ok(delivery::refused(Refusal::UnsupportedProgram));
        }
        if request.text.trim().is_empty() && request.attachments.is_empty() {
            return Ok(delivery::refused(Refusal::EmptyText));
        }
        if !lock(&self.shared.index).status.contains_key(&request.pane) {
            return Ok(delivery::refused(Refusal::PaneMissing));
        }
        if lock(&self.shared.index).status.get(&request.pane) == Some(&"blocked") {
            return Ok(delivery::refused(Refusal::AgentBlocked));
        }
        if !request.attachments.is_empty() {
            let Ok(exec) = self.exec() else {
                return Ok(delivery::refused(Refusal::AttachmentMissing));
            };
            match attach::present(&exec, &request.attachments) {
                Ok(true) => {}
                _ => return Ok(delivery::refused(Refusal::AttachmentMissing)),
            }
        }
        if let Some(expected) = &request.instance
            && let Err(reason) = self.check_instance(&request.pane, expected)
        {
            return Ok(delivery::refused(reason));
        }
        let target = request.target();
        let mut holds = hold::holds();
        if holds.is_held(&target) {
            return Ok(delivery::refused(Refusal::Unsettled));
        }
        let receipt = format!(
            "tern-{}-{}",
            self.shared.link,
            NEXT.fetch_add(1, Ordering::Relaxed)
        );
        let command = Command::Typed {
            receipt: receipt.clone(),
            pane: request.pane.clone(),
            events: attach::pastes(&request.text, &request.attachments),
        };
        match self.commands.try_send(command) {
            Ok(()) => {
                holds.hold_until(target, self.shared.link, receipt.clone());
                Ok(json!({"outcome": "queued", "receipt": receipt}).to_string())
            }
            Err(_) => Ok(delivery::refused(Refusal::QueueFull)),
        }
    }

    pub fn attachment_begin(&self, request: &str) -> Result<String> {
        let begin: attach::Begin = serde_json::from_str(request)?;
        let boot = lock(&self.shared.boot).clone();
        if begin.session != self.shared.session || boot.as_deref() != Some(begin.boot.as_str()) {
            return Ok(
                json!({"outcome": "refused", "reason": attach::Refusal::TargetChanged}).to_string(),
            );
        }
        let Ok(exec) = self.exec() else {
            return Ok(
                json!({"outcome": "refused", "reason": attach::Refusal::NoExec}).to_string(),
            );
        };
        attach::start(exec, begin)
    }

    pub fn attachment_discard(&self, attachment: &str) -> Result<()> {
        let attachment: attach::Attachment = serde_json::from_str(attachment)?;
        if attachment.session != self.shared.session {
            return Err(Error::BadReply);
        }
        attach::discard(&self.exec()?, &attachment)
    }

    /// Steering types into omp's box, which Tern gives no screen to verify;
    /// Chat steers through omp's endpoint instead.
    pub fn composer_steer(&self, _request: &str) -> Result<String> {
        Ok(delivery::refused(Refusal::UnsupportedProgram))
    }

    pub fn composer_steer_enter(
        &self,
        _target: &str,
        _receipt: &str,
        _viewport: Option<&str>,
    ) -> Result<String> {
        Ok(delivery::refused(Refusal::SteerExpired))
    }

    /// A tap or a scroll step. Over the daemon's protocol they reach the
    /// program as mouse events, which it reads when it asked for the mouse; the
    /// CLI has no scrollback to move and no pointer, so there it does nothing.
    pub fn touch(&self, pane: &str, kind: Touch, column: u16, row: u16, lines: u16) -> Result<()> {
        self.send(Command::Touch {
            pane: pane.to_owned(),
            events: input::touch(kind, column, row, lines),
        })
    }

    /// The programs the host can start in a new tab: `omp`, which always
    /// starts with Chat's extensions (where the bundled runtime can be
    /// staged), and each other agent found on PATH.
    pub fn agent_launchers(&self) -> Result<String> {
        let output = self
            .runner()?
            .run(sh(&launchers::core_probe_command()), READ_WAIT, 4096)?;
        let host = launchers::parse_core_probe(&output)?;
        let chat = self.exec().is_ok();
        let list: Vec<Value> = host
            .agents
            .iter()
            .map(|(kind, _)| match *kind {
                "omp" if chat => json!({"kind": launchers::OMP_WITH_CHAT, "label": "omp"}),
                kind => {
                    let label = crate::agent::Agent::parse(kind)
                        .map(launchers::agent_label)
                        .unwrap_or(kind);
                    json!({"kind": kind, "label": label})
                }
            })
            .collect();
        Ok(json!({"launchers": list}).to_string())
    }

    /// Start `kind` in the fresh pane the UI just made, by typing its
    /// command line into the pane's shell once that shell has drawn its
    /// prompt, and wait for the program to show as the pane's foreground.
    /// Always answers `{"started": bool, "reason": code, "detail": text}`: a
    /// launch that does not happen says why. Blocks.
    pub fn start_agent(&self, request: &str) -> Result<String> {
        let value: Value = serde_json::from_str(request)?;
        let boot = lock(&self.shared.boot).clone();
        if boot.is_none() || value["boot"].as_str() != boot.as_deref() {
            return Err(Error::BadReply);
        }
        let text = |key: &str| {
            value[key]
                .as_str()
                .filter(|text| !text.is_empty())
                .ok_or(Error::BadReply)
        };
        let (kind, pane) = (text("kind")?, text("pane")?);
        let runner = self.runner()?;
        let refused = |reason: &str, detail: &str| {
            Ok(json!({"started": false, "reason": reason, "detail": detail}).to_string())
        };
        let output = runner.run(sh(&launchers::core_probe_command()), READ_WAIT, 4096)?;
        let host = launchers::parse_core_probe(&output)?;
        let (line, name) = if kind == launchers::OMP_WITH_CHAT {
            if !host.agents.iter().any(|(kind, _)| *kind == "omp") {
                return refused("not_found", "");
            }
            let spec = match self.provision_omp() {
                Ok(spec) => spec,
                Err(error) => return refused("provision_failed", &error.to_string()),
            };
            let path = |key: &str| spec[key].as_str().filter(|p| p.starts_with('/'));
            let (Some(exe), Some(entry), Some(ingress)) =
                (path("exe"), path("entry"), path("ingress"))
            else {
                return refused("provision_failed", "");
            };
            // In a Tern pane omp draws its UI as Tern surfaces (native): the desktop shows
            // it as Tern's own, the phone as Chat.
            let command = format!(
                "{} -e {} -e {}",
                shell_quote(exe),
                shell_quote(entry),
                shell_quote(ingress)
            );
            (launch_line(None, path("runtime"), &command), "omp")
        } else {
            let Some((name, exe)) = host.agents.iter().find(|(known, _)| *known == kind) else {
                return refused("not_found", "");
            };
            (shell_quote(exe), *name)
        };
        let id = [pane.to_owned()];
        // Only a shell at its prompt is started over: never an agent or a program.
        let deadline = std::time::Instant::now() + SHELL_WAIT;
        let mut prompt = Prompt::default();
        // The screen as it was last read before typing: its prompt is no reason for a failure.
        let before = loop {
            let report = host::reports(&*runner, &id)?.remove(pane).flatten();
            if report
                .as_ref()
                .is_some_and(|report| !shell_in_front(report))
            {
                return refused("pane_busy", "");
            }
            let screen = host::captures(&*runner, &id)?
                .remove(pane)
                .unwrap_or_default();
            // No prompt ever showing (a shell that prints none) is tried anyway.
            if prompt.settled(&screen)
                || std::time::Instant::now() >= deadline
                || self.shared.stop.load(Ordering::Acquire)
            {
                break screen;
            }
            thread::sleep(Duration::from_millis(250));
        };
        host::run_line(&*runner, pane, &line)?;
        let deadline = std::time::Instant::now() + START_WAIT;
        while std::time::Instant::now() < deadline && !self.shared.stop.load(Ordering::Acquire) {
            if host::foreground(&*runner, pane)?
                .is_some_and(|process| host::base(&process.name) == name)
            {
                return Ok(json!({"started": true}).to_string());
            }
            thread::sleep(Duration::from_millis(300));
        }
        let said = host::captures(&*runner, &id)?
            .remove(pane)
            .and_then(|screen| said_after(&before, &screen))
            .unwrap_or_default();
        refused("start_unconfirmed", &said)
    }

    /// Stage the bundled omp runtime on the host.
    fn provision_omp(&self) -> Result<Value> {
        use base64::{Engine, engine::general_purpose::STANDARD};
        let script = crate::host_assets::HERDR_INSTALL_OMP_RUNTIME;
        let payloads: String = crate::host_assets::OMP_RUNTIME
            .iter()
            .map(|(_, bytes)| format!("{}\n", STANDARD.encode(bytes)))
            .collect();
        let output = self.exec()?.run_stdin(
            format!("python3 -c {} -", shell_quote(script)),
            payloads.into_bytes(),
            READ_WAIT,
            8192,
        )?;
        let text = String::from_utf8_lossy(&output.tail);
        if output.exit_status != Some(0) {
            let message = if text.trim().is_empty() {
                "The host did not confirm hook installation.".to_owned()
            } else {
                text.trim().to_owned()
            };
            return Err(std::io::Error::other(message).into());
        }
        serde_json::from_str(text.lines().last().ok_or(Error::BadReply)?).map_err(Into::into)
    }

    /// Restart the omp in `pane` so it loads the current Chat hook: `/exit`
    /// back to the shell it was started from, then its own command line typed
    /// again with the freshly staged hook, resuming the session file open now.
    /// Refused, with the reason, unless omp is idle or done and was started
    /// from a shell (see [`crate::herdr_core::restart::plan`]). Blocks up to
    /// about 45 s.
    pub fn restart_agent(&self, pane: &str) -> Result<String> {
        use crate::herdr_core::restart::{self, Reason, Reply};
        let refused = |reason| Ok(Reply::Refused { reason }.json());
        if !host::safe(pane) {
            return refused(Reason::NotOmp);
        }
        let runner = self.runner()?;
        let id = [pane.to_owned()];
        let record = |report: &model::ProcessReport, status: &str| {
            json!({
                "state": "live",
                "status": {"state": status},
                "pid": report.child.as_ref().map(|process| process.pid),
                "foreground": report.foreground.as_ref().map(|process| json!({
                    "pid": process.pid,
                    "argv": process.argv,
                })),
            })
        };
        let status = lock(&self.shared.index).status.get(pane).copied();
        let Some(report) = host::reports(&*runner, &id)?.remove(pane).flatten() else {
            return refused(Reason::UnknownCommand);
        };
        let first = record(&report, status.unwrap_or("working"));
        let Some(agent) = restart::agent_in(&first) else {
            return refused(Reason::NotOmp);
        };
        let plan = match restart::plan(&first, agent) {
            Ok(plan) => plan,
            Err(reason) => return refused(reason),
        };
        // Typed after a draft, `/exit` would be part of it: refuse before anything is
        // staged or typed. Read from the pane as the phone draws it, without omp's ghost
        // text; a pane not shown is not read.
        let drafted = self.shared.out.shown().frame().cloned().and_then(|frame| {
            crate::composer::lit_pane_rows(&frame, pane)
                .map(|rows| restart::draft_in(plan.agent, &rows))
        });
        if drafted == Some(true) {
            return refused(Reason::EditorNotEmpty);
        }
        let spec = match self.provision_omp() {
            Ok(spec) => spec,
            Err(error) => {
                tracing::warn!(%error, "omp runtime not staged for a restart");
                return refused(Reason::DidNotStart);
            }
        };
        let path = |key: &str| spec[key].as_str().filter(|p| p.starts_with('/'));
        let (Some(entry), Some(ingress)) = (path("entry"), path("ingress")) else {
            return refused(Reason::DidNotStart);
        };
        // The session file open now: the confirmed one, else the one Tern says omp
        // reported (which a session nothing was said in has not written yet).
        let current = match self.instance(pane) {
            Some(core) => Some(core.identity.path),
            None => host::inspect(&*runner).ok().and_then(|(_, inspect)| {
                inspect
                    .panes
                    .into_iter()
                    .find(|info| info.pane.0 == pane)
                    .and_then(|info| info.omp_session_file)
            }),
        };
        let current = match current {
            Some(file) => file,
            None if restart::names_session(plan.agent, &plan.argv) => String::new(),
            None => return refused(Reason::SessionUnknown),
        };
        let quit = [
            host::InputOp::Text(plan.quit().to_owned()),
            host::InputOp::Keys(vec!["Enter".to_owned()]),
        ];
        let back = |expect_shell: bool, wait: Duration| {
            let deadline = std::time::Instant::now() + wait;
            loop {
                let seen = host::reports(&*runner, &id)
                    .ok()
                    .and_then(|mut found| found.remove(pane).flatten());
                if let Some(report) = seen
                    && restart_state(&report, &plan, expect_shell)
                {
                    return true;
                }
                if std::time::Instant::now() >= deadline || self.shared.stop.load(Ordering::Acquire)
                {
                    return false;
                }
                thread::sleep(Duration::from_millis(250));
            }
        };
        if host::send(&*runner, pane, &quit).is_err() || !back(true, RESTART_EXIT_WAIT) {
            return refused(Reason::DidNotExit);
        }
        // The shell is back; its prompt is drawn before the command is typed.
        let mut prompt = Prompt::default();
        let deadline = std::time::Instant::now() + Duration::from_secs(5);
        while std::time::Instant::now() < deadline {
            let screen = host::captures(&*runner, &id)?
                .remove(pane)
                .unwrap_or_default();
            if prompt.settled(&screen) {
                break;
            }
            thread::sleep(Duration::from_millis(250));
        }
        let argv = rehook(&plan.argv, entry, ingress);
        let (argv, fresh) =
            restart::relaunch(plan.agent, &argv, &current, |file| self.missing_file(file));
        // The omp comes back on the screen it had: its own `PI_TUI_NATIVE` is typed
        // again, as the shell may not hold it (a line typed with it as a prefix).
        let choice = report
            .foreground
            .as_ref()
            .and_then(|process| process.screen.as_ref())
            .and_then(|screen| screen.choice.as_deref());
        let line = launch_line(choice, path("runtime"), &restart::command_line(&argv));
        let started =
            host::run_line(&*runner, pane, &line).is_ok() && back(false, RESTART_START_WAIT);
        // The new omp has another pid under the same title: Chat follows it at once.
        self.reread(pane);
        if !started {
            return refused(Reason::DidNotStart);
        }
        Ok(Reply::Ok { fresh }.json())
    }

    /// Read `pane`'s foreground again with a listing now.
    fn reread(&self, pane: &str) {
        let _ = self.commands.try_send(Command::Reread(pane.to_owned()));
    }

    /// Whether the host says `file` is not there; a host that cannot be asked says nothing.
    fn missing_file(&self, file: &str) -> bool {
        let Some(exec) = self.exec().ok() else {
            return false;
        };
        exec.run(
            sh(&crate::herdr_core::restart::exists_script(file)),
            READ_WAIT,
            64,
        )
        .is_ok_and(|output| output.exit_status == Some(1))
    }

    /// Stop the working omp in `pane` with one Escape, behind the same
    /// instance and hold guards as a delivery; stopped only once its status
    /// leaves working.
    fn stop_key(&self, request: &ingress::Request) -> String {
        use crate::control::pty;
        let refused = |reason: pty::Refusal| Stop::Refused { reason }.json();
        let uncertain = Stop::Uncertain {
            reason: Refusal::Unconfirmed,
        }
        .json();
        let pane = request.pane.as_str();
        if self.check_instance(pane, &request.instance).is_err() {
            return refused(pty::Refusal::AgentChanged);
        }
        if lock(&self.shared.index).status.get(pane) != Some(&"working") {
            return refused(pty::Refusal::NotWorking);
        }
        let target = request.target();
        let mut holds = hold::holds();
        if holds.is_held(&target) {
            return refused(pty::Refusal::Unsettled);
        }
        holds.hold(target.clone());
        drop(holds);
        let Ok(runner) = self.runner() else {
            hold::holds().unlock(&target);
            return refused(pty::Refusal::KeyUnsent);
        };
        let pressed = host::send(
            &*runner,
            pane,
            &[host::InputOp::Keys(vec!["Escape".to_owned()])],
        );
        hold::holds().unlock(&target);
        if pressed.is_err() {
            return refused(pty::Refusal::KeyUnsent);
        }
        let deadline = std::time::Instant::now() + STOP_WAIT;
        while std::time::Instant::now() < deadline {
            thread::sleep(Duration::from_millis(250));
            if lock(&self.shared.index).status.get(pane) != Some(&"working") {
                return Stop::Stopped { key: pty::Key::Esc }.json();
            }
        }
        uncertain
    }
}

impl ChatHost for Core {
    fn session(&self) -> &str {
        &self.shared.session
    }

    fn boot(&self) -> Option<String> {
        lock(&self.shared.boot).clone()
    }

    fn exec(&self) -> Option<Exec> {
        lock(&self.shared.exec).clone()
    }

    fn with_omp<R>(
        &self,
        pane: &str,
        call: impl FnOnce(transcript::BackendSource<'_>) -> R,
    ) -> Option<R> {
        let core = self.instance(pane)?;
        Some(call(transcript::BackendSource::Tern(&core)))
    }

    /// Only omp's own endpoint is reached under Tern: other agents have no
    /// instance here, so nothing is sent to them.
    fn other_agent(&self, _exec: &Exec, request: ingress::Request) -> Result<String> {
        Ok(if request.op == ingress::Op::Send {
            delivery::refused(Refusal::InstanceUnknown)
        } else {
            NoEndpoint::Unusable {
                reason: "instance_unknown",
            }
            .json()
        })
    }

    fn stop(&self, _exec: &Exec, request: &ingress::Request) -> String {
        self.stop_key(request)
    }
}

static NEXT: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(1);

impl Drop for Core {
    fn drop(&mut self) {
        self.disconnect();
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod live_tests;
#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests;
