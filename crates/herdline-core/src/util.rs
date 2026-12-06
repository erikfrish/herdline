//! Small helpers shared across the crate.

use herdr_client::shell_quote;
use std::sync::{Mutex, MutexGuard, PoisonError};

/// Lock `mutex`, taking the data of a poisoned one: every guarded value in
/// this crate is kept consistent between statements, so a panic elsewhere
/// leaves it usable.
pub(crate) fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

/// The command line that runs `script` on the host under `/bin/sh -c`.
pub(crate) fn sh(script: &str) -> String {
    format!("/bin/sh -c {}", shell_quote(script))
}

/// Sets `$herdr` to the first Herdr the bridge would find (PATH without mise
/// shims, then upstream's install roots), or leaves it empty.
pub(crate) fn find_herdr() -> String {
    format!(
        r#"herdr=
{}
    if [ -n "$path" ] && [ -x "$path" ]; then herdr=$path; break; fi
done
"#,
        herdr_client::HERDR_CANDIDATES
    )
}

/// [`find_herdr`], exiting with `missing` when there is none.
pub(crate) fn find_herdr_or_exit(missing: u32) -> String {
    format!("{}[ -n \"$herdr\" ] || exit {missing}\n", find_herdr())
}
