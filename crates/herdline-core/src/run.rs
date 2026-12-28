//! One command from Chat, run on the host in a terminal of its own over the
//! bridge's SSH session, so it can ask back (`sudo`, `[Y/n]`) without a tab in
//! the backend. A thread per run owns the socket's read side and the
//! libghostty terminal its output is written to (`!Send`), and publishes that
//! terminal as text with its colours (SGR); the phone waits on it with [`poll`]. A run ends
//! with its command, with [`stop`], or with the link.

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests;

use crate::{
    Error, Result,
    ssh::Exec,
    util::{lock, sh},
};
use herdr_client::shell_quote;
use libghostty_vt::{
    Terminal,
    fmt::{Format, Formatter, FormatterOptions},
    terminal::Options,
};
use serde::{Deserialize, Serialize};
use std::{
    collections::HashMap,
    io::{ErrorKind, Read, Write},
    net::Shutdown,
    os::unix::net::UnixStream,
    sync::{
        Arc, Condvar, LazyLock, Mutex, PoisonError,
        atomic::{AtomicI64, Ordering},
    },
    thread,
    time::{Duration, Instant},
};

const ROWS: u16 = 24;
const SCROLLBACK: usize = 2000;
/// The most text one answer carries: the end of the output.
const TEXT_LIMIT: usize = 64 * 1024;
/// How often a busy command's output is read out of the terminal.
const PUBLISH: Duration = Duration::from_millis(50);

static RUNS: LazyLock<Mutex<HashMap<i64, Arc<Run>>>> = LazyLock::new(Mutex::default);
static NEXT_ID: AtomicI64 = AtomicI64::new(1);

/// A command as Kotlin asks for it.
#[derive(Debug, Deserialize)]
struct Request {
    command: String,
    #[serde(default)]
    cwd: Option<String>,
    cols: u16,
}

#[derive(Debug, Clone, Default, Serialize)]
struct Shown {
    rev: u64,
    text: String,
    /// The cursor stands after text on its line, as at a prompt.
    mid_line: bool,
    ended: bool,
    /// The command's exit status; `None` once ended means it was cut off.
    exit: Option<u32>,
}

#[derive(Debug)]
struct Run {
    socket: UnixStream,
    shown: Mutex<Shown>,
    changed: Condvar,
}

/// The host command line: the user's own shell, set up as in a terminal, runs
/// `command` in `cwd`. Pagers would wait for keys the phone has no place for.
fn host_command(command: &str, cwd: Option<&str>) -> String {
    let enter = cwd.map_or_else(String::new, |cwd| {
        format!("cd -- {} || exit\n", shell_quote(cwd))
    });
    sh(&format!(
        "{enter}export PAGER=cat GIT_PAGER=cat SYSTEMD_PAGER=cat\nexec \"${{SHELL:-/bin/sh}}\" -lic {}",
        shell_quote(command)
    ))
}

/// Start the command `request` names and answer its run ID. Blocks until the
/// host opened a channel for it.
pub(crate) fn start(exec: &Exec, request: &str) -> Result<i64> {
    let request: Request = serde_json::from_str(request)?;
    if request.cols == 0 {
        return Err(Error::InvalidRequest("run columns"));
    }
    let command = host_command(&request.command, request.cwd.as_deref());
    let (socket, exit) = exec.terminal(command, request.cols, ROWS)?;
    let reader = socket.try_clone()?;
    let run = Arc::new(Run {
        socket,
        shown: Mutex::default(),
        changed: Condvar::new(),
    });
    let theirs = run.clone();
    thread::Builder::new()
        .name("herdline-run".into())
        .spawn(move || {
            if let Err(error) = theirs.follow(reader, request.cols) {
                tracing::info!(%error, "run output ended");
            }
            let _ = theirs.socket.shutdown(Shutdown::Both);
            let status = *lock(&exit);
            theirs.publish(|shown| {
                shown.ended = true;
                shown.exit = status;
            });
        })?;
    let id = NEXT_ID.fetch_add(1, Ordering::Relaxed);
    lock(&RUNS).insert(id, run);
    Ok(id)
}

