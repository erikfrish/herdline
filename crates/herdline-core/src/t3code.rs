//! The `t3code` backend: talks to a T3 Code server (`t3 serve`, v0.1.15) over
//! the route's SSH session using [`Exec::connect`], with no Herdr, herdr-core
//! or Tern. A project is a workspace; a thread is a Chat-only tab with one
//! synthetic pane whose id is the thread id.
//!
//! Reads are HTTP (`/api/orchestration/shell`, `.../threads/{id}`,
//! `.../transcript`); writes are `orchestration.dispatchCommand` over
//! WebSocket Effect RPC. Every call carries a bearer session issued with
//! `t3 auth session issue`.

pub(crate) mod client;
mod history;
mod view;

use crate::{
    Error, Result,
    agent::Agent,
    backend::{Backend, Outbox, Source},
    chat::ChatHost,
    composer::Refusal,
    delivery, ingress,
    input::Touch,
    reply::NoEndpoint,
    session::{self, Config, UiEvent},
    ssh::{self, Exec, PromptSlot},
    theme::Theme,
    transcript::{self, Identity},
    util::lock,
};
use client::{Delivery, Endpoint};
use crossbeam_channel::{Receiver, RecvTimeoutError, Sender, bounded};
use herdr_client::{ConnectOptions, protocol::ClientPaneInputEvent};
use serde_json::{Value, json};
use std::{
    net::Shutdown,
    os::unix::net::UnixStream,
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, AtomicU64, Ordering},
    },
    thread,
    time::Duration,
};

const UNSUPPORTED: &str = "unsupported_backend";
const REFRESH_DEBOUNCE: Duration = Duration::from_millis(120);
/// How often the server is asked for changes when nothing nudges.
const POLL: Duration = Duration::from_secs(3);
/// Consecutive transient refresh failures tolerated before disconnecting.
const MAX_TRANSIENT: u8 = 3;
/// Model shown to a new thread when neither project nor siblings name one.
const NO_MODEL: &str = "no_model";

static NEXT_REQUEST: AtomicU64 = AtomicU64::new(1);

fn next_request_id() -> String {
    format!("t3-r{}", NEXT_REQUEST.fetch_add(1, Ordering::Relaxed))
}

/// Server-side commands are remembered by id forever, so ids never repeat
/// across runs of the app.
fn command_id() -> Result<String> {
    let mut bytes = [0u8; 8];
    getrandom::fill(&mut bytes).map_err(Error::Random)?;
    Ok(format!(
        "hl-{}",
        bytes.iter().map(|b| format!("{b:02x}")).collect::<String>()
    ))
}

/// A thread, project or request id interpolated into a path or a command:
/// only plain id characters pass.
fn valid_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 256
        && !id.contains("..")
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-' | b'.' | b':'))
}

fn ok(res: &crate::opencode::client::HttpResponse) -> bool {
    (200..300).contains(&res.status)
}

/// One connection to a T3 Code server over SSH.
#[derive(Debug)]
pub struct Core {
    shared: Arc<Shared>,
    events: Receiver<UiEvent>,
    refresh: Sender<()>,
}

#[derive(Debug)]
struct Shared {
    /// Handle on the SSH stream, so a disconnect ends every channel on it.
    closers: Mutex<Vec<UnixStream>>,
    stop: AtomicBool,
    session: String,
    outbox: Outbox,
    exec: Mutex<Option<Exec>>,
    endpoint: Mutex<Option<Endpoint>>,
    focus: Mutex<view::Focus>,
    snapshot: Mutex<view::Snapshot>,
}

impl Shared {
    fn add_closer(&self, stream: &UnixStream) {
        if let Ok(clone) = stream.try_clone() {
            lock(&self.closers).push(clone);
        }
        if self.stop.load(Ordering::Acquire) {
            self.shutdown();
        }
    }

