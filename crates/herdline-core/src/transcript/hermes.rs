//! Hermes (NousResearch hermes-agent v0.23.1, state schema 33) history, read
//! only, for exactly the session Herdr reports in the pane. Hermes keeps every
//! conversation in one SQLite `state.db`; this reads that session and the
//! compression segments it continues, in a read-only transaction, and never
//! sends, steers, resumes or starts an agent: Hermes Chat is history only and
//! the pane's Terminal stays the way to talk to it.
//!
//! Every rule below names the pinned source it mirrors, at tag v0.23.1
//! (commit 3b421578588243f920886e6fe79a6faa87ea026e). Another schema version is
//! refused rather than read with guessed columns.

use super::host_page::{self, HostReader};
use super::{Block, Entry, Image, Kind, Read, Source, cap, text_block};
use crate::transcript::Stop;
use crate::{Error, Result};
use serde_json::{Value, json};

/// The pane foreground names Herdr can report for Hermes, in the order the
/// host script also tries them. A `python3` foreground is not guessed to be
/// Hermes: without its process the store cannot be told, so the read refuses.
pub(super) const PROCESS_NAMES: [&str; 2] = ["hermes", "hermes-agent"];

/// Hermes' foreground process in `process` (Herdr's process-info reply): one
/// of [`PROCESS_NAMES`], a Node launch of it, or the OMH TUI ([`omh_tui`]).
/// `host.py` applies the same rule.
pub(super) fn foreground_pid(process: &Value) -> Option<u32> {
    super::foreground_pid(process, &PROCESS_NAMES, &[]).or_else(|| {
        process["result"]["process_info"]["foreground_processes"]
            .as_array()?
            .iter()
            .find(|process| omh_tui(process))?["pid"]
            .as_u64()
            .and_then(|pid| u32::try_from(pid).ok())
    })
}

/// Whether `process` is the OMH TUI ("Oh My Hermes" 5.x), which runs Hermes
/// behind its own terminal UI: a Python whose `-c` program imports
/// `omh.tui.app`. Proven by argv alone; a Python running anything else, or
/// `omh` itself, is not Hermes.
pub(super) fn omh_tui(process: &Value) -> bool {
    let Some(argv) = process["argv"].as_array() else {
        return false;
    };
    let argv: Vec<&str> = argv.iter().filter_map(Value::as_str).collect();
    argv.first()
        .is_some_and(|arg| arg.rsplit('/').next().unwrap_or(arg).starts_with("python"))
        && argv
            .windows(2)
            .skip(1)
            .any(|pair| pair[0] == "-c" && pair[1].contains("from omh.tui.app import main"))
}

/// The schema this reader was written against (`hermes_state_common.py:295`).
/// The host script gets it from here, and Chat's refusal names it.
pub(crate) const SCHEMA_VERSION: u32 = 33;

pub(super) struct Hermes;

impl HostReader for Hermes {
    const TAG: &'static str = "HERDLINE_HERMES_PY";
    const PYTHON: &'static str = PYTHON;

    fn options(read: Read) -> Value {
        let mut options = host_page::cursor(read);
        options["schema"] = json!(SCHEMA_VERSION);
        options
    }

    fn refuse(reply: &Value) -> Result<()> {
        if reply["too_large"] == true {
            return Err(Error::EntryTooLarge);
        }
        if let Some(found) = reply.get("version") {
            // A missing table, several rows or a value no format can be: no
            // single format to name, so None rather than a guess.
            return Err(Error::Transcript(Stop::UnsupportedHermes {
                found: found.as_u64().and_then(|n| u32::try_from(n).ok()),
                supported: SCHEMA_VERSION,
            }));
        }
        match reply["error"].as_str() {
            Some("unconfined") => Err(Error::TranscriptUnconfined),
            Some(_) => Err(Error::NoTranscript),
            None => Ok(()),
        }
    }

    fn boundary() -> Option<Entry> {
        Some(boundary())
    }

    fn entry(row: &Value) -> Option<Entry> {
        entry(row)
    }
}

/// Where the loaded history stops at a session that is not this one's
/// compression continuation (a /branch, /new or subagent source, a missing
/// parent or the 100-hop cap), so Chat never presents another conversation's
/// turns as this one's. It has no text: Chat draws its own. Offset 0 is never
/// a message, since `messages.id` is AUTOINCREMENT from 1.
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

