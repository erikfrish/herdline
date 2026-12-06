//! Which Gemini session belongs to a pane, and its bytes, read only. Gemini
//! reports no session to Herdr, so the binding is Herdline's own: the owned
//! launcher (`wrapper.js`, installed as `gemini`), its pane sidecar, and the
//! SessionStart hook (`hook.js`) that reports the session uuid with the
//! launcher's pid and nonce as pane tokens. Herdr keeps tokens after the
//! process exits and keys them by source, not pid (terminal/metadata.rs:
//! 61-126, state.rs:570-607), so every read proves, before and again after
//! the file is read, that the binding is live:
//!
//! - (a) Herdr detects the pane's agent as exactly `gemini`;
//! - (b) the tokens are well formed, and one foreground process has
//!   `hl_gemini_pid`;
//! - (c) that process is `node <dir>/gemini` in Herdr's own argv;
//! - (d) the pane's sidecar is this uid's, 0600 in a 0700 dir, no link, at
//!   most 256 bytes, and names that pid with the nonce `hl_gemini_gen`, and
//!   that launch's published `<pane>.<nonce>.session` is exactly
//!   `hl_gemini_id` (tokens Herdr kept past a SessionStart it did not take
//!   are refused); the runtime dir holding them is a private dir of this uid
//!   and its own realpath, so no ancestor is a link (`sidecar.js` holds the
//!   same rule). The sidecar is named by the pane id, so a pane Herdr
//!   renumbered finds another pane's sidecar or none, and is refused;
//! - (e) exactly one `session-*-<id8>.jsonl` under Gemini's project dirs has
//!   that uuid as its header, and the folded file has it too;
//! - (f) that file is under `$GEMINI_CLI_HOME` or `$HOME`, inside home, with
//!   no link on the way, and within the size one read parses in full.
//!
//! Gemini v0.68.0 keeps chats in `<home>/.gemini/tmp/<project slug>/chats`
//! (Storage.getProjectTempDir and ProjectRegistry.getShortId, bundle
//! chunk-RCB6BI5H.js:253340-253344, 252874-253150) and names a main session
//! `session-<YYYY-MM-DDTHH-MM>[-<n>]-<id8>.jsonl`
//! (chatRecordingService.ts:806-823). The slug dir's `.project_root` holds
//! the project root whose sha256 is the header's projectHash
//! (paths.ts:318-320). No latest-file guess: the id picks the file or none.
//!
//! A running `invoke_agent` child records itself beside the session, in
//! `chats/<uuid>/<child uuid>.jsonl`. With the session go the newest
//! [`MAX_RUNNING`] of those the session does not name as an `agentId`:
//! regular files only, no link followed, each its first 16 KiB and last
//! 64 KiB in whole lines; their sizes and mtimes are in the stamp.
//!
//! An already-running Gemini started without the launcher has no tokens or
//! no sidecar and is always refused.

use super::{MAX_RUNNING, fold};
use crate::agent::Agent;
use crate::transcript::Stop;
use crate::transcript::host_page;
use crate::transcript::{
    BackendSource, HEADER_ROOM, Identity, MAX_WINDOW, Read, Response, read_timeout,
};
use crate::{Error, Result, ssh::Exec};
use serde_json::{Value, json};

/// The source the hook reports with, and the identity's `source`.
pub(in crate::transcript) const SOURCE: &str = "user:gemini-session";
/// The pane tokens the hook reports.
pub(super) const TOKEN_ID: &str = "hl_gemini_id";
pub(super) const TOKEN_PID: &str = "hl_gemini_pid";
pub(super) const TOKEN_GEN: &str = "hl_gemini_gen";

/// Typed refusals.
/// A Gemini pane without well-formed binding tokens: started without the
/// launcher, or before its SessionStart reported.
pub(super) const UNBOUND: &str = "gemini_session_unbound";
/// The tokens name a process that is not the pane's launcher now, or a
/// sidecar that is missing or holds another nonce: a stale binding.
pub(super) const STALE: &str = "gemini_binding_stale";
/// The sidecar or its dir is a link, another uid's, readable by others,
/// too large or not `{pid, nonce}`.
pub(super) const SIDECAR: &str = "gemini_sidecar_unsafe";
/// More than one session file has the uuid as its header.
pub(super) const AMBIGUOUS: &str = "gemini_session_ambiguous";
/// The file is not the session the tokens name, or not its project's.
pub(super) const FOREIGN: &str = "gemini_session_foreign";
/// The session file is past the bound one read parses in full.
pub(super) const TOO_LARGE: &str = "gemini_session_too_large";

const REFUSALS: [&str; 6] = [UNBOUND, STALE, SIDECAR, AMBIGUOUS, FOREIGN, TOO_LARGE];

