//! Restarting an OMP that runs an older Herdline hook in place: omp loads
//! its extensions once, so the session quits (`/exit`) back to the shell it
//! was started from and is typed again with its exact original command line.
//! This file holds the decisions, all pure; `Core::restart_agent` drives them.

use super::identity::{after_flock, base};
use serde::Serialize;
use serde_json::Value;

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
    /// The classic Herdr backend cannot do it.
    Unsupported,
}

/// The typed reply: `{"outcome":"ok"}` or `{"outcome":"refused","reason":…}`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(tag = "outcome", rename_all = "snake_case")]
pub enum Reply {
    Ok,
    Refused { reason: Reason },
}

impl Reply {
    pub fn json(self) -> String {
        serde_json::to_string(&self).unwrap_or_default()
    }
}

/// What a terminal record must show before the agent is quit.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Plan {
    /// The foreground argv to type again, verbatim.
    pub argv: Vec<String>,
    /// The terminal program's (shell's) pid.
    pub shell: u64,
}

fn argv(record: &Value) -> Option<Vec<String>> {
    let list = record["foreground"]["argv"].as_array()?;
    let argv: Vec<String> = list
        .iter()
        .map(|arg| arg.as_str().map(str::to_owned))
        .collect::<Option<_>>()?;
    (!argv.is_empty()).then_some(argv)
}

/// Whether `argv` is `omp ...` or a `flock` wrapping omp.
fn runs_omp(argv: &[String]) -> bool {
    base(&argv[0]) == "omp" || after_flock(argv, "omp").is_some()
}

/// The precondition rules, in order: the pane's agent is omp (`not_omp`);
/// its status is `idle` or `done` (`busy`); the foreground argv is known,
/// non-empty, and is `omp …` or a `flock` wrapping omp (`unknown_command`);
/// the foreground pid is known and differs from the terminal program's pid,
/// i.e. omp was started from a shell that outlives it (`launcher_started`).
pub fn plan(record: &Value, agent_is_omp: bool) -> Result<Plan, Reason> {
    if !agent_is_omp {
        return Err(Reason::NotOmp);
    }
    if !matches!(record["status"]["state"].as_str(), Some("idle" | "done")) {
        return Err(Reason::Busy);
    }
    let argv = argv(record)
        .filter(|argv| runs_omp(argv))
        .ok_or(Reason::UnknownCommand)?;
    let (Some(foreground), Some(shell)) =
        (record["foreground"]["pid"].as_u64(), record["pid"].as_u64())
    else {
        return Err(Reason::UnknownCommand);
    };
    if foreground == shell {
        return Err(Reason::LauncherStarted);
    }
    Ok(Plan { argv, shell })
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
        && argv(record).is_some_and(|argv| runs_omp(&argv))
}

