//! Tern on the host, through shell commands run over the route's SSH
//! session: `inspect`, `process`, `capture` and `events` to read, and
//! `send`, `new`, `split`, `rename`, `close`, `kill` and `run` to change.
//! This is the only place that knows the CLI's verbs and flags, so the
//! transport can be swapped later without touching the backend above it.

use super::model::{self, Inspect, Process, ProcessReport};
use crate::{
    Error, Result,
    ssh::{Exec, Output},
    util::sh,
};
use herdr_client::{
    protocol::{
        ClientKeyCode, ClientKeyKind, ClientMouseButton, ClientMouseKind, ClientPaneInputEvent,
    },
    shell_quote,
};
use std::{
    collections::{HashMap, HashSet},
    os::unix::net::UnixStream,
    time::Duration,
};

/// What the host side of the backend runs commands with: an SSH session
/// ([`Exec`]), or anything else that has a shell where Tern runs.
pub trait Runner: Send + Sync {
    /// The SSH session's command channel itself, for the calls that are not
    /// Tern's (Chat's transcript and ingress reads); `None` for a runner
    /// that is not one.
    fn exec(&self) -> Option<Exec> {
        None
    }

    /// Run `command` under `sh -c`, keeping the last `limit` bytes of its
    /// output. Blocks for at most `timeout`.
    fn run(&self, command: String, timeout: Duration, limit: usize) -> Result<Output>;

    /// A byte stream to the Unix socket at `path` on the host, which is
    /// where the session daemon speaks its own protocol. A runner with no way
    /// to open one says so, and the backend stays on the CLI.
    fn connect_socket(&self, _path: &str) -> Result<UnixStream> {
        Err(Error::InvalidRequest("no socket on this runner"))
    }
}

impl Runner for Exec {
    fn exec(&self) -> Option<Exec> {
        Some(self.clone())
    }

    fn run(&self, command: String, timeout: Duration, limit: usize) -> Result<Output> {
        Exec::run(self, command, timeout, limit)
    }

    fn connect_socket(&self, path: &str) -> Result<UnixStream> {
        let (stream, route) = Exec::connect_socket(self, path)?;
        tracing::info!(?route, "tern daemon socket reached");
        Ok(stream)
    }
}

const WAIT: Duration = Duration::from_secs(15);
const INSPECT_LIMIT: usize = 4 << 20;
const CAPTURE_LIMIT: usize = 2 << 20;
/// What the connect command prints when the host has no Tern.
pub(super) const NOT_INSTALLED: &str = "tern is not installed here";
/// Prefix of the line the connect command prints before the event stream.
pub(super) const HELLO: &str = "HERDLINE_TERN ";
/// Starts each section of a multi-pane read, with a per-call nonce after it
/// ([`marker`]) so a screen that prints this text cannot start one.
const MARK: &str = "@@HLTERN-";
/// The line that ends a process report and starts its foreground's environment.
const ENV: &str = "@@HLENV";
const BOOT: &str = "HLBOOT ";
/// What the CLI says when no session daemon runs.
const NOT_RUNNING: &str = "no Tern is running";

/// Finds the CLI as the user's shells do: `$TERN_EXE`, `tern` on PATH, then
/// `~/.local/bin`; and gives an SSH shell the runtime directory the daemon's
/// default socket lives in.
pub(crate) const FIND: &str = r#"t=${TERN_EXE:-}; [ -n "$t" ] && [ -x "$t" ] || t=$(command -v tern 2>/dev/null || true); [ -x "$t" ] || t=$HOME/.local/bin/tern; [ -x "$t" ] || t=/opt/homebrew/bin/tern; [ -x "$t" ] || t=/usr/local/bin/tern; [ -x "$t" ] || t="/Applications/Tern.app/Contents/MacOS/tern"; [ -x "$t" ] || { echo "tern is not installed here"; exit 127; }; [ -n "${XDG_RUNTIME_DIR:-}" ] || { [ -d "/run/user/$(id -u)" ] && export XDG_RUNTIME_DIR="/run/user/$(id -u)"; }"#;

