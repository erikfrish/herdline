/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
//! SSH without an `ssh` executable, which Android does not have. An
//! in-process client (russh) walks a route of hops: it connects to the first,
//! opens a `direct-tcpip` channel through each jump host to the next, checks
//! every host key against the one the user approved, authenticates each hop,
//! and runs Herdr's remote bridge on the last. The bridge channel is pumped
//! through a Unix socket pair so herdr-client's blocking worker reads it like
//! the bridge it spawns on the desktop. The async runtime is confined to this
//! one thread and owns only the SSH sessions. [`Exec`] runs short commands
//! on the bridge's own SSH session while it is up; [`run`] walks the same
//! route afresh to run one command and collect what it prints.

mod auth;
mod prompt;

use crate::{Error, Result};
pub use auth::Credential;
use herdr_client::{Stream, answer_remote_bridge, remote_bridge_command};
pub use prompt::{AuthPrompt, PromptSlot, Prompter, Question, Reply};
use russh::{
    ChannelMsg, Disconnect,
    client::{self, Handle},
    keys::{HashAlg, PublicKey, PublicKeyOrCertificate},
};
use std::{
    os::unix::net::UnixStream,
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
        mpsc,
    },
    thread,
    time::Duration,
};

/// Connecting and authenticating every hop together may take this long.
const SETUP_TIMEOUT: Duration = Duration::from_secs(30);
const POLL: Duration = Duration::from_millis(100);
/// Uploads that hold a channel at once. OpenSSH allows 10 sessions per
/// connection (`MaxSessions`); with the bridge's own channel and the
/// commands', a 10-file batch opened together would pass it and have channels
/// refused.
const UPLOADS_AT_ONCE: usize = 4;
/// Commands that run at once, each on its own channel, so a slow one (a
/// transcript read) never holds Stop's key or a dialog answer behind it.
/// The bridge, the uploads and these stay inside `MaxSessions` with room for
/// a relay.
const COMMANDS_AT_ONCE: usize = 3;

/// One SSH server on the way to Herdr: a jump host, or the host itself.
#[derive(Debug)]
pub struct Hop {
    pub host: String,
    pub port: u16,
    pub user: String,
    pub credential: Credential,
    /// The host key fingerprint the user trusted, if any.
    pub pinned: Option<String>,
}

impl Hop {
    /// How the trust prompt and the known-hosts list name this server.
    pub fn address(&self) -> String {
        format!("{}:{}", self.host, self.port)
    }
}

/// Jump hosts in order, then the host that runs Herdr.
#[derive(Debug)]
pub struct Route {
    pub hops: Vec<Hop>,
    pub session: String,
    /// SSH keepalive; `None` disables it.
    pub keepalive: Option<Duration>,
}

/// Runs commands on the last host over the open bridge's SSH session, so
/// each one costs a channel, not a new sign-in. It stops working, with
/// [`Error::SshClosed`], once the bridge ends.
#[derive(Debug, Clone)]
pub struct Exec {
    jobs: tokio::sync::mpsc::Sender<Job>,
    /// Set once the host refused TCP forwarding: later [`Exec::connect`]s
    /// go straight to the relay command.
    relay_only: Arc<AtomicBool>,
}

/// How a streamed connection reaches its port on the last host.
#[derive(Debug)]
enum Forward {
    /// A `direct-tcpip` channel to `127.0.0.1:<port>`.
    Direct(u16),
    /// A `direct-streamlocal` channel to this Unix socket path on the host.
    Socket(String),
    /// This command on an exec channel, its stdin and stdout the stream.
    Relay(String),
    /// This command in a terminal of its own, the stream its screen and keys.
    Terminal {
        command: String,
        cols: u16,
        rows: u16,
        exit: ExitSlot,
    },
}

/// Where a [`Exec::terminal`] command's exit status is put before its stream
/// ends; still `None` then when the host reported none.
pub type ExitSlot = Arc<Mutex<Option<u32>>>;

/// Whether `error` is the host refusing to open a forwarding channel, as
/// `DisableForwarding` does.
fn forwarding_refused(error: &Error) -> bool {
    matches!(error, Error::Ssh(russh::Error::ChannelOpenFailure(_)))
}

/// How [`Exec::connect_socket`] reached the socket.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SocketRoute {
    Streamlocal,
    Relay,
}

#[derive(Debug)]
struct Job {
    command: String,
    timeout: Duration,
    limit: usize,
    /// The command's stdin, for an [`Upload`]; `None` gives it none.
    input: Option<tokio::sync::mpsc::Receiver<Vec<u8>>>,
    /// A TCP connection to `127.0.0.1:<port>` on the last host, pumped to
    /// this socket; the reply is `Ok` once the host accepted it.
    forward: Option<(Forward, UnixStream)>,
    reply: tokio::sync::oneshot::Sender<Result<Output>>,
}

