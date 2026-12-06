//! Live text sends to a Codex or OpenCode agent running in a pane, and the
//! honest answer when there is none: Pi and Claude Code have no verified
//! program path for sends here and report [`absent`], never a guessed one, so
//! the caller's validated PTY route takes over. Claude Code's approvals and
//! questions are the exception: its Herdline hook (`host/claude`) publishes
//! them per pane and `agent_chat/claude_ctl.py` lists and answers them
//! (`Op::Dialogs`, `DialogSubmit`, `DialogCancel`), in OpenCode's words.
//!
//! This is the non-OMP half of [`crate::ingress`]. The request and reply
//! shapes are unchanged, and the same rule runs through every reply: only
//! [`absent`] says nothing was sent and the pane route may be used; a
//! refusal is a fact known before anything touched an agent's input
//! (`outcome: refused` or a definite `endpoint: unusable`); anything that
//! may have reached the agent and is not confirmed is `outcome: uncertain`,
//! kept by the caller and never sent again.
//!
//! Both engines go through their own control path over the host's exec
//! channel, pinned to the exact session id the request names.
//!
//! Codex: the shared app-server, through `codex app-server proxy`
//! (`agent_chat/codex_ctl.py`; the control socket speaks WebSocket, which the
//! script frames itself). The proxy connects to the control socket and never
//! starts a server, and a thread the server has not loaded is never acted on,
//! so nothing here resumes a session or runs a second agent. Only a TUI
//! attached to that server (`codex --remote unix://<socket>`, which
//! Herdline's New tab starts after [`crate::launchers::ensure_codex_server`])
//! has its thread there; one started by hand runs an embedded server and
//! reports [`absent`], so its send and Stop take the PTY route. Send starts a
//! turn on an idle thread and steers a working one, as OMP's endpoint does;
//! Queue adds behind the turn (`thread/queue/add`) and Promote steers a
//! queued entry into it. Stop is `turn/interrupt`. Approvals and questions
//! are dialogs (`item/*/requestApproval`, `item/tool/requestUserInput`), read
//! and answered by rejoining the loaded thread without overrides. The model
//! list, the effort and the context meter are [`server_control`]'s. The queue
//! reads and withdraws by the app's request id, which travels as
//! `clientUserMessageId`, and Status finds that id in the queue or the turns.
//!
//! OpenCode (`agent_chat/opencode_ctl.py`, pinned to v2.2.7 fedc6f2): the
//! session's own inbox on the explicitly discovered, already-running local
//! service, the one its TUI attaches to; nothing starts a second process.
//! Send is `POST /api/session/:id/prompt` with `{id, text, delivery?}`: Auto
//! carries no delivery and is refused `agent_working` while the session
//! runs, so the phone only ever queues or steers by the verb the user saw;
//! Steer and Queue name theirs. State reads the inbox and
//! `/api/session/active`; Status finds the id in the inbox or the history;
//! Withdraw cancels and then proves the entry did not run; Promote moves a
//! queued entry into the running turn. No server registered under this
//! user's defaults is `needs_server` for every op: an unusable route,
//! never an absence that would let a send fall through to the pane.
//!
//! OpenCode and Kilo control: the session's open permission requests and
//! questions as dialogs, the user's reply to one, and Stop. Kilo's send,
//! steer, withdraw, status and state go through its v1 server
//! (`agent_chat/kilo_ctl.py`, pinned v7.8.27 03a6f07): a steer is a send
//! to a session at work, which Kilo's prompt queue runs at the turn's next
//! step boundary, and withdraw takes back the app's own waiting steer by
//! its id. Kilo has no queue behind the turn and no promote, both
//! unsupported by name, and lists no waiting prompt. Kilo has no validated
//! PTY route, so nothing of it is typed into the pane.
//!
//! Every call runs as one command. First the transcript's own pane report,
//! then the tiny embedded verifier, which must read that report as exactly
//! the instance the request names (its pane, terminal, foreground pid,
//! session id and session ref), and only then the engine step. A report
//! that cannot be read as that instance refuses before any CLI runs.
//!
//! Only answers provable before the agent could hold anything are definite
//! refusals or unusable endpoints. An admission is accepted only on the
//! engine's own answer. Every other answer follows a call that may have
//! been admitted, so a send reads it as [`uncertain`]: kept by the caller,
//! never sent again.
//!
//! OpenCode and Kilo files: the staged records and their target go on the
//! command's stdin to `agent_chat/opencode_media.py`, embedded in the
//! control script (`opencode_ctl.py` or `kilo_ctl.py`), which reads, checks
//! and encodes each one on the host and sends them with the prompt in the
//! same process (Kilo as data: file parts, never a host path). Any refusal
//! of it refuses the whole send in words before the prompt: nothing
//! dropped, nothing typed. At most [`attach::MAX_FILES`], each at most
//! [`attach::OPENCODE_LIMIT`] for OpenCode and its kind's limit for Kilo,
//! whose pinned v7.8.27 source caps no data: file part.

use crate::agent::Agent;
use crate::reply::{Delivery, NoEndpoint};
use crate::util::sh;
use crate::{
    Error, Result, attach, composer,
    ingress::{DeliverAs, Op, Request},
    ssh::Exec,
    transcript::{self, BackendSource, Identity},
};
use herdr_client::shell_quote;
use serde_json::{Value, json};
use std::time::Duration;

