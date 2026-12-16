//! Which agent instance runs in a core terminal, from the labels the opt-in
//! Herdline hook sets there (`team/handoff/herdr-app-identity-labels.md`):
//! `herdline.agent`, `herdline.session_file`, `herdline.session_id`,
//! `herdline.pid`. The identity is never read from argv, the title or the
//! cwd; argv only picks the session roots the host confines the file to.
//!
//! Labels are a claim, never enough on their own: the host then confines
//! the session file to the agent's configured roots and checks its header
//! carries the labelled session id ([`verify_command`]).
//!
//! The core samples a terminal's foreground about twice a second, so a fresh
//! terminal may list no foreground yet: the claim is recomputed on every
//! `labels`, `foreground`, `lost`, `finished`, `restarted` and `missed`, and
//! an early miss is never final. A wrapper that does not exec its agent keeps
//! another foreground pid and so stays unknown, except three that run OMP as
//! their child: `flock`, which Herdr's session restore puts around OMP
//! (`flock -n FILE omp --resume=FILE`), the omp-native desktop mod's host
//! (`bun …/omp-native/host.ts … -- omp`), which runs OMP on a pty of its own,
//! and the shell that mod's view switch starts OMP under in a plain terminal
//! ([`after_switch`]). The argv must run this agent, and the hook's
//! `herdline.parent` label must be the wrapper itself; a flock or that shell
//! may instead name the labelled session file ([`wraps`]).

use crate::agent::Agent;
use crate::transcript::{self, Identity};
use crate::util::sh;
use herdr_client::shell_quote;
use serde_json::Value;

/// Why a terminal names no agent instance. The code is the one reason the
/// UI shows: `identity_unknown`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Unknown {
    /// Not live, or no foreground process sampled yet.
    NotLive,
    /// No hook labels, or labels of an agent this app does not read.
    NoLabels,
    /// The labelled pid is not the terminal's foreground process.
    OtherProcess,
    /// The labels do not have the frozen shape.
    Malformed,
    /// The terminal runs on another machine: its pids and files are not this host's.
    Remote,
}

/// Whether `address` (`machine/t7`) is a terminal of another machine. The
/// host reads processes and session files of its own machine only, so such a
/// terminal is a terminal and never a chat.
pub fn remote(address: &str) -> bool {
    address.contains('/')
}

fn label<'a>(record: &'a Value, key: &str) -> Option<&'a str> {
    record
        .get("labels")
        .and_then(|labels| labels.get(key))
        .and_then(Value::as_str)
        .filter(|value| !value.is_empty())
}

/// A decimal pid: no sign, no leading zero, above 0, within u32.
fn pid(text: &str) -> Option<u32> {
    if text.starts_with('0') || !text.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    text.parse().ok().filter(|pid| *pid > 0)
}

/// The instance the terminal `record` (a core `Terminal`) names, shown in
/// block `pane`, or why it names none. The host still has to confirm it
/// before Chat uses it.
pub fn of(record: &Value, pane: &str) -> Result<Identity, Unknown> {
    let address = record
        .get("address")
        .and_then(Value::as_str)
        .unwrap_or_default();
    if remote(address) {
        return Err(Unknown::Remote);
    }
    let live = record.get("state").and_then(Value::as_str) == Some("live");
    let foreground = record
        .get("foreground")
        .and_then(|foreground| foreground.get("pid"))
        .and_then(Value::as_u64)
        .and_then(|pid| u32::try_from(pid).ok());
    let agent = label(record, "herdline.agent");
    let file = label(record, "herdline.session_file");
    let id = label(record, "herdline.session_id");
    let labelled = label(record, "herdline.pid");
    let (Some(agent), Some(file), Some(id), Some(labelled)) = (agent, file, id, labelled) else {
        return Err(Unknown::NoLabels);
    };
    let agent = Agent::parse(agent)
        .filter(|agent| agent.path_ref())
        .ok_or(Unknown::NoLabels)?;
    if !transcript::confined(agent, file) || !transcript::session_id(id) {
        return Err(Unknown::Malformed);
    }
    let labelled = pid(labelled).ok_or(Unknown::Malformed)?;
    let Some(foreground) = foreground.filter(|_| live && !address.is_empty()) else {
        return Err(Unknown::NotLive);
    };
    let parent = label(record, "herdline.parent").and_then(pid);
    let wrapped = || {
        let argv: Vec<&str> = record["foreground"]["argv"]
            .as_array()
            .map(|argv| argv.iter().filter_map(Value::as_str).collect())
            .unwrap_or_default();
        // The agent a wrapper runs, named by its own parent: it may have switched session since.
        (parent == Some(foreground) && after_wrapper(&argv, agent.name()).is_some())
            || wraps(record, agent.name(), file)
    };
    if foreground != labelled && !wrapped() {
        return Err(Unknown::OtherProcess);
    }
    Ok(Identity {
        pane_id: pane.to_owned(),
        terminal_id: address.to_owned(),
        pid: Some(labelled),
        path: file.to_owned(),
        agent,
        source: format!("herdline-core:{}", agent.name()),
        kind: "path".to_owned(),
        start: None,
    })
}

