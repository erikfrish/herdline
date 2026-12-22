//! A chat view of a pane's agent transcript, for exactly the pane Herdr
//! reports. Herdr knows which session each agent in a pane writes
//! (`agent_session`, kind `path` or `id`); the client endpoint does not
//! carry it, so each read runs Herdr's own CLI on the host over the bridge's
//! SSH session, asks it for that pane and its foreground process, and reads
//! a byte range of the file it names (or, for OpenCode, a bounded one-based
//! `seq` window of its own SQLite store). Nothing is started, imported or
//! resumed: the agent keeps running in its terminal, and chat only reads
//! what it wrote.
//!
//! Everything from the host is untrusted. The reference must be the
//! agent_session Herdr reports, resolved inside that agent's own session
//! root (for `path`) or its recorded file (for `id`), which the host checks
//! again after resolving links; only complete lines are parsed, text is
//! capped, and an identity that changed between reads (another session, a
//! fork, a replaced pane or process) starts over from the end of the new
//! transcript instead of mixing two.
//!
//! Images stay on the host until chat shows one: an entry names each image
//! (its part and where its bytes are) and a media read fetches that one,
//! inline base64 from its line or a `blob:sha256:` file from OMP's blob
//! store beside the session folder, for the same agent instance only.

/// Per-engine transcript row parsers: one module per agent core speaks.
/// `pi`/`claude`/`codex`/`opencode`/`qwen`/`hermes`/`kilo`/`grok`/`copilot`/`mastracode`/`kimi`/`gemini`/`letta` own their line/row formats; the
/// shared OMP record parser below handles `omp` and serves as the base for `pi`.
mod claude;
mod codex;
mod copilot;
mod gemini;
mod grok;
mod hermes;
mod host_page;
mod kilo;
mod kimi;
mod letta;
mod mastracode;
pub mod omp_probe;
mod opencode;
mod pi;
mod qwen;
mod subagents;
mod todos;

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod contract_tests;
#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests;

use crate::util::sh;
use crate::{Error, Result, agent::Agent, herdr_setup::plain_text, ssh::Exec};
use base64::{
    Engine,
    engine::{
        DecodePaddingMode,
        general_purpose::{GeneralPurpose, GeneralPurposeConfig, STANDARD},
    },
};
use herdr_client::shell_quote;
use russh::keys::HashAlg;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::time::Duration;

/// A read over a slow mobile link, plus a second for each further 512 KiB.
const TIMEOUT: Duration = Duration::from_secs(20);
/// The newest part of a transcript, enough for a first screen.
const FIRST_WINDOW: u64 = 256 * 1024;
/// A window doubles up to this to fit one long line; a longer one is refused.
/// It holds a line carrying one inline image at [`MAX_IMAGE`] (base64 of
/// 20 MiB is 27 962 028 bytes) with room for its text and JSON.
const MAX_WINDOW: u64 = 32 * 1024 * 1024;
/// Room for Herdr's pane and process reports around the data.
const HEADER_ROOM: usize = 64 * 1024;
pub(super) const TEXT_LIMIT: usize = 64 * 1024;
pub(super) const RESULT_LIMIT: usize = 16 * 1024;
pub(super) const ARGS_LIMIT: usize = 8 * 1024;
const PATH_LIMIT: usize = 4096;
pub(super) const BLOB_PREFIX: &str = "blob:sha256:";
/// The most image bytes one media read decodes and hands to the app.
pub const MAX_IMAGE: u64 = 20 * 1024 * 1024;
/// The media request and answer shape this core speaks.
const MEDIA_VERSION: u32 = 1;
/// Reads that may chain within one fetch: identity, a reset, and window
/// growth from [`FIRST_WINDOW`] to [`MAX_WINDOW`].
const MAX_READS: usize = 12;

#[derive(Debug, Clone, Deserialize)]
pub struct Request {
    pub pane: String,
    /// What the caller already shows; `None` when it shows nothing yet.
    /// A media read needs it: the image must come from that instance.
    #[serde(default)]
    pub expect: Option<Identity>,
    #[serde(default)]
    pub read: Read,
    /// Read one image instead of transcript lines.
    #[serde(default)]
    pub media: Option<Media>,
}

/// One image an [`Entry`] named: the entry's line `[offset, end)`, the
/// image's `part` in its content, and, for a blob, its hash.
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
pub struct Media {
    pub v: u32,
    /// The entry's ID, checked against the line; `None` for entries without one.
    #[serde(default)]
    pub entry: Option<String>,
    pub offset: u64,
    pub end: u64,
    pub part: usize,
    #[serde(default)]
    pub blob: Option<String>,
}

/// Which bytes to read. Offsets are line boundaries a previous [`Response`]
/// returned.
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq, Deserialize)]
#[serde(tag = "mode", rename_all = "snake_case")]
pub enum Read {
    /// The newest complete lines.
    #[default]
    Tail,
    /// Lines appended since `offset`.
    After { offset: u64 },
    /// Older lines ending at `offset`.
    Before { offset: u64 },
}

/// Where a pane's agent instance is read: Herdr's CLI in a Herdr session,
/// the verified hook labels of a herdr-core terminal, or the read-only
/// probe of a hookless OMP in one.
#[derive(Debug, Clone, Copy)]
pub enum BackendSource<'a> {
    Herdr(&'a str),
    Core(&'a Core),
    /// A Tern pane's omp: the claim's pane and process are proved from the
    /// Tern CLI's own documents on every read ([`TERN_REPORT`]).
    Tern(&'a Core),
    Probe(&'a Probe),
}

/// A herdr-core terminal without hook labels whose foreground OMP Chat may
/// read only: every read asks the core in `session` for `terminal` and runs
/// [`omp_probe`] on its foreground process in the same command, before any
/// byte of the session file is read.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Probe {
    pub terminal: String,
    /// The `HC_SESSION` of the core the terminal is read from.
    pub session: String,
}

/// A herdr-core terminal's hook claim, already checked against its
/// foreground pid and confirmed on the host. Each read asks the core in
/// `session` for the terminal again in the same command, and reports it as
/// Herdr's pane and process reports would only while the live record still
/// makes exactly this claim; then the host's confinement and header check
/// run again before any byte is read.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Core {
    pub identity: Identity,
    /// The id the file's header must carry.
    pub session_id: String,
    /// The foreground argv, which picks OMP's profile and so its roots.
    pub argv: Vec<String>,
    /// The core's root status word, as Herdr's `agent_status` would be.
    pub status: String,
    /// The `HC_SESSION` of the core the claim was read from.
    pub session: String,
    /// Host-proven core incarnation, when the socket and /proc can prove it.
    pub run: Option<String>,
    /// The omp-native host's state file, when that host runs the agent: Chat
    /// sends and stops through it ([`crate::ingress`]).
    pub host_state: Option<String>,
    /// How the host proved the session of a terminal no hook labelled
    /// ([`Resolved`]); None for a hook's claim.
    pub resolved: Option<Resolved>,
}

impl Core {
    /// Whether this is an omp-native host's OMP that has no session yet
    /// (the pane's pending claim): nothing to read.
    pub fn unwritten(&self) -> bool {
        self.session_id.is_empty()
    }
}

/// A session the host proved from the agent's own process (`core_agent.py`),
/// not named by any label. Every read proves it again before it reports the
/// terminal, so a session the agent moved to is never read as the old one.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Resolved {
    /// The terminal's foreground pid the proof was made for.
    pub fg: u32,
    /// The session ref kind, `id` or `path`.
    pub kind: String,
    /// The descendant the proof names instead of the foreground (OMH's TUI).
    pub process: Option<u32>,
    /// What proved it: `open`, `registry`, `lock`, `argv`, `omh` or `cwd`.
    pub proof: String,
}

/// Which agent the transcript belongs to; any change starts over.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Identity {
    pub pane_id: String,
    pub terminal_id: String,
    /// The agent process in the pane's foreground, when Herdr reports one.
    pub pid: Option<u32>,
    /// The exact `agent_session.value` Herdr reports: the session file for
    /// `path` refs (OMP, Pi), the session ID for `id` refs (the rest). Never
    /// rewritten to a resolved path, so identity cannot drift between reads.
    pub path: String,
    /// The agent, on the wire its canonical lowercase name.
    #[serde(default)]
    pub agent: Agent,
    /// Where Herdr got the ref, such as `herdr:omp` or `herdr:claude`, or
    /// [`omp_probe::SOURCE`] for a hookless OMP Chat only reads.
    #[serde(default = "herdr_omp")]
    pub source: String,
    /// The ref Herdr stores: `path` or `id`.
    #[serde(default = "path_kind")]
    pub kind: String,
    /// The process's start time in clock ticks after boot, when the host can
    /// prove it: a reused pid is another instance.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub start: Option<u64>,
}

fn herdr_omp() -> String {
    "herdr:omp".to_owned()
}
fn path_kind() -> String {
    "path".to_owned()
}

/// The migration default for old serialized OMP drafts, not a public shim.
impl Default for Identity {
    fn default() -> Self {
        Self {
            pane_id: String::new(),
            terminal_id: String::new(),
            pid: None,
            path: String::new(),
            agent: Agent::Omp,
            source: herdr_omp(),
            kind: path_kind(),
            start: None,
        }
    }
}

/// What [`fetch`] answers: transcript lines, the one image asked for, a
/// typed refusal that Chat says in its own words, or a read-only binding
/// that no longer holds.
#[derive(Debug, Serialize)]
#[serde(untagged)]
pub enum Answer {
    Page(Box<Response>),
    Media { media: MediaAnswer },
    Refused { refused: Refused },
    Pending { pending: Pending },
    Detached { detached: Detached },
}

/// A read-only binding the caller showed no longer holds. Nothing of the
/// session the terminal runs now is read: Chat keeps the last page and
/// stops, and only a new read without `expect` binds again.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum Detached {
    /// The terminal's OMP is no longer bound to any session Chat may read.
    Refused { reason: omp_probe::Unbound },
    /// Another process, session file, terminal or route holds it now.
    Rebound,
}

/// Why Chat will never read this session, as opposed to an error that may
/// clear. Each one has its own text in the app; none is retried by itself.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum Refused {
    /// The session is stored in a format Chat does not read.
    UnsupportedFormat { format: &'static str },
    /// The agent keeps its sessions outside the SSH user's home folder.
    OutsideHome,
    /// The agent's store is in a schema format the reader was not written
    /// for; `found` is null when the store names no single format.
    UnsupportedVersion {
        agent: Agent,
        found: Option<u32>,
        supported: u32,
    },
    /// A hookless OMP not bound to a session Chat may read.
    Unbound { reason: omp_probe::Unbound },
}

