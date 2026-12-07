//! The agent launchers installed on the host, discovered read-only.
//!
//! The catalogue is fixed: Herdr's canonical agent kinds, each probed with
//! one `command -v` in the exec shell, whose PATH is extended with the
//! user's own binary folders. Listing a kind means its CLI was found on
//! PATH, and no more: nothing here starts, installs or reconfigures an
//! agent, and no credential, environment file or foreign process is read.

use crate::agent::Agent;
use crate::util::sh;
use crate::{Result, ssh};
use serde_json::Value;
use serde_json::json;
use std::time::Duration;

/// Herdr's canonical kinds, in the picker's order, with the label the app
/// shows beside each. The kind is also the executable probed.
pub const CATALOGUE: &[(&str, &str)] = &[
    ("pi", "Pi"),
    ("claude", "Claude Code"),
    ("codex", "Codex"),
    ("gemini", "Gemini"),
    ("cursor", "Cursor"),
    ("devin", "Devin"),
    ("agy", "Antigravity"),
    ("cline", "Cline"),
    ("omp", "omp"),
    ("mastracode", "Mastracode"),
    ("opencode", "OpenCode"),
    ("copilot", "Copilot"),
    ("kimi", "Kimi"),
    ("kiro", "Kiro"),
    ("droid", "Droid"),
    ("amp", "Amp"),
    ("grok", "Grok"),
    ("hermes", "Hermes"),
    ("kilo", "Kilo"),
    ("qodercli", "Qoder"),
    ("qwen", "Qwen Code"),
    ("letta", "Letta"),
    ("maki", "Maki"),
    ("muse", "Muse"),
];

/// The launcher kind that starts omp with Chat's extensions. The phone offers
/// it as the one `omp` choice wherever it can be staged.
pub const OMP_WITH_CHAT: &str = "herdline-omp";

/// Whether `name` is an interactive shell a program may be typed into; a login
/// shell's leading `-` (`-zsh`) is no part of its name.
pub fn is_shell(name: &str) -> bool {
    matches!(
        name.strip_prefix('-').unwrap_or(name),
        "zsh"
            | "bash"
            | "sh"
            | "fish"
            | "dash"
            | "ksh"
            | "mksh"
            | "tcsh"
            | "csh"
            | "nu"
            | "xonsh"
            | "elvish"
    )
}

/// What one herdr-core host probe found: the supported agents' absolute
/// paths, bun, the home folder, and whether the herdr-app omp-native mod
/// is installed.
#[derive(Debug, Default, PartialEq, Eq)]
pub struct CoreHost {
    /// Installed agents in [`Agent::ALL`] order: kind and absolute path.
    pub agents: Vec<(&'static str, String)>,
    pub bun: Option<String>,
    pub home: Option<String>,
    pub native_mod: bool,
}

/// The label the picker shows for a supported agent.
pub fn agent_label(agent: Agent) -> &'static str {
    match agent {
        Agent::Omp => "omp",
        Agent::Pi => "Pi",
        Agent::Claude => "Claude Code",
        Agent::Codex => "Codex",
        Agent::OpenCode => "OpenCode",
        Agent::Qwen => "Qwen Code",
        Agent::Hermes => "Hermes",
        Agent::Kilo => "Kilo",
        Agent::Grok => "Grok",
        Agent::Copilot => "Copilot",
        Agent::MastraCode => "Mastra Code",
        Agent::Kimi => "Kimi",
        Agent::Gemini => "Gemini",
        Agent::Letta => "Letta",
    }
}

/// The one bounded probe of a herdr-core host: each supported agent and
/// bun by `command -v` with the user's binary folders in front of PATH
/// (only absolute results count), `$HOME`, and the omp-native mod's
/// manifest. Only fixed names reach the shell.
pub fn core_probe_command() -> String {
    let kinds: Vec<&str> = Agent::ALL.iter().map(|agent| agent.name()).collect();
    format!(
        r#"PATH="$HOME/.bun/bin:$HOME/.local/bin:$PATH"; for k in {} bun; do p=$(command -v "$k" 2>/dev/null) && case $p in /*) printf 'HIT %s %s\n' "$k" "$p";; esac; done; printf 'HOME %s\n' "$HOME"; [ -f "$HOME/.config/herdr-app/mods/omp-native/mod.json" ] && printf 'NATIVE\n'; printf 'END\n'"#,
        kinds.join(" ")
    )
}

