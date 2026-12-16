#![allow(clippy::unwrap_used)]

use super::*;
use std::{fs, path::Path, sync::atomic::AtomicUsize, sync::atomic::Ordering};

const WAIT: Duration = Duration::from_secs(5);

fn exec() -> Exec {
    Exec::local(vec![(
        "PATH".to_owned(),
        std::env::var("PATH").unwrap_or_default(),
    )])
}

fn temp() -> tempfile::TempDir {
    tempfile::tempdir().unwrap()
}

fn path(file: &Path) -> Option<Target> {
    Some(Target::File(file.as_os_str().as_encoded_bytes().to_vec()))
}

fn script(text: &str) -> Option<Target> {
    Some(Target::Script(text.to_owned()))
}

fn append(file: &Path, line: &str) {
    let mut out = fs::OpenOptions::new()
        .append(true)
        .create(true)
        .open(file)
        .unwrap();
    out.write_all(line.as_bytes()).unwrap();
}

/// The first answer once the watch holds: a new revision, with push.
fn held(watches: &Watches, exec: &Exec, pane: &str, key: &str, file: &Path) -> u64 {
    let answer = watches.poll(exec, pane, key, 0, WAIT, || Ok(path(file)));
    assert!(answer.push, "{answer:?}");
    assert!(answer.rev > 0);
    answer.rev
}

/// The pane's next change after `since`, failing when none comes in time.
fn next(watches: &Watches, exec: &Exec, pane: &str, key: &str, since: u64) -> Answer {
    let answer = watches.poll(exec, pane, key, since, WAIT, || panic!("resolved again"));
    assert!(answer.rev > since, "no change after {since}: {answer:?}");
    answer
}

/// The revision once one change's events stopped arriving.
fn settled(watches: &Watches, exec: &Exec, pane: &str, key: &str, mut since: u64) -> u64 {
    loop {
        let answer = watches.poll(
            exec,
            pane,
            key,
            since,
            Duration::from_millis(150),
            || unreachable!(),
        );
        if answer.rev == since {
            return since;
        }
        since = answer.rev;
    }
}

#[test]
fn lines_parse() {
    assert_eq!(parse(b"r"), Some(Event::Ready));
    assert_eq!(parse(b"c 17"), Some(Event::Changed(17)));
    assert_eq!(parse(b"c"), None);
    assert_eq!(parse(b"c x"), None);
    assert_eq!(parse(b"c -1"), None);
    assert_eq!(parse(b"x 1"), None);
    assert_eq!(parse(b"g 4"), Some(Event::Gone(4)));
    assert_eq!(parse(b"g"), None);
}

#[test]
fn an_append_answers_the_waiting_poll_at_once() {
    let dir = temp();
    let file = dir.path().join("s.jsonl");
    fs::write(&file, "{}\n").unwrap();
    let (watches, exec) = (Watches::default(), exec());
    let since = held(&watches, &exec, "p1", "a", &file);
    let writer = {
        let file = file.clone();
        thread::spawn(move || {
            thread::sleep(Duration::from_millis(150));
            append(&file, "{\"type\":\"message\"}\n");
            Instant::now()
        })
    };
    let answer = next(&watches, &exec, "p1", "a", since);
    let written = writer.join().unwrap();
    assert!(answer.push);
    assert!(
        written.elapsed() < Duration::from_millis(500),
        "late by {:?}",
        written.elapsed()
    );
}

#[test]
fn a_quiet_file_waits_out_the_poll() {
    let dir = temp();
    let file = dir.path().join("s.jsonl");
    fs::write(&file, "{}\n").unwrap();
    // Another session in the same folder writing is not this one's change.
    let other = dir.path().join("other.jsonl");
    fs::write(&other, "{}\n").unwrap();
    let (watches, exec) = (Watches::default(), exec());
    let since = held(&watches, &exec, "p1", "a", &file);
    append(&other, "{}\n");
    let answer = watches.poll(
        &exec,
        "p1",
        "a",
        since,
        Duration::from_millis(400),
        || unreachable!(),
    );
    assert_eq!(
        answer,
        Answer {
            rev: since,
            push: true,
            live: None
        }
    );
}