/// How long one call may take: the pane report, then the engine's CLI past
/// it, waiting for it to flush.
const CALL_TIMEOUT: Duration = Duration::from_secs(60);
/// The report and one status word; kept tight so a chatty CLI never fills a
/// channel.
const ROOM: usize = 64 * 1024;
/// Longest text a send carries, as the composer draws it.
const MAX_TEXT_BYTES: usize = composer::MAX_TEXT_BYTES;
/// Longest form answer passed on: a form's own fields and options bound it
/// far below this, and the script's argument stays small.
const MAX_ANSWER_BYTES: usize = 32 * 1024;
/// Most children one list carries, as `kilo_ctl.py` and `opencode_ctl.py` cut it.
const MAX_CHILDREN: usize = 50;
/// Most dialogs one snapshot carries, as `opencode_ctl.py` cuts it.
const MAX_DIALOGS: usize = 5;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Engine {
    Codex,
    OpenCode,
    /// Kilo, the OpenCode fork: its v1 server for send, steer, withdraw,
    /// status, state and children; queue and promote unsupported by name,
    /// never absent.
    Kilo,
    /// Claude Code: the pane's own Herdline hook (`host/claude`) publishes
    /// its pending approvals and questions in a sidecar, which `claude_ctl.py`
    /// lists and answers. Only dialogs; send, Stop and the rest stay on the
    /// validated PTY route and report [`absent`].
    Claude,
    /// Pi, or any name not recognized: report [`absent`], so
    /// the caller's validated PTY route (`composer::deliver`) takes over
    /// instead of a guessed unguarded input.
    Pty,
}

