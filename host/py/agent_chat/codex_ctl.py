"""One Codex app-server call for the live thread a pane runs (agent_chat.rs).

argv: codex binary, op, thread id, request id, deliver_as, text, images json,
[payload json].
Prints exactly one line: a word, a tab, and a JSON payload.

Only the running shared app-server is spoken to, through
`codex app-server proxy`, which connects to its control socket and never
starts one. That socket speaks WebSocket (codex 0.173): the proxy relays raw
bytes, so the handshake and the text frames are done here. The socket is
looked for first, so no server means nothing runs. A thread the server has not
loaded is never acted on: acting could load (resume) it, which would be a
second agent on that session. Only a TUI attached to the shared server
(`codex --remote unix://`, which Herdline's New tab runs) has its thread
loaded there.

Ops: send (deliver auto/steer/queue), status, state, withdraw, promote, abort
(turn/interrupt), dialogs, submit, cancel (approvals and requestUserInput),
models, set_model, set_thinking, context.

Words: nodaemon, cli, notloaded (this route does not reach the pane's
agent); daemon, error, blocked, not_working, invalid, not_open (nothing was
asked of the thread); accepted, state, unknown, withdrawn, promoted, aborted,
dialogs, submitted, cancelled, models, model_set, thinking, context (the
server answered); doubt (a change was asked and its fate is unread).
"""

import base64
import json
import os
import re
import select
import subprocess
import sys
import time

WAIT = 20.0
# How long a rejoined thread is listened to for the requests it replays.
SETTLE = 1.0
# How long an answered request is waited on for the server's `resolved`.
RESOLVE = 5.0
MUTATIONS = (
    "turn/start",
    "turn/steer",
    "turn/interrupt",
    "thread/queue/add",
    "thread/queue/start",
    "thread/queue/delete",
    "thread/settings/update",
)
# Each queued text as the queue panel shows it, so a long queue fits the reply.
SHOWN = 2000
MAX_DIALOGS = 5
MAX_DETAIL = 4000
MAX_FIELDS = 50
MAX_OPTIONS = 100
MAX_DIALOG = 12000
MAX_MODEL_TEXT = 160
MODELS_FIT = 40000
DECISIONS = (("once", "Allow once"), ("always", "Always allow"), ("reject", "Reject"))
# The wire word of each decision a phone can give (CommandExecutionApprovalDecision).
WIRE = {"once": "accept", "always": "acceptForSession", "reject": "decline"}
APPROVALS = ("item/commandExecution/requestApproval", "item/fileChange/requestApproval")
QUESTIONS = "item/tool/requestUserInput"


class Broke(Exception):
    """The link or the answer failed; what it means depends on what was sent."""


def out(word, payload=None):
    sys.stdout.write(word + "\t" + json.dumps(payload, separators=(",", ":")) + "\n")
    sys.stdout.flush()
    sys.exit(0)


