"""A fake `codex app-server proxy` for tests and the lab: the shared server's
real method names (codex 0.173 schema) over the WebSocket the control socket
speaks, relayed on stdio as the real proxy does.

State lives in a JSON file (path in `serve`), so one proxy process per call
sees what the last one did:

    {"threads": {id: {"status": "idle"|"active"|"notLoaded", "flags": [...],
                      "model", "effort", "provider", "path", "cwd", "created",
                      "queue": [...], "turns": [...]}},
     "models": [...], "pending": [{"id", "method", "params"}],
     "log": [[method, params], ...], "answers": {id: result}}

`hooks[method](state, params)` runs after the built-in handler of that method.
"""

import base64
import json
import os
import sys

DEFAULT_MODELS = [
    {
        "id": "gpt-6.2-sol",
        "model": "gpt-6.2-sol",
        "displayName": "GPT-6.2-Sol",
        "hidden": False,
        "defaultReasoningEffort": "medium",
        "supportedReasoningEfforts": [{"reasoningEffort": e, "description": e} for e in ("low", "medium", "high")],
    },
    {
        "id": "gpt-6-mini",
        "model": "gpt-6-mini",
        "displayName": "GPT-6 Mini",
        "hidden": False,
        "defaultReasoningEffort": "low",
        "supportedReasoningEfforts": [{"reasoningEffort": e, "description": e} for e in ("low", "medium")],
    },
    {"id": "secret", "model": "secret", "displayName": "Secret", "hidden": True, "supportedReasoningEfforts": []},
]


def load(path):
    try:
        with open(path) as handle:
            return json.load(handle)
    except OSError:
        return {"threads": {}}


def save(path, state):
    with open(path + ".tmp", "w") as handle:
        json.dump(state, handle)
    os.replace(path + ".tmp", path)


def read_exact(stream, size):
    data = b""
    while len(data) < size:
        chunk = stream.read(size - len(data))
        if not chunk:
            raise EOFError
        data += chunk
    return data


def read_frame(stream):
    head = read_exact(stream, 2)
    opcode, size = head[0] & 0x0F, head[1] & 0x7F
    if size == 126:
        size = int.from_bytes(read_exact(stream, 2), "big")
    elif size == 127:
        size = int.from_bytes(read_exact(stream, 8), "big")
    mask = read_exact(stream, 4) if head[1] & 0x80 else b""
    data = read_exact(stream, size)
    if mask:
        data = bytes(b ^ mask[i % 4] for i, b in enumerate(data))
    return opcode, data


def write_frame(stream, message):
    data = json.dumps(message).encode()
    if len(data) < 126:
        head = bytes([0x81, len(data)])
    elif len(data) < 65536:
        head = bytes([0x81, 126]) + len(data).to_bytes(2, "big")
    else:
        head = bytes([0x81, 127]) + len(data).to_bytes(8, "big")
    stream.write(head + data)
    stream.flush()


def handshake(stdin, stdout):
    request = b""
    while b"\r\n\r\n" not in request:
        byte = stdin.read(1)
        if not byte:
            raise EOFError
        request += byte
    key = next(line.split(b":", 1)[1].strip() for line in request.split(b"\r\n") if line.lower().startswith(b"sec-websocket-key"))
    import hashlib

    accept = base64.b64encode(hashlib.sha1(key + b"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").digest())
    stdout.write(b"HTTP/1.1 101 Switching Protocols\r\nconnection: Upgrade\r\nupgrade: websocket\r\nsec-websocket-accept: " + accept + b"\r\n\r\n")
    stdout.flush()


def thread_json(tid, t):
    status = {"type": t.get("status", "idle")}
    if status["type"] == "active":
        status["activeFlags"] = t.get("flags", [])
    return {
        "id": tid,
        "cwd": t.get("cwd", "/work"),
        "source": "vscode",
        "originator": "codex-tui",
        "createdAt": t.get("created", 0),
        "status": status,
        "model": t.get("model", "gpt-6.2-sol"),
        "modelProvider": t.get("provider", "openai"),
        "reasoningEffort": t.get("effort", "low"),
        "path": t.get("path"),
        "ephemeral": False,
    }


