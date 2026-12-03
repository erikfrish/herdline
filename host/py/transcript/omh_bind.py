"""Name the Hermes session of an OMH TUI pane, in Herdr's own report shape.

OMH ("Oh My Hermes") runs Hermes behind its own TUI and tells Herdr only the
pane's state (`herdr pane report-agent --source omh:tui --agent omh`); it
keeps Herdr's Hermes plugin from naming the session (the plugin's pane id is
stripped from the gateway's environment). So the pane has agent `omh` and no
`agent_session`. The session is OMH's own record of the TUI that holds it
(`<omh home>/tui/live-sessions.json`, omh_tui_live_sessions/v1): an entry
`live` with the TUI's pid among its owners.

stdin: Herdr's `pane get` report, then a `@@proc` line, then its
`pane process-info` report (what the report script holds). Prints the pane
report, with `agent_session` {agent hermes, kind id, source
omh:live-sessions, value, hermes_home} added only when all of these hold,
else the pane report as it came:

* the pane's agent is `omh` and Herdr reports no session for it;
* a foreground process of the pane is the OMH TUI by its argv
  (`python -c '... from omh.tui.app import main ...'`; hermes.rs `omh_tui`);
* exactly one `live` entry, of one session, lists that very pid as an owner,
  on this boot, in a regular store file inside this user's home.

The OMH home is this shell's OMH_HOME, else ~/.omh; no other process's
environment is read.
"""

import json
import os
import re
import stat
import sys

ID = re.compile(r"^[A-Za-z0-9_-][A-Za-z0-9._-]{0,511}$")
SCHEMA = "omh_tui_live_sessions/v1"
MAX_BYTES = 256 * 1024
MARKER = "from omh.tui.app import main"


def tui(process):
    argv = process.get("argv")
    if not isinstance(argv, list) or not argv or not all(isinstance(a, str) for a in argv):
        return False
    if not os.path.basename(argv[0]).startswith("python"):
        return False
    return any(argv[i] == "-c" and MARKER in argv[i + 1] for i in range(1, len(argv) - 1))


def entries():
    home = os.path.realpath(os.environ["HOME"])
    omh = os.environ.get("OMH_HOME") or os.path.join(home, ".omh")
    if not omh.startswith("/"):
        return []
    path = os.path.realpath(os.path.join(omh, "tui", "live-sessions.json"))
    if os.path.commonpath([home, path]) != home:
        return []
    flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
    fd = os.open(path, flags)
    with os.fdopen(fd, "rb") as handle:
        if not stat.S_ISREG(os.fstat(handle.fileno()).st_mode):
            return []
        raw = handle.read(MAX_BYTES + 1)
    if len(raw) > MAX_BYTES:
        return []
    record = json.loads(raw.decode("utf-8"))
    if not isinstance(record, dict) or record.get("schema_version") != SCHEMA:
        return []
    found = record.get("sessions")
    return found if isinstance(found, list) else []


def boot():
    try:
        return open("/proc/sys/kernel/random/boot_id").read().strip()
    except OSError:
        return ""


def bind(pane_text, proc_text):
    pane = json.loads(pane_text)
    info = pane["result"]["pane"]
    if info.get("agent") != "omh" or info.get("agent_session"):
        return None
    processes = json.loads(proc_text)["result"]["process_info"]["foreground_processes"]
    pids = {p["pid"] for p in processes if isinstance(p, dict) and tui(p) and isinstance(p.get("pid"), int)}
    now = boot()
    held = {}
    for entry in entries():
        if not isinstance(entry, dict) or entry.get("state") != "live":
            continue
        owners = entry.get("owners")
        if not isinstance(owners, list) or not any(
            isinstance(o, dict) and o.get("pid") in pids and o.get("boot") in (now, "", None)
            for o in owners
        ):
            continue
        sid, home = entry.get("session_id"), entry.get("hermes_home")
        if isinstance(sid, str) and ID.match(sid) and isinstance(home, str) and home.startswith("/"):
            held[sid] = home
    if len(held) != 1:
        return None
    (sid, home), = held.items()
    info["agent_session"] = {"agent": "hermes", "kind": "id", "source": "omh:live-sessions", "value": sid, "hermes_home": home}
    return json.dumps(pane, separators=(",", ":"), ensure_ascii=False)


def main():
    text = sys.stdin.read()
    pane, _, proc = text.partition("\n@@proc\n")
    try:
        bound = bind(pane, proc)
    except (OSError, ValueError, KeyError, TypeError):
        bound = None
    sys.stdout.write(pane if bound is None else bound)


main()
