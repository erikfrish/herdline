//! Herdr's pane scrollbar takes a column only while the pane has scrollback.
//! A program that clears its scrollback when resized, such as omp, then
//! loops: the column appears, the pane narrows, the program clears and
//! redraws, the column goes, the pane widens, and so on several times a
//! second, which the user sees as a flickering screen. On each POSIX host it
//! connects to, Herdline turns the scrollbar off in Herdr's config and has
//! the server reload it, unless the config already sets `pane_scrollbars`.
//! Ported from Bellterm #39.

use crate::util::sh;
use crate::{Result, ssh::Exec};
use herdr_client::{HERDR_CANDIDATES, shell_quote};
use std::{thread, time::Duration};
use toml_edit::{DocumentMut, Item, table, value};

/// Where Herdr reads its config, as it resolves the path itself.
const PATH: &str = r#"f=${HERDR_CONFIG_PATH:-${XDG_CONFIG_HOME:-$HOME/.config}/herdr/config.toml}"#;
const KEY: &str = "pane_scrollbars";
const COMMENT: &str = "# Set by Herdline: a scrollbar column that comes and goes with scrollback makes\n\
     # programs that clear scrollback on resize (omp) redraw in a loop.\n";
/// A config past this is left alone: it is read back whole into memory.
const LIMIT: usize = 64 * 1024;
const TIMEOUT: Duration = Duration::from_secs(30);

/// Check and fix the config in the background, over `exec`'s connection.
pub fn spawn(exec: Exec, session: String) {
    let spawned = thread::Builder::new()
        .name("herdline-herdr-config".into())
        .spawn(move || match ensure(&exec, &session) {
            Ok(true) => tracing::info!("turned off Herdr pane scrollbars"),
            Ok(false) => {}
            Err(error) => tracing::warn!(%error, "could not check Herdr's config"),
        });
    if let Err(error) = spawned {
        tracing::warn!(%error, "could not start the Herdr config check");
    }
}

/// Whether the config was changed.
fn ensure(exec: &Exec, session: &str) -> Result<bool> {
    let read = exec.run(sh(&read_script()), TIMEOUT, LIMIT + 1)?;
    if read.exit_status != Some(0) || read.tail.len() > LIMIT {
        return Ok(false);
    }
    let Ok(config) = String::from_utf8(read.tail) else {
        return Ok(false);
    };
    let Some(patched) = patched(&config) else {
        return Ok(false);
    };
    let script = sh(&write_script(&cksum(config.as_bytes()), session));
    let written = exec.run_stdin(script, patched.into_bytes(), TIMEOUT, LIMIT)?;
    if written.exit_status == Some(CHANGED_MEANWHILE) {
        tracing::info!("Herdr's config changed while it was checked; left alone");
    }
    Ok(written.exit_status == Some(0))
}

/// Print the config; a missing one prints nothing, like an empty one.
pub(crate) fn read_script() -> String {
    format!("{PATH}\n[ -f \"$f\" ] || exit 0\ncat \"$f\"")
}

/// The write script's exit when the config is no longer the one read.
pub(crate) const CHANGED_MEANWHILE: u32 = 3;

/// Replace the config with stdin, then have the session's server reload it
/// with the first Herdr the bridge would try. Only while the config is still
/// the one read (`read_sum`, its [`cksum`]): an edit the user saved since is
/// never overwritten. The new text goes to a temporary file beside the real
/// one (through a symlink, so a symlinked config stays a symlink) and is
/// renamed over it, so a full disk leaves the old config whole. The first
/// change keeps the old file as `config.toml.herdline-backup`.
pub(crate) fn write_script(read_sum: &str, session: &str) -> String {
    format!(
        r#"{PATH}
quit() {{ cat >/dev/null; exit "$1"; }}
r=$f
if [ -L "$f" ]; then r=$(readlink -f "$f") || quit 1; fi
if [ -e "$r" ]; then now=$(cksum < "$r") || quit 1; else now='{empty}'; fi
[ "$now" = {read_sum} ] || quit {CHANGED_MEANWHILE}
mkdir -p "$(dirname "$r")" || quit 1
t="$r.herdline.$$"
trap 'rm -f "$t"' EXIT
if [ -f "$r" ]; then
    cp -p "$r" "$t" || quit 1
    [ -e "$r.herdline-backup" ] || cp -p "$r" "$r.herdline-backup" || quit 1
fi
cat > "$t" || exit 1
mv -f "$t" "$r" || exit 1
trap - EXIT
{HERDR_CANDIDATES}
    if [ -n "$path" ] && [ -x "$path" ]; then
        exec "$path" --session {session} server reload-config </dev/null
    fi
done
exit 1"#,
        empty = cksum(b""),
        read_sum = shell_quote(read_sum),
        session = shell_quote(session),
    )
}

/// What POSIX `cksum` prints for `data` on stdin: its CRC and its length.
pub(crate) fn cksum(data: &[u8]) -> String {
    fn step(crc: u32, byte: u8) -> u32 {
        let mut crc = crc ^ (u32::from(byte) << 24);
        for _ in 0..8 {
            crc = if crc & 0x8000_0000 == 0 {
                crc << 1
            } else {
                (crc << 1) ^ 0x04C1_1DB7
            };
        }
        crc
    }
    let mut crc = data.iter().fold(0, |crc, &byte| step(crc, byte));
    let mut length = data.len();
    while length > 0 {
        crc = step(crc, length.to_le_bytes()[0]);
        length >>= 8;
    }
    format!("{} {}", !crc, data.len())
}

/// `config` with the scrollbar turned off, or `None` when it already sets
/// `pane_scrollbars` either way or is not a config this can edit safely.
pub(crate) fn patched(config: &str) -> Option<String> {
    let mut doc: DocumentMut = config.parse().ok()?;
    let ui = doc.entry("ui").or_insert_with(table);
    if let Item::Table(ui) = ui {
        if ui.contains_key(KEY) {
            return None;
        }
        // A `[ui.*]` table alone leaves `ui` implicit, which is not written.
        ui.set_implicit(false);
        ui.insert(KEY, value(false));
        if let Some(mut key) = ui.key_mut(KEY) {
            key.leaf_decor_mut().set_prefix(COMMENT);
        }
    } else {
        let ui = ui.as_table_like_mut()?;
        if ui.contains_key(KEY) {
            return None;
        }
        ui.insert(KEY, value(false));
    }
    Some(doc.to_string())
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests;