#[test]
fn a_sqlite_store_is_changed_by_a_write_to_its_wal_and_not_by_a_readers_shm() {
    let dir = temp();
    let db = dir.path().join("state.db");
    fs::write(&db, "SQLite format 3\0").unwrap();
    let (wal, shm) = (
        dir.path().join("state.db-wal"),
        dir.path().join("state.db-shm"),
    );
    fs::write(&wal, "").unwrap();
    fs::write(&shm, "").unwrap();
    let (watches, exec) = (Watches::default(), exec());
    let since = held(&watches, &exec, "p1", "a", &db);
    // A reader's marks in the shared memory file are no new row.
    append(&shm, "mark");
    let quiet = watches.poll(
        &exec,
        "p1",
        "a",
        since,
        Duration::from_millis(300),
        || unreachable!(),
    );
    assert_eq!(quiet.rev, since);
    // The writer's commit lands in the WAL, the database untouched until a checkpoint.
    append(&wal, "frame");
    assert!(next(&watches, &exec, "p1", "a", since).push);
}

#[test]
fn a_folder_watch_hears_an_in_place_write_to_any_file_in_it() {
    let dir = temp();
    let folder = dir.path().join("conversation");
    fs::create_dir(&folder).unwrap();
    let record = folder.join("conversation.json");
    fs::write(&record, "{}").unwrap();
    fs::write(folder.join("messages.jsonl"), "{}\n").unwrap();
    let mut target = folder.as_os_str().as_encoded_bytes().to_vec();
    target.push(b'/');
    let (watches, exec) = (Watches::default(), exec());
    let first = watches.poll(&exec, "p1", "a", 0, WAIT, || Ok(Some(Target::File(target))));
    assert!(first.push && first.rev > 0, "{first:?}");
    let since = settled(&watches, &exec, "p1", "a", first.rev);
    // The record (which messages are in context) is rewritten in place, not replaced.
    fs::OpenOptions::new()
        .write(true)
        .open(&record)
        .unwrap()
        .write_all(b"{\"a\":1}")
        .unwrap();
    assert!(next(&watches, &exec, "p1", "a", since).push);
    // A change beside the folder is not one in it.
    let since = settled(&watches, &exec, "p1", "a", since);
    fs::write(dir.path().join("other.json"), "{}").unwrap();
    let quiet = watches.poll(
        &exec,
        "p1",
        "a",
        since,
        Duration::from_millis(300),
        || unreachable!(),
    );
    assert_eq!(quiet.rev, since);
}

#[test]
fn a_burst_of_writes_is_one_answer_with_nothing_left_behind() {
    let dir = temp();
    let file = dir.path().join("s.jsonl");
    fs::write(&file, "").unwrap();
    let (watches, exec) = (Watches::default(), exec());
    let since = held(&watches, &exec, "p1", "a", &file);
    for at in 0..50 {
        append(&file, &format!("{{\"n\":{at}}}\n"));
    }
    thread::sleep(Duration::from_millis(300));
    let burst = next(&watches, &exec, "p1", "a", since);
    // Every event of the burst is in that one revision.
    let after = watches.poll(
        &exec,
        "p1",
        "a",
        burst.rev,
        Duration::from_millis(300),
        || unreachable!(),
    );
    assert_eq!(after.rev, burst.rev);
}

#[test]
fn a_replaced_file_and_a_new_session_beside_it_are_changes() {
    let dir = temp();
    let file = dir.path().join("s.jsonl");
    fs::write(&file, "{}\n").unwrap();
    let (watches, exec) = (Watches::default(), exec());
    let since = held(&watches, &exec, "p1", "a", &file);
    // Rotated: the old file moved away, a new one in its place.
    fs::rename(&file, dir.path().join("s.jsonl.1")).unwrap();
    let rotated = settled(
        &watches,
        &exec,
        "p1",
        "a",
        next(&watches, &exec, "p1", "a", since).rev,
    );
    fs::write(&file, "{}\n").unwrap();
    let rewritten = settled(
        &watches,
        &exec,
        "p1",
        "a",
        next(&watches, &exec, "p1", "a", rotated).rev,
    );
    // `/new`: the agent starts another session file in the same folder.
    fs::write(dir.path().join("t.jsonl"), "{}\n").unwrap();
    next(&watches, &exec, "p1", "a", rewritten);
}