/// The program name of a path: `/usr/bin/flock` is `flock`.
pub(super) fn base(arg: &str) -> &str {
    arg.rsplit('/').next().unwrap_or(arg)
}

/// Where `agent` starts in a `flock` foreground's `argv`, or None when the
/// foreground is not a flock running it.
pub(super) fn after_flock<S: AsRef<str>>(argv: &[S], agent: &str) -> Option<usize> {
    (argv.first().map(|arg| base(arg.as_ref())) == Some("flock"))
        .then(|| argv.iter().position(|arg| base(arg.as_ref()) == agent))
        .flatten()
}

/// Where `agent` starts in a wrapper foreground's `argv`: a `flock` running
/// it, the omp-native host ([`native_host`]), or the view switch's shell
/// ([`after_switch`]).
fn after_wrapper<S: AsRef<str>>(argv: &[S], agent: &str) -> Option<usize> {
    after_flock(argv, agent)
        .or_else(|| native_host(argv, agent).map(|(at, _)| at))
        .or_else(|| after_switch(argv, agent))
}

/// The line the omp-native mod's view switch (`switch-view.js`) runs OMP
/// under when it turns a native view back into a terminal: the agent, then,
/// once it exits, an interactive shell in the same process.
const SWITCH_LINE: &str = r#""$@"; exec "${SHELL:-sh}" -i"#;

/// Where `agent` starts in the view switch's foreground `argv`, exactly
/// `sh -c SWITCH_LINE sh [env NAME=value…] agent …`, or None for any other.
/// That shell forks the agent, so the agent is its child while it runs.
pub(super) fn after_switch<S: AsRef<str>>(argv: &[S], agent: &str) -> Option<usize> {
    let arg = |i: usize| argv.get(i).map(AsRef::as_ref);
    let shape = arg(0) == Some("sh")
        && arg(1) == Some("-c")
        && arg(2) == Some(SWITCH_LINE)
        && arg(3) == Some("sh");
    if !shape {
        return None;
    }
    let mut at = 4;
    if arg(at) == Some("env") {
        at += 1;
        while arg(at).is_some_and(assignment) {
            at += 1;
        }
    }
    (arg(at).map(base) == Some(agent)).then_some(at)
}

/// Whether `arg` is an `env` assignment, `NAME=value`, rather than an option
/// or the command.
pub(super) fn assignment(arg: &str) -> bool {
    arg.find('=')
        .is_some_and(|at| at > 0 && !arg.starts_with('-'))
}

/// The omp-native desktop mod's host running `agent`: `bun …/omp-native/host.ts
/// [options] -- agent`. Where the agent starts in `argv`, and the host's
/// state file (`--state`, absolute), which names the local port and token
/// its clients use; None for any other foreground.
fn native_host<S: AsRef<str>>(argv: &[S], agent: &str) -> Option<(usize, Option<String>)> {
    let arg = |i: usize| argv.get(i).map(AsRef::as_ref);
    let host = arg(0).map(base) == Some("bun")
        && arg(1).is_some_and(|script| script.ends_with("/omp-native/host.ts"));
    let at = argv.iter().rposition(|arg| arg.as_ref() == "--")? + 1;
    if !host || arg(at).map(base) != Some(agent) {
        return None;
    }
    let state = argv[2..at - 1]
        .iter()
        .position(|arg| arg.as_ref() == "--state")
        .and_then(|i| arg(i + 3))
        .filter(|path| path.starts_with('/') && path.ends_with(".json"))
        .map(str::to_owned);
    Some((at, state))
}

