//! Restarting an OMP or Pi that runs an older Herdline hook, or none, in
//! place: they load their extensions once, so the session quits (`/exit`,
//! `/quit`) back to the shell it was started from and is typed again with its
//! original command line, resuming the session file open now and loading the
//! current hook, staged on the host first ([`Hook`]). This file holds the
//! decisions, all pure, and the one order every backend takes them in
//! ([`drive`]); each backend only says how its host types a line and shows
//! the pane ([`Steps`]).
//!
//! The agent comes back with the environment it ran with: where the host
//! shows it (`/proc`), a one-shot launcher replays it exactly, so a
//! `FOO=1 omp` prefix or a wrapper's `env FOO=1` survives the restart
//! ([`launch`]). Where the host shows none, only the argv is typed and the
//! new process gets the shell's environment now.

use super::identity::{after_flock, after_switch, assignment, base};
use crate::agent::Agent;
use crate::ssh::Exec;
use crate::util::sh;
use herdr_client::shell_quote;
use serde::Serialize;
use serde_json::Value;
use std::time::{Duration, Instant};

/// How long a restart waits for the agent to quit, and then to be back.
pub(crate) const EXIT_WAIT: Duration = Duration::from_secs(10);
pub(crate) const START_WAIT: Duration = Duration::from_secs(20);
/// How long the hook may take to stage on the host.
pub(crate) const STAGE_WAIT: Duration = Duration::from_secs(15);
/// How long the agent that came back is given to publish its ingress endpoint.
pub(crate) const HOOK_WAIT: Duration = Duration::from_secs(15);
const HOOK_POLL: Duration = Duration::from_millis(500);
/// One host command reading the agent's environment, or writing its launcher.
const LAUNCH_WAIT: Duration = Duration::from_secs(10);
/// The agent's argv and environment as `/proc` holds them.
const ENVIRON_ROOM: usize = 512 * 1024;

/// What a backend does for [`drive`], over its own host.
pub(crate) trait Steps {
    /// The link host commands go over; `None` when the host cannot be asked.
    fn exec(&self) -> Option<Exec>;
    /// Stage the current hook on the host; a refusal ends the restart with
    /// nothing typed.
    fn stage(&self) -> Result<Hook, Reason> {
        Hook::stage(self.exec().as_ref())
    }
    /// The session file to resume (empty when the command line names it),
    /// after whatever must be staged first; a refusal ends the restart with
    /// nothing typed.
    fn prepare(&self, plan: &Plan) -> Result<String, Reason>;
    /// Type `line` and Enter into the pane; `again` for the agent's own
    /// command line. Whether the host took it.
    fn type_line(&self, line: &str, again: bool) -> bool;
    /// Wait up to `wait` for the pane to be back at its shell (`shell`), or
    /// to run the agent again.
    fn reached(&self, plan: &Plan, shell: bool, wait: Duration) -> bool;
    /// Whether the host says `file` is not there.
    fn missing_file(&self, file: &str) -> bool;
    /// The line that types `argv`, loading `hook`.
    fn line(&self, hook: &Hook, argv: &[String]) -> String {
        hook.line(argv)
    }
    /// The agent that came back published its ingress endpoint with every
    /// hook it needs: see [`hooked`].
    fn hooked(&self, plan: &Plan, hook: &Hook) -> Result<(), Reason> {
        hooked(self.exec().as_ref(), plan, hook)
    }
    /// The shell is back; called before its line is typed.
    fn at_shell(&self) {}
    /// The command line was typed, whether or not the agent came back.
    fn relaunched(&self) {}
    /// A launcher starting the agent again with the environment it runs
    /// with now ([`launch`]), written before anything is typed; `Ok(None)`
    /// where the host does not show it, and only the argv is typed. A
    /// refusal ends the restart with nothing typed.
    fn launcher(&self, _plan: &Plan, _hook: &Hook) -> Result<Option<String>, Reason> {
        Ok(None)
    }
    /// Remove a launcher [`Steps::launcher`] wrote that may not have run.
    fn discard(&self, launcher: &str) {
        if let Some(exec) = self.exec() {
            let _ = exec.run(
                sh(&format!("exec rm -f -- {}", shell_quote(launcher))),
                LAUNCH_WAIT,
                64,
            );
        }
    }
}

/// Restart by `plan`: refused while the agent's box holds a draft (`rows`,
/// the pane as the phone draws it; the quit command typed after a draft
/// would be part of it), else stage the current hook, write the launcher
/// that keeps the agent's environment, quit, wait for the shell, type the
/// command line again loading that hook, wait for the agent and then for its
/// ingress endpoint. Only an endpoint that came up is a success: an agent
/// back without it is refused (`hook_not_loaded`, `hook_unsupported`, or
/// `agent_exited` once it is gone again), so the app never offers the same
/// restart in a loop. The JSON [`Reply`].
pub(crate) fn drive(steps: &impl Steps, plan: &Plan, rows: Option<&[String]>) -> String {
    let refused = |reason| Reply::Refused { reason }.json();
    if rows.is_some_and(|rows| draft_in(plan.agent, rows)) {
        return refused(Reason::EditorNotEmpty);
    }
    let hook = match steps.stage() {
        Ok(hook) => hook,
        Err(reason) => return refused(reason),
    };
    let current = match steps.prepare(plan) {
        Ok(current) => current,
        Err(reason) => return refused(reason),
    };
    let launcher = match steps.launcher(plan, &hook) {
        Ok(launcher) => launcher,
        Err(reason) => return refused(reason),
    };
    if !steps.type_line(plan.quit(), false) || !steps.reached(plan, true, EXIT_WAIT) {
        if let Some(launcher) = &launcher {
            steps.discard(launcher);
        }
        return refused(Reason::DidNotExit);
    }
    steps.at_shell();
    let (argv, fresh) = relaunch(
        plan.agent,
        &hook.argv(plan.agent, &plan.argv),
        &current,
        |file| steps.missing_file(file),
    );
    let line = match &launcher {
        Some(launcher) => launched_line(launcher, &argv),
        None => steps.line(&hook, &argv),
    };
    let started = steps.type_line(&line, true) && steps.reached(plan, false, START_WAIT);
    // Once the agent runs the launcher has removed itself; otherwise it may never run.
    if let Some(launcher) = launcher.as_deref().filter(|_| !started) {
        steps.discard(launcher);
    }
    steps.relaunched();
    if !started {
        return refused(Reason::DidNotStart);
    }
    match steps.hooked(plan, &hook) {
        Ok(()) => Reply::Ok { fresh }.json(),
        // No endpoint because the shell is back, the agent gone again: that, not the hook, is what to say.
        Err(_) if steps.reached(plan, true, Duration::ZERO) => refused(Reason::AgentExited),
        Err(reason) => refused(reason),
    }
}

/// The current Chat hook staged on the host ([`crate::backend::provision_omp`],
/// the private `~/.herdline-chat/<hash>/` the managed launch loads): what a
/// restart loads with `-e`, and the runtime directory its ingress publishes in.
/// A copy also in the agent's extension discovery is not loaded twice: the
/// hook's own role guard (`ownsRole`) lets one copy act.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Hook {
    entry: String,
    ingress: String,
    runtime: Option<String>,
}

impl Hook {
    /// Stage the hook through `exec`; a host that cannot be asked or does
    /// not confirm it refuses (`hook_not_staged`).
    pub(crate) fn stage(exec: Option<&Exec>) -> Result<Self, Reason> {
        let exec = exec.ok_or(Reason::HookNotStaged)?;
        let spec = crate::backend::provision_omp(exec, STAGE_WAIT).map_err(|error| {
            tracing::warn!(%error, "hook not staged for a restart");
            Reason::HookNotStaged
        })?;
        Self::from_spec(&spec).ok_or(Reason::HookNotStaged)
    }

