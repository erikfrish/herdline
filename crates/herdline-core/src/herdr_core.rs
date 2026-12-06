//! The `herdr_core` backend: one `herdr-core connect` run on the host over
//! the route's SSH session, sharing herdr-app's spaces, tabs, panes and
//! terminals through its `"herdr-app"` document. Focus and zoom stay on
//! this phone and are never written to the document.
//!
//! The UI thread only enqueues: every command goes through a bounded queue
//! with `try_send`, and a full queue is refused, never waited on. One
//! `herdline-core` thread owns the link's writer, the document and every
//! libghostty terminal, and publishes frames and views into mailboxes.

pub(crate) mod claude_hook;
mod detect;
pub(crate) mod doc;
mod docindex;
mod edits;
pub(crate) mod gemini_launcher;
pub mod identity;
pub(crate) mod keys;
pub(crate) mod layout;
pub(crate) mod link;
pub(crate) mod modes;
pub(crate) mod omp_discovery;
mod omp_guard;
mod present;
mod pump;
pub(crate) mod restart;
pub(crate) mod tsp;
pub(crate) mod view;
pub(crate) mod wire;

use crate::agent::Agent;
use crate::chat::{self, ChatHost};
use crate::launchers;
use crate::reply::{NoEndpoint, Stop};
use crate::util::{lock, sh};
use crate::{
    Error, Result, attach,
    composer::{self, Refusal, Registry},
    control::pty,
    delivery, hold, ingress,
    input::{self, Modifiers, Touch},
    render::RenderFrame,
    session::{Config, UiEvent, outbox::Outbox},
    shown::Shown,
    ssh, steer,
    theme::Theme,
    transcript, visible,
};
use crossbeam_channel::{Receiver, Sender, TrySendError, bounded};
use herdr_client::{ConnectOptions, protocol::ClientPaneInputEvent};
use serde_json::{Map, Value, json};
use std::{
    collections::{HashMap, HashSet},
    net::Shutdown,
    os::unix::net::UnixStream,
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, AtomicU64, Ordering},
    },
    thread,
    time::Duration,
};

/// Rare events waiting for the UI; frames and views never queue here.
const EVENT_CAPACITY: usize = 64;
/// Commands from the UI waiting for the pump; past it they are refused.
const COMMAND_CAPACITY: usize = 64;
/// How long the UI's blocking calls wait for the core's answer.
const TEMPLATES_WAIT: Duration = Duration::from_secs(15);
/// The usable templates of a `templates.list` reply as `(name, description)`.
fn usable_templates(reply: &Value) -> Vec<(String, String)> {
    reply["result"]["templates"]
        .as_array()
        .map(Vec::as_slice)
        .unwrap_or_default()
        .iter()
        .filter(|template| template["error"].is_null())
        .filter_map(|template| {
            let name = template["name"].as_str().filter(|name| !name.is_empty())?;
            Some((
                name.to_owned(),
                template["description"]
                    .as_str()
                    .unwrap_or_default()
                    .to_owned(),
            ))
        })
        .collect()
}

/// `terminal.run` of a template answers once its first message went.
const START_WAIT: Duration = Duration::from_secs(90);
/// How long a restart waits for the agent to quit, and then to be back.
const RESTART_EXIT_WAIT: Duration = Duration::from_secs(10);
const RESTART_START_WAIT: Duration = Duration::from_secs(20);
const RESTART_POLL: Duration = Duration::from_millis(250);
const READ_WAIT: Duration = Duration::from_secs(10);
/// A failed TSP open is not retried sooner than this.
const TSP_RETRY: Duration = Duration::from_secs(2);
/// How long a first prompt waits for the host to say whether omp's composer took it.
const TSP_PROMPT_WAIT: Duration = Duration::from_secs(5);
/// `terminal.interrupt` watches 10 s for an effect before it answers.
const STOP_SECS: u64 = 10;
const STOP_WAIT: Duration = Duration::from_secs(STOP_SECS + 5);
/// Said when a launch is not confirmed, as on Herdr.
const START_UNCONFIRMED: &str =
    "Harness startup was not confirmed; check its terminal before retrying";

/// The methods `request` takes, as the Kotlin app names them.
pub(crate) const METHODS: [&str; 15] = [
    "pane.close",
    "pane.focus",
    "pane.rename",
    "pane.scroll",
    "pane.split",
    "pane.zoom",
    "tab.close",
    "tab.create",
    "tab.focus",
    "tab.rename",
    "terminal.interact",
    "workspace.close",
    "workspace.create",
    "workspace.focus",
    "workspace.rename",
];

/// What each backend can do, by capability key: `null` when it can, else
/// the reason code the UI shows. Chat is further decided per pane in the
/// view (`chat`).
pub fn capabilities(core: bool) -> Value {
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
        let reason = if !core {
            None
        } else {
            match key {
                "terminal.input" | "terminal.resize" | "terminal.paste" => Some("takes_size"),
                "herdr.setup" => Some("core_managed"),
                "pane.rename" => Some("unsupported_backend"),
                _ => None,
            }
        };
        out.insert(key.to_owned(), reason.map_or(Value::Null, Value::from));
    }
    Value::Object(out)
}

/// What the UI thread hands the pump.
enum Command {
    Request {
        id: String,
        method: String,
        params: Value,
    },
    Input {
        pane: Option<String>,
        events: Vec<ClientPaneInputEvent>,
    },
    Touch {
        pane: String,
        kind: Touch,
        column: u16,
        row: u16,
        lines: u16,
    },
    Resize(ConnectOptions),
    Theme(Theme),
    /// One `terminal.send` (paste, then Enter) answered under `receipt`.
    Send {
        receipt: String,
        pane: String,
        text: String,
    },
    /// Composer input written as DATA on `pane`'s interactive stream, with
    /// `receipt` answered once the core has taken it (not once the program
    /// read it). Refused, with `target`'s hold released, when the pane is not
    /// interactive.
    Typed {
        receipt: String,
        target: hold::Target,
        pane: String,
        events: Vec<ClientPaneInputEvent>,
    },
    /// One core call answered under `id`; with `fence`, only while that
    /// pane still shows that terminal.
    Call {
        id: String,
        method: &'static str,
        params: Value,
        fence: Option<(String, String)>,
    },
    /// A delivery `receipt` already done off the core (the omp-native
    /// host took it): answered as delivered, in order with every other.
    Answered {
        receipt: String,
    },
    Liveness,
    Disconnect,
}

/// The maps the pump publishes about panes, swapped in whole.
#[derive(Debug, Default)]
struct PaneIndex {
    /// Confirmed agent instances, by pane: Chat reads and sends only these.
    instances: HashMap<String, transcript::Core>,
    /// omp-native blocks, by pane: the live terminal that hosts each one's OMP.
    /// Herdr may also place that terminal as a pane of its own, whose id then
    /// keys its instance; the block reads and sends through that instance.
    hosts: HashMap<String, String>,
    /// Panes whose live terminal runs an OMP without hook labels, by pane:
    /// their terminal address. Chat only reads these, through the probe.
    hookless: HashMap<String, String>,
    /// omp-native blocks whose OMP has no session yet, by pane: the host's
    /// stand-in instance, which Chat follows and prompts through.
    waiting: HashMap<String, transcript::Core>,
    /// Every terminal pane, by pane: its terminal address.
    terminals: HashMap<String, String>,
    /// Panes whose terminal this phone holds interactively.
    interactive: HashSet<String>,
}