/// The pane's Gemini identity from `pane get` and `pane process-info`:
/// `None` when Herdr does not see Gemini in the pane, a typed refusal when
/// it does but the tokens do not name its live launcher. The sidecar is
/// only on the host; [`page`] checks it on every read.
pub(in crate::transcript) fn identity(pane: &Value, process: &Value) -> Result<Option<Identity>> {
    let pane = &pane["result"]["pane"];
    if pane["agent"] != "gemini" {
        return Ok(None);
    }
    let tokens = &pane["tokens"];
    let token = |key: &str| tokens[key].as_str();
    let (Some(id), Some(pid), Some(generation)) =
        (token(TOKEN_ID), token(TOKEN_PID), token(TOKEN_GEN))
    else {
        return Err(Error::Transcript(Stop::UnsupportedFormat(UNBOUND)));
    };
    let pid = match pid.parse::<u32>() {
        Ok(value) if uuid(id) && nonce(generation) && !pid.starts_with('0') && pid.len() <= 10 => {
            value
        }
        _ => return Err(Error::Transcript(Stop::UnsupportedFormat(UNBOUND))),
    };
    let processes = process["result"]["process_info"]["foreground_processes"]
        .as_array()
        .map(Vec::as_slice)
        .unwrap_or_default();
    let mut owned = processes
        .iter()
        .filter(|process| process["pid"].as_u64() == Some(u64::from(pid)));
    match (owned.next(), owned.next()) {
        (Some(process), None) if launcher(&process["argv"]) => {}
        _ => return Err(Error::Transcript(Stop::UnsupportedFormat(STALE))),
    }
    let text = |value: &Value| value.as_str().map(str::to_owned).ok_or(Error::BadReply);
    Ok(Some(Identity {
        pane_id: text(&pane["pane_id"])?,
        terminal_id: text(&pane["terminal_id"])?,
        pid: Some(pid),
        path: id.to_owned(),
        agent: Agent::Gemini,
        source: SOURCE.to_owned(),
        kind: "id".to_owned(),
        // Only a herdr-core report carries the process start its own proof made.
        start: process["result"]["process_info"]["foreground_processes"]
            .as_array()
            .and_then(|all| {
                all.iter()
                    .find(|p| p["pid"].as_u64() == Some(u64::from(pid)))
            })
            .and_then(|p| p["start"].as_u64()),
    }))
}

/// A session id as Gemini's `randomUUID` writes it: lowercase, hyphenated.
fn uuid(value: &str) -> bool {
    let bytes = value.as_bytes();
    bytes.len() == 36
        && bytes.iter().enumerate().all(|(at, byte)| match at {
            8 | 13 | 18 | 23 => *byte == b'-',
            _ => byte.is_ascii_digit() || (b'a'..=b'f').contains(byte),
        })
}

