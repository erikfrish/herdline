"""Report a Tern pane as Herdr's pane and process reports would, from the
CLI's own `process` and `inspect` documents, and only while the pane still
makes exactly the confirmed claim: the same omp process in the foreground,
reporting the same session file, not exited.

argv: agent, session file, pid. stdin: `tern process --json` of the pane, a
`@@inspect` line, then `tern inspect --json`; the pane id is the sixth
argument. Prints the pane report, a `@@proc` line, then the process report.
A pane that is not that claim prints nothing and exits 3; an unreadable
document exits 1.
"""
import json
import sys

STATES = ("working", "blocked", "idle")


def main():
    if len(sys.argv) != 5:
        return 1
    agent, path, pid, pane = sys.argv[1:5]
    try:
        process_text, _, inspect_text = sys.stdin.read().partition("\n@@inspect\n")
        process = json.loads(process_text)
        inspect = json.loads(inspect_text)
    except ValueError:
        return 1
    panes = inspect.get("panes") if isinstance(inspect, dict) else None
    info = next((p for p in panes or [] if isinstance(p, dict) and str(p.get("pane")) == pane), None)
    foreground = process.get("foreground") if isinstance(process, dict) else None
    if not isinstance(info, dict):
        return 3
    if pid == "":
        # Hibernated Tern OMP pane: no live foreground process yet, confirmed by block.hibernated + --resume=<path>.
        block = None
        for s in inspect.get("sessions") or []:
            for t in (s.get("tabs") or []) if isinstance(s, dict) else []:
                for b in (t.get("blocks") or []) if isinstance(t, dict) else []:
                    if isinstance(b, dict) and str(b.get("id")) == pane:
                        block = b
                        break
        hibernated = info.get("hibernated") is True or (isinstance(block, dict) and block.get("hibernated") is True)
        exited = info.get("exited") is not None or (isinstance(block, dict) and block.get("exited") is not None)
        if not hibernated or exited:
            return 3
        cmd = (block.get("command") or "") if isinstance(block, dict) else ""
        if info.get("omp_session_file") != path and path not in cmd:
            return 3
        report = {
            "pane_id": pane,
            "terminal_id": pane,
            "agent": agent,
            "agent_status": "idle",
            "agent_session": {"agent": agent, "kind": "path", "value": path, "source": "herdline-tern:" + agent + ":hibernated"},
        }
        sys.stdout.write(json.dumps({"result": {"pane": report}}))
        sys.stdout.write("\n@@proc\n")
        sys.stdout.write(json.dumps({"result": {"process_info": {"foreground_processes": []}}}))
        return 0
    if not isinstance(foreground, dict):
        return 3
    if (
        info.get("exited") is not None
        or info.get("omp_session_file") != path
        or str(foreground.get("pid")) != pid
        or foreground.get("name") != agent
    ):
        return 3
    title = info.get("title") or ""
    if title == "\u03c0 !" or title.startswith("\u03c0 ! "):
        state = "blocked"
    elif info.get("working") is True:
        state = "working"
    else:
        state = "idle"
    report = {
        "pane_id": pane,
        "terminal_id": pane,
        "agent": agent,
        "agent_status": state,
        "agent_session": {"agent": agent, "kind": "path", "value": path, "source": "herdline-tern:" + agent},
    }
    sys.stdout.write(json.dumps({"result": {"pane": report}}))
    sys.stdout.write("\n@@proc\n")
    sys.stdout.write(json.dumps({"result": {"process_info": {"foreground_processes": [{"name": agent, "pid": int(pid)}]}}}))
    return 0


sys.exit(main())
