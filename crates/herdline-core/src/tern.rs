//! The `tern` backend: a read-only view of the Tern daemon on the host
//! (Tern, Stencil's multiplexing terminal), over the route's SSH session.
//! Nothing is installed on the host and nothing is changed: the backend runs
//! `tern inspect`, `process` and `capture` as one-shot commands, and keeps
//! one `tern events` stream open as a hint that something changed.
//!
//! A Tern session is a workspace, a tab a tab, a block a pane. Panes are
//! drawn from `capture --ansi` snapshots, polled only while the app says a
//! terminal is on screen ([`Core::set_visible`]). Input, chat and edits are
//! not offered: every such call is answered as read only.

mod host;
mod model;
mod pump;
mod view;

pub use host::{LocalRunner, Runner};

use crate::{
    Error, Result,
    composer::{Check, Editor, Gate, Program, Refusal},
    delivery, ingress,
    input::Touch,
    render::RenderFrame,
    reply::NoEndpoint,
    session::{Config, UiEvent, outbox::Outbox},
    shown::Shown,
    theme::Theme,
    util::lock,
};
use crossbeam_channel::{Receiver, Sender, TrySendError, bounded};
use herdr_client::ConnectOptions;
use serde_json::{Map, Value, json};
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
/// The reason every change to Tern is refused with.
const UNSUPPORTED: &str = "unsupported_backend";

/// What the UI thread hands the pump.
pub(crate) enum Command {
    Request {
        id: String,
        method: String,
        params: Value,
    },
    Resize((u16, u16)),
    Visible(bool),
    Theme(Theme),
    Liveness,
    Disconnect,
}

/// What the event reader hands the pump.
pub enum Incoming {
    Line(String),
    Ended,
}

struct Shared {
    out: Outbox,
    /// A second handle on the SSH stream, so a disconnect from the UI ends it.
    closer: Mutex<Option<UnixStream>>,
    stop: AtomicBool,
    /// Tern's own last line was `the session daemon stopped`.
    daemon_stopped: AtomicBool,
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
/// the reason code the UI shows. Focus and zoom are the phone's own and the
/// terminal view is a snapshot; every change to Tern is refused.
pub fn capabilities() -> Value {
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
            "pane.focus" | "pane.zoom" | "terminal.view" => None,
            "herdr.setup" => Some("core_managed"),
            _ => Some(UNSUPPORTED),
        };
        out.insert(key.to_owned(), reason.map_or(Value::Null, Value::from));
    }
    Value::Object(out)
}