pub fn run(exec: &Exec, source: BackendSource<'_>, request: Request) -> Result<String> {
    if !valid_request_id(&request.id) {
        return Err(Error::InvalidRequest("request id"));
    }
    let engine = engine(&request.instance);
    if engine == Engine::Pty {
        return Ok(absent().to_string());
    }
    // Claude's typed send, Stop and the rest take the PTY route.
    if engine == Engine::Claude
        && !matches!(
            request.op,
            Op::Dialogs | Op::DialogSubmit | Op::DialogCancel
        )
    {
        return Ok(absent().to_string());
    }
    let control = matches!(
        request.op,
        Op::Dialogs | Op::DialogSubmit | Op::DialogCancel | Op::Abort
    );
    match engine {
        // Codex has no sessions of its own to list: a truthful absence of
        // that op, not a request Kotlin may treat as done.
        Engine::Codex if request.op == Op::Children => {
            return Ok(unsupported_op(request.op).to_string());
        }
        // Kilo's v1 server (`kilo_ctl.py`) starts a turn on an idle session
        // or steers one at work; it has no queue behind the turn and nothing
        // to promote. Said as such, never an absence a send could fall
        // through to the pane on. Permissions, questions and Stop stay in
        // `opencode_ctl.py`.
        Engine::Kilo if request.op == Op::Promote => {
            return Ok(unsupported_op(request.op).to_string());
        }
        Engine::Kilo if request.deliver_as == Some(DeliverAs::Queue) => {
            return Ok(NoEndpoint::Unsupported {
                missing: vec!["queue"],
            }
            .json());
        }
        _ => {}
    }
    let mut submitted = None;
    if request.op == Op::DialogSubmit {
        let dialog_id = request
            .dialog_id
            .as_deref()
            .filter(|id| valid_permission_id(id) || valid_form_id(id))
            .ok_or(Error::BadReply)?;
        let data = request.answer.as_ref().map(|answer| &answer["data"]);
        submitted = Some(if valid_permission_id(dialog_id) {
            let Some(decision) = data
                .and_then(|data| data["decision"].as_str())
                .filter(|d| DECISIONS.contains(d))
            else {
                // Nothing left the phone: the answer is not one the server takes.
                return Ok(submit_result(dialog_id, "invalid").to_string());
            };
            json!({"dialogId": dialog_id, "decision": decision}).to_string()
        } else {
            // The script re-checks it against the server's own form.
            let Some(data) = data.filter(|data| data.is_object()) else {
                return Ok(submit_result(dialog_id, "invalid").to_string());
            };
            let body = json!({"dialogId": dialog_id, "answer": data}).to_string();
            if body.len() > MAX_ANSWER_BYTES {
                return Ok(submit_result(dialog_id, "invalid").to_string());
            }
            body
        });
    }
    if request.op == Op::DialogCancel {
        // Only a question is declined; a permission's answer is a decision.
        let dialog_id = request
            .dialog_id
            .as_deref()
            .filter(|id| valid_form_id(id))
            .ok_or(Error::BadReply)?;
        submitted = Some(json!({"dialogId": dialog_id}).to_string());
    }
    let text = composer::clean(&request.text);
    if request.op == Op::Send {
        let bound = attach::Bound {
            node: &request.node,
            session: &request.session,
            boot: &request.boot,
            pane: &request.pane,
            instance: Some(&request.instance),
        };
        if let Err(reason) = attach::admit(&request.attachments, bound) {
            return Ok(refused(reason).to_string());
        }
        // Codex takes a staged image as its own `localImage` input, so a
        // photo alone is a message. OpenCode and Kilo take any staged file
        // as a prompt file next to the text, read and sent on the host
        // ([`control_step`], [`kilo_step`]); a prompt of files alone is not
        // pinned, so its text stays required.
        let images = engine == Engine::Codex
            && request
                .attachments
                .iter()
                .all(|a| a.kind == attach::Kind::Image);
        let files = matches!(engine, Engine::OpenCode | Engine::Kilo);
        if text.trim().is_empty() && (!images || request.attachments.is_empty()) {
            return Ok(refused(composer::Refusal::EmptyText).to_string());
        }
        if text.len() > MAX_TEXT_BYTES {
            return Ok(refused(composer::Refusal::TooLarge).to_string());
        }
        if !request.attachments.is_empty() && !images && !files {
            // Files for Codex have no verified payload here. Drop nothing
            // silently: once one has real confirmed support it becomes the
            // send body, not a text-only fallback.
            return Ok(unsupported_type().to_string());
        }
        if files {
            if request.attachments.len() > attach::MAX_FILES {
                return Ok(refused(composer::Refusal::AttachmentTooMany).to_string());
            }
            if engine == Engine::OpenCode
                && request
                    .attachments
                    .iter()
                    .any(|a| a.size > attach::OPENCODE_LIMIT)
            {
                return Ok(refused(composer::Refusal::AttachmentTooLarge).to_string());
            }
        }
    }
    // Claude's dialogs are keyed by the pane the gate just verified, not by
    // a session ref.
    if engine != Engine::Claude && !sendable_session(&request.instance) {
        // The ref this request drafted for is not one the engines name a
        // session with: nothing here can reach that instance.
        return Ok(refused(composer::Refusal::AgentRestarted).to_string());
    }
    // One command: the pane report, the exact-instance verifier, and only
    // past it the engine step (or `bound` when there is no step to run).
    // A send's text never rides in the command line ([`given`]).
    let mut input = None;
    let step = match engine {
        Engine::Codex => {
            if request.op == Op::Send {
                input = Some(text.clone().into_bytes());
            }
            codex_step(&request, submitted.as_deref().unwrap_or("{}"))
        }
        Engine::Kilo if !control => {
            let (op, payload) = kilo_op(&request, &text);
            let media = !request.attachments.is_empty();
            let arg = if request.op == Op::Send {
                input = Some(given(payload, &request)?);
                String::from("-")
            } else {
                payload
            };
            kilo_step(&request.instance, op, &arg, request.op == Op::Send && media)
        }
        Engine::OpenCode | Engine::Kilo => {
            let message = format!("msg_{}", request.id);
            let (op, payload) = match request.op {
                Op::Send => {
                    let mut body = json!({"id": message, "text": text});
                    match request.deliver_as {
                        Some(DeliverAs::Steer) => body["delivery"] = json!("steer"),
                        Some(DeliverAs::Queue) => body["delivery"] = json!("queue"),
                        Some(DeliverAs::Auto) | None => {}
                    }
                    input = Some(given(body.to_string(), &request)?);
                    ("send", String::from("-"))
                }
                Op::Status => ("status", json!({"id": message}).to_string()),
                Op::State => ("state", String::from("{}")),
                Op::Withdraw => ("withdraw", json!({"id": message}).to_string()),
                Op::Promote => ("promote", json!({"id": message}).to_string()),
                Op::Dialogs => ("dialogs", String::from("{}")),
                Op::DialogSubmit => ("submit", submitted.unwrap_or_else(|| String::from("{}"))),
                Op::DialogCancel => ("cancel", submitted.unwrap_or_else(|| String::from("{}"))),
                Op::Abort => ("abort", String::from("{}")),
                Op::Children => ("children", String::from("{}")),
            };
            let media = request.op == Op::Send && !request.attachments.is_empty();
            control_step(engine, op, &request.instance, &payload, media)
        }
        Engine::Claude => {
            let (op, payload) = match request.op {
                Op::Dialogs => ("dialogs", String::from("{}")),
                Op::DialogSubmit => ("submit", submitted.unwrap_or_else(|| String::from("{}"))),
                Op::DialogCancel => ("cancel", submitted.unwrap_or_else(|| String::from("{}"))),
                _ => unreachable!("answered as absent above"),
            };
            claude_step(op, &hook_pane(&request.instance), &payload)
        }
        Engine::Pty => unreachable!("routed to the PTY above"),
    };
    let word = match host_gate(exec, source, &request.instance, &step, input) {
        Ok(word) => word,
        Err(error) => {
            tracing::warn!(%error, "agent chat call not confirmed");
            // A send may have reached the agent before the link broke:
            // uncertain, never a second try. The rest are checks; a failure
            // is a failure, and Kotlin keeps its receipt unchanged.
            if request.op == Op::Send {
                return Ok(uncertain(&request.id).to_string());
            }
            return Err(error);
        }
    };
    let answer = match (engine, word.split_once('\t')) {
        (Engine::Codex, Some((word, payload))) => codex_reply(
            word,
            payload,
            request.op,
            &request.id,
            request.dialog_id.as_deref().unwrap_or(""),
        )?,
        // The verifier refused before the client ran, or nothing answered.
        (Engine::Codex, None) => {
            gate_reply(&word, request.op).map_or_else(|| unreadable(request.op, &request.id), Ok)?
        }
        _ => control_reply(
            &word,
            request.op,
            &request.id,
            request.dialog_id.as_deref().unwrap_or(""),
        )?,
    };
    Ok(answer.to_string())
}

