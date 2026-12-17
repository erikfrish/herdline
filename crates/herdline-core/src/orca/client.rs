//! Orca's wire: discovery of its runtime file over SSH exec, then NDJSON
//! JSON-RPC on its Unix socket (`Exec::connect_socket`), one short connection
//! per call. Mutating `agentSession.*` calls carry an envelope with a durable
//! operation id and a sha256 fingerprint of their fields.

use crate::{Error, Result, ssh::Exec, util::sh};
use serde_json::{Value, json};
use std::{
    io::{BufRead, BufReader, Read, Write},
    time::Duration,
};

const DISCOVER_TIMEOUT: Duration = Duration::from_secs(10);
const IO_TIMEOUT: Duration = Duration::from_secs(20);
const MAX_LINE: u64 = 16 * 1024 * 1024;

pub(crate) const NOT_RUNNING: &str = "orca_not_running";
pub(crate) const UNAUTHORIZED: &str = "orca_unauthorized";
pub(crate) const REJECTED: &str = "orca_rejected";

pub(crate) fn backend_error(kind: &str, message: impl Into<String>) -> Error {
    Error::Backend(kind.to_owned(), message.into())
}

pub(crate) fn is_kind(error: &Error, wanted: &str) -> bool {
    matches!(error, Error::Backend(kind, _) if kind == wanted)
}

/// A live Orca runtime: its control socket on the host and the auth token.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Endpoint {
    pub(crate) socket: String,
    pub(crate) token: String,
    pub(crate) pid: u32,
}

impl Endpoint {
    pub(crate) fn boot(&self) -> String {
        format!("orca-{}", self.pid)
    }
}

/// The runtime file's endpoint, or `None` when it names no socket or token.
pub(crate) fn parse_runtime(text: &str) -> Option<Endpoint> {
    let v: Value = serde_json::from_str(text).ok()?;
    let socket = v["socketPath"]
        .as_str()
        .or_else(|| {
            v["transports"]
                .as_array()?
                .iter()
                .find(|t| t["kind"] == "unix")?["endpoint"]
                .as_str()
        })
        .filter(|s| !s.is_empty())?;
    Some(Endpoint {
        socket: socket.to_owned(),
        token: v["authToken"]
            .as_str()
            .filter(|t| !t.is_empty())?
            .to_owned(),
        pid: u32::try_from(v["pid"].as_u64()?).ok()?,
    })
}