/// Reads [`core_probe_command`]'s output; a cut output is an error, since
/// a missing line is then unknown, not absent.
pub fn parse_core_probe(output: &ssh::Output) -> Result<CoreHost> {
    if output.exit_status != Some(0) {
        return Err(crate::Error::BadReply);
    }
    let text = String::from_utf8_lossy(&output.tail);
    if !text.lines().any(|line| line.trim_end() == "END") {
        return Err(crate::Error::BadReply);
    }
    let mut host = CoreHost::default();
    for line in text.lines() {
        let line = line.trim_end();
        if line == "NATIVE" {
            host.native_mod = true;
        } else if let Some(home) = line.strip_prefix("HOME ") {
            host.home = Some(home.to_owned()).filter(|home| home.starts_with('/'));
        } else if let Some((name, path)) = line
            .strip_prefix("HIT ")
            .and_then(|hit| hit.split_once(' '))
            .filter(|(_, path)| path.starts_with('/'))
        {
            if name == "bun" {
                host.bun = Some(path.to_owned());
            } else if let Some(agent) = Agent::parse(name) {
                host.agents.retain(|(kind, _)| *kind != agent.name());
                host.agents.push((agent.name(), path.to_owned()));
            }
        }
    }
    host.agents
        .sort_by_key(|(kind, _)| Agent::ALL.iter().position(|agent| agent.name() == *kind));
    Ok(host)
}

/// The session file the omp-native host of desktop session `id` last
/// tracked: the host keeps it in `<app>/data/omp-native/<id>.json.session`,
/// which outlives the host, as the desktop mod's `startHost` reads it. Said
/// only while that session file is still there. `id` must be a checked
/// desktop id (lowercase letters, digits, `-`, `_`): it is pasted as is.
pub fn native_resume_command(id: &str) -> String {
    format!(
        r#"f="$HOME/.config/herdr-app/data/omp-native/{id}.json.session"; [ -f "$f" ] && s=$(head -c 4096 "$f") && [ -f "$s" ] && printf 'RESUME %s\n' "$s"; printf 'END\n'"#
    )
}

/// Reads [`native_resume_command`]'s output: the absolute `.jsonl` it
/// named, `None` where there is none to resume; a cut output is an error.
pub fn parse_native_resume(output: &ssh::Output) -> Result<Option<String>> {
    let text = String::from_utf8_lossy(&output.tail);
    if output.exit_status != Some(0) || !text.lines().any(|line| line == "END") {
        return Err(crate::Error::BadReply);
    }
    Ok(text
        .lines()
        .find_map(|line| line.strip_prefix("RESUME "))
        .filter(|path| path.starts_with('/') && path.ends_with(".jsonl"))
        .map(str::to_owned))
}

/// One probe must finish promptly and yields one short line per kind.
const PROBE_TIMEOUT: Duration = Duration::from_secs(15);
const OUTPUT_LIMIT: usize = 4096;

/// The one probe command: the user's binary folders in front of PATH, then
/// one `command -v` per fixed kind. Only catalogue text reaches the shell.
pub fn probe_command() -> String {
    let kinds: Vec<&str> = CATALOGUE.iter().map(|(kind, _)| *kind).collect();
    format!(
        r#"PATH="$HOME/.bun/bin:$HOME/.local/bin:$PATH"; for k in {}; do command -v "$k" >/dev/null 2>&1 && printf 'HIT %s\n' "$k"; done; printf 'END\n'"#,
        kinds.join(" ")
    )
}

/// The launchers one probe found, as JSON `{"launchers": [{kind, label}]}`;
/// an unreadable probe is an error, never an empty listing.
pub fn catalogue(exec: &ssh::Exec) -> Result<String> {
    let command = sh(&probe_command());
    let output = exec.run(command, PROBE_TIMEOUT, OUTPUT_LIMIT)?;
    Ok(parse(&output)?.to_string())
}

/// Reads one probe's [`ssh::Output`] as the `{"launchers": …}` document.
pub fn parse(output: &ssh::Output) -> Result<Value> {
    if output.exit_status != Some(0) {
        return Err(crate::Error::BadReply);
    }
    let text = String::from_utf8_lossy(&output.tail);
    // Without the end marker the output was cut, so a missing kind is
    // unknown, not absent.
    if !text.lines().any(|line| line.trim_end() == "END") {
        return Err(crate::Error::BadReply);
    }
    let launchers: Vec<Value> = found(&text)
        .into_iter()
        .map(|(kind, label)| json!({"kind": kind, "label": label}))
        .collect();
    Ok(json!({"launchers": launchers}))
}

/// The catalogue entries one probe's `HIT` lines name, in catalogue order.
fn found(text: &str) -> Vec<(&'static str, &'static str)> {
    CATALOGUE
        .iter()
        .copied()
        .filter(|(kind, _)| {
            text.lines().any(|line| {
                line.strip_prefix("HIT ")
                    .is_some_and(|hit| hit.trim_end() == *kind)
            })
        })
        .collect()
}

