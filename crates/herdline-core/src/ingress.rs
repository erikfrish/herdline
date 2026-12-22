//! Chat's direct line to an OMP instance: the `herdline-ingress` extension
//! (host/omp/herdline-ingress.ts) listens on a per-session Unix socket under
//! its `$XDG_RUNTIME_DIR`, and this module finds it over the link's exec
//! channel and speaks its newline-delimited JSON through `socat`. Only the
//! exec shell's own runtime directory is looked in (`$XDG_RUNTIME_DIR`, else
//! `/run/user/<uid>`); no other process's environment is read, so an
//! extension that published elsewhere is absent and the pane route is used.
//!
//! The one rule everything here keeps: the app may fall back to typing into
//! the pane only when this instance has no endpoint at all, known before
//! anything is sent ([`Reply::Absent`]). An endpoint that is there but
//! cannot be used (permissions, version, a missing runtime hook, a timeout
//! while looking) refuses; once a request may have reached the socket, any
//! doubt is uncertain and nothing is ever sent twice.

use crate::reply::NoEndpoint;
use crate::util::{lock, sh};
use crate::{
    Error, Result,
    attach::{self, Attachment, Bound, Kind},
    composer::{self, Refusal},
    hold,
    ssh::Exec,
    transcript::{self, Identity},
};
use herdr_client::shell_quote;
use serde::Deserialize;
use serde_json::{Map, Value, json};
use std::collections::HashMap;
use std::sync::{LazyLock, Mutex, MutexGuard};
use std::time::{Duration, Instant};

/// Discovery is a few file checks after the pane report.
const DISCOVERY_TIMEOUT: Duration = Duration::from_secs(20);
const DISCOVERY_ROOM: usize = 64 * 1024;
/// `socat` gives up after this long with nothing moving either way; the
/// extension answers well within it (its own wait for an idle prompt to be
/// admitted is shorter).
const SOCKET_IDLE: u32 = 20;
const EXCHANGE_TIMEOUT: Duration = Duration::from_secs(40);
/// A read the extension answers at once: a stuck endpoint gives it up soon,
/// so polls never hold the exec slots a send waits for.
const READ_IDLE: u32 = 4;
const READ_TIMEOUT: Duration = Duration::from_secs(10);

/// How long an exchange waits on the socket: a send or a change as long
/// as the extension may take, a read only as long as an answer at once.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Wait {
    Long,
    Short,
}

impl Wait {
    fn of(op: Op) -> Self {
        match op {
            Op::Status | Op::State | Op::Dialogs => Self::Short,
            _ => Self::Long,
        }
    }

    fn idle(self) -> u32 {
        match self {
            Self::Long => SOCKET_IDLE,
            Self::Short => READ_IDLE,
        }
    }

    fn timeout(self) -> Duration {
        match self {
            Self::Long => EXCHANGE_TIMEOUT,
            Self::Short => READ_TIMEOUT,
        }
    }
}

/// Push lines may come ahead of the answer; the answer is the last line.
const EXCHANGE_ROOM: usize = 1024 * 1024;
/// Longest request line sent; the extension reads lines up to 1 MiB.
const LINE_MAX: usize = 256 * 1024;
const SIDECAR_MAX: usize = 4096;
/// The per-user runtime root when the exec shell has no `$XDG_RUNTIME_DIR`.
const RUN_USER: &str = "/run/user";
pub(crate) const DIR_NAME: &str = "herdline-ingress";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Op {
    Send,
    Status,
    State,
    Withdraw,
    /// OMP's open dialogs, as its own snapshot.
    Dialogs,
    /// The user's answer to one open dialog, named by its exact id.
    DialogSubmit,
    /// Decline one open question, named by its exact id. OMP's endpoint has
    /// no such op; OpenCode and Kilo answer it through their own server.
    DialogCancel,
    /// Stop the instance's running turn: OMP's endpoint when its sidecar
    /// offers `abort`; OpenCode and Kilo through their own server.
    Abort,
    /// Move a follow-up queued entry, named by its request id, into the
    /// running turn. Only OpenCode's inbox takes it.
    Promote,
    /// The sessions this instance's session started, as its own server lists
    /// them: id and title only. Only Kilo's server answers it; OMP folds its
    /// children into [`Op::State`].
    Children,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DeliverAs {
    /// Steers a working agent; starts the turn of an idle one.
    Auto,
    Steer,
    /// Waits for the running turn to end. Only OpenCode's inbox takes it.
    Queue,
}

/// One ingress call as Kotlin asks for it.
#[derive(Debug, Clone, Deserialize)]
pub struct Request {
    pub op: Op,
    pub node: String,
    pub session: String,
    pub boot: String,
    pub pane: String,
    /// The agent instance the draft was written for; only that one's
    /// endpoint is ever used.
    pub instance: Identity,
    /// The request's id (send, status), a fresh id (state), or the queued
    /// entry's request id (withdraw).
    pub id: String,
    #[serde(default)]
    pub text: String,
    #[serde(default)]
    pub attachments: Vec<Attachment>,
    #[serde(default, rename = "deliverAs")]
    pub deliver_as: Option<DeliverAs>,
    /// The dialog a [`Op::DialogSubmit`] answers.
    #[serde(default, rename = "dialogId")]
    pub dialog_id: Option<String>,
    /// The answer of a [`Op::DialogSubmit`], in OMP's shape for the dialog's kind.
    #[serde(default)]
    pub answer: Option<Value>,
}

impl Request {
    pub fn target(&self) -> hold::Target {
        hold::Target {
            node: self.node.clone(),
            session: self.session.clone(),
            pane: self.pane.clone(),
        }
    }

    fn bound(&self) -> Bound<'_> {
        Bound {
            node: &self.node,
            session: &self.session,
            boot: &self.boot,
            pane: &self.pane,
            instance: Some(&self.instance),
        }
    }
}

