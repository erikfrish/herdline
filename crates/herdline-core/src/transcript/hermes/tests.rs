//! FIXTURE-ONLY: every store here is built by the script below from the
//! pinned v0.23.1 DDL (`hermes_state_common.py:457-651`, the columns this
//! reader touches), not captured from a real Hermes. Nothing here claims how
//! a live Hermes writes; it pins what the reader does with such rows.

use super::super::{Identity, Read, Response, host_page};
use super::*;
use crate::agent::Agent;
use crate::transcript::Stop;
use crate::{Error, Result};
use serde_json::json;

fn options(read: Read) -> Value {
    <Hermes as HostReader>::options(read)
}

fn query_script(session: &str, pane: &str, expect: &Identity, options: &Value) -> String {
    host_page::script(
        Hermes::TAG,
        Hermes::PYTHON,
        crate::transcript::BackendSource::Herdr(session),
        pane,
        expect,
        options,
    )
}

fn response(reply: &Value, expect: &Identity, reset: bool) -> Result<Response> {
    host_page::response::<Hermes>(reply, expect, reset)
}
use std::{fs, os::unix::fs::PermissionsExt, path::PathBuf, process::Command};

const SID: &str = "20261112_010203_aaaa";
const OTHER: &str = "20261112_010203_bbbb";

/// Builds `state.db` from a JSON spec: `version` rows (no table at all when
/// `version` is null), then sessions, messages and `state_meta` rows, each a
/// column map. WAL, as Hermes opens it.
const FIXTURE: &str = r#"import json, sqlite3, sys
db, spec = sys.argv[1], json.loads(sys.argv[2])
conn = sqlite3.connect(db)
conn.execute('PRAGMA journal_mode=WAL')
conn.executescript('''
CREATE TABLE schema_version (version INTEGER NOT NULL);
CREATE TABLE sessions (id TEXT PRIMARY KEY, source TEXT NOT NULL, model_config TEXT,
  parent_session_id TEXT, started_at REAL NOT NULL, ended_at REAL, end_reason TEXT);
CREATE TABLE messages (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL REFERENCES sessions(id),
  role TEXT NOT NULL, content TEXT, tool_call_id TEXT, tool_calls TEXT, tool_name TEXT, effect_disposition TEXT,
  timestamp REAL NOT NULL, token_count INTEGER, finish_reason TEXT, reasoning TEXT, reasoning_content TEXT,
  reasoning_details TEXT, codex_reasoning_items TEXT, codex_message_items TEXT, platform_message_id TEXT,
  observed INTEGER DEFAULT 0, _compressed_summary INTEGER NOT NULL DEFAULT 0, active INTEGER NOT NULL DEFAULT 1,
  compacted INTEGER NOT NULL DEFAULT 0, api_content TEXT, display_kind TEXT, display_metadata TEXT,
  display_identity BLOB, display_order INTEGER, message_uid TEXT, absorbed_message_uids TEXT,
  tool_call_uids TEXT, tool_call_uid TEXT);
CREATE TABLE state_meta (key TEXT PRIMARY KEY, value TEXT);
''')
for v in spec.get('version') or []: conn.execute('INSERT INTO schema_version VALUES (?)', (v,))
if spec.get('version') is None: conn.execute('DROP TABLE schema_version')
for table in ('sessions', 'messages', 'state_meta'):
    for row in spec.get(table, []):
        cols = list(row)
        conn.execute('INSERT INTO %s (%s) VALUES (%s)' % (table, ','.join(cols), ','.join('?' * len(cols))), [row[c] for c in cols])
conn.commit()
conn.close()
"#;

struct Host {
    home: tempfile::TempDir,
    /// The exec shell's own variables beyond HOME and PATH.
    env: std::cell::RefCell<Vec<(String, String)>>,
    /// The foreground process and session source the pane's identity names.
    pid: u32,
    source: &'static str,
}

