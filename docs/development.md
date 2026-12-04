# Development

Building, testing and releasing Herdline from source. Overview and architecture are in the [README](../README.md).

## Architecture

```mermaid
flowchart LR
    subgraph phone["Herdline"]
        ui["Kotlin + Compose"]
        core["Rust core (JNI)"]
        ghostty["libghostty-vt"]
        client["herdr-client + herdr-protocol"]
        ssh["russh (in-process SSH)"]
        ui <--> core
        core <--> ghostty
        core <--> client <--> ssh
    end
    ssh <-->|"SSH exec:<br/>herdr remote-client-bridge"| daemon["herdr daemon on the host"]
```

- **Transport.** Android has no `ssh` executable, so the core uses
  [russh](https://crates.io/crates/russh) and runs the same remote bridge a
  desktop Herdr client runs through `ssh`.
- **Threads.** The Rust core owns every blocking operation, and one screen
  thread owns libghostty. The Kotlin UI thread never blocks.

| Path | Responsibility |
| --- | --- |
| `crates/herdline-core/` | Rust core: SSH, keys, Herdr session, VT rendering, composer checks |
| `crates/herdline/` | Rust JNI library (`libherdline.so`) |
| `app/` | Android app: Compose screens, terminal view, storage, notifications |
| `crates/herdr-client`, `crates/herdr-protocol` | Herdr's wire protocol and client (third-party, Apache-2.0, see `NOTICE`) |

## Building

Requirements:

- JDK 17 or newer
- Android SDK with platform 37 (`compileSdk 37`; sdkmanager package `platforms;android-37.0`)
- Android NDK 27.2.12479018
- Rust 1.96.1, pinned in `rust-toolchain.toml` with the
  `aarch64-linux-android` and `x86_64-linux-android` targets
- [cargo-ndk](https://github.com/bbqsrc/cargo-ndk)
- **Zig 0.15.2**, exactly; `libghostty-vt-sys` uses it to build the pinned
  Ghostty
- `socat` for the native ingress socket tests (`sudo apt-get install socat` on Ubuntu)
- Node.js on `/usr/bin/node` for the isolated native Gemini hook fixtures
  (`sudo apt-get install nodejs` on Ubuntu)
- [just](https://github.com/casey/just), optional, for the recipes below

The app currently targets SDK 36. Android's local-network runtime permission
is enforced for target SDK 37+, not merely because the device runs API 37.
Do not add or request `ACCESS_LOCAL_NETWORK` while targeting 36. A target SDK
37 migration must include the permission request before direct LAN SSH,
denial/revocation handling, and a permission-specific error rather than a
generic no-route message. See [Android's local-network permission contract](https://developer.android.com/privacy-and-security/local-network-permission).

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk --locked
# local.properties (not committed):
#   sdk.dir=/path/to/Android/Sdk
#   zig.dir=/path/to/zig-0.15.2
just build      # debug APK under app/build/outputs/apk/debug/
just test       # Rust core tests on the host, then Kotlin unit tests
```

Gradle runs cargo-ndk before every build. If Zig cannot fetch Ghostty's
dependencies, prefetch each URL it reports with `zig fetch <url>`.

### Publication verification

The manually dispatched Release workflow first calls the repository's CI
workflow at the same source commit. Publication depends on that invocation
succeeding; it never reuses a green check from an older commit. CI checks the
Rust workspace, builds the APKs and runs the existing rendered Tabs header
and Terminal IME tests on a fresh hosted emulator. These bounded
checks are not a full device regression or proof of Samsung Now Bar placement.
Release verification and ordinary push CI have separate concurrency groups.
The feed update no longer carries a skip-CI marker; GitHub's own rule that
`GITHUB_TOKEN` pushes do not trigger another workflow still applies.

### Fast changed-feature checks

Use `just check header` (or `gestures`, `notifications`, `receipts`, `forms`, `terminal`)
for the changed area only. The runner executes selected test owners, fails
on failures or skipped owners, and writes timing plus logs under
`app/build/reports/fast-check/`. Its check deadline is 120 seconds; a timeout
is a failure, not a reduced test set. `just test` remains an explicit full
check, not the default after every change.

For rendered header, gesture or terminal tests on an assigned emulator:

```sh
just check-ui header emulator-5558
just check-ui gestures emulator-5558
just check-ui terminal emulator-5558
```

UI checks incrementally build the current test APKs inside the same deadline,
then install `io.github.erikfrish.herdline.qa` beside the release app. They never
uninstall or clear release data and require no SSH connection, provider or
host-agent fixture. Native libraries must already be built; UI-only checks
skip rebuilding unchanged Rust. For a cold setup, add `--prepare-ui` to the
Python runner: preparation is then measured separately. The explicit QA
variant uses `-Pherdline.testBuildType=qa`; default debug tests stay unchanged.

Measured on the warm QA2 API 37 emulator: `header --ui` passed in 19.0 s
(8 unit tests plus one real Compose test covering eight width/locale/count
combinations).
The time includes incremental APK checks, installation and instrumentation. First dependency preparation took 28.5 s separately.
`terminal --ui` passed on the warm API 36 emulator
in 25.8 s (13 unit tests plus 8 real IME gesture tests). Its emulator-only
hardware-keyboard setting is enabled temporarily and restored in `finally`.
`gestures --ui` passed in 16.9 s on the warm QA1 API 36 emulator (11 settings
unit tests plus 4 real header-touch tests). That initial run exposed a gap
in the disabled-drag assertion; the strengthened regression and its exact
candidate result are recorded with the subsequent gesture-fix evidence.

QA agents inspect only fresh functionality or a changed path after its fix.
Previously covered behavior runs through the selected automated check;
another manual regression matrix needs a separate explicit request.

### Release signing

The release build is minified. To sign it with your own key, set these
environment variables, or Gradle properties of the same names (for example in
`~/.gradle/gradle.properties`). Without them, the release build is signed with
the debug key.

```sh
keytool -genkeypair -keystore herdline-release.jks -alias herdline \
  -keyalg RSA -keysize 4096 -validity 10000
export HERDLINE_KEYSTORE=/path/to/herdline-release.jks
export HERDLINE_KEYSTORE_PASSWORD=…   # and HERDLINE_KEY_PASSWORD, if it differs
export HERDLINE_KEY_ALIAS=herdline
./gradlew assembleRelease
```

Keep the keystore and its passwords out of the repository. Every update must
be signed with the same key, or Android refuses to install it over the
existing app.