/// The extension's endpoint for one instance, as its sidecar names it.
#[derive(Debug, Clone, PartialEq, Eq)]
struct Endpoint {
    sidecar: String,
    socket: String,
    /// The sidecar's bytes as read: the send step checks they are unchanged.
    content: String,
    session_id: String,
    session_file: String,
    pid: u32,
    nonce: String,
    /// Ops beyond the first wire the sidecar says this endpoint answers.
    ops: Vec<String>,
    /// The control requests ([`control`]) the sidecar says it answers.
    caps: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
enum Discovery {
    /// No endpoint for this instance: nothing was or will be sent.
    Absent,
    /// The extension runs but OMP lacks public hooks it needs.
    Unsupported(Vec<String>),
    /// The extension runs and answers its control requests, but OMP lacks
    /// the hooks Send, queue and dialogs need.
    Partial(Endpoint, Vec<String>),
    /// Something is there and not usable as it is.
    Unusable(&'static str),
    /// The pane no longer runs the instance the draft was written for.
    Refused(Refusal),
    Found(Endpoint),
}

#[derive(Debug, PartialEq)]
enum Exchange {
    /// The endpoint changed since discovery; nothing was sent.
    Stale,
    /// The socket took no connection; nothing was sent.
    Unreachable,
    Answer(Value),
    /// The request may have reached the socket and no answer came.
    NoAnswer,
    /// The pane's claim no longer held before the exchange: nothing was sent.
    Unclaimed,
}

/// The endpoint discovery found for one instance, by the call that asked:
/// node, session, pane and the exact instance the draft was written for.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
struct EndpointKey(String, String, String, String);

impl EndpointKey {
    fn of(request: &Request) -> Self {
        Self(
            request.node.clone(),
            request.session.clone(),
            request.pane.clone(),
            serde_json::to_string(&request.instance).unwrap_or_default(),
        )
    }
}

/// How long a discovery stands in for the next calls. Each of them still
/// checks the pane's claim and the sidecar's very bytes in its own exec,
/// and the extension the instance the line names; this only bounds how
/// long nothing new is looked up.
const ENDPOINT_FRESH: Duration = Duration::from_secs(30);

/// Instances whose endpoints are held at once; more starts over.
const ENDPOINTS_HELD: usize = 64;

/// The discoveries held for [`ENDPOINT_FRESH`], so a send or steer is one
/// exec: the pane's claim check and the exchange, in that order.
struct Endpoints(HashMap<EndpointKey, (Discovery, Instant)>);

impl Endpoints {
    fn get(&mut self, key: &EndpointKey) -> Option<Discovery> {
        match self.0.get(key) {
            Some((discovery, at)) if at.elapsed() < ENDPOINT_FRESH => Some(discovery.clone()),
            Some(_) => {
                self.0.remove(key);
                None
            }
            None => None,
        }
    }

    fn put(&mut self, key: EndpointKey, discovery: Discovery) {
        if self.0.len() >= ENDPOINTS_HELD {
            self.0.clear();
        }
        self.0.insert(key, (discovery, Instant::now()));
    }

    fn forget(&mut self, key: &EndpointKey) {
        self.0.remove(key);
    }
}

fn endpoints() -> MutexGuard<'static, Endpoints> {
    static HELD: LazyLock<Mutex<Endpoints>> =
        LazyLock::new(|| Mutex::new(Endpoints(HashMap::new())));
    lock(&HELD)
}

/// The pane report that checks the instance's claim in the shell itself
/// and stops the command when it no longer holds: herdr-core's and Tern's,
/// and only while that claim is the very instance `expected` the call is
/// for (else discovery answers why). Herdr's CLI report and a probe are
/// judged natively, so they keep their discovery exec.
fn claim_report(
    source: transcript::BackendSource<'_>,
    pane: &str,
    expected: &Identity,
) -> Option<String> {
    match source {
        transcript::BackendSource::Core(core) | transcript::BackendSource::Tern(core)
            if &core.identity == expected =>
        {
            Some(transcript::report_script(source, pane))
        }
        _ => None,
    }
}

/// Run one ingress call on the host; JSON for Kotlin. A send never fails:
/// what may have reached the socket is reported uncertain in the reply.
/// `source` reports the pane's instance: Herdr's CLI, or a confirmed
/// herdr-core claim. Blocks on the host: call it from a background thread.
pub fn run(exec: &Exec, source: transcript::BackendSource<'_>, request: Request) -> Result<Reply> {
    run_json(exec, source, request).map(Reply::of)
}

/// An ingress reply as the app reads it, and whether the live endpoint
/// answered it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Reply {
    json: String,
    live: bool,
}

impl Reply {
    fn of(json: String) -> Self {
        #[derive(Deserialize)]
        struct Probe<'a> {
            #[serde(borrow)]
            endpoint: Option<&'a str>,
        }
        let live =
            serde_json::from_str::<Probe>(&json).is_ok_and(|probe| probe.endpoint == Some("live"));
        Self { json, live }
    }

    /// Whether the request came from the live endpoint, so it may have
    /// reached it; anything else (absent, unsupported, unusable) left nothing
    /// behind, and a stop may then take the pane's own key instead.
    pub fn reached(&self) -> bool {
        self.live
    }

    pub fn into_json(self) -> String {
        self.json
    }
}

fn run_json(
    exec: &Exec,
    source: transcript::BackendSource<'_>,
    request: Request,
) -> Result<String> {
    run_once(exec, source, request, true)
}

