use super::*;
use crate::agent::Agent;
use serde_json::json;
use std::{fs, os::unix::fs::PermissionsExt, process::Command};

fn pane_json(path: &str) -> String {
    serde_json::json!({"id": "cli:pane:get", "result": {"pane": {
        "agent": "omp",
        "agent_session": {"agent": "omp", "kind": "path", "source": "herdr:omp", "value": path},
        "agent_status": "blocked",
        "pane_id": "w1:p1",
        "terminal_id": "term_1",
    }, "type": "pane_info"}})
    .to_string()
}

const PROCESS: &str = r#"{"result":{"process_info":{"foreground_processes":[{"name":"omp","pid":42}],"pane_id":"w1:p1","shell_pid":7}}}"#;

/// The root variables the resolver takes from its shell, unset for every
/// run so only the ones a test names are seen.
const ROOT_VARIABLES: [&str; 7] = [
    "OMP_PROFILE",
    "PI_PROFILE",
    "PI_CONFIG_DIR",
    "PI_CODING_AGENT_DIR",
    "XDG_DATA_HOME",
    "CLAUDE_CONFIG_DIR",
    "CODEX_HOME",
];

/// Runs [`script`] against a fake Herdr in a scratch home, as the host would.
struct Host {
    home: tempfile::TempDir,
    /// The exec shell's own variables beyond HOME and PATH.
    env: std::cell::RefCell<Vec<(String, String)>>,
}

impl Host {
    fn new(reported: &str) -> Self {
        let home = tempfile::tempdir().unwrap();
        let bin = home.path().join(".local/bin");
        fs::create_dir_all(&bin).unwrap();
        fs::write(home.path().join("pane.json"), pane_json(reported)).unwrap();
        fs::write(home.path().join("proc.json"), PROCESS).unwrap();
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
        }
    }

    fn sessions(&self) -> std::path::PathBuf {
        let dir = self.home.path().join(".omp/agent/sessions/-work");
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn run(&self, fetch: Option<Fetch>) -> (Option<u32>, Vec<u8>) {
        // The fake Herdr leads PATH: `command -v herdr` comes first in the
        // host's candidates, and a machine with Herdr in /usr/bin would run it.
        let bin = self.home.path().join(".local/bin");
        let mut command = Command::new("/bin/sh");
        for key in ROOT_VARIABLES {
            command.env_remove(key);
        }
        let output = command
            .arg("-c")
            .arg(script(BackendSource::Herdr("lab"), "w1:p1", fetch))
            .envs(self.env.borrow().iter().cloned())
            .env("HOME", self.home.path())
            .env("PATH", format!("{}:/usr/bin:/bin", bin.display()))
            .output()
            .unwrap();
        let status = output
            .status
            .code()
            .and_then(|code| u32::try_from(code).ok());
        (status, output.stdout)
    }

    /// The pane's foreground process: `name`, pid 42, with the `argv` Herdr
    /// reports for it; the shell runs with HOME and `variables`.
    fn agent(&self, name: &str, argv: &[&str], variables: &[(&str, String)]) {
        let process = serde_json::json!({"result": {"process_info": {
            "foreground_processes": [{"name": name, "pid": 42, "argv": argv}],
            "pane_id": "w1:p1", "shell_pid": 7}}});
        fs::write(self.home.path().join("proc.json"), process.to_string()).unwrap();
        self.env.replace(
            variables
                .iter()
                .map(|(key, value)| (key.to_string(), value.clone()))
                .collect(),
        );
    }
}

fn tail(path: &str) -> Option<Fetch<'_>> {
    Some(Fetch::Lines(Target {
        path,
        read: Read::Tail,
        window: 1024,
    }))
}

#[test]
fn host_reports_identity_and_the_file_herdr_names() {
    let host = Host::new("unused");
    let file = host.sessions().join("s.jsonl");
    fs::write(&file, "{\"type\":\"session\",\"id\":\"a\"}\n").unwrap();
    let path = file.to_str().unwrap().to_owned();
    fs::write(host.home.path().join("pane.json"), pane_json(&path)).unwrap();

    let (status, out) = host.run(tail(&path));
    let reply = parse_reply(status, &out).unwrap();
    let (identity, status) = identity(&reply.pane, &reply.process).unwrap();
    assert_eq!(
        identity,
        Identity {
            pane_id: "w1:p1".into(),
            terminal_id: "term_1".into(),
            pid: Some(42),
            path,
            ..Identity::default()
        }
    );
    assert_eq!(status, "blocked");
    let file = reply.file.unwrap();
    assert_eq!((file.size, file.start), (28, 0));
    assert_eq!(file.data, b"{\"type\":\"session\",\"id\":\"a\"}\n");
}

#[test]
fn host_refuses_a_session_file_that_links_outside_the_session_folder() {
    let host = Host::new("unused");
    let secret = host.home.path().join("secret.jsonl");
    fs::write(&secret, "{}\n").unwrap();
    let link = host.sessions().join("evil.jsonl");
    std::os::unix::fs::symlink(&secret, &link).unwrap();

    let (status, out) = host.run(tail(link.to_str().unwrap()));
    assert!(matches!(
        parse_reply(status, &out),
        Err(Error::TranscriptUnconfined)
    ));
}

#[test]
fn identity_refuses_panes_without_an_omp_session_file() {
    let process = Value::Null;
    let mut pane: Value =
        serde_json::from_str(&pane_json("/home/u/.omp/agent/sessions/x/s.jsonl")).unwrap();
    assert_eq!(identity(&pane, &process).unwrap().0.pid, None);

    pane["result"]["pane"]["agent_session"]["value"] =
        "/home/u/.omp/agent/sessions/../../.ssh/k.jsonl".into();
    assert!(matches!(
        identity(&pane, &process),
        Err(Error::TranscriptUnconfined)
    ));
    pane["result"]["pane"]["agent_session"]["value"] = "/etc/passwd".into();
    assert!(matches!(
        identity(&pane, &process),
        Err(Error::TranscriptUnconfined)
    ));
    pane["result"]["pane"]["agent_session"]["agent"] = "claude".into();
    assert!(matches!(
        identity(&pane, &process),
        Err(Error::NoTranscript)
    ));
}

#[test]
fn a_gemini_pane_is_named_only_by_its_binding_never_by_a_reported_ref() {
    // Even beside a session ref Herdr could report, a Gemini pane without
    // the owned launcher's tokens is refused, not read as that ref.
    let mut pane: Value =
        serde_json::from_str(&pane_json("/home/u/.omp/agent/sessions/x/s.jsonl")).unwrap();
    pane["result"]["pane"]["agent"] = "gemini".into();
    assert!(matches!(
        identity(&pane, &Value::Null),
        Err(Error::Transcript(Stop::UnsupportedFormat(
            "gemini_session_unbound"
        )))
    ));
    let id = "0b9c6f1e-1a2b-4c3d-8e9f-0123456789ab";
    pane["result"]["pane"]["tokens"] = serde_json::json!({
        "hl_gemini_id": id, "hl_gemini_pid": "42", "hl_gemini_gen": "0123456789abcdef0123456789abcdef",
    });
    let launcher = serde_json::json!({"result": {"process_info": {"foreground_processes": [
        {"pid": 42, "argv": ["/usr/bin/node", "/home/u/.local/share/herdline/gemini"]},
    ]}}});
    let (identity, status) = identity(&pane, &launcher).unwrap();
    assert_eq!(
        (
            identity.agent.name(),
            identity.path.as_str(),
            identity.pid,
            status.as_str()
        ),
        ("gemini", id, Some(42), "blocked")
    );
}

#[test]
fn a_letta_pane_is_named_only_by_herdrs_letta_ref_beside_its_one_foreground_letta() {
    let mut pane: Value = serde_json::from_str(&pane_json("x")).unwrap();
    pane["result"]["pane"]["agent"] = "letta".into();
    pane["result"]["pane"]["agent_session"] = serde_json::json!({"agent": "letta", "kind": "id", "source": "herdr:letta", "value": "agent-1:conv-2"});
    let letta = |pids: &[u64]| {
        let list: Vec<Value> = pids
            .iter()
            .map(|pid| serde_json::json!({"name": "letta", "pid": pid}))
            .collect();
        serde_json::json!({"result": {"process_info": {"foreground_processes": list}}})
    };
    let (identity, status) = identity(&pane, &letta(&[42])).unwrap();
    assert_eq!(
        (
            identity.agent.name(),
            identity.path.as_str(),
            identity.pid,
            identity.source.as_str(),
            status.as_str()
        ),
        (
            "letta",
            "agent-1:conv-2",
            Some(42),
            "herdr:letta",
            "blocked"
        )
    );
    // No letta in the foreground, or two: none is guessed.
    let omp: Value = serde_json::from_str(PROCESS).unwrap();
    assert!(matches!(identity_of(&pane, &omp), Err(Error::NoTranscript)));
    assert!(matches!(
        identity_of(&pane, &letta(&[42, 43])),
        Err(Error::NoTranscript)
    ));
    // A ref Herdr did not give as its own Letta id is refused in words.
    pane["result"]["pane"]["agent_session"]["source"] = "hook".into();
    assert!(matches!(
        identity_of(&pane, &letta(&[42])),
        Err(Error::Transcript(Stop::UnsupportedFormat(
            "letta_local_format"
        )))
    ));
}

