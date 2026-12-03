"""Makes sure this user's shared Codex app-server runs, for a Codex Herdline
starts (`codex --remote unix://<socket>`, whose thread `codex_ctl.py` then
controls). Run on the host by the launcher: argv is the absolute codex path.

Prints one line: `SOCK <path>` of the standard control socket
($CODEX_HOME/app-server-control/app-server-control.sock) once something
accepts connections there, else `FAIL <reason>`.

1. A server already listening there is used, whoever started it (a daemon
   the user started themselves included).
2. Otherwise a Herdline-owned `codex app-server --listen unix://<socket>`,
   started detached; one per CODEX_HOME: a lock makes concurrent launches
   start one, and a pid file in `$CODEX_HOME/herdline/` lets a later launch
   wait for the one it started instead of starting another.

`codex app-server daemon start` is never run: it installs a managed copy of
codex and leaves an updater process running.
"""

import fcntl
import os
import socket
import subprocess
import sys
import time

# How long a server just started is waited on (a test shortens it).
START = float(os.environ.get("HERDLINE_CODEX_START", "30"))


def live(path):
    probe = socket.socket(socket.AF_UNIX)
    probe.settimeout(3)
    try:
        probe.connect(path)
        return True
    except OSError:
        return False
    finally:
        probe.close()


def until(path, seconds):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if live(path):
            return True
        time.sleep(0.2)
    return live(path)


def ours(pid):
    """Whether `pid` is still an app-server (pid reuse is not ours)."""
    try:
        with open("/proc/%d/cmdline" % pid, "rb") as handle:
            argv = handle.read().split(b"\0")
    except OSError:
        return False
    return b"app-server" in argv


def main():
    codex = sys.argv[1]
    home = os.environ.get("CODEX_HOME") or os.path.join(os.path.expanduser("~"), ".codex")
    if not os.path.isabs(home):
        print("FAIL home")
        return
    sock = os.path.join(home, "app-server-control", "app-server-control.sock")
    if live(sock):
        print("SOCK " + sock)
        return
    own = os.path.join(home, "herdline")
    os.makedirs(own, mode=0o700, exist_ok=True)
    os.makedirs(os.path.dirname(sock), mode=0o700, exist_ok=True)
    with open(os.path.join(own, "app-server.lock"), "w") as lock:
        end = time.monotonic() + START
        while True:
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except OSError:
                if time.monotonic() > end:
                    print("FAIL locked")
                    return
                time.sleep(0.2)
        # Another launch may have finished while this one waited.
        if live(sock):
            print("SOCK " + sock)
            return
        pidfile = os.path.join(own, "app-server.pid")
        try:
            with open(pidfile) as handle:
                pid = int(handle.read().strip())
        except (OSError, ValueError):
            pid = 0
        if pid > 1 and ours(pid):
            # Started by an earlier launch and still coming up.
            print(("SOCK " + sock) if until(sock, START) else "FAIL slow")
            return
        try:
            with open(os.path.join(own, "app-server.log"), "ab") as log:
                server = subprocess.Popen(
                    [codex, "app-server", "--listen", "unix://" + sock],
                    stdin=subprocess.DEVNULL,
                    stdout=log,
                    stderr=log,
                    start_new_session=True,
                )
        except OSError:
            print("FAIL spawn")
            return
        with open(pidfile, "w") as handle:
            handle.write("%d\n" % server.pid)
        print(("SOCK " + sock) if until(sock, START) else "FAIL slow")


main()