/// The launcher's nonce: 128 bits as lowercase hex.
fn nonce(value: &str) -> bool {
    value.len() == 32
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

/// `node <dir>/gemini`: Herdr's argv of the owned launcher, nothing else.
fn launcher(argv: &Value) -> bool {
    let base = |value: &Value| {
        value
            .as_str()
            .map(|arg| arg.rsplit('/').next().unwrap_or(arg).to_owned())
    };
    match argv.as_array().map(Vec::as_slice) {
        Some([node, script, ..]) => {
            base(node).is_some_and(|name| node_name(&name))
                && script.as_str().is_some_and(|arg| arg.starts_with('/'))
                && base(script).as_deref() == Some("gemini")
        }
        _ => false,
    }
}

fn node_name(name: &str) -> bool {
    let rest = name
        .strip_prefix("nodejs")
        .or_else(|| name.strip_prefix("node"));
    rest.is_some_and(|rest| {
        rest.bytes()
            .all(|byte| byte.is_ascii_digit() || byte == b'.')
    })
}

/// The whole session, or "not modified" when the open file's device, inode,
/// size and mtime match the stamp the app holds in `end`. Gemini rewrites
/// records, so there is no byte cursor: any change replaces the chat.
pub(in crate::transcript) fn page(
    exec: &Exec,
    source: BackendSource<'_>,
    pane: &str,
    expect: &Identity,
    read: Read,
    reset: bool,
) -> Result<Response> {
    let stamp = match read {
        Read::After { offset } => offset,
        Read::Tail | Read::Before { .. } => 0,
    };
    let output = host_page::run(
        exec,
        &script(source, pane, expect, stamp),
        read_timeout(MAX_WINDOW),
        usize::try_from(MAX_WINDOW).unwrap_or(usize::MAX) + HEADER_ROOM + CHILDREN_ROOM,
    )?;
    answer(&output, expect, reset)
}

/// What the running children's slices add to a reply: [`MAX_RUNNING`] of
/// the host script's `CHILD_HEAD + CHILD_TAIL`.
const CHILDREN_ROOM: usize = MAX_RUNNING * (16 + 64) * 1024;

/// Where [`page`] reads from, for [`crate::watch`]: the bound session's
/// record. A running child's own record is not watched; what it adds shows
/// on the next read the session's own record or Chat's fallback poll makes.
pub(in crate::transcript) fn watch(
    exec: &Exec,
    source: BackendSource<'_>,
    pane: &str,
    expect: &Identity,
) -> Result<Vec<u8>> {
    host_page::watch_with(exec, TAG, PYTHON, source, pane, expect)
}

const TAG: &str = "HERDLINE_GEMINI_PY";

fn script(source: BackendSource<'_>, pane: &str, expect: &Identity, stamp: u64) -> String {
    host_page::script(
        TAG,
        PYTHON,
        source,
        pane,
        expect,
        &json!({ "stamp": stamp }),
    )
}

/// The host script's reply: one JSON header line, then for a changed file
/// its bytes exactly as read.
fn answer(bytes: &[u8], expect: &Identity, reset: bool) -> Result<Response> {
    let (head, data) = match bytes.iter().position(|&byte| byte == b'\n') {
        Some(at) => (&bytes[..at], &bytes[at + 1..]),
        None => (bytes, &[][..]),
    };
    let head: Value = serde_json::from_slice(head)?;
    if head["changed"] == true {
        return Err(Error::NoTranscript);
    }
    if let Some(name) = head["refused"].as_str() {
        return Err(Error::Transcript(Stop::UnsupportedFormat(
            REFUSALS
                .into_iter()
                .find(|known| *known == name)
                .ok_or(Error::BadReply)?,
        )));
    }
    match head["error"].as_str() {
        None => {}
        Some("unconfined") => return Err(Error::TranscriptUnconfined),
        Some("outside_home") => return Err(Error::Transcript(Stop::OutsideHome)),
        Some(_) => return Err(Error::NoTranscript),
    }
    let stamp = head["stamp"].as_u64().ok_or(Error::BadReply)?;
    let not_modified = head["not_modified"] == true;
    let entries = if not_modified {
        Vec::new()
    } else {
        // The session's bytes, then each running child's, as the reply measures them.
        let ids = head["children"].as_array().ok_or(Error::BadReply)?;
        let parts = head["parts"].as_array().ok_or(Error::BadReply)?;
        if parts.len() != ids.len() + 1 || ids.len() > MAX_RUNNING {
            return Err(Error::BadReply);
        }
        let mut rest = data;
        let mut slices = Vec::with_capacity(parts.len());
        for part in parts {
            let length = part
                .as_u64()
                .and_then(|length| usize::try_from(length).ok())
                .filter(|length| *length <= rest.len())
                .ok_or(Error::BadReply)?;
            let (slice, after) = rest.split_at(length);
            slices.push(slice);
            rest = after;
        }
        if !rest.is_empty() {
            return Err(Error::BadReply);
        }
        let mut children = Vec::with_capacity(ids.len());
        for (id, slice) in ids.iter().zip(&slices[1..]) {
            children.push((
                id.as_str().filter(|id| uuid(id)).ok_or(Error::BadReply)?,
                *slice,
            ));
        }
        // (e) again, on what Gemini itself would load: a `$set` may rewrite
        // the id after the header.
        let conversation =
            fold(slices[0]).ok_or(Error::Transcript(Stop::UnsupportedFormat(FOREIGN)))?;
        if conversation.session_id != expect.path {
            return Err(Error::Transcript(Stop::UnsupportedFormat(FOREIGN)));
        }
        let mut entries = conversation.entries();
        if let Some(mut running) = conversation.running(&children) {
            running.offset = entries.len() as u64;
            running.end = running.offset + 1;
            entries.push(running);
        }
        entries
    };
    Ok(Response {
        identity: expect.clone(),
        status: head["status"].as_str().unwrap_or("unknown").to_owned(),
        reset: reset || !not_modified,
        size: head["size"].as_u64().ok_or(Error::BadReply)?,
        start: 0,
        end: stamp,
        has_older: false,
        entries,
        todos: None,
        context: None,
    })
}

/// Runs on the host. Reads from this shell's own environment only HOME,
/// `GEMINI_CLI_HOME` and `XDG_RUNTIME_DIR` (no other process's environment
/// and no `/proc`), and never prints them. The binding is proved by
/// `bind()` before the file is opened and again after its bytes are read;
/// any difference is a change or a refusal, never the data.
const PYTHON: &str = concat!(
    include_str!("../host_prelude.py"),
    include_str!("binding/host.py")
);

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used)]
mod tests;
