//! Orca structured chat sessions over SSH.
mod client;
mod view;
use crate::{
    Error, Result,
    agent::Agent,
    backend::{Backend, Outbox, Source},
    chat::ChatHost,
    composer::Refusal,
    delivery, ingress,
    input::Touch,
    session::{self, Config, UiEvent},
    ssh::{self, Exec, PromptSlot},
    theme::Theme,
    transcript::{self, Identity},
    util::lock,
};
use client::Endpoint;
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
/// How often the server is asked for changes when nothing nudges.
const POLL: Duration = Duration::from_secs(3);
/// Consecutive transient refresh failures tolerated before disconnecting.
const MAX_TRANSIENT: u8 = 3;
static NEXT_REQUEST: AtomicU64 = AtomicU64::new(1);

fn next_request_id() -> String {
    format!("orca-r{}", NEXT_REQUEST.fetch_add(1, Ordering::Relaxed))
}

/// One connection to a Orca server over SSH.
#[derive(Debug)]
pub struct Core {
    shared: Arc<Shared>,
    events: Receiver<UiEvent>,
    refresh: Sender<()>,
}

#[derive(Debug)]
struct Shared {
    /// Handle on the SSH stream, so a disconnect ends every channel on it.
    stream: Mutex<Option<UnixStream>>,
    revision: AtomicU64,
    refreshing: Mutex<()>,
    stop: AtomicBool,
    session: String,
    outbox: Outbox,
    exec: Mutex<Option<Exec>>,
    endpoint: Mutex<Option<Endpoint>>,
    focus: Mutex<view::Focus>,
    snapshot: Mutex<view::Snapshot>,
}