/// `argv` resuming `current` instead of the file it names: an OMP that rolled
/// into a child session (compaction into a new file) would otherwise come back
/// on the parent. Every exact mention of the resumed file moves, so a `flock`
/// around it locks the file resumed. An argv naming no file (`omp -c`), or
/// naming `current` already, is kept as is.
pub fn follow(argv: &[String], current: &str) -> Vec<String> {
    const FLAGS: [&str; 2] = ["--resume", "--session"];
    let named = argv.iter().enumerate().find_map(|(at, arg)| {
        FLAGS.iter().find_map(|flag| {
            arg.strip_prefix(flag)
                .and_then(|rest| rest.strip_prefix('='))
                .or_else(|| {
                    (arg == flag)
                        .then(|| argv.get(at + 1).map(String::as_str))
                        .flatten()
                })
        })
    });
    let Some(old) = named.filter(|old| *old != current && current.starts_with('/')) else {
        return argv.to_vec();
    };
    argv.iter()
        .map(|arg| {
            if arg == old {
                return current.to_owned();
            }
            FLAGS
                .iter()
                .find(|flag| {
                    arg.strip_prefix(*flag)
                        .and_then(|rest| rest.strip_prefix('='))
                        == Some(old)
                })
                .map_or_else(|| arg.clone(), |flag| format!("{flag}={current}"))
        })
        .collect()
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
    fn plan_accepts_plain_and_flock_omp() {
        let flock = [
            "/usr/bin/flock",
            "-n",
            "/s/a.jsonl",
            "omp",
            "--resume=/s/a.jsonl",
        ];
        for (state, argv) in [("idle", &flock[..]), ("done", &["omp", "-c"][..])] {
            let plan = plan(&record(state, 10, 20, argv), true).unwrap();
            assert_eq!(plan.shell, 10);
            assert_eq!(plan.argv, argv);
        }
        assert!(plan(&record("idle", 10, 20, &["/home/u/.bun/bin/omp"]), true).is_ok());
    }

    #[test]
    fn plan_refuses_in_rule_order() {
        let ok = record("idle", 10, 20, &["omp"]);
        assert_eq!(plan(&ok, false), Err(Reason::NotOmp));
        for state in ["working", "blocked", "unknown"] {
            assert_eq!(
                plan(&record(state, 10, 20, &["omp"]), true),
                Err(Reason::Busy)
            );
        }
        let mut none = ok.clone();
        none["status"] = Value::Null;
        assert_eq!(plan(&none, true), Err(Reason::Busy));
        for argv in [&["vim"][..], &["flock", "f", "vim"], &["bun", "omp"], &[]] {
            assert_eq!(
                plan(&record("idle", 10, 20, argv), true),
                Err(Reason::UnknownCommand)
            );
        }
        let mut nothing = ok.clone();
        nothing["foreground"] = json!({"pid": 20});
        assert_eq!(plan(&nothing, true), Err(Reason::UnknownCommand));
        let mut nopid = ok.clone();
        nopid["foreground"]["pid"] = Value::Null;
        assert_eq!(plan(&nopid, true), Err(Reason::UnknownCommand));
        assert_eq!(
            plan(&record("idle", 10, 10, &["omp"]), true),
            Err(Reason::LauncherStarted)
        );
    }

    #[test]
    fn progress_is_read_from_the_foreground() {
        let p = plan(&record("idle", 10, 20, &["omp"]), true).unwrap();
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
    fn a_restart_resumes_the_child_session_omp_rolled_into() {
        let v = |argv: &[&str]| argv.iter().map(|a| (*a).to_owned()).collect::<Vec<_>>();
        assert_eq!(
            follow(
                &v(&["flock", "-n", "/s/a.jsonl", "omp", "--resume=/s/a.jsonl"]),
                "/s/b.jsonl"
            ),
            v(&["flock", "-n", "/s/b.jsonl", "omp", "--resume=/s/b.jsonl"])
        );
        assert_eq!(
            follow(&v(&["omp", "--session", "/s/a.jsonl"]), "/s/b.jsonl"),
            v(&["omp", "--session", "/s/b.jsonl"])
        );
        // Nothing named, already current, or no file to move to: verbatim.
        assert_eq!(follow(&v(&["omp", "-c"]), "/s/b.jsonl"), v(&["omp", "-c"]));
        assert_eq!(
            follow(&v(&["omp", "--resume=/s/b.jsonl"]), "/s/b.jsonl"),
            v(&["omp", "--resume=/s/b.jsonl"])
        );
        assert_eq!(
            follow(&v(&["omp", "--resume=/s/a.jsonl"]), "sid"),
            v(&["omp", "--resume=/s/a.jsonl"])
        );
    }

    #[test]
    fn replies_have_the_wire_shape() {
        assert_eq!(Reply::Ok.json(), r#"{"outcome":"ok"}"#);
        assert_eq!(
            Reply::Refused {
                reason: Reason::DidNotExit
            }
            .json(),
            r#"{"outcome":"refused","reason":"did_not_exit"}"#
        );
    }
}
