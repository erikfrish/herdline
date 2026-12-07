//! Restarting an OMP or Pi on classic Herdr: the steps and replies of
//! `Core::restart_agent`, decided by the same pure rules
//! ([`crate::herdr_core::restart`]). Herdr's CLI reports the pane (agent,
//! status, session file) and its foreground processes with their argv and the
//! terminal's shell pid; one bounded `ps` names their parents. The agent counts
//! as started from a shell only when it is a direct child of the pane's shell
//! and that shell's program is a shell. As on herdr-core and Tern, the current
//! hook is staged over this SSH exec first and the command line typed again
//! loads it; Herdr's own agent launch never does.

use crate::Result;
use crate::agent::Agent;
use crate::herdr_core::restart::{self, Reason, Reply};
use crate::ssh::Exec;
use crate::util::{find_herdr_or_exit, sh};
use herdr_client::shell_quote;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::time::{Duration, Instant};

/// One host command: the CLI's own request to the local server.
const CALL_WAIT: Duration = Duration::from_secs(10);
/// A `pane get` and `process-info` report, argv included.
const REPORT_ROOM: usize = 256 * 1024;
const PS_ROOM: usize = 16 * 1024;
/// How often the pane is looked at while the agent quits and comes back.
const POLL: Duration = Duration::from_millis(400);

/// Where a script finds the CLI: `$herdr`, or exit 4.
fn prelude() -> String {
    format!("exec 2>/dev/null\n{}", find_herdr_or_exit(4))
}

fn report_script(session: &str, pane: &str) -> String {
    let (session, pane) = (shell_quote(session), shell_quote(pane));
    format!(
        r#"{}printf '@@pane\n'
"$herdr" --session {session} pane get {pane} </dev/null || exit 5
printf '\n@@proc\n'
"$herdr" --session {session} pane process-info --pane {pane} </dev/null || printf '{{}}'
"#,
        prelude()
    )
}

/// `pane run`: the text and Enter in one call.
fn run_script(session: &str, pane: &str, line: &str) -> String {
    format!(
        "{}exec \"$herdr\" --session {} pane run {} {} </dev/null\n",
        prelude(),
        shell_quote(session),
        shell_quote(pane),
        shell_quote(line)
    )
}

fn ps_script(pids: &[u64]) -> String {
    let list: Vec<String> = pids.iter().map(u64::to_string).collect();
    format!(
        "exec 2>/dev/null; ps -o pid= -o ppid= -o comm= -p {} </dev/null; true\n",
        list.join(",")
    )
}

/// What `pane get` and `pane process-info` say of the pane.
#[derive(Debug, PartialEq, Eq)]
pub(super) struct Report {
    agent: Option<Agent>,
    status: String,
    /// The session file Herdr reports for the agent.
    session: Option<String>,
    shell: Option<u64>,
    foreground: Vec<Process>,
}

#[derive(Debug, PartialEq, Eq)]
struct Process {
    pid: u64,
    argv: Option<Vec<String>>,
}

/// A process as `ps` names it.
#[derive(Debug, PartialEq, Eq)]
pub(super) struct Ps {
    ppid: u64,
    comm: String,
}

pub(super) fn parse_report(bytes: &[u8]) -> Option<Report> {
    let text = std::str::from_utf8(bytes).ok()?;
    // Text before the marker is the login shell's own (a `.bashrc` banner).
    let body = text
        .strip_prefix("@@pane\n")
        .or_else(|| text.split_once("\n@@pane\n").map(|(_, body)| body))?;
    let (pane, proc) = body.split_once("\n@@proc\n")?;
    let pane: Value = serde_json::from_str(pane).ok()?;
    let proc: Value = serde_json::from_str(proc).unwrap_or(Value::Null);
    let pane = &pane["result"]["pane"];
    pane.is_object().then_some(())?;
    let info = &proc["result"]["process_info"];
    let session = &pane["agent_session"];
    Some(Report {
        agent: pane["agent"].as_str().and_then(Agent::parse),
        status: pane["agent_status"].as_str().unwrap_or_default().to_owned(),
        session: (session["kind"] == "path")
            .then(|| session["value"].as_str().map(str::to_owned))
            .flatten(),
        shell: info["shell_pid"].as_u64(),
        foreground: info["foreground_processes"]
            .as_array()
            .map(|list| {
                list.iter()
                    .filter_map(|process| {
                        Some(Process {
                            pid: process["pid"].as_u64()?,
                            argv: process["argv"].as_array().and_then(|argv| {
                                argv.iter()
                                    .map(|arg| arg.as_str().map(str::to_owned))
                                    .collect()
                            }),
                        })
                    })
                    .collect()
            })
            .unwrap_or_default(),
    })
}