class Daemon:
    def __init__(self, codex):
        self.proc = subprocess.Popen(
            [codex, "app-server", "proxy"],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
        )
        self.buf = b""
        self.partial = b""
        self.last = 0
        self.mutated = False
        # The server's own requests seen (id -> message) and the ids it resolved.
        self.requests = {}
        self.resolved = set()
        self.handshake()

    def raw(self, data):
        try:
            self.proc.stdin.write(data)
            self.proc.stdin.flush()
        except OSError as error:
            raise Broke() from error

    def fill(self, end):
        """More bytes from the proxy; False when `end` passed first."""
        left = end - time.monotonic()
        if left <= 0:
            return False
        ready, _, _ = select.select([self.proc.stdout], [], [], left)
        if not ready:
            return False
        chunk = os.read(self.proc.stdout.fileno(), 65536)
        if not chunk:
            raise Broke()
        self.buf += chunk
        return True

    def handshake(self):
        key = base64.b64encode(os.urandom(16)).decode()
        self.raw(
            (
                "GET / HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                "Sec-WebSocket-Key: %s\r\nSec-WebSocket-Version: 13\r\n\r\n" % key
            ).encode()
        )
        end = time.monotonic() + WAIT
        while b"\r\n\r\n" not in self.buf:
            if not self.fill(end):
                raise Broke()
        head, self.buf = self.buf.split(b"\r\n\r\n", 1)
        if not head.startswith(b"HTTP/1.1 101"):
            raise Broke()

    def frame(self, opcode, data):
        mask = os.urandom(4)
        size = len(data)
        if size < 126:
            head = bytes([0x80 | opcode, 0x80 | size])
        elif size < 65536:
            head = bytes([0x80 | opcode, 0x80 | 126]) + size.to_bytes(2, "big")
        else:
            head = bytes([0x80 | opcode, 0x80 | 127]) + size.to_bytes(8, "big")
        self.raw(head + mask + bytes(byte ^ mask[at % 4] for at, byte in enumerate(data)))

    def write(self, message):
        self.frame(1, json.dumps(message).encode())

    def take(self):
        """One whole frame (fin, opcode, payload) from the buffer, or None."""
        buf = self.buf
        if len(buf) < 2:
            return None
        size, at = buf[1] & 0x7F, 2
        if buf[1] & 0x80:
            raise Broke()
        if size == 126:
            if len(buf) < 4:
                return None
            size, at = int.from_bytes(buf[2:4], "big"), 4
        elif size == 127:
            if len(buf) < 10:
                return None
            size, at = int.from_bytes(buf[2:10], "big"), 10
        if len(buf) < at + size:
            return None
        self.buf = buf[at + size :]
        return bool(buf[0] & 0x80), buf[0] & 0x0F, buf[at : at + size]

    def message(self, end):
        """The next JSON message, or None when `end` passed first."""
        while True:
            got = self.take()
            if got is None:
                if not self.fill(end):
                    return None
                continue
            fin, opcode, data = got
            if opcode == 9:
                self.frame(10, data)
            elif opcode == 8:
                raise Broke()
            elif opcode in (0, 1):
                self.partial += data
                if fin:
                    whole, self.partial = self.partial, b""
                    try:
                        msg = json.loads(whole)
                    except ValueError:
                        continue
                    if isinstance(msg, dict):
                        return msg

    def note(self, msg):
        """Keeps what is not an answer: the server's requests and what it resolved."""
        method = msg.get("method")
        if method is None:
            return
        if "id" in msg:
            self.requests[msg["id"]] = msg
        elif method == "serverRequest/resolved":
            self.resolved.add((msg.get("params") or {}).get("requestId"))

    def call(self, method, params):
        self.last += 1
        mine = self.last
        if method in MUTATIONS:
            self.mutated = True
        self.write({"id": mine, "method": method, "params": params})
        end = time.monotonic() + WAIT
        while True:
            msg = self.message(end)
            if msg is None:
                raise Broke()
            if msg.get("id") == mine and "method" not in msg:
                return msg
            # Notifications and the server's own requests are not ours to answer here.
            self.note(msg)

    def result(self, method, params):
        msg = self.call(method, params)
        if "error" in msg or not isinstance(msg.get("result"), dict):
            raise Broke()
        return msg["result"]

    def listen(self, seconds, until=None):
        """Reads for `seconds` (or until `until()`), keeping what comes."""
        end = time.monotonic() + seconds
        while not (until and until()):
            msg = self.message(end)
            if msg is None:
                return
            self.note(msg)


def queued(daemon, thread):
    got = daemon.result("thread/queue/list", {"threadId": thread})
    return [e for e in got.get("data") or [] if isinstance(e, dict)]


def state(daemon, thread, idle):
    entries = []
    for e in queued(daemon, thread):
        words = [p.get("text", "") for p in e.get("input") or [] if isinstance(p, dict) and p.get("type") == "text"]
        entries.append({"requestId": e.get("clientUserMessageId"), "text": "\n".join(words)[:SHOWN], "queue": "followUp"})
    return {"idle": idle, "queued": entries}


