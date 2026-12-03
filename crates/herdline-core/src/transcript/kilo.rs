//! Kilo CLI (`@kilocode/cli` 7.8.27) history, read only, for exactly the
//! session Herdr reports in the pane. Kilo is a fork of OpenCode, but its
//! store has not followed upstream: one SQLite `kilo.db` with the v1
//! `message` and `part` tables, and none of OpenCode 2.2's `session_v2`,
//! `session_part` or `blob`. So this module shares no code path with
//! `opencode.rs`, and an OpenCode store is never read as Kilo's. It never
//! sends, steers, resumes or starts an agent: Kilo Chat is history only and the
//! pane's Terminal stays the way to talk to it.
//!
//! Every rule below names the pinned source it mirrors, Kilo-Org/kilocode tag
//! v7.8.27 (commit 03a6f07d053cd7e6aa88fa1e258e93510335259f).

use super::host_page::HostReader;
use super::{Block, Entry, Image, Kind, Marker, Source, Usage, cap, text_block};
use serde_json::Value;

/// The pane foreground names Herdr detects as Kilo (`src/detect/mod.rs:219`).
pub(super) const PROCESS_NAMES: [&str; 2] = ["kilo", "kilo-code"];

/// Typed refusals, each one Chat says with its general text.
/// The store lacks the v1 `session`/`message`/`part` columns this reads.
pub(super) const STORE_LAYOUT: &str = "kilo_store_layout";
/// The session exists only in the experimental v2 event store
/// (`session_message` with `seq`), which this reader does not decode.
pub(super) const EVENT_STORE: &str = "kilo_event_store";
/// `KILO_DB` or the data dir resolves outside the SSH user's home.
pub(super) const OUTSIDE_HOME: &str = "kilo_store_outside_home";
/// `KILO_DB=:memory:`: the history is in the agent's memory, not on disk.
pub(super) const IN_MEMORY: &str = "kilo_store_in_memory";
/// SQLite cannot open the store read-only, such as a WAL store without its
/// sidecars in a folder this user cannot write.
pub(super) const UNREADABLE: &str = "kilo_store_unreadable";

/// The exact session id Kilo writes: `ses_` and its ascending identifier
/// (`schema/src/session-id.ts:5`, `identifier.ts:1-2`), bounded.
pub(super) fn session_id(value: &str) -> bool {
    value.strip_prefix("ses_").is_some_and(|rest| {
        (1..=64).contains(&rest.len()) && rest.bytes().all(|byte| byte.is_ascii_alphanumeric())
    })
}

pub(super) struct Kilo;

impl HostReader for Kilo {
    const TAG: &'static str = "HERDLINE_KILO_PY";
    const PYTHON: &'static str = PYTHON;
    const FORMATS: &'static [&'static str] = &[
        STORE_LAYOUT,
        EVENT_STORE,
        OUTSIDE_HOME,
        IN_MEMORY,
        UNREADABLE,
    ];

    fn entry(row: &Value) -> Option<Entry> {
        entry(row)
    }
}