/// `ps -o pid= -o ppid= -o comm=` rows by pid; unreadable rows are skipped.
pub(super) fn parse_ps(bytes: &[u8]) -> HashMap<u64, Ps> {
    String::from_utf8_lossy(bytes)
        .lines()
        .filter_map(|line| {
            let mut words = line.split_whitespace();
            let pid = words.next()?.parse().ok()?;
            let ppid = words.next()?.parse().ok()?;
            let comm = words.collect::<Vec<_>>().join(" ");
            (!comm.is_empty()).then_some((pid, Ps { ppid, comm }))
        })
        .collect()
}

impl Report {
    /// Every pid whose parent or name the decisions need.
    fn pids(&self) -> Vec<u64> {
        self.shell
            .into_iter()
            .chain(self.foreground.iter().map(|process| process.pid))
            .collect()
    }

    /// The report as the record [`restart`] judges. Its `pid` is the shell
    /// only when the agent is a direct child of a pane shell that is a
    /// shell; otherwise it is the foreground's own, so the plan refuses as
    /// `launcher_started`. A foreground of no process, or only the shell,
    /// is the shell at its prompt.
    pub(super) fn record(&self, ps: &HashMap<u64, Ps>) -> Value {
        let shell = self.shell;
        let shell_program = shell
            .and_then(|pid| ps.get(&pid))
            .is_some_and(|ps| crate::launchers::is_shell(&ps.comm));
        let direct = self
            .foreground
            .iter()
            .find(|process| ps.get(&process.pid).map(|ps| ps.ppid) == shell && shell.is_some());
        let other = self
            .foreground
            .iter()
            .find(|process| Some(process.pid) != shell);
        let mut record = json!({
            "state": "live",
            "status": {"state": self.status},
        });
        match (direct.or(other), shell) {
            (Some(process), shell) => {
                record["foreground"] = json!({"pid": process.pid, "argv": process.argv});
                record["pid"] = match shell {
                    Some(shell) if direct.is_some() && shell_program => json!(shell),
                    _ => json!(process.pid),
                };
            }
            (None, Some(shell)) => {
                record["foreground"] = json!({"pid": shell});
                record["pid"] = json!(shell);
            }
            (None, None) => {}
        }
        record
    }
}

/// The pane as the restart judges it now; `None` when it cannot be read.
fn observe(exec: &Exec, session: &str, pane: &str) -> Option<(Report, Value)> {
    let output = exec
        .run(
            sh(&report_script(session, pane)),
            CALL_WAIT,
            REPORT_ROOM,
        )
        .ok()?;
    if output.exit_status != Some(0) {
        return None;
    }
    let report = parse_report(&output.tail)?;
    let pids = report.pids();
    let ps = if pids.is_empty() {
        HashMap::new()
    } else {
        let output = exec
            .run(sh(&ps_script(&pids)), CALL_WAIT, PS_ROOM)
            .map_err(|error| tracing::warn!(%error, "ps not read for restart"))
            .ok()?;
        parse_ps(&output.tail)
    };
    let record = report.record(&ps);
    Some((report, record))
}

/// Whether Herdr took the line and Enter into `pane`.
fn type_line(exec: &Exec, session: &str, pane: &str, line: &str) -> bool {
    matches!(
        exec.run(sh(&run_script(session, pane, line)), CALL_WAIT, 4096),
        Ok(output) if output.exit_status == Some(0)
    )
}

