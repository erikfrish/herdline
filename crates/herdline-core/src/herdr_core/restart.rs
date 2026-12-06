//! Restarting an OMP or Pi that runs an older Herdline hook in place: they
//! load their extensions once, so the session quits (`/exit`, `/quit`) back
//! to the shell it was started from and is typed again with its original
//! command line, resuming the session file open now. This file holds the
//! decisions, all pure, and the one order every backend takes them in
//! ([`drive`]); each backend only says how its host types a line and shows
//! the pane ([`Steps`]).

use super::identity::{after_flock, base};
use crate::agent::Agent;
use crate::ssh::Exec;
use crate::util::sh;
use herdr_client::shell_quote;
use serde::Serialize;
use serde_json::Value;
use std::time::Duration;

/// How long a restart waits for the agent to quit, and then to be back.
pub(crate) const EXIT_WAIT: Duration = Duration::from_secs(10);
pub(crate) const START_WAIT: Duration = Duration::from_secs(20);

/// What a backend does for [`drive`], over its own host.
pub(crate) trait Steps {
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
    /// The argv to type again, from the one the agent was started with.
    fn argv(&self, argv: &[String]) -> Vec<String> {
        argv.to_vec()
    }
    /// The line that types `argv`.
    fn line(&self, argv: &[String]) -> String {
        command_line(argv)
    }
    /// The shell is back; called before its line is typed.
    fn at_shell(&self) {}
    /// The command line was typed, whether or not the agent came back.
    fn relaunched(&self) {}
}

/// Restart by `plan`: refused while the agent's box holds a draft (`rows`,
/// the pane as the phone draws it; the quit command typed after a draft
/// would be part of it), else quit, wait for the shell, type the command
/// line again, wait for the agent. The JSON [`Reply`].
pub(crate) fn drive(steps: &impl Steps, plan: &Plan, rows: Option<&[String]>) -> String {
    let refused = |reason| Reply::Refused { reason }.json();
    if rows.is_some_and(|rows| draft_in(plan.agent, rows)) {
        return refused(Reason::EditorNotEmpty);
    }
    let current = match steps.prepare(plan) {
        Ok(current) => current,
        Err(reason) => return refused(reason),
    };
    if !steps.type_line(plan.quit(), false) || !steps.reached(plan, true, EXIT_WAIT) {
        return refused(Reason::DidNotExit);
    }
    steps.at_shell();
    let (argv, fresh) = relaunch(plan.agent, &steps.argv(&plan.argv), &current, |file| {
        steps.missing_file(file)
    });
    let started = steps.type_line(&steps.line(&argv), true) && steps.reached(plan, false, START_WAIT);
    steps.relaunched();
    if !started {
        return refused(Reason::DidNotStart);
    }
    Reply::Ok { fresh }.json()
}