/// Whether the foreground is a `flock` or the view switch's shell that runs
/// `agent` on exactly `file`: the command after the wrapper is the agent, and
/// a flock's lock path or a `--resume`/`--session` argument is the labelled
/// file. Both fork rather than exec, so the agent's own pid (the label) is
/// their child, never the foreground; anything less specific stays
/// [`Unknown::OtherProcess`].
fn wraps(record: &Value, agent: &str, file: &str) -> bool {
    let Some(argv) = record["foreground"]["argv"].as_array() else {
        return false;
    };
    let argv: Vec<&str> = argv.iter().filter_map(Value::as_str).collect();
    let Some(at) = after_flock(&argv, agent).or_else(|| after_switch(&argv, agent)) else {
        return false;
    };
    argv.iter().enumerate().any(|(i, arg)| {
        i != 0
            && i != at
            && (*arg == file
                || arg.strip_prefix("--resume=") == Some(file)
                || arg.strip_prefix("--session=") == Some(file))
    })
}

/// What a terminal's labels claim, to be confirmed on the host before Chat
/// uses it: labels alone never suffice.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Claim {
    pub identity: Identity,
    /// The id the session file's header must carry.
    pub session_id: String,
    /// The foreground process's argv as the core reports it, which picks
    /// OMP's profile and so its session roots.
    pub argv: Vec<String>,
    /// The omp-native host's state file, when that host runs this OMP: the
    /// way in to its composer, there being no terminal to type into.
    pub host_state: Option<String>,
    /// Set when the host proved the session from the process itself
    /// ([`super::detect`]) instead of the hook's labels naming it.
    pub resolved: Option<transcript::Resolved>,
}

/// The claim the terminal `record` makes for block `pane`.
pub fn claim(record: &Value, pane: &str) -> Result<Claim, Unknown> {
    let identity = of(record, pane)?;
    let session_id = label(record, "herdline.session_id")
        .ok_or(Unknown::NoLabels)?
        .to_owned();
    let argv: Vec<String> = record
        .get("foreground")
        .and_then(|foreground| foreground.get("argv"))
        .and_then(Value::as_array)
        .map(|argv| {
            argv.iter()
                .filter_map(Value::as_str)
                .map(str::to_owned)
                .collect()
        })
        .unwrap_or_default();
    // Behind a wrapper (Herdr's flock restore, the omp-native host, its view switch's shell),
    // the agent's own arguments pick its profile and roots.
    let host_state = native_host(&argv, identity.agent.name()).and_then(|(_, state)| state);
    let argv = match after_wrapper(&argv, identity.agent.name()) {
        Some(at) => argv[at..].to_vec(),
        None => argv,
    };
    Ok(Claim {
        identity,
        session_id,
        argv,
        host_state,
        resolved: None,
    })
}

/// The claim an omp-native host's terminal makes before its OMP has a
/// session: no labels yet, the host's state file the only way in. Its
/// `session_id` and `path` are empty, so Chat reads nothing but sends and
/// follows the host; the real claim replaces it once OMP labels a session.
pub fn pending_native(record: &Value, pane: &str) -> Option<Claim> {
    if record.get("state").and_then(Value::as_str) != Some("live") {
        return None;
    }
    let address = record
        .get("address")
        .and_then(Value::as_str)
        .filter(|address| !address.is_empty() && !remote(address))?;
    let argv: Vec<&str> = record["foreground"]["argv"]
        .as_array()?
        .iter()
        .filter_map(Value::as_str)
        .collect();
    let agent = Agent::Omp;
    let (at, state) = native_host(&argv, agent.name())?;
    Some(Claim {
        identity: Identity {
            pane_id: pane.to_owned(),
            terminal_id: address.to_owned(),
            pid: None,
            path: String::new(),
            agent,
            source: format!("herdline-core:{}", agent.name()),
            kind: "path".to_owned(),
            start: None,
        },
        session_id: String::new(),
        argv: argv[at..].iter().map(|arg| (*arg).to_owned()).collect(),
        host_state: Some(state?),
        resolved: None,
    })
}