/// A recognized foreground OMP has not reported its session reference yet.
/// No identity or path is invented; Chat keeps polling until one is reported.
#[derive(Debug, Serialize)]
pub struct Pending {
    pub agent: Agent,
}

#[derive(Debug, Serialize)]
pub struct Response {
    pub identity: Identity,
    /// Herdr's agent status for the pane, such as `working` or `blocked`.
    pub status: String,
    /// Discard everything shown before: these entries replace it.
    pub reset: bool,
    pub size: u64,
    /// The byte range these entries came from; `[start, end)`.
    pub start: u64,
    pub end: u64,
    /// Older entries than `start` exist, stated explicitly: byte engines
    /// infer it from `start > 0`, sequence engines (OpenCode) name it.
    pub has_older: bool,
    pub entries: Vec<Entry>,
    /// OMP's current todo list as of the newest line read; absent when these lines carry none.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub todos: Option<Vec<todos::Phase>>,
    /// Claude Code's context fill as of the newest turn read, from the
    /// transcript's last assistant usage; absent for other agents and for
    /// lines without one.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub context: Option<claude::Context>,
}

/// One image's bytes as base64, or why there are none.
#[derive(Debug, PartialEq, Eq, Serialize)]
pub struct MediaAnswer {
    pub v: u32,
    #[serde(flatten)]
    pub outcome: MediaOutcome,
}

#[derive(Debug, PartialEq, Eq, Serialize)]
#[serde(untagged)]
pub enum MediaOutcome {
    /// `mime` is read from the bytes, never taken from the transcript.
    Image {
        mime: &'static str,
        data: String,
    },
    Refused {
        error: Refusal,
    },
}

/// Why an image is not shown. None of these is retried by the core.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Refusal {
    /// Another agent, process or session file is in the pane now.
    InstanceChanged,
    /// The line no longer holds that entry or that image.
    Moved,
    /// No such blob in the store, or the request named no valid image.
    Missing,
    /// The blob resolves outside OMP's blob store.
    Unconfined,
    /// Which blob store the OMP process uses could not be told exactly.
    UnknownStore,
    /// The blob's bytes do not hash to its name.
    Corrupt,
    TooLarge,
    /// Not valid base64, or not a PNG, JPEG, GIF or WebP.
    Unsupported,
    /// A media version this core does not speak.
    Version,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Entry {
    pub id: Option<String>,
    pub parent_id: Option<String>,
    /// Where the line starts in the file: a stable key for entries without an ID.
    pub offset: u64,
    /// Where the line ends, after its newline.
    pub end: u64,
    pub kind: Kind,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub role: Option<String>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub blocks: Vec<Block>,
    /// When OMP wrote the message, epoch milliseconds.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub timestamp: Option<u64>,
    /// What an assistant message cost, as OMP counted it.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub usage: Option<Usage>,
    /// Why an assistant message ended, such as `stop`, `toolUse` or `error`.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub stop_reason: Option<String>,
    /// How a user message reached a running agent, as OMP recorded it.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub steer: Option<Steer>,
    /// Async subagent runs this entry settles, as the runtime recorded them.
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub subagent_ends: Vec<subagents::Completion>,
    /// Model and provider recorded on this exact assistant message.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub model: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub provider: Option<String>,
}

/// How OMP recorded a user message that reached a running agent:
/// `steering: true` marks one injected mid-turn, and `liveSteered: true` one
/// the active response took in. Either is already in the history; neither
/// says anything about messages still waiting.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Steer {
    Steering,
    Live,
}