impl Host {
    /// A pane running Hermes on `sid`.
    fn new(sid: &str) -> Self {
        let home = tempfile::tempdir().unwrap();
        let bin = home.path().join(".local/bin");
        fs::create_dir_all(&bin).unwrap();
        let pane = json!({"id": "cli:pane:get", "result": {"pane": {
            "agent": "hermes",
            "agent_session": {"agent": "hermes", "kind": "id", "source": "herdr:hermes", "value": sid},
            "agent_status": "idle",
            "pane_id": "w1:p1",
            "terminal_id": "term_1",
        }, "type": "pane_info"}});
        fs::write(home.path().join("pane.json"), pane.to_string()).unwrap();
        fs::write(
            home.path().join("proc.json"),
            r#"{"result":{"process_info":{"foreground_processes":[{"name":"hermes","pid":42}],"pane_id":"w1:p1","shell_pid":7}}}"#,
        )
        .unwrap();
        let herdr = bin.join("herdr");
        fs::write(
            &herdr,
            "#!/bin/sh\ncase \"$*\" in *process-info*) cat \"$HOME/proc.json\";; *) cat \"$HOME/pane.json\";; esac\necho\n",
        )
        .unwrap();
        fs::set_permissions(&herdr, fs::Permissions::from_mode(0o755)).unwrap();
        Self {
            home,
            env: Default::default(),
            pid: 42,
            source: "herdr:hermes",
        }
    }

    fn root(&self) -> PathBuf {
        self.home.path().join(".hermes")
    }

    fn store(&self, root: &std::path::Path, spec: Value) -> PathBuf {
        fs::create_dir_all(root).unwrap();
        let db = root.join("state.db");
        let status = Command::new("python3")
            .args(["-c", FIXTURE])
            .arg(&db)
            .arg(spec.to_string())
            .status()
            .unwrap();
        assert!(status.success());
        db
    }

    fn expect(&self, sid: &str) -> Identity {
        Identity {
            pane_id: "w1:p1".into(),
            terminal_id: "term_1".into(),
            pid: Some(self.pid),
            path: sid.into(),
            agent: Agent::Hermes,
            source: self.source.into(),
            kind: "id".into(),
            start: None,
        }
    }

    fn run(&self, sid: &str, read: Read) -> std::process::Output {
        let bin = self.home.path().join(".local/bin");
        Command::new("/bin/sh")
            .arg("-c")
            .arg(query_script(
                "lab",
                "w1:p1",
                &self.expect(sid),
                &options(read),
            ))
            .env_remove("HERMES_HOME")
            .env_remove("HERMES_DATA_DIR_SUFFIX")
            .env_remove("OMH_HOME")
            .envs(self.env.borrow().iter().cloned())
            .env("HOME", self.home.path())
            .env("PATH", format!("{}:/usr/bin:/bin", bin.display()))
            .output()
            .unwrap()
    }

    fn reply(&self, sid: &str, read: Read) -> Value {
        let output = self.run(sid, read);
        assert!(
            output.status.success(),
            "{}",
            String::from_utf8_lossy(&output.stderr)
        );
        serde_json::from_slice(&output.stdout).unwrap()
    }

    fn page(&self, sid: &str, read: Read) -> Result<Response> {
        response(&self.reply(sid, read), &self.expect(sid), false)
    }
}

fn session(id: &str) -> Value {
    json!({"id": id, "source": "cli", "started_at": 1.0})
}

fn message(session: &str, role: &str, content: &str) -> Value {
    json!({"session_id": session, "role": role, "content": content, "timestamp": 2.0})
}

fn texts(page: &Response) -> Vec<String> {
    page.entries
        .iter()
        .flat_map(|entry| &entry.blocks)
        .filter_map(|block| match block {
            Block::Text { text, .. } => Some(text.clone()),
            _ => None,
        })
        .collect()
}

#[test]
fn reads_exactly_the_reported_session_among_others() {
    let host = Host::new(SID);
    host.store(
        &host.root(),
        json!({"version": [SCHEMA_VERSION], "sessions": [session(SID), session(OTHER)], "messages": [
            message(OTHER, "user", "other before"),
            message(SID, "user", "mine"),
            message(OTHER, "assistant", "other after"),
        ]}),
    );
    let page = host.page(SID, Read::Tail).unwrap();
    assert_eq!(texts(&page), ["mine"]);
}