#[test]
fn another_instance_is_resolved_again_and_the_old_file_says_nothing() {
    let dir = temp();
    let old = dir.path().join("old").join("s.jsonl");
    let new = dir.path().join("new").join("s.jsonl");
    for file in [&old, &new] {
        fs::create_dir_all(file.parent().unwrap()).unwrap();
        fs::write(file, "{}\n").unwrap();
    }
    let (watches, exec) = (Watches::default(), exec());
    let first = held(&watches, &exec, "p1", "a", &old);
    let resolved = AtomicUsize::new(0);
    let answer = watches.poll(&exec, "p1", "b", first, WAIT, || {
        resolved.fetch_add(1, Ordering::Relaxed);
        Ok(path(&new))
    });
    assert_eq!(resolved.load(Ordering::Relaxed), 1);
    // Revisions only grow across the replaced watch.
    assert!(answer.push && answer.rev > first);
    append(&old, "{}\n");
    let quiet = watches.poll(
        &exec,
        "p1",
        "b",
        answer.rev,
        Duration::from_millis(400),
        || unreachable!(),
    );
    assert_eq!(quiet.rev, answer.rev);
    append(&new, "{}\n");
    next(&watches, &exec, "p1", "b", answer.rev);
}

#[test]
fn two_panes_share_one_link_and_each_hears_only_its_file() {
    let dir = temp();
    let (one, two) = (
        dir.path().join("1").join("s.jsonl"),
        dir.path().join("2").join("s.jsonl"),
    );
    for file in [&one, &two] {
        fs::create_dir_all(file.parent().unwrap()).unwrap();
        fs::write(file, "{}\n").unwrap();
    }
    let (watches, exec) = (Watches::default(), exec());
    let a = held(&watches, &exec, "p1", "a", &one);
    let b = held(&watches, &exec, "p2", "b", &two);
    assert_eq!(lock(&watches.shared.state).generation, 1);
    append(&two, "{}\n");
    next(&watches, &exec, "p2", "b", b);
    let quiet = watches.poll(
        &exec,
        "p1",
        "a",
        a,
        Duration::from_millis(300),
        || unreachable!(),
    );
    assert_eq!(quiet.rev, a);
}

#[test]
fn a_link_that_ends_answers_without_push_then_reopens_and_reads_once() {
    let dir = temp();
    let file = dir.path().join("s.jsonl");
    fs::write(&file, "{}\n").unwrap();
    let (watches, exec) = (Watches::default(), exec());
    let since = held(&watches, &exec, "p1", "a", &file);
    // The host side goes (a dropped SSH session) while a poll waits.
    let waiting = {
        let shared = watches.shared.clone();
        thread::spawn(move || {
            thread::sleep(Duration::from_millis(150));
            let state = lock(&shared.state);
            let link = state.link.as_ref().unwrap();
            link.writer.shutdown(std::net::Shutdown::Both).unwrap();
        })
    };
    let started = Instant::now();
    let ended = watches.poll(&exec, "p1", "a", since, WAIT, || unreachable!());
    waiting.join().unwrap();
    assert_eq!(
        ended,
        Answer {
            rev: since,
            push: false,
            live: None
        }
    );
    assert!(started.elapsed() < Duration::from_secs(2));
    // Inside the retry window nothing opens.
    let held_back = watches.poll(&exec, "p1", "a", since, WAIT, || unreachable!());
    assert_eq!(
        held_back,
        Answer {
            rev: since,
            push: false,
            live: None
        }
    );
    // Once it passes, the file is watched on a new link with no resolve, and
    // its first word is a change: what was written meanwhile is read.
    lock(&watches.shared.state).failed = Some(Instant::now() - RETRY);
    append(&file, "{}\n");
    let reopened = next(&watches, &exec, "p1", "a", since);
    assert!(reopened.push);
    assert_eq!(lock(&watches.shared.state).generation, 2);
}

