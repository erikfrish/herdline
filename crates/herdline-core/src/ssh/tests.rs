use super::*;
use std::time::Instant;
use std::{
    io::{Read, Write},
    net::TcpListener,
};

fn env() -> Vec<(String, String)> {
    vec![("PATH".to_owned(), "/usr/bin:/bin:/usr/local/bin".to_owned())]
}

/// A host on this machine that upper-cases what it reads until closed.
fn shouting_host() -> u16 {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    thread::spawn(move || {
        while let Ok((mut socket, _)) = listener.accept() {
            thread::spawn(move || {
                let mut buffer = [0u8; 4096];
                while let Ok(n) = socket.read(&mut buffer) {
                    if n == 0 || socket.write_all(&buffer[..n].to_ascii_uppercase()).is_err() {
                        break;
                    }
                }
            });
        }
    });
    port
}

fn round_trip(mut stream: UnixStream, text: &[u8]) -> Vec<u8> {
    stream
        .set_read_timeout(Some(Duration::from_secs(10)))
        .unwrap();
    stream.write_all(text).unwrap();
    let mut answer = vec![0u8; text.len()];
    stream.read_exact(&mut answer).unwrap();
    answer
}

#[test]
fn the_relay_script_copies_both_ways_and_ends_with_either_side() {
    let port = shouting_host();
    let exec = Exec::local(env());
    let mut stream = exec.relay(port).unwrap();
    stream
        .set_read_timeout(Some(Duration::from_secs(10)))
        .unwrap();
    // Several writes, one of them bigger than a pipe buffer's atomic write.
    for text in [b"hello".to_vec(), vec![b'x'; 200_000]] {
        stream.write_all(&text).unwrap();
        let mut answer = vec![0u8; text.len()];
        stream.read_exact(&mut answer).unwrap();
        assert_eq!(answer, text.to_ascii_uppercase());
    }
    // Closing our side ends the relay, which closes the stream's other end.
    stream.shutdown(std::net::Shutdown::Write).unwrap();
    let mut rest = Vec::new();
    stream.read_to_end(&mut rest).unwrap();
    assert!(rest.is_empty());

    // A port nobody listens on ends the relay at once, with nothing relayed.
    let closed = TcpListener::bind("127.0.0.1:0")
        .unwrap()
        .local_addr()
        .unwrap()
        .port();
    let mut stream = exec.relay(closed).unwrap();
    stream
        .set_read_timeout(Some(Duration::from_secs(10)))
        .unwrap();
    let mut rest = Vec::new();
    stream.read_to_end(&mut rest).unwrap();
    assert!(rest.is_empty());
}

#[test]
fn a_refused_forward_falls_back_to_the_relay_and_is_remembered() {
    let port = shouting_host();
    let exec = Exec::local_forwarding(env(), false);
    assert!(forwarding_refused(&exec.tunnel(port).unwrap_err()));
    assert!(!exec.relaying());
    assert_eq!(round_trip(exec.connect(port).unwrap(), b"abc"), b"ABC");
    assert!(exec.relaying());
    assert_eq!(round_trip(exec.connect(port).unwrap(), b"def"), b"DEF");

    // Where forwarding works it stays the first choice.
    let exec = Exec::local(env());
    assert_eq!(round_trip(exec.connect(port).unwrap(), b"abc"), b"ABC");
    assert!(!exec.relaying());
}

#[test]
fn only_a_refused_channel_is_a_refused_forward() {
    assert!(!forwarding_refused(&Error::SshClosed));
    assert!(!forwarding_refused(&Error::CommandTimeout));
    assert!(forwarding_refused(&Error::Ssh(
        russh::Error::ChannelOpenFailure(russh::ChannelOpenFailure::ConnectFailed)
    )));
}

/// A Unix socket on this machine that upper-cases what it reads, until closed.
fn shouting_socket() -> (tempfile::TempDir, String) {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("daemon.sock");
    let listener = std::os::unix::net::UnixListener::bind(&path).unwrap();
    thread::spawn(move || {
        while let Ok((mut socket, _)) = listener.accept() {
            thread::spawn(move || {
                let mut buffer = [0u8; 4096];
                while let Ok(n) = socket.read(&mut buffer) {
                    if n == 0 || socket.write_all(&buffer[..n].to_ascii_uppercase()).is_err() {
                        break;
                    }
                }
            });
        }
    });
    let path = path.display().to_string();
    (dir, path)
}