#[test]
fn after_resumes_across_a_compaction_without_repeating_a_clone() {
    let host = Host::new(SID);
    let parent =
        json!({"id": OTHER, "source": "cli", "started_at": 1.0, "end_reason": "compression"});
    let child = json!({"id": SID, "source": "cli", "started_at": 2.0, "parent_session_id": OTHER});
    let uid = |mut row: Value, uid: &str| {
        row["message_uid"] = json!(uid);
        row
    };
    let db = host.store(
        &host.root(),
        json!({"version": [SCHEMA_VERSION], "sessions": [parent, child], "messages": [
            uid(message(OTHER, "user", "first"), "u1"),
            uid(message(OTHER, "assistant", "second"), "u2"),
            uid(message(SID, "assistant", "second"), "u2"),
            uid(message(SID, "user", "third"), "u3"),
        ]}),
    );
    let tail = host.page(SID, Read::Tail).unwrap();
    assert_eq!(texts(&tail), ["first", "second", "third"]);
    // A compression continuation is this conversation: no boundary.
    assert!(
        tail.entries
            .iter()
            .all(|entry| entry.kind != Kind::Boundary)
    );
    let caught_up = host.page(SID, Read::After { offset: tail.end }).unwrap();
    assert!(caught_up.entries.is_empty());
    Command::new("python3")
        .args([
            "-c",
            "import sqlite3,sys;c=sqlite3.connect(sys.argv[1]);c.execute(\"INSERT INTO messages(session_id,role,content,timestamp) VALUES (?,'assistant','fourth',3.0)\",(sys.argv[2],));c.commit()",
        ])
        .arg(&db)
        .arg(SID)
        .status()
        .unwrap();
    let next = host.page(SID, Read::After { offset: tail.end }).unwrap();
    assert_eq!(texts(&next), ["fourth"]);
}

#[test]
fn a_branch_child_shows_only_itself_after_a_boundary() {
    let host = Host::new(SID);
    let parent =
        json!({"id": OTHER, "source": "cli", "started_at": 1.0, "end_reason": "compression"});
    let fork = json!({"id": SID, "source": "cli", "started_at": 2.0, "parent_session_id": OTHER,
        "model_config": json!({"_branched_from": OTHER}).to_string()});
    host.store(
        &host.root(),
        json!({"version": [SCHEMA_VERSION], "sessions": [parent, fork], "messages": [
            message(OTHER, "user", "parent turn"),
            message(SID, "user", "branch turn"),
        ]}),
    );
    let page = host.page(SID, Read::Tail).unwrap();
    assert_eq!(page.entries[0].kind, Kind::Boundary);
    assert_eq!(texts(&page), ["branch turn"]);
    // An `after` page never repeats the boundary below newer rows.
    let after = host.page(SID, Read::After { offset: 0 }).unwrap();
    assert!(
        after
            .entries
            .iter()
            .all(|entry| entry.kind != Kind::Boundary)
    );
}

#[test]
fn another_schema_format_is_refused_with_both_formats() {
    for found in [SCHEMA_VERSION - 1, SCHEMA_VERSION + 1] {
        let host = Host::new(SID);
        host.store(
            &host.root(),
            json!({"version": [found], "sessions": [session(SID)], "messages": [message(SID, "user", "hidden")]}),
        );
        match host.page(SID, Read::Tail) {
            Err(Error::Transcript(Stop::UnsupportedHermes {
                found: got,
                supported,
            })) => {
                assert_eq!(got, Some(found));
                assert_eq!(supported, SCHEMA_VERSION);
            }
            other => panic!("{found}: {other:?}"),
        }
    }
}

#[test]
fn a_store_naming_no_single_format_is_refused_without_one() {
    for version in [Value::Null, json!([SCHEMA_VERSION, SCHEMA_VERSION])] {
        let host = Host::new(SID);
        host.store(
            &host.root(),
            json!({"version": version, "sessions": [session(SID)], "messages": [message(SID, "user", "hidden")]}),
        );
        match host.page(SID, Read::Tail) {
            Err(Error::Transcript(Stop::UnsupportedHermes { found, supported })) => {
                assert_eq!(found, None);
                assert_eq!(supported, SCHEMA_VERSION);
            }
            other => panic!("{version}: {other:?}"),
        }
    }
}

#[test]
fn a_store_linked_outside_home_is_refused() {
    let outside = tempfile::tempdir().unwrap();
    let host = Host::new(SID);
    let real = outside.path().join("hermes");
    host.store(
        &real,
        json!({"version": [SCHEMA_VERSION], "sessions": [session(SID)], "messages": [message(SID, "user", "outside")]}),
    );
    let link = host.home.path().join("linked");
    std::os::unix::fs::symlink(&real, &link).unwrap();
    // HERMES_HOME names the in-home link; its target is outside HOME.
    host.env
        .replace(vec![("HERMES_HOME".into(), link.display().to_string())]);
    assert!(matches!(
        host.page(SID, Read::Tail),
        Err(Error::TranscriptUnconfined)
    ));
}

