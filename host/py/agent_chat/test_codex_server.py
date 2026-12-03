"""codex_server.py against a fake `codex` that binds the control socket the way
`app-server --listen unix://` does."""
import os
from pathlib import Path
import signal
import socket
import subprocess
import sys
import tempfile
import textwrap
import time
import unittest

SCRIPT = Path(__file__).with_name('codex_server.py')

FAKE = textwrap.dedent('''\
    #!%(py)s
    import os, socket, sys, time
    home = os.environ["CODEX_HOME"]
    log = open(home + "/calls", "a"); log.write(" ".join(sys.argv[1:]) + "\\n"); log.close()
    def serve():
        d = home + "/app-server-control"; os.makedirs(d, exist_ok=True)
        path = d + "/app-server-control.sock"
        if os.path.exists(path): os.unlink(path)
        s = socket.socket(socket.AF_UNIX); s.bind(path); s.listen(8)
        while True: s.accept()
    if sys.argv[1:3] == ["app-server", "--listen"] and sys.argv[3] == "unix://" + home + "/app-server-control/app-server-control.sock":
        time.sleep(float(os.environ.get("FAKE_SLOW", "0"))); serve()
    sys.exit(3)
''' % {'py': sys.executable})


class Server(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory(prefix='herdline-codexsrv-')
        self.addCleanup(self.dir.cleanup)
        self.home = Path(self.dir.name) / '.codex'
        self.home.mkdir()
        self.codex = Path(self.dir.name) / 'codex'
        self.codex.write_text(FAKE)
        self.codex.chmod(0o755)
        self.addCleanup(self.reap)

    def reap(self):
        for pid in self.home.rglob('*.pid'):
            try:
                os.kill(int(pid.read_text()), signal.SIGKILL)
            except (OSError, ValueError):
                pass
        # The fake daemon's own server.
        out = subprocess.run(['pgrep', '-f', str(self.codex)], capture_output=True, text=True).stdout.split()
        for pid in out:
            try:
                os.kill(int(pid), signal.SIGKILL)
            except OSError:
                pass

    def ensure(self, **env):
        base = {'HOME': self.dir.name, 'CODEX_HOME': str(self.home), 'PATH': '/usr/bin:/bin', 'HERDLINE_CODEX_START': '8', **env}
        out = subprocess.check_output([sys.executable, '-B', str(SCRIPT), str(self.codex)], env=base, text=True, timeout=60)
        return out.strip()

    def calls(self):
        return (self.home / 'calls').read_text().splitlines()

    def sock(self):
        return str(self.home / 'app-server-control' / 'app-server-control.sock')


class Ensure(Server):
    def test_a_server_already_listening_is_used_and_nothing_is_started(self):
        d = self.home / 'app-server-control'
        d.mkdir()
        user = socket.socket(socket.AF_UNIX)
        self.addCleanup(user.close)
        user.bind(self.sock())
        user.listen(1)
        self.assertEqual(self.ensure(), 'SOCK ' + self.sock())
        self.assertFalse((self.home / 'calls').exists())

    def test_the_codex_daemon_is_never_run_and_one_owned_server_starts_per_codex_home(self):
        self.assertEqual(self.ensure(), 'SOCK ' + self.sock())
        self.assertEqual(self.calls(), ['app-server --listen unix://' + self.sock()])
        pid = int((self.home / 'herdline' / 'app-server.pid').read_text())
        self.assertEqual(self.ensure(), 'SOCK ' + self.sock())
        self.assertEqual(len(self.calls()), 1)
        self.assertEqual(int((self.home / 'herdline' / 'app-server.pid').read_text()), pid)

    def test_two_launches_at_once_start_one_server(self):
        env = {'HOME': self.dir.name, 'CODEX_HOME': str(self.home), 'PATH': '/usr/bin:/bin', 'FAKE_SLOW': '1.5', 'HERDLINE_CODEX_START': '8'}
        procs = [subprocess.Popen([sys.executable, '-B', str(SCRIPT), str(self.codex)], env=env, stdout=subprocess.PIPE, text=True) for _ in range(2)]
        outs = [p.communicate(timeout=60)[0].strip() for p in procs]
        self.assertEqual(outs, ['SOCK ' + self.sock()] * 2)
        self.assertEqual(len(self.calls()), 1)

    def test_no_server_at_all_is_a_failure_in_words_not_a_socket_path(self):
        self.codex.write_text('#!/bin/sh\nexit 3\n')
        out = subprocess.check_output(
            [sys.executable, '-B', str(SCRIPT), str(self.codex)],
            env={'HOME': self.dir.name, 'CODEX_HOME': str(self.home), 'PATH': '/usr/bin:/bin', 'HERDLINE_CODEX_START': '2'}, text=True, timeout=60,
        ).strip()
        self.assertEqual(out, 'FAIL slow')


if __name__ == '__main__':
    unittest.main()
