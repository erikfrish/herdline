//! The `opencode` backend: talks directly to an OpenCode v2 server
//! (`opencode serve --service`) over the route's SSH session using
//! [`Exec::connect`] (HTTP/1.1 + SSE), without needing Herdr, herdr-core, or
//! Tern. Each top-level OpenCode session is one Chat-only tab and pane.

pub(crate) mod client;
mod control;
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
    transcript::{self, Block, Entry, Identity, Kind, Usage},
    util::lock,
};
use crossbeam_channel::{Receiver, Sender, bounded};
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
/// Consecutive transient refresh failures tolerated before disconnecting.
const MAX_TRANSIENT: u8 = 3;
/// Messages one transcript page returns.
const PAGE: usize = 100;
/// Messages fetched per read (OpenCode v2 caps `limit` at 200).
const FETCH: usize = 200;

static NEXT_REQUEST: AtomicU64 = AtomicU64::new(1);

fn next_request_id() -> String {
    format!("oc-r{}", NEXT_REQUEST.fetch_add(1, Ordering::Relaxed))
}

/// A session or tab id is interpolated into an HTTP path: only plain id
/// characters pass, never separators, whitespace, control bytes or `..`.
fn valid_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 128
        && !id.contains("..")
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-' | b'.'))
}

/// One connection to an OpenCode v2 server over SSH.
#[derive(Debug)]
pub struct Core {
    shared: Arc<Shared>,
    events: Receiver<UiEvent>,
    refresh: Sender<()>,
    stop: Arc<AtomicBool>,
}

#[derive(Debug)]
struct Shared {
    /// Handles on the SSH stream and SSE socket, so a disconnect ends both.
    closers: Mutex<Vec<UnixStream>>,
    stop: Arc<AtomicBool>,
    session: String,
    outbox: Outbox,
    exec: Mutex<Option<Exec>>,
    endpoint: Mutex<Option<client::Endpoint>>,
    focus: Mutex<view::Focus>,
    sessions: Mutex<Vec<view::SessionItem>>,
    archived: Mutex<Vec<view::SessionItem>>,
    projects_by_id: Mutex<std::collections::BTreeMap<String, view::ProjectMeta>>,
    projects_by_dir: Mutex<std::collections::BTreeMap<String, view::ProjectMeta>>,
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
        lock(&self.endpoint).as_ref().map(client::Endpoint::boot)
    }

    fn endpoint(&self) -> Result<(Exec, client::Endpoint)> {
        let exec = lock(&self.exec).clone().ok_or(Error::NotReady)?;
        let ep = lock(&self.endpoint).clone().ok_or(Error::NotReady)?;
        Ok((exec, ep))
    }

    fn publish_view(&self) {
        let Some(boot) = self.boot() else { return };
        let sessions = lock(&self.sessions).clone();
        let archived = lock(&self.archived).clone();
        let by_id = lock(&self.projects_by_id).clone();
        let by_dir = lock(&self.projects_by_dir).clone();
        let mut focus = lock(&self.focus);
        let rendered = view::render(&boot, &sessions, &archived, &by_id, &by_dir, &mut focus);
        drop(focus);
        self.outbox.publish_view(rendered);
    }

    fn refresh_now(&self) -> Result<()> {
        let (exec, ep) = self.endpoint()?;
        let sessions_res = client::request(
            &exec,
            &ep,
            "GET",
            "/api/session?archived=false&limit=60",
            None,
        )?;
        if sessions_res.status >= 500 {
            return Err(Error::BadReply);
        }
        if !(200..300).contains(&sessions_res.status) {
            return Err(Error::OpenCodeNotRunning);
        }
        let active_res = client::request(&exec, &ep, "GET", "/api/session/active", None)?;
        let active_json = if (200..300).contains(&active_res.status) {
            active_res.json().unwrap_or_else(|_| json!({}))
        } else {
            json!({})
        };
        if let Ok(proj_res) = client::request(&exec, &ep, "GET", "/api/project", None)
            && (200..300).contains(&proj_res.status)
            && let Ok(proj_json) = proj_res.json()
        {
            let (by_id, by_dir) = view::parse_projects(&proj_json);
            *lock(&self.projects_by_id) = by_id;
            *lock(&self.projects_by_dir) = by_dir;
        }
        let sessions_json = sessions_res.json()?;
        let blocked = pending_blocked_sessions(&exec, &ep, &sessions_json, &active_json);
        let parsed = view::parse_sessions(&sessions_json, &active_json, &blocked);
        *lock(&self.sessions) = parsed;
        // Best-effort: archived sessions never fail the refresh.
        let mut archived = client::request(
            &exec,
            &ep,
            "GET",
            "/api/session?archived=true&limit=50",
            None,
        )
        .ok()
        .filter(|r| (200..300).contains(&r.status))
        .and_then(|r| r.json().ok())
        .map(|j| view::parse_sessions(&j, &json!({}), &std::collections::HashSet::new()))
        .unwrap_or_default();
        for s in &mut archived {
            s.archived = true;
        }
        *lock(&self.archived) = archived;
        self.publish_view();
        Ok(())
    }
}

impl Core {
    /// Start connecting to OpenCode over SSH. Returns immediately; events
    /// arrive on `events`.
    pub(crate) fn connect(config: Config, prompt: PromptSlot) -> Result<Self> {
        let (outbox, events_rx) = Outbox::channel(
            config.options.surface_size.cols,
            config.options.surface_size.rows,
        );
        let (refresh_tx, refresh_rx) = bounded(8);
        let stop = Arc::new(AtomicBool::new(false));
        let shared = Arc::new(Shared {
            closers: Mutex::default(),
            stop: Arc::clone(&stop),
            session: config.route.session.clone(),
            outbox,
            exec: Mutex::new(None),
            endpoint: Mutex::new(None),
            focus: Mutex::new(view::Focus::default()),
            sessions: Mutex::new(Vec::new()),
            archived: Mutex::default(),
            projects_by_id: Mutex::default(),
            projects_by_dir: Mutex::default(),
        });

        let pump_shared = Arc::clone(&shared);
        let pump_stop = Arc::clone(&stop);
        let pump_refresh = refresh_tx.clone();
        thread::Builder::new()
            .name("herdline-opencode".into())
            .spawn(move || {
                run_pump(
                    config,
                    prompt,
                    pump_shared,
                    pump_stop,
                    refresh_rx,
                    pump_refresh,
                );
            })
            .map_err(Error::Io)?;

        Ok(Self {
            shared,
            events: events_rx,
            refresh: refresh_tx,
            stop,
        })
    }
}

