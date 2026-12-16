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
/// Messages fetched per read; a session's messages are append-only, so a
/// message's index from the oldest is its stable offset.
const FETCH: usize = 1000;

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
        let mut focus = lock(&self.focus);
        let rendered = view::render(&boot, &sessions, &mut focus);
        drop(focus);
        self.outbox.publish_view(rendered);
    }

    fn refresh_now(&self) -> Result<()> {
        let (exec, ep) = self.endpoint()?;
        let sessions_res = client::request(&exec, &ep, "GET", "/api/session?limit=100", None)?;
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
            closers: Mutex::default(),
            stop: Arc::clone(&stop),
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
                    json!({"endpoint": "live", "state": session_state(&active, sid)})
                } else {
                    json!({"endpoint": "absent"})
                }
            }
            ingress::Op::Status => {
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
                if !request.attachments.is_empty() {
                    return Ok(json!({"outcome": "refused", "reason": UNSUPPORTED}).to_string());
                }
                let mut body = json!({
                    "id": request.id,
                    "text": request.text,
                });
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
                // OpenCode's permission and form shapes are not Chat dialogs:
                // say so with `more` rather than show a list that hides them.
                let pending = |res: &client::HttpResponse| {
                    let body = res.json().unwrap_or_else(|_| json!([]));
                    let list = body.get("data").unwrap_or(&body);
                    (200..300).contains(&res.status)
                        && list.as_array().is_some_and(|a| !a.is_empty())
                };
                json!({
                    "endpoint": "live",
                    "dialogs": [],
                    "more": pending(&perm) || pending(&form),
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
        if !valid_id(&req.pane) {
            return Err(Error::BadReply);
        }
        let (exec, ep) = self.shared.endpoint()?;
        let res = client::request(
            &exec,
            &ep,
            "GET",
            &format!("/api/session/{}/message?limit={FETCH}", req.pane),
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
            .map(Vec::as_slice)
            .unwrap_or_default();
        let identity = self.instance_now(&req.pane)?;
        Ok(page(rows, req.read, identity).to_string())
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

/// Whether `sid` is working (any `/api/session/active` entry) or idle. The
/// server holds no queue the app could withdraw, so `queued` is empty.
fn session_state(active: &Value, sid: &str) -> Value {
    let map = active
        .get("data")
        .and_then(Value::as_object)
        .or_else(|| active.as_object());
    json!({"idle": map.is_none_or(|m| !m.contains_key(sid)), "queued": []})
}

/// Run one tab request against the server; the error is the reason text.
fn tab_request(
    shared: &Shared,
    method: &str,
    params: &Value,
) -> std::result::Result<Value, String> {
    let fail = |e: Error| e.to_string();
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
            let body = params
                .get("cwd")
                .and_then(Value::as_str)
                .map(|dir| json!({"location": {"directory": dir}}))
                .unwrap_or_else(|| json!({}));
            let res = call("POST", "/api/session", Some(&body))?;
            let created = res.json().map_err(fail)?;
            let id = created
                .pointer("/data/id")
                .or_else(|| created.get("id"))
                .and_then(Value::as_str)
                .filter(|id| valid_id(id))
                .ok_or_else(|| "bad_reply".to_owned())?;
            Ok(json!({"result": {
                "tab": {"tab_id": id},
                "root_pane": {"pane_id": id, "terminal_id": id},
            }}))
        }
        "tab.close" => {
            call("DELETE", &format!("/api/session/{}", tab()?), None)?;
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
                (false, from, size)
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

fn entry(row: &Value, idx: usize) -> Option<Entry> {
    let role = row
        .pointer("/info/role")
        .or_else(|| row.get("role"))
        .and_then(Value::as_str)
        .unwrap_or("assistant");
    let id = row
        .pointer("/info/id")
        .or_else(|| row.get("id"))
        .and_then(Value::as_str)
        .map(str::to_owned)
        .unwrap_or_else(|| format!("m-{idx}"));
    let mut blocks = Vec::new();
    let mut text = |t: Option<&str>| {
        if let Some(t) = t.filter(|t| !t.is_empty()) {
            blocks.push(Block::Text {
                text: t.to_owned(),
                truncated: false,
            });
        }
    };
    if let Some(parts) = row.get("parts").and_then(Value::as_array) {
        for part in parts {
            text(part.get("text").and_then(Value::as_str));
        }
    } else {
        text(row.get("text").and_then(Value::as_str));
    }
    if blocks.is_empty() {
        return None;
    }
    let pos = idx as u64;
    Some(Entry {
        id: Some(id),
        parent_id: None,
        offset: pos,
        end: pos + 1,
        kind: Kind::Message,
        role: Some(role.to_owned()),
        blocks,
        timestamp: None,
        usage: None,
        stop_reason: None,
        steer: None,
        subagent_ends: Vec::new(),
        model: None,
        provider: None,
    })
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    fn rows(n: usize) -> Vec<Value> {
        (0..n)
            .map(|i| json!({"info": {"id": format!("m{i}"), "role": "user"}, "parts": [{"text": format!("t{i}")}]}))
            .collect()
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
        assert_eq!(
            session_state(&active, "ses_1"),
            json!({"idle": false, "queued": []})
        );
        assert_eq!(
            session_state(&active, "ses_2"),
            json!({"idle": true, "queued": []})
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
        };
        // Not connected: refused as not ready, never a silent ok.
        assert!(tab_request(&shared, "tab.close", &json!({"tab_id": "a/b"})).is_err());
        assert!(tab_request(&shared, "tab.rename", &json!({"tab_id": "x", "label": "y"})).is_err());
    }
}
