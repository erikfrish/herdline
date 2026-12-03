use super::*;
use crate::ssh;

fn output(exit_status: Option<u32>, tail: &str) -> ssh::Output {
    ssh::Output {
        exit_status,
        tail: tail.as_bytes().to_vec(),
    }
}

#[test]
fn a_read_probe_lists_the_found_kinds_in_catalogue_order() {
    let answer = parse(&output(Some(0), "HIT claude\nHIT pi\nHIT opencode\nEND\n")).unwrap();
    let launchers = answer["launchers"].as_array().unwrap();
    let kinds: Vec<&str> = launchers
        .iter()
        .map(|entry| entry["kind"].as_str().unwrap())
        .collect();
    assert_eq!(kinds, vec!["pi", "claude", "opencode"]);
    assert_eq!(launchers[1]["label"], "Claude Code");
    // A listing carries no executable path or environment, only kind and label.
    assert_eq!(launchers[1].as_object().unwrap().len(), 2);
}

#[test]
fn output_that_names_nothing_lists_nothing() {
    let answer = parse(&output(Some(0), "END\n")).unwrap();
    assert!(answer["launchers"].as_array().unwrap().is_empty());
}

#[test]
fn a_truncated_probe_is_an_error_not_a_short_listing() {
    // "END" missing means `HIT kilo` may simply not have been read yet.
    assert!(parse(&output(Some(0), "HIT pi\nHIT kilo\n")).is_err());
    assert!(parse(&output(None, "END\nHIT pi\n")).is_err());
    assert!(parse(&output(Some(127), "END\n")).is_err());
}

#[test]
fn a_line_naming_an_unlisted_kind_is_not_a_launcher() {
    let answer = parse(&output(Some(0), "HIT rm\nHIT claude\nEND\n")).unwrap();
    let launchers = answer["launchers"].as_array().unwrap();
    assert_eq!(launchers.len(), 1);
    assert_eq!(launchers[0]["kind"], "claude");
}

#[test]
fn cli_start_targets_only_the_created_terminal_and_never_retries() {
    use std::{fs, os::unix::fs::PermissionsExt};
    let home = tempfile::tempdir().unwrap();
    let bin = home.path().join("bin");
    fs::create_dir(&bin).unwrap();
    let herdr = bin.join("herdr");
    fs::write(&herdr, r#"#!/bin/sh
case "$*" in
  *'pane get'*) cat "$HOME/pane.json";;
  *'agent start'*) printf '%s\n' "$*" >> "$HOME/starts"; printf '{"result":{"type":"agent_started"}}\n';;
esac
"#).unwrap();
    fs::set_permissions(&herdr, fs::Permissions::from_mode(0o755)).unwrap();
    fs::write(
        home.path().join("pane.json"),
        r#"{"result":{"pane":{"pane_id":"w1:p4","tab_id":"w1:t3","terminal_id":"term-new"}}}"#,
    )
    .unwrap();
    let exec = ssh::Exec::local(vec![
        ("HOME".into(), home.path().display().to_string()),
        ("PATH".into(), format!("{}:/usr/bin:/bin", bin.display())),
    ]);
    assert_eq!(
        serde_json::from_str::<Value>(
            &start(&exec, "qa", "w1:p4", "w1:t3", "term-new", "omp", "omp-1234").unwrap()
        )
        .unwrap()["started"],
        true
    );
    assert!(
        start(
            &exec,
            "qa",
            "w1:p4",
            "w1:t3",
            "term-replaced",
            "omp",
            "omp-5678"
        )
        .is_err()
    );
    let calls = fs::read_to_string(home.path().join("starts")).unwrap();
    assert_eq!(calls.lines().count(), 1);
    assert!(calls.contains("agent start omp-1234 --kind omp --pane w1:p4"));
}

#[test]
fn a_core_probe_reads_agents_paths_and_the_native_mod() {
    let host = parse_core_probe(&output(
        Some(0),
        "HIT claude /u/.local/bin/claude\nHIT omp /u/.bun/bin/omp\nHIT bun /u/.bun/bin/bun\nHIT nope /x/nope\nHIT pi rel/pi\nHOME /u\nNATIVE\nEND\n",
    ))
    .unwrap();
    assert_eq!(
        host.agents,
        vec![
            ("omp", "/u/.bun/bin/omp".to_owned()),
            ("claude", "/u/.local/bin/claude".to_owned())
        ]
    );
    assert_eq!(host.bun.as_deref(), Some("/u/.bun/bin/bun"));
    assert_eq!(host.home.as_deref(), Some("/u"));
    assert!(host.native_mod);
}

#[test]
fn a_core_probe_without_the_mod_marker_has_no_native_panel_and_a_cut_one_errors() {
    let host = parse_core_probe(&output(Some(0), "HOME /u\nEND\n")).unwrap();
    assert!(!host.native_mod && host.agents.is_empty());
    assert!(parse_core_probe(&output(Some(0), "HIT omp /a/omp\nNATIVE\n")).is_err());
}

#[test]
fn every_supported_agent_has_a_label_and_is_probed_once() {
    let command = core_probe_command();
    for agent in Agent::ALL {
        assert!(!agent_label(agent).is_empty());
        assert_eq!(command.matches(&format!(" {} ", agent.name())).count(), 1);
    }
}