/// An assistant message's token counts and OMP's own cost estimate in USD,
/// with the cache reads and writes and the turn's timing when OMP wrote them.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Default)]
pub struct Usage {
    pub input: u64,
    pub output: u64,
    pub total_tokens: u64,
    /// Absent when OMP has no price for the model.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cost: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cache_read: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cache_write: Option<u64>,
    /// How long the reply took, milliseconds.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub duration_ms: Option<u64>,
    /// Time to its first token, milliseconds.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub ttft_ms: Option<u64>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Kind {
    Message,
    Compaction,
    /// Where the history shown stops at another session's turns; no content.
    Boundary,
    /// Kept without content so the branch can be walked through it.
    Other,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum Block {
    Text {
        text: String,
        truncated: bool,
    },
    Thinking {
        text: String,
        truncated: bool,
    },
    ToolCall {
        call_id: String,
        name: String,
        args: String,
        intent: Option<String>,
        truncated: bool,
    },
    ToolResult {
        call_id: String,
        name: String,
        text: String,
        is_error: bool,
        images: Vec<Image>,
        truncated: bool,
        /// The command's exit code, for tools that report one.
        #[serde(skip_serializing_if = "Option::is_none")]
        exit_code: Option<i64>,
        #[serde(skip_serializing_if = "Vec::is_empty")]
        answers: Vec<FormAnswer>,
        timed_out: bool,
        /// Subagent children this tool call reported in its details.
        #[serde(skip_serializing_if = "Vec::is_empty")]
        subagents: Vec<subagents::Subagent>,
    },
    Image(Image),
    /// A turn's stop, or one plan item, which the app words in its own language.
    Marker {
        marker: Marker,
        /// The plan item's text; for a stop, a failed turn's own message, else empty.
        text: String,
        truncated: bool,
    },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Marker {
    /// The person stopped the turn.
    StoppedByYou,
    /// The turn was stopped, no one says by whom.
    Stopped,
    /// The turn's attempt ended on an error, its message in the marker's text.
    Failed,
    Done,
    ToDo,
}

/// Display-only question answers emitted by OMP's form tool.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct FormAnswer {
    pub name: String,
    pub question: String,
    pub answer: String,
    pub options: Vec<FormAnswerOption>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct FormAnswerOption {
    pub label: String,
    pub selected: bool,
}

/// An image part of a message: its index in the content, and where its bytes are.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Image {
    pub part: usize,
    pub source: Source,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum Source {
    /// Base64 in the line; `bytes` is the decoded size it claims.
    Inline { bytes: u64 },
    /// A file in OMP's blob store, named by this SHA-256.
    Blob { hash: String },
    /// Neither: no data, or a reference that is not a valid blob hash.
    Unreadable,
}

/// Read the pane's transcript, or with [`Request::media`] one image of it.
/// Blocks on the host for at most a few reads.
pub fn fetch(exec: &Exec, source: BackendSource<'_>, request: &Request) -> Result<Answer> {
    if let Some(media) = &request.media {
        let outcome = match &request.expect {
            Some(expect) => image(exec, source, &request.pane, expect, media)?,
            None => MediaOutcome::Refused {
                error: Refusal::InstanceChanged,
            },
        };
        return Ok(Answer::Media {
            media: MediaAnswer {
                v: MEDIA_VERSION,
                outcome,
            },
        });
    }
    match page(exec, source, request) {
        Ok(page) => Ok(Answer::Page(Box::new(page))),
        Err(Error::Transcript(stop)) => Ok(stop.into()),
        Err(error) => Err(error),
    }
}

/// How a read ends without a page, as an answer Chat says in words and not
/// as a failure that may clear. A reader returns one inside
/// [`Error::Transcript`]; [`fetch`] turns it into the [`Answer`].
#[derive(Debug, thiserror::Error)]
pub enum Stop {
    /// A recognized foreground OMP has not reported its session yet.
    #[error("OMP has not reported its session yet")]
    Pending,
    /// The session is stored in a format Chat does not read.
    #[error("chat cannot read this session's format: {0}")]
    UnsupportedFormat(&'static str),
    /// The agent keeps its sessions outside the SSH user's home folder.
    #[error("the agent keeps this session outside the home folder")]
    OutsideHome,
    /// A Hermes `state.db` in a schema format the reader was not written
    /// for; `found` is None when the store names no single format.
    #[error("unsupported Hermes history format (this reader reads {supported})")]
    UnsupportedHermes { found: Option<u32>, supported: u32 },
    /// A hookless OMP not bound to a session Chat may read.
    #[error("this OMP is not bound to a session chat can read: {0:?}")]
    Unbound(omp_probe::Unbound),
    /// A read-only binding the caller showed no longer holds.
    #[error("chat's read-only binding no longer holds: {0:?}")]
    Detached(Detached),
}

impl From<Stop> for Answer {
    fn from(stop: Stop) -> Self {
        match stop {
            Stop::Pending => Self::Pending {
                pending: Pending { agent: Agent::Omp },
            },
            Stop::UnsupportedFormat(format) => Self::Refused {
                refused: Refused::UnsupportedFormat { format },
            },
            Stop::OutsideHome => Self::Refused {
                refused: Refused::OutsideHome,
            },
            Stop::UnsupportedHermes { found, supported } => Self::Refused {
                refused: Refused::UnsupportedVersion {
                    agent: Agent::Hermes,
                    found,
                    supported,
                },
            },
            Stop::Unbound(reason) => Self::Refused {
                refused: Refused::Unbound { reason },
            },
            Stop::Detached(detached) => Self::Detached { detached },
        }
    }
}

fn page(exec: &Exec, source: BackendSource<'_>, request: &Request) -> Result<Response> {
    let mut expect = request.expect.clone();
    let mut read = request.read;
    let mut window = FIRST_WINDOW;
    let mut reset = false;
    // A read-only binding the caller shows is never moved to what the pane
    // runs now: it holds as it is, or the read is detached.
    let bound = request
        .expect
        .as_ref()
        .is_some_and(|expect| expect.source == omp_probe::SOURCE);
    for _ in 0..MAX_READS {
        let (script, limit) = match &expect {
            // OpenCode pages its own `seq` sequence, Qwen its whole active
            // chain (a tree, not a byte range), Hermes its SQLite `messages`
            // ids, Kilo its messages' places in (time_created, id) order,
            // Grok its rewind-filtered update rows, Copilot its checked event
            // log, Mastra Code its thread's (createdAt, id) order, Kimi its
            // whole active wire chain, Gemini its whole folded chat and Letta
            // its local conversation's in-context order, read only, each via
            // its module.
            Some(identity) if let Reader::Store(store_page) = identity.agent.reader() => {
                // Only a hook's OMP or Pi, a proved session or Herdr's own report
                // names one of these engines: the read-only OMP probe never does.
                if matches!(source, BackendSource::Probe(_)) {
                    return Err(Error::NoTranscript);
                }
                let page = store_page(exec, source, &request.pane, identity, read, reset);
                match page {
                    Ok(page) => return Ok(page),
                    Err(error @ Error::NoTranscript) => {
                        let current = current_instance(exec, source, &request.pane)?
                            .ok_or(Error::NoTranscript)?;
                        if expect.as_ref() == Some(&current) {
                            return Err(error);
                        }
                        expect = Some(current);
                        read = Read::Tail;
                        window = FIRST_WINDOW;
                        reset = true;
                        continue;
                    }
                    Err(error) => return Err(error),
                }
            }
            Some(identity) => (
                script(
                    source,
                    &request.pane,
                    Some(Fetch::Lines(Target {
                        path: &identity.path,
                        read,
                        window,
                    })),
                ),
                usize::try_from(window).unwrap_or(usize::MAX) + 1 + HEADER_ROOM,
            ),
            // Nothing is known yet: only the pane report runs.
            None => (script(source, &request.pane, None), HEADER_ROOM),
        };
        let output = exec.run(sh(&script), read_timeout(window), limit)?;
        let reply = match parse_reply(output.exit_status, &output.tail) {
            Ok(reply) => reply,
            Err(error) => {
                if bound {
                    // The facts printed before the failure still tell a
                    // binding that no longer holds from one that failed to read.
                    if let Ok(reply) = parse_reply(Some(0), &output.tail) {
                        match reported(source, &request.pane, &reply.pane, &reply.process) {
                            Err(Error::Transcript(Stop::Unbound(reason))) => {
                                return Err(Error::Transcript(Stop::Detached(Detached::Refused {
                                    reason,
                                })));
                            }
                            Ok((current, _)) if expect.as_ref() != Some(&current) => {
                                return Err(Error::Transcript(Stop::Detached(Detached::Rebound)));
                            }
                            _ => {}
                        }
                    }
                    return Err(error);
                }
                // File resolution can refuse the old reference after a fork or
                // restart. The already-emitted pane report still identifies the
                // replacement; adopt it rather than polling the old path forever.
                let current = match source {
                    BackendSource::Probe(_) => None,
                    BackendSource::Herdr(_) | BackendSource::Core(_) | BackendSource::Tern(_) => {
                        parse_instance(Some(0), &output.tail).ok().flatten()
                    }
                };
                if let Some(current) = current
                    && expect.as_ref() != Some(&current)
                {
                    expect = Some(current);
                    read = Read::Tail;
                    window = FIRST_WINDOW;
                    reset = true;
                    continue;
                }
                return Err(error);
            }
        };
        let (identity, status) = match reported(source, &request.pane, &reply.pane, &reply.process)
        {
            Ok(reported) => reported,
            Err(Error::Transcript(Stop::Unbound(reason))) if bound => {
                return Err(Error::Transcript(Stop::Detached(Detached::Refused {
                    reason,
                })));
            }
            Err(error) => return Err(error),
        };
        if expect.as_ref() != Some(&identity) {
            if bound {
                return Err(Error::Transcript(Stop::Detached(Detached::Rebound)));
            }
            expect = Some(identity);
            read = Read::Tail;
            window = FIRST_WINDOW;
            reset = true;
            continue;
        }
        let file = reply.file.ok_or(Error::BadReply)?;
        match plan(read, &file, window) {
            Plan::Lines { start, end, lines } => {
                // Computed before `identity` is moved into the response.
                let entries = entries(identity.agent, lines, start);
                let todos = if identity.agent == Agent::Omp {
                    todos::latest(lines)
                } else {
                    None
                };
                let context = if identity.agent == Agent::Claude {
                    claude::context(lines)
                } else {
                    None
                };
                return Ok(Response {
                    identity,
                    status,
                    reset: reset || read == Read::Tail,
                    size: file.size,
                    start,
                    end,
                    // A byte window at a nonzero start still has older lines.
                    has_older: start > 0,
                    entries,
                    todos,
                    context,
                });
            }
            Plan::Rewritten => {
                read = Read::Tail;
                window = FIRST_WINDOW;
                reset = true;
            }
            Plan::Grow if window < MAX_WINDOW => window *= 2,
            Plan::Grow => return Err(Error::EntryTooLarge),
        }
    }
    Err(Error::BadReply)
}

/// One image of the instance `expect`: its entry's line is read again and
/// must still name that image, and the pane must hold `expect` both before
/// and after the read, all in one exec on the host.
fn image(
    exec: &Exec,
    source: BackendSource<'_>,
    pane: &str,
    expect: &Identity,
    media: &Media,
) -> Result<MediaOutcome> {
    let refused = |error| Ok(MediaOutcome::Refused { error });
    if media.v != MEDIA_VERSION {
        return refused(Refusal::Version);
    }
    // OpenCode's rows are a keyed sequence, not byte ranges: its own module
    // fetches by `seq` and rechecks the instance before and after.
    if expect.agent == Agent::OpenCode {
        return opencode::image(exec, source, pane, expect, media);
    }
    // Qwen's images are shown as references only, and every other store
    // reader's history is read without its media: chat never fetches any,
    // so every image is Unreadable.
    if matches!(expect.agent.reader(), Reader::Store(_)) {
        return refused(Refusal::Unsupported);
    }
    let len = match media.end.checked_sub(media.offset) {
        Some(len) if len > 0 && len <= MAX_WINDOW => len,
        // A line that long holds more than chat reads at once.
        Some(len) if len > MAX_WINDOW => return refused(Refusal::TooLarge),
        _ => return refused(Refusal::Missing),
    };
    let blob = match media.blob.as_deref() {
        None => None,
        Some(hash) if !blob_hash(hash) => return refused(Refusal::Missing),
        Some(_) if expect.agent != Agent::Omp => return refused(Refusal::Unsupported),
        Some(hash) => match expect.pid {
            Some(pid) => Some((hash, pid)),
            // Without the process its store cannot be told.
            None => return refused(Refusal::UnknownStore),
        },
    };
    let fetch = Fetch::Image {
        path: &expect.path,
        offset: media.offset,
        len,
        blob,
    };
    let bytes = len + if blob.is_some() { MAX_IMAGE } else { 0 };
    let output = exec.run(
        sh(&script(source, pane, Some(fetch))),
        read_timeout(bytes),
        usize::try_from(bytes).unwrap_or(usize::MAX) + 1 + 2 * HEADER_ROOM,
    )?;
    media_outcome(
        source,
        pane,
        output.exit_status,
        &output.tail,
        expect,
        media,
    )
}

/// How long a read of `bytes` may take: [`TIMEOUT`], plus a second for each 512 KiB.
fn read_timeout(bytes: u64) -> Duration {
    TIMEOUT + Duration::from_secs(bytes / (512 * 1024))
}

/// The image in a media script's reply, once the pane held `expect` before
/// and after it and the line still names that image.
fn media_outcome(
    source: BackendSource<'_>,
    pane: &str,
    exit_status: Option<u32>,
    bytes: &[u8],
    expect: &Identity,
    media: &Media,
) -> Result<MediaOutcome> {
    // The pane is reported before anything else is looked at, so a refusal
    // still says whose pane it was.
    let file_refusal = match exit_status {
        Some(EXIT_NO_MEDIA | EXIT_NO_FILE) => Some(Refusal::Missing),
        Some(EXIT_TOO_LARGE) => Some(Refusal::TooLarge),
        // Media keeps its own vocabulary: outside home is unconfined there.
        Some(EXIT_UNCONFINED | EXIT_OUTSIDE_HOME) => Some(Refusal::Unconfined),
        Some(EXIT_NO_STORE) => Some(Refusal::UnknownStore),
        Some(EXIT_MOVED) => Some(Refusal::Moved),
        _ => None,
    };
    let reply = parse_reply(file_refusal.map_or(exit_status, |_| Some(0)), bytes)?;
    let refused = |error| Ok(MediaOutcome::Refused { error });
    if !same_instance(source, pane, &reply.pane, &reply.process, expect)? {
        return refused(Refusal::InstanceChanged);
    }
    if let Some(error) = file_refusal {
        return refused(error);
    }
    let file = reply.file.ok_or(Error::BadReply)?;
    // Cut by the lengths the host reported, never by a marker the session
    // file's own bytes could hold.
    fn take(bytes: &[u8], len: u64) -> Result<(&[u8], &[u8])> {
        let len = usize::try_from(len).map_err(|_| Error::BadReply)?;
        (bytes.len() >= len)
            .then(|| bytes.split_at(len))
            .ok_or(Error::BadReply)
    }
    let (line, rest) = take(
        file.data,
        file.size
            .saturating_sub(file.start)
            .min(media.end - media.offset),
    )?;
    let (blob, rest) = match &media.blob {
        Some(_) => {
            let rest = rest.strip_prefix(b"\n@@blob ").ok_or(Error::BadReply)?;
            let (size, rest) = split(rest, b"\n@@data\n").ok_or(Error::BadReply)?;
            let size = std::str::from_utf8(size)
                .ok()
                .and_then(|size| size.parse::<u64>().ok())
                .ok_or(Error::BadReply)?;
            let (blob, rest) = take(rest, size)?;
            (Some(blob), rest)
        }
        None => (None, rest),
    };
    let after = rest.strip_prefix(b"\n@@after\n").ok_or(Error::BadReply)?;
    let (report, process) = split(after, b"\n@@proc\n").ok_or(Error::BadReply)?;
    let report = serde_json::from_slice(report)?;
    let process = serde_json::from_slice(process).unwrap_or(Value::Null);
    if !same_instance(source, pane, &report, &process, expect)? {
        return refused(Refusal::InstanceChanged);
    }
    let decoded = match image_part_bytes(expect.agent, &file, line, blob, media) {
        Ok(decoded) => decoded,
        Err(error) => return refused(error),
    };
    match image_mime(&decoded) {
        Some(mime) => Ok(MediaOutcome::Image {
            mime,
            data: STANDARD.encode(&decoded),
        }),
        None => refused(Refusal::Unsupported),
    }
}

/// Whether the reports name the instance `expect`.
fn same_instance(
    source: BackendSource<'_>,
    pane_id: &str,
    pane: &Value,
    process: &Value,
    expect: &Identity,
) -> Result<bool> {
    match reported(source, pane_id, pane, process) {
        Ok((identity, _)) => Ok(identity == *expect),
        Err(
            Error::NoTranscript | Error::TranscriptUnconfined | Error::Transcript(Stop::Unbound(_)),
        ) => Ok(false),
        Err(error) => Err(error),
    }
}

/// The instance a script's reports name, and its status: Herdr-shaped
/// reports for Herdr and hooked core terminals, the probe's facts for a
/// hookless OMP. Facts are judged only for a probe source, and a probe
/// source is never read as a Herdr report.
fn reported(
    source: BackendSource<'_>,
    pane_id: &str,
    pane: &Value,
    process: &Value,
) -> Result<(Identity, String)> {
    match source {
        BackendSource::Probe(probe) => omp_probe::bind(pane, pane_id, &probe.terminal)
            .map_err(|reason| Error::Transcript(Stop::Unbound(reason))),
        BackendSource::Herdr(_) | BackendSource::Core(_) | BackendSource::Tern(_) => {
            identity(pane, process)
        }
    }
}

/// The image bytes `media` names, once `line` (read from `file.start`) is
/// still that whole entry and its part is still that image: inline base64,
/// or a reference to exactly the blob read, whose bytes hash to its name.
fn image_part_bytes(
    agent: Agent,
    file: &File,
    line: &[u8],
    blob: Option<&[u8]>,
    media: &Media,
) -> std::result::Result<Vec<u8>, Refusal> {
    if file.start != media.offset
        || file.size < media.end
        || line.len() as u64 != media.end - media.offset
        || line.last() != Some(&b'\n')
    {
        return Err(Refusal::Moved);
    }
    let value: Value = serde_json::from_slice(line).map_err(|_| Refusal::Moved)?;
    let id = match agent {
        Agent::Claude => value["uuid"].as_str().map(str::to_owned),
        Agent::Codex => codex::message_id(&value),
        _ => value["id"].as_str().map(str::to_owned),
    };
    if id.as_deref() != media.entry.as_deref() {
        return Err(Refusal::Moved);
    }
    if agent != Agent::Omp {
        if media.blob.is_some() || blob.is_some() {
            return Err(Refusal::Unsupported);
        }
        let data = match agent {
            Agent::Pi => pi::image_data(&value, media.part),
            Agent::Claude => claude::image_data(&value, media.part),
            Agent::Codex => codex::image_data(&value, media.part),
            _ => None,
        }
        .ok_or(Refusal::Moved)?;
        if inline_bytes(data) > MAX_IMAGE {
            return Err(Refusal::TooLarge);
        }
        return LENIENT.decode(data).map_err(|_| Refusal::Unsupported);
    }
    let part = &content_parts(&value)
        .and_then(|parts| parts.get(media.part))
        .ok_or(Refusal::Moved)?;
    if part["type"] != "image" {
        return Err(Refusal::Moved);
    }
    let data = part["data"].as_str().ok_or(Refusal::Moved)?;
    match (data.strip_prefix(BLOB_PREFIX), media.blob.as_deref(), blob) {
        (Some(named), Some(hash), Some(bytes)) if named == hash => {
            let digest = HashAlg::Sha256.digest(bytes);
            if hex(&digest) == hash {
                Ok(bytes.to_vec())
            } else {
                Err(Refusal::Corrupt)
            }
        }
        (None, None, None) if inline_bytes(data) > MAX_IMAGE => Err(Refusal::TooLarge),
        (None, None, None) => LENIENT.decode(data).map_err(|_| Refusal::Unsupported),
        _ => Err(Refusal::Moved),
    }
}

fn hex(bytes: &[u8]) -> String {
    use std::fmt::Write;
    let mut hex = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        let _ = write!(hex, "{byte:02x}");
    }
    hex
}

/// Base64 as OMP's `Buffer.from(…, "base64")` writes it, padded or not.
const LENIENT: GeneralPurpose = GeneralPurpose::new(
    &base64::alphabet::STANDARD,
    GeneralPurposeConfig::new().with_decode_padding_mode(DecodePaddingMode::Indifferent),
);

/// The decoded size base64 `data` claims, without decoding it.
fn inline_bytes(data: &str) -> u64 {
    let padding = data.bytes().rev().take_while(|&byte| byte == b'=').count();
    ((data.len() - padding) as u64 * 3) / 4
}

/// A canonical OMP blob name: exactly 64 lowercase hex digits.
fn blob_hash(hash: &str) -> bool {
    hash.len() == 64
        && hash
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

/// The image type the bytes start with; only those Android decodes.
fn image_mime(bytes: &[u8]) -> Option<&'static str> {
    match bytes {
        [0x89, b'P', b'N', b'G', 0x0d, 0x0a, 0x1a, 0x0a, ..] => Some("image/png"),
        [0xff, 0xd8, 0xff, ..] => Some("image/jpeg"),
        [b'G', b'I', b'F', b'8', b'7' | b'9', b'a', ..] => Some("image/gif"),
        [
            b'R',
            b'I',
            b'F',
            b'F',
            _,
            _,
            _,
            _,
            b'W',
            b'E',
            b'B',
            b'P',
            ..,
        ] => Some("image/webp"),
        _ => None,
    }
}

/// The OMP instance in the pane now, read on the host without touching its
/// session file; `None` when the pane names no OMP session. Blocks on the
/// host for one short command.
pub fn instance(exec: &Exec, session: &str, pane: &str) -> Result<Option<Identity>> {
    let output = exec.run(sh(&instance_script(session, pane)), TIMEOUT, HEADER_ROOM)?;
    parse_instance(output.exit_status, &output.tail)
}

/// The instance `pane` holds now, read on the host from either backend's own
/// report without touching a session file.
fn current_instance(
    exec: &Exec,
    source: BackendSource<'_>,
    pane: &str,
) -> Result<Option<Identity>> {
    let output = exec.run(sh(&report_script(source, pane)), TIMEOUT, HEADER_ROOM)?;
    parse_instance(output.exit_status, &output.tail)
}

/// The facts [`omp_probe`] collects for the hookless OMP in core terminal
/// `probe.terminal`, shown in `pane`, for the caller to judge; nothing of a
/// session file is read. Blocks on the host for one short command.
pub(crate) fn probe_facts(exec: &Exec, probe: &Probe, pane: &str) -> Result<Value> {
    let output = exec.run(
        sh(&report_script(BackendSource::Probe(probe), pane)),
        TIMEOUT,
        HEADER_ROOM,
    )?;
    Ok(parse_reply(output.exit_status, &output.tail)?.pane)
}

/// The pane report [`instance`] runs, for a caller that appends its own
/// steps after it in the same command; they run only once the pane is read.
pub(crate) fn instance_script(session: &str, pane: &str) -> String {
    report_script(BackendSource::Herdr(session), pane)
}

/// [`instance_script`] for either backend: a herdr-core claim is reported
/// as Herdr would report it, so the same instance parse applies.
pub(crate) fn report_script(source: BackendSource<'_>, pane: &str) -> String {
    script(source, pane, None)
}

/// The instance an [`instance_script`] report names; `bytes` ends where the
/// caller's own output begins.
pub(crate) fn parse_instance(exit_status: Option<u32>, bytes: &[u8]) -> Result<Option<Identity>> {
    let reply = parse_reply(exit_status, bytes)?;
    match identity(&reply.pane, &reply.process) {
        Ok((identity, _)) => Ok(Some(identity)),
        Err(Error::NoTranscript | Error::Transcript(Stop::Pending)) => Ok(None),
        Err(error) => Err(error),
    }
}

#[derive(Debug, Clone, Copy)]
struct Target<'a> {
    path: &'a str,
    read: Read,
    window: u64,
}

/// What a script reads after the pane: a range of the session file, or the
/// line of one image's entry and, for a blob reference, that blob from the
/// store OMP process `pid` writes to.
#[derive(Debug, Clone, Copy)]
enum Fetch<'a> {
    Lines(Target<'a>),
    Image {
        path: &'a str,
        offset: u64,
        len: u64,
        /// The blob's hash, checked as canonical, and the OMP process.
        blob: Option<(&'a str, u32)>,
    },
    /// Only where the session file resolves, for [`watch_path`]: nothing of
    /// it is read.
    Watch {
        path: &'a str,
    },
}

/// Exit statuses the script uses for refusals.
const EXIT_UNCONFINED: u32 = 3;
const EXIT_NO_HERDR: u32 = 4;
const EXIT_NO_PANE: u32 = 5;
const EXIT_NO_FILE: u32 = 6;
const EXIT_NO_MEDIA: u32 = 7;
const EXIT_TOO_LARGE: u32 = 8;
const EXIT_NO_STORE: u32 = 9;
const EXIT_MOVED: u32 = 10;
/// The resolver found the agent's HOME, a root or the file outside this
/// user's home: a lasting refusal with its own words, not a missing file.
const EXIT_OUTSIDE_HOME: u32 = 11;

/// Report the pane and its processes, then, given what to fetch, those
/// bytes of the session file once it resolves inside OMP's session folder.
/// An image read adds the blob its line names, once it resolves inside OMP's
/// blob store, and reports the pane again after it. Errors are silenced so
/// they never mix with the data.
fn script(source: BackendSource<'_>, pane: &str, fetch: Option<Fetch>) -> String {
    let pane = shell_quote(pane);
    let (report, mut script) = match source {
        BackendSource::Herdr(session) => {
            let session = shell_quote(session);
            // An OMH TUI pane names no session to Herdr (OMH keeps Herdr's
            // Hermes plugin from it): only there, [`OMH_BIND`] adds the
            // session OMH's own live record holds for that TUI's pid. A
            // Codex on the shared app-server (`codex --remote`) likewise
            // names none: [`CODEX_BIND`] asks the server.
            let report = format!(
                r#"hl_pane=$("$herdr" --session {session} pane get {pane} </dev/null) || exit {EXIT_NO_PANE}
hl_proc=$("$herdr" --session {session} pane process-info --pane {pane} </dev/null) || hl_proc='{{}}'
case $hl_pane in *'"agent":"omh"'*)
    hl_bound=$(printf '%s\n@@proc\n%s\n' "$hl_pane" "$hl_proc" | python3 -c {omh}) && hl_pane=$hl_bound;;
esac
case $hl_pane in *'"agent":"codex"'*)
    case $hl_pane in *'"agent_session"'*) ;; *)
        hl_bound=$(printf '%s\n@@proc\n%s\n' "$hl_pane" "$hl_proc" | python3 -c {codex}) && hl_pane=$hl_bound;;
    esac;;
esac
printf '%s\n\n@@proc\n%s\n' "$hl_pane" "$hl_proc"
"#,
                omh = shell_quote(OMH_BIND),
                codex = shell_quote(CODEX_BIND),
            );
            let script = format!(
                r#"exec 2>/dev/null
{find}printf '@@pane\n'
{report}"#,
                find = crate::util::find_herdr_or_exit(EXIT_NO_HERDR),
            );
            (report, script)
        }
        // The pane as Tern's own CLI reports it now; the checker prints a
        // Herdr-shaped report only while it is exactly this claim.
        BackendSource::Tern(core) => {
            let identity = &core.identity;
            let report = format!(
                r#"{find}
p=$("$t" process {pane} --json </dev/null) || exit {EXIT_NO_PANE}
i=$("$t" inspect --json </dev/null) || exit {EXIT_NO_PANE}
printf '%s\n@@inspect\n%s' "$p" "$i" | python3 -c {checker} {agent} {path} {pid} {pane} || exit {EXIT_NO_PANE}
"#,
                find = crate::tern::FIND,
                checker = shell_quote(TERN_REPORT),
                agent = shell_quote(identity.agent.name()),
                path = shell_quote(&identity.path),
                pid = shell_quote(&identity.pid.map(|pid| pid.to_string()).unwrap_or_default()),
            );
            let script = format!(
                r#"exec 2>/dev/null
printf '@@pane\n'
{report}"#
            );
            (report, script)
        }
        // The terminal as the core in that very session reports it now; the
        // checker prints Herdr-shaped reports from that live record only
        // while it makes exactly this claim, and otherwise stops the command
        // before it reads anything. The checker is carried once, unquoted in
        // a heredoc, however often the report runs (an image read reports
        // twice): one exec argument holds at most 128 KiB.
        BackendSource::Core(core) => {
            let identity = &core.identity;
            let address = shell_quote(&identity.terminal_id);
            let report = format!(
                r#"record=$(python3 -c {get} {session} {address}{run} </dev/null) || exit {EXIT_NO_PANE}
printf '%s' "$record" | python3 -c "$hl_check" {pane} {address} {agent} {path} {id} {pid} {start}{resolved} || exit {EXIT_NO_PANE}
"#,
                resolved = core.resolved.as_ref().map_or_else(String::new, |resolved| {
                    format!(
                        " {}",
                        shell_quote(&serde_json::to_string(resolved).unwrap_or_default())
                    )
                }),
                get = shell_quote(CORE_GET),
                session = shell_quote(&core.session),
                run = core
                    .run
                    .as_ref()
                    .map_or_else(String::new, |run| format!(" {}", shell_quote(run))),
                agent = shell_quote(identity.agent.name()),
                path = shell_quote(&identity.path),
                id = shell_quote(&core.session_id),
                pid = shell_quote(&identity.pid.map(|pid| pid.to_string()).unwrap_or_default()),
                start = shell_quote(
                    &identity
                        .start
                        .map(|start| start.to_string())
                        .unwrap_or_default()
                ),
            );
            let script = format!(
                r#"exec 2>/dev/null
hl_check=$(cat <<'HERDLINE_CHECK'
{CORE_REPORT}
HERDLINE_CHECK
)
printf '@@pane\n'
{report}"#
            );
            (report, script)
        }
        // The terminal as the core reports it now, and the facts of its
        // foreground process, for native to judge. A read of a file the
        // breadcrumb does not name stops here, after the facts.
        BackendSource::Probe(probe) => {
            let address = shell_quote(&probe.terminal);
            let wanted = match fetch {
                Some(Fetch::Lines(target)) => Some(target.path),
                Some(Fetch::Image { path, .. } | Fetch::Watch { path }) => Some(path),
                None => None,
            };
            let report = format!(
                r#"record=$(python3 -c {get} {session} {address} </dev/null) || exit {EXIT_NO_PANE}
printf '%s' "$record" | python3 -c {collect} {pane} {address}{wanted} || {{ status=$?; printf '\n@@proc\n{{}}'; [ "$status" -eq {other} ] && exit {other}; exit {EXIT_NO_PANE}; }}
printf '\n@@proc\n{{}}'
"#,
                collect = shell_quote(omp_probe::COLLECT),
                get = shell_quote(CORE_GET),
                session = shell_quote(&probe.session),
                wanted = wanted
                    .map(|path| format!(" {}", shell_quote(path)))
                    .unwrap_or_default(),
                other = omp_probe::EXIT_OTHER_FILE,
            );
            let script = format!(
                r#"exec 2>/dev/null
printf '@@pane\n'
{report}"#
            );
            (report, script)
        }
    };
    let (path, range, blob) = match fetch {
        None => return script,
        Some(Fetch::Watch { path }) => (path, None, None),
        Some(Fetch::Image {
            path,
            offset,
            len,
            blob,
        }) => (path, Some(format!("start={offset}\nlen={len}")), Some(blob)),
        Some(Fetch::Lines(target)) => (
            target.path,
            Some(match target.read {
                Read::Tail => format!(
                    "start=$(( size > {w} ? size - {w} : 0 ))\nlen={w}",
                    w = target.window
                ),
                // One byte early: the newline before `offset` shows the file was
                // only appended to.
                Read::After { offset } if offset > 0 => {
                    format!("start={}\nlen={}", offset - 1, target.window + 1)
                }
                Read::After { offset } => format!("start={offset}\nlen={}", target.window),
                Read::Before { offset } => {
                    let start = offset.saturating_sub(target.window);
                    format!("start={start}\nlen={}", offset - start)
                }
            }),
            None,
        ),
    };
    let resolve = match source {
        BackendSource::Herdr(session) => format!(
            r#"python3 - "$herdr" {session} {pane} {path} "$home""#,
            session = shell_quote(session),
            path = shell_quote(path),
        ),
        // A session the host proved by id (Claude, Codex) is found by that id;
        // a hook's file is confined and its header checked.
        BackendSource::Core(core) if core.resolved.is_some() => format!(
            r#"python3 - --core-id {agent} {id} "$home""#,
            agent = shell_quote(core.identity.agent.name()),
            id = shell_quote(&core.session_id),
        ),
        BackendSource::Core(core) | BackendSource::Tern(core) => format!(
            r#"python3 - --core-verify {agent} {path} {id} {argv} "$home""#,
            agent = shell_quote(core.identity.agent.name()),
            path = shell_quote(path),
            id = shell_quote(&core.session_id),
            argv = shell_quote(&Value::from(core.argv.clone()).to_string()),
        ),
        // The probe confirmed OMP's default profile: no argv shifts a root.
        BackendSource::Probe(_) => format!(
            r#"python3 - --core-verify omp {path} {id} '[]' "$home""#,
            path = shell_quote(path),
            id = shell_quote(omp_probe::session_of(path).unwrap_or_default()),
        ),
    };
    // A file OMP has not written yet (the resolver confined its path and found
    // its folder) is an empty page to a read, and to a watch the path itself:
    // the change that tells Chat is the file appearing.
    let unwritten = if range.is_some() {
        r"printf '\n@@file 0 0\n@@data\n'; exit 0".to_owned()
    } else {
        format!(r"printf '\n@@watch\n%s' {}; exit 0", shell_quote(path))
    };
    script.push_str(&format!(
        r#"home=$(realpath -- "$HOME") || exit {EXIT_UNCONFINED}
hl_resolver=$(cat <<'HERDLINE_RESOLVE'
{resolver}
HERDLINE_RESOLVE
)
real=$(printf '%s\n' "$hl_resolver" | {resolve}) || {{ status=$?; if [ "$status" -eq 12 ]; then {unwritten}; fi; [ "$status" -eq {EXIT_OUTSIDE_HOME} ] && exit {EXIT_OUTSIDE_HOME}; exit {EXIT_UNCONFINED}; }}
[ -f "$real" ] || exit {EXIT_NO_FILE}
"#,
        resolver = RESOLVER,
    ));
    let Some(range) = range else {
        script.push_str("printf '\\n@@watch\\n%s' \"$real\"\n");
        return script;
    };
    script.push_str(&format!(
        r#"size=$(wc -c < "$real") || exit {EXIT_NO_FILE}
size=$((size))
{range}
printf '\n@@file %s %s\n@@data\n' "$size" "$start"
tail -c +$((start + 1)) "$real" | head -c "$len"
"#,
    ));
    let Some(blob) = blob else {
        return script;
    };
    if let Some((hash, pid)) = blob {
        // Only a blob the entry names, and only the store's own file by that
        // name: no link out of it. The core checks the line exactly.
        script.push_str(&format!(
            r#"tail -c +$((start + 1)) "$real" | head -c "$len" | grep -qF -- '"{BLOB_PREFIX}{hash}"' || exit {EXIT_MOVED}
{store}blob=$(realpath -- "$store"/{hash}) || exit {EXIT_NO_MEDIA}
[ "$blob" = "$store"/{hash} ] || exit {EXIT_UNCONFINED}
[ -f "$blob" ] || exit {EXIT_NO_MEDIA}
bytes=$(wc -c < "$blob") || exit {EXIT_NO_MEDIA}
bytes=$((bytes))
[ "$bytes" -le {MAX_IMAGE} ] || exit {EXIT_TOO_LARGE}
printf '\n@@blob %s\n@@data\n' "$bytes"
head -c "$bytes" "$blob"
"#,
            store = blob_store(source, &pane, pid, hash),
        ));
    }
    script.push_str("printf '\\n@@after\\n'\n");
    script.push_str(&report);
    script
}