def after(daemon, thread, idle):
    """The queue after an admitted change: shown when readable, never a doubt on it."""
    try:
        return state(daemon, thread, idle)
    except Broke:
        return None


def running(daemon, thread):
    """The id of the thread's turn in progress, or None."""
    turns = daemon.result("thread/turns/list", {"threadId": thread, "limit": 1, "sortDirection": "desc"})
    live = [t for t in turns.get("data") or [] if isinstance(t, dict) and t.get("status") == "inProgress"]
    return live[0].get("id") if live else None


# ---- dialogs -------------------------------------------------------------


def text(value):
    return value if isinstance(value, str) else ""


def spans(value, extra=""):
    shown = [{"text": text(value)[:MAX_DETAIL]}] if text(value) else []
    if text(extra):
        shown.append({"text": " — " + text(extra)[:MAX_DETAIL], "style": "em"})
    return shown


def safe(value):
    return re.sub(r"[^A-Za-z0-9_-]", "-", str(value))[:100]


def dialog_id(request):
    """`per` + `cx_` for an approval, `que` + `cx_` for a question: both keyed by the
    request's own item, which every client of the thread sees alike."""
    params = request.get("params") or {}
    key = params.get("approvalId") or params.get("itemId")
    if not isinstance(key, str) or not key:
        return None
    return ("que" if request.get("method") == QUESTIONS else "per") + "cx_" + safe(key)


def granted(request):
    """The decisions a phone may give this approval."""
    wanted = (request.get("params") or {}).get("availableDecisions")
    if not isinstance(wanted, list):
        return [value for value, _ in DECISIONS]
    return [value for value, _ in DECISIONS if WIRE[value] in wanted]


def approval_dialog(request, ident):
    params = request.get("params") or {}
    command = request.get("method") == APPROVALS[0]
    blocks = []
    if text(params.get("reason")):
        blocks.append({"kind": "text", "spans": [{"text": params["reason"][:MAX_DETAIL]}]})
    lines = []
    if command and text(params.get("command")):
        lines.append(params["command"])
    if text(params.get("cwd")):
        lines.append("in " + params["cwd"])
    if not command and text(params.get("grantRoot")):
        lines.append("writes under " + params["grantRoot"])
    if lines:
        blocks.append({"kind": "pre", "text": "\n".join(lines)[:MAX_DETAIL]})
    blocks.append({"kind": "field", "field": {"name": "decision"}})
    allowed = granted(request)
    field = {
        "kind": "choice",
        "name": "decision",
        "label": [],
        "required": True,
        "options": [{"value": v, "label": [{"text": label}]} for v, label in DECISIONS if v in allowed],
    }
    return {
        "dialogId": ident,
        "kind": "permission",
        "title": ("Run a command" if command else "Apply file changes")[:200],
        "submittable": True,
        "form": {"sections": [{"title": [], "blocks": blocks}], "fields": [field], "hidden": []},
    }


class Unsupported(Exception):
    def __init__(self, reason, subject=""):
        super().__init__(reason)
        self.reason, self.subject = reason, subject[:120]