#[test]
fn reading_leaves_the_store_untouched() {
    let host = Host::new(SID);
    let db = host.store(
        &host.root(),
        json!({"version": [SCHEMA_VERSION], "sessions": [session(SID)], "messages": [message(SID, "user", "hi")]}),
    );
    let before = (
        fs::read(&db).unwrap(),
        fs::metadata(&db).unwrap().modified().unwrap(),
    );
    host.page(SID, Read::Tail).unwrap();
    assert_eq!(
        before,
        (
            fs::read(&db).unwrap(),
            fs::metadata(&db).unwrap().modified().unwrap()
        )
    );
    for sidecar in ["-wal", "-shm", "-journal"] {
        assert!(
            !host.root().join(format!("state.db{sidecar}")).exists(),
            "{sidecar}"
        );
    }
}

#[test]
fn decodes_parts_and_fails_closed_on_malformed_rows() {
    let host = Host::new(SID);
    let parts = format!(
        "\u{0}json:{}",
        json!([{"type": "text", "text": "look"}, {"type": "image_url", "image_url": {"url": "data:x"}}, {"type": "file"}])
    );
    host.store(
        &host.root(),
        json!({"version": [SCHEMA_VERSION], "sessions": [session(SID)], "messages": [
            message(SID, "user", &parts),
            message(SID, "user", "\u{0}json:{not json"),
            message(SID, "critic", "odd"),
        ]}),
    );
    let page = host.page(SID, Read::Tail).unwrap();
    let [parts, malformed, unknown] = &page.entries[..] else {
        panic!("{page:?}")
    };
    assert!(matches!(
        &parts.blocks[1],
        Block::Image(Image {
            source: Source::Unreadable,
            ..
        })
    ));
    assert!(matches!(&parts.blocks[2], Block::Text { text, .. } if text == "[file]"));
    assert!(
        matches!(&malformed.blocks[..], [Block::Text { text, .. }] if text == "\u{0}json:{not json")
    );
    assert!(matches!(&unknown.blocks[0], Block::Text { text, .. } if text.contains("critic")));
}

#[test]
fn a_tool_call_only_turn_with_empty_content_has_no_empty_text_block() {
    let host = Host::new(SID);
    let mut call = message(SID, "assistant", "");
    call["tool_calls"] = json!(
        json!([{"id": "c1", "type": "function", "function": {"name": "terminal", "arguments": "{}"}}])
            .to_string()
    );
    host.store(
        &host.root(),
        json!({"version": [SCHEMA_VERSION], "sessions": [session(SID)], "messages": [
            message(SID, "user", "run it"),
            call,
            message(SID, "assistant", "done"),
        ]}),
    );
    let page = host.page(SID, Read::Tail).unwrap();
    assert_eq!(texts(&page), ["run it", "done"]);
}

// OMH ("Oh My Hermes" 5.x) runs Hermes behind its own TUI. These shapes follow
// a live OMH pane (anonymised): Herdr lists the pane's agent as `omh`, reported
// by the TUI itself, with no session; OMH's `live-sessions.json` names the
// session the TUI process holds, and OMH keeps its sessions in Hermes' own
// `state.db`, under `local-<sha256>` ids.

const OMH_SID: &str = "local-0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
const OMH_PID: u64 = 304;
const OMH_TUI_CODE: &str = "\nimport os, sys\ntry:\n    site = os.environ.get(\"OMH_TUI_SITE\", \"\")\n    if site:\n        sys.path.insert(0, site)\n    from omh.tui.app import main\nexcept ImportError as error:\n    sys.exit(75)\nsys.exit(main(os.environ))\n";

fn omh_processes(tui: Value) -> Value {
    let omh = "/u/.local/share/omh/venv/bin/python";
    let hermes = "/opt/hermes-agent/venv/bin/python";
    json!({"result": {"process_info": {"foreground_processes": [
        {"name": "omh", "pid": 300, "argv": [omh, "/u/.local/bin/omh"]},
        {"name": "python", "pid": 301, "argv": [omh, "-P", "-m", "omh.cli", "--omh-home", "/u/.omh", "--hermes-home", "/u/.hermes"]},
        {"name": "python", "pid": 302, "argv": [hermes, "-m", "hermes_cli.main", "--tui"]},
        {"name": "node-MainThread", "pid": 303, "argv": ["/opt/node/bin/node", "--expose-gc", "/u/.local/share/omh/venv/lib/python3.14/site-packages/omh/tui/frontend/dist/entry.js"]},
        tui,
        {"name": "python", "pid": 305, "argv": [hermes, "/u/.local/share/omh/venv/lib/python3.14/site-packages/omh/tui/attach/gateway_attach.py"]},
    ], "pane_id": "w1:p1", "shell_pid": 7}}})
}

