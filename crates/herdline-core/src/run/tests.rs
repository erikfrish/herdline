use super::*;
use serde_json::{Value, json};

fn begin(command: &str, cwd: Option<&str>) -> i64 {
    let exec = Exec::local(vec![
        ("PATH".to_owned(), "/usr/bin:/bin".to_owned()),
        ("SHELL".to_owned(), "/bin/sh".to_owned()),
    ]);
    start(
        &exec,
        &json!({"command": command, "cwd": cwd, "cols": 40}).to_string(),
    )
    .unwrap()
}

/// Polls until `done`, as the phone does.
fn wait(id: i64, done: impl Fn(&Value) -> bool) -> Value {
    let deadline = Instant::now() + Duration::from_secs(10);
    let mut since = 0;
    loop {
        let shown: Value =
            serde_json::from_str(&poll(id, since, Duration::from_millis(500)).unwrap()).unwrap();
        if done(&shown) {
            return shown;
        }
        assert!(Instant::now() < deadline, "{shown}");
        since = shown["rev"].as_u64().unwrap();
    }
}

#[test]
fn a_command_asks_takes_the_answer_and_reports_its_status() {
    let id = begin(
        "printf 'Password: '; read -r x; echo \"got $x in $PWD\"; exit 3",
        Some("/usr"),
    );
    let asked = wait(id, |s| {
        s["text"].as_str().unwrap().ends_with("Password:") && s["mid_line"] == true
    });
    assert_eq!(asked["ended"], false);
    input(id, "it's\n").unwrap();
    let ended = wait(id, |s| s["ended"] == true);
    assert!(
        ended["text"].as_str().unwrap().contains("got it's in /usr"),
        "{ended}"
    );
    assert_eq!(ended["exit"], 3);
    close(id);
    assert!(poll(id, 0, Duration::ZERO).is_err());
}

#[test]
fn history_past_the_screen_is_kept_and_long_lines_come_back_whole() {
    let long = "x".repeat(100);
    let id = begin(
        &format!("seq 1 300 | sed 's/$/\\r/'; printf '{long}'"),
        None,
    );
    let ended = wait(id, |s| s["ended"] == true);
    let lines: Vec<&str> = ended["text"].as_str().unwrap().lines().collect();
    assert_eq!(lines.first(), Some(&"1"));
    assert_eq!(lines.last(), Some(&long.as_str()));
    close(id);
}

#[test]
fn colours_are_kept() {
    let id = begin("printf '\\033[31mred\\033[0m plain'", None);
    let ended = wait(id, |s| s["ended"] == true);
    assert!(
        ended["text"]
            .as_str()
            .unwrap()
            .contains("\u{1b}[38;5;1mred\u{1b}[0m plain"),
        "{ended}"
    );
    close(id);
}

#[test]
fn a_stopped_run_ends_without_a_status() {
    let id = begin("cat; sleep 5", None);
    stop(id);
    let ended = wait(id, |s| s["ended"] == true);
    assert_eq!(ended["exit"], Value::Null);
    close(id);
}
