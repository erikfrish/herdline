use super::*;
use serde_json::json;

fn record(foreground: Value) -> Value {
    json!({
        "address": "t7",
        "state": "live",
        "foreground": foreground,
        "labels": {
            "herdr.space": "sp1",
            "herdline.agent": "omp",
            "herdline.session_file": "/home/u/.omp/agent/sessions/x/a.jsonl",
            "herdline.session_id": "abc-1",
            "herdline.pid": "4242",
        },
    })
}

#[test]
fn labels_with_their_process_in_the_foreground_name_the_instance() {
    let identity = of(&record(json!({"pid": 4242, "name": "omp"})), "p1").unwrap();
    assert_eq!(identity.pane_id, "p1");
    assert_eq!(identity.terminal_id, "t7");
    assert_eq!(identity.pid, Some(4242));
    assert_eq!(identity.path, "/home/u/.omp/agent/sessions/x/a.jsonl");
    assert_eq!(identity.source, "herdline-core:omp");
    assert_eq!(identity.kind, "path");
}

#[test]
fn a_first_snapshot_without_a_foreground_is_unknown_until_one_is_sampled() {
    let mut value = record(Value::Null);
    assert_eq!(of(&value, "p1"), Err(Unknown::NotLive));
    value["foreground"] = json!({"pid": 4242});
    assert!(of(&value, "p1").is_ok());
}

#[test]
fn a_wrapper_with_another_foreground_pid_stays_unknown() {
    assert_eq!(
        of(&record(json!({"pid": 4241})), "p1"),
        Err(Unknown::OtherProcess)
    );
}

#[test]
fn herdrs_flock_restore_names_the_labelled_instance() {
    // As Herdr restores a session: flock forks, so the foreground is flock and the label is omp's pid.
    let file = "/home/u/.omp/agent/sessions/x/a.jsonl";
    let restored = record(
        json!({"pid": 4241, "name": "flock", "argv": ["flock", "-n", file, "omp", format!("--resume={file}")]}),
    );
    assert_eq!(of(&restored, "p1").unwrap().pid, Some(4242));
    // The host check reads omp's own arguments for its profile, not flock's.
    assert_eq!(
        claim(&restored, "p1").unwrap().argv,
        vec!["omp".to_owned(), format!("--resume={file}")]
    );
    // Another session's file, another program, or no flock at all stays unknown.
    for argv in [
        json!([
            "flock",
            "-n",
            "/home/u/.omp/agent/sessions/x/b.jsonl",
            "omp",
            "--resume=/home/u/.omp/agent/sessions/x/b.jsonl"
        ]),
        json!(["flock", "-n", file, "bash"]),
        json!(["sudo", "omp", format!("--resume={file}")]),
    ] {
        let other = record(json!({"pid": 4241, "argv": argv}));
        assert_eq!(of(&other, "p1"), Err(Unknown::OtherProcess), "{other}");
    }
}

#[test]
fn a_flocked_omp_that_switched_session_is_named_by_its_parent_label() {
    // Restored on a.jsonl, then /new or a handoff: the labels name b.jsonl, flock's argv still a.jsonl.
    let a = "/home/u/.omp/agent/sessions/x/a.jsonl";
    let argv = json!(["flock", "-n", a, "omp", format!("--resume={a}")]);
    let mut switched = record(json!({"pid": 4241, "name": "flock", "argv": argv}));
    switched["labels"]["herdline.session_file"] = json!("/home/u/.omp/agent/sessions/x/b.jsonl");
    assert_eq!(of(&switched, "p1"), Err(Unknown::OtherProcess));
    // The hook says flock is its parent: the claim stands, for the session it names now.
    switched["labels"]["herdline.parent"] = json!("4241");
    assert_eq!(
        of(&switched, "p1").unwrap().path,
        "/home/u/.omp/agent/sessions/x/b.jsonl"
    );
    // A parent that is not the foreground, or a foreground that is not a flock running omp, proves nothing.
    switched["labels"]["herdline.parent"] = json!("999");
    assert_eq!(of(&switched, "p1"), Err(Unknown::OtherProcess));
    let mut bash = record(json!({"pid": 4241, "name": "bash", "argv": ["bash"]}));
    bash["labels"]["herdline.parent"] = json!("4241");
    assert_eq!(of(&bash, "p1"), Err(Unknown::OtherProcess));
}

