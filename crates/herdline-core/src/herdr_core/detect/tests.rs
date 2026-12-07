use super::*;
use crate::transcript::{self, BackendSource, Core};
use serde_json::json;
use std::{
    fs,
    os::unix::{fs::PermissionsExt, process::CommandExt},
    path::{Path, PathBuf},
    process::{Child, Command, Stdio},
};

const UUID_A: &str = "3f2a1c4e-5b6d-4e7f-8a9b-0c1d2e3f4a50";
const UUID_B: &str = "7c2e9a10-4b3d-4f6a-9d8e-1a2b3c4d5e61";

/// A sandbox HOME with one executable per agent name (a copy of `sleep`, so
/// the process's `comm` and argv[0] are the agent's), as Herdr's own lab does.
struct Host {
    home: tempfile::TempDir,
    children: Vec<Child>,
}

impl Host {
    fn new() -> Self {
        let home = tempfile::tempdir().unwrap();
        fs::create_dir_all(home.path().join("bin")).unwrap();
        // The private runtime dir Herdline's Gemini launcher keeps its sidecar in.
        fs::create_dir_all(home.path().join("run/herdline-gemini")).unwrap();
        fs::set_permissions(home.path().join("run"), fs::Permissions::from_mode(0o700)).unwrap();
        fs::set_permissions(
            home.path().join("run/herdline-gemini"),
            fs::Permissions::from_mode(0o700),
        )
        .unwrap();
        Self {
            home,
            children: Vec::new(),
        }
    }

    fn path(&self, rel: &str) -> PathBuf {
        self.home.path().canonicalize().unwrap().join(rel)
    }

    fn write(&self, rel: &str, text: &str) -> PathBuf {
        let path = self.path(rel);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(&path, text).unwrap();
        path
    }

    fn work(&self, name: &str) -> PathBuf {
        let path = self.path(&format!("work/{name}"));
        fs::create_dir_all(&path).unwrap();
        path
    }

    /// An executable named `name` that is `sleep`. A symlink, never a copy: a
    /// copy is open for writing while a parallel test forks, and that child
    /// keeps it open until its own exec, so this exec fails with ETXTBSY.
    fn program(&self, name: &str) -> PathBuf {
        let path = self.path(&format!("bin/{name}"));
        if !path.exists() {
            std::os::unix::fs::symlink("/usr/bin/sleep", &path).unwrap();
        }
        path
    }

    /// `program 300` in `cwd`, with `open` held open when given. With a
    /// `wrapper`, an `sh` is the parent and the program its child, as Node's
    /// `codex.js` runs the native binary.
    fn spawn(&mut self, program: &str, cwd: &Path, open: Option<&Path>, wrapper: bool) -> u32 {
        let exe = self.program(program);
        let hold = open.map_or_else(String::new, |file| format!("exec 3<{}; ", file.display()));
        let line = if wrapper {
            format!("{hold}{} 300 & wait", exe.display())
        } else {
            format!("{hold}exec {} 300", exe.display())
        };
        let child = Command::new("/bin/sh")
            .arg("-c")
            .arg(line)
            .current_dir(cwd)
            .env("HOME", self.home.path())
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .process_group(0)
            .spawn()
            .unwrap();
        let pid = child.id();
        self.children.push(child);
        // The program is running, and holds what it was started with.
        wait_for(program, || {
            let running = if wrapper {
                child_named(pid, program).is_some_and(|child| is_running(child, program))
            } else {
                is_running(pid, program)
            };
            let holder = if wrapper {
                child_named(pid, program).unwrap_or(pid)
            } else {
                pid
            };
            running && open.is_none_or(|file| holds(holder, file) || holds(pid, file))
        });
        pid
    }

    /// A shell that keeps `args` in its argv (`sh -c … name args`), standing
    /// for an agent started with options; `sleep` takes no such options.
    fn spawn_args(&mut self, cwd: &Path, args: &[&str]) -> u32 {
        let child = Command::new("/bin/sh")
            .args(["-c", "sleep 300 & wait", "agent"])
            .args(args)
            .current_dir(cwd)
            .env("HOME", self.home.path())
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .process_group(0)
            .spawn()
            .unwrap();
        let pid = child.id();
        self.children.push(child);
        wait_for("sleep", || child_named(pid, "sleep").is_some());
        pid
    }

    /// A process whose argv carries `argv` after `python3 -c`, as OMH's TUI.
    fn spawn_python(&mut self, code: &str, cwd: &Path) -> u32 {
        let child = Command::new("python3")
            .args(["-c", code])
            .current_dir(cwd)
            .env("HOME", self.home.path())
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .process_group(0)
            .spawn()
            .unwrap();
        let pid = child.id();
        self.children.push(child);
        wait_for("python argv", || {
            Self::argv_of(pid).iter().any(|arg| arg == code)
        });
        pid
    }

    fn argv_of(pid: u32) -> Vec<String> {
        fs::read(format!("/proc/{pid}/cmdline"))
            .unwrap_or_default()
            .split(|byte| *byte == 0)
            .filter(|part| !part.is_empty())
            .map(|part| String::from_utf8_lossy(part).into_owned())
            .collect()
    }

    fn argv(pid: u32) -> Vec<String> {
        fs::read(format!("/proc/{pid}/cmdline"))
            .unwrap()
            .split(|byte| *byte == 0)
            .filter(|part| !part.is_empty())
            .map(|part| String::from_utf8_lossy(part).into_owned())
            .collect()
    }

    fn start(pid: u32) -> u64 {
        let stat = fs::read_to_string(format!("/proc/{pid}/stat")).unwrap();
        stat.rsplit_once(')')
            .unwrap()
            .1
            .split_whitespace()
            .nth(19)
            .unwrap()
            .parse()
            .unwrap()
    }