/// The reply for one line of the Codex daemon client (`codex_ctl.py`):
/// its word and its JSON payload. Only words said before any change was
/// asked of the thread give a definite "nothing sent"; an admission is
/// accepted only on the daemon's own answer naming our request.
fn codex_reply(word: &str, payload: &str, op: Op, id: &str, dialog_id: &str) -> Result<Value> {
    let payload: Value = serde_json::from_str(payload).map_err(|_| Error::BadReply)?;
    let live = |mut value: Value| {
        value["endpoint"] = json!("live");
        value
    };
    Ok(match word {
        // No shared server for this user, no CLI, or a thread the server
        // has not loaded (a TUI started by hand runs its own app server,
        // not `codex --remote`): this route does not reach the pane's
        // agent, so the caller's validated PTY route takes the send and the
        // Stop, as for any agent without an endpoint. What only the server
        // can do is said as unusable, never an absence that falls through.
        "nodaemon" | "cli" | "notloaded"
            if matches!(
                op,
                Op::Send | Op::Status | Op::State | Op::Withdraw | Op::Abort
            ) =>
        {
            absent()
        }
        "nodaemon" | "cli" | "notloaded" => unavailable("codex_not_attached"),
        // The daemon is there and would not speak, or cannot serve the
        // thread: nothing reached the thread.
        "daemon" => unavailable("codex_daemon"),
        "error" => unavailable("codex_error"),
        "blocked" if op == Op::Send => refused(composer::Refusal::AgentBlocked),
        // Steer has no running turn to join.
        "not_working" if op == Op::Send => refused(composer::Refusal::AgentIdle),
        "accepted" if matches!(op, Op::Send | Op::Status) => {
            live(json!({"id": id, "outcome": "accepted", "state": payload}))
        }
        // A status check found no trace of the request: still possibly queued.
        "unknown" if op == Op::Status => {
            live(json!({"id": id, "outcome": "unknown", "state": payload}))
        }
        "state" if op == Op::State && payload.is_object() => live(json!({"state": payload})),
        "withdrawn" if op == Op::Withdraw && payload["withdrawn"].is_boolean() => live(json!({
            "withdrawn": payload["withdrawn"],
            "state": payload["state"],
        })),
        "aborted" if op == Op::Abort => match payload.as_bool() {
            Some(aborted) => live(json!({"aborted": aborted})),
            None => return Err(Error::BadReply),
        },
        "promoted" if op == Op::Promote => match payload.as_bool() {
            Some(promoted) => live(json!({"id": id, "promoted": promoted})),
            None => return Err(Error::BadReply),
        },
        "dialogs" if op == Op::Dialogs => {
            live(json!({"dialogs": dialog_list_of(&payload, false)?}))
        }
        "dialogs_more" if op == Op::Dialogs => {
            live(json!({"dialogs": dialog_list_of(&payload, true)?, "more": true}))
        }
        "submitted" | "not_open" | "invalid" if op == Op::DialogSubmit => {
            submit_result(dialog_id, word)
        }
        "cancelled" | "not_open" if op == Op::DialogCancel => submit_result(dialog_id, word),
        _ => match op {
            Op::Send => uncertain(id),
            _ => return Err(Error::BadReply),
        },
    })
}

/// The words the host gate itself answers before any engine step ran: no
/// scratch directory, or a pane report that is not this instance now or
/// could not be read as one. Both fail closed.
fn gate_reply(word: &str, op: Op) -> Option<Value> {
    let refusal = match word {
        "local" => return Some(unavailable("local")),
        "refused_changed" => composer::Refusal::AgentRestarted,
        "refused_unknown" => composer::Refusal::InstanceUnknown,
        _ => return None,
    };
    Some(match op {
        Op::Send => refused(refusal),
        _ => unavailable(refusal_name(refusal)),
    })
}

/// Any other answer follows an invocation whose fate is unreadable: it may
/// have been admitted. A send is uncertain, never a second try; a check
/// that cannot be read is a failure Kotlin settles nothing on.
fn unreadable(op: Op, id: &str) -> Result<Value> {
    match op {
        Op::Send => Ok(uncertain(id)),
        _ => Err(Error::BadReply),
    }
}

/// The answers a permission request takes, as both servers name them
/// (opencode `schema/src/permission.ts:42`, kilo `schema/src/v1/permission.ts`).
const DECISIONS: [&str; 3] = ["once", "always", "reject"];