/// The session resolver, run on the host. It also resolves the blob store,
/// so a session root and the store follow the same profile rules.
pub(crate) const RESOLVER: &str = crate::host_assets::TRANSCRIPT_RESOLVE_SESSION;

/// Checks a live herdr-core terminal record against a confirmed claim on
/// the host, and only then reports it as Herdr would.
const CORE_REPORT: &str = crate::host_assets::TRANSCRIPT_CORE_REPORT;
/// The same for a Tern pane, from the Tern CLI's `process` and `inspect`.
const TERN_REPORT: &str = crate::host_assets::TRANSCRIPT_TERN_REPORT;
/// The source a Herdline-launched Gemini's identity carries on either backend.
pub(crate) const GEMINI_SOURCE: &str = gemini::binding::SOURCE;
/// Names an OMH TUI pane's Hermes session from OMH's own live record, in
/// Herdr's `agent_session` shape (`host/py/transcript/omh_bind.py`).
const OMH_BIND: &str = crate::host_assets::TRANSCRIPT_OMH_BIND;
/// Names the thread of a Codex attached to the shared app-server, in Herdr's
/// `agent_session` shape (`host/py/transcript/codex_bind.py`).
const CODEX_BIND: &str = crate::host_assets::TRANSCRIPT_CODEX_BIND;
const CORE_GET: &str = crate::host_assets::TRANSCRIPT_CORE_GET;

