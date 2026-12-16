use super::*;
use crate::agent::Agent;
use control::ControlOp;
use std::{
    fs,
    io::{BufRead, BufReader, Write},
    os::unix::{fs::PermissionsExt, net::UnixListener},
    path::{Path, PathBuf},
    process::Command,
    thread,
};

const SESSION_FILE: &str = "/home/u/.omp/agent/sessions/-work/s.jsonl";
const PID: u32 = 42;
const ID: &str = "0b5d3c1e-8f2a-4c6d-9e7b-1a2b3c4d5e6f";
const NONCE: &str = "n0nce-0123456789abcdef";

fn pane_json() -> String {
    json!({"id": "cli:pane:get", "result": {"pane": {
        "agent": "omp",
        "agent_session": {"agent": "omp", "kind": "path", "source": "herdr:omp", "value": SESSION_FILE},
        "agent_status": "working",
        "pane_id": "w1:p1",
        "terminal_id": "term_1",
    }, "type": "pane_info"}})
    .to_string()
}

const PROCESS: &str = r#"{"result":{"process_info":{"foreground_processes":[{"name":"omp","pid":42}],"pane_id":"w1:p1","shell_pid":7}}}"#;

fn expected() -> Identity {
    Identity {
        pane_id: "w1:p1".into(),
        terminal_id: "term_1".into(),
        pid: Some(PID),
        path: SESSION_FILE.into(),
        ..Identity::default()
    }
}

/// A scratch host: a fake Herdr, the exec shell's runtime directory (its
/// `$XDG_RUNTIME_DIR`, or none), and a fake `/run/user` root.
struct Host {
    home: tempfile::TempDir,
    xdg: std::cell::RefCell<Option<PathBuf>>,
}

impl Host {
    fn new() -> Self {
        let home = tempfile::tempdir().unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        let bin = home.path().join(".local/bin");
        fs::create_dir_all(&bin).unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        fs::write(home.path().join("pane.json"), pane_json()).unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        fs::write(home.path().join("proc.json"), PROCESS).unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        let herdr = bin.join("herdr");
        fs::write(
            &herdr,
            "#!/bin/sh\ncase \"$*\" in *process-info*) cat \"$HOME/proc.json\";; *) cat \"$HOME/pane.json\";; esac\necho\n",
        ).unwrap_or_else(|error| panic!("{}: {:?}", "valid test fixture or expected ingress reply", error));
        fs::set_permissions(&herdr, fs::Permissions::from_mode(0o755)).unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        let host = Self {
            xdg: std::cell::RefCell::new(None),
            home,
        };
        host.xdg.replace(Some(host.runtime()));
        fs::create_dir_all(host.runtime()).unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        host
    }

    fn runtime(&self) -> PathBuf {
        self.home.path().join("run")
    }

    fn dir(&self) -> PathBuf {
        self.runtime().join(DIR_NAME)
    }

    /// A fallback `/run/user` root, with this user's directory in it.
    fn run_user(&self) -> PathBuf {
        self.home.path().join("run-user")
    }

    fn uid() -> String {
        let output = Command::new("id")
            .arg("-u")
            .output()
            .unwrap_or_else(|error| {
                panic!(
                    "{}: {:?}",
                    "valid test fixture or expected ingress reply", error
                )
            });
        String::from_utf8_lossy(&output.stdout).trim().to_owned()
    }

    /// The directory the extension makes, private.
    fn publish_dir(&self) -> PathBuf {
        let dir = self.dir();
        fs::create_dir_all(&dir).unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        fs::set_permissions(&dir, fs::Permissions::from_mode(0o700)).unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        dir
    }

    /// The sidecar the extension writes for session `sid`.
    fn publish(&self, sid: &str, sidecar: &Value) -> PathBuf {
        let path = self.publish_dir().join(format!("{sid}-{PID}.json"));
        fs::write(&path, sidecar.to_string()).unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        fs::set_permissions(&path, fs::Permissions::from_mode(0o600)).unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        path
    }

    /// The exec shell's environment, as [`Host::sh`] sets it.
    fn env(&self) -> Vec<(String, String)> {
        let bin = self.home.path().join(".local/bin");
        let mut env = vec![
            ("HOME".to_owned(), self.home.path().display().to_string()),
            (
                "PATH".to_owned(),
                format!("{}:/usr/bin:/bin", bin.display()),
            ),
        ];
        env.extend(
            self.xdg
                .borrow()
                .iter()
                .map(|dir| ("XDG_RUNTIME_DIR".to_owned(), dir.display().to_string())),
        );
        env
    }

    fn sh(&self, script: &str) -> (Option<u32>, Vec<u8>) {
        let bin = self.home.path().join(".local/bin");
        let output = Command::new("/bin/sh")
            .arg("-c")
            .arg(script)
            .env("HOME", self.home.path())
            .env("PATH", format!("{}:/usr/bin:/bin", bin.display()))
            .env_remove("XDG_RUNTIME_DIR")
            .envs(
                self.xdg
                    .borrow()
                    .iter()
                    .map(|dir| ("XDG_RUNTIME_DIR", dir.clone())),
            )
            .output()
            .unwrap_or_else(|error| {
                panic!(
                    "{}: {:?}",
                    "valid test fixture or expected ingress reply", error
                )
            });
        let status = output
            .status
            .code()
            .and_then(|code| u32::try_from(code).ok());
        (status, output.stdout)
    }

    fn discover(&self, expected: &Identity) -> Discovery {
        let run_user = self.run_user();
        let (status, bytes) = self.sh(&discovery_script(
            transcript::BackendSource::Herdr("lab"),
            "w1:p1",
            PID,
            run_user
                .to_str()
                .unwrap_or_else(|| panic!("{}", "valid test fixture or expected ingress reply")),
        ));
        parse_discovery(status, &bytes, expected)
    }
}

fn sidecar_json(sid: &str) -> Value {
    json!({"v": 1, "sessionId": sid, "sessionFile": SESSION_FILE, "pid": PID, "nonce": NONCE})
}

#[test]
fn only_the_shells_own_runtime_directory_is_looked_in() {
    let host = Host::new();
    // The extension published in the shell's $XDG_RUNTIME_DIR: found.
    host.publish("s1", &sidecar_json("s1"));
    assert!(
        matches!(host.discover(&expected()), Discovery::Found(_)),
        "{:?}",
        host.discover(&expected())
    );

    // The shell names another runtime directory: the agent's endpoint is
    // not looked for anywhere else, so it is absent and the pane route is used.
    let other = host.home.path().join("other-run");
    fs::create_dir_all(&other).unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    host.xdg.replace(Some(other));
    assert_eq!(host.discover(&expected()), Discovery::Absent);

    // No $XDG_RUNTIME_DIR: /run/user/<uid> is used, and only it.
    host.xdg.replace(None);
    assert_eq!(host.discover(&expected()), Discovery::Absent);
    let fallback = host.run_user().join(Host::uid());
    fs::create_dir_all(
        fallback
            .parent()
            .unwrap_or_else(|| panic!("{}", "valid test fixture or expected ingress reply")),
    )
    .unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    std::os::unix::fs::symlink(host.runtime(), &fallback).unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    assert!(matches!(host.discover(&expected()), Discovery::Found(_)));

    // A runtime path that is not a plain absolute path refuses.
    host.xdg.replace(Some(PathBuf::from("run/relative")));
    assert_eq!(host.discover(&expected()), Discovery::Unusable("runtime"));
}

#[test]
fn no_extension_directory_or_no_sidecar_for_this_pid_is_absent() {
    let host = Host::new();
    assert_eq!(host.discover(&expected()), Discovery::Absent);
    // Another OMP's endpoint in the same directory is not this one's.
    let other = host.publish_dir().join("s1-77.json");
    fs::write(&other, "{}").unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    assert_eq!(host.discover(&expected()), Discovery::Absent);
}

#[test]
fn an_endpoint_that_is_there_but_not_private_refuses_instead_of_falling_back() {
    let host = Host::new();
    let sidecar = host.publish("s1", &sidecar_json("s1"));
    fs::set_permissions(host.dir(), fs::Permissions::from_mode(0o755)).unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    assert_eq!(host.discover(&expected()), Discovery::Unusable("dir"));

    fs::set_permissions(host.dir(), fs::Permissions::from_mode(0o700)).unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    fs::set_permissions(&sidecar, fs::Permissions::from_mode(0o644)).unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    assert_eq!(host.discover(&expected()), Discovery::Unusable("sidecar"));
}

