"""core_agent.codex: the thread of a Codex attached to the shared app-server
(`codex --remote unix://`), named by the server's own loaded threads."""
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest

HERE = Path(__file__).parent
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parent / 'agent_chat'))

import core_agent  # noqa: E402
import fake_codex  # noqa: E402



def uuid7(ms, tail):
    digits = '%012x' % int(ms) + '7' + '%03x' % tail + '8' + '0' * 15
    return '%s-%s-%s-%s-%s' % (digits[:8], digits[8:12], digits[12:16], digits[16:20], digits[20:32])


NOW = int(time.time() * 1000) + 1000
A = uuid7(NOW, 1)
B = uuid7(NOW + 5, 2)


class Server:
    """The control socket: a WebSocket server answering from `threads`."""

    def __init__(self, path, threads):
        self.threads, self.connections = threads, 0
        self.sock = socket.socket(socket.AF_UNIX)
        self.sock.bind(path)
        self.sock.listen(8)
        threading.Thread(target=self.accept, daemon=True).start()

    def accept(self):
        while True:
            try:
                conn, _ = self.sock.accept()
            except OSError:
                return
            self.connections += 1
            threading.Thread(target=self.serve, args=(conn,), daemon=True).start()

    def serve(self, conn):
        reader, writer = conn.makefile('rb'), conn.makefile('wb')
        try:
            fake_codex.handshake(reader, writer)
            while True:
                opcode, data = fake_codex.read_frame(reader)
                if opcode == 8:
                    return
                msg = __import__('json').loads(data)
                if 'id' not in msg:
                    continue
                method, params = msg['method'], msg.get('params') or {}
                if method == 'initialize':
                    result = {}
                elif method == 'thread/loaded/list':
                    result = {'data': list(self.threads), 'nextCursor': None}
                elif method == 'thread/read':
                    result = {'thread': self.threads[params['threadId']]}
                else:
                    result = {}
                fake_codex.write_frame(writer, {'id': msg['id'], 'result': result})
        except (EOFError, OSError):
            return
        finally:
            conn.close()