    fn shutdown(&self) {
        for stream in lock(&self.closers).iter() {
            let _ = stream.shutdown(Shutdown::Both);
        }
    }

    fn boot(&self) -> Option<String> {
        lock(&self.endpoint).as_ref().map(Endpoint::boot)
    }

    fn endpoint(&self) -> Result<(Exec, Endpoint)> {
        let exec = lock(&self.exec).clone().ok_or(Error::NotReady)?;
        let ep = lock(&self.endpoint).clone().ok_or(Error::NotReady)?;
        Ok((exec, ep))
    }

    /// Run `call` with the endpoint; a refused session is replaced once.
    fn call<T>(&self, call: impl Fn(&Exec, &Endpoint) -> Result<T>) -> Result<T> {
        let (exec, ep) = self.endpoint()?;
        match call(&exec, &ep) {
            Err(e) if client::is_kind(&e, client::UNAUTHORIZED) => {
                let token = client::issue_token(&exec)?;
                let ep = {
                    let mut held = lock(&self.endpoint);
                    let held = held.as_mut().ok_or(Error::NotReady)?;
                    held.token = token;
                    held.clone()
                };
                call(&exec, &ep)
            }
            other => other,
        }
    }

    fn get(&self, path: &str) -> Result<Value> {
        self.call(|exec, ep| {
            let res = client::request(exec, ep, "GET", path, None)?;
            if res.status == 404 {
                return Ok(Value::Null);
            }
            if res.status >= 500 || !ok(&res) {
                return Err(Error::BadReply);
            }
            res.json()
        })
    }

    fn dispatch(&self, command: &Value) -> Result<Value> {
        self.call(|exec, ep| {
            client::rpc(
                exec,
                ep,
                &next_request_id(),
                "orchestration.dispatchCommand",
                command,
            )
        })
    }

    fn publish_view(&self) {
        let Some(boot) = self.boot() else { return };
        let snapshot = lock(&self.snapshot).clone();
        let rendered = view::render(&boot, &snapshot, &mut lock(&self.focus));
        self.outbox.publish_view(rendered);
    }

    fn refresh_now(&self) -> Result<()> {
        let shell = self.get("/api/orchestration/shell")?;
        if shell.is_null() {
            return Err(client::backend_error(
                client::NOT_RUNNING,
                "T3 Code lost its shell",
            ));
        }
        *lock(&self.snapshot) = view::parse_snapshot(&shell);
        self.publish_view();
        Ok(())
    }

    fn thread(&self, id: &str) -> Option<view::Thread> {
        lock(&self.snapshot)
            .threads
            .iter()
            .find(|t| t.id == id)
            .cloned()
    }

    /// The thread as the server has it right now.
    fn fresh_thread(&self, id: &str) -> Result<Option<view::Thread>> {
        self.refresh_now()?;
        Ok(self.thread(id))
    }

    fn projection(&self, id: &str) -> Result<Value> {
        Ok(self.get(&format!("/api/orchestration/threads/{id}"))?["projection"].clone())
    }
}

impl Core {
    /// Start connecting to T3 Code over SSH. Returns immediately; events
    /// arrive on `events`.
    pub(crate) fn connect(config: Config, prompt: PromptSlot) -> Result<Self> {
        let (outbox, events) = Outbox::channel(
            config.options.surface_size.cols,
            config.options.surface_size.rows,
        );
        let (refresh, refresh_rx) = bounded(8);
        let shared = Arc::new(Shared {
            closers: Mutex::default(),
            stop: AtomicBool::new(false),
            session: config.route.session.clone(),
            outbox,
            exec: Mutex::new(None),
            endpoint: Mutex::new(None),
            focus: Mutex::new(view::Focus::default()),
            snapshot: Mutex::new(view::Snapshot::default()),
        });
        let pump = Arc::clone(&shared);
        thread::Builder::new()
            .name("herdline-t3code".into())
            .spawn(move || run_pump(config, prompt, &pump, &refresh_rx))
            .map_err(Error::Io)?;
        Ok(Self {
            shared,
            events,
            refresh,
        })
    }
}

