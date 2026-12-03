"""Name the thread of a Codex attached to the shared app-server, in Herdr's own
`agent_session` shape, for a classic Herdr pane that reports none.

A Codex started by Herdline's New tab runs `codex --remote unix://<socket>`;
its thread lives in the shared app-server, which Herdr's own detection (a
rollout the process holds open, or its hooks, which the server runs) does not
see. `core_agent.remote_thread` asks that server which loaded thread is this
TUI's (this working directory, created since the process started, no other
Codex there); this script is appended to `core_agent.py`.

stdin: Herdr's `pane get` report, then a `@@proc` line, then its
`pane process-info` report. Prints the pane report, with `agent_session`
{agent codex, kind id, source herdline:codex-remote, value} added only when:

* the pane's agent is `codex` and Herdr reports no session for it;
* exactly one foreground process of the pane is the Codex, and its own argv
  attaches it to the standard control socket (`--remote unix://`);
* `remote_thread` proves exactly one thread for it.

Anything else prints the report as it came: a hand-started Codex is unchanged.
"""


def bind(pane_text, proc_text):
    pane = json.loads(pane_text)
    info = pane["result"]["pane"]
    if info.get("agent") != "codex" or info.get("agent_session"):
        return None
    processes = json.loads(proc_text)["result"]["process_info"]["foreground_processes"]
    pids = {p["pid"] for p in processes if isinstance(p, dict) and p.get("name") == "codex" and isinstance(p.get("pid"), int)}
    if len(pids) != 1:
        return None
    (pid,) = pids
    argv, cwd = argv_of(pid), cwd_of(pid)
    if not argv or not cwd:
        return None
    try:
        path = remote_socket(argv)
        if path is None:
            return None
        subject = Subject("codex", pid, argv, cwd)
        if rivals("codex", set(subject.tree), cwd):
            return None
        thread = remote_thread(subject, path)
    except Refused:
        return None
    info["agent_session"] = {"agent": "codex", "kind": "id", "source": "herdline:codex-remote", "value": thread}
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