class Remote(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory(prefix='herdline-core-codex-')
        self.addCleanup(self.dir.cleanup)
        self.home = os.path.realpath(self.dir.name)
        self.cwd = os.path.join(self.home, 'work')
        os.makedirs(self.cwd)
        control = os.path.join(self.home, '.codex', 'app-server-control')
        os.makedirs(control)
        self.runtime = tempfile.mkdtemp(prefix='cdxsock-')
        self.addCleanup(lambda: __import__('shutil').rmtree(self.runtime, ignore_errors=True))
        self.standard = os.path.join(control, 'app-server-control.sock')
        self.threads = {}
        self.server = Server(os.path.join(self.runtime, 's'), self.threads)
        os.symlink(os.path.join(self.runtime, 's'), self.standard)
        self.addCleanup(self.server.sock.close)
        self.env = {k: os.environ.get(k) for k in ('HOME', 'CODEX_HOME')}
        os.environ['HOME'] = self.home
        os.environ.pop('CODEX_HOME', None)
        self.addCleanup(self.restore)

    def restore(self):
        for key, value in self.env.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value

    def thread(self, tid, **over):
        # What the server says of a thread with no turn yet: the time it is read
        # as `createdAt` and the reader's own name as `originator`.
        row = {'id': tid, 'cwd': self.cwd, 'originator': 'herdline', 'createdAt': int(time.time()), 'parentThreadId': None, 'forkedFromId': None}
        row.update(over)
        self.threads[tid] = row

    def resolve(self, argv=None):
        argv = argv or ['codex', '--remote', 'unix://']
        return core_agent.codex(core_agent.Subject('codex', os.getpid(), argv, self.cwd))

    def test_the_one_fresh_thread_of_this_directory_is_the_tuis(self):
        self.thread(A)
        subject = core_agent.Subject('codex', os.getpid(), ['codex', '--remote', 'unix://' + self.standard], self.cwd)
        self.assertEqual(core_agent.codex(subject), ('id', A))
        self.assertEqual(subject.proof, 'server')

    def test_two_threads_are_a_refusal_never_the_newest(self):
        self.thread(A)
        self.thread(B)
        with self.assertRaises(core_agent.Refused) as refused:
            self.resolve()
        self.assertEqual(refused.exception.code, core_agent.AMBIGUOUS)

    def test_threads_that_cannot_be_this_tuis_are_not_matches(self):
        self.thread(A, cwd='/elsewhere')
        # One from before this process started, and one whose id is no UUIDv7.
        self.thread(uuid7(time.time() * 1000 - 3600_000, 3))
        self.thread('0195f3a2-7c41-4d2e-9b1a-3f6c2d8e4a09')
        with self.assertRaises(core_agent.Refused) as refused:
            self.resolve()
        self.assertEqual(refused.exception.code, core_agent.NOT_FOUND)
        for over in ({'parentThreadId': B}, {'forkedFromId': B}):
            self.threads.clear()
            self.thread(A, **over)
            with self.assertRaises(core_agent.Refused):
                self.resolve()

    def test_only_the_standard_socket_is_spoken_to(self):
        self.thread(A)
        with self.assertRaises(core_agent.Refused) as refused:
            self.resolve(['codex', '--remote', 'unix:///tmp/other.sock'])
        self.assertEqual(refused.exception.code, core_agent.OUTSIDE)
        for argv in (['codex', '--remote', 'ws://127.0.0.1:1'], ['codex']):
            with self.assertRaises(core_agent.Refused):
                self.resolve(argv)
        self.assertEqual(self.server.connections, 0)

    def test_a_server_that_is_not_there_is_not_found(self):
        self.server.sock.close()
        os.unlink(os.path.join(self.runtime, 's'))
        self.thread(A)
        with self.assertRaises(core_agent.Refused) as refused:
            self.resolve()
        self.assertEqual(refused.exception.code, core_agent.NOT_FOUND)


class Classic(Remote):
    """codex_bind.py: the same proof, added to a classic pane report that names no session."""

    def bound(self, argv, session=None, name='codex'):
        script = Path(self.cwd) / 'tui.sh'
        script.write_text('#!/bin/sh\nsleep 30\n')
        script.chmod(0o755)
        tui = subprocess.Popen([str(script)] + argv, cwd=self.cwd, start_new_session=True)
        self.addCleanup(lambda: (os.killpg(tui.pid, 9), tui.wait()))
        time.sleep(0.2)
        pane = {'result': {'pane': {'pane_id': 'p1', 'agent': 'codex', **({'agent_session': session} if session else {})}}}
        proc = {'result': {'process_info': {'foreground_processes': [{'name': name, 'pid': tui.pid}]}}}
        code = (HERE / 'core_agent.py').read_text() + '\n' + (HERE / 'codex_bind.py').read_text()
        out = subprocess.check_output(
            [sys.executable, '-B', '-c', code], input=json.dumps(pane) + '\n@@proc\n' + json.dumps(proc),
            env={'HOME': self.home, 'PATH': '/usr/bin:/bin'}, text=True, timeout=30,
        )
        return json.loads(out)['result']['pane']

    def test_a_pane_that_names_no_session_gets_the_servers_thread(self):
        self.thread(A)
        got = self.bound(['--remote', 'unix://'])
        self.assertEqual(got['agent_session'], {'agent': 'codex', 'kind': 'id', 'source': 'herdline:codex-remote', 'value': A})

    def test_a_session_herdr_named_a_hand_started_codex_and_two_threads_stay_as_they_were(self):
        self.thread(A)
        named = {'agent': 'codex', 'kind': 'id', 'value': B}
        self.assertEqual(self.bound(['--remote', 'unix://'], session=named)['agent_session'], named)
        self.assertNotIn('agent_session', self.bound([]))
        self.assertEqual(self.server.connections, 0)
        self.thread(B)
        self.assertNotIn('agent_session', self.bound(['--remote', 'unix://']))
        self.threads.clear()
        self.thread(A)
        self.assertNotIn('agent_session', self.bound(['--remote', 'unix://'], name='other'))


if __name__ == '__main__':
    unittest.main()