/// A connected backend for the session facade.
pub(crate) fn connect(config: Config, prompt: PromptSlot) -> Result<Box<dyn Backend>> {
    Ok(Box::new(Core::connect(config, prompt)?))
}

/// The host script that starts `t3 serve` detached from the SSH command and
/// waits until it has published its runtime file; run it under `/bin/sh -c`.
pub fn start_server_command() -> &'static str {
    client::START
}

fn run_pump(config: Config, prompt: PromptSlot, shared: &Arc<Shared>, refresh_rx: &Receiver<()>) {
    let prompt_shared = Arc::clone(shared);
    let prompter = ssh::Prompter::new(prompt, move |request| {
        prompt_shared.outbox.emit(UiEvent::AuthPrompt(request));
    });
    // One SSH session that stays alive while `cat` waits on stdin; discovery
    // and every HTTP/WebSocket channel run over its `Exec`.
    let (stream, exec) =
        match ssh::open_command(config.route, "cat".to_owned(), &shared.stop, Some(prompter)) {
            Ok(b) => b,
            Err(error) => return emit_failure(&shared.outbox, &error),
        };
    shared.add_closer(&stream);
    *lock(&shared.exec) = Some(exec.clone());

    match client::discover(&exec) {
        Ok(ep) => *lock(&shared.endpoint) = Some(ep),
        Err(error) => return emit_failure(&shared.outbox, &error),
    }
    if let Err(error) = shared.refresh_now() {
        return emit_failure(&shared.outbox, &error);
    }
    shared.outbox.emit(UiEvent::Connected {
        server_version: "t3code-0.1".to_owned(),
        backend: "t3code",
        capabilities: view::capabilities(),
    });

    let mut failures = 0u8;
    while !shared.stop.load(Ordering::Acquire) {
        match refresh_rx.recv_timeout(POLL) {
            Ok(()) => {
                thread::sleep(REFRESH_DEBOUNCE);
                while refresh_rx.try_recv().is_ok() {}
            }
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => break,
        }
        if shared.stop.load(Ordering::Acquire) {
            break;
        }
        match shared.refresh_now() {
            Ok(()) => failures = 0,
            Err(error) => {
                failures += 1;
                let fatal = client::is_kind(&error, client::NOT_RUNNING)
                    || matches!(error, Error::SshClosed | Error::Cancelled);
                if fatal || failures >= MAX_TRANSIENT {
                    if !shared.stop.load(Ordering::Acquire) {
                        emit_failure(&shared.outbox, &error);
                    }
                    break;
                }
            }
        }
    }
    *lock(&shared.exec) = None;
    *lock(&shared.endpoint) = None;
}

fn emit_failure(outbox: &Outbox, error: &Error) {
    if let Some(event) = session::connector_refusal(error) {
        return outbox.emit(event);
    }
    match error {
        Error::Cancelled => {}
        Error::Backend(kind, _) => outbox.emit(UiEvent::Disconnected {
            reason: kind.clone(),
        }),
        other => outbox.emit(UiEvent::Disconnected {
            reason: other.to_string(),
        }),
    }
}

impl ChatHost for Core {
    fn session(&self) -> &str {
        &self.shared.session
    }

    fn boot(&self) -> Option<String> {
        self.shared.boot()
    }

    fn exec(&self) -> Option<Exec> {
        lock(&self.shared.exec).clone()
    }

    fn omp_source(&self, _pane: &str) -> Option<Source> {
        None
    }