    fn env(&self, command: &mut Command) {
        command
            .env_clear()
            .env("HOME", self.home.path())
            .env("XDG_RUNTIME_DIR", self.path("run"))
            .env("PATH", std::env::var_os("PATH").unwrap_or_default());
    }

    /// The host's proof for `agent` whose foreground is `pid`.
    fn prove(&self, agent: Agent, pid: u32, cwd: &Path) -> Outcome {
        let target = Target {
            agent,
            pid,
            name: String::new(),
            argv: Self::argv(pid),
            cwd: cwd.to_str().unwrap().to_owned(),
            root: None,
            terminal: "t9".into(),
        };
        let command = command(&target);
        let script = command.strip_prefix("/bin/sh -c ").unwrap();
        let mut run = Command::new("/bin/sh");
        run.arg("-c").arg(format!("eval {script}"));
        self.env(&mut run);
        let output = run.output().unwrap();
        outcome(
            output
                .status
                .code()
                .map(|code| u32::try_from(code).unwrap()),
            &output.stdout,
        )
    }

    fn prove_under(&self, agent: Agent, pid: u32, cwd: &Path, root: u32) -> Outcome {
        let target = Target {
            agent,
            pid,
            name: String::new(),
            argv: Self::argv(pid),
            cwd: cwd.to_str().unwrap().to_owned(),
            root: Some(root),
            terminal: "t9".into(),
        };
        let command = command(&target);
        let script = command.strip_prefix("/bin/sh -c ").unwrap();
        let mut run = Command::new("/bin/sh");
        run.arg("-c").arg(format!("eval {script}"));
        self.env(&mut run);
        let output = run.output().unwrap();
        outcome(
            output
                .status
                .code()
                .map(|code| u32::try_from(code).unwrap()),
            &output.stdout,
        )
    }

    fn proved_under(&self, agent: Agent, pid: u32, cwd: &Path, root: u32) -> Proved {
        match self.prove_under(agent, pid, cwd, root) {
            Outcome::Proved(proved) => proved,
            other => panic!("not proved: {other:?}"),
        }
    }

    fn proved(&self, agent: Agent, pid: u32, cwd: &Path) -> Proved {
        match self.prove(agent, pid, cwd) {
            Outcome::Proved(proved) => proved,
            other => panic!("not proved: {other:?}"),
        }
    }
}

/// Waits for `condition`, which the process under test will make true; a
/// process that never gets there is a test failure, not a quiet continue.
fn wait_for(what: &str, condition: impl Fn() -> bool) {
    for _ in 0..600 {
        if condition() {
            return;
        }
        std::thread::sleep(Duration::from_millis(50));
    }
    panic!("never became true: {what}");
}

/// Whether `pid` has finished `exec`ing `name`: its `comm` is set and its
/// argv is readable. The kernel sets them at different points of `execve`,
/// so a process can show the new name while its cmdline is still empty.
fn is_running(pid: u32, name: &str) -> bool {
    fs::read_to_string(format!("/proc/{pid}/comm")).is_ok_and(|comm| comm.trim().starts_with(name))
        && fs::metadata(format!("/proc/{pid}/cmdline")).is_ok()
        && !Host::argv_of(pid).is_empty()
}

/// Whether `pid` holds `file` open.
fn holds(pid: u32, file: &Path) -> bool {
    fs::read_dir(format!("/proc/{pid}/fd")).is_ok_and(|fds| {
        fds.filter_map(|fd| fs::read_link(fd.ok()?.path()).ok())
            .any(|target| target == file)
    })
}

/// The process of `pid`'s children whose `comm` is `name`.
fn child_named(pid: u32, name: &str) -> Option<u32> {
    fs::read_to_string(format!("/proc/{pid}/task/{pid}/children"))
        .unwrap_or_default()
        .split_whitespace()
        .filter_map(|child| child.parse::<u32>().ok())
        .find(|child| {
            fs::read_to_string(format!("/proc/{child}/comm")).is_ok_and(|comm| comm.trim() == name)
        })
}

impl Drop for Host {
    fn drop(&mut self) {
        for child in &mut self.children {
            // The whole group: a wrapper's background child outlives its shell.
            let _ = Command::new("kill")
                .args(["-KILL", "--", &format!("-{}", child.id())])
                .status();
            let _ = child.wait();
        }
    }
}

fn foreground(pid: u64, name: &str, argv: &[&str], cwd: &str) -> Value {
    json!({
        "address": "t9", "state": "live", "pid": 100,
        "foreground": {"pid": pid, "name": name, "argv": argv, "cwd": cwd},
        "labels": {"herdr.space": "sp1"},
    })
}

// ---- which agent a terminal runs, from its argv alone -------------------

#[test]
fn the_agent_is_read_from_the_foreground_argv() {
    let claude = foreground(7, "claude", &["claude", "--model", "x"], "/w");
    assert_eq!(target(&claude).unwrap().agent, Agent::Claude);
    let codex = foreground(
        7,
        "node-MainThread",
        &[
            "node",
            "/usr/lib/node_modules/@openai/codex/bin/codex.js",
            "resume",
        ],
        "/w",
    );
    assert_eq!(target(&codex).unwrap().agent, Agent::Codex);
    let kilo = foreground(7, "kilo-code", &["kilo-code"], "/w");
    assert_eq!(target(&kilo).unwrap().agent, Agent::Kilo);
    let omh = foreground(
        7,
        "python3.14",
        &[
            "/home/u/.local/share/omh/venv/bin/python",
            "/home/u/.local/bin/omh",
        ],
        "/w",
    );
    assert_eq!(target(&omh).unwrap().agent, Agent::Hermes);
}