#[test]
fn a_file_less_agent_or_a_failed_resolve_answers_at_once_without_push() {
    let (watches, exec) = (Watches::default(), exec());
    let started = Instant::now();
    let store = watches.poll(&exec, "p1", "a", 3, WAIT, || Ok(None));
    assert_eq!(
        store,
        Answer {
            rev: 3,
            push: false,
            live: None
        }
    );
    // Known to have no file: not resolved again, and no link opened for it.
    let again = watches.poll(&exec, "p1", "a", 3, WAIT, || unreachable!());
    assert_eq!(again, store);
    assert!(lock(&watches.shared.state).link.is_none());
    let failed = watches.poll(&exec, "p2", "b", 3, WAIT, || {
        Err(crate::Error::NoTranscript)
    });
    assert_eq!(
        failed,
        Answer {
            rev: 3,
            push: false,
            live: None
        }
    );
    // A failed resolve is tried again on the next poll.
    let tried = AtomicUsize::new(0);
    watches.poll(&exec, "p2", "b", 3, WAIT, || {
        tried.fetch_add(1, Ordering::Relaxed);
        Ok(None)
    });
    assert_eq!(tried.load(Ordering::Relaxed), 1);
    assert!(started.elapsed() < Duration::from_secs(1));
}

#[test]
fn a_pane_nobody_polls_is_dropped_and_the_last_closes_the_link() {
    let dir = temp();
    let file = dir.path().join("s.jsonl");
    fs::write(&file, "{}\n").unwrap();
    let (watches, exec) = (Watches::default(), exec());
    held(&watches, &exec, "p1", "a", &file);
    {
        let mut state = lock(&watches.shared.state);
        state.panes.get_mut("p1").unwrap().polled = Instant::now() - IDLE - Duration::from_secs(1);
        state.reap(None);
        assert!(state.panes.is_empty());
        assert!(state.link.is_none());
        // Closed on purpose: no retry wait for the next Chat.
        assert!(state.failed.is_none());
    }
    held(&watches, &exec, "p1", "a", &file);
}

#[test]
fn a_session_file_not_written_yet_is_a_change_when_it_appears() {
    // OMP names its file before it writes the first turn there.
    let dir = temp();
    let file = dir.path().join("s.jsonl");
    let (watches, exec) = (Watches::default(), exec());
    let since = held(&watches, &exec, "p1", "a", &file);
    let writer = {
        let file = file.clone();
        thread::spawn(move || {
            thread::sleep(Duration::from_millis(150));
            fs::write(&file, "{\"type\":\"session\"}\n").unwrap();
            Instant::now()
        })
    };
    next(&watches, &exec, "p1", "a", since);
    let written = writer.join().unwrap();
    assert!(written.elapsed() < Duration::from_millis(500));
}

#[test]
fn each_line_a_server_script_prints_is_a_change_and_its_end_stops_push() {
    // A server's event stream, as `opencode_ctl.py events` prints it: a line
    // as it opens, then one per event that names the session.
    let dir = temp();
    let (go, end) = (dir.path().join("go"), dir.path().join("end"));
    let stream = format!(
        "echo c; while [ ! -e {go} ]; do sleep 0.02; done; echo c; while [ ! -e {end} ]; do sleep 0.02; done",
        go = go.display(),
        end = end.display(),
    );
    let (watches, exec) = (Watches::default(), exec());
    let opened = watches.poll(&exec, "p1", "a", 0, WAIT, || Ok(script(&stream)));
    assert!(opened.push && opened.rev > 0, "{opened:?}");
    let sent = Instant::now();
    fs::write(&go, "").unwrap();
    let event = next(&watches, &exec, "p1", "a", opened.rev);
    assert!(event.push);
    assert!(sent.elapsed() < Duration::from_millis(500));
    // The stream ends while a poll waits: it answers at once without push.
    let ender = thread::spawn(move || {
        thread::sleep(Duration::from_millis(150));
        fs::write(end, "").unwrap();
    });
    let started = Instant::now();
    let ended = watches.poll(&exec, "p1", "a", event.rev, WAIT, || unreachable!());
    ender.join().unwrap();
    assert_eq!(
        ended,
        Answer {
            rev: event.rev,
            push: false,
            live: None
        }
    );
    assert!(started.elapsed() < Duration::from_secs(2));
}