def result_of(state, method, p):
    """The built-in answer: a result dict, or ('error', message)."""
    threads = state["threads"]
    if method == "initialize":
        return {"userAgent": "fake/0.173.0", "codexHome": "/fake", "platformFamily": "unix", "platformOs": "linux"}
    if method == "thread/loaded/list":
        return {"data": [i for i, t in threads.items() if t.get("status", "idle") != "notLoaded"], "nextCursor": None}
    if method == "model/list":
        return {"data": state.get("models", DEFAULT_MODELS), "nextCursor": None}
    tid = p.get("threadId")
    t = threads.get(tid)
    if t is None:
        return ("error", "thread not found: %s" % tid)
    if method == "thread/read":
        return {"thread": thread_json(tid, t)}
    if t.get("status", "idle") == "notLoaded" and method != "thread/unsubscribe":
        return ("error", "thread not loaded")
    if method == "thread/queue/list":
        return {"data": t.setdefault("queue", []), "nextCursor": None}
    if method == "thread/queue/add":
        entry = {"id": "q%d" % (len(t.setdefault("queue", [])) + 1 + t.get("seq", 0)), "input": p["input"], "clientUserMessageId": p["clientUserMessageId"]}
        t["queue"].append(entry)
        return {"queuedSubmission": entry}
    if method == "thread/queue/delete":
        before = len(t.setdefault("queue", []))
        t["queue"] = [e for e in t["queue"] if e["id"] != p.get("queuedSubmissionId")]
        t["seq"] = t.get("seq", 0) + 1
        return {"deleted": len(t["queue"]) < before}
    if method == "thread/queue/start":
        t["status"] = "active"
        t.setdefault("turns", []).append({"id": "turn%d" % (len(t.get("turns", [])) + 1), "status": "inProgress", "items": []})
        return {"turn": {"id": t["turns"][-1]["id"]}}
    if method == "thread/turns/list":
        if not t.get("turns"):
            return ("error", "list_turns is not supported yet")
        return {"data": list(reversed(t["turns"]))[: p.get("limit") or 50], "nextCursor": None}
    if method == "turn/start":
        turn = {"id": "turn%d" % (len(t.setdefault("turns", [])) + 1), "status": "inProgress", "items": [{"type": "userMessage", "clientId": p.get("clientUserMessageId")}]}
        t["turns"].append(turn)
        t["status"] = "active"
        return {"turn": {"id": turn["id"]}}
    if method == "turn/steer":
        live = [x for x in t.get("turns", []) if x["status"] == "inProgress"]
        if not live or live[-1]["id"] != p.get("expectedTurnId"):
            return ("error", "expected turn mismatch")
        live[-1]["items"].append({"type": "userMessage", "clientId": p.get("clientUserMessageId")})
        return {"turnId": live[-1]["id"]}
    if method == "turn/interrupt":
        for x in t.get("turns", []):
            if x["id"] == p.get("turnId"):
                x["status"] = "interrupted"
        t["status"] = "idle"
        return {}
    if method == "thread/settings/update":
        if "model" in p:
            t["model"] = p["model"]
        if "effort" in p:
            t["effort"] = p["effort"]
        return {}
    if method == "thread/resume":
        if not t.get("turns"):
            return ("error", "list_turns is not supported yet")
        return {"thread": thread_json(tid, t), "model": t.get("model"), "reasoningEffort": t.get("effort")}
    if method == "thread/unsubscribe":
        return {"status": "unsubscribed"}
    return ("error", "unknown method %s" % method)


def serve(state_path, hooks=None, stdin=None, stdout=None):
    """One client connection, on stdio as the proxy relays it unless streams are given."""
    stdin, stdout = stdin or sys.stdin.buffer, stdout or sys.stdout.buffer
    handshake(stdin, stdout)
    state = load(state_path)
    while True:
        try:
            opcode, data = read_frame(stdin)
        except EOFError:
            return
        if opcode == 8:
            return
        if opcode != 1:
            continue
        msg = json.loads(data)
        state = load(state_path)
        method = msg.get("method")
        if method is None:
            # The client's answer to one of our requests.
            rid = msg.get("id")
            pending = next((r for r in state.get("pending", []) if r["id"] == rid), None)
            if pending is not None:
                state["pending"] = [r for r in state["pending"] if r["id"] != rid]
                state.setdefault("answers", {})[str(rid)] = msg.get("result")
                thread = pending["params"]["threadId"]
                save(state_path, state)
                write_frame(stdout, {"method": "serverRequest/resolved", "params": {"threadId": thread or "", "requestId": rid}})
            continue
        params = msg.get("params") or {}
        state.setdefault("log", []).append([method, params])
        if "id" not in msg:
            save(state_path, state)
            continue
        got = result_of(state, method, params)
        if hooks and method in hooks:
            hooks[method](state, params)
        save(state_path, state)
        if isinstance(got, tuple):
            write_frame(stdout, {"id": msg["id"], "error": {"code": -32601, "message": got[1]}})
            continue
        write_frame(stdout, {"id": msg["id"], "result": got})
        if method == "thread/resume":
            for request in state.get("pending", []):
                if request["params"].get("threadId") == params.get("threadId"):
                    write_frame(stdout, request)


if __name__ == "__main__":
    if sys.argv[1:3] != ["app-server", "proxy"]:
        sys.exit(2)
    serve(os.environ["FAKE_CODEX_STATE"])
