//! The agent a herdr-core terminal runs when no Herdline hook labelled it,
//! and the session the host can prove for it, so the same Chat Herdr gives
//! (`transcript::Identity`, the native readers, live polling, the agents'
//! own controls) opens on a herdr-core terminal.
//!
//! herdr-core detects no agent. The agent is read from the foreground
//! process's own argv with the rules Herdr's reports are read with
//! ([`Agent::foreground_pid`]: the executable's name, or a Node runtime
//! running the agent's entry script), never from a title, a label or the
//! working directory. Several agents matching, or none, is no agent.
//!
//! The session is proved on the host by `core_agent.py`, one bounded script
//! per terminal, strongest proof first (a file the process holds open, a
//! registry naming its pid, an explicit id in its argv, and for a bare
//! Claude or Codex the one session of its folder when nothing else of that
//! agent runs there). A proof that names two sessions, or none, is
//! [`Outcome::Refused`]: the pane then says it cannot tell which session
//! runs (`identity_unknown`), never the newest file.

use crate::agent::Agent;
use crate::transcript::{self, Identity, Resolved};
use crate::util::sh;
use herdr_client::shell_quote;
use serde_json::{Value, json};
use std::time::Duration;

/// The agents `core_agent.py` has a proof for. OMP and Pi are named by the
/// hook's labels (or, for a hookless OMP, read only through the probe);
/// Letta and Mastra Code have no host-side proof, see `core_agent.py`.
pub const RESOLVED: [Agent; 10] = [
    Agent::Claude,
    Agent::Codex,
    Agent::OpenCode,
    Agent::Qwen,
    Agent::Hermes,
    Agent::Kilo,
    Agent::Grok,
    Agent::Copilot,
    Agent::Kimi,
    Agent::Gemini,
];

/// How long the host proof may take, and what it may print.
pub const TIMEOUT: Duration = Duration::from_secs(20);
pub const LIMIT: usize = 16 * 1024;

/// The foreground process of a live terminal that runs one agent.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Target {
    pub agent: Agent,
    /// The terminal's foreground pid, the leader of its process group.
    pub pid: u32,
    pub name: String,
    pub argv: Vec<String>,
    pub cwd: String,
    /// The terminal's shell: the root of the process tree its agent and
    /// that agent's own server run under.
    pub root: Option<u32>,
    /// The terminal's address, which keys Herdline's Gemini launcher sidecar.
    pub terminal: String,
}

/// OMH ("Oh My Hermes") runs Hermes behind its own TUI: its launcher is a
/// Python running the `omh` script, whose TUI descendant the host finds.
fn omh_launcher(argv: &[&str]) -> bool {
    let base = |arg: &str| arg.rsplit('/').next().unwrap_or(arg).to_owned();
    match argv {
        [first, script, ..] if base(first).starts_with("python") => base(script) == "omh",
        [first, ..] => base(first) == "omh",
        [] => false,
    }
}

/// The agent the live terminal `record` runs in its foreground, with the
/// process, or None.
pub fn target(record: &Value) -> Option<Target> {
    if record.get("state").and_then(Value::as_str) != Some("live") {
        return None;
    }
    if record["address"]
        .as_str()
        .is_some_and(super::identity::remote)
    {
        return None;
    }
    let foreground = record.get("foreground")?;
    let pid = u32::try_from(foreground.get("pid")?.as_u64()?)
        .ok()
        .filter(|pid| *pid > 0)?;
    let argv: Vec<String> = foreground
        .get("argv")?
        .as_array()?
        .iter()
        .map(|arg| arg.as_str().map(str::to_owned))
        .collect::<Option<_>>()?;
    let cwd = foreground
        .get("cwd")?
        .as_str()
        .filter(|cwd| cwd.starts_with('/'))?
        .to_owned();
    if argv.is_empty() {
        return None;
    }
    let process = json!({"result": {"process_info": {"foreground_processes": [foreground]}}});
    let words: Vec<&str> = argv.iter().map(String::as_str).collect();
    let mut found = RESOLVED.into_iter().filter(|agent| {
        agent.foreground_pid(&process).is_some()
            || (*agent == Agent::Hermes && omh_launcher(&words))
    });
    let agent = found.next().filter(|_| found.next().is_none())?;
    Some(Target {
        agent,
        pid,
        name: foreground
            .get("name")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_owned(),
        argv,
        cwd,
        root: record
            .get("pid")
            .and_then(Value::as_u64)
            .and_then(|pid| u32::try_from(pid).ok())
            .filter(|pid| *pid > 1),
        terminal: record
            .get("address")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_owned(),
    })
}

