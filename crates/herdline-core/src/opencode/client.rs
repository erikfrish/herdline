//! Minimal HTTP/1.1 + SSE client over [`Exec::connect`] to a loopback
//! OpenCode v2 server (`opencode serve --service`), plus service discovery.

use crate::{Error, Result, ssh::Exec, util::sh};
use base64::{Engine, engine::general_purpose::STANDARD};
use serde_json::{Value, json};
use std::{
    io::{BufRead, BufReader, Read, Write},
    net::Shutdown,
    os::unix::net::UnixStream,
    time::Duration,
};

/// Discovery timeout on the host.
const DISCOVER_TIMEOUT: Duration = Duration::from_secs(10);
/// REST call timeout over the tunnel.
const HTTP_TIMEOUT: Duration = Duration::from_secs(20);
/// Longest header, chunk-size or SSE line accepted.
const MAX_LINE: u64 = 64 * 1024;
/// Max REST response body size (8 MiB).
const MAX_BODY: usize = 8 * 1024 * 1024;

/// A live OpenCode v2 server found in `$HOME/.local/state/opencode/service*.json`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Endpoint {
    pub(crate) port: u16,
    pub(crate) password: Option<String>,
    pub(crate) pid: u32,
}

impl Endpoint {
    pub(crate) fn boot(&self) -> String {
        format!("oc-{}", self.pid)
    }

    fn auth_header(&self) -> Option<String> {
        self.password.as_deref().map(|pw| {
            let token = STANDARD.encode(format!("opencode:{pw}"));
            format!("Basic {token}")
        })
    }
}

/// Shell snippet that locates `opencode` (matching `server_start::Server::OpenCode`).
pub(crate) const FIND: &str = r#"oc=$(command -v opencode 2>/dev/null || true)
[ -x "$oc" ] || oc="$HOME/.opencode/bin/opencode"
[ -x "$oc" ] || oc="$HOME/.local/bin/opencode"
[ -x "$oc" ] || oc="/opt/homebrew/bin/opencode"
[ -x "$oc" ] || oc="/usr/local/bin/opencode""#;

/// Discover a live OpenCode v2 server on the host over `exec`.
pub(crate) fn discover(exec: &Exec) -> Result<Endpoint> {
    let script = format!(
        r#"{FIND}
if [ ! -x "$oc" ]; then
    echo "MISSING"
    exit 0
fi
python3 - <<'PY'
import glob, json, os, stat, urllib.parse

state = os.path.expanduser("~/.local/state/opencode")
files = sorted(glob.glob(os.path.join(state, "service*.json")))
live = []
for path in files:
    try:
        st = os.lstat(path)
        if st.st_uid != os.getuid() or not stat.S_ISREG(st.st_mode) or (st.st_mode & 0o077) != 0:
            continue
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
        pid = int(data.get("pid") or 0)
        if pid <= 0:
            continue
        os.kill(pid, 0)
        url = str(data.get("url") or "")
        parsed = urllib.parse.urlparse(url)
        if parsed.scheme != "http" or parsed.hostname not in ("127.0.0.1", "localhost", "::1") or not parsed.port:
            continue
        pw = data.get("password")
        live.append({{"port": int(parsed.port), "pid": pid, "password": pw if isinstance(pw, str) and pw else None}})
    except Exception:
        continue
if not live:
    print("NOT_RUNNING")
else:
    print("OK " + json.dumps(live[0]))
PY"#
    );
    let out = exec.run(sh(&script), DISCOVER_TIMEOUT, 16 * 1024)?;
    let line = String::from_utf8_lossy(&out.tail)
        .lines()
        .rev()
        .map(str::trim)
        .find(|l| !l.is_empty())
        .unwrap_or("")
        .to_owned();
    if line == "MISSING" {
        return Err(Error::OpenCodeMissing);
    }
    if let Some(rest) = line.strip_prefix("OK ") {
        let v: Value = serde_json::from_str(rest).map_err(|_| Error::BadReply)?;
        let port = v["port"]
            .as_u64()
            .and_then(|p| u16::try_from(p).ok())
            .ok_or(Error::BadReply)?;
        let pid = v["pid"]
            .as_u64()
            .and_then(|p| u32::try_from(p).ok())
            .ok_or(Error::BadReply)?;
        let password = v["password"].as_str().map(str::to_owned);
        return Ok(Endpoint {
            port,
            password,
            pid,
        });
    }
    Err(Error::OpenCodeNotRunning)
}

