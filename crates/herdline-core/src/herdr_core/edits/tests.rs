use super::*;
use std::collections::HashMap;

fn spaces() -> HashMap<&'static str, &'static str> {
    HashMap::from([("s1", "/src")])
}

fn ask(params: Value) -> std::result::Result<SpaceAsk, (String, String)> {
    let spaces = spaces();
    space_ask(&params, |source| {
        spaces.get(source).map(|folder| (*folder).to_owned())
    })
}

#[test]
fn a_label_and_a_cwd_are_taken_verbatim_and_the_cwd_wins_over_the_source() {
    let asked =
        ask(json!({"label": "  qa ws ", "cwd": " /tmp/x ", "source_workspace_id": "s1"})).unwrap();
    assert_eq!(asked.name, "  qa ws ");
    assert_eq!(asked.folder, " /tmp/x ");
}

#[test]
fn with_no_cwd_the_folder_is_the_sources_and_a_cwd_skips_an_unknown_source() {
    assert_eq!(
        ask(json!({"source_workspace_id": "s1"})).unwrap().folder,
        "/src"
    );
    // As in Herdr: with a cwd the source is never looked up.
    assert_eq!(
        ask(json!({"cwd": "/w", "source_workspace_id": "gone"}))
            .unwrap()
            .folder,
        "/w"
    );
    assert_eq!(ask(json!({})).unwrap().folder, "");
}

#[test]
fn an_unknown_source_is_refused_before_any_terminal() {
    assert_eq!(
        ask(json!({"source_workspace_id": "gone"})),
        Err((
            "workspace_not_found".to_owned(),
            "workspace gone not found".to_owned()
        ))
    );
}

#[test]
fn a_bad_env_is_refused_as_herdr_refuses_it() {
    let refused = |env: Value| ask(json!({"env": env})).unwrap_err();
    assert_eq!(
        refused(json!({"": "x"})),
        (
            "invalid_env".to_owned(),
            "env key must not be empty".to_owned()
        )
    );
    assert_eq!(
        refused(json!({"A=B": "x"})),
        (
            "invalid_env".to_owned(),
            "env key A=B must not contain '='".to_owned()
        )
    );
    assert_eq!(
        refused(json!({"A": "x\u{0}y"})),
        (
            "invalid_env".to_owned(),
            "env value for A must not contain NUL bytes".to_owned()
        )
    );
    assert_eq!(
        refused(json!({"A": 1})),
        ("invalid".to_owned(), "invalid_params".to_owned())
    );
}

#[test]
fn the_launch_env_wins_over_the_base_env_and_the_cwd_reaches_the_run() {
    let env = launch_env(&json!({"TERM": "dumb", "FOO": "bar"})).unwrap();
    let run = run_params("s", "t", Some("/tmp/x"), &env);
    assert_eq!(run["env"]["TERM"], "dumb");
    assert_eq!(run["env"]["FOO"], "bar");
    assert_eq!(run["env"]["COLORTERM"], "truecolor");
    assert_eq!(run["cwd"], "/tmp/x");
    assert!(run_params("s", "t", None, &[]).get("cwd").is_none());
}

#[test]
fn a_created_workspace_answers_its_ids_label_and_focus() {
    let edit = Edit::CreateSpace {
        space: "s2".into(),
        name: "qa".into(),
        folder: "/w".into(),
        tab: "t2".into(),
        pane: "p2".into(),
        terminal: "x2".into(),
    };
    assert_eq!(
        created_reply(&edit, false),
        json!({
            "workspace": {"workspace_id": "s2", "label": "qa", "focused": false},
            "tab": {"tab_id": "t2"},
            "root_pane": {"pane_id": "p2", "terminal_id": "x2"},
        })
    );
}