/// Chunks an upload holds before [`Writer::write`] blocks.
const UPLOAD_QUEUE: usize = 4;

impl Exec {
    /// Whether `other` runs its commands over this same link.
    pub fn same_link(&self, other: &Exec) -> bool {
        self.jobs.same_channel(&other.jobs)
    }

    /// Blocks for at most `timeout` after the channel opens, plus the wait
    /// for a free command slot: call it from a background thread, never from
    /// async code. A command still running at `timeout` is stopped on the host.
    pub fn run(&self, command: String, timeout: Duration, limit: usize) -> Result<Output> {
        let (reply, outcome) = tokio::sync::oneshot::channel();
        self.jobs
            .blocking_send(Job {
                command,
                timeout,
                limit,
                input: None,
                forward: None,
                reply,
            })
            .map_err(|_| Error::SshClosed)?;
        outcome.blocking_recv().map_err(|_| Error::SshClosed)?
    }

    /// [`Exec::run`] with `input` fed to the command's stdin, which closes
    /// after it. A request too big for one argument (Linux caps each at
    /// 128 KiB) goes this way. The command must read all of stdin before it
    /// can end, or the write fails with the command. Blocks like `run`.
    pub fn run_stdin(
        &self,
        command: String,
        input: Vec<u8>,
        timeout: Duration,
        limit: usize,
    ) -> Result<Output> {
        let upload = self.upload(command, timeout, limit)?;
        {
            let writer = upload.writer().ok_or(Error::SshClosed)?;
            writer.write(input)?;
        }
        upload.finish()
    }

    /// A TCP connection from the last host to `127.0.0.1:port`, as a
    /// blocking stream: a forwarded channel, or, once the host has refused
    /// forwarding, [`Exec::relay`]. It runs beside other commands and ends
    /// when either side closes. Blocks until the host answered: call it
    /// from a background thread.
    pub fn connect(&self, port: u16) -> Result<UnixStream> {
        if !self.relay_only.load(Ordering::Acquire) {
            match self.tunnel(port) {
                Err(error) if forwarding_refused(&error) => {
                    tracing::info!(%error, "host refuses forwarding; relaying over exec");
                    self.relay_only.store(true, Ordering::Release);
                }
                other => return other,
            }
        }
        self.relay(port)
    }

    /// [`Exec::connect`] over a `direct-tcpip` channel only. Fails if the
    /// host refuses to forward.
    pub fn tunnel(&self, port: u16) -> Result<UnixStream> {
        self.stream(Forward::Direct(port))
    }

    /// [`Exec::connect`] through a relay command on an exec channel, for
    /// hosts that forbid forwarding. Needs `python3` on the host.
    pub fn relay(&self, port: u16) -> Result<UnixStream> {
        let command = format!(
            "python3 -c {} {port}",
            herdr_client::shell_quote(crate::host_assets::SSH_RELAY)
        );
        self.stream(Forward::Relay(command))
    }

    /// `command` on its own exec channel, its stdin and stdout this blocking
    /// stream, for a host command that lives as long as the caller needs it
    /// (Chat's file watch). It takes none of the command slots: a caller holds
    /// at most one such channel per connection. Ends when either side closes.
    pub fn command_stream(&self, command: String) -> Result<UnixStream> {
        self.stream(Forward::Relay(command))
    }

    /// `command` in a terminal of `cols` by `rows` on its own channel, as a
    /// blocking stream of its output and keys. Like [`Exec::command_stream`]
    /// it takes no command slot. Closing the stream closes the terminal, which
    /// hangs the command up.
    pub fn terminal(
        &self,
        command: String,
        cols: u16,
        rows: u16,
    ) -> Result<(UnixStream, ExitSlot)> {
        let exit = ExitSlot::default();
        let stream = self.stream(Forward::Terminal {
            command,
            cols,
            rows,
            exit: exit.clone(),
        })?;
        Ok((stream, exit))
    }

    /// A connection from the last host to the Unix socket at `path`, as a
    /// blocking stream: a `direct-streamlocal` channel, or, where the host
    /// refuses that (`AllowStreamLocalForwarding no`), a `python3` relay on
    /// an exec channel. The answer says which one carried it. Blocks until the
    /// host answered: call it from a background thread.
    pub fn connect_socket(&self, path: &str) -> Result<(UnixStream, SocketRoute)> {
        match self.stream(Forward::Socket(path.to_owned())) {
            Ok(stream) => return Ok((stream, SocketRoute::Streamlocal)),
            Err(error @ (Error::SshClosed | Error::Cancelled)) => return Err(error),
            // Refused outright, or an SSH server that does not know the channel at all.
            Err(error) => {
                tracing::info!(%error, "host refuses stream-local forwarding; relaying over exec");
            }
        }
        let command = format!(
            "python3 -c {} {}",
            herdr_client::shell_quote(crate::host_assets::SSH_RELAY_UNIX),
            herdr_client::shell_quote(path)
        );
        Ok((self.stream(Forward::Relay(command))?, SocketRoute::Relay))
    }