#[test]
fn nothing_but_the_argv_names_an_agent() {
    // A shell, an editor on a file named like an agent, a script of another
    // name: no agent. The title and labels never count.
    assert_eq!(target(&foreground(7, "zsh", &["/bin/zsh"], "/w")), None);
    assert_eq!(
        target(&foreground(7, "vim", &["vim", "claude.md"], "/w")),
        None
    );
    assert_eq!(
        target(&foreground(
            7,
            "node",
            &["node", "/srv/other.js", "codex"],
            "/w"
        )),
        None
    );
    let mut titled = foreground(7, "zsh", &["/bin/zsh"], "/w");
    titled["title"] = json!("claude");
    titled["labels"]["herdline.agent"] = json!("claude");
    assert_eq!(target(&titled), None);
    // OMP and Pi are the hook's, Gemini, Letta and Mastra Code have no proof.
    for name in ["omp", "pi", "letta", "mastracode"] {
        assert_eq!(target(&foreground(7, name, &[name], "/w")), None, "{name}");
    }
}

#[test]
fn a_finished_or_incomplete_foreground_names_no_agent() {
    let mut record = foreground(7, "claude", &["claude"], "/w");
    record["state"] = json!("finished");
    assert_eq!(target(&record), None);
    assert_eq!(
        target(&foreground(7, "claude", &["claude"], "relative")),
        None
    );
    let mut record = foreground(7, "claude", &["claude"], "/w");
    record["foreground"]["argv"] = json!(["claude", 3]);
    assert_eq!(target(&record), None);
    let mut record = foreground(7, "claude", &["claude"], "/w");
    record["foreground"] = Value::Null;
    assert_eq!(target(&record), None);
}

// ---- what the host proves ------------------------------------------------

#[test]
fn claude_is_named_by_its_own_registry_entry_for_the_process() {
    let mut host = Host::new();
    let cwd = host.work("claude");
    let pid = host.spawn("claude", &cwd, None, false);
    let started = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis();
    host.write(
        &format!(".claude/sessions/{pid}.json"),
        &json!({"pid": pid, "sessionId": UUID_A, "cwd": cwd, "startedAt": started, "kind": "interactive"})
            .to_string(),
    );
    let proved = host.proved(Agent::Claude, pid, &cwd);
    assert_eq!(
        (proved.kind.as_str(), proved.value.as_str()),
        ("id", UUID_A)
    );
    assert_eq!(proved.proof, "registry");
    assert_eq!(proved.process, None);
    assert_eq!(proved.start, Host::start(pid));
}

#[test]
fn a_registry_entry_of_an_older_process_with_the_same_pid_proves_nothing() {
    let mut host = Host::new();
    let cwd = host.work("claude");
    let pid = host.spawn("claude", &cwd, None, false);
    host.write(
        &format!(".claude/sessions/{pid}.json"),
        &json!({"pid": pid, "sessionId": UUID_A, "cwd": cwd, "startedAt": 1_000_000_000_000_u64, "procStart": "1"})
            .to_string(),
    );
    assert_eq!(
        host.prove(Agent::Claude, pid, &cwd),
        Outcome::Refused(Why::Unproven)
    );
}

#[test]
fn claude_is_named_by_the_session_file_it_has_open() {
    let mut host = Host::new();
    let cwd = host.work("claude");
    let file = host.write(&format!(".claude/projects/-w/{UUID_A}.jsonl"), "{}\n");
    let pid = host.spawn("claude", &cwd, Some(&file), false);
    let proved = host.proved(Agent::Claude, pid, &cwd);
    assert_eq!(
        (proved.value.as_str(), proved.proof.as_str()),
        (UUID_A, "open")
    );
}

#[test]
fn two_open_sessions_are_ambiguous_and_never_bound() {
    let mut host = Host::new();
    let cwd = host.work("claude");
    let one = host.write(&format!(".claude/projects/-w/{UUID_A}.jsonl"), "{}\n");
    let two = host.write(&format!(".claude/projects/-w/{UUID_B}.jsonl"), "{}\n");
    let exe = host.program("claude");
    let child = Command::new("/bin/sh")
        .arg("-c")
        .arg(format!(
            "exec 3<{}; exec 4<{}; exec {} 300",
            one.display(),
            two.display(),
            exe.display()
        ))
        .current_dir(&cwd)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .process_group(0)
        .spawn()
        .unwrap();
    let pid = child.id();
    host.children.push(child);
    wait_for("claude holding both sessions", || {
        is_running(pid, "claude") && holds(pid, &one) && holds(pid, &two)
    });
    assert_eq!(
        host.prove(Agent::Claude, pid, &cwd),
        Outcome::Refused(Why::Ambiguous)
    );
}

#[test]
fn a_resume_id_in_argv_names_the_session_unless_it_forks() {
    let mut host = Host::new();
    let cwd = host.work("claude");
    let pid = host.spawn_args(&cwd, &["--resume", UUID_B]);
    let proved = host.proved(Agent::Claude, pid, &cwd);
    assert_eq!(
        (proved.value.as_str(), proved.proof.as_str()),
        (UUID_B, "argv")
    );
    let forked = host.spawn_args(&cwd, &["--resume", UUID_B, "--fork-session"]);
    assert_eq!(
        host.prove(Agent::Claude, forked, &cwd),
        Outcome::Refused(Why::Unproven)
    );
}