/// Poll the pane until `done` holds of its record, for at most `wait`.
fn await_record(
    exec: &Exec,
    session: &str,
    pane: &str,
    wait: Duration,
    done: impl Fn(&Value) -> bool,
) -> bool {
    let deadline = Instant::now() + wait;
    loop {
        if observe(exec, session, pane).is_some_and(|(_, record)| done(&record)) {
            return true;
        }
        if Instant::now() >= deadline {
            return false;
        }
        std::thread::sleep(POLL);
    }
}

/// Restart the OMP or Pi in `pane`: see [`crate::herdr_core::restart::plan`]
/// for the preconditions and [`restart::drive`] for the steps. `rows` are the
/// pane as the phone draws it now: a draft in the agent's box refuses.
/// Blocks up to about 60 s on the host.
pub(super) fn run(
    exec: &Exec,
    session: &str,
    pane: &str,
    rows: Option<&[String]>,
) -> Result<String> {
    let refused = |reason| Ok(Reply::Refused { reason }.json());
    let Some((report, record)) = observe(exec, session, pane) else {
        return refused(Reason::UnknownCommand);
    };
    let plan = match restart::plan(&record, report.agent.unwrap_or(Agent::Claude)) {
        Ok(plan) => plan,
        Err(reason) => return refused(reason),
    };
    let steps = Steps {
        exec,
        session,
        pane,
        report: &report,
    };
    Ok(restart::drive(&steps, &plan, rows))
}

/// A restart's steps through Herdr's CLI on the host.
struct Steps<'a> {
    exec: &'a Exec,
    session: &'a str,
    pane: &'a str,
    report: &'a Report,
}

