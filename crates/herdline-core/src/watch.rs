//! Chat's push: one host command per connection ([`WATCHER`]) watches the
//! session files the open Chats show and says when one changed, so the
//! phone reads the new lines at once instead of on its next poll.
//!
//! [`Watches::poll`] is a long poll, like TSP's: it answers once the pane's
//! revision passes `since`, or when the wait ends. Revisions come from one
//! counter per connection, so they only grow, across a watch replaced for
//! another session and a link opened again. Once a pane's file is watched
//! on a link, the host's first word for it is a change: whatever was written
//! before the watch held is read then. A link that ends (the SSH session
//! went, the host command died) answers every waiter at once with `push`
//! false, and the next poll after [`RETRY`] opens a new one.
//!
//! The link is one exec channel beside the command slots ([`Exec::command_stream`]),
//! open only while some pane is polled: a pane nobody waited on for
//! [`IDLE`] is dropped, and the last one dropped closes it.
//!
//! An OMP's pane ([`Target::Live`]) also carries the reply OMP is writing,
//! which reaches the file only once complete: the host command relays the
//! pushes of its ingress endpoint on the same link ([`live`]), and each one
//! is a revision too, answered with the reply so far. No exec per chunk, and
//! no command slot.

use crate::util::lock;
use crate::{Result, host_assets, ssh::Exec};
use herdr_client::shell_quote;
use serde::Serialize;
use serde_json::Value;
use std::{
    collections::HashMap,
    io::{Read, Write},
    os::unix::net::UnixStream,
    sync::{Arc, Condvar, Mutex},
    thread,
    time::{Duration, Instant},
};

const WATCHER: &str = host_assets::TRANSCRIPT_WATCH;
/// The longest one poll waits.
const MAX_WAIT: Duration = Duration::from_secs(60);
/// A pane nobody waited on this long stops being watched.
const IDLE: Duration = Duration::from_secs(45);
/// After a link failed, a new one is tried no sooner than this.
const RETRY: Duration = Duration::from_secs(5);
/// How often the link's reader wakes with nothing read, to drop idle panes.
const TICK: Duration = Duration::from_secs(5);
/// The watcher's lines are a few bytes; a longer one is a broken host.
const LINE_MAX: usize = 256;
/// A relayed reply push: at most 16 Ki characters of text, or a tool call's
/// arguments, escaped; a longer line is a broken host.
const LIVE_LINE_MAX: usize = 1024 * 1024;

/// What [`Watches::poll`] answers: the pane's file revision, and whether its
/// file is watched now. With `push` false the caller polls the file itself.
/// [`live`](Self::live) is the reply being written, when it changed after
/// `since`: its own `rev`, its message's `ts`, `ended`, and the `blocks` so
/// far as a transcript page has them; without a `ts` there is none any more.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Answer {
    pub rev: u64,
    pub push: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub live: Option<Value>,
}

/// What tells a pane's changes: its session file (a SQLite database with
/// its `-wal`; a path ending in `/`, every file in that folder), or for an
/// agent that keeps history in its own server, a host script (gated on the
/// pane's instance) that prints a line for each server event naming the
/// session; for OMP and Pi, the file and the reply process `pid` writes for
/// `session` (the session file its ingress sidecar names).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Target {
    File(Vec<u8>),
    Live {
        path: Vec<u8>,
        pid: u32,
        session: String,
    },
    Script(String),
}

/// The watch of one connection: every pane its Chats poll, on one link.
#[derive(Debug, Default)]
pub struct Watches {
    shared: Arc<Shared>,
    /// One link opens at a time, outside the state lock.
    opening: Mutex<()>,
}

#[derive(Debug, Default)]
struct Shared {
    state: Mutex<State>,
    changed: Condvar,
}

#[derive(Debug, Default)]
struct State {
    seq: u64,
    next_id: u64,
    generation: u64,
    link: Option<Link>,
    failed: Option<Instant>,
    panes: HashMap<String, Pane>,
}

