//! GitHub Copilot CLI (`@github/copilot` 1.0.109) history, read only, for
//! exactly the session Herdr reports in the pane. Copilot writes one JSON
//! Lines event log per session, `session-state/<id>/events.jsonl` under
//! `COPILOT_HOME` (else `~/.copilot`). The format is closed source: every rule
//! below names the declaration it mirrors in the shipped SDK types,
//! `copilot-sdk/generated/session-events.d.ts` of 1.0.109. It never sends,
//! steers, resumes or starts an agent: Copilot Chat is history only and the
//! pane's Terminal stays the way to talk to it.
//!
//! This module has its own reader rather than the shared byte-window script:
//! Copilot rewrites the head of its log on `/rewind` and when it rotates the
//! journal, so every cursor is checked against the event it last named.

use super::host_page::HostReader;
use super::{Block, Entry, Image, Kind, Marker, Source, cap, text_block};
use serde_json::Value;

// The pane foreground is the native binary npm's loader starts, named
// `copilot` (Herdr `src/detect/mod.rs:212`): the agent's own name, so the
// shared foreground check applies as is.

/// Typed refusals, each one Chat says with its general text, except
/// [`OUTSIDE_HOME`].
/// `COPILOT_HOME` is relative, or the store resolves outside the SSH user's home.
pub(super) const OUTSIDE_HOME: &str = "copilot_store_outside_home";
/// The log is not a regular file opened without following a link.
pub(super) const UNREADABLE: &str = "copilot_session_unreadable";
/// The log is over the 32 MiB this reader takes.
pub(super) const TOO_LARGE: &str = "copilot_session_too_large";
/// The log's first record does not name the session Herdr reports.
pub(super) const MISMATCH: &str = "copilot_session_mismatch";

/// The id Copilot gives a session: a lowercase UUID. A prefix `--resume`
/// accepts is not an id.
pub(super) fn session_id(value: &str) -> bool {
    let bytes = value.as_bytes();
    bytes.len() == 36
        && bytes.iter().enumerate().all(|(at, byte)| match at {
            8 | 13 | 18 | 23 => *byte == b'-',
            _ => byte.is_ascii_digit() || (b'a'..=b'f').contains(byte),
        })
}

pub(super) struct Copilot;

impl HostReader for Copilot {
    const TAG: &'static str = "HERDLINE_COPILOT_PY";
    const PYTHON: &'static str = PYTHON;
    const FORMATS: &'static [&'static str] = &[OUTSIDE_HOME, UNREADABLE, TOO_LARGE, MISMATCH];

    fn boundary() -> Option<Entry> {
        Some(boundary())
    }

    fn entry(row: &Value) -> Option<Entry> {
        entry(row)
    }
}

/// Where the shown history stops. It has no text: Chat draws its own.
/// Offset 0 sorts it first; the head's first record, at byte 0, is never an
/// entry.
fn boundary() -> Entry {
    Entry {
        id: None,
        parent_id: None,
        offset: 0,
        end: 0,
        kind: Kind::Boundary,
        role: None,
        blocks: Vec::new(),
        timestamp: None,
        usage: None,
        stop_reason: None,
        steer: None,
        subagent_ends: Vec::new(),
        model: None,
        provider: None,
    }
}

/// One event as the host projected it, keyed by its line's byte range and
/// event id (the host's KEY encoding). The bytes of an image never leave the
/// host: it shows as a placeholder Chat cannot open, and an attached file is
/// named, never opened.
fn entry(row: &Value) -> Option<Entry> {
    let offset = row["o"].as_u64()?;
    let end = row["e"].as_u64()?;
    let string = |key: &str| row[key].as_str().unwrap_or_default();
    let mut images = 0;
    let mut image = || {
        let part = images;
        images += 1;
        Image {
            part,
            source: Source::Unreadable,
        }
    };
    let (kind, role, blocks) = match string("t") {
        // UserMessageData: `content` as the timeline shows it, and the
        // attachments by name.
        "user" => {
            let mut blocks = vec![text_block(string("text"), false)];
            for attachment in row["att"].as_array().into_iter().flatten() {
                if attachment["image"] == true {
                    blocks.push(Block::Image(image()));
                } else {
                    let name = attachment["name"].as_str().unwrap_or("unknown");
                    blocks.push(text_block(&format!("[file: {}]", cap(name, 256).0), false));
                }
            }
            (Kind::Message, "user", blocks)
        }
        "assistant" => (
            Kind::Message,
            "assistant",
            vec![text_block(string("text"), false)],
        ),
        "reasoning" => (
            Kind::Message,
            "reasoning",
            vec![text_block(string("text"), true)],
        ),
        // ToolExecutionStartData.
        "call" => {
            let (args, truncated) = cap(string("args"), super::ARGS_LIMIT);
            let block = Block::ToolCall {
                call_id: string("call").to_owned(),
                name: cap(string("name"), 128).0,
                args,
                intent: None,
                truncated,
            };
            (Kind::Message, "tool", vec![block])
        }
        // ToolExecutionCompleteData: `success`, the result's text or the
        // error's message, and its image content blocks.
        "result" => {
            let (text, truncated) = cap(
                &crate::herdr_setup::plain_text(string("text").as_bytes()),
                super::RESULT_LIMIT,
            );
            let count = row["images"].as_u64().unwrap_or(0).min(64);
            let block = Block::ToolResult {
                call_id: string("call").to_owned(),
                name: cap(string("name"), 128).0,
                text,
                is_error: row["ok"] != true,
                images: (0..count).map(|_| image()).collect(),
                truncated,
                exit_code: None,
                answers: Vec::new(),
                timed_out: false,
                subagents: Vec::new(),
            };
            (Kind::Message, "tool", vec![block])
        }
        // AbortData.reason: only the person's own stop says so; any other reason is a plain stop.
        "abort" => {
            let marker = if matches!(string("reason"), "user" | "user_initiated") {
                Marker::StoppedByYou
            } else {
                Marker::Stopped
            };
            (
                Kind::Message,
                "error",
                vec![Block::Marker {
                    marker,
                    text: String::new(),
                    truncated: false,
                }],
            )
        }
        "error" => (
            Kind::Message,
            "error",
            vec![text_block(
                &format!("[{}]", cap(string("text"), 512).0),
                false,
            )],
        ),
        "compaction" => (Kind::Compaction, "", Vec::new()),
        _ => {
            let name = cap(row["name"].as_str().unwrap_or("unreadable"), 64).0;
            (
                Kind::Message,
                "system",
                vec![text_block(
                    &format!("Unsupported Copilot event: {name}"),
                    false,
                )],
            )
        }
    };
    Some(Entry {
        id: row["id"].as_str().map(str::to_owned),
        // One flat log: Chat walks no branch through it.
        parent_id: None,
        offset,
        end,
        kind,
        role: (kind == Kind::Message).then(|| role.to_owned()),
        blocks,
        timestamp: row["ts"].as_u64(),
        usage: None,
        stop_reason: None,
        steer: None,
        subagent_ends: Vec::new(),
        model: None,
        provider: None,
    })
}

/// The host side. The store comes from this shell's own HOME and
/// COPILOT_HOME; no other process's environment is read. An agent started
/// with a COPILOT_HOME this shell lacks is not found there (missing), never
/// guessed. An attachment's `path`, a blob's `data` and a
/// `session.binary_asset` are never returned, and no other file is opened.
const PYTHON: &str = concat!(
    include_str!("host_prelude.py"),
    include_str!("copilot/host.py")
);

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used)]
mod tests;