/// Read Orca's runtime file on the host and check its process is alive.
pub(crate) fn discover(exec: &Exec) -> Result<Endpoint> {
    let out = exec.run(
        sh(r#"cat "$HOME/.config/orca/orca-runtime.json" 2>/dev/null"#),
        DISCOVER_TIMEOUT,
        64 * 1024,
    )?;
    let missing = || backend_error(NOT_RUNNING, "no Orca runtime file on the host");
    let ep = parse_runtime(&String::from_utf8_lossy(&out.tail)).ok_or_else(missing)?;
    let alive = exec.run(
        sh(&format!("kill -0 {} 2>/dev/null && echo ALIVE", ep.pid)),
        DISCOVER_TIMEOUT,
        64,
    )?;
    if !String::from_utf8_lossy(&alive.tail).contains("ALIVE") {
        return Err(backend_error(
            NOT_RUNNING,
            "the Orca runtime process is gone",
        ));
    }
    Ok(ep)
}

/// Starts a headless Orca (`orca-ide serve`) detached from the SSH command,
/// then waits for a live runtime file; the script body for `/bin/sh -c`.
pub(crate) const START: &str = r#"o=$(command -v orca-ide 2>/dev/null || true)
[ -x "$o" ] || o=/opt/stably-orca/resources/bin/orca-ide
[ -x "$o" ] || o=/opt/homebrew/bin/orca-ide
[ -x "$o" ] || o=/usr/local/bin/orca-ide
[ -x "$o" ] || o=/Applications/Orca.app/Contents/Resources/bin/orca-ide
[ -x "$o" ] || { echo "orca-ide is not installed here" >&2; exit 127; }
f="$HOME/.config/orca/orca-runtime.json"
if command -v systemd-run >/dev/null 2>&1 && systemctl --user show-environment >/dev/null 2>&1; then
    systemd-run --user --quiet --collect --unit "herdline-orca-$(date +%s)" "$o" serve --no-pairing </dev/null >/dev/null 2>&1 \
        || { if command -v setsid >/dev/null 2>&1; then nohup setsid "$o" serve --no-pairing </dev/null >/dev/null 2>&1 & else nohup "$o" serve --no-pairing </dev/null >/dev/null 2>&1 & fi; }
elif command -v setsid >/dev/null 2>&1; then
    nohup setsid "$o" serve --no-pairing </dev/null >/dev/null 2>&1 &
else
    nohup "$o" serve --no-pairing </dev/null >/dev/null 2>&1 &
fi
i=0
while [ $i -lt 150 ]; do
    if [ -f "$f" ]; then
        pid=$(sed -n 's/.*"pid"[[:space:]]*:[[:space:]]*\([0-9][0-9]*\).*/\1/p' "$f" | head -n 1)
        [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null && { echo "Orca started"; exit 0; }
    fi
    sleep 0.1
    i=$((i + 1))
done
echo "Orca did not publish a live orca-runtime.json" >&2
exit 1"#;

/// One request line, newline included.
pub(crate) fn frame(id: &str, method: &str, params: &Value, token: &str) -> Vec<u8> {
    let mut line = json!({"id": id, "method": method, "params": params, "authToken": token})
        .to_string()
        .into_bytes();
    line.push(b'\n');
    line
}

/// The `result` of the reply line for `id`; an error reply is a typed error.
pub(crate) fn parse_reply(line: &str, id: &str) -> Result<Option<Value>> {
    let v: Value = serde_json::from_str(line).map_err(|_| Error::BadReply)?;
    if v["id"] != id {
        return Ok(None);
    }
    if v["ok"] == false || v.get("error").is_some_and(|e| !e.is_null()) {
        let error = &v["error"];
        let message = error["message"].as_str().unwrap_or("rejected").to_owned();
        let kind = match error["code"].as_str() {
            Some("unauthorized") => UNAUTHORIZED,
            _ => REJECTED,
        };
        return Err(backend_error(kind, message));
    }
    Ok(Some(v["result"].clone()))
}

pub(crate) fn call_over<R: BufRead, W: Write>(
    reader: &mut R,
    writer: &mut W,
    ep: &Endpoint,
    id: &str,
    method: &str,
    params: &Value,
) -> Result<Value> {
    writer.write_all(&frame(id, method, params, &ep.token))?;
    writer.flush()?;
    loop {
        let mut line = String::new();
        if reader.by_ref().take(MAX_LINE).read_line(&mut line)? == 0 {
            return Err(Error::SshClosed);
        }
        if let Some(result) = parse_reply(line.trim(), id)? {
            return Ok(result);
        }
    }
}

/// One call on a fresh socket connection, closed when it answers.
pub(crate) fn call(exec: &Exec, ep: &Endpoint, method: &str, params: &Value) -> Result<Value> {
    let (stream, _) = exec.connect_socket(&ep.socket)?;
    let _ = stream.set_read_timeout(Some(IO_TIMEOUT));
    let _ = stream.set_write_timeout(Some(IO_TIMEOUT));
    let mut writer = stream.try_clone()?;
    let result = call_over(
        &mut BufReader::new(&stream),
        &mut writer,
        ep,
        "1",
        method,
        params,
    );
    let _ = stream.shutdown(std::net::Shutdown::Both);
    result
}

/// JSON with sorted keys and no nulls, as Orca fingerprints it.
fn canonical(v: &Value) -> String {
    match v {
        Value::Object(m) => {
            let mut keys: Vec<_> = m.iter().filter(|(_, v)| !v.is_null()).collect();
            keys.sort_by(|a, b| a.0.cmp(b.0));
            let body: Vec<String> = keys
                .iter()
                .map(|(k, v)| format!("{}:{}", Value::from(k.as_str()), canonical(v)))
                .collect();
            format!("{{{}}}", body.join(","))
        }
        Value::Array(a) => format!(
            "[{}]",
            a.iter().map(canonical).collect::<Vec<_>>().join(",")
        ),
        other => other.to_string(),
    }
}

pub(crate) fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

/// `<13-digit ms>-<32 hex>`, the form Orca requires of an operation id.
pub(crate) fn operation_id(now_ms: u64) -> Result<String> {
    let mut raw = [0u8; 16];
    getrandom::fill(&mut raw).map_err(Error::Random)?;
    Ok(format!("{now_ms:013}-{}", hex(&raw)))
}

/// A random v4 UUID, for a new chat's session id.
pub(crate) fn uuid() -> Result<String> {
    let mut b = [0u8; 16];
    getrandom::fill(&mut b).map_err(Error::Random)?;
    b[6] = b[6] & 0x0f | 0x40;
    b[8] = b[8] & 0x3f | 0x80;
    let h = hex(&b);
    Ok(format!(
        "{}-{}-{}-{}-{}",
        &h[..8],
        &h[8..12],
        &h[12..16],
        &h[16..20],
        &h[20..]
    ))
}

fn now_ms() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_or(0, |d| u64::try_from(d.as_millis()).unwrap_or(0))
}

/// Params for a mutating `agentSession.*` call: the envelope plus `fields`.
/// `fence` is the session's runtime fence (`None` for a create).
pub(crate) fn envelope(
    method: &str,
    session: &str,
    fence: Option<u64>,
    fields: Value,
) -> Result<Value> {
    let print = hex(&sha256(
        canonical(&json!({"method": method, "sessionId": session, "fields": fields})).as_bytes(),
    ));
    let mut params = fields;
    params["envelope"] = json!({
        "sessionId": session,
        "clientOperationId": operation_id(now_ms())?,
        "expectedRuntimeFence": fence,
        "payloadFingerprint": print,
    });
    Ok(params)
}

pub(crate) fn sha256(data: &[u8]) -> [u8; 32] {
    const K: [u32; 64] = [
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4,
        0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe,
        0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f,
        0x4a7484aa, 0x5cb0a9dc, 0x76f988da, 0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7,
        0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc,
        0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b,
        0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070, 0x19a4c116,
        0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7,
        0xc67178f2,
    ];
    let mut h: [u32; 8] = [
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab,
        0x5be0cd19,
    ];
    let mut msg = data.to_vec();
    msg.push(0x80);
    while msg.len() % 64 != 56 {
        msg.push(0);
    }
    msg.extend(((data.len() as u64) * 8).to_be_bytes());
    for chunk in msg.chunks_exact(64) {
        let mut w = [0u32; 64];
        for (i, word) in chunk.chunks_exact(4).enumerate() {
            w[i] = u32::from_be_bytes([word[0], word[1], word[2], word[3]]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16]
                .wrapping_add(s0)
                .wrapping_add(w[i - 7])
                .wrapping_add(s1);
        }
        let mut v = h;
        for i in 0..64 {
            let s1 = v[4].rotate_right(6) ^ v[4].rotate_right(11) ^ v[4].rotate_right(25);
            let ch = (v[4] & v[5]) ^ (!v[4] & v[6]);
            let t1 = v[7]
                .wrapping_add(s1)
                .wrapping_add(ch)
                .wrapping_add(K[i])
                .wrapping_add(w[i]);
            let s0 = v[0].rotate_right(2) ^ v[0].rotate_right(13) ^ v[0].rotate_right(22);
            let maj = (v[0] & v[1]) ^ (v[0] & v[2]) ^ (v[1] & v[2]);
            let t2 = s0.wrapping_add(maj);
            v = [
                t1.wrapping_add(t2),
                v[0],
                v[1],
                v[2],
                v[3].wrapping_add(t1),
                v[4],
                v[5],
                v[6],
            ];
        }
        for (a, b) in h.iter_mut().zip(v) {
            *a = a.wrapping_add(b);
        }
    }
    let mut out = [0u8; 32];
    for (i, word) in h.iter().enumerate() {
        out[i * 4..i * 4 + 4].copy_from_slice(&word.to_be_bytes());
    }
    out
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;
    use std::io::Cursor;

    fn ep() -> Endpoint {
        Endpoint {
            socket: "/s".into(),
            token: "tok".into(),
            pid: 7,
        }
    }

    #[test]
    fn sha256_matches_known_vectors() {
        assert_eq!(
            hex(&sha256(b"abc")),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
        assert_eq!(
            hex(&sha256(&[b'a'; 100])),
            "2816597888e4a0d3a36b82b83316ab32680eb8f00f8cd3b904d681246d285a0e"
        );
    }

    #[test]
    fn fingerprint_canonical_form_sorts_and_drops_nulls() {
        let v = json!({"b": 1, "a": {"z": null, "y": [true, "x"]}});
        assert_eq!(canonical(&v), r#"{"a":{"y":[true,"x"]},"b":1}"#);
    }

    #[test]
    fn envelope_carries_a_valid_operation_id_and_fingerprint() {
        let p = envelope("agentSession.cancel", "s1", Some(3), json!({})).unwrap();
        let e = &p["envelope"];
        assert_eq!(e["sessionId"], "s1");
        assert_eq!(e["expectedRuntimeFence"], 3);
        let op = e["clientOperationId"].as_str().unwrap();
        let (ms, rnd) = op.split_once('-').unwrap();
        assert_eq!((ms.len(), rnd.len()), (13, 32));
        assert_eq!(e["payloadFingerprint"].as_str().unwrap().len(), 64);
        let c = envelope("agentSession.create", "s1", None, json!({"agent": "omp"})).unwrap();
        assert!(c["envelope"]["expectedRuntimeFence"].is_null());
        assert_eq!(c["agent"], "omp");
    }

    #[test]
    fn uuid_is_v4_shaped() {
        let u = uuid().unwrap();
        assert_eq!(u.len(), 36);
        assert_eq!(&u[14..15], "4");
    }

    #[test]
    fn runtime_file_gives_socket_token_and_pid() {
        let flat = r#"{"pid":5,"socketPath":"/a.sock","authToken":"t"}"#;
        assert_eq!(
            parse_runtime(flat).unwrap(),
            Endpoint {
                socket: "/a.sock".into(),
                token: "t".into(),
                pid: 5
            }
        );
        let nested = r#"{"pid":5,"authToken":"t","transports":[{"kind":"websocket","endpoint":"ws://x"},{"kind":"unix","endpoint":"/b.sock"}]}"#;
        assert_eq!(parse_runtime(nested).unwrap().socket, "/b.sock");
        assert!(parse_runtime(r#"{"pid":5,"authToken":"t"}"#).is_none());
        assert!(parse_runtime("garbage").is_none());
    }

    #[test]
    fn request_is_one_ndjson_line() {
        let line = frame("1", "repo.list", &json!({}), "tok");
        assert_eq!(*line.last().unwrap(), b'\n');
        let v: Value = serde_json::from_slice(&line).unwrap();
        assert_eq!(
            v,
            json!({"id": "1", "method": "repo.list", "params": {}, "authToken": "tok"})
        );
        assert_eq!(line.iter().filter(|b| **b == b'\n').count(), 1);
    }

    #[test]
    fn reply_is_matched_by_id_and_errors_are_typed() {
        let wire = concat!(
            r#"{"id":"other","ok":true,"result":1}"#,
            "\n",
            r#"{"id":"1","ok":true,"result":{"repos":[]},"_meta":{}}"#,
            "\n",
        );
        let mut out = Vec::new();
        let got = call_over(
            &mut Cursor::new(wire),
            &mut out,
            &ep(),
            "1",
            "repo.list",
            &json!({}),
        )
        .unwrap();
        assert_eq!(got, json!({"repos": []}));
        assert!(String::from_utf8(out).unwrap().ends_with('\n'));

        let bad = r#"{"id":"1","ok":false,"error":{"code":"unauthorized","message":"Invalid auth token"}}"#;
        let err = call_over(
            &mut Cursor::new(format!("{bad}\n")),
            &mut Vec::new(),
            &ep(),
            "1",
            "x",
            &json!({}),
        )
        .unwrap_err();
        assert!(is_kind(&err, UNAUTHORIZED));
        let bad = r#"{"id":"1","ok":false,"error":{"code":"invalid_argument","message":"no"}}"#;
        let err = call_over(
            &mut Cursor::new(format!("{bad}\n")),
            &mut Vec::new(),
            &ep(),
            "1",
            "x",
            &json!({}),
        )
        .unwrap_err();
        assert!(matches!(err, Error::Backend(k, m) if k == REJECTED && m == "no"));
    }

    #[test]
    fn a_closed_socket_is_ssh_closed() {
        let err = call_over(
            &mut Cursor::new(""),
            &mut Vec::new(),
            &ep(),
            "1",
            "x",
            &json!({}),
        )
        .unwrap_err();
        assert!(matches!(err, Error::SshClosed));
    }
}
