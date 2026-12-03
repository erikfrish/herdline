//! The Herdline hook in Claude Code's user settings on the host
//! (`install_claude_hook.py`): its status, and the install and uninstall the
//! user asks for. Nothing here runs on connect; a running Claude Code picks
//! settings changes up by itself. The hook answers tool approvals and
//! questions from the phone (see `host/claude/herdline-claude-hook.py`).

use crate::{Error, Result, ssh::Exec};
use base64::{Engine, engine::general_purpose::STANDARD};
use herdr_client::shell_quote;
use serde_json::{Value, json};
use std::time::Duration;

const SCRIPT: &str = crate::host_assets::HERDR_INSTALL_CLAUDE_HOOK;
const WAIT: Duration = Duration::from_secs(20);
const ROOM: usize = 16 * 1024;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Action {
    Status,
    Install,
    Uninstall,
}

impl Action {
    pub fn parse(text: &str) -> Result<Self> {
        match text {
            "status" => Ok(Self::Status),
            "install" => Ok(Self::Install),
            "uninstall" => Ok(Self::Uninstall),
            _ => Err(Error::BadReply),
        }
    }

    fn word(self) -> &'static str {
        match self {
            Self::Status => "status",
            Self::Install => "install",
            Self::Uninstall => "uninstall",
        }
    }
}

/// The host command for `action`; install reads the bundled hook from stdin.
pub(crate) fn command(action: Action) -> String {
    let mut command = format!("python3 -c {} {}", shell_quote(SCRIPT), action.word());
    if action == Action::Install {
        command.push_str(" -");
    }
    command
}

pub(crate) fn input(action: Action) -> Vec<u8> {
    if action == Action::Install {
        STANDARD
            .encode(crate::host_assets::CLAUDE_HOOK)
            .into_bytes()
    } else {
        Vec::new()
    }
}

/// The script's one JSON line (`state`: `absent`, `installed`, `outdated`,
/// `disabled` or `error`), or an `error` line carrying what the host said.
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
        "" => "The host did not answer the Claude hook request.",
        trimmed => trimmed,
    };
    json!({"state": "error", "path": null, "events": [], "message": message}).to_string()
}

/// Runs `action` on the host over `exec`. Blocks on the host.
pub fn run(exec: &Exec, action: Action) -> Result<String> {
    let output = exec.run_stdin(command(action), input(action), WAIT, ROOM)?;
    Ok(reply(output.exit_status, &output.tail))
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;
    use std::io::Write;
    use std::path::Path;
    use std::process::{Command, Stdio};

    /// The exact host command as an SSH account whose HOME is `home`.
    fn host(home: &Path, action: Action) -> Value {
        let mut child = Command::new("sh")
            .arg("-c")
            .arg(command(action))
            .env("HOME", home)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .spawn()
            .unwrap();
        child
            .stdin
            .take()
            .unwrap()
            .write_all(&input(action))
            .unwrap();
        let output = child.wait_with_output().unwrap();
        serde_json::from_str(&reply(
            output.status.code().map(|c| c as u32),
            &output.stdout,
        ))
        .unwrap()
    }

    #[test]
    fn actions_parse_and_only_install_takes_the_hook() {
        assert_eq!(Action::Install, Action::parse("install").unwrap());
        assert!(Action::parse("pi:install").is_err());
        assert!(command(Action::Install).ends_with(" install -"));
        assert!(command(Action::Status).ends_with(" status"));
        assert!(input(Action::Status).is_empty() && input(Action::Uninstall).is_empty());
        assert!(!input(Action::Install).is_empty());
    }

    #[test]
    fn a_host_that_says_nothing_is_an_error_line() {
        let value: Value = serde_json::from_str(&reply(Some(1), b"")).unwrap();
        assert_eq!("error", value["state"]);
        let value: Value = serde_json::from_str(&reply(Some(0), b"junk")).unwrap();
        assert_eq!("error", value["state"]);
        assert_eq!("junk", value["message"]);
    }

    #[test]
    fn the_exact_host_command_installs_and_removes_in_a_temp_home() {
        let home = tempfile::tempdir().unwrap();
        let settings = home.path().join(".claude/settings.json");
        std::fs::create_dir_all(settings.parent().unwrap()).unwrap();
        let original = "{\n  \"hooks\": {\n    \"SessionStart\": []\n  }\n}\n";
        std::fs::write(&settings, original).unwrap();
        assert_eq!("absent", host(home.path(), Action::Status)["state"]);
        assert_eq!("installed", host(home.path(), Action::Install)["state"]);
        assert_eq!("installed", host(home.path(), Action::Status)["state"]);
        let text = std::fs::read_to_string(&settings).unwrap();
        assert!(text.contains("herdline-claude-hook.py"));
        let hook = home.path().join(".claude/hooks/herdline-claude-hook.py");
        assert_eq!(
            crate::host_assets::CLAUDE_HOOK,
            std::fs::read(&hook).unwrap()
        );
        assert_eq!("absent", host(home.path(), Action::Uninstall)["state"]);
        // SessionStart was empty before; the file is as it was found.
        assert_eq!(original, std::fs::read_to_string(&settings).unwrap());
        assert!(!hook.exists());
    }
}
