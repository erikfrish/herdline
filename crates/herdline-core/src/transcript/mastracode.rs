//! Mastra Code (`mastracode`) history, read only, for exactly the thread Herdr
//! reports in the pane. Mastra Code keeps every thread in one libSQL file,
//! plain SQLite 3 on disk, with `mastra_threads` and `mastra_messages`. This
//! never sends, steers, resumes or starts an agent: Mastra Code Chat is
//! history only and the pane's Terminal stays the way to talk to it.
//!
//! Every rule below names the source it mirrors, mastra-ai/mastra commit
//! d432f1e: `mastracode/sdk` for where the store is, `stores/libsql` and
//! `packages/core` for the rows.

use super::host_page::HostReader;
use super::{Block, Entry, Image, Kind, Source, cap, text_block};
use serde_json::Value;

/// Typed refusals, each one Chat says with its general text except
/// `OUTSIDE_HOME`.
/// The store lacks the `mastra_threads`/`mastra_messages` columns this reads.
pub(super) const STORE_LAYOUT: &str = "mastracode_store_layout";
/// The store or a config file that picks it resolves outside the SSH user's
/// home, or to a relative path.
pub(super) const OUTSIDE_HOME: &str = "mastracode_store_outside_home";
/// Postgres, or a libSQL URL that is not a local `file:`.
pub(super) const REMOTE: &str = "mastracode_store_remote";
/// `:memory:`: the history is in the agent's memory, not on disk.
pub(super) const IN_MEMORY: &str = "mastracode_store_in_memory";
/// SQLite cannot open the store read-only, or it is not a regular file.
pub(super) const UNREADABLE: &str = "mastracode_store_unreadable";
/// Which store Mastra Code chose cannot be told without guessing: its cwd is
/// unreadable, git env or an odd repository moves its project root, or a
/// config file is unreadable or too large. Never the default store instead,
/// which could be the wrong database.
pub(super) const UNKNOWN: &str = "mastracode_store_unknown";
/// The thread holds more messages than one ordering scan may read.
pub(super) const TOO_LARGE: &str = "mastracode_session_too_large";

/// The pane's Mastra Code process. Herdr detects it by the `mastracode` bin
/// or `node_modules/mastracode/dist/cli.js` in a node argv
/// (`src/detect/mod.rs:210`, `:744-745`), so the process name alone is
/// usually `node`. The host script applies the same rule.
pub(super) fn pid(process: &Value) -> Option<u32> {
    process["result"]["process_info"]["foreground_processes"]
        .as_array()?
        .iter()
        .find(|process| {
            process["name"] == "mastracode"
                || process["argv"]
                    .as_array()
                    .is_some_and(|argv| argv.iter().take(2).filter_map(Value::as_str).any(launcher))
        })?["pid"]
        .as_u64()
        .and_then(|pid| u32::try_from(pid).ok())
}

fn launcher(arg: &str) -> bool {
    let parts: Vec<String> = arg
        .split(['/', '\\'])
        .filter(|part| !part.is_empty())
        .map(str::to_ascii_lowercase)
        .collect();
    matches!(
        parts.last().map(String::as_str),
        Some("mastracode" | "mastracode.js" | "mastracode.cmd" | "mastracode.exe")
    ) || parts.ends_with(&["node_modules", "mastracode", "dist", "cli.js"].map(String::from))
}

pub(super) struct MastraCode;

impl HostReader for MastraCode {
    const TAG: &'static str = "HERDLINE_MASTRACODE_PY";
    const PYTHON: &'static str = PYTHON;
    const FORMATS: &'static [&'static str] = &[
        STORE_LAYOUT,
        OUTSIDE_HOME,
        REMOTE,
        IN_MEMORY,
        UNREADABLE,
        UNKNOWN,
        TOO_LARGE,
    ];

    fn entry(row: &Value) -> Option<Entry> {
        entry(row)
    }
}