/// One HTTP/1.1 JSON response.
#[derive(Debug)]
pub(crate) struct HttpResponse {
    pub(crate) status: u16,
    pub(crate) body: Vec<u8>,
}

impl HttpResponse {
    pub(crate) fn json(&self) -> Result<Value> {
        if self.body.is_empty() {
            return Ok(json!({}));
        }
        serde_json::from_slice(&self.body).map_err(|_| Error::BadReply)
    }
}

/// Perform one HTTP/1.1 request to `endpoint` over `exec`.
pub(crate) fn request(
    exec: &Exec,
    endpoint: &Endpoint,
    method: &str,
    path: &str,
    body: Option<&Value>,
) -> Result<HttpResponse> {
    let mut stream = exec.connect(endpoint.port)?;
    let _ = stream.set_read_timeout(Some(HTTP_TIMEOUT));
    let _ = stream.set_write_timeout(Some(HTTP_TIMEOUT));
    let payload = match body {
        Some(v) => Some(serde_json::to_vec(v)?),
        None => None,
    };
    write_request(
        &mut stream,
        endpoint,
        method,
        path,
        payload.as_deref(),
        false,
    )?;
    let mut reader = BufReader::new(stream);
    read_response(&mut reader)
}

/// Open a persistent SSE stream (`GET /api/event`) to `endpoint` over `exec`.
pub(crate) fn open_sse(exec: &Exec, endpoint: &Endpoint) -> Result<BufReader<UnixStream>> {
    let mut stream = exec.connect(endpoint.port)?;
    let _ = stream.set_write_timeout(Some(HTTP_TIMEOUT));
    write_request(&mut stream, endpoint, "GET", "/api/event", None, true)?;
    let mut reader = BufReader::new(stream);
    let (status, _) = read_headers(&mut reader)?;
    if !(200..300).contains(&status) {
        let _ = reader.get_ref().shutdown(Shutdown::Both);
        return Err(Error::OpenCodeNotRunning);
    }
    Ok(reader)
}