#[test]
fn a_host_socket_is_reached_by_streamlocal_or_by_the_relay_when_that_is_refused() {
    let (_dir, path) = shouting_socket();
    let exec = Exec::local(env());
    let (stream, route) = exec.connect_socket(&path).unwrap();
    assert_eq!(route, SocketRoute::Streamlocal);
    assert_eq!(round_trip(stream, b"abc"), b"ABC");

    let exec = Exec::local_forwarding(env(), false);
    let (stream, route) = exec.connect_socket(&path).unwrap();
    assert_eq!(route, SocketRoute::Relay);
    assert_eq!(
        round_trip(stream, &vec![b'x'; 200_000]),
        vec![b'X'; 200_000]
    );
}

/// A throwaway host key for [`FakeHost`].
const HOST_KEY: &str = "-----BEGIN OPENSSH PRIVATE KEY-----
b3BlbnNzaC1rZXktdjEAAAAABG5vbmUAAAAEbm9uZQAAAAAAAAABAAAAMwAAAAtzc2gtZW
QyNTUxOQAAACCyV6NpK9+/qSdy1kSWHxmVXHGsrqpAx6CQvXc8IwjP1QAAAIiXQfe2l0H3
tgAAAAtzc2gtZWQyNTUxOQAAACCyV6NpK9+/qSdy1kSWHxmVXHGsrqpAx6CQvXc8IwjP1Q
AAAEDaQNu0bWL/4qWWOhGs8gjKddS5irgsjSo9O1hbMLSLDLJXo2kr37+pJ3LWRJYfGZVc
cayuqkDHoJC9dzwjCM/VAAAABHRlc3QB
-----END OPENSSH PRIVATE KEY-----
";

/// Session channels OpenSSH allows per connection by default.
const MAX_SESSIONS: usize = 10;

/// What [`FakeHost`] saw.
#[derive(Default)]
struct Seen {
    /// Session channels open now; past [`MAX_SESSIONS`] a new one is refused.
    open: std::sync::atomic::AtomicUsize,
    closed_by_phone: std::sync::atomic::AtomicUsize,
    signals: std::sync::atomic::AtomicUsize,
    disconnects: std::sync::atomic::AtomicUsize,
    /// Answers the phone gave to the verification code prompt.
    code_answers: std::sync::atomic::AtomicUsize,
}

/// An SSH server in this process. The command `hang` never ends (it holds
/// its session slot until the phone closes the channel, as `sshd` does while
/// its process runs); any other command prints itself and exits 0. With
/// `otp`, it signs in as PAM with a TOTP module does: keyboard-interactive
/// only, a hidden `Password:` and then a `Verification code:`.
struct FakeHost {
    seen: Arc<Seen>,
    channels: std::collections::HashSet<russh::ChannelId>,
    otp: bool,
    /// Keyboard-interactive rounds answered so far.
    rounds: usize,
}

impl Drop for FakeHost {
    fn drop(&mut self) {
        self.seen.disconnects.fetch_add(1, Ordering::SeqCst);
    }
}

impl russh::server::Handler for FakeHost {
    type Error = russh::Error;

    async fn auth_password(
        &mut self,
        _: &str,
        _: &str,
    ) -> std::result::Result<russh::server::Auth, Self::Error> {
        if !self.otp {
            return Ok(russh::server::Auth::Accept);
        }
        Ok(russh::server::Auth::Reject {
            proceed_with_methods: Some(russh::MethodSet::from(
                &[russh::MethodKind::KeyboardInteractive][..],
            )),
            partial_success: false,
        })
    }