/// The reply for one line of the OpenCode/Kilo script (`opencode_ctl.py`),
/// in the shapes Kotlin reads for OMP. Words said before any change was
/// asked are definite; anything else keeps a send uncertain and fails a
/// check or a submit, which the phone then keeps as it was.
fn control_reply(line: &str, op: Op, id: &str, dialog_id: &str) -> Result<Value> {
    if let Some(reply) = gate_reply(line, op) {
        return Ok(reply);
    }
    let (word, payload) = line.split_once('\t').unwrap_or((line, ""));
    let live = |mut value: Value| {
        value["endpoint"] = json!("live");
        value
    };
    Ok(match (word, op) {
        // No server registered under this user's defaults: a TUI started
        // standalone, or one whose server is gone. The route is there and
        // cannot be used until the server runs; nothing reached the agent.
        ("no_server", _) => unavailable("needs_server"),
        ("auth", _) => unavailable("server_auth"),
        // A registration not trusted as the one server for this user (a
        // custom root, two of them, loose permissions): refused, never the
        // latest one guessed.
        ("discovery", _) => unavailable("server_discovery"),
        // The server does not know this session: its ref moved on.
        ("gone", Op::Send) => refused(composer::Refusal::AgentRestarted),
        ("gone", _) => unavailable(refusal_name(composer::Refusal::AgentRestarted)),
        // A send with no verb while the session runs: nothing was queued,
        // and nothing is turned into a steer or a queue behind the user.
        ("busy", Op::Send) => refused(composer::Refusal::AgentWorking),
        // A steer for a session no longer at work: nothing was sent, and it
        // never becomes a turn of its own behind the user (kilo_ctl.py).
        ("idle", Op::Send) => refused(composer::Refusal::AgentIdle),
        // opencode_media.prepare refused the staged files before the prompt
        // was sent: the whole send, nothing dropped, nothing typed instead.
        ("media", Op::Send) => match payload {
            "attachment_target" => refused(composer::Refusal::AttachmentTarget),
            "attachment_missing" => refused(composer::Refusal::AttachmentMissing),
            "attachment_needs_agent" => refused(composer::Refusal::AttachmentNeedsAgent),
            "unsupported_type" => refused(composer::Refusal::AttachmentUnsupported),
            "too_large" => refused(composer::Refusal::AttachmentTooLarge),
            _ => return unreadable(op, id),
        },
        ("queued", Op::Send) => accepted(id),
        ("state", Op::State) => {
            let state = serde_json::from_str(payload)
                .ok()
                .and_then(|state| crate::ingress::state(&state));
            live(json!({"state": state.ok_or(Error::BadReply)?}))
        }
        // In the inbox or the history: held. Nowhere: possibly still on
        // its way, never a refusal.
        ("accepted" | "unknown", Op::Status) => live(json!({"id": id, "outcome": word})),
        ("withdrawn", Op::Withdraw) => match payload {
            "true" | "false" => live(json!({"id": id, "withdrawn": payload == "true"})),
            _ => return Err(Error::BadReply),
        },
        ("promoted", Op::Promote) => match payload {
            "true" | "false" => live(json!({"id": id, "promoted": payload == "true"})),
            _ => return Err(Error::BadReply),
        },
        // Past MAX_DIALOGS the script says `dialogs_more` with the first
        // ones: a permission or question past them is never a cut list
        // passed off as the whole.
        ("dialogs", Op::Dialogs) => live(json!({"dialogs": dialog_list(payload, false)?})),
        ("dialogs_more", Op::Dialogs) => {
            live(json!({"dialogs": dialog_list(payload, true)?, "more": true}))
        }
        ("submitted" | "not_open" | "invalid", Op::DialogSubmit) => submit_result(dialog_id, word),
        ("cancelled" | "not_open", Op::DialogCancel) => submit_result(dialog_id, word),
        // Another client answered it first: nothing of ours was taken.
        ("answered", Op::DialogSubmit | Op::DialogCancel) => {
            let mut reply = submit_result(dialog_id, "not_open");
            reply["settled"] = json!("answered");
            reply
        }
        ("aborted", Op::Abort) => match payload {
            "true" | "false" => live(json!({"aborted": payload == "true"})),
            _ => return Err(Error::BadReply),
        },
        // The sessions this one started, by id and title, no state claimed:
        // Kilo's (`kilo_ctl.py`) and OpenCode's (`opencode_ctl.py`). Both say
        // `children_more` with the first MAX_CHILDREN when there are others,
        // never a cut list as the whole.
        ("children", Op::Children) => live(json!({"children": children_list(payload, false)?})),
        ("children_more", Op::Children) => {
            live(json!({"children": children_list(payload, true)?, "more": true}))
        }
        _ => return unreadable(op, id),
    })
}

/// A dialog snapshot, each named as a permission or a form by its own id;
/// a snapshot said to have more holds exactly [`MAX_DIALOGS`].
fn dialog_list(payload: &str, more: bool) -> Result<Value> {
    let dialogs: Value = serde_json::from_str(payload).map_err(|_| Error::BadReply)?;
    dialog_list_of(&dialogs, more)
}

fn dialog_list_of(dialogs: &Value, more: bool) -> Result<Value> {
    let named = dialogs.as_array().is_some_and(|all| {
        (!more || all.len() == MAX_DIALOGS)
            && all
                .iter()
                .all(|d| match (d["dialogId"].as_str(), d["kind"].as_str()) {
                    (Some(id), Some("permission")) => valid_permission_id(id),
                    (Some(id), Some("form")) => valid_form_id(id),
                    _ => false,
                })
    });
    if named {
        Ok(dialogs.clone())
    } else {
        Err(Error::BadReply)
    }
}

/// A list of children, each exactly an id and a title; a list said to have
/// more holds exactly [`MAX_CHILDREN`].
fn children_list(payload: &str, more: bool) -> Result<Value> {
    let children: Value = serde_json::from_str(payload).map_err(|_| Error::BadReply)?;
    let named = children.as_array().is_some_and(|all| {
        (if more {
            all.len() == MAX_CHILDREN
        } else {
            all.len() <= MAX_CHILDREN
        }) && all.iter().all(|c| {
            c.as_object().is_some_and(|c| c.len() == 2)
                && c["id"]
                    .as_str()
                    .is_some_and(|id| !id.is_empty() && id.len() <= 128 && safe_id(id))
                && c["title"]
                    .as_str()
                    .is_some_and(|title| title.chars().count() <= 200)
        })
    });
    if named {
        Ok(children)
    } else {
        Err(Error::BadReply)
    }
}

fn submit_result(dialog_id: &str, result: &str) -> Value {
    json!({"endpoint": "live", "dialogId": dialog_id, "result": result})
}

/// A permission request id as both servers make them (`per` + an ascending
/// id): never a path or a shell-relevant byte.
fn valid_permission_id(id: &str) -> bool {
    id.len() <= 128 && id.starts_with("per") && safe_id(id)
}

/// A question's id: OpenCode's form (`frm_`, schema/form.ts:8) or Kilo's
/// question (`que`, schema/v1/question.ts:11).
fn valid_form_id(id: &str) -> bool {
    id.len() <= 128 && (id.starts_with("frm_") || id.starts_with("que")) && safe_id(id)
}

fn safe_id(id: &str) -> bool {
    id.bytes()
        .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

/// The refusal word for a failed binding: what the app already shows for
/// an instance that moved on versus one it could not read.
fn refusal_name(reason: composer::Refusal) -> &'static str {
    match reason {
        composer::Refusal::AgentRestarted => "agent_restarted",
        _ => "instance_unknown",
    }
}

fn engine(instance: &Identity) -> Engine {
    match instance.agent {
        Agent::Codex => Engine::Codex,
        Agent::OpenCode => Engine::OpenCode,
        Agent::Kilo => Engine::Kilo,
        Agent::Claude => Engine::Claude,
        _ => Engine::Pty,
    }
}