#[test]
fn a_linked_sidecar_is_not_trusted() {
    let host = Host::new();
    let real = host.home.path().join("elsewhere.json");
    fs::write(&real, sidecar_json("s1").to_string()).unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    fs::set_permissions(&real, fs::Permissions::from_mode(0o600)).unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    std::os::unix::fs::symlink(&real, host.publish_dir().join(format!("s1-{PID}.json")))
        .unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
    assert_eq!(host.discover(&expected()), Discovery::Unusable("sidecar"));
}

#[test]
fn two_sidecars_for_one_pid_are_ambiguous() {
    let host = Host::new();
    host.publish("s1", &sidecar_json("s1"));
    host.publish("s2", &sidecar_json("s2"));
    assert_eq!(host.discover(&expected()), Discovery::Unusable("many"));
}

#[test]
fn a_private_sidecar_for_this_instance_names_its_socket() {
    let host = Host::new();
    let path = host.publish("s1", &sidecar_json("s1"));
    let Discovery::Found(endpoint) = host.discover(&expected()) else {
        panic!("endpoint not found");
    };
    assert_eq!(
        endpoint.sidecar,
        path.to_str()
            .unwrap_or_else(|| panic!("test path is UTF-8"))
    );
    assert_eq!(
        endpoint.socket,
        host.dir()
            .join(format!("s1-{PID}.sock"))
            .to_str()
            .unwrap_or_else(|| panic!("test path is UTF-8"))
    );
    assert_eq!(endpoint.nonce, NONCE);
    assert_eq!(endpoint.session_id, "s1");
}

#[test]
fn another_instance_in_the_pane_is_refused_before_any_endpoint_is_used() {
    let host = Host::new();
    host.publish("s1", &sidecar_json("s1"));
    let mut draft_for = expected();
    draft_for.terminal_id = "term_0".into();
    assert_eq!(
        host.discover(&draft_for),
        Discovery::Refused(Refusal::AgentRestarted)
    );
}

#[test]
fn a_sidecar_from_another_version_session_or_process_is_unusable() {
    let mut newer = sidecar_json("s1");
    newer["v"] = json!(2);
    assert_eq!(sidecar_at("s1", &newer), Discovery::Unusable("version"));

    let mut switched = sidecar_json("s1");
    switched["sessionFile"] = json!("/home/u/.omp/agent/sessions/-work/t.jsonl");
    assert_eq!(
        sidecar_at("s1", &switched),
        Discovery::Unusable("session_file")
    );

    let mut other = sidecar_json("s1");
    other["pid"] = json!(43);
    assert_eq!(sidecar_at("s1", &other), Discovery::Unusable("sidecar"));

    // The file's name and the session it claims must agree.
    assert_eq!(
        sidecar_at("s2", &sidecar_json("s1")),
        Discovery::Unusable("sidecar")
    );
}

#[test]
fn an_extension_on_an_omp_without_its_hooks_says_so() {
    let mut sidecar = sidecar_json("s1");
    sidecar["unsupported"] = json!(["getQueuedMessages", "bad name\n"]);
    assert_eq!(
        sidecar_at("s1", &sidecar),
        Discovery::Unsupported(vec!["getQueuedMessages".into()])
    );
}