fn write_request<W: Write>(
    out: &mut W,
    endpoint: &Endpoint,
    method: &str,
    path: &str,
    body: Option<&[u8]>,
    sse: bool,
) -> Result<()> {
    let mut head = format!(
        "{method} {path} HTTP/1.1\r\nHost: 127.0.0.1:{}\r\n",
        endpoint.port
    );
    if let Some(auth) = endpoint.auth_header() {
        head.push_str(&format!("Authorization: {auth}\r\n"));
    }
    if sse {
        head.push_str("Accept: text/event-stream\r\nConnection: keep-alive\r\n");
    } else {
        head.push_str("Accept: application/json\r\nConnection: close\r\n");
    }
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

/// `read_line` that fails on a line longer than [`MAX_LINE`].
fn read_line_bounded<R: BufRead>(reader: &mut R, line: &mut String) -> Result<usize> {
    let n = reader.by_ref().take(MAX_LINE).read_line(line)?;
    if n as u64 == MAX_LINE && !line.ends_with('\n') {
        return Err(Error::BadReply);
    }
    Ok(n)
}

fn read_headers<R: BufRead>(reader: &mut R) -> Result<(u16, Vec<(String, String)>)> {
    let mut status_line = String::new();
    if read_line_bounded(reader, &mut status_line)? == 0 {
        return Err(Error::SshClosed);
    }
    let status = status_line
        .split_whitespace()
        .nth(1)
        .and_then(|s| s.parse::<u16>().ok())
        .ok_or(Error::BadReply)?;
    let mut headers = Vec::new();
    loop {
        let mut line = String::new();
        if read_line_bounded(reader, &mut line)? == 0 {
            break;
        }
        let trimmed = line.trim_end_matches(['\r', '\n']);
        if trimmed.is_empty() {
            break;
        }
        if let Some((k, v)) = trimmed.split_once(':') {
            headers.push((k.trim().to_ascii_lowercase(), v.trim().to_owned()));
        }
    }
    Ok((status, headers))
}

pub(crate) fn read_response<R: BufRead>(reader: &mut R) -> Result<HttpResponse> {
    let (status, headers) = read_headers(reader)?;
    let chunked = headers
        .iter()
        .any(|(k, v)| k == "transfer-encoding" && v.to_ascii_lowercase().contains("chunked"));
    let content_length = headers
        .iter()
        .find(|(k, _)| k == "content-length")
        .and_then(|(_, v)| v.parse::<usize>().ok());

    let mut body = Vec::new();
    if chunked {
        loop {
            let mut size_line = String::new();
            if read_line_bounded(reader, &mut size_line)? == 0 {
                break;
            }
            let hex = size_line.trim().split(';').next().unwrap_or("").trim();
            let size = usize::from_str_radix(hex, 16).map_err(|_| Error::BadReply)?;
            if size == 0 {
                // consume trailing CRLF
                let mut trail = String::new();
                let _ = read_line_bounded(reader, &mut trail);
                break;
            }
            if body.len().saturating_add(size) > MAX_BODY {
                return Err(Error::BadReply);
            }
            let start = body.len();
            body.resize(start + size, 0);
            reader.read_exact(&mut body[start..])?;
            let mut crlf = [0u8; 2];
            let _ = reader.read_exact(&mut crlf);
        }
    } else if let Some(len) = content_length {
        if len > MAX_BODY {
            return Err(Error::BadReply);
        }
        body.resize(len, 0);
        reader.read_exact(&mut body)?;
    } else {
        reader.take(MAX_BODY as u64).read_to_end(&mut body)?;
    }
    Ok(HttpResponse { status, body })
}

/// Read the next SSE event's `data:` payload from `reader`. Returns `Ok(None)`
/// on clean EOF.
pub(crate) fn next_sse_data<R: BufRead>(reader: &mut R) -> Result<Option<String>> {
    let mut data = String::new();
    loop {
        let mut line = String::new();
        let n = read_line_bounded(reader, &mut line)?;
        if n == 0 {
            return Ok(if data.is_empty() { None } else { Some(data) });
        }
        let trimmed = line.trim_end_matches(['\r', '\n']);
        if trimmed.is_empty() {
            if !data.is_empty() {
                return Ok(Some(data));
            }
            continue;
        }
        if trimmed.starts_with(':') {
            continue;
        }
        if let Some(rest) = trimmed.strip_prefix("data:") {
            if !data.is_empty() {
                data.push('\n');
            }
            data.push_str(rest.strip_prefix(' ').unwrap_or(rest));
        }
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;
    use std::io::Cursor;

    #[test]
    fn parses_content_length_response() {
        let raw = b"HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 11\r\n\r\n{\"ok\":true}";
        let mut cursor = Cursor::new(&raw[..]);
        let res = read_response(&mut cursor).unwrap();
        assert_eq!(res.status, 200);
        assert_eq!(res.json().unwrap(), json!({"ok": true}));
    }

    #[test]
    fn parses_chunked_response() {
        let raw = b"HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n6\r\n{\"a\":1\r\n1\r\n}\r\n0\r\n\r\n";
        let mut cursor = Cursor::new(&raw[..]);
        let res = read_response(&mut cursor).unwrap();
        assert_eq!(res.status, 200);
        assert_eq!(res.json().unwrap(), json!({"a": 1}));
    }

    #[test]
    fn parses_sse_events() {
        let raw = b": keepalive\n\nevent: message\ndata: {\"type\":\"session.updated\"}\n\ndata: line1\ndata: line2\n\n";
        let mut cursor = Cursor::new(&raw[..]);
        assert_eq!(
            next_sse_data(&mut cursor).unwrap().as_deref(),
            Some("{\"type\":\"session.updated\"}")
        );
        assert_eq!(
            next_sse_data(&mut cursor).unwrap().as_deref(),
            Some("line1\nline2")
        );
        assert_eq!(next_sse_data(&mut cursor).unwrap(), None);
    }
}