/// The Claude control script for one dialog op on this pane: the hook's
/// sidecar under the SSH account's home (`claude_ctl.py`). Its words are
/// [`control_reply`]'s.
fn claude_step(op: &str, pane: &str, payload: &str) -> String {
    format!(
        "python3 - {op} {} {} <<'HERDLINE_CLAUDE_CTL'\n{}\nHERDLINE_CLAUDE_CTL",
        shell_quote(pane),
        shell_quote(payload),
        crate::host_assets::AGENT_CHAT_CLAUDE_CTL,
    )
}

/// What Claude's hook files a pane's requests under: the Herdr pane id, or
/// for a herdr-core terminal (which exports no pane) `core:<terminal>`.
fn hook_pane(instance: &Identity) -> String {
    if instance.source.starts_with("herdline-core:") {
        format!("core:{}", instance.terminal_id)
    } else {
        instance.pane_id.clone()
    }
}

/// The Codex daemon client for this request, bounded to its own thread: one
/// line, a word and a JSON payload ([`codex_reply`]). The client is found as
/// the night route found the CLI, and speaks only to a daemon already
/// running for this user.
fn codex_step(request: &Request, payload: &str) -> String {
    let op = match request.op {
        Op::Send => "send",
        Op::Status => "status",
        Op::State => "state",
        Op::Withdraw => "withdraw",
        Op::Promote => "promote",
        Op::Abort => "abort",
        Op::Dialogs => "dialogs",
        Op::DialogSubmit => "submit",
        Op::DialogCancel => "cancel",
        Op::Children => unreachable!("answered as unsupported"),
    };
    let deliver = match request.deliver_as {
        Some(DeliverAs::Steer) => "steer",
        Some(DeliverAs::Queue) => "queue",
        Some(DeliverAs::Auto) | None => "auto",
    };
    let images: Vec<&str> = request
        .attachments
        .iter()
        .map(|a| a.path.as_str())
        .collect();
    // A send's text comes on fd 3 ([`given`]); no other op carries one.
    let text = if request.op == Op::Send { STDIN } else { "" };
    codex_command(
        op,
        &request.instance,
        &request.id,
        deliver,
        text,
        &images,
        payload,
    )
}

/// The argument that tells a control script its payload (or Codex's text)
/// is on the command's stdin, fd 3: see [`given`].
const STDIN: &str = "-";

/// ` 3<&0` when `arg` is [`STDIN`]: the script itself is fd 0 (a heredoc),
/// so the command's stdin is handed on as fd 3.
fn stdin_fd(arg: &str) -> &'static str {
    if arg == STDIN { " 3<&0" } else { "" }
}

/// What a send writes to the host command's stdin: its payload as one line
/// (compact JSON escapes every newline), then [`media_input`] when it has
/// staged files. Never the command line: Linux caps one argument at
/// 128 KiB, and the scripts and quoting already take half of it, so a long
/// or quote-heavy message would fail before anything ran.
fn given(payload: String, request: &Request) -> Result<Vec<u8>> {
    let mut input = payload.into_bytes();
    input.push(b'\n');
    if !request.attachments.is_empty() {
        input.extend(media_input(request)?);
    }
    Ok(input)
}

/// `codex_ctl.py` for one op of this exact thread, with the payload its op
/// takes (a dialog's answer, a model or an effort). `text` [`STDIN`] reads
/// the message from fd 3.
fn codex_command(
    op: &str,
    instance: &Identity,
    id: &str,
    deliver: &str,
    text: &str,
    images: &[&str],
    payload: &str,
) -> String {
    format!(
        r#"codex=$(command -v codex) || codex=$HOME/.codex/bin/codex
[ -x "${{codex:-}}" ] || {{ printf 'cli\tnull\n'; exit 0; }}
command -v python3 >/dev/null || {{ printf 'cli\tnull\n'; exit 0; }}
python3 - "$codex" {op} {thread} {id} {deliver} {quoted} {images} {payload}{fd} <<'HERDLINE_CODEX_CTL'
{client}
HERDLINE_CODEX_CTL"#,
        thread = shell_quote(&instance.path),
        id = shell_quote(id),
        quoted = shell_quote(text),
        images = shell_quote(&json!(images).to_string()),
        payload = shell_quote(payload),
        fd = stdin_fd(text),
        client = crate::host_assets::AGENT_CHAT_CODEX_CTL,
    )
}

/// Kilo's v1 op and payload for a send or a steer, a withdraw of the app's
/// own steer, a status check, the state or the children of this exact
/// session.
fn kilo_op(request: &Request, text: &str) -> (&'static str, String) {
    let message = format!("msg_{}", request.id);
    match request.op {
        Op::Send => {
            let mut body = json!({"id": message, "text": text});
            if request.deliver_as == Some(DeliverAs::Steer) {
                body["delivery"] = json!("steer");
            }
            ("send", body.to_string())
        }
        Op::Status => ("status", json!({"id": message}).to_string()),
        Op::Withdraw => ("withdraw", json!({"id": message}).to_string()),
        Op::State => ("state", String::from("{}")),
        Op::Children => ("children", String::from("{}")),
        _ => unreachable!("answered as unsupported or served by control_step"),
    }
}