#[derive(Debug)]
struct Link {
    generation: u64,
    writer: UnixStream,
}

#[derive(Debug)]
struct Pane {
    /// The instance it watches for; another one replaces it.
    key: String,
    /// What tells its changes; None for an agent nothing tells.
    path: Option<Target>,
    /// Its id on link `generation`, once added there.
    id: Option<u64>,
    generation: u64,
    /// The host confirmed the watch.
    held: bool,
    rev: u64,
    /// The reply being written, and the revision it last changed at.
    live: Option<live::Reply>,
    live_rev: u64,
    waiting: usize,
    polled: Instant,
}

/// One line the host command writes.
#[derive(Debug, PartialEq)]
enum Event {
    Ready,
    Changed(u64),
    /// A script watch ended (its server went, or its gate refused).
    Gone(u64),
    /// A push of the reply OMP is writing, as its endpoint sent it.
    Live(u64, Value),
}

fn parse(line: &[u8]) -> Option<Event> {
    let id = |rest: &[u8]| std::str::from_utf8(rest).ok()?.parse().ok();
    match line {
        b"r" => Some(Event::Ready),
        _ => {
            if let Some(rest) = line.strip_prefix(b"c ") {
                id(rest).map(Event::Changed)
            } else if let Some(rest) = line.strip_prefix(b"l ") {
                let at = rest.iter().position(|&byte| byte == b' ')?;
                let update = serde_json::from_slice::<Value>(&rest[at + 1..]).ok()?;
                update.is_object().then_some(())?;
                Some(Event::Live(id(&rest[..at])?, update))
            } else {
                id(line.strip_prefix(b"g ")?).map(Event::Gone)
            }
        }
    }
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|byte| format!("{byte:02x}")).collect()
}

impl Watches {
    /// Wait up to `wait` for what tells `pane`'s changes, the [`Target`] `resolve` names for the
    /// instance `key`, to change after revision `since`. `resolve` runs only
    /// when the pane is new or holds another instance; an error from it, a
    /// file-less agent or a link that cannot open answers at once without
    /// push. Blocks: call it from a background thread.
    pub fn poll(
        &self,
        exec: &Exec,
        pane: &str,
        key: &str,
        since: u64,
        wait: Duration,
        resolve: impl FnOnce() -> Result<Option<Target>>,
    ) -> Answer {
        let deadline = Instant::now() + wait.min(MAX_WAIT);
        let unwatched = || Answer {
            rev: since,
            push: false,
            live: None,
        };
        let mut state = lock(&self.shared.state);
        state.reap(Some(pane));
        if state.panes.get(pane).is_some_and(|known| known.key != key) {
            state.drop_pane(pane);
        }
        if !state.panes.contains_key(pane) {
            drop(state);
            let Ok(path) = resolve() else {
                return unwatched();
            };
            state = lock(&self.shared.state);
            state.drop_pane(pane);
            state.panes.insert(
                pane.to_owned(),
                Pane {
                    key: key.to_owned(),
                    path,
                    id: None,
                    generation: 0,
                    held: false,
                    // Its first revision is the host's word that the watch holds.
                    rev: 0,
                    live: None,
                    live_rev: 0,
                    waiting: 0,
                    polled: Instant::now(),
                },
            );
        }
        if state.panes.get(pane).is_some_and(|known| {
            known.path.is_some() && (known.id.is_none() || !state.linked(known.generation))
        }) {
            drop(state);
            let generation = self.link(exec);
            state = lock(&self.shared.state);
            if let Some(generation) = generation {
                state.add(pane, generation);
            }
            self.shared.changed.notify_all();
        }
        loop {
            let held = {
                let Some(known) = state.panes.get(pane) else {
                    return unwatched();
                };
                let linked = known.id.is_some() && state.linked(known.generation);
                if known.rev > since || known.live_rev > since {
                    return Answer {
                        rev: known.rev,
                        push: linked && known.held,
                        live: (known.live_rev > since).then(|| match &known.live {
                            Some(reply) => reply.answer(known.live_rev),
                            None => serde_json::json!({"rev": known.live_rev}),
                        }),
                    };
                }
                if !linked {
                    return unwatched();
                }
                known.held
            };
            let now = Instant::now();
            if now >= deadline {
                return Answer {
                    rev: since,
                    push: held,
                    live: None,
                };
            }
            if let Some(known) = state.panes.get_mut(pane) {
                known.waiting += 1;
            }
            state = self
                .shared
                .changed
                .wait_timeout(state, deadline - now)
                .unwrap_or_else(std::sync::PoisonError::into_inner)
                .0;
            if let Some(known) = state.panes.get_mut(pane) {
                known.waiting = known.waiting.saturating_sub(1);
                known.polled = Instant::now();
            }
        }
    }