/// One `mastra_messages` row, keyed by its place in the thread's order and
/// its id (the host's KEY encoding). The bytes of an image never leave the
/// host: it shows as a placeholder Chat cannot open, and any other file is
/// named, never opened. A row with nothing to show is no entry, not an
/// empty bubble.
fn entry(row: &Value) -> Option<Entry> {
    let offset = row["id"].as_u64()?;
    let mut blocks = Vec::new();
    let mut parts = row["parts"].as_array();
    let role = match row["role"].as_str() {
        Some(role @ ("user" | "assistant")) => role,
        // Mastra Code sends what the user types as a signal of type `user`
        // (`tui/src/tui/mastra-tui.ts:594-597`), and core reads only `user`
        // and `user-message` signals as the user's words (`AIV4Adapter.ts:
        // 112-114`, `:359`). State, reminder, notification and reactive
        // signals are the harness's own (`db-message-parts.ts:341-350`):
        // system text, never a user bubble.
        Some("signal") if matches!(row["signal"].as_str(), Some("user" | "user-message")) => "user",
        // Their content is model-facing (reminders, state dumps), and core
        // blanks its content string (`AIV4Adapter.ts:360`): only the marker
        // shows, never their parts.
        Some("signal") => {
            let kind = row["signal"].as_str().unwrap_or("unknown");
            blocks.push(text_block(
                &format!("[Mastra Code {} signal]", cap(kind, 32).0),
                false,
            ));
            parts = None;
            "system"
        }
        Some("system" | "tool") => "system",
        other => {
            let name = other.unwrap_or("none");
            blocks.push(text_block(
                &format!("Unsupported Mastra Code message: {}", cap(name, 32).0),
                false,
            ));
            "system"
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
    for part in parts.into_iter().flatten() {
        match part["t"].as_str().unwrap_or_default() {
            "text" => {
                if let Some(text) = part["text"].as_str().filter(|text| !text.is_empty()) {
                    blocks.push(text_block(text, false));
                }
            }
            "reasoning" => {
                if let Some(text) = part["text"].as_str().filter(|text| !text.is_empty()) {
                    blocks.push(text_block(text, true));
                }
            }
            "file" if part["image"] == true => blocks.push(Block::Image(image())),
            "file" => blocks.push(text_block(&named("file", part), false)),
            "source" => blocks.push(text_block(&named("source", part), false)),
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
                    let output = part["output"].as_str().unwrap_or_default();
                    let (text, truncated) = cap(
                        &crate::herdr_setup::plain_text(output.as_bytes()),
                        super::RESULT_LIMIT,
                    );
                    blocks.push(Block::ToolResult {
                        call_id,
                        name,
                        text,
                        is_error,
                        images: Vec::new(),
                        truncated,
                        exit_code: None,
                        answers: Vec::new(),
                        timed_out: false,
                        subagents: Vec::new(),
                    });
                }
            }
            // Step bookkeeping Mastra Code's own view does not show.
            "step-start" => {}
            // The host kept only the parts that fit the page budget.
            "cut" => blocks.push(Block::Text {
                text: "[Message too large to show in full]".to_owned(),
                truncated: true,
            }),
            other => blocks.push(text_block(&format!("[{}]", cap(other, 32).0), false)),
        }
    }
    if blocks.is_empty() {
        return None;
    }
    Some(Entry {
        id: row["mid"].as_str().map(str::to_owned),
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

fn named(what: &str, part: &Value) -> String {
    let name = part["name"].as_str().filter(|name| !name.is_empty());
    format!("[{what}: {}]", cap(name.unwrap_or("unknown"), 256).0)
}

/// The host side. The store comes from this shell's own environment (only
/// the variables that pick it) and the agent's working directory from
/// Herdr's `foreground_cwd`; no other process's environment or cwd is read.
/// An agent started with storage variables this shell lacks is not found
/// there, never guessed. A file part's `data` (inline base64 or a URL) is
/// never returned and never opened.
const PYTHON: &str = concat!(
    include_str!("host_prelude.py"),
    include_str!("mastracode/host.py")
);

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used)]
mod tests;
