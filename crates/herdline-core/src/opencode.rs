//! The `opencode` backend: talks directly to an OpenCode v2 server
//! (`opencode serve --service`) over the route's SSH session using
//! [`Exec::connect`] (HTTP/1.1 + SSE), without needing Herdr, herdr-core, or
//! Tern. Each top-level OpenCode session is one Chat-only tab and pane.

pub(crate) mod client;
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
    transcript::{self, Block, Entry, Identity, Kind},
    util::lock,
};
use crossbeam_channel::{Receiver, Sender, bounded};
use herdr_client::{ConnectOptions, protocol::ClientPaneInputEvent};
use serde_json::{Value, json};
use std::{
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
    },
    thread,
    time::Duration,
};

const UNSUPPORTED: &str = "unsupported_backend";
const REFRESH_DEBOUNCE: Duration = Duration::from_millis(120);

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
    session: String,
    outbox: Outbox,
    exec: Mutex<Option<Exec>>,
    endpoint: Mutex<Option<client::Endpoint>>,
    focus: Mutex<view::Focus>,
    sessions: Mutex<Vec<view::SessionItem>>,
}

impl Shared {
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
        let mut focus = lock(&self.focus);
        let rendered = view::render(&boot, &sessions, &mut focus);
        drop(focus);
        self.outbox.publish_view(rendered);
    }

    fn refresh_now(&self) -> Result<()> {
        let (exec, ep) = self.endpoint()?;
        let sessions_res = client::request(&exec, &ep, "GET", "/api/session?limit=100", None)?;
        if !(200..300).contains(&sessions_res.status) {
            return Err(Error::OpenCodeNotRunning);
        }
        let active_res = client::request(&exec, &ep, "GET", "/api/session/active", None)?;
        let active_json = if (200..300).contains(&active_res.status) {
            active_res.json().unwrap_or_else(|_| json!({}))
        } else {
            json!({})
        };
        let parsed = view::parse_sessions(&sessions_res.json()?, &active_json);
        *lock(&self.sessions) = parsed;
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
            session: config.route.session.clone(),
            outbox,
            exec: Mutex::new(None),
            endpoint: Mutex::new(None),
            focus: Mutex::new(view::Focus::default()),
            sessions: Mutex::new(Vec::new()),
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
    let _ = thread::Builder::new()
        .name("herdline-opencode-sse".into())
        .spawn(move || {
            if let Ok(mut reader) = client::open_sse(&sse_exec, &sse_ep) {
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

    while !stop.load(Ordering::Relaxed) {
        match refresh_rx.recv_timeout(Duration::from_secs(15)) {
            Ok(()) => {
                thread::sleep(REFRESH_DEBOUNCE);
                while refresh_rx.try_recv().is_ok() {}
                if shared.refresh_now().is_err() && !stop.load(Ordering::Relaxed) {
                    shared.outbox.emit(UiEvent::Disconnected {
                        reason: "opencode_not_running".to_owned(),
                    });
                    break;
                }
            }
            Err(crossbeam_channel::RecvTimeoutError::Timeout) => {
                if shared.refresh_now().is_err() && !stop.load(Ordering::Relaxed) {
                    shared.outbox.emit(UiEvent::Disconnected {
                        reason: "opencode_not_running".to_owned(),
                    });
                    break;
                }
            }
            Err(crossbeam_channel::RecvTimeoutError::Disconnected) => break,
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
        let result = match request.op {
            ingress::Op::State | ingress::Op::Status => {
                let res = client::request(exec, &ep, "GET", &format!("/api/session/{sid}"), None)?;
                if (200..300).contains(&res.status) {
                    json!({
                        "endpoint": "live",
                        "capabilities": {
                            "send": true,
                            "steer": true,
                            "queue": true,
                            "abort": true,
                            "dialogs": true,
                            "files": true,
                        }
                    })
                } else {
                    json!({"endpoint": "absent"})
                }
            }
            ingress::Op::Send => {
                let mut body = json!({
                    "id": request.id,
                    "text": request.text,
                });
                if let Some(mode) = request.deliver_as {
                    body["delivery"] = json!(match mode {
                        ingress::DeliverAs::Auto => "auto",
                        ingress::DeliverAs::Steer => "steer",
                        ingress::DeliverAs::Queue => "queue",
                    });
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
                if (200..300).contains(&res.status) {
                    json!({"endpoint": "live", "aborted": true})
                } else {
                    json!({"endpoint": "live", "aborted": false})
                }
            }
            ingress::Op::Dialogs => {
                let perm = client::request(
                    exec,
                    &ep,
                    "GET",
                    &format!("/api/session/{sid}/permission"),
                    None,
                )?;
                let form =
                    client::request(exec, &ep, "GET", &format!("/api/session/{sid}/form"), None)?;
                json!({
                    "endpoint": "live",
                    "permissions": perm.json().unwrap_or_else(|_| json!([])),
                    "forms": form.json().unwrap_or_else(|_| json!([])),
                })
            }
            _ => json!({"endpoint": "live", "unsupported": true}),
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
        let (exec, ep) = self.shared.endpoint()?;
        let res = client::request(
            &exec,
            &ep,
            "GET",
            &format!("/api/session/{}/message?limit=100", req.pane),
            None,
        )?;
        if !(200..300).contains(&res.status) {
            return Ok(serde_json::to_string(&transcript::Answer::from(
                transcript::Stop::Pending,
            ))?);
        }
        let body = res.json()?;
        let rows = body
            .get("data")
            .and_then(Value::as_array)
            .or_else(|| body.as_array())
            .cloned()
            .unwrap_or_default();
        let mut entries = Vec::with_capacity(rows.len());
        for (idx, row) in rows.iter().enumerate() {
            let role = row
                .pointer("/info/role")
                .or_else(|| row.get("role"))
                .and_then(Value::as_str)
                .unwrap_or("assistant");
            let kind = Kind::Message;
            let id = row
                .pointer("/info/id")
                .or_else(|| row.get("id"))
                .and_then(Value::as_str)
                .map(str::to_owned)
                .unwrap_or_else(|| format!("m-{idx}"));
            let mut blocks = Vec::new();
            if let Some(parts) = row.get("parts").and_then(Value::as_array) {
                for part in parts {
                    if let Some(text) = part.get("text").and_then(Value::as_str)
                        && !text.is_empty()
                    {
                        blocks.push(Block::Text {
                            text: text.to_owned(),
                            truncated: false,
                        });
                    }
                }
            } else if let Some(text) = row.get("text").and_then(Value::as_str)
                && !text.is_empty()
            {
                blocks.push(Block::Text {
                    text: text.to_owned(),
                    truncated: false,
                });
            }
            if !blocks.is_empty() {
                let pos = idx as u64;
                entries.push(Entry {
                    id: Some(id),
                    parent_id: None,
                    offset: pos,
                    end: pos + 1,
                    kind,
                    role: Some(role.to_owned()),
                    blocks,
                    timestamp: None,
                    usage: None,
                    stop_reason: None,
                    steer: None,
                    subagent_ends: Vec::new(),
                    model: None,
                    provider: None,
                });
            }
        }
        let identity = self.instance_now(&req.pane)?;
        let answer = json!({
            "outcome": "ok",
            "identity": identity,
            "entries": entries,
            "has_older": false,
            "cursor": rows.len(),
        });
        Ok(answer.to_string())
    }

    fn composer_check(&self, _pane: &str, _viewport: Option<&str>) -> Result<String> {
        Ok(delivery::refused(Refusal::UnsupportedProgram))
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
        let id = format!("oc-req-{}", method);
        match method {
            "pane.focus" => {
                if let Some(pane) = params.get("pane_id").and_then(Value::as_str) {
                    lock(&self.shared.focus).pane = Some(pane.to_owned());
                    self.shared.publish_view();
                }
                self.shared.outbox.emit(UiEvent::Response {
                    request_id: id.clone(),
                    response: json!({"ok": true}),
                });
            }
            "tab.create" => {
                let (exec, ep) = self.shared.endpoint()?;
                let body = params
                    .get("cwd")
                    .and_then(Value::as_str)
                    .map(|dir| json!({"location": {"directory": dir}}))
                    .unwrap_or_else(|| json!({}));
                let res = client::request(&exec, &ep, "POST", "/api/session", Some(&body))?;
                let _ = self.refresh.try_send(());
                self.shared.outbox.emit(UiEvent::Response {
                    request_id: id.clone(),
                    response: res.json().unwrap_or_else(|_| json!({"ok": true})),
                });
            }
            "tab.close" => {
                let (exec, ep) = self.shared.endpoint()?;
                if let Some(tab) = params.get("tab_id").and_then(Value::as_str) {
                    let _ =
                        client::request(&exec, &ep, "DELETE", &format!("/api/session/{tab}"), None);
                    let _ = self.refresh.try_send(());
                }
                self.shared.outbox.emit(UiEvent::Response {
                    request_id: id.clone(),
                    response: json!({"ok": true}),
                });
            }
            "tab.rename" => {
                let (exec, ep) = self.shared.endpoint()?;
                if let (Some(tab), Some(title)) = (
                    params.get("tab_id").and_then(Value::as_str),
                    params.get("title").and_then(Value::as_str),
                ) {
                    let _ = client::request(
                        &exec,
                        &ep,
                        "PATCH",
                        &format!("/api/session/{tab}"),
                        Some(&json!({"title": title})),
                    );
                    let _ = self.refresh.try_send(());
                }
                self.shared.outbox.emit(UiEvent::Response {
                    request_id: id.clone(),
                    response: json!({"ok": true}),
                });
            }
            _ => {
                self.shared.outbox.emit(UiEvent::Rejected {
                    request_id: Some(id.clone()),
                    reason: UNSUPPORTED.to_owned(),
                });
            }
        }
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
        self.stop.store(true, Ordering::Relaxed);
    }
}