#[test]
fn the_omp_native_host_names_the_omp_it_runs() {
    // The desktop mod's host runs omp on its own pty: the foreground is bun, the label is omp's pid.
    let argv = json!([
        "/usr/sbin/bun",
        "/home/u/.config/herdr-app/mods/omp-native/host.ts",
        "--state",
        "/s.json",
        "--",
        "/home/u/.bun/bin/omp"
    ]);
    let mut host = record(json!({"pid": 4241, "name": "bun", "argv": argv}));
    assert_eq!(of(&host, "p1"), Err(Unknown::OtherProcess));
    host["labels"]["herdline.parent"] = json!("4241");
    assert_eq!(of(&host, "p1").unwrap().pid, Some(4242));
    let claimed = claim(&host, "p1").unwrap();
    assert_eq!(claimed.argv, vec!["/home/u/.bun/bin/omp".to_owned()]);
    // Its state file is the way to its composer; a flock or a plain OMP has none.
    assert_eq!(claimed.host_state.as_deref(), Some("/s.json"));
    assert_eq!(
        claim(&record(json!({"pid": 4242, "name": "omp"})), "p1")
            .unwrap()
            .host_state,
        None
    );
    // Another script, or another program after `--`, proves nothing.
    for argv in [
        json!(["bun", "/tmp/host.ts", "--", "omp"]),
        json!([
            "bun",
            "/home/u/.config/herdr-app/mods/omp-native/host.ts",
            "--",
            "bash"
        ]),
    ] {
        let mut other = record(json!({"pid": 4241, "argv": argv}));
        other["labels"]["herdline.parent"] = json!("4241");
        assert_eq!(of(&other, "p1"), Err(Unknown::OtherProcess), "{other}");
    }
}

/// The foreground of a terminal the omp-native mod's view switch started, as
/// herdr-core reported it on a real host (paths anonymised).
fn switched(resumed: &str) -> Value {
    json!({"pid": 4241, "name": "sh", "cwd": "/tmp", "argv": [
        "sh", "-c", "\"$@\"; exec \"${SHELL:-sh}\" -i", "sh",
        "env", "HOME=/home/u", "/home/u/.bun/bin/omp", "--resume", resumed,
    ]})
}

#[test]
fn the_view_switch_shell_names_the_omp_it_runs() {
    // The switch's shell forks omp and is the foreground; omp has since moved on from old.jsonl to a.jsonl.
    let a = "/home/u/.omp/agent/sessions/x/a.jsonl";
    let mut host = record(switched("/home/u/.omp/agent/sessions/x/old.jsonl"));
    assert_eq!(of(&host, "p1"), Err(Unknown::OtherProcess));
    host["labels"]["herdline.parent"] = json!("4241");
    let identity = of(&host, "p1").unwrap();
    assert_eq!((identity.pid, identity.path.as_str()), (Some(4242), a));
    let claimed = claim(&host, "p1").unwrap();
    assert_eq!(
        claimed.argv,
        [
            "/home/u/.bun/bin/omp",
            "--resume",
            "/home/u/.omp/agent/sessions/x/old.jsonl"
        ]
    );
    assert_eq!(claimed.host_state, None);
    // Without the parent label, resuming exactly the labelled file proves it too.
    assert_eq!(of(&record(switched(a)), "p1").unwrap().pid, Some(4242));
    // Any other shell line, `$0`, or program after `env` proves nothing.
    for argv in [
        json!(["sh", "-c", "omp; exec zsh", "sh", "omp", "--resume", a]),
        json!([
            "sh",
            "-c",
            "\"$@\"; exec \"${SHELL:-sh}\" -i",
            "x",
            "omp",
            "--resume",
            a
        ]),
        json!([
            "sh",
            "-c",
            "\"$@\"; exec \"${SHELL:-sh}\" -i",
            "sh",
            "env",
            "-i",
            "omp",
            "--resume",
            a
        ]),
        json!([
            "sh",
            "-c",
            "\"$@\"; exec \"${SHELL:-sh}\" -i",
            "sh",
            "env",
            "A=1",
            "bash",
            a
        ]),
    ] {
        let mut other = record(json!({"pid": 4241, "argv": argv}));
        other["labels"]["herdline.parent"] = json!("4241");
        assert_eq!(of(&other, "p1"), Err(Unknown::OtherProcess), "{other}");
    }
}

