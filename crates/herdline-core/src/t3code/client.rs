//! T3 Code's wire, over [`Exec::connect`] to its loopback server: discovery
//! and bearer-token issue over SSH exec, HTTP/1.1 reads, and one-shot
//! WebSocket Effect-RPC calls (`orchestration.dispatchCommand`) for writes.

use crate::{
    Error, Result,
    opencode::client::{HttpResponse, read_response},
    ssh::Exec,
    util::sh,
};
use serde_json::{Value, json};
use std::{
    io::{BufRead, BufReader, Read, Write},
    net::Shutdown,
    time::Duration,
};

const DISCOVER_TIMEOUT: Duration = Duration::from_secs(10);
/// `t3 auth session issue` starts a whole runtime: give it time.
const TOKEN_TIMEOUT: Duration = Duration::from_secs(30);
const IO_TIMEOUT: Duration = Duration::from_secs(20);
const MAX_LINE: u64 = 64 * 1024;
const MAX_MESSAGE: usize = 8 * 1024 * 1024;

pub(crate) const NOT_RUNNING: &str = "t3code_not_running";
pub(crate) const UNAUTHORIZED: &str = "t3code_unauthorized";
pub(crate) const REJECTED: &str = "t3code_rejected";

/// The one error type this backend reports: a short machine kind and a text.
pub(crate) fn backend_error(kind: &str, message: impl Into<String>) -> Error {
    Error::Backend(kind.to_owned(), message.into())
}

pub(crate) fn is_kind(error: &Error, wanted: &str) -> bool {
    matches!(error, Error::Backend(kind, _) if kind == wanted)
}

/// A live T3 Code server and the bearer token that opens it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Endpoint {
    pub(crate) port: u16,
    pub(crate) pid: u32,
    pub(crate) token: String,
}

impl Endpoint {
    pub(crate) fn boot(&self) -> String {
        format!("t3-{}", self.pid)
    }
}

macro_rules! find_t3 {
    () => {
        r#"t3=$(command -v t3 2>/dev/null || true)
[ -x "$t3" ] || t3="$HOME/.local/bin/t3"
[ -x "$t3" ] || t3="$HOME/.t3/bin/t3"
[ -x "$t3" ] || t3="/opt/homebrew/bin/t3"
[ -x "$t3" ] || t3="/usr/local/bin/t3"
"#
    };
}

macro_rules! runtime_file {
    () => {
        r#"f="${T3CODE_HOME:-$HOME/.t3}/userdata/server-runtime.json"
"#
    };
}

const DISCOVER: &str = concat!(
    runtime_file!(),
    r#"[ -f "$f" ] || { echo NOT_RUNNING; exit 0; }
pid=$(sed -n 's/.*"pid"[[:space:]]*:[[:space:]]*\([0-9][0-9]*\).*/\1/p' "$f" | head -n 1)
[ -n "$pid" ] && kill -0 "$pid" 2>/dev/null || { echo NOT_RUNNING; exit 0; }
printf 'OK '; tr -d '\n' < "$f"; echo"#
);

const ISSUE_TOKEN: &str = concat!(
    find_t3!(),
    r#"[ -x "$t3" ] || { echo MISSING; exit 0; }
"$t3" auth session issue --token-only --label herdline 2>/dev/null"#
);

