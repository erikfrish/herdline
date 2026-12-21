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
mod colors;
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
use crate::backend::{self, Backend as _, Outbox, Queue, Source};
use crate::chat::{self, ChatHost};
use crate::launchers;
use crate::reply::{NoEndpoint, Stop};
use crate::util::{lock, sh};
use crate::{
    Error, Result, attach,
    composer::{self, Refusal, Registry},
    control::pty,
    delivery, hold, ingress,
    input::{self, Touch},
    session::{Config, UiEvent},
    ssh, steer,
    theme::Theme,
    transcript,
};
use crossbeam_channel::{Receiver, Sender, bounded};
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
pub(crate) const METHODS: [&str; 16] = [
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
    "workspace.color",
    "workspace.create",
    "workspace.focus",
    "workspace.rename",
];

/// What each backend can do, by capability key: `null` when it can, else
/// the reason code the UI shows. Chat is further decided per pane in the
/// view (`chat`).
pub fn capabilities(core: bool) -> Value {
    const KEYS: [&str; 23] = [
        "workspace.create",
        "workspace.rename",
        "workspace.color",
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
            match key {
                "workspace.color" => Some("unsupported_backend"),
                _ => None,
            }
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
    /// Every omp-native block, live host or not, by pane: its desktop
    /// session id, which a Restart starts the host again under.
    natives: HashMap<String, String>,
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
    session: String,
    link: u64,
    next: AtomicU64,
}

impl Shared {
    /// The state of link `link` to `session`, its outbox sized `options`, and
    /// the UI's end of that outbox's events.
    fn new(session: String, link: u64, options: &ConnectOptions) -> (Arc<Self>, Receiver<UiEvent>) {
        let size = options.surface_size;
        let (out, events) = Outbox::channel(size.cols, size.rows);
        let shared = Self {
            out,
            registry: Mutex::default(),
            waiters: Mutex::default(),
            exec: Mutex::default(),
            index: Mutex::default(),
            tsp: Mutex::default(),
            closer: Mutex::default(),
            stop: AtomicBool::default(),
            session,
            link,
            next: AtomicU64::new(1),
        };
        (Arc::new(shared), events)
    }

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

pub struct Core {
    shared: Arc<Shared>,
    events: Receiver<UiEvent>,
    commands: Queue<Command>,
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

    fn omp_source(&self, pane: &str) -> Option<Source> {
        self.instance(pane).map(Source::Core)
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
    pub fn connect(config: Config, slot: ssh::PromptSlot) -> Result<Self> {
        let Config {
            route,
            options,
            theme,
            ..
        } = config;
        let (shared, events) = Shared::new(
            route.session.trim().to_owned(),
            backend::next_link(),
            &options,
        );
        let (commands, commands_rx) = Queue::new();
        let core = Self {
            shared,
            events,
            commands,
        };
        if !link::valid_session(&core.shared.session) {
            core.shared.emit(UiEvent::Disconnected {
                reason: "invalid_session".to_owned(),
            });
            return Ok(core);
        }
        let pump_shared = core.shared.clone();
        let prompter = {
            let shared = core.shared.clone();
            ssh::Prompter::new(slot, move |prompt| {
                shared.emit(UiEvent::AuthPrompt(prompt));
            })
        };
        thread::Builder::new()
            .name("herdline-core".into())
            .spawn(move || pump::run(pump_shared, route, options, theme, commands_rx, prompter))?;
        Ok(core)
    }

    fn exec(&self) -> Result<ssh::Exec> {
        lock(&self.shared.exec).clone().ok_or(Error::NotReady)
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
    /// the OMP pid), is its confirmed claim; before OMP writes its session
    /// file the host itself stands in for it: no label names that OMP for the
    /// host's report to check, so the live link authenticated to that very
    /// host (its terminal and state file) vouches for it, and a first prompt
    /// need not wait for a session.
    fn current_identity(&self, pane: &str) -> Option<transcript::Identity> {
        let core = self.native_instance(pane)?;
        if core.unwritten() {
            return self.host_link(pane, &core).map(|_| core.identity);
        }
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

    /// The pane's live link, when it is to the host of exactly `core`.
    fn host_link(&self, pane: &str, core: &transcript::Core) -> Option<Arc<tsp::Link>> {
        lock(&self.shared.tsp)
            .get(pane)
            .filter(|link| link.instance() == &tsp::Instance::of(core) && !link.dead())
            .cloned()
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
        let link = self.host_link(pane, core).ok_or(Refusal::InstanceUnknown)?;
        let prompted = link.prompt(
            receipt,
            &attach::with_files(text, attachments),
            &[],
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
            tsp::Prompted::Refused(reason) => Err(refusal_of(&reason)),
        }
    }

    /// A prompt (files in the text, images pasted by the host) over a live link.
    fn link_prompt(
        link: &tsp::Link,
        receipt: &str,
        text: &str,
        attachments: &[attach::Attachment],
    ) -> tsp::Prompted {
        let images: Vec<String> = attachments
            .iter()
            .filter(|file| file.kind == attach::Kind::Image)
            .map(|file| file.path.clone())
            .collect();
        link.prompt(
            receipt,
            &composer::clean(&attach::with_files(text, attachments)),
            &images,
            TSP_PROMPT_WAIT,
        )
    }

    fn check_instance(
        &self,
        pane: &str,
        expected: &transcript::Identity,
    ) -> std::result::Result<(), Refusal> {
        composer::same_instance(expected, self.current_identity(pane).as_ref())
    }
}

/// The refusal for a reason the omp-native host gave.
fn refusal_of(reason: &str) -> Refusal {
    match reason {
        "no_composer" => Refusal::EditorNone,
        "draft" => Refusal::RemoteDraft,
        _ => Refusal::EditorUnrecognized,
    }
}

impl backend::Backend for Core {
    fn outbox(&self) -> &Outbox {
        &self.shared.out
    }

    fn events(&self) -> &Receiver<UiEvent> {
        &self.events
    }

    fn shown_boot(&self) -> Option<String> {
        lock(&self.shared.registry).boot.clone()
    }

    /// A confirmed instance is read through its claim; otherwise a hookless
    /// OMP is read only through the probe: the terminal the view shows now
    /// for a first read, and for a later one exactly the terminal the caller
    /// was shown.
    fn transcript_source(
        &self,
        pane: &str,
        expect: Option<&transcript::Identity>,
    ) -> Result<Option<Source>> {
        Ok(Some(match self.native_instance(pane) {
            Some(core) if core.unwritten() => return Ok(None),
            Some(core) => Source::Core(core),
            None => {
                let terminal = match expect {
                    None => lock(&self.shared.index).hookless.get(pane).cloned(),
                    Some(expect) if expect.source == transcript::omp_probe::SOURCE => {
                        Some(expect.terminal_id.clone())
                    }
                    Some(_) => None,
                }
                .ok_or(Error::NoTranscript)?;
                Source::Probe(transcript::Probe {
                    terminal,
                    session: self.shared.session.clone(),
                })
            }
        }))
    }

    /// The live view of an omp-native pane's host, as the contract JSON of
    /// [`tsp`], once its revision passes `since` or after `wait_ms`. Opens the
    /// pane's link on first use, and again after it ended or its instance
    /// changed. Blocks: Kotlin calls it off the main thread.
    fn tsp_poll(&self, pane: &str, since: u64, wait_ms: u64) -> Result<String> {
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
    fn tsp_send(&self, pane: &str, message: &str) -> bool {
        let Some(core) = self.native_instance(pane) else {
            return false;
        };
        let link = lock(&self.shared.tsp).get(pane).cloned();
        link.is_some_and(|link| link.instance() == &tsp::Instance::of(&core) && link.send(message))
    }

    /// Drops the pane's link.
    fn tsp_close(&self, pane: &str) {
        if let Some(link) = lock(&self.shared.tsp).remove(pane) {
            link.close();
        }
    }

    /// Chat's own-agent route: OMP's ingress endpoint, found through the
    /// confirmed claim exactly as through Herdr's report, and the guarded
    /// stop through the core's own interrupt. Blocks on the host.
    fn ingress(&self, request: &str) -> Result<String> {
        let request: ingress::Request = serde_json::from_str(request)?;
        // An OMP the omp-native host runs, before it has a session: no endpoint names it yet.
        if request.session == self.shared.session
            && let Some(core) = self
                .native_instance(&request.pane)
                .filter(|core| core.unwritten())
        {
            // Chat's send: its host takes it.
            if request.op == ingress::Op::Send {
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
            // The rest has no endpoint to ask, as for a draft bound to no instance: the
            // composer's own route, which hands a first prompt to the host too.
            return Ok(NoEndpoint::Absent.json());
        }
        // An omp-native pane with a live link: send and stop go straight over it, no SSH exec.
        if request.session == self.shared.session
            && matches!(request.op, ingress::Op::Send | ingress::Op::Abort)
            && let Some(core) = self
                .instance(&request.pane)
                .filter(|c| c.host_state.is_some())
            && let Some(link) = self.host_link(&request.pane, &core)
        {
            if self.boot().as_deref() != Some(request.boot.as_str()) {
                return Ok(delivery::refused(Refusal::BootChanged));
            }
            if let Err(reason) = self.check_instance(&request.pane, &request.instance) {
                return Ok(ingress::refused(reason));
            }
            if request.op == ingress::Op::Send {
                let prompted =
                    Self::link_prompt(&link, &request.id, &request.text, &request.attachments);
                return Ok(match prompted {
                    tsp::Prompted::Took => ingress::accepted(&request.id),
                    tsp::Prompted::Unanswered => ingress::uncertain(&request.id),
                    tsp::Prompted::Unsent => ingress::refused(Refusal::InstanceUnknown),
                    tsp::Prompted::Refused(reason) => ingress::refused(refusal_of(&reason)),
                });
            }
            let aborted = link.stop(&request.id, TSP_PROMPT_WAIT) == tsp::Prompted::Took;
            return Ok(json!({"endpoint": "live", "aborted": aborted}).to_string());
        }
        chat::ingress(self, request)
    }

    fn instance_now(&self, pane: &str) -> Result<Option<transcript::Identity>> {
        Ok(self.current_identity(pane))
    }

    fn input(&self, pane: Option<&str>, events: Vec<ClientPaneInputEvent>) -> Result<()> {
        if events.is_empty() {
            return Ok(());
        }
        self.commands.input(Command::Input {
            pane: pane.map(str::to_owned),
            events,
        })
    }

    fn composer_check(&self, pane: &str, viewport: Option<&str>) -> Result<String> {
        let viewport = backend::viewport(viewport)?;
        let mut check = self.with_surface(|registry, surface| {
            backend::check(
                registry,
                surface,
                &self.shared.session,
                pane,
                viewport.as_ref(),
            )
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

    fn composer_deliver(&self, request: &str) -> Result<String> {
        self.deliver(request)
    }

    fn composer_steer(&self, request: &str) -> Result<String> {
        self.steer(request)
    }

    fn composer_steer_enter(
        &self,
        target: &str,
        receipt: &str,
        viewport: Option<&str>,
    ) -> Result<String> {
        self.steer_enter(target, receipt, viewport)
    }

    fn touch(&self, pane: &str, kind: Touch, column: u16, row: u16, lines: u16) -> Result<()> {
        self.commands.send(Command::Touch {
            pane: pane.to_owned(),
            kind,
            column,
            row,
            lines,
        })
    }

    fn resize(&self, options: ConnectOptions) -> Result<()> {
        let size = options.surface_size;
        let mut shown = self.shared.out.shown();
        let before = shown.request(size.cols, size.rows);
        let sent = self.commands.send(Command::Resize(options));
        if sent.is_err() {
            shown.unsent(before);
        }
        sent
    }

    fn set_theme(&self, theme: Theme) {
        self.commands.offer(Command::Theme(theme));
    }

    /// Queue one of the Kotlin app's methods; its answer arrives as a
    /// `Response` carrying the returned ID.
    fn request(&self, method: &str, params: Value) -> Result<String> {
        if !METHODS.contains(&method) {
            return Err(Error::UnknownMethod(method.to_owned()));
        }
        let id = format!("core-r{}-{}", self.shared.link, self.shared.next());
        self.commands.send(Command::Request {
            id: id.clone(),
            method: method.to_owned(),
            params,
        })?;
        Ok(id)
    }

    fn agent_launchers(&self) -> Result<String> {
        self.launchers()
    }

    fn start_agent(&self, request: &str) -> Result<String> {
        self.start(request)
    }

    fn restart_agent(&self, pane: &str) -> Result<String> {
        self.restart(pane)
    }

    fn check_liveness(&self) {
        self.commands.offer(Command::Liveness);
    }

    fn close(&self) {
        self.shared.stop.store(true, Ordering::Release);
        for (_, link) in lock(&self.shared.tsp).drain() {
            link.close();
        }
        if let Some(stream) = lock(&self.shared.closer).as_ref() {
            let _ = stream.shutdown(Shutdown::Both);
        }
        self.commands.offer(Command::Disconnect);
    }
}

impl Core {
    fn id(&self, kind: &str) -> String {
        format!("core-{kind}{}-{}", self.shared.link, self.shared.next())
    }

    /// Queue `command`, whose answer under `id` goes to the receiver.
    fn post(&self, id: &str, command: Command) -> Result<Receiver<Value>> {
        let (waiter, answer) = bounded(1);
        lock(&self.shared.waiters).insert(id.to_owned(), waiter);
        if let Err(error) = self.commands.send(command) {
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
        // An omp-native pane has no terminal to interrupt.
        if self
            .native_instance(pane)
            .is_some_and(|core| core.host_state.is_some())
        {
            return uncertain;
        }
        if self.check_instance(pane, &request.instance).is_err() {
            return refused(pty::Refusal::AgentChanged);
        }
        let terminal = request.instance.terminal_id.clone();
        let fence = Some((pane.to_owned(), terminal.clone()));
        // The core's own read of the terminal's live screen decides, on the
        // surface too: the phone's frame of the pane may be cut to its width
        // or scrolled back, and the key goes to the terminal, not that view.
        let read = self.ask(
            "terminal.read",
            json!({"terminal": terminal, "lines": 0}),
            fence.clone(),
            READ_WAIT,
        );
        let screen: Vec<String> = match read {
            Ok(Some(reply)) => match reply["result"]["text"].as_str() {
                Some(text) => text.lines().map(str::to_owned).collect(),
                None => return refused(pty::Refusal::ScreenUnread),
            },
            _ => return refused(pty::Refusal::ScreenUnread),
        };
        if self.check_instance(pane, &request.instance).is_err() {
            return refused(pty::Refusal::AgentChanged);
        }
        let target = request.target();
        let holds = hold::holds();
        let mut steers = steer::steers();
        if holds.is_held(&target) || steers.takes(&target, self.shared.link) {
            return refused(pty::Refusal::Unsettled);
        }
        let decided = self.with_surface(|registry, surface| {
            pty::admit_live(
                registry,
                surface,
                &request.boot,
                pane,
                request.instance.agent,
                &screen,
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

    fn with_surface<T>(&self, decide: impl FnOnce(&Registry, &composer::Surface<'_>) -> T) -> T {
        let registry = lock(&self.shared.registry);
        let shown = self.shared.out.shown();
        decide(&registry, &shown.surface(false))
    }

    /// Submit composer text to exactly the pane it names with one
    /// `terminal.send`, which pastes and presses Enter; Insert alone writes
    /// its bracketed paste on this phone's interactive stream of the pane,
    /// and is refused when the phone does not hold it. The target stays
    /// held from the enqueue until the core answers it.
    fn deliver(&self, request: &str) -> Result<String> {
        let mut request: composer::Request = serde_json::from_str(request)?;
        request.text = composer::clean_marked(&request.text, &mut request.attachments);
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
        if let Err(reason) =
            backend::attachments_present(self.exec().ok().as_ref(), &request.attachments)
        {
            return Ok(delivery::refused(reason));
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
                    Ok(true) => match self.commands.offer(Command::Answered {
                        receipt: receipt.clone(),
                    }) {
                        true => json!({"outcome": "queued", "receipt": receipt}).to_string(),
                        false => json!({"outcome": "queued", "receipt": ""}).to_string(),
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
            let receipt = format!("core-{}-{}", self.shared.link, self.shared.next());
            if let Some(link) = self.host_link(&request.pane, &core) {
                return Ok(
                    match Self::link_prompt(&link, &receipt, &request.text, &request.attachments) {
                        tsp::Prompted::Took => match self.commands.offer(Command::Answered {
                            receipt: receipt.clone(),
                        }) {
                            true => json!({"outcome": "queued", "receipt": receipt}).to_string(),
                            false => json!({"outcome": "queued", "receipt": ""}).to_string(),
                        },
                        tsp::Prompted::Unanswered => {
                            json!({"outcome": "queued", "receipt": ""}).to_string()
                        }
                        tsp::Prompted::Unsent => delivery::refused(Refusal::InstanceUnknown),
                        tsp::Prompted::Refused(reason) => delivery::refused(refusal_of(&reason)),
                    },
                );
            }
            let Ok(exec) = self.exec() else {
                return Ok(delivery::refused(Refusal::NotConnected));
            };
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
                        match self.commands.offer(Command::Answered {
                            receipt: receipt.clone(),
                        }) {
                            true => json!({"outcome": "queued", "receipt": receipt}).to_string(),
                            // It went, but its answer cannot come: unconfirmed, never refused.
                            false => json!({"outcome": "queued", "receipt": ""}).to_string(),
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
        if !self.commands.offer(command) {
            // Nothing was queued, so nothing left.
            return Ok(delivery::refused(Refusal::QueueFull));
        }
        holds.hold_until(target, self.shared.link, receipt.clone());
        Ok(json!({"outcome": "queued", "receipt": receipt}).to_string())
    }

    /// A steer's paste alone, on this phone's interactive stream, staged for
    /// its Enter, which goes only once the paste is seen on screen in the
    /// same instance's box. The same gates as Herdr's.
    fn steer(&self, request: &str) -> Result<String> {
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
        if !self.commands.offer(command) {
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
    fn steer_enter(&self, target: &str, receipt: &str, viewport: Option<&str>) -> Result<String> {
        let target: hold::Target = serde_json::from_str(target)?;
        let viewport = backend::viewport(viewport)?;
        let now = self.current_identity(&target.pane);
        let mut holds = hold::holds();
        let mut steers = steer::steers();
        let staged = steers.get(&target);
        let instance = staged.map_or(Ok(()), |staged| {
            composer::same_instance(&staged.instance, now.as_ref())
        });
        let gate = staged.map_or(Ok(()), |staged| {
            self.with_surface(|registry, surface| {
                backend::steer_enter_gate(registry, surface, &target, staged, viewport.as_ref())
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
                if !self.commands.offer(command) {
                    return Ok(delivery::refused(Refusal::QueueFull));
                }
                holds.hold_until(target, self.shared.link, enter.clone());
                Ok(json!({"outcome": "queued", "receipt": enter}).to_string())
            }
        }
    }

    /// The core's templates, as the launcher picker lists them: each usable
    /// template by name, its description beside it.
    fn launchers(&self) -> Result<String> {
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
    fn start(&self, request: &str) -> Result<String> {
        let start = backend::Start::parse(request, lock(&self.shared.registry).boot.as_deref())?;
        let kind = start.text("kind")?;
        let mut params = json!({
            "pane": start.text("pane")?,
            "tab": start.text("tab")?,
            "terminal": start.text("terminal")?,
            "kind": kind,
            "name": start.optional("name"),
        });
        if kind == launchers::OMP_WITH_CHAT {
            params["managed_omp"] = backend::provision_omp(&self.exec()?, READ_WAIT)?;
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

    /// Restart the OMP or Pi in `pane` so it loads the current hook: staged
    /// on the host first, then its quit command (`/exit`, `/quit`), then its
    /// original command line typed into the shell it was started from,
    /// loading that hook and resuming the session file open now.
    /// That file is the hook's claim, else the one this process's own labels
    /// name, else the one the probe proves it is on, else the one the command
    /// line names; never a guess from its folder, which may be another
    /// agent's session.
    /// Preconditions: see [`restart::plan`]. Blocks up to about 60 s.
    fn restart(&self, pane: &str) -> Result<String> {
        use restart::{Reason, Reply};
        let refused = |reason| Ok(Reply::Refused { reason }.json());
        let claim = self.instance(pane);
        let terminal = match &claim {
            Some(core) => Some(core.identity.terminal_id.clone()),
            None => lock(&self.shared.index).terminals.get(pane).cloned(),
        };
        let Some(terminal) = terminal else {
            // An omp-native block whose host is gone: start the host again.
            let native = lock(&self.shared.index).natives.get(pane).cloned();
            return match native {
                Some(id) => self.restart_native(pane, &id),
                None => refused(Reason::NotOmp),
            };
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
        let steps = Restart {
            core: self,
            pane,
            terminal: &terminal,
            claim: claim.as_ref(),
            record,
        };
        let rows = self.shared.out.pane_rows(pane);
        Ok(restart::drive(&steps, &plan, rows.as_deref()))
    }

    /// Start the host of `pane`'s omp-native block `id` again once its host
    /// is gone (its OMP exited, or the host was ended): through the pump's
    /// `native.restart`, resuming the session the old host last tracked, else
    /// on a new session (`fresh`). Answers once the new host is the block's.
    fn restart_native(&self, pane: &str, id: &str) -> Result<String> {
        use restart::{Reason, Reply};
        let refused = |reason| Ok(Reply::Refused { reason }.json());
        if !edits::native_id(id) {
            return refused(Reason::NotOmp);
        }
        let host = self.core_host()?;
        let omp = host.agents.iter().find(|(kind, _)| *kind == "omp");
        let (Some(bun), Some((_, omp)), Some(home), true) =
            (host.bun.as_ref(), omp, host.home.as_ref(), host.native_mod)
        else {
            return refused(Reason::UnknownCommand);
        };
        let output =
            self.exec()?
                .run(sh(&launchers::native_resume_command(id)), READ_WAIT, 8192)?;
        let resume = launchers::parse_native_resume(&output)?;
        let request = self.id("a");
        let answer = self.post(
            &request,
            Command::Request {
                id: request.clone(),
                method: "native.restart".to_owned(),
                params: json!({
                    "pane": pane,
                    "native": {"bun": bun, "omp": omp, "home": home, "resume": resume},
                }),
            },
        )?;
        let started = answer
            .recv_timeout(START_WAIT)
            .is_ok_and(|reply| reply["error"].is_null());
        if !started {
            return refused(Reason::DidNotStart);
        }
        let deadline = std::time::Instant::now() + restart::START_WAIT;
        while !lock(&self.shared.index).hosts.contains_key(pane) {
            if std::time::Instant::now() >= deadline || self.shared.stop.load(Ordering::Acquire) {
                return refused(Reason::DidNotStart);
            }
            thread::sleep(RESTART_POLL);
        }
        Ok(Reply::Ok {
            fresh: resume.is_none(),
        }
        .json())
    }
}

/// A restart's steps through the core: `terminal.send` fenced on the pane
/// still showing `terminal`, and the core's own records of it.
struct Restart<'a> {
    core: &'a Core,
    pane: &'a str,
    terminal: &'a str,
    claim: Option<&'a transcript::Core>,
    /// The terminal's core record, read for this restart.
    record: &'a Value,
}

impl Restart<'_> {
    /// The session file the labels of this very process name ([`identity::claim`]:
    /// the labelled pid is the foreground, or its wrapper names that file),
    /// once the host confines it and finds its header naming that session,
    /// or finds it not written yet (a restart then starts a new session). A
    /// claim the host refutes, or cannot check, names none.
    fn labelled(&self, agent: Agent) -> Option<String> {
        let claim = identity::claim(self.record, self.pane)
            .ok()
            .filter(|claim| claim.identity.agent == agent)?;
        let exec = self.core.exec().ok()?;
        let checked = exec
            .run(
                identity::verify_command(&claim),
                identity::VERIFY_TIMEOUT,
                identity::VERIFY_LIMIT,
            )
            .inspect_err(|error| tracing::warn!(%error, "restart: labels not checked"))
            .ok()?;
        matches!(
            identity::verdict(checked.exit_status),
            identity::Verdict::Confirmed | identity::Verdict::Pending
        )
        .then_some(claim.identity.path)
    }

    /// The session file the probe proves this hookless OMP is on
    /// ([`transcript::omp_probe::own_session`]); `None` for another agent,
    /// or where the host cannot be asked or proves none.
    fn probed(&self, agent: Agent) -> Option<String> {
        if agent != Agent::Omp {
            return None;
        }
        let exec = self.core.exec().ok()?;
        let probe = transcript::Probe {
            terminal: self.terminal.to_owned(),
            session: self.core.shared.session.clone(),
        };
        let facts = transcript::probe_facts(&exec, &probe, self.pane)
            .inspect_err(|error| tracing::warn!(%error, "restart: probe not read"))
            .ok()?;
        transcript::omp_probe::own_session(&facts, self.pane, self.terminal)
    }
}

impl restart::Steps for Restart<'_> {
    fn exec(&self) -> Option<ssh::Exec> {
        self.core.exec().ok()
    }

    /// The session file THIS process has open: the hook's confirmed claim;
    /// else the one its own labels name ([`Restart::labelled`]); else the
    /// one the probe proves from the process itself (its lease, or its fresh
    /// session's breadcrumb); else the one its command line names. A file not
    /// written yet is not resumed: the agent starts a new session, and the
    /// reply says so. Nothing else: the newest file in its folder may be
    /// another live agent's, which a restart would fork.
    fn prepare(&self, plan: &restart::Plan) -> std::result::Result<String, restart::Reason> {
        if let Some(core) = self.claim {
            return Ok(core.identity.path.clone());
        }
        if let Some(file) = self
            .labelled(plan.agent)
            .or_else(|| self.probed(plan.agent))
        {
            return Ok(file);
        }
        if restart::names_session(plan.agent, &plan.argv) {
            return Ok(String::new());
        }
        Err(restart::Reason::SessionUnknown)
    }

    fn type_line(&self, line: &str, again: bool) -> bool {
        self.core.type_line(self.pane, self.terminal, line, again)
    }

    fn reached(&self, plan: &restart::Plan, shell: bool, wait: Duration) -> bool {
        self.core.await_record(self.terminal, wait, |record| {
            if shell {
                restart::at_shell(record, plan)
            } else {
                restart::agent_running(record, plan)
            }
        })
    }

    fn missing_file(&self, file: &str) -> bool {
        restart::missing_file(self.core.exec().ok().as_ref(), file, READ_WAIT)
    }

    /// The core's record holds only the argv: the environment the agent
    /// was started with comes from the host's `/proc`.
    fn launcher(
        &self,
        plan: &restart::Plan,
        hook: &restart::Hook,
    ) -> std::result::Result<Option<String>, restart::Reason> {
        restart::launch(self.core.exec().ok().as_ref(), plan, hook)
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
    use crate::backend::contract::{self, Rig};
    use crate::composer::tests::{EMPTY, frame};

    const PANE: &str = "p1";
    const TERMINAL: &str = "t1";
    const BOOT: &str = "b1";

    /// A Core whose pump is a fake core on a thread of its own, started by
    /// [`Rig::release`]: until then what the Core queues waits. The fake
    /// answers `terminal.list` and `terminal.send` as a terminal running omp
    /// from a shell does: each line typed moves it on (omp, then the shell
    /// after `/exit`, then omp again).
    struct Fake {
        core: Core,
        commands: Mutex<Option<Receiver<Command>>>,
        /// Text input the fake took, in order.
        typed: Arc<Mutex<Vec<String>>>,
        /// Lines `terminal.send` typed.
        lines: Arc<Mutex<Vec<String>>>,
        _home: tempfile::TempDir,
    }

    impl Fake {
        fn new() -> Self {
            let options = crate::session::options(80, 24, 9, 18);
            let (shared, events) = Shared::new("s".to_owned(), backend::next_link(), &options);
            let (commands, commands_rx) = Queue::new();
            let home = tempfile::tempdir().unwrap();
            *lock(&shared.exec) = Some(ssh::Exec::local(vec![
                ("HOME".to_owned(), home.path().display().to_string()),
                ("PATH".to_owned(), "/usr/bin:/bin".to_owned()),
            ]));
            lock(&shared.registry).boot = Some(BOOT.to_owned());
            lock(&shared.index)
                .terminals
                .insert(PANE.to_owned(), TERMINAL.to_owned());
            Self {
                core: Core {
                    shared,
                    events,
                    commands,
                },
                commands: Mutex::new(Some(commands_rx)),
                typed: Arc::default(),
                lines: Arc::default(),
                _home: home,
            }
        }
    }

    impl Rig for Fake {
        fn backend(&self) -> &dyn backend::Backend {
            &self.core
        }

        fn pane(&self) -> String {
            PANE.to_owned()
        }

        fn stall(&self) -> String {
            String::new()
        }

        fn release(&self) {
            let Some(commands) = lock(&self.commands).take() else {
                return;
            };
            let (shared, typed, lines) = (
                self.core.shared.clone(),
                self.typed.clone(),
                self.lines.clone(),
            );
            thread::spawn(move || {
                for command in commands {
                    let (id, method, params) = match command {
                        Command::Input { events, .. } => {
                            lock(&typed).extend(texts(events));
                            continue;
                        }
                        Command::Call {
                            id, method, params, ..
                        } => (id, method, params),
                        _ => continue,
                    };
                    let reply = match method {
                        "terminal.send" => {
                            lock(&lines).push(params["text"].as_str().unwrap().to_owned());
                            json!({"result": {}})
                        }
                        "terminal.list" => {
                            let foreground = match lock(&lines).len() {
                                0 => {
                                    json!({"pid": 20, "argv": ["omp", "--resume=/s/a.jsonl"], "cwd": "/w"})
                                }
                                1 => json!({"pid": 10, "argv": ["zsh"], "cwd": "/w"}),
                                _ => {
                                    json!({"pid": 30, "argv": ["omp", "--resume=/s/a.jsonl"], "cwd": "/w"})
                                }
                            };
                            json!({"result": {"terminals": [{"address": TERMINAL, "state": "live",
                                "pid": 10, "status": {"state": "idle"}, "foreground": foreground}]}})
                        }
                        _ => json!({"error": {"kind": "unknown"}}),
                    };
                    shared.respond(&id, reply);
                }
            });
        }

        fn take_one(&self) -> bool {
            let commands = lock(&self.commands);
            let Some(Command::Input { events, .. }) = commands
                .as_ref()
                .and_then(|commands| commands.try_recv().ok())
            else {
                return false;
            };
            lock(&self.typed).extend(texts(events));
            true
        }

        fn typed(&self) -> String {
            lock(&self.typed).concat()
        }

        fn show(&self, screen: &str) {
            self.core
                .shared
                .out
                .shown()
                .publish(frame(PANE, screen), HashMap::new());
        }

        fn restart_lines(&self) -> Vec<String> {
            lock(&self.lines).clone()
        }

        fn begin(&self) -> String {
            contract::begin("s", BOOT, PANE)
        }

        fn claim(&self, pane: &str) -> Option<transcript::Identity> {
            let core = contract::instance(pane);
            lock(&self.core.shared.index)
                .instances
                .insert(pane.to_owned(), core.clone());
            Some(core.identity)
        }
    }

    /// The text input among `events`.
    fn texts(events: Vec<ClientPaneInputEvent>) -> impl Iterator<Item = String> {
        events.into_iter().filter_map(|event| match event {
            ClientPaneInputEvent::TextCommit(text) => Some(text),
            _ => None,
        })
    }

    #[test]
    fn typing_on_a_full_queue_lands_as_a_prefix_without_gaps() {
        contract::typing_on_a_full_queue_lands_as_a_prefix_without_gaps(&Fake::new());
    }

    #[test]
    fn a_restart_types_nothing_into_a_box_that_holds_a_draft() {
        contract::a_restart_types_nothing_into_a_box_that_holds_a_draft(&Fake::new());
    }

    #[test]
    fn a_disconnect_cancels_the_links_uploads() {
        contract::a_disconnect_cancels_the_links_uploads(&Fake::new());
    }

    #[test]
    fn a_watch_follows_the_source_its_read_does() {
        contract::a_watch_follows_the_source_its_read_does(&Fake::new());
    }

    /// Once the box is empty the draft no longer refuses: a host that cannot
    /// stage the hook stops the restart there, before anything is typed.
    #[test]
    fn an_emptied_box_restarts_up_to_staging_the_hook() {
        let fake = Fake::new();
        *lock(&fake.core.shared.exec) = None;
        fake.release();
        fake.show(EMPTY);
        let said: Value = serde_json::from_str(&fake.core.restart_agent(PANE).unwrap()).unwrap();
        assert_eq!(said["reason"], "hook_not_staged", "{said}");
        assert!(
            fake.restart_lines().is_empty(),
            "{:?}",
            fake.restart_lines()
        );
    }

    /// A pane with no hook claim, no labels, no probe proof (no host to ask)
    /// and a command line naming no session: which session a restart would
    /// resume is unclear, so it is refused (before anything is typed, see
    /// `restart::drive`). A command line naming its file is enough.
    #[test]
    fn a_restart_refuses_a_pane_whose_session_nothing_names() {
        use restart::Steps;
        let fake = Fake::new();
        *lock(&fake.core.shared.exec) = None;
        let record = |argv: &[&str]| {
            json!({"address": TERMINAL, "state": "live", "pid": 10, "status": {"state": "idle"},
                "foreground": {"pid": 20, "argv": argv, "cwd": "/w"}})
        };
        let prepare = |record: &Value| {
            let steps = Restart {
                core: &fake.core,
                pane: PANE,
                terminal: TERMINAL,
                claim: None,
                record,
            };
            steps.prepare(&restart::plan(record, Agent::Omp).unwrap())
        };
        assert_eq!(
            prepare(&record(&["omp", "--model", "m"])),
            Err(restart::Reason::SessionUnknown)
        );
        assert_eq!(
            prepare(&record(&["omp", "--resume=/s/a.jsonl"])),
            Ok(String::new())
        );
    }

    /// A native tab's OMP before it writes a session: no label names it, so the
    /// host's report cannot check it, and the live link to its host vouches for it
    /// instead. Without that link, or once it ends, nothing does.
    #[test]
    fn an_unwritten_native_omp_is_its_hosts_while_the_link_to_that_host_lives() {
        use std::os::unix::net::UnixStream;
        let fake = Fake::new();
        let backend: &dyn backend::Backend = &fake.core;
        let record = json!({"address": TERMINAL, "state": "live", "labels": {"omp-native": "n1"},
            "foreground": {"pid": 4241, "name": "bun", "argv": ["/usr/bin/bun",
                "/h/.config/herdr-app/mods/omp-native/host.ts", "--state", "/s.json", "--", "/h/.bun/bin/omp"]}});
        let claim = identity::pending_native(&record, PANE).unwrap();
        let core = transcript::Core {
            identity: claim.identity.clone(),
            session_id: claim.session_id,
            argv: claim.argv,
            status: "idle".to_owned(),
            session: "s".to_owned(),
            run: Some(format!("{BOOT}+{}:1:2", "0".repeat(32))),
            host_state: claim.host_state,
            resolved: None,
        };
        lock(&fake.core.shared.index)
            .waiting
            .insert(PANE.to_owned(), core.clone());
        assert_eq!(backend.instance_now(PANE).unwrap(), None);
        let link = |of: &transcript::Core| {
            let (client, host) = UnixStream::pair().unwrap();
            let read = client.try_clone().unwrap();
            let link =
                tsp::Link::start(read, client, || {}, "tok", 0, tsp::Instance::of(of)).unwrap();
            lock(&fake.core.shared.tsp).insert(PANE.to_owned(), Arc::new(link));
            host
        };
        // A link to another host does not vouch for this one.
        let mut other = core.clone();
        other.identity.terminal_id = "t9".to_owned();
        let _other = link(&other);
        assert_eq!(backend.instance_now(PANE).unwrap(), None);
        let host = link(&core);
        assert_eq!(
            backend.instance_now(PANE).unwrap(),
            Some(claim.identity.clone())
        );
        // No endpoint names it yet: Chat takes the composer's route, never a held "unusable".
        let state = json!({"op": "state", "node": "n", "session": "s", "boot": BOOT, "pane": PANE,
            "instance": claim.identity, "id": "r1"});
        let reply: Value =
            serde_json::from_str(&backend.ingress(&state.to_string()).unwrap()).unwrap();
        assert_eq!(reply["endpoint"], "absent", "{reply}");
        drop(host);
        let held = lock(&fake.core.shared.tsp).get(PANE).cloned().unwrap();
        let deadline = std::time::Instant::now() + Duration::from_secs(5);
        while !held.dead() {
            assert!(std::time::Instant::now() < deadline, "the link never ended");
            thread::sleep(Duration::from_millis(10));
        }
        assert_eq!(backend.instance_now(PANE).unwrap(), None);
    }
}