    fn stream(&self, how: Forward) -> Result<UnixStream> {
        let (ours, theirs) = UnixStream::pair()?;
        let (reply, outcome) = tokio::sync::oneshot::channel();
        self.jobs
            .blocking_send(Job {
                command: String::new(),
                timeout: Duration::ZERO,
                limit: 0,
                input: None,
                forward: Some((how, theirs)),
                reply,
            })
            .map_err(|_| Error::SshClosed)?;
        outcome.blocking_recv().map_err(|_| Error::SshClosed)??;
        Ok(ours)
    }

    /// Start `command` with its stdin open for [`Writer::write`]. It runs
    /// beside other commands, which never wait for it. It ends, closing
    /// stdin, once the upload is finished or dropped, or once `idle` passes
    /// with no chunk taken by the phone or the host; then its output is
    /// collected for at most `idle`, keeping the last `limit` bytes.
    pub fn upload(&self, command: String, idle: Duration, limit: usize) -> Result<Upload> {
        let (reply, outcome) = tokio::sync::oneshot::channel();
        let (input, chunks) = tokio::sync::mpsc::channel(UPLOAD_QUEUE);
        self.jobs
            .blocking_send(Job {
                command,
                timeout: idle,
                limit,
                input: Some(chunks),
                forward: None,
                reply,
            })
            .map_err(|_| Error::SshClosed)?;
        Ok(Upload {
            input: Some(input),
            outcome,
        })
    }
}

#[cfg(test)]
impl Exec {
    /// Runs each command on this machine with `/bin/sh -c` in exactly `env`,
    /// so a test can drive the host scripts through the callers that use them.
    /// The tail is stdout only, cut to `limit` like the bridge's.
    pub(crate) fn local(env: Vec<(String, String)>) -> Self {
        Self::local_forwarding(env, true)
    }

    /// [`Exec::local`], where `forwarding: false` refuses `direct-tcpip`
    /// the way a host with `DisableForwarding` does.
    pub(crate) fn local_forwarding(env: Vec<(String, String)>, forwarding: bool) -> Self {
        let (jobs, mut queue) = tokio::sync::mpsc::channel::<Job>(4);
        thread::spawn(move || {
            while let Some(mut job) = queue.blocking_recv() {
                if let Some((how, socket)) = job.forward {
                    let _ = job.reply.send(match how {
                        Forward::Direct(_) | Forward::Socket(_) if !forwarding => {
                            Err(Error::Ssh(russh::Error::ChannelOpenFailure(
                                russh::ChannelOpenFailure::AdministrativelyProhibited,
                            )))
                        }
                        how => local_stream(how, socket, &env),
                    });
                    continue;
                }
                let mut command = std::process::Command::new("/bin/sh");
                command
                    .arg("-c")
                    .arg(&job.command)
                    .env_clear()
                    .envs(env.iter().cloned())
                    .stdout(std::process::Stdio::piped())
                    .stderr(std::process::Stdio::piped())
                    .stdin(if job.input.is_some() {
                        std::process::Stdio::piped()
                    } else {
                        std::process::Stdio::null()
                    });
                let output = command
                    .spawn()
                    .and_then(|mut child| {
                        let feeder = job.input.take().zip(child.stdin.take()).map(
                            |(mut chunks, mut stdin)| {
                                thread::spawn(move || {
                                    while let Some(chunk) = chunks.blocking_recv() {
                                        if std::io::Write::write_all(&mut stdin, &chunk).is_err() {
                                            break;
                                        }
                                    }
                                })
                            },
                        );
                        let output = child.wait_with_output();
                        if let Some(feeder) = feeder {
                            let _ = feeder.join();
                        }
                        output
                    })
                    .map_err(Error::Io)
                    .map(|output| {
                        let mut tail = output.stdout;
                        let tail = tail.split_off(tail.len().saturating_sub(job.limit));
                        Output {
                            exit_status: output
                                .status
                                .code()
                                .and_then(|code| u32::try_from(code).ok()),
                            tail,
                        }
                    });
                let _ = job.reply.send(output);
            }
        });
        Self {
            jobs,
            relay_only: Arc::default(),
        }
    }

    #[cfg(test)]
    pub(crate) fn relaying(&self) -> bool {
        self.relay_only.load(Ordering::Acquire)
    }
}