/// The linked core's incarnation, obtained from its local socket peer and Linux procfs.
pub(crate) fn core_run(exec: &Exec, session: &str, id: &str, pid: u64) -> Option<String> {
    if id.is_empty() || pid == 0 {
        return None;
    }
    let command = format!(
        "python3 -c {} {} --run {} {pid}",
        shell_quote(CORE_GET),
        shell_quote(session),
        shell_quote(id),
    );
    let output = exec.run(command, Duration::from_secs(3), 128).ok()?;
    if output.exit_status != Some(0) {
        return None;
    }
    let run = std::str::from_utf8(&output.tail).ok()?.trim();
    let (boot, process) = run.split_once(':')?;
    let (ns, start) = process.split_once(':')?;
    (boot.len() == 32
        && boot.bytes().all(|byte| byte.is_ascii_hexdigit())
        && ns.parse::<u64>().ok().is_some_and(|ns| ns > 0)
        && start.parse::<u64>().ok().is_some_and(|start| start > 0))
    .then(|| run.to_owned())
}

/// Read the current core agent through the live record, checking its claim.
pub(crate) fn core_instance(exec: &Exec, core: &Core) -> Result<Option<Identity>> {
    let output = exec.run(
        sh(&report_script(
            BackendSource::Core(core),
            &core.identity.pane_id,
        )),
        TIMEOUT,
        HEADER_ROOM,
    )?;
    parse_instance(output.exit_status, &output.tail)
}

