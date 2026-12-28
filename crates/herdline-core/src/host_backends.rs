//! One read-only SSH probe that checks which Herdline-supported backends are
//! installed or currently running on the host of an already-connected route.
//! Used right after a host connects so the app can offer to add the host's
//! other orchestrators (herdr-core, Herdr, Tern, OpenCode, T3 Code, Orca) in
//! one checklist without extra SSH logins.

use crate::{
    Result,
    ssh::Exec,
    util::{find_herdr, sh},
};
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::time::Duration;

const TIMEOUT: Duration = Duration::from_secs(8);
const OUTPUT_LIMIT: usize = 8 * 1024;

/// One backend discovered on the remote host.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DiscoveredBackend {
    /// Wire backend key (`herdr`, `herdr_core`, `tern`, `opencode`, `t3code`, `orca`).
    pub backend: String,
    pub installed: bool,
    pub running: bool,
}

/// Shell script that probes all six supported backends in one fast read-only
/// pass and prints `KEY installed running` (1 or 0) lines.
pub(crate) fn probe_script() -> String {
    format!(
        r#"set +e
{find_herdr}
herdr_i=0; herdr_r=0
if [ -n "$herdr" ] && [ -x "$herdr" ]; then
    herdr_i=1
    "$herdr" list-sessions >/dev/null 2>&1 && herdr_r=1
fi
printf 'herdr %d %d\n' "$herdr_i" "$herdr_r"

hc=$(command -v herdr-core 2>/dev/null || true)
[ -x "$hc" ] || hc="$HOME/.local/bin/herdr-core"
[ -x "$hc" ] || hc="/opt/homebrew/bin/herdr-core"
[ -x "$hc" ] || hc="/usr/local/bin/herdr-core"
hc_i=0; hc_r=0
if [ -x "$hc" ]; then
    hc_i=1
    rt="${{XDG_RUNTIME_DIR:-}}"
    [ -n "$rt" ] || {{ [ -d "/run/user/$(id -u)" ] && rt="/run/user/$(id -u)"; }}
    st="${{XDG_STATE_HOME:-$HOME/.local/state}}"
    for s in "${{HC_SOCKET:-}}" "$rt/herdr-core/default.sock" "$rt/herdr-core"/*.sock "$st/herdr-core/default.sock" "$st/herdr-core"/*.sock; do
        [ -n "$s" ] && [ -S "$s" ] && {{ hc_r=1; break; }}
    done
fi
printf 'herdr_core %d %d\n' "$hc_i" "$hc_r"

t="${{TERN_EXE:-}}"
[ -n "$t" ] && [ -x "$t" ] || t=$(command -v tern 2>/dev/null || true)
[ -x "$t" ] || t="$HOME/.local/bin/tern"
[ -x "$t" ] || t="/opt/homebrew/bin/tern"
[ -x "$t" ] || t="/usr/local/bin/tern"
[ -x "$t" ] || t="/Applications/Tern.app/Contents/MacOS/tern"
t_i=0; t_r=0
if [ -x "$t" ]; then
    t_i=1
    [ -n "${{XDG_RUNTIME_DIR:-}}" ] || {{ [ -d "/run/user/$(id -u)" ] && export XDG_RUNTIME_DIR="/run/user/$(id -u)"; }}
    {tern_socket}
    [ -n "$s" ] && [ -S "$s" ] && t_r=1
fi
printf 'tern %d %d\n' "$t_i" "$t_r"

{find_opencode}
oc_i=0; oc_r=0
if [ -x "$oc" ]; then
    oc_i=1
    for f in "$HOME/.local/state/opencode"/service*.json; do
        [ -f "$f" ] || continue
        pid=$(sed -n 's/.*"pid"[[:space:]]*:[[:space:]]*\([0-9][0-9]*\).*/\1/p' "$f" | head -n 1)
        [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null && {{ oc_r=1; break; }}
    done
fi
printf 'opencode %d %d\n' "$oc_i" "$oc_r"

t3=$(command -v t3 2>/dev/null || true)
[ -x "$t3" ] || t3="$HOME/.local/bin/t3"
[ -x "$t3" ] || t3="$HOME/.t3/bin/t3"
[ -x "$t3" ] || t3="/opt/homebrew/bin/t3"
[ -x "$t3" ] || t3="/usr/local/bin/t3"
t3_i=0; t3_r=0
if [ -x "$t3" ]; then
    t3_i=1
    f="${{T3CODE_HOME:-$HOME/.t3}}/userdata/server-runtime.json"
    if [ -f "$f" ]; then
        pid=$(sed -n 's/.*"pid"[[:space:]]*:[[:space:]]*\([0-9][0-9]*\).*/\1/p' "$f" | head -n 1)
        [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null && t3_r=1
    fi
fi
printf 't3code %d %d\n' "$t3_i" "$t3_r"

o=$(command -v orca-ide 2>/dev/null || true)
[ -x "$o" ] || o=/opt/stably-orca/resources/bin/orca-ide
[ -x "$o" ] || o=/opt/homebrew/bin/orca-ide
[ -x "$o" ] || o=/usr/local/bin/orca-ide
[ -x "$o" ] || o=/Applications/Orca.app/Contents/Resources/bin/orca-ide
o_i=0; o_r=0
if [ -x "$o" ]; then
    o_i=1
    f="$HOME/.config/orca/orca-runtime.json"
    if [ -f "$f" ]; then
        pid=$(sed -n 's/.*"pid"[[:space:]]*:[[:space:]]*\([0-9][0-9]*\).*/\1/p' "$f" | head -n 1)
        [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null && o_r=1
    fi
fi
printf 'orca %d %d\n' "$o_i" "$o_r"
"#,
        find_herdr = find_herdr(),
        tern_socket = crate::tern::host::SOCKET,
        find_opencode = crate::opencode::client::FIND,
    )
}

const KNOWN: &[&str] = &["herdr", "herdr_core", "tern", "opencode", "t3code", "orca"];

/// Parse lines printed by [`probe_script`]; ignores unrecognized lines.
pub(crate) fn parse_probe(output: &str) -> Vec<DiscoveredBackend> {
    let mut out = Vec::new();
    for line in output.lines() {
        let mut parts = line.split_whitespace();
        let (Some(key), Some(inst), Some(run), None) =
            (parts.next(), parts.next(), parts.next(), parts.next())
        else {
            continue;
        };
        if !KNOWN.contains(&key) {
            continue;
        }
        let installed = inst == "1";
        let running = run == "1";
        if installed || running {
            out.push(DiscoveredBackend {
                backend: key.to_owned(),
                installed: installed || running,
                running,
            });
        }
    }
    out
}

/// Run the probe over an active SSH `exec` and return JSON `{"backends": [...]}`.
pub(crate) fn probe(exec: &Exec) -> Result<String> {
    let output = exec.run(sh(&probe_script()), TIMEOUT, OUTPUT_LIMIT)?;
    let text = String::from_utf8_lossy(&output.tail);
    let backends = parse_probe(&text);
    Ok(json!({ "backends": backends }).to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_known_backends_and_ignores_noise() {
        let raw = "warning: something\nherdr 0 0\nherdr_core 1 1\ntern 1 0\nopencode 1 1\nt3code 0 0\norca 0 1\nunknown 1 1\n";
        let got = parse_probe(raw);
        assert_eq!(
            got,
            vec![
                DiscoveredBackend {
                    backend: "herdr_core".into(),
                    installed: true,
                    running: true
                },
                DiscoveredBackend {
                    backend: "tern".into(),
                    installed: true,
                    running: false
                },
                DiscoveredBackend {
                    backend: "opencode".into(),
                    installed: true,
                    running: true
                },
                DiscoveredBackend {
                    backend: "orca".into(),
                    installed: true,
                    running: true
                },
            ]
        );
    }

    #[test]
    fn probe_script_checks_all_six_backends() {
        let s = probe_script();
        for key in KNOWN {
            assert!(
                s.contains(&format!("printf '{key} %d %d\\n'")),
                "missing {key}"
            );
        }
    }
}