/// One call; `warm` lets it use the endpoint a discovery found for this
/// very instance ([`Endpoints`]): one exec that checks the pane's claim and
/// then exchanges, instead of a discovery exec first. Where that exec sends
/// nothing (the claim or the endpoint changed), the call starts over cold.
fn run_once(
    exec: &Exec,
    source: transcript::BackendSource<'_>,
    mut request: Request,
    warm: bool,
) -> Result<String> {
    if !valid_id(&request.id) {
        return Err(Error::InvalidRequest("request id"));
    }
    let send = request.op == Op::Send;
    if send {
        request.text = composer::clean_marked(&request.text, &mut request.attachments);
        // Every route takes the same attachments: limits and kinds first.
        if let Err(reason) = attach::admit(&request.attachments, request.bound()) {
            return Ok(refused(reason));
        }
    }
    // An OMP the omp-native host runs has no terminal to type into: its host takes the prompt.
    if let transcript::BackendSource::Core(core) = source
        && let Some(state) = core.host_state.as_deref()
    {
        return native_host(exec, core, state, request);
    }
    if matches!(request.op, Op::Promote | Op::DialogCancel | Op::Children) {
        // The extension speaks no promote, decline or children list
        // (its children ride on the state): say so, nothing was sent.
        let missing = match request.op {
            Op::Promote => "promote",
            Op::Children => "children",
            _ => "dialog_cancel",
        };
        return Ok(unsupported(vec![missing]));
    }
    if request.deliver_as == Some(DeliverAs::Queue) {
        // Its wire knows auto and steer only: never send a queue as either.
        return Ok(unsupported(vec!["queue"]));
    }
    // Without the agent's PID no sidecar can be named: this instance has
    // no endpoint the app could use.
    let Some(pid) = request.instance.pid else {
        return Ok(absent());
    };
    // Only a pane report that fails closed in the shell can stand in front
    // of the exchange in one exec: herdr-core's and Tern's claim checkers.
    let claim = claim_report(source, &request.pane, &request.instance);
    let key = claim.as_ref().map(|_| EndpointKey::of(&request));
    let cached = key
        .as_ref()
        .filter(|_| warm)
        .and_then(|key| endpoints().get(key));
    let discovery = match &cached {
        Some(discovery) => discovery.clone(),
        None => discover(exec, source, &request.pane, pid, &request.instance),
    };
    if let Some(key) = &key
        && cached.is_none()
        && matches!(discovery, Discovery::Found(_) | Discovery::Partial(..))
    {
        endpoints().put(key.clone(), discovery.clone());
    }
    let again = cached.is_some().then(|| request.clone());
    // An OMP without the queue and dialog hooks still takes a basic send, its
    // status and its state, when its sidecar says so: no typing into the pane.
    let mut basic = false;
    let endpoint = match discovery {
        Discovery::Found(endpoint) => endpoint,
        Discovery::Absent => return Ok(absent()),
        Discovery::Partial(endpoint, _) if basic_route(&request, &endpoint) => {
            basic = true;
            endpoint
        }
        Discovery::Unsupported(missing) | Discovery::Partial(_, missing) => {
            return Ok(unsupported(
                missing.iter().map(|word| word.as_ref()).collect(),
            ));
        }
        Discovery::Unusable(reason) => return Ok(unusable(reason)),
        Discovery::Refused(reason) if send => return Ok(refused(reason)),
        Discovery::Refused(reason) => return Ok(unusable(refusal_name(reason))),
    };
    // An older extension answers no stop: say so before anything is sent.
    if request.op == Op::Abort && !endpoint.ops.iter().any(|op| op == "abort") {
        return Ok(unsupported(vec!["abort"]));
    }
    let line = match request.op {
        Op::Send => {
            if !request.attachments.is_empty() {
                match attach::present(exec, &request.attachments) {
                    Ok(true) => {}
                    Ok(false) => return Ok(refused(Refusal::AttachmentMissing)),
                    Err(error) => {
                        tracing::warn!(%error, "staged attachments not checked");
                        return Ok(refused(Refusal::AttachmentMissing));
                    }
                }
            }
            send_line(&request, &endpoint, basic)
        }
        Op::Status | Op::State => json!({"v": 1, "id": request.id, "op": "status"}).to_string(),
        Op::Withdraw => json!({"v": 1, "id": request.id, "op": "withdraw"}).to_string(),
        Op::Dialogs => json!({"v": 1, "id": request.id, "op": "dialogs"}).to_string(),
        Op::DialogSubmit => match (&request.dialog_id, &request.answer) {
            (Some(dialog_id), Some(answer @ Value::Object(_))) if !dialog_id.is_empty() => json!({
                "v": 1,
                "id": request.id,
                "op": "dialog_submit",
                "dialogId": dialog_id,
                "answer": answer,
            })
            .to_string(),
            _ => return Err(Error::BadReply),
        },
        // The exact instance, as a send names it: the extension stops no other.
        Op::Abort => json!({
            "v": 1,
            "id": request.id,
            "op": "abort",
            "instance": {
                "sessionId": endpoint.session_id,
                "sessionFile": endpoint.session_file,
                "pid": endpoint.pid,
                "nonce": endpoint.nonce,
            },
        })
        .to_string(),
        Op::Promote | Op::DialogCancel | Op::Children => unreachable!("answered above"),
    };
    if line.len() > LINE_MAX {
        return Ok(refused(Refusal::TooLarge));
    }
    let checked = claim.as_deref().filter(|_| cached.is_some());
    let exchange = match exchange(
        exec,
        &endpoint,
        &line,
        &request.id,
        checked,
        Wait::of(request.op),
    ) {
        Ok(exchange) => exchange,
        Err(error) if send => {
            tracing::warn!(%error, "ingress send not confirmed");
            Exchange::NoAnswer
        }
        Err(error) => return Err(error),
    };
    if let Some(request) = again {
        // The warm exec sent nothing: the claim or the endpoint is not what
        // the cache holds. Forget it and look again, as a first call does.
        if matches!(
            exchange,
            Exchange::Stale | Exchange::Unreachable | Exchange::Unclaimed
        ) {
            if let Some(key) = &key {
                endpoints().forget(key);
            }
            return run_once(exec, source, request, false);
        }
        if let (Some(key), Exchange::Answer(answer)) = (&key, &exchange)
            && answer["reason"] == "instance_changed"
        {
            endpoints().forget(key);
        }
    }
    match exchange {
        Exchange::Stale | Exchange::Unclaimed => Ok(unusable("stale")),
        Exchange::Unreachable => Ok(unusable("unreachable")),
        Exchange::NoAnswer if send => Ok(uncertain(&request.id)),
        Exchange::NoAnswer => Err(Error::BadReply),
        Exchange::Answer(answer) => answer_reply(
            request.op,
            &request.id,
            request.dialog_id.as_deref(),
            &answer,
        )
        .map(|reply| {
            if basic && request.op == Op::State {
                with_basic(reply, &endpoint)
            } else {
                reply
            }
        })
        .ok_or(Error::BadReply),
    }
}

