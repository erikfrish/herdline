# AGENTS.md

Engineering guidance for agents working in this repository. Read it alongside
`README.md` and the code before making changes.

## Layout

Herdline is a native Android client of a Herdr daemon reached over SSH. Herdr
on the host owns terminals and session state; disconnecting the app must leave
them running. The app never starts or stops Herdr. It installs or updates Herdr
only when the user taps Install/Update Herdr after a connection found none or
an outdated one, and then only through Herdr's own `herdr update --handoff` or
its installer at `https://herdr.dev/install.sh` (`crates/herdline-core/src/herdr_setup.rs`).

| Location | Responsibility |
| --- | --- |
| `app/` | Kotlin/Compose UI, JNI wrapper, Android services |
| `crates/herdline-core/` | Rust core: russh transport, libghostty-vt screen, input routing |
| `crates/herdline/` | Rust JNI library (`libherdline.so`) over herdline-core |
| `crates/herdr-protocol` | Herdr wire types, framing, validation, atomic surface patches |
| `crates/herdr-client` | Discovery, socket worker, session transitions, ordered commands |
| `crates/test-support/sandbox.rs` | Isolated process setup for herdr-client's opt-in live tests |

- Keep dependency direction from `herdline` to `herdline-core` to `herdr-client` to `herdr-protocol`.
- Herdline is Apache-2.0 and derives from Bellterm (see `NOTICE`), and
  `crates/` is third-party Apache-2.0 code (see
  `NOTICE`): keep its copyright, licence files, and `license` fields as they
  are. Vendored bincode field and enum variant order in `herdr-protocol` is a
  wire contract: never reorder it, and keep the attribution in
  `crates/herdr-protocol/NOTICE.md`.
- Never modify Herdr itself; it is owned by an unrelated team.
- Put shared Rust dependency versions in the root `[workspace.dependencies]`.

## Rust

- Every crate exposes its own `Error` and `Result<T>` built with `thiserror`.
  Never use `String` as an error type; propagate with `?` and keep sources.
- No `unwrap()`/`expect()` in production code, and no new `unsafe`.
- Keep test bodies out of production files: declare `#[cfg(test)] mod tests;`.
- Treat terminal content and daemon messages as untrusted data.

## Android

- The UI thread never blocks: socket, disk, and SSH work live in the Rust core
  or on background threads.
- Keep `local.properties`, keystores, and signing passwords out of git.

## Product principle: fewest steps

If something can do its job with fewer taps, ideally none, make it so. A
feature works by default, all the time, where it can: no opt-in switch, no
"show/hide" button, no extra step that only unlocks what the screen could
already show. Prefer removing a step, a setting, a confirmation or a toggle to
adding one; when a change makes a step pointless, remove the step in the same
change. Ask before adding a new switch or a multi-step flow, and justify it by
a real risk (data loss, privacy, money), not by caution.

## Verification

```sh
just format
just test     # Rust fmt, clippy, tests; then Kotlin unit tests
just build    # debug APK; needs the NDK, cargo-ndk, and Zig 0.15.2
```

Report what was actually run; never claim an unrun check passed.

## Git

- Conventional commit subjects (`feat`, `fix`, `refactor`, `docs`, `test`,
  `chore`); explain nontrivial changes in the body.
- Never add AI attribution lines.