#[test]
fn a_finished_terminal_names_no_instance() {
    let mut value = record(json!({"pid": 4242}));
    value["state"] = json!("finished");
    assert_eq!(of(&value, "p1"), Err(Unknown::NotLive));
}

#[test]
fn cleared_or_partial_labels_name_no_instance() {
    let mut value = record(json!({"pid": 4242}));
    value["labels"]["herdline.session_id"] = json!("");
    assert_eq!(of(&value, "p1"), Err(Unknown::NoLabels));
}

#[test]
fn malformed_labels_are_refused() {
    for (key, bad) in [
        ("herdline.pid", "04242"),
        ("herdline.pid", "+4242"),
        ("herdline.session_file", "relative.jsonl"),
        ("herdline.session_file", "/a/../b.jsonl"),
        ("herdline.session_id", "../x"),
    ] {
        let mut value = record(json!({"pid": 4242}));
        value["labels"][key] = json!(bad);
        assert_eq!(of(&value, "p1"), Err(Unknown::Malformed), "{key}={bad}");
    }
}

/// Runs the host check here with `home` as HOME and an empty environment
/// otherwise, as the phone would on a host.
fn verify_in(home: &std::path::Path, claim: &Claim) -> Verdict {
    let command = verify_command(claim);
    let script = command.strip_prefix("/bin/sh -c ").unwrap();
    let output = std::process::Command::new("/bin/sh")
        .arg("-c")
        .arg(format!("eval {script}"))
        .env_clear()
        .env("HOME", home)
        .env("PATH", std::env::var_os("PATH").unwrap_or_default())
        .output()
        .unwrap();
    verdict(
        output
            .status
            .code()
            .map(|code| u32::try_from(code).unwrap()),
    )
}

#[test]
fn the_host_confirms_only_a_confined_file_whose_header_names_the_session() {
    let home = tempfile::tempdir().unwrap();
    let home = home.path().canonicalize().unwrap();
    let sessions = home.join(".omp/agent/sessions/x");
    std::fs::create_dir_all(&sessions).unwrap();
    let file = sessions.join("a.jsonl");
    let mut value = record(json!({"pid": 4242, "argv": ["omp"]}));
    value["labels"]["herdline.session_file"] = json!(file.to_str().unwrap());
    let claim = claim(&value, "p1").unwrap();

    // Allocated but not written yet.
    assert_eq!(verify_in(&home, &claim), Verdict::Pending);
    std::fs::write(&file, "{\"type\":\"session\"").unwrap();
    assert_eq!(verify_in(&home, &claim), Verdict::Unconfined);
    std::fs::write(&file, "{\"type\":\"session\",\"id\":\"abc-1\"}\n").unwrap();
    assert_eq!(verify_in(&home, &claim), Verdict::Confirmed);
    let slot =
        "{\"type\":\"title\",\"v\":1,\"title\":\"\",\"updatedAt\":\"2026-11-16\",\"pad\":\" \"}\n";
    std::fs::write(
        &file,
        format!("{slot}{{\"type\":\"session\",\"id\":\"abc-1\"}}\n"),
    )
    .unwrap();
    assert_eq!(verify_in(&home, &claim), Verdict::Confirmed);
    std::fs::write(&file, format!("{slot}{slot}")).unwrap();
    assert_eq!(verify_in(&home, &claim), Verdict::Mismatch);
    std::fs::write(
        &file,
        format!("{slot}{{\"type\":\"session\",\"id\":\"other\"}}\n"),
    )
    .unwrap();
    assert_eq!(verify_in(&home, &claim), Verdict::Mismatch);
    std::fs::write(&file, "{\"type\":\"session\",\"id\":\"other\"}\n").unwrap();
    assert_eq!(verify_in(&home, &claim), Verdict::Mismatch);

    // A file outside the agent's session roots, even with the right header.
    let stray = home.join("a.jsonl");
    std::fs::write(&stray, "{\"type\":\"session\",\"id\":\"abc-1\"}\n").unwrap();
    let mut value = value.clone();
    value["labels"]["herdline.session_file"] = json!(stray.to_str().unwrap());
    assert_eq!(
        verify_in(&home, &super::claim(&value, "p1").unwrap()),
        Verdict::Unconfined
    );
}

