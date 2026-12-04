# Contributing

Issues and pull requests are welcome. Herdline is an experimental prerelease,
so please open an issue before a large change.

- **Bug or idea?** Use the issue templates. For a bug, the Herdline version,
  Android version, Herdr or herdr-core version and the agent involved matter most.
- **Security issue?** Do not open an issue; see [SECURITY.md](SECURITY.md).
- **Setup:** [docs/development.md](docs/development.md) lists the toolchain
  (JDK 17, Android NDK, Rust, cargo-ndk, Zig 0.15.2).
- **Before a pull request:** run `just format` and `just test`, and say what you
  actually ran. Use `just check <area>` for a quick check of one area.
- **Commits:** conventional subjects (`feat`, `fix`, `refactor`, `docs`, `test`,
  `chore`), with the reason for non-trivial changes in the body.
- **Rules of the codebase** are in [AGENTS.md](AGENTS.md): no `unwrap()` in
  production Rust, the UI thread never blocks, third-party code under `crates/`
  keeps its licence, and Herdr itself is never modified.
- **Licence:** contributions are under [Apache-2.0](LICENSE), as the project is.
