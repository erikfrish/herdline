//! A live link to an omp-native panel's host, over the Tern Surface Protocol:
//! the host (`host.ts` of the omp-native mod) holds omp's UI as documents of
//! semantic nodes and speaks newline JSON on a loopback port. The link opens
//! a tunnel to that port over the bridge's SSH session, authenticates with
//! the token in the host's state file, and keeps the documents up to date on
//! a reader thread. The UI polls [`Link::poll`] with the last revision it
//! saw and gets the live view as JSON; it answers with [`Link::send`].

mod doc;

use crate::util::lock;
use crate::{ssh::Exec, transcript};
use doc::Doc;
use herdr_client::shell_quote;
use serde_json::{Map, Value, json};
use std::{
    collections::BTreeMap,
    io::{BufRead, BufReader, Read, Write},
    os::unix::net::UnixStream,
    sync::{Arc, Condvar, Mutex},
    thread,
    time::{Duration, Instant},
};

/// Reading the state file takes this long at most.
const STATE_WAIT: Duration = Duration::from_secs(10);
/// A state file is a few small fields.
const STATE_LIMIT: usize = 4096;
/// A host line longer than this is a broken or hostile host.
const MAX_LINE: u64 = 1 << 22;
/// A write to the host that takes longer than this is a lost link.
const WRITE_WAIT: Duration = Duration::from_secs(5);
/// The newest children of `main` that may be live cards.
const CARD_WINDOW: usize = 6;

/// What a link was opened for: a different one means a different omp.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Instance {
    identity: transcript::Identity,
    session_id: String,
    host_state: Option<String>,
}

impl Instance {
    pub fn of(core: &transcript::Core) -> Self {
        Self {
            identity: core.identity.clone(),
            session_id: core.session_id.clone(),
            host_state: core.host_state.clone(),
        }
    }
}

/// `{port, token}` of a host's state file, refusing anything but a
/// loopback listener and a plain token.
pub fn parse_state(text: &str) -> Result<(u16, String), &'static str> {
    let state: Value = serde_json::from_str(text).map_err(|_| "bad_state")?;
    let port = state["port"]
        .as_u64()
        .and_then(|port| u16::try_from(port).ok())
        .filter(|port| *port != 0)
        .ok_or("bad_state")?;
    let token = state["token"]
        .as_str()
        .filter(|token| {
            !token.is_empty()
                && token.len() <= 128
                && token
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
        })
        .ok_or("bad_state")?;
    match state.get("host") {
        None | Some(Value::Null) => {}
        Some(Value::String(host)) if matches!(host.as_str(), "127.0.0.1" | "localhost" | "::1") => {
        }
        Some(_) => return Err("bad_state"),
    }
    Ok((port, token.to_owned()))
}

#[derive(Debug)]
struct Surface {
    id: String,
    inline: bool,
    open: bool,
    doc: Doc,
}

impl Surface {
    fn of(wire: &Value) -> Option<Self> {
        let id = wire["id"].as_str()?;
        Some(Self {
            id: id.to_owned(),
            inline: wire["mode"].as_str() != Some("screen"),
            open: wire["open"].as_bool() != Some(false),
            doc: Doc::from_snapshot(id, &wire["doc"]),
        })
    }
}

/// Everything the host has told this link, as of revision `rev`.
#[derive(Debug, Default)]
struct State {
    rev: u64,
    surfaces: Vec<Surface>,
    status: String,
    title: String,
    exited: Option<i64>,
    blobs: BTreeMap<String, Value>,
    /// Why the link ended, once it has.
    error: Option<&'static str>,
    /// The host's newest answers to prompts, by request id: `None` when it
    /// took the prompt, else its reason.
    answers: Vec<(String, Option<String>)>,
}

/// Answers kept; a prompt waits for its own within seconds.
const ANSWERS_KEPT: usize = 64;

