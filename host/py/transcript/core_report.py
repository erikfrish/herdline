"""Report a herdr-core terminal as Herdr's pane and process reports would,
from the record a live `herdr-core get` just returned, and only while that
record still makes exactly the confirmed claim.

argv: pane, address, agent, session file, session id, pid and expected
process start (empty when unbound), as native confirmed them. stdin: the terminal record. Prints the pane report, a
`@@proc` line, then the process report. A record that is not that claim
(another terminal, finished, relabelled, another session or another
foreground process), prints nothing and exits 3, so the command stops
before it reads any file or endpoint; an unreadable record exits 1.

A terminal no hook labelled is held by a *resolved* claim (a ninth argument,
JSON `{"fg", "kind", "process"}`): it holds only while the live foreground is
that very process (pid and start), and the session the host proves for it now
(`core_agent.resolve`) is still the one confirmed. It is reported with the
foreground record itself, or the descendant the proof names (OMH's TUI), so
Herdr's own per-agent process rules read it unchanged.

The foreground is the labelled pid, or a wrapper that runs the agent as its
child (identity.rs `of`): Herdr's session-restore `flock`, or the shell the
omp-native mod's view switch runs the agent under (`sh -c SWITCH_LINE sh
[env NAME=value...] agent ...`), on exactly the labelled file or with the
hook's `herdline.parent` naming the wrapper itself (for an agent that switched
session since), or the omp-native desktop mod's host (`bun
.../omp-native/host.ts ... -- agent`) named by `herdline.parent`. All fork, so
the label names the child.

An OMP that host runs with no Herdline label at all holds while the live
foreground is that host and its `--state` file names exactly the session and
OMP pid for that host's pid (`native_held`).
"""

import json
import sys

STATES = ("idle", "working", "blocked", "done")
# The line the omp-native view switch runs the agent under (identity.rs `SWITCH_LINE`).
SWITCH_LINE = '"$@"; exec "${SHELL:-sh}" -i'


def mapping(value):
    return value if isinstance(value, dict) else {}


def base(arg):
    return arg.rsplit("/", 1)[-1]


def after_switch(argv, agent):
    """Where `agent` starts under the view switch's shell, exactly
    `sh -c SWITCH_LINE sh [env NAME=value...] agent ...`, else None."""
    if argv[:4] != ["sh", "-c", SWITCH_LINE, "sh"]:
        return None
    at = 4
    if at < len(argv) and argv[at] == "env":
        at += 1
        while at < len(argv) and "=" in argv[at] and argv[at].index("=") > 0 and not argv[at].startswith("-"):
            at += 1
    return at if at < len(argv) and base(argv[at]) == agent else None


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
    return after_switch(argv, agent)


def wraps(argv, agent, path):
    """Whether `argv` is a flock or the view switch's shell running `agent` on exactly `path`."""
    if not isinstance(argv, list) or not argv or not all(isinstance(arg, str) for arg in argv):
        return False
    at = runs(argv, agent) if base(argv[0]) == "flock" else after_switch(argv, agent)
    if at is None:
        return False
    return any(
        i not in (0, at) and path in (arg, arg.removeprefix("--resume="), arg.removeprefix("--session="))
        for i, arg in enumerate(argv)
    )


def native_state(argv, agent):
    """The state file (`--state`, absolute `.json`) of the omp-native host
    `argv` runs `agent` under, else None (identity.rs `native_host`)."""
    at = runs(argv, agent)
    if at is None or base(argv[0]) != "bun":
        return None
    options = argv[2:at - 1]
    if "--state" not in options:
        return None
    i = options.index("--state") + 3
    state = argv[i] if i < at - 1 else None
    return state if state and state.startswith("/") and state.endswith(".json") else None


def native_held(record, foreground, address, path, pid, live_pid):
    """An OMP the omp-native host runs with no Herdline label: held while the
    live foreground is that host and its state file names exactly this
    session and OMP pid for that very host (identity.rs `native_claim`)."""
    labels = mapping(record.get("labels"))
    if any(key.startswith("herdline.") for key in labels) or type(live_pid) is not int:
        return False
    if record.get("address") != address or record.get("state") != "live" or not pid.isdecimal():
        return False
    state_path = native_state(foreground.get("argv"), "omp")
    if not state_path:
        return False
    try:
        with open(state_path, "rb") as file:
            state = json.loads(file.read(4096))
    except (OSError, ValueError):
        return False
    return (
        isinstance(state, dict)
        and state.get("pid") == live_pid
        and state.get("session") == path
        and type(state.get("omp")) is int
        and str(state.get("omp")) == pid
    )


def resolved(record, claim, pane, address, agent, path, start):
    """Report a resolved claim, or exit 3 when the record no longer is it."""
    foreground = mapping(record.get("foreground"))
    live_start = record.pop("_phone_start", None)
    fg = claim.get("fg")
    argv = foreground.get("argv")
    cwd = foreground.get("cwd")
    held = (
        record.get("address") == address
        and record.get("state") == "live"
        and type(fg) is int
        and foreground.get("pid") == fg
        and start.isdecimal()
        and type(live_start) is int
        and str(live_start) == start
        and isinstance(argv, list)
        and all(isinstance(arg, str) for arg in argv)
        and isinstance(cwd, str)
    )
    if not held:
        return 3
    try:
        again = resolve(agent, fg, argv, cwd, record.get("pid") if type(record.get("pid")) is int else None, address)
    except Refused:
        return 3
    moved = again.get("process") or {}
    if again["kind"] != claim.get("kind") or again["value"] != path or moved.get("pid") != claim.get("process"):
        return 3
    state = mapping(record.get("status")).get("state")
    process = dict(moved) if moved else {"name": foreground.get("name"), "pid": fg, "argv": argv, "cwd": cwd}
    process["start"] = live_start
    report = {
        "pane_id": pane,
        "terminal_id": address,
        "agent": agent,
        "agent_status": state if state in STATES else "unknown",
        "agent_session": {"agent": agent, "kind": again["kind"], "value": path, "source": "herdline-core:" + agent},
    }
    if agent == "gemini":
        # As Herdr shows a Herdline-launched Gemini: its binding tokens, and
        # where its sidecar lives (the reader proves it again before and after).
        report["tokens"] = {"hl_gemini_id": path, "hl_gemini_pid": str(fg), "hl_gemini_gen": again.get("gen")}
        report["sidecar"] = again.get("sidecar")
    sys.stdout.write(json.dumps({"result": {"pane": report}}))
    sys.stdout.write("\n@@proc\n")
    info = {"pane_id": pane, "shell_pid": record.get("pid"), "foreground_processes": [process]}
    sys.stdout.write(json.dumps({"result": {"process_info": info}}))
    return 0


def main():
    if len(sys.argv) not in (8, 9):
        return 1
    pane, address, agent, path, session_id, pid, start = sys.argv[1:8]
    try:
        record = json.load(sys.stdin)
    except ValueError:
        return 1
    if not isinstance(record, dict):
        return 1
    if len(sys.argv) == 9:
        try:
            claim = json.loads(sys.argv[8])
        except ValueError:
            return 1
        return resolved(record, claim, pane, address, agent, path, start) if isinstance(claim, dict) else 1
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
    ) or (
        agent == "omp"
        and native_held(record, foreground, address, path, pid, live_pid)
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
