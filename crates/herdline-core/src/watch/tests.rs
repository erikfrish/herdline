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
            push: true
        }
    );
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
            push: false
        }
    );
    assert!(started.elapsed() < Duration::from_secs(2));
    // Inside the retry window nothing opens.
    let held_back = watches.poll(&exec, "p1", "a", since, WAIT, || unreachable!());
    assert_eq!(
        held_back,
        Answer {
            rev: since,
            push: false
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
            push: false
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
            push: false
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
            push: false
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
