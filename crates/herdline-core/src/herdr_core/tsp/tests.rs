use super::*;
use serde_json::json;
use std::{
    io::{BufRead, BufReader, Write},
    net::TcpListener,
};

const C0: &str = include_str!("data/c0.jsonl");
const C1: &str = include_str!("data/c1-model.jsonl");
const C2: &str = include_str!("data/c2-slash.jsonl");
const C3: &str = include_str!("data/c3-ask.jsonl");
const C5: &str = include_str!("data/c5-misc.jsonl");
const C4: &str = include_str!("data/c4-answer.jsonl");

/// Replays a captured host stream into a state, calling `each` after every
/// message with the view it left.
fn replay(capture: &str, mut each: impl FnMut(usize, &Value)) -> State {
    let mut state = State::default();
    for (i, line) in capture.lines().enumerate() {
        let message: Value = serde_json::from_str(line).unwrap();
        if state.apply(&message) {
            state.rev += 1;
        }
        each(i, &state.view());
    }
    state
}

/// Every node of `view` (a wire node, or null) as `(id, kind, props)`.
fn nodes(view: &Value) -> Vec<(String, String, Value)> {
    fn walk(node: &Value, out: &mut Vec<(String, String, Value)>) {
        out.push((
            node["id"].as_str().unwrap().to_owned(),
            node["k"].as_str().unwrap().to_owned(),
            node["p"].clone(),
        ));
        for child in node["c"].as_array().into_iter().flatten() {
            walk(child, out);
        }
    }
    let mut out = Vec::new();
    if !view.is_null() {
        walk(view, &mut out);
    }
    out
}

fn has(view: &Value, id: &str) -> bool {
    nodes(view).iter().any(|(node, _, _)| node == id)
}

#[test]
fn snapshot_gives_the_composer_dock_and_an_open_surface() {
    let view = replay(C0, |_, _| {}).view();
    assert_eq!(view["surface"], "s:1");
    assert_eq!(view["open"], true);
    assert_eq!(view["title"], "omp");
    assert_eq!(view["exited"], Value::Null);
    assert_eq!(view["error"], Value::Null);
    assert!(has(&view["dock"], "dock/composer/0/line/input"));
    assert_eq!(view["cards"], json!([]));
    assert!(view["layer"].is_null() || nodes(&view["layer"]).len() == 1);
}

#[test]
fn model_picker_arrives_in_the_layer() {
    let view = replay(C1, |_, _| {}).view();
    let picker = nodes(&view["layer"])
        .into_iter()
        .find(|(id, _, _)| id == "layer/0")
        .unwrap();
    assert_eq!(picker.1, "picker");
    assert!(!picker.2["items"].as_array().unwrap().is_empty());
}

#[test]
fn slash_opens_autocomplete_and_the_dock_follows_the_text() {
    let mut at_slash = None;
    let state = replay(C2, |i, view| {
        if i == 2 {
            at_slash = Some(view.clone());
        }
    });
    let slash = at_slash.unwrap();
    let complete = nodes(&slash["layer"])
        .into_iter()
        .find(|(id, _, _)| id == "dock/composer/0/^complete")
        .unwrap();
    assert_eq!(complete.1, "overlay");
    assert_eq!(complete.2["role"], "omp.autocomplete");
    let input = nodes(&slash["dock"])
        .into_iter()
        .find(|(id, _, _)| id == "dock/composer/0/line/input")
        .unwrap();
    assert_eq!(input.2["text"], "/");
    // The moved list items and the typed "/mo" of the last frame.
    let last = state.view();
    assert!(has(
        &last["layer"],
        "dock/composer/0/^complete/0/list/queue"
    ));
    let input = nodes(&last["dock"])
        .into_iter()
        .find(|(id, _, _)| id == "dock/composer/0/line/input")
        .unwrap();
    assert_eq!(input.2["text"], "/mo");
    assert_eq!(last["focus"], "dock/composer/0/line/input");
}

#[test]
fn ask_card_is_live_until_it_is_answered() {
    let mut asked = None;
    replay(C3, |_, view| {
        if has(
            &json!({"id": "x", "k": "col", "c": view["cards"]}),
            "main/6",
        ) {
            asked = Some(view.clone());
        }
    });
    let asked = asked.unwrap();
    let card = &asked["cards"]
        .as_array()
        .unwrap()
        .iter()
        .find(|c| c["id"] == "main/6")
        .unwrap()
        .clone();
    assert_eq!(card["p"]["role"], "omp.ask.card");
    assert!(asked["status"].as_str().unwrap().contains("blocked"));
    let answered = replay(C4, |_, _| {}).view();
    assert!(!has(
        &json!({"id": "x", "k": "col", "c": answered["cards"]}),
        "main/6"
    ));
    assert_eq!(answered["status"], "state=done:app=omp");
}