    /// The open link's generation, opening one when there is none and the
    /// last failure is [`RETRY`] old.
    fn link(&self, exec: &Exec) -> Option<u64> {
        let open = || {
            let state = lock(&self.shared.state);
            match &state.link {
                Some(link) => Some(Some(link.generation)),
                None if state.failed.is_some_and(|at| at.elapsed() < RETRY) => Some(None),
                None => None,
            }
        };
        if let Some(known) = open() {
            return known;
        }
        let _opening = lock(&self.opening);
        if let Some(known) = open() {
            return known;
        }
        let command = format!("python3 -c {}", shell_quote(WATCHER));
        let opened = exec.command_stream(command).and_then(|stream| {
            stream.set_write_timeout(Some(Duration::from_secs(1)))?;
            let reader = stream.try_clone()?;
            reader.set_read_timeout(Some(TICK))?;
            Ok((stream, reader))
        });
        let mut state = lock(&self.shared.state);
        let Ok((writer, reader)) = opened else {
            state.failed = Some(Instant::now());
            return None;
        };
        state.generation += 1;
        let generation = state.generation;
        state.link = Some(Link { generation, writer });
        state.failed = None;
        let shared = self.shared.clone();
        let spawned = thread::Builder::new()
            .name("herdline-watch".into())
            .spawn(move || read_link(&shared, generation, reader));
        if spawned.is_err() {
            state.close(true);
            return None;
        }
        Some(generation)
    }
}

impl Drop for Watches {
    fn drop(&mut self) {
        lock(&self.shared.state).close(false);
        self.shared.changed.notify_all();
    }
}

impl State {
    fn linked(&self, generation: u64) -> bool {
        self.link
            .as_ref()
            .is_some_and(|link| link.generation == generation)
    }

    /// Watch `pane`'s file on link `generation`.
    fn add(&mut self, pane: &str, generation: u64) {
        if !self.linked(generation) {
            return;
        }
        let id = self.next_id;
        let Some(known) = self.panes.get_mut(pane) else {
            return;
        };
        let line = match &known.path {
            Some(Target::File(path)) => format!("a {id} {}\n", hex(path)),
            Some(Target::Script(script)) => format!("x {id} {}\n", hex(script.as_bytes())),
            Some(Target::Live { path, pid, session }) => {
                format!("o {id} {} {pid} {}\n", hex(path), hex(session.as_bytes()))
            }
            None => return,
        };
        self.next_id += 1;
        known.id = Some(id);
        known.generation = generation;
        known.held = false;
        self.write(&line);
    }

    fn drop_pane(&mut self, pane: &str) {
        let Some(gone) = self.panes.remove(pane) else {
            return;
        };
        if let Some(id) = gone.id
            && self.linked(gone.generation)
        {
            self.write(&format!("d {id}\n"));
        }
    }