/// Whether the host says `file` is not there; a host that cannot be asked says nothing.
pub(crate) fn missing_file(exec: Option<&Exec>, file: &str, wait: Duration) -> bool {
    exec.is_some_and(|exec| {
        exec.run(sh(&exists_script(file)), wait, 64)
            .is_ok_and(|output| output.exit_status == Some(1))
    })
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
    /// The foreground argv to type again, verbatim.
    pub argv: Vec<String>,
    /// The terminal program's (shell's) pid.
    pub shell: u64,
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

/// Where `agent` starts in `argv`: it is `argv[0]`, or a `flock` wraps it.
fn start(argv: &[String], agent: Agent) -> Option<usize> {
    let name = agent.name();
    (base(&argv[0]) == name)
        .then_some(0)
        .or_else(|| after_flock(argv, name))
}

/// The precondition rules, in order: the pane's agent is omp or pi
/// (`not_omp`); its status is `idle` or `done` (`busy`); the foreground argv
/// is known, non-empty, and is that agent or a `flock` wrapping it
/// (`unknown_command`); the foreground pid is known and differs from the
/// terminal program's pid, i.e. the agent was started from a shell that
/// outlives it (`launcher_started`).
pub fn plan(record: &Value, agent: Agent) -> Result<Plan, Reason> {
    if !matches!(agent, Agent::Omp | Agent::Pi) {
        return Err(Reason::NotOmp);
    }
    if !matches!(record["status"]["state"].as_str(), Some("idle" | "done")) {
        return Err(Reason::Busy);
    }
    let argv = argv(record)
        .filter(|argv| start(argv, agent).is_some())
        .ok_or(Reason::UnknownCommand)?;
    let (Some(foreground), Some(shell)) =
        (record["foreground"]["pid"].as_u64(), record["pid"].as_u64())
    else {
        return Err(Reason::UnknownCommand);
    };
    if foreground == shell {
        return Err(Reason::LauncherStarted);
    }
    Ok(Plan { agent, argv, shell })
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

/// The terminal is live and its foreground is the program shell again.
pub fn at_shell(record: &Value, plan: &Plan) -> bool {
    record["state"].as_str() == Some("live")
        && record["pid"].as_u64() == Some(plan.shell)
        && record["foreground"]["pid"].as_u64() == Some(plan.shell)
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

/// How many of `records` run `agent` in the foreground in `cwd`: an agent
/// started bare there cannot be told from its neighbours' sessions when
/// more than one does.
pub fn running_in(records: &[Value], agent: Agent, cwd: &str) -> usize {
    records
        .iter()
        .filter(|record| {
            record["state"].as_str() == Some("live")
                && record["foreground"]["cwd"].as_str() == Some(cwd)
                && argv(record).is_some_and(|argv| start(&argv, agent).is_some())
        })
        .count()
}

/// The session file Herdr's own OMP integration labels the terminal with
/// (`omp.session`), for an omp no Herdline hook has claimed yet.
pub fn labelled_session(record: &Value, agent: Agent) -> Option<String> {
    if agent != Agent::Omp {
        return None;
    }
    let file = record["labels"]["omp.session"].as_str()?;
    (file.starts_with('/') && file.ends_with(".jsonl")).then(|| file.to_owned())
}

/// The host script printing the newest session file of `agent` whose header
/// names `cwd`, for a pane no hook has claimed. pi's header is the file's
/// first line; omp's follows its title line. `None` for an agent or a `cwd`
/// it cannot name exactly.
pub fn session_script(agent: Agent, cwd: &str) -> Option<String> {
    let (root, lines) = match agent {
        Agent::Pi => (r#""$HOME"/.pi/agent/sessions"#, 1),
        Agent::Omp => (r#""$HOME"/.omp/agent/sessions"#, 2),
        _ => return None,
    };
    let exact = cwd.starts_with('/') && !cwd.contains(['"', '\\', '\n']);
    exact.then(|| {
        format!(
            "exec 2>/dev/null\nls -t {root}/*/*.jsonl | head -n 30 | while IFS= read -r f; do\n  \
             head -n {lines} \"$f\" | grep -qF -- {needle} && {{ printf '%s\\n' \"$f\"; break; }}\ndone\n",
            needle = shell_quote(&format!("\"cwd\":\"{cwd}\"")),
        )
    })
}

/// The one absolute `.jsonl` path a [`session_script`] printed.
pub fn session_file(output: &str) -> Option<String> {
    let line = output.strip_suffix('\n')?;
    (line.starts_with('/') && line.ends_with(".jsonl") && !line.contains('\n'))
        .then(|| line.to_owned())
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
    fn an_unclaimed_pane_names_its_session_from_the_command_or_the_cwd() {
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
        let at = |cwd: &str, argv: &[&str]| json!({"state": "live", "foreground": {"cwd": cwd, "argv": argv, "pid": 2}});
        let list = [at("/w", &["pi"]), at("/w", &["omp"]), at("/x", &["pi"])];
        assert_eq!(running_in(&list, Agent::Pi, "/w"), 1);
        assert_eq!(
            running_in(&[list[0].clone(), list[0].clone()], Agent::Pi, "/w"),
            2
        );
        let script = session_script(Agent::Pi, "/w/it's").unwrap();
        assert!(script.contains(r#"'"cwd":"/w/it'\''s"'"#), "{script}");
        assert!(
            session_script(Agent::Omp, "/w")
                .unwrap()
                .contains("head -n 2")
        );
        assert_eq!(session_script(Agent::Claude, "/w"), None);
        let labelled = |file: &str| json!({"labels": {"omp.session": file}});
        assert_eq!(
            labelled_session(&labelled("/s/a.jsonl"), Agent::Omp).as_deref(),
            Some("/s/a.jsonl")
        );
        assert_eq!(labelled_session(&labelled("/s/a.jsonl"), Agent::Pi), None);
        assert_eq!(labelled_session(&labelled("rel.jsonl"), Agent::Omp), None);
        assert_eq!(session_script(Agent::Pi, "/w\"x"), None);
        assert_eq!(session_script(Agent::Pi, "rel"), None);
        assert_eq!(
            session_file("/s/a b/c.jsonl\n").as_deref(),
            Some("/s/a b/c.jsonl")
        );
        assert_eq!(session_file(""), None);
        assert_eq!(session_file("rel.jsonl\n"), None);
        assert_eq!(session_file("/s/x.txt\n"), None);
        assert_eq!(session_file("/s/a.jsonl\n/s/b.jsonl\n"), None);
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
}