    async fn auth_keyboard_interactive<'a>(
        &'a mut self,
        _: &str,
        _: &str,
        response: Option<russh::server::Response<'a>>,
    ) -> std::result::Result<russh::server::Auth, Self::Error> {
        let prompt = |text: &'static str| russh::server::Auth::Partial {
            name: "".into(),
            instructions: "".into(),
            prompts: vec![(text.into(), false)].into(),
        };
        let answer = response.and_then(|mut answers| answers.next());
        let round = self.rounds;
        self.rounds += 1;
        Ok(match (round, answer) {
            (0, None) => prompt("Password: "),
            (1, Some(password)) if &password[..] == b"pw" => prompt("Verification code: "),
            (2, Some(code)) => {
                self.seen.code_answers.fetch_add(1, Ordering::SeqCst);
                if &code[..] == b"123456" {
                    russh::server::Auth::Accept
                } else {
                    russh::server::Auth::reject()
                }
            }
            _ => russh::server::Auth::reject(),
        })
    }

    async fn channel_open_session(
        &mut self,
        channel: russh::Channel<russh::server::Msg>,
        reply: russh::server::ChannelOpenHandle,
        _: &mut russh::server::Session,
    ) -> std::result::Result<(), Self::Error> {
        if self.seen.open.load(Ordering::SeqCst) >= MAX_SESSIONS {
            reply
                .reject(russh::ChannelOpenFailure::AdministrativelyProhibited)
                .await;
            return Ok(());
        }
        self.seen.open.fetch_add(1, Ordering::SeqCst);
        self.channels.insert(channel.id());
        reply.accept().await;
        Ok(())
    }

    async fn exec_request(
        &mut self,
        channel: russh::ChannelId,
        data: &[u8],
        session: &mut russh::server::Session,
    ) -> std::result::Result<(), Self::Error> {
        session.channel_success(channel)?;
        if data != b"hang" {
            session.data(channel, data.to_vec())?;
            session.exit_status_request(channel, 0)?;
            session.eof(channel)?;
            session.close(channel)?;
            if self.channels.remove(&channel) {
                self.seen.open.fetch_sub(1, Ordering::SeqCst);
            }
        }
        Ok(())
    }

    async fn signal(
        &mut self,
        _: russh::ChannelId,
        _: russh::Sig,
        _: &mut russh::server::Session,
    ) -> std::result::Result<(), Self::Error> {
        self.seen.signals.fetch_add(1, Ordering::SeqCst);
        Ok(())
    }

    async fn channel_close(
        &mut self,
        channel: russh::ChannelId,
        _: &mut russh::server::Session,
    ) -> std::result::Result<(), Self::Error> {
        if self.channels.remove(&channel) {
            self.seen.open.fetch_sub(1, Ordering::SeqCst);
            self.seen.closed_by_phone.fetch_add(1, Ordering::SeqCst);
        }
        Ok(())
    }
}

/// Starts a [`FakeHost`] and the route that signs in to it.
fn fake_host() -> (Arc<Seen>, Route) {
    fake_host_with(false)
}

/// [`fake_host`], asking for a verification code after the password when `otp`.
fn fake_host_with(otp: bool) -> (Arc<Seen>, Route) {
    let key = russh::keys::decode_secret_key(HOST_KEY, None).unwrap();
    let pinned = fingerprint(key.public_key());
    let config = Arc::new(russh::server::Config {
        keys: vec![key],
        auth_rejection_time: Duration::ZERO,
        auth_rejection_time_initial: Some(Duration::ZERO),
        ..Default::default()
    });
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    listener.set_nonblocking(true).unwrap();
    let seen = Arc::new(Seen::default());
    let host_seen = seen.clone();
    thread::spawn(move || {
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        runtime.block_on(async move {
            let listener = tokio::net::TcpListener::from_std(listener).unwrap();
            loop {
                let (socket, _) = listener.accept().await.unwrap();
                let handler = FakeHost {
                    seen: host_seen.clone(),
                    channels: std::collections::HashSet::new(),
                    otp,
                    rounds: 0,
                };
                let config = config.clone();
                tokio::spawn(async move {
                    if let Ok(running) = russh::server::run_stream(config, socket, handler).await {
                        let _ = running.await;
                    }
                });
            }
        });
    });
    let route = Route {
        hops: vec![Hop {
            host: "127.0.0.1".to_owned(),
            port,
            user: "me".to_owned(),
            credential: Credential::Password(zeroize::Zeroizing::new("pw".to_owned())),
            pinned: Some(pinned),
        }],
        session: String::new(),
        keepalive: None,
    };
    (seen, route)
}

fn until(what: impl Fn() -> bool) -> bool {
    let deadline = Instant::now() + Duration::from_secs(5);
    while Instant::now() < deadline {
        if what() {
            return true;
        }
        thread::sleep(Duration::from_millis(10));
    }
    what()
}

#[test]
fn a_verification_code_after_the_password_is_a_second_factor_never_answered() {
    let (seen, route) = fake_host_with(true);
    let outcome = open_command(route, "echo".to_owned(), &AtomicBool::new(false), None);
    assert!(
        matches!(outcome, Err(Error::SecondFactor { hop: 0, .. })),
        "{:?}",
        outcome.err()
    );
    assert_eq!(0, seen.code_answers.load(Ordering::SeqCst));
}