/// Read the current Tern agent through the CLI, checking its claim.
pub(crate) fn tern_instance(exec: &Exec, core: &Core) -> Result<Option<Identity>> {
    let output = exec.run(
        sh(&report_script(
            BackendSource::Tern(core),
            &core.identity.pane_id,
        )),
        TIMEOUT,
        HEADER_ROOM,
    )?;
    parse_instance(output.exit_status, &output.tail)
}

/// What tells a read of `expect` that there is more: the session file that
/// read comes from, resolved and confined on the host exactly as it is (one
/// short command, nothing of the file read); for an agent with a store of
/// its own on disk, the file, database or folder its reader names in a
/// watch read ([`Agent::store_watch`]); or for OpenCode and Kilo, which keep
/// history in their own server, that server's event stream behind the same
/// instance gate their controls use. A pane that holds another instance
/// now, or a session nothing is written for yet, is an error, never a
/// file. An OMP or Pi with a known pid is watched with its live reply too,
/// which its ingress endpoint pushes when the extension is loaded there.
pub(crate) fn watch_path(
    exec: &Exec,
    source: BackendSource<'_>,
    pane: &str,
    expect: &Identity,
) -> Result<Option<crate::watch::Target>> {
    if matches!(expect.agent.reader(), Reader::Store(_)) {
        return match expect.agent.store_watch() {
            Some(watch) => {
                watch(exec, source, pane, expect).map(|path| Some(crate::watch::Target::File(path)))
            }
            None => {
                Ok(crate::agent_chat::watch_script(source, expect)
                    .map(crate::watch::Target::Script))
            }
        };
    }
    let script = script(source, pane, Some(Fetch::Watch { path: &expect.path }));
    let output = exec.run(sh(&script), TIMEOUT, HEADER_ROOM + PATH_LIMIT)?;
    let (report, path) = split(&output.tail, b"\n@@watch\n").ok_or(Error::NoTranscript)?;
    let reply = parse_reply(output.exit_status, report)?;
    let (current, _) = reported(source, pane, &reply.pane, &reply.process)?;
    if current != *expect || path.is_empty() || path.len() > PATH_LIMIT {
        return Err(Error::NoTranscript);
    }
    let path = path.to_vec();
    Ok(Some(match expect.pid {
        Some(pid) if matches!(expect.agent, Agent::Omp | Agent::Pi) => crate::watch::Target::Live {
            path,
            pid,
            session: expect.path.clone(),
        },
        _ => crate::watch::Target::File(path),
    }))
}

/// Sets `$store`: the blob store OMP process `pid` writes to, resolved by
/// [`RESOLVER`]'s `--blob-store` from the same profile and agent dir as the
/// session roots, with its arguments from Herdr's process-info for `pane`
/// (both already shell-quoted). Exit 3 is a store outside `$HOME`; any other
/// failure, python missing or nothing printed included, is an unknown store,
/// never a guessed one.
fn blob_store(source: BackendSource<'_>, pane: &str, pid: u32, hash: &str) -> String {
    let hash = shell_quote(hash);
    let resolve = match source {
        BackendSource::Herdr(session) => format!(
            r#"python3 - --blob-store "$herdr" {session} {pane} {pid} "$home" {hash}"#,
            session = shell_quote(session),
        ),
        // Native checked `pid` is the terminal's foreground leader.
        BackendSource::Core(core) | BackendSource::Tern(core) => format!(
            r#"python3 - --core-blob-store {argv} "$home" {hash}"#,
            argv = shell_quote(&Value::from(core.argv.clone()).to_string()),
        ),
        BackendSource::Probe(_) => format!(r#"python3 - --core-blob-store '[]' "$home" {hash}"#),
    };
    format!(
        r#"store=$(printf '%s\n' "$hl_resolver" | {resolve}) || {{ status=$?; [ "$status" -eq {EXIT_UNCONFINED} ] && exit {EXIT_UNCONFINED}; exit {EXIT_NO_STORE}; }}
[ -n "$store" ] || exit {EXIT_NO_STORE}
"#
    )
}

#[derive(Debug)]
struct Reply<'a> {
    pane: Value,
    process: Value,
    file: Option<File<'a>>,
}

#[derive(Debug, PartialEq, Eq)]
struct File<'a> {
    size: u64,
    start: u64,
    data: &'a [u8],
}

fn parse_reply(exit_status: Option<u32>, bytes: &[u8]) -> Result<Reply<'_>> {
    match exit_status {
        // The probe's facts name another file than the one asked for: they
        // are judged, and nothing of either file was read.
        Some(0 | omp_probe::EXIT_OTHER_FILE) => {}
        Some(EXIT_UNCONFINED) => return Err(Error::TranscriptUnconfined),
        Some(EXIT_OUTSIDE_HOME) => return Err(Error::Transcript(Stop::OutsideHome)),
        Some(EXIT_NO_HERDR) => return Err(Error::HerdrNotFound),
        Some(EXIT_NO_PANE) => return Err(Error::PaneGone),
        Some(EXIT_NO_FILE) => return Err(Error::NoTranscript),
        _ => return Err(Error::BadReply),
    }
    let rest = bytes.strip_prefix(b"@@pane\n").ok_or(Error::BadReply)?;
    let (pane, rest) = split(rest, b"\n@@proc\n").ok_or(Error::BadReply)?;
    let (process, file) = match split(rest, b"\n@@file ") {
        Some((process, file)) => (process, Some(file)),
        None => (rest, None),
    };
    let file = file.map(parse_file).transpose()?;
    Ok(Reply {
        pane: serde_json::from_slice(pane)?,
        // A Herdr without process info leaves the PID unknown.
        process: serde_json::from_slice(process).unwrap_or(Value::Null),
        file,
    })
}

fn parse_file(bytes: &[u8]) -> Result<File<'_>> {
    let (header, data) = split(bytes, b"\n@@data\n").ok_or(Error::BadReply)?;
    let header = std::str::from_utf8(header).map_err(|_| Error::BadReply)?;
    let mut numbers = header.split(' ').map(str::parse::<u64>);
    match (numbers.next(), numbers.next(), numbers.next()) {
        (Some(Ok(size)), Some(Ok(start)), None) => Ok(File { size, start, data }),
        _ => Err(Error::BadReply),
    }
}

fn split<'a>(bytes: &'a [u8], marker: &[u8]) -> Option<(&'a [u8], &'a [u8])> {
    let at = bytes
        .windows(marker.len())
        .position(|window| window == marker)?;
    Some((&bytes[..at], &bytes[at + marker.len()..]))
}

/// The pane's transcript identity and agent status, from `pane get` and
/// `pane process-info`.
fn identity(pane: &Value, process: &Value) -> Result<(Identity, String)> {
    // Gemini reports no session to Herdr: only the owned launcher's binding
    // names one, and a Gemini pane without it is refused, never matched by
    // its cwd or latest file. So `gemini` is not in the reported-ref list.
    if let Some(identity) = gemini::binding::identity(pane, process)? {
        return Ok((identity, agent_status(&pane["result"]["pane"])));
    }
    // Letta: only Herdr's own `herdr:letta` id ref beside exactly one
    // foreground `letta` process names one; its module refuses anything else,
    // never the latest conversation, the cwd or the cloud.
    if let Some(identity) = letta::identity(pane, process)? {
        return Ok((identity, agent_status(&pane["result"]["pane"])));
    }
    let pane = &pane["result"]["pane"];
    let session = &pane["agent_session"];
    if pane["agent"] == "omp" && session.is_null() {
        let processes = &process["result"]["process_info"]["foreground_processes"];
        if processes.as_array().is_some_and(|items| {
            items.len() == 1
                && items[0]["name"] == "omp"
                && items[0]["pid"].as_u64().is_some_and(|pid| pid > 0)
        }) {
            return Err(Error::Transcript(Stop::Pending));
        }
    }
    let agent = session["agent"]
        .as_str()
        .and_then(Agent::parse)
        .filter(|agent| agent.reports_session())
        .ok_or(Error::NoTranscript)?;
    // The agent's own reported reference, held exactly as Herdr gives it:
    // the session file for `path` (OMP, Pi), the session id for `id` (the
    // rest). Resolution stays in the host script, so identity cannot drift.
    let (kind, value) = match (session["kind"].as_str(), session["value"].as_str()) {
        (Some("path"), Some(value)) if agent.path_ref() => ("path", value),
        (Some("id"), Some(value)) if agent.valid_id(value) => ("id", value),
        _ => return Err(Error::NoTranscript),
    };
    if kind == "path" && !confined(agent, value) {
        return Err(Error::TranscriptUnconfined);
    }
    let text = |value: &Value| value.as_str().map(str::to_owned).ok_or(Error::BadReply);
    let identity = Identity {
        pane_id: text(&pane["pane_id"])?,
        terminal_id: text(&pane["terminal_id"])?,
        // The pane's foreground process must be that agent's own name; Hermes
        // and Kilo each run as either of two, Mastra Code usually as node,
        // Kimi Code as either of two or as node running its npm entry.
        pid: agent.foreground_pid(process),
        path: value.to_owned(),
        agent,
        source: text(&session["source"]).unwrap_or_else(|_| format!("herdr:{}", agent.name())),
        kind: kind.to_owned(),
        start: if session["source"]
            .as_str()
            .is_some_and(|source| source.starts_with("herdline-core:"))
        {
            process["result"]["process_info"]["foreground_processes"][0]["start"].as_u64()
        } else {
            None
        },
    };
    Ok((identity, agent_status(pane)))
}