    fn other_agent(&self, _exec: &Exec, request: ingress::Request) -> Result<String> {
        let thread = request.pane.as_str();
        if !valid_id(thread) {
            return Ok(NoEndpoint::Unusable {
                reason: "bad_thread",
            }
            .json());
        }
        let shared = &self.shared;
        let reply = match request.op {
            ingress::Op::State => match shared.fresh_thread(thread)? {
                Some(t) => {
                    json!({"endpoint": "live", "state": {"idle": t.active_run.is_none(), "queued": []}})
                }
                None => json!({"endpoint": "absent"}),
            },
            ingress::Op::Status => match shared.thread(thread) {
                Some(_) => json!({"endpoint": "live", "capabilities": {
                    "send": true, "steer": true, "queue": true, "abort": true, "dialogs": true, "files": false,
                }}),
                None => json!({"endpoint": "absent"}),
            },
            ingress::Op::Send => {
                if !request.attachments.is_empty() {
                    return Ok(json!({"outcome": "refused", "reason": UNSUPPORTED}).to_string());
                }
                if !valid_id(&request.id) {
                    return Err(Error::InvalidRequest("request id"));
                }
                let reply = self.send(thread, &request)?;
                let _ = self.refresh.try_send(());
                reply
            }
            ingress::Op::Abort => {
                let aborted = match shared.fresh_thread(thread)?.and_then(|t| t.active_run) {
                    Some(run) => shared
                        .dispatch(&client::interrupt(&command_id()?, thread, &run))
                        .is_ok(),
                    None => false,
                };
                let _ = self.refresh.try_send(());
                json!({"endpoint": "live", "aborted": aborted})
            }
            ingress::Op::Dialogs => {
                let projection = shared.projection(thread)?;
                history::dialogs(&projection)
            }
            ingress::Op::DialogSubmit => self.answer(thread, &request, true)?,
            ingress::Op::DialogCancel => self.answer(thread, &request, false)?,
            _ => json!({"endpoint": "live", "unsupported": true}),
        };
        Ok(reply.to_string())
    }

    fn stop(&self, exec: &Exec, request: &ingress::Request) -> String {
        self.other_agent(exec, request.clone()).unwrap_or_else(|_| {
            NoEndpoint::Unusable {
                reason: "t3code_stop_failed",
            }
            .json()
        })
    }
}

impl Core {
    fn send(&self, thread: &str, request: &ingress::Request) -> Result<Value> {
        let Some(t) = self.shared.fresh_thread(thread)? else {
            return Ok(json!({"outcome": "refused", "reason": "host_rejected"}));
        };
        let delivery = match (&t.active_run, request.deliver_as) {
            (None, _) => Delivery::Start,
            (Some(_), Some(ingress::DeliverAs::Queue)) => Delivery::Queue,
            (Some(run), _) => Delivery::Steer(run.clone()),
        };
        // The send's own id makes a resent request the same command.
        let command = client::message(
            &format!("hl-send-{}", request.id),
            thread,
            &format!("hl-{}", request.id),
            &request.text,
            &delivery,
        );
        Ok(match self.shared.dispatch(&command) {
            Ok(_) => json!({"outcome": "accepted", "endpoint": "live"}),
            Err(e) if client::is_kind(&e, client::REJECTED) => {
                json!({"outcome": "refused", "reason": "host_rejected"})
            }
            // The command may have landed: only the transcript knows.
            Err(_) => json!({"outcome": "uncertain", "endpoint": "live"}),
        })
    }

    fn answer(&self, thread: &str, request: &ingress::Request, submit: bool) -> Result<Value> {
        let id = request.dialog_id.as_deref().unwrap_or_default();
        let reply = |result: &str| json!({"endpoint": "live", "dialogId": id, "result": result});
        if !valid_id(id) {
            return Ok(reply("invalid"));
        }
        let projection = self.shared.projection(thread)?;
        let command = match history::reply(&projection, id, request.answer.as_ref(), submit) {
            history::Reply::Invalid => return Ok(reply("invalid")),
            history::Reply::NotOpen => return Ok(reply("not_open")),
            history::Reply::Dismiss => client::dismiss(&command_id()?, thread, id),
            history::Reply::Respond(fields) => client::respond(&command_id()?, thread, id, fields),
        };
        let done = if submit { "submitted" } else { "cancelled" };
        let result = match self.shared.dispatch(&command) {
            Ok(_) => done,
            Err(e) if client::is_kind(&e, client::REJECTED) => "invalid",
            Err(_) => "doubt",
        };
        let _ = self.refresh.try_send(());
        Ok(reply(result))
    }
}

