//! The Chat integration in OMP's own extension discovery on the host
//! (`omp_discovery.py`): its status, and the one-time install and the
//! uninstall the user asks for. Nothing here runs on connect; a running OMP
//! is not changed and loads the integration at its next start.

use crate::{Error, Result, ssh::Exec};
use base64::{Engine, engine::general_purpose::STANDARD};
use herdr_client::shell_quote;
use serde_json::{Value, json};
use std::time::Duration;

const SCRIPT: &str = crate::host_assets::HERDR_OMP_DISCOVERY;
/// The host copies and hashes ~35 KB; a slow disk still answers well within this.
const WAIT: Duration = Duration::from_secs(20);
const ROOM: usize = 16 * 1024;

/// What the user asked the host for: the integration in OMP's extension
/// discovery, or the same in Pi's (`~/.pi/agent/extensions`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Action {
    Status,
    Install,
    Uninstall,
    PiStatus,
    PiInstall,
    PiUninstall,
}

impl Action {
    pub fn parse(text: &str) -> Result<Self> {
        match text {
            "status" => Ok(Self::Status),
            "install" => Ok(Self::Install),
            "uninstall" => Ok(Self::Uninstall),
            "pi:status" => Ok(Self::PiStatus),
            "pi:install" => Ok(Self::PiInstall),
            "pi:uninstall" => Ok(Self::PiUninstall),
            _ => Err(Error::BadReply),
        }
    }

    fn word(self) -> &'static str {
        match self {
            Self::Status => "status",
            Self::Install => "install",
            Self::Uninstall => "uninstall",
            Self::PiStatus => "pi:status",
            Self::PiInstall => "pi:install",
            Self::PiUninstall => "pi:uninstall",
        }
    }
}

fn takes_files(action: Action) -> bool {
    !matches!(action, Action::Uninstall | Action::PiUninstall)
}

/// The host command for `action`: the fixed script, which reads the app's
/// own runtime files (see [`input`]) from stdin when it takes any.
pub(crate) fn command(action: Action) -> String {
    let mut command = format!("python3 -c {} {}", shell_quote(SCRIPT), action.word());
    if takes_files(action) {
        command.push_str(" -");
    }
    command
}

/// The runtime files the managed launch stages, one base64 payload per
/// line: together they outgrow one command argument (128 KiB).
pub(crate) fn input(action: Action) -> Vec<u8> {
    if !takes_files(action) {
        return Vec::new();
    }
    let mut text = String::new();
    for (_, payload) in crate::host_assets::OMP_RUNTIME {
        text.push_str(&STANDARD.encode(payload));
        text.push('\n');
    }
    text.into_bytes()
}

/// The script's one JSON line, or an `error` line carrying exactly what the
/// host said when it gave none.
pub(crate) fn reply(exit_status: Option<u32>, output: &[u8]) -> String {
    let text = String::from_utf8_lossy(output);
    let line = text.lines().rev().find(|line| !line.trim().is_empty());
    if exit_status == Some(0)
        && let Some(value) = line.and_then(|line| serde_json::from_str::<Value>(line).ok())
        && value["state"].is_string()
    {
        return value.to_string();
    }
    let message = match text.trim() {
        "" => "The host did not answer the Chat integration request.",
        trimmed => trimmed,
    };
    json!({"state": "error", "path": null, "files": [], "message": message}).to_string()
}

/// Runs `action` on the host over `exec`. Blocks on the host.
pub fn run(exec: &Exec, action: Action) -> Result<String> {
    let output = exec.run_stdin(command(action), input(action), WAIT, ROOM)?;
    Ok(reply(output.exit_status, &output.tail))
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests;