#[test]
fn merge_props_null_deletes_and_patches_picker_items() {
    let mut p = json!({"a": 1, "b": 2, "items": [{"id": "x", "n": 1}, {"id": "y", "n": 2}]});
    let patch = json!({
        "a": null, "c": 3,
        "itemsAdd": [{"id": "y", "n": 20}, {"id": "z", "n": 3}],
        "itemsDel": ["x"],
    });
    doc::merge_props(p.as_object_mut().unwrap(), patch.as_object().unwrap());
    assert_eq!(
        p,
        json!({"b": 2, "c": 3, "items": [{"id": "y", "n": 20}, {"id": "z", "n": 3}]})
    );
}

#[test]
fn doc_ops_follow_the_host() {
    let mut doc = Doc::new("s");
    let ops = json!([
        ["add", "a", "s", null, {"id": "a", "k": "text", "p": {"text": "héllo 😀"}}],
        ["add", "b", "s", "a", {"id": "b", "k": "col", "c": [{"id": "b1", "k": "text"}]}],
        // Rejected: duplicate id, text on a col, unknown parent; the rest apply.
        ["add", "a", "s", null, {"id": "a", "k": "text"}],
        ["text", "b", "set", "x"],
        ["add", "q", "nope", null, {"id": "q", "k": "text"}],
        // The emoji is two UTF-16 units: bytes or chars would split it wrongly.
        ["splice", "a", 6, 2, "!"],
        ["move", "b1", "s", "b"],
        ["focus", "b1"],
    ]);
    doc.apply_ops(&ops);
    assert_eq!(doc.children("s"), ["b1", "b", "a"]);
    assert_eq!(doc.wire("a").unwrap()["p"]["text"], "héllo !");
    assert!(!doc.contains("q"));
    assert_eq!(doc.focus.as_deref(), Some("b1"));
    doc.apply_ops(&json!([
        ["move", "b", "b", null],
        ["del", "b1"],
        ["del", "s"]
    ]));
    assert_eq!(doc.children("s"), ["b", "a"]);
    assert_eq!(doc.focus, None);
    assert!(doc.contains("s"));
}