def question_dialog(request, ident):
    """A requestUserInput as one form: field qN per question, an option's label as
    its value (the answer names labels), free text where it has no options."""
    shown = {"dialogId": ident, "kind": "form", "title": "", "submittable": False, "cancellable": True}
    asked = (request.get("params") or {}).get("questions")
    try:
        if not isinstance(asked, list) or not 0 < len(asked) <= MAX_FIELDS or not all(isinstance(q, dict) for q in asked):
            raise Unsupported("size")
        fields, blocks = [], []
        for index, question in enumerate(asked):
            options = question.get("options")
            name = "q%d" % index
            label = spans(question.get("header"))
            if question.get("isSecret") is True or not isinstance(question.get("id"), str):
                raise Unsupported("field", text(question.get("header")))
            if isinstance(options, list) and options:
                if len(options) > MAX_OPTIONS or not all(isinstance(o, dict) and isinstance(o.get("label"), str) for o in options):
                    raise Unsupported("field", text(question.get("header")))
                field = {
                    "kind": "choice",
                    "name": name,
                    "label": label,
                    "required": True,
                    "multi": False,
                    "other": question.get("isOther") is True,
                    "options": [{"value": o["label"], "label": spans(o["label"], o.get("description")), "checked": False} for o in options],
                }
            else:
                field = {"kind": "text", "name": name, "label": label, "required": True, "type": "text", "value": "", "placeholder": ""}
            if text(question.get("question")):
                field["help"] = spans(question["question"])
            fields.append(field)
            blocks.append({"kind": "field", "field": {"name": name}})
        whole = dict(
            shown,
            title=text(asked[0].get("header"))[:200],
            submittable=True,
            form={"sections": [{"title": [], "blocks": blocks}], "fields": fields, "hidden": []},
        )
        if len(json.dumps(whole, separators=(",", ":"))) > MAX_DIALOG:
            raise Unsupported("size")
        return whole
    except Unsupported as why:
        return dict(shown, unsupported={"reason": why.reason, "subject": why.subject})


def rejoin(daemon, thread):
    """Joins the loaded thread as one more subscriber (no overrides, so nothing
    is reloaded) and returns the requests it replays, by dialog id."""
    daemon.requests.clear()
    got = daemon.call("thread/resume", {"threadId": thread, "excludeTurns": True})
    if "error" in got:
        raise Broke()
    daemon.listen(SETTLE)
    found = {}
    for request in daemon.requests.values():
        params = request.get("params") or {}
        ident = dialog_id(request)
        if (request.get("method") in APPROVALS or request.get("method") == QUESTIONS) and params.get("threadId") == thread and ident:
            found[ident] = request
    return found


def leave(daemon, thread):
    """Drops our subscription; the TUI's own stays. Never a doubt."""
    try:
        daemon.call("thread/unsubscribe", {"threadId": thread})
    except Broke:
        pass


def answers_of(request, data):
    """The wire answers for a form, or None when the phone's data does not fit it."""
    asked = (request.get("params") or {}).get("questions") or []
    if not isinstance(data, dict) or set(data) - {"q%d" % i for i in range(len(asked))}:
        return None
    answers = {}
    for index, question in enumerate(asked):
        value = data.get("q%d" % index)
        labels = [value] if isinstance(value, str) else value
        if not isinstance(labels, list) or len(labels) != 1 or not isinstance(labels[0], str) or not labels[0]:
            return None
        known = [o.get("label") for o in question.get("options") or []]
        if known and question.get("isOther") is not True and labels[0] not in known:
            return None
        answers[question["id"]] = {"answers": labels}
    return {"answers": answers}


# ---- models, effort, context ----------------------------------------------


def clipped(value):
    return value[:MAX_MODEL_TEXT] if isinstance(value, str) else ""


def catalog(daemon, provider):
    items, cursor = [], None
    for _ in range(5):
        params = {"limit": 100}
        if cursor:
            params["cursor"] = cursor
        got = daemon.result("model/list", params)
        for m in got.get("data") or []:
            if not isinstance(m, dict) or m.get("hidden") is True:
                continue
            ident = m.get("model") or m.get("id")
            if not isinstance(ident, str) or not ident:
                continue
            efforts = [
                e.get("reasoningEffort")
                for e in m.get("supportedReasoningEfforts") or []
                if isinstance(e, dict) and isinstance(e.get("reasoningEffort"), str)
            ]
            items.append(
                {
                    "provider": clipped(provider),
                    "id": clipped(ident),
                    "name": clipped(m.get("displayName")) or clipped(ident),
                    "reasoning": bool(efforts),
                    "variants": [clipped(e) for e in efforts],
                    "default": m.get("defaultReasoningEffort") if isinstance(m.get("defaultReasoningEffort"), str) else None,
                }
            )
        cursor = got.get("nextCursor")
        if not cursor:
            break
    return items