    /// The installer's `{entry, ingress, runtime?}`, absolute paths only.
    pub(crate) fn from_spec(spec: &Value) -> Option<Self> {
        let path = |key: &str| {
            spec[key]
                .as_str()
                .filter(|path| path.starts_with('/'))
                .map(str::to_owned)
        };
        Some(Self {
            entry: path("entry")?,
            ingress: path("ingress")?,
            runtime: path("runtime"),
        })
    }

    /// The runtime directory the ingress publishes in, forwarded into the launch.
    pub(crate) fn runtime(&self) -> Option<&str> {
        self.runtime.as_deref()
    }

    /// `argv` loading this hook: right after the agent (inside a `flock`
    /// too), `-e` the entry and `-e` the ingress, and every Herdline hook it
    /// loaded before dropped ([`herdline_hook`]), so no second copy loads;
    /// the user's own arguments stay.
    pub(crate) fn argv(&self, agent: Agent, argv: &[String]) -> Vec<String> {
        let Some(at) = start(argv, agent) else {
            return argv.to_vec();
        };
        let mut out = Vec::with_capacity(argv.len() + 4);
        out.extend_from_slice(&argv[..=at]);
        out.extend(["-e", &self.entry, "-e", &self.ingress].map(str::to_owned));
        let mut next = at + 1;
        while next < argv.len() {
            let arg = argv[next].as_str();
            if EXTENSION_FLAGS.contains(&arg)
                && argv.get(next + 1).is_some_and(|file| herdline_hook(file))
            {
                next += 2;
                continue;
            }
            let inline = EXTENSION_FLAGS.iter().any(|flag| {
                arg.strip_prefix(flag)
                    .and_then(|rest| rest.strip_prefix('='))
                    .is_some_and(herdline_hook)
            });
            if !inline {
                out.push(argv[next].clone());
            }
            next += 1;
        }
        out
    }

    /// The line typing `argv`, with the runtime directory the ingress must
    /// publish in where the installer named one.
    pub(crate) fn line(&self, argv: &[String]) -> String {
        let command = command_line(argv);
        match self.runtime() {
            Some(runtime) => format!("XDG_RUNTIME_DIR={} {command}", shell_quote(runtime)),
            None => command,
        }
    }
}

/// The flags OMP and Pi load an extension file with.
const EXTENSION_FLAGS: &[&str] = &["-e", "--extension", "--hook"];

/// Whether `file` is a Herdline Chat hook, whichever copy: anything staged
/// under `~/.herdline-chat/`, one of the hook's entry points wherever it
/// lies (an older checkout, an extensions folder copy), or the discovery
/// folder `herdline-chat` itself.
fn herdline_hook(file: &str) -> bool {
    let path = std::path::Path::new(file);
    let name = path.file_name().and_then(|name| name.to_str());
    file.contains("/.herdline-chat/")
        || name.is_some_and(|name| {
            name == "herdline-chat" || crate::contracts::HOOK_ENTRY_POINTS.contains(&name)
        })
}