/// What [`Exec::local`] does for a stream: connect to this machine's port
/// (direct), or run the relay command with `env`, and pump both ways.
#[cfg(test)]
fn local_stream(how: Forward, socket: UnixStream, env: &[(String, String)]) -> Result<Output> {
    let done = Output {
        exit_status: None,
        tail: Vec::new(),
    };
    let (mut from_socket, mut from_remote, mut to_remote);
    let to_socket = socket.try_clone()?;
    match how {
        Forward::Direct(port) => {
            let tcp = std::net::TcpStream::connect(("127.0.0.1", port))?;
            from_remote = Box::new(tcp.try_clone()?) as Box<dyn std::io::Read + Send>;
            to_remote = Box::new(tcp) as Box<dyn std::io::Write + Send>;
        }
        Forward::Socket(path) => {
            let unix = UnixStream::connect(path)?;
            from_remote = Box::new(unix.try_clone()?) as Box<dyn std::io::Read + Send>;
            to_remote = Box::new(unix) as Box<dyn std::io::Write + Send>;
        }
        Forward::Relay(command) => {
            let mut child = std::process::Command::new("/bin/sh")
                .arg("-c")
                .arg(command)
                .env_clear()
                .envs(env.iter().cloned())
                .stdin(std::process::Stdio::piped())
                .stdout(std::process::Stdio::piped())
                .spawn()?;
            from_remote = Box::new(child.stdout.take().ok_or(Error::SshClosed)?);
            to_remote = Box::new(child.stdin.take().ok_or(Error::SshClosed)?);
            thread::spawn(move || {
                let _ = child.wait();
            });
        }
        // Pipes in place of the terminal, in a session of its own as on a host: an
        // interactive shell would otherwise take over the terminal the tests run in.
        Forward::Terminal { command, exit, .. } => {
            let mut child = std::process::Command::new("setsid")
                .args(["-w", "/bin/sh", "-c"])
                .arg(command)
                .env_clear()
                .envs(env.iter().cloned())
                .stdin(std::process::Stdio::piped())
                .stdout(std::process::Stdio::piped())
                .stderr(std::process::Stdio::null())
                .spawn()?;
            let mut output = child.stdout.take().ok_or(Error::SshClosed)?;
            // Boxed, so `copy` does not splice: that holds the pipe locked, and the shell cannot exit.
            let mut keys: Box<dyn std::io::Write + Send> =
                Box::new(child.stdin.take().ok_or(Error::SshClosed)?);
            let mut typed = socket;
            let mut screen = to_socket;
            thread::spawn(move || {
                let _ = std::io::copy(&mut output, &mut screen);
                let status = child.wait().ok().and_then(|status| status.code());
                *crate::util::lock(&exit) = status.and_then(|code| u32::try_from(code).ok());
                let _ = screen.shutdown(std::net::Shutdown::Both);
            });
            thread::spawn(move || {
                let _ = std::io::copy(&mut typed, &mut keys);
            });
            return Ok(done);
        }
    }
    from_socket = socket;
    let mut to_socket_out = to_socket;
    thread::spawn(move || {
        let _ = std::io::copy(&mut from_remote, &mut to_socket_out);
        let _ = to_socket_out.shutdown(std::net::Shutdown::Both);
    });
    thread::spawn(move || {
        let _ = std::io::copy(&mut from_socket, &mut to_remote);
    });
    Ok(done)
}

/// A command started by [`Exec::upload`], its stdin still open.
#[derive(Debug)]
pub struct Upload {
    input: Option<tokio::sync::mpsc::Sender<Vec<u8>>>,
    outcome: tokio::sync::oneshot::Receiver<Result<Output>>,
}

impl Upload {
    /// A handle that writes to this upload's stdin from another thread.
    pub fn writer(&self) -> Option<Writer> {
        self.input.clone().map(Writer)
    }

    /// Close stdin and wait for the command's output. Blocks.
    pub fn finish(mut self) -> Result<Output> {
        self.input = None;
        self.outcome.blocking_recv().map_err(|_| Error::SshClosed)?
    }
}

/// Writes to an [`Upload`]'s stdin. Stdin closes only once every writer is gone.
#[derive(Debug, Clone)]
pub struct Writer(tokio::sync::mpsc::Sender<Vec<u8>>);

impl Writer {
    /// Blocks while the host is slower than the phone; fails once the
    /// command ended.
    pub fn write(&self, chunk: Vec<u8>) -> Result<()> {
        self.0.blocking_send(chunk).map_err(|_| Error::SshClosed)
    }
}

/// Open the bridge to the route's Herdr and answer its discovery. Blocks, so
/// it runs on herdr-client's I/O worker inside the connector; `stop` cancels.
pub fn open(route: Route, stop: &AtomicBool, prompter: Option<Prompter>) -> Result<(Stream, Exec)> {
    if route.hops.is_empty() {
        return Err(Error::EmptyRoute);
    }
    let command = remote_bridge_command(&route.session)?;
    let (mut ours, exec) = open_command(route, command, stop, prompter)?;
    answer_remote_bridge(&mut ours, stop)?;
    crate::attach::sweep(exec.clone());
    Ok((ours, exec))
}