/// Kilo's v1 server script for one [`kilo_op`] (`kilo_ctl.py`, pinned Kilo
/// v7.8.27 03a6f07). Its words are `control_reply`'s: the same discovery
/// rule and the same boundary. `payload` [`STDIN`] reads it from fd 3.
///
/// With `media`, as in [`control_step`]: `opencode_media.py` in the same
/// namespace, [`media_input`] on fd 3 after the payload.
fn kilo_step(instance: &Identity, op: &str, payload: &str, media: bool) -> String {
    let (helper, word) = if media {
        (crate::host_assets::AGENT_CHAT_OPENCODE_MEDIA_LINE, " media")
    } else {
        ("", "")
    };
    format!(
        "{} python3 - {op} {} {}{word}{fd} <<'HERDLINE_KILO_CTL'\n{helper}{}\nHERDLINE_KILO_CTL",
        PANE_ROOT,
        shell_quote(&instance.path),
        shell_quote(payload),
        crate::host_assets::AGENT_CHAT_KILO_CTL,
        fd = stdin_fd(payload),
    )
}

/// The OpenCode/Kilo control script for one `op` on this exact session:
/// only the already-running server registered under this user's default
/// state directory, which must know the session and run in the pane's own
/// process tree ([`PANE_ROOT`]).
/// No other process environment is read. The CLI's default api path can
/// autostart a service, so discovery and HTTP stay explicit here.
///
/// `payload` [`STDIN`] is read from the command's stdin on fd 3 (the script
/// itself is fd 0). With `media`, the script also holds `opencode_media.py`
/// in the same namespace and reads [`media_input`] after the payload: the
/// files are read, checked and encoded on the host, in the process that
/// sends them, never in an argument or a reply.
fn control_step(
    engine: Engine,
    op: &str,
    instance: &Identity,
    payload: &str,
    media: bool,
) -> String {
    let flavor = if engine == Engine::Kilo {
        "kilo"
    } else {
        "opencode"
    };
    let (helper, word) = if media {
        (crate::host_assets::AGENT_CHAT_OPENCODE_MEDIA_LINE, " media")
    } else {
        ("", "")
    };
    format!(
        "{} python3 - {flavor} {op} {} {}{word}{fd} <<'HERDLINE_OPENCODE_CTL'\n{helper}{}\nHERDLINE_OPENCODE_CTL",
        PANE_ROOT,
        shell_quote(&instance.path),
        shell_quote(payload),
        crate::host_assets::AGENT_CHAT_OPENCODE_CTL,
        fd = stdin_fd(payload),
    )
}

/// The pane's root process, as the gate read it from Herdr's report of this
/// very pane (`process_info.shell_pid`) once the instance passed, for the
/// step's environment; 0 when Herdr reports none. The control scripts use
/// only a registered server that runs under it, anywhere in the pane's own
/// process tree, and answer `no_server` otherwise, 0 included. Without it,
/// another pane's `serve --service` on the same data root could take a send.
/// Kilo's daemon started in the pane beside the TUI is the TUI's sibling
/// under the shell, not its child, and is the pane's own.
const PANE_ROOT: &str = r#"HERDLINE_PANE_ROOT="$root""#;

/// What an OpenCode send with files writes to the host command's stdin: the
/// staged records whole and the target they must all be bound to, as
/// `opencode_media.prepare` takes them. Paths alone authorize nothing.
fn media_input(request: &Request) -> Result<Vec<u8>> {
    let input = json!({
        "records": request.attachments,
        "target": {
            "node": request.node,
            "session": request.session,
            "boot": request.boot,
            "pane": request.pane,
            "instance": request.instance,
        },
    });
    serde_json::to_vec(&input).map_err(|_| Error::BadReply)
}

/// One command, bounded to `expect`: the transcript's own pane report for
/// the real session and pane, then the tiny embedded verifier that must read
/// that report as exactly `expect` (its pane id, terminal id, foreground
/// pid under the report's own agent name, session id and session ref), and
/// only after it passes, `step`'s own single word, with `$root` the pane's
/// root pid from that same report ([`PANE_ROOT`]). A report the verifier
/// rejects prints its own refusal word and `step` never runs.
fn host_gate(
    exec: &Exec,
    source: BackendSource<'_>,
    expect: &Identity,
    step: &str,
    input: Option<Vec<u8>>,
) -> Result<String> {
    let script = gate_script(source, expect, step, input.is_some());
    let output = match input {
        // Only the step reads stdin (fd 3); the report and the verifier
        // never do. One write, then stdin closes.
        Some(input) => {
            let upload = exec.upload(sh(&script), CALL_TIMEOUT, ROOM)?;
            upload.writer().ok_or(Error::SshClosed)?.write(input)?;
            upload.finish()?
        }
        None => exec.run(sh(&script), CALL_TIMEOUT, ROOM)?,
    };
    let output = String::from_utf8_lossy(&output.tail);
    reply_line(&output)
        .map(str::to_owned)
        .ok_or(Error::BadReply)
}

/// The host script for Chat's push on an OpenCode or Kilo pane
/// ([`crate::watch`]): [`host_gate`]'s gate for exactly `expect`, then the
/// control script's `events` op, which prints a line as the server's event
/// stream opens and one for each event naming the session. None for any
/// other agent, and for a session ref no engine names.
pub(crate) fn watch_script(source: BackendSource<'_>, expect: &Identity) -> Option<String> {
    let engine = engine(expect);
    if !matches!(engine, Engine::OpenCode | Engine::Kilo) || !sendable_session(expect) {
        return None;
    }
    let step = control_step(engine, "events", expect, "{}", false);
    Some(gate_script(source, expect, &step, false))
}