fn identity_of(pane: &Value, process: &Value) -> Result<Identity> {
    identity(pane, process).map(|(identity, _)| identity)
}

/// Reads `bytes[start..start + len]` of `content` like the host does.
fn file(content: &[u8], start: u64, len: u64) -> File<'_> {
    let from = usize::try_from(start).unwrap().min(content.len());
    let to = usize::try_from(start + len).unwrap().min(content.len());
    File {
        size: content.len() as u64,
        start,
        data: &content[from..to],
    }
}

fn read<'a>(content: &'a [u8], read: Read, window: u64) -> Plan<'a> {
    let (start, len) = match read {
        Read::Tail => (content.len().saturating_sub(window as usize) as u64, window),
        Read::After { offset } if offset > 0 => (offset - 1, window + 1),
        Read::After { offset } => (offset, window),
        Read::Before { offset } => (
            offset.saturating_sub(window),
            offset - offset.saturating_sub(window),
        ),
    };
    plan(read, &file(content, start, len), window)
}

#[test]
fn pages_cover_every_line_once_and_never_a_partial_one() {
    let lines: Vec<String> = (0..40)
        .map(|n| format!("{{\"id\":\"{n}\",\"pad\":\"{}\"}}\n", "x".repeat(n * 3)))
        .collect();
    let mut content = lines.concat().into_bytes();
    // A line still being written when the file is read.
    content.extend_from_slice(b"{\"id\":\"half");
    let window = 300;

    let mut seen = Vec::new();
    let Plan::Lines {
        mut start,
        end,
        lines: newest,
    } = read(&content, Read::Tail, window)
    else {
        panic!("tail found no line");
    };
    seen.extend(entries(Agent::Omp, newest, start));
    while start > 0 {
        match read(&content, Read::Before { offset: start }, window) {
            Plan::Lines {
                start: older,
                lines,
                ..
            } => {
                seen.extend(entries(Agent::Omp, lines, older));
                start = older;
            }
            other => panic!("before {start}: {other:?}"),
        }
    }
    seen.sort_by_key(|entry| entry.offset);
    let ids: Vec<_> = seen.iter().map(|entry| entry.id.clone().unwrap()).collect();
    assert_eq!(ids, (0..40).map(|n| n.to_string()).collect::<Vec<_>>());

    // The partial line is not consumed; once finished, it is read after `end`.
    assert_eq!(end as usize, lines.concat().len());
    content.extend_from_slice(b"\"}\n");
    let Plan::Lines { lines, .. } = read(&content, Read::After { offset: end }, window) else {
        panic!("after found nothing");
    };
    assert_eq!(
        entries(Agent::Omp, lines, end)[0].id.as_deref(),
        Some("half")
    );
}

#[test]
fn a_shorter_or_rewritten_file_is_reread_from_its_end() {
    let content = b"{\"id\":\"a\"}\n{\"id\":\"b\"}\n";
    assert_eq!(
        read(content, Read::After { offset: 40 }, 64),
        Plan::Rewritten
    );
    // `offset` 5 is not a line boundary of this file any more.
    assert_eq!(
        read(content, Read::After { offset: 5 }, 64),
        Plan::Rewritten
    );
    assert_eq!(
        read(content, Read::Before { offset: 5 }, 64),
        Plan::Rewritten
    );
}

#[test]
fn a_line_longer_than_the_window_asks_for_a_larger_one() {
    let content = format!("{{\"id\":\"a\"}}\n{{\"id\":\"{}\"}}\n", "y".repeat(500));
    assert_eq!(
        read(content.as_bytes(), Read::After { offset: 11 }, 64),
        Plan::Grow
    );
    assert_eq!(read(content.as_bytes(), Read::Tail, 64), Plan::Grow);
    assert!(matches!(
        read(content.as_bytes(), Read::Tail, 1024),
        Plan::Lines { start: 0, .. }
    ));
}