impl Run {
    fn publish(&self, change: impl FnOnce(&mut Shown)) {
        let mut shown = lock(&self.shown);
        change(&mut shown);
        shown.rev += 1;
        self.changed.notify_all();
    }

    fn follow(&self, mut socket: UnixStream, cols: u16) -> Result<()> {
        let mut terminal = Terminal::new(Options {
            cols,
            rows: ROWS,
            max_scrollback: SCROLLBACK,
        })?;
        let mut buffer = [0u8; 8192];
        let mut dirty = false;
        let mut published = Instant::now();
        loop {
            // Idle, it sleeps until there is output; with some unread, only until it is due.
            socket.set_read_timeout(dirty.then_some(PUBLISH))?;
            let ended = match socket.read(&mut buffer) {
                Ok(0) => true,
                Ok(n) => {
                    terminal.vt_write(&buffer[..n]);
                    dirty = true;
                    false
                }
                Err(error)
                    if matches!(
                        error.kind(),
                        ErrorKind::WouldBlock | ErrorKind::TimedOut | ErrorKind::Interrupted
                    ) =>
                {
                    false
                }
                Err(error) => return Err(error.into()),
            };
            if dirty && (ended || published.elapsed() >= PUBLISH) {
                let text = text_of(&terminal)?;
                let mid_line = terminal.cursor_x()? > 0;
                self.publish(|shown| {
                    shown.text = text;
                    shown.mid_line = mid_line;
                });
                dirty = false;
                published = Instant::now();
            }
            if ended {
                return Ok(());
            }
        }
    }
}

/// The end of what `terminal` holds, history included: lines whose only escape
/// sequences are the terminal's own, whatever the command printed.
fn text_of(terminal: &Terminal<'static, 'static>) -> Result<String> {
    let options = FormatterOptions::new()
        .with_format(Format::Vt)
        .with_unwrap(true)
        .with_trim(true);
    let bytes = Formatter::new(terminal, options)?.format_alloc(None)?;
    let text = String::from_utf8_lossy(&bytes);
    let text = text.trim_end();
    if text.len() <= TEXT_LIMIT {
        return Ok(text.to_owned());
    }
    let mut from = text.len() - TEXT_LIMIT;
    while !text.is_char_boundary(from) {
        from += 1;
    }
    let tail = &text[from..];
    Ok(tail
        .split_once('\n')
        .map_or(tail, |(_, whole)| whole)
        .to_owned())
}

fn run(id: i64) -> Result<Arc<Run>> {
    lock(&RUNS)
        .get(&id)
        .cloned()
        .ok_or(Error::InvalidRequest("run"))
}

/// The run's output as JSON once it changed after revision `since`, or after
/// `wait`. Blocks.
pub fn poll(id: i64, since: u64, wait: Duration) -> Result<String> {
    let run = run(id)?;
    let (shown, _) = run
        .changed
        .wait_timeout_while(lock(&run.shown), wait, |shown| {
            shown.rev <= since && !shown.ended
        })
        .unwrap_or_else(PoisonError::into_inner);
    Ok(serde_json::to_string(&*shown)?)
}

/// Types `text` into the run's terminal. Blocks while the host is slower than
/// the phone.
pub fn input(id: i64, text: &str) -> Result<()> {
    Ok((&run(id)?.socket).write_all(text.as_bytes())?)
}

/// Ends the run's command by closing its terminal; its output stays readable.
pub fn stop(id: i64) {
    if let Ok(run) = run(id) {
        let _ = run.socket.shutdown(Shutdown::Both);
    }
}

/// [`stop`], and forget the run.
pub fn close(id: i64) {
    stop(id);
    lock(&RUNS).remove(&id);
}