impl Backend for Core {
    fn outbox(&self) -> &Outbox {
        &self.shared.outbox
    }

    fn events(&self) -> &Receiver<UiEvent> {
        &self.events
    }

    fn shown_boot(&self) -> Option<String> {
        self.shared.boot()
    }

    fn input(&self, _pane: Option<&str>, _events: Vec<ClientPaneInputEvent>) -> Result<()> {
        Err(Error::UnknownMethod(UNSUPPORTED.to_owned()))
    }

    fn instance_now(&self, pane: &str) -> Result<Option<Identity>> {
        if self.shared.thread(pane).is_none() {
            return Ok(None);
        }
        let pid = lock(&self.shared.endpoint).as_ref().map(|ep| ep.pid);
        Ok(Some(Identity {
            pane_id: pane.to_owned(),
            terminal_id: pane.to_owned(),
            pid,
            path: pane.to_owned(),
            // The default provider behind T3 Code; Chat routes it to the server.
            agent: Agent::Codex,
            source: "t3code:server".to_owned(),
            kind: "id".to_owned(),
            start: None,
        }))
    }

    fn transcript_source(&self, _pane: &str, _expect: Option<&Identity>) -> Result<Option<Source>> {
        Ok(None)
    }

    fn transcript(&self, request: &str) -> Result<String> {
        let req: transcript::Request = serde_json::from_str(request)?;
        if !valid_id(&req.pane) {
            return Err(Error::BadReply);
        }
        let body = self.shared.get(&format!(
            "/api/orchestration/threads/{}/transcript",
            req.pane
        ))?;
        if body.is_null() {
            return Err(Error::PaneGone);
        }
        let identity = self.instance_now(&req.pane)?;
        Ok(history::page(&history::items(&body), req.read, identity).to_string())
    }

    fn composer_check(&self, pane: &str, _viewport: Option<&str>) -> Result<String> {
        let item = self.shared.thread(pane);
        let status = item.as_ref().map(|t| match t.status {
            "working" | "running" | "busy" => "working",
            "blocked" | "waiting" => "blocked",
            "error" => "error",
            _ => "idle",
        });
        let check = crate::composer::endpoint_check(
            self.shared.boot(),
            item.is_some(),
            item.as_ref().map(|_| "codex".to_owned()),
            status,
        );
        Ok(serde_json::to_string(&check)?)
    }

    fn composer_deliver(&self, _request: &str) -> Result<String> {
        Ok(delivery::refused(Refusal::UnsupportedProgram))
    }

    fn composer_steer(&self, _request: &str) -> Result<String> {
        Ok(delivery::refused(Refusal::UnsupportedProgram))
    }

    fn composer_steer_enter(
        &self,
        _target: &str,
        _receipt: &str,
        _viewport: Option<&str>,
    ) -> Result<String> {
        Ok(delivery::refused(Refusal::UnsupportedProgram))
    }

    fn touch(&self, _pane: &str, _kind: Touch, _column: u16, _row: u16, _lines: u16) -> Result<()> {
        Ok(())
    }

    fn resize(&self, _options: ConnectOptions) -> Result<()> {
        Ok(())
    }