/// Lock order, outermost first, wherever two are held at once: the process
/// statics `HOLDS` then `STEERS` (see `hold` and `steer`), then `registry`,
/// then `out`'s `shown`, then `index`, then `waiters`, `tsp` and `exec`. No
/// code takes them in another order; a thread that waits on the host holds
/// none of them.
struct Shared {
    out: Outbox,
    registry: Mutex<Registry>,
    /// Answers a blocking UI call waits for, by request id.
    waiters: Mutex<HashMap<String, Sender<Value>>>,
    exec: Mutex<Option<ssh::Exec>>,
    /// What the pump knows of each pane that Chat and the composer ask the
    /// UI threads about, behind one lock.
    index: Mutex<PaneIndex>,
    /// Live links to omp-native hosts, by pane.
    tsp: Mutex<HashMap<String, Arc<tsp::Link>>>,
    /// A second handle on the link's socket, so a disconnect from the UI
    /// ends it without waiting for the writer.
    closer: Mutex<Option<UnixStream>>,
    stop: AtomicBool,
    /// Input was refused on a full queue: every later input is refused too
    /// until the pump has drained it, so no keystroke lands past a gap.
    refusing: AtomicBool,
    session: String,
    link: u64,
    next: AtomicU64,
}

impl Shared {
    fn emit(&self, event: UiEvent) {
        self.out.emit(event);
    }

    /// The answer to request `id`: to the UI call waiting on it, else to the
    /// UI as a `Response`. A waiter that gave up drops it.
    fn respond(&self, id: &str, response: Value) {
        if let Some(waiter) = lock(&self.waiters).remove(id) {
            let _ = waiter.try_send(response);
            return;
        }
        self.emit(UiEvent::Response {
            request_id: id.to_owned(),
            response,
        });
    }

    fn next(&self) -> u64 {
        self.next.fetch_add(1, Ordering::Relaxed)
    }
}

fn queue_full() -> Error {
    Error::CoreError {
        kind: "busy".to_owned(),
        message: "queue_full".to_owned(),
    }
}

pub struct Core {
    shared: Arc<Shared>,
    events: Receiver<UiEvent>,
    commands: Sender<Command>,
}

impl std::fmt::Debug for Core {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Core").finish_non_exhaustive()
    }
}

impl ChatHost for Core {
    fn session(&self) -> &str {
        &self.shared.session
    }

    fn boot(&self) -> Option<String> {
        lock(&self.shared.registry).boot.clone()
    }

    fn exec(&self) -> Option<ssh::Exec> {
        lock(&self.shared.exec).clone()
    }