/// One `message` row with its parts, keyed by its place in Kilo's order and
/// its message id (the host's KEY encoding). The bytes of an
/// image never leave the host: it shows as a placeholder Chat cannot open,
/// and any other file is named, never opened.
fn entry(row: &Value) -> Option<Entry> {
    let offset = row["id"].as_u64()?;
    let info = &row["info"];
    let mut blocks = Vec::new();
    let (mut kind, role) = match info["role"].as_str() {
        // An assistant `summary: true` message is a compaction's summary
        // (`schema/src/v1/session.ts:516`).
        Some("assistant") if info["summary"] == true => (Kind::Compaction, None),
        Some(role @ ("user" | "assistant")) => (Kind::Message, Some(role.to_owned())),
        other => {
            let name = if row["bad"] == true {
                "unreadable"
            } else {
                other.unwrap_or("none")
            };
            blocks.push(text_block(
                &format!("Unsupported Kilo message: {}", cap(name, 32).0),
                false,
            ));
            (Kind::Message, Some("system".to_owned()))
        }
    };
    let mut images = 0;
    let mut image = || {
        let part = images;
        images += 1;
        Image {
            part,
            source: Source::Unreadable,
        }
    };
    for part in row["parts"].as_array().into_iter().flatten() {
        match part["t"].as_str().unwrap_or_default() {
            // `synthetic` text is context Kilo adds, never shown in its TUI.
            "text" if part["synthetic"] == true => {}
            "text" => blocks.push(text_block(part["text"].as_str().unwrap_or_default(), false)),
            "reasoning" => {
                if let Some(text) = part["text"].as_str().filter(|text| !text.is_empty()) {
                    blocks.push(text_block(text, true));
                }
            }
            "file" if part["image"] == true => blocks.push(Block::Image(image())),
            "file" => blocks.push(text_block(&file_name(part), false)),
            "tool" => {
                let call_id = part["call"].as_str().unwrap_or_default().to_owned();
                let name = cap(part["name"].as_str().unwrap_or_default(), 128).0;
                let (args, truncated) = cap(
                    part["input"].as_str().unwrap_or_default(),
                    super::ARGS_LIMIT,
                );
                blocks.push(Block::ToolCall {
                    call_id: call_id.clone(),
                    name: name.clone(),
                    args,
                    intent: None,
                    truncated,
                });
                let is_error = part["status"] == "error";
                if is_error || part["status"] == "completed" {
                    let output = part[if is_error { "error" } else { "output" }]
                        .as_str()
                        .unwrap_or_default();
                    let (text, truncated) = cap(
                        &crate::herdr_setup::plain_text(output.as_bytes()),
                        super::RESULT_LIMIT,
                    );
                    let count = part["images"].as_u64().unwrap_or(0).min(64);
                    blocks.push(Block::ToolResult {
                        call_id,
                        name,
                        text,
                        is_error,
                        images: (0..count).map(|_| image()).collect(),
                        truncated,
                        exit_code: None,
                        answers: Vec::new(),
                        timed_out: false,
                        subagents: Vec::new(),
                    });
                }
            }
            // The user turn that asked for a compaction carries no content.
            "compaction" => kind = Kind::Other,
            // Bookkeeping Kilo's own view does not show as content.
            "step-start" | "step-finish" | "snapshot" | "patch" => {}
            // The host kept only the parts that fit the page budget.
            "cut" => blocks.push(Block::Text {
                text: "[Message too large to show in full]".to_owned(),
                truncated: true,
            }),
            other => blocks.push(text_block(&format!("[{}]", cap(other, 32).0), false)),
        }
    }
    if let Some(name) = info["error"]["name"].as_str() {
        // MessageAbortedError (schema MessageV2): the turn was stopped; it names no one.
        if name == "MessageAbortedError" {
            blocks.push(Block::Marker {
                marker: Marker::Stopped,
                text: String::new(),
                truncated: false,
            });
        } else {
            let message = info["error"]["message"]
                .as_str()
                .filter(|text| !text.is_empty());
            blocks.push(text_block(
                &format!("[{}]", cap(message.unwrap_or(name), 512).0),
                false,
            ));
        }
    }
    if kind == Kind::Other {
        blocks.clear();
    }
    let tokens = &info["tokens"];
    let usage = tokens.as_object().map(|_| {
        let input = tokens["input"].as_u64().unwrap_or(0)
            + tokens["cache"]["read"].as_u64().unwrap_or(0)
            + tokens["cache"]["write"].as_u64().unwrap_or(0);
        let output =
            tokens["output"].as_u64().unwrap_or(0) + tokens["reasoning"].as_u64().unwrap_or(0);
        Usage {
            input,
            output,
            total_tokens: input + output,
            cost: info["cost"]
                .as_f64()
                .filter(|cost| cost.is_finite() && *cost >= 0.0),
            ..Default::default()
        }
    });
    Some(Entry {
        id: row["mid"].as_str().map(str::to_owned),
        parent_id: None,
        offset,
        end: offset.checked_add(1)?,
        kind,
        role: (kind == Kind::Message).then_some(role).flatten(),
        blocks,
        timestamp: row["ts"].as_u64(),
        usage,
        stop_reason: info["finish"].as_str().map(|reason| cap(reason, 32).0),
        steer: None,
        subagent_ends: Vec::new(),
        model: None,
        provider: None,
    })
}

fn file_name(part: &Value) -> String {
    let name = part["name"].as_str().filter(|name| !name.is_empty());
    format!(
        "[file: {}]",
        cap(name.or(part["mime"].as_str()).unwrap_or("unknown"), 256).0
    )
}

/// The host side. The store comes from this shell's own HOME, XDG_DATA_HOME
/// and KILO_DB; no other process's environment is read. An agent started
/// with values this shell lacks is not found there, never guessed. A file
/// part's `url` (inline base64 or a `file://` path) is never returned and
/// never opened.
const PYTHON: &str = concat!(
    include_str!("host_prelude.py"),
    include_str!("kilo/host.py")
);

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used)]
mod tests;
