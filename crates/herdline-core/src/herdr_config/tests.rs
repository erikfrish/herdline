use super::*;
use std::{fs, os::unix::fs::PermissionsExt, path::Path, process::Command};

fn scrollbars(config: &str) -> Option<bool> {
    let doc: DocumentMut = config.parse().unwrap();
    doc.get("ui")?.get(KEY)?.as_bool()
}

#[test]
fn a_missing_config_gets_the_scrollbar_turned_off() {
    let config = patched("").unwrap();
    assert_eq!(scrollbars(&config), Some(false));
    assert!(config.starts_with("[ui]\n# Set by Herdline"), "{config}");
}

#[test]
fn an_existing_ui_table_keeps_its_keys_and_comments() {
    let original = "onboarding = false\n\n[ui]\n# mine\ntab_bar_position = \"top\"\n\n[ui.toast]\ndelivery = \"terminal\"\n";
    let config = patched(original).unwrap();
    assert_eq!(scrollbars(&config), Some(false));
    assert!(
        config.contains("# mine\ntab_bar_position = \"top\"\n"),
        "{config}"
    );
    assert!(
        config.contains("[ui.toast]\ndelivery = \"terminal\""),
        "{config}"
    );
    assert!(config.starts_with("onboarding = false\n"), "{config}");
}

#[test]
fn a_config_that_already_decides_is_left_alone() {
    assert_eq!(patched("[ui]\npane_scrollbars = true\n"), None);
    assert_eq!(patched("[ui]\npane_scrollbars = false\n"), None);
    assert_eq!(patched("ui.pane_scrollbars = true\n"), None);
    assert_eq!(patched("ui = { pane_scrollbars = true }\n"), None);
}

#[test]
fn a_ui_subtable_alone_gains_an_explicit_ui_table() {
    let config = patched("[ui.toast]\ndelivery = \"terminal\"\n").unwrap();
    assert_eq!(scrollbars(&config), Some(false));
    assert!(config.contains("[ui]\n"), "{config}");
}

#[test]
fn dotted_and_inline_ui_tables_are_extended_in_place() {
    let dotted = patched("ui.hide_tab_bar_when_single_tab = true\n").unwrap();
    assert_eq!(scrollbars(&dotted), Some(false));
    let inline = patched("ui = { hide_tab_bar_when_single_tab = true }\n").unwrap();
    assert_eq!(scrollbars(&inline), Some(false));
}

#[test]
fn a_config_this_cannot_edit_is_left_alone() {
    assert_eq!(patched("ui = 1\n"), None);
    assert_eq!(patched("[ui\n"), None);
}

fn executable(path: &Path, body: &str) {
    fs::write(path, format!("#!/bin/sh\n{body}\n")).unwrap();
    fs::set_permissions(path, fs::Permissions::from_mode(0o755)).unwrap();
}

/// Run `script` in a scratch home with `bin` ahead of the system tools.
fn sh(script: &str, home: &Path, bin: &Path, env: &[(&str, &Path)]) -> (Option<i32>, String) {
    sh_in(script, b"", home, bin, env)
}

/// [`sh`] with `input` on stdin.
fn sh_in(
    script: &str,
    input: &[u8],
    home: &Path,
    bin: &Path,
    env: &[(&str, &Path)],
) -> (Option<i32>, String) {
    use std::io::Write;
    let mut command = Command::new("/bin/sh");
    command
        .args(["-c", script])
        .env_clear()
        .env("HOME", home)
        .env("PATH", format!("{}:/usr/bin:/bin", bin.display()))
        .stdin(std::process::Stdio::piped())
        .stdout(std::process::Stdio::piped());
    for (key, value) in env {
        command.env(key, value);
    }
    let mut child = command.spawn().unwrap();
    child.stdin.take().unwrap().write_all(input).unwrap();
    let output = child.wait_with_output().unwrap();
    (
        output.status.code(),
        String::from_utf8_lossy(&output.stdout).into_owned(),
    )
}