/// Starts `t3 serve` detached from the SSH command, then waits for its
/// runtime file; the script body for `/bin/sh -c`.
pub(crate) const START: &str = concat!(
    find_t3!(),
    runtime_file!(),
    r#"[ -x "$t3" ] || { echo "t3 is not installed here" >&2; exit 127; }
if command -v systemd-run >/dev/null 2>&1 && systemctl --user show-environment >/dev/null 2>&1; then
    systemd-run --user --quiet --collect --unit "herdline-t3code-$(date +%s)" "$t3" serve --no-browser </dev/null >/dev/null 2>&1 \
        || { if command -v setsid >/dev/null 2>&1; then nohup setsid "$t3" serve --no-browser </dev/null >/dev/null 2>&1 & else nohup "$t3" serve --no-browser </dev/null >/dev/null 2>&1 & fi; }
elif command -v setsid >/dev/null 2>&1; then
    nohup setsid "$t3" serve --no-browser </dev/null >/dev/null 2>&1 &
else
    nohup "$t3" serve --no-browser </dev/null >/dev/null 2>&1 &
fi
i=0
while [ $i -lt 150 ]; do
    if [ -f "$f" ]; then
        pid=$(sed -n 's/.*"pid"[[:space:]]*:[[:space:]]*\([0-9][0-9]*\).*/\1/p' "$f" | head -n 1)
        [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null && { echo "T3 Code started"; exit 0; }
    fi
    sleep 0.1
    i=$((i + 1))
done
echo "T3 Code did not publish a live server-runtime.json" >&2
exit 1"#
);

fn last_line(tail: &[u8]) -> String {
    String::from_utf8_lossy(tail)
        .lines()
        .rev()
        .map(str::trim)
        .find(|l| !l.is_empty())
        .unwrap_or("")
        .to_owned()
}

/// `(port, pid)` from the discovery script's last line.
pub(crate) fn parse_discovery(line: &str) -> Result<(u16, u32)> {
    let Some(rest) = line.strip_prefix("OK ") else {
        return Err(backend_error(
            NOT_RUNNING,
            "no T3 Code server runs on the host",
        ));
    };
    let v: Value = serde_json::from_str(rest).map_err(|_| Error::BadReply)?;
    let port = v["port"].as_u64().and_then(|p| u16::try_from(p).ok());
    let pid = v["pid"].as_u64().and_then(|p| u32::try_from(p).ok());
    port.zip(pid)
        .filter(|(p, _)| *p != 0)
        .ok_or(Error::BadReply)
}

/// A bearer token is one printable, space-free word.
pub(crate) fn valid_token(token: &str) -> bool {
    !token.is_empty() && token.len() <= 4096 && token.bytes().all(|b| b.is_ascii_graphic())
}

/// Issue a bearer session for Herdline over `exec`.
pub(crate) fn issue_token(exec: &Exec) -> Result<String> {
    let out = exec.run(sh(ISSUE_TOKEN), TOKEN_TIMEOUT, 16 * 1024)?;
    let line = last_line(&out.tail);
    if line == "MISSING" {
        return Err(backend_error(
            NOT_RUNNING,
            "t3 is not installed on the host",
        ));
    }
    if out.exit_status != Some(0) || !valid_token(&line) {
        return Err(backend_error(UNAUTHORIZED, "t3 would not issue a session"));
    }
    Ok(line)
}

/// Find the running server and open a session on it.
pub(crate) fn discover(exec: &Exec) -> Result<Endpoint> {
    let out = exec.run(sh(DISCOVER), DISCOVER_TIMEOUT, 16 * 1024)?;
    let (port, pid) = parse_discovery(&last_line(&out.tail))?;
    Ok(Endpoint {
        port,
        pid,
        token: issue_token(exec)?,
    })
}

fn write_http<W: Write>(
    out: &mut W,
    ep: &Endpoint,
    method: &str,
    path: &str,
    body: Option<&[u8]>,
) -> Result<()> {
    let mut head = format!(
        "{method} {path} HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nAuthorization: Bearer {}\r\nx-t3-orchestration-protocol: 2\r\nAccept: application/json\r\nConnection: close\r\n",
        ep.port, ep.token
    );
    if let Some(bytes) = body {
        head.push_str(&format!(
            "Content-Type: application/json\r\nContent-Length: {}\r\n",
            bytes.len()
        ));
    }
    head.push_str("\r\n");
    out.write_all(head.as_bytes())?;
    if let Some(bytes) = body {
        out.write_all(bytes)?;
    }
    out.flush()?;
    Ok(())
}

/// One HTTP request. A 401 is the typed [`UNAUTHORIZED`] error, so the caller
/// can issue a new token.
pub(crate) fn request(
    exec: &Exec,
    ep: &Endpoint,
    method: &str,
    path: &str,
    body: Option<&Value>,
) -> Result<HttpResponse> {
    let mut stream = exec.connect(ep.port)?;
    let _ = stream.set_read_timeout(Some(IO_TIMEOUT));
    let _ = stream.set_write_timeout(Some(IO_TIMEOUT));
    let payload = body.map(serde_json::to_vec).transpose()?;
    write_http(&mut stream, ep, method, path, payload.as_deref())?;
    let res = read_response(&mut BufReader::new(&mut stream));
    let _ = stream.shutdown(Shutdown::Both);
    let res = res?;
    if res.status == 401 || res.status == 403 {
        return Err(backend_error(UNAUTHORIZED, "T3 Code refused the session"));
    }
    Ok(res)
}

// ---- WebSocket Effect RPC ----

/// A masked client text frame.
pub(crate) fn text_frame(payload: &[u8], mask: [u8; 4]) -> Vec<u8> {
    let mut out = vec![0x81];
    match payload.len() {
        n if n < 126 => out.push(0x80 | n as u8),
        n if n <= usize::from(u16::MAX) => {
            out.push(0x80 | 126);
            out.extend_from_slice(&(n as u16).to_be_bytes());
        }
        n => {
            out.push(0x80 | 127);
            out.extend_from_slice(&(n as u64).to_be_bytes());
        }
    }
    out.extend_from_slice(&mask);
    out.extend(payload.iter().enumerate().map(|(i, b)| b ^ mask[i % 4]));
    out
}

/// The next complete text/binary message; `None` once the peer closed.
pub(crate) fn read_message<R: Read>(reader: &mut R) -> Result<Option<String>> {
    let mut message = Vec::new();
    loop {
        let mut head = [0u8; 2];
        reader.read_exact(&mut head)?;
        let (fin, op) = (head[0] & 0x80 != 0, head[0] & 0x0f);
        let len = match head[1] & 0x7f {
            126 => {
                let mut b = [0u8; 2];
                reader.read_exact(&mut b)?;
                usize::from(u16::from_be_bytes(b))
            }
            127 => {
                let mut b = [0u8; 8];
                reader.read_exact(&mut b)?;
                usize::try_from(u64::from_be_bytes(b)).map_err(|_| Error::BadReply)?
            }
            n => usize::from(n),
        };
        let mut mask = [0u8; 4];
        if head[1] & 0x80 != 0 {
            reader.read_exact(&mut mask)?;
        }
        if len > MAX_MESSAGE || message.len() + len > MAX_MESSAGE {
            return Err(Error::BadReply);
        }
        let mut payload = vec![0u8; len];
        reader.read_exact(&mut payload)?;
        if head[1] & 0x80 != 0 {
            payload
                .iter_mut()
                .enumerate()
                .for_each(|(i, b)| *b ^= mask[i % 4]);
        }
        match op {
            0..=2 => {
                message.extend_from_slice(&payload);
                if fin {
                    return String::from_utf8(message)
                        .map(Some)
                        .map_err(|_| Error::BadReply);
                }
            }
            8 => return Ok(None),
            _ => {}
        }
    }
}

/// The server's answer to request `id`: `Some` once `text` is its `Exit`.
pub(crate) fn exit_of(text: &str, id: &str) -> Option<Result<Value>> {
    let v: Value = serde_json::from_str(text).ok()?;
    if v["_tag"] != "Exit" || v["requestId"] != id {
        return None;
    }
    let exit = &v["exit"];
    if exit["_tag"] == "Success" {
        return Some(Ok(exit["value"].clone()));
    }
    let error = &exit["cause"][0];
    let message = error["error"]["message"]
        .as_str()
        .or_else(|| error["defect"].as_str())
        .unwrap_or("rejected");
    Some(Err(backend_error(REJECTED, message)))
}

/// The RPC request envelope for `tag`.
pub(crate) fn envelope(id: &str, tag: &str, payload: &Value) -> Value {
    json!({
        "_tag": "Request", "id": id, "tag": tag, "payload": payload,
        "headers": [], "traceId": "0", "spanId": "0", "sampled": false,
    })
}

/// Upgrade, send one request, read until its `Exit`.
pub(crate) fn rpc_over<R: BufRead, W: Write>(
    reader: &mut R,
    writer: &mut W,
    ep: &Endpoint,
    (key, mask): (&str, [u8; 4]),
    id: &str,
    tag: &str,
    payload: &Value,
) -> Result<Value> {
    write!(
        writer,
        "GET /ws?orchestrationProtocol=2 HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\nAuthorization: Bearer {}\r\nx-t3-orchestration-protocol: 2\r\n\r\n",
        ep.port, ep.token
    )?;
    writer.flush()?;
    let mut status = String::new();
    if reader.by_ref().take(MAX_LINE).read_line(&mut status)? == 0 {
        return Err(Error::SshClosed);
    }
    match status.split_whitespace().nth(1) {
        Some("101") => {}
        Some("401" | "403") => {
            return Err(backend_error(UNAUTHORIZED, "T3 Code refused the session"));
        }
        _ => return Err(backend_error(NOT_RUNNING, "T3 Code refused the WebSocket")),
    }
    loop {
        let mut line = String::new();
        if reader.by_ref().take(MAX_LINE).read_line(&mut line)? == 0 {
            return Err(Error::SshClosed);
        }
        if line.trim_end_matches(['\r', '\n']).is_empty() {
            break;
        }
    }
    let body = serde_json::to_vec(&envelope(id, tag, payload))?;
    writer.write_all(&text_frame(&body, mask))?;
    writer.flush()?;
    while let Some(text) = read_message(reader)? {
        if let Some(answer) = exit_of(&text, id) {
            return answer;
        }
    }
    Err(Error::SshClosed)
}

/// One RPC call on a fresh connection, closed when it answers.
pub(crate) fn rpc(
    exec: &Exec,
    ep: &Endpoint,
    id: &str,
    tag: &str,
    payload: &Value,
) -> Result<Value> {
    let mut stream = exec.connect(ep.port)?;
    let _ = stream.set_read_timeout(Some(IO_TIMEOUT));
    let _ = stream.set_write_timeout(Some(IO_TIMEOUT));
    let mut random = [0u8; 20];
    getrandom::fill(&mut random).map_err(Error::Random)?;
    let key = base64::Engine::encode(&base64::engine::general_purpose::STANDARD, &random[..16]);
    let mask = [random[16], random[17], random[18], random[19]];
    let mut reader = BufReader::new(stream.try_clone()?);
    let answer = rpc_over(&mut reader, &mut stream, ep, (&key, mask), id, tag, payload);
    let _ = stream.shutdown(Shutdown::Both);
    answer
}

// ---- Commands (`orchestration.dispatchCommand` payloads) ----

/// How a message meets a thread's active run.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) enum Delivery {
    Start,
    Queue,
    Steer(String),
}

