//! Herdr's pane scrollbar takes a column only while the pane has scrollback.
//! A program that clears its scrollback when resized, such as omp, then
//! loops: the column appears, the pane narrows, the program clears and
//! redraws, the column goes, the pane widens, and so on several times a
//! second, which the user sees as a flickering screen. On each POSIX host it
//! connects to, Herdline turns the scrollbar off in Herdr's config and has
//! the server reload it, unless the config already sets `pane_scrollbars`,
//! the user asked Herdline to leave the config alone, or undid its change on
//! that host. Each write and each missing setting is reported as a
//! [`Notice`]; [`undo`] puts the config back. Ported from Bellterm #39.
//!
//! The first write keeps the user's file as `config.toml.herdline-backup`.
//! Only an undo that puts it back removes it: one refused because the user
//! edited the config since leaves it in place and names it, since it is
//! the user's own data and the only copy from before Herdline's change.

use crate::util::{find_herdr_or_exit, sh};
use crate::{Result, ssh::Exec};
use herdr_client::shell_quote;
use serde_json::json;
use std::{thread, time::Duration};
use toml_edit::{DocumentMut, Item, table, value};

/// Where Herdr reads its config, as it resolves the path itself.
const PATH: &str = r#"f=${HERDR_CONFIG_PATH:-${XDG_CONFIG_HOME:-$HOME/.config}/herdr/config.toml}"#;
const KEY: &str = "pane_scrollbars";
/// The keys a write sets, as the user would find them in the file.
const KEYS: &[&str] = &["ui.pane_scrollbars"];
const COMMENT: &str = "# Set by Herdline: a scrollbar column that comes and goes with scrollback makes\n\
     # programs that clear scrollback on resize (omp) redraw in a loop.\n";
/// A config past this is left alone: it is read back whole into memory.
const LIMIT: usize = 64 * 1024;
const TIMEOUT: Duration = Duration::from_secs(30);
/// While the user is asked to add lines, the config is read again this often
/// so the request goes away once they did, for at most [`WATCH_ROUNDS`] reads.
const WATCH_EVERY: Duration = Duration::from_secs(10);
const WATCH_ROUNDS: u32 = 90;

/// What the UI should tell the user about Herdr's config.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Notice {
    /// Herdline wrote the config: `before` and `after` are the [`cksum`]s
    /// of the file around the write, which [`undo`] needs.
    Changed {
        keys: Vec<&'static str>,
        before: String,
        after: String,
    },
    /// Herdline may not write the config, and it lacks a setting: add
    /// `lines`, inside the `section` table when there is one. `config` is
    /// the [`cksum`] of the file as read, so the UI tells it once.
    Needed {
        section: Option<&'static str>,
        lines: String,
        config: String,
    },
    /// The config needs nothing from the user: a [`Notice::Needed`] told
    /// before, on this or an earlier connect, is settled.
    Settled,
}

impl Notice {
    /// `{"type":"herdr_config", …}`; `id` is the same for the same change.
    pub fn to_json(&self) -> String {
        match self {
            Self::Changed {
                keys,
                before,
                after,
            } => json!({
                "type": "herdr_config", "change": "changed", "id": format!("changed:{after}"),
                "keys": keys, "before": before, "after": after,
            }),
            Self::Needed {
                section,
                lines,
                config,
            } => json!({
                "type": "herdr_config", "change": "needed", "id": format!("needed:{config}"),
                "section": section, "lines": lines,
            }),
            Self::Settled => json!({"type": "herdr_config", "change": "settled", "id": "settled"}),
        }
        .to_string()
    }
}