fn unsupported() -> Error {
    Error::CoreError {
        kind: "unsupported".to_owned(),
        message: UNSUPPORTED.to_owned(),
    }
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
        let (shared, events, commands, commands_rx) = Self::parts(&options);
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
        let (shared, events, commands, commands_rx) = Self::parts(&options);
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
            closer: Mutex::default(),
            stop: AtomicBool::default(),
            daemon_stopped: AtomicBool::default(),
        });
        (shared, events, commands, commands_rx)
    }

    fn send(&self, command: Command) -> Result<()> {
        match self.commands.try_send(command) {
            Ok(()) => Ok(()),
            Err(TrySendError::Full(_)) => Err(Error::CoreError {
                kind: "busy".to_owned(),
                message: "queue_full".to_owned(),
            }),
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
        if let Some(stream) = lock(&self.shared.closer).as_ref() {
            let _ = stream.shutdown(Shutdown::Both);
        }
        let _ = self.commands.try_send(Command::Disconnect);
    }

    pub fn resize(&self, options: ConnectOptions) -> Result<()> {
        let size = options.surface_size;
        self.send(Command::Resize((size.cols.max(1), size.rows.max(1))))
    }

    /// Queue one of the Kotlin app's methods; its answer arrives as a
    /// `Response` carrying the returned ID. Only focus and zoom are answered.
    pub fn request(&self, method: &str, params: Value) -> Result<String> {
        if !crate::herdr_core::METHODS.contains(&method) {
            return Err(Error::UnknownMethod(method.to_owned()));
        }
        let id = format!("tern-r-{}", NEXT.fetch_add(1, Ordering::Relaxed));
        self.send(Command::Request {
            id: id.clone(),
            method: method.to_owned(),
            params,
        })?;
        Ok(id)
    }

    // What the app asks of every backend; Tern is read only.

    pub fn transcript(&self, _request: &str) -> Result<String> {
        Err(Error::NoTranscript)
    }

    pub fn ingress(&self, request: &str) -> Result<String> {
        let request: ingress::Request = serde_json::from_str(request)?;
        Ok(if request.op == ingress::Op::Send {
            delivery::refused(Refusal::ReadOnly)
        } else {
            NoEndpoint::Unusable {
                reason: UNSUPPORTED,
            }
            .json()
        })
    }

    pub fn omp_control(&self, _request: &str) -> Result<String> {
        Ok(ingress::control_failed(UNSUPPORTED))
    }

    pub fn host_files(&self, _request: &str) -> Result<String> {
        Ok(ingress::control_failed(UNSUPPORTED))
    }

    pub fn omp_chat_integration(&self, _action: &str) -> Result<String> {
        Err(unsupported())
    }

    pub fn claude_chat_integration(&self, _action: &str) -> Result<String> {
        Err(unsupported())
    }

    pub fn gemini_chat_integration(&self, _action: &str) -> Result<String> {
        Err(unsupported())
    }

    pub fn composer_instance(&self, _pane: &str) -> Result<String> {
        Ok(json!({"instance": null}).to_string())
    }

    pub fn key(
        &self,
        _pane: Option<&str>,
        _code: i32,
        _meta: i32,
        _unicode: Option<char>,
        _repeat: bool,
    ) -> Result<bool> {
        Ok(false)
    }

    pub fn chord(&self, _pane: Option<&str>, _ch: char, _meta: i32) -> Result<()> {
        Err(unsupported())
    }

    pub fn text_input(&self, _pane: Option<&str>, _text: &str) -> Result<()> {
        Err(unsupported())
    }

    pub fn paste(&self, _pane: Option<&str>, _text: &str) -> Result<()> {
        Err(unsupported())
    }

    pub fn composer_check(&self, _pane: &str, _viewport: Option<&str>) -> Result<String> {
        let off = Gate {
            ok: false,
            reason: Some(Refusal::ReadOnly),
        };
        let check = Check {
            boot: None,
            pane_exists: false,
            visible: false,
            agent: None,
            status: None,
            program: Program::Terminal,
            editor: Editor::NotApplicable,
            editor_span: None,
            insert: off.clone(),
            send: off.clone(),
            chat_send: off.clone(),
            steer: off.clone(),
            phone: off,
        };
        Ok(serde_json::to_string(&check)?)
    }

    pub fn composer_deliver(&self, _request: &str) -> Result<String> {
        Ok(delivery::refused(Refusal::ReadOnly))
    }

    pub fn attachment_begin(&self, _request: &str) -> Result<String> {
        Ok(json!({"outcome": "refused", "reason": Refusal::ReadOnly}).to_string())
    }

    pub fn attachment_discard(&self, _attachment: &str) -> Result<()> {
        Ok(())
    }

    pub fn composer_steer(&self, _request: &str) -> Result<String> {
        Ok(delivery::refused(Refusal::ReadOnly))
    }

    pub fn composer_steer_enter(
        &self,
        _target: &str,
        _receipt: &str,
        _viewport: Option<&str>,
    ) -> Result<String> {
        Ok(delivery::refused(Refusal::ReadOnly))
    }

    pub fn touch(
        &self,
        _pane: &str,
        _kind: Touch,
        _column: u16,
        _row: u16,
        _lines: u16,
    ) -> Result<()> {
        Ok(())
    }

    pub fn agent_launchers(&self) -> Result<String> {
        Ok(json!({"launchers": []}).to_string())
    }

    pub fn start_agent(&self, _request: &str) -> Result<String> {
        Err(unsupported())
    }

    pub fn restart_agent(&self, _pane: &str) -> Result<String> {
        use crate::herdr_core::restart::{Reason, Reply};
        Ok(Reply::Refused {
            reason: Reason::NotOmp,
        }
        .json())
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
mod tests;