#[test]
fn a_bare_claude_takes_the_one_fresh_session_of_its_folder_when_alone_there() {
    let mut host = Host::new();
    let cwd = host.work("claude");
    // The folder name is the cwd with every non-alphanumeric turned into `-`.
    let slug: String = cwd
        .to_str()
        .unwrap()
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() { c } else { '-' })
        .collect();
    let pid = host.spawn("claude", &cwd, None, false);
    assert_eq!(
        host.prove(Agent::Claude, pid, &cwd),
        Outcome::Refused(Why::Unproven),
        "no session yet"
    );
    let one = host.write(&format!(".claude/projects/{slug}/{UUID_A}.jsonl"), "{}\n");
    let proved = host.proved(Agent::Claude, pid, &cwd);
    assert_eq!(
        (proved.value.as_str(), proved.proof.as_str()),
        (UUID_A, "cwd")
    );

    // Two sessions written since it started: it cannot be told which.
    host.write(&format!(".claude/projects/{slug}/{UUID_B}.jsonl"), "{}\n");
    assert_eq!(
        host.prove(Agent::Claude, pid, &cwd),
        Outcome::Refused(Why::Ambiguous)
    );
    fs::remove_file(path_of(&host, &slug, UUID_B)).unwrap();

    // A session that predates the process is not its own.
    let old = std::time::SystemTime::now() - Duration::from_secs(86_400);
    fs::File::options()
        .write(true)
        .open(&one)
        .unwrap()
        .set_modified(old)
        .unwrap();
    assert_eq!(
        host.prove(Agent::Claude, pid, &cwd),
        Outcome::Refused(Why::Unproven)
    );
}

fn path_of(host: &Host, slug: &str, id: &str) -> PathBuf {
    host.path(&format!(".claude/projects/{slug}/{id}.jsonl"))
}

#[test]
fn a_second_claude_in_the_same_folder_makes_the_cwd_rule_refuse() {
    let mut host = Host::new();
    let cwd = host.work("claude");
    let slug: String = cwd
        .to_str()
        .unwrap()
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() { c } else { '-' })
        .collect();
    host.write(&format!(".claude/projects/{slug}/{UUID_A}.jsonl"), "{}\n");
    let first = host.spawn("claude", &cwd, None, false);
    let _second = host.spawn("claude", &cwd, None, false);
    assert_eq!(
        host.prove(Agent::Claude, first, &cwd),
        Outcome::Refused(Why::Ambiguous)
    );
}

#[test]
fn codex_is_named_by_the_rollout_its_native_child_holds_open() {
    let mut host = Host::new();
    let cwd = host.work("codex");
    let file = host.write(
        &format!(".codex/sessions/2026/12/03/rollout-2026-12-03T10-00-00-{UUID_A}.jsonl"),
        "{}\n",
    );
    // `sh` stands for Node's wrapper: the foreground; `codex` is its child.
    let pid = host.spawn("codex", &cwd, Some(&file), true);
    let proved = host.proved(Agent::Codex, pid, &cwd);
    assert_eq!(
        (proved.value.as_str(), proved.proof.as_str()),
        (UUID_A, "open")
    );
    // Herdr names the agent's own process, which is what the controls pin.
    assert!(proved.process.is_some_and(|child| child != pid));
}

#[test]
fn codex_resume_in_argv_and_the_cwd_rule() {
    let mut host = Host::new();
    let cwd = host.work("codex");
    let pid = host.spawn_args(&cwd, &["resume", UUID_B]);
    let proved = host.proved(Agent::Codex, pid, &cwd);
    assert_eq!(
        (proved.value.as_str(), proved.proof.as_str()),
        (UUID_B, "argv")
    );

    // A bare codex: the one rollout whose header names its folder.
    let other = host.work("elsewhere");
    let bare = host.spawn("codex", &cwd, None, false);
    let day = {
        let now = Command::new("date")
            .args(["-u", "+%Y/%m/%d"])
            .output()
            .unwrap();
        String::from_utf8(now.stdout).unwrap().trim().to_owned()
    };
    let meta = |cwd: &Path| {
        json!({"type": "session_meta", "payload": {"id": UUID_A, "cwd": cwd}}).to_string() + "\n"
    };
    host.write(
        &format!(".codex/sessions/{day}/rollout-2026-12-03T10-00-00-{UUID_A}.jsonl"),
        &meta(&other),
    );
    assert_eq!(
        host.prove(Agent::Codex, bare, &cwd),
        Outcome::Refused(Why::Unproven),
        "a rollout of another folder is not this one's"
    );
    host.write(
        &format!(".codex/sessions/{day}/rollout-2026-12-03T10-00-01-{UUID_B}.jsonl"),
        &meta(&cwd),
    );
    let proved = host.proved(Agent::Codex, bare, &cwd);
    assert_eq!(
        (proved.value.as_str(), proved.proof.as_str()),
        (UUID_B, "cwd")
    );
    host.write(
        &format!(".codex/sessions/{day}/rollout-2026-12-03T10-00-02-{UUID_A}.jsonl"),
        &meta(&cwd),
    );
    assert_eq!(
        host.prove(Agent::Codex, bare, &cwd),
        Outcome::Refused(Why::Ambiguous)
    );
}

#[test]
fn omh_names_its_hermes_session_by_the_tui_pid_in_its_live_record() {
    let mut host = Host::new();
    let cwd = host.work("omh");
    let tui = host.spawn_python(
        "import time; time.sleep(300)  # from omh.tui.app import main",
        &cwd,
    );
    let boot = fs::read_to_string("/proc/sys/kernel/random/boot_id").unwrap();
    let record = |owner: u32, state: &str| {
        json!({"schema_version": "omh_tui_live_sessions/v1", "sessions": [
            {"session_id": "local-abc", "hermes_home": "/h", "state": state,
             "owners": [{"pid": owner, "boot": boot.trim()}]},
        ]})
        .to_string()
    };
    host.write(".omh/tui/live-sessions.json", &record(tui, "live"));
    // The foreground is the launcher; the TUI is its descendant.
    let fg = {
        let exe = host.program("omh");
        let child = Command::new("/bin/sh")
            .arg("-c")
            .arg(format!(
                "python3 -c 'import time; time.sleep(300)  # from omh.tui.app import main' & {} 300; wait",
                exe.display()
            ))
            .current_dir(&cwd)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .process_group(0)
            .spawn()
            .unwrap();
        let pid = child.id();
        host.children.push(child);
        wait_for("the launcher's own program and its TUI", || {
            child_named(pid, "omh").is_some()
                && fs::read_to_string(format!("/proc/{pid}/task/{pid}/children"))
                    .unwrap_or_default()
                    .split_whitespace()
                    .filter_map(|child| child.parse::<u32>().ok())
                    .any(|child| {
                        Host::argv_of(child)
                            .iter()
                            .any(|arg| arg.contains("omh.tui.app"))
                    })
        });
        pid
    };
    // Another process's TUI pid in the record does not name this terminal.
    assert_eq!(
        host.prove(Agent::Hermes, fg, &cwd),
        Outcome::Refused(Why::Unproven)
    );
    let tui_child = fs::read_to_string(format!("/proc/{fg}/task/{fg}/children"))
        .unwrap()
        .split_whitespace()
        .filter_map(|pid| pid.parse::<u32>().ok())
        .find(|pid| {
            Host::argv(*pid)
                .iter()
                .any(|arg| arg.contains("omh.tui.app"))
        })
        .unwrap();
    host.write(".omh/tui/live-sessions.json", &record(tui_child, "live"));
    let proved = host.proved(Agent::Hermes, fg, &cwd);
    assert_eq!(
        (proved.value.as_str(), proved.proof.as_str()),
        ("local-abc", "omh")
    );
    assert_eq!(proved.process, Some(tui_child));
    host.write(".omh/tui/live-sessions.json", &record(tui_child, "closed"));
    assert_eq!(
        host.prove(Agent::Hermes, fg, &cwd),
        Outcome::Refused(Why::Unproven)
    );
}

