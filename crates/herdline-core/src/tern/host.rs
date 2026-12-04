//! Tern on the host, through shell commands run over the route's SSH
//! session. Every command is read-only: `inspect`, `process`, `capture`,
//! `events` and a file test.

use super::model::{Inspect, Process, ProcessReport};
use crate::{
    Error, Result,
    ssh::{Exec, Output},
    util::sh,
};
use herdr_client::shell_quote;
use std::{
    collections::{HashMap, HashSet},
    time::Duration,
};

/// What the host side of the backend runs commands with: an SSH session
/// ([`Exec`]), or anything else that has a shell where Tern runs.
pub trait Runner: Send + Sync {
    /// Run `command` under `sh -c`, keeping the last `limit` bytes of its
    /// output. Blocks for at most `timeout`.
    fn run(&self, command: String, timeout: Duration, limit: usize) -> Result<Output>;
}

impl Runner for Exec {
    fn run(&self, command: String, timeout: Duration, limit: usize) -> Result<Output> {
        Exec::run(self, command, timeout, limit)
    }
}

const WAIT: Duration = Duration::from_secs(15);
const INSPECT_LIMIT: usize = 4 << 20;
const CAPTURE_LIMIT: usize = 2 << 20;
/// What the connect command prints when the host has no Tern.
pub(super) const NOT_INSTALLED: &str = "tern is not installed here";
/// Prefix of the line the connect command prints before the event stream.
pub(super) const HELLO: &str = "HERDLINE_TERN ";
const MARK: &str = "@@HLTERN ";
const BOOT: &str = "HLBOOT ";
/// What the CLI says when no session daemon runs.
const NOT_RUNNING: &str = "no Tern is running";

/// Finds the CLI as the user's shells do: `$TERN_EXE`, `tern` on PATH, then
/// `~/.local/bin`; and gives an SSH shell the runtime directory the daemon's
/// default socket lives in.
const FIND: &str = r#"t=${TERN_EXE:-}; [ -n "$t" ] && [ -x "$t" ] || t=$(command -v tern) || t=$HOME/.local/bin/tern; [ -x "$t" ] || { echo "tern is not installed here"; exit 127; }; [ -n "${XDG_RUNTIME_DIR:-}" ] || { [ -d "/run/user/$(id -u)" ] && export XDG_RUNTIME_DIR="/run/user/$(id -u)"; }"#;

/// The events a change hint is taken from. A CLI call by this app makes
/// `client_connected` and `client_left` only, which are left out.
const EVENTS: &str =
    "pane_spawned,pane_closed,pane_exited,layout_changed,title_changed,cwd_changed,bell";

fn script(body: &str) -> String {
    sh(&format!("{FIND}; {body}"))
}

/// The long-lived command: the CLI's version on one line, then its event
/// stream. A CLI that rejects the filter (exit 2) is run unfiltered.
pub fn connect_command() -> String {
    script(&format!(
        r#"echo "{HELLO}$("$t" --version 2>&1)"; "$t" events --filter {EVENTS} 2>/dev/null; rc=$?; [ "$rc" -eq 2 ] && exec "$t" events; exit "$rc""#
    ))
}

fn text(output: &Output) -> String {
    String::from_utf8_lossy(&output.tail).into_owned()
}

/// `inspect --json`: the daemon's boot token (its socket's identity, which a
/// restart changes) and the structure of every session with each pane's state.
pub fn inspect(runner: &dyn Runner) -> Result<(String, Inspect)> {
    let command = script(&format!(
        r#"s=${{TERN_DAEMON_SOCKET:-${{XDG_RUNTIME_DIR:-/run/user/$(id -u)}}/tern/daemon.sock}}; b=$(stat -c '%i.%Y' "$s" 2>/dev/null || stat -f '%i.%m' "$s" 2>/dev/null || echo none); printf '{BOOT}%s\n' "$b"; o=$("$t" inspect --json 2>/dev/null) && printf '%s\n' "$o" || {{ "$t" inspect --json 2>&1 >/dev/null; exit 1; }}"#
    ));
    let output = runner.run(command, WAIT, INSPECT_LIMIT)?;
    let said = text(&output);
    if output.exit_status != Some(0) {
        return Err(
            if output.exit_status == Some(127) || said.contains(NOT_INSTALLED) {
                Error::TernMissing
            } else if said.contains(NOT_RUNNING) {
                Error::TernNotRunning
            } else {
                Error::CoreError {
                    kind: "tern".to_owned(),
                    message: said
                        .lines()
                        .find(|line| !line.starts_with(BOOT))
                        .unwrap_or_default()
                        .to_owned(),
                }
            },
        );
    }
    let (first, json) = said.split_once('\n').unwrap_or_default();
    let token = first.strip_prefix(BOOT).unwrap_or("none").trim().to_owned();
    let inspect = serde_json::from_str(json)
        .map_err(|error| Error::TernProtocol(format!("inspect is not readable: {error}")))?;
    Ok((token, inspect))
}

/// Ids are numbers; anything else never reaches a shell.
fn safe(id: &str) -> bool {
    !id.is_empty() && id.bytes().all(|b| b.is_ascii_digit())
}

