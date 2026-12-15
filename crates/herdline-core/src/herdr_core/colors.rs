//! Workspace colours the herdr app keeps in `~/.config/herdr-app/shared.json`.

use std::{collections::HashMap, time::Duration};

pub(super) const COMMAND: &str = "cat ~/.config/herdr-app/shared.json 2>/dev/null || true";
pub(super) const TIMEOUT: Duration = Duration::from_secs(3);
pub(super) const LIMIT: usize = 64 * 1024;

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
    use super::parse;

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
