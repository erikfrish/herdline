//! The envelope every row-paging store reader shares: one Python script on
//! the host reads the agent's own store and answers one JSON reply, which
//! this module turns into a [`Response`]. A reader supplies only its
//! script, the refusals it names and how one row becomes an [`Entry`].

use super::{BackendSource, Entry, Identity, Read, Response};
use crate::transcript::Stop;
use crate::util::sh;
use crate::{Error, Result, ssh::Exec};
use herdr_client::shell_quote;
use serde_json::{Value, json};
use std::time::Duration;

/// The most one page's reply may carry.
pub(super) const PAGE_ROOM: usize = 2 * 1024 * 1024;
const TIMEOUT: Duration = Duration::from_secs(60);
/// The most a watch read answers: one path, quoted.
const WATCH_ROOM: usize = 16 * 1024;

pub(super) trait HostReader {
    /// The here-document delimiter that wraps [`Self::PYTHON`].
    const TAG: &'static str;
    /// The host script: the shared prelude and the reader's own.
    const PYTHON: &'static str;
    /// The `format` refusals the script may name; anything else is a bad reply.
    const FORMATS: &'static [&'static str] = &[];

    /// What the script is asked for beyond where to start.
    fn options(read: Read) -> Value {
        cursor(read)
    }

    /// The script's own refusal in `reply`, checked after "changed".
    fn refuse(reply: &Value) -> Result<()> {
        if let Some(format) = reply["format"].as_str() {
            return Err(Error::Transcript(Stop::UnsupportedFormat(
                Self::FORMATS
                    .iter()
                    .copied()
                    .find(|known| *known == format)
                    .ok_or(Error::BadReply)?,
            )));
        }
        if reply.get("error").is_some() {
            return Err(Error::NoTranscript);
        }
        Ok(())
    }

    /// The entry that marks where the loaded history stops, shown only on
    /// the page that reaches its start and when the script says so.
    fn boundary() -> Option<Entry> {
        None
    }

    fn entry(row: &Value) -> Option<Entry>;
}

/// `{"mode", "cursor"}` for a byte-offset-free row cursor.
pub(super) fn cursor(read: Read) -> Value {
    let (mode, cursor) = match read {
        Read::Tail => ("tail", 0),
        Read::After { offset } => ("after", offset),
        Read::Before { offset } => ("before", offset),
    };
    json!({"mode":mode,"cursor":cursor})
}

/// The command that runs `python` on the host with the expected identity,
/// the options and the pane report script as its three arguments.
pub(super) fn script(
    tag: &str,
    python: &str,
    source: BackendSource<'_>,
    pane: &str,
    expect: &Identity,
    options: &Value,
) -> String {
    // The reader compares the identity it reads from the pane report, which
    // carries no process start; a herdr-core report was already checked for
    // that start in this very command, before the reader runs.
    let expect = Identity {
        start: None,
        ..expect.clone()
    };
    format!(
        "python3 - {} {} {} <<'{tag}'\n{python}\n{tag}",
        shell_quote(&serde_json::to_string(&expect).unwrap_or_default()),
        shell_quote(&options.to_string()),
        shell_quote(&super::report_script(source, pane)),
    )
}

/// Run `script` on the host; a failed run is no transcript.
pub(super) fn run(exec: &Exec, script: &str, timeout: Duration, room: usize) -> Result<Vec<u8>> {
    let output = exec.run(sh(script), timeout, room)?;
    if output.exit_status != Some(0) {
        return Err(Error::NoTranscript);
    }
    Ok(output.tail)
}

/// One reply of `R`'s script.
pub(super) fn query<R: HostReader>(
    exec: &Exec,
    source: BackendSource<'_>,
    pane: &str,
    expect: &Identity,
    options: &Value,
    room: usize,
) -> Result<Value> {
    let script = script(R::TAG, R::PYTHON, source, pane, expect, options);
    let bytes = run(exec, &script, TIMEOUT, room)?;
    serde_json::from_slice(&bytes).map_err(Error::from)
}

pub(super) fn page<R: HostReader>(
    exec: &Exec,
    source: BackendSource<'_>,
    pane: &str,
    expect: &Identity,
    read: Read,
    reset: bool,
) -> Result<Response> {
    let reply = query::<R>(exec, source, pane, expect, &R::options(read), PAGE_ROOM)?;
    response::<R>(&reply, expect, reset)
}

/// Where a read of `R` comes from, for [`crate::watch`]: see [`watch_with`].
pub(super) fn watch<R: HostReader>(
    exec: &Exec,
    source: BackendSource<'_>,
    pane: &str,
    expect: &Identity,
) -> Result<Vec<u8>> {
    watch_with(exec, R::TAG, R::PYTHON, source, pane, expect)
}