#[test]
fn state_file_refuses_what_is_not_a_loopback_host() {
    let good = r#"{"port": 42849, "token": "c4f626e157a4db7dc8694fcd1d68dcfa", "pid": 1, "session": "/x"}"#;
    assert_eq!(
        parse_state(good),
        Ok((42849, "c4f626e157a4db7dc8694fcd1d68dcfa".to_owned()))
    );
    assert!(parse_state(r#"{"port": 1, "token": "t", "host": "127.0.0.1"}"#).is_ok());
    for bad in [
        "",
        "not json",
        r#"{"token": "t"}"#,
        r#"{"port": 0, "token": "t"}"#,
        r#"{"port": 70000, "token": "t"}"#,
        r#"{"port": "80", "token": "t"}"#,
        r#"{"port": 80}"#,
        r#"{"port": 80, "token": ""}"#,
        r#"{"port": 80, "token": "a b"}"#,
        r#"{"port": 80, "token": "a\nb"}"#,
        r#"{"port": 80, "token": "t", "host": "10.0.0.5"}"#,
        r#"{"port": 80, "token": "t", "host": 7}"#,
    ] {
        assert_eq!(parse_state(bad), Err("bad_state"), "{bad}");
    }
}

/// A host on this machine that answers `capture` after a good token, and
/// forwards the first line a client sends to `got`.
fn fake_host(
    capture: &'static str,
    token: &'static str,
) -> (u16, std::sync::mpsc::Receiver<Value>) {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    let (got, received) = std::sync::mpsc::channel();
    thread::spawn(move || {
        let (mut socket, _) = listener.accept().unwrap();
        let mut lines = BufReader::new(socket.try_clone().unwrap());
        let mut auth = String::new();
        lines.read_line(&mut auth).unwrap();
        let auth: Value = serde_json::from_str(&auth).unwrap();
        if auth != json!({"t": "auth", "token": token}) {
            return;
        }
        socket.write_all(capture.as_bytes()).unwrap();
        let mut event = String::new();
        if lines.read_line(&mut event).unwrap() > 0 {
            got.send(serde_json::from_str(&event).unwrap()).unwrap();
        }
    });
    (port, received)
}

fn core_with(state: &std::path::Path) -> transcript::Core {
    transcript::Core {
        identity: transcript::Identity::default(),
        session_id: "s".to_owned(),
        argv: Vec::new(),
        status: String::new(),
        session: "lab".to_owned(),
        run: None,
        host_state: Some(state.to_string_lossy().into_owned()),
        resolved: None,
    }
}

#[test]
fn link_reads_the_state_file_tunnels_authenticates_and_answers() {
    let dir = tempfile::tempdir().unwrap();
    let state = dir.path().join("it's state.json");
    let (port, got) = fake_host(C3, "tok-1");
    std::fs::write(
        &state,
        json!({"port": port, "token": "tok-1", "pid": 1}).to_string(),
    )
    .unwrap();
    // A host that forbids forwarding: the link goes over the relay command.
    let exec = Exec::local_forwarding(vec![("PATH".to_owned(), "/usr/bin:/bin".to_owned())], false);
    let core = core_with(&state);

    let link = open(&exec, &core, 40).unwrap();
    // Revisions continue above the floor, and the poll waits for the snapshot.
    let mut view: Value = serde_json::from_str(&link.poll(40, Duration::from_secs(5))).unwrap();
    let deadline = Instant::now() + Duration::from_secs(5);
    while view["cards"].as_array().unwrap().is_empty() && Instant::now() < deadline {
        let rev = view["rev"].as_u64().unwrap();
        view = serde_json::from_str(&link.poll(rev, Duration::from_secs(1))).unwrap();
    }
    assert!(view["rev"].as_u64().unwrap() > 40);
    assert_eq!(view["cards"][0]["id"], "main/6");

    // An event without a surface goes to the open one; junk is refused.
    assert!(!link.send("not json"));
    assert!(!link.send(r#"{"t":"ev"}"#));
    assert!(
        link.send(r#"{"t":"ev","ev":{"ev":"action","id":"main/6/actions/submit","act":"submit"}}"#)
    );
    assert_eq!(
        got.recv_timeout(Duration::from_secs(5)).unwrap(),
        json!({"t": "ev", "ev": {"ev": "action", "sf": "s:1", "id": "main/6/actions/submit", "act": "submit"}})
    );

    // The host ending the connection ends the link and wakes a waiting poll.
    let rev = view["rev"].as_u64().unwrap();
    let ended: Value = serde_json::from_str(&link.poll(rev + 100, Duration::from_secs(5))).unwrap();
    assert_eq!(ended["error"], "closed");
    assert!(link.dead());
    assert!(!link.send(r#"{"t":"in","data":"x"}"#));
    assert!(exec.relaying());
}

#[test]
fn link_refuses_a_missing_or_bad_state_file() {
    let dir = tempfile::tempdir().unwrap();
    let exec = Exec::local(vec![("PATH".to_owned(), "/usr/bin:/bin".to_owned())]);
    assert_eq!(
        open(&exec, &core_with(&dir.path().join("absent.json")), 0).err(),
        Some("state")
    );
    let bad = dir.path().join("bad.json");
    std::fs::write(&bad, r#"{"port": 80, "token": "t", "host": "10.1.1.1"}"#).unwrap();
    assert_eq!(open(&exec, &core_with(&bad), 0).err(), Some("bad_state"));
    let mut plain = core_with(&bad);
    plain.host_state = None;
    assert_eq!(open(&exec, &plain, 0).err(), Some("no_host"));
}

/// Against the live capture host of the omp-native work, when it runs.
#[test]
#[ignore = "needs the tspcap host on this machine"]
fn link_over_the_capture_host() {
    let exec = Exec::local(vec![("PATH".to_owned(), "/usr/bin:/bin".to_owned())]);
    let core = core_with(std::path::Path::new("/tmp/tspcap/state.json"));
    let link = open(&exec, &core, 0).unwrap();
    let view: Value = serde_json::from_str(&link.poll(0, Duration::from_secs(5))).unwrap();
    assert_eq!(view["surface"], "s:1");
    assert!(has(&view["dock"], "dock/composer/0/line/input"));
}

#[test]
fn notices_show_as_toasts_by_id() {
    let toast_ids = |view: &Value| -> Vec<String> {
        view["toasts"]
            .as_array()
            .unwrap()
            .iter()
            .map(|t| t["id"].as_str().unwrap().to_owned())
            .collect()
    };
    let mut before = None;
    let state = replay(C5, |i, view| {
        if i == 4 {
            before = Some(view.clone());
        }
    });
    assert!(toast_ids(&before.unwrap()).is_empty());
    let view = state.view();
    let toasts = view["toasts"].as_array().unwrap();
    assert_eq!(toast_ids(&view), ["main/7"]);
    assert_eq!(toasts[0]["p"]["role"], "omp.notice.warning");
    // Not an interactive card, and a snapshot with none has none.
    assert!(view["cards"].as_array().unwrap().is_empty());
    assert_eq!(replay(C0, |_, _| {}).view()["toasts"], json!([]));
}

#[test]
fn an_ask_that_replaces_the_composer_is_a_card() {
    let mut state = State::default();
    let ask = json!({"id": "dock/ask", "k": "col", "p": {"role": "omp.editor.ask"}, "c": [
        {"id": "dock/ask/body", "k": "list", "p": {"role": "omp.ask.options"}},
        {"id": "dock/ask/actions", "k": "row", "c": [{"id": "dock/ask/submit", "k": "button", "p": {"actions": {"click": "submit"}}}]}
    ]});
    let snap = json!({"t": "snap", "surfaces": [{"id": "s:1", "mode": "inline", "open": true, "doc": {"root": {"id": "s:1", "k": "col", "c": [
        {"id": "main", "k": "col"},
        {"id": "dock", "k": "col", "c": [{"id": "dock/wrap", "k": "col", "c": [ask]}, {"id": "dock/composer", "k": "col", "p": {"role": "omp.composer"}}]}
    ]}}}]});
    state.apply(&snap);
    let view = state.view();
    let ids: Vec<&str> = view["cards"]
        .as_array()
        .unwrap()
        .iter()
        .map(|c| c["id"].as_str().unwrap())
        .collect();
    assert_eq!(ids, ["dock/ask"]);
    assert!(has(&view["cards"][0], "dock/ask/submit"));
    // Main's live cards come first.
    state.apply(
        &json!({"t": "f", "sf": "s:1", "s": 1, "ops": [["add", "main/0", "main", null,
        {"id": "main/0", "k": "button", "p": {"actions": {"click": "x"}}}]]}),
    );
    let ids: Vec<String> = state.view()["cards"]
        .as_array()
        .unwrap()
        .iter()
        .map(|c| c["id"].as_str().unwrap().to_owned())
        .collect();
    assert_eq!(ids, ["main/0", "dock/ask"]);
}

/// A link over a socket pair whose host answers each prompt with `answer(id)`.
fn prompt_link(answer: fn(&str) -> Value) -> Link {
    let (client, mut host) = UnixStream::pair().unwrap();
    thread::spawn(move || {
        let mut lines = BufReader::new(host.try_clone().unwrap());
        let mut line = String::new();
        lines.read_line(&mut line).unwrap();
        loop {
            line.clear();
            if lines.read_line(&mut line).unwrap() == 0 {
                return;
            }
            let prompt: Value = serde_json::from_str(&line).unwrap();
            assert!(["prompt", "stop"].contains(&prompt["t"].as_str().unwrap()));
            let reply = answer(prompt["id"].as_str().unwrap());
            writeln!(host, "{reply}").unwrap();
        }
    });
    let read = client.try_clone().unwrap();
    let closer = client.try_clone().unwrap();
    Link::start(
        read,
        client,
        move || {
            let _ = closer.shutdown(std::net::Shutdown::Both);
        },
        "tok",
        0,
        Instance::of(&core_with(std::path::Path::new("/s.json"))),
    )
    .unwrap()
}

#[test]
fn a_prompt_is_answered_by_the_host_that_took_or_refused_it() {
    let took = prompt_link(|id| json!({"t": "prompt", "id": id, "ok": true}));
    assert_eq!(
        took.prompt("r1", "hello", &[], Duration::from_secs(5)),
        Prompted::Took
    );
    let refused =
        prompt_link(|id| json!({"t": "prompt", "id": id, "ok": false, "reason": "no_composer"}));
    assert_eq!(
        refused.prompt("r2", "hello", &[], Duration::from_secs(5)),
        Prompted::Refused("no_composer".to_owned())
    );
    // Another request's answer is not this prompt's.
    let other = prompt_link(|_| json!({"t": "prompt", "id": "else", "ok": true}));
    assert_eq!(
        other.prompt("r3", "hello", &[], Duration::from_millis(300)),
        Prompted::Unanswered
    );
    other.close();
    assert_eq!(
        other.prompt("r4", "hello", &[], Duration::from_secs(1)),
        Prompted::Unsent
    );
}

#[test]
fn a_stop_is_answered_like_a_prompt() {
    let link = prompt_link(|id| json!({"t": "stop", "id": id, "ok": true}));
    assert_eq!(link.stop("s1", Duration::from_secs(5)), Prompted::Took);
}

fn tile(id: &str, tone: &str) -> Value {
    json!({"id": id, "k": "col", "p": {"role": "omp.job.tile", "tone": tone},
        "c": [{"id": format!("{id}/c"), "k": "chart", "p": {"role": "omp.job.tile.chart", "kind": "bars", "series": [{"value": 1}, {"value": 3}]}}]})
}

fn surface_with(main: Value, dock: Value) -> State {
    let mut state = State::default();
    let message = json!({"t": "o", "sf": {"id": "s:1", "mode": "inline", "open": true, "doc": {"root": {"id": "s:1", "k": "col", "c": [
        {"id": "main", "k": "col", "c": main}, {"id": "dock", "k": "col", "c": dock}]}}}});
    assert!(state.apply(&message));
    state
}

#[test]
fn a_wait_cards_running_tiles_are_jobs_and_finished_ones_are_not() {
    let row = |id: &str, tiles: Vec<Value>| json!({"id": id, "k": "row", "p": {"role": "omp.job.tiles"}, "c": tiles});
    let state = surface_with(
        json!([
            row("main/a", vec![tile("main/a/1", "success")]),
            row(
                "main/b",
                vec![tile("main/b/1", "accent"), tile("main/b/2", "error")]
            )
        ]),
        json!([]),
    );
    let jobs = state.view()["jobs"].clone();
    let jobs = jobs.as_array().unwrap();
    assert_eq!(jobs.len(), 1);
    assert_eq!(jobs[0]["id"], "main/b");
    assert_eq!(
        nodes(&jobs[0])
            .iter()
            .filter(|(_, k, _)| k == "chart")
            .count(),
        2
    );
    assert!(state.view()["cards"].as_array().unwrap().is_empty());
}

#[test]
fn a_tile_runs_unless_its_tone_or_status_is_terminal() {
    let props = |v: Value| v.as_object().unwrap().clone();
    let role = "omp.job.tile";
    for running in [
        json!({"role": role, "tone": "warning"}),
        json!({"role": role}),
        json!({"role": role, "tone": "info", "status": "running"}),
    ] {
        assert!(running_tile("col", &props(running)));
    }
    for done in [
        json!({"role": role, "tone": "muted"}),
        json!({"role": role, "status": "cancelled"}),
        json!({"role": role, "tone": "accent", "status": "done"}),
    ] {
        assert!(!running_tile("col", &props(done)));
    }
}

#[test]
fn a_hud_hovercard_and_tray_job_cards_are_jobs_too() {
    let hover = json!({"k": "col", "p": {"role": "omp.jobs.hovercard"}, "c": [
        {"k": "row", "p": {"role": "omp.job.tiles"}, "c": [{"k": "col", "p": {"role": "omp.job.tile", "tone": "accent"},
            "c": [{"k": "chart", "p": {"kind": "spark", "series": [{"value": 2}]}}]}]}]});
    let pill = json!({"id": "dock/0", "k": "row", "p": {"role": "omp.hud", "hovercard": hover}});
    let jobs = surface_with(json!([]), json!([pill])).view()["jobs"].clone();
    assert_eq!(jobs.as_array().unwrap().len(), 1);
    assert_eq!(jobs[0]["c"][0]["c"][0]["p"]["kind"], "spark");

    let card = |id: &str, item: &str| json!({"id": id, "k": "col", "p": {"role": "omp.tray.card", "item": item, "status": "running"}});
    let tray = json!({"id": "dock/t", "k": "col", "p": {"role": "omp.tray"}, "c": [card("dock/t/a", "agent"), card("dock/t/j", "job")]});
    let jobs = surface_with(json!([]), json!([tray])).view()["jobs"].clone();
    let ids: Vec<_> = jobs
        .as_array()
        .unwrap()
        .iter()
        .map(|j| j["id"].as_str().unwrap())
        .collect();
    assert_eq!(ids, ["dock/t/j"]);
}