impl State {
    /// Applies one host message; true when anything the view shows may have
    /// changed.
    fn apply(&mut self, message: &Value) -> bool {
        match message["t"].as_str().unwrap_or_default() {
            "snap" => {
                self.surfaces = message["surfaces"]
                    .as_array()
                    .into_iter()
                    .flatten()
                    .filter_map(Surface::of)
                    .collect();
                self.blobs = message["blobs"]
                    .as_object()
                    .map(|blobs| blobs.iter().map(|(k, v)| (k.clone(), v.clone())).collect())
                    .unwrap_or_default();
                self.title = message["title"].as_str().unwrap_or_default().to_owned();
                self.status = message["status"].as_str().unwrap_or_default().to_owned();
                self.exited = message["exited"].as_i64();
            }
            "o" => {
                let Some(surface) = Surface::of(&message["sf"]) else {
                    return false;
                };
                match self.surfaces.iter_mut().find(|s| s.id == surface.id) {
                    Some(old) => *old = surface,
                    None => self.surfaces.push(surface),
                }
            }
            "x" => {
                let Some(at) = self
                    .surfaces
                    .iter()
                    .position(|s| Some(s.id.as_str()) == message["id"].as_str())
                else {
                    return false;
                };
                if message["keep"].as_bool().unwrap_or(false) {
                    self.surfaces[at].open = false;
                } else {
                    self.surfaces.remove(at);
                }
            }
            "f" => {
                let Some(surface) = self
                    .surfaces
                    .iter_mut()
                    .find(|s| Some(s.id.as_str()) == message["sf"].as_str())
                else {
                    return false;
                };
                surface.doc.apply_ops(&message["ops"]);
            }
            "status" => self.status = message["status"].as_str().unwrap_or_default().to_owned(),
            "title" => self.title = message["title"].as_str().unwrap_or_default().to_owned(),
            "exit" => self.exited = Some(message["code"].as_i64().unwrap_or(0)),
            "blob" => {
                let Some(id) = message["id"].as_str() else {
                    return false;
                };
                self.blobs.insert(id.to_owned(), message["path"].clone());
            }
            "prompt" | "stop" => {
                let Some(id) = message["id"].as_str() else {
                    return false;
                };
                let took = message["ok"].as_bool() == Some(true);
                let reason = (!took).then(|| message["reason"].as_str().unwrap_or("").to_owned());
                if self.answers.len() == ANSWERS_KEPT {
                    self.answers.remove(0);
                }
                self.answers.push((id.to_owned(), reason));
            }
            _ => return false,
        }
        true
    }

    /// The surface on screen: an open screen surface covers the inline one.
    fn active(&self) -> Option<&Surface> {
        let mut inline = None;
        for surface in self.surfaces.iter().filter(|s| s.open) {
            if !surface.inline {
                return Some(surface);
            }
            inline = Some(surface);
        }
        inline.or_else(|| self.surfaces.last())
    }

    /// The open surface's id, where the host takes events.
    fn open_surface(&self) -> Option<&str> {
        self.active().filter(|s| s.open).map(|s| s.id.as_str())
    }

    /// The live view the UI draws, as the contract JSON.
    fn view(&self) -> Value {
        let active = self.active();
        let region = |name: &str| active.and_then(|s| s.doc.wire(name));
        let cards: Vec<Value> = active
            .map(|s| {
                let main = s.doc.children("main");
                main[main.len().saturating_sub(CARD_WINDOW)..]
                    .iter()
                    .filter(|id| s.doc.any(id, &live))
                    .cloned()
                    // An older omp asks by replacing the composer in the dock.
                    .chain(s.doc.with_role_below("dock", ASK_EDITOR))
                    .filter_map(|id| s.doc.wire(&id))
                    .collect()
            })
            .unwrap_or_default();
        let toasts: Vec<Value> = active
            .map(|s| {
                let main = s.doc.children("main");
                let recent = main[main.len().saturating_sub(CARD_WINDOW)..].iter();
                recent
                    .chain(s.doc.children("layer"))
                    .chain(s.doc.children("dock"))
                    .filter(|id| s.doc.role(id).is_some_and(is_toast))
                    .filter_map(|id| s.doc.wire(id))
                    .collect()
            })
            .unwrap_or_default();
        let jobs = active
            .filter(|s| s.open && self.exited.is_none())
            .map(jobs)
            .unwrap_or_default();
        json!({
            "rev": self.rev,
            "available": true,
            "open": active.is_some_and(|s| s.open),
            "surface": self.open_surface(),
            "status": self.status,
            "title": self.title,
            "exited": self.exited,
            "dock": region("dock"),
            "layer": region("layer"),
            "cards": cards,
            "toasts": toasts,
            "jobs": jobs,
            "focus": active.and_then(|s| s.doc.focus.as_deref()),
            "error": self.error,
        })
    }
}