    fn request(&self, method: &str, params: Value) -> Result<String> {
        let id = next_request_id();
        if method == "pane.focus" {
            if let Some(pane) = params.get("pane_id").and_then(Value::as_str) {
                lock(&self.shared.focus).pane = Some(pane.to_owned());
                self.shared.publish_view();
            }
            self.shared.outbox.emit(UiEvent::Response {
                request_id: id.clone(),
                response: json!({"ok": true}),
            });
            return Ok(id);
        }
        if !matches!(method, "tab.create" | "tab.close" | "tab.rename") {
            self.shared.outbox.emit(UiEvent::Rejected {
                request_id: Some(id.clone()),
                reason: UNSUPPORTED.to_owned(),
            });
            return Ok(id);
        }
        // HTTP and RPC over SSH may take seconds: never on the caller's thread.
        let shared = Arc::clone(&self.shared);
        let refresh = self.refresh.clone();
        let method = method.to_owned();
        let request_id = id.clone();
        thread::Builder::new()
            .name("herdline-t3code-req".into())
            .spawn(move || {
                let event = match tab_request(&shared, &method, &params) {
                    Ok(response) => {
                        let _ = refresh.try_send(());
                        UiEvent::Response {
                            request_id,
                            response,
                        }
                    }
                    Err(reason) => UiEvent::Rejected {
                        request_id: Some(request_id),
                        reason,
                    },
                };
                shared.outbox.emit(event);
            })
            .map_err(Error::Io)?;
        Ok(id)
    }

    fn agent_launchers(&self) -> Result<String> {
        Ok("[]".to_owned())
    }

    fn start_agent(&self, _request: &str) -> Result<String> {
        Ok(json!({"outcome": "refused", "reason": UNSUPPORTED}).to_string())
    }

    fn restart_agent(&self, _pane: &str) -> Result<String> {
        Ok(json!({"outcome": "refused", "reason": UNSUPPORTED}).to_string())
    }

    fn set_theme(&self, _theme: Theme) {}

    fn check_liveness(&self) {
        let _ = self.refresh.try_send(());
    }

    fn close(&self) {
        self.shared.stop.store(true, Ordering::Release);
        self.shared.shutdown();
        // Wake the pump out of its wait so it sees `stop`.
        let _ = self.refresh.try_send(());
    }
}

impl Drop for Core {
    fn drop(&mut self) {
        self.disconnect();
    }
}

/// The model a new thread in `project` starts with: the project's default,
/// else the newest thread's, with that thread's runtime mode.
fn new_thread_defaults(snapshot: &view::Snapshot, project: &str) -> Option<(Value, String)> {
    let mode = |t: &view::Thread| {
        t.runtime_mode
            .clone()
            .unwrap_or_else(|| "approval-required".to_owned())
    };
    let own = snapshot
        .threads
        .iter()
        .find(|t| t.project == project && t.model.is_object());
    let default = snapshot
        .projects
        .iter()
        .find(|p| p.id == project)?
        .default_model
        .clone();
    let any = || snapshot.threads.iter().find(|t| t.model.is_object());
    match (default, own.or_else(any)) {
        (Some(model), t) => Some((
            model,
            t.map_or_else(|| "approval-required".to_owned(), mode),
        )),
        (None, Some(t)) => Some((t.model.clone(), mode(t))),
        (None, None) => None,
    }
}