/// One projected `messages` row. Roles Hermes writes map to chat messages and
/// tool results; any other role is shown as an unsupported row with its text,
/// never dropped.
fn entry(row: &Value) -> Option<Entry> {
    let id = row["id"].as_u64()?;
    let role = row["role"].as_str()?;
    let mut blocks = Vec::new();
    let (kind, role) = if row["summary"] == true {
        // `_compressed_summary = 1`: the summary a compression carried forward.
        (Kind::Compaction, None)
    } else {
        match role {
            "user" | "assistant" | "system" => (Kind::Message, Some(role.to_owned())),
            "tool" => (Kind::Message, Some("toolResult".to_owned())),
            other => {
                blocks.push(text_block(
                    &format!("Unsupported Hermes row: {}", cap(other, 32).0),
                    false,
                ));
                (Kind::Message, Some("system".to_owned()))
            }
        }
    };
    if let Some(reasoning) = row["reasoning"].as_str().filter(|text| !text.is_empty()) {
        blocks.push(text_block(reasoning, true));
    }
    if role.as_deref() == Some("toolResult") {
        let (text, truncated) = cap(
            &crate::herdr_setup::plain_text(parts_text(&row["parts"]).as_bytes()),
            super::RESULT_LIMIT,
        );
        blocks.push(Block::ToolResult {
            call_id: row["tool_call_id"].as_str().unwrap_or_default().to_owned(),
            name: cap(row["tool_name"].as_str().unwrap_or_default(), 128).0,
            text,
            is_error: false,
            images: Vec::new(),
            truncated,
            exit_code: None,
            answers: Vec::new(),
            timed_out: false,
            subagents: Vec::new(),
        });
    } else {
        let mut images = 0;
        for part in row["parts"].as_array().into_iter().flatten() {
            match part["t"].as_str() {
                // A tool-call-only turn stores `content=''`: no text block.
                Some("text") => {
                    if let Some(text) = part["text"].as_str().filter(|text| !text.is_empty()) {
                        blocks.push(text_block(text, false));
                    }
                }
                // The bytes stay on the host: H-3 reads no media, so the
                // image shows as a placeholder that cannot be opened.
                Some("image") => {
                    blocks.push(Block::Image(Image {
                        part: images,
                        source: Source::Unreadable,
                    }));
                    images += 1;
                }
                _ => {}
            }
        }
    }
    for call in row["tool_calls"].as_array().into_iter().flatten() {
        let (args, truncated) = cap(call["args"].as_str().unwrap_or_default(), super::ARGS_LIMIT);
        blocks.push(Block::ToolCall {
            call_id: call["id"].as_str().unwrap_or_default().to_owned(),
            name: cap(call["name"].as_str().unwrap_or_default(), 128).0,
            args,
            intent: None,
            truncated,
        });
    }
    if row["tool_calls_unreadable"] == true {
        blocks.push(text_block("[unreadable tool calls]", false));
    }
    Some(Entry {
        id: None,
        parent_id: None,
        offset: id,
        end: id.checked_add(1)?,
        kind,
        role,
        blocks,
        timestamp: row["ts"]
            .as_f64()
            .filter(|seconds| seconds.is_finite() && *seconds >= 0.0)
            .map(|seconds| (seconds * 1000.0) as u64),
        usage: None,
        stop_reason: row["finish"].as_str().map(|reason| cap(reason, 32).0),
        steer: None,
        subagent_ends: Vec::new(),
        model: None,
        provider: None,
    })
}

fn parts_text(parts: &Value) -> String {
    parts
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(|part| match part["t"].as_str() {
            Some("text") => part["text"].as_str(),
            Some("image") => Some("[image]"),
            _ => None,
        })
        .collect::<Vec<_>>()
        .join("\n")
}

/// The host side. The store comes from this shell's own HOME, HERMES_HOME
/// and HERMES_DATA_DIR_SUFFIX; no other process's environment is read. An
/// agent started with values this shell lacks is not found there, never
/// guessed.
const PYTHON: &str = concat!(
    include_str!("host_prelude.py"),
    include_str!("hermes/host.py")
);

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used)]
mod tests;
