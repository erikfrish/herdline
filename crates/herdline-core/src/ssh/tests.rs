use super::*;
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