/// What an omp-native host's state file names for the OMP it runs
/// (`native_state.py`): the session file, the id its header carries, OMP's
/// pid and the host's own.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NativeSession {
    pub session: String,
    pub id: String,
    pub omp: u32,
    pub host: u32,
}

/// The host command that reads omp-native host state file `state`.
pub fn native_state_command(state: &str) -> String {
    sh(&format!(
        "exec 2>/dev/null\npython3 -c {script} {state}\n",
        script = shell_quote(crate::host_assets::NATIVE_STATE),
        state = shell_quote(state),
    ))
}

/// The session a [`native_state_command`] run reports; `None` while the
/// host names none written yet, or for any refusal.
pub fn native_session(exit_status: Option<u32>, output: &[u8]) -> Option<NativeSession> {
    if exit_status != Some(0) {
        return None;
    }
    let reply: Value = serde_json::from_slice(output.trim_ascii()).ok()?;
    let pid = |key: &str| {
        reply[key]
            .as_u64()
            .and_then(|pid| u32::try_from(pid).ok())
            .filter(|pid| *pid > 0)
    };
    Some(NativeSession {
        session: reply["session"].as_str()?.to_owned(),
        id: reply["id"].as_str()?.to_owned(),
        omp: pid("omp")?,
        host: pid("host")?,
    })
}

/// The claim of the OMP an omp-native host runs without the hook's labels,
/// once the host's state file names its session: `pending` (that host's
/// [`pending_native`] claim) with the file, its id and OMP's pid, as the
/// labels would name them. Checked on the host like any labelled claim
/// ([`verify_command`]), and at every read by the core checker, which holds
/// it only while that state file still names it for the live host. `None`
/// when `found` is not this host's, or names no confined session.
pub fn native_claim(pending: &Claim, record: &Value, found: &NativeSession) -> Option<Claim> {
    let live_host = record["foreground"]["pid"].as_u64();
    if live_host != Some(u64::from(found.host))
        || !transcript::confined(Agent::Omp, &found.session)
        || !transcript::session_id(&found.id)
    {
        return None;
    }
    let mut claim = pending.clone();
    claim.identity.pid = Some(found.omp);
    claim.identity.path = found.session.clone();
    claim.session_id = found.id.clone();
    Some(claim)
}

/// What the host found for a claim.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Verdict {
    /// Inside the agent's session roots, with a header naming the session.
    Confirmed,
    /// OMP has not written the file, or its header, yet.
    Pending,
    /// The header names another session.
    Mismatch,
    /// Outside the agent's roots, missing, or unreadable.
    Unconfined,
    /// A root or the file lies outside the user's home.
    OutsideHome,
}

/// How long the host check may take.
pub const VERIFY_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(20);
/// Output kept from the check: one canonical path.
pub const VERIFY_LIMIT: usize = 8 * 1024;

/// The host command that confines `claim`'s session file to the agent's
/// configured roots and checks its header id, with the same resolver the
/// Herdr route uses.
pub fn verify_command(claim: &Claim) -> String {
    let argv = serde_json::to_string(&claim.argv).unwrap_or_else(|_| "[]".to_owned());
    let script = format!(
        "exec 2>/dev/null\nhome=$(realpath -- \"$HOME\") || exit 3\npython3 - --core-verify {agent} {path} {id} {argv} \"$home\" <<'HERDLINE_RESOLVE'\n{resolver}\nHERDLINE_RESOLVE\n",
        agent = shell_quote(claim.identity.agent.name()),
        path = shell_quote(&claim.identity.path),
        id = shell_quote(&claim.session_id),
        argv = shell_quote(&argv),
        resolver = transcript::RESOLVER,
    );
    sh(&script)
}

/// The verdict a [`verify_command`] run reports.
pub fn verdict(exit_status: Option<u32>) -> Verdict {
    match exit_status {
        Some(0) => Verdict::Confirmed,
        Some(12) => Verdict::Pending,
        Some(13) => Verdict::Mismatch,
        Some(11) => Verdict::OutsideHome,
        _ => Verdict::Unconfined,
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests;