/// Herdr's agent status for the pane, when it is a plain word.
fn agent_status(pane: &Value) -> String {
    pane["agent_status"]
        .as_str()
        .filter(|status| {
            status.len() <= 32
                && status
                    .bytes()
                    .all(|byte| byte.is_ascii_lowercase() || byte == b'_')
        })
        .unwrap_or("unknown")
        .to_owned()
}

/// A session id (`[A-Za-z0-9._-]+`, no `/`, `..`, leading `.`) exactly as
/// Herdr records it; anything else is not an id any engine can resolve.
pub(crate) fn session_id(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= 512
        && !value.starts_with('.')
        && value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'.' | b'_' | b'-'))
}

/// How an agent's history is read: byte ranges of a JSONL file, or a host
/// script of its own that pages its store.
#[derive(Clone, Copy)]
enum Reader {
    Lines,
    Store(StorePage),
}

type StorePage = fn(&Exec, BackendSource<'_>, &str, &Identity, Read, bool) -> Result<Response>;
type StoreWatch = fn(&Exec, BackendSource<'_>, &str, &Identity) -> Result<Vec<u8>>;

impl Agent {
    fn reader(self) -> Reader {
        match self {
            Self::Omp | Self::Pi | Self::Claude | Self::Codex => Reader::Lines,
            Self::OpenCode => Reader::Store(host_page::page::<opencode::OpenCode>),
            Self::Qwen => Reader::Store(qwen::page),
            Self::Hermes => Reader::Store(host_page::page::<hermes::Hermes>),
            Self::Kilo => Reader::Store(host_page::page::<kilo::Kilo>),
            Self::Grok => Reader::Store(host_page::page::<grok::Grok>),
            Self::Copilot => Reader::Store(host_page::page::<copilot::Copilot>),
            Self::MastraCode => Reader::Store(host_page::page::<mastracode::MastraCode>),
            Self::Kimi => Reader::Store(kimi::page),
            Self::Gemini => Reader::Store(gemini::binding::page),
            Self::Letta => Reader::Store(letta::page),
        }
    }

    /// For an agent whose store is files on the host, where its reader
    /// reads from, which the host watcher follows: a JSONL file, a SQLite
    /// database (its `-wal` too), or a folder. None for OpenCode and Kilo,
    /// told by their server's event stream, and for a [`Reader::Lines`] agent.
    fn store_watch(self) -> Option<StoreWatch> {
        match self {
            Self::Omp | Self::Pi | Self::Claude | Self::Codex | Self::OpenCode | Self::Kilo => None,
            Self::Qwen => Some(qwen::watch),
            Self::Hermes => Some(host_page::watch::<hermes::Hermes>),
            Self::Grok => Some(host_page::watch::<grok::Grok>),
            Self::Copilot => Some(host_page::watch::<copilot::Copilot>),
            Self::MastraCode => Some(host_page::watch::<mastracode::MastraCode>),
            Self::Kimi => Some(kimi::watch),
            Self::Gemini => Some(gemini::binding::watch),
            Self::Letta => Some(letta::watch),
        }
    }

    /// Whether `value` is a session id this agent can have written: the
    /// generic id syntax, and for some agents their own id format.
    pub(crate) fn valid_id(self, value: &str) -> bool {
        session_id(value)
            && match self {
                Self::Qwen => qwen::session_id(value),
                Self::Kilo => kilo::session_id(value),
                Self::Copilot => copilot::session_id(value),
                Self::Kimi => kimi::session_id(value),
                _ => true,
            }
    }

    /// The pane's foreground process that is this agent: its own name, or
    /// for some agents the other names they run as.
    pub(crate) fn foreground_pid(self, process: &Value) -> Option<u32> {
        match self {
            Self::Hermes => hermes::foreground_pid(process),
            Self::Kilo => foreground_pid(process, &kilo::PROCESS_NAMES, &[]),
            Self::MastraCode => mastracode::pid(process),
            Self::Kimi => kimi::foreground_pid(process),
            Self::Qwen => {
                foreground_pid(process, &["qwen"], &["@qwen-code", "qwen-code", "cli.js"])
            }
            Self::Copilot => {
                foreground_pid(process, &["copilot"], &["@github", "copilot", "index.js"])
            }
            _ => foreground_pid(process, &[self.name()], &[]),
        }
    }
}

/// Process names Herdr reports for a Node main thread (`comm`): plain
/// `node`, Node 26's `node-MainThread`, and the other runtimes that launch
/// an npm agent entry.
pub(crate) const NODE_NAMES: [&str; 4] = ["node", "node-MainThread", "nodejs", "bun"];

/// Whether `process` is a Node runtime whose script (the first argument after
/// argv\[0\] that is no option) is the agent: its file stem is one of `names`
/// (`.../bin/qwen`, `.../letta.js`), or its path ends in the npm package
/// `entry`, ASCII case folded. Session ownership is checked separately.
pub(crate) fn node_launch(process: &Value, names: &[&str], entry: &[&str]) -> bool {
    if !NODE_NAMES.iter().any(|name| process["name"] == *name) {
        return false;
    }
    let Some(script) = process["argv"].as_array().and_then(|argv| {
        argv.iter()
            .skip(1)
            .filter_map(Value::as_str)
            .find(|arg| !arg.starts_with('-'))
    }) else {
        return false;
    };
    let parts: Vec<&str> = script
        .split(['/', '\\'])
        .filter(|part| !part.is_empty())
        .collect();
    let Some(last) = parts.last() else {
        return false;
    };
    let stem = last
        .strip_suffix(".js")
        .or_else(|| last.strip_suffix(".mjs"))
        .or_else(|| last.strip_suffix(".cjs"))
        .unwrap_or(last);
    names.iter().any(|name| stem.eq_ignore_ascii_case(name))
        || (!entry.is_empty()
            && parts.len() >= entry.len()
            && parts[parts.len() - entry.len()..]
                .iter()
                .zip(entry)
                .all(|(part, want)| part.eq_ignore_ascii_case(want)))
}

/// The pane's foreground process that is the agent: the first one named in
/// `names`, else the first Node launch of it ([`node_launch`]). OMP stays the
/// only agent whose blob store a media read may ever touch.
pub(crate) fn foreground_pid(process: &Value, names: &[&str], entry: &[&str]) -> Option<u32> {
    let all = process["result"]["process_info"]["foreground_processes"].as_array()?;
    all.iter()
        .find(|process| names.iter().any(|name| process["name"] == *name))
        .or_else(|| {
            all.iter()
                .find(|process| node_launch(process, names, entry))
        })?["pid"]
        .as_u64()
        .and_then(|pid| u32::try_from(pid).ok())
}

/// Syntax admission only: the host resolves the actual process-configured
/// session root and checks canonical containment before reading any bytes.
pub(crate) fn confined(agent: Agent, path: &str) -> bool {
    if !agent.path_ref() {
        return false;
    }
    path.len() <= PATH_LIMIT
        && path.starts_with('/')
        && path.ends_with(".jsonl")
        && !path.chars().any(char::is_control)
        && path
            .split('/')
            .all(|segment| segment != ".." && segment != ".")
}

#[derive(Debug, PartialEq, Eq)]
enum Plan<'a> {
    Lines {
        start: u64,
        end: u64,
        lines: &'a [u8],
    },
    /// The file is shorter, or the bytes at a known boundary moved.
    Rewritten,
    /// No complete line fits the window.
    Grow,
}

/// The complete lines in what was read; a partial line at either edge is
/// left for a later read.
fn plan<'a>(read: Read, file: &File<'a>, window: u64) -> Plan<'a> {
    let data = file.data;
    match read {
        Read::Tail => match complete(data, file.start, file.start > 0) {
            Some((start, end, lines)) => Plan::Lines { start, end, lines },
            None if file.start > 0 => Plan::Grow,
            None => Plan::Lines {
                start: 0,
                end: 0,
                lines: &[],
            },
        },
        Read::After { offset } => {
            if file.size < offset {
                return Plan::Rewritten;
            }
            let data = if offset > 0 {
                match data.split_first() {
                    Some((b'\n', rest)) => rest,
                    _ => return Plan::Rewritten,
                }
            } else {
                data
            };
            match complete(data, offset, false) {
                Some((start, end, lines)) => Plan::Lines { start, end, lines },
                // A line longer than the window, or one still being written.
                None if data.len() as u64 >= window => Plan::Grow,
                None => Plan::Lines {
                    start: offset,
                    end: offset,
                    lines: &[],
                },
            }
        }
        Read::Before { offset } => {
            if file.size < offset {
                return Plan::Rewritten;
            }
            if offset == 0 {
                return Plan::Lines {
                    start: 0,
                    end: 0,
                    lines: &[],
                };
            }
            if data.last() != Some(&b'\n') {
                return Plan::Rewritten;
            }
            match complete(data, file.start, file.start > 0) {
                Some((start, end, lines)) => Plan::Lines { start, end, lines },
                None => Plan::Grow,
            }
        }
    }
}

/// `data` read from `start`, without a leading partial line when
/// `skip_partial` and up to its last newline; `None` without a whole line.
fn complete(data: &[u8], start: u64, skip_partial: bool) -> Option<(u64, u64, &[u8])> {
    let skip = if skip_partial {
        data.iter().position(|&byte| byte == b'\n')? + 1
    } else {
        0
    };
    let rest = &data[skip..];
    let last = rest.iter().rposition(|&byte| byte == b'\n')?;
    let first = start + skip as u64;
    Some((first, first + last as u64 + 1, &rest[..=last]))
}

/// The entries the complete lines `lines` hold, parsed by `agent`'s own
/// record format. Claude splits one message across lines with a shared
/// message id: every part shows, its `usage` is counted once per id.
fn entries(agent: Agent, lines: &[u8], start: u64) -> Vec<Entry> {
    let mut offset = start;
    let mut entries = Vec::new();
    let mut used = std::collections::HashSet::new();
    for line in lines.split_inclusive(|&byte| byte == b'\n') {
        let at = offset;
        offset += line.len() as u64;
        let value: Value = match serde_json::from_slice(line) {
            Ok(value) => value,
            Err(error) => {
                tracing::debug!(%error, offset = at, "transcript line skipped");
                continue;
            }
        };
        let mut entry = match agent {
            Agent::Pi => pi::normalize(&value, at, offset),
            Agent::Claude => claude::normalize(&value, at, offset),
            Agent::Codex => match codex::entry(&value, at, offset, &mut used) {
                Some(entry) => entry,
                None => continue,
            },
            _ => entry(&value, at, offset),
        };
        // One `usage` per message id, however many content lines share it.
        if let Some(key) = message_key(agent, &value)
            && !used.insert(key)
        {
            entry.usage = None;
        }
        entries.push(entry);
    }
    entries
}