def public(item):
    return {k: v for k, v in item.items() if k != "default"}


def current_of(items, thread_obj, provider):
    model = thread_obj.get("model")
    found = next((m for m in items if m["id"] == model), None)
    if found is None and isinstance(model, str) and model:
        found = {"provider": clipped(provider), "id": clipped(model), "name": clipped(model), "reasoning": False, "variants": [], "default": None}
    return found


def effort_of(current, thread_obj):
    if not current or not current["variants"]:
        return None
    wanted = thread_obj.get("reasoningEffort")
    for level in (wanted, current.get("default"), current["variants"][0]):
        if level in current["variants"]:
            return level
    return None


def models(daemon, thread_obj):
    provider = thread_obj.get("modelProvider") or "codex"
    items = catalog(daemon, provider)
    current = current_of(items, thread_obj, provider)
    levels = list(current["variants"]) if current else []
    ordered = ([current] if current in items else []) + [m for m in items if m is not current]
    shown, size = [], 0
    for item in ordered:
        size += len(json.dumps(public(item), separators=(",", ":"))) + 1
        if size > MODELS_FIT:
            break
        shown.append(public(item))
    reply = {
        "current": public(current) if current else None,
        "thinking": effort_of(current, thread_obj) if levels else None,
        "levels": levels,
        "items": shown,
        "total": len(items),
    }
    return ("models_more" if len(shown) < len(items) else "models"), reply


def context(thread_obj, home):
    """The last turn's tokens against the window, from the rollout's own
    `token_count` events (the file the thread names, inside CODEX_HOME)."""
    path = thread_obj.get("path")
    if not isinstance(path, str) or not path:
        return None
    root = os.path.realpath(os.path.join(home, "sessions"))
    real = os.path.realpath(path)
    if os.path.commonpath([root, real]) != root or not real.endswith(".jsonl"):
        return None
    try:
        with open(real, "rb") as handle:
            handle.seek(0, os.SEEK_END)
            size = handle.tell()
            handle.seek(max(0, size - 512 * 1024))
            tail = handle.read()
    except OSError:
        return None
    for line in reversed(tail.split(b"\n")):
        if b"token_count" not in line:
            continue
        try:
            row = json.loads(line)
        except ValueError:
            continue
        payload = row.get("payload") if isinstance(row, dict) else None
        info = payload.get("info") if isinstance(payload, dict) and payload.get("type") == "token_count" else None
        last = info.get("last_token_usage") if isinstance(info, dict) else None
        used = last.get("total_tokens") if isinstance(last, dict) else None
        if not isinstance(used, int) or isinstance(used, bool) or used <= 0:
            continue
        found = {"tokens": used}
        window = info.get("model_context_window")
        if isinstance(window, int) and not isinstance(window, bool) and window > 0:
            found["contextWindow"] = window
            found["percent"] = round(used * 100.0 / window, 1)
        return found
    return None


# ---- the run -------------------------------------------------------------


