#![allow(clippy::unwrap_used)]

use super::*;
use std::{
    io::Write as _,
    os::unix::fs::{PermissionsExt, symlink},
    path::{Path, PathBuf},
    process::{Command, Stdio},
};

const HELLO_SHA: &str = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824";

/// A fresh, empty `$HOME` for one test.
fn home(test: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!("herdline-attach-{test}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

fn root(home: &Path) -> PathBuf {
    home.join(".cache/herdline/attachments")
}

/// Run `script` as the host would, with `input` on its stdin.
fn host(home: &Path, script: &str, input: &[u8]) -> Output {
    let mut child = Command::new("/bin/sh")
        .arg("-c")
        .arg(script)
        .env("HOME", home)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    child.stdin.take().unwrap().write_all(input).unwrap();
    let out = child.wait_with_output().unwrap();
    Output {
        exit_status: out.status.code().and_then(|code| u32::try_from(code).ok()),
        tail: out.stdout,
    }
}

fn mode(path: &Path) -> u32 {
    std::fs::metadata(path).unwrap().permissions().mode() & 0o777
}

fn instance() -> Identity {
    Identity {
        pane_id: "w1:p1".into(),
        terminal_id: "term_1".into(),
        pid: Some(42),
        path: "/home/u/.omp/agent/sessions/x/a.jsonl".into(),
        ..Identity::default()
    }
}

fn attachment(kind: Kind, name: &str) -> Attachment {
    Attachment {
        kind,
        name: name.into(),
        path: format!("/home/u/.cache/herdline/attachments/AbC123xyz0/{name}"),
        size: 5,
        sha256: HELLO_SHA.into(),
        node: "n1".into(),
        session: "lab".into(),
        boot: "boot-1".into(),
        pane: "w1:p1".into(),
        instance: Some(instance()),
        at: None,
    }
}

fn bound(instance: Option<&Identity>) -> Bound<'_> {
    Bound {
        node: "n1",
        session: "lab",
        boot: "boot-1",
        pane: "w1:p1",
        instance,
    }
}

fn pasted(events: &[ClientPaneInputEvent]) -> Vec<&str> {
    events
        .iter()
        .map(|event| match event {
            ClientPaneInputEvent::Paste(text) => text.as_str(),
            other => panic!("not a paste: {other:?}"),
        })
        .collect()
}

#[test]
fn names_that_could_escape_quote_or_hide_are_refused() {
    for name in [
        "../x.png",
        "a/b.png",
        ".hidden.png",
        "a b.png",
        "x\".png",
        "",
        "é.png",
    ] {
        assert!(!valid_name(name, Kind::Image), "{name}");
        assert!(!valid_name(name, Kind::File), "{name}");
    }
    assert!(!valid_name(&"a".repeat(NAME_MAX + 1), Kind::File));
    assert!(valid_name(&"a".repeat(NAME_MAX), Kind::File));
}

#[test]
fn an_image_needs_an_extension_omp_reads_as_an_image() {
    for name in ["shot.png", "IMG_1.jpg", "a.jpeg", "b.gif", "c.webp"] {
        assert!(valid_name(name, Kind::Image), "{name}");
    }
    for name in ["photo.heic", "png", ".png", "x.PNG.txt", "notes"] {
        assert!(!valid_name(name, Kind::Image), "{name}");
    }
    assert!(valid_name("Makefile", Kind::File));
    assert!(valid_name("photo.heic", Kind::File));
}

#[test]
fn only_absolute_plain_paths_are_pasted() {
    assert!(valid_path("/home/u/.cache/herdline/attachments/AbC/x.png"));
    for path in [
        "home/u/x",
        "/home/../etc/x",
        "/a/./b",
        "//a",
        "/a//b",
        "/a/",
        "/a b",
        "/a'b",
        "/a\nb",
    ] {
        assert!(!valid_path(path), "{path:?}");
    }
}

#[test]
fn attachments_go_only_to_the_target_they_were_staged_for() {
    let it = instance();
    let image = attachment(Kind::Image, "shot.png");
    assert_eq!(
        admit(std::slice::from_ref(&image), bound(Some(&it))),
        Ok(())
    );
    assert_eq!(admit(&[], bound(None)), Ok(()));
    assert_eq!(
        admit(std::slice::from_ref(&image), bound(None)),
        Err(SendRefusal::AttachmentNeedsAgent)
    );
    let other = Identity {
        pid: Some(43),
        ..instance()
    };
    assert_eq!(
        admit(std::slice::from_ref(&image), bound(Some(&other))),
        Err(SendRefusal::AttachmentTarget)
    );
    let changes: [fn(&mut Attachment); 6] = [
        |a| a.node = "n2".into(),
        |a| a.session = "other".into(),
        |a| a.boot = "boot-2".into(),
        |a| a.pane = "w1:p2".into(),
        |a| a.path = "/home/u/x/../shot.png".into(),
        |a| a.path = "/home/u/.cache/herdline/attachments/AbC123xyz0/other.png".into(),
    ];
    for change in changes {
        let mut moved = image.clone();
        change(&mut moved);
        assert_eq!(
            admit(&[moved.clone()], bound(Some(&it))),
            Err(SendRefusal::AttachmentTarget),
            "{moved:?}"
        );
    }
}

#[test]
fn each_image_is_its_own_paste_ahead_of_the_text_and_files_are_mentioned() {
    let image = attachment(Kind::Image, "shot.png");
    let file = attachment(Kind::File, "notes.txt");
    let events = pastes("look at this", &[file.clone(), image.clone()]);
    assert_eq!(
        pasted(&events),
        [
            image.path.as_str(),
            &format!("look at this @\"{}\"", file.path),
        ]
    );
    assert_eq!(
        pasted(&pastes("", std::slice::from_ref(&image))),
        [image.path.as_str()]
    );
    assert_eq!(
        pasted(&pastes("", std::slice::from_ref(&file))),
        [format!("@\"{}\"", file.path).as_str()]
    );
    assert_eq!(pasted(&pastes("hi", &[])), ["hi"]);
}

#[test]
fn an_upload_lands_in_a_private_directory_and_reports_what_it_wrote() {
    let home = home("upload");
    let output = host(&home, &begin_script("shot.png", IMAGE_LIMIT), b"hello");
    assert_eq!(output.exit_status, Some(0));
    let part = parse_part(&output);
    let dir = part.dir.clone().unwrap();
    assert_eq!(part.written, Some((5, HELLO_SHA.to_owned())));
    assert!(Path::new(&dir).starts_with(root(&home)));
    assert_eq!(mode(&root(&home)), 0o700);
    assert_eq!(mode(Path::new(&dir)), 0o700);
    assert_eq!(mode(&Path::new(&dir).join("shot.png.part")), 0o600);
    assert_eq!(
        verdict(IMAGE_LIMIT, 5, HELLO_SHA, &(5, HELLO_SHA.to_owned())),
        Ok(())
    );

    let committed = host(&home, &commit_script(&dir, "shot.png", 5), b"");
    assert_eq!(committed.exit_status, Some(0));
    let text = String::from_utf8(committed.tail).unwrap();
    let path = text.trim().strip_prefix("@@staged ").unwrap();
    assert!(staged_in(path, &dir, "shot.png"));
    assert_eq!(std::fs::read(path).unwrap(), b"hello");
    assert!(!Path::new(&dir).join("shot.png.part").exists());
}

#[test]
fn a_symlinked_staging_root_is_refused_and_nothing_is_written_through_it() {
    let home = home("symlink");
    let elsewhere = home.join("elsewhere");
    std::fs::create_dir_all(&elsewhere).unwrap();
    std::fs::create_dir_all(home.join(".cache/herdline")).unwrap();
    symlink(&elsewhere, root(&home)).unwrap();
    let output = host(&home, &begin_script("shot.png", IMAGE_LIMIT), b"hello");
    assert_eq!(refusal(output.exit_status), Refusal::StagingUnsafe);
    assert_eq!(parse_part(&output).dir, None);
    assert_eq!(std::fs::read_dir(&elsewhere).unwrap().count(), 0);
}

#[test]
fn an_upload_past_its_limit_or_unlike_what_the_phone_sent_is_not_kept() {
    let home = home("limit");
    let output = host(&home, &begin_script("notes.txt", 4), b"hello");
    let part = parse_part(&output);
    // The host stops reading one byte past the limit.
    let written = part.written.unwrap();
    assert_eq!(written.0, 5);
    assert_eq!(
        verdict(
            FILE_LIMIT,
            5,
            HELLO_SHA,
            &(FILE_LIMIT + 1, HELLO_SHA.into())
        ),
        Err(Refusal::TooLarge)
    );
    assert_eq!(
        verdict(IMAGE_LIMIT, IMAGE_LIMIT + 1, HELLO_SHA, &written),
        Err(Refusal::TooLarge)
    );
    assert_eq!(
        verdict(FILE_LIMIT, 4, HELLO_SHA, &written),
        Err(Refusal::Mismatch)
    );
    assert_eq!(
        verdict(FILE_LIMIT, 5, &"0".repeat(64), &written),
        Err(Refusal::Mismatch)
    );
    assert_eq!(
        verdict(FILE_LIMIT, 5, "HELLO", &written),
        Err(Refusal::Mismatch)
    );

    // A size the host does not hold removes the upload.
    let dir = part.dir.unwrap();
    let committed = host(&home, &commit_script(&dir, "notes.txt", 4), b"");
    assert_eq!(refusal(committed.exit_status), Refusal::Mismatch);
    assert!(!Path::new(&dir).exists());
}

#[test]
fn commit_and_discard_touch_nothing_outside_one_staging_directory() {
    let home = home("outside");
    let victim = home.join("victim");
    std::fs::create_dir_all(&victim).unwrap();
    std::fs::write(victim.join("keep.png.part"), b"hello").unwrap();
    let root = root(&home);
    std::fs::create_dir_all(&root).unwrap();
    let escapes = [
        victim.display().to_string(),
        format!("{}/../../../victim", root.display()),
        root.display().to_string(),
        format!("{}/a/b", root.display()),
    ];
    for dir in &escapes {
        let committed = host(&home, &commit_script(dir, "keep.png", 5), b"");
        assert_eq!(
            refusal(committed.exit_status),
            Refusal::StagingUnsafe,
            "{dir}"
        );
        let discarded = host(&home, &discard_script(dir), b"");
        assert_eq!(
            refusal(discarded.exit_status),
            Refusal::StagingUnsafe,
            "{dir}"
        );
    }
    assert!(victim.join("keep.png.part").exists());
    assert!(root.exists());
}

#[test]
fn a_cancelled_upload_is_removed() {
    let home = home("cancel");
    // Stdin closed early: what the host holds is less than was meant.
    let output = host(&home, &begin_script("notes.txt", FILE_LIMIT), b"hel");
    let dir = parse_part(&output).dir.unwrap();
    assert!(Path::new(&dir).exists());
    let discarded = host(&home, &discard_script(&dir), b"");
    assert_eq!(discarded.exit_status, Some(0));
    assert!(!Path::new(&dir).exists());
    assert!(root(&home).exists());
}

#[test]
fn a_reply_that_names_an_unsafe_directory_is_not_believed() {
    let output = |text: &str| Output {
        exit_status: Some(0),
        tail: text.as_bytes().to_vec(),
    };
    assert_eq!(parse_part(&output("@@dir relative/x\n")).dir, None);
    assert_eq!(parse_part(&output("@@dir /a/../b\n")).dir, None);
    assert_eq!(
        parse_part(&output(&format!("@@part 5 {}\n", "G".repeat(64)))).written,
        None
    );
    assert_eq!(parse_part(&output("@@part five x\n")).written, None);
}

/// The directories in `home`'s staging root.
fn staged(home: &Path) -> Vec<PathBuf> {
    std::fs::read_dir(root(home))
        .map(|dirs| dirs.map(|dir| dir.unwrap().path()).collect())
        .unwrap_or_default()
}

fn age(path: &Path, minutes: u64) {
    let when = std::time::SystemTime::now() - Duration::from_secs(minutes * 60);
    std::fs::File::open(path)
        .unwrap()
        .set_modified(when)
        .unwrap();
}

#[test]
fn a_connect_sweeps_old_attachments_and_lost_uploads_only() {
    let home = home("sweep");
    // Nothing staged yet: nothing is made.
    assert_eq!(host(&home, &sweep_script(), b"").exit_status, Some(0));
    assert!(!root(&home).exists());
    let root = root(&home);
    let (old, lost, fresh) = (root.join("old"), root.join("lost"), root.join("fresh"));
    for dir in [&old, &lost, &fresh] {
        std::fs::create_dir_all(dir).unwrap();
    }
    std::fs::set_permissions(&root, std::fs::Permissions::from_mode(0o700)).unwrap();
    std::fs::write(old.join("shot.png"), b"x").unwrap();
    std::fs::write(lost.join("notes.txt.part"), b"x").unwrap();
    std::fs::write(fresh.join("notes.txt"), b"x").unwrap();
    age(&old, 8 * 24 * 60);
    age(&lost.join("notes.txt.part"), 61);
    assert_eq!(host(&home, &sweep_script(), b"").exit_status, Some(0));
    assert_eq!(staged(&home), [fresh]);
}

#[test]
fn a_links_uploads_end_with_it_and_no_other_links_do() {
    let home = home("link");
    let env = vec![
        ("HOME".to_owned(), home.display().to_string()),
        ("PATH".to_owned(), "/usr/bin:/bin".to_owned()),
    ];
    let (gone, stays) = (Exec::local(env.clone()), Exec::local(env));
    let begin = || Begin {
        node: "n".into(),
        session: "s".into(),
        boot: "b".into(),
        pane: "w1:p1".into(),
        instance: None,
        name: "notes.txt".into(),
        kind: Kind::File,
        size: None,
    };
    let open = |exec: &Exec| -> i64 {
        let reply: serde_json::Value =
            serde_json::from_str(&start(exec.clone(), begin()).unwrap()).unwrap();
        reply["upload"].as_i64().unwrap()
    };
    let (on_gone, on_stays) = (open(&gone), open(&stays));
    write(on_gone, b"hel".to_vec()).unwrap();
    cancel_link(&gone);
    assert!(!uploads().contains_key(&on_gone));
    assert!(uploads().contains_key(&on_stays));
    let settled = |count: usize| {
        let deadline = std::time::Instant::now() + Duration::from_secs(10);
        while staged(&home).len() != count && std::time::Instant::now() < deadline {
            thread::sleep(Duration::from_millis(20));
        }
        staged(&home).len()
    };
    // The gone link's directory is removed; the other upload's stays open.
    assert_eq!(settled(1), 1);
    cancel(on_stays);
    assert_eq!(settled(0), 0);
}

fn image_at(name: &str, at: Option<usize>) -> Attachment {
    Attachment {
        at,
        ..attachment(Kind::Image, name)
    }
}

#[test]
fn an_image_is_pasted_where_it_sits_in_the_text() {
    let one = image_at("one.png", Some(6));
    let two = image_at("two.png", Some(6));
    let end = image_at("end.png", Some(11));
    let file = attachment(Kind::File, "notes.txt");
    let events = pastes(
        "hello world",
        &[end.clone(), one.clone(), two.clone(), file.clone()],
    );
    assert_eq!(
        pasted(&events),
        [
            "hello ",
            one.path.as_str(),
            two.path.as_str(),
            "world",
            end.path.as_str(),
            &format!("@\"{}\"", file.path),
        ]
    );
}

#[test]
fn an_image_without_a_position_keeps_going_first() {
    let first = image_at("a.png", None);
    let later = image_at("b.png", Some(3));
    let events = pastes("abcdef", &[later.clone(), first.clone()]);
    assert_eq!(
        pasted(&events),
        [first.path.as_str(), "abc", later.path.as_str(), "def"]
    );
}

#[test]
fn a_position_counts_utf16_units_and_never_splits_a_character() {
    // "a😀b": the emoji is two UTF-16 units, four bytes.
    let after = image_at("a.png", Some(3));
    let inside = image_at("b.png", Some(2));
    let past = image_at("c.png", Some(99));
    let text = "a😀b";
    let all = [after, inside, past];
    let points = image_points(text, &all);
    let offsets: Vec<_> = points.iter().map(|(o, a)| (*o, a.name.as_str())).collect();
    assert_eq!(offsets, [(1, "b.png"), (5, "a.png"), (6, "c.png")]);
    let events = pastes(text, &all);
    assert_eq!(
        pasted(&events),
        [
            "a",
            all[1].path.as_str(),
            "😀",
            all[0].path.as_str(),
            "b",
            all[2].path.as_str()
        ]
    );
}