/// The command that makes sure the user's shared Codex app-server runs (see
/// `codex_server.py`): the host's own `codex`, found as the probe found it.
/// Its last line is [`parse_codex_server`]'s input.
pub fn codex_server_command() -> String {
    format!(
        r#"PATH="$HOME/.bun/bin:$HOME/.local/bin:$PATH"
codex=$(command -v codex 2>/dev/null) || {{ printf 'FAIL missing\n'; exit 0; }}
case $codex in /*) ;; *) printf 'FAIL missing\n'; exit 0;; esac
command -v python3 >/dev/null 2>&1 || {{ printf 'FAIL python\n'; exit 0; }}
python3 - "$codex" <<'HERDLINE_CODEX_SERVER'
{}
HERDLINE_CODEX_SERVER
"#,
        crate::host_assets::AGENT_CHAT_CODEX_SERVER
    )
}

/// The control socket a Codex must attach to (`codex --remote unix://…`),
/// or why the shared server is not there, in words for the launcher.
pub fn parse_codex_server(output: &ssh::Output) -> std::result::Result<String, String> {
    let text = String::from_utf8_lossy(&output.tail);
    let line = text.lines().rev().find(|line| !line.trim().is_empty());
    match line.map(str::trim_end) {
        Some(line)
            if output.exit_status == Some(0)
                && line.strip_prefix("SOCK /").is_some_and(|path| {
                    !path.is_empty() && !path.chars().any(char::is_control)
                }) =>
        {
            Ok(line["SOCK ".len()..].to_owned())
        }
        Some("FAIL missing") => Err("Codex was not found on the host.".to_owned()),
        _ => Err(
            "Codex's shared app-server could not be started, so a Codex started here could not be controlled from Chat."
                .to_owned(),
        ),
    }
}

/// Makes sure the shared app-server runs and names its socket; `Err` holds
/// the reason the launcher shows.
pub fn ensure_codex_server(exec: &ssh::Exec) -> Result<std::result::Result<String, String>> {
    let output = exec.run(
        sh(&codex_server_command()),
        Duration::from_secs(150),
        OUTPUT_LIMIT,
    )?;
    Ok(parse_codex_server(&output))
}

/// The arguments that attach a Codex started here to the shared app-server.
pub fn codex_remote_args(socket: &str) -> Vec<String> {
    vec!["--remote".to_owned(), format!("unix://{socket}")]
}

/// Start only the newly created pane that the caller fenced, through Herdr's
/// public CLI (agent.start is not offered on the mobile client endpoint).
pub fn start(
    exec: &ssh::Exec,
    session: &str,
    pane: &str,
    tab: &str,
    terminal: &str,
    kind: &str,
    name: &str,
) -> Result<String> {
    if !CATALOGUE.iter().any(|(known, _)| *known == kind)
        || name.is_empty()
        || name.len() > 32
        || !name
            .bytes()
            .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == b'-' || c == b'_')
    {
        return Err(crate::Error::BadReply);
    }
    let args = if kind == "codex" {
        // Controllable from Chat only on the shared app-server: no
        // override flag, just `--remote`.
        match ensure_codex_server(exec)? {
            Ok(socket) => codex_remote_args(&socket),
            Err(reason) => return Ok(json!({"started": false, "reason": reason}).to_string()),
        }
    } else {
        Vec::new()
    };
    let script = format!(
        r#"{find}python3 - "$herdr" {session} {pane} {tab} {terminal} {kind} {name} {args} <<'HERDLINE_START'
{starter}
HERDLINE_START
"#,
        find = crate::util::find_herdr_or_exit(127),
        starter = crate::host_assets::HERDR_START_AGENT.trim_end(),
        session = herdr_client::shell_quote(session),
        pane = herdr_client::shell_quote(pane),
        tab = herdr_client::shell_quote(tab),
        terminal = herdr_client::shell_quote(terminal),
        kind = herdr_client::shell_quote(kind),
        name = herdr_client::shell_quote(name),
        args = herdr_client::shell_quote(&json!(args).to_string()),
    );
    let output = exec.run(sh(&script), Duration::from_secs(65), 32 * 1024)?;
    // The starter's own refusals print nothing: nothing was started.
    match output.exit_status {
        Some(20) => return Ok(json!({"started": false, "reason": "pane_gone"}).to_string()),
        Some(21) => return Ok(json!({"started": false, "reason": "pane_busy"}).to_string()),
        _ => {}
    }
    let envelope: Value = serde_json::from_slice(&output.tail)?;
    if output.exit_status == Some(0) && envelope["result"]["type"] == "agent_started" {
        Ok(json!({"started": true}).to_string())
    } else {
        Ok(json!({"started": false, "reason": envelope["error"]["message"].as_str().unwrap_or("Harness startup was not confirmed; check its terminal before retrying")}).to_string())
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests;
