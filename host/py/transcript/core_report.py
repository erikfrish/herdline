"""Report a herdr-core terminal as Herdr's pane and process reports would,
from the record a live `herdr-core get` just returned, and only while that
record still makes exactly the confirmed claim.

argv: pane, address, agent, session file, session id, pid and expected
process start (empty when unbound), as native confirmed them. stdin: the terminal record. Prints the pane report, a
`@@proc` line, then the process report. A record that is not that claim
(another terminal, finished, relabelled, another session or another
foreground process), prints nothing and exits 3, so the command stops
before it reads any file or endpoint; an unreadable record exits 1.

The foreground is the labelled pid, or a wrapper that runs the agent as its
child (identity.rs `of`): Herdr's session-restore `flock`, on exactly the
labelled file or with the hook's `herdline.parent` naming flock itself (for an
agent that switched session since), or the omp-native desktop mod's host
(`bun .../omp-native/host.ts ... -- agent`) named by `herdline.parent`. Both
fork, so the label names the child.
"""

import json
import sys

STATES = ("idle", "working", "blocked", "done")


def mapping(value):
    return value if isinstance(value, dict) else {}


def base(arg):
    return arg.rsplit("/", 1)[-1]


def runs(argv, agent):
    """Where `agent` starts in `argv` when it is a wrapper running it, else None."""
    if not isinstance(argv, list) or not all(isinstance(arg, str) for arg in argv):
        return None
    if argv and base(argv[0]) == "flock":
        return next((i for i, arg in enumerate(argv) if base(arg) == agent), None)
    # The omp-native host: `bun .../omp-native/host.ts [options] -- agent`.
    if len(argv) > 1 and base(argv[0]) == "bun" and argv[1].endswith("/omp-native/host.ts") and "--" in argv:
        at = len(argv) - argv[::-1].index("--")
        return at if at < len(argv) and base(argv[at]) == agent else None
    return None


def wraps(argv, agent, path):
    """Whether `argv` is a flock running `agent` on exactly `path`."""
    if not isinstance(argv, list) or not argv or not isinstance(argv[0], str) or base(argv[0]) != "flock":
        return False
    at = runs(argv, agent)
    if at is None:
        return False
    return any(
        i not in (0, at) and path in (arg, arg.removeprefix("--resume="), arg.removeprefix("--session="))
        for i, arg in enumerate(argv)
    )


def main():
    if len(sys.argv) != 8:
        return 1
    pane, address, agent, path, session_id, pid, start = sys.argv[1:]
    try:
        record = json.load(sys.stdin)
    except ValueError:
        return 1
    if not isinstance(record, dict):
        return 1
    labels = mapping(record.get("labels"))
    foreground = mapping(record.get("foreground"))
    state = mapping(record.get("status")).get("state")
    live_pid = foreground.get("pid")
    live_start = record.pop('_phone_start', None)
    held = (
        record.get("address") == address
        and record.get("state") == "live"
        and labels.get("herdline.agent") == agent
        and labels.get("herdline.session_file") == path
        and labels.get("herdline.session_id") == session_id
        and labels.get("herdline.pid") == pid
        and pid.isdecimal()
        and type(live_pid) is int
        and (
            str(live_pid) == pid
            or wraps(foreground.get("argv"), agent, path)
            or (labels.get("herdline.parent") == str(live_pid) and runs(foreground.get("argv"), agent) is not None)
        )
        and (not start or (type(live_start) is int and str(live_start) == start))
    )
    if not held:
        return 3
    report = {
        "pane_id": pane,
        "terminal_id": address,
        "agent": agent,
        "agent_status": state if state in STATES else "unknown",
        "agent_session": {
            "agent": agent,
            "kind": "path",
            "value": path,
            "source": "herdline-core:" + agent,
        },
    }
    # The agent's own pid; its process start proves the foreground's run.
    processes = [{"name": agent, "pid": int(pid)}]
    if type(live_start) is int and live_start > 0:
        processes[0]['start'] = live_start
    sys.stdout.write(json.dumps({"result": {"pane": report}}))
    sys.stdout.write("\n@@proc\n")
    sys.stdout.write(
        json.dumps({"result": {"process_info": {"foreground_processes": processes}}})
    )
    return 0


sys.exit(main())
