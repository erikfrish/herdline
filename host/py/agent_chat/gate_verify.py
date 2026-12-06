"""Agent Chat's gate: passes only a pane report that is exactly the expected instance.

Run as `python3 - REPORT PANE_ID TERMINAL_ID PID SESSION_REF AGENT SOURCE KIND`.
REPORT is a file holding the transcript's pane report (`@@pane`, the pane
JSON, `@@proc`, the process JSON). Prints the pane's root pid (its shell, or
0) and exits 0 when every field matches; exits 3 when the report is readable
but names something else, and 2 when it cannot be read.
"""

import json
import sys

report = open(sys.argv[1], "rb").read()
if not report.startswith(b"@@pane\n"):
    sys.exit(2)
head, sep, rest = report.partition(b"\n@@proc\n")
if not sep:
    sys.exit(2)
process, _, _ = rest.partition(b"\n@@file ")
try:
    pane = json.loads(head[len(b"@@pane\n"):])
    proc = json.loads(process) if process.strip() else {}
    result = pane["result"]["pane"]
    session = result["agent_session"]
    agent = session["agent"]
    kind, value = session["kind"], session["value"]
    source = session.get("source")
    if not isinstance(agent, str) or not isinstance(value, str):
        sys.exit(2)
    if kind not in ("path", "id") or not (isinstance(source, str) or source is None):
        sys.exit(2)
    if source is None:
        source = "herdr:" + agent
    pid = None
    info = proc.get("result", {}).get("process_info", {})
    for entry in info.get("foreground_processes") or []:
        if entry.get("name") == agent:
            found = entry.get("pid")
            pid = found if isinstance(found, int) and found > 0 else None
            break
    shell = info.get("shell_pid")
    root = shell if isinstance(shell, int) and not isinstance(shell, bool) and shell > 1 else 0
except Exception:
    sys.exit(2)

want = sys.argv[2:]
want_pid = None if want[2] == "-" else int(want[2])
if pid is None or want_pid is None or want_pid <= 0:
    sys.exit(2)
# The process report must be this pane's too: its shell_pid becomes the
# pane root the control scripts trust.
ok = (
    result.get("pane_id") == want[0]
    and info.get("pane_id") == want[0]
    and result.get("terminal_id") == want[1]
    and pid == want_pid
    and value == want[3]
    and agent == want[4]
    and source == want[5]
    and kind == want[6]
)
if ok:
    print(root)
sys.exit(0 if ok else 3)