/// A state `reply` from an endpoint on the basic profile, naming what that
/// endpoint takes: the app offers Steer and Stop from this, never by guess.
fn with_basic(reply: String, endpoint: &Endpoint) -> String {
    let Ok(mut reply) = serde_json::from_str::<Value>(&reply) else {
        return reply;
    };
    reply["basic"] = json!({"caps": endpoint.caps, "ops": endpoint.ops});
    reply.to_string()
}

/// Whether `request` can go to an endpoint whose agent lacks the queue and
/// dialog hooks: a send (a steer only where it says it steers), the status
/// of one, the state, or a stop where it lists one; nothing else needs a
/// missing hook less.
fn basic_route(request: &Request, endpoint: &Endpoint) -> bool {
    match request.op {
        Op::Send => basic_send(endpoint, request.deliver_as == Some(DeliverAs::Steer)),
        Op::Status | Op::State => basic_send(endpoint, false),
        // Pi has no queue to list but stops a turn through its own abort.
        Op::Abort => endpoint.ops.iter().any(|op| op == "abort"),
        _ => false,
    }
}

/// Whether an endpoint lacking hooks still takes a send (a steer only where it
/// says it steers).
fn basic_send(endpoint: &Endpoint, steer: bool) -> bool {
    let has = |cap: &str| endpoint.caps.iter().any(|c| c == cap);
    has("send_basic") && (!steer || has("steer_basic"))
}

/// Whether the sidecar at `path` holding `content` is an endpoint a Send goes
/// through, by the very rules a Send's discovery applies ([`sidecar`],
/// [`basic_route`]): every hook there, or the basic send where some optional
/// ones are missing. Its own session file is taken as the one expected: the
/// caller (a restart) checks the endpoint came up, not which session it is on.
pub(crate) fn sends(path: &str, content: &str) -> bool {
    let pid = path
        .rsplit_once('-')
        .and_then(|(_, name)| name.strip_suffix(".json"))
        .and_then(|pid| pid.parse::<u32>().ok());
    let Some(pid) = pid else {
        return false;
    };
    let file = serde_json::from_str::<Value>(content)
        .ok()
        .and_then(|value| value["sessionFile"].as_str().map(str::to_owned))
        .unwrap_or_default();
    match sidecar(path, content, pid, &file) {
        Discovery::Found(_) => true,
        Discovery::Partial(endpoint, _) => basic_send(&endpoint, false),
        _ => false,
    }
}

/// Look the instance's endpoint up on the host.
fn discover(
    exec: &Exec,
    source: transcript::BackendSource<'_>,
    pane: &str,
    pid: u32,
    instance: &Identity,
) -> Discovery {
    match exec.run(
        sh(&discovery_script(source, pane, pid, RUN_USER)),
        DISCOVERY_TIMEOUT,
        DISCOVERY_ROOM,
    ) {
        Ok(output) => parse_discovery(output.exit_status, &output.tail, instance),
        Err(error) => {
            tracing::warn!(%error, "ingress endpoint not looked up");
            Discovery::Unusable("discovery")
        }
    }
}

/// The omp-native host's client, run on the host (see the script).
const NATIVE_HOST: &str = crate::host_assets::INGRESS_NATIVE_HOST;

/// What the omp-native host said to one prompt, stop or state read.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum HostAnswer {
    /// It went to OMP's live composer (or interrupt), or the state, as the host answered.
    Done(Value),
    /// The host took nothing, for this reason.
    Refused(Refusal),
    /// Not this OMP's host, or none listening: nothing went.
    Unusable,
    /// No answer: it may have gone.
    Unknown,
}

/// One `prompt`, `stop` or `state` (`op`) to the omp-native host whose
/// state file is `state`, for OMP `pid` only. A prompt is OMP's own atomic
/// send to its live composer (a draft there is kept for recall, never
/// merged); with `images`, which only OMP's paste attaches, the host pastes
/// them and the text into an empty composer and presses Enter.
pub fn host_call(
    exec: &Exec,
    state: &str,
    pid: u32,
    id: &str,
    op: &str,
    text: &str,
    images: &[String],
) -> HostAnswer {
    // The prompt rides on stdin: one argument may be at most 128 KiB.
    let input = json!({"text": composer::clean(text), "images": images})
        .to_string()
        .into_bytes();
    let command = format!(
        "python3 -c {} {} {pid} {} {op}",
        shell_quote(NATIVE_HOST),
        shell_quote(state),
        shell_quote(id),
    );
    if input.len() > LINE_MAX {
        return HostAnswer::Refused(Refusal::TooLarge);
    }
    let output = match exec.run_stdin(command, input, EXCHANGE_TIMEOUT, EXCHANGE_ROOM) {
        Ok(output) => output,
        Err(error) => {
            tracing::warn!(%error, op, "omp-native host not answered");
            return HostAnswer::Unknown;
        }
    };
    match output.exit_status {
        Some(3) => return HostAnswer::Unusable,
        Some(0) => {}
        _ => return HostAnswer::Unknown,
    }
    let Ok(answer) = serde_json::from_slice::<Value>(&output.tail) else {
        return HostAnswer::Unknown;
    };
    if answer["ok"] == true {
        HostAnswer::Done(answer)
    } else {
        HostAnswer::Refused(match answer["reason"].as_str() {
            Some("no_composer") => Refusal::EditorNone,
            Some("draft") => Refusal::RemoteDraft,
            _ => Refusal::EditorUnrecognized,
        })
    }
}