#[test]
fn the_native_panel_runs_the_mods_host_like_the_desktop_does() {
    let spec = json!({"bun": "/h/.bun/bin/bun", "omp": "/h/.bun/bin/omp", "home": "/h"});
    let (run, panel) = native_run(&spec, "ab12cd34", "/work", "s1", "t1").unwrap();
    let app = "/h/.config/herdr-app";
    assert_eq!(
        run["argv"],
        json!([
            "/h/.bun/bin/bun",
            format!("{app}/mods/omp-native/host.ts"),
            "--state",
            format!("{app}/data/omp-native/ab12cd34.json"),
            "--blobs",
            format!("{app}/data/omp-native/blobs"),
            "--appHome",
            app,
            "--dark",
            "1",
            "--",
            "/h/.bun/bin/omp"
        ])
    );
    assert_eq!(run["name"], "omp-native-ab12cd34");
    // Labelled into its pane's tab, as the desktop labels a host it adopts: herdr-app then
    // keeps it under the panel, where unlabelled its stray sweep ends it in two minutes.
    assert_eq!(
        run["labels"],
        json!({"omp-native": "ab12cd34", "herdr.space": "s1", "herdr.tab": "t1"})
    );
    assert_eq!(
        (run["no_parent"].as_bool(), run["rm"].as_bool()),
        (Some(true), Some(true))
    );
    assert_eq!(
        panel,
        json!({"mod": "omp-native", "props": {"id": "ab12cd34", "cwd": "/work"}})
    );
    // No cwd falls back to home; a relative tool path is refused.
    assert_eq!(
        native_run(&spec, "x", "", "s", "t").unwrap().1["props"]["cwd"],
        "/h"
    );
    assert!(
        native_run(
            &json!({"bun": "bun", "omp": "/o", "home": "/h"}),
            "x",
            "",
            "s",
            "t"
        )
        .is_none()
    );
}

#[test]
fn a_restarted_native_host_resumes_the_session_its_old_host_left() {
    let spec = json!({"bun": "/b", "omp": "/o", "home": "/h", "resume": "/h/.omp/s/x.jsonl"});
    let argv = native_run(&spec, "ab12cd34", "/w", "s", "t").unwrap().0["argv"].clone();
    let argv: Vec<&str> = argv
        .as_array()
        .unwrap()
        .iter()
        .filter_map(Value::as_str)
        .collect();
    // Before omp's `--`, as the desktop's own startHost passes it to the host.
    assert_eq!(
        argv[argv.len() - 4..],
        ["--resume", "/h/.omp/s/x.jsonl", "--", "/o"]
    );
    let relative = json!({"bun": "/b", "omp": "/o", "home": "/h", "resume": "x.jsonl"});
    assert!(native_run(&relative, "ab12cd34", "/w", "s", "t").is_none());
    // A desktop id longer than a core name leaves the host name cut as the desktop cuts it.
    let long = native_run(&spec, "3aaed69f-d1fc-40aa-bb", "/w", "s", "t")
        .unwrap()
        .0;
    assert_eq!(long["name"], "omp-native-3aaed69f-d1fc-40aa-bb"[..32]);
    assert!(!native_id("../x") && !native_id("") && native_id("3aaed69f-d1fc-40"));
}

#[test]
fn a_launch_argv_is_the_absolute_program_and_its_plain_arguments_only() {
    let socket = "unix:///h/.codex/app-server-control/app-server-control.sock";
    assert_eq!(
        launch_argv(&json!("/usr/bin/codex"), &json!(["--remote", socket])),
        Some(Some(json!(["/usr/bin/codex", "--remote", socket])))
    );
    // No arguments: the program alone, as before.
    assert_eq!(
        launch_argv(&json!("/usr/bin/pi"), &Value::Null),
        Some(Some(json!(["/usr/bin/pi"])))
    );
    // No program named: the launch keeps its template argv.
    assert_eq!(launch_argv(&Value::Null, &json!(["--remote"])), None);
    // Refused, never trimmed to something else.
    let nine: Vec<Value> = (0..9).map(|n| json!(n.to_string())).collect();
    for (exe, args) in [
        (json!("codex"), json!([])),
        (json!("/a\0b"), json!([])),
        (json!("/usr/bin/codex"), json!("--remote")),
        (json!("/usr/bin/codex"), json!(["--remote", 1])),
        (json!("/usr/bin/codex"), json!(["a\0b"])),
        (json!("/usr/bin/codex"), Value::Array(nine)),
    ] {
        assert_eq!(launch_argv(&exe, &args), Some(None), "{exe} {args}");
    }
}