    fn with_omp<R>(
        &self,
        pane: &str,
        call: impl FnOnce(transcript::BackendSource<'_>) -> R,
    ) -> Option<R> {
        let core = self.instance(pane)?;
        Some(call(transcript::BackendSource::Core(&core)))
    }

    /// The agents with a control path of their own (Codex, OpenCode, Kilo,
    /// Claude's dialogs) go through it behind the confirmed instance, exactly
    /// as on Herdr; the rest, Pi included, have none and report it.
    fn other_agent(&self, exec: &ssh::Exec, request: ingress::Request) -> Result<String> {
        let send = request.op == ingress::Op::Send;
        match self.instance(&request.pane) {
            Some(core) => {
                crate::agent_chat::run(exec, transcript::BackendSource::Core(&core), request)
            }
            None if send => Ok(delivery::refused(Refusal::InstanceUnknown)),
            None => Ok(NoEndpoint::Unusable {
                reason: "instance_unknown",
            }
            .json()),
        }
    }

    fn stop(&self, _exec: &ssh::Exec, request: &ingress::Request) -> String {
        Core::stop(self, request)
    }
}

impl Core {
    /// Start connecting. Returns at once; progress and failure arrive as
    /// [`UiEvent`]s.
    pub fn connect(config: Config, link: u64) -> Result<Self> {
        let (events_tx, events) = bounded(EVENT_CAPACITY);
        let (commands, commands_rx) = bounded(COMMAND_CAPACITY);
        let Config {
            route,
            options,
            theme,
            ..
        } = config;
        let session = route.session.trim().to_owned();
        let shared = Arc::new(Shared {
            out: Outbox::new(
                events_tx,
                Shown::opened(options.surface_size.cols, options.surface_size.rows),
            ),
            registry: Mutex::default(),
            waiters: Mutex::default(),
            exec: Mutex::default(),
            index: Mutex::default(),
            tsp: Mutex::default(),
            closer: Mutex::default(),
            stop: AtomicBool::default(),
            refusing: AtomicBool::default(),
            session,
            link,
            next: AtomicU64::new(1),
        });
        if !link::valid_session(&shared.session) {
            shared.emit(UiEvent::Disconnected {
                reason: "invalid_session".to_owned(),
            });
            return Ok(Self {
                shared,
                events,
                commands,
            });
        }
        let pump_shared = shared.clone();
        thread::Builder::new()
            .name("herdline-core".into())
            .spawn(move || pump::run(pump_shared, route, options, theme, commands_rx))?;
        Ok(Self {
            shared,
            events,
            commands,
        })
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

    fn exec(&self) -> Result<ssh::Exec> {
        lock(&self.shared.exec).clone().ok_or(Error::NotReady)
    }

    /// Stage and verify the exact extensions that the managed launch loads.
    fn provision_omp(&self) -> Result<Value> {
        use base64::{Engine, engine::general_purpose::STANDARD};
        use herdr_client::shell_quote;
        let script = crate::host_assets::HERDR_INSTALL_OMP_RUNTIME;
        // One payload per line on stdin: together they outgrow one argument.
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

    /// The Chat integration in the host's OMP extension discovery: its
    /// status, or the install or uninstall the user asked for, as the
    /// contract JSON line of [`omp_discovery`]. Blocks on the host.
    pub fn omp_chat_integration(&self, action: &str) -> Result<String> {
        omp_discovery::run(&self.exec()?, omp_discovery::Action::parse(action)?)
    }

    /// Herdline's Gemini launcher and session hook on the host: its status,
    /// or the install or uninstall asked for, as one JSON line of
    /// [`gemini_launcher`]. Blocks on the host.
    pub fn gemini_chat_integration(&self, action: &str) -> Result<String> {
        gemini_launcher::run(&self.exec()?, gemini_launcher::Action::parse(action)?)
    }

    /// The Herdline hook in Claude Code's settings on the host: its status,
    /// or the install or uninstall asked for, as one JSON line of
    /// [`claude_hook`]. Blocks on the host.
    pub fn claude_chat_integration(&self, action: &str) -> Result<String> {
        claude_hook::run(&self.exec()?, claude_hook::Action::parse(action)?)
    }

    /// The confirmed instance in `pane`, if the host confirmed one; for an
    /// omp-native block, its host terminal's, as this block's.
    fn instance(&self, pane: &str) -> Option<transcript::Core> {
        let index = lock(&self.shared.index);
        if let Some(core) = index.instances.get(pane) {
            return Some(core.clone());
        }
        let host = index.hosts.get(pane)?;
        let mut core = index
            .instances
            .values()
            .find(|core| &core.identity.terminal_id == host)?
            .clone();
        core.identity.pane_id = pane.to_owned();
        Some(core)
    }

    /// A draft and a delivery both need the current agent, not an earlier
    /// foreground sample with the same numeric PID. On hosts without the
    /// kernel proof, keep the existing claim for this link only. An OMP the
    /// omp-native host runs, whose prompts go through that host (fenced on
    /// the OMP pid), is its confirmed claim until OMP writes its session
    /// file: a first prompt need not wait for one.
    fn current_identity(&self, pane: &str) -> Option<transcript::Identity> {
        let core = self.native_instance(pane)?;
        if core.run.is_none() {
            return Some(core.identity);
        }
        let current = match transcript::core_instance(&self.exec().ok()?, &core) {
            Ok(Some(current)) => current,
            Ok(None) if core.host_state.is_some() => return Some(core.identity),
            _ => return None,
        };
        let latest = self.native_instance(pane)?;
        (current.start.is_some()
            && latest.identity == core.identity
            && latest.session_id == core.session_id
            && latest.run == core.run)
            .then_some(current)
    }

    /// [`Self::instance`], or for an omp-native block whose OMP has no
    /// session yet, the host's stand-in.
    fn native_instance(&self, pane: &str) -> Option<transcript::Core> {
        self.instance(pane)
            .or_else(|| lock(&self.shared.index).waiting.get(pane).cloned())
    }

    /// The first prompt of an OMP the omp-native host runs before it has a
    /// session, over the pane's live link: it has no pid to fence on, and the
    /// host says whether omp's composer took it. `Ok(false)`: written, never
    /// answered.
    fn first_prompt(
        &self,
        pane: &str,
        core: &transcript::Core,
        receipt: &str,
        text: &str,
        attachments: &[attach::Attachment],
    ) -> std::result::Result<bool, Refusal> {
        if attachments
            .iter()
            .any(|file| file.kind == attach::Kind::Image)
        {
            return Err(Refusal::CoreImageNeedsIngress);
        }
        let link = lock(&self.shared.tsp).get(pane).cloned();
        let link = link
            .filter(|link| link.instance() == &tsp::Instance::of(core) && !link.dead())
            .ok_or(Refusal::InstanceUnknown)?;
        let prompted = link.prompt(
            receipt,
            &attach::with_files(text, attachments),
            TSP_PROMPT_WAIT,
        );
        tracing::info!(
            pane,
            ?prompted,
            "first prompt sent through the omp-native host"
        );
        match prompted {
            tsp::Prompted::Took => Ok(true),
            tsp::Prompted::Unanswered => Ok(false),
            tsp::Prompted::Unsent => Err(Refusal::InstanceUnknown),
            tsp::Prompted::Refused(reason) => Err(match reason.as_str() {
                "no_composer" => Refusal::EditorNone,
                "draft" => Refusal::RemoteDraft,
                _ => Refusal::EditorUnrecognized,
            }),
        }
    }

    fn check_instance(
        &self,
        pane: &str,
        expected: &transcript::Identity,
    ) -> std::result::Result<(), Refusal> {
        composer::same_instance(expected, self.current_identity(pane).as_ref())
    }

    /// A chat view of a pane's transcript. Blocks on the host. A confirmed
    /// instance is read through its claim; otherwise a hookless OMP is read
    /// only through the probe: the terminal the view shows now for a first
    /// read, and for a later one exactly the terminal the caller was shown.
    pub fn transcript(&self, request: &str) -> Result<String> {
        let exec = self.exec()?;
        let request: transcript::Request = serde_json::from_str(request)?;
        let response = match self.native_instance(&request.pane) {
            Some(core) if core.unwritten() => transcript::Answer::from(transcript::Stop::Pending),
            Some(core) => {
                transcript::fetch(&exec, transcript::BackendSource::Core(&core), &request)?
            }
            None => {
                let terminal = match &request.expect {
                    None => lock(&self.shared.index)
                        .hookless
                        .get(&request.pane)
                        .cloned(),
                    Some(expect) if expect.source == transcript::omp_probe::SOURCE => {
                        Some(expect.terminal_id.clone())
                    }
                    Some(_) => None,
                }
                .ok_or(Error::NoTranscript)?;
                let probe = transcript::Probe {
                    terminal,
                    session: self.shared.session.clone(),
                };
                transcript::fetch(&exec, transcript::BackendSource::Probe(&probe), &request)?
            }
        };
        Ok(serde_json::to_string(&response)?)
    }

    /// The link [`crate::watch`] watches this connection's session files over.
    pub fn watch_exec(&self) -> Result<ssh::Exec> {
        self.exec()
    }

    /// The session file a read of `expect` in `pane` comes from, through
    /// the same source [`Self::transcript`] reads it by; see
    /// [`transcript::watch_path`]. Blocks on the host.
    pub fn watch_path(
        &self,
        pane: &str,
        expect: &transcript::Identity,
    ) -> Result<Option<crate::watch::Target>> {
        let exec = self.exec()?;
        match self.native_instance(pane) {
            Some(core) if core.unwritten() => Err(Error::NoTranscript),
            Some(core) => {
                transcript::watch_path(&exec, transcript::BackendSource::Core(&core), pane, expect)
            }
            None if expect.source == transcript::omp_probe::SOURCE => {
                let probe = transcript::Probe {
                    terminal: expect.terminal_id.clone(),
                    session: self.shared.session.clone(),
                };
                transcript::watch_path(&exec, transcript::BackendSource::Probe(&probe), pane, expect)
            }
            None => Err(Error::NoTranscript),
        }
    }

    /// The live view of an omp-native pane's host, as the contract JSON of
    /// [`tsp`], once its revision passes `since` or after `wait_ms`. Opens the
    /// pane's link on first use, and again after it ended or its instance
    /// changed. Blocks: Kotlin calls it off the main thread.
    pub fn tsp_poll(&self, pane: &str, since: u64, wait_ms: u64) -> Result<String> {
        let wait = Duration::from_millis(wait_ms.min(60_000));
        let unavailable =
            |error: Option<&str>| json!({"rev": 0, "available": false, "error": error}).to_string();
        let Some(core) = self
            .native_instance(pane)
            .filter(|core| core.host_state.is_some())
        else {
            self.tsp_close(pane);
            return Ok(unavailable(None));
        };
        let wanted = tsp::Instance::of(&core);
        let held = lock(&self.shared.tsp).get(pane).cloned();
        let link = match held {
            Some(link) if link.instance() == &wanted && !(link.dead() && since >= link.rev()) => {
                link
            }
            held => {
                let floor = held.as_ref().map_or(0, |link| link.rev()).max(since);
                if let Some(link) = held {
                    link.close();
                }
                let Ok(exec) = self.exec() else {
                    return Ok(unavailable(Some("not_connected")));
                };
                match tsp::open(&exec, &core, floor) {
                    Ok(link) => {
                        let link = Arc::new(link);
                        if let Some(old) =
                            lock(&self.shared.tsp).insert(pane.to_owned(), link.clone())
                        {
                            old.close();
                        }
                        link
                    }
                    Err(word) => {
                        thread::sleep(wait.min(TSP_RETRY));
                        return Ok(unavailable(Some(word)));
                    }
                }
            }
        };
        Ok(link.poll(since, wait))
    }

    /// One client message to an omp-native pane's host; false when the pane
    /// has no live link for its current instance.
    pub fn tsp_send(&self, pane: &str, message: &str) -> bool {
        let Some(core) = self.native_instance(pane) else {
            return false;
        };
        let link = lock(&self.shared.tsp).get(pane).cloned();
        link.is_some_and(|link| link.instance() == &tsp::Instance::of(&core) && link.send(message))
    }

    /// Drops the pane's link.
    pub fn tsp_close(&self, pane: &str) {
        if let Some(link) = lock(&self.shared.tsp).remove(pane) {
            link.close();
        }
    }

    /// Chat's own-agent route: OMP's ingress endpoint, found through the
    /// confirmed claim exactly as through Herdr's report, and the guarded
    /// stop through the core's own interrupt. Blocks on the host.
    pub fn ingress(&self, request: &str) -> Result<String> {
        let request: ingress::Request = serde_json::from_str(request)?;
        // Chat's send to an OMP the omp-native host has no session for yet.
        if request.op == ingress::Op::Send
            && request.session == self.shared.session
            && let Some(core) = self
                .native_instance(&request.pane)
                .filter(|core| core.unwritten())
        {
            return Ok(
                match self.first_prompt(
                    &request.pane,
                    &core,
                    &request.id,
                    &request.text,
                    &request.attachments,
                ) {
                    Ok(true) => ingress::accepted(&request.id),
                    Ok(false) => ingress::uncertain(&request.id),
                    Err(reason) => ingress::refused(reason),
                },
            );
        }
        chat::ingress(self, request)
    }

    /// Chat's controls for an OMP in a terminal: commands, models, thinking
    /// and context through its ingress endpoint, found through the confirmed
    /// claim as for [`Self::ingress`]; an omp-native block answers `tsp`.
    /// Blocks on the host.
    pub fn omp_control(&self, request: &str) -> Result<String> {
        chat::omp_control(self, serde_json::from_str(request)?)
    }

    /// The files under a host folder for the composer's `@` completion, as
    /// JSON; see [`chat::host_files`]. Blocks on the host.
    pub fn host_files(&self, request: &str) -> Result<String> {
        chat::host_files(self, request)
    }

    fn id(&self, kind: &str) -> String {
        format!("core-{kind}{}-{}", self.shared.link, self.shared.next())
    }

    /// Queue `command`, whose answer under `id` goes to the receiver.
    fn post(&self, id: &str, command: Command) -> Result<Receiver<Value>> {
        let (waiter, answer) = bounded(1);
        lock(&self.shared.waiters).insert(id.to_owned(), waiter);
        if let Err(error) = self.send(command) {
            lock(&self.shared.waiters).remove(id);
            return Err(error);
        }
        Ok(answer)
    }

    /// One core call, waited on; `None` when no answer came in time.
    fn ask(
        &self,
        method: &'static str,
        params: Value,
        fence: Option<(String, String)>,
        timeout: Duration,
    ) -> Result<Option<Value>> {
        let id = self.id("w");
        let answer = self.post(
            &id,
            Command::Call {
                id: id.clone(),
                method,
                params,
                fence,
            },
        )?;
        Ok(answer.recv_timeout(timeout).ok())
    }

    /// Stop the working agent in the request's pane with the core's own
    /// interrupt (Esc for a program that reports status), behind the same
    /// instance, hold and screen guards as Herdr's PTY stop. Nothing is
    /// pressed twice; whatever is not observed is uncertain.
    fn stop(&self, request: &ingress::Request) -> String {
        let refused = |reason: pty::Refusal| {
            tracing::info!(?reason, "stop refused");
            Stop::Refused { reason }.json()
        };
        let uncertain = Stop::Uncertain {
            reason: Refusal::Unconfirmed,
        }
        .json();
        let pane = request.pane.as_str();
        if self.check_instance(pane, &request.instance).is_err() {
            return refused(pty::Refusal::AgentChanged);
        }
        let terminal = request.instance.terminal_id.clone();
        let fence = Some((pane.to_owned(), terminal.clone()));
        // Off the drawn surface, the core's own read of its screen decides.
        let screen = if self.with_surface(|_, surface| pty::on_surface(surface, pane)) {
            None
        } else {
            let read = self.ask(
                "terminal.read",
                json!({"terminal": terminal, "lines": 0}),
                fence.clone(),
                READ_WAIT,
            );
            match read {
                Ok(Some(reply)) => match reply["result"]["text"].as_str() {
                    Some(text) => Some(text.lines().map(str::to_owned).collect::<Vec<_>>()),
                    None => return refused(pty::Refusal::ScreenUnread),
                },
                _ => return refused(pty::Refusal::ScreenUnread),
            }
        };
        if screen.is_some() && self.check_instance(pane, &request.instance).is_err() {
            return refused(pty::Refusal::AgentChanged);
        }
        let target = request.target();
        let holds = hold::holds();
        let mut steers = steer::steers();
        if holds.is_held(&target) || steers.takes(&target, self.shared.link) {
            return refused(pty::Refusal::Unsettled);
        }
        let decided = self.with_surface(|registry, surface| {
            pty::admit(
                registry,
                surface,
                &request.boot,
                pane,
                request.instance.agent,
                screen.as_deref(),
            )
        });
        let key = match decided {
            Ok(key) => key,
            Err(reason) => return refused(reason),
        };
        let pty::Key::Esc = key;
        let id = self.id("i");
        let answer = self.post(
            &id,
            Command::Call {
                id: id.clone(),
                method: "terminal.interrupt",
                params: json!({"terminal": terminal, "timeout": STOP_SECS}),
                fence,
            },
        );
        // The pump takes the hold lock to settle input: never wait under it.
        drop(steers);
        drop(holds);
        let Ok(answer) = answer else {
            return refused(pty::Refusal::KeyUnsent);
        };
        let Ok(reply) = answer.recv_timeout(STOP_WAIT) else {
            return uncertain;
        };
        match reply["error"]["kind"].as_str() {
            Some("pane_changed") => return refused(pty::Refusal::AgentChanged),
            Some("not_found" | "finished" | "unavailable" | "invalid_params") => {
                return refused(pty::Refusal::KeyUnsent);
            }
            Some(_) => return uncertain,
            None => {}
        }
        if reply["result"]["outcome"].as_str() == Some("stopped") {
            Stop::Stopped { key }.json()
        } else {
            uncertain
        }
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

    fn with_surface<T>(&self, decide: impl FnOnce(&Registry, &composer::Surface<'_>) -> T) -> T {
        let registry = lock(&self.shared.registry);
        let shown = self.shared.out.shown();
        decide(&registry, &shown.surface(false))
    }

    pub fn composer_check(&self, pane: &str, viewport: Option<&str>) -> Result<String> {
        let viewport: Option<visible::Viewport> = match viewport {
            Some(json) => serde_json::from_str(json)?,
            None => None,
        };
        let mut check = self.with_surface(|registry, surface| {
            let phone = composer::Phone {
                viewport: viewport.as_ref(),
                bind: visible::Bind {
                    node: None,
                    session: &self.shared.session,
                    boot: viewport
                        .as_ref()
                        .and_then(|viewport| viewport.boot.as_ref())
                        .and(registry.boot.as_deref()),
                    pane,
                    instance: None,
                },
            };
            composer::check(registry, surface, pane, &phone)
        });
        // An OMP the omp-native host runs takes its prompt through the host, at rest or working
        // (OMP queues it): no box on screen gates it.
        if check.pane_exists
            && self
                .native_instance(pane)
                .is_some_and(|core| core.host_state.is_some())
        {
            let ok = composer::Gate {
                ok: true,
                reason: None,
            };
            check.send = ok.clone();
            check.chat_send = ok;
        }
        Ok(serde_json::to_string(&check)?)
    }

    /// Submit composer text to exactly the pane it names with one
    /// `terminal.send`, which pastes and presses Enter; Insert alone writes
    /// its bracketed paste on this phone's interactive stream of the pane,
    /// and is refused when the phone does not hold it. The target stays
    /// held from the enqueue until the core answers it.
    pub fn composer_deliver(&self, request: &str) -> Result<String> {
        let mut request: composer::Request = serde_json::from_str(request)?;
        request.text = composer::clean(&request.text);
        if request.session != self.shared.session {
            return Ok(delivery::refused(Refusal::BootChanged));
        }
        let interactive = lock(&self.shared.index).interactive.contains(&request.pane);
        // Insert alone is a bracketed paste on this phone's own stream.
        if !request.submit && !interactive {
            return Ok(delivery::refused(Refusal::TakesSize));
        }
        // terminal.send has one text paste; it cannot send the separate
        // image pastes OMP needs. Do not submit an incomplete draft. An
        // omp-native host pastes them itself (below).
        let hosted = self
            .native_instance(&request.pane)
            .is_some_and(|core| core.host_state.is_some());
        if request.submit
            && !hosted
            && request
                .attachments
                .iter()
                .any(|file| file.kind == attach::Kind::Image)
        {
            return Ok(delivery::refused(Refusal::CoreImageNeedsIngress));
        }
        if !request.attachments.is_empty() {
            let Ok(exec) = self.exec() else {
                return Ok(delivery::refused(Refusal::AttachmentMissing));
            };
            match attach::present(&exec, &request.attachments) {
                Ok(true) => {}
                Ok(false) => return Ok(delivery::refused(Refusal::AttachmentMissing)),
                Err(error) => {
                    tracing::warn!(%error, "staged attachments not checked");
                    return Ok(delivery::refused(Refusal::AttachmentMissing));
                }
            }
        }
        if let Some(expected) = &request.instance
            && let Err(reason) = self.check_instance(&request.pane, expected)
        {
            return Ok(delivery::refused(reason));
        }
        let target = request.target();
        // The first prompt of an OMP the omp-native host runs, before it has a session: it
        // has no pid to fence on, so it goes over the live link, which the host answers.
        if request.submit
            && let Some(core) = self.native_instance(&request.pane)
            && core.unwritten()
        {
            let receipt = format!("core-{}-{}", self.shared.link, self.shared.next());
            return Ok(
                match self.first_prompt(
                    &request.pane,
                    &core,
                    &receipt,
                    &request.text,
                    &request.attachments,
                ) {
                    Ok(true) => match self.commands.try_send(Command::Answered {
                        receipt: receipt.clone(),
                    }) {
                        Ok(()) => json!({"outcome": "queued", "receipt": receipt}).to_string(),
                        Err(_) => json!({"outcome": "queued", "receipt": ""}).to_string(),
                    },
                    Ok(false) => json!({"outcome": "queued", "receipt": ""}).to_string(),
                    Err(reason) => delivery::refused(reason),
                },
            );
        }
        // An OMP the omp-native host runs has no terminal: its host takes the prompt, with OMP's
        // own atomic send, which keeps a draft there for recall instead of merging into it.
        if request.submit
            && let Some(core) = self.instance(&request.pane)
            && let (Some(state), Some(pid)) = (core.host_state.clone(), core.identity.pid)
        {
            // Files, already checked on the host, ride in the text as the pane route sends them;
            // images go through the host's paste.
            let Ok(exec) = self.exec() else {
                return Ok(delivery::refused(Refusal::NotConnected));
            };
            let receipt = format!("core-{}-{}", self.shared.link, self.shared.next());
            let text = attach::with_files(&request.text, &request.attachments);
            let images: Vec<String> = request
                .attachments
                .iter()
                .filter(|file| file.kind == attach::Kind::Image)
                .map(|file| file.path.clone())
                .collect();
            return Ok(
                match ingress::host_call(&exec, &state, pid, &receipt, "prompt", &text, &images) {
                    ingress::HostAnswer::Done(_) => {
                        match self.commands.try_send(Command::Answered {
                            receipt: receipt.clone(),
                        }) {
                            Ok(()) => json!({"outcome": "queued", "receipt": receipt}).to_string(),
                            // It went, but its answer cannot come: unconfirmed, never refused.
                            Err(_) => json!({"outcome": "queued", "receipt": ""}).to_string(),
                        }
                    }
                    ingress::HostAnswer::Refused(reason) => delivery::refused(reason),
                    ingress::HostAnswer::Unusable => delivery::refused(Refusal::InstanceUnknown),
                    ingress::HostAnswer::Unknown => {
                        json!({"outcome": "queued", "receipt": ""}).to_string()
                    }
                },
            );
        }
        let mut holds = hold::holds();
        if holds.is_held(&target) || steer::steers().takes(&target, self.shared.link) {
            return Ok(delivery::refused(Refusal::Unsettled));
        }
        if let Err(reason) =
            self.with_surface(|registry, surface| composer::admit(registry, surface, &request))
        {
            return Ok(delivery::refused(reason));
        }
        let receipt = format!("core-{}-{}", self.shared.link, self.shared.next());
        let command = if request.submit {
            Command::Send {
                receipt: receipt.clone(),
                pane: request.pane.clone(),
                text: attach::with_files(&request.text, &request.attachments),
            }
        } else {
            Command::Typed {
                receipt: receipt.clone(),
                target: target.clone(),
                pane: request.pane.clone(),
                events: attach::pastes(&request.text, &request.attachments),
            }
        };
        // Held under the hold lock, so the pump's answer cannot pass it.
        match self.commands.try_send(command) {
            Ok(()) => {
                holds.hold_until(target, self.shared.link, receipt.clone());
                Ok(json!({"outcome": "queued", "receipt": receipt}).to_string())
            }
            // Nothing was queued, so nothing left.
            Err(_) => Ok(delivery::refused(Refusal::QueueFull)),
        }
    }

    pub fn attachment_begin(&self, request: &str) -> Result<String> {
        let begin: attach::Begin = serde_json::from_str(request)?;
        let boot = lock(&self.shared.registry).boot.clone();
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

    /// A steer's paste alone, on this phone's interactive stream, staged for
    /// its Enter, which goes only once the paste is seen on screen in the
    /// same instance's box. The same gates as Herdr's.
    pub fn composer_steer(&self, request: &str) -> Result<String> {
        let mut request: composer::SteerRequest = serde_json::from_str(request)?;
        request.text = composer::clean(&request.text);
        let refused_as = delivery::refused;
        if request.session != self.shared.session {
            return Ok(refused_as(Refusal::BootChanged));
        }
        let target = request.target();
        let Some(expected) = request.instance.clone() else {
            return Ok(refused_as(Refusal::InstanceUnknown));
        };
        if let Err(reason) = self.check_instance(&request.pane, &expected) {
            return Ok(refused_as(reason));
        }
        if !lock(&self.shared.index).interactive.contains(&request.pane) {
            return Ok(delivery::refused(Refusal::TakesSize));
        }
        let mut holds = hold::holds();
        let mut steers = steer::steers();
        if holds.is_held(&target) || steers.takes(&target, self.shared.link) {
            return Ok(refused_as(Refusal::Unsettled));
        }
        if let Err(reason) = self
            .with_surface(|registry, surface| composer::admit_steer(registry, surface, &request))
        {
            return Ok(refused_as(reason));
        }
        let receipt = format!("core-{}-{}", self.shared.link, self.shared.next());
        let command = Command::Typed {
            receipt: receipt.clone(),
            target: target.clone(),
            pane: request.pane.clone(),
            events: vec![ClientPaneInputEvent::Paste(request.text.clone())],
        };
        if self.commands.try_send(command).is_err() {
            return Ok(delivery::refused(Refusal::QueueFull));
        }
        holds.hold_until(target.clone(), self.shared.link, receipt.clone());
        steers.stage(
            target,
            steer::Staged {
                boot: request.boot,
                link: self.shared.link,
                receipt: receipt.clone(),
                agent: request.agent,
                instance: expected,
                text: request.text,
                chat: request.chat,
            },
        );
        Ok(json!({"outcome": "staged", "receipt": receipt}).to_string())
    }

    /// The steer's one Enter, under the same decision as Herdr's
    /// ([`steer::next`]), on the same interactive stream.
    pub fn composer_steer_enter(
        &self,
        target: &str,
        receipt: &str,
        viewport: Option<&str>,
    ) -> Result<String> {
        let target: hold::Target = serde_json::from_str(target)?;
        let viewport: Option<visible::Viewport> = match viewport {
            Some(json) => serde_json::from_str(json)?,
            None => None,
        };
        let now = self.current_identity(&target.pane);
        let mut holds = hold::holds();
        let mut steers = steer::steers();
        let staged = steers.get(&target);
        let instance = staged.map_or(Ok(()), |staged| {
            composer::same_instance(&staged.instance, now.as_ref())
        });
        let gate = staged.map_or(Ok(()), |staged| {
            let phone = composer::Phone {
                viewport: viewport.as_ref(),
                bind: visible::Bind {
                    node: Some(&target.node),
                    session: &target.session,
                    boot: Some(&staged.boot),
                    pane: &target.pane,
                    instance: Some(Some(&staged.instance)),
                },
            };
            self.with_surface(|registry, surface| {
                composer::admit_steer_enter(
                    registry,
                    surface,
                    &staged.boot,
                    &target.pane,
                    staged.agent.as_deref(),
                    &staged.text,
                    (!staged.chat).then_some(&phone),
                )
            })
        });
        let next = steer::next(
            staged,
            self.shared.link,
            receipt,
            holds.is_held(&target),
            instance,
            gate,
        );
        match next {
            steer::Next::Wait(reason) => {
                Ok(json!({"outcome": "waiting", "reason": reason}).to_string())
            }
            steer::Next::End(reason) => {
                steers.end(&target);
                Ok(delivery::refused(reason))
            }
            steer::Next::Enter => {
                if !lock(&self.shared.index).interactive.contains(&target.pane) {
                    steers.end(&target);
                    return Ok(delivery::refused(Refusal::TakesSize));
                }
                if steers.end(&target).is_none() {
                    return Ok(delivery::refused(Refusal::SteerExpired));
                }
                let enter = format!("core-{}-{}", self.shared.link, self.shared.next());
                let command = Command::Typed {
                    receipt: enter.clone(),
                    target: target.clone(),
                    pane: target.pane.clone(),
                    events: vec![input::enter()],
                };
                // The steer has ended: a refused queue never presses Enter later.
                if self.commands.try_send(command).is_err() {
                    return Ok(delivery::refused(Refusal::QueueFull));
                }
                holds.hold_until(target, self.shared.link, enter.clone());
                Ok(json!({"outcome": "queued", "receipt": enter}).to_string())
            }
        }
    }

    pub fn touch(&self, pane: &str, kind: Touch, column: u16, row: u16, lines: u16) -> Result<()> {
        self.send(Command::Touch {
            pane: pane.to_owned(),
            kind,
            column,
            row,
            lines,
        })
    }

    pub fn resize(&self, options: ConnectOptions) -> Result<()> {
        let size = options.surface_size;
        let mut shown = self.shared.out.shown();
        let before = shown.request(size.cols, size.rows);
        let sent = self.send(Command::Resize(options));
        if sent.is_err() {
            shown.unsent(before);
        }
        sent
    }

    pub fn set_theme(&self, theme: Theme) {
        let _ = self.commands.try_send(Command::Theme(theme));
    }

    /// Queue one of the Kotlin app's methods; its answer arrives as a
    /// `Response` carrying the returned ID.
    pub fn request(&self, method: &str, params: Value) -> Result<String> {
        if !METHODS.contains(&method) {
            return Err(Error::UnknownMethod(method.to_owned()));
        }
        let id = format!("core-r{}-{}", self.shared.link, self.shared.next());
        self.send(Command::Request {
            id: id.clone(),
            method: method.to_owned(),
            params,
        })?;
        Ok(id)
    }

    /// The core's templates, as the launcher picker lists them: each usable
    /// template by name, its description beside it.
    pub fn agent_launchers(&self) -> Result<String> {
        let reply = self
            .ask("templates.list", json!({}), None, TEMPLATES_WAIT)?
            .ok_or(Error::NotReady)?;
        if let Some(error) = reply["error"].as_object() {
            return Err(Error::CoreError {
                kind: error
                    .get("kind")
                    .and_then(Value::as_str)
                    .unwrap_or("error")
                    .to_owned(),
                message: error
                    .get("message")
                    .and_then(Value::as_str)
                    .unwrap_or_default()
                    .to_owned(),
            });
        }
        let templates = usable_templates(&reply);
        let host = self.core_host()?;
        let omp_found = host.agents.iter().any(|(kind, _)| *kind == "omp");
        // omp is one choice, and it always starts with Chat's extensions: neither
        // an `omp` template nor the bare program is offered beside it.
        let mut launchers: Vec<Value> = templates
            .iter()
            .filter(|(name, _)| name != launchers::OMP_WITH_CHAT && !(omp_found && name == "omp"))
            .map(|(name, description)| {
                json!({
                    "kind": name,
                    "label": name,
                    "description": description,
                })
            })
            .collect();
        // One entry per kind: a template of an agent's name already starts it.
        for (kind, _) in &host.agents {
            if templates.iter().any(|(name, _)| name == kind) || (omp_found && *kind == "omp") {
                continue;
            }
            let agent = Agent::parse(kind)
                .map(launchers::agent_label)
                .unwrap_or(kind);
            launchers.push(json!({"kind": kind, "label": agent}));
        }
        if omp_found {
            launchers.insert(0, json!({"kind": launchers::OMP_WITH_CHAT, "label": "omp"}));
        }
        // The native omp (herdr-app's omp-native panel) where it can be made: the app
        // offers it first, as Tern's one omp is native too.
        if host.native_mod && omp_found && host.bun.is_some() {
            launchers.push(json!({"kind": "omp-native", "label": "omp"}));
        }
        Ok(json!({"launchers": launchers}).to_string())
    }

    /// One bounded probe of the host: agents, bun, home, the omp-native mod.
    fn core_host(&self) -> Result<launchers::CoreHost> {
        let output = self
            .exec()?
            .run(sh(&launchers::core_probe_command()), READ_WAIT, 4096)?;
        launchers::parse_core_probe(&output)
    }

    /// The usable templates of the core, `(name, description)`.
    fn templates(&self) -> Result<Vec<(String, String)>> {
        let reply = self
            .ask("templates.list", json!({}), None, TEMPLATES_WAIT)?
            .ok_or(Error::NotReady)?;
        Ok(usable_templates(&reply))
    }

    /// Start template `kind` for the fresh pane the UI just made, through
    /// `terminal.run` and a fenced document write (see the pump's
    /// `launch`). Blocks until the core answers.
    pub fn start_agent(&self, request: &str) -> Result<String> {
        let value: Value = serde_json::from_str(request)?;
        let boot = lock(&self.shared.registry).boot.clone();
        if boot.is_none() || value["boot"].as_str() != boot.as_deref() {
            return Err(Error::BadReply);
        }
        let text = |key: &str| {
            value[key]
                .as_str()
                .filter(|text| !text.is_empty())
                .ok_or(Error::BadReply)
        };
        let kind = text("kind")?;
        let mut params = json!({
            "pane": text("pane")?,
            "tab": text("tab")?,
            "terminal": text("terminal")?,
            "kind": kind,
            "name": value["name"].as_str().unwrap_or_default(),
        });
        if kind == launchers::OMP_WITH_CHAT {
            params["managed_omp"] = self.provision_omp()?;
        } else if kind == "omp-native" {
            let host = self.core_host()?;
            let path = |kind: &str| host.agents.iter().find(|(k, _)| *k == kind).map(|(_, p)| p);
            let (Some(bun), Some(omp), Some(home), true) = (
                host.bun.as_ref(),
                path("omp"),
                host.home.as_ref(),
                host.native_mod,
            ) else {
                return Ok(json!({"started": false, "reason": "The omp-native mod, bun or omp is not installed on this host."}).to_string());
            };
            params["native"] = json!({"bun": bun, "omp": omp, "home": home});
        } else if kind == "codex" {
            // A template of the name would start a Codex the phone cannot
            // control: it runs attached to the shared app-server instead.
            let host = self.core_host()?;
            let Some((_, exe)) = host.agents.iter().find(|(k, _)| *k == kind) else {
                return Ok(
                    json!({"started": false, "reason": "This program was not found on the host."})
                        .to_string(),
                );
            };
            let socket = match launchers::ensure_codex_server(&self.exec()?)? {
                Ok(socket) => socket,
                Err(reason) => return Ok(json!({"started": false, "reason": reason}).to_string()),
            };
            params["exe"] = json!(exe);
            params["args"] = json!(launchers::codex_remote_args(&socket));
        } else if Agent::parse(kind).is_some() && !self.templates()?.iter().any(|(n, _)| n == kind)
        {
            // A plain agent: its absolute path as the host's shell finds it.
            let host = self.core_host()?;
            let Some((_, exe)) = host.agents.iter().find(|(k, _)| *k == kind) else {
                return Ok(
                    json!({"started": false, "reason": "This program was not found on the host."})
                        .to_string(),
                );
            };
            params["exe"] = json!(exe);
        }
        let id = self.id("a");
        let answer = self.post(
            &id,
            Command::Request {
                id: id.clone(),
                method: "agent.start".to_owned(),
                params,
            },
        )?;
        let Ok(reply) = answer.recv_timeout(START_WAIT) else {
            return Ok(json!({"started": false, "reason": START_UNCONFIRMED}).to_string());
        };
        if reply["result"]["started"].as_bool() == Some(true) {
            return Ok(json!({"started": true}).to_string());
        }
        let reason = match reply["error"]["kind"].as_str() {
            Some("uncertain") | None => START_UNCONFIRMED.to_owned(),
            Some(_) => reply["error"]["message"]
                .as_str()
                .unwrap_or(START_UNCONFIRMED)
                .to_owned(),
        };
        Ok(json!({"started": false, "reason": reason}).to_string())
    }

    /// The live core record of `terminal`, read fresh from the core.
    /// Every terminal's record, as the core lists them now.
    fn records(&self) -> Option<Vec<Value>> {
        let reply = self
            .ask("terminal.list", json!({}), None, READ_WAIT)
            .ok()??;
        reply["result"]["terminals"].as_array().cloned()
    }

    /// Wait up to `wait` for `terminal`'s record to satisfy `done`.
    fn await_record(&self, terminal: &str, wait: Duration, done: impl Fn(&Value) -> bool) -> bool {
        let deadline = std::time::Instant::now() + wait;
        loop {
            let seen = self.records().is_some_and(|records| {
                records
                    .iter()
                    .find(|record| record["address"].as_str() == Some(terminal))
                    .is_some_and(&done)
            });
            if seen {
                return true;
            }
            if std::time::Instant::now() >= deadline || self.shared.stop.load(Ordering::Acquire) {
                return false;
            }
            thread::sleep(RESTART_POLL);
        }
    }

    /// Type `text` and Enter into `pane`'s `terminal` (`terminal.send`),
    /// fenced on the pane still showing that terminal; whether the core took it.
    fn type_line(&self, pane: &str, terminal: &str, text: &str, force: bool) -> bool {
        let sent = self.ask(
            "terminal.send",
            json!({"terminal": terminal, "text": text, "force": force}),
            Some((pane.to_owned(), terminal.to_owned())),
            READ_WAIT,
        );
        matches!(sent, Ok(Some(reply)) if reply["error"].is_null())
    }

    /// Restart the OMP or Pi in `pane` so it loads the current hook: its quit
    /// command (`/exit`, `/quit`), then its original command line typed into
    /// the shell it was started from, resuming the session file open now.
    /// That file is the hook's claim, else the one the command line names,
    /// else Herdr's own `omp.session` label, else (alone in its folder) the
    /// newest session file whose header names that folder.
    /// Preconditions: see [`restart::plan`]. Blocks up to about 45 s.
    pub fn restart_agent(&self, pane: &str) -> Result<String> {
        use restart::{Reason, Reply};
        let refused = |reason| Ok(Reply::Refused { reason }.json());
        let claim = self.instance(pane);
        let terminal = match &claim {
            Some(core) => Some(core.identity.terminal_id.clone()),
            None => lock(&self.shared.index).terminals.get(pane).cloned(),
        };
        let Some(terminal) = terminal else {
            return refused(Reason::NotOmp);
        };
        let Some(records) = self.records() else {
            return refused(Reason::UnknownCommand);
        };
        let Some(record) = records
            .iter()
            .find(|record| record["address"].as_str() == Some(terminal.as_str()))
        else {
            return refused(Reason::UnknownCommand);
        };
        let agent = claim
            .as_ref()
            .map(|core| core.identity.agent)
            .or_else(|| restart::agent_in(record))
            .unwrap_or(Agent::Claude);
        let plan = match restart::plan(record, agent) {
            Ok(plan) => plan,
            Err(reason) => return refused(reason),
        };
        let current = match &claim {
            Some(core) => core.identity.path.clone(),
            None if restart::names_session(plan.agent, &plan.argv) => String::new(),
            None => match restart::labelled_session(record, plan.agent)
                .or_else(|| self.newest_session(&records, record, plan.agent))
            {
                Some(file) => file,
                None => return refused(Reason::SessionUnknown),
            },
        };
        // Typed after a draft, the quit command would be part of it: refuse instead.
        let drafted = self.shared.out.shown().frame().cloned().and_then(|frame| {
            composer::lit_pane_rows(&frame, pane).map(|rows| restart::draft_in(plan.agent, &rows))
        });
        if drafted == Some(true) {
            return refused(Reason::EditorNotEmpty);
        }
        if !self.type_line(pane, &terminal, plan.quit(), false)
            || !self.await_record(&terminal, RESTART_EXIT_WAIT, |record| {
                restart::at_shell(record, &plan)
            })
        {
            return refused(Reason::DidNotExit);
        }
        let (argv, fresh) = restart::relaunch(plan.agent, &plan.argv, &current, |file| {
            self.missing_file(file)
        });
        let line = restart::command_line(&argv);
        if !self.type_line(pane, &terminal, &line, true)
            || !self.await_record(&terminal, RESTART_START_WAIT, |record| {
                restart::agent_running(record, &plan)
            })
        {
            return refused(Reason::DidNotStart);
        }
        Ok(Reply::Ok { fresh }.json())
    }

    /// The session file a bare `agent` in `record`'s folder has open, as the
    /// newest file whose header names that folder; only when no other
    /// terminal runs that agent there, since two cannot be told apart.
    fn newest_session(&self, records: &[Value], record: &Value, agent: Agent) -> Option<String> {
        let cwd = record["foreground"]["cwd"].as_str()?;
        if restart::running_in(records, agent, cwd) != 1 {
            return None;
        }
        let script = restart::session_script(agent, cwd)?;
        let exec = lock(&self.shared.exec).clone()?;
        let output = exec.run(sh(&script), READ_WAIT, 4096).ok()?;
        restart::session_file(std::str::from_utf8(&output.tail).ok()?)
    }

    /// Whether the host says `file` is not there; a host that cannot be asked says nothing.
    fn missing_file(&self, file: &str) -> bool {
        let Some(exec) = lock(&self.shared.exec).clone() else {
            return false;
        };
        exec.run(sh(&restart::exists_script(file)), READ_WAIT, 64)
            .is_ok_and(|output| output.exit_status == Some(1))
    }

    pub fn check_liveness(&self) {
        let _ = self.commands.try_send(Command::Liveness);
    }

    pub fn disconnect(&self) {
        self.shared.stop.store(true, Ordering::Release);
        if let Ok(exec) = self.exec() {
            attach::cancel_link(&exec);
        }
        for (_, link) in lock(&self.shared.tsp).drain() {
            link.close();
        }
        if let Some(stream) = lock(&self.shared.closer).as_ref() {
            let _ = stream.shutdown(Shutdown::Both);
        }
        let _ = self.commands.try_send(Command::Disconnect);
    }
}

impl Drop for Core {
    fn drop(&mut self) {
        self.disconnect();
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;
    use crate::composer::tests::{EMPTY, ONE_LINE, frame};

    const PANE: &str = "p1";
    const TERMINAL: &str = "t1";

    /// A Core with no pump: what it queues waits in the receiver.
    fn bare() -> (Core, Receiver<Command>) {
        let (events_tx, events) = bounded(EVENT_CAPACITY);
        let (commands, commands_rx) = bounded::<Command>(COMMAND_CAPACITY);
        let shared = Arc::new(Shared {
            out: Outbox::new(events_tx, Shown::opened(80, 24)),
            registry: Mutex::default(),
            waiters: Mutex::default(),
            exec: Mutex::default(),
            index: Mutex::default(),
            tsp: Mutex::default(),
            closer: Mutex::default(),
            stop: AtomicBool::default(),
            refusing: AtomicBool::default(),
            session: "s".to_owned(),
            link: 1,
            next: AtomicU64::new(1),
        });
        lock(&shared.index)
            .terminals
            .insert(PANE.to_owned(), TERMINAL.to_owned());
        let core = Core {
            shared,
            events,
            commands,
        };
        (core, commands_rx)
    }

    /// A Core whose core answers `terminal.list` and `terminal.send` as a
    /// terminal running omp from a shell does: each line typed moves it on
    /// (omp, then the shell after `/exit`, then omp again). What was typed.
    fn core() -> (Core, Arc<Mutex<Vec<String>>>) {
        let (core, commands_rx) = bare();
        let typed: Arc<Mutex<Vec<String>>> = Arc::default();
        let host = (core.shared.clone(), typed.clone());
        thread::spawn(move || {
            let (shared, typed) = host;
            for command in commands_rx {
                let Command::Call {
                    id, method, params, ..
                } = command
                else {
                    continue;
                };
                let reply = match method {
                    "terminal.send" => {
                        lock(&typed).push(params["text"].as_str().unwrap().to_owned());
                        json!({"result": {}})
                    }
                    "terminal.list" => {
                        let foreground = match lock(&typed).len() {
                            0 => json!({"pid": 20, "argv": ["omp", "--resume=/s/a.jsonl"], "cwd": "/w"}),
                            1 => json!({"pid": 10, "argv": ["zsh"], "cwd": "/w"}),
                            _ => json!({"pid": 30, "argv": ["omp", "--resume=/s/a.jsonl"], "cwd": "/w"}),
                        };
                        json!({"result": {"terminals": [{"address": TERMINAL, "state": "live",
                            "pid": 10, "status": {"state": "idle"}, "foreground": foreground}]}})
                    }
                    _ => json!({"error": {"kind": "unknown"}}),
                };
                shared.respond(&id, reply);
            }
        });
        (core, typed)
    }

    fn show(core: &Core, screen: &str) {
        core.shared
            .out
            .shown()
            .publish(frame(PANE, screen), HashMap::new());
    }

    #[test]
    fn a_restart_types_nothing_into_a_box_that_holds_a_draft() {
        let (core, typed) = core();
        show(&core, ONE_LINE);
        let said: Value = serde_json::from_str(&core.restart_agent(PANE).unwrap()).unwrap();
        assert_eq!(said["reason"], "editor_not_empty");
        assert!(lock(&typed).is_empty(), "{:?}", lock(&typed));
    }

    #[test]
    fn a_restart_with_an_empty_box_quits_then_types_the_command_line_again() {
        let (core, typed) = core();
        show(&core, EMPTY);
        let said: Value = serde_json::from_str(&core.restart_agent(PANE).unwrap()).unwrap();
        assert!(said["reason"].is_null(), "{said}");
        let typed = lock(&typed).clone();
        assert_eq!(typed.len(), 2, "{typed:?}");
        assert_eq!(typed[0], "/exit");
        assert!(typed[1].contains("--resume=/s/a.jsonl"), "{typed:?}");
    }

    /// The texts of the input commands taken off the queue.
    fn typed(commands: impl Iterator<Item = Command>) -> Vec<String> {
        commands
            .flat_map(|command| match command {
                Command::Input { events, .. } => events,
                _ => Vec::new(),
            })
            .filter_map(|event| match event {
                ClientPaneInputEvent::TextCommit(text) => Some(text),
                _ => None,
            })
            .collect()
    }

    #[test]
    fn input_refused_on_a_full_queue_stays_refused_until_the_pump_drains_it() {
        // The pump is stuck: nothing is taken off the queue.
        let (core, commands) = bare();
        let said: Vec<bool> = (0..100)
            .map(|i| core.text_input(Some(PANE), &format!("k{i:02}")).is_ok())
            .collect();
        let accepted = said.iter().take_while(|ok| **ok).count();
        assert_eq!(accepted, COMMAND_CAPACITY);
        assert!(said[accepted..].iter().all(|ok| !ok), "{said:?}");
        // The pump takes one: a slot is free, but a keystroke there would land past the gap.
        let first = typed(commands.try_recv().into_iter());
        assert!(core.text_input(Some(PANE), "gap").is_err());
        // Drained: the pane got exactly the accepted prefix, and typing goes in again.
        let mut received = first;
        received.extend(typed(commands.try_iter()));
        let prefix: Vec<String> = (0..accepted).map(|i| format!("k{i:02}")).collect();
        assert_eq!(received, prefix);
        assert!(core.text_input(Some(PANE), "after").is_ok());
        assert_eq!(typed(commands.try_iter()), ["after"]);
    }
}