/// Sets `$s` to the daemon's socket as the CLI finds it: `$TERN_DAEMON_SOCKET`,
/// else `tern/daemon.sock` in the runtime directory [`FIND`] gave the shell,
/// else `~/Library/Application Support/Tern/daemon.sock` on macOS.
pub(crate) const SOCKET: &str = r#"s=${TERN_DAEMON_SOCKET:-}; [ -n "$s" ] || { if [ -n "${XDG_RUNTIME_DIR:-}" ]; then s="$XDG_RUNTIME_DIR/tern/daemon.sock"; elif [ "$(uname -s 2>/dev/null)" = Darwin ]; then s="$HOME/Library/Application Support/Tern/daemon.sock"; fi; }"#;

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
        r#"{SOCKET}; b=$(stat -c '%i.%Y' "$s" 2>/dev/null || stat -f '%i.%m' "$s" 2>/dev/null || echo none); printf '{BOOT}%s\n' "$b"; o=$("$t" inspect --json 2>/dev/null) && printf '%s\n' "$o" || {{ "$t" inspect --json 2>&1 >/dev/null; exit 1; }}"#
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
    // Text before the boot line is the login shell's own (a `.bashrc` banner).
    let from = if said.starts_with(BOOT) {
        0
    } else {
        said.find(&format!("\n{BOOT}")).map_or(0, |at| at + 1)
    };
    let (first, json) = said[from..].split_once('\n').unwrap_or_default();
    let token = first.strip_prefix(BOOT).unwrap_or("none").trim().to_owned();
    let inspect = serde_json::from_str(json)
        .map_err(|error| Error::TernProtocol(format!("inspect is not readable: {error}")))?;
    Ok((token, inspect))
}