/// Role of omp's row of job tiles (a wait card, a HUD hovercard).
const JOB_TILES: &str = "omp.job.tiles";
/// Role of one job's card in omp's tray.
const TRAY_CARD: &str = "omp.tray.card";

/// A tile of a job that still runs: any `omp.job.tile` not in a terminal
/// tone or status.
fn running_tile(kind: &str, props: &Map<String, Value>) -> bool {
    let text = |key| props.get(key).and_then(Value::as_str);
    kind == "col"
        && text("role") == Some("omp.job.tile")
        && !matches!(text("tone"), Some("success" | "error" | "muted"))
        && !matches!(
            text("status"),
            Some("done" | "failed" | "cancelled" | "exited")
        )
}

/// The role of a prop node.
fn prop_role(node: &Value) -> Option<&str> {
    node["p"]["role"].as_str()
}

/// Outermost prop nodes below `node` (itself included) with `role`.
fn prop_nodes_with_role<'a>(node: &'a Value, role: &str, out: &mut Vec<&'a Value>) {
    if prop_role(node) == Some(role) {
        out.push(node);
        return;
    }
    for child in node["c"].as_array().into_iter().flatten() {
        prop_nodes_with_role(child, role, out);
    }
}

/// The live background jobs of a surface, as omp draws them, from the
/// richest source it has: the job cards of its tray, else the tiles of a HUD
/// pill's hovercard (running jobs), else running tiles of a wait card in the
/// newest cards of `main`, the dock or the layer.
fn jobs(surface: &Surface) -> Vec<Value> {
    let doc = &surface.doc;
    let tray: Vec<Value> = doc
        .with_role_below("dock", TRAY_CARD)
        .iter()
        .filter(|id| doc.prop(id, "item").and_then(Value::as_str) == Some("job"))
        .filter_map(|id| doc.wire(id))
        .collect();
    if !tray.is_empty() {
        return tray;
    }
    let mut hover = Vec::new();
    for card in doc.props_below("dock", "hovercard") {
        prop_nodes_with_role(card, JOB_TILES, &mut hover);
    }
    if !hover.is_empty() {
        // Hovercards already use the wire shape without ids. They are display-only.
        return hover.into_iter().cloned().collect();
    }
    let main = doc.children("main");
    let mut ids: Vec<String> = Vec::new();
    for id in &main[main.len().saturating_sub(CARD_WINDOW)..] {
        if doc.role(id) == Some(JOB_TILES) {
            ids.push(id.clone());
        } else {
            ids.extend(doc.with_role_below(id, JOB_TILES));
        }
    }
    ids.extend(doc.with_role_below("dock", JOB_TILES));
    ids.extend(doc.with_role_below("layer", JOB_TILES));
    ids.iter()
        .filter(|id| doc.any(id, &running_tile))
        .filter_map(|id| doc.wire(id))
        .collect()
}

/// Role of the ask an older omp draws in place of the composer.
const ASK_EDITOR: &str = "omp.editor.ask";

/// Roles of a transient notice: shown once as a snackbar, by node id.
fn is_toast(role: &str) -> bool {
    role.starts_with("omp.toast") || role.starts_with("omp.notice")
}

/// A node of a live interactive card: a button with actions, or an ask's
/// option list.
fn live(kind: &str, props: &Map<String, Value>) -> bool {
    match kind {
        "button" => props.get("actions").is_some_and(|a| !a.is_null()),
        "list" => props.get("role").and_then(Value::as_str) == Some("omp.ask.options"),
        _ => false,
    }
}