/// Chat's endpoint route for an OMP the omp-native host runs: Send (files
/// as path mentions, images through the host's paste), Stop and the state
/// poll go through [`host_call`]; the host keeps no queue to list or
/// withdraw, so every other op is unsupported there.
fn native_host(
    exec: &Exec,
    core: &transcript::Core,
    state: &str,
    request: Request,
) -> Result<String> {
    let (asked, held) = (&request.instance, &core.identity);
    if (&asked.pane_id, &asked.terminal_id, asked.pid, &asked.path)
        != (&held.pane_id, &held.terminal_id, held.pid, &held.path)
    {
        return Ok(refused(Refusal::AgentRestarted));
    }
    let op = match request.op {
        Op::Send => "prompt",
        Op::Abort => "stop",
        Op::State => "state",
        Op::Status => {
            return Ok(json!({
                "endpoint": "live",
                "id": request.id,
                "outcome": "unknown",
            })
            .to_string());
        }
        _ => return Ok(unsupported(vec!["native_host"])),
    };
    let Some(pid) = core.identity.pid else {
        return Ok(absent());
    };
    if !request.attachments.is_empty() {
        match attach::present(exec, &request.attachments) {
            Ok(true) => {}
            Ok(false) => return Ok(refused(Refusal::AttachmentMissing)),
            Err(error) => {
                tracing::warn!(%error, "staged attachments not checked");
                return Ok(refused(Refusal::AttachmentMissing));
            }
        }
    }
    let images: Vec<String> = request
        .attachments
        .iter()
        .filter(|a| a.kind == Kind::Image)
        .map(|a| a.path.clone())
        .collect();
    let text = attach::with_files(&request.text, &request.attachments);
    Ok(
        match (
            op,
            host_call(exec, state, pid, &request.id, op, &text, &images),
        ) {
            (_, HostAnswer::Unusable) => unusable("native_host"),
            ("prompt", HostAnswer::Done(_)) => accepted(&request.id),
            ("prompt", HostAnswer::Refused(reason)) => refused(reason),
            ("prompt", HostAnswer::Unknown) => uncertain(&request.id),
            ("state", HostAnswer::Done(answer)) => {
                json!({"endpoint": "live", "state": {"idle": host_idle(&answer), "queued": []}})
                    .to_string()
            }
            ("stop", HostAnswer::Done(_)) => {
                json!({"endpoint": "live", "aborted": true}).to_string()
            }
            ("stop", HostAnswer::Refused(_)) => {
                json!({"endpoint": "live", "aborted": false}).to_string()
            }
            _ => return Err(Error::BadReply),
        },
    )
}

/// Whether the omp-native host's `state` answer is an OMP at rest. Its
/// `status` is omp's OSC 7501 text as last sent: before the first turn an
/// omp 19 has sent none of its own state words (`?`, or nothing), which is
/// at rest; only a turn's `state=working` or `state=blocked` runs. A host
/// answer without a status says it with `idle` alone.
fn host_idle(answer: &Value) -> bool {
    match answer["status"].as_str() {
        Some(status) => !status
            .split(':')
            .any(|word| word == "state=working" || word == "state=blocked"),
        None => answer["idle"] == true,
    }
}

fn absent() -> String {
    NoEndpoint::Absent.json()
}

fn unusable(reason: &str) -> String {
    NoEndpoint::Unusable { reason }.json()
}

fn unsupported(missing: Vec<&str>) -> String {
    NoEndpoint::Unsupported { missing }.json()
}

/// What the host answers a prompt it took.
pub(crate) fn accepted(id: &str) -> String {
    json!({"endpoint": "live", "id": id, "outcome": "accepted"}).to_string()
}

pub(crate) fn refused(reason: Refusal) -> String {
    crate::reply::refused(reason)
}

pub(crate) fn uncertain(id: &str) -> String {
    json!({"endpoint": "live", "id": id, "outcome": "uncertain"}).to_string()
}

fn refusal_name(reason: Refusal) -> &'static str {
    match reason {
        Refusal::AgentRestarted => "agent_restarted",
        _ => "instance_unknown",
    }
}