#[test]
fn grok_copilot_and_the_id_flags_of_the_rest() {
    let mut host = Host::new();
    let cwd = host.work("grok");
    let pid = host.spawn("grok", &cwd, None, false);
    host.write(
        ".grok/active_sessions.json",
        &json!([{"session_id": UUID_A, "pid": pid, "cwd": cwd, "opened_at": "2026-12-03T10:00:00Z"}])
            .to_string(),
    );
    let proved = host.proved(Agent::Grok, pid, &cwd);
    assert_eq!(
        (proved.value.as_str(), proved.proof.as_str()),
        (UUID_A, "registry")
    );
    host.write(
        ".grok/active_sessions.json",
        &json!([
            {"session_id": UUID_A, "pid": pid, "cwd": cwd},
            {"session_id": UUID_B, "pid": pid, "cwd": cwd},
        ])
        .to_string(),
    );
    assert_eq!(
        host.prove(Agent::Grok, pid, &cwd),
        Outcome::Refused(Why::Ambiguous)
    );

    let cwd = host.work("copilot");
    let log = host.write(
        &format!(".copilot/session-state/{UUID_B}/events.jsonl"),
        "{}\n",
    );
    let pid = host.spawn("copilot", &cwd, Some(&log), false);
    let proved = host.proved(Agent::Copilot, pid, &cwd);
    assert_eq!(
        (proved.value.as_str(), proved.proof.as_str()),
        (UUID_B, "open")
    );

    let pid = host.spawn_args(&cwd, &["--session", "ses_abc123"]);
    let proved = host.proved(Agent::OpenCode, pid, &cwd);
    assert_eq!(
        (proved.value.as_str(), proved.proof.as_str()),
        ("ses_abc123", "argv")
    );
    // A bare opencode is not told by its folder: nothing on the host names its session.
    let bare = host.spawn("opencode", &cwd, None, false);
    assert_eq!(
        host.prove(Agent::OpenCode, bare, &cwd),
        Outcome::Refused(Why::Unproven)
    );
}

#[test]
fn a_root_outside_home_is_refused_as_such() {
    let mut host = Host::new();
    let cwd = host.work("claude");
    let pid = host.spawn("claude", &cwd, None, false);
    let command = command(&Target {
        agent: Agent::Claude,
        pid,
        name: "claude".into(),
        argv: Host::argv(pid),
        cwd: cwd.to_str().unwrap().into(),
        root: None,
        terminal: "t9".into(),
    });
    let script = command.strip_prefix("/bin/sh -c ").unwrap();
    let mut run = Command::new("/bin/sh");
    run.arg("-c").arg(format!("eval {script}"));
    host.env(&mut run);
    run.env("CLAUDE_CONFIG_DIR", "/tmp");
    let output = run.output().unwrap();
    assert_eq!(
        outcome(Some(0), &output.stdout),
        Outcome::Refused(Why::Outside)
    );
}

// ---- the reply, and the claim it makes ----------------------------------