fn base(kind: &str, command: &str, thread: &str) -> Value {
    json!({"type": kind, "commandId": command, "threadId": thread})
}

fn with(mut value: Value, extra: Value) -> Value {
    if let (Some(into), Some(from)) = (value.as_object_mut(), extra.as_object()) {
        into.extend(from.iter().map(|(k, v)| (k.clone(), v.clone())));
    }
    value
}

pub(crate) fn message(
    command: &str,
    thread: &str,
    message_id: &str,
    text: &str,
    delivery: &Delivery,
) -> Value {
    let mode = match delivery {
        Delivery::Start => json!({"type": "start_immediately"}),
        Delivery::Queue => json!({"type": "queue_after_active"}),
        Delivery::Steer(run) => json!({"type": "steer_active", "targetRunId": run}),
    };
    with(
        base("message.dispatch", command, thread),
        json!({
            "messageId": message_id, "text": text, "attachments": [],
            "createdBy": "user", "creationSource": "mobile", "dispatchMode": mode,
        }),
    )
}

pub(crate) fn interrupt(command: &str, thread: &str, run: &str) -> Value {
    with(
        base("run.interrupt", command, thread),
        json!({"runId": run}),
    )
}

pub(crate) fn respond(command: &str, thread: &str, request: &str, fields: Value) -> Value {
    with(
        with(
            base("runtime-request.respond", command, thread),
            json!({"requestId": request}),
        ),
        fields,
    )
}