/// The host command printing the path of the ingress sidecar an agent under
/// the pane's shell `shell` published in `hook`'s runtime directory (the exec
/// shell's when it names none), then the sidecar, and exiting 1 while there
/// is none. A sidecar's file
/// names its pid (`<session>-<pid>.json`); it counts when that pid descends
/// from `shell` within a few parents (a `flock`, a wrapper), so the new
/// agent's is found however its foreground is reported.
pub(crate) fn sidecar_script(shell: u64, hook: &Hook) -> String {
    let runtime = match hook.runtime() {
        Some(runtime) => shell_quote(runtime),
        None => r#"${XDG_RUNTIME_DIR:-/run/user/$(id -u)}"#.to_owned(),
    };
    format!(
        r#"exec 2>/dev/null
for c in {runtime}/{dir}/*.json; do
    [ -f "$c" ] && [ ! -L "$c" ] && [ -O "$c" ] || continue
    p=${{c##*-}}; p=${{p%.json}}
    n=0
    while [ "$n" -lt 4 ]; do
        case $p in ''|*[!0-9]*) break ;; esac
        p=$(ps -o ppid= -p "$p" </dev/null | tr -d ' ')
        if [ "$p" = {shell} ]; then printf '%s\n' "$c"; cat "$c"; exit 0; fi
        n=$((n + 1))
    done
done
exit 1
"#,
        dir = crate::ingress::DIR_NAME,
    )
}

/// What a found sidecar ([`sidecar_script`]'s output) says: an endpoint Send
/// goes through, by the composer's own rule ([`crate::ingress::sends`]), even
/// where optional hooks are missing (the app does without what they serve);
/// else `hook_unsupported`, an agent too old for Send through the hook.
pub(crate) fn sidecar_state(output: &[u8]) -> Result<(), Reason> {
    let text = std::str::from_utf8(output).map_err(|_| Reason::HookNotLoaded)?;
    let (path, content) = text.split_once('\n').ok_or(Reason::HookNotLoaded)?;
    if crate::ingress::sends(path, content) {
        Ok(())
    } else {
        Err(Reason::HookUnsupported)
    }
}

/// Wait up to [`HOOK_WAIT`] for the agent back under `plan`'s shell to
/// publish its ingress endpoint ([`sidecar_script`]): none in time, or a
/// host that cannot be asked, is `hook_not_loaded`.
pub(crate) fn hooked(exec: Option<&Exec>, plan: &Plan, hook: &Hook) -> Result<(), Reason> {
    let exec = exec.ok_or(Reason::HookNotLoaded)?;
    let script = sh(&sidecar_script(plan.shell, hook));
    let deadline = Instant::now() + HOOK_WAIT;
    loop {
        if let Ok(output) = exec.run(script.clone(), Duration::from_secs(10), 16 * 1024)
            && output.exit_status == Some(0)
        {
            return sidecar_state(&output.tail);
        }
        if Instant::now() >= deadline {
            return Err(Reason::HookNotLoaded);
        }
        std::thread::sleep(HOOK_POLL);
    }
}

/// Whether the host says `file` is not there; a host that cannot be asked says nothing.
pub(crate) fn missing_file(exec: Option<&Exec>, file: &str, wait: Duration) -> bool {
    exec.is_some_and(|exec| {
        exec.run(sh(&exists_script(file)), wait, 64)
            .is_ok_and(|output| output.exit_status == Some(1))
    })
}

/// The host command printing the argv and environment `/proc` holds for
/// `pid`, NUL-separated as there, after a `@@environ <argv bytes> <env
/// bytes>` line; exit 3 where the host shows no environment for it.
pub(crate) fn environ_script(pid: u64) -> String {
    format!(
        r#"exec 2>/dev/null
p=/proc/{pid}
[ -r "$p/environ" ] || exit 3
c=$(wc -c < "$p/cmdline") && e=$(wc -c < "$p/environ") || exit 1
printf '@@environ %s %s\n' $c $e
exec cat "$p/cmdline" "$p/environ"
"#
    )
}

/// The environment [`environ_script`]'s output shows, as `NAME=value`
/// entries: `Ok(None)` when its argv is not `argv`, so the pid is not the
/// agent planned; `env_unrepeatable` when it is cut short or holds an entry
/// a launcher cannot pass on exactly (not UTF-8, no name).
pub(crate) fn parse_environ(output: &[u8], argv: &[String]) -> Result<Option<Vec<String>>, Reason> {
    const MARK: &[u8] = b"@@environ ";
    let unrepeatable = Reason::EnvUnrepeatable;
    // Text before the marker is the login shell's own (a `.bashrc` banner).
    let at = (0..output.len())
        .find(|&at| output[at..].starts_with(MARK) && (at == 0 || output[at - 1] == b'\n'))
        .ok_or(unrepeatable)?;
    let rest = &output[at + MARK.len()..];
    let end = rest.iter().position(|&b| b == b'\n').ok_or(unrepeatable)?;
    let sizes = std::str::from_utf8(&rest[..end]).map_err(|_| unrepeatable)?;
    let (args, env) = sizes.split_once(' ').ok_or(unrepeatable)?;
    let (args, env): (usize, usize) = (
        args.parse().map_err(|_| unrepeatable)?,
        env.parse().map_err(|_| unrepeatable)?,
    );
    let body = &rest[end + 1..];
    if body.len() != args.checked_add(env).ok_or(unrepeatable)? {
        return Err(unrepeatable);
    }
    let (cmdline, environ) = body.split_at(args);
    let words = |bytes: &[u8]| -> Vec<Vec<u8>> {
        let bytes = bytes.strip_suffix(b"\0").unwrap_or(bytes);
        if bytes.is_empty() {
            return Vec::new();
        }
        bytes.split(|&b| b == 0).map(<[u8]>::to_vec).collect()
    };
    if words(cmdline)
        != argv
            .iter()
            .map(|arg| arg.as_bytes().to_vec())
            .collect::<Vec<_>>()
    {
        return Ok(None);
    }
    words(environ)
        .into_iter()
        .map(|entry| {
            let entry = String::from_utf8(entry).map_err(|_| unrepeatable)?;
            if entry.find('=').is_some_and(|at| at > 0) {
                Ok(entry)
            } else {
                Err(unrepeatable)
            }
        })
        .collect::<Result<_, _>>()
        .map(Some)
}

/// The one-shot launcher: it removes itself, then runs its arguments with
/// exactly `env`, the hook's runtime directory (where it names one) in
/// place of the agent's own, as the managed launch publishes there.
pub(crate) fn launcher(env: &[String], runtime: Option<&str>) -> String {
    const RUNTIME: &str = "XDG_RUNTIME_DIR=";
    let mut words: Vec<String> = env
        .iter()
        .filter(|entry| runtime.is_none() || !entry.starts_with(RUNTIME))
        .map(|entry| shell_quote(entry))
        .collect();
    if let Some(runtime) = runtime {
        words.push(shell_quote(&format!("{RUNTIME}{runtime}")));
    }
    format!(
        "#!/bin/sh\nrm -f -- \"$0\"\nexec env -i -- {} \"$@\"\n",
        words.join(" ")
    )
}

/// The host command writing its stdin to a new private launcher under
/// `~/.herdline-chat/` and printing `@@launcher <path>`.
const WRITE_LAUNCHER: &str = r#"exec 2>/dev/null
umask 077
d="$HOME/.herdline-chat"
mkdir -p "$d" || exit 1
f=$(mktemp "$d/restart-XXXXXX") || exit 1
if cat > "$f" && chmod 700 "$f"; then printf '@@launcher %s\n' "$f"; else rm -f "$f"; exit 1; fi
"#;

/// The path [`WRITE_LAUNCHER`] printed, absolute only.
fn launcher_path(output: &[u8]) -> Option<String> {
    let text = std::str::from_utf8(output).ok()?;
    text.lines()
        .find_map(|line| line.strip_prefix("@@launcher "))
        .filter(|path| path.starts_with('/'))
        .map(str::to_owned)
}

/// Write the launcher that starts `plan`'s agent again with the environment
/// it runs with now, read from the host's `/proc`; `Ok(None)` where the
/// host shows none for the agent, and only its argv is typed again, as
/// before. An environment shown but not kept refuses (`env_unrepeatable`):
/// nothing has been typed yet, so the agent keeps running as it was.
pub(crate) fn launch(
    exec: Option<&Exec>,
    plan: &Plan,
    hook: &Hook,
) -> Result<Option<String>, Reason> {
    let Some(exec) = exec else {
        return Ok(None);
    };
    let unrepeatable = |error: crate::Error| {
        tracing::warn!(%error, "agent environment not kept for a restart");
        Reason::EnvUnrepeatable
    };
    let output = exec
        .run(sh(&environ_script(plan.pid)), LAUNCH_WAIT, ENVIRON_ROOM)
        .map_err(unrepeatable)?;
    match output.exit_status {
        Some(0) => {}
        Some(3) => return Ok(None),
        _ => return Err(Reason::EnvUnrepeatable),
    }
    let Some(env) = parse_environ(&output.tail, &plan.running)? else {
        return Ok(None);
    };
    let env = with_assignments(env, &plan.env);
    let written = exec
        .run_stdin(
            sh(WRITE_LAUNCHER),
            launcher(&env, hook.runtime()).into_bytes(),
            LAUNCH_WAIT,
            4096,
        )
        .map_err(unrepeatable)?;
    if written.exit_status != Some(0) {
        return Err(Reason::EnvUnrepeatable);
    }
    launcher_path(&written.tail)
        .map(Some)
        .ok_or(Reason::EnvUnrepeatable)
}

/// `env` with each of the wrapper's `NAME=value` `assignments` in place of
/// that name's entry, as `env NAME=value agent` gives the agent.
fn with_assignments(mut env: Vec<String>, assignments: &[String]) -> Vec<String> {
    for set in assignments {
        let name = &set[..=set.find('=').unwrap_or_default()];
        env.retain(|entry| !entry.starts_with(name));
        env.push(set.clone());
    }
    env
}

/// The line running `argv` through `launcher`.
fn launched_line(launcher: &str, argv: &[String]) -> String {
    format!("{} {}", quote(launcher), command_line(argv))
}

/// Why a restart was not done, as the app reads it.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Reason {
    NotOmp,
    Busy,
    UnknownCommand,
    LauncherStarted,
    DidNotExit,
    DidNotStart,
    /// Which session file to resume is unknown: the command names none, and
    /// no hook has said which one is open.
    SessionUnknown,
    /// The agent's own input box holds text: the quit command typed after it
    /// would go to the agent as part of that draft, so nothing is typed.
    EditorNotEmpty,
    /// The current hook could not be staged on the host: nothing was typed.
    HookNotStaged,
    /// The agent came back, but its ingress endpoint never did.
    HookNotLoaded,
    /// The agent came back with the hook, but lacks hooks it needs: an agent
    /// too old for it.
    HookUnsupported,
    /// The agent's environment is shown but could not be kept for the
    /// restart: nothing was typed.
    EnvUnrepeatable,
    /// The agent started again and then exited, back at its shell.
    AgentExited,
}

/// The typed reply: `{"outcome":"ok"}` (with `"fresh":true` when the agent
/// came back on a new session, its old one never written) or
/// `{"outcome":"refused","reason":…}`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(tag = "outcome", rename_all = "snake_case")]
pub enum Reply {
    Ok {
        #[serde(skip_serializing_if = "std::ops::Not::not")]
        fresh: bool,
    },
    Refused {
        reason: Reason,
    },
}

impl Reply {
    pub fn json(self) -> String {
        serde_json::to_string(&self).unwrap_or_default()
    }
}

/// What a terminal record must show before the agent is quit.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Plan {
    pub agent: Agent,
    /// The argv to type again, verbatim: the foreground's, or under the
    /// omp-native view switch's shell ([`after_switch`]) the agent's own.
    pub argv: Vec<String>,
    /// The terminal program's (shell's) pid.
    pub shell: u64,
    /// The foreground's pid: the agent, or the `flock` or view switch's
    /// shell wrapping it.
    pub pid: u64,
    /// The argv `pid` runs, as the host's `/proc` must show it.
    pub running: Vec<String>,
    /// The `NAME=value` entries the view switch's `env` adds to the
    /// agent's environment over its shell's own.
    pub env: Vec<String>,
}

impl Plan {
    /// What is typed to make the agent quit back to its shell.
    pub fn quit(&self) -> &'static str {
        match self.agent {
            Agent::Pi => "/quit",
            _ => "/exit",
        }
    }
}

fn argv(record: &Value) -> Option<Vec<String>> {
    let list = record["foreground"]["argv"].as_array()?;
    let argv: Vec<String> = list
        .iter()
        .map(|arg| arg.as_str().map(str::to_owned))
        .collect::<Option<_>>()?;
    (!argv.is_empty()).then_some(argv)
}

/// Where `agent` starts in `argv`: it is `argv[0]`, or a `flock` or the
/// omp-native view switch's shell wraps it.
fn start(argv: &[String], agent: Agent) -> Option<usize> {
    let name = agent.name();
    (base(&argv[0]) == name)
        .then_some(0)
        .or_else(|| after_flock(argv, name))
        .or_else(|| after_switch(argv, name))
}

/// Whether the foreground `argv` runs `agent`, bare or wrapped ([`start`]).
pub fn runs(argv: &[String], agent: Agent) -> bool {
    !argv.is_empty() && start(argv, agent).is_some()
}

/// The precondition rules, in order: the pane's agent is omp or pi
/// (`not_omp`); its status is `idle` or `done` (`busy`); the foreground argv
/// is known, non-empty, and is that agent or a `flock` wrapping it
/// (`unknown_command`); the foreground pid is known and differs from the
/// terminal program's pid, i.e. the agent was started from a shell that
/// outlives it (`launcher_started`). The omp-native view switch's shell
/// ([`after_switch`]) is that terminal program and the agent's parent at
/// once: it execs an interactive shell once the agent exits, so the agent's
/// own argv is typed there, its `env` entries kept by the launcher.
pub fn plan(record: &Value, agent: Agent) -> Result<Plan, Reason> {
    if !matches!(agent, Agent::Omp | Agent::Pi) {
        return Err(Reason::NotOmp);
    }
    if !matches!(record["status"]["state"].as_str(), Some("idle" | "done")) {
        return Err(Reason::Busy);
    }
    let running = argv(record)
        .filter(|argv| start(argv, agent).is_some())
        .ok_or(Reason::UnknownCommand)?;
    let (Some(foreground), Some(shell)) =
        (record["foreground"]["pid"].as_u64(), record["pid"].as_u64())
    else {
        return Err(Reason::UnknownCommand);
    };
    let switched = after_switch(&running, agent.name());
    if foreground == shell && switched.is_none() {
        return Err(Reason::LauncherStarted);
    }
    let (argv, env) = match switched {
        Some(at) => (
            running[at..].to_vec(),
            running[4..at]
                .iter()
                .filter(|arg| assignment(arg))
                .cloned()
                .collect(),
        ),
        None => (running.clone(), Vec::new()),
    };
    Ok(Plan {
        agent,
        argv,
        shell,
        pid: foreground,
        running,
        env,
    })
}

/// Whether the agent's input box, read from the pane's `rows` as drawn, holds
/// a draft the quit command would be typed after. Only a box read as holding
/// text refuses: a box that cannot be read (omp's native surfaces, a pane off
/// the surface) is left to the quit's own wait, as before.
pub fn draft_in(agent: Agent, rows: &[String]) -> bool {
    let editor = match agent {
        Agent::Omp => crate::composer::omp_editor(rows),
        Agent::Pi => crate::composer::pi_editor(rows),
        _ => return false,
    };
    editor == Ok(crate::composer::Editor::Draft)
}

/// The terminal is live and its foreground is the program shell again, no
/// longer running the agent (the view switch's shell is the agent's parent
/// under the same pid until it execs a shell).
pub fn at_shell(record: &Value, plan: &Plan) -> bool {
    record["state"].as_str() == Some("live")
        && record["pid"].as_u64() == Some(plan.shell)
        && record["foreground"]["pid"].as_u64() == Some(plan.shell)
        && argv(record).is_none_or(|argv| start(&argv, plan.agent).is_none())
}

/// The terminal is live and its foreground is the agent again, started from
/// the same shell.
pub fn agent_running(record: &Value, plan: &Plan) -> bool {
    record["state"].as_str() == Some("live")
        && record["pid"].as_u64() == Some(plan.shell)
        && record["foreground"]["pid"]
            .as_u64()
            .is_some_and(|pid| pid != plan.shell)
        && argv(record).is_some_and(|argv| start(&argv, plan.agent).is_some())
}

/// The flags that name the session file an agent resumes.
fn session_flags(agent: Agent) -> &'static [&'static str] {
    match agent {
        Agent::Pi => &["--session"],
        _ => &["--resume", "--session"],
    }
}

/// The session file `argv` itself names, if any.
fn named_file(agent: Agent, argv: &[String]) -> Option<&str> {
    argv.iter().enumerate().find_map(|(at, arg)| {
        session_flags(agent).iter().find_map(|flag| {
            arg.strip_prefix(flag)
                .and_then(|rest| rest.strip_prefix('='))
                .or_else(|| {
                    (arg == flag)
                        .then(|| argv.get(at + 1).map(String::as_str))
                        .flatten()
                })
        })
    })
}

/// Whether `argv` already says which session file it resumes, so a restart
/// needs no other source for it.
pub fn names_session(agent: Agent, argv: &[String]) -> bool {
    named_file(agent, argv).is_some()
}

/// The agent a terminal record's foreground runs (omp or pi, bare or under a
/// `flock`), for a pane whose hook has not claimed it yet.
pub fn agent_in(record: &Value) -> Option<Agent> {
    let argv = argv(record)?;
    [Agent::Omp, Agent::Pi]
        .into_iter()
        .find(|agent| start(&argv, *agent).is_some())
}

/// `argv` resuming `current`, the session file the agent has open now: an
/// agent that rolled into a child session (compaction into a new file) would
/// otherwise come back on the parent, and one started bare or with `-c` on
/// whichever session it picks. Every exact mention of the resumed file moves,
/// so a `flock` around it locks the file resumed. An argv naming no file
/// loses its `-c`/`--continue` (and pi's bare `--resume` picker) and gets
/// the agent's own flag for `current` right after the agent: omp
/// `--resume=<file>`, pi `--session <file>`. An argv already naming
/// `current`, or no absolute file to move to, is kept as is.
pub fn follow(agent: Agent, argv: &[String], current: &str) -> Vec<String> {
    if !current.starts_with('/') {
        return argv.to_vec();
    }
    let flags = session_flags(agent);
    let named = named_file(agent, argv);
    if let Some(old) = named {
        if old == current {
            return argv.to_vec();
        }
        return argv
            .iter()
            .map(|arg| {
                if arg == old {
                    return current.to_owned();
                }
                flags
                    .iter()
                    .find(|flag| {
                        arg.strip_prefix(*flag)
                            .and_then(|rest| rest.strip_prefix('='))
                            == Some(old)
                    })
                    .map_or_else(|| arg.clone(), |flag| format!("{flag}={current}"))
            })
            .collect();
    }
    let Some(at) = start(argv, agent) else {
        return argv.to_vec();
    };
    let (head, tail) = argv.split_at(at + 1);
    let resume = match agent {
        Agent::Pi => vec!["--session".to_owned(), current.to_owned()],
        _ => vec![format!("--resume={current}")],
    };
    // pi sets its process title, which blanks the rest of its argv.
    let drops = |arg: &String| {
        matches!(arg.as_str(), "-c" | "--continue")
            || (agent == Agent::Pi && (arg.is_empty() || matches!(arg.as_str(), "-r" | "--resume")))
    };
    head.iter()
        .cloned()
        .chain(resume)
        .chain(tail.iter().filter(|arg| !drops(arg)).cloned())
        .collect()
}

/// The host command that exits 1 when `file` is not on disk.
pub fn exists_script(file: &str) -> String {
    format!("exec 2>/dev/null; test -e {}\n", shell_quote(file))
}

/// The argv a restart types, and whether it starts a new session: `argv`
/// resuming `current` ([`follow`]); but where `missing` says the file that
/// would resume was never written (an agent writes its session file with the
/// first message, so a session nothing was said in has none, and resuming it
/// fails), the same command starting a new session: without the flag naming
/// that file, nor `-c`/`--continue`.
pub fn relaunch(
    agent: Agent,
    argv: &[String],
    current: &str,
    missing: impl Fn(&str) -> bool,
) -> (Vec<String>, bool) {
    let resumed = follow(agent, argv, current);
    if !named_file(agent, &resumed).is_some_and(missing) {
        return (resumed, false);
    }
    let flags = session_flags(agent);
    let mut fresh = Vec::with_capacity(resumed.len());
    let mut value = false;
    for arg in resumed {
        if std::mem::take(&mut value) {
            continue;
        }
        if flags.contains(&arg.as_str()) {
            value = true;
            continue;
        }
        let names = flags.iter().any(|flag| {
            arg.strip_prefix(flag)
                .is_some_and(|rest| rest.starts_with('='))
        });
        if !names && !matches!(arg.as_str(), "-c" | "--continue") {
            fresh.push(arg);
        }
    }
    (fresh, true)
}

/// `argv` as one POSIX shell command line: plain words stay bare, anything
/// else is single-quoted with `'` written as `'\''`.
pub fn command_line(argv: &[String]) -> String {
    argv.iter()
        .map(|arg| quote(arg))
        .collect::<Vec<_>>()
        .join(" ")
}

fn quote(arg: &str) -> String {
    let plain = |c: char| c.is_ascii_alphanumeric() || "_-./=:,@%+".contains(c);
    if !arg.is_empty() && arg.chars().all(plain) {
        return arg.to_owned();
    }
    format!("'{}'", arg.replace('\'', r"'\''"))
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;
    use serde_json::json;

    fn record(state: &str, pid: u64, foreground: u64, argv: &[&str]) -> Value {
        json!({"state": "live", "pid": pid, "status": {"state": state},
               "foreground": {"pid": foreground, "argv": argv}})
    }

    #[test]
    fn a_draft_in_the_box_refuses_the_quit_and_an_empty_or_unread_box_does_not() {
        use crate::composer::tests::{EMPTY, ONE_LINE, rows};
        assert!(draft_in(Agent::Omp, &rows(ONE_LINE)));
        assert!(!draft_in(Agent::Omp, &rows(EMPTY)));
        // omp's native surfaces draw no box: nothing to read, nothing refused.
        assert!(!draft_in(Agent::Omp, &rows("omp\nv18.18.8\nhello mock")));
        assert!(!draft_in(Agent::Claude, &rows(ONE_LINE)));
    }

    #[test]
    fn plan_accepts_plain_and_flock_omp() {
        let flock = [
            "/usr/bin/flock",
            "-n",
            "/s/a.jsonl",
            "omp",
            "--resume=/s/a.jsonl",
        ];
        for (state, argv) in [("idle", &flock[..]), ("done", &["omp", "-c"][..])] {
            let plan = plan(&record(state, 10, 20, argv), Agent::Omp).unwrap();
            assert_eq!(plan.shell, 10);
            assert_eq!(plan.argv, argv);
        }
        assert!(
            plan(
                &record("idle", 10, 20, &["/home/u/.bun/bin/omp"]),
                Agent::Omp
            )
            .is_ok()
        );
    }

    #[test]
    fn plan_refuses_in_rule_order() {
        let ok = record("idle", 10, 20, &["omp"]);
        assert_eq!(plan(&ok, Agent::Claude), Err(Reason::NotOmp));
        for state in ["working", "blocked", "unknown"] {
            assert_eq!(
                plan(&record(state, 10, 20, &["omp"]), Agent::Omp),
                Err(Reason::Busy)
            );
        }
        let mut none = ok.clone();
        none["status"] = Value::Null;
        assert_eq!(plan(&none, Agent::Omp), Err(Reason::Busy));
        for argv in [&["vim"][..], &["flock", "f", "vim"], &["bun", "omp"], &[]] {
            assert_eq!(
                plan(&record("idle", 10, 20, argv), Agent::Omp),
                Err(Reason::UnknownCommand)
            );
        }
        let mut nothing = ok.clone();
        nothing["foreground"] = json!({"pid": 20});
        assert_eq!(plan(&nothing, Agent::Omp), Err(Reason::UnknownCommand));
        let mut nopid = ok.clone();
        nopid["foreground"]["pid"] = Value::Null;
        assert_eq!(plan(&nopid, Agent::Omp), Err(Reason::UnknownCommand));
        assert_eq!(
            plan(&record("idle", 10, 10, &["omp"]), Agent::Omp),
            Err(Reason::LauncherStarted)
        );
    }

    /// The omp-native view switch's foreground as herdr-core reported it on
    /// a real host (paths anonymised): the shell is the terminal's program
    /// and omp's parent, under one pid.
    const SWITCHED: [&str; 9] = [
        "sh",
        "-c",
        r#""$@"; exec "${SHELL:-sh}" -i"#,
        "sh",
        "env",
        "HOME=/home/u",
        "/home/u/.bun/bin/omp",
        "--resume",
        "/s/a.jsonl",
    ];

    #[test]
    fn the_view_switch_shell_is_restarted_into_the_shell_it_becomes() {
        let running = record("done", 10, 10, &SWITCHED);
        assert_eq!(agent_in(&running), Some(Agent::Omp));
        let p = plan(&running, Agent::Omp).unwrap();
        assert_eq!(p.argv, ["/home/u/.bun/bin/omp", "--resume", "/s/a.jsonl"]);
        assert_eq!((p.shell, p.pid), (10, 10));
        assert_eq!(p.running, SWITCHED);
        assert_eq!(p.env, ["HOME=/home/u"]);
        // Still the switch's shell running omp under that pid: not back at a shell yet.
        assert!(!at_shell(&running, &p));
        // Once omp exits the switch execs an interactive shell in the same process.
        assert!(at_shell(&record("idle", 10, 10, &["/bin/zsh", "-i"]), &p));
        assert!(agent_running(
            &record("idle", 10, 31, &["/home/u/.bun/bin/omp"]),
            &p
        ));
        // The agent's own argv is typed into that shell, resuming the file open now.
        let fake = Fake::new(true, Ok(()));
        assert_eq!(drive(&fake, &p, None), r#"{"outcome":"ok"}"#);
        assert_eq!(
            fake.typed.borrow()[1],
            "XDG_RUNTIME_DIR='/run/x' /home/u/.bun/bin/omp -e /c/core.ts -e /c/ingress.ts --resume /s/b.jsonl"
        );
        // Any other shell line under its own pid is still a shell that started the agent.
        assert_eq!(
            plan(
                &record("idle", 10, 10, &["sh", "-c", "omp", "sh", "omp"]),
                Agent::Omp
            ),
            Err(Reason::UnknownCommand)
        );
    }

    #[test]
    fn the_view_switch_env_entries_override_the_shells_own() {
        let env = ["HOME=/root", "A=1", "HOMER=x"].map(str::to_owned).to_vec();
        assert_eq!(
            with_assignments(env, &["HOME=/home/u".to_owned(), "B=2".to_owned()]),
            ["A=1", "HOMER=x", "HOME=/home/u", "B=2"]
        );
    }

    #[test]
    fn progress_is_read_from_the_foreground() {
        let p = plan(&record("idle", 10, 20, &["omp"]), Agent::Omp).unwrap();
        assert!(!at_shell(&record("idle", 10, 20, &["omp"]), &p));
        assert!(at_shell(&record("idle", 10, 10, &["-zsh"]), &p));
        assert!(!agent_running(&record("idle", 10, 10, &["-zsh"]), &p));
        assert!(agent_running(&record("idle", 10, 31, &["omp", "-c"]), &p));
        // Another program in the shell is not the agent; neither is another terminal program.
        assert!(!agent_running(&record("idle", 10, 31, &["vim"]), &p));
        assert!(!agent_running(&record("idle", 11, 31, &["omp"]), &p));
        let mut dead = record("idle", 10, 10, &["-zsh"]);
        dead["state"] = json!("finished");
        assert!(!at_shell(&dead, &p));
    }

    #[test]
    fn quoting_round_trips_through_posix_rules() {
        let argv: Vec<String> = [
            "flock",
            "-n",
            "/s/my file.jsonl",
            "omp",
            "it's",
            "",
            "a$b;c",
            "--x=y z",
        ]
        .map(String::from)
        .to_vec();
        assert_eq!(
            command_line(&argv),
            r#"flock -n '/s/my file.jsonl' omp 'it'\''s' '' 'a$b;c' '--x=y z'"#
        );
        assert_eq!(
            command_line(&["omp".into(), "--resume=/a/b.jsonl".into()]),
            "omp --resume=/a/b.jsonl"
        );
    }

    #[test]
    fn a_restart_resumes_the_session_open_now() {
        let v = |argv: &[&str]| argv.iter().map(|a| (*a).to_owned()).collect::<Vec<_>>();
        let omp = |argv: &[&str], current| follow(Agent::Omp, &v(argv), current);
        assert_eq!(
            omp(
                &["flock", "-n", "/s/a.jsonl", "omp", "--resume=/s/a.jsonl"],
                "/s/b.jsonl"
            ),
            v(&["flock", "-n", "/s/b.jsonl", "omp", "--resume=/s/b.jsonl"])
        );
        assert_eq!(
            omp(&["omp", "--session", "/s/a.jsonl"], "/s/b.jsonl"),
            v(&["omp", "--session", "/s/b.jsonl"])
        );
        // Already current, or no absolute file to move to: verbatim.
        assert_eq!(
            omp(&["omp", "--resume=/s/b.jsonl"], "/s/b.jsonl"),
            v(&["omp", "--resume=/s/b.jsonl"])
        );
        assert_eq!(
            omp(&["omp", "--resume=/s/a.jsonl"], "sid"),
            v(&["omp", "--resume=/s/a.jsonl"])
        );
        assert_eq!(omp(&["omp", "-c"], "sid"), v(&["omp", "-c"]));
        // Naming no file: the session open now is named, `-c` goes.
        assert_eq!(
            omp(&["omp"], "/s/b.jsonl"),
            v(&["omp", "--resume=/s/b.jsonl"])
        );
        assert_eq!(
            omp(&["omp", "-c", "--model", "x"], "/s/b.jsonl"),
            v(&["omp", "--resume=/s/b.jsonl", "--model", "x"])
        );
        assert_eq!(
            omp(&["flock", "-n", "/l", "omp", "--continue"], "/s/b.jsonl"),
            v(&["flock", "-n", "/l", "omp", "--resume=/s/b.jsonl"])
        );
    }

    #[test]
    fn a_session_never_written_restarts_as_a_new_one() {
        let v = |argv: &[&str]| argv.iter().map(|a| (*a).to_owned()).collect::<Vec<_>>();
        let gone = |file: &str| file == "/s/b.jsonl";
        assert_eq!(
            relaunch(Agent::Omp, &v(&["omp", "--model", "x"]), "/s/b.jsonl", gone),
            (v(&["omp", "--model", "x"]), true)
        );
        assert_eq!(
            relaunch(
                Agent::Omp,
                &v(&["omp", "-c", "--resume", "/s/a.jsonl"]),
                "/s/b.jsonl",
                gone
            ),
            (v(&["omp"]), true)
        );
        assert_eq!(
            relaunch(
                Agent::Pi,
                &v(&["pi", "--session", "/s/a.jsonl", "-m", "x"]),
                "/s/b.jsonl",
                gone
            ),
            (v(&["pi", "-m", "x"]), true)
        );
        // A file on disk is resumed, as before.
        assert_eq!(
            relaunch(Agent::Omp, &v(&["omp"]), "/s/c.jsonl", gone),
            (v(&["omp", "--resume=/s/c.jsonl"]), false)
        );
    }

    #[test]
    fn pi_resumes_by_session_and_never_the_picker() {
        let v = |argv: &[&str]| argv.iter().map(|a| (*a).to_owned()).collect::<Vec<_>>();
        let pi = |argv: &[&str], current| follow(Agent::Pi, &v(argv), current);
        assert_eq!(
            pi(&["pi"], "/s/b.jsonl"),
            v(&["pi", "--session", "/s/b.jsonl"])
        );
        // Blanked arguments (pi's process title) and the picker are dropped.
        assert_eq!(
            pi(
                &["pi", "", "", "--resume", "-r", "-c", "--model", "m"],
                "/s/b.jsonl"
            ),
            v(&["pi", "--session", "/s/b.jsonl", "--model", "m"])
        );
        assert_eq!(
            pi(&["pi", "--session", "/s/a.jsonl"], "/s/b.jsonl"),
            v(&["pi", "--session", "/s/b.jsonl"])
        );
        assert_eq!(
            pi(&["flock", "-n", "/l", "pi"], "/s/b.jsonl"),
            v(&["flock", "-n", "/l", "pi", "--session", "/s/b.jsonl"])
        );
    }

    #[test]
    fn pi_is_restarted_with_its_own_quit_and_name() {
        let pi = plan(&record("idle", 10, 20, &["pi"]), Agent::Pi).unwrap();
        assert_eq!(pi.quit(), "/quit");
        assert!(
            plan(
                &record("idle", 10, 20, &["flock", "-n", "f", "pi"]),
                Agent::Pi
            )
            .is_ok()
        );
        // The agent in the pane and the program in the foreground must agree.
        assert_eq!(
            plan(&record("idle", 10, 20, &["omp"]), Agent::Pi),
            Err(Reason::UnknownCommand)
        );
        assert!(!agent_running(&record("idle", 10, 31, &["omp"]), &pi));
        assert!(agent_running(&record("idle", 10, 31, &["pi"]), &pi));
        assert_eq!(
            plan(&record("idle", 10, 20, &["omp"]), Agent::Omp)
                .unwrap()
                .quit(),
            "/exit"
        );
    }

    #[test]
    fn an_unclaimed_pane_names_its_session_from_the_command() {
        let v = |argv: &[&str]| argv.iter().map(|a| (*a).to_owned()).collect::<Vec<_>>();
        assert!(names_session(
            Agent::Omp,
            &v(&["flock", "-n", "f", "omp", "--resume=/s/a.jsonl"])
        ));
        assert!(names_session(
            Agent::Pi,
            &v(&["pi", "--session", "/s/a.jsonl"])
        ));
        assert!(!names_session(Agent::Pi, &v(&["pi", "--resume"])));
        assert!(!names_session(Agent::Omp, &v(&["omp"])));
        assert_eq!(
            agent_in(&record("idle", 1, 2, &["flock", "-n", "f", "pi"])),
            Some(Agent::Pi)
        );
        assert_eq!(agent_in(&record("idle", 1, 2, &["omp"])), Some(Agent::Omp));
        assert_eq!(agent_in(&record("idle", 1, 2, &["zsh"])), None);
    }

    #[test]
    fn replies_have_the_wire_shape() {
        assert_eq!(Reply::Ok { fresh: false }.json(), r#"{"outcome":"ok"}"#);
        assert_eq!(
            Reply::Ok { fresh: true }.json(),
            r#"{"outcome":"ok","fresh":true}"#
        );
        assert_eq!(
            Reply::Refused {
                reason: Reason::DidNotExit
            }
            .json(),
            r#"{"outcome":"refused","reason":"did_not_exit"}"#
        );
    }

    fn hook() -> Hook {
        Hook::from_spec(&json!({"exe": "/b/omp", "entry": "/c/core.ts",
            "ingress": "/c/ingress.ts", "runtime": "/run/x"}))
        .unwrap()
    }

    /// A host that stages (or not), quits and comes back at once, and whose
    /// agent publishes its endpoint (or not): what [`drive`] typed, in order.
    struct Fake {
        staged: bool,
        hooked: Result<(), Reason>,
        /// What [`Steps::launcher`] answers.
        launcher: Result<Option<String>, Reason>,
        /// What [`Steps::prepare`] answers.
        prepared: Result<String, Reason>,
        /// The agent is back at its shell once its endpoint was looked for.
        exited: bool,
        asked_hook: std::cell::Cell<bool>,
        typed: std::cell::RefCell<Vec<String>>,
        discarded: std::cell::RefCell<Vec<String>>,
    }

    impl Fake {
        fn new(staged: bool, hooked: Result<(), Reason>) -> Self {
            Self {
                staged,
                hooked,
                launcher: Ok(None),
                prepared: Ok("/s/b.jsonl".to_owned()),
                exited: false,
                asked_hook: Default::default(),
                typed: Default::default(),
                discarded: Default::default(),
            }
        }
    }

    impl Steps for Fake {
        fn exec(&self) -> Option<Exec> {
            None
        }
        fn stage(&self) -> Result<Hook, Reason> {
            if self.staged {
                Ok(hook())
            } else {
                Err(Reason::HookNotStaged)
            }
        }
        fn prepare(&self, _plan: &Plan) -> Result<String, Reason> {
            self.prepared.clone()
        }
        fn type_line(&self, line: &str, _again: bool) -> bool {
            self.typed.borrow_mut().push(line.to_owned());
            true
        }
        fn reached(&self, _plan: &Plan, shell: bool, _wait: Duration) -> bool {
            !self.asked_hook.get() || shell == self.exited
        }
        fn missing_file(&self, _file: &str) -> bool {
            false
        }
        fn hooked(&self, _plan: &Plan, _hook: &Hook) -> Result<(), Reason> {
            self.asked_hook.set(true);
            self.hooked
        }
        fn launcher(&self, _plan: &Plan, _hook: &Hook) -> Result<Option<String>, Reason> {
            self.launcher.clone()
        }
        fn discard(&self, launcher: &str) {
            self.discarded.borrow_mut().push(launcher.to_owned());
        }
    }

    #[test]
    fn the_agent_comes_back_through_its_launcher_with_its_environment() {
        let plan = plan(
            &record("idle", 10, 20, &["omp", "--model", "m"]),
            Agent::Omp,
        )
        .unwrap();
        let mut fake = Fake::new(true, Ok(()));
        fake.launcher = Ok(Some("/h/.herdline-chat/restart-Ab1".to_owned()));
        assert_eq!(drive(&fake, &plan, None), r#"{"outcome":"ok"}"#);
        // The launcher carries the runtime directory with the rest of the environment.
        assert_eq!(
            *fake.typed.borrow(),
            [
                "/exit",
                "/h/.herdline-chat/restart-Ab1 omp --resume=/s/b.jsonl -e /c/core.ts -e /c/ingress.ts --model m"
            ]
        );
        // It removed itself by running: nothing left to discard.
        assert!(fake.discarded.borrow().is_empty());
        // An environment that cannot be kept refuses before anything is typed.
        let mut fake = Fake::new(true, Ok(()));
        fake.launcher = Err(Reason::EnvUnrepeatable);
        assert_eq!(
            drive(&fake, &plan, None),
            r#"{"outcome":"refused","reason":"env_unrepeatable"}"#
        );
        assert!(fake.typed.borrow().is_empty());
    }

    #[test]
    fn an_agent_gone_again_after_the_restart_says_it_exited() {
        let plan = plan(&record("idle", 10, 20, &["omp"]), Agent::Omp).unwrap();
        let mut fake = Fake::new(true, Err(Reason::HookNotLoaded));
        fake.exited = true;
        assert_eq!(
            drive(&fake, &plan, None),
            r#"{"outcome":"refused","reason":"agent_exited"}"#
        );
    }

    #[test]
    fn the_environment_read_from_proc_is_replayed_exactly_by_the_launcher() {
        use std::os::unix::fs::PermissionsExt;
        let env = [
            ("A", "1"),
            ("QUOTED", "it's a $b; c"),
            ("XDG_RUNTIME_DIR", "/run/old"),
            ("EMPTY", ""),
        ];
        let mut agent = std::process::Command::new("sleep")
            .arg("30")
            .env_clear()
            .envs(env)
            .spawn()
            .unwrap();
        let read = std::process::Command::new("/bin/sh")
            .arg("-c")
            .arg(environ_script(u64::from(agent.id())))
            .output()
            .unwrap();
        agent.kill().unwrap();
        let _ = agent.wait();
        assert_eq!(read.status.code(), Some(0));
        let argv = ["sleep".to_owned(), "30".to_owned()];
        let mut found = parse_environ(&read.stdout, &argv).unwrap().unwrap();
        found.sort();
        let mut want: Vec<String> = env.iter().map(|(k, v)| format!("{k}={v}")).collect();
        want.sort();
        assert_eq!(found, want);
        // Another process's argv: not the agent planned, nothing replayed.
        assert_eq!(parse_environ(&read.stdout, &["omp".to_owned()]), Ok(None));

        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("restart-x");
        std::fs::write(&path, launcher(&found, Some("/run/hook"))).unwrap();
        std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o700)).unwrap();
        // Started from a shell whose own environment differs: the agent gets exactly the old one.
        let ran = std::process::Command::new(&path)
            .args(["/bin/sh", "-c", "env"])
            .env("SHELL_ONLY", "x")
            .env("A", "changed")
            .output()
            .unwrap();
        assert!(!path.exists(), "the launcher removes itself");
        let mut shown: Vec<String> = String::from_utf8(ran.stdout)
            .unwrap()
            .lines()
            .filter(|line| {
                !line.starts_with("PWD=") && !line.starts_with("SHLVL=") && !line.starts_with("_=")
            })
            .map(str::to_owned)
            .collect();
        shown.sort();
        assert_eq!(
            shown,
            [
                "A=1",
                "EMPTY=",
                "QUOTED=it's a $b; c",
                "XDG_RUNTIME_DIR=/run/hook"
            ]
        );
    }

    #[test]
    fn an_environment_cut_short_or_not_text_is_not_replayed() {
        let argv = ["omp".to_owned()];
        let output = |body: &[u8], args: usize, env: usize| {
            let mut out = format!("Welcome!\n@@environ {args} {env}\n").into_bytes();
            out.extend_from_slice(body);
            out
        };
        let good = b"omp\0A=1\0";
        assert_eq!(
            parse_environ(&output(good, 4, 4), &argv),
            Ok(Some(vec!["A=1".to_owned()]))
        );
        assert_eq!(
            parse_environ(&output(&good[..6], 4, 4), &argv),
            Err(Reason::EnvUnrepeatable)
        );
        assert_eq!(
            parse_environ(&good[..], &argv),
            Err(Reason::EnvUnrepeatable)
        );
        assert_eq!(
            parse_environ(&output(b"omp\0A=\xff\0", 4, 4), &argv),
            Err(Reason::EnvUnrepeatable)
        );
        assert_eq!(
            parse_environ(&output(b"omp\0=x\0", 4, 3), &argv),
            Err(Reason::EnvUnrepeatable)
        );
    }

    #[test]
    fn a_restart_stages_the_hook_first_and_comes_back_loading_it() {
        let plan = plan(
            &record("idle", 10, 20, &["omp", "--model", "m"]),
            Agent::Omp,
        )
        .unwrap();
        let fake = Fake::new(true, Ok(()));
        assert_eq!(drive(&fake, &plan, None), r#"{"outcome":"ok"}"#);
        assert_eq!(
            *fake.typed.borrow(),
            [
                "/exit",
                "XDG_RUNTIME_DIR='/run/x' omp --resume=/s/b.jsonl -e /c/core.ts -e /c/ingress.ts --model m"
            ]
        );
        // Not staged: nothing is typed, the agent keeps running.
        let fake = Fake::new(false, Ok(()));
        assert_eq!(
            drive(&fake, &plan, None),
            r#"{"outcome":"refused","reason":"hook_not_staged"}"#
        );
        assert!(fake.typed.borrow().is_empty());
    }

    /// No source says which session the agent has open: nothing is typed,
    /// not even the quit, and no launcher is left behind.
    #[test]
    fn a_restart_unclear_which_session_types_nothing() {
        let plan = plan(&record("idle", 10, 20, &["omp"]), Agent::Omp).unwrap();
        let mut fake = Fake::new(true, Ok(()));
        fake.prepared = Err(Reason::SessionUnknown);
        fake.launcher = Ok(Some("/h/.herdline-chat/restart-Ab1".to_owned()));
        assert_eq!(
            drive(&fake, &plan, None),
            r#"{"outcome":"refused","reason":"session_unknown"}"#
        );
        assert!(fake.typed.borrow().is_empty());
        assert!(fake.discarded.borrow().is_empty());
    }

    #[test]
    fn an_agent_back_without_its_endpoint_is_no_success() {
        let plan = plan(&record("idle", 10, 20, &["omp"]), Agent::Omp).unwrap();
        for (hooked, reason) in [
            (Reason::HookNotLoaded, "hook_not_loaded"),
            (Reason::HookUnsupported, "hook_unsupported"),
        ] {
            let fake = Fake::new(true, Err(hooked));
            let said: Value = serde_json::from_str(&drive(&fake, &plan, None)).unwrap();
            assert_eq!(said["reason"], reason);
            assert_eq!(fake.typed.borrow().len(), 2);
        }
    }

    #[test]
    fn a_restart_keeps_the_command_line_and_loads_the_staged_hook() {
        let v = |argv: &[&str]| argv.iter().map(|a| (*a).to_owned()).collect::<Vec<_>>();
        let old = v(&[
            "/h/.bun/bin/omp",
            "-e",
            "/h/.herdline-chat/aa/herdline-core.ts",
            "-e",
            "/h/.herdline-chat/aa/herdline-ingress.ts",
            "--resume=/s/x.jsonl",
        ]);
        assert_eq!(
            hook().argv(Agent::Omp, &old),
            v(&[
                "/h/.bun/bin/omp",
                "-e",
                "/c/core.ts",
                "-e",
                "/c/ingress.ts",
                "--resume=/s/x.jsonl"
            ])
        );
        // A bare omp comes back with Chat; the user's own extensions stay.
        assert_eq!(
            hook().argv(
                Agent::Omp,
                &v(&["omp", "-e", "/mine/ext.ts", "--model", "m"])
            ),
            v(&[
                "omp",
                "-e",
                "/c/core.ts",
                "-e",
                "/c/ingress.ts",
                "-e",
                "/mine/ext.ts",
                "--model",
                "m"
            ])
        );
        // Under a flock the hook goes to the agent, not to flock.
        assert_eq!(
            hook().argv(Agent::Pi, &v(&["flock", "-n", "/l", "pi", "-c"])),
            v(&[
                "flock",
                "-n",
                "/l",
                "pi",
                "-e",
                "/c/core.ts",
                "-e",
                "/c/ingress.ts",
                "-c"
            ])
        );
        // Any older Herdline hook goes, wherever it was loaded from and
        // however the flag was spelled; another extension in the same
        // folder (a QA mock) stays.
        assert_eq!(
            hook().argv(
                Agent::Omp,
                &v(&[
                    "omp",
                    "-e",
                    "/q/.herdline-qa-ingress/real/qamock.ts",
                    "-e",
                    "/q/.herdline-qa-ingress/real/herdline-core.ts",
                    "--extension=/old/checkout/herdline-ingress.ts",
                    "--hook",
                    "/h/.omp/agent/extensions/herdline-chat",
                    "--extension",
                    "/h/.omp/agent/extensions/herdline-chat/herdline-core.ts",
                    "-e",
                    "/h/.herdline-chat/bb/live-reply.ts",
                ])
            ),
            v(&[
                "omp",
                "-e",
                "/c/core.ts",
                "-e",
                "/c/ingress.ts",
                "-e",
                "/q/.herdline-qa-ingress/real/qamock.ts",
            ])
        );
        assert_eq!(
            hook().line(&v(&["omp", "-c"])),
            "XDG_RUNTIME_DIR='/run/x' omp -c"
        );
    }

    #[test]
    fn the_endpoint_found_is_the_one_an_agent_under_the_shell_published() {
        use std::os::unix::fs::PermissionsExt;
        let runtime = tempfile::tempdir().unwrap();
        let dir = runtime.path().join(crate::ingress::DIR_NAME);
        std::fs::create_dir(&dir).unwrap();
        // The agent: a child of this test process, standing in for the pane's shell.
        let mut agent = std::process::Command::new("sleep")
            .arg("30")
            .spawn()
            .unwrap();
        let sidecar = dir.join(format!("sid-{}.json", agent.id()));
        let content = json!({"v": 1, "sessionId": "sid", "sessionFile": "/s/a.jsonl",
            "pid": agent.id(), "nonce": NONCE});
        std::fs::write(&sidecar, content.to_string()).unwrap();
        std::fs::set_permissions(&sidecar, std::fs::Permissions::from_mode(0o600)).unwrap();
        let hook = Hook::from_spec(&json!({"entry": "/c/core.ts", "ingress": "/c/ingress.ts",
            "runtime": runtime.path().to_str().unwrap()}))
        .unwrap();
        let run = |shell: u64| {
            std::process::Command::new("/bin/sh")
                .arg("-c")
                .arg(sidecar_script(shell, &hook))
                .output()
                .unwrap()
        };
        let found = run(u64::from(std::process::id()));
        // Another pane's agent is not this one's.
        let elsewhere = run(4_000_000_000);
        agent.kill().unwrap();
        let _ = agent.wait();
        assert_eq!(found.status.code(), Some(0));
        assert_eq!(sidecar_state(&found.stdout), Ok(()));
        assert_eq!(elsewhere.status.code(), Some(1));
    }

    const NONCE: &str = "0123456789abcdef0123";

    /// `sidecar_script`'s output for a sidecar `extra` adds to.
    fn found(extra: Value) -> Vec<u8> {
        let mut content = json!({"v": 1, "sessionId": "sid", "sessionFile": "/s/a.jsonl",
            "pid": 42, "nonce": NONCE});
        content
            .as_object_mut()
            .unwrap()
            .extend(extra.as_object().unwrap().clone());
        format!("/run/x/herdline-ingress/sid-42.json\n{content}").into_bytes()
    }

    #[test]
    fn an_endpoint_send_goes_through_is_a_success_whatever_optional_hooks_it_lacks() {
        assert_eq!(sidecar_state(&found(json!({}))), Ok(()));
        // A stock OMP without the queue and dialog hooks still takes a basic send.
        let optional = json!([
            "getQueuedMessages",
            "withdrawQueuedMessage",
            "hasOpenDialog",
            "getOpenDialogs",
            "submitDialog"
        ]);
        assert_eq!(
            sidecar_state(&found(
                json!({"unsupported": optional, "caps": ["send_basic"]})
            )),
            Ok(())
        );
        // Missing hooks and no basic send: nothing goes through it.
        assert_eq!(
            sidecar_state(&found(json!({"unsupported": optional}))),
            Err(Reason::HookUnsupported)
        );
        assert_eq!(
            sidecar_state(&found(json!({"unsupported": optional, "caps": ["other"]}))),
            Err(Reason::HookUnsupported)
        );
        assert_eq!(sidecar_state(b"no sidecar"), Err(Reason::HookNotLoaded));
    }
}