#[test]
fn the_read_script_finds_the_config_where_herdr_does() {
    let dir = tempfile::tempdir().unwrap();
    let bin = dir.path().join("bin");
    fs::create_dir(&bin).unwrap();
    let home = dir.path().join("home");
    fs::create_dir_all(home.join(".config/herdr")).unwrap();
    fs::write(home.join(".config/herdr/config.toml"), "home = 1\n").unwrap();
    let xdg = dir.path().join("xdg");
    fs::create_dir_all(xdg.join("herdr")).unwrap();
    fs::write(xdg.join("herdr/config.toml"), "xdg = 1\n").unwrap();
    let explicit = dir.path().join("explicit.toml");
    fs::write(&explicit, "explicit = 1\n").unwrap();

    let script = read_script();
    assert_eq!(
        sh(&script, &home, &bin, &[]),
        (Some(0), "home = 1\n".into())
    );
    assert_eq!(
        sh(&script, &home, &bin, &[("XDG_CONFIG_HOME", &xdg)]),
        (Some(0), "xdg = 1\n".into())
    );
    assert_eq!(
        sh(
            &script,
            &home,
            &bin,
            &[("XDG_CONFIG_HOME", &xdg), ("HERDR_CONFIG_PATH", &explicit)]
        ),
        (Some(0), "explicit = 1\n".into())
    );
    let empty = dir.path().join("empty");
    fs::create_dir(&empty).unwrap();
    assert_eq!(sh(&script, &empty, &bin, &[]), (Some(0), String::new()));
}

#[test]
fn the_sum_is_the_one_the_hosts_cksum_prints() {
    for data in [
        &b""[..],
        b"a",
        b"[ui]\npane_scrollbars = false\n",
        &[0xffu8; 300],
    ] {
        let mut child = Command::new("cksum")
            .stdin(std::process::Stdio::piped())
            .stdout(std::process::Stdio::piped())
            .spawn()
            .unwrap();
        std::io::Write::write_all(&mut child.stdin.take().unwrap(), data).unwrap();
        let output = child.wait_with_output().unwrap();
        assert_eq!(
            String::from_utf8(output.stdout).unwrap().trim(),
            cksum(data)
        );
    }
}