impl restart::Steps for Steps<'_> {
    fn exec(&self) -> Option<Exec> {
        Some(self.exec.clone())
    }

    /// Herdr names the session of an agent it tracks; without one the command
    /// line must, or the restart could come back on another session.
    fn prepare(&self, plan: &restart::Plan) -> std::result::Result<String, Reason> {
        match &self.report.session {
            Some(session) => Ok(session.clone()),
            None if restart::names_session(plan.agent, &plan.argv) => Ok(String::new()),
            None => Err(Reason::SessionUnknown),
        }
    }

    fn type_line(&self, line: &str, _again: bool) -> bool {
        type_line(self.exec, self.session, self.pane, line)
    }

    fn reached(&self, plan: &restart::Plan, shell: bool, wait: Duration) -> bool {
        await_record(self.exec, self.session, self.pane, wait, |record| {
            if shell {
                restart::at_shell(record, plan)
            } else {
                restart::agent_running(record, plan)
            }
        })
    }

    fn missing_file(&self, file: &str) -> bool {
        restart::missing_file(Some(self.exec), file, CALL_WAIT)
    }

    /// Herdr reports only the argv: the environment a `FOO=1 omp` or a
    /// wrapper's `env` gave the agent comes from the host's `/proc`.
    fn launcher(
        &self,
        plan: &restart::Plan,
        hook: &restart::Hook,
    ) -> std::result::Result<Option<String>, Reason> {
        restart::launch(Some(self.exec), plan, hook)
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    fn report(foreground: &[(u64, &[&str])]) -> Vec<u8> {
        let processes: Vec<Value> = foreground
            .iter()
            .map(|(pid, argv)| json!({"pid": pid, "argv": argv, "name": "x"}))
            .collect();
        format!(
            "@@pane\n{}\n@@proc\n{}",
            json!({"result": {"pane": {"agent": "omp", "agent_status": "idle",
                "agent_session": {"kind": "path", "value": "/s/a.jsonl"}}}}),
            json!({"result": {"process_info": {"shell_pid": 10, "foreground_processes": processes}}})
        )
        .into_bytes()
    }

    fn ps(rows: &str) -> HashMap<u64, Ps> {
        parse_ps(rows.as_bytes())
    }

    #[test]
    fn a_flock_wrapped_omp_under_a_shell_is_restartable() {
        let report = parse_report(&report(&[
            (
                20,
                &["flock", "-n", "/s/a.jsonl", "omp", "--resume=/s/a.jsonl"],
            ),
            (21, &["omp", "--resume=/s/a.jsonl"]),
        ]))
        .unwrap();
        assert_eq!(report.session.as_deref(), Some("/s/a.jsonl"));
        assert_eq!(report.pids(), [10, 20, 21]);
        let ps = ps("   10     1 bash\n   20    10 flock\n   21    20 omp\n");
        let plan = restart::plan(&report.record(&ps), Agent::Omp).unwrap();
        assert_eq!((plan.shell, plan.argv[0].as_str()), (10, "flock"));
    }

    #[test]
    fn omp_not_started_from_a_shell_is_refused() {
        let report = parse_report(&report(&[(20, &["omp"])])).unwrap();
        // The pane's own command is omp: its parent is not a shell program.
        let ps_not_shell = ps("10 1 omp\n20 10 omp\n");
        assert_eq!(
            restart::plan(&report.record(&ps_not_shell), Agent::Omp),
            Err(Reason::LauncherStarted)
        );
        // Started by a wrapper script under the shell: not a direct child.
        let ps_nested = ps("10 1 zsh\n19 10 launch.sh\n20 19 omp\n");
        assert_eq!(
            restart::plan(&report.record(&ps_nested), Agent::Omp),
            Err(Reason::LauncherStarted)
        );
        // A login shell's `-zsh` is still a shell.
        let ps_login = ps("10 1 -zsh\n20 10 omp\n");
        assert!(restart::plan(&report.record(&ps_login), Agent::Omp).is_ok());
        // Every shell a new tab may type into, not only the common ones.
        for shell in ["-xonsh", "mksh", "csh", "elvish"] {
            let ps = ps(&format!("10 1 {shell}\n20 10 omp\n"));
            assert!(restart::plan(&report.record(&ps), Agent::Omp).is_ok(), "{shell}");
        }
    }

    #[test]
    fn the_shell_at_its_prompt_is_the_foreground() {
        let plan = restart::Plan {
            agent: Agent::Omp,
            argv: vec!["omp".into()],
            shell: 10,
            pid: 20,
            running: vec!["omp".into()],
            env: Vec::new(),
        };
        for foreground in [&[][..], &[(10, &["-bash"][..])]] {
            let report = parse_report(&report(foreground)).unwrap();
            let record = report.record(&ps("10 1 bash\n"));
            assert!(restart::at_shell(&record, &plan), "{foreground:?}");
            assert!(!restart::agent_running(&record, &plan));
        }
        let back = parse_report(&report(&[(31, &["omp", "--resume=/s/a.jsonl"])])).unwrap();
        let record = back.record(&ps("10 1 bash\n31 10 omp\n"));
        assert!(restart::agent_running(&record, &plan));
        assert!(!restart::at_shell(&record, &plan));
    }

    #[test]
    fn a_login_shell_banner_before_the_report_is_not_part_of_it() {
        let plain = parse_report(&report(&[(20, &["omp"])])).unwrap();
        let mut banner = b"Welcome!\nlast login: today\n".to_vec();
        banner.extend(report(&[(20, &["omp"])]));
        assert_eq!(parse_report(&banner), Some(plain));
    }

    #[test]
    fn unreadable_reports_and_ps_rows_are_not_guessed() {
        assert_eq!(parse_report(b"@@pane\nnot json\n@@proc\n{}"), None);
        assert_eq!(parse_report(b"{}"), None);
        let rows = ps("garbage\n 5 x\n 7 1 my prog\n");
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[&7].comm, "my prog");
    }

    #[test]
    fn a_busy_or_other_agent_is_refused_by_the_shared_rules() {
        let mut bytes = String::from_utf8(report(&[(20, &["omp"])])).unwrap();
        bytes = bytes.replace("idle", "working");
        let report = parse_report(bytes.as_bytes()).unwrap();
        let record = report.record(&ps("10 1 bash\n20 10 omp\n"));
        assert_eq!(restart::plan(&record, Agent::Omp), Err(Reason::Busy));
        assert_eq!(restart::plan(&record, Agent::Claude), Err(Reason::NotOmp));
    }
}