#[derive(Default)]
struct Shared {
    state: Mutex<State>,
    changed: Condvar,
}

impl Shared {
    /// Bumps the revision and wakes every poll.
    fn publish(&self, state: &mut State) {
        state.rev += 1;
        self.changed.notify_all();
    }
}

/// How a host took a prompt sent over a link.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Prompted {
    /// Nothing was written: the link is gone.
    Unsent,
    /// It went to omp's composer.
    Took,
    /// The host refused it, for this reason (`no_composer`, `draft`, ...).
    Refused(String),
    /// Written, no answer: it may have gone.
    Unanswered,
}

/// One authenticated connection to a host.
pub struct Link {
    shared: Arc<Shared>,
    writer: Mutex<Box<dyn Write + Send>>,
    closer: Box<dyn Fn() + Send + Sync>,
    instance: Instance,
}

impl std::fmt::Debug for Link {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Link").finish_non_exhaustive()
    }
}

impl Link {
    /// Authenticate on a connection to the host and start reading it.
    /// Revisions start above `floor`, so a reopened link is always newer
    /// than what the UI saw of the last one. `close` ends the connection,
    /// whichever thread is blocked on it.
    pub fn start<R, W>(
        read: R,
        mut write: W,
        close: impl Fn() + Send + Sync + 'static,
        token: &str,
        floor: u64,
        instance: Instance,
    ) -> std::io::Result<Self>
    where
        R: Read + Send + 'static,
        W: Write + Send + 'static,
    {
        let auth = json!({"t": "auth", "token": token});
        writeln!(write, "{auth}")?;
        write.flush()?;
        let shared = Arc::new(Shared::default());
        lock(&shared.state).rev = floor;
        let reader = shared.clone();
        thread::Builder::new()
            .name("herdline-tsp".into())
            .spawn(move || read_host(read, &reader))?;
        Ok(Self {
            shared,
            writer: Mutex::new(Box::new(write)),
            closer: Box::new(close),
            instance,
        })
    }

    pub fn instance(&self) -> &Instance {
        &self.instance
    }

    pub fn rev(&self) -> u64 {
        lock(&self.shared.state).rev
    }

    /// Whether the connection ended.
    pub fn dead(&self) -> bool {
        lock(&self.shared.state).error.is_some()
    }

    /// The view once its revision passes `since`, else after `wait`. Also
    /// returns, with `error` set, when the link ends.
    pub fn poll(&self, since: u64, wait: Duration) -> String {
        let deadline = Instant::now() + wait;
        let mut state = lock(&self.shared.state);
        while state.rev <= since && state.error.is_none() {
            let left = deadline.saturating_duration_since(Instant::now());
            if left.is_zero() {
                break;
            }
            state = self
                .shared
                .changed
                .wait_timeout(state, left)
                .unwrap_or_else(std::sync::PoisonError::into_inner)
                .0;
        }
        state.view().to_string()
    }

    /// Writes one client message as a line. An event without `ev.sf` goes
    /// to the open surface. False when nothing was written.
    pub fn send(&self, message: &str) -> bool {
        let Ok(Value::Object(mut message)) = serde_json::from_str::<Value>(message) else {
            return false;
        };
        if !message.get("t").is_some_and(Value::is_string) {
            return false;
        }
        if message["t"] == "ev" {
            let Some(Value::Object(ev)) = message.get_mut("ev") else {
                return false;
            };
            if ev.get("sf").is_none_or(Value::is_null) {
                let state = lock(&self.shared.state);
                let Some(surface) = state.open_surface() else {
                    return false;
                };
                ev.insert("sf".to_owned(), Value::String(surface.to_owned()));
            }
        }
        let mut line = Value::Object(message).to_string();
        line.push('\n');
        let mut writer = lock(&self.writer);
        let written = writer
            .write_all(line.as_bytes())
            .and_then(|()| writer.flush());
        if written.is_err() {
            drop(writer);
            self.close();
        }
        written.is_ok()
    }