/// Run `command` on the route's last host as a long-lived channel pumped
/// through a Unix socket, like [`open`] but with nothing answered on it:
/// what the command speaks is the caller's. Blocks; `stop` cancels. A host's
/// questions only a person can answer go to `prompter`; without one they end
/// the sign-in as [`Error::SecondFactor`].
pub fn open_command(
    route: Route,
    command: String,
    stop: &AtomicBool,
    prompter: Option<Prompter>,
) -> Result<(Stream, Exec)> {
    if route.hops.is_empty() {
        return Err(Error::EmptyRoute);
    }
    let (ours, theirs) = UnixStream::pair()?;
    let (ready, outcome) = mpsc::sync_channel(1);
    let (jobs, queue) = tokio::sync::mpsc::channel(4);
    let deadline = prompter
        .as_ref()
        .map_or_else(|| Arc::new(prompt::Deadline::new()), |p| p.deadline.clone());
    deadline.reset();
    let bridge_deadline = deadline.clone();
    // `stop` is borrowed; the bridge thread watches this copy of it.
    let cancel = Arc::new(AtomicBool::new(false));
    let bridge_cancel = cancel.clone();
    thread::Builder::new()
        .name("herdline-ssh".into())
        .spawn(move || {
            let runtime = match tokio::runtime::Builder::new_current_thread()
                .enable_all()
                .build()
            {
                Ok(runtime) => runtime,
                Err(error) => {
                    let _ = ready.send(Err(Error::Io(error)));
                    return;
                }
            };
            runtime.block_on(run_bridge(
                route,
                command,
                theirs,
                ready,
                queue,
                prompter,
                &bridge_deadline,
                &bridge_cancel,
            ));
        })?;
    loop {
        if stop.load(Ordering::Acquire) {
            cancel.store(true, Ordering::Release);
            return Err(Error::Cancelled);
        }
        match outcome.recv_timeout(POLL) {
            Ok(result) => break result?,
            Err(mpsc::RecvTimeoutError::Timeout) if !deadline.passed() => {}
            Err(mpsc::RecvTimeoutError::Timeout) => {
                cancel.store(true, Ordering::Release);
                return Err(Error::Timeout);
            }
            Err(mpsc::RecvTimeoutError::Disconnected) => return Err(Error::SshClosed),
        }
    }
    ours.set_read_timeout(Some(POLL))?;
    ours.set_write_timeout(Some(Duration::from_secs(1)))?;
    Ok((
        ours,
        Exec {
            jobs,
            relay_only: Arc::default(),
        },
    ))
}

/// What a command run with [`run`] left behind.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Output {
    /// `None` when the host closed the channel without reporting one.
    pub exit_status: Option<u32>,
    /// The last bytes of stdout and stderr, interleaved as they arrived.
    pub tail: Vec<u8>,
}

/// Run `command` on the route's last host and collect its output, keeping
/// the last `limit` bytes. Blocks for at most `timeout` once every hop is up:
/// call it from a background thread.
pub fn run(route: Route, command: &str, timeout: Duration, limit: usize) -> Result<Output> {
    if route.hops.is_empty() {
        return Err(Error::EmptyRoute);
    }
    let runtime = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()?;
    runtime.block_on(async {
        let (handles, channel) =
            tokio::time::timeout(SETUP_TIMEOUT, start(route, command.to_owned(), None))
                .await
                .map_err(|_| Error::Timeout)??;
        let collected = collect(channel, timeout, limit).await;
        for handle in handles.iter().rev() {
            let _ = handle.disconnect(Disconnect::ByApplication, "", "en").await;
        }
        collected
    })
}

/// Drains `channel` for at most `timeout`. A command still running then is
/// sent `TERM` (OpenSSH signals its whole process group) and its channel is
/// closed, so the host frees its session slot: dropping the halves sends
/// nothing, and an open slot outlives the phone's interest in it.
async fn collect(
    channel: russh::Channel<client::Msg>,
    timeout: Duration,
    limit: usize,
) -> Result<Output> {
    let (mut read, write) = channel.split();
    match tokio::time::timeout(timeout, drain(&mut read, limit)).await {
        Ok(output) => Ok(output),
        Err(_) => {
            stop(&write).await;
            Err(Error::CommandTimeout)
        }
    }
}

/// How long [`stop`] leaves the session to send what it queued. russh
/// carries a channel's messages and a session's (`disconnect`) on separate
/// queues, so a disconnect sent at once could reach the host first, and the
/// host's close reply is never surfaced to wait on.
const STOP_FLUSH: Duration = Duration::from_millis(100);

