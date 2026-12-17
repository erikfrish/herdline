//! Hex (https://anoma.ly/hex) local dictation on the host: its status and
//! models, its install, and the transcription of audio the phone recorded.
//! Everything runs through the host's `hex` CLI over the SSH exec channel.

use crate::{Result, ssh::Exec};
use herdr_client::shell_quote;
use serde_json::{Value, json};
use std::time::Duration;

/// Sets `HEX` to the host's `hex` binary, or to nothing.
const HEX_FIND: &str = r#"HEX=$(command -v hex 2>/dev/null)
if [ -z "$HEX" ]; then
  for p in "$HOME/.local/bin/hex" /opt/homebrew/bin/hex /usr/local/bin/hex /Applications/Hex.app/Contents/MacOS/hex; do
    if [ -x "$p" ]; then HEX=$p; break; fi
  done
fi
"#;

const STATUS_WAIT: Duration = Duration::from_secs(15);
const USE_WAIT: Duration = Duration::from_secs(30);
const INSTALL_WAIT: Duration = Duration::from_secs(600);
const TRANSCRIBE_WAIT: Duration = Duration::from_secs(120);
const ROOM: usize = 256 * 1024;
const MAX_WAV: usize = 12 * 1024 * 1024;
const NO_SPEECH: u32 = 4;
const NOT_INSTALLED: u32 = 127;
const NO_BREW: u32 = 20;
const UNSUPPORTED: u32 = 21;

/// A model id Hex lists: letters, digits, `.`, `_` and `-`.
pub fn valid_model_id(id: &str) -> bool {
    (1..=128).contains(&id.len())
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
}

fn sh(script: &str) -> String {
    format!("sh -c {}", shell_quote(script))
}

fn failure(code: &str, message: &str) -> String {
    json!({"ok": false, "code": code, "message": message}).to_string()
}

/// The JSON object a command printed: the whole text, else its last JSON line.
fn json_of(text: &str) -> Option<Value> {
    let text = text.trim();
    serde_json::from_str(text).ok().or_else(|| {
        text.lines()
            .rev()
            .filter(|line| line.trim_start().starts_with('{'))
            .find_map(|line| serde_json::from_str(line.trim()).ok())
    })
}

fn text_of(tail: &[u8]) -> String {
    String::from_utf8_lossy(tail).into_owned()
}

/// The last `max` characters of `text`, trimmed.
fn tail_of(text: &str, max: usize) -> &str {
    let text = text.trim();
    let skip = text.chars().count().saturating_sub(max);
    match text.char_indices().nth(skip) {
        Some((at, _)) => &text[at..],
        None => text,
    }
}

fn message_of(parsed: Option<&Value>, text: &str) -> String {
    let said = parsed
        .and_then(|v| v.get("message").or_else(|| v.get("error")))
        .and_then(Value::as_str)
        .filter(|m| !m.trim().is_empty());
    match said {
        Some(message) => message.to_string(),
        None => match tail_of(text, 400) {
            "" => "Hex failed without a message.".to_string(),
            tail => tail.to_string(),
        },
    }
}

/// Hex's installed state, version and models on the host.
pub fn status(exec: &Exec) -> Result<String> {
    let script = format!(
        r#"{HEX_FIND}echo "OS=$(uname -s)"
if command -v brew >/dev/null 2>&1 || [ -x /opt/homebrew/bin/brew ] || [ -x /usr/local/bin/brew ]; then echo BREW=1; else echo BREW=0; fi
echo "HEX=$HEX"
if [ -n "$HEX" ]; then
  echo "VER=$("$HEX" --version 2>/dev/null | head -n 1)"
  echo MODELS_JSON
  "$HEX" model list --json 2>/dev/null
fi
"#
    );
    let output = exec.run(sh(&script), STATUS_WAIT, ROOM)?;
    Ok(parse_status_output(
        output.exit_status,
        &text_of(&output.tail),
    ))
}