/// A prompter that records what it was asked and answers with `reply`.
fn asking(reply: Reply) -> (Prompter, Arc<Mutex<Vec<AuthPrompt>>>) {
    let slot = PromptSlot::default();
    let asked = Arc::new(Mutex::new(Vec::new()));
    let prompter = Prompter::new(slot.clone(), {
        let asked = asked.clone();
        move |prompt| {
            asked.lock().unwrap().push(prompt);
            slot.answer(reply.clone());
        }
    });
    (prompter, asked)
}

#[test]
fn a_verification_code_goes_to_the_person_and_signs_in() {
    let (seen, route) = fake_host_with(true);
    let (prompter, asked) = asking(Some(vec!["123456".to_owned()]));
    let outcome = open_command(
        route,
        "echo".to_owned(),
        &AtomicBool::new(false),
        Some(prompter),
    );
    assert!(outcome.is_ok(), "{:?}", outcome.err());
    assert_eq!(1, seen.code_answers.load(Ordering::SeqCst));
    // The password answered its own prompt; only the code was asked.
    let asked = asked.lock().unwrap();
    assert_eq!(1, asked.len());
    assert_eq!(0, asked[0].hop);
    assert_eq!(
        vec![Question {
            prompt: "Verification code: ".to_owned(),
            echo: false
        }],
        asked[0].prompts
    );
}

#[test]
fn a_cancelled_verification_code_is_a_second_factor_and_a_wrong_one_is_rejected() {
    let (seen, route) = fake_host_with(true);
    let (prompter, _) = asking(None);
    let outcome = open_command(
        route,
        "echo".to_owned(),
        &AtomicBool::new(false),
        Some(prompter),
    );
    assert!(
        matches!(outcome, Err(Error::SecondFactor { hop: 0, .. })),
        "{:?}",
        outcome.err()
    );
    assert_eq!(0, seen.code_answers.load(Ordering::SeqCst));

    let (_seen, route) = fake_host_with(true);
    let (prompter, _) = asking(Some(vec!["000000".to_owned()]));
    let outcome = open_command(
        route,
        "echo".to_owned(),
        &AtomicBool::new(false),
        Some(prompter),
    );
    assert!(
        matches!(outcome, Err(Error::AuthRejected { hop: 0, .. })),
        "{:?}",
        outcome.err()
    );
}

#[test]
fn a_command_that_times_out_is_stopped_and_frees_its_session_slot() {
    let (seen, route) = fake_host();
    let (_stream, exec) =
        open_command(route, "hang".to_owned(), &AtomicBool::new(false), None).unwrap();
    // More hung commands than the host has session slots for.
    for _ in 0..=MAX_SESSIONS {
        let outcome = exec.run("hang".to_owned(), Duration::from_millis(100), 1024);
        assert!(matches!(outcome, Err(Error::CommandTimeout)), "{outcome:?}");
    }
    let output = exec
        .run("echo ok".to_owned(), Duration::from_secs(5), 1024)
        .unwrap();
    assert_eq!(
        (output.exit_status, output.tail),
        (Some(0), b"echo ok".to_vec())
    );
    assert!(until(
        || seen.closed_by_phone.load(Ordering::SeqCst) == MAX_SESSIONS + 1
    ));
    assert_eq!(MAX_SESSIONS + 1, seen.signals.load(Ordering::SeqCst));
}

#[test]
fn a_slow_command_does_not_hold_the_next_one() {
    let (_seen, route) = fake_host();
    let (_stream, exec) =
        open_command(route, "hang".to_owned(), &AtomicBool::new(false), None).unwrap();
    let slow = exec.clone();
    let hung = thread::spawn(move || slow.run("hang".to_owned(), Duration::from_secs(5), 1024));
    thread::sleep(Duration::from_millis(200));
    let started = Instant::now();
    exec.run("echo".to_owned(), Duration::from_secs(5), 1024)
        .unwrap();
    assert!(
        started.elapsed() < Duration::from_secs(1),
        "{:?}",
        started.elapsed()
    );
    drop(hung);
}

#[test]
fn the_link_ends_when_the_phone_closes_its_end_though_the_host_command_never_reads() {
    let (seen, route) = fake_host();
    let (stream, _exec) =
        open_command(route, "hang".to_owned(), &AtomicBool::new(false), None).unwrap();
    assert_eq!(0, seen.disconnects.load(Ordering::SeqCst));
    drop(stream);
    assert!(until(|| seen.disconnects.load(Ordering::SeqCst) == 1));
    // The command was stopped and its channel closed, not left to the host.
    assert!(until(|| seen.signals.load(Ordering::SeqCst) == 1));
    assert_eq!(1, seen.closed_by_phone.load(Ordering::SeqCst));
}