#[test]
fn an_omp_native_host_without_labels_claims_no_session_but_its_host() {
    let argv = json!([
        "/usr/sbin/bun",
        "/home/u/.config/herdr-app/mods/omp-native/host.ts",
        "--state",
        "/s.json",
        "--",
        "/home/u/.bun/bin/omp"
    ]);
    let host = json!({
        "address": "t7",
        "state": "live",
        "labels": {"omp-native": "n1"},
        "foreground": {"pid": 4241, "name": "bun", "argv": argv},
    });
    let claimed = pending_native(&host, "p1").unwrap();
    assert_eq!(claimed.host_state.as_deref(), Some("/s.json"));
    assert_eq!(claimed.identity.terminal_id, "t7");
    assert_eq!(claimed.identity.pane_id, "p1");
    assert_eq!(claimed.session_id, "");
    // Not live, a plain OMP, another script, or no state file: no host to follow.
    let mut ended = host.clone();
    ended["state"] = json!("finished");
    assert!(pending_native(&ended, "p1").is_none());
    assert!(pending_native(&record(json!({"pid": 4242, "name": "omp"})), "p1").is_none());
    for argv in [
        json!(["bun", "/tmp/host.ts", "--state", "/s.json", "--", "omp"]),
        json!([
            "bun",
            "/home/u/.config/herdr-app/mods/omp-native/host.ts",
            "--",
            "omp"
        ]),
    ] {
        let mut other = host.clone();
        other["foreground"]["argv"] = argv;
        assert!(pending_native(&other, "p1").is_none(), "{other}");
    }
}

/// Runs `command` (a host command) here, with `home` as HOME.
fn run_in(home: &std::path::Path, command: &str, stdin: &str) -> (Option<i32>, Vec<u8>) {
    use std::io::Write;
    let script = command.strip_prefix("/bin/sh -c ").unwrap_or(command);
    let mut child = std::process::Command::new("/bin/sh")
        .arg("-c")
        .arg(format!("eval {script}"))
        .env_clear()
        .env("HOME", home)
        .env("PATH", std::env::var_os("PATH").unwrap_or_default())
        .stdin(std::process::Stdio::piped())
        .stdout(std::process::Stdio::piped())
        .spawn()
        .unwrap();
    child
        .stdin
        .take()
        .unwrap()
        .write_all(stdin.as_bytes())
        .unwrap();
    let output = child.wait_with_output().unwrap();
    (output.status.code(), output.stdout)
}