#[test]
fn the_write_script_writes_through_a_symlink_then_reloads_the_session() {
    let dir = tempfile::tempdir().unwrap();
    let bin = dir.path().join("bin");
    fs::create_dir(&bin).unwrap();
    executable(&bin.join("herdr"), r#"echo "herdr $*""#);
    let home = dir.path().join("home");
    fs::create_dir_all(home.join(".config/herdr")).unwrap();
    let target = dir.path().join("dotfiles.toml");
    fs::write(&target, "old\n").unwrap();
    fs::set_permissions(&target, fs::Permissions::from_mode(0o600)).unwrap();
    std::os::unix::fs::symlink(&target, home.join(".config/herdr/config.toml")).unwrap();
    let config = "[ui]\nname = 'it''s $HOME `x`'\npane_scrollbars = false\n";

    let script = write_script(&cksum(b"old\n"), "work's");
    let (status, output) = sh_in(&script, config.as_bytes(), &home, &bin, &[]);

    assert_eq!(status, Some(0), "{output}");
    assert_eq!(output, "herdr --session work's server reload-config\n");
    assert_eq!(fs::read_to_string(&target).unwrap(), config);
    assert_eq!(
        fs::metadata(&target).unwrap().permissions().mode() & 0o777,
        0o600
    );
    assert!(
        fs::symlink_metadata(home.join(".config/herdr/config.toml"))
            .unwrap()
            .file_type()
            .is_symlink()
    );
    // The first change keeps the old file; nothing else is left beside it.
    let backup = dir.path().join("dotfiles.toml.herdline-backup");
    assert_eq!(fs::read_to_string(&backup).unwrap(), "old\n");
    let mut names: Vec<_> = fs::read_dir(dir.path())
        .unwrap()
        .map(|entry| entry.unwrap().file_name().into_string().unwrap())
        .collect();
    names.sort();
    assert_eq!(
        names,
        [
            "bin",
            "dotfiles.toml",
            "dotfiles.toml.herdline-backup",
            "home"
        ]
    );
}

#[test]
fn the_write_script_creates_a_missing_config() {
    let dir = tempfile::tempdir().unwrap();
    let bin = dir.path().join("bin");
    fs::create_dir(&bin).unwrap();
    executable(&bin.join("herdr"), "exit 0");

    let script = write_script(&cksum(b""), "default");
    let (status, _) = sh_in(&script, b"[ui]\n", dir.path(), &bin, &[]);

    assert_eq!(status, Some(0));
    assert_eq!(
        fs::read_to_string(dir.path().join(".config/herdr/config.toml")).unwrap(),
        "[ui]\n"
    );
}

#[test]
fn a_config_edited_after_the_read_is_never_overwritten() {
    let dir = tempfile::tempdir().unwrap();
    let bin = dir.path().join("bin");
    fs::create_dir(&bin).unwrap();
    let reloaded = dir.path().join("reloaded");
    executable(
        &bin.join("herdr"),
        &format!("touch '{}'", reloaded.display()),
    );
    let config = dir.path().join(".config/herdr/config.toml");
    fs::create_dir_all(config.parent().unwrap()).unwrap();
    fs::write(&config, "edited = 1\n").unwrap();

    let script = write_script(&cksum(b"read = 1\n"), "default");
    let (status, _) = sh_in(
        &script,
        b"[ui]\npane_scrollbars = false\n",
        dir.path(),
        &bin,
        &[],
    );

    assert_eq!(status, Some(CHANGED_MEANWHILE as i32));
    assert_eq!(fs::read_to_string(&config).unwrap(), "edited = 1\n");
    assert!(!reloaded.exists());
}

#[test]
fn a_write_that_cannot_finish_leaves_the_old_config_whole() {
    // A folder nothing can be created in stands for a full disk: the new
    // text never lands, and the config is neither cut nor reloaded.
    let dir = tempfile::tempdir().unwrap();
    let bin = dir.path().join("bin");
    fs::create_dir(&bin).unwrap();
    let reloaded = dir.path().join("reloaded");
    executable(
        &bin.join("herdr"),
        &format!("touch '{}'", reloaded.display()),
    );
    let folder = dir.path().join(".config/herdr");
    fs::create_dir_all(&folder).unwrap();
    let config = folder.join("config.toml");
    fs::write(&config, "old = 1\n").unwrap();
    fs::set_permissions(&folder, fs::Permissions::from_mode(0o500)).unwrap();

    let script = write_script(&cksum(b"old = 1\n"), "default");
    let (status, _) = sh_in(&script, b"new = 1\n", dir.path(), &bin, &[]);
    fs::set_permissions(&folder, fs::Permissions::from_mode(0o700)).unwrap();

    assert_eq!(status, Some(1));
    assert_eq!(fs::read_to_string(&config).unwrap(), "old = 1\n");
    assert!(!reloaded.exists());
}

/// A scratch home with a fake `herdr` that records its reload, and the
/// config at `home/.config/herdr/config.toml` holding `original`.
struct Host {
    dir: tempfile::TempDir,
}

impl Host {
    fn new(original: Option<&str>) -> Self {
        let dir = tempfile::tempdir().unwrap();
        let bin = dir.path().join("bin");
        fs::create_dir(&bin).unwrap();
        let reloaded = dir.path().join("reloaded");
        executable(
            &bin.join("herdr"),
            &format!("echo \"$*\" >> '{}'", reloaded.display()),
        );
        let config = dir.path().join(".config/herdr/config.toml");
        fs::create_dir_all(config.parent().unwrap()).unwrap();
        if let Some(original) = original {
            fs::write(config, original).unwrap();
        }
        Self { dir }
    }
    fn config(&self) -> std::path::PathBuf {
        self.dir.path().join(".config/herdr/config.toml")
    }
    fn reloads(&self) -> String {
        fs::read_to_string(self.dir.path().join("reloaded")).unwrap_or_default()
    }
    fn run(&self, script: &str, input: &[u8]) -> (Option<i32>, String) {
        sh_in(
            script,
            input,
            self.dir.path(),
            &self.dir.path().join("bin"),
            &[],
        )
    }
    /// What a connect does: read, patch, write. Returns the sums around it.
    fn connect(&self) -> (String, String) {
        let (status, config) = self.run(&read_script(), b"");
        assert_eq!(status, Some(0));
        let before = cksum(config.as_bytes());
        let patched = patched(&config).unwrap();
        let (status, _) = self.run(&write_script(&before, "work"), patched.as_bytes());
        assert_eq!(status, Some(0));
        (before, cksum(patched.as_bytes()))
    }
}

#[test]
fn a_write_is_reported_with_the_keys_it_set_and_an_id_per_change() {
    let notice = Notice::Changed {
        keys: KEYS.to_vec(),
        before: "1 2".into(),
        after: "3 4".into(),
    };
    let json: serde_json::Value = serde_json::from_str(&notice.to_json()).unwrap();
    assert_eq!(json["type"], "herdr_config");
    assert_eq!(json["change"], "changed");
    assert_eq!(json["keys"], serde_json::json!(["ui.pane_scrollbars"]));
    assert_eq!(json["id"], "changed:3 4");
    assert_eq!(
        (json["before"].as_str(), json["after"].as_str()),
        (Some("1 2"), Some("3 4"))
    );
}

#[test]
fn undo_restores_the_config_reloads_herdr_and_is_not_redone_next_connect() {
    let original = "# mine\nonboarding = false\n";
    let host = Host::new(Some(original));
    let (before, after) = host.connect();
    assert_ne!(fs::read_to_string(host.config()).unwrap(), original);

    let (status, _) = host.run(&undo_script(&before, &after, "work"), b"");

    assert_eq!(status, Some(0));
    assert_eq!(fs::read_to_string(host.config()).unwrap(), original);
    assert_eq!(
        host.reloads(),
        "--session work server reload-config\n".repeat(2)
    );
    assert!(
        !host
            .dir
            .path()
            .join(".config/herdr/config.toml.herdline-backup")
            .exists()
    );
    // The next connect reads the config but is told not to write it.
    let (status, config) = host.run(&read_script(), b"");
    assert_eq!((status, config.as_str()), (Some(DECLINED as i32), original));
}

#[test]
fn undo_removes_a_config_herdline_created() {
    let host = Host::new(None);
    let (before, after) = host.connect();
    let (status, _) = host.run(&undo_script(&before, &after, "work"), b"");
    assert_eq!(status, Some(0));
    assert!(!host.config().exists());
}

#[test]
fn undo_is_refused_once_the_user_edited_the_config_and_names_the_backup_it_keeps() {
    let host = Host::new(Some("a = 1\n"));
    let (before, after) = host.connect();
    let edited = format!("{}b = 2\n", fs::read_to_string(host.config()).unwrap());
    fs::write(host.config(), &edited).unwrap();

    let (status, printed) = host.run(&undo_script(&before, &after, "work"), b"");

    assert_eq!(status, Some(CHANGED_MEANWHILE as i32));
    assert_eq!(fs::read_to_string(host.config()).unwrap(), edited);
    assert_eq!(host.reloads().lines().count(), 1, "only the write reloaded");
    // The user's file from before the write is theirs: kept, and said where.
    let backup = host
        .dir
        .path()
        .join(".config/herdr/config.toml.herdline-backup");
    assert_eq!(fs::read_to_string(&backup).unwrap(), "a = 1\n");
    assert_eq!(printed, format!("{}\n", backup.display()));
}

#[test]
fn an_undo_result_carries_the_backup_a_refusal_kept() {
    let json = |undo: Undo| serde_json::from_str::<serde_json::Value>(&undo.to_json()).unwrap();
    let refused = json(Undo::ChangedSince {
        backup: Some("/h/config.toml.herdline-backup".into()),
    });
    assert_eq!(refused["result"], "changed_since");
    assert_eq!(refused["backup"], "/h/config.toml.herdline-backup");
    let restored = json(Undo::Restored);
    assert_eq!(restored["result"], "restored");
    assert!(restored["backup"].is_null());
}

#[test]
fn the_lines_asked_for_are_settled_once_the_user_added_them() {
    let host = Host::new(Some("[ui]\ntab_bar_position = \"top\"\n"));
    let exec = Exec::local(vec![
        ("HOME".into(), host.dir.path().display().to_string()),
        ("PATH".into(), "/usr/bin:/bin".into()),
    ]);
    // Still lacking the setting: the watch gives up quietly, nothing reported.
    let mut told = Vec::new();
    watch(&exec, Duration::ZERO, 2, |notice| told.push(notice));
    assert!(told.is_empty());
    let Some(Notice::Needed { lines, .. }) = ensure(&exec, "work", true).unwrap() else {
        panic!("lines to add");
    };
    fs::write(
        host.config(),
        format!("[ui]\n{lines}\ntab_bar_position = \"top\"\n"),
    )
    .unwrap();
    watch(&exec, Duration::ZERO, 2, |notice| told.push(notice));
    assert_eq!(told, [Notice::Settled]);
    // The next connect tells the same, so a request still showing goes too.
    assert_eq!(ensure(&exec, "work", true).unwrap(), Some(Notice::Settled));
}

#[test]
fn undo_is_refused_when_the_backup_is_not_from_before_the_write() {
    let host = Host::new(Some("a = 1\n"));
    let (before, after) = host.connect();
    let backup = host
        .dir
        .path()
        .join(".config/herdr/config.toml.herdline-backup");
    fs::write(&backup, "older = 1\n").unwrap();
    let written = fs::read_to_string(host.config()).unwrap();

    let (status, _) = host.run(&undo_script(&before, &after, "work"), b"");

    assert_eq!(status, Some(NO_BACKUP as i32));
    assert_eq!(fs::read_to_string(host.config()).unwrap(), written);
}

#[test]
fn left_alone_a_config_gets_the_lines_to_add_instead() {
    let needed = |config: &str| needed(config, "sum".into());
    assert_eq!(
        needed(""),
        Some(Notice::Needed {
            section: None,
            lines: "[ui]\npane_scrollbars = false".into(),
            config: "sum".into()
        })
    );
    // The lines must parse into the config the user has, giving the setting.
    for (config, section) in [
        ("", None),
        ("[ui]\ntab_bar_position = \"top\"\n", Some("ui")),
        ("[ui.toast]\ndelivery = \"terminal\"\n", None),
        ("ui.hide_tab_bar_when_single_tab = true\n", None),
    ] {
        let Some(Notice::Needed {
            section: got,
            lines,
            ..
        }) = needed(config)
        else {
            panic!("{config}");
        };
        assert_eq!(got, section, "{config}");
        let added = if section.is_some() {
            config.replace("[ui]\n", &format!("[ui]\n{lines}\n"))
        } else {
            format!("{lines}\n{config}")
        };
        assert_eq!(scrollbars(&added), Some(false), "{added}");
    }
    assert_eq!(needed("[ui]\npane_scrollbars = true\n"), None);
    assert_eq!(needed("[ui\n"), None);
}