#[test]
fn entries_keep_the_branch_links_and_cap_untrusted_text() {
    let long = "z".repeat(RESULT_LIMIT + 10);
    let lines = [
        r#"{"type":"model_change","id":"m","parentId":null}"#.to_owned(),
        r#"{"type":"message","id":"u","parentId":"m","message":{"role":"user","content":"hi"}}"#.to_owned(),
        r#"{"type":"message","id":"a","parentId":"u","message":{"role":"assistant","content":[{"type":"thinking","thinking":"hmm"},{"type":"toolCall","id":"t1","name":"bash","intent":"Listing","arguments":{"command":"ls","i":"Listing"}}]}}"#.to_owned(),
        format!(r#"{{"type":"message","id":"r","parentId":"a","message":{{"role":"toolResult","toolCallId":"t1","toolName":"bash","isError":true,"content":[{{"type":"text","text":"\u001b[31mred\u001b[0m {long}"}}]}}}}"#),
        r#"{"type":"message","id":"c","parentId":"r","message":{"role":"custom","display":false,"content":"hidden"}}"#.to_owned(),
        "not json".to_owned(),
    ];
    let text = lines
        .iter()
        .map(|line| format!("{line}\n"))
        .collect::<String>();
    let entries = entries(Agent::Omp, text.as_bytes(), 100);

    assert_eq!(entries.len(), 5);
    assert_eq!(entries[0].kind, Kind::Other);
    assert_eq!(
        (entries[1].offset, entries[1].parent_id.as_deref()),
        (100 + lines[0].len() as u64 + 1, Some("m"))
    );
    assert_eq!(
        entries[1].blocks,
        vec![Block::Text {
            text: "hi".into(),
            truncated: false
        }]
    );
    assert_eq!(
        entries[2].blocks,
        vec![
            Block::Thinking {
                text: "hmm".into(),
                truncated: false
            },
            Block::ToolCall {
                call_id: "t1".into(),
                name: "bash".into(),
                args: "{\n  \"command\": \"ls\"\n}".into(),
                intent: Some("Listing".into()),
                truncated: false,
            },
        ]
    );
    let Block::ToolResult {
        call_id,
        text,
        is_error,
        truncated,
        ..
    } = &entries[3].blocks[0]
    else {
        panic!("not a tool result");
    };
    assert_eq!(
        (call_id.as_str(), *is_error, *truncated),
        ("t1", true, true)
    );
    assert!(text.starts_with("red z") && text.len() == RESULT_LIMIT);
    assert_eq!((entries[4].kind, entries[4].blocks.len()), (Kind::Other, 0));
}

#[test]
fn a_turn_stopped_or_failed_ends_with_its_stop_line() {
    let long = "x ".repeat(200);
    let lines = [
        r#"{"type":"message","id":"s","message":{"role":"assistant","content":[],"stopReason":"aborted","errorMessage":"Interrupted by user"}}"#.to_owned(),
        r#"{"type":"message","id":"e","message":{"role":"assistant","content":[{"type":"text","text":"partial"}],"stopReason":"error","errorMessage":"Connection\n reset"}}"#.to_owned(),
        format!(r#"{{"type":"message","id":"l","message":{{"role":"assistant","content":[],"stopReason":"error","errorMessage":"{long}"}}}}"#),
        r#"{"type":"message","id":"d","message":{"role":"assistant","content":[],"stopReason":"stop"}}"#.to_owned(),
        // Only an assistant's turn has a stop.
        r#"{"type":"message","id":"u","message":{"role":"user","content":"hi","stopReason":"aborted"}}"#.to_owned(),
    ];
    let text: String = lines.iter().map(|line| format!("{line}\n")).collect();
    let entries = entries(Agent::Omp, text.as_bytes(), 0);
    let stop = |entry: &Entry| match entry.blocks.last() {
        Some(Block::Marker {
            marker,
            text,
            truncated,
        }) => Some((*marker, text.clone(), *truncated)),
        _ => None,
    };

    // A stop says no more than that: OMP's "Interrupted by user" is the stop itself.
    assert_eq!(
        stop(&entries[0]),
        Some((Marker::Stopped, String::new(), false))
    );
    // A failure is no stop: it keeps its reply and adds its message, on one line.
    assert!(matches!(
        entries[1].blocks.first(),
        Some(Block::Text { .. })
    ));
    assert_eq!(
        stop(&entries[1]),
        Some((Marker::Failed, "Connection reset".to_owned(), false))
    );
    let (_, cut, truncated) = stop(&entries[2]).unwrap();
    assert!(truncated && cut.len() <= 160);
    assert_eq!(stop(&entries[3]), None);
    assert_eq!(stop(&entries[4]), None);
}

#[test]
fn messages_keep_their_time_usage_stop_reason_and_exit_code() {
    let lines = [
        r#"{"type":"message","id":"u","timestamp":"2026-11-09T13:23:53.579Z","message":{"role":"user","content":"hi","timestamp":1794230633466,"model":"untrusted-user-model","provider":"untrusted-user-provider"}}"#,
        r#"{"type":"message","id":"a","message":{"role":"assistant","model":"recorded-model","provider":"recorded-provider","content":[],"timestamp":1794230634000,"stopReason":"toolUse","duration":7052.6,"ttft":4058.03,"usage":{"input":10,"output":5,"cacheRead":0,"cacheWrite":7,"totalTokens":15,"cost":{"total":0.25}}}}"#,
        r#"{"type":"message","id":"r","message":{"role":"toolResult","toolCallId":"t1","toolName":"bash","content":[],"details":{"exitCode":-1,"wallTimeMs":3.5}}}"#,
        // Untrusted numbers: a negative count drops the usage, a bad cost only the cost.
        r#"{"type":"message","id":"b","message":{"role":"assistant","content":[],"usage":{"input":-1,"output":0,"totalTokens":0}}}"#,
        r#"{"type":"message","id":"c","message":{"role":"assistant","content":[],"duration":-4,"usage":{"input":1,"output":1,"totalTokens":2,"cost":{"total":-3}}}}"#,
        r#"{"type":"message","id":"h","message":{"role":"custom","display":false,"timestamp":5,"content":"x"}}"#,
    ];
    let text: String = lines.iter().map(|line| format!("{line}\n")).collect();
    let entries = entries(Agent::Omp, text.as_bytes(), 0);

    assert_eq!(entries[0].timestamp, Some(1_794_230_633_466));
    assert_eq!(
        (entries[0].usage, entries[0].stop_reason.as_deref()),
        (None, None)
    );
    assert_eq!(entries[1].stop_reason.as_deref(), Some("toolUse"));
    assert_eq!(
        (entries[0].model.as_deref(), entries[0].provider.as_deref()),
        (None, None)
    );
    assert_eq!(
        (entries[1].model.as_deref(), entries[1].provider.as_deref()),
        (Some("recorded-model"), Some("recorded-provider"))
    );
    assert_eq!(
        (entries[3].model.as_deref(), entries[3].provider.as_deref()),
        (None, None)
    );
    assert_eq!(
        entries[1].usage,
        Some(Usage {
            input: 10,
            output: 5,
            total_tokens: 15,
            cost: Some(0.25),
            cache_read: Some(0),
            cache_write: Some(7),
            duration_ms: Some(7053),
            ttft_ms: Some(4058),
        })
    );
    let Block::ToolResult { exit_code, .. } = &entries[2].blocks[0] else {
        panic!("not a tool result");
    };
    assert_eq!(*exit_code, Some(-1));
    assert_eq!(entries[2].timestamp, None);
    assert_eq!(entries[3].usage, None);
    assert_eq!(
        entries[4]
            .usage
            .map(|usage| (usage.cost, usage.duration_ms)),
        Some((None, None))
    );
    assert_eq!((entries[5].kind, entries[5].timestamp), (Kind::Other, None));

    let json = serde_json::to_value(&entries[1]).unwrap();
    assert_eq!(json["usage"]["total_tokens"], 15);
    assert_eq!(json["stop_reason"], "toolUse");
}

/// The smallest bytes Android takes for a PNG: the signature and some IHDR.
const PNG: &[u8] = b"\x89PNG\r\n\x1a\n\0\0\0\rIHDR";
const HASH: &str = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

impl Host {
    /// A host whose pane shows the session file `s.jsonl` holding `lines`,
    /// run by `omp <args>` in a shell with, besides HOME, `env`.
    fn with_session(lines: &str, args: &[&str], env: &[(&str, &str)]) -> (Self, Identity) {
        let host = Host::new("unused");
        let file = host.sessions().join("s.jsonl");
        fs::write(&file, lines).unwrap();
        let path = file.to_str().unwrap().to_owned();
        fs::write(host.home.path().join("pane.json"), pane_json(&path)).unwrap();
        let argv: Vec<&str> = ["omp"].into_iter().chain(args.iter().copied()).collect();
        let env: Vec<_> = env
            .iter()
            .map(|(key, value)| (*key, value.to_string()))
            .collect();
        host.agent("omp", &argv, &env);
        let identity = Identity {
            pane_id: "w1:p1".into(),
            terminal_id: "term_1".into(),
            pid: Some(42),
            path,
            ..Identity::default()
        };
        (host, identity)
    }

    fn store(&self, dir: &str) -> std::path::PathBuf {
        let dir = self.home.path().join(dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    /// What a media read of `media` answers for the instance `expect`.
    fn media(&self, expect: &Identity, media: &Media) -> MediaOutcome {
        let fetch = Fetch::Image {
            path: &expect.path,
            offset: media.offset,
            len: media.end - media.offset,
            blob: media
                .blob
                .as_deref()
                .map(|hash| (hash, expect.pid.unwrap())),
        };
        let (status, out) = self.run(Some(fetch));
        media_outcome(
            BackendSource::Herdr("lab"),
            "w1:p1",
            status,
            &out,
            expect,
            media,
        )
        .unwrap()
    }
}

/// A user message with a text part and, as part 1, an image of `data`.
fn image_line(id: &str, data: &str) -> String {
    format!(
        r#"{{"type":"message","id":"{id}","message":{{"role":"user","content":[{{"type":"text","text":"look"}},{{"type":"image","data":"{data}","mimeType":"image/jpeg"}}]}}}}"#
    ) + "\n"
}

/// A media read of image `part` of `entries[index]`.
fn at(entries: &[Entry], index: usize, part: usize, blob: Option<&str>) -> Media {
    Media {
        v: MEDIA_VERSION,
        entry: entries[index].id.clone(),
        offset: entries[index].offset,
        end: entries[index].end,
        part,
        blob: blob.map(str::to_owned),
    }
}

fn sha(bytes: &[u8]) -> String {
    hex(&HashAlg::Sha256.digest(bytes))
}

fn refused(error: Refusal) -> MediaOutcome {
    MediaOutcome::Refused { error }
}

fn png() -> MediaOutcome {
    MediaOutcome::Image {
        mime: "image/png",
        data: STANDARD.encode(PNG),
    }
}

#[test]
fn a_blob_is_served_only_as_its_entry_names_it_and_only_whole() {
    let names = [
        sha(PNG),
        sha(b"corrupt"),
        sha(b"linked"),
        sha(b"missing"),
        sha(b"big"),
        sha(b"plain text"),
    ];
    let text: String = names
        .iter()
        .enumerate()
        .map(|(index, hash)| image_line(&format!("e{index}"), &format!("blob:sha256:{hash}")))
        .collect();
    let (host, identity) = Host::with_session(&text, &[], &[]);
    let parsed = entries(Agent::Omp, text.as_bytes(), 0);
    assert_eq!(
        parsed[0].blocks[1],
        Block::Image(Image {
            part: 1,
            source: Source::Blob {
                hash: names[0].clone()
            }
        })
    );
    let store = host.store(".omp/agent/blobs");
    fs::write(store.join(&names[0]), PNG).unwrap();
    fs::write(store.join(&names[1]), PNG).unwrap();
    let outside = host.home.path().join("secret.png");
    fs::write(&outside, PNG).unwrap();
    std::os::unix::fs::symlink(&outside, store.join(&names[2])).unwrap();
    fs::File::create(store.join(&names[4]))
        .unwrap()
        .set_len(MAX_IMAGE + 1)
        .unwrap();
    fs::write(store.join(&names[5]), "plain text").unwrap();
    let read = |index: usize| host.media(&identity, &at(&parsed, index, 1, Some(&names[index])));

    assert_eq!(read(0), png());
    assert_eq!(read(1), refused(Refusal::Corrupt));
    assert_eq!(read(2), refused(Refusal::Unconfined));
    assert_eq!(read(3), refused(Refusal::Missing));
    assert_eq!(read(4), refused(Refusal::TooLarge));
    assert_eq!(read(5), refused(Refusal::Unsupported));

    // The store holds it, but this entry names another blob.
    let unnamed = at(&parsed, 5, 1, Some(&names[0]));
    assert_eq!(host.media(&identity, &unnamed), refused(Refusal::Moved));
    let other_entry = Media {
        entry: Some("e1".into()),
        ..at(&parsed, 0, 1, Some(&names[0]))
    };
    assert_eq!(host.media(&identity, &other_entry), refused(Refusal::Moved));
    assert_eq!(
        host.media(&identity, &at(&parsed, 0, 0, Some(&names[0]))),
        refused(Refusal::Moved)
    );
    // A blob reference is not read as inline data.
    assert_eq!(
        host.media(&identity, &at(&parsed, 0, 1, None)),
        refused(Refusal::Moved)
    );
}

#[test]
fn the_blob_store_is_the_one_the_omp_process_uses() {
    let hash = sha(PNG);
    let text = image_line("u", &format!("blob:sha256:{hash}"));
    let parsed = entries(Agent::Omp, text.as_bytes(), 0);
    let media = at(&parsed, 0, 1, Some(&hash));

    // A profile in its arguments: that profile's store, not the default one.
    let (host, identity) =
        Host::with_session(&text, &["--profile", "qa"], &[("OMP_PROFILE", "other")]);
    fs::write(host.store(".omp/agent/blobs").join(&hash), PNG).unwrap();
    assert_eq!(host.media(&identity, &media), refused(Refusal::Missing));
    fs::write(host.store(".omp/profiles/qa/agent/blobs").join(&hash), PNG).unwrap();
    assert_eq!(host.media(&identity, &media), png());

    let (host, identity) = Host::with_session(&text, &[], &[("OMP_PROFILE", "qa")]);
    fs::write(host.store(".omp/profiles/qa/agent/blobs").join(&hash), PNG).unwrap();
    assert_eq!(host.media(&identity, &media), png());

    // A layout it cannot pin down is refused, not read from the default store.
    let (host, identity) = Host::with_session(&text, &[], &[("PI_CONFIG_DIR", ".elsewhere")]);
    fs::write(host.store(".omp/agent/blobs").join(&hash), PNG).unwrap();
    assert_eq!(
        host.media(&identity, &media),
        refused(Refusal::UnknownStore)
    );
}

#[test]
fn an_image_of_another_instance_is_refused() {
    let hash = sha(PNG);
    let text = image_line("u", &format!("blob:sha256:{hash}"));
    let parsed = entries(Agent::Omp, text.as_bytes(), 0);
    let (host, identity) = Host::with_session(&text, &[], &[]);
    fs::write(host.store(".omp/agent/blobs").join(&hash), PNG).unwrap();
    let replaced = Identity {
        pid: identity.pid.map(|pid| pid + 1),
        ..identity.clone()
    };
    assert_eq!(
        host.media(&replaced, &at(&parsed, 0, 1, Some(&hash))),
        refused(Refusal::InstanceChanged)
    );
    let other_file = Identity {
        path: identity.path.replace("s.jsonl", "t.jsonl"),
        ..identity
    };
    assert_eq!(
        host.media(&other_file, &at(&parsed, 0, 1, None)),
        refused(Refusal::InstanceChanged)
    );
}

#[test]
fn only_canonical_blob_names_are_kept() {
    for bad in [
        HASH[1..].to_owned(),
        HASH.to_uppercase(),
        "../../../../etc/passwd".to_owned(),
        format!("{}/..", &HASH[..61]),
    ] {
        assert!(!blob_hash(&bad), "{bad}");
        let line = format!(
            r#"{{"type":"message","id":"u","message":{{"role":"user","content":[{{"type":"image","data":"blob:sha256:{bad}"}}]}}}}"#
        );
        let entries = entries(Agent::Omp, format!("{line}\n").as_bytes(), 0);
        assert_eq!(
            entries[0].blocks,
            vec![Block::Image(Image {
                part: 0,
                source: Source::Unreadable
            })]
        );
    }
}

#[test]
fn inline_images_are_read_from_their_own_line_only() {
    let data = STANDARD.encode(PNG);
    let text = image_line("x", "")
        + &image_line("u", &data)
        + &image_line("bad", "!!!!")
        + &image_line("txt", &STANDARD.encode("plain text"));
    let (host, identity) = Host::with_session(&text, &[], &[]);
    let parsed = entries(Agent::Omp, text.as_bytes(), 0);
    let at = |index: usize, part: usize| at(&parsed, index, part, None);

    assert_eq!(
        parsed[1].blocks[1],
        Block::Image(Image {
            part: 1,
            source: Source::Inline {
                bytes: PNG.len() as u64
            }
        })
    );
    assert_eq!(
        parsed[0].blocks[1],
        Block::Image(Image {
            part: 1,
            source: Source::Unreadable
        })
    );
    // The MIME comes from the bytes, not the transcript's claim.
    assert_eq!(host.media(&identity, &at(1, 1)), png());
    assert_eq!(host.media(&identity, &at(1, 0)), refused(Refusal::Moved));
    let wrong_id = Media {
        entry: Some("x".into()),
        ..at(1, 1)
    };
    assert_eq!(host.media(&identity, &wrong_id), refused(Refusal::Moved));
    assert_eq!(
        host.media(&identity, &at(2, 1)),
        refused(Refusal::Unsupported)
    );
    assert_eq!(
        host.media(&identity, &at(3, 1)),
        refused(Refusal::Unsupported)
    );

    // A rewritten file no longer holds the entry where it was.
    fs::write(&identity.path, format!("{{}}\n{text}")).unwrap();
    assert_eq!(host.media(&identity, &at(1, 1)), refused(Refusal::Moved));
}

#[test]
fn entries_record_their_end_and_how_a_user_message_was_steered() {
    let lines = [
        r#"{"type":"message","id":"q","message":{"role":"user","content":"later","steering":true}}"#,
        r#"{"type":"message","id":"l","message":{"role":"user","content":"now","steering":true,"liveSteered":true}}"#,
        r#"{"type":"message","id":"p","message":{"role":"user","content":"plain"}}"#,
        r#"{"type":"message","id":"a","message":{"role":"assistant","content":[],"liveSteered":true}}"#,
    ];
    let text: String = lines.iter().map(|line| format!("{line}\n")).collect();
    let entries = entries(Agent::Omp, text.as_bytes(), 10);
    assert_eq!(
        (entries[0].offset, entries[0].end),
        (10, 10 + lines[0].len() as u64 + 1)
    );
    assert_eq!(entries[1].offset, entries[0].end);
    assert_eq!(
        entries.iter().map(|entry| entry.steer).collect::<Vec<_>>(),
        [Some(Steer::Steering), Some(Steer::Live), None, None]
    );
    assert_eq!(serde_json::to_value(&entries[1]).unwrap()["steer"], "live");
}

#[test]
fn recorded_form_answers_keep_variants_and_timeout_without_guessing() {
    let line = r#"{"type":"message","id":"r","message":{"role":"toolResult","toolCallId":"ask-1","toolName":"ask","content":[],"details":{"timedOut":true,"answers":[{"name":"db","question":"Database?","answer":"Redis","options":[{"label":"SQLite","selected":false},{"label":"Redis","selected":true}]},{"name":"bad","answer":"missing question"}]}}}"#;
    let parsed = entries(Agent::Omp, format!("{line}\n").as_bytes(), 0);
    let Block::ToolResult {
        answers, timed_out, ..
    } = &parsed[0].blocks[0]
    else {
        panic!("not a result");
    };
    assert!(*timed_out);
    assert_eq!(answers.len(), 1);
    assert_eq!(answers[0].answer, "Redis");
    assert_eq!(
        answers[0].options,
        vec![
            FormAnswerOption {
                label: "SQLite".into(),
                selected: false
            },
            FormAnswerOption {
                label: "Redis".into(),
                selected: true
            },
        ]
    );
    let other = entries(
        Agent::Omp,
        format!(
            "{}\n",
            line.replace("\"toolName\":\"ask\"", "\"toolName\":\"bash\"")
        )
        .as_bytes(),
        0,
    );
    let Block::ToolResult {
        answers, timed_out, ..
    } = &other[0].blocks[0]
    else {
        panic!("not a result");
    };
    assert!(answers.is_empty());
    assert!(!timed_out);
}

#[test]
fn each_engine_reads_only_its_reported_session_and_reopens_its_inline_image() {
    let id = "11111111-2222-4333-8444-555555555555";
    for agent in ["pi", "claude", "codex"] {
        let host = Host::new("unused");
        let (relative, body) = match agent {
            "pi" => (
                ".pi/agent/sessions/work/s.jsonl".to_owned(),
                serde_json::json!({"type":"message","id":"m","message":{"role":"user","content":[{"type":"image","data":STANDARD.encode(PNG)}]}}),
            ),
            "claude" => (
                format!(".claude/projects/work/{id}.jsonl"),
                serde_json::json!({"type":"user","uuid":"m","message":{"role":"user","content":[{"type":"image","source":{"type":"base64","data":STANDARD.encode(PNG)}}]}}),
            ),
            _ => (
                format!(".codex/sessions/2026/11/12/rollout-test-{id}.jsonl"),
                serde_json::json!({"type":"response_item","payload":{"type":"message","id":"m","role":"user","content":[{"type":"input_image","image_url":format!("data:image/png;base64,{}",STANDARD.encode(PNG))}]}}),
            ),
        };
        let path = host.home.path().join(relative);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        let line = format!("{body}\n");
        fs::write(&path, &line).unwrap();
        let reference = if agent == "pi" {
            path.to_str().unwrap()
        } else {
            id
        };
        let mut pane: Value = serde_json::from_str(&pane_json(reference)).unwrap();
        pane["result"]["pane"]["agent"] = agent.into();
        pane["result"]["pane"]["agent_session"] = serde_json::json!({"agent":agent,"source":format!("herdr:{agent}"),"kind":if agent=="pi" {"path"} else {"id"},"value":reference});
        fs::write(host.home.path().join("pane.json"), pane.to_string()).unwrap();
        fs::write(
            host.home.path().join("proc.json"),
            PROCESS.replace("omp", agent),
        )
        .unwrap();
        let (exit, bytes) = host.run(tail(reference));
        let reply = parse_reply(exit, &bytes).unwrap();
        let identity = identity(&reply.pane, &reply.process).unwrap().0;
        let file = reply.file.unwrap();
        assert_eq!(file.data, line.as_bytes(), "{agent}");
        let parsed = entries(identity.agent, file.data, 0);
        let media = Media {
            v: MEDIA_VERSION,
            entry: parsed[0].id.clone(),
            offset: 0,
            end: line.len() as u64,
            part: 0,
            blob: None,
        };
        let (exit, bytes) = host.run(Some(Fetch::Image {
            path: reference,
            offset: 0,
            len: line.len() as u64,
            blob: None,
        }));
        assert!(
            matches!(
                media_outcome(
                    BackendSource::Herdr("lab"),
                    "w1:p1",
                    exit,
                    &bytes,
                    &identity,
                    &media
                )
                .unwrap(),
                MediaOutcome::Image {
                    mime: "image/png",
                    ..
                }
            ),
            "{agent}"
        );
    }
}

#[test]
fn rfc3339_dates_use_real_calendar_zones_and_fractional_seconds() {
    assert_eq!(iso_timestamp("1970-01-01T00:00:00Z"), Some(0));
    assert_eq!(
        iso_timestamp("2026-11-12T03:00:00.1+03:00"),
        Some(1_794_441_600_100)
    );
    for invalid in ["", "short", "2026-02-30T00:00:00Z", "2026-11-12T25:00:00Z"] {
        assert_eq!(iso_timestamp(invalid), None);
    }
}

#[test]
fn configured_session_roots_are_read_only_when_the_foreground_process_names_them() {
    let id = "11111111-2222-4333-8444-555555555555";
    let cases = [
        (
            "omp",
            "OMP_PROFILE",
            "work",
            ".omp/profiles/work/agent/sessions/p/s.jsonl",
        ),
        (
            "omp",
            "PI_CODING_AGENT_DIR",
            "custom-agent",
            "custom-agent/sessions/p/s.jsonl",
        ),
        (
            "omp",
            "XDG_DATA_HOME",
            "data",
            "data/omp/sessions/p/s.jsonl",
        ),
        (
            "omp",
            "PI_CONFIG_DIR",
            "custom-config",
            "custom-config/agent/sessions/p/s.jsonl",
        ),
        (
            "pi",
            "PI_CODING_AGENT_DIR",
            "pi-state",
            "pi-state/sessions/p/s.jsonl",
        ),
        (
            "claude",
            "CLAUDE_CONFIG_DIR",
            "claude-state",
            "claude-state/projects/p/11111111-2222-4333-8444-555555555555.jsonl",
        ),
        (
            "codex",
            "CODEX_HOME",
            "codex-state",
            "codex-state/sessions/rollout-test-11111111-2222-4333-8444-555555555555.jsonl",
        ),
    ];
    for (agent, variable, setting, relative) in cases {
        let host = Host::new("unused");
        let file = host.home.path().join(relative);
        fs::create_dir_all(file.parent().unwrap()).unwrap();
        fs::write(&file, "{\"type\":\"session\",\"id\":\"configured\"}\n").unwrap();
        let setting = if variable == "OMP_PROFILE" || variable == "PI_CONFIG_DIR" {
            setting.to_owned()
        } else {
            host.home
                .path()
                .join(setting)
                .to_string_lossy()
                .into_owned()
        };
        let reference = if agent == "omp" || agent == "pi" {
            file.to_str().unwrap()
        } else {
            id
        };
        let mut pane: Value = serde_json::from_str(&pane_json(reference)).unwrap();
        pane["result"]["pane"]["agent"] = agent.into();
        pane["result"]["pane"]["agent_session"] = serde_json::json!({"agent":agent,"source":format!("herdr:{agent}"),"kind":if agent=="omp"||agent=="pi" {"path"} else {"id"},"value":reference});
        fs::write(host.home.path().join("pane.json"), pane.to_string()).unwrap();
        host.agent(agent, &[agent], &[(variable, setting)]);
        let (status, bytes) = host.run(tail(reference));
        let reply = parse_reply(status, &bytes).unwrap();
        assert_eq!(
            reply.file.unwrap().data,
            fs::read(&file).unwrap(),
            "{agent}/{variable}"
        );
        // A valid configured root does not authorize another file under HOME.
        let outside = host.home.path().join("not-an-agent-store/s.jsonl");
        fs::create_dir_all(outside.parent().unwrap()).unwrap();
        fs::write(&outside, "{}\n").unwrap();
        let unconfined = if agent == "omp" || agent == "pi" {
            outside
        } else {
            fs::remove_file(&file).unwrap();
            std::os::unix::fs::symlink(&outside, &file).unwrap();
            file
        };
        let reported = if agent == "omp" || agent == "pi" {
            unconfined.to_str().unwrap()
        } else {
            id
        };
        pane["result"]["pane"]["agent_session"]["value"] = reported.into();
        fs::write(host.home.path().join("pane.json"), pane.to_string()).unwrap();
        let (status, bytes) = host.run(tail(reported));
        assert!(
            matches!(
                parse_reply(status, &bytes),
                Err(Error::TranscriptUnconfined)
            ),
            "{agent}/{variable}"
        );
    }
}

#[test]
fn configured_session_roots_do_not_follow_overrides_the_agent_ignores() {
    type Case<'a> = (&'a [&'a str], &'a [(&'a str, &'a str)], &'a str, &'a str);
    let cases: &[Case<'_>] = &[
        (
            &["--profile", "qa", "--profile=work"],
            &[
                ("OMP_PROFILE", "other"),
                ("PI_CODING_AGENT_DIR", "{home}/ignored"),
            ],
            ".omp/profiles/work/agent/sessions/p/s.jsonl",
            "ignored/sessions/p/s.jsonl",
        ),
        (
            &["--profile", "default"],
            &[
                ("OMP_PROFILE", "work"),
                ("PI_CODING_AGENT_DIR", "{home}/custom"),
                ("XDG_DATA_HOME", "{home}/data"),
            ],
            "custom/sessions/p/s.jsonl",
            "data/omp/sessions/p/s.jsonl",
        ),
        (
            &[],
            &[
                ("OMP_PROFILE", ""),
                ("PI_PROFILE", "work"),
                ("PI_CODING_AGENT_DIR", "{home}/.omp/profiles/work/agent"),
            ],
            ".omp/agent/sessions/p/s.jsonl",
            ".omp/profiles/work/agent/sessions/p/s.jsonl",
        ),
    ];
    for (args, variables, allowed, refused) in cases {
        let host = Host::new("unused");
        let home = host.home.path().to_str().unwrap();
        let variables: Vec<_> = variables
            .iter()
            .map(|(key, value)| (*key, value.replace("{home}", home)))
            .collect();
        let argv: Vec<&str> = ["omp"].into_iter().chain(args.iter().copied()).collect();
        host.agent("omp", &argv, &variables);
        for (relative, accepted) in [(*allowed, true), (*refused, false)] {
            let file = host.home.path().join(relative);
            fs::create_dir_all(file.parent().unwrap()).unwrap();
            fs::write(&file, "{\"type\":\"session\",\"id\":\"precedence\"}\n").unwrap();
            let path = file.to_str().unwrap();
            fs::write(host.home.path().join("pane.json"), pane_json(path)).unwrap();
            let (status, bytes) = host.run(tail(path));
            if accepted {
                assert_eq!(
                    parse_reply(status, &bytes).unwrap().file.unwrap().data,
                    fs::read(&file).unwrap(),
                    "{relative}"
                );
            } else {
                assert!(
                    matches!(
                        parse_reply(status, &bytes),
                        Err(Error::TranscriptUnconfined)
                    ),
                    "{relative}"
                );
            }
        }
    }
}

#[test]
fn an_invalid_session_root_override_refuses_only_itself() {
    // (variables, sessions that resolve, a session that is refused)
    type Case<'a> = (&'a [(&'a str, &'a str)], &'a [&'a str], &'a str);
    let cases: &[Case<'_>] = &[
        // PI_CONFIG_DIR leaves HOME: the default root still reads.
        (
            &[("PI_CONFIG_DIR", "../escape")],
            &[".omp/agent/sessions/p/s.jsonl"],
            "escape/agent/sessions/p/s.jsonl",
        ),
        // A relative PI_CODING_AGENT_DIR and XDG_DATA_HOME: the default root still reads.
        (
            &[
                ("PI_CODING_AGENT_DIR", "relative-agent"),
                ("XDG_DATA_HOME", "relative-data"),
            ],
            &[".omp/agent/sessions/p/s.jsonl"],
            "relative-agent/sessions/p/s.jsonl",
        ),
        // A valid PI_CONFIG_DIR still wins beside an invalid XDG_DATA_HOME.
        (
            &[
                ("PI_CONFIG_DIR", "custom-config"),
                ("XDG_DATA_HOME", "relative-data"),
            ],
            &["custom-config/agent/sessions/p/s.jsonl"],
            "relative-data/omp/sessions/p/s.jsonl",
        ),
    ];
    for (variables, allowed, refused) in cases {
        let host = Host::new("unused");
        let variables: Vec<_> = variables
            .iter()
            .map(|(key, value)| (*key, value.to_string()))
            .collect();
        host.agent("omp", &["omp"], &variables);
        let checks = allowed
            .iter()
            .map(|r| (*r, true))
            .chain([(*refused, false)]);
        for (relative, accepted) in checks {
            let file = host.home.path().join(relative);
            fs::create_dir_all(file.parent().unwrap()).unwrap();
            fs::write(&file, "{\"type\":\"session\",\"id\":\"override\"}\n").unwrap();
            let path = file.to_str().unwrap();
            fs::write(host.home.path().join("pane.json"), pane_json(path)).unwrap();
            let (status, bytes) = host.run(tail(path));
            if accepted {
                assert_eq!(
                    parse_reply(status, &bytes).unwrap().file.unwrap().data,
                    fs::read(&file).unwrap(),
                    "{variables:?} {relative}"
                );
            } else {
                assert!(
                    matches!(
                        parse_reply(status, &bytes),
                        Err(Error::TranscriptUnconfined)
                    ),
                    "{variables:?} {relative}"
                );
            }
        }
    }
}

/// An OMP pane process Herdr reports as `omp <args>`, or for a bun launch
/// `bun <script> <args>`, in a shell with HOME and `variables`.
fn launch(host: &Host, bun: bool, args: &[&str], variables: &[(&str, String)]) {
    let script = host.home.path().join("omp.js");
    let script = script.to_str().unwrap();
    let lead: &[&str] = if bun { &["bun", script] } else { &["omp"] };
    let argv: Vec<&str> = lead.iter().chain(args).copied().collect();
    host.agent("omp", &argv, variables);
}

/// Herdr reports the session file at `relative` under HOME; the read's result.
fn read_reported(host: &Host, relative: &str) -> (Vec<u8>, Result<Vec<u8>>) {
    let file = host.home.path().join(relative);
    fs::create_dir_all(file.parent().unwrap()).unwrap();
    fs::write(
        &file,
        format!("{{\"type\":\"session\",\"id\":\"{relative}\"}}\n"),
    )
    .unwrap();
    let path = file.to_str().unwrap();
    fs::write(host.home.path().join("pane.json"), pane_json(path)).unwrap();
    let (status, bytes) = host.run(tail(path));
    let read = parse_reply(status, &bytes).map(|reply| reply.file.unwrap().data.to_vec());
    (fs::read(&file).unwrap(), read)
}

#[test]
fn the_profile_is_the_one_omp_itself_takes_from_its_arguments() {
    const DEFAULT: &str = ".omp/agent/sessions/p/s.jsonl";
    let profile = |name: &str| format!(".omp/profiles/{name}/agent/sessions/p/s.jsonl");
    // (bun script launch, arguments, a session that reads, one that is refused)
    let cases: &[(bool, &[&str], String, Option<String>)] = &[
        (false, &["--profile", "x"], profile("x"), None),
        // A string flag takes the next token whatever it looks like: the
        // system prompt is literally `--profile`, and `foo` is the message.
        (
            false,
            &["--system-prompt", "--profile", "foo"],
            DEFAULT.into(),
            Some(profile("foo")),
        ),
        // From a first-token subcommand on, its flags are its own.
        (
            true,
            &["grep", "--profile", "x"],
            DEFAULT.into(),
            Some(profile("x")),
        ),
        // An optional value is never flag-looking, so the profile still applies.
        (true, &["--resume", "--profile", "x"], profile("x"), None),
        // The plain launches keep the default root.
        (false, &[], DEFAULT.into(), None),
        (true, &[], DEFAULT.into(), None),
        (false, &["--continue"], DEFAULT.into(), None),
        (false, &["--resume", "0a1b2c3d"], DEFAULT.into(), None),
        (false, &["--model", "sonnet"], DEFAULT.into(), None),
    ];
    for (bun, args, allowed, refused) in cases {
        let host = Host::new("unused");
        launch(&host, *bun, args, &[]);
        let (data, read) = read_reported(&host, allowed);
        assert_eq!(read.unwrap(), data, "{args:?}");
        if let Some(refused) = refused {
            let (_, read) = read_reported(&host, refused);
            assert!(matches!(read, Err(Error::TranscriptUnconfined)), "{args:?}");
        }
    }
}

#[test]
fn a_tilde_or_a_symlinked_config_never_widens_the_roots() {
    let host = Host::new("unused");
    // `~` is never expanded by OMP: a relative override, refused alone.
    launch(
        &host,
        false,
        &[],
        &[("PI_CODING_AGENT_DIR", "~/custom".into())],
    );
    assert!(
        read_reported(&host, ".omp/agent/sessions/p/s.jsonl")
            .1
            .is_ok()
    );
    assert!(matches!(
        read_reported(&host, "custom/sessions/p/s.jsonl").1,
        Err(Error::TranscriptUnconfined)
    ));
    // OMP compares a PI_CODING_AGENT_DIR its parent derived from PI_PROFILE
    // to the raw join, so a symlinked ~/.omp still drops it.
    let host = Host::new("unused");
    let home = host.home.path().to_str().unwrap().to_owned();
    fs::create_dir_all(host.home.path().join("real-omp")).unwrap();
    std::os::unix::fs::symlink(
        host.home.path().join("real-omp"),
        host.home.path().join(".omp"),
    )
    .unwrap();
    let variables = [
        ("OMP_PROFILE", String::new()),
        ("PI_PROFILE", "work".to_owned()),
        (
            "PI_CODING_AGENT_DIR",
            format!("{home}/.omp/profiles/work/agent"),
        ),
    ];
    launch(&host, false, &[], &variables);
    assert!(
        read_reported(&host, "real-omp/agent/sessions/p/s.jsonl")
            .1
            .is_ok()
    );
    assert!(matches!(
        read_reported(&host, "real-omp/profiles/work/agent/sessions/p/s.jsonl").1,
        Err(Error::TranscriptUnconfined)
    ));
}

#[test]
fn a_file_outside_home_is_refused_as_outside_home() {
    // A session file that links out of HOME, with no foreground process.
    // Herdr must name the link itself (another value is a changed session,
    // unconfined).
    let host = Host::new("unused");
    let elsewhere = tempfile::tempdir().unwrap();
    let secret = elsewhere.path().join("secret.jsonl");
    fs::write(&secret, "{}\n").unwrap();
    let link = host.sessions().join("evil.jsonl");
    std::os::unix::fs::symlink(&secret, &link).unwrap();
    let link = link.to_str().unwrap();
    fs::write(host.home.path().join("pane.json"), pane_json(link)).unwrap();
    fs::write(
        host.home.path().join("proc.json"),
        PROCESS.replace(r#"{"name":"omp","pid":42}"#, ""),
    )
    .unwrap();
    let (status, out) = host.run(tail(link));
    assert!(matches!(
        parse_reply(status, &out),
        Err(Error::Transcript(Stop::OutsideHome))
    ));
}

#[test]
fn page_and_blob_store_follow_the_same_profile() {
    let hash = sha(PNG);
    let text = image_line("u", &format!("blob:sha256:{hash}"));
    let parsed = entries(Agent::Omp, text.as_bytes(), 0);
    // `--profile` is the system prompt here: omp runs the default profile,
    // so its page and its blobs are both the default ones.
    let (host, identity) = Host::with_session(&text, &["--system-prompt", "--profile", "x"], &[]);
    let (status, bytes) = host.run(tail(&identity.path));
    assert_eq!(
        parse_reply(status, &bytes).unwrap().file.unwrap().data,
        text.as_bytes()
    );
    host.store(".omp/profiles/x/agent/blobs");
    fs::write(host.store(".omp/agent/blobs").join(&hash), PNG).unwrap();
    assert_eq!(
        host.media(&identity, &at(&parsed, 0, 1, Some(&hash))),
        png()
    );
}

#[test]
fn an_agent_dir_derived_from_the_environment_profile_is_dropped_under_profile_default() {
    let host = Host::new("unused");
    let derived = format!("{}/.omp/profiles/w/agent", host.home.path().display());
    let variables = [
        ("OMP_PROFILE", "w".to_owned()),
        ("PI_CODING_AGENT_DIR", derived),
    ];
    launch(&host, false, &["--profile", "default"], &variables);
    assert!(
        read_reported(&host, ".omp/agent/sessions/p/s.jsonl")
            .1
            .is_ok()
    );
    assert!(matches!(
        read_reported(&host, ".omp/profiles/w/agent/sessions/p/s.jsonl").1,
        Err(Error::TranscriptUnconfined)
    ));
}

#[test]
fn allocated_omp_history_is_empty_until_first_write_without_losing_identity() {
    let host = Host::new("unused");
    let path = host.sessions().join("fresh.jsonl");
    fs::write(
        host.home.path().join("pane.json"),
        pane_json(path.to_str().unwrap()),
    )
    .unwrap();
    let (status, bytes) = host.run(tail(path.to_str().unwrap()));
    let reply = parse_reply(status, &bytes).unwrap();
    let (before, _) = identity(&reply.pane, &reply.process).unwrap();
    let empty = reply.file.unwrap();
    assert_eq!(
        (empty.size, empty.start, empty.data),
        (0, 0, b"".as_slice())
    );
    assert_eq!(before.pid, Some(42));
    fs::write(&path, "{\"type\":\"session\",\"id\":\"new\"}\n").unwrap();
    let (status, bytes) = host.run(tail(path.to_str().unwrap()));
    let reply = parse_reply(status, &bytes).unwrap();
    assert_eq!(identity(&reply.pane, &reply.process).unwrap().0, before);
    assert!(!reply.file.unwrap().data.is_empty());
    fs::remove_file(&path).unwrap();
    fs::write(host.home.path().join("proc.json"), "{}").unwrap();
    let (status, bytes) = host.run(tail(path.to_str().unwrap()));
    assert!(matches!(
        parse_reply(status, &bytes),
        Err(Error::TranscriptUnconfined)
    ));
    std::os::unix::fs::symlink(host.home.path().join("missing.jsonl"), &path).unwrap();
    let (status, bytes) = host.run(tail(path.to_str().unwrap()));
    assert!(matches!(
        parse_reply(status, &bytes),
        Err(Error::TranscriptUnconfined)
    ));
}

#[test]
fn only_a_verified_foreground_omp_without_a_reference_is_pending() {
    let mut pane: Value = serde_json::from_str(&pane_json("unused")).unwrap();
    pane["result"]["pane"]["agent_session"] = Value::Null;
    let process: Value = serde_json::from_str(PROCESS).unwrap();
    assert!(matches!(
        identity(&pane, &process),
        Err(Error::Transcript(Stop::Pending))
    ));
    assert!(matches!(
        identity(&pane, &Value::Null),
        Err(Error::NoTranscript)
    ));
    pane["result"]["pane"]["agent"] = "zsh".into();
    assert!(matches!(
        identity(&pane, &process),
        Err(Error::NoTranscript)
    ));
}

/// A confirmed core claim on terminal `t7` of session `lab`, OMP pid 42.
fn core_claim() -> Core {
    Core {
        identity: Identity {
            pane_id: "w1:p1".into(),
            terminal_id: "t7".into(),
            pid: Some(42),
            path: "/home/u/.omp/agent/sessions/-work/s.jsonl".into(),
            agent: Agent::Omp,
            source: "herdline-core:omp".into(),
            kind: "path".into(),
            start: None,
        },
        session_id: "s1".into(),
        argv: vec!["omp".into()],
        status: "working".into(),
        session: "lab".into(),
        run: None,
        host_state: None,
        resolved: None,
    }
}

/// The live record the core holds for `t7` while it makes [`core_claim`].
fn core_record() -> Value {
    serde_json::json!({
        "address": "t7",
        "state": "live",
        "pid": 40,
        "status": {"state": "working"},
        "foreground": {"pid": 42, "argv": ["omp"]},
        "labels": {
            "herdline.agent": "omp",
            "herdline.session_file": "/home/u/.omp/agent/sessions/-work/s.jsonl",
            "herdline.session_id": "s1",
            "herdline.pid": "42",
        },
    })
}

/// An existing core socket answers the real wire request; no CLI is executed.
fn core_query(record: Option<&Value>, run: impl FnOnce(&Exec)) -> String {
    use std::io::{BufRead, BufReader, Write};
    use std::os::unix::net::UnixListener;
    let home = tempfile::tempdir().unwrap();
    let socket = home.path().join("core.sock");
    let listener = UnixListener::bind(&socket).unwrap();
    listener.set_nonblocking(true).unwrap();
    let record = record.cloned();
    let server = std::thread::spawn(move || {
        let until = std::time::Instant::now() + Duration::from_secs(5);
        loop {
            match listener.accept() {
                Ok((mut stream, _)) => {
                    stream
                        .set_read_timeout(Some(Duration::from_secs(2)))
                        .unwrap();
                    let mut line = String::new();
                    BufReader::new(stream.try_clone().unwrap())
                        .read_line(&mut line)
                        .unwrap();
                    let request: Value = serde_json::from_str(&line).unwrap();
                    let reply = match record {
                        Some(record) => json!({"jsonrpc":"2.0","id":request["id"],"result":record}),
                        None => {
                            json!({"jsonrpc":"2.0","id":request["id"],"error":{"code":-32000,"message":"not found"}})
                        }
                    };
                    writeln!(stream, "{reply}").unwrap();
                    return request.to_string();
                }
                Err(error)
                    if error.kind() == std::io::ErrorKind::WouldBlock
                        && std::time::Instant::now() < until =>
                {
                    std::thread::sleep(Duration::from_millis(5));
                }
                Err(error) => panic!("core report did not connect: {error}"),
            }
        }
    });
    let exec = Exec::local(vec![
        ("HOME".to_owned(), home.path().display().to_string()),
        ("HC_SOCKET".to_owned(), socket.display().to_string()),
    ]);
    run(&exec);
    server.join().unwrap()
}

fn core_report(core: &Core, record: Option<&Value>) -> (Result<Option<Identity>>, String) {
    let mut instance = Err(Error::BadReply);
    let asked = core_query(record, |exec| instance = core_instance(exec, core));
    (instance, asked)
}

#[test]
fn core_report_reads_the_live_terminal_of_the_exact_session() {
    let (instance, asked) = core_report(&core_claim(), Some(&core_record()));
    assert_eq!(instance.unwrap(), Some(core_claim().identity));
    let request: Value = serde_json::from_str(&asked).unwrap();
    assert_eq!(request["method"], "terminal.get");
    assert_eq!(request["params"]["terminal"], "t7");
}

#[test]
fn core_report_rejects_the_old_claim_once_the_terminal_is_replaced() {
    let replaced: [(&str, Value); 6] = [
        // Another agent process took the foreground (a restart).
        ("/foreground/pid", 43.into()),
        ("/labels/herdline.pid", "43".into()),
        // The agent moved to another session.
        (
            "/labels/herdline.session_file",
            "/home/u/.omp/agent/sessions/-work/t.jsonl".into(),
        ),
        ("/labels/herdline.session_id", "s2".into()),
        // The terminal ended, or the address now names another one.
        ("/state", "finished".into()),
        ("/address", "t8".into()),
    ];
    for (pointer, value) in replaced {
        let mut record = core_record();
        *record.pointer_mut(pointer).unwrap() = value;
        let (instance, _) = core_report(&core_claim(), Some(&record));
        // The command stops before any read: the old claim never holds.
        assert!(
            matches!(instance, Err(Error::PaneGone)),
            "{pointer} changed yet the old claim held: {instance:?}"
        );
    }
}

#[test]
fn core_report_of_a_terminal_the_core_no_longer_has_is_pane_gone() {
    let (instance, _) = core_report(&core_claim(), None);
    assert!(matches!(instance, Err(Error::PaneGone)));
}

#[test]
fn core_report_reads_an_agent_herdrs_restore_runs_under_flock() {
    let file = "/home/u/.omp/agent/sessions/-work/s.jsonl";
    let mut record = core_record();
    record["foreground"] = json!({"pid": 41, "argv": ["flock", "-n", file, "/usr/bin/omp", format!("--resume={file}")]});
    let (instance, _) = core_report(&core_claim(), Some(&record));
    // The agent's own pid, not flock's: the instance stays the claimed one.
    assert_eq!(instance.unwrap(), Some(core_claim().identity));

    // A flock around another program, or around the agent on another file, is not the claim.
    for argv in [
        json!([
            "flock",
            "-n",
            file,
            "/usr/bin/bash",
            format!("--resume={file}")
        ]),
        json!([
            "flock",
            "-n",
            "/tmp/other.lock",
            "/usr/bin/omp",
            "--resume=/home/u/.omp/agent/sessions/-work/t.jsonl"
        ]),
        json!(["sh", "-c", file, "omp"]),
    ] {
        record["foreground"]["argv"] = argv.clone();
        let (instance, _) = core_report(&core_claim(), Some(&record));
        assert!(
            matches!(instance, Err(Error::PaneGone)),
            "{argv} held: {instance:?}"
        );
    }
}

#[test]
fn core_report_reads_a_flocked_agent_that_switched_session_by_its_parent_label() {
    // flock still names the restored file; the agent's labels name the session it moved to.
    let restored = "/home/u/.omp/agent/sessions/-work/restored.jsonl";
    let mut record = core_record();
    record["foreground"] = json!({"pid": 41, "argv": ["flock", "-n", restored, "/usr/bin/omp", format!("--resume={restored}")]});
    let (instance, _) = core_report(&core_claim(), Some(&record));
    assert!(
        matches!(instance, Err(Error::PaneGone)),
        "no parent label yet held: {instance:?}"
    );
    record["labels"]["herdline.parent"] = json!("41");
    let (instance, _) = core_report(&core_claim(), Some(&record));
    assert_eq!(instance.unwrap(), Some(core_claim().identity));
    // A parent label that is not the foreground proves nothing.
    record["labels"]["herdline.parent"] = json!("7");
    let (instance, _) = core_report(&core_claim(), Some(&record));
    assert!(matches!(instance, Err(Error::PaneGone)));
}

#[test]
fn core_report_reads_the_omp_the_omp_native_host_runs_by_its_parent_label() {
    let mut record = core_record();
    let host = json!([
        "/usr/bin/bun",
        "/home/u/.config/herdr-app/mods/omp-native/host.ts",
        "--state",
        "/s.json",
        "--",
        "/home/u/.bun/bin/omp"
    ]);
    record["foreground"] = json!({"pid": 41, "argv": host});
    record["labels"]["herdline.parent"] = json!("41");
    let (instance, _) = core_report(&core_claim(), Some(&record));
    assert_eq!(instance.unwrap(), Some(core_claim().identity));
    // Without the parent label, another script, or another program after `--`, it is not the claim.
    record["labels"]["herdline.parent"] = json!("7");
    let (instance, _) = core_report(&core_claim(), Some(&record));
    assert!(matches!(instance, Err(Error::PaneGone)));
    record["labels"]["herdline.parent"] = json!("41");
    for argv in [
        json!(["/usr/bin/bun", "/tmp/host.ts", "--", "/home/u/.bun/bin/omp"]),
        json!([
            "/usr/bin/bun",
            "/home/u/.config/herdr-app/mods/omp-native/host.ts",
            "--",
            "/usr/bin/bash"
        ]),
    ] {
        record["foreground"]["argv"] = argv.clone();
        let (instance, _) = core_report(&core_claim(), Some(&record));
        assert!(
            matches!(instance, Err(Error::PaneGone)),
            "{argv} held: {instance:?}"
        );
    }
}

#[test]
fn core_report_reads_the_omp_the_view_switch_shell_runs() {
    // The omp-native view switch runs omp under a shell that execs another once it exits.
    let line = "\"$@\"; exec \"${SHELL:-sh}\" -i";
    let file = "/home/u/.omp/agent/sessions/-work/s.jsonl";
    let switched = |resumed: &str| {
        json!([
            "sh",
            "-c",
            line,
            "sh",
            "env",
            "HOME=/home/u",
            "/home/u/.bun/bin/omp",
            "--resume",
            resumed
        ])
    };
    let mut record = core_record();
    // Resuming exactly the labelled file holds without a parent label.
    record["foreground"] = json!({"pid": 41, "argv": switched(file)});
    let (instance, _) = core_report(&core_claim(), Some(&record));
    assert_eq!(instance.unwrap(), Some(core_claim().identity));
    // An agent that moved on holds only by its parent label naming that shell.
    record["foreground"]["argv"] = switched("/home/u/.omp/agent/sessions/-work/old.jsonl");
    let (instance, _) = core_report(&core_claim(), Some(&record));
    assert!(matches!(instance, Err(Error::PaneGone)), "{instance:?}");
    record["labels"]["herdline.parent"] = json!("41");
    let (instance, _) = core_report(&core_claim(), Some(&record));
    assert_eq!(instance.unwrap(), Some(core_claim().identity));
    // Another shell line, or another program, is not the claim.
    for argv in [
        json!([
            "sh",
            "-c",
            "omp; exec zsh",
            "sh",
            "/home/u/.bun/bin/omp",
            "--resume",
            file
        ]),
        json!(["sh", "-c", line, "sh", "env", "A=1", "/usr/bin/bash", file]),
    ] {
        record["foreground"]["argv"] = argv.clone();
        let (instance, _) = core_report(&core_claim(), Some(&record));
        assert!(
            matches!(instance, Err(Error::PaneGone)),
            "{argv} held: {instance:?}"
        );
    }
}

#[cfg(target_os = "linux")]
#[test]
fn core_report_fences_the_socket_peer_and_the_foreground_birth() {
    let pid = std::process::id();
    let ns = std::os::unix::fs::MetadataExt::ino(&fs::metadata("/proc/self/ns/pid").unwrap());
    let stat = fs::read_to_string("/proc/self/stat").unwrap();
    let start: u64 = stat
        .rsplit_once(')')
        .unwrap()
        .1
        .split_whitespace()
        .nth(19)
        .unwrap()
        .parse()
        .unwrap();
    let boot = fs::read_to_string("/proc/sys/kernel/random/boot_id").unwrap();
    let run = format!("{}:{ns}:{start}", boot.trim().replace('-', ""));
    let status = json!({"core": {"id": "lab"}, "pid": pid});
    core_query(Some(&status), |exec| {
        assert_eq!(
            core_run(exec, "lab", "lab", u64::from(pid)),
            Some(run.clone())
        );
    });
    let reported_other = json!({"core": {"id": "lab"}, "pid": i32::MAX});
    core_query(Some(&reported_other), |exec| {
        assert_eq!(core_run(exec, "lab", "lab", i32::MAX as u64), None);
    });
    let mut core = core_claim();
    core.run = Some(run.clone());
    core.identity.pid = Some(pid);
    let mut record = core_record();
    record["foreground"]["pid"] = json!(pid);
    record["labels"]["herdline.pid"] = json!(pid.to_string());
    let (instance, _) = core_report(&core, Some(&record));
    let current = instance.unwrap().unwrap();
    assert_eq!(current.start, Some(start));
    assert_eq!(current.pid, Some(pid));

    // The record is unchanged, including the numeric PID, but its birth differs.
    core.identity.start = Some(start + 1);
    let (instance, _) = core_report(&core, Some(&record));
    assert!(matches!(instance, Err(Error::PaneGone)));

    // An absent process cannot be proved by an unchanged core claim.
    record["foreground"]["pid"] = json!(i32::MAX);
    record["labels"]["herdline.pid"] = json!(i32::MAX.to_string());
    core.identity.pid = Some(i32::MAX as u32);
    core.identity.start = None;
    let (instance, _) = core_report(&core, Some(&record));
    assert!(matches!(instance, Err(Error::PaneGone)));
    record["foreground"]["pid"] = json!(pid);
    record["labels"]["herdline.pid"] = json!(pid.to_string());
    core.identity.pid = Some(pid);

    core.identity.start = Some(start);
    core.run = Some(format!("{}:{}", run.rsplit_once(':').unwrap().0, start + 1));
    let (instance, _) = core_report(&core, Some(&record));
    assert!(matches!(instance, Err(Error::PaneGone)));
}

fn fg(members: Value) -> Value {
    json!({"result": {"process_info": {"foreground_processes": members}}})
}

/// Herdr names a Node main thread by its comm, which Node 26 reports as
/// `node-MainThread`; the agent is then known only by its script.
#[test]
fn node_run_agents_are_accepted_by_script_and_unrelated_scripts_refused() {
    let cases = [
        (
            Agent::Qwen,
            "/usr/lib/node_modules/@qwen-code/qwen-code/cli.js",
        ),
        (Agent::Qwen, "/home/u/.npm/bin/qwen"),
        (
            Agent::Copilot,
            "/usr/lib/node_modules/@github/copilot/index.js",
        ),
        (Agent::Copilot, "/usr/bin/copilot"),
        (
            Agent::Letta,
            "/usr/lib/node_modules/@letta-ai/letta-code/letta.js",
        ),
        (Agent::Hermes, "/opt/hermes.js"),
        (Agent::Grok, "/opt/bin/grok"),
    ];
    for (agent, script) in cases {
        for name in NODE_NAMES {
            let process = fg(
                json!([{"name": name, "pid": 7, "argv": ["node", "--no-warnings", script, "x"]}]),
            );
            assert_eq!(
                agent.foreground_pid(&process),
                Some(7),
                "{agent:?} {name} {script}"
            );
        }
    }
    for agent in [Agent::Qwen, Agent::Copilot, Agent::Hermes, Agent::Grok] {
        for argv in [
            json!(["node", "/home/u/app/server.js"]),
            json!(["node", "/x/@github/other/index.js"]),
            json!(["node", "/x/qwen.js.bak"]),
            json!(["node", "-e"]),
            json!(["node"]),
        ] {
            let process = fg(json!([{"name": "node-MainThread", "pid": 7, "argv": argv}]));
            assert_eq!(agent.foreground_pid(&process), None, "{agent:?} {argv}");
        }
    }
    let python = fg(json!([{"name": "python3", "pid": 7, "argv": ["python3", "/opt/qwen"]}]));
    assert_eq!(Agent::Qwen.foreground_pid(&python), None);
    // The named process wins over a node launch.
    let both = fg(json!([
        {"name": "node", "pid": 5, "argv": ["node", "/opt/qwen"]},
        {"name": "qwen", "pid": 9},
    ]));
    assert_eq!(Agent::Qwen.foreground_pid(&both), Some(9));
}

/// The host scripts apply the same rule as `node_launch`.
#[test]
fn host_prelude_matches_the_rust_node_rule() {
    let prelude = include_str!("host_prelude.py");
    let cases = [
        (
            json!({"name": "node-MainThread", "pid": 3, "argv": ["node", "/n/@qwen-code/qwen-code/cli.js"]}),
            true,
        ),
        (
            json!({"name": "bun", "pid": 3, "argv": ["bun", "--x", "/n/@github/copilot/index.js"]}),
            true,
        ),
        (
            json!({"name": "node", "pid": 3, "argv": ["node", "/n/other/index.js"]}),
            false,
        ),
        (
            json!({"name": "ruby", "pid": 3, "argv": ["ruby", "/n/qwen"]}),
            false,
        ),
    ];
    for (process, want) in cases {
        let code = format!(
            "{prelude}\nimport json\np=json.loads({:?})\nentry=('@qwen-code','qwen-code','cli.js') if 'qwen' in json.dumps(p) else ('@github','copilot','index.js')\nprint(foreground_pid([p],('qwen','copilot'),entry))",
            process.to_string()
        );
        let out = Command::new("python3")
            .args(["-c", &code, "{}", "{}", "x"])
            .output()
            .unwrap();
        assert!(
            out.status.success(),
            "{}",
            String::from_utf8_lossy(&out.stderr)
        );
        assert_eq!(
            String::from_utf8_lossy(&out.stdout).trim() == "3",
            want,
            "{process}"
        );
    }
}

/// One exec argument is at most 128 KiB (`MAX_ARG_STRLEN`): the longest script, an OMP blob image read on a
/// core terminal (its claim checker runs before and after the read, the resolver twice), once ran past it and
/// the host answered "Argument list too long", so no image of a Chat showed. 120 000 leaves room for the
/// paths and argv a real claim carries.
#[test]
fn a_core_blob_image_script_fits_one_exec_argument() {
    let core = Core {
        identity: Identity {
            pane_id: "w1:p1".into(),
            terminal_id: "t9".into(),
            pid: Some(42),
            path: "/home/u/.omp/agent/sessions/a.jsonl".into(),
            ..Identity::default()
        },
        session_id: "s".into(),
        argv: vec!["omp".into(), "--model".into(), "x".into()],
        status: "idle".into(),
        session: "/run/user/1000/hc".into(),
        run: Some("0".repeat(32) + ":1:2"),
        host_state: None,
        resolved: None,
    };
    let hash = "a".repeat(64);
    let text = format!(
        "/bin/sh -c {}",
        shell_quote(&script(
            BackendSource::Core(&core),
            "w1:p1",
            Some(Fetch::Image {
                path: &core.identity.path,
                offset: 0,
                len: 400,
                blob: Some((&hash, 42)),
            }),
        ))
    );
    assert!(text.len() < 120_000, "{} bytes", text.len());
}