/// Check and fix the config in the background, over `exec`'s connection;
/// `leave_alone` forbids writing it. Each notice goes to `report`: after a
/// [`Notice::Needed`], a [`Notice::Settled`] once the user added the lines.
pub fn spawn(
    exec: Exec,
    session: String,
    leave_alone: bool,
    mut report: impl FnMut(Notice) + Send + 'static,
) {
    let spawned = thread::Builder::new()
        .name("herdline-herdr-config".into())
        .spawn(move || match ensure(&exec, &session, leave_alone) {
            Ok(Some(notice)) => {
                tracing::info!(?notice, "Herdr's config");
                let asked = matches!(notice, Notice::Needed { .. });
                report(notice);
                if asked {
                    watch(&exec, WATCH_EVERY, WATCH_ROUNDS, report);
                }
            }
            Ok(None) => {}
            Err(error) => tracing::warn!(%error, "could not check Herdr's config"),
        });
    if let Err(error) = spawned {
        tracing::warn!(%error, "could not start the Herdr config check");
    }
}

/// Read the config every `every`, at most `rounds` times, until it needs
/// nothing from the user, then report [`Notice::Settled`]. Stops quietly once
/// the host can no longer be read (the connection closed).
fn watch(exec: &Exec, every: Duration, rounds: u32, report: impl FnOnce(Notice)) {
    for _ in 0..rounds {
        thread::sleep(every);
        match read(exec) {
            Ok(Some((config, _))) if needed(&config, String::new()).is_none() => {
                tracing::info!("Herdr's config now has the lines asked for");
                return report(Notice::Settled);
            }
            Ok(Some(_)) => {}
            Ok(None) | Err(_) => return,
        }
    }
}

/// The config as read, and whether the user declined Herdline's change on
/// this host; `None` when it could not be read or is not text this handles.
fn read(exec: &Exec) -> Result<Option<(String, bool)>> {
    let read = exec.run(sh(&read_script()), TIMEOUT, LIMIT + 1)?;
    let declined = read.exit_status == Some(DECLINED);
    if !(declined || read.exit_status == Some(0)) || read.tail.len() > LIMIT {
        return Ok(None);
    }
    Ok(String::from_utf8(read.tail)
        .ok()
        .map(|config| (config, declined)))
}

fn ensure(exec: &Exec, session: &str, leave_alone: bool) -> Result<Option<Notice>> {
    let Some((config, declined)) = read(exec)? else {
        return Ok(None);
    };
    let before = cksum(config.as_bytes());
    if leave_alone || declined {
        return Ok(Some(needed(&config, before).unwrap_or(Notice::Settled)));
    }
    let Some(patched) = patched(&config) else {
        return Ok(Some(Notice::Settled));
    };
    let after = cksum(patched.as_bytes());
    let script = sh(&write_script(&before, session));
    let written = exec.run_stdin(script, patched.into_bytes(), TIMEOUT, LIMIT)?;
    if written.exit_status == Some(CHANGED_MEANWHILE) {
        tracing::info!("Herdr's config changed while it was checked; left alone");
    }
    Ok((written.exit_status == Some(0)).then(|| Notice::Changed {
        keys: KEYS.to_vec(),
        before,
        after,
    }))
}

/// The read script's exit, after printing the config, when the user undid
/// Herdline's change on this host: it is not written again.
pub(crate) const DECLINED: u32 = 5;

/// Print the config; a missing one prints nothing, like an empty one.
pub(crate) fn read_script() -> String {
    format!(
        "{PATH}\nif [ -f \"$f\" ]; then cat \"$f\" || exit 1; fi\n\
         [ -e \"$f.herdline-declined\" ] && exit {DECLINED}\nexit 0"
    )
}

/// What the user should add to `config` (its sum `config_sum`) themselves,
/// or `None` when it needs nothing or is not a config this understands.
pub(crate) fn needed(config: &str, config_sum: String) -> Option<Notice> {
    patched(config)?;
    let doc: DocumentMut = config.parse().ok()?;
    let line = format!("{KEY} = false");
    let (section, lines) = match doc.get("ui") {
        Some(Item::Table(ui)) if !ui.is_implicit() => (Some("ui"), line),
        Some(Item::Table(_)) | None => (None, format!("[ui]\n{line}")),
        // `ui.x = …` or `ui = { … }`: a `[ui]` header would clash with it.
        Some(_) => (None, format!("ui.{line}")),
    };
    Some(Notice::Needed {
        section,
        lines,
        config: config_sum,
    })
}