#[test]
fn a_stop_goes_to_the_endpoint_only_where_its_sidecar_offers_abort() {
    let Discovery::Found(older) = sidecar_at("s1", &sidecar_json("s1")) else {
        panic!("an older sidecar is still usable")
    };
    assert!(older.ops.is_empty());
    let mut newer = sidecar_json("s1");
    newer["ops"] = json!(["abort", "bad op\n"]);
    let Discovery::Found(offers) = sidecar_at("s1", &newer) else {
        panic!("a sidecar with ops is usable")
    };
    assert_eq!(offers.ops, vec!["abort".to_owned()]);
    // The endpoint's word, kept as Chat reads it: whether a turn was running.
    assert_eq!(
        answer_reply(Op::Abort, ID, None, &json!({"id": ID, "aborted": true})).as_deref(),
        Some(r#"{"aborted":true,"endpoint":"live"}"#)
    );
    assert_eq!(answer_reply(Op::Abort, ID, None, &json!({"id": ID})), None);
    // Only a live answer may have stopped anything; the rest let the pane's key try.
    assert!(Reply::of(r#"{"endpoint":"live","aborted":false}"#.into()).reached());
    assert!(!Reply::of(r#"{"endpoint":"unsupported","missing":["abort"]}"#.into()).reached());
    assert!(!Reply::of(r#"{"endpoint":"absent"}"#.into()).reached());
}

fn sidecar_at(name: &str, value: &Value) -> Discovery {
    sidecar(
        &format!("/run/user/1/{DIR_NAME}/{name}-{PID}.json"),
        &value.to_string(),
        PID,
        SESSION_FILE,
    )
}

/// An endpoint in `host` with a real socket served by `serve`, which gets
/// the one line the client sent.
fn served(
    host: &Host,
    serve: impl FnOnce(String, &mut std::os::unix::net::UnixStream) + Send + 'static,
) -> (Endpoint, thread::JoinHandle<()>) {
    let sidecar = host.publish("s1", &sidecar_json("s1"));
    let socket = host.dir().join(format!("s1-{PID}.sock"));
    let listener = UnixListener::bind(&socket).unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    fs::set_permissions(&socket, fs::Permissions::from_mode(0o600)).unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    let server = thread::spawn(move || {
        let (mut stream, _) = listener.accept().unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        let mut line = String::new();
        BufReader::new(
            stream
                .try_clone()
                .unwrap_or_else(|error| panic!("{}: {:?}", "clone the test socket", error)),
        )
        .read_line(&mut line)
        .unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        serve(line, &mut stream);
    });
    (endpoint(&sidecar, &socket), server)
}

fn endpoint(sidecar: &Path, socket: &Path) -> Endpoint {
    Endpoint {
        sidecar: sidecar
            .to_str()
            .unwrap_or_else(|| panic!("{}", "valid test fixture or expected ingress reply"))
            .into(),
        socket: socket
            .to_str()
            .unwrap_or_else(|| panic!("{}", "valid test fixture or expected ingress reply"))
            .into(),
        content: fs::read_to_string(sidecar).unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        }),
        session_id: "s1".into(),
        session_file: SESSION_FILE.into(),
        pid: PID,
        nonce: NONCE.into(),
        ops: Vec::new(),
        caps: Vec::new(),
    }
}

fn exchange(host: &Host, endpoint: &Endpoint, line: &str) -> Exchange {
    claimed_exchange(host, endpoint, line, None)
}

fn claimed_exchange(host: &Host, endpoint: &Endpoint, line: &str, claim: Option<&str>) -> Exchange {
    let exec = Exec::local(host.env());
    super::exchange(&exec, endpoint, line, ID, claim, Wait::Long)
        .unwrap_or_else(|error| panic!("exchange ran: {error}"))
}

#[test]
fn a_read_of_a_stuck_endpoint_gives_up_soon_and_frees_its_slot() {
    // An OMP that takes the connection and never answers (stopped): a poll must not hold an
    // exec slot for the send's long wait, or a send behind it never leaves.
    let host = Host::new();
    let (endpoint, _server) = served(&host, |_, _| thread::sleep(Duration::from_secs(30)));
    let exec = Exec::local(host.env());
    let line = json!({"v": 1, "id": ID, "op": "status"}).to_string();
    let started = Instant::now();
    let answer = super::exchange(&exec, &endpoint, &line, ID, None, Wait::of(Op::State))
        .unwrap_or_else(|error| panic!("exchange ran: {error}"));
    assert_eq!(answer, Exchange::NoAnswer);
    assert!(started.elapsed() < Duration::from_secs(u64::from(READ_IDLE) + 4));
    assert_eq!(Wait::of(Op::Send), Wait::Long);
}

#[test]
fn one_exec_sends_only_after_the_panes_claim_held() {
    // The warm path: the claim's report and the exchange in one exec.
    let host = Host::new();
    let (tx, rx) = std::sync::mpsc::channel();
    let (endpoint, server) = served(&host, move |line, stream| {
        tx.send(line)
            .unwrap_or_else(|error| panic!("record request: {error}"));
        writeln!(
            stream,
            r#"{{"id":"{ID}","outcome":"accepted","state":{{"idle":false,"queued":[]}}}}"#
        )
        .unwrap_or_else(|error| panic!("answer: {error}"));
    });
    let line = json!({"v": 1, "id": ID, "op": "status"}).to_string();
    // A report that prints, as the claim checkers do, and holds.
    let held = claimed_exchange(&host, &endpoint, &line, Some("printf '@@pane\\n{}\\n'"));
    server.join().unwrap_or_else(|_| panic!("server ran"));
    assert_eq!(rx.recv().ok(), Some(format!("{line}\n")));
    let Exchange::Answer(answer) = held else {
        panic!("no answer: {held:?}");
    };
    assert_eq!(answer["outcome"], "accepted");

    // A claim that stops the report: nothing reaches the socket, and it says so.
    let host = Host::new();
    let (endpoint, _server) = served(&host, |_, _| panic!("a line was sent past a failed claim"));
    let failed = claimed_exchange(&host, &endpoint, &line, Some("printf '@@pane\\n'; exit 3"));
    assert_eq!(failed, Exchange::Unclaimed);
}

#[test]
fn a_claimed_exec_without_its_marks_is_never_read_as_unsent() {
    // Only the script's own word says nothing went; anything else may hide a send.
    assert_eq!(
        parse_claimed(Some(0), format!("@@unclaimed {ID}\n").as_bytes(), ID),
        Exchange::Unclaimed
    );
    assert_eq!(parse_claimed(None, b"", ID), Exchange::NoAnswer);
    assert_eq!(
        parse_claimed(Some(1), format!("@@unclaimed {ID}\n").as_bytes(), ID),
        Exchange::NoAnswer
    );
    assert_eq!(
        parse_claimed(Some(0), format!("@@claimed {ID}\n@@stale\n").as_bytes(), ID),
        Exchange::Stale
    );
}

#[test]
fn the_answer_is_the_line_naming_the_request_after_any_pushes() {
    let host = Host::new();
    let (tx, rx) = std::sync::mpsc::channel();
    let (endpoint, server) = served(&host, move |line, stream| {
        tx.send(line).unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        // A push and another request's answer come first; the client keeps
        // its side open until its own answer arrives.
        writeln!(stream, r#"{{"queue":[],"liveSteered":[]}}"#).unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        writeln!(
            stream,
            r#"{{"id":"11111111-2222-3333-4444-555555555555","outcome":"accepted"}}"#
        )
        .unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        writeln!(
            stream,
            r#"{{"id":"{ID}","outcome":"accepted","state":{{"idle":false,"queued":[]}}}}"#
        )
        .unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
    });
    let line = json!({"v": 1, "id": ID, "op": "status"}).to_string();
    let answer = exchange(&host, &endpoint, &line);
    server.join().unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    assert_eq!(
        rx.recv()
            .unwrap_or_else(|error| panic!("receive test request: {error}")),
        format!("{line}\n")
    );
    let Exchange::Answer(answer) = answer else {
        panic!("no answer: {answer:?}");
    };
    assert_eq!(answer["outcome"], "accepted");
}

#[test]
fn a_connection_closed_without_an_answer_is_no_answer() {
    let host = Host::new();
    let (endpoint, server) = served(&host, |_, _| {});
    let answer = exchange(&host, &endpoint, &json!({"v": 1, "id": ID}).to_string());
    server.join().unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    assert_eq!(answer, Exchange::NoAnswer);
}

#[test]
fn a_sidecar_replaced_since_discovery_sends_nothing() {
    let host = Host::new();
    let sidecar = host.publish("s1", &sidecar_json("s1"));
    let socket = host.dir().join(format!("s1-{PID}.sock"));
    let listener = UnixListener::bind(&socket).unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    fs::set_permissions(&socket, fs::Permissions::from_mode(0o600)).unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    let endpoint = endpoint(&sidecar, &socket);
    let mut restarted = sidecar_json("s1");
    restarted["nonce"] = json!("another-nonce-0123456789");
    host.publish("s1", &restarted);
    assert_eq!(exchange(&host, &endpoint, "{}"), Exchange::Stale);
    listener.set_nonblocking(true).unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    assert!(listener.accept().is_err(), "nothing may connect");
}

#[test]
fn a_socket_nobody_listens_on_sends_nothing() {
    let host = Host::new();
    let sidecar = host.publish("s1", &sidecar_json("s1"));
    let socket = host.dir().join(format!("s1-{PID}.sock"));
    // A crashed extension leaves its socket file behind.
    drop(UnixListener::bind(&socket).unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    }));
    fs::set_permissions(&socket, fs::Permissions::from_mode(0o600)).unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    assert_eq!(
        exchange(&host, &endpoint(&sidecar, &socket), "{}"),
        Exchange::Unreachable
    );
}

#[test]
fn only_a_refusal_with_its_reason_says_nothing_was_queued() {
    let reply = |answer: Value| -> Value {
        serde_json::from_str(
            &answer_reply(Op::Send, ID, None, &answer).unwrap_or_else(|| {
                panic!("{}", "ingress reply satisfies the expected protocol shape")
            }),
        )
        .unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        })
    };
    let refused = reply(json!({"id": ID, "outcome": "refused", "reason": "dialog_open"}));
    assert_eq!(refused["outcome"], "refused");
    assert_eq!(refused["reason"], "dialog_open");
    assert_eq!(
        reply(json!({"id": ID, "outcome": "refused"}))["outcome"],
        "uncertain"
    );
    assert_eq!(
        reply(json!({"id": ID, "outcome": "queued?"}))["outcome"],
        "uncertain"
    );
    assert_eq!(
        reply(json!({"id": ID, "outcome": "replayed"}))["outcome"],
        "replayed"
    );
    let admitted = reply(json!({"id": ID, "outcome": "admitted"}));
    assert_eq!(admitted["outcome"], "admitted");
    assert!(admitted.get("reason").is_none());
}

#[test]
fn the_queue_keeps_only_entries_of_the_documented_shape() {
    let answer = json!({"id": ID, "outcome": "uncertain", "state": {"idle": false, "queued": [
        {"requestId": ID, "text": "a", "queue": "steering"},
        {"requestId": null, "text": "from the desktop", "queue": "followUp"},
        {"requestId": ID, "text": "b", "queue": "elsewhere"},
        {"text": 3, "queue": "steering"},
    ]}});
    let reply: Value = serde_json::from_str(
        &answer_reply(Op::State, ID, None, &answer)
            .unwrap_or_else(|| panic!("{}", "ingress reply satisfies the expected protocol shape")),
    )
    .unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    assert_eq!(
        reply,
        json!({"endpoint": "live", "state": {"idle": false, "queued": [
            {"requestId": ID, "text": "a", "queue": "steering"},
            {"requestId": null, "text": "from the desktop", "queue": "followUp"},
        ]}})
    );
    assert!(answer_reply(Op::State, ID, None, &json!({"id": ID})).is_none());
}

#[test]
fn a_withdraw_answer_must_say_whether_it_withdrew() {
    let reply: Value = serde_json::from_str(
        &answer_reply(
            Op::Withdraw,
            ID,
            None,
            &json!({"id": ID, "withdrawn": true}),
        )
        .unwrap_or_else(|| panic!("{}", "ingress reply satisfies the expected protocol shape")),
    )
    .unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    assert_eq!(reply["withdrawn"], true);
    assert!(answer_reply(Op::Withdraw, ID, None, &json!({"id": ID})).is_none());
}

#[test]
fn the_dialog_snapshot_passes_through_as_omp_gave_it() {
    let dialogs = json!([{"dialogId": "d1", "kind": "form", "source": "ask", "form": {"fields": []}, "createdAt": 5}]);
    let reply: Value = serde_json::from_str(
        &answer_reply(
            Op::Dialogs,
            ID,
            None,
            &json!({"id": ID, "dialogs": dialogs}),
        )
        .unwrap_or_else(|| panic!("{}", "ingress reply satisfies the expected protocol shape")),
    )
    .unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    assert_eq!(reply, json!({"endpoint": "live", "dialogs": dialogs}));
    assert!(answer_reply(Op::Dialogs, ID, None, &json!({"id": ID})).is_none());
}

#[test]
fn a_dialog_submit_counts_only_for_the_dialog_it_named() {
    let answer =
        |dialog: &str, result: &str| json!({"id": ID, "dialogId": dialog, "result": result});
    for result in ["submitted", "not_open", "invalid", "kind_mismatch"] {
        let reply: Value = serde_json::from_str(
            &answer_reply(Op::DialogSubmit, ID, Some("d1"), &answer("d1", result)).unwrap_or_else(
                || panic!("{}", "ingress reply satisfies the expected protocol shape"),
            ),
        )
        .unwrap_or_else(|error| {
            panic!(
                "{}: {:?}",
                "valid test fixture or expected ingress reply", error
            )
        });
        assert_eq!(
            reply,
            json!({"endpoint": "live", "dialogId": "d1", "result": result})
        );
    }
    // Another dialog's answer, or a result OMP does not give, says nothing about this submit.
    assert!(answer_reply(Op::DialogSubmit, ID, Some("d1"), &answer("d2", "submitted")).is_none());
    assert!(answer_reply(Op::DialogSubmit, ID, Some("d1"), &answer("d1", "approved")).is_none());
}

fn attachment(kind: Kind, name: &str) -> Attachment {
    Attachment {
        kind,
        name: name.into(),
        path: format!("/home/u/.cache/herdline/attachments/x/{name}"),
        size: 1,
        sha256: String::new(),
        node: "n".into(),
        session: "lab".into(),
        boot: "b".into(),
        pane: "w1:p1".into(),
        instance: Some(expected()),
        at: None,
    }
}

fn request(text: &str, attachments: Vec<Attachment>, deliver_as: Option<DeliverAs>) -> Request {
    Request {
        op: Op::Send,
        node: "n".into(),
        session: "lab".into(),
        boot: "b".into(),
        pane: "w1:p1".into(),
        instance: expected(),
        id: ID.into(),
        text: text.into(),
        attachments,
        deliver_as,
        dialog_id: None,
        answer: None,
    }
}

#[test]
fn images_go_as_images_and_files_as_mentions() {
    let host_endpoint = endpoint_for_line();
    let line: Value = serde_json::from_str(&send_line(
        &request(
            "look",
            vec![
                attachment(Kind::Image, "a.jpg"),
                attachment(Kind::File, "notes.txt"),
            ],
            Some(DeliverAs::Steer),
        ),
        &host_endpoint,
        false,
    ))
    .unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    assert_eq!(
        line,
        json!({
            "v": 1,
            "id": ID,
            "instance": {"sessionId": "s1", "sessionFile": SESSION_FILE, "pid": PID, "nonce": NONCE},
            "text": "look @\"/home/u/.cache/herdline/attachments/x/notes.txt\"",
            "attachments": [{"path": "/home/u/.cache/herdline/attachments/x/a.jpg", "mimeType": "image/jpeg"}],
            "deliverAs": "steer",
        })
    );
}

#[test]
fn inline_images_follow_their_markers_even_when_the_second_was_pasted_first() -> Result<()> {
    let mut right = attachment(Kind::Image, "right.png");
    right.at = Some(5);
    let mut left = attachment(Kind::Image, "left.jpg");
    left.at = Some(2);
    let line: Value = serde_json::from_str(&send_line(
        &request("𐐀 и тут", vec![right, left], None),
        &endpoint_for_line(),
        true,
    ))?;
    assert_eq!(line["text"], "𐐀[Image #1] и [Image #2]тут");
    assert_eq!(line["attachments"][0]["mimeType"], "image/jpeg");
    assert_eq!(line["attachments"][1]["mimeType"], "image/png");
    Ok(())
}

#[test]
fn a_photo_alone_is_sent_with_empty_text() {
    let line: Value = serde_json::from_str(&send_line(
        &request("", vec![attachment(Kind::Image, "a.png")], None),
        &endpoint_for_line(),
        false,
    ))
    .unwrap_or_else(|error| {
        panic!(
            "{}: {:?}",
            "valid test fixture or expected ingress reply", error
        )
    });
    assert_eq!(line["text"], "");
    assert_eq!(line["deliverAs"], "auto");
    assert_eq!(line["attachments"][0]["mimeType"], "image/png");
}

fn endpoint_for_line() -> Endpoint {
    Endpoint {
        sidecar: String::new(),
        socket: String::new(),
        content: String::new(),
        session_id: "s1".into(),
        session_file: SESSION_FILE.into(),
        pid: PID,
        nonce: NONCE.into(),
        ops: Vec::new(),
        caps: Vec::new(),
    }
}

/// [`NATIVE_HOST`] with `args` and `input` on stdin.
#[allow(clippy::unwrap_used)]
fn python_with_stdin(args: &[&str], input: &str) -> std::process::Output {
    let mut child = Command::new("python3")
        .args(["-c", NATIVE_HOST])
        .args(args)
        .stdin(std::process::Stdio::piped())
        .stdout(std::process::Stdio::piped())
        .spawn()
        .unwrap();
    child
        .stdin
        .take()
        .unwrap()
        .write_all(input.as_bytes())
        .unwrap();
    child.wait_with_output().unwrap()
}

/// Run [`NATIVE_HOST`] for `op` against `state` and answer it as a host at `port` would.
#[allow(clippy::unwrap_used)]
fn native_host_run(
    state: &Path,
    pid: &str,
    op: &str,
    text: &str,
    listener: std::net::TcpListener,
    answer: Value,
) -> (Option<i32>, String, Vec<Value>) {
    let server = thread::spawn(move || {
        let (stream, _) = listener.accept().unwrap();
        let mut reader = BufReader::new(stream.try_clone().unwrap());
        let mut got = Vec::new();
        for _ in 0..2 {
            let mut line = String::new();
            reader.read_line(&mut line).unwrap();
            got.push(serde_json::from_str::<Value>(&line).unwrap());
        }
        let mut stream = stream;
        // A snapshot and an unrelated push come first, as from a real host.
        writeln!(stream, "{}", json!({"t": "snapshot", "surfaces": []})).unwrap();
        writeln!(stream, "{}", json!({"t": "status", "status": "idle"})).unwrap();
        writeln!(stream, "{answer}").unwrap();
        got
    });
    let input = json!({"text": text, "images": ["/home/u/.cache/herdline/attachments/x/a.png"]})
        .to_string();
    let output = python_with_stdin(&[&state.to_string_lossy(), pid, ID, op], &input);
    (
        output.status.code(),
        String::from_utf8_lossy(&output.stdout).into_owned(),
        server.join().unwrap(),
    )
}

#[test]
#[allow(clippy::unwrap_used)]
fn the_omp_native_host_takes_a_prompt_only_for_the_omp_it_runs() {
    let dir = tempfile::tempdir().unwrap();
    let state = dir.path().join("lab1.json");
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    fs::write(
        &state,
        json!({"port": port, "token": "tok", "pid": 7, "omp": PID}).to_string(),
    )
    .unwrap();
    let answer = json!({"t": "prompt", "id": ID, "ok": true});
    let (code, out, got) = native_host_run(
        &state,
        &PID.to_string(),
        "prompt",
        "привет\nмир",
        listener,
        answer.clone(),
    );
    assert_eq!(code, Some(0));
    assert_eq!(serde_json::from_str::<Value>(&out).unwrap(), answer);
    // The token first, then the prompt with its text whole and its images.
    assert_eq!(got[0], json!({"t": "auth", "token": "tok"}));
    assert_eq!(
        got[1],
        json!({"t": "prompt", "id": ID, "text": "привет\nмир", "images": ["/home/u/.cache/herdline/attachments/x/a.png"]})
    );

    // A state file naming another OMP: nothing is sent, and the caller hears it went nowhere.
    let output = python_with_stdin(
        &[&state.to_string_lossy(), "43", ID, "prompt"],
        r#"{"text":"x","images":[]}"#,
    );
    assert_eq!(output.status.code(), Some(3));
    assert!(output.stdout.is_empty());
}

#[test]
fn the_omp_native_host_reads_an_omp_that_has_not_turned_yet_as_idle() {
    // omp 19 before its first turn: its host says `?` and not idle; omp 18 says idle.
    let state = |status: &str, idle: bool| json!({"t": "state", "ok": true, "status": status, "idle": idle});
    assert!(host_idle(&state("?", false)));
    assert!(host_idle(&state("", false)));
    assert!(host_idle(&state("state=idle:app=omp", true)));
    assert!(host_idle(&state("state=done:app=omp", true)));
    // A turn that runs, or waits on an answer, stays at work.
    assert!(!host_idle(&state("state=working:app=omp", false)));
    assert!(!host_idle(&state(
        "state=blocked:kind=question:app=omp:msg=V2hpY2g/",
        false
    )));
    // A host answer without a status: its own idle.
    assert!(!host_idle(
        &json!({"t": "state", "ok": true, "idle": false})
    ));
    assert!(host_idle(&json!({"t": "state", "ok": true, "idle": true})));
}

fn control_request(op: &str, extra: Value) -> Control {
    let mut request = json!({
        "op": op, "node": "n", "session": "lab", "boot": "b", "pane": "p1",
        "instance": expected(), "id": ID,
    });
    request
        .as_object_mut()
        .unwrap_or_else(|| panic!("an object"))
        .extend(extra.as_object().cloned().unwrap_or_default());
    serde_json::from_value(request).unwrap_or_else(|error| panic!("a control request: {error}"))
}

fn control_line(request: &Control) -> Option<Value> {
    let line = control::line(request, &endpoint_for_line())?;
    serde_json::from_str(&line).ok()
}

#[test]
fn a_sidecar_with_control_caps_serves_them_even_without_the_send_hooks() {
    let mut sidecar = sidecar_json("s1");
    sidecar["caps"] = json!(["commands", "models", "bad cap\n"]);
    let Discovery::Found(found) = sidecar_at("s1", &sidecar) else {
        panic!("found");
    };
    assert_eq!(found.caps, ["commands", "models"]);

    sidecar["unsupported"] = json!(["getQueuedMessages"]);
    let Discovery::Partial(found, missing) = sidecar_at("s1", &sidecar) else {
        panic!("partial");
    };
    assert_eq!(
        (found.caps.len(), missing),
        (2, vec!["getQueuedMessages".to_owned()])
    );

    // A broken nonce only matters where there is something to serve.
    sidecar["nonce"] = json!("short");
    assert_eq!(
        sidecar_at("s1", &sidecar),
        Discovery::Unsupported(vec!["getQueuedMessages".into()])
    );
}

#[test]
fn control_lines_name_the_instance_and_only_what_they_can_act_on() {
    let line = control_line(&control_request("models", json!({}))).unwrap_or_default();
    assert_eq!(
        line,
        json!({"v": 1, "id": ID, "op": "models", "instance": {
            "sessionId": "s1", "sessionFile": SESSION_FILE, "pid": PID, "nonce": NONCE}})
    );
    let set = control_line(&control_request(
        "set_model",
        json!({"provider": "anthropic", "model": "opus"}),
    ))
    .unwrap_or_default();
    assert_eq!(
        (&set["provider"], &set["model"], &set["op"]),
        (&json!("anthropic"), &json!("opus"), &json!("set_model"))
    );
    let level = control_line(&control_request("set_thinking", json!({"level": "high"})))
        .unwrap_or_default();
    assert_eq!(level["level"], "high");
    // A level OMP adds later goes through: the extension judges it.
    let newer = control_line(&control_request("set_thinking", json!({"level": "ultra"})))
        .unwrap_or_default();
    assert_eq!(newer["level"], "ultra");

    for bad in [
        control_request("set_model", json!({"provider": "anthropic"})),
        control_request("set_model", json!({"provider": "", "model": "x"})),
        control_request(
            "set_model",
            json!({"provider": "p", "model": "x".repeat(300)}),
        ),
        control_request("set_thinking", json!({})),
        control_request("set_thinking", json!({"level": ""})),
        control_request("set_thinking", json!({"level": "high\nx"})),
        control_request("set_thinking", json!({"level": "x".repeat(300)})),
    ] {
        assert_eq!(control_line(&bad), None, "{bad:?}");
    }
}

#[test]
fn a_command_line_carries_the_name_and_one_plain_argument_line_or_nothing() {
    let run = |extra: Value| control_line(&control_request("run_command", extra));
    assert_eq!(
        run(json!({"name": "new"})).unwrap_or_default(),
        json!({"v": 1, "id": ID, "op": "run_command", "name": "new", "instance": {
            "sessionId": "s1", "sessionFile": SESSION_FILE, "pid": PID, "nonce": NONCE}})
    );
    let with_args = run(json!({"name": "skill:tdd", "args": "the parser"})).unwrap_or_default();
    assert_eq!(
        (&with_args["name"], &with_args["args"]),
        (&json!("skill:tdd"), &json!("the parser"))
    );
    // An empty argument line is none: the extension types the bare command.
    assert_eq!(
        run(json!({"name": "new", "args": ""})).map(|l| l.get("args").cloned()),
        Some(None)
    );
    for bad in [
        json!({}),
        json!({"name": ""}),
        json!({"name": "new now"}),
        json!({"name": "../x"}),
        json!({"name": "/new"}),
        json!({"name": "n".repeat(65)}),
        // A newline would submit the line early in the terminal.
        json!({"name": "compact", "args": "a\nb"}),
        json!({"name": "compact", "args": "\u{1b}[A"}),
        json!({"name": "compact", "args": "x".repeat(8193)}),
    ] {
        assert_eq!(run(bad.clone()), None, "{bad}");
    }
}

#[test]
fn a_command_answer_is_ran_or_the_extensions_reason() {
    let reply = |answer: Value| -> Value {
        serde_json::from_str(&control::answer_reply(ControlOp::RunCommand, &answer))
            .unwrap_or_default()
    };
    assert_eq!(
        reply(json!({"id": ID, "ok": true, "junk": 1})),
        json!({"ok": true})
    );
    for reason in [
        "terminal_only",
        "composer_busy",
        "agent_working",
        "not_submitted",
        "unknown_command",
    ] {
        assert_eq!(
            reply(json!({"id": ID, "ok": false, "reason": reason})),
            json!({"ok": false, "reason": reason})
        );
    }
}

#[test]
fn control_answers_pass_on_only_the_shape_each_op_defines() {
    let reply = |op: ControlOp, answer: Value| -> Value {
        serde_json::from_str(&control::answer_reply(op, &answer)).unwrap_or_default()
    };
    let commands = json!([{"name": "review", "description": "", "source": "prompt"}]);
    assert_eq!(
        reply(
            ControlOp::Commands,
            json!({"id": ID, "ok": true, "commands": commands, "extra": 1})
        ),
        json!({"ok": true, "commands": commands})
    );
    assert_eq!(
        reply(
            ControlOp::Models,
            json!({"ok": true, "items": [], "levels": ["off"], "current": null, "thinking": "low", "total": 3, "x": 1})
        ),
        json!({"ok": true, "items": [], "levels": ["off"], "current": null, "thinking": "low", "total": 3})
    );
    assert_eq!(
        reply(ControlOp::Context, json!({"ok": true, "context": null})),
        json!({"ok": true, "context": null})
    );
    assert_eq!(
        reply(ControlOp::SetModel, json!({"ok": true, "junk": 1})),
        json!({"ok": true})
    );
    assert_eq!(
        reply(
            ControlOp::SetThinking,
            json!({"ok": true, "thinking": "high"})
        ),
        json!({"ok": true, "thinking": "high"})
    );
    // An answer that says ok without what it was asked for is not ok.
    assert_eq!(
        reply(ControlOp::Commands, json!({"ok": true})),
        json!({"ok": false, "reason": "bad_answer"})
    );
    assert_eq!(
        reply(ControlOp::Commands, json!({"ok": true, "commands": "x"})),
        json!({"ok": false, "reason": "bad_answer"})
    );
    assert_eq!(
        reply(ControlOp::Context, json!({"ok": true, "context": 5})),
        json!({"ok": false, "reason": "bad_answer"})
    );
    // A refusal keeps its word when it is a plain one.
    assert_eq!(
        reply(
            ControlOp::SetModel,
            json!({"ok": false, "reason": "no_key"})
        ),
        json!({"ok": false, "reason": "no_key"})
    );
    assert_eq!(
        reply(
            ControlOp::SetModel,
            json!({"ok": false, "reason": "no key!"})
        ),
        json!({"ok": false, "reason": "refused"})
    );
    assert_eq!(
        reply(ControlOp::SetModel, json!({"id": ID})),
        json!({"ok": false, "reason": "refused"})
    );
}

#[test]
fn a_control_request_reaches_the_socket_and_its_answer_comes_back() {
    let host = Host::new();
    let (tx, rx) = std::sync::mpsc::channel();
    let (endpoint, server) = served(&host, move |line, stream| {
        tx.send(line)
            .unwrap_or_else(|error| panic!("send: {error}"));
        writeln!(stream, r#"{{"id":"{ID}","ok":true,"commands":[{{"name":"review","description":"","source":"prompt"}}]}}"#)
            .unwrap_or_else(|error| panic!("answer: {error}"));
    });
    let request = control_request("commands", json!({}));
    let line = control::line(
        &request,
        &Endpoint {
            nonce: NONCE.into(),
            ..endpoint.clone()
        },
    )
    .unwrap_or_else(|| panic!("a line"));
    let Exchange::Answer(answer) = exchange(&host, &endpoint, &line) else {
        panic!("no answer");
    };
    server.join().unwrap_or_else(|_| panic!("server"));
    let sent: Value = serde_json::from_str(&rx.recv().unwrap_or_default()).unwrap_or_default();
    assert_eq!(sent["op"], "commands");
    let reply: Value = serde_json::from_str(&control::answer_reply(ControlOp::Commands, &answer))
        .unwrap_or_default();
    assert_eq!(reply["commands"][0]["name"], "review");
}

#[test]
fn only_an_omp_with_the_extension_and_the_capability_is_controlled() {
    // The request names no pane's instance as anything but an OMP's.
    let mut other = control_request("models", json!({}));
    other.instance.agent = Agent::Claude;
    let exec = Exec::local(Vec::new());
    let reply = |request: Control| -> Value {
        serde_json::from_str(
            &control(&exec, transcript::BackendSource::Herdr("lab"), request).unwrap_or_default(),
        )
        .unwrap_or_default()
    };
    assert_eq!(reply(other), json!({"ok": false, "reason": "unsupported"}));
    let mut pidless = control_request("models", json!({}));
    pidless.instance.pid = None;
    assert_eq!(
        reply(pidless),
        json!({"ok": false, "reason": "unsupported"})
    );
    let mut bad_id = control_request("models", json!({}));
    bad_id.id = "x".into();
    assert!(control(&exec, transcript::BackendSource::Herdr("lab"), bad_id).is_err());
}

#[test]
fn an_omp_native_pane_is_controlled_through_tsp() {
    let core = transcript::Core {
        identity: expected(),
        session_id: "s".into(),
        argv: Vec::new(),
        status: String::new(),
        session: "lab".into(),
        run: None,
        host_state: Some("/state.json".into()),
        resolved: None,
    };
    let exec = Exec::local(Vec::new());
    let reply = control(
        &exec,
        transcript::BackendSource::Core(&core),
        control_request("models", json!({})),
    )
    .unwrap_or_default();
    assert_eq!(
        serde_json::from_str::<Value>(&reply).unwrap_or_default(),
        json!({"ok": false, "reason": "tsp"})
    );
}

#[test]
fn ask_dialogs_and_answers_travel_under_their_own_ops() {
    let list = control_line(&control_request("dialogs", json!({}))).unwrap_or_default();
    assert_eq!(list["op"], "ask_dialogs");
    let answers = json!([{"id": "colour", "selected": ["Blue"]}, {"id": "t", "selected": [], "other": "x", "note": "n"}]);
    let line = control_line(&control_request(
        "answer",
        json!({"dialog": "tc-1", "answers": answers}),
    ))
    .unwrap_or_default();
    assert_eq!(
        (&line["op"], &line["dialog"], &line["answers"]),
        (&json!("ask_answer"), &json!("tc-1"), &answers)
    );
    for bad in [
        json!({}),
        json!({"dialog": "tc-1"}),
        json!({"dialog": "", "answers": answers}),
        json!({"dialog": "tc-1", "answers": []}),
        json!({"dialog": "tc-1", "answers": "x"}),
        json!({"dialog": "tc-1", "answers": [1]}),
    ] {
        assert_eq!(
            control_line(&control_request("answer", bad.clone())),
            None,
            "{bad}"
        );
    }
}

#[test]
fn an_ask_cancel_names_its_dialog_and_caps_are_listed_as_they_come() {
    let line =
        control_line(&control_request("cancel", json!({"dialog": "tc-1"}))).unwrap_or_default();
    assert_eq!(
        (&line["op"], &line["dialog"]),
        (&json!("ask_cancel"), &json!("tc-1"))
    );
    assert!(line.get("answers").is_none());
    for bad in [
        json!({}),
        json!({"dialog": ""}),
        json!({"dialog": "x".repeat(300)}),
    ] {
        assert_eq!(
            control_line(&control_request("cancel", bad.clone())),
            None,
            "{bad}"
        );
    }
    assert_eq!(
        control_line(&control_request("caps", json!({}))).unwrap_or_default()["op"],
        "caps"
    );
    let reply = |op: ControlOp, answer: Value| -> Value {
        serde_json::from_str(&control::answer_reply(op, &answer)).unwrap_or_default()
    };
    assert_eq!(
        reply(
            ControlOp::Caps,
            json!({"ok": true, "caps": ["ask_cancel"], "x": 1})
        ),
        json!({"ok": true, "caps": ["ask_cancel"]})
    );
    assert_eq!(
        reply(ControlOp::Caps, json!({"ok": true})),
        json!({"ok": false, "reason": "bad_answer"})
    );
    assert_eq!(
        reply(ControlOp::Cancel, json!({"ok": true})),
        json!({"ok": true})
    );
    assert_eq!(
        reply(ControlOp::Cancel, json!({"ok": false, "reason": "gone"})),
        json!({"ok": false, "reason": "gone"})
    );
}

#[test]
fn ask_dialog_answers_keep_their_shape_and_an_answer_may_be_refused() {
    let reply = |op: ControlOp, answer: Value| -> Value {
        serde_json::from_str(&control::answer_reply(op, &answer)).unwrap_or_default()
    };
    let dialogs = json!([{"id": "tc-1", "questions": [], "at": 1}]);
    assert_eq!(
        reply(
            ControlOp::Dialogs,
            json!({"ok": true, "dialogs": dialogs, "x": 1})
        ),
        json!({"ok": true, "dialogs": dialogs})
    );
    assert_eq!(
        reply(ControlOp::Dialogs, json!({"ok": true})),
        json!({"ok": false, "reason": "bad_answer"})
    );
    assert_eq!(
        reply(ControlOp::Answer, json!({"ok": true})),
        json!({"ok": true})
    );
    assert_eq!(
        reply(ControlOp::Answer, json!({"ok": false, "reason": "gone"})),
        json!({"ok": false, "reason": "gone"})
    );
    assert_eq!(
        reply(
            ControlOp::Answer,
            json!({"ok": false, "reason": "bad_answer"})
        ),
        json!({"ok": false, "reason": "bad_answer"})
    );
}

#[test]
fn an_omp_without_the_hooks_takes_a_basic_send_status_and_state_and_nothing_more() {
    let with = |caps: &[&str]| Endpoint {
        caps: caps.iter().map(|c| (*c).to_owned()).collect(),
        ..endpoint_for_line()
    };
    let asked = |op: Op, deliver_as: Option<DeliverAs>| Request {
        op,
        deliver_as,
        ..request("hi", Vec::new(), deliver_as)
    };
    let both = with(&["send_basic", "steer_basic"]);
    assert!(basic_route(&asked(Op::Send, None), &both));
    assert!(basic_route(&asked(Op::Send, Some(DeliverAs::Steer)), &both));
    assert!(basic_route(&asked(Op::Status, None), &both));
    assert!(basic_route(&asked(Op::State, None), &both));
    // A steer needs the cap that says it steers.
    let send_only = with(&["send_basic"]);
    assert!(basic_route(
        &asked(Op::Send, Some(DeliverAs::Auto)),
        &send_only
    ));
    assert!(!basic_route(
        &asked(Op::Send, Some(DeliverAs::Steer)),
        &send_only
    ));
    // Without the cap the pane route stays what the app falls back to.
    assert!(!basic_route(&asked(Op::Send, None), &with(&["commands"])));
    // Everything that needs a missing hook is still unsupported.
    for op in [Op::Withdraw, Op::Dialogs, Op::DialogSubmit, Op::Abort] {
        assert!(!basic_route(&asked(op, None), &both), "{op:?}");
    }
    // Except a stop, where the sidecar says the agent (Pi) answers one.
    let stops = Endpoint {
        ops: vec!["abort".to_owned()],
        ..both
    };
    assert!(basic_route(&asked(Op::Abort, None), &stops));
    assert!(!basic_route(&asked(Op::Withdraw, None), &stops));
}

#[test]
fn a_basic_send_line_is_the_send_wire_under_its_own_op() {
    let line = |basic| -> Value {
        serde_json::from_str(&send_line(
            &request("hi", Vec::new(), Some(DeliverAs::Steer)),
            &endpoint_for_line(),
            basic,
        ))
        .unwrap_or_default()
    };
    assert_eq!(line(false).get("op"), None);
    let basic = line(true);
    assert_eq!(
        (
            &basic["op"],
            &basic["deliverAs"],
            &basic["text"],
            &basic["id"]
        ),
        (
            &json!("send_basic"),
            &json!("steer"),
            &json!("hi"),
            &json!(ID)
        )
    );
    assert_eq!(basic["instance"]["nonce"], NONCE);
    // The extension's answer is read as any send's: no queue to report is fine.
    let reply: Value = serde_json::from_str(
        &answer_reply(
            Op::Send,
            ID,
            None,
            &json!({"id": ID, "outcome": "admitted", "state": {"idle": false, "queued": []}}),
        )
        .unwrap_or_default(),
    )
    .unwrap_or_default();
    assert_eq!(
        (&reply["endpoint"], &reply["outcome"]),
        (&json!("live"), &json!("admitted"))
    );
    let reply: Value = serde_json::from_str(
        &answer_reply(
            Op::Send,
            ID,
            None,
            &json!({"id": ID, "outcome": "refused", "reason": "agent_working"}),
        )
        .unwrap_or_default(),
    )
    .unwrap_or_default();
    assert_eq!(
        (&reply["outcome"], &reply["reason"]),
        (&json!("refused"), &json!("agent_working"))
    );
}

/// Between 128 KiB (one argument's cap on Linux) and `LINE_MAX`: the line
/// reaches the socket whole, and no part of it is in the command.
#[test]
fn a_line_over_one_arguments_cap_reaches_the_socket_through_stdin() {
    let host = Host::new();
    let big = json!({"v": 1, "id": ID, "op": "send", "text": "я".repeat(100 * 1024)}).to_string();
    assert!(big.len() > 200 * 1024 && big.len() <= LINE_MAX);
    let (tx, rx) = std::sync::mpsc::channel();
    let (endpoint, server) = served(&host, move |line, stream| {
        tx.send(line)
            .unwrap_or_else(|error| panic!("send: {error}"));
        writeln!(stream, r#"{{"id":"{ID}","outcome":"accepted"}}"#)
            .unwrap_or_else(|error| panic!("answer: {error}"));
    });
    let script = sh(&exchange_script(&endpoint, ID, Wait::Long));
    assert!(script.len() < 4096, "the line is never part of the command");
    let answer = exchange(&host, &endpoint, &big);
    server.join().unwrap_or_else(|_| panic!("server"));
    assert_eq!(rx.recv().unwrap_or_default(), format!("{big}\n"));
    let Exchange::Answer(answer) = answer else {
        panic!("no answer: {answer:?}");
    };
    assert_eq!(answer["outcome"], "accepted");
}

/// The omp-native host takes a prompt past one argument's cap the same way.
#[test]
#[allow(clippy::unwrap_used)]
fn a_prompt_over_one_arguments_cap_reaches_the_omp_native_host() {
    let dir = tempfile::tempdir().unwrap();
    let state = dir.path().join("lab1.json");
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    fs::write(
        &state,
        json!({"port": port, "token": "tok", "pid": 7, "omp": PID}).to_string(),
    )
    .unwrap();
    let text = "x".repeat(200 * 1024);
    let server = thread::spawn(move || {
        let (mut stream, _) = listener.accept().unwrap();
        let mut reader = BufReader::new(stream.try_clone().unwrap());
        let mut got = Vec::new();
        for _ in 0..2 {
            let mut line = String::new();
            reader.read_line(&mut line).unwrap();
            got.push(serde_json::from_str::<Value>(&line).unwrap());
        }
        writeln!(stream, "{}", json!({"t": "prompt", "id": ID, "ok": true})).unwrap();
        got
    });
    let exec = Exec::local(vec![("PATH".to_owned(), "/usr/bin:/bin".to_owned())]);
    let images = vec!["/home/u/.cache/herdline/attachments/x/a.png".to_owned()];
    let answer = host_call(
        &exec,
        &state.to_string_lossy(),
        PID,
        ID,
        "prompt",
        &text,
        &images,
    );
    assert!(matches!(answer, HostAnswer::Done(_)), "{answer:?}");
    let got = server.join().unwrap();
    assert_eq!(got[1]["text"], text.as_str());
    assert_eq!(got[1]["images"], json!(images));
    // Past the extension's own limit nothing is sent.
    let huge = "x".repeat(LINE_MAX + 1);
    assert_eq!(
        host_call(
            &exec,
            &state.to_string_lossy(),
            PID,
            ID,
            "prompt",
            &huge,
            &[]
        ),
        HostAnswer::Refused(Refusal::TooLarge)
    );
}

#[test]
fn the_state_keeps_the_live_subagents_in_their_documented_shape() {
    let row = |id: &str| json!({"id": id, "parentCallId": "call-1", "agent": id, "status": "running", "task": "t"});
    let mut subagents = vec![
        row("a"),
        json!({"id": "x"}),
        json!("s"),
        json!({"id": 1, "parentCallId": "c"}),
        json!({"id": "y".repeat(257), "parentCallId": "c"}),
        row("b"),
    ];
    subagents.extend((0..70).map(|n| row(&format!("c{n}"))));
    let answer = json!({"id": ID, "outcome": "accepted", "state": {"idle": true, "queued": [], "subagents": subagents}});
    let reply: Value =
        serde_json::from_str(&answer_reply(Op::State, ID, None, &answer).unwrap_or_default())
            .unwrap_or_default();
    let rows = reply["state"]["subagents"]
        .as_array()
        .cloned()
        .unwrap_or_default();
    assert_eq!(rows.len(), 64);
    assert_eq!((&rows[0], &rows[1]), (&row("a"), &row("b")));
    // A send's answer carries them as well; an extension with none sends none.
    let sent = json!({"id": ID, "outcome": "accepted", "state": answer["state"].clone()});
    let reply: Value =
        serde_json::from_str(&answer_reply(Op::Send, ID, None, &sent).unwrap_or_default())
            .unwrap_or_default();
    assert_eq!(
        reply["state"]["subagents"].as_array().map(Vec::len),
        Some(64)
    );
    assert_eq!(
        state(&json!({"idle": false, "queued": []})),
        Some(json!({"idle": false, "queued": []}))
    );
}

#[test]
fn state_forwards_valid_background_jobs_bounded() {
    let valid = json!({
        "id": "bg_1",
        "type": "bash",
        "status": "running",
        "label": "watchexec cargo test",
        "intent": "Watching Rust tests",
        "startTime": 1_700_000_000_000u64,
    });
    let invalid =
        json!({"id": "", "type": "bash", "status": "running", "label": "x", "startTime": 1u64});
    let parsed = state(&json!({
        "idle": true,
        "queued": [],
        "jobs": [valid, invalid],
    }));
    assert_eq!(
        parsed.and_then(|v| v.get("jobs").cloned()),
        Some(json!([valid]))
    );
}

#[test]
fn an_omp_native_send_is_checked_for_its_attachments_like_every_route() {
    let core = transcript::Core {
        identity: expected(),
        session_id: "s".into(),
        argv: Vec::new(),
        status: String::new(),
        session: "lab".into(),
        run: None,
        host_state: Some("/state.json".into()),
        resolved: None,
    };
    // Staged for another node: refused with admit's reason, nothing run on the host.
    let mut stray = attachment(Kind::Image, "a.png");
    stray.node = "other".into();
    let exec = Exec::local(Vec::new());
    let reply = run(
        &exec,
        transcript::BackendSource::Core(&core),
        request("hi", vec![stray], None),
    )
    .map(Reply::into_json)
    .unwrap_or_default();
    assert_eq!(reply, refused(Refusal::AttachmentTarget));
}

/// The sidecar a real OMP 19.4.1 publishes: every queue and dialog hook
/// missing, the basic send and the control calls listed, no ops.
fn real_basic_sidecar(caps: &[&str]) -> Value {
    json!({
        "v": 1, "ext": 1, "sessionId": "s1", "sessionFile": SESSION_FILE, "pid": PID, "nonce": NONCE,
        "unsupported": ["getQueuedMessages", "withdrawQueuedMessage", "hasOpenDialog", "getOpenDialogs", "submitDialog"],
        "caps": caps,
    })
}

/// `run` on a host whose OMP publishes `sidecar` and whose socket answers
/// one line with `answer`: the reply as the app reads it, and the line sent.
#[allow(clippy::unwrap_used)]
fn run_against(
    sidecar: &Value,
    op: Op,
    deliver_as: Option<DeliverAs>,
    answer: Value,
) -> (Value, Option<Value>) {
    let host = Host::new();
    host.publish("s1", sidecar);
    let socket = host.dir().join(format!("s1-{PID}.sock"));
    let listener = UnixListener::bind(&socket).unwrap();
    fs::set_permissions(&socket, fs::Permissions::from_mode(0o600)).unwrap();
    let (tx, rx) = std::sync::mpsc::channel();
    let server = thread::spawn(move || {
        listener.set_nonblocking(false).unwrap();
        if let Ok((mut stream, _)) = listener.accept() {
            let mut line = String::new();
            BufReader::new(stream.try_clone().unwrap())
                .read_line(&mut line)
                .unwrap();
            let Ok(sent) = serde_json::from_str::<Value>(&line) else {
                return;
            };
            let mut reply = answer;
            reply["id"] = sent["id"].clone();
            writeln!(stream, "{reply}").unwrap();
            tx.send(sent).unwrap();
        }
    });
    let exec = Exec::local(host.env());
    let asked = Request {
        op,
        ..request("steer me", Vec::new(), deliver_as)
    };
    let reply = run(&exec, transcript::BackendSource::Herdr("lab"), asked)
        .unwrap()
        .into_json();
    if !reply.contains("\"live\"") {
        // Nothing connected: release the waiting accept.
        let _ = std::os::unix::net::UnixStream::connect(&socket);
    }
    server.join().unwrap();
    (serde_json::from_str(&reply).unwrap(), rx.try_recv().ok())
}

#[test]
#[allow(clippy::unwrap_used)]
fn a_basic_endpoint_reads_its_working_state_and_steers_through_send_basic() {
    let caps = [
        "send_basic",
        "steer_basic",
        "commands",
        "models",
        "set_model",
        "set_thinking",
        "context",
        "ask_dialogs",
        "ask_answer",
        "ask_cancel",
    ];
    let sidecar = real_basic_sidecar(&caps);
    let working = json!({"outcome": "uncertain", "state": {"idle": false, "queued": []}});
    let (reply, sent) = run_against(&sidecar, Op::State, None, working.clone());
    assert_eq!(
        reply,
        json!({"endpoint": "live", "state": {"idle": false, "queued": []},
            "basic": {"caps": caps, "ops": []}})
    );
    assert_eq!(sent.unwrap()["op"], "status");

    let (reply, sent) = run_against(
        &sidecar,
        Op::Send,
        Some(DeliverAs::Steer),
        json!({"outcome": "admitted", "state": {"idle": false, "queued": []}}),
    );
    assert_eq!(
        (reply["endpoint"].as_str(), reply["outcome"].as_str()),
        (Some("live"), Some("admitted"))
    );
    let sent = sent.unwrap();
    assert_eq!(
        (
            sent["op"].as_str(),
            sent["deliverAs"].as_str(),
            sent["text"].as_str()
        ),
        (Some("send_basic"), Some("steer"), Some("steer me"))
    );

    let (reply, _) = run_against(
        &sidecar,
        Op::State,
        None,
        json!({"outcome": "uncertain", "state": {"idle": true, "queued": []}}),
    );
    assert_eq!(reply["state"]["idle"], true);
}

#[test]
#[allow(clippy::unwrap_used)]
fn a_basic_endpoint_without_steer_basic_takes_no_steer() {
    let sidecar = real_basic_sidecar(&["send_basic", "commands"]);
    let (reply, sent) = run_against(&sidecar, Op::Send, Some(DeliverAs::Steer), json!({}));
    assert_eq!(reply["endpoint"], "unsupported");
    assert!(sent.is_none());
}

#[test]
fn a_host_whose_stat_is_bsds_still_finds_and_reaches_its_endpoint() {
    let host = Host::new();
    // BSD `stat`: no `-c`; `-f %Lp` prints the permission bits.
    let stat = host.home.path().join(".local/bin/stat");
    fs::write(
        &stat,
        "#!/bin/sh\ncase \"$1\" in -f) [ \"$2\" = %Lp ] && exec /usr/bin/stat -c %a \"$3\";; esac\necho \"stat: illegal option -- ${1#-}\" >&2\nexit 1\n",
    )
    .unwrap_or_else(|error| panic!("write the stat shim: {error}"));
    fs::set_permissions(&stat, fs::Permissions::from_mode(0o755))
        .unwrap_or_else(|error| panic!("make the stat shim runnable: {error}"));
    let (endpoint, server) = served(&host, |_, stream| {
        writeln!(stream, r#"{{"id":"{ID}","outcome":"accepted"}}"#)
            .unwrap_or_else(|error| panic!("answer: {error}"));
    });
    let Discovery::Found(found) = host.discover(&expected()) else {
        panic!("endpoint not found with BSD stat");
    };
    assert_eq!(found.socket, endpoint.socket);
    let line = json!({"v": 1, "id": ID, "op": "status"}).to_string();
    let answer = exchange(&host, &endpoint, &line);
    server
        .join()
        .unwrap_or_else(|_| panic!("the test server ended"));
    assert!(matches!(answer, Exchange::Answer(_)), "{answer:?}");
}

#[test]
fn a_live_start_line_carries_the_offer_and_a_valid_voice_or_nothing() {
    let start = |extra: Value| control_line(&control_request("live_start", extra));
    let line = start(json!({"sdpOffer": "v=0", "voice": "cedar"})).unwrap_or_default();
    assert_eq!(
        (&line["op"], &line["sdpOffer"], &line["voice"]),
        (&json!("live_start"), &json!("v=0"), &json!("cedar"))
    );
    assert_eq!(
        start(json!({"sdpOffer": "v=0"})).map(|l| l.get("voice").cloned()),
        Some(None)
    );
    assert!(start(json!({"sdpOffer": "x".repeat(65536)})).is_some());
    for bad in [
        json!({}),
        json!({"sdpOffer": ""}),
        json!({"sdpOffer": "x".repeat(65537)}),
        json!({"sdpOffer": "v=0", "voice": "a b"}),
        json!({"sdpOffer": "v=0", "voice": "voz\u{e9}"}),
        json!({"sdpOffer": "v=0", "voice": "v".repeat(65)}),
    ] {
        assert_eq!(start(bad.clone()), None, "{bad}");
    }
}

#[test]
fn live_stop_and_state_lines_forward_token_and_since() {
    let line = |op: &str, extra: Value| control_line(&control_request(op, extra));
    assert_eq!(
        line("live_stop", json!({"token": "abc-1"})).map(|l| l["token"].clone()),
        Some(json!("abc-1"))
    );
    assert_eq!(line("live_stop", json!({"token": "a b"})), None);
    assert_eq!(
        line("live_state", json!({"since": 7})).map(|l| l["since"].clone()),
        Some(json!(7))
    );
}

#[test]
fn live_answers_keep_their_shape_and_a_refusal_its_bounded_detail() {
    let reply = |op, answer: Value| -> Value {
        serde_json::from_str(&control::answer_reply(op, &answer)).unwrap_or_default()
    };
    let live = json!({"active": true, "phase": "listening"});
    assert_eq!(
        reply(
            ControlOp::LiveState,
            json!({"ok": true, "live": live, "junk": 1})
        ),
        json!({"ok": true, "live": live})
    );
    assert_eq!(
        reply(ControlOp::LiveState, json!({"ok": true})),
        json!({"ok": false, "reason": "bad_answer"})
    );
    assert_eq!(
        reply(
            ControlOp::LiveStart,
            json!({"ok": true, "sdpAnswer": "a", "voice": "v"})
        ),
        json!({"ok": true, "sdpAnswer": "a", "voice": "v"})
    );
    let refused = reply(
        ControlOp::LiveStart,
        json!({"ok": false, "reason": "live_failed", "detail": "d".repeat(400)}),
    );
    assert_eq!(refused["reason"], "live_failed");
    assert_eq!(refused["detail"].as_str().map(str::len), Some(300));
}
