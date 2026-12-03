//! Grok Build (`grok`) history, read only, for exactly the session Herdr
//! reports in the pane. Grok appends every ACP `session/update` (and its own
//! `_x.ai/session/update` extensions) to one `updates.jsonl` per session.
//! This module never sends, steers, resumes or starts an agent: Grok Chat is
//! history only and the pane's Terminal stays the way to talk to it.
//!
//! Every rule below names the pinned source it mirrors: xai-org/grok-build
//! commit 2bdd1d6 (SOURCE_REV 559751fd), and the ACP schema of
//! agent-client-protocol v0.10.4, which it builds against.
//!
//! After an in-process `/new`, Herdr may keep reporting the old session id
//! (herdrdev/herdr#2681). Grok's own `active_sessions.json` is read only to
//! refuse then: the pane's process must have exactly one entry there, naming
//! Herdr's ref. Its entry never chooses, binds or shows a session.

use super::host_page::HostReader;
use super::{Block, Entry, Image, Kind, Marker, Source, cap, text_block};
use serde_json::Value;

/// Typed refusals, each one Chat says with its general text, except the
/// outside-home one, which shares OutsideHome's words.
/// `GROK_HOME`, the home it defaults to, or the session file resolves
/// outside the SSH user's home, or `GROK_HOME` is relative.
pub(super) const OUTSIDE_HOME: &str = "grok_store_outside_home";
/// More than one `sessions/*/<id>/updates.jsonl`, or more than one entry for
/// the pane's process in Grok's `active_sessions.json`: which one is the
/// pane's is not decided, so none is shown.
pub(super) const AMBIGUOUS: &str = "grok_session_ambiguous";
/// The pane's process has exactly one entry in `active_sessions.json`, and it
/// names another session than Herdr's ref (after an in-process `/new`,
/// herdr#2681). Neither is shown, and the entry's is never read instead.
pub(super) const STALE: &str = "grok_session_stale";
/// `active_sessions.json` is missing, unparseable, or has no entry for the
/// pane's process, so nothing confirms Herdr's ref is still open there.
pub(super) const UNREGISTERED: &str = "grok_session_unregistered";
/// The session file is not a regular file, or cannot be opened read-only.
pub(super) const UNREADABLE: &str = "grok_store_unreadable";
/// The session file is past the bound one poll parses in full.
pub(super) const TOO_LARGE: &str = "grok_session_too_large";

pub(super) struct Grok;

impl HostReader for Grok {
    const TAG: &'static str = "HERDLINE_GROK_PY";
    const PYTHON: &'static str = PYTHON;
    const FORMATS: &'static [&'static str] = &[
        OUTSIDE_HOME,
        AMBIGUOUS,
        STALE,
        UNREGISTERED,
        UNREADABLE,
        TOO_LARGE,
    ];

    fn entry(row: &Value) -> Option<Entry> {
        entry(row)
    }
}

/// One host row, keyed by the byte offset of its first line. The bytes of an
/// image never leave the host: it shows as a placeholder Chat cannot open.
fn entry(row: &Value) -> Option<Entry> {
    let offset = row["id"].as_u64()?;
    let mut images = 0;
    let mut image = || {
        let part = images;
        images += 1;
        Image {
            part,
            source: Source::Unreadable,
        }
    };
    let mut blocks = Vec::new();
    let role = match row["kind"].as_str().unwrap_or_default() {
        kind @ ("user" | "assistant") => {
            for part in row["parts"].as_array().into_iter().flatten() {
                match part["t"].as_str().unwrap_or_default() {
                    "text" => {
                        blocks.push(text_block(part["text"].as_str().unwrap_or_default(), false))
                    }
                    "thought" => {
                        blocks.push(text_block(part["text"].as_str().unwrap_or_default(), true))
                    }
                    "image" => blocks.push(Block::Image(image())),
                    "note" => blocks.push(text_block(
                        &format!(
                            "[{}]",
                            cap(part["text"].as_str().unwrap_or_default(), 512).0
                        ),
                        false,
                    )),
                    // The host kept only the parts that fit the page budget.
                    "cut" => blocks.push(cut()),
                    _ => {}
                }
            }
            kind
        }
        "tool" => {
            let call = &row["call"];
            let call_id = cap(call["id"].as_str().unwrap_or_default(), 256).0;
            let name = cap(call["name"].as_str().unwrap_or_default(), 128).0;
            let (args, truncated) = cap(
                call["input"].as_str().unwrap_or_default(),
                super::ARGS_LIMIT,
            );
            blocks.push(Block::ToolCall {
                call_id,
                name,
                args,
                intent: None,
                truncated,
            });
            if row["result"].is_object() {
                blocks.push(result(&row["result"], &mut image));
            }
            "assistant"
        }
        "result" => {
            blocks.push(result(&row["result"], &mut image));
            "assistant"
        }
        "plan" => {
            // Each item a marker the app words; a host script without `entries` sends the joined text.
            match row["entries"].as_array().filter(|items| !items.is_empty()) {
                Some(items) => blocks.extend(items.iter().map(|item| {
                    let (text, truncated) = cap(item["text"].as_str().unwrap_or_default(), 512);
                    let marker = if item["done"] == true {
                        Marker::Done
                    } else {
                        Marker::ToDo
                    };
                    Block::Marker {
                        marker,
                        text,
                        truncated,
                    }
                })),
                None => blocks.push(text_block(row["text"].as_str().unwrap_or_default(), false)),
            }
            "assistant"
        }
        other => {
            let name = if other == "bad" {
                "unreadable"
            } else {
                row["name"].as_str().unwrap_or("none")
            };
            blocks.push(text_block(
                &format!("Unsupported Grok update: {}", cap(name, 64).0),
                false,
            ));
            "system"
        }
    };
    if row["cut"] == true {
        blocks.push(cut());
    }
    Some(Entry {
        id: None,
        parent_id: None,
        offset,
        end: offset.checked_add(1)?,
        kind: Kind::Message,
        role: Some(role.to_owned()),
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

fn cut() -> Block {
    Block::Text {
        text: "[Message too large to show in full]".to_owned(),
        truncated: true,
    }
}

/// A tool's final state: ACP `completed` or `failed`.
fn result(result: &Value, image: &mut impl FnMut() -> Image) -> Block {
    let is_error = result["status"] == "failed";
    let (text, truncated) = cap(
        &crate::herdr_setup::plain_text(result["output"].as_str().unwrap_or_default().as_bytes()),
        super::RESULT_LIMIT,
    );
    let count = result["images"].as_u64().unwrap_or(0).min(64);
    Block::ToolResult {
        call_id: cap(result["id"].as_str().unwrap_or_default(), 256).0,
        name: cap(result["name"].as_str().unwrap_or_default(), 128).0,
        text,
        is_error,
        images: (0..count).map(|_| image()).collect(),
        truncated,
        exit_code: None,
        answers: Vec::new(),
        timed_out: false,
        subagents: Vec::new(),
    }
}

/// The host side. The store comes from this shell's own HOME and GROK_HOME;
/// no other process's environment is read. An agent started with a
/// GROK_HOME this shell lacks is not found there (missing), never guessed.
/// Image data and resource contents are never returned.
const PYTHON: &str = concat!(
    include_str!("host_prelude.py"),
    include_str!("grok/host.py")
);

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used)]
mod tests;
