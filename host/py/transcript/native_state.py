"""The session an omp-native host's state file names, for an OMP no Herdline
hook labelled (identity.rs `native_claim`).

argv: the host's state file (absolute, `.json`). The host (`host.ts` of the
omp-native mod) writes `{port, token, pid, omp, session, ...}` there and
rewrites it when OMP's session file changes. Prints `{session, id, omp,
host}`: the file, the id its header names (after at most one OMP v1 title
slot), OMP's pid and the host's. Exits 12 while the host names no written
session yet, 3 for an unreadable or malformed state file.
"""

import json
import sys


def header_id(path):
    with open(path, "rb") as file:
        header = json.loads(file.readline(65536))
        if isinstance(header, dict) and header.get("type") == "title" and header.get("v") == 1:
            header = json.loads(file.readline(65536))
    if isinstance(header, dict) and header.get("type") == "session" and isinstance(header.get("id"), str):
        return header["id"]
    return None


def main():
    if len(sys.argv) != 2:
        return 3
    state_path = sys.argv[1]
    if not state_path.startswith("/") or not state_path.endswith(".json"):
        return 3
    try:
        with open(state_path, "rb") as file:
            state = json.loads(file.read(4096))
    except (OSError, ValueError):
        return 3
    if not isinstance(state, dict):
        return 3
    session, omp, host = state.get("session"), state.get("omp"), state.get("pid")
    if type(omp) is not int or omp <= 0 or type(host) is not int or host <= 0:
        return 3
    if not isinstance(session, str) or not session.startswith("/"):
        return 12
    try:
        session_id = header_id(session)
    except (OSError, ValueError):
        return 12
    if not session_id:
        return 12
    sys.stdout.write(json.dumps({"session": session, "id": session_id, "omp": omp, "host": host}))
    return 0


sys.exit(main())