fn omh_tui(pid: u64) -> Value {
    json!({"name": "python", "pid": pid, "argv": ["/u/.local/share/omh/venv/bin/python", "-E", "-P", "-c", OMH_TUI_CODE]})
}

fn boot() -> String {
    fs::read_to_string("/proc/sys/kernel/random/boot_id")
        .unwrap_or_default()
        .trim()
        .to_owned()
}

fn live(sid: &str, home: &std::path::Path, state: &str, owner: u64) -> Value {
    json!({"session_id": sid, "hermes_home": home, "cwd": "/u", "terminal_key": "HERDR_PANE_ID=w1:p1",
        "state": state, "updated_at": "2026-12-03T08:26:09Z",
        "owners": [{"pid": owner, "boot": boot(), "terminal_key": "HERDR_PANE_ID=w1:p1"}]})
}

impl Host {
    /// A pane running the OMH TUI: Herdr names agent `omh` and no session.
    fn omh(processes: Value, sessions: impl FnOnce(&std::path::Path) -> Value) -> Self {
        let mut host = Self::new(OMH_SID);
        host.pid = 304;
        host.source = "omh:live-sessions";
        let pane = json!({"id": "cli:pane:get", "result": {"pane": {
            "agent": "omh", "agent_status": "idle", "pane_id": "w1:p1", "terminal_id": "term_1",
        }, "type": "pane_info"}});
        fs::write(host.home.path().join("pane.json"), pane.to_string()).unwrap();
        fs::write(host.home.path().join("proc.json"), processes.to_string()).unwrap();
        let dir = host.home.path().join(".omh/tui");
        fs::create_dir_all(&dir).unwrap();
        let record = json!({"schema_version": "omh_tui_live_sessions/v1", "sessions": sessions(host.home.path())});
        fs::write(dir.join("live-sessions.json"), record.to_string()).unwrap();
        host
    }

    fn omh_home(&self) -> PathBuf {
        self.home.path().join(".hermes-omh")
    }
}

#[test]
fn an_omh_tui_pane_reads_the_session_its_live_record_names() {
    let host = Host::omh(omh_processes(omh_tui(OMH_PID)), |root| {
        let home = root.join(".hermes-omh");
        json!([
            live("local-other", &home, "live", 999),
            live(OMH_SID, &home, "live", OMH_PID)
        ])
    });
    // OMH's own Hermes home, which is not the shell's default one.
    host.store(
        &host.omh_home(),
        json!({"version": [SCHEMA_VERSION], "sessions": [
            {"id": OMH_SID, "source": "local", "started_at": 1.0}, session(OTHER)], "messages": [
            message(OTHER, "user", "other"),
            message(OMH_SID, "user", "omh question"),
            message(OMH_SID, "assistant", "omh answer"),
        ]}),
    );
    let page = host.page(OMH_SID, Read::Tail).unwrap();
    assert_eq!(texts(&page), ["omh question", "omh answer"]);
    assert_eq!(page.identity.source, "omh:live-sessions");
    assert_eq!(page.identity.pid, Some(304));
}