#[test]
fn only_a_complete_proof_makes_a_claim_the_readers_accept() {
    let target = Target {
        agent: Agent::Claude,
        pid: 7,
        name: "claude".into(),
        argv: vec!["claude".into()],
        cwd: "/w".into(),
        root: None,
        terminal: "t9".into(),
    };
    let reply = |kind: &str, value: &str| {
        outcome(
            Some(0),
            json!({"ok": true, "kind": kind, "value": value, "proof": "open", "process": null, "start": 42})
                .to_string()
                .as_bytes(),
        )
    };
    let Outcome::Proved(proved) = reply("id", UUID_A) else {
        panic!("proved")
    };
    let claim = claim(&target, &proved, "p1", "t9").unwrap();
    assert_eq!(claim.identity.agent, Agent::Claude);
    assert_eq!(claim.identity.path, UUID_A);
    assert_eq!(claim.identity.kind, "id");
    assert_eq!(claim.identity.source, "herdline-core:claude");
    assert_eq!(claim.identity.pid, Some(7));
    assert_eq!(claim.identity.start, Some(42));
    assert_eq!(claim.resolved.unwrap().proof, "open");
    // An id the agent cannot have written, or a path ref, is no claim.
    let Outcome::Proved(bad) = reply("id", "../x") else {
        panic!("proved")
    };
    assert!(claim_of(&target, &bad).is_none());
    let Outcome::Proved(path) = reply("path", "/x.jsonl") else {
        panic!("proved")
    };
    assert!(claim_of(&target, &path).is_none());
    assert_eq!(outcome(Some(1), b""), Outcome::Unavailable);
    assert_eq!(outcome(Some(0), b"not json"), Outcome::Unavailable);
    assert_eq!(
        outcome(Some(0), br#"{"ok":false,"reason":"ambiguous"}"#),
        Outcome::Refused(Why::Ambiguous)
    );
}

fn claim_of(target: &Target, proved: &Proved) -> Option<super::super::identity::Claim> {
    claim(target, proved, "p1", "t9")
}

// ---- every read proves the session again --------------------------------

fn core_for(claim: &super::super::identity::Claim) -> Core {
    Core {
        identity: claim.identity.clone(),
        session_id: claim.session_id.clone(),
        argv: claim.argv.clone(),
        status: "idle".into(),
        session: "lab".into(),
        run: None,
        host_state: None,
        resolved: claim.resolved.clone(),
    }
}

/// Runs the report checker of a read for `core` over `record`, the way the
/// read script pipes the live record into it.
fn report(host: &Host, core: &Core, record: &Value) -> (Option<i32>, String) {
    let script = transcript::report_script(BackendSource::Core(core), "p1");
    // Only the checker: the core's own record comes from the test, and the
    // checker the script's heredoc would carry comes in as that variable.
    let marker = "printf '%s' \"$record\" | ";
    let tail = &script[script.rfind(marker).unwrap() + marker.len()..];
    let mut run = Command::new("/bin/sh");
    run.arg("-c")
        .arg(format!("printf '%s' \"$RECORD\" | {tail}"));
    host.env(&mut run);
    run.env("RECORD", record.to_string());
    run.env("hl_check", crate::host_assets::TRANSCRIPT_CORE_REPORT);
    let output = run.output().unwrap();
    (
        output.status.code(),
        String::from_utf8(output.stdout).unwrap(),
    )
}

#[test]
fn a_read_reports_the_terminal_as_herdr_does_only_while_the_session_still_holds() {
    let mut host = Host::new();
    let cwd = host.work("claude");
    let file = host.write(&format!(".claude/projects/-w/{UUID_A}.jsonl"), "{}\n");
    let pid = host.spawn("claude", &cwd, Some(&file), false);
    let proved = host.proved(Agent::Claude, pid, &cwd);
    let target = Target {
        agent: Agent::Claude,
        pid,
        name: "claude".into(),
        argv: Host::argv(pid),
        cwd: cwd.to_str().unwrap().into(),
        root: None,
        terminal: "t9".into(),
    };
    let claim = claim(&target, &proved, "p1", "t9").unwrap();
    let core = core_for(&claim);
    let mut live = json!({
        "address": "t9", "state": "live", "pid": 100,
        "foreground": {"pid": pid, "name": "claude", "argv": Host::argv(pid), "cwd": cwd},
        "status": {"state": "working"},
        "_phone_start": Host::start(pid),
    });
    let (code, out) = report(&host, &core, &live);
    assert_eq!(code, Some(0), "{out}");
    let (pane, proc) = out.split_once("\n@@proc\n").unwrap();
    let pane: Value = serde_json::from_str(pane).unwrap();
    let proc: Value = serde_json::from_str(proc).unwrap();
    // Exactly what `identity()` reads from Herdr's own reports.
    assert_eq!(pane["result"]["pane"]["agent_session"]["value"], UUID_A);
    assert_eq!(pane["result"]["pane"]["agent_session"]["kind"], "id");
    assert_eq!(pane["result"]["pane"]["agent_status"], "working");
    assert_eq!(proc["result"]["process_info"]["shell_pid"], 100);
    assert_eq!(
        proc["result"]["process_info"]["foreground_processes"][0]["pid"],
        pid
    );
    assert_eq!(
        transcript::parse_instance(Some(0), format!("@@pane\n{out}").as_bytes()).unwrap(),
        Some(claim.identity.clone())
    );

    // Another process in the foreground, or a start that is not the proved one.
    let mut other = live.clone();
    other["foreground"]["pid"] = json!(pid + 1);
    assert_eq!(report(&host, &core, &other).0, Some(5));
    live["_phone_start"] = json!(Host::start(pid) + 1);
    assert_eq!(report(&host, &core, &live).0, Some(5));
    live["_phone_start"] = json!(Host::start(pid));
    // A finished terminal.
    let mut finished = live.clone();
    finished["state"] = json!("finished");
    assert_eq!(report(&host, &core, &finished).0, Some(5));
    // The agent moved to another session: the proof no longer names this one.
    fs::remove_file(&file).unwrap();
    let moved = host.write(&format!(".claude/projects/-w/{UUID_B}.jsonl"), "{}\n");
    let _ = moved;
    assert_eq!(report(&host, &core, &live).0, Some(5));
}

fn slug(path: &Path) -> String {
    path.to_str()
        .unwrap()
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() { c } else { '-' })
        .collect()
}

#[test]
fn a_bare_qwen_takes_the_one_journal_of_its_folder_written_since_it_started() {
    let mut host = Host::new();
    let cwd = host.work("qwen");
    let pid = host.spawn("qwen", &cwd, None, false);
    let chats = format!(".qwen/projects/{}/chats", slug(&cwd));
    assert_eq!(
        host.prove(Agent::Qwen, pid, &cwd),
        Outcome::Refused(Why::Unproven)
    );
    let journal = host.write(&format!("{chats}/{UUID_A}.jsonl"), "{}\n");
    let proved = host.proved(Agent::Qwen, pid, &cwd);
    assert_eq!(
        (proved.value.as_str(), proved.proof.as_str()),
        (UUID_A, "cwd")
    );
    // Another journal of this folder written since: which one is not known.
    host.write(&format!("{chats}/{UUID_B}.jsonl"), "{}\n");
    assert_eq!(
        host.prove(Agent::Qwen, pid, &cwd),
        Outcome::Refused(Why::Ambiguous)
    );
    fs::remove_file(host.path(&format!("{chats}/{UUID_B}.jsonl"))).unwrap();
    // A journal older than the process is not its own.
    let old = std::time::SystemTime::now() - Duration::from_secs(86_400);
    fs::File::options()
        .write(true)
        .open(&journal)
        .unwrap()
        .set_modified(old)
        .unwrap();
    assert_eq!(
        host.prove(Agent::Qwen, pid, &cwd),
        Outcome::Refused(Why::Unproven)
    );
    // A second qwen in the folder makes even a fresh journal ambiguous.
    host.write(&format!("{chats}/{UUID_A}.jsonl"), "{}\n");
    let _other = host.spawn("qwen", &cwd, None, false);
    assert_eq!(
        host.prove(Agent::Qwen, pid, &cwd),
        Outcome::Refused(Why::Ambiguous)
    );
}

