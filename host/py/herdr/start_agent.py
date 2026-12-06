"""Starts an agent in a fresh Herdr pane, only while it is still that pane.

Run as `python3 - HERDR SESSION PANE TAB TERMINAL KIND NAME ARGS_JSON`.
Exits 20 when the pane cannot be read and 21 when it is no longer the
created one (another terminal or tab, or an agent already runs there),
printing nothing; otherwise prints what `herdr agent start` answered and
exits with its code.
"""

import json
import subprocess
import sys

herdr, session, pane, tab, terminal, kind, name, args = sys.argv[1:]
before = subprocess.run([herdr, '--session', session, 'pane', 'get', pane], stdin=subprocess.DEVNULL, capture_output=True, timeout=15)
if before.returncode:
    sys.exit(20)
reported = json.loads(before.stdout)['result']['pane']
if reported.get('terminal_id') != terminal or reported.get('tab_id') != tab or reported.get('agent'):
    sys.exit(21)
command = [herdr, '--session', session, 'agent', 'start', name, '--kind', kind, '--pane', pane, '--timeout', '45000']
if json.loads(args):
    command += ['--'] + json.loads(args)
result = subprocess.run(command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=50)
data = result.stdout if result.stdout else result.stderr
sys.stdout.buffer.write(data)
sys.exit(result.returncode)