pub(crate) fn dismiss(command: &str, thread: &str, request: &str) -> Value {
    with(
        base("thread.user-input.dismiss", command, thread),
        json!({"requestId": request}),
    )
}

pub(crate) fn create_thread(
    command: &str,
    thread: &str,
    project: &str,
    title: &str,
    model: &Value,
    runtime_mode: &str,
) -> Value {
    with(
        base("thread.create", command, thread),
        json!({
            "projectId": project, "title": title, "modelSelection": model,
            "runtimeMode": runtime_mode, "interactionMode": "default",
            "branch": null, "worktreePath": null,
            "createdBy": "user", "creationSource": "mobile",
        }),
    )
}

pub(crate) fn rename(command: &str, thread: &str, title: &str) -> Value {
    with(
        base("thread.metadata.update", command, thread),
        json!({"title": title}),
    )
}

pub(crate) fn archive(command: &str, thread: &str) -> Value {
    base("thread.archive", command, thread)
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;
    use std::io::Cursor;

    fn ep() -> Endpoint {
        Endpoint {
            port: 3773,
            pid: 7,
            token: "tok".into(),
        }
    }

    fn server_frame(text: &str) -> Vec<u8> {
        let b = text.as_bytes();
        let mut out = vec![0x81];
        if b.len() < 126 {
            out.push(b.len() as u8);
        } else {
            out.push(126);
            out.extend_from_slice(&(b.len() as u16).to_be_bytes());
        }
        out.extend_from_slice(b);
        out
    }

    #[test]
    fn discovery_reads_port_and_pid_or_says_not_running() {
        let line = r#"OK {"version":1,"pid":42,"port":3991,"origin":"http://127.0.0.1:3991","ownerId":"x"}"#;
        assert_eq!(parse_discovery(line).unwrap(), (3991, 42));
        let err = parse_discovery("NOT_RUNNING").unwrap_err();
        assert!(is_kind(&err, NOT_RUNNING));
        assert!(matches!(
            parse_discovery(r#"OK {"pid":1}"#),
            Err(Error::BadReply)
        ));
    }

    #[test]
    fn tokens_are_one_printable_word() {
        assert!(valid_token("abc.DEF-123_x"));
        assert!(!valid_token(""));
        assert!(!valid_token("two words"));
        assert!(!valid_token("line\nbreak"));
    }

    #[test]
    fn http_request_carries_bearer_and_protocol() {
        let mut out = Vec::new();
        write_http(&mut out, &ep(), "POST", "/x", Some(b"{}")).unwrap();
        let text = String::from_utf8(out).unwrap();
        assert!(text.starts_with("POST /x HTTP/1.1\r\n"));
        assert!(text.contains("Authorization: Bearer tok\r\n"));
        assert!(text.contains("x-t3-orchestration-protocol: 2\r\n"));
        assert!(text.contains("Content-Length: 2\r\n"));
        assert!(text.ends_with("\r\n\r\n{}"));
    }

    #[test]
    fn client_frames_are_masked_and_round_trip() {
        for size in [5usize, 200, 70_000] {
            let payload = "a".repeat(size);
            let frame = text_frame(payload.as_bytes(), [1, 2, 3, 4]);
            assert_eq!(frame[0], 0x81);
            assert_eq!(frame[1] & 0x80, 0x80);
            // The reader unmasks, so it reads our own frame back.
            let back = read_message(&mut Cursor::new(frame)).unwrap().unwrap();
            assert_eq!(back, payload);
        }
    }

    #[test]
    fn fragmented_messages_join_and_pings_are_skipped() {
        let mut wire = vec![0x09, 0x00]; // ping
        wire.extend_from_slice(&[0x01, 0x03, b'a', b'b', b'c']); // text, not fin
        wire.extend_from_slice(&[0x80, 0x02, b'd', b'e']); // continuation, fin
        wire.extend_from_slice(&[0x88, 0x00]); // close
        let mut cursor = Cursor::new(wire);
        assert_eq!(read_message(&mut cursor).unwrap().as_deref(), Some("abcde"));
        assert_eq!(read_message(&mut cursor).unwrap(), None);
    }

    #[test]
    fn rpc_reads_its_own_exit_and_ignores_others() {
        let mut wire = b"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\r\n".to_vec();
        wire.extend(server_frame(
            r#"{"_tag":"Exit","requestId":"other","exit":{"_tag":"Success","value":1}}"#,
        ));
        wire.extend(server_frame(
            r#"{"_tag":"Exit","requestId":"r1","exit":{"_tag":"Success","value":{"sequence":10}}}"#,
        ));
        let mut sent = Vec::new();
        let value = rpc_over(
            &mut Cursor::new(wire),
            &mut sent,
            &ep(),
            ("KEY", [9, 8, 7, 6]),
            "r1",
            "orchestration.dispatchCommand",
            &json!({"type": "run.interrupt"}),
        )
        .unwrap();
        assert_eq!(value["sequence"], 10);
        let head_end = sent.windows(4).position(|w| w == b"\r\n\r\n").unwrap() + 4;
        let head = String::from_utf8(sent[..head_end].to_vec()).unwrap();
        assert!(head.starts_with("GET /ws?orchestrationProtocol=2 HTTP/1.1"));
        assert!(head.contains("Sec-WebSocket-Key: KEY"));
        assert!(head.contains("Authorization: Bearer tok"));
        let sent_message = read_message(&mut Cursor::new(sent[head_end..].to_vec()))
            .unwrap()
            .unwrap();
        let v: Value = serde_json::from_str(&sent_message).unwrap();
        assert_eq!(v["_tag"], "Request");
        assert_eq!(v["id"], "r1");
        assert_eq!(v["tag"], "orchestration.dispatchCommand");
        assert_eq!(v["payload"]["type"], "run.interrupt");
    }

    #[test]
    fn rpc_failure_carries_the_servers_message() {
        let mut wire = b"HTTP/1.1 101 Switching Protocols\r\n\r\n".to_vec();
        wire.extend(server_frame(r#"{"_tag":"Exit","requestId":"r1","exit":{"_tag":"Failure","cause":[{"_tag":"Fail","error":{"message":"No orchestration projection exists for thread x."}}]}}"#));
        let err = rpc_over(
            &mut Cursor::new(wire),
            &mut Vec::new(),
            &ep(),
            ("K", [0; 4]),
            "r1",
            "t",
            &json!({}),
        )
        .unwrap_err();
        assert!(is_kind(&err, REJECTED));
        assert!(err.to_string().contains("No orchestration projection"));
    }

    #[test]
    fn rpc_maps_refused_upgrades() {
        let unauthorized = rpc_over(
            &mut Cursor::new(b"HTTP/1.1 401 Unauthorized\r\n\r\n".to_vec()),
            &mut Vec::new(),
            &ep(),
            ("K", [0; 4]),
            "r",
            "t",
            &json!({}),
        )
        .unwrap_err();
        assert!(is_kind(&unauthorized, UNAUTHORIZED));
        let closed = rpc_over(
            &mut Cursor::new(Vec::new()),
            &mut Vec::new(),
            &ep(),
            ("K", [0; 4]),
            "r",
            "t",
            &json!({}),
        )
        .unwrap_err();
        assert!(matches!(closed, Error::SshClosed));
    }

    #[test]
    fn commands_serialize_as_t3_expects() {
        let steer = message("c", "th", "m", "hi", &Delivery::Steer("run-1".into()));
        assert_eq!(steer["type"], "message.dispatch");
        assert_eq!(steer["commandId"], "c");
        assert_eq!(steer["threadId"], "th");
        assert_eq!(steer["messageId"], "m");
        assert_eq!(steer["attachments"], json!([]));
        assert_eq!(
            steer["dispatchMode"],
            json!({"type": "steer_active", "targetRunId": "run-1"})
        );
        assert_eq!(
            message("c", "th", "m", "hi", &Delivery::Queue)["dispatchMode"]["type"],
            "queue_after_active"
        );
        assert_eq!(
            message("c", "th", "m", "hi", &Delivery::Start)["dispatchMode"]["type"],
            "start_immediately"
        );

        assert_eq!(
            interrupt("c", "th", "r"),
            json!({"type": "run.interrupt", "commandId": "c", "threadId": "th", "runId": "r"})
        );
        assert_eq!(
            respond("c", "th", "req", json!({"decision": "accept"})),
            json!({"type": "runtime-request.respond", "commandId": "c", "threadId": "th", "requestId": "req", "decision": "accept"})
        );
        assert_eq!(
            dismiss("c", "th", "req")["type"],
            "thread.user-input.dismiss"
        );
        assert_eq!(rename("c", "th", "New")["title"], "New");
        assert_eq!(
            archive("c", "th"),
            json!({"type": "thread.archive", "commandId": "c", "threadId": "th"})
        );
        let create = create_thread(
            "c",
            "th",
            "p",
            "T",
            &json!({"instanceId": "codex", "model": "m"}),
            "approval-required",
        );
        assert_eq!(create["projectId"], "p");
        assert_eq!(create["modelSelection"]["model"], "m");
        assert_eq!(create["branch"], Value::Null);
        assert_eq!(create["interactionMode"], "default");
    }

    #[test]
    fn scripts_look_in_the_documented_places() {
        assert!(DISCOVER.contains("userdata/server-runtime.json"));
        assert!(ISSUE_TOKEN.contains("auth session issue --token-only --label herdline"));
        assert!(ISSUE_TOKEN.contains("$HOME/.local/bin/t3"));
        assert!(ISSUE_TOKEN.contains("$HOME/.t3/bin/t3"));
        assert!(START.contains("serve --no-browser"));
        assert!(START.contains("setsid"));
    }
}