fn run_pump(
    config: Config,
    prompt: PromptSlot,
    shared: Arc<Shared>,
    stop: Arc<AtomicBool>,
    refresh_rx: Receiver<()>,
    refresh_tx: Sender<()>,
) {
    let prompt_shared = Arc::clone(&shared);
    let prompter = ssh::Prompter::new(prompt, move |request| {
        prompt_shared.outbox.emit(UiEvent::AuthPrompt(request));
    });

    // Open one SSH session that stays alive while `cat` waits on stdin; all
    // discovery, HTTP, and SSE channels run over its `Exec`.
    let (_stream, exec) =
        match ssh::open_command(config.route, "cat".to_owned(), &stop, Some(prompter)) {
            Ok(b) => b,
            Err(error) => {
                emit_failure(&shared.outbox, &error);
                return;
            }
        };
    shared.add_closer(&_stream);
    *lock(&shared.exec) = Some(exec.clone());

    let endpoint = match client::discover(&exec) {
        Ok(ep) => ep,
        Err(error) => {
            emit_failure(&shared.outbox, &error);
            return;
        }
    };
    *lock(&shared.endpoint) = Some(endpoint.clone());

    if let Err(error) = shared.refresh_now() {
        emit_failure(&shared.outbox, &error);
        return;
    }

    shared.outbox.emit(UiEvent::Connected {
        server_version: "opencode-v2".to_owned(),
        backend: "opencode",
        capabilities: view::capabilities(),
    });

    // Spawn SSE reader thread that nudges `refresh_tx` on any server event.
    let sse_stop = Arc::clone(&stop);
    let sse_exec = exec.clone();
    let sse_ep = endpoint.clone();
    let sse_tx = refresh_tx;
    let sse_shared = Arc::clone(&shared);
    let _ = thread::Builder::new()
        .name("herdline-opencode-sse".into())
        .spawn(move || {
            if let Ok(mut reader) = client::open_sse(&sse_exec, &sse_ep) {
                sse_shared.add_closer(reader.get_ref());
                while !sse_stop.load(Ordering::Relaxed) {
                    match client::next_sse_data(&mut reader) {
                        Ok(Some(_)) => {
                            let _ = sse_tx.try_send(());
                        }
                        Ok(None) | Err(_) => break,
                    }
                }
            }
        });

    let mut failures = 0u8;
    while !stop.load(Ordering::Relaxed) {
        match refresh_rx.recv_timeout(Duration::from_secs(15)) {
            Ok(()) => {
                thread::sleep(REFRESH_DEBOUNCE);
                while refresh_rx.try_recv().is_ok() {}
            }
            Err(crossbeam_channel::RecvTimeoutError::Timeout) => {}
            Err(crossbeam_channel::RecvTimeoutError::Disconnected) => break,
        }
        if stop.load(Ordering::Relaxed) {
            break;
        }
        match shared.refresh_now() {
            Ok(()) => failures = 0,
            Err(error) => {
                failures += 1;
                let fatal = matches!(
                    error,
                    Error::OpenCodeNotRunning | Error::SshClosed | Error::Cancelled
                );
                if fatal || failures >= MAX_TRANSIENT {
                    if !stop.load(Ordering::Relaxed) {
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
        outbox.emit(event);
        return;
    }
    match error {
        Error::OpenCodeMissing => outbox.emit(UiEvent::OpenCodeMissing),
        Error::OpenCodeNotRunning => outbox.emit(UiEvent::Disconnected {
            reason: "opencode_not_running".to_owned(),
        }),
        Error::Cancelled => {}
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

    fn other_agent(&self, exec: &Exec, request: ingress::Request) -> Result<String> {
        let ep = lock(&self.shared.endpoint).clone().ok_or(Error::NotReady)?;
        let sid = &request.pane;
        if !valid_id(sid) {
            return Ok(NoEndpoint::Unusable {
                reason: "bad_session",
            }
            .json());
        }
        let result = match request.op {
            ingress::Op::State => {
                let res = client::request(exec, &ep, "GET", &format!("/api/session/{sid}"), None)?;
                if (200..300).contains(&res.status) {
                    let active = client::request(exec, &ep, "GET", "/api/session/active", None)?;
                    let active = active.json().unwrap_or_else(|_| json!({}));
                    let inbox = client::request(
                        exec,
                        &ep,
                        "GET",
                        &format!("/api/session/{sid}/inbox"),
                        None,
                    )
                    .ok()
                    .filter(|r| (200..300).contains(&r.status))
                    .and_then(|r| r.json().ok())
                    .unwrap_or_else(|| json!([]));
                    let jobs = client::request(
                        exec,
                        &ep,
                        "GET",
                        &format!("/api/experimental/job?sessionID={sid}&status=running"),
                        None,
                    )
                    .ok()
                    .filter(|r| (200..300).contains(&r.status))
                    .and_then(|r| r.json().ok())
                    .unwrap_or_else(|| json!([]));
                    json!({"endpoint": "live", "state": session_state(&active, &inbox, &jobs, sid)})
                } else {
                    json!({"endpoint": "absent"})
                }
            }
            ingress::Op::Status => status_of(exec, &ep, sid, &request.id)?,
            ingress::Op::Send => {
                if let Err(reason) = crate::attach::admit(
                    &request.attachments,
                    crate::attach::Bound {
                        node: &request.node,
                        session: &request.session,
                        boot: &request.boot,
                        pane: &request.pane,
                        instance: Some(&request.instance),
                    },
                ) {
                    return Ok(json!({"outcome": "refused", "reason": reason}).to_string());
                }
                let mut body = json!({
                    "id": inbox_id_for(&request.id),
                    "text": request.text,
                });
                if !request.attachments.is_empty() {
                    let files: Vec<Value> = request
                        .attachments
                        .iter()
                        .map(|a| {
                            json!({
                                "uri": format!("file://{}", a.path),
                                "name": a.name,
                            })
                        })
                        .collect();
                    body["files"] = Value::Array(files);
                }
                match request.deliver_as {
                    Some(ingress::DeliverAs::Steer) => body["delivery"] = json!("steer"),
                    Some(ingress::DeliverAs::Queue) => body["delivery"] = json!("queue"),
                    Some(ingress::DeliverAs::Auto) | None => {}
                }
                let res = client::request(
                    exec,
                    &ep,
                    "POST",
                    &format!("/api/session/{sid}/prompt"),
                    Some(&body),
                )?;
                let _ = self.refresh.try_send(());
                if (200..300).contains(&res.status) {
                    json!({"outcome": "accepted", "endpoint": "live"})
                } else {
                    json!({"outcome": "refused", "reason": "host_rejected"})
                }
            }
            ingress::Op::Abort => {
                let res = client::request(
                    exec,
                    &ep,
                    "POST",
                    &format!("/api/session/{sid}/interrupt"),
                    Some(&json!({})),
                )?;
                let _ = self.refresh.try_send(());
                let aborted = (200..300).contains(&res.status)
                    && res
                        .json()
                        .ok()
                        .and_then(|v| v["interrupted"].as_bool())
                        .unwrap_or(true);
                json!({"endpoint": "live", "aborted": aborted})
            }
            ingress::Op::Dialogs => dialogs(exec, &ep, sid)?,
            ingress::Op::DialogSubmit => dialog_answer(exec, &ep, sid, &request, true)?,
            ingress::Op::DialogCancel => dialog_answer(exec, &ep, sid, &request, false)?,
            ingress::Op::Withdraw => withdraw_inbox(exec, &ep, sid, &request)?,
            ingress::Op::Promote => promote_inbox(exec, &ep, sid, &request)?,
            ingress::Op::Children => children(exec, &ep, sid)?,
        };
        Ok(result.to_string())
    }

    fn stop(&self, exec: &Exec, request: &ingress::Request) -> String {
        self.other_agent(exec, request.clone()).unwrap_or_else(|_| {
            NoEndpoint::Unusable {
                reason: "opencode_stop_failed",
            }
            .json()
        })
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
        let sessions = lock(&self.shared.sessions);
        let Some(item) = sessions.iter().find(|s| s.id == pane) else {
            return Ok(None);
        };
        let pid = lock(&self.shared.endpoint).as_ref().map(|ep| ep.pid);
        Ok(Some(Identity {
            pane_id: item.id.clone(),
            terminal_id: item.id.clone(),
            pid,
            path: item.id.clone(),
            agent: Agent::OpenCode,
            source: "opencode:server".to_owned(),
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
        let (exec, ep) = self.shared.endpoint()?;
        let revert_id = client::request(
            &exec,
            &ep,
            "GET",
            &format!("/api/session/{}", req.pane),
            None,
        )
        .ok()
        .filter(|r| (200..300).contains(&r.status))
        .and_then(|r| r.json().ok())
        .and_then(|v| v["data"]["revert"]["messageID"].as_str().map(str::to_owned))
        .filter(|s| !s.is_empty());
        let res = client::request(
            &exec,
            &ep,
            "GET",
            &format!("/api/session/{}/message?limit={FETCH}", req.pane),
            None,
        )?;
        if !(200..300).contains(&res.status) {
            return Err(Error::BadReply);
        }
        let body = res.json()?;
        let mut rows: Vec<Value> = body
            .get("data")
            .and_then(Value::as_array)
            .or_else(|| body.as_array())
            .cloned()
            .unwrap_or_default();
        // OpenCode v2 returns messages newest-first; normalize to oldest-first.
        if rows.len() >= 2 {
            let first_t = row_created_ms(&rows[0]);
            let last_t = row_created_ms(&rows[rows.len() - 1]);
            if first_t > last_t {
                rows.reverse();
            }
        }
        if let Some(boundary) = revert_id.as_deref() {
            trim_reverted(&mut rows, boundary);
        }
        let identity = self.instance_now(&req.pane)?;
        Ok(page(&rows, req.read, identity).to_string())
    }

    /// What tells a read that there is more: the server's own event stream
    /// (`GET /api/event`), followed on the host by a script that prints a line
    /// as it opens and one for each event naming the session. OpenCode keeps
    /// its history in the server, so there is no session file to watch.
    fn watch_path(&self, pane: &str, _expect: &Identity) -> Result<Option<crate::watch::Target>> {
        if !valid_id(pane) {
            return Err(Error::NoTranscript);
        }
        let ep = lock(&self.shared.endpoint).clone().ok_or(Error::NotReady)?;
        Ok(Some(crate::watch::Target::Script(events_script(
            ep.pid, pane,
        ))))
    }

    /// Model, effort and context controls straight over the server's HTTP
    /// API; see [`control`].
    fn omp_control(&self, request: &str) -> Result<String> {
        let request: ingress::Control = serde_json::from_str(request)?;
        if request.session != self.shared.session
            || self.shared.boot().as_deref() != Some(request.boot.as_str())
        {
            return Ok(ingress::control_failed("boot_changed"));
        }
        let Ok((exec, ep)) = self.shared.endpoint() else {
            return Ok(ingress::control_failed("not_connected"));
        };
        if request.instance.agent != Agent::OpenCode {
            return Ok(ingress::control_failed("unsupported"));
        }
        if request.instance.pane_id != request.pane {
            return Ok(ingress::control_failed("instance_changed"));
        }
        fn name(v: &Option<String>) -> Option<&str> {
            v.as_deref()
                .filter(|v| !v.is_empty() && v.len() <= 256 && !v.contains(char::is_control))
        }
        let reply = control::run(
            &exec,
            &ep,
            &request.pane,
            request.op,
            name(&request.provider),
            name(&request.model),
            name(&request.level),
            name(&request.name),
            request
                .args
                .as_deref()
                .filter(|v| v.len() <= 8192 && !v.contains(char::is_control)),
            name(&request.entry),
        );
        Ok(reply.to_string())
    }

    fn composer_check(&self, pane: &str, _viewport: Option<&str>) -> Result<String> {
        let sessions = lock(&self.shared.sessions);
        let item = sessions.iter().find(|s| s.id == pane);
        let status = item.map(|s| match s.status.as_str() {
            "working" | "running" | "busy" => "working",
            "blocked" | "waiting" => "blocked",
            "error" => "error",
            _ => "idle",
        });
        let check = crate::composer::endpoint_check(
            self.shared.boot(),
            item.is_some(),
            item.map(|_| "opencode".to_owned()),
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
        if !matches!(
            method,
            "tab.create"
                | "tab.close"
                | "tab.rename"
                | "tab.unarchive"
                | "tab.fork"
                | "tab.delete"
                | "workspace.rename"
                | "workspace.color"
        ) {
            self.shared.outbox.emit(UiEvent::Rejected {
                request_id: Some(id.clone()),
                reason: UNSUPPORTED.to_owned(),
            });
            return Ok(id);
        }
        // HTTP over SSH may take seconds: never on the caller's thread.
        let shared = Arc::clone(&self.shared);
        let refresh = self.refresh.clone();
        let method = method.to_owned();
        let request_id = id.clone();
        thread::Builder::new()
            .name("herdline-opencode-req".into())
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
        self.stop.store(true, Ordering::Release);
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

/// The host script behind [`Backend::watch_path`]: follows the OpenCode
/// server `pid`'s event stream and prints a line as it opens and one for each
/// event that names session `sid`. It reads the server's credentials from the
/// service file itself, so no password rides on a command line.
fn events_script(pid: u32, sid: &str) -> String {
    const PY: &str = r#"import glob, json, os, stat, sys, urllib.parse, urllib.request
pid, sid = int(sys.argv[1]), json.dumps(sys.argv[2]).encode()
for path in glob.glob(os.path.expanduser("~/.local/state/opencode/service*.json")):
    try:
        st = os.lstat(path)
        if st.st_uid != os.getuid() or not stat.S_ISREG(st.st_mode) or (st.st_mode & 0o077) != 0:
            continue
        with open(path, encoding="utf-8") as f:
            info = json.load(f)
        if int(info.get("pid") or 0) != pid:
            continue
        url = str(info.get("url") or "")
        parsed = urllib.parse.urlparse(url)
        if parsed.scheme != "http" or parsed.hostname not in ("127.0.0.1", "localhost", "::1"):
            continue
    except Exception:
        continue
    break
else:
    sys.exit(1)
headers = {"Accept": "text/event-stream"}
if isinstance(info.get("password"), str) and info["password"]:
    import base64
    headers["Authorization"] = "Basic " + base64.b64encode(("opencode:" + info["password"]).encode()).decode()
class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect)
with opener.open(urllib.request.Request(url.rstrip("/") + "/api/event", headers=headers)) as stream:
    sys.stdout.write("c\n")
    sys.stdout.flush()
    for line in stream:
        if len(line) > (8 << 20):
            break
        if line.startswith(b"data:") and sid in line:
            sys.stdout.write("c\n")
            sys.stdout.flush()
"#;
    format!(
        "exec python3 -u -c {} {pid} {}",
        herdr_client::shell_quote(PY),
        herdr_client::shell_quote(sid)
    )
}

/// Whether `sid` is working (any `/api/session/active` entry) or idle, plus
/// pending queued/steering messages from `/api/session/{sid}/inbox` and
/// running background jobs from `/api/experimental/job`.
fn session_state(active: &Value, inbox: &Value, jobs_json: &Value, sid: &str) -> Value {
    let map = active
        .get("data")
        .and_then(Value::as_object)
        .or_else(|| active.as_object());
    let entries = inbox
        .get("data")
        .and_then(Value::as_array)
        .or_else(|| inbox.as_array());
    let mut queued = Vec::new();
    if let Some(items) = entries {
        for entry in items {
            if entry.get("sessionID").and_then(Value::as_str) != Some(sid)
                || entry.get("type").and_then(Value::as_str) != Some("user")
            {
                continue;
            }
            let queue = match entry.get("delivery").and_then(Value::as_str) {
                Some("steer") => "steering",
                Some("queue") => "followUp",
                _ => continue,
            };
            let Some(payload) = entry.get("payload").and_then(Value::as_object) else {
                continue;
            };
            let req_id = entry
                .get("id")
                .and_then(Value::as_str)
                .map(|id| id.strip_prefix("msg_").unwrap_or(id));
            let text = payload
                .get("text")
                .and_then(Value::as_str)
                .unwrap_or_default();
            queued.push(json!({
                "requestId": req_id,
                "text": clip(text, 200),
                "queue": queue,
            }));
            if queued.len() >= 20 {
                break;
            }
        }
    }
    let job_entries = jobs_json
        .get("data")
        .and_then(Value::as_array)
        .or_else(|| jobs_json.as_array());
    let mut jobs = Vec::new();
    if let Some(items) = job_entries {
        for j in items {
            if j.get("sessionID").and_then(Value::as_str) != Some(sid) {
                continue;
            }
            let id = str_of(&j["id"]);
            let kind = str_of(&j["kind"]);
            let status = str_of(&j["status"]);
            let Some(start) = j.pointer("/time/created").and_then(Value::as_u64) else {
                continue;
            };
            if id.is_empty() || kind.is_empty() || status != "running" {
                continue;
            }
            let label = match str_of(&j["title"]) {
                "" => match kind {
                    "shell" => str_of(&j["command"]),
                    "subagent" => str_of(&j["description"]),
                    _ => kind,
                },
                t => t,
            };
            let caption = match kind {
                "shell" => Some(str_of(&j["command"])),
                "subagent" => Some(str_of(&j["agent"])),
                _ => j.pointer("/progress/message").and_then(Value::as_str),
            }
            .filter(|s| !s.is_empty() && *s != label);
            let mut item = json!({
                "id": id,
                "type": kind,
                "status": "running",
                "label": clip(label, 120),
                "startTime": start,
            });
            if let Some(c) = caption {
                item["caption"] = json!(clip(c, 160));
            }
            jobs.push(item);
            if jobs.len() >= 32 {
                break;
            }
        }
    }
    json!({"idle": map.is_none_or(|m| !m.contains_key(sid)), "queued": queued, "jobs": jobs})
}

fn inbox_id_for(request_id: &str) -> Option<String> {
    if request_id.is_empty() || !valid_id(request_id) {
        return None;
    }
    Some(if request_id.starts_with("msg_") {
        request_id.to_owned()
    } else {
        format!("msg_{request_id}")
    })
}

/// Checks whether a sent prompt (`request_id`) reached the session inbox or history.
fn status_of(exec: &Exec, ep: &client::Endpoint, sid: &str, request_id: &str) -> Result<Value> {
    let Some(iid) = inbox_id_for(request_id) else {
        return Ok(json!({"endpoint": "live", "outcome": "refused", "reason": "bad_request"}));
    };
    let inbox = client::request(exec, ep, "GET", &format!("/api/session/{sid}/inbox"), None)?;
    if inbox.status == 404 {
        return Ok(json!({"endpoint": "absent"}));
    }
    if ok(&inbox)
        && inbox
            .json()
            .ok()
            .and_then(|v| v["data"].as_array().cloned())
            .is_some_and(|a| a.iter().any(|e| e["id"].as_str() == Some(iid.as_str())))
    {
        return Ok(json!({"endpoint": "live", "outcome": "accepted"}));
    }
    let msg = client::request(
        exec,
        ep,
        "GET",
        &format!("/api/session/{sid}/message/{iid}"),
        None,
    )?;
    if ok(&msg) {
        return Ok(json!({"endpoint": "live", "outcome": "admitted"}));
    }
    if msg.status == 404 {
        return Ok(json!({"endpoint": "live", "outcome": "refused", "reason": "not_found"}));
    }
    Ok(json!({"endpoint": "unusable", "reason": "host_rejected"}))
}

fn withdraw_inbox(
    exec: &Exec,
    ep: &client::Endpoint,
    sid: &str,
    request: &ingress::Request,
) -> Result<Value> {
    let Some(iid) = inbox_id_for(&request.id) else {
        return Ok(json!({"endpoint": "live", "withdrawn": false}));
    };
    let res = client::request(
        exec,
        ep,
        "DELETE",
        &format!("/api/session/{sid}/inbox/{iid}"),
        None,
    )?;
    if ok(&res) {
        // DELETE is a no-op if already delivered to history: verify it didn't land.
        let in_hist = client::request(
            exec,
            ep,
            "GET",
            &format!("/api/session/{sid}/message/{iid}"),
            None,
        )
        .is_ok_and(|r| ok(&r));
        Ok(json!({"endpoint": "live", "withdrawn": !in_hist}))
    } else if res.status == 404 {
        Ok(json!({"endpoint": "live", "withdrawn": false}))
    } else {
        Ok(json!({"endpoint": "unusable", "reason": "host_rejected"}))
    }
}

fn promote_inbox(
    exec: &Exec,
    ep: &client::Endpoint,
    sid: &str,
    request: &ingress::Request,
) -> Result<Value> {
    let Some(iid) = inbox_id_for(&request.id) else {
        return Ok(json!({"endpoint": "live", "promoted": false}));
    };
    let res = client::request(
        exec,
        ep,
        "PATCH",
        &format!("/api/session/{sid}/inbox/{iid}"),
        Some(&json!({"delivery": "steer"})),
    )?;
    if ok(&res) {
        Ok(json!({"endpoint": "live", "promoted": true}))
    } else if res.status == 404 || res.status == 409 {
        let already = client::request(exec, ep, "GET", &format!("/api/session/{sid}/inbox"), None)
            .ok()
            .filter(ok)
            .and_then(|r| r.json().ok())
            .and_then(|v| v["data"].as_array().cloned())
            .is_some_and(|a| {
                a.iter()
                    .any(|e| e["id"].as_str() == Some(iid.as_str()) && e["delivery"] == "steer")
            });
        Ok(json!({"endpoint": "live", "promoted": already}))
    } else {
        Ok(json!({"endpoint": "unusable", "reason": "host_rejected"}))
    }
}

fn children(exec: &Exec, ep: &client::Endpoint, sid: &str) -> Result<Value> {
    let res = client::request(
        exec,
        ep,
        "GET",
        &format!("/api/session?parentID={sid}&limit=21"),
        None,
    )?;
    if !(200..300).contains(&res.status) {
        return Ok(json!({"endpoint": "live", "children": [], "more": false}));
    }
    let body = res.json().unwrap_or_else(|_| json!({}));
    let list = body
        .get("data")
        .and_then(Value::as_array)
        .or_else(|| body.as_array());
    let mut out = Vec::new();
    let mut more = false;
    if let Some(items) = list {
        for item in items {
            if item.get("parentID").and_then(Value::as_str) != Some(sid) {
                continue;
            }
            let Some(id) = item
                .get("id")
                .and_then(Value::as_str)
                .filter(|s| !s.is_empty())
            else {
                continue;
            };
            if out.len() >= 20 {
                more = true;
                break;
            }
            let title = clip(str_of(&item["title"]), 200);
            out.push(json!({"id": id, "title": title}));
        }
    }
    Ok(json!({"endpoint": "live", "children": out, "more": more}))
}

fn create_body(params: &Value) -> Value {
    let cwd = params
        .get("cwd")
        .and_then(Value::as_str)
        .filter(|d| !d.is_empty())
        .or_else(|| {
            params
                .get("workspace_id")
                .and_then(Value::as_str)
                .and_then(|ws| ws.strip_prefix("ws:"))
                .filter(|d| !d.is_empty() && *d != "default")
        });
    let mut body = json!({});
    if let Some(dir) = cwd {
        body["location"] = json!({"directory": dir});
    }
    if let Some(label) = params
        .get("label")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|l| !l.is_empty())
    {
        body["title"] = json!(label);
    }
    body
}

/// Run one tab request against the server; the error is the reason text.
fn tab_request(
    shared: &Shared,
    method: &str,
    params: &Value,
) -> std::result::Result<Value, String> {
    let fail = |e: Error| e.to_string();
    // Closing a tab archives the session (reversible); `tab.delete` is the explicit permanent delete.
    if !matches!(
        method,
        "tab.create"
            | "tab.close"
            | "tab.rename"
            | "tab.unarchive"
            | "tab.fork"
            | "tab.delete"
            | "workspace.rename"
            | "workspace.color"
    ) {
        return Err(UNSUPPORTED.to_owned());
    }
    let (exec, ep) = shared.endpoint().map_err(fail)?;
    let call = |verb: &str, path: &str, body: Option<&Value>| {
        let res = client::request(&exec, &ep, verb, path, body).map_err(fail)?;
        if (200..300).contains(&res.status) {
            Ok(res)
        } else {
            Err(format!("host_status_{}", res.status))
        }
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
            let body = create_body(params);
            let cwd = body.pointer("/location/directory").and_then(Value::as_str);
            let res = call("POST", "/api/session", Some(&body))?;
            let created = res.json().map_err(fail)?;
            let id = created
                .pointer("/data/id")
                .or_else(|| created.get("id"))
                .and_then(Value::as_str)
                .filter(|id| valid_id(id))
                .ok_or_else(|| "bad_reply".to_owned())?;
            {
                let mut sessions = lock(&shared.sessions);
                if !sessions.iter().any(|s| s.id == id) {
                    let directory = created
                        .pointer("/data/location/directory")
                        .or_else(|| created.pointer("/data/directory"))
                        .or_else(|| created.pointer("/location/directory"))
                        .or_else(|| created.get("directory"))
                        .and_then(Value::as_str)
                        .or(cwd)
                        .unwrap_or("")
                        .to_owned();
                    let title = created
                        .pointer("/data/title")
                        .or_else(|| created.get("title"))
                        .and_then(Value::as_str)
                        .or_else(|| body.get("title").and_then(Value::as_str))
                        .unwrap_or("")
                        .to_owned();
                    sessions.insert(
                        0,
                        view::SessionItem {
                            id: id.to_owned(),
                            project_id: created
                                .pointer("/data/projectID")
                                .or_else(|| created.get("projectID"))
                                .and_then(Value::as_str)
                                .unwrap_or("")
                                .to_owned(),
                            title,
                            directory,
                            status: "idle".to_owned(),
                            updated_ms: 0,
                            archived: false,
                            archived_ms: 0,
                        },
                    );
                }
            }
            Ok(json!({"result": {
                "tab": {"tab_id": id},
                "root_pane": {"pane_id": id, "terminal_id": id},
            }}))
        }
        "tab.close" => {
            let sid = tab()?;
            call(
                "PATCH",
                &format!("/api/session/{sid}"),
                Some(&json!({"archived": true})),
            )?;
            lock(&shared.sessions).retain(|s| s.id != sid);
            shared.publish_view();
            Ok(json!({"ok": true}))
        }
        "tab.unarchive" => {
            let sid = tab()?;
            call(
                "PATCH",
                &format!("/api/session/{sid}"),
                Some(&json!({"archived": false})),
            )?;
            lock(&shared.archived).retain(|s| s.id != sid);
            shared.publish_view();
            Ok(json!({"ok": true}))
        }
        "tab.fork" => {
            let sid = tab()?;
            let res = call(
                "POST",
                &format!("/api/session/{sid}/fork"),
                Some(&json!({})),
            )?;
            let created = res.json().map_err(fail)?;
            let id = created
                .pointer("/data/id")
                .or_else(|| created.get("id"))
                .and_then(Value::as_str)
                .filter(|id| valid_id(id))
                .ok_or_else(|| "bad_reply".to_owned())?;
            lock(&shared.focus).pane = Some(id.to_owned());
            Ok(json!({"result": {
                "tab": {"tab_id": id},
                "root_pane": {"pane_id": id, "terminal_id": id},
            }}))
        }
        "tab.delete" => {
            let sid = tab()?;
            call("DELETE", &format!("/api/session/{sid}"), None)?;
            lock(&shared.sessions).retain(|s| s.id != sid);
            lock(&shared.archived).retain(|s| s.id != sid);
            shared.publish_view();
            Ok(json!({"ok": true}))
        }
        "workspace.rename" | "workspace.color" => {
            let ws_id = params
                .get("workspace_id")
                .and_then(Value::as_str)
                .ok_or_else(|| "bad_workspace".to_owned())?;
            let dir = ws_id.strip_prefix("ws:").unwrap_or(ws_id);
            let norm_dir = dir.trim_end_matches('/');
            let project_id = {
                let sessions = lock(&shared.sessions);
                sessions
                    .iter()
                    .find(|s| {
                        s.directory.trim_end_matches('/') == norm_dir
                            && !s.project_id.is_empty()
                            && s.project_id != "global"
                    })
                    .map(|s| s.project_id.clone())
            }
            .or_else(|| {
                let res = call("GET", "/api/project", None).ok()?;
                let body = res.json().ok()?;
                let list = body
                    .get("data")
                    .and_then(Value::as_array)
                    .or_else(|| body.as_array())?;
                list.iter().find_map(|item| {
                    let wt = item
                        .get("worktree")
                        .or_else(|| item.get("directory"))
                        .and_then(Value::as_str)
                        .map(|s| s.trim_end_matches('/'));
                    let id = item.get("id").and_then(Value::as_str)?;
                    (wt == Some(norm_dir) && id != "global" && valid_id(id)).then(|| id.to_owned())
                })
            })
            .ok_or_else(|| "project_not_found".to_owned())?;
            let mut body = serde_json::Map::new();
            if method == "workspace.rename" {
                let name = params
                    .get("label")
                    .or_else(|| params.get("name"))
                    .and_then(Value::as_str)
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .ok_or_else(|| "bad_label".to_owned())?;
                body.insert("name".to_owned(), json!(name));
            }
            if let Some(color) = params.get("color").and_then(Value::as_str).map(str::trim) {
                if color.is_empty() || color == "dim" {
                    body.insert("icon".to_owned(), json!({"color": Value::Null}));
                } else {
                    body.insert("icon".to_owned(), json!({"color": color}));
                }
            }
            call(
                "PATCH",
                &format!("/api/project/{project_id}"),
                Some(&Value::Object(body)),
            )?;
            Ok(json!({"ok": true}))
        }
        _ => {
            let title = params
                .get("label")
                .or_else(|| params.get("title"))
                .and_then(Value::as_str)
                .ok_or_else(|| "bad_label".to_owned())?;
            call(
                "PATCH",
                &format!("/api/session/{}", tab()?),
                Some(&json!({"title": title})),
            )?;
            Ok(json!({"ok": true}))
        }
    }
}

/// Drop a staged revert boundary and every message at or after it (oldest-first `rows`).
fn trim_reverted(rows: &mut Vec<Value>, boundary: &str) {
    if let Some(at) = rows.iter().position(|r| {
        r.get("id")
            .or_else(|| r.pointer("/info/id"))
            .and_then(Value::as_str)
            == Some(boundary)
    }) {
        rows.truncate(at);
    }
}

/// One transcript page of `rows` (oldest first) for `read`. A row's index is
/// its offset, so entries keep their keys as the session grows.
fn page(rows: &[Value], read: transcript::Read, identity: Option<Identity>) -> Value {
    let size = rows.len();
    let (reset, start, end) = match read {
        transcript::Read::Tail => (true, size.saturating_sub(PAGE), size),
        transcript::Read::After { offset } => {
            let from = usize::try_from(offset).unwrap_or(usize::MAX);
            if from > size {
                (true, size.saturating_sub(PAGE), size)
            } else {
                // A reply still streaming sits below `offset` with the text it
                // had when last read (or none); read it again until it completes.
                let open = rows[..from].iter().rposition(is_open).unwrap_or(from);
                let mut start = from.min(open);
                // The turn that just completed sits at the end with the text
                // it had when last read: read it once more.
                let last = rows
                    .last()
                    .and_then(|r| r.get("type"))
                    .and_then(Value::as_str);
                if from > 0 && from == size && matches!(last, Some("assistant" | "shell")) {
                    start = start.min(size - 1);
                }
                (false, start, size)
            }
        }
        transcript::Read::Before { offset } => {
            let to = usize::try_from(offset).unwrap_or(usize::MAX).min(size);
            (false, to.saturating_sub(PAGE), to)
        }
    };
    let entries: Vec<Entry> = (start..end)
        .filter_map(|idx| entry(&rows[idx], idx))
        .collect();
    json!({
        "outcome": "ok",
        "identity": identity,
        "reset": reset,
        "size": size,
        "start": start,
        "end": end,
        "has_older": start > 0,
        "entries": entries,
    })
}

/// An assistant message the server has not finished writing.
fn is_open(row: &Value) -> bool {
    row.get("type").and_then(Value::as_str) == Some("assistant")
        && row.pointer("/time/completed").is_none_or(Value::is_null)
        && row.get("error").is_none_or(Value::is_null)
}

fn row_created_ms(row: &Value) -> u64 {
    row.pointer("/time/created")
        .or_else(|| row.get("time_created"))
        .and_then(Value::as_u64)
        .unwrap_or(0)
}

fn entry(row: &Value, idx: usize) -> Option<Entry> {
    let msg_type = row
        .get("type")
        .and_then(Value::as_str)
        .or_else(|| row.pointer("/info/role").and_then(Value::as_str))
        .or_else(|| row.get("role").and_then(Value::as_str))
        .unwrap_or("assistant");
    if msg_type == "idle" {
        return None;
    }
    let kind = match msg_type {
        "compaction" => Kind::Compaction,
        "user" | "assistant" | "system" | "synthetic" | "skill" | "shell" => Kind::Message,
        _ => Kind::Other,
    };
    let role = (kind == Kind::Message).then(|| msg_type.to_owned());
    let id = row
        .get("id")
        .or_else(|| row.pointer("/info/id"))
        .and_then(Value::as_str)
        .map(str::to_owned)
        .unwrap_or_else(|| format!("m-{idx}"));
    let mut blocks = Vec::new();
    match msg_type {
        "user" | "system" | "synthetic" | "skill" => {
            if let Some(t) = row
                .get("text")
                .and_then(Value::as_str)
                .filter(|t| !t.is_empty())
            {
                blocks.push(Block::Text {
                    text: t.to_owned(),
                    truncated: false,
                });
            }
        }
        "compaction" => {
            if let Some(t) = row
                .get("summary")
                .and_then(Value::as_str)
                .filter(|t| !t.is_empty())
            {
                blocks.push(Block::Text {
                    text: t.to_owned(),
                    truncated: false,
                });
            }
        }
        "shell" => {
            let cmd = row
                .get("command")
                .and_then(Value::as_str)
                .unwrap_or_default();
            if !cmd.is_empty() {
                blocks.push(Block::Text {
                    text: format!("$ {cmd}"),
                    truncated: false,
                });
            }
            let out = row
                .pointer("/output/output")
                .and_then(Value::as_str)
                .or_else(|| row.get("output").and_then(Value::as_str))
                .filter(|t| !t.is_empty());
            if let Some(out) = out {
                blocks.push(Block::Text {
                    text: out.to_owned(),
                    truncated: false,
                });
            }
        }
        _ => {}
    }
    if let Some(content) = row.get("content").and_then(Value::as_array) {
        for part in content {
            match part.get("type").and_then(Value::as_str).unwrap_or_default() {
                "text" => {
                    if let Some(t) = part
                        .get("text")
                        .and_then(Value::as_str)
                        .filter(|t| !t.is_empty())
                    {
                        blocks.push(Block::Text {
                            text: t.to_owned(),
                            truncated: false,
                        });
                    }
                }
                "reasoning" => {
                    if let Some(t) = part
                        .get("text")
                        .and_then(Value::as_str)
                        .filter(|t| !t.is_empty())
                    {
                        blocks.push(Block::Thinking {
                            text: t.to_owned(),
                            truncated: false,
                        });
                    }
                }
                "tool" => {
                    let call_id = part.get("id").and_then(Value::as_str).unwrap_or_default();
                    let name = part.get("name").and_then(Value::as_str).unwrap_or_default();
                    let state = &part["state"];
                    let args = state["input"]
                        .as_str()
                        .map(str::to_owned)
                        .unwrap_or_else(|| state["input"].to_string());
                    blocks.push(Block::ToolCall {
                        call_id: call_id.to_owned(),
                        name: name.to_owned(),
                        args,
                        intent: None,
                        truncated: false,
                    });
                    if matches!(state["status"].as_str(), Some("completed" | "error")) {
                        let output = state["content"]
                            .as_array()
                            .into_iter()
                            .flatten()
                            .filter_map(|p| p["text"].as_str())
                            .collect::<Vec<_>>()
                            .join("\n");
                        let output = if output.is_empty() {
                            state["error"]["data"]["message"]
                                .as_str()
                                .unwrap_or_default()
                                .to_owned()
                        } else {
                            output
                        };
                        blocks.push(Block::ToolResult {
                            call_id: call_id.to_owned(),
                            name: name.to_owned(),
                            text: output,
                            is_error: state["status"].as_str() == Some("error"),
                            exit_code: None,
                            answers: Vec::new(),
                            timed_out: false,
                            subagents: Vec::new(),
                            truncated: false,
                            images: Vec::new(),
                        });
                    }
                }
                _ => {}
            }
        }
    } else if blocks.is_empty() {
        if let Some(parts) = row.get("parts").and_then(Value::as_array) {
            for part in parts {
                if let Some(t) = part
                    .get("text")
                    .and_then(Value::as_str)
                    .filter(|t| !t.is_empty())
                {
                    blocks.push(Block::Text {
                        text: t.to_owned(),
                        truncated: false,
                    });
                }
            }
        } else if let Some(t) = row
            .get("text")
            .and_then(Value::as_str)
            .filter(|t| !t.is_empty())
        {
            blocks.push(Block::Text {
                text: t.to_owned(),
                truncated: false,
            });
        }
    }
    if blocks.is_empty() {
        return None;
    }
    let pos = idx as u64;
    let model = row
        .pointer("/model/id")
        .and_then(Value::as_str)
        .map(str::to_owned);
    let provider = row
        .pointer("/model/providerID")
        .and_then(Value::as_str)
        .map(str::to_owned);
    let stop_reason = row.get("finish").and_then(Value::as_str).map(str::to_owned);
    let usage = row.get("tokens").and_then(Value::as_object).map(|t| {
        let input = t.get("input").and_then(Value::as_u64).unwrap_or(0);
        let output = t.get("output").and_then(Value::as_u64).unwrap_or(0);
        let cache_read = row.pointer("/tokens/cache/read").and_then(Value::as_u64);
        let cache_write = row.pointer("/tokens/cache/write").and_then(Value::as_u64);
        let cost = row.get("cost").and_then(Value::as_f64);
        Usage {
            input,
            output,
            total_tokens: input + output + cache_read.unwrap_or(0) + cache_write.unwrap_or(0),
            cost,
            cache_read,
            cache_write,
            duration_ms: None,
            ttft_ms: None,
        }
    });
    Some(Entry {
        id: Some(id),
        parent_id: None,
        offset: pos,
        end: pos + 1,
        kind,
        role,
        blocks,
        timestamp: None,
        usage,
        stop_reason,
        steer: None,
        subagent_ends: Vec::new(),
        model,
        provider,
    })
}

// ---- Dialogs: OpenCode v2 permissions (`per…`) and forms (`frm_…`) ----

const MAX_DIALOGS: usize = 20;
const MAX_DIALOG: usize = 12_000;
const MAX_FIELDS: usize = 50;
const MAX_OPTIONS: usize = 100;
const MAX_DETAIL: usize = 4_000;
const DECISIONS: [(&str, &str); 3] = [
    ("once", "Allow once"),
    ("always", "Always allow"),
    ("reject", "Reject"),
];

fn str_of(v: &Value) -> &str {
    v.as_str().unwrap_or("")
}

fn clip(s: &str, max: usize) -> String {
    s.chars().take(max).collect()
}

fn spans(value: &Value, extra: &Value) -> Value {
    let mut out = Vec::new();
    if !str_of(value).is_empty() {
        out.push(json!({"text": clip(str_of(value), MAX_DETAIL)}));
    }
    if !str_of(extra).is_empty() {
        out.push(json!({"text": format!(" — {}", clip(str_of(extra), MAX_DETAIL)), "style": "em"}));
    }
    Value::Array(out)
}

/// A pending OpenCode permission as a Chat `permission` dialog.
fn permission_dialog(entry: &Value) -> Value {
    let mut blocks = Vec::new();
    let message = str_of(&entry["message"]);
    if !message.is_empty() {
        blocks.push(json!({"kind": "text", "spans": [{"text": clip(message, MAX_DETAIL)}]}));
    }
    let items: Vec<&str> = entry["resources"]
        .as_array()
        .map(|a| a.iter().filter_map(Value::as_str).collect())
        .unwrap_or_default();
    if !items.is_empty() {
        blocks.push(json!({"kind": "pre", "text": clip(&items.join("\n"), MAX_DETAIL)}));
    }
    blocks.push(json!({"kind": "field", "field": {"name": "decision"}}));
    let options: Vec<Value> = DECISIONS
        .iter()
        .map(|(value, label)| json!({"value": value, "label": [{"text": label}]}))
        .collect();
    json!({
        "dialogId": entry["id"],
        "kind": "permission",
        "title": clip(str_of(&entry["action"]), 200),
        "submittable": true,
        "form": {
            "sections": [{"title": [], "blocks": blocks}],
            "fields": [{"kind": "choice", "name": "decision", "label": [], "required": true, "options": options}],
            "hidden": [],
        },
    })
}

fn options_of(field: &Value, checked: &[Value]) -> Option<Value> {
    let options = field["options"]
        .as_array()
        .filter(|o| o.len() <= MAX_OPTIONS)?;
    options
        .iter()
        .map(|o| {
            let value = o["value"].as_str()?;
            let label = if str_of(&o["label"]).is_empty() {
                &o["value"]
            } else {
                &o["label"]
            };
            Some(json!({
                "value": value,
                "label": spans(label, &o["description"]),
                "checked": checked.iter().any(|c| c.as_str() == Some(value)),
            }))
        })
        .collect::<Option<Vec<_>>>()
        .map(Value::Array)
}

fn is_num(v: &Value) -> bool {
    v.is_number()
}

/// One OpenCode form field as the app's field; `None` when Chat cannot show it.
fn form_field(field: &Value) -> Option<Value> {
    let key = field["key"].as_str()?;
    let name = if str_of(&field["title"]).is_empty() {
        key
    } else {
        str_of(&field["title"])
    };
    let mut out = json!({
        "name": key,
        "label": spans(&json!(name), &Value::Null),
        "required": field["required"] == true,
    });
    if !str_of(&field["description"]).is_empty() {
        out["help"] = spans(&field["description"], &Value::Null);
    }
    let default = &field["default"];
    let set = |out: &mut Value, pairs: Vec<(&str, Value)>| {
        for (k, v) in pairs {
            out[k] = v;
        }
    };
    match str_of(&field["type"]) {
        "string" if field.get("options").is_some() => set(
            &mut out,
            vec![
                ("kind", json!("choice")),
                ("other", json!(field["custom"] == true)),
                ("options", options_of(field, std::slice::from_ref(default))?),
            ],
        ),
        "string" => {
            let kind = match field["format"].as_str() {
                None => "text",
                Some("email") => "email",
                Some("uri") => "url",
                Some("date") => "date",
                Some("date-time") => "datetime-local",
                Some(_) => return None,
            };
            set(
                &mut out,
                vec![
                    ("kind", json!("text")),
                    ("type", json!(kind)),
                    ("value", json!(str_of(default))),
                    ("placeholder", json!(str_of(&field["placeholder"]))),
                ],
            );
            for limit in ["minLength", "maxLength"] {
                if field[limit].is_i64() {
                    out[limit] = field[limit].clone();
                }
            }
            if !str_of(&field["pattern"]).is_empty() {
                out["pattern"] = field["pattern"].clone();
            }
        }
        kind @ ("number" | "integer") => {
            set(
                &mut out,
                vec![
                    ("kind", json!("text")),
                    ("type", json!(kind)),
                    (
                        "value",
                        if is_num(default) {
                            json!(default.to_string())
                        } else {
                            json!("")
                        },
                    ),
                    ("placeholder", json!("")),
                ],
            );
            for (limit, to) in [("minimum", "min"), ("maximum", "max")] {
                if is_num(&field[limit]) {
                    out[to] = field[limit].clone();
                }
            }
        }
        "boolean" => set(
            &mut out,
            vec![
                ("kind", json!("choice")),
                ("other", json!(false)),
                (
                    "options",
                    json!([
                        {"value": "true", "label": [{"text": "Yes"}], "checked": *default == json!(true)},
                        {"value": "false", "label": [{"text": "No"}], "checked": *default == json!(false)},
                    ]),
                ),
            ],
        ),
        "multiselect" => {
            let checked = default.as_array().cloned().unwrap_or_default();
            set(
                &mut out,
                vec![
                    ("kind", json!("choice")),
                    ("multi", json!(true)),
                    ("other", json!(field["custom"] == true)),
                    ("options", options_of(field, &checked)?),
                ],
            );
            for limit in ["minItems", "maxItems"] {
                if field[limit].is_i64() {
                    out[limit] = field[limit].clone();
                }
            }
        }
        _ => return None,
    }
    Some(out)
}

/// An OpenCode form as a Chat `form` dialog, whole or marked `unsupported`.
fn form_dialog(entry: &Value) -> Value {
    let mut dialog = json!({
        "dialogId": entry["id"],
        "kind": "form",
        "title": clip(str_of(&entry["title"]), 200),
        "submittable": false,
        "cancellable": true,
    });
    match build_form(entry) {
        Ok(form) => {
            let mut whole = dialog.clone();
            whole["submittable"] = json!(true);
            whole["form"] = form;
            if whole.to_string().len() <= MAX_DIALOG {
                return whole;
            }
            dialog["unsupported"] = json!({"reason": "size", "subject": ""});
        }
        Err((reason, subject)) => {
            dialog["unsupported"] = json!({"reason": reason, "subject": clip(&subject, 120)});
        }
    }
    dialog
}

fn build_form(entry: &Value) -> std::result::Result<Value, (&'static str, String)> {
    let fields = entry["fields"]
        .as_array()
        .filter(|f| {
            !f.is_empty() && f.len() <= MAX_FIELDS && f.iter().all(|f| f["key"].is_string())
        })
        .ok_or(("size", String::new()))?;
    let (mut blocks, mut shown) = (Vec::new(), Vec::new());
    let mut kinds: std::collections::HashMap<&str, &str> = std::collections::HashMap::new();
    for field in fields {
        let key = str_of(&field["key"]);
        let name = if str_of(&field["title"]).is_empty() {
            key
        } else {
            str_of(&field["title"])
        };
        let when = field["when"].as_array().cloned().unwrap_or_default();
        // A condition on a field Chat does not answer can't be checked on the phone.
        let checkable = when.iter().all(|c| {
            kinds.get(str_of(&c["key"])) == Some(&"answered")
                && matches!(str_of(&c["op"]), "eq" | "neq")
        });
        if !checkable {
            return Err(("condition", name.to_owned()));
        }
        if field["type"] == "external" {
            let url = str_of(&field["url"]);
            if !(url.starts_with("http://") || url.starts_with("https://")) {
                return Err(("link", name.to_owned()));
            }
            kinds.insert(key, "external");
            blocks.push(json!({"kind": "link", "url": url, "label": spans(&json!(name), &field["description"])}));
            shown.push(json!({
                "kind": "choice",
                "name": key,
                "label": [],
                "required": true,
                "multi": true,
                "other": false,
                "options": [{"value": "true", "label": [{"text": format!("Done: {name}")}], "checked": false}],
            }));
            blocks.push(json!({"kind": "field", "field": {"name": key}}));
            continue;
        }
        if field["hidden"] == true {
            kinds.insert(key, "hidden");
            continue;
        }
        let mut mapped = form_field(field).ok_or(("field", name.to_owned()))?;
        if !when.is_empty() {
            mapped["when"] = when
                .iter()
                .map(|c| json!({"key": c["key"], "op": c["op"], "value": c["value"]}))
                .collect();
        }
        kinds.insert(key, "answered");
        shown.push(mapped);
        blocks.push(json!({"kind": "field", "field": {"name": key}}));
    }
    Ok(json!({"sections": [{"title": [], "blocks": blocks}], "fields": shown, "hidden": []}))
}

/// schema/form.ts: unanswered is false for eq and neq alike; against a
/// multiselect, eq is "includes".
fn holds(cond: &Value, answers: &serde_json::Map<String, Value>) -> bool {
    let Some(value) = answers.get(str_of(&cond["key"])) else {
        return false;
    };
    let wanted = &cond["value"];
    let hit = if let Some(list) = value.as_array() {
        match wanted.as_str() {
            Some(w) => list.iter().any(|v| v.as_str() == Some(w)),
            None => return false,
        }
    } else if (is_num(value) && is_num(wanted))
        || std::mem::discriminant(value) == std::mem::discriminant(wanted)
    {
        value == wanted
    } else {
        return false;
    };
    if cond["op"] == "eq" { hit } else { !hit }
}

/// The phone's value as the field's type; `Ok(None)` is no answer, `Err` invalid.
fn coerced(field: &Value, value: &Value) -> std::result::Result<Option<Value>, ()> {
    if value.is_null() || value == "" || value.as_array().is_some_and(Vec::is_empty) {
        return Ok(None);
    }
    let known = |v: &str| {
        field["options"]
            .as_array()
            .is_some_and(|o| o.iter().any(|o| o["value"] == v))
    };
    let custom = field["custom"] == true;
    match str_of(&field["type"]) {
        "string" => {
            let s = value.as_str().ok_or(())?;
            if field.get("options").is_some() && !custom && !known(s) {
                return Err(());
            }
            Ok(Some(json!(s)))
        }
        kind @ ("number" | "integer") => {
            let n = match value {
                Value::String(s) => s.trim().parse::<f64>().map_err(|_| ())?,
                Value::Number(n) => n.as_f64().ok_or(())?,
                _ => return Err(()),
            };
            if !n.is_finite() {
                return Err(());
            }
            if kind == "integer" {
                if n.fract() != 0.0 || n.abs() > 9e15 {
                    return Err(());
                }
                return Ok(Some(json!(n as i64)));
            }
            Ok(Some(json!(n)))
        }
        "boolean" => match value {
            Value::Bool(b) => Ok(Some(json!(b))),
            Value::String(s) if s == "true" => Ok(Some(json!(true))),
            Value::String(s) if s == "false" => Ok(Some(json!(false))),
            _ => Err(()),
        },
        "external" => match value {
            Value::Bool(true) => Ok(Some(json!(true))),
            Value::String(s) if s == "true" => Ok(Some(json!(true))),
            Value::Array(a) if a.iter().any(|v| v == "true" || v == true) => Ok(Some(json!(true))),
            _ => Err(()),
        },
        "multiselect" => {
            let list: Vec<&str> = match value {
                Value::String(s) => vec![s],
                Value::Array(a) => a
                    .iter()
                    .map(|v| v.as_str().ok_or(()))
                    .collect::<std::result::Result<_, _>>()?,
                _ => return Err(()),
            };
            if !custom && list.iter().any(|v| !known(v)) {
                return Err(());
            }
            Ok(Some(json!(list)))
        }
        _ => Err(()),
    }
}

/// The answer OpenCode takes, re-checked against its own fields: only
/// active, answerable keys; a required active one must be answered.
fn form_answer(detail: &Value, data: &Value) -> std::result::Result<Value, ()> {
    let data = data.as_object().ok_or(())?;
    let fields = detail["fields"].as_array().ok_or(())?;
    let answerable = |f: &Value| f["hidden"] != true && f["key"].is_string();
    if data.keys().any(|k| {
        !fields
            .iter()
            .any(|f| answerable(f) && f["key"] == k.as_str())
    }) {
        return Err(());
    }
    let mut answers = serde_json::Map::new();
    for field in fields.iter().filter(|f| answerable(f)) {
        let active = field["when"]
            .as_array()
            .is_none_or(|w| w.iter().all(|c| holds(c, &answers)));
        if !active {
            continue;
        }
        let key = str_of(&field["key"]);
        let required = field["required"] == true || field["type"] == "external";
        match coerced(field, data.get(key).unwrap_or(&Value::Null))? {
            Some(v) => {
                answers.insert(key.to_owned(), v);
            }
            None if required => return Err(()),
            None => {}
        }
    }
    Ok(Value::Object(answers))
}

/// A word for a form no longer pending, else `None`.
fn settled(detail: &Value) -> Option<&'static str> {
    if detail.is_null() {
        return Some("not_open");
    }
    match str_of(&detail["state"]["status"]) {
        "pending" => None,
        "answered" => Some("answered"),
        _ => Some("not_open"),
    }
}

fn dialog_reply(id: &str, result: &str, settled: Option<&str>) -> Value {
    let mut reply = json!({"endpoint": "live", "dialogId": id, "result": result});
    if result == "not_open" && settled == Some("answered") {
        reply["settled"] = json!("answered");
    }
    reply
}

fn ok(res: &client::HttpResponse) -> bool {
    (200..300).contains(&res.status)
}

/// Session IDs currently waiting on a pending form (`question`) or permission request.
/// OpenCode v2's `/api/session/active` only reports `{"type":"running"}` while a tool waits
/// on user input, so we check `/api/form` + active sessions' `/permission` endpoints.
fn pending_blocked_sessions(
    exec: &Exec,
    ep: &client::Endpoint,
    sessions_json: &Value,
    active_json: &Value,
) -> std::collections::HashSet<String> {
    let mut blocked = std::collections::HashSet::new();
    let collect_ids =
        |res: &client::HttpResponse, prefix: &str, out: &mut std::collections::HashSet<String>| {
            if !ok(res) {
                return;
            }
            let body = res.json().unwrap_or(Value::Null);
            if let Some(items) = body["data"].as_array() {
                for e in items {
                    let sid = str_of(&e["sessionID"]);
                    if !sid.is_empty() && str_of(&e["id"]).starts_with(prefix) {
                        out.insert(sid.to_owned());
                    }
                }
            }
        };
    // Both `/api/form` and `/api/permission/request` are location-scoped on OpenCode v2.6:
    // query per session for every active session, and also check each distinct directory
    // from the session list (capped) so pending forms on non-active sessions in other folders
    // are still surfaced as blocked.
    let active_ids: Vec<&str> = active_json
        .get("data")
        .and_then(Value::as_object)
        .or_else(|| active_json.as_object())
        .map(|m| m.keys().map(String::as_str).collect())
        .unwrap_or_default();
    for sid in active_ids.into_iter().take(12) {
        if !valid_id(sid) {
            continue;
        }
        if let Ok(forms) =
            client::request(exec, ep, "GET", &format!("/api/session/{sid}/form"), None)
        {
            collect_ids(&forms, "frm_", &mut blocked);
        }
        if !blocked.contains(sid)
            && let Ok(perm) = client::request(
                exec,
                ep,
                "GET",
                &format!("/api/session/{sid}/permission"),
                None,
            )
        {
            collect_ids(&perm, "per", &mut blocked);
        }
    }
    let mut dirs = std::collections::HashSet::new();
    if let Some(list) = sessions_json
        .get("data")
        .and_then(Value::as_array)
        .or_else(|| sessions_json.as_array())
    {
        for s in list {
            let dir = s
                .pointer("/location/directory")
                .or_else(|| s.get("directory"))
                .and_then(Value::as_str)
                .unwrap_or("");
            if !dir.is_empty() && dirs.len() < 12 {
                dirs.insert(dir.to_owned());
            }
        }
    }
    if dirs.is_empty() {
        if let Ok(forms) = client::request(exec, ep, "GET", "/api/form", None) {
            collect_ids(&forms, "frm_", &mut blocked);
        }
    } else {
        for dir in dirs {
            let q = format!("?location%5Bdirectory%5D={}", control::encode(&dir));
            if let Ok(forms) = client::request(exec, ep, "GET", &format!("/api/form{q}"), None) {
                collect_ids(&forms, "frm_", &mut blocked);
            }
            if let Ok(perms) = client::request(
                exec,
                ep,
                "GET",
                &format!("/api/permission/request{q}"),
                None,
            ) {
                collect_ids(&perms, "per", &mut blocked);
            }
        }
    }
    blocked
}

fn list_of(res: &client::HttpResponse, prefix: &str, sid: &str) -> Vec<Value> {
    if !ok(res) {
        return Vec::new();
    }
    let body = res.json().unwrap_or(Value::Null);
    body["data"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|e| e["sessionID"] == sid && str_of(&e["id"]).starts_with(prefix))
        .cloned()
        .collect()
}

fn form_detail(exec: &Exec, ep: &client::Endpoint, sid: &str, id: &str) -> Result<Value> {
    let res = client::request(
        exec,
        ep,
        "GET",
        &format!("/api/session/{sid}/form/{id}"),
        None,
    )?;
    if res.status == 404 {
        return Ok(Value::Null);
    }
    let data = res.json()?["data"].clone();
    if !ok(&res) || data["id"] != id || data["sessionID"] != sid {
        return Err(Error::BadReply);
    }
    Ok(data)
}

fn dialogs(exec: &Exec, ep: &client::Endpoint, sid: &str) -> Result<Value> {
    let perm = client::request(
        exec,
        ep,
        "GET",
        &format!("/api/session/{sid}/permission"),
        None,
    )?;
    let form = client::request(exec, ep, "GET", &format!("/api/session/{sid}/form"), None)?;
    let mut all: Vec<Value> = list_of(&perm, "per", sid)
        .iter()
        .map(permission_dialog)
        .collect();
    all.extend(list_of(&form, "frm_", sid).iter().map(form_dialog));
    let more = all.len() > MAX_DIALOGS;
    all.truncate(MAX_DIALOGS);
    Ok(json!({"endpoint": "live", "dialogs": all, "more": more}))
}

fn dialog_answer(
    exec: &Exec,
    ep: &client::Endpoint,
    sid: &str,
    request: &ingress::Request,
    submit: bool,
) -> Result<Value> {
    let id = request.dialog_id.as_deref().unwrap_or("");
    let invalid = || Ok(dialog_reply(id, "invalid", None));
    if !valid_id(id) {
        return invalid();
    }
    let done = if submit { "submitted" } else { "cancelled" };
    // Kotlin's ChatFormCard wraps form answers as `{"data": {...}}`; accept both wrapped and flat.
    let unwrapped = request
        .answer
        .as_ref()
        .map(|a| a.get("data").filter(|d| d.is_object()).unwrap_or(a));
    if id.starts_with("per") {
        let decision = if submit {
            match unwrapped.map(|a| &a["decision"]) {
                Some(d) if DECISIONS.iter().any(|(v, _)| d == v) => d.clone(),
                _ => return invalid(),
            }
        } else {
            json!("reject")
        };
        let res = client::request(
            exec,
            ep,
            "GET",
            &format!("/api/session/{sid}/permission"),
            None,
        )?;
        if !list_of(&res, "per", sid).iter().any(|e| e["id"] == id) {
            return Ok(dialog_reply(id, "not_open", None));
        }
        let res = client::request(
            exec,
            ep,
            "POST",
            &format!("/api/session/{sid}/permission/{id}/reply"),
            Some(&json!({"decision": decision})),
        )?;
        return Ok(if ok(&res) {
            dialog_reply(id, done, None)
        } else {
            json!({"endpoint": "live", "dialogId": id, "result": "doubt"})
        });
    }
    if !id.starts_with("frm_") {
        return invalid();
    }
    let detail = form_detail(exec, ep, sid, id)?;
    if let Some(word) = settled(&detail) {
        return Ok(dialog_reply(id, "not_open", Some(word)));
    }
    let path = format!("/api/session/{sid}/form/{id}");
    let res = if submit {
        if form_dialog(&detail)["submittable"] != true {
            return invalid();
        }
        let Some(answer) = unwrapped.and_then(|a| form_answer(&detail, a).ok()) else {
            return invalid();
        };
        client::request(
            exec,
            ep,
            "POST",
            &format!("{path}/reply"),
            Some(&json!({"answer": answer})),
        )?
    } else {
        client::request(
            exec,
            ep,
            "DELETE",
            &format!("{path}?message=Declined%20in%20Herdline%20Chat"),
            None,
        )?
    };
    if !ok(&res) && submit && res.status == 400 {
        return invalid();
    }
    // The state, not the status, says what became of it.
    let after = form_detail(exec, ep, sid, id)?;
    Ok(match (submit, settled(&after)) {
        (true, None) | (false, None) => {
            json!({"endpoint": "live", "dialogId": id, "result": "doubt"})
        }
        (true, Some("answered")) if ok(&res) => dialog_reply(id, "submitted", None),
        (false, Some("not_open")) if ok(&res) => dialog_reply(id, "cancelled", None),
        (_, Some(word)) => dialog_reply(id, "not_open", Some(word)),
    })
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    fn rows(n: usize) -> Vec<Value> {
        (0..n)
            .map(|i| json!({"id": format!("m{i}"), "type": "user", "text": format!("t{i}"), "time": {"created": 1000 + i}}))
            .collect()
    }

    #[test]
    fn parses_live_opencode_v2_messages_in_chronological_order() {
        // Exact shape returned by OpenCode v2.4.6 GET /api/session/<sid>/message?limit=20 (newest-first).
        let mut raw = vec![
            json!({"id": "msg_idle", "type": "idle", "outcome": "succeeded", "time": {"created": 300}}),
            json!({
                "id": "msg_asst",
                "type": "assistant",
                "model": {"id": "glm-5.3", "providerID": "astra-proxy"},
                "finish": "stop",
                "time": {"created": 200},
                "content": [
                    {"type": "reasoning", "text": "Simple test"},
                    {"type": "text", "text": "ASTRA_OK"}
                ]
            }),
            json!({"id": "msg_user", "type": "user", "text": "Reply with ASTRA_OK", "time": {"created": 100}}),
        ];
        if row_created_ms(&raw[0]) > row_created_ms(&raw[raw.len() - 1]) {
            raw.reverse();
        }
        let p = page(&raw, transcript::Read::Tail, None);
        let entries = p["entries"].as_array().unwrap();
        assert_eq!(entries.len(), 2);
        assert_eq!(entries[0]["role"], "user");
        assert_eq!(entries[0]["blocks"][0]["text"], "Reply with ASTRA_OK");
        assert_eq!(entries[1]["role"], "assistant");
        assert_eq!(entries[1]["model"], "glm-5.3");
        assert_eq!(entries[1]["blocks"][0]["type"], "thinking");
        assert_eq!(entries[1]["blocks"][1]["text"], "ASTRA_OK");
    }

    #[test]
    fn an_after_read_goes_back_to_a_reply_still_streaming() {
        let rows = vec![
            json!({"id": "u", "type": "user", "text": "hi", "time": {"created": 1}}),
            json!({"id": "a", "type": "assistant", "time": {"created": 2},
                   "content": [{"type": "text", "text": "partial"}]}),
        ];
        let read = transcript::Read::After { offset: 2 };
        let open = page(&rows, read, None);
        assert_eq!(open["start"], 1);
        assert_eq!(open["entries"][0]["id"], "a");
        let mut done = rows.clone();
        done[1]["time"]["completed"] = json!(3);
        let settled = page(&done, read, None);
        assert_eq!(settled["start"], 1);
        assert_eq!(settled["entries"][0]["id"], "a");
        assert_eq!(settled["entries"].as_array().unwrap().len(), 1);
    }

    #[test]
    fn request_ids_are_unique() {
        assert_ne!(next_request_id(), next_request_id());
    }

    #[test]
    fn ids_reject_path_tricks() {
        assert!(valid_id("ses_abc-1.2"));
        for bad in ["", "a/b", "a b", "..", "a..b", "a\r\nb", "a\u{0}", "a?x=1"] {
            assert!(!valid_id(bad), "{bad:?}");
        }
    }

    #[test]
    fn tail_page_has_size_range_and_stable_offsets() {
        let all = rows(250);
        let p = page(&all, transcript::Read::Tail, None);
        assert_eq!(
            (p["size"].as_u64(), p["start"].as_u64(), p["end"].as_u64()),
            (Some(250), Some(150), Some(250))
        );
        assert_eq!(p["reset"], true);
        assert_eq!(p["has_older"], true);
        assert_eq!(p["entries"][0]["offset"], 150);
        let older = page(&all, transcript::Read::Before { offset: 150 }, None);
        assert_eq!(
            (older["start"].as_u64(), older["end"].as_u64()),
            (Some(50), Some(150))
        );
        assert_eq!(older["reset"], false);
        let after = page(&all, transcript::Read::After { offset: 240 }, None);
        assert_eq!(after["entries"].as_array().unwrap().len(), 10);
        assert_eq!(after["has_older"], true);
        let first = page(&all, transcript::Read::Before { offset: 50 }, None);
        assert_eq!(first["has_older"], false);
    }

    #[test]
    fn state_is_idle_unless_active() {
        let active = json!({"data": {"ses_1": {"type": "busy"}}});
        let inbox = json!({"data": [
            {"id": "msg_abc", "sessionID": "ses_1", "type": "user", "delivery": "queue", "payload": {"text": "next"}},
            {"id": "msg_def", "sessionID": "ses_1", "type": "user", "delivery": "steer", "payload": {"text": "now"}},
            {"id": "msg_other", "sessionID": "ses_2", "type": "user", "delivery": "queue", "payload": {"text": "ignore"}},
        ]});
        assert_eq!(
            session_state(&active, &inbox, &json!([]), "ses_1"),
            json!({"idle": false, "queued": [
                {"requestId": "abc", "text": "next", "queue": "followUp"},
                {"requestId": "def", "text": "now", "queue": "steering"},
            ], "jobs": []})
        );
        assert_eq!(
            session_state(&active, &json!([]), &json!([]), "ses_2"),
            json!({"idle": true, "queued": [], "jobs": []})
        );
    }

    #[test]
    fn tab_create_extracts_directory_from_workspace_id_and_label() {
        assert_eq!(
            create_body(&json!({"workspace_id": "ws:/home/u/repo", "label": "Fix bug"})),
            json!({"location": {"directory": "/home/u/repo"}, "title": "Fix bug"})
        );
        assert_eq!(
            create_body(&json!({"workspace_id": "ws:default", "label": "  "})),
            json!({})
        );
        assert_eq!(
            create_body(&json!({"cwd": "/opt/app", "workspace_id": "ws:/other"})),
            json!({"location": {"directory": "/opt/app"}})
        );
    }

    #[test]
    fn bad_tab_is_refused_before_any_http() {
        let shared = Shared {
            closers: Mutex::default(),
            stop: Arc::default(),
            session: String::new(),
            outbox: Outbox::channel(80, 24).0,
            exec: Mutex::new(None),
            endpoint: Mutex::new(None),
            focus: Mutex::default(),
            sessions: Mutex::default(),
            archived: Mutex::default(),
            projects_by_id: Mutex::default(),
            projects_by_dir: Mutex::default(),
        };
        assert!(tab_request(&shared, "tab.unarchive", &json!({"tab_id": "a/b"})).is_err());
        assert!(tab_request(&shared, "tab.unarchive", &json!({"tab_id": "ses_valid"})).is_err());
        // Not connected: refused as not ready, never a silent ok.
        assert!(tab_request(&shared, "tab.close", &json!({"tab_id": "ses_valid"})).is_err());
        assert!(tab_request(&shared, "tab.close", &json!({"tab_id": "a/b"})).is_err());
        assert!(tab_request(&shared, "tab.rename", &json!({"tab_id": "x", "label": "y"})).is_err());
    }

    #[test]
    fn permission_maps_to_a_decision_dialog() {
        let d = permission_dialog(
            &json!({"id": "per_1", "action": "bash", "resources": ["ls", "pwd"], "message": "run"}),
        );
        assert_eq!(d["kind"], "permission");
        assert_eq!(d["dialogId"], "per_1");
        assert_eq!(d["title"], "bash");
        assert_eq!(d["submittable"], true);
        let blocks = &d["form"]["sections"][0]["blocks"];
        assert_eq!(blocks[1], json!({"kind": "pre", "text": "ls\npwd"}));
        let values: Vec<_> = d["form"]["fields"][0]["options"]
            .as_array()
            .unwrap()
            .iter()
            .map(|o| o["value"].clone())
            .collect();
        assert_eq!(values, [json!("once"), json!("always"), json!("reject")]);
    }

    fn form() -> Value {
        json!({"id": "frm_1", "sessionID": "s", "title": "T", "state": {"status": "pending"}, "fields": [
            {"key": "name", "type": "string", "required": true, "title": "Name"},
            {"key": "n", "type": "integer", "default": 3},
            {"key": "tags", "type": "multiselect", "options": [{"value": "a"}, {"value": "b", "label": "B"}]},
            {"key": "extra", "type": "string", "when": [{"key": "n", "op": "eq", "value": 5}]},
            {"key": "h", "type": "string", "hidden": true}
        ]})
    }

    #[test]
    fn form_maps_fields_and_flags_unsupported() {
        let d = form_dialog(&form());
        assert_eq!(d["kind"], "form");
        assert_eq!(d["submittable"], true);
        let fields = d["form"]["fields"].as_array().unwrap();
        assert_eq!(fields.len(), 4, "hidden field is not shown");
        assert_eq!(fields[0]["kind"], "text");
        assert_eq!(fields[0]["required"], true);
        assert_eq!(fields[1]["value"], "3");
        assert_eq!(fields[2]["multi"], true);
        let odd = form_dialog(&json!({"id": "frm_2", "fields": [{"key": "x", "type": "object"}]}));
        assert_eq!(odd["submittable"], false);
        assert_eq!(odd["unsupported"]["reason"], "field");
    }

    #[test]
    fn form_answer_is_rechecked_against_the_server_fields() {
        let f = form();
        let ok = form_answer(
            &f,
            &json!({"name": "x", "n": "5", "tags": ["a"], "extra": "y"}),
        )
        .unwrap();
        assert_eq!(
            ok,
            json!({"name": "x", "n": 5, "tags": ["a"], "extra": "y"})
        );
        // A field whose condition fails drops out; an empty optional one too.
        let skipped = form_answer(&f, &json!({"name": "x", "tags": []})).unwrap();
        assert_eq!(skipped, json!({"name": "x"}));
        assert!(form_answer(&f, &json!({})).is_err(), "required");
        assert!(
            form_answer(&f, &json!({"name": "x", "tags": ["zz"]})).is_err(),
            "unknown option"
        );
        assert!(
            form_answer(&f, &json!({"name": "x", "h": "v"})).is_err(),
            "hidden key"
        );
        assert!(
            form_answer(&f, &json!({"name": "x", "n": 1.5})).is_err(),
            "integer"
        );
    }

    #[test]
    fn question_tool_form_maps_to_choice_with_custom_other() {
        // Exact shape produced by OpenCode v2.5 QuestionTool (`Ka` in opencode.tool.question).
        let q = json!({
            "id": "frm_q1",
            "sessionID": "ses_1",
            "title": "Questions",
            "state": {"status": "pending"},
            "fields": [{
                "key": "q0",
                "title": "Группировка в OpenCode",
                "description": "Как лучше организовать группы?",
                "type": "string",
                "custom": true,
                "options": [
                    {"value": "Проекты + группировка (Recommended)", "label": "Проекты + группировка (Recommended)", "description": "Включить группировку"},
                    {"value": "Только иконки проектов", "label": "Только иконки проектов", "description": "Плоский список"}
                ]
            }]
        });
        let d = form_dialog(&q);
        assert_eq!(d["kind"], "form");
        assert_eq!(d["submittable"], true);
        let field = &d["form"]["fields"][0];
        assert_eq!(field["kind"], "choice");
        assert_eq!(field["other"], true);
        assert_eq!(field["options"].as_array().unwrap().len(), 2);
        // Submitting both a preset option and a custom answer succeeds.
        assert_eq!(
            form_answer(&q, &json!({"q0": "Только иконки проектов"})).unwrap(),
            json!({"q0": "Только иконки проектов"})
        );
        assert_eq!(
            form_answer(&q, &json!({"q0": "Своя схема"})).unwrap(),
            json!({"q0": "Своя схема"})
        );
    }

    #[test]
    fn trim_reverted_drops_boundary_and_following_messages() {
        let mut rows = vec![
            json!({"id": "msg_1", "type": "user"}),
            json!({"id": "msg_2", "type": "assistant"}),
            json!({"id": "msg_3", "type": "user"}),
            json!({"id": "msg_4", "type": "assistant"}),
        ];
        trim_reverted(&mut rows, "msg_3");
        let ids: Vec<_> = rows.iter().filter_map(|r| r["id"].as_str()).collect();
        assert_eq!(ids, vec!["msg_1", "msg_2"]);
        trim_reverted(&mut rows, "missing");
        assert_eq!(rows.len(), 2);
    }

    #[test]
    fn dialog_replies_carry_the_answered_elsewhere_marker() {
        assert_eq!(
            dialog_reply("p", "not_open", Some("answered"))["settled"],
            "answered"
        );
        assert!(
            dialog_reply("p", "not_open", Some("not_open"))
                .get("settled")
                .is_none()
        );
        assert_eq!(settled(&json!({"state": {"status": "pending"}})), None);
        assert_eq!(settled(&Value::Null), Some("not_open"));
    }

    #[test]
    fn external_form_field_adds_ack_checkbox_and_coerces_to_true() {
        let f = json!({
            "id": "frm_ext",
            "sessionID": "ses_1",
            "title": "OAuth",
            "state": {"status": "pending"},
            "fields": [
                {"key": "ext1", "type": "external", "title": "Approve in browser", "url": "https://example.com/auth"}
            ]
        });
        let d = form_dialog(&f);
        assert_eq!(d["submittable"], true);
        let blocks = d["form"]["sections"][0]["blocks"].as_array().unwrap();
        assert_eq!(blocks[0]["kind"], "link");
        assert_eq!(blocks[1]["kind"], "field");
        assert_eq!(d["form"]["fields"][0]["name"], "ext1");
        assert_eq!(d["form"]["fields"][0]["required"], true);
        // Kotlin single-option checkbox submits "true" (or ["true"]).
        assert_eq!(
            form_answer(&f, &json!({"ext1": "true"})).unwrap(),
            json!({"ext1": true})
        );
        assert_eq!(
            form_answer(&f, &json!({"ext1": ["true"]})).unwrap(),
            json!({"ext1": true})
        );
        assert!(form_answer(&f, &json!({})).is_err(), "ack required");
        assert!(
            form_answer(&f, &json!({"ext1": false})).is_err(),
            "must be true"
        );
    }

    #[test]
    fn shell_message_reads_nested_output_object_and_jobs_map_running() {
        let shell_row = json!({
            "id": "msg_sh",
            "type": "shell",
            "command": "echo hi",
            "output": {"output": "hi\n", "cursor": 3, "size": 3, "truncated": false},
            "time": {"created": 100}
        });
        let p = page(&[shell_row], transcript::Read::Tail, None);
        let blocks = p["entries"][0]["blocks"].as_array().unwrap();
        assert_eq!(blocks[0]["text"], "$ echo hi");
        assert_eq!(blocks[1]["text"], "hi\n");

        let jobs_json = json!({"data": [
            {"kind": "shell", "id": "job_1", "sessionID": "ses_1", "status": "running", "title": "Build", "command": "cargo test", "shellID": "sh_1", "time": {"created": 1000}},
            {"kind": "shell", "id": "job_2", "sessionID": "ses_1", "status": "completed", "command": "ls", "shellID": "sh_2", "time": {"created": 900}},
            {"kind": "subagent", "id": "job_3", "sessionID": "ses_1", "status": "running", "childSessionID": "ses_c", "agent": "explore", "description": "Scan repo", "time": {"created": 1100}}
        ]});
        let st = session_state(&json!({}), &json!([]), &jobs_json, "ses_1");
        let jobs = st["jobs"].as_array().unwrap();
        assert_eq!(jobs.len(), 2);
        assert_eq!(jobs[0]["id"], "job_1");
        assert_eq!(jobs[0]["label"], "Build");
        assert_eq!(jobs[0]["caption"], "cargo test");
        assert_eq!(jobs[1]["id"], "job_3");
        assert_eq!(jobs[1]["label"], "Scan repo");
        assert_eq!(jobs[1]["caption"], "explore");
    }
}