    /// One prompt to omp's live composer through the host, answered within
    /// `wait` or [`Prompted::Unanswered`].
    pub fn prompt(&self, id: &str, text: &str, images: &[String], wait: Duration) -> Prompted {
        let mut message = json!({"t": "prompt", "id": id, "text": text});
        if !images.is_empty() {
            message["images"] = json!(images);
        }
        self.ask(id, &message, wait)
    }

    /// Stops omp's running turn through the host, answered within `wait`.
    pub fn stop(&self, id: &str, wait: Duration) -> Prompted {
        self.ask(id, &json!({"t": "stop", "id": id}), wait)
    }

    fn ask(&self, id: &str, message: &Value, wait: Duration) -> Prompted {
        if !self.send(&message.to_string()) {
            return Prompted::Unsent;
        }
        let deadline = Instant::now() + wait;
        let mut state = lock(&self.shared.state);
        loop {
            if let Some((_, reason)) = state.answers.iter().find(|(answered, _)| answered == id) {
                return match reason {
                    None => Prompted::Took,
                    Some(reason) => Prompted::Refused(reason.clone()),
                };
            }
            let left = deadline.saturating_duration_since(Instant::now());
            if left.is_zero() || state.error.is_some() {
                return Prompted::Unanswered;
            }
            state = self
                .shared
                .changed
                .wait_timeout(state, left)
                .unwrap_or_else(std::sync::PoisonError::into_inner)
                .0;
        }
    }

    /// Ends the connection; a waiting poll returns.
    pub fn close(&self) {
        (self.closer)();
    }
}

impl Drop for Link {
    fn drop(&mut self) {
        self.close();
    }
}

/// Applies the host's lines until the connection ends, then marks the link
/// ended and wakes every poll.
fn read_host(read: impl Read, shared: &Shared) {
    let mut lines = BufReader::new(read);
    let mut line = String::new();
    loop {
        line.clear();
        match (&mut lines).take(MAX_LINE).read_line(&mut line) {
            Ok(0) | Err(_) => break,
            Ok(_) if !line.ends_with('\n') => break,
            Ok(_) => {}
        }
        let Ok(message) = serde_json::from_str::<Value>(&line) else {
            continue;
        };
        let mut state = lock(&shared.state);
        if state.apply(&message) {
            shared.publish(&mut state);
        }
    }
    let mut state = lock(&shared.state);
    state.error = Some("closed");
    shared.publish(&mut state);
}

/// Open a link to the host of `core`'s omp-native panel: read its state
/// file on the host, tunnel to its port and authenticate. The error is one
/// word for the UI.
pub fn open(exec: &Exec, core: &transcript::Core, floor: u64) -> Result<Link, &'static str> {
    let path = core.host_state.as_deref().ok_or("no_host")?;
    let output = exec
        .run(
            format!("cat -- {}", shell_quote(path)),
            STATE_WAIT,
            STATE_LIMIT,
        )
        .map_err(|error| {
            tracing::warn!(%error, "tsp state file not read");
            "state"
        })?;
    if output.exit_status != Some(0) {
        return Err("state");
    }
    let (port, token) = parse_state(&String::from_utf8_lossy(&output.tail))?;
    let stream = exec.connect(port).map_err(|error| {
        tracing::warn!(%error, port, "tsp connection refused");
        "tunnel"
    })?;
    link_over(stream, &token, floor, Instance::of(core)).map_err(|error| {
        tracing::warn!(%error, "tsp link not started");
        "io"
    })
}

fn link_over(
    stream: UnixStream,
    token: &str,
    floor: u64,
    instance: Instance,
) -> std::io::Result<Link> {
    stream.set_write_timeout(Some(WRITE_WAIT))?;
    let read = stream.try_clone()?;
    let closer = stream.try_clone()?;
    Link::start(
        read,
        stream,
        move || {
            let _ = closer.shutdown(std::net::Shutdown::Both);
        },
        token,
        floor,
        instance,
    )
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests;