#[test]
fn a_bare_kimi_takes_the_one_session_bound_to_its_folder_written_since_it_started() {
    let mut host = Host::new();
    let cwd = host.work("kimi");
    let elsewhere = host.work("elsewhere");
    let pid = host.spawn("kimi", &cwd, None, false);
    let session = |id: &str, folder: &Path| {
        host.write(
            &format!(".kimi-code/sessions/b1/{id}/state.json"),
            &json!({"cwd": folder}).to_string(),
        );
        host.write(
            &format!(".kimi-code/sessions/b1/{id}/agents/main/wire.jsonl"),
            "{}\n",
        );
    };
    session("session_other", &elsewhere);
    assert_eq!(
        host.prove(Agent::Kimi, pid, &cwd),
        Outcome::Refused(Why::Unproven),
        "a session of another folder is not this one's"
    );
    session("session_mine", &cwd);
    let proved = host.proved(Agent::Kimi, pid, &cwd);
    assert_eq!(
        (proved.value.as_str(), proved.proof.as_str()),
        ("session_mine", "cwd")
    );
    session("session_second", &cwd);
    assert_eq!(
        host.prove(Agent::Kimi, pid, &cwd),
        Outcome::Refused(Why::Ambiguous)
    );
}

/// A stand-in server: registers itself like `opencode serve --service` and
/// lists the sessions in `sessions.json`.
const SERVER: &str = r#"
import http.server, json, os, sys
home = os.environ['HOME']
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        body = json.dumps(json.load(open(home + '/sessions.json'))).encode()
        self.send_response(200); self.send_header('Content-Type', 'application/json'); self.end_headers(); self.wfile.write(body)
    def log_message(self, *a): pass
server = http.server.HTTPServer(('127.0.0.1', 0), H)
os.makedirs(home + '/.local/state/' + sys.argv[1], exist_ok=True)
path = home + '/.local/state/' + sys.argv[1] + '/' + sys.argv[2]
open(path, 'w').write(json.dumps({'url': 'http://127.0.0.1:%d' % server.server_port, 'pid': os.getpid(), 'username': 'u', 'password': 'p'}))
os.chmod(path, 0o600)
server.serve_forever()
"#;

#[test]
fn a_bare_opencode_or_kilo_takes_the_one_fresh_session_its_panes_own_server_has_for_the_folder() {
    for (agent, flavor, registration) in [
        (Agent::OpenCode, "opencode", "service.json"),
        (Agent::Kilo, "kilo", "daemon.json"),
    ] {
        let mut host = Host::new();
        let cwd = host.work(flavor);
        // `sh` is the pane's shell: the server and the TUI both run under it.
        host.write("server.py", SERVER);
        let exe = host.program(flavor);
        let shell = Command::new("/bin/sh")
            .arg("-c")
            .arg(format!(
                "python3 {} {flavor} {registration} & {} 300 & wait",
                host.path("server.py").display(),
                exe.display()
            ))
            .current_dir(&cwd)
            .env("HOME", host.home.path())
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .process_group(0)
            .spawn()
            .unwrap();
        let root = shell.id();
        host.children.push(shell);
        let registered = host.path(&format!(".local/state/{flavor}/{registration}"));
        wait_for("the server's registration", || registered.exists());
        wait_for("the TUI", || child_named(root, flavor).is_some());
        let children = fs::read_to_string(format!("/proc/{root}/task/{root}/children")).unwrap();
        let tui = children
            .split_whitespace()
            .filter_map(|pid| pid.parse::<u32>().ok())
            .find(|pid| {
                Host::argv(*pid)
                    .first()
                    .is_some_and(|arg| arg.ends_with(flavor))
            })
            .unwrap();
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_millis() as u64;
        fn listing(host: &Host, sessions: Value) {
            host.write("sessions.json", &sessions.to_string());
        }
        let mine = |id: &str| json!({"id": id, "directory": cwd, "time": {"created": now, "updated": now}});
        let list = |sessions: Vec<Value>| {
            if flavor == "opencode" {
                json!({"data": sessions, "cursor": {}})
            } else {
                json!(sessions)
            }
        };
        listing(&host, list(vec![mine("ses_one")]));
        let proved = match host.prove_under(agent, tui, &cwd, root) {
            Outcome::Proved(proved) => proved,
            other => panic!("{flavor}: {other:?}"),
        };
        assert_eq!(
            (proved.value.as_str(), proved.proof.as_str()),
            ("ses_one", "server")
        );
        // Two top-level sessions of the folder: the server does not say which the TUI shows.
        listing(&host, list(vec![mine("ses_one"), mine("ses_two")]));
        assert_eq!(
            host.prove_under(agent, tui, &cwd, root),
            Outcome::Refused(Why::Ambiguous)
        );
        // A sub-session, another folder's session and a stale one never count.
        let mut sub = mine("ses_sub");
        sub["parentID"] = json!("ses_one");
        let mut stale = mine("ses_old");
        stale["time"] = json!({"created": 1, "updated": 1});
        let mut far = mine("ses_far");
        far["directory"] = json!("/elsewhere");
        listing(&host, list(vec![mine("ses_one"), sub, stale, far]));
        let proved = host.proved_under(agent, tui, &cwd, root);
        assert_eq!(proved.value, "ses_one");
        // Not this pane's server: another root.
        assert_eq!(
            host.prove_under(agent, tui, &cwd, tui),
            Outcome::Refused(Why::Unproven)
        );
    }
}

