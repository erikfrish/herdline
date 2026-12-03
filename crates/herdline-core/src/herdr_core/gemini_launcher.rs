//! Herdline's Gemini launcher and session hook on the host
//! (`install_gemini_launcher.py`): their status, and the install and
//! uninstall the user asks for. Nothing here runs on connect. The launcher
//! (`host/gemini/wrapper.js`, reached as `~/.local/bin/gemini`) and the
//! SessionStart/SessionEnd hook (`hook.js`) are what bind a Gemini pane to
//! its session for Chat (see `transcript/gemini/binding.rs`); a Gemini that is
//! already running loads neither until it is started again.

use crate::{Error, Result, ssh::Exec};
use base64::{Engine, engine::general_purpose::STANDARD};
use herdr_client::shell_quote;
use serde_json::{Value, json};
use std::time::Duration;

const SCRIPT: &str = crate::host_assets::HERDR_INSTALL_GEMINI_LAUNCHER;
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

/// The host command for `action`; install reads the bundled scripts from stdin.
pub(crate) fn command(action: Action) -> String {
    let mut command = format!("python3 -c {} {}", shell_quote(SCRIPT), action.word());
    if action == Action::Install {
        command.push_str(" -");
    }
    command
}

/// One JSON line: each bundled script's name and its base64 body.
pub(crate) fn input(action: Action) -> Vec<u8> {
    if action != Action::Install {
        return Vec::new();
    }
    let files: serde_json::Map<String, Value> = crate::host_assets::GEMINI_LAUNCHER
        .iter()
        .map(|(name, body)| ((*name).to_owned(), json!(STANDARD.encode(body))))
        .collect();
    Value::Object(files).to_string().into_bytes()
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
        "" => "The host did not answer the Gemini launcher request.",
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
            .env(
                "PATH",
                format!("{}:{}", home.join("nowhere").display(), "/usr/bin:/bin"),
            )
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
    fn actions_parse_and_only_install_takes_the_scripts() {
        assert_eq!(Action::Install, Action::parse("install").unwrap());
        assert!(Action::parse("pi:install").is_err());
        assert!(command(Action::Install).ends_with(" install -"));
        assert!(command(Action::Status).ends_with(" status"));
        assert!(input(Action::Status).is_empty() && input(Action::Uninstall).is_empty());
        let files: Value = serde_json::from_slice(&input(Action::Install)).unwrap();
        for name in ["wrapper.js", "sidecar.js", "hook.js"] {
            assert!(files[name].as_str().is_some_and(|body| !body.is_empty()));
        }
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
        let package = home.path().join("lib/gemini-cli");
        std::fs::create_dir_all(package.join("bundle")).unwrap();
        std::fs::write(package.join("package.json"), r#"{"version":"0.68.0"}"#).unwrap();
        let bundle = package.join("bundle/gemini.js");
        std::fs::write(&bundle, "// gemini\n").unwrap();
        std::fs::create_dir_all(home.path().join(".bun/bin")).unwrap();
        std::os::unix::fs::symlink(&bundle, home.path().join(".bun/bin/gemini")).unwrap();
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(&bundle, std::fs::Permissions::from_mode(0o755)).unwrap();
        let home = home.path().canonicalize().unwrap();
        let home = home.as_path();

        assert_eq!("absent", host(home, Action::Status)["state"]);
        assert_eq!("installed", host(home, Action::Install)["state"]);
        assert_eq!("installed", host(home, Action::Status)["state"]);
        let dir = home.join(".herdline/gemini");
        assert_eq!(
            crate::host_assets::GEMINI_LAUNCHER[0].1,
            std::fs::read(dir.join("wrapper.js")).unwrap()
        );
        assert!(
            std::fs::read_to_string(home.join(".gemini/settings.json"))
                .unwrap()
                .contains("herdline-session")
        );
        assert_eq!("absent", host(home, Action::Uninstall)["state"]);
        assert!(!dir.exists() && !home.join(".local/bin/gemini").exists());
        assert!(!home.join(".gemini/settings.json").exists());
    }
}
