//! Starting the server on a host the phone reached over SSH, only when the
//! user asks for it: herdr-core's core, or Tern's session daemon. The start
//! outlives the SSH command (herdr-core's own start registers its core with
//! the user's systemd; Tern's daemon is put there with `systemd-run --user`,
//! or detached with `setsid` where there is none), so the next connect finds
//! it running.

use crate::util::sh;
use crate::{
    Result,
    herdr_setup::{Outcome, plain_text},
    ssh::{self, Route},
};
use std::time::Duration;

/// A start and its first answer over a slow mobile link.
const TIMEOUT: Duration = Duration::from_secs(60);
/// Enough of the end for the user to see why it failed.
const OUTPUT_LIMIT: usize = 16 * 1024;

/// Which server to start.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Server {
    HerdrCore,
    Tern,
    OpenCode,
    T3Code,
    Orca,
}

impl Server {
    pub fn parse(name: &str) -> Option<Self> {
        match name {
            "herdr-core" => Some(Self::HerdrCore),
            "tern" => Some(Self::Tern),
            "opencode" => Some(Self::OpenCode),
            "t3code" => Some(Self::T3Code),
            "orca" => Some(Self::Orca),
            _ => None,
        }
    }
}

/// herdr-core starts its core with `server start`, which returns once the
/// core answers. Tern's daemon runs in the foreground, so it is started
/// detached from the SSH session, then waited for on its socket.
pub fn script(server: Server) -> String {
    match server {
        Server::HerdrCore => r#"p=$(command -v herdr-core 2>/dev/null || true)
[ -x "$p" ] || p=$HOME/.local/bin/herdr-core
[ -x "$p" ] || p=/opt/homebrew/bin/herdr-core
[ -x "$p" ] || p=/usr/local/bin/herdr-core
[ -x "$p" ] || { echo "herdr-core is not installed here"; exit 127; }
exec "$p" server start </dev/null"#
            .to_owned(),
        Server::Tern => format!(
            r#"{find}
{socket}
"$t" ls --json >/dev/null 2>&1 && {{ echo "Tern is already running"; exit 0; }}
[ -n "$s" ] || {{ echo "No runtime directory for Tern's socket here: set XDG_RUNTIME_DIR or TERN_DAEMON_SOCKET" >&2; exit 1; }}
mkdir -p "$(dirname "$s")"
# Under the user's systemd, outside the SSH login, so ending the link keeps it;
# without one, detached from the SSH command.
if command -v systemd-run >/dev/null 2>&1 && systemctl --user show-environment >/dev/null 2>&1; then
    systemd-run --user --quiet --collect --unit "herdline-tern-$(date +%s)" "$t" daemon --socket "$s" </dev/null >/dev/null 2>&1 \
        || {{ if command -v setsid >/dev/null 2>&1; then nohup setsid "$t" daemon --socket "$s" </dev/null >/dev/null 2>&1 & else nohup "$t" daemon --socket "$s" </dev/null >/dev/null 2>&1 & fi; }}
elif command -v setsid >/dev/null 2>&1; then
    nohup setsid "$t" daemon --socket "$s" </dev/null >/dev/null 2>&1 &
else
    nohup "$t" daemon --socket "$s" </dev/null >/dev/null 2>&1 &
fi
i=0
while [ $i -lt 100 ]; do
    "$t" ls --json >/dev/null 2>&1 && {{ echo "Tern started"; exit 0; }}
    sleep 0.1
    i=$((i + 1))
done
echo "Tern's session daemon did not answer on $s" >&2
exit 1"#,
            find = crate::tern::host::FIND,
            socket = crate::tern::host::SOCKET,
        ),
        Server::OpenCode => format!(
            r#"{find}
[ -x "$oc" ] || {{ echo "opencode is not installed here"; exit 127; }}
if command -v systemd-run >/dev/null 2>&1 && systemctl --user show-environment >/dev/null 2>&1; then
    systemd-run --user --quiet --collect --unit "herdline-opencode-$(date +%s)" "$oc" serve --service </dev/null >/dev/null 2>&1 \
        || {{ if command -v setsid >/dev/null 2>&1; then nohup setsid "$oc" serve --service </dev/null >/dev/null 2>&1 & else nohup "$oc" serve --service </dev/null >/dev/null 2>&1 & fi; }}
elif command -v setsid >/dev/null 2>&1; then
    nohup setsid "$oc" serve --service </dev/null >/dev/null 2>&1 &
else
    nohup "$oc" serve --service </dev/null >/dev/null 2>&1 &
fi
i=0
while [ $i -lt 100 ]; do
    for f in "$HOME/.local/state/opencode"/service*.json; do
        [ -f "$f" ] || continue
        pid=$(sed -n 's/.*"pid"[[:space:]]*:[[:space:]]*\([0-9][0-9]*\).*/\1/p' "$f" | head -n 1)
        [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null && {{ echo "OpenCode started"; exit 0; }}
    done
    sleep 0.1
    i=$((i + 1))
done
echo "OpenCode server did not publish a live service.json" >&2
exit 1"#,
            find = crate::opencode::client::FIND,
        ),
        Server::T3Code => crate::t3code::start_server_command().to_owned(),
        Server::Orca => crate::orca::start_server_command().to_owned(),
    }
}

/// Blocks until the host answers, at most a minute: call it from a
/// background thread.
pub fn run(route: Route, server: Server) -> Result<Outcome> {
    let command = sh(&script(server));
    ssh::run(route, &command, TIMEOUT, OUTPUT_LIMIT).map(|output| Outcome {
        exit_status: output.exit_status,
        output: plain_text(&output.tail),
    })
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    #[test]
    fn each_server_has_its_own_start() {
        assert_eq!(Server::parse("herdr-core"), Some(Server::HerdrCore));
        assert_eq!(Server::parse("tern"), Some(Server::Tern));
        assert_eq!(Server::parse("herdr"), None);
        assert!(script(Server::HerdrCore).contains("server start"));
        let tern = script(Server::Tern);
        assert!(tern.contains("daemon --socket"));
        assert!(
            tern.contains("setsid"),
            "the daemon must outlive the SSH command"
        );
        assert!(
            tern.contains("systemd-run --user"),
            "under systemd it leaves the SSH login"
        );
    }

    /// A host in a temp dir: `bin` holds the fakes and is all of PATH beside
    /// the system's, `calls` logs what the fakes were run with.
    struct Host {
        dir: tempfile::TempDir,
    }

    impl Host {
        fn new() -> Self {
            let host = Self {
                dir: tempfile::tempdir().unwrap(),
            };
            std::fs::create_dir_all(host.bin()).unwrap();
            host
        }

        fn bin(&self) -> std::path::PathBuf {
            self.dir.path().join("bin")
        }

        /// A program `name` on PATH running `body`, its call logged first.
        fn fake(&self, name: &str, body: &str) {
            use std::os::unix::fs::PermissionsExt;
            let path = self.bin().join(name);
            let log = self.dir.path().join("calls");
            std::fs::write(
                &path,
                format!(
                    "#!/bin/sh\necho \"{name} $*\" >> '{}'\n{body}\n",
                    log.display()
                ),
            )
            .unwrap();
            std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o755)).unwrap();
        }

        /// A `tern` whose `ls` succeeds once its `daemon` has run, or always.
        fn tern(&self, running: bool) {
            let up = self.dir.path().join("up");
            if running {
                std::fs::write(&up, "").unwrap();
            }
            self.fake(
                "tern",
                &format!(
                    "case \"$1\" in\n  ls) [ -f '{0}' ] ;;\n  daemon) touch '{0}' ;;\nesac",
                    up.display()
                ),
            );
        }

        /// No user systemd: the start is detached with `setsid`.
        fn no_systemd(&self) {
            self.fake("systemctl", "exit 1");
            self.fake("setsid", "exec \"$@\"");
        }

        fn calls(&self) -> String {
            std::fs::read_to_string(self.dir.path().join("calls")).unwrap_or_default()
        }

        fn start(&self, server: Server) -> (Option<i32>, String, String) {
            let output = std::process::Command::new("/bin/sh")
                .arg("-c")
                .arg(script(server))
                .env_clear()
                .env("HOME", self.dir.path())
                .env("PATH", format!("{}:/usr/bin:/bin", self.bin().display()))
                .env("XDG_RUNTIME_DIR", self.dir.path())
                .output()
                .unwrap();
            let text = |bytes: &[u8]| String::from_utf8_lossy(bytes).trim().to_owned();
            (
                output.status.code(),
                text(&output.stdout),
                text(&output.stderr),
            )
        }

        fn socket(&self) -> String {
            format!("{}/tern/daemon.sock", self.dir.path().display())
        }
    }

    #[test]
    fn the_tern_start_runs_in_a_shell_and_finds_a_daemon_it_started() {
        let host = Host::new();
        host.tern(false);
        host.no_systemd();
        let (code, out, err) = host.start(Server::Tern);
        assert_eq!((code, out.as_str()), (Some(0), "Tern started"), "{err}");
        assert!(host.calls().contains(&format!(
            "setsid {}/tern daemon --socket {}",
            host.bin().display(),
            host.socket()
        )));
    }

    #[test]
    fn a_running_daemon_is_not_started_twice() {
        let host = Host::new();
        host.tern(true);
        host.no_systemd();
        let (code, out, _) = host.start(Server::Tern);
        assert_eq!((code, out.as_str()), (Some(0), "Tern is already running"));
        assert!(!host.calls().contains("daemon"), "{}", host.calls());
    }

    #[test]
    fn a_daemon_that_never_answers_names_its_socket() {
        let host = Host::new();
        host.tern(false);
        // A daemon that starts and never answers; the waits take no time here.
        host.fake("setsid", "exit 0");
        host.fake("systemctl", "exit 1");
        host.fake("sleep", "exit 0");
        let (code, out, err) = host.start(Server::Tern);
        assert_eq!(code, Some(1), "{out}");
        assert_eq!(
            err,
            format!("Tern's session daemon did not answer on {}", host.socket())
        );
    }

    #[test]
    fn a_host_without_a_runtime_directory_refuses_instead_of_a_socket_at_the_root() {
        let host = Host::new();
        host.tern(false);
        host.no_systemd();
        // No XDG_RUNTIME_DIR, and no /run/user/<uid> for this uid.
        host.fake("id", "echo 4000000000");
        let output = std::process::Command::new("/bin/sh")
            .arg("-c")
            .arg(script(Server::Tern))
            .env_clear()
            .env("HOME", host.dir.path())
            .env("PATH", format!("{}:/usr/bin:/bin", host.bin().display()))
            .output()
            .unwrap();
        assert_eq!(output.status.code(), Some(1));
        assert!(String::from_utf8_lossy(&output.stderr).contains("No runtime directory"));
        assert!(!host.calls().contains("daemon"), "{}", host.calls());
    }

    #[test]
    fn the_socket_a_start_uses_is_the_one_the_connect_looks_for() {
        let host = Host::new();
        host.tern(false);
        host.no_systemd();
        let (code, _, err) = host.start(Server::Tern);
        assert_eq!(code, Some(0), "{err}");
        assert!(
            host.calls()
                .contains(&format!("--socket {}", host.socket()))
        );
        let _listener = std::os::unix::net::UnixListener::bind(host.socket()).unwrap();
        let runner = crate::tern::host::LocalRunner {
            env: Some(vec![
                ("HOME".into(), host.dir.path().display().to_string()),
                (
                    "PATH".into(),
                    format!("{}:/usr/bin:/bin", host.bin().display()),
                ),
                (
                    "XDG_RUNTIME_DIR".into(),
                    host.dir.path().display().to_string(),
                ),
            ]),
            ..Default::default()
        };
        assert_eq!(
            crate::tern::host::socket(&runner).unwrap(),
            Some(host.socket())
        );
    }

    #[test]
    fn a_host_without_tern_says_so() {
        let host = Host::new();
        let output = std::process::Command::new("/bin/sh")
            .arg("-c")
            .arg(script(Server::Tern))
            .env_clear()
            .env("HOME", host.dir.path())
            .env("PATH", host.bin())
            .output()
            .unwrap();
        assert_eq!(output.status.code(), Some(127));
        assert_eq!(
            String::from_utf8_lossy(&output.stdout).trim(),
            "tern is not installed here"
        );
    }

    #[test]
    fn systemd_run_is_tried_first_and_setsid_follows_its_failure() {
        let under_systemd = |systemd_run: &str| {
            let host = Host::new();
            host.tern(false);
            host.fake("systemctl", "exit 0");
            host.fake("systemd-run", systemd_run);
            host.fake("setsid", "exec \"$@\"");
            let (code, out, err) = host.start(Server::Tern);
            assert_eq!((code, out.as_str()), (Some(0), "Tern started"), "{err}");
            let calls = host.calls();
            assert!(
                calls.contains("systemctl --user show-environment"),
                "{calls}"
            );
            let unit = calls
                .lines()
                .find(|call| call.starts_with("systemd-run "))
                .unwrap()
                .to_owned();
            assert!(
                unit.starts_with("systemd-run --user --quiet --collect --unit herdline-tern-"),
                "{unit}"
            );
            assert!(
                unit.ends_with(&format!("tern daemon --socket {}", host.socket())),
                "{unit}"
            );
            calls.contains("setsid ")
        };
        // systemd-run starts the daemon (its options shifted off): no setsid.
        assert!(!under_systemd("shift 5; \"$@\" &"));
        // A systemd-run that fails is followed by the detached start.
        assert!(under_systemd("exit 1"));
    }

    #[test]
    fn the_herdr_core_start_is_its_own_server_start_or_says_it_is_missing() {
        let host = Host::new();
        let (code, out, _) = host.start(Server::HerdrCore);
        assert_eq!(
            (code, out.as_str()),
            (Some(127), "herdr-core is not installed here")
        );
        host.fake("herdr-core", "echo started");
        let (code, out, _) = host.start(Server::HerdrCore);
        assert_eq!((code, out.as_str()), (Some(0), "started"));
        assert_eq!(host.calls().trim(), "herdr-core server start");
    }
}