#[test]
fn an_omh_pane_without_proof_of_its_tui_names_no_session() {
    let home = PathBuf::from("/h");
    let other_python =
        json!({"name": "python", "pid": OMH_PID, "argv": ["/usr/bin/python3", "-c", "print(1)"]});
    let not_python = json!({"name": "node", "pid": OMH_PID, "argv": ["/usr/bin/node", "-c", "from omh.tui.app import main"]});
    let mut moved = live(OMH_SID, &home, "live", OMH_PID);
    moved["owners"][0]["boot"] = json!("another-boot-id");
    let cases = [
        (
            "owner is another pid",
            omh_tui(OMH_PID),
            json!([live(OMH_SID, &home, "live", 77)]),
        ),
        (
            "session ended",
            omh_tui(OMH_PID),
            json!([live(OMH_SID, &home, "closed", OMH_PID)]),
        ),
        ("another boot", omh_tui(OMH_PID), json!([moved])),
        ("no entries", omh_tui(OMH_PID), json!([])),
        (
            "two sessions held",
            omh_tui(OMH_PID),
            json!([
                live(OMH_SID, &home, "live", OMH_PID),
                live("local-two", &home, "live", OMH_PID)
            ]),
        ),
        (
            "python without the TUI program",
            other_python,
            json!([live(OMH_SID, &home, "live", OMH_PID)]),
        ),
        (
            "not python",
            not_python,
            json!([live(OMH_SID, &home, "live", OMH_PID)]),
        ),
        (
            "relative home",
            omh_tui(OMH_PID),
            json!([live(OMH_SID, std::path::Path::new("rel"), "live", OMH_PID)]),
        ),
    ];
    for (why, tui, sessions) in cases {
        let host = Host::omh(omh_processes(tui), |_| sessions);
        host.store(
            &host.root(),
            json!({"version": [SCHEMA_VERSION], "sessions": [session(OMH_SID)]}),
        );
        let output = host.run(OMH_SID, Read::Tail);
        assert!(!output.status.success(), "{why}");
    }
}

#[test]
fn an_omh_home_outside_the_users_home_is_refused() {
    let outside = tempfile::tempdir().unwrap();
    let host = Host::omh(omh_processes(omh_tui(OMH_PID)), |_| {
        json!([live(OMH_SID, outside.path(), "live", OMH_PID)])
    });
    host.store(
        outside.path(),
        json!({"version": [SCHEMA_VERSION], "sessions": [session(OMH_SID)]}),
    );
    assert!(matches!(
        host.page(OMH_SID, Read::Tail),
        Err(Error::TranscriptUnconfined)
    ));
}

#[test]
fn an_omh_tui_is_hermes_only_by_its_argv() {
    let pane = |agent_session: Value| json!({"result": {"pane": {"agent": "omh", "agent_session": agent_session, "agent_status": "idle", "pane_id": "w1:p1", "terminal_id": "term_1"}}});
    let bound = pane(
        json!({"agent": "hermes", "kind": "id", "source": "omh:live-sessions", "value": OMH_SID, "hermes_home": "/u/.hermes"}),
    );
    let (identity, status) =
        super::super::identity(&bound, &omh_processes(omh_tui(OMH_PID))).unwrap();
    assert_eq!(
        (
            identity.agent,
            identity.pid,
            identity.path.as_str(),
            identity.source.as_str()
        ),
        (Agent::Hermes, Some(304), OMH_SID, "omh:live-sessions")
    );
    assert_eq!(status, "idle");
    // The wrapper, the Hermes launcher, the node frontend and the gateway client are no Hermes process.
    let tree = omh_processes(omh_tui(OMH_PID));
    for process in tree["result"]["process_info"]["foreground_processes"]
        .as_array()
        .unwrap()
    {
        assert_eq!(
            omh_tui_proof(process),
            process["pid"] == OMH_PID,
            "{process}"
        );
    }
    assert!(matches!(
        super::super::identity(&pane(Value::Null), &tree),
        Err(Error::NoTranscript)
    ));
}

fn omh_tui_proof(process: &Value) -> bool {
    super::omh_tui(process)
}

#[test]
fn the_watch_follows_the_database_the_read_opens() {
    let host = Host::new(SID);
    let bin = host.home.path().join(".local/bin");
    let watch = || {
        host_page::watch_on(
            host.home.path(),
            &bin,
            &host.env.borrow(),
            &host.expect(SID),
        )
    };
    assert!(matches!(watch(), Err(Error::NoTranscript)));
    let db = host.store(
        &host.root(),
        json!({"version": [SCHEMA_VERSION], "sessions": [session(SID)], "messages": []}),
    );
    assert_eq!(watch().unwrap(), host_page::watched_file(&db));
    // HERMES_HOME moves the store, and the watch with it.
    let moved = host.store(
        &host.home.path().join("elsewhere"),
        json!({"version": [SCHEMA_VERSION], "sessions": [session(SID)], "messages": []}),
    );
    host.env.replace(vec![(
        "HERMES_HOME".into(),
        host.home.path().join("elsewhere").display().to_string(),
    )]);
    assert_eq!(watch().unwrap(), host_page::watched_file(&moved));
}