fn parse_status_output(exit: Option<u32>, text: &str) -> String {
    if exit != Some(0) {
        return failure("failed", &message_of(None, text));
    }
    let (head, models) = match text.split_once("MODELS_JSON") {
        Some((head, models)) => (head, Some(models)),
        None => (text, None),
    };
    let field = |name: &str| {
        head.lines()
            .find_map(|line| line.strip_prefix(name))
            .map(str::trim)
            .unwrap_or("")
    };
    let os = match field("OS=") {
        "Linux" => "linux",
        "Darwin" => "macos",
        _ => "other",
    };
    let has_brew = field("BREW=") == "1";
    if field("HEX=").is_empty() {
        return json!({
            "ok": true, "installed": false, "os": os, "has_brew": has_brew,
            "version": null, "selected_model": null, "models": [],
        })
        .to_string();
    }
    let version = match field("VER=") {
        "" => Value::Null,
        version => json!(version),
    };
    let Some(listed) = models.and_then(json_of) else {
        return failure("failed", "Hex did not list its models.");
    };
    let mut selected = Value::Null;
    let models: Vec<Value> = listed
        .get("models")
        .and_then(Value::as_array)
        .map(|all| {
            all.iter()
                .map(|m| {
                    let is = m.get("selected").and_then(Value::as_bool) == Some(true);
                    if is && selected.is_null() {
                        selected = m.get("id").cloned().unwrap_or(Value::Null);
                    }
                    json!({
                        "id": m.get("id").and_then(Value::as_str).unwrap_or(""),
                        "name": m.get("name").and_then(Value::as_str).unwrap_or(""),
                        "size": m.get("size").and_then(Value::as_str).unwrap_or(""),
                        "installed": m.get("installed").and_then(Value::as_bool) == Some(true),
                        "selected": is,
                        "languages": m.get("languages").and_then(Value::as_array).map_or(0, Vec::len),
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    json!({
        "ok": true, "installed": true, "os": os, "version": version,
        "selected_model": selected, "models": models,
    })
    .to_string()
}

fn model_command(exec: &Exec, verb: &str, model: &str, wait: Duration) -> Result<String> {
    if !valid_model_id(model) {
        return Ok(failure("bad_model", "The model id is not valid."));
    }
    let script = format!(
        "{HEX_FIND}[ -n \"$HEX\" ] || exit {NOT_INSTALLED}\n\"$HEX\" model {verb} {} --json\n",
        shell_quote(model)
    );
    let output = exec.run(sh(&script), wait, ROOM)?;
    Ok(parse_model_output(
        output.exit_status,
        &text_of(&output.tail),
        model,
    ))
}

fn parse_model_output(exit: Option<u32>, text: &str, model: &str) -> String {
    let parsed = json_of(text);
    let errored = parsed
        .as_ref()
        .and_then(|v| v.get("status"))
        .and_then(Value::as_str)
        == Some("error");
    match exit {
        Some(0) if !errored => json!({"ok": true, "model": model}).to_string(),
        Some(NOT_INSTALLED) => failure("not_installed", "Hex is not installed on the host."),
        _ => failure("failed", &message_of(parsed.as_ref(), text)),
    }
}

/// Switches Hex to the installed model `model`.
pub fn use_model(exec: &Exec, model: &str) -> Result<String> {
    model_command(exec, "use", model, USE_WAIT)
}

/// Downloads the model `model` and switches Hex to it.
pub fn install_model(exec: &Exec, model: &str) -> Result<String> {
    model_command(exec, "install", model, INSTALL_WAIT)
}

/// Installs Hex on a Linux host, or on a macOS host with Homebrew.
pub fn install(exec: &Exec) -> Result<String> {
    let script = format!(
        r#"PATH="$PATH:/opt/homebrew/bin:/usr/local/bin"
case "$(uname -s)" in
  Linux)
    export PATH="$PATH:$HOME/.local/bin"
    f="$(mktemp)" || exit 1
    trap 'rm -f "$f"' EXIT
    curl -fsSL https://anoma.ly/hex/install-linux.sh -o "$f" && sh "$f" && hex --version >/dev/null 2>&1 && hex status --json >/dev/null 2>&1 && (hex settings set labs.api_processing true >/dev/null 2>&1 || true) ;;
  Darwin)
    command -v brew >/dev/null 2>&1 || exit {NO_BREW}
    brew install --cask anomalyco/tap/hex && mkdir -p "$HOME/.local/bin" && ln -sf /Applications/Hex.app/Contents/MacOS/hex "$HOME/.local/bin/hex" && ("$HOME/.local/bin/hex" settings set labs.api_processing true >/dev/null 2>&1 || true) ;;
  *) exit {UNSUPPORTED} ;;
esac
"#
    );
    let output = exec.run(sh(&script), INSTALL_WAIT, ROOM)?;
    Ok(parse_install_output(
        output.exit_status,
        &text_of(&output.tail),
    ))
}

fn parse_install_output(exit: Option<u32>, text: &str) -> String {
    let (code, message) = match exit {
        Some(0) => return json!({"ok": true, "output": text}).to_string(),
        Some(NO_BREW) => ("no_brew", "Homebrew is not installed on the host."),
        Some(UNSUPPORTED) => ("unsupported_os", "Hex installs only on Linux and macOS."),
        _ => ("failed", "The Hex install failed."),
    };
    json!({"ok": false, "code": code, "message": message, "output": text}).to_string()
}

/// The text Hex recognizes in `wav`, a WAV recording.
///
/// When the host's Hex app is running with `labs.api_processing` enabled, this posts the WAV to
/// Hex's local API with `process=global` so the host's Global mode (vocabulary, AI rewrite,
/// transformations) applies identically to desktop dictation. Otherwise it falls back to
/// `hex transcribe "$f" --json`.
pub fn transcribe(exec: &Exec, wav: &[u8]) -> Result<String> {
    if wav.is_empty() || wav.len() > MAX_WAV {
        return Ok(failure("bad_audio", "The recording is empty or too long."));
    }
    let script = format!(
        r#"f=$(mktemp "${{TMPDIR:-/tmp}}/herdline-hex-XXXXXX.wav") || exit 1
trap 'rm -f "$f"' EXIT
cat > "$f"
if command -v python3 >/dev/null 2>&1; then
  python3 - "$f" <<'PY'
import json, os, sys, urllib.parse, urllib.request

wav_path = sys.argv[1]
home = os.path.expanduser("~")
xdg_data = os.environ.get("XDG_DATA_HOME") or os.path.join(home, ".local", "share")
dirs = [
    os.path.join(xdg_data, "hex"),
    os.path.join(home, "Library", "Application Support", "Hex"),
    os.path.join(home, "Library", "Application Support", "com.kitlangton.Hex"),
]
api = None
data_dir = None
for d in dirs:
    p = os.path.join(d, "local-api.json")
    if os.path.isfile(p):
        try:
            api = json.load(open(p))
            data_dir = d
            break
        except Exception:
            pass
if not api or not api.get("port") or not api.get("token"):
    sys.exit(2)

base = f"http://127.0.0.1:{{api['port']}}"
hdrs = {{"Authorization": f"Bearer {{api['token']}}"}}
try:
    with urllib.request.urlopen(urllib.request.Request(base + "/capabilities", headers=hdrs), timeout=2) as r:
        caps = json.loads(r.read().decode("utf-8", "replace"))
except Exception:
    sys.exit(2)

if not caps.get("outputProcessing"):
    sys.exit(2)

model = ""
lang = "auto"
sp = os.path.join(data_dir, "settings.json")
if os.path.isfile(sp):
    try:
        s = json.load(open(sp))
        model = str(s.get("selected_model") or "")
        lang = str(s.get("transcription_language") or s.get("language") or "auto")
    except Exception:
        pass
if not model:
    sys.exit(2)

qs = urllib.parse.urlencode({{"model": model, "language": lang, "process": "global"}})
try:
    data = open(wav_path, "rb").read()
    req = urllib.request.Request(
        f"{{base}}/transcriptions?{{qs}}",
        data=data,
        headers={{**hdrs, "Content-Type": "audio/wav"}},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=110) as r:
        res = json.loads(r.read().decode("utf-8", "replace"))
except Exception:
    sys.exit(2)

text = (res.get("processed") if isinstance(res.get("processed"), str) and res.get("processed").strip() else res.get("transcript") or "").strip()
if not text:
    sys.exit({NO_SPEECH})
print(json.dumps({{"text": text}}))
sys.exit(0)
PY
  rc=$?
  if [ "$rc" -eq 0 ] || [ "$rc" -eq {NO_SPEECH} ]; then
    exit "$rc"
  fi
fi
{HEX_FIND}[ -n "$HEX" ] || exit {NOT_INSTALLED}
"$HEX" transcribe "$f" --json 2>/dev/null
"#
    );
    let output = exec.run_stdin(sh(&script), wav.to_vec(), TRANSCRIBE_WAIT, ROOM)?;
    Ok(parse_transcribe_output(
        output.exit_status,
        &text_of(&output.tail),
    ))
}

fn parse_transcribe_output(exit: Option<u32>, text: &str) -> String {
    let parsed = json_of(text);
    match exit {
        Some(0) => {
            let said = match parsed.as_ref().and_then(|v| {
                v.get("processed")
                    .or_else(|| v.get("text"))
                    .or_else(|| v.get("transcript"))
            }) {
                Some(Value::String(said)) => said.trim().to_string(),
                _ if parsed.is_some() => String::new(),
                _ => text.trim().to_string(),
            };
            json!({"ok": true, "text": said}).to_string()
        }
        Some(NO_SPEECH) => failure("no_speech", "Hex heard no speech."),
        Some(NOT_INSTALLED) => failure("not_installed", "Hex is not installed on the host."),
        _ => failure("failed", &message_of(parsed.as_ref(), text)),
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    fn parse(text: String) -> Value {
        serde_json::from_str(&text).unwrap()
    }

    #[test]
    fn model_ids_are_plain_words() {
        assert!(valid_model_id("orukeet"));
        assert!(valid_model_id("whisper-large_v3.5"));
        assert!(!valid_model_id(""));
        assert!(!valid_model_id("a b"));
        assert!(!valid_model_id("a;rm"));
        assert!(!valid_model_id("$(x)"));
        assert!(!valid_model_id(&"a".repeat(129)));
    }

    #[test]
    fn status_of_an_installed_linux_host() {
        let text = "OS=Linux\nBREW=0\nHEX=/home/u/.local/bin/hex\nVER=hex 3.8.1\nMODELS_JSON\n\
            {\"version\":6,\"status\":\"models\",\"models\":[\
            {\"id\":\"orukeet\",\"name\":\"Orukeet\",\"size\":\"739 MB\",\"installed\":true,\"selected\":true,\"languages\":[\"en\",\"de\"]},\
            {\"id\":\"tiny\",\"name\":\"Tiny\",\"size\":\"40 MB\",\"installed\":false,\"selected\":false,\"languages\":[\"en\"]}]}\n";
        let v = parse(parse_status_output(Some(0), text));
        assert_eq!(true, v["ok"]);
        assert_eq!(true, v["installed"]);
        assert_eq!("linux", v["os"]);
        assert_eq!("hex 3.8.1", v["version"]);
        assert_eq!("orukeet", v["selected_model"]);
        assert_eq!(2, v["models"].as_array().unwrap().len());
        assert_eq!(2, v["models"][0]["languages"]);
        assert_eq!(true, v["models"][0]["selected"]);
        assert_eq!(false, v["models"][1]["installed"]);
    }

    #[test]
    fn status_of_a_mac_without_hex() {
        let v = parse(parse_status_output(Some(0), "OS=Darwin\nBREW=1\nHEX=\n"));
        assert_eq!(true, v["ok"]);
        assert_eq!(false, v["installed"]);
        assert_eq!("macos", v["os"]);
        assert_eq!(true, v["has_brew"]);
        assert!(v["version"].is_null());
        assert!(v["selected_model"].is_null());
        assert!(v["models"].as_array().unwrap().is_empty());
    }

    #[test]
    fn transcribe_reads_text_from_json_or_plain() {
        let v = parse(parse_transcribe_output(
            Some(0),
            "{\"text\":\" hello there \"}\n",
        ));
        assert_eq!(json!({"ok": true, "text": "hello there"}), v);
        let v = parse(parse_transcribe_output(Some(0), "plain words\n"));
        assert_eq!("plain words", v["text"]);
    }

    #[test]
    fn transcribe_maps_exit_codes() {
        let none = "{\"status\":\"error\",\"code\":\"no-speech\"}";
        let v = parse(parse_transcribe_output(Some(4), none));
        assert_eq!("no_speech", v["code"]);
        let v = parse(parse_transcribe_output(Some(127), ""));
        assert_eq!("not_installed", v["code"]);
        let v = parse(parse_transcribe_output(
            Some(1),
            "{\"status\":\"error\",\"message\":\"model missing\"}",
        ));
        assert_eq!(false, v["ok"]);
        assert_eq!("failed", v["code"]);
        assert_eq!("model missing", v["message"]);
    }
}
