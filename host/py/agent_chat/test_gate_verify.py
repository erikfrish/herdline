"""gate_verify.py: the gate passes exactly the expected instance and nothing else."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).with_name('gate_verify.py')
WANT = ['w1:p1', 't1', '42', 'ses_1', 'opencode', 'herdr:opencode', 'id']


def report(pane=None, proc=None):
    pane = pane if pane is not None else {'result': {'pane': {
        'pane_id': 'w1:p1', 'terminal_id': 't1',
        'agent_session': {'agent': 'opencode', 'kind': 'id', 'value': 'ses_1'}}}}
    proc = proc if proc is not None else {'result': {'process_info': {
        'pane_id': 'w1:p1', 'shell_pid': 10,
        'foreground_processes': [{'name': 'opencode', 'pid': 42}]}}}
    return b'@@pane\n' + json.dumps(pane).encode() + b'\n@@proc\n' + json.dumps(proc).encode()


def verify(body, want=WANT):
    with tempfile.NamedTemporaryFile() as file:
        file.write(body)
        file.flush()
        done = subprocess.run([sys.executable, '-B', str(SCRIPT), file.name, *want], capture_output=True, text=True, timeout=10)
    return done.returncode, done.stdout.strip()


class Gate(unittest.TestCase):
    def test_the_expected_instance_passes_with_its_pane_root(self):
        self.assertEqual(verify(report()), (0, '10'))

    def test_any_field_naming_something_else_is_changed(self):
        for at, other in enumerate(['w1:p2', 't2', '43', 'ses_2', 'codex', 'herdr:codex', 'path']):
            want = list(WANT)
            want[at] = other
            code, out = verify(report(), want)
            # A pid the report does not hold is still a readable report.
            self.assertEqual((code, out), (3, ''), want)

    def test_a_process_report_of_another_pane_is_refused(self):
        proc = {'result': {'process_info': {'pane_id': 'w9:p9', 'shell_pid': 10,
                                            'foreground_processes': [{'name': 'opencode', 'pid': 42}]}}}
        self.assertEqual(verify(report(proc=proc)), (3, ''))

    def test_an_unreadable_report_is_unknown(self):
        for body in [b'', b'garbage', b'@@pane\n{}', b'@@pane\nnot json\n@@proc\n{}']:
            self.assertEqual(verify(body)[0], 2, body)

    def test_a_shell_pid_that_is_no_process_gives_root_zero(self):
        proc = {'result': {'process_info': {'pane_id': 'w1:p1', 'shell_pid': True,
                                            'foreground_processes': [{'name': 'opencode', 'pid': 42}]}}}
        self.assertEqual(verify(report(proc=proc)), (0, '0'))


if __name__ == '__main__':
    unittest.main()
