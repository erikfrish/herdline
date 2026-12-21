//! Workspace colours the herdr app keeps in `~/.config/herdr-app/shared.json`.

use herdr_client::shell_quote;
use std::{collections::HashMap, time::Duration};

pub(super) const COMMAND: &str = "cat ~/.config/herdr-app/shared.json 2>/dev/null || true";
pub(super) const TIMEOUT: Duration = Duration::from_secs(3);
pub(super) const LIMIT: usize = 64 * 1024;

const NAMED: &[&str] = &[
    "ansi1", "ansi2", "ansi3", "ansi4", "ansi5", "ansi6", "red", "green", "yellow", "blue",
    "purple", "cyan", "orange", "pink", "dim",
];

/// Whether `raw` is a safe workspace colour token (`""` clears it).
pub(super) fn valid_token(raw: &str) -> bool {
    let t = raw.trim();
    if t.is_empty() {
        return true;
    }
    if t.len() == 7 && t.starts_with('#') && t[1..].bytes().all(|b| b.is_ascii_hexdigit()) {
        return true;
    }
    NAMED.contains(&t.to_ascii_lowercase().as_str())
}

/// Atomically updates `"space.colors"[space_id]` in `~/.config/herdr-app/shared.json`,
/// preserving every other key untouched. An empty or `"dim"` colour removes the entry.
pub(super) fn set_command(space_id: &str, color: &str) -> String {
    const PY: &str = r#"import json, os, sys, tempfile
sid, col = sys.argv[1], sys.argv[2].strip()
cfg = os.path.expanduser("~/.config/herdr-app")
path = os.path.join(cfg, "shared.json")
os.makedirs(cfg, exist_ok=True)
data = {}
if os.path.isfile(path):
    with open(path, "r", encoding="utf-8") as f:
        loaded = json.load(f)
    if isinstance(loaded, dict):
        data = loaded
colors = data.get("space.colors")
if not isinstance(colors, dict):
    colors = {}
if not col or col == "dim":
    colors.pop(sid, None)
else:
    colors[sid] = col
data["space.colors"] = colors
fd, tmp = tempfile.mkstemp(prefix=".shared.", dir=cfg)
try:
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, separators=(",", ":"))
    os.replace(tmp, path)
except Exception:
    try:
        os.unlink(tmp)
    except OSError:
        pass
    raise
"#;
    format!(
        "python3 -c {} {} {}",
        shell_quote(PY),
        shell_quote(space_id),
        shell_quote(color.trim()),
    )
}

/// `"space.colors"` of `shared.json`: space id to colour. Missing or malformed
/// input gives an empty map; `dim` and empty values are no colour.
pub(super) fn parse(bytes: &[u8]) -> HashMap<String, String> {
    let Ok(root) = serde_json::from_slice::<serde_json::Value>(bytes) else {
        return HashMap::new();
    };
    root.get("space.colors")
        .and_then(|colors| colors.as_object())
        .into_iter()
        .flatten()
        .filter_map(|(id, color)| Some((id.clone(), color.as_str()?.trim().to_owned())))
        .filter(|(_, color)| !color.is_empty() && color != "dim")
        .collect()
}

#[cfg(test)]
mod tests {
    use super::{parse, valid_token};

    #[test]
    fn validates_named_hex_and_clear_tokens() {
        assert!(valid_token(""));
        assert!(valid_token("dim"));
        assert!(valid_token("ansi4"));
        assert!(valid_token("orange"));
        assert!(valid_token("#D96B27"));
        assert!(!valid_token("javascript:alert(1)"));
        assert!(!valid_token("#12345"));
    }

    #[test]
    fn reads_space_colors_and_skips_dim_and_empty() {
        let colors =
            parse(br##"{"space.colors":{"a":"blue","b":"dim","c":"","d":"#ff8800","e":3},"x":1}"##);
        assert_eq!(colors.len(), 2);
        assert_eq!(colors["a"], "blue");
        assert_eq!(colors["d"], "#ff8800");
    }

    #[test]
    fn missing_or_malformed_is_empty() {
        assert!(parse(b"").is_empty());
        assert!(parse(b"{not json").is_empty());
        assert!(parse(br#"{"space.colors":[1]}"#).is_empty());
        assert!(parse(b"{}").is_empty());
    }
}