/// Ends a channel the phone gave up on: its command and the channel itself.
async fn stop(write: &russh::ChannelWriteHalf<client::Msg>) {
    let _ = write.signal(russh::Sig::TERM).await;
    let _ = write.close().await;
    tokio::time::sleep(STOP_FLUSH).await;
}

async fn drain(channel: &mut russh::ChannelReadHalf, limit: usize) -> Output {
    let mut tail = Vec::new();
    let mut exit_status = None;
    while let Some(message) = channel.wait().await {
        match message {
            ChannelMsg::Data { data } | ChannelMsg::ExtendedData { data, .. } => {
                tail.extend_from_slice(&data);
                if tail.len() > limit {
                    tail.drain(..tail.len() - limit);
                }
            }
            ChannelMsg::ExitStatus {
                exit_status: status,
            } => exit_status = Some(status),
            _ => {}
        }
    }
    Output { exit_status, tail }
}

#[allow(clippy::too_many_arguments)]
async fn run_bridge(
    route: Route,
    command: String,
    theirs: UnixStream,
    ready: mpsc::SyncSender<Result<()>>,
    mut queue: tokio::sync::mpsc::Receiver<Job>,
    prompter: Option<Prompter>,
    deadline: &prompt::Deadline,
    cancel: &AtomicBool,
) {
    let cancelled = async {
        while !cancel.load(Ordering::Acquire) {
            tokio::time::sleep(POLL).await;
        }
    };
    let started = tokio::select! {
        started = deadline.bound(start(route, command, prompter.as_ref())) => started,
        () = cancelled => {
            let _ = ready.send(Err(Error::Cancelled));
            return;
        }
    };
    let (handles, channel) = match started {
        Some(Ok(started)) => started,
        Some(Err(error)) => {
            let _ = ready.send(Err(error));
            return;
        }
        None => {
            let _ = ready.send(Err(Error::Timeout));
            return;
        }
    };
    let pumped = async {
        theirs.set_nonblocking(true)?;
        let (mut from_local, mut to_local) = tokio::net::UnixStream::from_std(theirs)?.into_split();
        let (mut read, write) = channel.split();
        let _ = ready.send(Ok(()));
        // Ends when either side ends: the worker dropping its end on
        // disconnect, or the remote command exiting. Not both: a command that
        // never reads stdin (`tern events`) would outlive the phone's end
        // until its next line, keeping this thread and every hop up.
        let mut to_remote = write.make_writer();
        let (local_ended, outcome) = {
            let mut from_remote = read.make_reader();
            tokio::select! {
                sent = tokio::io::copy(&mut from_local, &mut to_remote) => (true, sent),
                got = tokio::io::copy(&mut from_remote, &mut to_local) => (false, got),
            }
        };
        if local_ended {
            stop(&write).await;
        }
        outcome.map(drop)
    };
    let handles = Arc::new(handles);
    let uploads = Arc::new(tokio::sync::Semaphore::new(UPLOADS_AT_ONCE));
    let commands = Arc::new(tokio::sync::Semaphore::new(COMMANDS_AT_ONCE));
    // Every job runs in its own task, so none waits for another's host
    // command beyond the slots above. A job still queued when the pump ends
    // is dropped, which its caller sees as a closed connection.
    let jobs = async {
        while let Some(job) = queue.recv().await {
            let Some(last) = handles.len().checked_sub(1) else {
                let _ = job.reply.send(Err(Error::EmptyRoute));
                continue;
            };
            if let Some((how, socket)) = job.forward {
                let handles = handles.clone();
                tokio::spawn(async move {
                    forward(&handles[last], how, socket, job.reply).await;
                });
                continue;
            }
            match job.input {
                Some(input) => {
                    let handles = handles.clone();
                    let uploads = uploads.clone();
                    tokio::spawn(async move {
                        // Waits its turn; its stdin queue holds the phone's
                        // first chunks meanwhile, then the writer blocks.
                        let Ok(_turn) = uploads.acquire_owned().await else {
                            let _ = job.reply.send(Err(Error::SshClosed));
                            return;
                        };
                        let outcome =
                            upload(&handles[last], job.command, input, job.timeout, job.limit)
                                .await;
                        let _ = job.reply.send(outcome);
                    });
                }
                None => {
                    let handles = handles.clone();
                    let commands = commands.clone();
                    tokio::spawn(async move {
                        let outcome =
                            match tokio::time::timeout(SETUP_TIMEOUT, commands.acquire_owned())
                                .await
                            {
                                Ok(Ok(_turn)) => {
                                    exec(&handles[last], job.command, job.timeout, job.limit).await
                                }
                                Ok(Err(_)) => Err(Error::SshClosed),
                                Err(_) => Err(Error::CommandTimeout),
                            };
                        let _ = job.reply.send(outcome);
                    });
                }
            }
        }
        std::future::pending::<()>().await;
    };
    tokio::select! {
        pumped = pumped => {
            if let Err(error) = pumped {
                tracing::info!(kind = ?error.kind(), "ssh bridge pump ended");
            }
        }
        () = jobs => {}
    }
    // The last hop first: each inner session rides on the one before it.
    for handle in handles.iter().rev() {
        let _ = handle.disconnect(Disconnect::ByApplication, "", "en").await;
    }
}

