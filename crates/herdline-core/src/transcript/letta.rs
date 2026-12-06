//! Letta Code 0.34.54 (5eb817d6) local-backend history only.
//!
//! `local-conversation-key.ts` and `local-store.ts:2834-2844` name one
//! base64url conversation directory. `local-transcript.ts:272-335` folds
//! replacement messages and selects `in_context_message_ids` in its order.
//! This never calls Letta, reads auth, resumes an agent or scans for a session.
//! Cloud and unsupported manifests refuse. Registration belongs to the
//! integration owner; this module provides the complete bounded reader.
//!
//! Only `LETTA_LOCAL_BACKEND_DIR`, `LETTA_CONFIG_DIR` and HOME from the exec
//! shell choose roots. Agent-only overrides are unknown, never guessed.
//! Roots must be absolute, below HOME, link-free and private to this uid;
//! each file is regular, private, single-linked and bounded. Schema 1 and
//! cloud history are not read or migrated. Inline media is normalized but
//! this reader supplies no media-fetch route or prompt/control channel.

use super::host_page;
use super::{BackendSource, Identity, Read, Response, pi};
use crate::agent::Agent;
use crate::transcript::Stop;
use crate::{Error, Result, ssh::Exec};
use herdr_client::shell_quote;
use serde_json::Value;
use std::time::Duration;

const ROOM: usize = 34 * 1024 * 1024;
const STRIDE: u64 = 65_536;
const PAGE: u64 = 200;
/// The exact official Letta ref and foreground process Herdr reports.
pub(super) fn identity(pane: &Value, process: &Value) -> Result<Option<Identity>> {
    let pane = &pane["result"]["pane"];
    let reference = &pane["agent_session"];
    if reference["agent"] != "letta" {
        return Ok(None);
    }
    if reference["kind"] != "id" || reference["source"] != "herdr:letta" {
        return Err(Error::Transcript(Stop::UnsupportedFormat(
            "letta_local_format",
        )));
    }
    let text = |value: &Value| {
        value
            .as_str()
            .filter(|s| !s.is_empty())
            .map(str::to_owned)
            .ok_or(Error::BadReply)
    };
    let processes = process["result"]["process_info"]["foreground_processes"]
        .as_array()
        .ok_or(Error::NoTranscript)?;
    let mut found = processes.iter().filter(|p| {
        p["name"] == "letta"
            || super::node_launch(p, &["letta"], &["@letta-ai", "letta-code", "letta.js"])
    });
    let (Some(foreground), None) = (found.next(), found.next()) else {
        return Err(Error::NoTranscript);
    };
    let pid = foreground["pid"]
        .as_u64()
        .and_then(|v| u32::try_from(v).ok())
        .filter(|v| *v > 0)
        .ok_or(Error::NoTranscript)?;
    Ok(Some(Identity {
        pane_id: text(&pane["pane_id"])?,
        terminal_id: text(&pane["terminal_id"])?,
        pid: Some(pid),
        agent: Agent::Letta,
        source: "herdr:letta".into(),
        kind: "id".into(),
        start: None,
        path: text(&reference["value"])?,
    }))
}

pub(super) fn page(
    exec: &Exec,
    source: BackendSource<'_>,
    pane: &str,
    expect: &Identity,
    read: Read,
    reset: bool,
) -> Result<Response> {
    let output = host_page::run(
        exec,
        &script(source, pane, expect, ""),
        Duration::from_secs(60),
        ROOM,
    )?;
    response(&serde_json::from_slice(&output)?, expect, read, reset)
}

/// Where [`page`] reads from, for [`crate::watch`]: the conversation's
/// folder, whose every file a read takes.
pub(super) fn watch(
    exec: &Exec,
    source: BackendSource<'_>,
    pane: &str,
    expect: &Identity,
) -> Result<Vec<u8>> {
    let output = host_page::run(
        exec,
        &script(source, pane, expect, " watch"),
        Duration::from_secs(60),
        16 * 1024,
    )?;
    host_page::watched(&output)
}

/// `mode` is empty for a page, ` watch` for [`watch`].
fn script(source: BackendSource<'_>, pane: &str, expect: &Identity, mode: &str) -> String {
    format!(
        "python3 - {} {}{mode} <<'HERDLINE_LETTA_LOCAL'\n{}\nHERDLINE_LETTA_LOCAL",
        shell_quote(&serde_json::to_string(expect).unwrap_or_default()),
        shell_quote(&super::report_script(source, pane)),
        PYTHON
    )
}

fn response(reply: &Value, expect: &Identity, read: Read, reset: bool) -> Result<Response> {
    match reply["error"].as_str() {
        Some("changed") => return Err(Error::NoTranscript),
        Some("outside_home") => return Err(Error::Transcript(Stop::OutsideHome)),
        Some("unconfined") => return Err(Error::TranscriptUnconfined),
        Some("format") => {
            return Err(Error::Transcript(Stop::UnsupportedFormat(
                "letta_local_format",
            )));
        }
        Some("too_large") => return Err(Error::EntryTooLarge),
        Some(_) => return Err(Error::NoTranscript),
        None => {}
    }
    let stamp = reply["stamp"]
        .as_u64()
        .filter(|s| *s > 0 && *s < (1_u64 << 37))
        .ok_or(Error::BadReply)?;
    let rows = reply["rows"]
        .as_array()
        .filter(|r| r.len() < STRIDE as usize)
        .ok_or(Error::BadReply)?;
    let base = stamp * STRIDE;
    let cursor = match read {
        Read::After { offset } | Read::Before { offset } => Some(offset),
        Read::Tail => None,
    };
    let same = cursor.is_some_and(|c| c / STRIDE == stamp);
    let end = match read {
        Read::Before { offset } if same => (offset % STRIDE).min(rows.len() as u64),
        _ => rows.len() as u64,
    };
    let start = if matches!(read, Read::After { .. }) && same {
        end
    } else {
        end.saturating_sub(PAGE)
    };
    let mut entries = Vec::with_capacity((end - start) as usize);
    for index in start..end {
        let record = &rows[index as usize];
        let mut entry = pi::normalize(record, base + index, base + index + 1);
        // Letta's logical message id differs from the enclosing session-entry id.
        entry.id = record["message"]["id"].as_str().map(str::to_owned);
        if entry.timestamp.is_none() {
            entry.timestamp = record["timestamp"].as_str().and_then(super::iso_timestamp);
        }
        entries.push(entry);
    }
    Ok(Response {
        identity: expect.clone(),
        status: reply["status"].as_str().unwrap_or("unknown").to_owned(),
        reset: reset || !same,
        size: rows.len() as u64,
        start: base + start,
        end: base + end,
        has_older: start > 0,
        entries,
        todos: None,
        context: None,
    })
}

const PYTHON: &str = include_str!("letta/host.py");

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used)]
mod tests;