/// The file a read of `expect` comes from, or ending in `/` the folder
/// whose every file it reads, as `python` answers a watch read
/// (`{"watch":true}`) after the same identity check and store lookup as a
/// page, reading nothing of the history. Another instance in the pane, a
/// session not written yet or a refused store is no transcript: the phone
/// asks again later and polls meanwhile.
pub(super) fn watch_with(
    exec: &Exec,
    tag: &str,
    python: &str,
    source: BackendSource<'_>,
    pane: &str,
    expect: &Identity,
) -> Result<Vec<u8>> {
    let script = script(tag, python, source, pane, expect, &json!({"watch": true}));
    watched(&run(exec, &script, TIMEOUT, WATCH_ROOM)?)
}

/// The path in a watch read's answer: its first line, `{"watch": path}`.
pub(super) fn watched(bytes: &[u8]) -> Result<Vec<u8>> {
    let head = bytes
        .split(|&byte| byte == b'\n')
        .next()
        .unwrap_or_default();
    let reply: Value = serde_json::from_slice(head).map_err(|_| Error::NoTranscript)?;
    match reply["watch"].as_str() {
        Some(path) if path.starts_with('/') => Ok(path.as_bytes().to_vec()),
        _ => Err(Error::NoTranscript),
    }
}

/// The host's answer as a page, or the typed reason there is none.
pub(super) fn response<R: HostReader>(
    reply: &Value,
    expect: &Identity,
    reset: bool,
) -> Result<Response> {
    if reply["changed"] == true {
        return Err(Error::NoTranscript);
    }
    R::refuse(reply)?;
    let rows = reply["rows"].as_array().ok_or(Error::BadReply)?;
    let start = reply["start"].as_u64().ok_or(Error::BadReply)?;
    let has_older = reply["has_older"].as_bool().ok_or(Error::BadReply)?;
    let mut entries = Vec::with_capacity(rows.len() + 1);
    if reply["boundary"] == true
        && !has_older
        && let Some(boundary) = R::boundary()
    {
        entries.push(boundary);
    }
    entries.extend(rows.iter().filter_map(R::entry));
    Ok(Response {
        identity: expect.clone(),
        status: reply["status"].as_str().unwrap_or("unknown").to_owned(),
        reset: reset || reply["reset"] == true,
        size: reply["size"].as_u64().ok_or(Error::BadReply)?,
        start,
        end: reply["end"].as_u64().ok_or(Error::BadReply)?,
        has_older,
        entries,
        todos: None,
        context: None,
    })
}

/// What the watch of `expect` follows on a fake host: `home`'s shell, with
/// the fake `herdr` in `bin` and these other variables, as the phone asks
/// for it ([`super::watch_path`]).
#[cfg(test)]
pub(super) fn watch_on(
    home: &std::path::Path,
    bin: &std::path::Path,
    env: &[(String, String)],
    expect: &Identity,
) -> Result<Option<crate::watch::Target>> {
    let mut vars = vec![
        ("HOME".to_owned(), home.display().to_string()),
        (
            "PATH".to_owned(),
            format!("{}:/usr/bin:/bin", bin.display()),
        ),
    ];
    vars.extend(env.iter().cloned());
    let exec = Exec::local(vars);
    super::watch_path(&exec, BackendSource::Herdr("lab"), &expect.pane_id, expect)
}

/// [`watch_on`]'s answer for a file there: it, as the host resolves it.
#[cfg(test)]
pub(super) fn watched_file(path: &std::path::Path) -> Option<crate::watch::Target> {
    let real = std::fs::canonicalize(path).unwrap_or_else(|_| path.to_owned());
    Some(crate::watch::Target::File(
        real.into_os_string().into_encoded_bytes(),
    ))
}

#[cfg(test)]
mod tests {
    #[test]
    fn a_core_identitys_process_start_never_reaches_the_reader_that_compares_reports() {
        // The pane report a reader parses has no `start`; the core report's
        // start is already proved in the same command.
        let expect = super::Identity {
            start: Some(77),
            ..super::Identity::default()
        };
        let script = super::script(
            "TAG",
            "pass",
            super::BackendSource::Herdr("lab"),
            "w1:p1",
            &expect,
            &serde_json::json!({}),
        );
        // The embedded resolvers name a `start` of their own; the identity's value is no part of it.
        assert!(!script.contains("\"start\":77") && !script.contains("\"start\": 77"));
    }

    #[test]
    fn the_prelude_reads_reports_as_large_as_rust_allows() {
        assert!(
            include_str!("host_prelude.py")
                .contains(&format!("len(raw)>{}", super::super::HEADER_ROOM))
        );
    }
}