#[test]
fn an_unlabelled_omp_native_host_names_its_omps_session_in_its_state_file() {
    let home = tempfile::tempdir().unwrap();
    let home = home.path().canonicalize().unwrap();
    let sessions = home.join(".omp/agent/sessions/-w");
    std::fs::create_dir_all(&sessions).unwrap();
    let file = sessions.join("a.jsonl");
    let path = file.to_str().unwrap().to_owned();
    let state = home.join("s.json");
    let state_path = state.to_str().unwrap().to_owned();
    let host = json!({
        "address": "t7",
        "state": "live",
        "labels": {"omp-native": "n1"},
        "foreground": {"pid": 4241, "name": "bun", "argv": [
            "/usr/sbin/bun", "/m/omp-native/host.ts", "--state", state_path, "--", "omp"
        ]},
    });
    let pending = pending_native(&host, "p1").unwrap();
    let read = || {
        let (code, out) = run_in(&home, &native_state_command(&state_path), "");
        native_session(code.map(|code| u32::try_from(code).unwrap()), &out)
    };
    // The host names no session yet, or one OMP has not written.
    std::fs::write(
        &state,
        json!({"pid": 4241, "omp": 4300, "session": null}).to_string(),
    )
    .unwrap();
    assert_eq!(read(), None);
    let named = json!({"pid": 4241, "omp": 4300, "session": path}).to_string();
    std::fs::write(&state, &named).unwrap();
    assert_eq!(read(), None);
    std::fs::write(
        &file,
        "{\"type\":\"title\",\"v\":1,\"title\":\"\",\"updatedAt\":\"\",\"pad\":\"\"}\n{\"type\":\"session\",\"id\":\"abc-1\"}\n",
    )
    .unwrap();
    let found = read().unwrap();
    assert_eq!(
        (found.id.as_str(), found.omp, found.host),
        ("abc-1", 4300, 4241)
    );

    // The claim is OMP's, as the labels would name it, and confirmed like theirs.
    let claim = native_claim(&pending, &host, &found).unwrap();
    assert_eq!(claim.identity.pid, Some(4300));
    assert_eq!(claim.identity.path, path);
    assert_eq!(claim.identity.terminal_id, "t7");
    assert_eq!(claim.session_id, "abc-1");
    assert_eq!(claim.host_state.as_deref(), Some(state_path.as_str()));
    assert_eq!(verify_in(&home, &claim), Verdict::Confirmed);
    // Another host's state file names nothing for this one.
    let mut other = host.clone();
    other["foreground"]["pid"] = json!(4999);
    assert!(native_claim(&pending, &other, &found).is_none());

    // Every read holds it only while that state file still names it for the live host.
    let check = |record: &Value| {
        use std::io::Write;
        let mut child = std::process::Command::new("python3")
            .args(["-c", crate::host_assets::TRANSCRIPT_CORE_REPORT])
            .args(["p1", "t7", "omp", &path, "abc-1", "4300", ""])
            .stdin(std::process::Stdio::piped())
            .stdout(std::process::Stdio::null())
            .spawn()
            .unwrap();
        child
            .stdin
            .take()
            .unwrap()
            .write_all(record.to_string().as_bytes())
            .unwrap();
        child.wait().unwrap().code()
    };
    assert_eq!(check(&host), Some(0));
    assert_eq!(check(&other), Some(3));
    std::fs::write(
        &state,
        json!({"pid": 4241, "omp": 4301, "session": path}).to_string(),
    )
    .unwrap();
    assert_eq!(check(&host), Some(3));
    std::fs::write(&state, &named).unwrap();
    let mut labelled = host.clone();
    labelled["labels"]["herdline.agent"] = json!("omp");
    assert_eq!(check(&labelled), Some(3));
}

#[test]
fn a_remote_machines_terminal_never_names_a_local_instance() {
    let mut value = record(json!({"pid": 4242, "name": "omp"}));
    value["address"] = json!("vps/t7");
    assert_eq!(of(&value, "p1"), Err(Unknown::Remote));
    assert!(claim(&value, "p1").is_err());
    assert!(pending_native(&value, "p1").is_none());
    assert!(remote("vps/t7") && !remote("t7"));
}