/// Run one tab request against the server; the error is the reason text.
fn tab_request(
    shared: &Shared,
    method: &str,
    params: &Value,
) -> std::result::Result<Value, String> {
    let fail = |e: Error| match e {
        Error::Backend(kind, message) if kind == client::REJECTED => message,
        other => other.to_string(),
    };
    let tab = || {
        params
            .get("tab_id")
            .and_then(Value::as_str)
            .filter(|t| valid_id(t))
            .ok_or_else(|| "bad_tab".to_owned())
    };
    match method {
        "tab.create" => {
            let workspace = params
                .get("workspace_id")
                .and_then(Value::as_str)
                .map(view::project_of)
                .filter(|p| valid_id(p))
                .ok_or_else(|| "bad_workspace".to_owned())?;
            let (model, mode) = new_thread_defaults(&lock(&shared.snapshot), workspace)
                .ok_or_else(|| NO_MODEL.to_owned())?;
            let title = params
                .get("label")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|t| !t.is_empty())
                .unwrap_or("New thread");
            let mut raw = [0u8; 16];
            getrandom::fill(&mut raw).map_err(|e| Error::Random(e).to_string())?;
            let id = format!(
                "hl-{}",
                raw.iter().map(|b| format!("{b:02x}")).collect::<String>()
            );
            let command = client::create_thread(
                &command_id().map_err(fail)?,
                &id,
                workspace,
                title,
                &model,
                &mode,
            );
            shared.dispatch(&command).map_err(fail)?;
            // The new tab must be in the view before the UI looks for it.
            shared.refresh_now().map_err(fail)?;
            Ok(json!({"result": {
                "tab": {"tab_id": id},
                "root_pane": {"pane_id": id, "terminal_id": id},
            }}))
        }
        "tab.close" => {
            shared
                .dispatch(&client::archive(&command_id().map_err(fail)?, tab()?))
                .map_err(fail)?;
            Ok(json!({"ok": true}))
        }
        _ => {
            let title = params
                .get("label")
                .or_else(|| params.get("title"))
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|t| !t.is_empty())
                .ok_or_else(|| "bad_label".to_owned())?;
            shared
                .dispatch(&client::rename(&command_id().map_err(fail)?, tab()?, title))
                .map_err(fail)?;
            Ok(json!({"ok": true}))
        }
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    fn snapshot() -> view::Snapshot {
        view::parse_snapshot(&json!({
            "snapshotSequence": 1,
            "projects": [
                {"id": "p1", "title": "a", "workspaceRoot": "/a", "archivedAt": null, "defaultModelSelection": null},
                {"id": "p2", "title": "b", "workspaceRoot": "/b", "archivedAt": null, "defaultModelSelection": {"instanceId": "claude", "model": "opus"}},
                {"id": "p3", "title": "c", "workspaceRoot": "/c", "archivedAt": null, "defaultModelSelection": null},
            ],
            "threads": [{
                "id": "t1", "projectId": "p1", "title": "x", "updatedAt": "2026-12-16T09:00:00.000Z",
                "archivedAt": null, "deletedAt": null, "status": "idle",
                "modelSelection": {"instanceId": "codex", "model": "gpt-5.5"}, "runtimeMode": "full-access",
            }],
        }))
    }

    #[test]
    fn new_threads_take_the_projects_model_else_a_siblings() {
        let s = snapshot();
        let (model, mode) = new_thread_defaults(&s, "p1").unwrap();
        assert_eq!(
            (model["model"].as_str(), mode.as_str()),
            (Some("gpt-5.5"), "full-access")
        );
        let (model, mode) = new_thread_defaults(&s, "p2").unwrap();
        assert_eq!(model["model"], "opus");
        assert_eq!(mode, "full-access");
        // An empty project borrows the newest thread's model.
        assert_eq!(new_thread_defaults(&s, "p3").unwrap().0["model"], "gpt-5.5");
        assert!(new_thread_defaults(&s, "missing").is_none());
        assert!(new_thread_defaults(&view::Snapshot::default(), "p1").is_none());
    }

    #[test]
    fn ids_interpolated_into_paths_are_plain() {
        assert!(valid_id("th-11"));
        assert!(valid_id("thread:import:abc_1.2"));
        assert!(!valid_id(""));
        assert!(!valid_id("../x"));
        assert!(!valid_id("a/b"));
        assert!(!valid_id("a b"));
        assert!(!valid_id("a?b"));
    }

    #[test]
    fn command_ids_never_repeat() {
        let a = command_id().unwrap();
        assert_ne!(a, command_id().unwrap());
        assert!(a.starts_with("hl-") && valid_id(&a));
    }

    #[test]
    fn server_start_runs_t3_serve_detached() {
        let script = start_server_command();
        assert!(script.contains("serve --no-browser"));
        assert!(script.contains("setsid"));
    }
}