/// Open `how` on the host and pump it through `socket`, answering `reply`
/// once the host accepted or refused the channel.
async fn forward(
    session: &Session,
    how: Forward,
    socket: UnixStream,
    reply: tokio::sync::oneshot::Sender<Result<Output>>,
) {
    let mut exit_slot = None;
    let opened = tokio::time::timeout(SETUP_TIMEOUT, async {
        Ok::<_, Error>(match how {
            Forward::Direct(port) => {
                session
                    .channel_open_direct_tcpip("127.0.0.1", u32::from(port), "127.0.0.1", 0)
                    .await?
            }
            Forward::Socket(path) => session.channel_open_direct_streamlocal(path).await?,
            Forward::Relay(command) => {
                let channel = session.channel_open_session().await?;
                channel.exec(true, command).await?;
                channel
            }
            Forward::Terminal {
                command,
                cols,
                rows,
                exit,
            } => {
                let channel = session.channel_open_session().await?;
                channel
                    .request_pty(
                        false,
                        "xterm-256color",
                        u32::from(cols),
                        u32::from(rows),
                        0,
                        0,
                        &[],
                    )
                    .await?;
                channel.exec(true, command).await?;
                exit_slot = Some(exit);
                channel
            }
        })
    })
    .await;
    let channel = match opened {
        Ok(Ok(channel)) => channel,
        Ok(Err(error)) => {
            let _ = reply.send(Err(error));
            return;
        }
        Err(_) => {
            let _ = reply.send(Err(Error::CommandTimeout));
            return;
        }
    };
    let pumped = async {
        socket.set_nonblocking(true)?;
        let mut socket = tokio::net::UnixStream::from_std(socket)?;
        let _ = reply.send(Ok(Output {
            exit_status: None,
            tail: Vec::new(),
        }));
        if let Some(exit) = exit_slot {
            return pump_terminal(channel, socket, &exit).await;
        }
        let mut channel = channel.into_stream();
        tokio::io::copy_bidirectional(&mut channel, &mut socket)
            .await
            .map(drop)
    };
    if let Err(error) = pumped.await {
        tracing::info!(kind = ?error.kind(), "ssh tunnel ended");
    }
}

/// Pumps a [`Forward::Terminal`] until the host closes its channel or the
/// phone its socket, putting the exit status in `exit` before the socket ends.
async fn pump_terminal(
    channel: russh::Channel<client::Msg>,
    socket: tokio::net::UnixStream,
    exit: &ExitSlot,
) -> std::io::Result<()> {
    let (mut read, write) = channel.split();
    let (mut from_local, mut to_local) = socket.into_split();
    let mut to_remote = write.make_writer();
    let output = async {
        while let Some(message) = read.wait().await {
            match message {
                ChannelMsg::Data { data } | ChannelMsg::ExtendedData { data, .. } => {
                    tokio::io::AsyncWriteExt::write_all(&mut to_local, &data).await?;
                }
                ChannelMsg::ExitStatus { exit_status } => {
                    *crate::util::lock(exit) = Some(exit_status);
                }
                _ => {}
            }
        }
        Ok(())
    };
    let ended = tokio::select! {
        output = output => return output,
        ended = tokio::io::copy(&mut from_local, &mut to_remote) => ended,
    };
    stop(&write).await;
    ended.map(drop)
}

async fn exec(
    session: &Session,
    command: String,
    timeout: Duration,
    limit: usize,
) -> Result<Output> {
    collect(open_exec(session, command).await?, timeout, limit).await
}

/// A session channel running `command`. A host that never opens one must not
/// hold the command slot (and its caller) longer than [`SETUP_TIMEOUT`].
async fn open_exec(session: &Session, command: String) -> Result<russh::Channel<client::Msg>> {
    tokio::time::timeout(SETUP_TIMEOUT, async {
        let channel = session.channel_open_session().await?;
        channel.exec(true, command).await?;
        Ok::<_, Error>(channel)
    })
    .await
    .map_err(|_| Error::CommandTimeout)?
}