/// The daemon's socket on the host, as the CLI finds it ([`SOCKET`]); `None`
/// unless it is a socket.
pub fn socket(runner: &dyn Runner) -> Result<Option<String>> {
    let command = script(&format!(r#"{SOCKET}; [ -S "$s" ] && printf '%s\n' "$s""#));
    let output = runner.run(command, WAIT, 4096)?;
    Ok((output.exit_status == Some(0))
        .then(|| text(&output).lines().last().map(str::to_owned))
        .flatten()
        .filter(|path| path.starts_with('/')))
}

/// Ids are numbers; anything else never reaches a shell.
pub(super) fn safe(id: &str) -> bool {
    !id.is_empty() && id.bytes().all(|b| b.is_ascii_digit())
}

/// This call's section marker: [`MARK`] and 16 random hex digits, then a space.
fn marker() -> Result<String> {
    let mut nonce = [0u8; 8];
    getrandom::fill(&mut nonce).map_err(Error::Random)?;
    Ok(format!("{MARK}{:016x} ", u64::from_be_bytes(nonce)))
}

/// The sections of output of the form `<mark><id>\n<body>…`.
fn sections(output: &Output, mark: &str) -> HashMap<String, String> {
    let text = text(output);
    let mut out = HashMap::new();
    let mut current: Option<(String, String)> = None;
    for line in text.split_inclusive('\n') {
        if let Some(rest) = line.strip_prefix(mark) {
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
    Ok(reports(runner, ids)?
        .into_iter()
        .map(|(id, report)| (id, report.and_then(|report| report.foreground)))
        .collect())
}

/// Each pane's process report: the shell it runs and what is in its foreground,
/// with how the foreground draws ([`model::Screen`]) from its environment where
/// the host lets it be read (`/proc/<pid>/environ`, the same user's), in the
/// same command. Only the variables omp decides by are printed.
pub fn reports(
    runner: &dyn Runner,
    ids: &[String],
) -> Result<HashMap<String, Option<ProcessReport>>> {
    let ids: Vec<&String> = ids.iter().filter(|id| safe(id)).collect();
    if ids.is_empty() {
        return Ok(HashMap::new());
    }
    let list = ids
        .iter()
        .map(|id| id.as_str())
        .collect::<Vec<_>>()
        .join(" ");
    let names = model::SCREEN_ENV.join("|");
    let mark = marker()?;
    // The foreground's pid is the last `"pid"` from its key on: one line of
    // pretty JSON, or the last on the one line of compact JSON (it comes last).
    let output = runner.run(
        script(&format!(
            r#"for id in {list}; do printf '{mark}%s\n' "$id"; j=$("$t" process "$id" --json 2>/dev/null); printf '%s\n' "$j"; p=$(printf '%s\n' "$j" | sed -n '/"foreground"/,/"pid"/s/.*"pid": *\([0-9][0-9]*\).*/\1/p' | tail -n 1); if [ -n "$p" ] && [ -r "/proc/$p/environ" ]; then printf '{ENV}\n'; tr '\0' '\n' < "/proc/$p/environ" | grep -E '^({names})=' ; fi; done"#
        )),
        WAIT,
        INSPECT_LIMIT,
    )?;
    let mut found = sections(&output, &mark);
    Ok(ids
        .into_iter()
        .map(|id| {
            let report = found.remove(id).and_then(|body| {
                let (json, env) = match body.split_once(&format!("\n{ENV}\n")) {
                    Some((json, env)) => (json, Some(env)),
                    None => (body.as_str(), None),
                };
                let mut report = serde_json::from_str::<ProcessReport>(json.trim()).ok()?;
                if let (Some(process), Some(env)) = (report.foreground.as_mut(), env) {
                    process.screen = Some(model::Screen::of(env));
                }
                Some(report)
            });
            (id.clone(), report)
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
    let mark = marker()?;
    let output = runner.run(
        script(&format!(
            r#"for id in {list}; do printf '{mark}%s\n' "$id"; o=$("$t" capture "$id" --ansi 2>/dev/null); if [ -z "$(printf %s "$o" | tr -d ' \t\r\n')" ]; then o=$("$t" capture "$id" --surfaces 2>/dev/null); fi; printf '%s\n' "$o"; done"#
        )),
        WAIT,
        CAPTURE_LIMIT,
    )?;
    Ok(sections(&output, &mark)
        .into_iter()
        .map(|(id, body)| (id, body.trim_end_matches('\n').to_owned()))
        .collect())
}

/// The omp session files of `claims` (file, the session id its name
/// carries, omp's argv, which picks its profile and so its roots) that Chat
/// may read, in one command: confined to omp's session roots with a header
/// naming that id, or not written yet, exactly as herdr-core checks a hook's
/// claim ([`crate::herdr_core::identity::verify_command`]). omp names its
/// file at start and writes it with the first turn, so a session nothing was
/// said in yet is a live, empty Chat whose first prompt goes through its
/// ingress.
pub fn readable_sessions(
    runner: &dyn Runner,
    claims: &[(String, String, Vec<String>)],
) -> Result<HashSet<String>> {
    if claims.is_empty() {
        return Ok(HashSet::new());
    }
    let mark = marker()?;
    let mut body = format!(
        "hl_resolver=$(cat <<'HERDLINE_RESOLVE'\n{}\nHERDLINE_RESOLVE\n)\nhome=$(realpath -- \"$HOME\") || exit 0\n",
        crate::transcript::RESOLVER
    );
    for (at, (file, id, argv)) in claims.iter().enumerate() {
        let argv = serde_json::to_string(argv).unwrap_or_else(|_| "[]".to_owned());
        body.push_str(&format!(
            "printf '%s\\n' \"$hl_resolver\" | python3 - --core-verify omp {} {} {} \"$home\" >/dev/null 2>&1; printf '{mark}%s\\n%s\\n' {at} \"$?\"\n",
            shell_quote(file),
            shell_quote(id),
            shell_quote(&argv),
        ));
    }
    let output = runner.run(sh(&body), WAIT, INSPECT_LIMIT)?;
    let found = sections(&output, &mark);
    Ok(claims
        .iter()
        .enumerate()
        .filter(|(at, _)| {
            found
                .get(&at.to_string())
                .and_then(|code| code.trim().parse::<u32>().ok())
                .is_some_and(|code| {
                    matches!(
                        crate::herdr_core::identity::verdict(Some(code)),
                        crate::herdr_core::identity::Verdict::Confirmed
                            | crate::herdr_core::identity::Verdict::Pending
                    )
                })
        })
        .map(|(_, (file, ..))| file.clone())
        .collect())
}

/// One step of input to a pane, as `tern send` takes it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum InputOp {
    /// Key combos, `ctrl+alt+x`, `Enter`, `F5`.
    Keys(Vec<String>),
    Text(String),
    /// A paste, which the program receives bracketed when it asked for that.
    Paste(String),
    Mouse {
        button: &'static str,
        column: u16,
        row: u16,
    },
}

/// The combo `tern send keys` takes for a key press; `None` for a key it
/// has no name for.
fn combo(code: &ClientKeyCode, modifiers: u8) -> Option<String> {
    let name = match code {
        ClientKeyCode::Backspace => "Backspace".to_owned(),
        ClientKeyCode::Enter => "Enter".to_owned(),
        ClientKeyCode::Left => "Left".to_owned(),
        ClientKeyCode::Right => "Right".to_owned(),
        ClientKeyCode::Up => "Up".to_owned(),
        ClientKeyCode::Down => "Down".to_owned(),
        ClientKeyCode::Home => "Home".to_owned(),
        ClientKeyCode::End => "End".to_owned(),
        ClientKeyCode::PageUp => "PageUp".to_owned(),
        ClientKeyCode::PageDown => "PageDown".to_owned(),
        ClientKeyCode::Tab => "Tab".to_owned(),
        ClientKeyCode::BackTab => return Some(prefixed(modifiers | 1, "Tab")),
        ClientKeyCode::Delete => "Delete".to_owned(),
        ClientKeyCode::Insert => "Insert".to_owned(),
        ClientKeyCode::Esc => "Escape".to_owned(),
        ClientKeyCode::Char(' ') => "space".to_owned(),
        ClientKeyCode::Char(c) if !c.is_control() => c.to_string(),
        ClientKeyCode::Char(_) | ClientKeyCode::Null => return None,
        ClientKeyCode::F(n) if (1..=24).contains(n) => format!("F{n}"),
        ClientKeyCode::F(_) => return None,
    };
    Some(prefixed(modifiers, &name))
}

/// `name` with Herdr's modifier bits (shift 1, ctrl 2, alt 4, super 8) as
/// `ctrl+alt+shift+super+` prefixes.
fn prefixed(modifiers: u8, name: &str) -> String {
    let mut out = String::new();
    for (bit, word) in [(2, "ctrl+"), (4, "alt+"), (1, "shift+"), (8, "super+")] {
        if modifiers & bit != 0 {
            out.push_str(word);
        }
    }
    out.push_str(name);
    out
}

/// What the pane's input events are as `tern send` steps, in order, with
/// neighbouring keys in one call.
pub fn input_ops(events: &[ClientPaneInputEvent]) -> Vec<InputOp> {
    let mut ops: Vec<InputOp> = Vec::new();
    for event in events {
        match event {
            ClientPaneInputEvent::Key {
                code,
                modifiers,
                kind,
                ..
            } => {
                if *kind == ClientKeyKind::Release {
                    continue;
                }
                let Some(combo) = combo(code, *modifiers) else {
                    continue;
                };
                match ops.last_mut() {
                    Some(InputOp::Keys(keys)) => keys.push(combo),
                    _ => ops.push(InputOp::Keys(vec![combo])),
                }
            }
            ClientPaneInputEvent::TextCommit(text) if !text.is_empty() => match ops.last_mut() {
                Some(InputOp::Text(held)) => held.push_str(text),
                _ => ops.push(InputOp::Text(text.clone())),
            },
            ClientPaneInputEvent::Paste(text) if !text.is_empty() => {
                ops.push(InputOp::Paste(text.clone()));
            }
            ClientPaneInputEvent::Mouse {
                kind: ClientMouseKind::Down(button),
                position: herdr_client::protocol::ClientMousePosition::Cell { column, row },
                ..
            } => ops.push(InputOp::Mouse {
                button: match button {
                    ClientMouseButton::Left => "left",
                    ClientMouseButton::Right => "right",
                    ClientMouseButton::Middle => "middle",
                },
                column: *column,
                row: *row,
            }),
            _ => {}
        }
    }
    ops
}

/// What one command may carry: sshd hands the whole command to the login
/// shell as one argument, which Linux caps at 128 KiB.
const COMMAND_BUDGET: usize = 96 * 1024;
/// The most of one text a `send` call carries, counted as it is once quoted
/// for the call and again for the command around it (a `'` costs 13 bytes).
const TEXT_PIECE: usize = 32 * 1024;

/// The length of `text` once [`shell_quote`]d (a `'` becomes `'\''`).
fn quoted_len(text: &str) -> usize {
    text.len() + 3 * text.matches('\'').count() + 2
}

/// `text` cut at characters into pieces of at most [`TEXT_PIECE`] once quoted twice.
fn pieces(text: &str) -> Vec<&str> {
    let mut out = Vec::new();
    let (mut start, mut cost) = (0, 0);
    for (at, c) in text.char_indices() {
        let size = if c == '\'' { 13 } else { c.len_utf8() };
        if cost + size > TEXT_PIECE && at > start {
            out.push(&text[start..at]);
            (start, cost) = (at, 0);
        }
        cost += size;
    }
    out.push(&text[start..]);
    out
}

/// The shell commands that send `ops` to `pane`, in order: one, unless the
/// text is too big for one exec argument. Text then goes in several `send`
/// calls, so a paste past [`TEXT_PIECE`] reaches the program as consecutive
/// pastes. `--` ends the CLI's flags before text, so text that starts with
/// a dash is typed.
pub fn send_bodies(pane: &str, ops: &[InputOp]) -> Vec<String> {
    let mut calls = Vec::new();
    for op in ops {
        match op {
            InputOp::Keys(keys) => calls.push(format!(
                r#""$t" send {pane} keys {}"#,
                keys.iter()
                    .map(|key| shell_quote(key))
                    .collect::<Vec<_>>()
                    .join(" ")
            )),
            InputOp::Text(text) | InputOp::Paste(text) => {
                let verb = if matches!(op, InputOp::Text(_)) { "text" } else { "paste" };
                for piece in pieces(text) {
                    calls.push(format!(r#""$t" send {pane} {verb} -- {}"#, shell_quote(piece)));
                }
            }
            InputOp::Mouse {
                button,
                column,
                row,
            } => calls.push(format!(
                r#""$t" send {pane} mouse press {column} {row} --button {button} && "$t" send {pane} mouse release {column} {row} --button {button}"#
            )),
        }
    }
    // In order, and no later step after one that failed.
    let room = COMMAND_BUDGET - quoted_len(FIND) - 64;
    let mut bodies: Vec<String> = Vec::new();
    for call in calls {
        match bodies.last_mut() {
            Some(body) if quoted_len(body) + quoted_len(&call) + 4 <= room => {
                body.push_str(" && ");
                body.push_str(&call);
            }
            _ => bodies.push(call),
        }
    }
    bodies
}

/// Wake a hibernated Tern pane (`tern wake <pane>`).
pub fn wake(runner: &dyn Runner, pane: &str) -> Result<()> {
    if !safe(pane) {
        return Err(Error::InvalidRequest("pane id"));
    }
    let output = runner.run(
        format!("({}) 2>&1", script(&format!(r#""$t" wake {pane}"#))),
        WAIT,
        INSPECT_LIMIT,
    )?;
    failed(&output)
}

/// Send `ops` to `pane`: false when the pane's id is not one or the CLI refused.
/// Nothing after a refused command is sent.
pub fn send(runner: &dyn Runner, pane: &str, ops: &[InputOp]) -> Result<()> {
    if !safe(pane) {
        return Err(Error::InvalidRequest("pane id"));
    }
    for body in send_bodies(pane, ops) {
        let output = runner.run(format!("({}) 2>&1", script(&body)), WAIT, INSPECT_LIMIT)?;
        failed(&output)?;
    }
    Ok(())
}

/// An error naming what the CLI said, for a command that did not exit 0.
fn failed(output: &Output) -> Result<()> {
    if output.exit_status == Some(0) {
        return Ok(());
    }
    let said = text(output);
    Err(Error::CoreError {
        kind: "tern".to_owned(),
        message: said
            .lines()
            .rev()
            .find(|line| !line.trim().is_empty())
            .unwrap_or("tern failed")
            .trim()
            .to_owned(),
    })
}

/// A program's name as a path's last part: `/usr/bin/zsh` is `zsh`.
pub fn base(name: &str) -> &str {
    name.rsplit('/').next().unwrap_or(name)
}

fn word(value: &str) -> Result<String> {
    if value.is_empty() || value.contains(char::is_control) {
        return Err(Error::InvalidRequest("name"));
    }
    Ok(shell_quote(value))
}

/// What a `new` or `split` made, as `--json` names it.
#[derive(Debug, Clone, PartialEq, Eq, Default, serde::Deserialize)]
pub struct Created {
    #[serde(default)]
    pub session: Option<model::Id>,
    #[serde(default)]
    pub tab: Option<model::Id>,
    #[serde(default)]
    pub block: Option<model::Id>,
}

/// Where a new block starts and what runs in it.
#[derive(Debug, Clone, Default)]
pub struct Launch {
    pub cwd: Option<String>,
    /// A program and its arguments instead of the shell.
    pub command: Vec<String>,
}

impl Launch {
    fn args(&self) -> Result<String> {
        let mut out = String::new();
        if let Some(cwd) = self.cwd.as_deref().filter(|cwd| !cwd.is_empty()) {
            out.push_str(&format!(" --cwd {}", word(cwd)?));
        }
        if !self.command.is_empty() {
            out.push_str(" --");
            for part in &self.command {
                out.push(' ');
                out.push_str(&word(part)?);
            }
        }
        Ok(out)
    }
}

/// Run one changing `tern` call (its arguments already quoted) and read its
/// `--json` answer.
fn change(runner: &dyn Runner, args: &str) -> Result<String> {
    let output = runner.run(
        format!("({}) 2>&1", script(&format!(r#""$t" {args} --json"#))),
        WAIT,
        INSPECT_LIMIT,
    )?;
    failed(&output)?;
    Ok(text(&output))
}

fn created(runner: &dyn Runner, args: &str) -> Result<Created> {
    let said = change(runner, args)?;
    let json = said.find('{').map_or(said.as_str(), |at| &said[at..]);
    serde_json::from_str(json).map_err(|error| Error::TernProtocol(format!("answer: {error}")))
}

/// A session called `name` with one tab.
pub fn new_session(runner: &dyn Runner, name: &str, launch: &Launch) -> Result<Created> {
    created(
        runner,
        &format!("new session {}{}", word(name)?, launch.args()?),
    )
}

/// A tab in `session`.
pub fn new_tab(runner: &dyn Runner, session: &str, launch: &Launch) -> Result<Created> {
    if !safe(session) {
        return Err(Error::InvalidRequest("session id"));
    }
    created(runner, &format!("new tab {session}{}", launch.args()?))
}

/// A block beside `pane`; `direction` is `right` or `down`.
pub fn split(runner: &dyn Runner, pane: &str, direction: &str, launch: &Launch) -> Result<Created> {
    if !safe(pane) || !matches!(direction, "right" | "down") {
        return Err(Error::InvalidRequest("split"));
    }
    created(
        runner,
        &format!("split {pane} {direction}{}", launch.args()?),
    )
}

/// Rename a session (by its id), or the tab a block is in (by the block's).
pub fn rename(runner: &dyn Runner, id: &str, name: &str) -> Result<()> {
    if !safe(id) {
        return Err(Error::InvalidRequest("id"));
    }
    let name = if name.is_empty() {
        "''".to_owned()
    } else {
        word(name)?
    };
    change(runner, &format!("rename {id} {name}")).map(drop)
}

pub fn close(runner: &dyn Runner, pane: &str) -> Result<()> {
    if !safe(pane) {
        return Err(Error::InvalidRequest("pane id"));
    }
    change(runner, &format!("close {pane}")).map(drop)
}

pub fn kill_session(runner: &dyn Runner, session: &str) -> Result<()> {
    if !safe(session) {
        return Err(Error::InvalidRequest("session id"));
    }
    change(runner, &format!("kill session {session}")).map(drop)
}

/// Type `line` and Enter into `pane`.
pub fn run_line(runner: &dyn Runner, pane: &str, line: &str) -> Result<()> {
    if !safe(pane) || line.contains(char::is_control) {
        return Err(Error::InvalidRequest("command"));
    }
    let output = runner.run(
        format!(
            "({}) 2>&1",
            script(&format!(r#""$t" run {pane} {}"#, shell_quote(line)))
        ),
        WAIT,
        INSPECT_LIMIT,
    )?;
    failed(&output)
}

/// The process in `pane`'s foreground now, if any.
pub fn foreground(runner: &dyn Runner, pane: &str) -> Result<Option<Process>> {
    Ok(processes(runner, &[pane.to_owned()])?
        .remove(pane)
        .flatten())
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
    /// Never offer the daemon's socket, so the backend runs on the CLI alone.
    pub no_socket: bool,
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
    /// The lab's daemon socket is a path on this machine, wrapper or not.
    fn connect_socket(&self, path: &str) -> Result<UnixStream> {
        if self.no_socket {
            return Err(Error::InvalidRequest("no socket on this runner"));
        }
        Ok(UnixStream::connect(path)?)
    }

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