/// How [`undo`] ended.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Undo {
    /// The config is back as it was, and Herdr reloaded it.
    Restored,
    /// The config is back as it was, but no Herdr could reload it.
    RestoredNotReloaded,
    /// The config changed since Herdline wrote it: nothing was touched. The
    /// copy from before Herdline's change stays at `backup`, when there is one.
    ChangedSince { backup: Option<String> },
    /// No copy of the config from before the write is left.
    NoBackup,
}

impl Undo {
    /// `{"result": "restored" | "restored_not_reloaded" | "changed_since" | "no_backup", "backup": path | null}`.
    pub fn to_json(&self) -> String {
        let (result, backup) = match self {
            Self::Restored => ("restored", None),
            Self::RestoredNotReloaded => ("restored_not_reloaded", None),
            Self::ChangedSince { backup } => ("changed_since", backup.as_deref()),
            Self::NoBackup => ("no_backup", None),
        };
        json!({"result": result, "backup": backup}).to_string()
    }
}

/// Put back the config a [`Notice::Changed`] reported, then have the
/// session's Herdr reload it. Errors are failures to run the script at all.
pub fn undo(exec: &Exec, session: &str, before: &str, after: &str) -> Result<Undo> {
    let done = exec.run(sh(&undo_script(before, after, session)), TIMEOUT, LIMIT)?;
    Ok(match done.exit_status {
        Some(0) => Undo::Restored,
        Some(CHANGED_MEANWHILE) => Undo::ChangedSince {
            backup: String::from_utf8(done.tail)
                .ok()
                .map(|path| path.trim_end_matches('\n').to_owned())
                .filter(|path| !path.is_empty()),
        },
        Some(NO_BACKUP) => Undo::NoBackup,
        Some(NOT_RELOADED) => Undo::RestoredNotReloaded,
        _ => return Err(std::io::Error::other("could not restore Herdr's config").into()),
    })
}

pub(crate) const NO_BACKUP: u32 = 4;
pub(crate) const NOT_RELOADED: u32 = 6;

/// Restore the config from `config.toml.herdline-backup` (or remove it when
/// Herdline created it), only while it is still the one Herdline wrote
/// (`after`) and the backup is the one it replaced (`before`). Same atomic
/// rename as [`write_script`]; afterwards the host is marked declined so the
/// next connect does not write it again. Refused because the config changed,
/// it prints the backup's path, which it leaves alone.
pub(crate) fn undo_script(before: &str, after: &str, session: &str) -> String {
    format!(
        r#"{PATH}
r=$f
if [ -L "$f" ]; then r=$(readlink -f "$f") || exit 1; fi
b="$r.herdline-backup"
if [ -e "$r" ]; then now=$(cksum < "$r") || exit 1; else now='{empty}'; fi
if [ "$now" != {after} ]; then
    [ -f "$b" ] && printf '%s\n' "$b"
    exit {CHANGED_MEANWHILE}
fi
if [ -f "$b" ]; then
    [ "$(cksum < "$b")" = {before} ] || exit {NO_BACKUP}
    t="$r.herdline.$$"
    trap 'rm -f "$t"' EXIT
    cp -p "$b" "$t" || exit 1
    mv -f "$t" "$r" || exit 1
    trap - EXIT
    rm -f "$b"
elif [ {before} = '{empty}' ]; then
    rm -f "$r" || exit 1
else
    exit {NO_BACKUP}
fi
: > "$f.herdline-declined" || exit 1
{find}"$herdr" --session {session} server reload-config </dev/null || exit {NOT_RELOADED}"#,
        find = find_herdr_or_exit(NOT_RELOADED),
        empty = cksum(b""),
        before = shell_quote(before),
        after = shell_quote(after),
        session = shell_quote(session),
    )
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
{find}exec "$herdr" --session {session} server reload-config </dev/null"#,
        find = find_herdr_or_exit(1),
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
