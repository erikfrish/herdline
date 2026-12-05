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
}

impl Server {
    pub fn parse(name: &str) -> Option<Self> {
        match name {
            "herdr-core" => Some(Self::HerdrCore),
            "tern" => Some(Self::Tern),
            _ => None,
        }
    }
}

/// herdr-core starts its core with `server start`, which returns once the
/// core answers. Tern's daemon runs in the foreground, so it is started
/// detached from the SSH session, then waited for on its socket.
pub fn script(server: Server) -> String {
    match server {
        Server::HerdrCore => r#"p=$(command -v herdr-core) || p=$HOME/.local/bin/herdr-core
[ -x "$p" ] || { echo "herdr-core is not installed here"; exit 127; }
exec "$p" server start </dev/null"#
            .to_owned(),
        Server::Tern => format!(
            r#"{find}
s=${{TERN_DAEMON_SOCKET:-$XDG_RUNTIME_DIR/tern/daemon.sock}}
"$t" ls --json >/dev/null 2>&1 && {{ echo "Tern is already running"; exit 0; }}
mkdir -p "$(dirname "$s")"
# Under the user's systemd, outside the SSH login, so ending the link keeps it;
# without one, detached from the SSH command.
if command -v systemd-run >/dev/null 2>&1 && systemctl --user show-environment >/dev/null 2>&1; then
    systemd-run --user --quiet --collect --unit "herdline-tern-$(date +%s)" "$t" daemon --socket "$s" </dev/null >/dev/null 2>&1 \
        || nohup setsid "$t" daemon --socket "$s" </dev/null >/dev/null 2>&1 &
else
    nohup setsid "$t" daemon --socket "$s" </dev/null >/dev/null 2>&1 &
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
        ),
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
        assert!(tern.contains("setsid"), "the daemon must outlive the SSH command");
        assert!(tern.contains("systemd-run --user"), "under systemd it leaves the SSH login");
    }

    #[test]
    fn the_tern_start_runs_in_a_shell_and_finds_a_daemon_it_started() {
        // A fake `tern` whose `ls` succeeds once its `daemon` has run.
        let dir = std::env::temp_dir().join(format!("hl-start-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let tern = dir.join("tern");
        std::fs::write(
            &tern,
            format!(
                "#!/bin/sh\nf={}/up\ncase \"$1\" in\n  ls) [ -f \"$f\" ] ;;\n  daemon) touch \"$f\"; sleep 2 ;;\nesac\n",
                dir.display()
            ),
        )
        .unwrap();
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(&tern, std::fs::Permissions::from_mode(0o755)).unwrap();
        let output = std::process::Command::new("sh")
            .arg("-c")
            .arg(script(Server::Tern))
            .env("TERN_EXE", &tern)
            .env("XDG_RUNTIME_DIR", &dir)
            .output()
            .unwrap();
        std::fs::remove_dir_all(&dir).ok();
        assert!(output.status.success(), "{}", String::from_utf8_lossy(&output.stderr));
        assert_eq!(String::from_utf8_lossy(&output.stdout).trim(), "Tern started");
    }
}