/// The pane report, then the endpoint the extension in agent `pid` would
/// have published in this user's runtime directory, without trusting
/// anything it did not create: the directory and sidecar must be this
/// user's, private and no links. One status word per outcome; only `absent`
/// means there is none.
fn discovery_script(
    source: transcript::BackendSource<'_>,
    pane: &str,
    pid: u32,
    run_user: &str,
) -> String {
    let mut script = transcript::report_script(source, pane);
    script.push_str(&format!(
        r#"printf '\n@@ingress\n'
fail() {{ printf 'error %s\n' "$1"; exit 0; }}
{MODE}
x=${{XDG_RUNTIME_DIR:-}}
[ -n "$x" ] || x={run_user}/$(id -u)
case "$x" in
    *[!A-Za-z0-9._/-]* | *//* | */./* | */../*) fail runtime ;;
    /*) ;;
    *) fail runtime ;;
esac
d=$x/{DIR_NAME}
if [ ! -e "$d" ] && [ ! -L "$d" ]; then printf 'absent\n'; exit 0; fi
[ -d "$d" ] && [ ! -L "$d" ] && [ -O "$d" ] && [ "$(mode "$d")" = 700 ] || fail dir
set -- "$d"/*-{pid}.json
if [ "$#" -eq 1 ] && [ ! -e "$1" ] && [ ! -L "$1" ]; then printf 'absent\n'; exit 0; fi
[ "$#" -eq 1 ] || fail many
c=$1
[ -f "$c" ] && [ ! -L "$c" ] && [ -O "$c" ] && [ "$(mode "$c")" = 600 ] || fail sidecar
n=$(wc -c < "$c") && [ "$n" -le {SIDECAR_MAX} ] || fail sidecar
command -v socat >/dev/null || fail socat
printf 'found %s\n' "$c"
cat "$c"
"#,
    ));
    script
}

fn parse_discovery(exit_status: Option<u32>, bytes: &[u8], expected: &Identity) -> Discovery {
    let (head, rest) = match split(bytes, b"\n@@ingress\n") {
        Some((head, rest)) => (head, Some(rest)),
        None => (bytes, None),
    };
    let now = match transcript::parse_instance(exit_status, head) {
        Ok(now) => now,
        Err(Error::PaneGone | Error::NoTranscript | Error::TranscriptUnconfined) => None,
        Err(_) => return Discovery::Unusable("discovery"),
    };
    if let Err(reason) = composer::same_instance(expected, now.as_ref()) {
        return Discovery::Refused(reason);
    }
    let Some(rest) = rest else {
        return Discovery::Unusable("discovery");
    };
    let Ok(rest) = std::str::from_utf8(rest) else {
        return Discovery::Unusable("discovery");
    };
    let (status, content) = rest.split_once('\n').unwrap_or((rest, ""));
    if status == "absent" {
        return Discovery::Absent;
    }
    if let Some(reason) = status.strip_prefix("error ") {
        return Discovery::Unusable(match reason {
            "runtime" => "runtime",
            "dir" => "dir",
            "many" => "many",
            "sidecar" => "sidecar",
            "socat" => "socat",
            _ => "discovery",
        });
    }
    let Some(path) = status.strip_prefix("found ") else {
        return Discovery::Unusable("discovery");
    };
    // `pid` is known here: `instance.pid` named the sidecar's file.
    let pid = expected.pid.unwrap_or_default();
    sidecar(path, content, pid, &expected.path)
}

/// The endpoint a sidecar at `path` describes, checked against the instance.
fn sidecar(path: &str, content: &str, pid: u32, session_file: &str) -> Discovery {
    let Ok(value) = serde_json::from_str::<Value>(content) else {
        return Discovery::Unusable("sidecar");
    };
    if value["v"] != 1 {
        return Discovery::Unusable("version");
    }
    let session_id = value["sessionId"].as_str().unwrap_or_default();
    let nonce = value["nonce"].as_str().unwrap_or_default();
    let Some((dir, name)) = path.rsplit_once('/') else {
        return Discovery::Unusable("sidecar");
    };
    if value["pid"].as_u64() != Some(u64::from(pid))
        || !token(session_id, 1)
        || name != format!("{session_id}-{pid}.json")
        || !plain_path(dir)
    {
        return Discovery::Unusable("sidecar");
    }
    // The sidecar is per session: another file means OMP switched session
    // and Herdr has not caught up, or the other way round.
    if value["sessionFile"].as_str() != Some(session_file) {
        return Discovery::Unusable("session_file");
    }
    let missing: Vec<String> = value["unsupported"]
        .as_array()
        .filter(|missing| !missing.is_empty())
        .map(|missing| {
            missing
                .iter()
                .filter_map(Value::as_str)
                .filter(|hook| {
                    (1..=64).contains(&hook.len())
                        && hook
                            .bytes()
                            .all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b))
                })
                .take(16)
                .map(str::to_owned)
                .collect()
        })
        .unwrap_or_default();
    let listed = |key: &str| -> Vec<String> {
        value[key]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(Value::as_str)
            .filter(|name| token(name, 1))
            .take(16)
            .map(str::to_owned)
            .collect()
    };
    let caps = listed("caps");
    // Without control requests to serve, an OMP lacking hooks is only
    // reported, as before; the nonce was never needed for that.
    if !missing.is_empty() && (caps.is_empty() || !token(nonce, 16)) {
        return Discovery::Unsupported(missing);
    }
    if !token(nonce, 16) {
        return Discovery::Unusable("sidecar");
    }
    let endpoint = Endpoint {
        sidecar: path.to_owned(),
        socket: format!("{dir}/{session_id}-{pid}.sock"),
        content: content.to_owned(),
        session_id: session_id.to_owned(),
        session_file: session_file.to_owned(),
        pid,
        nonce: nonce.to_owned(),
        ops: listed("ops"),
        caps,
    };
    if missing.is_empty() {
        Discovery::Found(endpoint)
    } else {
        Discovery::Partial(endpoint, missing)
    }
}

fn token(value: &str, min: usize) -> bool {
    (min..=128).contains(&value.len())
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

fn plain_path(path: &str) -> bool {
    path.starts_with('/')
        && path.len() <= 512
        && path
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"._/-".contains(&b))
        && !path.contains("//")
        && path
            .split('/')
            .all(|segment| segment != "." && segment != "..")
}

/// A request id as the app makes them: a lowercase UUID.
fn valid_id(id: &str) -> bool {
    id.len() == 36
        && id.bytes().enumerate().all(|(at, b)| match at {
            8 | 13 | 18 | 23 => b == b'-',
            _ => b.is_ascii_digit() || (b'a'..=b'f').contains(&b),
        })
}

/// The wire's send request: images go as images, files as `@"path"`
/// mentions after the text, as the PTY route sends them.
fn send_line(request: &Request, endpoint: &Endpoint, basic: bool) -> String {
    // OMP's sendUserMessage joins text parts with newlines and takes a
    // parallel image list. Use its editor's positional markers instead.
    let images = attach::image_points(&request.text, &request.attachments);
    let mut body = attach::with_files(&request.text, &request.attachments);
    if images.iter().any(|(_, image)| image.at.is_some()) {
        for (i, (at, _)) in images.iter().enumerate().rev() {
            body.insert_str(*at, &format!("[Image #{}]", i + 1));
        }
    }
    let mut line = Map::new();
    line.insert("v".into(), json!(1));
    line.insert("id".into(), json!(request.id));
    if basic {
        line.insert("op".into(), json!("send_basic"));
    }
    line.insert(
        "instance".into(),
        json!({
            "sessionId": endpoint.session_id,
            "sessionFile": endpoint.session_file,
            "pid": endpoint.pid,
            "nonce": endpoint.nonce,
        }),
    );
    line.insert("text".into(), Value::String(body));
    if !images.is_empty() {
        let attachments = images
            .into_iter()
            .map(|(_, a)| json!({"path": a.path, "mimeType": mime(&a.name)}))
            .collect();
        line.insert("attachments".into(), Value::Array(attachments));
    }
    let deliver_as = match request.deliver_as {
        Some(DeliverAs::Steer) => "steer",
        Some(DeliverAs::Auto) | None => "auto",
        Some(DeliverAs::Queue) => unreachable!("answered as unsupported"),
    };
    line.insert("deliverAs".into(), json!(deliver_as));
    Value::Object(line).to_string()
}

/// By the staged name's extension, which staging already limited to these.
fn mime(name: &str) -> &'static str {
    match name.rsplit_once('.').map(|(_, extension)| extension) {
        Some("png") => "image/png",
        Some("jpg" | "jpeg") => "image/jpeg",
        Some("gif") => "image/gif",
        Some("webp") => "image/webp",
        _ => "application/octet-stream",
    }
}

/// Send `line` to `endpoint` (see [`exchange_script`]) and parse the
/// outcome. The line travels on stdin, never in the command: a shell
/// argument may be at most 128 KiB, a line up to [`LINE_MAX`]. With
/// `claim`, that pane report runs first in the same exec and, failing,
/// stops it before the line is sent ([`Exchange::Unclaimed`]).
fn exchange(
    exec: &Exec,
    endpoint: &Endpoint,
    line: &str,
    id: &str,
    claim: Option<&str>,
    wait: Wait,
) -> Result<Exchange> {
    let mut input = Vec::with_capacity(line.len() + 1);
    input.extend_from_slice(line.as_bytes());
    input.push(b'\n');
    let script = match claim {
        Some(report) => claimed_script(report, &exchange_script(endpoint, id, wait), id),
        None => exchange_script(endpoint, id, wait),
    };
    let output = exec.run_stdin(sh(&script), input, wait.timeout(), EXCHANGE_ROOM)?;
    Ok(match claim {
        Some(_) => parse_claimed(output.exit_status, &output.tail, id),
        None => parse_exchange(output.exit_status, &output.tail, id),
    })
}

/// `report` in a subshell, so its own stop ends only it, then `exchange`
/// once it held. A claim that fails reads stdin away and says so: nothing
/// was sent.
fn claimed_script(report: &str, exchange: &str, id: &str) -> String {
    format!(
        "( {report}
) >/dev/null </dev/null || {{ cat > /dev/null; printf '@@unclaimed {id}\\n'; exit 0; }}
printf '@@claimed {id}\\n'
{exchange}"
    )
}

/// A [`claimed_script`]'s output: the exchange's, after its claim held.
/// Only the script's own word that the claim failed means nothing was
/// sent; any other output without the claim's mark may hide a send.
fn parse_claimed(exit_status: Option<u32>, bytes: &[u8], id: &str) -> Exchange {
    if let Some((_, rest)) = split(bytes, format!("@@claimed {id}\n").as_bytes()) {
        return parse_exchange(exit_status, rest, id);
    }
    if exit_status == Some(0) && bytes == format!("@@unclaimed {id}\n").as_bytes() {
        Exchange::Unclaimed
    } else {
        Exchange::NoAnswer
    }
}

/// Read the request line from stdin (all of it first, so the sender never
/// meets a closed pipe), check the endpoint is still the one discovery
/// read, then send the line and
/// copy what comes back until the line answering `id`. The connection is
/// never half-closed before that answer: the extension, like any Node
/// server, drops a socket whose other side ended. `@@stale` means nothing
/// was sent; `@@end unconnected` means `socat` never connected, so neither
/// was anything sent. Errors are silenced so they never mix with the data.
fn exchange_script(endpoint: &Endpoint, id: &str, wait: Wait) -> String {
    let mut content = endpoint.content.clone();
    content.push('x');
    format!(
        r#"exec 2>/dev/null
trap '' PIPE
stale() {{ rm -rf "$t"; cat > /dev/null; printf '@@stale\n'; exit 0; }}
{MODE}
t=$(mktemp -d) || stale
cat > "$t/line" || stale
c={sidecar}; k={socket}
[ -f "$c" ] && [ ! -L "$c" ] && [ -O "$c" ] && [ "$(mode "$c")" = 600 ] || stale
[ "$(cat "$c"; printf x)" = {content} ] || stale
[ -S "$k" ] && [ ! -L "$k" ] && [ -O "$k" ] && [ "$(mode "$k")" = 600 ] || stale
mkfifo "$t/in" "$t/out" || stale
printf '@@open\n'
socat -T {idle} - UNIX-CONNECT:"$k" < "$t/in" > "$t/out" 2> "$t/err" &
p=$!
exec 3> "$t/in" 4< "$t/out"
cat "$t/line" >&3
sed '/"id":"{id}"/q' <&4
exec 3>&- 4<&-
kill "$p"
wait "$p"
if grep -q ' E connect(' "$t/err"; then s=unconnected; else s=connected; fi
rm -rf "$t"
printf '\n@@end %s\n' "$s"
"#,
        sidecar = shell_quote(&endpoint.sidecar),
        socket = shell_quote(&endpoint.socket),
        content = shell_quote(&content),
        idle = wait.idle(),
    )
}

/// `mode FILE`: its permission bits in octal, by GNU `stat` or else BSD's.
const MODE: &str = r#"mode() { stat -c %a "$1" 2>/dev/null || stat -f %Lp "$1"; }"#;

fn parse_exchange(exit_status: Option<u32>, bytes: &[u8], id: &str) -> Exchange {
    let clean = exit_status == Some(0);
    if clean && bytes == b"@@stale\n" {
        return Exchange::Stale;
    }
    let (body, end) = match rsplit(bytes, b"\n@@end ") {
        Some((body, end)) => (body, Some(end)),
        None => (bytes, None),
    };
    let answer = body
        .split(|&b| b == b'\n')
        .filter_map(|line| serde_json::from_slice::<Value>(line).ok())
        .find(|line| line["id"] == id);
    match answer {
        Some(answer) => Exchange::Answer(answer),
        None if clean && end == Some(b"unconnected\n") => Exchange::Unreachable,
        None => Exchange::NoAnswer,
    }
}

/// Kotlin's reply for the extension's `answer` to `op`; `None` when the
/// answer does not say what the op asks. A dialog submit's answer counts
/// only for the very dialog it named, with one of OMP's results.
fn answer_reply(op: Op, id: &str, dialog_id: Option<&str>, answer: &Value) -> Option<String> {
    let state = state(&answer["state"]);
    let mut reply = Map::new();
    reply.insert("endpoint".into(), json!("live"));
    match op {
        Op::Withdraw => {
            reply.insert("id".into(), json!(id));
            reply.insert("withdrawn".into(), json!(answer["withdrawn"].as_bool()?));
        }
        Op::State => {
            reply.insert("state".into(), state?);
        }
        Op::Dialogs => {
            // OMP's snapshot as it is: the app's dialog models read it.
            reply.insert(
                "dialogs".into(),
                Value::Array(answer["dialogs"].as_array()?.clone()),
            );
        }
        Op::DialogSubmit => {
            let dialog_id = dialog_id?;
            if answer["dialogId"].as_str()? != dialog_id {
                return None;
            }
            let result = answer["result"].as_str().filter(|result| {
                matches!(
                    *result,
                    "submitted" | "not_open" | "invalid" | "kind_mismatch"
                )
            })?;
            reply.insert("dialogId".into(), json!(dialog_id));
            reply.insert("result".into(), json!(result));
        }
        Op::Send | Op::Status => {
            reply.insert("id".into(), json!(id));
            let reason = answer["reason"].as_str().filter(|reason| token(reason, 1));
            let outcome = match answer["outcome"].as_str() {
                Some(outcome @ ("accepted" | "admitted" | "replayed")) => outcome,
                Some("refused") if reason.is_some() => "refused",
                // A refusal without its reason may hide anything: only a
                // known refusal says nothing was queued.
                _ => "uncertain",
            };
            reply.insert("outcome".into(), json!(outcome));
            if outcome == "refused"
                && let Some(reason) = reason
            {
                reply.insert("reason".into(), json!(reason));
            }
            if let Some(state) = state {
                reply.insert("state".into(), state);
            }
        }
        Op::Abort => {
            reply.insert("aborted".into(), json!(answer["aborted"].as_bool()?));
        }
        Op::Promote | Op::DialogCancel | Op::Children => return None,
    }
    Some(Value::Object(reply).to_string())
}

/// The queue as the extension reports it, kept to the documented shape,
/// and its live subagents: at most 64 objects naming a string `id` and
/// `parentCallId` of at most 256 chars, each as the extension sent it.
pub(crate) fn state(state_in: &Value) -> Option<Value> {
    let idle = state_in["idle"].as_bool()?;
    let queued: Vec<Value> = state_in["queued"]
        .as_array()?
        .iter()
        .filter_map(|entry| {
            let text = entry["text"].as_str()?;
            let queue = entry["queue"]
                .as_str()
                .filter(|q| matches!(*q, "steering" | "followUp"))?;
            let request_id = entry["requestId"].as_str().filter(|id| valid_id(id));
            Some(json!({"requestId": request_id, "text": text, "queue": queue}))
        })
        .collect();
    let mut state = json!({"idle": idle, "queued": queued});
    if let Some(rows) = state_rows(&state_in["subagents"]) {
        state["subagents"] = Value::Array(rows);
    }
    if let Some(jobs) = state_jobs(&state_in["jobs"]) {
        state["jobs"] = Value::Array(jobs);
    }
    Some(state)
}

fn state_jobs(jobs: &Value) -> Option<Vec<Value>> {
    let text = |entry: &Value, key: &str, max: usize| {
        entry[key]
            .as_str()
            .is_some_and(|s| !s.is_empty() && s.chars().count() <= max)
    };
    let rows: Vec<Value> = jobs
        .as_array()?
        .iter()
        .filter(|entry| {
            entry.is_object()
                && text(entry, "id", 256)
                && text(entry, "type", 64)
                && text(entry, "status", 32)
                && entry["label"].is_string()
                && entry["startTime"].as_u64().is_some()
        })
        .take(32)
        .cloned()
        .collect();
    if rows.is_empty() { None } else { Some(rows) }
}

fn state_rows(subagents: &Value) -> Option<Vec<Value>> {
    let named = |entry: &Value, key: &str| {
        entry[key]
            .as_str()
            .is_some_and(|id| id.chars().count() <= 256)
    };
    Some(
        subagents
            .as_array()?
            .iter()
            .filter(|entry| entry.is_object() && named(entry, "id") && named(entry, "parentCallId"))
            .take(64)
            .cloned()
            .collect(),
    )
}

fn split<'a>(bytes: &'a [u8], marker: &[u8]) -> Option<(&'a [u8], &'a [u8])> {
    let at = bytes
        .windows(marker.len())
        .position(|window| window == marker)?;
    Some((&bytes[..at], &bytes[at + marker.len()..]))
}

fn rsplit<'a>(bytes: &'a [u8], marker: &[u8]) -> Option<(&'a [u8], &'a [u8])> {
    let at = bytes
        .windows(marker.len())
        .rposition(|window| window == marker)?;
    Some((&bytes[..at], &bytes[at + marker.len()..]))
}

mod control;
pub(crate) use control::ControlOp;
pub(crate) use control::failed as control_failed;
pub use control::{Control, control};

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod contract_tests;
#[cfg(test)]
mod tests;