def run(daemon, op, thread, rid, deliver, text_in, images, payload, home):
    init = daemon.call(
        "initialize",
        {"clientInfo": {"name": "herdline", "version": "1"}, "capabilities": {"experimentalApi": True}},
    )
    if "error" in init:
        out("daemon")
    daemon.write({"method": "initialized"})

    read = daemon.call("thread/read", {"threadId": thread})
    # The pane's own session was just verified; a daemon that cannot read it
    # keeps its threads elsewhere, so it is not the pane's agent either.
    if "error" in read:
        out("notloaded")
    thread_obj = (read.get("result") or {}).get("thread") or {}
    status = thread_obj.get("status") or {}
    kind = status.get("type")
    if kind == "notLoaded":
        out("notloaded")
    if kind not in ("idle", "active"):
        out("error")
    idle = kind == "idle"
    flags = status.get("activeFlags")

    if op == "state":
        out("state", state(daemon, thread, idle))

    if op == "status":
        if any(e.get("clientUserMessageId") == rid for e in queued(daemon, thread)):
            out("accepted", state(daemon, thread, idle))
        try:
            turns = daemon.result("thread/turns/list", {"threadId": thread, "limit": 5, "itemsView": "full"})
        except Broke:
            # A thread with no turn yet has none to list.
            if not idle:
                raise
            turns = {}
        for turn in turns.get("data") or []:
            for item in turn.get("items") or []:
                if isinstance(item, dict) and item.get("type") == "userMessage" and item.get("clientId") == rid:
                    out("accepted", state(daemon, thread, idle))
        out("unknown", state(daemon, thread, idle))

    if op == "withdraw":
        entry = next((e for e in queued(daemon, thread) if e.get("clientUserMessageId") == rid), None)
        if entry is None:
            out("withdrawn", {"withdrawn": False, "state": state(daemon, thread, idle)})
        got = daemon.result("thread/queue/delete", {"threadId": thread, "queuedSubmissionId": entry.get("id")})
        out("withdrawn", {"withdrawn": got.get("deleted") is True, "state": after(daemon, thread, idle)})

    if op == "promote":
        entry = next((e for e in queued(daemon, thread) if e.get("clientUserMessageId") == rid), None)
        if entry is None:
            out("promoted", False)
        if idle:
            got = daemon.result("thread/queue/start", {"threadId": thread, "queuedSubmissionId": entry.get("id")})
            out("promoted" if isinstance(got.get("turn"), dict) else "doubt", isinstance(got.get("turn"), dict))
        turn = running(daemon, thread)
        if turn is None:
            out("promoted", False)
        # Out of the queue and into the running turn: the entry is gone once deleted.
        gone = daemon.result("thread/queue/delete", {"threadId": thread, "queuedSubmissionId": entry.get("id")})
        if gone.get("deleted") is not True:
            out("promoted", False)
        got = daemon.result(
            "turn/steer",
            {"threadId": thread, "expectedTurnId": turn, "input": entry.get("input") or [], "clientUserMessageId": rid},
        )
        out("promoted" if got.get("turnId") == turn else "doubt", got.get("turnId") == turn)

    if op == "abort":
        if idle:
            out("aborted", False)
        turn = running(daemon, thread)
        if turn is None:
            out("aborted", False)
        daemon.result("turn/interrupt", {"threadId": thread, "turnId": turn})
        out("aborted", True)

    if op == "models":
        word, reply = models(daemon, thread_obj)
        out(word, reply)

    if op == "context":
        out("context", context(thread_obj, home))

    if op in ("set_model", "set_thinking"):
        asked = json.loads(payload)
        provider = thread_obj.get("modelProvider") or "codex"
        items = catalog(daemon, provider)
        now = current_of(items, thread_obj, provider)
        level = effort_of(now, thread_obj)
        if op == "set_model":
            entry = next((m for m in items if m["id"] == asked.get("model")), None)
            if entry is None:
                out("invalid")
            change = {"model": entry["id"]}
            # The effort stays only where the new model has it.
            if level in entry["variants"]:
                change["effort"] = level
            elif entry["default"] in entry["variants"]:
                change["effort"] = entry["default"]
        else:
            wanted = asked.get("level")
            if now is None or wanted not in now["variants"]:
                out("invalid")
            change = {"effort": wanted}
        daemon.result("thread/settings/update", dict(change, threadId=thread))
        if op == "set_model":
            out("model_set")
        out("thinking", change["effort"])

    if op == "dialogs":
        if not flags:
            out("dialogs", [])
        found = rejoin(daemon, thread)
        leave(daemon, thread)
        shown = [
            approval_dialog(request, ident) if request["method"] in APPROVALS else question_dialog(request, ident)
            for ident, request in found.items()
        ]
        out("dialogs_more" if len(shown) > MAX_DIALOGS else "dialogs", shown[:MAX_DIALOGS])

    if op in ("submit", "cancel"):
        asked = json.loads(payload)
        ident = asked["dialogId"]
        if not flags:
            out("not_open")
        found = rejoin(daemon, thread)
        request = found.get(ident)
        if request is None:
            leave(daemon, thread)
            out("not_open")
        if op == "submit" and request["method"] in APPROVALS:
            decision = asked.get("decision")
            if decision not in granted(request):
                leave(daemon, thread)
                out("invalid")
            reply = {"decision": WIRE[decision]}
        elif op == "submit":
            reply = answers_of(request, asked.get("answer"))
            if reply is None or not question_dialog(request, ident).get("submittable"):
                leave(daemon, thread)
                out("invalid")
        else:
            if request["method"] != QUESTIONS:
                leave(daemon, thread)
                out("invalid")
            # Declined: every question answered with nothing.
            reply = {"answers": {q["id"]: {"answers": []} for q in request["params"].get("questions") or [] if isinstance(q, dict) and "id" in q}}
        daemon.mutated = True
        daemon.write({"id": request["id"], "result": reply})
        daemon.listen(RESOLVE, lambda: request["id"] in daemon.resolved)
        if request["id"] not in daemon.resolved:
            out("doubt")
        leave(daemon, thread)
        out("submitted" if op == "submit" else "cancelled")

    if op != "send":
        out("error")
    # An approval or a question is open: answering it is a dialog's, not a send's.
    if flags and deliver != "queue":
        out("blocked")
    parts = [{"type": "text", "text": text_in, "text_elements": []}] if text_in else []
    parts += [{"type": "localImage", "path": path} for path in images]
    if idle:
        if deliver == "steer":
            out("not_working")
        got = daemon.result("turn/start", {"threadId": thread, "input": parts, "clientUserMessageId": rid})
        out("accepted" if isinstance(got.get("turn"), dict) else "doubt", after(daemon, thread, False))
    if deliver == "queue":
        got = daemon.result("thread/queue/add", {"threadId": thread, "input": parts, "clientUserMessageId": rid})
        out("accepted" if isinstance(got.get("queuedSubmission"), dict) else "doubt", after(daemon, thread, False))
    # Auto on a working agent steers it, as OMP's endpoint does: Send never
    # turns into a queued follow-up without saying so.
    turn = running(daemon, thread)
    if turn is None:
        out("not_working")
    got = daemon.result(
        "turn/steer",
        {"threadId": thread, "expectedTurnId": turn, "input": parts, "clientUserMessageId": rid},
    )
    out("accepted" if got.get("turnId") == turn else "doubt", after(daemon, thread, False))


def main():
    codex, op, thread, rid, deliver, text_in, images = sys.argv[1:8]
    payload = sys.argv[8] if len(sys.argv) > 8 else "{}"
    if text_in == "-":
        # The message comes on fd 3, never in the command line, which Linux
        # caps at 128 KiB an argument.
        with os.fdopen(3, "rb") as given:
            text_in = given.read().decode("utf-8")
    home = os.environ.get("CODEX_HOME") or os.path.join(os.path.expanduser("~"), ".codex")
    if not os.path.exists(os.path.join(home, "app-server-control", "app-server-control.sock")):
        out("nodaemon")
    try:
        daemon = Daemon(codex)
    except OSError:
        out("cli")
    except Broke:
        out("daemon")
    try:
        run(daemon, op, thread, rid, deliver, text_in, json.loads(images), payload, home)
    except Broke:
        # Past a change asked of the thread, any break may follow its admission.
        out("doubt" if daemon.mutated else "daemon")


if __name__ == "__main__":
    main()