    /// Drop the panes nobody waited on for [`IDLE`], all but `keep`; with
    /// none left, close the link.
    fn reap(&mut self, keep: Option<&str>) {
        let idle: Vec<String> = self
            .panes
            .iter()
            .filter(|(name, known)| {
                Some(name.as_str()) != keep && known.waiting == 0 && known.polled.elapsed() > IDLE
            })
            .map(|(name, _)| name.clone())
            .collect();
        for name in idle {
            self.drop_pane(&name);
        }
        if self.panes.is_empty() {
            self.close(false);
        }
    }

    fn write(&mut self, line: &str) {
        let failed = self
            .link
            .as_mut()
            .is_some_and(|link| link.writer.write_all(line.as_bytes()).is_err());
        if failed {
            self.close(true);
        }
    }

    /// Close the link; `failed` holds the next one back for [`RETRY`].
    fn close(&mut self, failed: bool) {
        if let Some(link) = self.link.take() {
            let _ = link.writer.shutdown(std::net::Shutdown::Both);
        }
        if failed {
            self.failed = Some(Instant::now());
        }
    }

    fn changed(&mut self, generation: u64, id: u64) {
        if !self.linked(generation) {
            return;
        }
        self.seq += 1;
        let rev = self.seq;
        if let Some(known) = self
            .panes
            .values_mut()
            .find(|known| known.id == Some(id) && known.generation == generation)
        {
            known.rev = rev;
            known.held = true;
        }
    }

    /// Script watch `id` ended: the pane is unwatched until a poll adds it again.
    fn gone(&mut self, generation: u64, id: u64) {
        if let Some(known) = self
            .panes
            .values_mut()
            .find(|known| known.id == Some(id) && known.generation == generation)
        {
            known.id = None;
            known.held = false;
        }
    }

    /// A push of the reply pane `id` shows, on link `generation`: a revision once it changed something.
    fn live(&mut self, generation: u64, id: u64, update: &Value) {
        if !self.linked(generation) {
            return;
        }
        let Some(known) = self
            .panes
            .values_mut()
            .find(|known| known.id == Some(id) && known.generation == generation)
        else {
            return;
        };
        if live::Reply::apply(&mut known.live, update) {
            self.seq += 1;
            known.live_rev = self.seq;
        }
    }
}

/// Reads link `generation` until it ends, then says so to every waiter.
fn read_link(shared: &Shared, generation: u64, mut reader: UnixStream) {
    let mut pending = Vec::new();
    // Where the search for the next line end resumes: a long push arrives in many reads.
    let mut scanned = 0;
    let mut chunk = vec![0u8; 64 * 1024];
    loop {
        match reader.read(&mut chunk) {
            Ok(0) => break,
            Ok(read) => {
                pending.extend_from_slice(&chunk[..read]);
                let mut events = Vec::new();
                let mut start = 0;
                while let Some(at) = pending[scanned..].iter().position(|&byte| byte == b'\n') {
                    let end = scanned + at;
                    events.extend(parse(&pending[start..end]));
                    start = end + 1;
                    scanned = start;
                }
                pending.drain(..start);
                scanned = pending.len();
                if !events.is_empty() {
                    let mut state = lock(&shared.state);
                    for event in &events {
                        match event {
                            Event::Changed(id) => state.changed(generation, *id),
                            Event::Gone(id) => state.gone(generation, *id),
                            Event::Live(id, update) => state.live(generation, *id, update),
                            Event::Ready => {}
                        }
                    }
                    drop(state);
                    shared.changed.notify_all();
                }
                let limit = if pending.starts_with(b"l ") {
                    LIVE_LINE_MAX
                } else {
                    LINE_MAX
                };
                if pending.len() > limit {
                    break;
                }
            }
            Err(error)
                if matches!(
                    error.kind(),
                    std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut
                ) =>
            {
                let mut state = lock(&shared.state);
                state.reap(None);
                if !state.linked(generation) {
                    return;
                }
            }
            Err(_) => break,
        }
    }
    let mut state = lock(&shared.state);
    if state.linked(generation) {
        state.close(true);
    }
    drop(state);
    shared.changed.notify_all();
}

mod live;

#[cfg(test)]
mod tests;