/// Run `command`, feeding it `input` until that closes, then collect its
/// output. Each wait, for a chunk, for the host to take one, or for the
/// output, may last `idle`. On any failure the command is stopped and its
/// channel closed, as [`collect`] does.
async fn upload(
    session: &Session,
    command: String,
    mut input: tokio::sync::mpsc::Receiver<Vec<u8>>,
    idle: Duration,
    limit: usize,
) -> Result<Output> {
    let (mut read, write) = open_exec(session, command).await?.split();
    let mut output = tokio::spawn(async move { drain(&mut read, limit).await });
    let outcome = match feed(&write, &mut input, idle).await {
        Ok(()) => tokio::time::timeout(idle, &mut output)
            .await
            .map_err(|_| Error::CommandTimeout)
            .and_then(|joined| joined.map_err(|_| Error::SshClosed)),
        Err(error) => Err(error),
    };
    if outcome.is_err() {
        output.abort();
        stop(&write).await;
    }
    outcome
}

/// Writes `input` to the command's stdin until it closes, then sends EOF.
async fn feed(
    write: &russh::ChannelWriteHalf<client::Msg>,
    input: &mut tokio::sync::mpsc::Receiver<Vec<u8>>,
    idle: Duration,
) -> Result<()> {
    loop {
        let chunk = tokio::time::timeout(idle, input.recv())
            .await
            .map_err(|_| Error::CommandTimeout)?;
        let Some(chunk) = chunk else { break };
        tokio::time::timeout(idle, write.data_bytes(chunk))
            .await
            .map_err(|_| Error::CommandTimeout)??;
    }
    write.eof().await?;
    Ok(())
}

type Session = Handle<Verifier>;

/// Connect and authenticate every hop, then start the bridge on the last.
async fn start(
    route: Route,
    command: String,
    prompter: Option<&Prompter>,
) -> Result<(Vec<Session>, russh::Channel<client::Msg>)> {
    let config = Arc::new(client::Config {
        keepalive_interval: route.keepalive,
        keepalive_max: 4,
        inactivity_timeout: None,
        nodelay: true,
        ..client::Config::default()
    });
    let mut sessions: Vec<Session> = Vec::with_capacity(route.hops.len());
    let mut previous = String::new();
    for (index, hop) in route.hops.into_iter().enumerate() {
        let seen = Arc::new(Mutex::new(None));
        let verifier = Verifier {
            pinned: hop.pinned.clone(),
            seen: seen.clone(),
        };
        let connected = match sessions.last() {
            None => client::connect(config.clone(), (hop.host.as_str(), hop.port), verifier).await,
            Some(jump) => {
                let tunnel = jump
                    .channel_open_direct_tcpip(
                        hop.host.as_str(),
                        u32::from(hop.port),
                        "127.0.0.1",
                        0,
                    )
                    .await
                    .map_err(|source| Error::Jump {
                        jump: previous.clone(),
                        target: hop.address(),
                        source: Box::new(source),
                    })?;
                client::connect_stream(config.clone(), tunnel.into_stream(), verifier).await
            }
        };
        let mut session = match connected {
            Ok(session) => session,
            Err(russh::Error::UnknownKey) => {
                let fingerprint = seen
                    .lock()
                    .ok()
                    .and_then(|seen| seen.clone())
                    .unwrap_or_default();
                return Err(Error::UntrustedHostKey {
                    hop: index,
                    host: hop.address(),
                    fingerprint,
                    changed: hop.pinned.is_some(),
                });
            }
            Err(error) => return Err(error.into()),
        };
        auth::authenticate(&mut session, &hop, index, prompter).await?;
        previous = hop.address();
        sessions.push(session);
    }
    let last = sessions.last().ok_or(Error::EmptyRoute)?;
    let channel = last.channel_open_session().await?;
    channel.exec(true, command).await?;
    Ok((sessions, channel))
}

/// Accepts exactly the pinned key, recording what was offered either way.
struct Verifier {
    pinned: Option<String>,
    seen: Arc<Mutex<Option<String>>>,
}

impl client::Handler for Verifier {
    type Error = russh::Error;

    async fn check_server_key(
        &mut self,
        key: &PublicKeyOrCertificate,
    ) -> std::result::Result<bool, Self::Error> {
        let key = match key {
            PublicKeyOrCertificate::PublicKey { key, .. } => key.clone(),
            PublicKeyOrCertificate::Certificate(certificate) => {
                PublicKey::from(certificate.public_key().clone())
            }
        };
        let fingerprint = fingerprint(&key);
        let trusted = self.pinned.as_deref() == Some(fingerprint.as_str());
        if let Ok(mut seen) = self.seen.lock() {
            *seen = Some(fingerprint);
        }
        Ok(trusted)
    }
}

/// OpenSSH's `SHA256:…` form, as `ssh-keygen -lf` prints it.
pub fn fingerprint(key: &PublicKey) -> String {
    key.fingerprint(HashAlg::Sha256).to_string()
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests;