/// The host command that proves `target`'s session.
pub fn command(target: &Target) -> String {
    let argv = serde_json::to_string(&target.argv).unwrap_or_else(|_| "[]".to_owned());
    sh(&format!(
        "exec 2>/dev/null\npython3 -c {script} {agent} {pid} {argv} {cwd} {root} {terminal}\n",
        script = shell_quote(crate::host_assets::TRANSCRIPT_CORE_RESOLVE),
        agent = shell_quote(target.agent.name()),
        pid = target.pid,
        argv = shell_quote(&argv),
        cwd = shell_quote(&target.cwd),
        root = target
            .root
            .map_or_else(|| "-".to_owned(), |root| root.to_string()),
        terminal = shell_quote(&target.terminal),
    ))
}

/// Why the host proves no session.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Why {
    /// No proof names one.
    Unproven,
    /// Two sessions, or another instance of the agent in the same folder.
    Ambiguous,
    /// A root or file the agent uses lies outside the user's home.
    Outside,
}

/// What the host proved for a target.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Outcome {
    Proved(Proved),
    Refused(Why),
    /// The host did not answer: nothing is known, the next event asks again.
    Unavailable,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Proved {
    pub kind: String,
    pub value: String,
    pub proof: String,
    /// The descendant the proof names instead of the foreground.
    pub process: Option<u32>,
    /// The foreground's start, in clock ticks after boot.
    pub start: u64,
}

/// The outcome of a [`command`] run.
pub fn outcome(exit_status: Option<u32>, output: &[u8]) -> Outcome {
    let Some(reply) = (exit_status == Some(0))
        .then(|| serde_json::from_slice::<Value>(output.trim_ascii()).ok())
        .flatten()
    else {
        return Outcome::Unavailable;
    };
    if reply["ok"] != true {
        return match reply["reason"].as_str() {
            Some("none") => Outcome::Refused(Why::Unproven),
            Some("ambiguous") => Outcome::Refused(Why::Ambiguous),
            Some("outside") => Outcome::Refused(Why::Outside),
            _ => Outcome::Unavailable,
        };
    }
    let text = |key: &str| reply[key].as_str().map(str::to_owned);
    let proved = (|| {
        Some(Proved {
            kind: text("kind")?,
            value: text("value")?,
            proof: text("proof")?,
            process: match &reply["process"] {
                Value::Null => None,
                process => Some(u32::try_from(process["pid"].as_u64()?).ok()?),
            },
            start: reply["start"].as_u64().filter(|start| *start > 0)?,
        })
    })();
    proved.map_or(Outcome::Unavailable, Outcome::Proved)
}

/// The claim for terminal `address` shown in block `pane`, when the proof
/// is a session reference the agent's own reader can take: an `id` that is
/// valid for the agent, held exactly as the agent names it.
pub fn claim(
    target: &Target,
    proved: &Proved,
    pane: &str,
    address: &str,
) -> Option<super::identity::Claim> {
    if proved.kind != "id"
        || target.agent.path_ref()
        || !transcript::session_id(&proved.value)
        || !target.agent.valid_id(&proved.value)
    {
        return None;
    }
    Some(super::identity::Claim {
        identity: Identity {
            pane_id: pane.to_owned(),
            terminal_id: address.to_owned(),
            pid: Some(proved.process.unwrap_or(target.pid)),
            path: proved.value.clone(),
            agent: target.agent,
            // Gemini is read as Herdr reports it: through its launcher's binding.
            source: if target.agent == Agent::Gemini {
                transcript::GEMINI_SOURCE.to_owned()
            } else {
                format!("herdline-core:{}", target.agent.name())
            },
            kind: proved.kind.clone(),
            start: Some(proved.start),
        },
        session_id: proved.value.clone(),
        argv: target.argv.clone(),
        host_state: None,
        resolved: Some(Resolved {
            fg: target.pid,
            kind: proved.kind.clone(),
            process: proved.process,
            proof: proved.proof.clone(),
        }),
    })
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests;