#[test]
fn a_dropped_pane_stops_its_server_script() {
    let dir = temp();
    let alive = dir.path().join("alive");
    let stream = format!(
        "touch {alive}; echo c; while :; do touch {alive}; sleep 0.05; done",
        alive = alive.display()
    );
    let (watches, exec) = (Watches::default(), exec());
    let opened = watches.poll(&exec, "p1", "a", 0, WAIT, || Ok(script(&stream)));
    assert!(opened.push);
    // Another instance in the pane: the old script is told to stop.
    let file = dir.path().join("s.jsonl");
    fs::write(&file, "{}\n").unwrap();
    held(&watches, &exec, "p1", "b", &file);
    thread::sleep(Duration::from_millis(200));
    let before = fs::metadata(&alive).unwrap().modified().unwrap();
    thread::sleep(Duration::from_millis(300));
    assert_eq!(fs::metadata(&alive).unwrap().modified().unwrap(), before);
}

#[test]
fn a_reply_line_parses_with_its_push() {
    assert_eq!(
        parse(br#"l 4 {"ts":9,"end":true}"#),
        Some(Event::Live(4, serde_json::json!({"ts": 9, "end": true})))
    );
    assert_eq!(parse(b"l 4 nope"), None);
    assert_eq!(parse(b"l 4 [1]"), None);
    assert_eq!(parse(b"l x {}"), None);
}

#[test]
fn a_reply_appends_by_block_restarts_for_another_message_and_reads_as_the_transcript_does() {
    use super::live::Reply;
    use serde_json::json;
    let mut slot = None;
    assert!(Reply::apply(
        &mut slot,
        &json!({"ts": 5, "reset": true, "parts": [
            {"i": 0, "type": "thinking", "set": "Hm"},
            {"i": 1, "type": "text", "set": "Hel"},
        ]})
    ));
    assert!(Reply::apply(
        &mut slot,
        &json!({"ts": 5, "parts": [
            {"i": 1, "type": "text", "add": "lo"},
            {"i": 2, "type": "toolCall", "id": "c1", "name": "read", "args": {"path": "a.md", "i": "Reading"}},
        ]})
    ));
    let answer = slot.as_ref().unwrap().answer(7);
    assert_eq!(answer["rev"], 7);
    assert_eq!(answer["ts"], 5);
    assert_eq!(answer["ended"], false);
    assert_eq!(
        answer["blocks"][0],
        json!({"type": "thinking", "text": "Hm", "truncated": false})
    );
    assert_eq!(
        answer["blocks"][1],
        json!({"type": "text", "text": "Hello", "truncated": false})
    );
    // The tool call as a session file's: pretty arguments, OMP's intent `i` left out.
    assert_eq!(answer["blocks"][2]["call_id"], "c1");
    assert_eq!(answer["blocks"][2]["args"], "{\n  \"path\": \"a.md\"\n}");
    // An append to a block of another kind, or nothing usable, starts it over.
    assert!(Reply::apply(
        &mut slot,
        &json!({"ts": 5, "parts": [{"i": 0, "type": "text", "add": "x"}], "end": true})
    ));
    let answer = slot.as_ref().unwrap().answer(8);
    assert_eq!(answer["blocks"][0]["text"], "x");
    assert_eq!(answer["ended"], true);
    assert!(!Reply::apply(&mut slot, &json!({"parts": []})));
    // The next message replaces it whole.
    assert!(Reply::apply(
        &mut slot,
        &json!({"ts": 6, "parts": [{"i": 0, "type": "text", "add": "Next"}]})
    ));
    let answer = slot.as_ref().unwrap().answer(9);
    assert_eq!(
        answer["blocks"],
        json!([{"type": "text", "text": "Next", "truncated": false}])
    );
    // Past the transcript's own cap the text reads as cut, as the finished one will.
    let long = "é".repeat(crate::transcript::TEXT_LIMIT);
    Reply::apply(
        &mut slot,
        &json!({"ts": 6, "parts": [{"i": 0, "type": "text", "add": long}]}),
    );
    let answer = slot.as_ref().unwrap().answer(10);
    assert_eq!(answer["blocks"][0]["truncated"], true);
    assert!(Reply::apply(&mut slot, &json!({"gone": true})));
    assert!(slot.is_none());
}

/// An OMP's ingress endpoint as the watch finds it: its sidecar and socket in a private runtime dir.
struct Endpoint {
    _dir: tempfile::TempDir,
    exec: Exec,
    listener: std::os::unix::net::UnixListener,
    file: std::path::PathBuf,
}

const SESSION: &str = "/home/u/.omp/sessions/s1.jsonl";

fn endpoint() -> Endpoint {
    use std::os::unix::fs::PermissionsExt;
    let dir = temp();
    let folder = dir.path().join("run").join("herdline-ingress");
    fs::create_dir_all(&folder).unwrap();
    fs::set_permissions(&folder, fs::Permissions::from_mode(0o700)).unwrap();
    let side = folder.join("s1-4242.json");
    fs::write(
        &side,
        serde_json::json!({"v": 1, "pid": 4242, "sessionId": "s1", "sessionFile": SESSION, "nonce": "n"}).to_string(),
    )
    .unwrap();
    fs::set_permissions(&side, fs::Permissions::from_mode(0o600)).unwrap();
    let sock = folder.join("s1-4242.sock");
    let listener = std::os::unix::net::UnixListener::bind(&sock).unwrap();
    fs::set_permissions(&sock, fs::Permissions::from_mode(0o600)).unwrap();
    let file = dir.path().join("s1.jsonl");
    fs::write(&file, "{}\n").unwrap();
    let exec = Exec::local(vec![
        ("PATH".to_owned(), std::env::var("PATH").unwrap_or_default()),
        (
            "XDG_RUNTIME_DIR".to_owned(),
            dir.path().join("run").display().to_string(),
        ),
    ]);
    Endpoint {
        _dir: dir,
        exec,
        listener,
        file,
    }
}

fn live_target(file: &Path) -> Option<Target> {
    Some(Target::Live {
        path: file.as_os_str().as_encoded_bytes().to_vec(),
        pid: 4242,
        session: SESSION.to_owned(),
    })
}

/// Polls until the reply satisfies `done`; the answer, and the revision to poll on from.
fn live_until(
    watches: &Watches,
    end: &Endpoint,
    mut since: u64,
    done: impl Fn(&Value) -> bool,
) -> (Answer, u64) {
    let started = Instant::now();
    loop {
        assert!(started.elapsed() < WAIT, "no such reply after {since}");
        let answer = watches.poll(&end.exec, "p1", "a", since, WAIT, || {
            Ok(live_target(&end.file))
        });
        since = since.max(answer.rev).max(
            answer
                .live
                .as_ref()
                .and_then(|live| live["rev"].as_u64())
                .unwrap_or(0),
        );
        if answer.live.as_ref().is_some_and(&done) {
            return (answer, since);
        }
    }
}

#[test]
fn an_omp_reply_is_relayed_on_the_link_as_it_is_written_and_ends_with_its_endpoint() {
    use std::io::{BufRead, BufReader};
    let end = endpoint();
    let (sent, pushes) = std::sync::mpsc::channel::<Option<String>>();
    let listener = end.listener.try_clone().unwrap();
    let server = thread::spawn(move || {
        let (mut client, _) = listener.accept().unwrap();
        let mut subscribe = String::new();
        BufReader::new(client.try_clone().unwrap())
            .read_line(&mut subscribe)
            .unwrap();
        let request: Value = serde_json::from_str(&subscribe).unwrap();
        assert_eq!(request["op"], "live");
        // The reply so far comes first, then the answer, as the extension writes them.
        let id = request["id"].as_str().unwrap();
        client
            .write_all(format!("{{\"live\":{{\"ts\":5,\"reset\":true,\"parts\":[{{\"i\":0,\"type\":\"text\",\"set\":\"Hel\"}}]}}}}\n{{\"id\":\"{id}\",\"live\":1}}\n{{\"queue\":[]}}\n").as_bytes())
            .unwrap();
        while let Ok(Some(line)) = pushes.recv() {
            client.write_all(line.as_bytes()).unwrap();
        }
    });
    let watches = Watches::default();
    let text = |live: &Value| {
        live["blocks"][0]["text"]
            .as_str()
            .unwrap_or_default()
            .to_owned()
    };
    let (first, since) = live_until(&watches, &end, 0, |live| text(live) == "Hel");
    let file_rev = first.rev;
    let pushed = Instant::now();
    sent.send(Some(
        "{\"live\":{\"ts\":5,\"parts\":[{\"i\":0,\"type\":\"text\",\"add\":\"lo\"}]}}\n".into(),
    ))
    .unwrap();
    let (grown, since) = live_until(&watches, &end, since, |live| text(live) == "Hello");
    assert!(
        pushed.elapsed() < Duration::from_millis(500),
        "late by {:?}",
        pushed.elapsed()
    );
    // A reply is no change of the file: Chat reads no page for it.
    assert_eq!(grown.rev, file_rev);
    assert!(grown.push);
    sent.send(Some("{\"live\":{\"ts\":5,\"end\":true}}\n".into()))
        .unwrap();
    let (_, since) = live_until(&watches, &end, since, |live| {
        live["ended"] == true && text(live) == "Hello"
    });
    // The endpoint closes (OMP exited): the reply is gone.
    sent.send(None).unwrap();
    server.join().unwrap();
    live_until(&watches, &end, since, |live| live.get("ts").is_none());
}

#[test]
fn an_endpoint_without_the_live_op_is_asked_once_and_the_file_watch_holds() {
    use std::io::{BufRead, BufReader};
    let end = endpoint();
    let listener = end.listener.try_clone().unwrap();
    listener.set_nonblocking(true).unwrap();
    let accepted = Arc::new(AtomicUsize::new(0));
    let count = accepted.clone();
    let stop = Arc::new(std::sync::atomic::AtomicBool::new(false));
    let stopped = stop.clone();
    let server = thread::spawn(move || {
        let mut clients = Vec::new();
        while !stopped.load(Ordering::Relaxed) {
            if let Ok((client, _)) = listener.accept() {
                count.fetch_add(1, Ordering::Relaxed);
                client.set_nonblocking(false).unwrap();
                let mut line = String::new();
                BufReader::new(client.try_clone().unwrap())
                    .read_line(&mut line)
                    .unwrap();
                let id = serde_json::from_str::<Value>(&line).unwrap()["id"]
                    .as_str()
                    .unwrap()
                    .to_owned();
                // An older copy of the extension: an op it does not know.
                (&client)
                    .write_all(
                        format!("{{\"id\":\"{id}\",\"outcome\":\"uncertain\"}}\n").as_bytes(),
                    )
                    .unwrap();
                clients.push(client);
            }
            thread::sleep(Duration::from_millis(20));
        }
    });
    let watches = Watches::default();
    let opened = watches.poll(&end.exec, "p1", "a", 0, WAIT, || Ok(live_target(&end.file)));
    assert!(
        opened.push && opened.rev > 0 && opened.live.is_none(),
        "{opened:?}"
    );
    // Past the retry delay nothing asks again.
    thread::sleep(Duration::from_millis(2600));
    append(&end.file, "{}\n");
    let changed = next(&watches, &end.exec, "p1", "a", opened.rev);
    assert!(changed.push && changed.live.is_none());
    stop.store(true, Ordering::Relaxed);
    server.join().unwrap();
    assert_eq!(accepted.load(Ordering::Relaxed), 1);
}