const GEN: &str = "0123456789abcdef0123456789abcdef";

impl Host {
    /// `node <dir>/gemini`: Herdline's owned launcher, as Herdr's argv shows it.
    fn spawn_launcher(&mut self, cwd: &Path) -> u32 {
        let script = self.write("launcher/gemini", "setTimeout(() => {}, 1e9);\n");
        let child = Command::new("node")
            .arg(script)
            .current_dir(cwd)
            .env("HOME", self.home.path())
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .process_group(0)
            .spawn()
            .unwrap();
        let pid = child.id();
        self.children.push(child);
        wait_for("node", || is_running(pid, "node"));
        pid
    }

    /// What the launcher and its hook leave for terminal `t9`.
    fn sidecar(&self, pid: u32, nonce: &str, session: Option<&str>) {
        let write = |name: &str, text: &str| {
            let path = self.write(&format!("run/herdline-gemini/{name}"), text);
            fs::set_permissions(&path, fs::Permissions::from_mode(0o600)).unwrap();
        };
        write(
            "core:t9.json",
            &json!({"pid": pid, "nonce": nonce}).to_string(),
        );
        if let Some(session) = session {
            write(&format!("core:t9.{nonce}.session"), session);
        }
    }
}

#[test]
fn a_herdline_launched_gemini_is_named_by_the_sidecar_of_its_terminal() {
    let mut host = Host::new();
    let cwd = host.work("gemini");
    let pid = host.spawn_launcher(&cwd);
    // Launched, no SessionStart yet.
    host.sidecar(pid, GEN, None);
    assert_eq!(
        host.prove(Agent::Gemini, pid, &cwd),
        Outcome::Refused(Why::Unproven)
    );
    host.sidecar(pid, GEN, Some(UUID_A));
    let proved = host.proved(Agent::Gemini, pid, &cwd);
    assert_eq!(
        (proved.value.as_str(), proved.proof.as_str()),
        (UUID_A, "sidecar")
    );
    // /new: the hook published another session for the same launch.
    host.sidecar(pid, GEN, Some(UUID_B));
    assert_eq!(host.proved(Agent::Gemini, pid, &cwd).value, UUID_B);
    // A sidecar of another launcher (a reused terminal), or one that is not private.
    host.sidecar(pid + 1, GEN, Some(UUID_A));
    assert_eq!(
        host.prove(Agent::Gemini, pid, &cwd),
        Outcome::Refused(Why::Unproven)
    );
    host.sidecar(pid, GEN, Some(UUID_A));
    fs::set_permissions(
        host.path("run/herdline-gemini/core:t9.json"),
        fs::Permissions::from_mode(0o644),
    )
    .unwrap();
    assert_eq!(
        host.prove(Agent::Gemini, pid, &cwd),
        Outcome::Refused(Why::Unproven)
    );
}

#[test]
fn a_gemini_that_is_not_the_launcher_has_no_session_whatever_its_files_say() {
    let mut host = Host::new();
    let cwd = host.work("gemini");
    // Right sidecar, wrong process: a gemini started without the owned launcher.
    let plain = host.spawn("gemini", &cwd, None, false);
    host.sidecar(plain, GEN, Some(UUID_A));
    assert_eq!(
        host.prove(Agent::Gemini, plain, &cwd),
        Outcome::Refused(Why::Unproven)
    );
}

#[test]
fn the_gemini_report_carries_the_tokens_and_start_its_reader_proves_again() {
    let mut host = Host::new();
    let cwd = host.work("gemini");
    let pid = host.spawn_launcher(&cwd);
    host.sidecar(pid, GEN, Some(UUID_A));
    let proved = host.proved(Agent::Gemini, pid, &cwd);
    let target = Target {
        agent: Agent::Gemini,
        pid,
        name: "node".into(),
        argv: Host::argv(pid),
        cwd: cwd.to_str().unwrap().into(),
        root: None,
        terminal: "t9".into(),
    };
    let claim = claim(&target, &proved, "p1", "t9").unwrap();
    assert_eq!(claim.identity.source, "user:gemini-session");
    let core = core_for(&claim);
    let live = json!({
        "address": "t9", "state": "live", "pid": 100,
        "foreground": {"pid": pid, "name": "node", "argv": Host::argv(pid), "cwd": cwd},
        "_phone_start": Host::start(pid),
    });
    let (code, out) = report(&host, &core, &live);
    assert_eq!(code, Some(0), "{out}");
    let (pane, _) = out.split_once("\n@@proc\n").unwrap();
    let pane: Value = serde_json::from_str(pane).unwrap();
    assert_eq!(pane["result"]["pane"]["tokens"]["hl_gemini_id"], UUID_A);
    assert_eq!(pane["result"]["pane"]["tokens"]["hl_gemini_gen"], GEN);
    assert_eq!(
        pane["result"]["pane"]["tokens"]["hl_gemini_pid"],
        pid.to_string()
    );
    assert_eq!(pane["result"]["pane"]["sidecar"], "core:t9");
    // Read back exactly as the reader's own identity rules do.
    let identity = transcript::parse_instance(Some(0), format!("@@pane\n{out}").as_bytes())
        .unwrap()
        .unwrap();
    assert_eq!(identity, claim.identity);
    // The session moved on: the claim no longer holds.
    host.sidecar(pid, GEN, Some(UUID_B));
    assert_eq!(report(&host, &core, &live).0, Some(5));
}