fn message_key(agent: Agent, value: &Value) -> Option<String> {
    match agent {
        Agent::Pi => pi::message_key(value),
        Agent::Claude => claude::message_key(value),
        _ => None,
    }
}

pub(super) fn entry(value: &Value, offset: u64, end: u64) -> Entry {
    let id = value["id"].as_str().map(str::to_owned);
    let parent_id = value["parentId"].as_str().map(str::to_owned);
    let (kind, role, mut blocks) = match value["type"].as_str() {
        Some("message") => message(&value["message"]),
        Some("compaction") => (
            Kind::Compaction,
            None,
            value["summary"]
                .as_str()
                .map(|summary| vec![text_block(summary, false)])
                .unwrap_or_default(),
        ),
        Some("custom_message") if value["display"] == true => (
            Kind::Message,
            Some("custom".to_owned()),
            content(&value["content"]),
        ),
        _ => (Kind::Other, None, Vec::new()),
    };
    // Only a shown message carries its time, usage and stop reason.
    let none = Value::Null;
    let message = if kind == Kind::Message && value["type"] == "message" {
        &value["message"]
    } else {
        &none
    };
    let steer = if message["role"] == "user" {
        if message["liveSteered"] == true {
            Some(Steer::Live)
        } else if message["steering"] == true {
            Some(Steer::Steering)
        } else {
            None
        }
    } else {
        None
    };
    if let Some(stop) = turn_stop(message) {
        blocks.push(stop);
    }
    Entry {
        id,
        parent_id,
        offset,
        end,
        kind,
        role,
        blocks,
        timestamp: message["timestamp"].as_u64(),
        usage: message_usage(message),
        stop_reason: message["stopReason"]
            .as_str()
            .map(|reason| cap(reason, 32).0),
        steer,
        subagent_ends: subagents::completions(if value["type"] == "custom_message" {
            value
        } else {
            message
        }),
        model: recorded_metadata(message, "model"),
        provider: recorded_metadata(message, "provider"),
    }
}

/// The quiet line under a turn OMP ended without finishing it: a stop
/// (`aborted`, as Esc or a Stop leaves it), or a failed attempt with its
/// own message, cut short.
fn turn_stop(message: &Value) -> Option<Block> {
    if message["role"] != "assistant" {
        return None;
    }
    let (marker, text) = match message["stopReason"].as_str()? {
        "aborted" => (Marker::Stopped, String::new()),
        "error" => (
            Marker::Failed,
            message["errorMessage"]
                .as_str()
                .map(|error| error.split_whitespace().collect::<Vec<_>>().join(" "))
                .unwrap_or_default(),
        ),
        _ => return None,
    };
    let (text, truncated) = cap(&text, STOP_MESSAGE_BYTES);
    Some(Block::Marker {
        marker,
        text,
        truncated,
    })
}

/// How much of a failed turn's message its stop line carries.
const STOP_MESSAGE_BYTES: usize = 160;

/// No provider inference or live settings lookup: only an assistant's own recorded field.
fn recorded_metadata(message: &Value, field: &str) -> Option<String> {
    if message["role"] != "assistant" {
        return None;
    }
    message[field]
        .as_str()
        .filter(|text| !text.trim().is_empty())
        .map(|text| cap(text, 256).0)
}

/// The content parts of a line, where [`content`] and [`tool_result`] read
/// them; a media read finds an image's `part` in the same array.
fn content_parts(value: &Value) -> Option<&Vec<Value>> {
    match value["type"].as_str()? {
        "message" => value["message"]["content"].as_array(),
        "custom_message" => value["content"].as_array(),
        _ => None,
    }
}

/// Usage with every count OMP writes; a cost that is not a finite,
/// non-negative number is absent rather than guessed.
pub(super) fn usage(usage: &Value) -> Option<Usage> {
    Some(Usage {
        input: usage["input"].as_u64()?,
        output: usage["output"].as_u64()?,
        total_tokens: usage["totalTokens"].as_u64()?,
        cost: usage["cost"]["total"]
            .as_f64()
            .filter(|cost| cost.is_finite() && *cost >= 0.0),
        cache_read: usage["cacheRead"].as_u64(),
        cache_write: usage["cacheWrite"].as_u64(),
        ..Default::default()
    })
}

/// OMP's usage of an assistant `message`, with the turn's timing.
fn message_usage(message: &Value) -> Option<Usage> {
    let millis = |key: &str| {
        message[key]
            .as_f64()
            .filter(|ms| ms.is_finite() && *ms >= 0.0)
            .map(|ms| ms.round() as u64)
    };
    usage(&message["usage"]).map(|usage| Usage {
        duration_ms: millis("duration"),
        ttft_ms: millis("ttft"),
        ..usage
    })
}

fn message(message: &Value) -> (Kind, Option<String>, Vec<Block>) {
    let role = message["role"].as_str().unwrap_or_default();
    if role == "custom" && message["display"] == false {
        return (Kind::Other, None, Vec::new());
    }
    let blocks = if role == "toolResult" {
        vec![tool_result(message)]
    } else {
        content(&message["content"])
    };
    (Kind::Message, Some(cap(role, 32).0), blocks)
}

fn tool_result(message: &Value) -> Block {
    let parts = message["content"]
        .as_array()
        .map(Vec::as_slice)
        .unwrap_or_default();
    let text = parts
        .iter()
        .filter_map(|part| part["text"].as_str())
        .collect::<Vec<_>>()
        .join("\n");
    let (text, truncated) = cap(&plain_text(text.as_bytes()), RESULT_LIMIT);
    Block::ToolResult {
        call_id: string(&message["toolCallId"]),
        name: string(&message["toolName"]),
        text,
        is_error: message["isError"] == true,
        images: parts
            .iter()
            .enumerate()
            .filter(|(_, part)| part["type"] == "image")
            .map(|(part, value)| image_part(part, value))
            .collect(),
        truncated,
        exit_code: message["details"]["exitCode"].as_i64(),
        answers: if message["toolName"] == "ask" {
            message["details"]["answers"]
                .as_array()
                .map(|answers| {
                    answers
                        .iter()
                        .take(128)
                        .filter_map(|answer| {
                            Some(FormAnswer {
                                name: cap(answer["name"].as_str().unwrap_or_default(), 256).0,
                                question: cap(answer["question"].as_str()?, TEXT_LIMIT).0,
                                answer: cap(answer["answer"].as_str()?, TEXT_LIMIT).0,
                                options: answer["options"]
                                    .as_array()
                                    .map(|options| {
                                        options
                                            .iter()
                                            .take(256)
                                            .filter_map(|option| {
                                                Some(FormAnswerOption {
                                                    label: cap(
                                                        option["label"].as_str()?,
                                                        TEXT_LIMIT,
                                                    )
                                                    .0,
                                                    selected: option["selected"].as_bool()?,
                                                })
                                            })
                                            .collect()
                                    })
                                    .unwrap_or_default(),
                            })
                        })
                        .collect()
                })
                .unwrap_or_default()
        } else {
            Vec::new()
        },
        timed_out: message["toolName"] == "ask" && message["details"]["timedOut"] == true,
        subagents: if message["toolName"] == "task" {
            subagents::snapshot(&message["details"])
        } else {
            Vec::new()
        },
    }
}

/// Message content: a string, or an array of typed parts.
fn content(content: &Value) -> Vec<Block> {
    if let Some(text) = content.as_str() {
        return vec![text_block(text, false)];
    }
    match content.as_array() {
        Some(parts) => content_blocks(parts),
        None => Vec::new(),
    }
}

/// An array of typed content parts as blocks; the live reply reads its parts the same way
/// ([`crate::watch`]), so a block keeps its index when the finished message replaces it.
pub(crate) fn content_blocks(parts: &[Value]) -> Vec<Block> {
    parts
        .iter()
        .enumerate()
        .filter_map(|(index, part)| match part["type"].as_str()? {
            "text" => Some(text_block(part["text"].as_str()?, false)),
            "thinking" => Some(text_block(part["thinking"].as_str()?, true)),
            "toolCall" => Some(tool_call(part)),
            "image" => Some(Block::Image(image_part(index, part))),
            _ => None,
        })
        .collect()
}

/// Where image part `part` keeps its bytes. The data itself never leaves
/// the host on a poll.
pub(super) fn image_part(part: usize, value: &Value) -> Image {
    let source = match value["data"].as_str() {
        Some(data) => match data.strip_prefix(BLOB_PREFIX) {
            Some(hash) if blob_hash(hash) => Source::Blob {
                hash: hash.to_owned(),
            },
            Some(_) => Source::Unreadable,
            None if !data.is_empty() => Source::Inline {
                bytes: inline_bytes(data),
            },
            None => Source::Unreadable,
        },
        None => Source::Unreadable,
    };
    Image { part, source }
}

pub(super) fn text_block(text: &str, thinking: bool) -> Block {
    let (text, truncated) = cap(text, TEXT_LIMIT);
    if thinking {
        Block::Thinking { text, truncated }
    } else {
        Block::Text { text, truncated }
    }
}

pub(super) fn tool_call(part: &Value) -> Block {
    let mut arguments = part["arguments"].clone();
    // OMP repeats the intent as `i` among the arguments.
    if let Some(arguments) = arguments.as_object_mut() {
        arguments.remove("i");
    }
    let args = match &arguments {
        Value::Null => String::new(),
        arguments => serde_json::to_string_pretty(arguments).unwrap_or_default(),
    };
    let (args, truncated) = cap(&args, ARGS_LIMIT);
    Block::ToolCall {
        call_id: string(&part["id"]),
        name: cap(&string(&part["name"]), 128).0,
        args,
        intent: part["intent"].as_str().map(|intent| cap(intent, 512).0),
        truncated,
    }
}

pub(super) fn string(value: &Value) -> String {
    value.as_str().unwrap_or_default().to_owned()
}

/// At most `limit` bytes of `text`, cut at a character boundary.
pub(super) fn cap(text: &str, limit: usize) -> (String, bool) {
    if text.len() <= limit {
        return (text.to_owned(), false);
    }
    let mut end = limit;
    while !text.is_char_boundary(end) {
        end -= 1;
    }
    (text[..end].to_owned(), true)
}

/// RFC 3339 (`2026-11-09T13:23:53Z`, `…+00:00`, `…-05:00`) to epoch ms, as
/// any engine's timestamp field is written. Short or malformed text parses
/// to nothing rather than panicking; the zone and fractional seconds are
/// taken exactly as written.
pub(super) fn iso_timestamp(text: &str) -> Option<u64> {
    let at = chrono::DateTime::parse_from_rfc3339(text).ok()?;
    u64::try_from(at.timestamp_millis()).ok()
}