/// [`host_gate`]'s one command; `drain` reads the step's leftover stdin.
fn gate_script(source: BackendSource<'_>, expect: &Identity, step: &str, drain: bool) -> String {
    let pane = expect.pane_id.as_str();
    let mut report = transcript::report_script(source, pane);
    report.push('\n');
    // Whatever the step leaves of its stdin (all of it, when the gate
    // refuses) is read to the end, so the phone's write never fails on a
    // command that ended first and turns a refusal into a doubt.
    let drain = if drain {
        "trap 'cat >/dev/null' EXIT\n"
    } else {
        ""
    };
    format!(
        r#"exec 2>/dev/null
{drain}t=$(mktemp -d) || {{ printf 'local\n'; exit 0; }}
( {report} ) < /dev/null > "$t/report"
command -v python3 >/dev/null || {{ rm -rf "$t"; printf 'refused_unknown\n'; exit 0; }}
root=$(python3 - "$t/report" {pane_id} {terminal_id} {pid} {path} {agent} {source} {kind} <<'PY'
import json, sys

report = open(sys.argv[1], "rb").read()
if not report.startswith(b"@@pane\n"):
    sys.exit(2)
head, sep, rest = report.partition(b"\n@@proc\n")
if not sep:
    sys.exit(2)
process, _, _ = rest.partition(b"\n@@file ")
try:
    pane = json.loads(head[len(b"@@pane\n"):])
    proc = json.loads(process) if process.strip() else {{}}
    result = pane["result"]["pane"]
    session = result["agent_session"]
    agent = session["agent"]
    kind, value = session["kind"], session["value"]
    source = session.get("source")
    if not isinstance(agent, str) or not isinstance(value, str):
        sys.exit(2)
    if kind not in ("path", "id") or not (isinstance(source, str) or source is None):
        sys.exit(2)
    if source is None:
        source = "herdr:" + agent
    pid = None
    info = proc.get("result", {{}}).get("process_info", {{}})
    for entry in info.get("foreground_processes") or []:
        if entry.get("name") == agent:
            found = entry.get("pid")
            pid = found if isinstance(found, int) and found > 0 else None
            break
    shell = info.get("shell_pid")
    root = shell if isinstance(shell, int) and not isinstance(shell, bool) and shell > 1 else 0
except Exception:
    sys.exit(2)

want = sys.argv[2:]
want_pid = None if want[2] == "-" else int(want[2])
if pid is None or want_pid is None or want_pid <= 0:
    sys.exit(2)
# The process report must be this pane's too: its shell_pid becomes the
# pane root the control scripts trust.
ok = (
    result.get("pane_id") == want[0]
    and info.get("pane_id") == want[0]
    and result.get("terminal_id") == want[1]
    and pid == want_pid
    and value == want[3]
    and agent == want[4]
    and source == want[5]
    and kind == want[6]
)
if ok:
    print(root)
sys.exit(0 if ok else 3)
PY
)
v=$?
rm -rf "$t"
if [ "$v" -eq 0 ]; then
    {step}
elif [ "$v" -eq 3 ]; then
    printf 'refused_changed\n'
else
    printf 'refused_unknown\n'
fi"#,
        report = report.trim_end(),
        pane_id = shell_quote(&expect.pane_id),
        terminal_id = shell_quote(&expect.terminal_id),
        pid = shell_quote(
            &expect
                .pid
                .map_or_else(|| "-".to_owned(), |pid| pid.to_string())
        ),
        path = shell_quote(&expect.path),
        agent = shell_quote(expect.agent.name()),
        source = shell_quote(&expect.source),
        kind = shell_quote(&expect.kind),
    )
}

/// The gate's one reply line: the last line it printed. Text before it is
/// the login shell's own (a `.bashrc` banner runs before the script).
fn reply_line(output: &str) -> Option<&str> {
    output.lines().map(str::trim).rfind(|line| !line.is_empty())
}

fn refused(reason: composer::Refusal) -> Value {
    Delivery::Refused { reason }.value()
}

fn absent() -> Value {
    NoEndpoint::Absent.value()
}

fn unavailable(reason: &str) -> Value {
    NoEndpoint::Unusable { reason }.value()
}

fn accepted(id: &str) -> Value {
    json!({"endpoint": "live", "id": id, "outcome": "accepted"})
}

/// The call may have reached the agent and no answer confirmed it: the
/// caller keeps its receipt and never sends this text again.
fn uncertain(id: &str) -> Value {
    json!({"endpoint": "live", "id": id, "outcome": "uncertain"})
}

fn unsupported_op(op: Op) -> Value {
    let op = match op {
        Op::Send => "send",
        Op::Status => "status",
        Op::State => "queue",
        Op::Withdraw => "withdraw",
        Op::Promote => "promote",
        Op::Dialogs => "dialogs",
        Op::DialogSubmit => "dialog_submit",
        Op::DialogCancel => "dialog_cancel",
        Op::Abort => "abort",
        Op::Children => "children",
    };
    NoEndpoint::Unsupported { missing: vec![op] }.value()
}

fn unsupported_type() -> Value {
    NoEndpoint::Unsupported {
        missing: vec!["attachments"],
    }
    .value()
}

/// A session ref the engines name with, and one this request may speak to:
/// an `id` kind of plain session-id shape, never a path. Herdr fills this
/// for codex and opencode panes (`session_id`-shaped values only).
fn sendable_session(instance: &Identity) -> bool {
    instance.kind == "id"
        && instance.pid.is_some_and(|pid| pid > 0)
        && !instance.path.is_empty()
        && instance.path.len() <= 512
        && !instance.path.starts_with('.')
        && instance
            .path
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'.' | b'_' | b'-'))
}

/// A request id as the app makes them: a lowercase UUID.
fn valid_request_id(id: &str) -> bool {
    id.len() == 36
        && id.bytes().enumerate().all(|(at, b)| match at {
            8 | 13 | 18 | 23 => b == b'-',
            _ => b.is_ascii_digit() || (b'a'..=b'f').contains(&b),
        })
}

mod server_control;
pub use server_control::control;

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests;