impl Shared {
    fn shutdown(&self) {
        if let Some(stream) = lock(&self.stream).take() {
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

    fn call(&self, method: &str, params: Value) -> Result<Value> {
        let (exec, ep) = self.endpoint()?;
        let result = client::call(&exec, &ep, method, &params)?;
        if result["ok"] == false {
            return Err(client::backend_error(
                client::REJECTED,
                result["reason"].as_str().unwrap_or("rejected"),
            ));
        }
        Ok(result)
    }

    fn history(&self, id: &str) -> Result<Value> {
        let mut result = self.call(
            "agentSession.history",
            json!({"sessionId":id,"direction":"tail"}),
        )?;
        Ok(result["page"].take())
    }

    fn mutate(&self, method: &str, id: &str, page: &Value, fields: Value) -> Result<Value> {
        let fence = page["fence"].as_u64().ok_or(Error::BadReply)?;
        self.call(method, client::envelope(method, id, Some(fence), fields)?)
    }

    fn publish_view(&self) {
        let Some(boot) = self.boot() else { return };
        let snapshot = lock(&self.snapshot);
        let revision = self.revision.fetch_add(1, Ordering::Relaxed);
        self.outbox.publish_view(view::render(
            &boot,
            revision,
            &snapshot,
            &mut lock(&self.focus),
        ));
    }

    fn refresh_now(&self) -> Result<()> {
        let _guard = lock(&self.refreshing);
        let snapshot = view::parse_snapshot(
            &self.call("repo.list", json!({}))?,
            &self.call("worktree.list", json!({}))?,
            &self.call("session.tabs.listAll", json!({}))?,
            &self.call("agent.list", json!({}))?,
        );
        *lock(&self.snapshot) = snapshot;
        self.publish_view();
        Ok(())
    }
}

impl Core {
    /// Start connecting to Orca over SSH. Returns immediately; events
    /// arrive on `events`.
    pub(crate) fn connect(config: Config, prompt: PromptSlot) -> Result<Self> {
        let (outbox, events) = Outbox::channel(
            config.options.surface_size.cols,
            config.options.surface_size.rows,
        );
        let (refresh, refresh_rx) = bounded(1);
        let shared = Arc::new(Shared {
            stream: Mutex::default(),
            revision: AtomicU64::new(1),
            refreshing: Mutex::default(),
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
            .name("herdline-orca".into())
            .spawn(move || {
                run_pump(config, prompt, &pump, &refresh_rx);
                pump.shutdown();
                *lock(&pump.exec) = None;
                *lock(&pump.endpoint) = None;
            })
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

/// The host script that starts `orca-ide serve` detached from the SSH command and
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
    // and every RPC channel run over its `Exec`.
    let (stream, exec) =
        match ssh::open_command(config.route, "cat".to_owned(), &shared.stop, Some(prompter)) {
            Ok(b) => b,
            Err(error) => return emit_failure(&shared.outbox, &error),
        };
    *lock(&shared.stream) = Some(stream);
    if shared.stop.load(Ordering::Acquire) {
        return;
    }
    *lock(&shared.exec) = Some(exec.clone());

    match client::discover(&exec) {
        Ok(ep) => *lock(&shared.endpoint) = Some(ep),
        Err(error) => return emit_failure(&shared.outbox, &error),
    }
    if let Err(error) = shared.refresh_now() {
        return emit_failure(&shared.outbox, &error);
    }
    shared.outbox.emit(UiEvent::Connected {
        server_version: "orca".to_owned(),
        backend: "orca",
        capabilities: view::capabilities(),
    });

    let mut failures = 0u8;
    while !shared.stop.load(Ordering::Acquire) {
        match refresh_rx.recv_timeout(POLL) {
            Ok(()) | Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => break,
        }
        if shared.stop.load(Ordering::Acquire) {
            break;
        }
        match shared.refresh_now() {
            Ok(()) => failures = 0,
            Err(error) => {
                failures += 1;
                let fatal = client::is_kind(&error, client::UNAUTHORIZED)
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
        let id = &request.pane;
        let shared = &self.shared;
        let page = shared.history(id)?;
        let reply = match request.op {
            ingress::Op::State => {
                json!({"endpoint":"live","state":{"idle":page["working"]==false,"queued":page["queuedMessages"]}})
            }
            ingress::Op::Status => {
                json!({"endpoint":"live","capabilities":{"send":true,"steer":true,"queue":true,"abort":true,"dialogs":true,"files":false}})
            }
            ingress::Op::Send => {
                if !request.attachments.is_empty() {
                    return Ok(json!({"outcome":"refused","reason":UNSUPPORTED}).to_string());
                }
                let mut fields = json!({"body":{"kind":"message","role":"user","blocks":[{"type":"text","text":request.text}]}});
                if page["working"] == true {
                    fields["delivery"] = json!(if matches!(
                        request.deliver_as,
                        Some(ingress::DeliverAs::Queue)
                    ) {
                        "queue"
                    } else {
                        "steer"
                    });
                }
                match shared.mutate("agentSession.send", id, &page, fields) {
                    Ok(_) => json!({"outcome":"accepted","endpoint":"live"}),
                    Err(e) if client::is_kind(&e, client::REJECTED) => {
                        json!({"outcome":"refused","reason":"host_rejected"})
                    }
                    Err(_) => json!({"outcome":"uncertain","endpoint":"live"}),
                }
            }
            ingress::Op::Abort => {
                json!({"endpoint":"live","aborted":shared.mutate("agentSession.cancel",id,&page,json!({})).is_ok()})
            }
            ingress::Op::Dialogs => dialogs(&page),
            ingress::Op::DialogSubmit | ingress::Op::DialogCancel => {
                let dialog = request.dialog_id.as_deref().unwrap_or_default();
                let submit = request.op == ingress::Op::DialogSubmit;
                let result = if let Some(item) = prompts(&page).find(|i| i["itemId"] == dialog) {
                    let approval = item["body"]["kind"] == "approval";
                    let choice = request.answer.as_ref().and_then(|a| a["decision"].as_str());
                    let option = array(&item["body"]["options"]).find(|o| {
                        if submit {
                            choice.is_some_and(|c| o["id"] == c)
                        } else {
                            approval && o["intent"] == "reject_once"
                        }
                    });
                    if let Some(option) = option {
                        let method = if approval {
                            "agentSession.respondToApproval"
                        } else {
                            "agentSession.respondToQuestion"
                        };
                        let fields = json!({"itemId":dialog,"expectedRevision":item["revision"],"optionId":option["id"]});
                        match shared.mutate(method, id, &page, fields) {
                            Ok(_) if submit => "submitted",
                            Ok(_) => "cancelled",
                            Err(e) if client::is_kind(&e, client::REJECTED) => "invalid",
                            Err(_) => "doubt",
                        }
                    } else {
                        "invalid"
                    }
                } else {
                    "not_open"
                };
                json!({"endpoint":"live","dialogId":dialog,"result":result})
            }
            _ => json!({"endpoint":"live","unsupported":true}),
        };
        if !matches!(
            request.op,
            ingress::Op::State | ingress::Op::Status | ingress::Op::Dialogs
        ) {
            self.check_liveness();
        }
        Ok(reply.to_string())
    }

    fn stop(&self, exec: &Exec, request: &ingress::Request) -> String {
        self.other_agent(exec, request.clone()).unwrap_or_else(|_| {
            json!({"endpoint":"unusable","reason":"orca_stop_failed"}).to_string()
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
        let snapshot = lock(&self.shared.snapshot);
        let Some(chat) = snapshot.chats.iter().find(|c| c.session == pane) else {
            return Ok(None);
        };
        let agent = Agent::parse_ignore_case(&chat.agent).unwrap_or(Agent::Omp);
        let pid = lock(&self.shared.endpoint).as_ref().map(|ep| ep.pid);
        Ok(Some(Identity {
            pane_id: pane.to_owned(),
            terminal_id: pane.to_owned(),
            pid,
            path: pane.to_owned(),
            agent,
            source: "orca:server".to_owned(),
            kind: "id".to_owned(),
            start: None,
        }))
    }

    fn transcript_source(&self, _pane: &str, _expect: Option<&Identity>) -> Result<Option<Source>> {
        Ok(None)
    }

    fn transcript(&self, request: &str) -> Result<String> {
        let req: transcript::Request = serde_json::from_str(request)?;
        let identity = self.instance_now(&req.pane)?.ok_or(Error::PaneGone)?;
        let mut page = self.shared.history(&req.pane)?;
        let mut items = Vec::new();
        loop {
            items.append(page["items"].as_array_mut().ok_or(Error::BadReply)?);
            if page["hasOlder"] != true {
                break;
            }
            let cursor = &page["window"]["oldest"];
            if cursor.is_null() {
                return Err(Error::BadReply);
            }
            let mut result = self.shared.call(
                "agentSession.history",
                json!({"sessionId":req.pane,"direction":"before","cursor":cursor}),
            )?;
            if result["page"]["window"]["oldest"] == *cursor {
                return Err(Error::BadReply);
            }
            page = result["page"].take();
        }
        Ok(transcript_page(identity, items).to_string())
    }

    // Orca owns the endpoint even for OMP and Pi sessions.
    fn ingress(&self, request: &str) -> Result<String> {
        let req: ingress::Request = serde_json::from_str(request)?;
        if req.session != self.session()
            || self.boot().as_deref() != Some(&req.boot)
            || self.instance_now(&req.pane)?.as_ref() != Some(&req.instance)
        {
            return Ok(delivery::refused(Refusal::BootChanged));
        }
        if req.op == ingress::Op::Send && crate::hold::holds().is_held(&req.target()) {
            return Ok(delivery::refused(Refusal::Unsettled));
        }
        self.other_agent(&self.exec().ok_or(Error::NotReady)?, req)
    }

    fn composer_check(&self, pane: &str, _viewport: Option<&str>) -> Result<String> {
        let snapshot = lock(&self.shared.snapshot);
        let item = snapshot.chats.iter().find(|c| c.session == pane);
        let status = item.map(|c| match c.status {
            "working" | "running" | "busy" => "working",
            "blocked" | "waiting" => "blocked",
            "error" => "error",
            _ => "idle",
        });
        let check = crate::composer::endpoint_check(
            self.shared.boot(),
            item.is_some(),
            item.map(|c| c.agent.clone()),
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
        let shared = Arc::clone(&self.shared);
        let refresh = self.refresh.clone();
        let method = method.to_owned();
        let request_id = id.clone();
        thread::Builder::new()
            .name("herdline-orca-req".into())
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
                        reason: reason.to_string(),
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

fn tab_request(shared: &Shared, method: &str, params: &Value) -> Result<Value> {
    let field = |key: &'static str| {
        params[key]
            .as_str()
            .filter(|s| !s.trim().is_empty())
            .ok_or(Error::InvalidRequest(key))
    };
    match method {
        "pane.focus" => {
            lock(&shared.focus).pane = Some(field("pane_id")?.to_owned());
            shared.publish_view();
        }
        "tab.create" => {
            let worktree = field("workspace_id")?;
            let id = client::uuid()?;
            let agent = lock(&shared.snapshot)
                .chats
                .iter()
                .find(|c| c.worktree == worktree)
                .map_or_else(|| "omp".to_owned(), |c| c.agent.clone());
            let create = "agentSession.create";
            shared.call(
                create,
                client::envelope(
                    create,
                    &id,
                    None,
                    json!({"worktree":worktree,"agent":agent}),
                )?,
            )?;
            if let Ok(name) = field("label") {
                shared.call("agentSession.rename", json!({"sessionId":id,"name":name}))?;
            }
            shared.refresh_now()?;
            return Ok(
                json!({"result":{"tab":{"tab_id":id},"root_pane":{"pane_id":id,"terminal_id":id}}}),
            );
        }
        "tab.close" => {
            shared.call("agentSession.close", json!({"sessionId":field("tab_id")?}))?;
        }
        "tab.rename" => {
            shared.call("agentSession.rename",json!({"sessionId":field("tab_id")?,"name":field("label").or_else(|_|field("title"))?}))?;
        }
        _ => return Err(Error::UnknownMethod(UNSUPPORTED.to_owned())),
    }
    Ok(json!({"ok":true}))
}

fn array(v: &Value) -> impl Iterator<Item = &Value> {
    v.as_array().into_iter().flatten()
}

fn prompts(page: &Value) -> impl Iterator<Item = &Value> {
    array(&page["items"]).filter(|i| {
        matches!(i["body"]["kind"].as_str(), Some("approval" | "question"))
            && array(&page["actionablePromptIds"]).any(|id| id == &i["itemId"])
    })
}

fn dialogs(page: &Value) -> Value {
    let all:Vec<_>=prompts(page).map(|i|{
        let body=&i["body"];
        let approval=body["kind"]=="approval";
        let options:Vec<_>=array(&body["options"]).map(|o|json!({"value":o["id"],"label":[{"text":o["label"]}]})).collect();
        let cancel=approval && array(&body["options"]).any(|o|o["intent"]=="reject_once");
        json!({"dialogId":i["itemId"],"kind":if approval{"permission"}else{"form"},"title":if approval{&body["title"]}else{&body["question"]},"submittable":!options.is_empty(),"cancellable":cancel,
        "form":{"sections":[],"fields":[{"kind":"choice","name":"decision","required":true,"label":[{"text":body["detail"].as_str().unwrap_or_default()}],"options":options}],"hidden":[]}})
    }).collect();
    json!({"endpoint":"live","dialogs":all,"more":false})
}

fn transcript_page(identity: Identity, mut items: Vec<Value>) -> Value {
    use transcript::{Block, Entry, Kind};
    items.sort_by_key(|i| {
        (
            i["sequence"].as_u64(),
            i["sequenceIndex"].as_u64().unwrap_or(0),
        )
    });
    let mut entries = Vec::new();
    for item in items {
        let body = &item["body"];
        let mut blocks = Vec::new();
        for b in array(&body["blocks"]).chain(std::iter::once(body)) {
            let text = |key: &str| b[key].as_str().unwrap_or_default().to_owned();
            let call_id = || {
                b["callId"]
                    .as_str()
                    .or_else(|| item["itemId"].as_str())
                    .unwrap_or_default()
                    .to_owned()
            };
            match b["type"].as_str().or_else(|| b["kind"].as_str()) {
                Some("text" | "status") => blocks.push(Block::Text {
                    text: text("text"),
                    truncated: false,
                }),
                Some("tool-call") => blocks.push(Block::ToolCall {
                    call_id: call_id(),
                    name: text("name"),
                    args: b["input"].to_string(),
                    intent: None,
                    truncated: false,
                }),
                Some("tool-result") => blocks.push(Block::ToolResult {
                    call_id: call_id(),
                    name: text("name"),
                    text: text("output"),
                    is_error: b["isError"] == true,
                    images: vec![],
                    truncated: false,
                    exit_code: None,
                    answers: vec![],
                    timed_out: false,
                    subagents: vec![],
                }),
                _ => {}
            }
        }
        if blocks.is_empty() {
            continue;
        }
        let offset = entries.len() as u64;
        entries.push(Entry {
            id: item["itemId"].as_str().map(str::to_owned),
            parent_id: None,
            offset,
            end: offset + 1,
            kind: Kind::Message,
            role: Some(body["role"].as_str().unwrap_or("assistant").to_owned()),
            blocks,
            timestamp: item["observedAt"].as_u64(),
            usage: None,
            stop_reason: None,
            steer: None,
            subagent_ends: vec![],
            model: None,
            provider: None,
        });
    }
    let n = entries.len();
    json!({"outcome":"ok","identity":identity,"entries":entries,"size":n,"start":0,"end":n,"has_older":false,"reset":false})
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn history_orders_pages_and_counts_only_visible_rows() {
        let identity = Identity {
            pane_id: "s".into(),
            terminal_id: "s".into(),
            pid: Some(7),
            path: "s".into(),
            agent: Agent::Omp,
            source: "orca:server".into(),
            kind: "id".into(),
            start: None,
        };
        let row = |seq: u64, role: &str, text: &str| json!({"sequence":seq,"itemId":role,"body":{"kind":"message","role":role,"blocks":[{"type":"text","text":text}]}});
        let mut page = transcript_page(
            identity.clone(),
            vec![
                row(3, "assistant", "ok"),
                json!({"sequence":2,"body":{"kind":"turn"}}),
                row(1, "user", "hi"),
            ],
        );
        let entries = page["entries"].take();
        assert_eq!(entries[0]["blocks"][0]["text"], "hi");
        assert_eq!(entries[1]["role"], "assistant");
        assert_eq!(entries[1]["offset"], 1);
        assert_eq!(
            page,
            json!({"outcome":"ok","identity":identity,"entries":null,"size":2,"start":0,"end":2,"has_older":false,"reset":false})
        );
    }
    #[test]
    fn stale_approvals_are_not_offered() {
        let prompt = |id: &str| json!({"itemId":id,"body":{"kind":"approval","title":"Run?","options":[{"id":"no","label":"Reject","intent":"reject_once"}]}});
        let reply = dialogs(
            &json!({"items":[prompt("old"),prompt("current")],"actionablePromptIds":["current"]}),
        );
        assert_eq!(reply["dialogs"][0]["dialogId"], "current");
        assert_eq!(
            reply["dialogs"][0]["form"]["fields"][0]["options"][0]["value"],
            "no"
        );
        assert!(reply["dialogs"][1].is_null());
    }
}