/// The sections of `ids` in output of the form `@@HLTERN <id>\n<body>…`.
fn sections(output: &Output) -> HashMap<String, String> {
    let text = text(output);
    let mut out = HashMap::new();
    let mut current: Option<(String, String)> = None;
    for line in text.split_inclusive('\n') {
        if let Some(rest) = line.strip_prefix(MARK) {
            if let Some((id, body)) = current.take() {
                out.insert(id, body);
            }
            current = Some((rest.trim().to_owned(), String::new()));
        } else if let Some((_, body)) = current.as_mut() {
            body.push_str(line);
        }
    }
    if let Some((id, body)) = current {
        out.insert(id, body);
    }
    out
}

/// Each pane's foreground process (`None` for an exited pane or one the
/// CLI could not report), in one command.
pub fn processes(runner: &dyn Runner, ids: &[String]) -> Result<HashMap<String, Option<Process>>> {
    let ids: Vec<&String> = ids.iter().filter(|id| safe(id)).collect();
    if ids.is_empty() {
        return Ok(HashMap::new());
    }
    let list = ids
        .iter()
        .map(|id| id.as_str())
        .collect::<Vec<_>>()
        .join(" ");
    let output = runner.run(
        script(&format!(
            r#"for id in {list}; do printf '{MARK}%s\n' "$id"; "$t" process "$id" --json 2>/dev/null; echo; done"#
        )),
        WAIT,
        INSPECT_LIMIT,
    )?;
    let mut found = sections(&output);
    Ok(ids
        .into_iter()
        .map(|id| {
            let report = found
                .remove(id)
                .and_then(|body| serde_json::from_str::<ProcessReport>(body.trim()).ok());
            (id.clone(), report.and_then(|report| report.foreground))
        })
        .collect())
}

/// The screens of `ids` as ANSI text. An omp pane's main region is empty
/// (it draws surfaces), so a blank capture is read again with `--surfaces`.
pub fn captures(runner: &dyn Runner, ids: &[String]) -> Result<HashMap<String, String>> {
    let ids: Vec<&String> = ids.iter().filter(|id| safe(id)).collect();
    if ids.is_empty() {
        return Ok(HashMap::new());
    }
    let list = ids
        .iter()
        .map(|id| id.as_str())
        .collect::<Vec<_>>()
        .join(" ");
    let output = runner.run(
        script(&format!(
            r#"for id in {list}; do printf '{MARK}%s\n' "$id"; o=$("$t" capture "$id" --ansi 2>/dev/null); if [ -z "$(printf %s "$o" | tr -d ' \t\r\n')" ]; then o=$("$t" capture "$id" --surfaces 2>/dev/null); fi; printf '%s\n' "$o"; done"#
        )),
        WAIT,
        CAPTURE_LIMIT,
    )?;
    Ok(sections(&output)
        .into_iter()
        .map(|(id, body)| (id, body.trim_end_matches('\n').to_owned()))
        .collect())
}

/// The files of `paths` that exist on the host.
pub fn existing(runner: &dyn Runner, paths: &[String]) -> Result<HashSet<String>> {
    if paths.is_empty() {
        return Ok(HashSet::new());
    }
    let list = paths
        .iter()
        .filter(|path| !path.contains(char::is_control))
        .map(|path| shell_quote(path))
        .collect::<Vec<_>>()
        .join(" ");
    let output = runner.run(
        sh(&format!(
            r#"for f in {list}; do [ -f "$f" ] && printf '%s\n' "$f"; done; true"#
        )),
        WAIT,
        INSPECT_LIMIT,
    )?;
    Ok(text(&output).lines().map(str::to_owned).collect())
}

/// Runs commands on this machine with `/bin/sh -c`, as the SSH session does
/// on the host: for the lab and the tests, where Tern is on this machine.
#[derive(Debug, Clone, Default)]
pub struct LocalRunner {
    /// Exactly the environment of every command; `None` inherits this process's.
    pub env: Option<Vec<(String, String)>>,
    /// A program (and arguments) that runs the command line, as the lab's
    /// `enter.sh` does; `None` runs `/bin/sh -c` directly.
    pub wrapper: Option<Vec<String>>,
}

impl LocalRunner {
    pub(super) fn command(&self, command: &str) -> std::process::Command {
        let mut process = match self.wrapper.as_deref() {
            Some([program, rest @ ..]) => {
                let mut process = std::process::Command::new(program);
                process.args(rest).arg("/bin/sh");
                process
            }
            _ => std::process::Command::new("/bin/sh"),
        };
        process.arg("-c").arg(command);
        if let Some(env) = &self.env {
            process.env_clear().envs(env.iter().cloned());
        }
        process
    }
}

impl Runner for LocalRunner {
    fn run(&self, command: String, timeout: Duration, limit: usize) -> Result<Output> {
        let mut child = self
            .command(&format!("({command}) 2>&1"))
            .stdin(std::process::Stdio::null())
            .stdout(std::process::Stdio::piped())
            .spawn()?;
        let mut stdout = child.stdout.take().ok_or(Error::SshClosed)?;
        let reader = std::thread::spawn(move || {
            let mut tail = Vec::new();
            let _ = std::io::Read::read_to_end(&mut stdout, &mut tail);
            tail.split_off(tail.len().saturating_sub(limit))
        });
        let started = std::time::Instant::now();
        let status = loop {
            if let Some(status) = child.try_wait()? {
                break status;
            }
            if started.elapsed() > timeout {
                let _ = child.kill();
                let _ = child.wait();
                return Err(Error::CommandTimeout);
            }
            std::thread::sleep(Duration::from_millis(5));
        };
        Ok(Output {
            exit_status: status.code().and_then(|code| u32::try_from(code).ok()),
            tail: reader.join().unwrap_or_default(),
        })
    }
}
