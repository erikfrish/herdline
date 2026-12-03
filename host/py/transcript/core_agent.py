"""Which session a herdr-core terminal's agent process runs, proved on the
host from the process itself. A library: `core_resolve.py` (first
resolution) and `core_report.py` (every later read) are appended to it.

`resolve(agent, fg, argv, cwd)` names the session of the agent whose
foreground process is `fg` (the pid, argv and cwd the core reports for the
terminal), or raises `Refused`. Proofs, strongest first; the first one that
names a session decides, and a proof that names two sessions refuses:

1. a session the process, or a descendant of it, has OPEN (/proc/<pid>/fd);
2. a registry the agent keeps that names the process's pid;
3. an explicit session id in the process's own argv;
4. only for Claude and Codex: the one session of this working directory
   written since the process started, when no other process of that agent
   runs there (a bare `claude` or `codex`);
5. only for a Codex attached to the shared app-server (`codex --remote
   unix://`), which holds no rollout open: the one thread that server has
   loaded for this working directory, created since the process started,
   when no other Codex runs there. The server is asked over its own control
   socket, the standard one under CODEX_HOME.

Nothing is guessed: no proof, or two sessions, or another agent in the same
folder is a refusal, never the newest file. Only HOME and the agent's own
home variables of THIS shell's environment pick roots; another process's
environment is not read. Every file named here lies inside HOME.
"""

import base64
import glob
import json
import os
import re
import socket
import stat
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

NOT_FOUND, AMBIGUOUS, OUTSIDE = "none", "ambiguous", "outside"


class Refused(Exception):
    """No session can be proved. `.code` is `none`, `ambiguous` or `outside`."""

    def __init__(self, code):
        super().__init__(code)
        self.code = code


UUID = r"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
ID = re.compile(r"^[A-Za-z0-9_][A-Za-z0-9._-]{0,511}$")
MAX_TREE = 256
MAX_JSON = 256 * 1024
NODE = ("node", "nodejs", "bun")

# Rust's `foreground_pid` names per agent (transcript.rs); `entry` is the npm
# package path some agents run as under node.
NAMES = {
    "claude": ("claude",),
    "codex": ("codex",),
    "opencode": ("opencode",),
    "qwen": ("qwen",),
    "hermes": ("hermes", "hermes-agent"),
    "kilo": ("kilo", "kilo-code"),
    "grok": ("grok",),
    "copilot": ("copilot",),
    "mastracode": ("mastracode",),
    "kimi": ("kimi", "kimi-code"),
    "gemini": ("gemini",),
    "letta": ("letta",),
    "pi": ("pi",),
    "omp": ("omp",),
}
MARKER = "from omh.tui.app import main"


def base(arg):
    return arg.rsplit("/", 1)[-1]


def home():
    return os.path.realpath(os.environ["HOME"])


def inside(root, path):
    return os.path.commonpath([root, path]) == root


def in_home(path):
    """The canonical `path`, which must lie strictly inside HOME."""
    canonical = os.path.realpath(path)
    root = home()
    if canonical == root or not inside(root, canonical):
        raise Refused(OUTSIDE)
    return canonical


def own_dir(variable, default, *parts):
    """`$variable` (absolute) or `~/default`, joined with `parts`, inside HOME."""
    given = os.environ.get(variable)
    if given and not os.path.isabs(given):
        raise Refused(OUTSIDE)
    return in_home(os.path.join(given or os.path.join(home(), default), *parts))


# ---- processes -----------------------------------------------------------


def stat_fields(pid):
    try:
        with open("/proc/%d/stat" % pid, "rb") as handle:
            fields = handle.read(4096).rsplit(b")", 1)[1].split()
    except (OSError, IndexError):
        return None
    if fields[0] in (b"Z", b"X", b"x"):
        return None
    return int(fields[1]), int(fields[19])  # ppid, start ticks after boot


def argv_of(pid):
    try:
        with open("/proc/%d/cmdline" % pid, "rb") as handle:
            raw = handle.read(262144)
    except OSError:
        return []
    return [part.decode("utf-8", "replace") for part in raw.split(b"\0") if part] if raw else []


def cwd_of(pid):
    try:
        return os.readlink("/proc/%d/cwd" % pid)
    except OSError:
        return None


def name_of(pid):
    try:
        with open("/proc/%d/comm" % pid, "rb") as handle:
            return handle.read(64).decode("utf-8", "replace").strip()
    except OSError:
        return ""


def pids():
    for entry in os.listdir("/proc"):
        if entry.isdigit():
            yield int(entry)


def tree(fg):
    """`fg` and its live descendants, parents first, at most MAX_TREE."""
    children = {}
    for pid in pids():
        found = stat_fields(pid)
        if found:
            children.setdefault(found[0], []).append(pid)
    out, queue = [], [fg]
    while queue and len(out) < MAX_TREE:
        pid = queue.pop(0)
        if pid in out:
            continue
        out.append(pid)
        queue.extend(sorted(children.get(pid, [])))
    return out


def open_files(pid):
    """The canonical regular files `pid` holds open."""
    found = []
    directory = "/proc/%d/fd" % pid
    try:
        entries = os.listdir(directory)
    except OSError:
        return found
    for entry in entries:
        try:
            target = os.readlink(os.path.join(directory, entry))
        except OSError:
            continue
        if target.startswith("/") and not target.endswith(" (deleted)"):
            found.append(target)
    return found


def clock_ticks():
    return os.sysconf("SC_CLK_TCK")


def boot_time():
    with open("/proc/stat", "rb") as handle:
        for line in handle:
            if line.startswith(b"btime "):
                return int(line.split()[1])
    raise Refused(NOT_FOUND)


def started(ticks):
    """Wall-clock seconds a process started at `ticks` after boot."""
    return boot_time() + ticks / clock_ticks()


# ---- matching the agent's own argv ---------------------------------------


def stem(path):
    last = base(path)
    for extension in (".js", ".mjs", ".cjs"):
        if last.endswith(extension):
            return last[: -len(extension)]
    return last


def launches(agent, argv):
    """Whether `argv` runs `agent` itself: its own name, or a Node runtime
    whose script (the first argument after argv[0] that is no option) is it.
    Mirrors transcript.rs `foreground_pid`/`node_launch`."""
    if not argv:
        return False
    names = NAMES.get(agent, (agent,))
    if base(argv[0]) in names:
        return True
    if base(argv[0]) in NODE or base(argv[0]).startswith("node"):
        script = next((arg for arg in argv[1:] if not arg.startswith("-")), None)
        return script is not None and stem(script).lower() in names
    return False


def omh_tui(argv):
    return (
        bool(argv)
        and base(argv[0]).startswith("python")
        and any(argv[i] == "-c" and MARKER in argv[i + 1] for i in range(1, len(argv) - 1))
    )


def rivals(agent, mine, cwd):
    """How many processes outside `mine` run `agent` in `cwd`."""
    count = 0
    for pid in pids():
        if pid in mine or cwd_of(pid) != cwd:
            continue
        argv = argv_of(pid)
        if agent == "codex" and "app-server" in argv[1:3]:
            # The shared server and its proxies are not a second TUI.
            continue
        if launches(agent, argv) or (agent == "hermes" and omh_tui(argv)):
            # A child of one of ours (a Node wrapper's own binary) is ours.
            parent = stat_fields(pid)
            if parent and parent[0] in mine:
                continue
            count += 1
    return count


def option(argv, flags):
    """The value of the last of `flags` in `argv` (`--f v` or `--f=v`)."""
    value = None
    for index, arg in enumerate(argv):
        for flag in flags:
            if arg == flag and index + 1 < len(argv):
                value = argv[index + 1]
            elif arg.startswith(flag + "=") and flag.startswith("--"):
                value = arg[len(flag) + 1 :]
    return value


def one(found, code=NOT_FOUND):
    """The only element of the set `found`."""
    if not found:
        raise Refused(code)
    if len(found) > 1:
        raise Refused(AMBIGUOUS)
    return next(iter(found))


# ---- reading a store file -------------------------------------------------


def read_json(path):
    """A regular, link-free JSON file of at most MAX_JSON bytes, or None."""
    try:
        descriptor = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    except OSError:
        return None
    with os.fdopen(descriptor, "rb") as handle:
        if not stat.S_ISREG(os.fstat(handle.fileno()).st_mode):
            return None
        raw = handle.read(MAX_JSON + 1)
    if len(raw) > MAX_JSON:
        return None
    try:
        return json.loads(raw.decode("utf-8"))
    except ValueError:
        return None


def first_line(path):
    try:
        descriptor = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    except OSError:
        return None
    with os.fdopen(descriptor, "rb") as handle:
        if not stat.S_ISREG(os.fstat(handle.fileno()).st_mode):
            return None
        line = handle.readline(1 << 20)
    try:
        return json.loads(line) if line.endswith(b"\n") else None
    except ValueError:
        return None


class Subject:
    """What is known of the terminal's agent process."""

    def __init__(self, agent, fg, argv, cwd, root=None, terminal=None):
        found = stat_fields(fg)
        if found is None:
            raise Refused(NOT_FOUND)
        self.agent, self.fg, self.argv, self.cwd, self.root = agent, fg, argv, cwd, root
        self.terminal = terminal
        self.extra = {}
        self.start = found[1]
        self.tree = tree(fg)
        self.process = None  # the process that holds the proof, when not `fg`
        self.proof = None

    def files(self):
        return [path for pid in self.tree for path in open_files(pid)]

    def since(self, mtime, slack=2.0):
        """Whether a file last written at `mtime` is no older than the process."""
        return mtime >= started(self.start) - slack


# ---- the agents ----------------------------------------------------------


def uuid_ids(subject, pattern, root):
    """The ids named by open files whose path under `root` matches `pattern`."""
    ids = set()
    prefix = root + "/"
    for path in subject.files():
        if path.startswith(prefix):
            match = pattern.match(path[len(prefix) :])
            if match:
                ids.add(match.group(1))
    return ids


def claude(subject):
    config = own_dir("CLAUDE_CONFIG_DIR", ".claude")
    # The agent's own registry of its running processes: sessions/<pid>.json.
    registry = set()
    begin = started(subject.start)
    for pid in subject.tree:
        entry = read_json(os.path.join(config, "sessions", "%d.json" % pid))
        if not isinstance(entry, dict) or not re.fullmatch(UUID, str(entry.get("sessionId", ""))):
            continue
        ticks = stat_fields(pid)
        at = entry.get("startedAt")
        fresh = ticks is not None and (
            entry.get("procStart") == str(ticks[1])
            or (isinstance(at, (int, float)) and begin - 5 <= at / 1000 <= begin + 300)
        )
        if fresh:
            registry.add(entry["sessionId"])
    if registry:
        subject.proof = "registry"
        return "id", one(registry)
    projects = os.path.join(config, "projects")
    held = uuid_ids(subject, re.compile(r"^[^/]+/(%s)\.jsonl$" % UUID), projects)
    if held:
        subject.proof = "open"
        return "id", one(held)
    wanted = option(subject.argv, ["--resume", "-r", "--session-id"])
    if wanted and re.fullmatch(UUID, wanted) and "--fork-session" not in subject.argv:
        subject.proof = "argv"
        return "id", wanted
    # A bare claude: the one session of this folder written since it started.
    folder = os.path.join(projects, re.sub(r"[^a-zA-Z0-9]", "-", subject.cwd))
    if rivals("claude", set(subject.tree), subject.cwd):
        raise Refused(AMBIGUOUS)
    fresh = set()
    try:
        names = os.listdir(folder)
    except OSError:
        raise Refused(NOT_FOUND)
    for name in names:
        match = re.fullmatch("(%s)\\.jsonl" % UUID, name)
        path = os.path.join(folder, name)
        if match and not os.path.islink(path) and subject.since(os.stat(path).st_mtime):
            fresh.add(match.group(1))
    subject.proof = "cwd"
    return "id", one(fresh)


REMOTE_WAIT = 5.0


class Ws:
    """A minimal client of Codex's app-server control socket: WebSocket text
    frames of JSON-RPC over a Unix socket, every wait bounded."""

    def __init__(self, path):
        self.sock = socket.socket(socket.AF_UNIX)
        self.sock.settimeout(REMOTE_WAIT)
        try:
            self.sock.connect(path)
            key = base64.b64encode(os.urandom(16)).decode()
            self.sock.sendall(
                (
                    "GET / HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                    "Sec-WebSocket-Key: %s\r\nSec-WebSocket-Version: 13\r\n\r\n" % key
                ).encode()
            )
            self.buf = b""
            while b"\r\n\r\n" not in self.buf:
                self.buf += self.more()
            head, self.buf = self.buf.split(b"\r\n\r\n", 1)
            if not head.startswith(b"HTTP/1.1 101"):
                raise OSError("handshake")
        except (OSError, ValueError):
            self.sock.close()
            raise Refused(NOT_FOUND)
        self.last = 0

    def more(self):
        chunk = self.sock.recv(65536)
        if not chunk:
            raise OSError("closed")
        return chunk

    def send(self, message):
        data = json.dumps(message).encode()
        mask = os.urandom(4)
        if len(data) < 126:
            head = bytes([0x81, 0x80 | len(data)])
        elif len(data) < 65536:
            head = bytes([0x81, 0xFE]) + len(data).to_bytes(2, "big")
        else:
            head = bytes([0x81, 0xFF]) + len(data).to_bytes(8, "big")
        self.sock.sendall(head + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(data)))

    def frame(self):
        while True:
            buf = self.buf
            if len(buf) >= 2:
                size, at = buf[1] & 0x7F, 2
                if size == 126 and len(buf) >= 4:
                    size, at = int.from_bytes(buf[2:4], "big"), 4
                elif size == 127 and len(buf) >= 10:
                    size, at = int.from_bytes(buf[2:10], "big"), 10
                elif size >= 126:
                    size = None
                if size is not None and len(buf) >= at + size:
                    self.buf = buf[at + size :]
                    return buf[0] & 0x0F, buf[at : at + size]
            self.buf += self.more()

    def call(self, method, params=None):
        """The result of one request, or None on an error answer."""
        self.last += 1
        self.send({"id": self.last, "method": method, "params": params or {}})
        for _ in range(200):
            opcode, data = self.frame()
            if opcode == 8:
                raise OSError("closed")
            if opcode != 1:
                continue
            msg = json.loads(data)
            if isinstance(msg, dict) and msg.get("id") == self.last and "method" not in msg:
                result = msg.get("result")
                return result if isinstance(result, dict) else None
        raise OSError("no answer")

    def close(self):
        self.sock.close()


def remote_socket(argv):
    """The standard control socket when `argv` attaches to it (`--remote
    unix://` or `unix://<that path>`), else None: no other endpoint is spoken to."""
    value = option(argv, ["--remote"])
    if value is None or not value.startswith("unix://"):
        return None
    # The socket itself is a link to a runtime folder outside HOME: only the
    # folder holding the link is checked to lie inside it.
    standard = os.path.join(own_dir("CODEX_HOME", ".codex", "app-server-control"), "app-server-control.sock")
    named = value[len("unix://") :]
    if named and named != standard and os.path.realpath(named) != os.path.realpath(standard):
        raise Refused(OUTSIDE)
    return standard


def thread_time(tid):
    """Seconds a thread was made, from its UUIDv7 id (Codex's own thread ids
    carry their creation time), or None for any other id. The server's own
    `createdAt` of a thread with no turn yet is the time it is read, so it
    proves nothing."""
    digits = tid.replace("-", "")
    if len(digits) != 32 or digits[12] != "7":
        return None
    return int(digits[:12], 16) / 1000.0


def remote_thread(subject, path):
    """The one thread the shared server has loaded for this TUI: this working
    directory, a TUI's own (not a subagent's or a fork), made since the
    process started. Nothing else says which loaded thread a TUI holds, so
    none or two is a refusal."""
    begin = started(subject.start)
    found = set()
    ws = Ws(path)
    try:
        info = {"clientInfo": {"name": "herdline", "version": "1"}, "capabilities": {"experimentalApi": True}}
        if ws.call("initialize", info) is None:
            raise Refused(NOT_FOUND)
        ws.send({"method": "initialized"})
        loaded = ws.call("thread/loaded/list", {})
        ids = loaded.get("data") if isinstance(loaded, dict) else None
        if not isinstance(ids, list):
            raise Refused(NOT_FOUND)
        for tid in ids[:64]:
            if not isinstance(tid, str) or not re.fullmatch(UUID, tid):
                continue
            made = thread_time(tid)
            if made is None or made < begin - 2:
                continue
            got = ws.call("thread/read", {"threadId": tid})
            thread = got.get("thread") if isinstance(got, dict) else None
            if (
                isinstance(thread, dict)
                and thread.get("cwd") == subject.cwd
                and not thread.get("parentThreadId")
                and not thread.get("forkedFromId")
            ):
                found.add(tid)
    except (OSError, ValueError):
        raise Refused(NOT_FOUND)
    finally:
        ws.close()
    return one(found)


def codex(subject):
    root = own_dir("CODEX_HOME", ".codex", "sessions")
    rollout = re.compile(r"^(?:[0-9]+/)*rollout-[^/]*?(%s)\.jsonl$" % UUID)
    held = uuid_ids(subject, rollout, root)
    if held:
        subject.proof = "open"
        return "id", one(held)
    args = subject.argv
    if "resume" in args and "fork" not in args:
        at = args.index("resume")
        following = [arg for arg in args[at + 1 :] if not arg.startswith("-")]
        if following and re.fullmatch(UUID, following[0]):
            subject.proof = "argv"
            return "id", following[0]
    if rivals("codex", set(subject.tree), subject.cwd):
        raise Refused(AMBIGUOUS)
    remote = remote_socket(args)
    if remote is not None:
        # A TUI on the shared server holds no rollout open: the server names its thread.
        subject.proof = "server"
        return "id", remote_thread(subject, remote)
    begin = started(subject.start)
    fresh = set()
    for directory, _, files in os.walk(root):
        # Date folders older than the process's own day cannot hold its session.
        relative = os.path.relpath(directory, root).split(os.sep)
        if len(relative) == 3 and relative[0].isdigit():
            day = (relative[0], relative[1], relative[2])
            now = time.gmtime(begin - 86400)
            if day < ("%04d" % now.tm_year, "%02d" % now.tm_mon, "%02d" % now.tm_mday):
                continue
        for name in files:
            match = re.fullmatch("rollout-.*?(%s)\\.jsonl" % UUID, name)
            path = os.path.join(directory, name)
            if not match or os.path.islink(path) or not subject.since(os.stat(path).st_mtime):
                continue
            meta = first_line(path)
            payload = meta.get("payload") if isinstance(meta, dict) else None
            if isinstance(payload, dict) and payload.get("cwd") == subject.cwd:
                fresh.add(match.group(1))
    subject.proof = "cwd"
    return "id", one(fresh)


def hermes(subject):
    # OMH runs Hermes behind its own TUI: its live record names the TUI's pid.
    tui = [pid for pid in subject.tree if omh_tui(argv_of(pid))]
    if tui:
        omh = os.environ.get("OMH_HOME") or os.path.join(home(), ".omh")
        if not os.path.isabs(omh):
            raise Refused(OUTSIDE)
        record = read_json(in_home(os.path.join(omh, "tui", "live-sessions.json")))
        sessions = record.get("sessions") if isinstance(record, dict) else None
        if not isinstance(record, dict) or record.get("schema_version") != "omh_tui_live_sessions/v1":
            raise Refused(NOT_FOUND)
        try:
            with open("/proc/sys/kernel/random/boot_id") as handle:
                boot = handle.read().strip()
        except OSError:
            boot = ""
        held = set()
        for entry in sessions if isinstance(sessions, list) else []:
            if not isinstance(entry, dict) or entry.get("state") != "live":
                continue
            owners = entry.get("owners")
            sid, hermes_home = entry.get("session_id"), entry.get("hermes_home")
            if (
                isinstance(owners, list)
                and any(
                    isinstance(o, dict) and o.get("pid") in tui and o.get("boot") in (boot, "", None)
                    for o in owners
                )
                and isinstance(sid, str)
                and ID.match(sid)
                and isinstance(hermes_home, str)
                and hermes_home.startswith("/")
            ):
                held.add(sid)
        subject.process = tui[0]
        subject.proof = "omh"
        return "id", one(held)
    wanted = option(subject.argv, ["--resume", "-r"])
    if wanted and ID.match(wanted):
        subject.proof = "argv"
        return "id", wanted
    raise Refused(NOT_FOUND)


def grok(subject):
    # Grok registers every open session with its pager's pid.
    root = own_dir("GROK_HOME", ".grok")
    entries = read_json(os.path.join(root, "active_sessions.json"))
    held = set()
    for entry in entries if isinstance(entries, list) else []:
        if (
            isinstance(entry, dict)
            and entry.get("pid") in subject.tree
            and isinstance(entry.get("session_id"), str)
            and ID.match(entry["session_id"])
        ):
            held.add(entry["session_id"])
    subject.proof = "registry"
    if held:
        return "id", one(held)
    pattern = re.compile(r"^[^/]+/([^/]+)/updates\.jsonl$")
    held = uuid_ids(subject, pattern, os.path.join(root, "sessions"))
    subject.proof = "open"
    return "id", one(held)


def copilot(subject):
    root = own_dir("COPILOT_HOME", ".copilot", "session-state")
    held = uuid_ids(subject, re.compile(r"^([^/]+)/events\.jsonl$"), root)
    if held:
        subject.proof = "open"
        return "id", one(held)
    # Copilot marks a session it has open with inuse.<pid>.lock beside its log.
    locked = set()
    for pid in subject.tree:
        for path in glob.glob(os.path.join(root, "*", "inuse.%d.lock" % pid)):
            locked.add(os.path.basename(os.path.dirname(path)))
    if locked:
        subject.proof = "lock"
        return "id", one(locked)
    wanted = option(subject.argv, ["--resume"])
    if wanted and ID.match(wanted):
        subject.proof = "argv"
        return "id", wanted
    raise Refused(NOT_FOUND)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def under(pid, root):
    """Whether `pid` is `root` or runs under it, by parent links only."""
    for _ in range(64):
        if pid == root:
            return True
        found = stat_fields(pid) if pid and pid > 1 else None
        if found is None:
            return False
        pid = found[0]
    return False


def registered(flavor):
    """The one local server this user registered for `flavor`, as
    opencode_ctl.py finds it: (base url, headers, pid)."""
    root = home()
    if flavor == "opencode":
        base = os.path.join(root, ".local", "state", "opencode")
        files = glob.glob(os.path.join(base, "service*.json"))
    else:
        files = [
            os.path.join(base, "daemon.json")
            for base in (os.path.join(root, ".local", "state", "kilo"), os.path.join(root, ".local", "share", "kilo", "state"))
            if os.path.lexists(os.path.join(base, "daemon.json"))
        ]
    if len(files) != 1:
        raise Refused(NOT_FOUND if not files else AMBIGUOUS)
    info = os.lstat(files[0])
    if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or stat.S_IMODE(info.st_mode) != 0o600:
        raise Refused(NOT_FOUND)
    data = read_json(files[0])
    if not isinstance(data, dict) or not isinstance(data.get("url"), str) or type(data.get("pid")) is not int:
        raise Refused(NOT_FOUND)
    address = urllib.parse.urlsplit(data["url"])
    if address.scheme != "http" or address.hostname not in ("127.0.0.1", "localhost", "::1") or address.username or address.password:
        raise Refused(NOT_FOUND)
    headers = {}
    user, password = ("opencode", data.get("password")) if flavor == "opencode" else (data.get("username"), data.get("password"))
    if password:
        import base64
        headers["Authorization"] = "Basic " + base64.b64encode(("%s:%s" % (user, password)).encode()).decode()
    return data["url"].rstrip("/"), headers, data["pid"]


def get(base, headers, path):
    opener = urllib.request.build_opener(NoRedirect)
    with opener.open(urllib.request.Request(base + path, headers=headers), timeout=8) as response:
        raw = response.read(2 * 1024 * 1024 + 1)
    if len(raw) > 2 * 1024 * 1024:
        raise ValueError("too large")
    return json.loads(raw)


def served(subject, flavor):
    """A bare opencode or kilo: the TUI is a client of the server this
    pane's own process tree runs. Neither server names the session its TUI
    shows, so the session is the one top-level session of this folder the
    server has written since the TUI started, when no other such TUI runs here."""
    base, headers, server = registered(flavor)
    if subject.root is None or subject.root <= 1 or not under(server, subject.root) or not under(subject.fg, subject.root):
        raise Refused(NOT_FOUND)
    if rivals(flavor, set(subject.tree), subject.cwd):
        raise Refused(AMBIGUOUS)
    try:
        if flavor == "opencode":
            listed = get(base, headers, "/api/session?limit=100")["data"]
        else:
            listed = get(base, headers, "/session?directory=" + urllib.parse.quote(subject.cwd, safe="") + "&limit=100")
    except (OSError, ValueError, KeyError, TypeError):
        raise Refused(NOT_FOUND)
    if not isinstance(listed, list):
        raise Refused(NOT_FOUND)
    fresh = set()
    for entry in listed:
        if not isinstance(entry, dict) or entry.get("parentID") or not isinstance(entry.get("id"), str):
            continue
        place = entry.get("directory")
        if place is None and isinstance(entry.get("location"), dict):
            place = entry["location"].get("directory")
        stamp = entry.get("time", {}).get("updated") if isinstance(entry.get("time"), dict) else None
        if place == subject.cwd and isinstance(stamp, (int, float)) and subject.since(stamp / 1000):
            fresh.add(entry["id"])
    subject.proof = "server"
    return "id", one(fresh)


def opencode(subject):
    wanted = option(subject.argv, ["--session", "-s"])
    if wanted and re.fullmatch(r"ses_[A-Za-z0-9]+", wanted):
        subject.proof = "argv"
        return "id", wanted
    return served(subject, subject.agent)


def qwen(subject):
    value = os.environ.get("QWEN_RUNTIME_DIR") or os.environ.get("QWEN_HOME") or os.path.join(home(), ".qwen")
    if not os.path.isabs(value):
        raise Refused(OUTSIDE)
    root = in_home(value)
    held = uuid_ids(subject, re.compile(r"^projects/[^/]+/chats/(%s)\.jsonl$" % UUID), root)
    if held:
        subject.proof = "open"
        return "id", one(held)
    # Only qwen in this folder, and the one journal of its folder written since it started.
    if rivals("qwen", set(subject.tree), subject.cwd):
        raise Refused(AMBIGUOUS)
    chats = os.path.join(root, "projects", re.sub(r"[^a-zA-Z0-9]", "-", subject.cwd), "chats")
    fresh = set()
    try:
        names = os.listdir(chats)
    except OSError:
        raise Refused(NOT_FOUND)
    for name in names:
        match = re.fullmatch("(%s)\\.jsonl" % UUID, name)
        path = os.path.join(chats, name)
        if match and not os.path.islink(path) and subject.since(os.stat(path).st_mtime):
            fresh.add(match.group(1))
    subject.proof = "cwd"
    return "id", one(fresh)


def kimi(subject):
    value = os.environ.get("KIMI_CODE_HOME") or os.path.join(home(), ".kimi-code")
    if not os.path.isabs(value):
        raise Refused(OUTSIDE)
    root = in_home(value)
    pattern = re.compile(r"^sessions/[^/]+/(session_[0-9A-Za-z_-]+)/agents/main/wire\.jsonl$")
    held = uuid_ids(subject, pattern, root)
    if held:
        subject.proof = "open"
        return "id", one(held)
    # Only kimi in this folder, and the one session bound to it (its state.json
    # names the folder) whose journal was written since it started.
    if rivals("kimi", set(subject.tree), subject.cwd):
        raise Refused(AMBIGUOUS)
    fresh = set()
    for wire in glob.glob(os.path.join(root, "sessions", "*", "session_*", "agents", "main", "wire.jsonl")):
        directory = os.path.dirname(os.path.dirname(os.path.dirname(wire)))
        sid = os.path.basename(directory)
        state = read_json(os.path.join(directory, "state.json"))
        bound = state.get("cwd") if isinstance(state, dict) and state.get("cwd") is not None else (state or {}).get("workDir") if isinstance(state, dict) else None
        if bound == subject.cwd and not os.path.islink(wire) and subject.since(os.stat(wire).st_mtime) and ID.match(sid):
            fresh.add(sid)
    subject.proof = "cwd"
    return "id", one(fresh)


def private_text(path, limit=256):
    """The text of a private regular file of this uid, as the launcher's
    sidecar.js writes it; None when it is absent, a refusal when unsafe."""
    try:
        descriptor = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    except FileNotFoundError:
        return None
    except OSError:
        raise Refused(NOT_FOUND)
    with os.fdopen(descriptor, "rb") as handle:
        info = os.fstat(handle.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077 or info.st_nlink != 1 or info.st_size > limit:
            raise Refused(NOT_FOUND)
        return handle.read(limit + 1).decode("utf-8", "replace")


def gemini(subject):
    """Herdline's owned launcher keys its sidecar by `core:<terminal>` here
    (wrapper.js): {pid, nonce} of the launcher, and beside it the session its
    SessionStart hook last published for that nonce."""
    if not subject.terminal or not re.fullmatch(r"[A-Za-z0-9_-]{1,32}", subject.terminal):
        raise Refused(NOT_FOUND)
    key = "core:" + subject.terminal
    runtime = os.environ.get("XDG_RUNTIME_DIR") or "/run/user/%d" % os.getuid()
    if not re.fullmatch(r"/[A-Za-z0-9._/-]*", runtime) or os.path.realpath(runtime) != runtime:
        raise Refused(NOT_FOUND)
    for directory in (runtime, os.path.join(runtime, "herdline-gemini")):
        try:
            info = os.lstat(directory)
        except OSError:
            raise Refused(NOT_FOUND)
        if not stat.S_ISDIR(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
            raise Refused(NOT_FOUND)
    folder = os.path.join(runtime, "herdline-gemini")
    raw = private_text(os.path.join(folder, key + ".json"))
    try:
        sidecar = json.loads(raw) if raw else None
    except ValueError:
        sidecar = None
    if not isinstance(sidecar, dict) or set(sidecar) != {"pid", "nonce"} or type(sidecar["pid"]) is not int or not re.fullmatch(r"[0-9a-f]{32}", str(sidecar["nonce"])):
        raise Refused(NOT_FOUND)
    # The launcher is the terminal's own foreground, running `node <dir>/gemini`.
    argv = subject.argv
    owned = len(argv) >= 2 and re.fullmatch(r"node(js)?[0-9.]*", base(argv[0])) and argv[1].startswith("/") and base(argv[1]) == "gemini"
    if sidecar["pid"] != subject.fg or not owned:
        raise Refused(NOT_FOUND)
    session = private_text(os.path.join(folder, "%s.%s.session" % (key, sidecar["nonce"])))
    if not session or not re.fullmatch(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", session):
        raise Refused(NOT_FOUND)
    subject.proof = "sidecar"
    subject.extra = {"gen": sidecar["nonce"], "sidecar": key}
    return "id", session


# Agents with no proof of their own this host can check: Gemini's session is
# named only by its owned launcher's pane tokens, and Letta's by Herdr's
# integration; Mastra Code keeps its thread in the TUI's memory; Pi and OMP
# are named by the Herdline hook's labels.
RULES = {
    "claude": claude,
    "codex": codex,
    "hermes": hermes,
    "grok": grok,
    "copilot": copilot,
    "opencode": opencode,
    "kilo": opencode,
    "qwen": qwen,
    "kimi": kimi,
    "gemini": gemini,
}


def resolve(agent, fg, argv, cwd, root=None, terminal=None):
    """`{"kind", "value", "proof", "process"}` for the session of the `agent`
    whose foreground process is `fg`, or raises Refused. `process` is the
    process the proof names when it is not `fg` (OMH's TUI)."""
    rule = RULES.get(agent)
    if rule is None:
        raise Refused(NOT_FOUND)
    subject = Subject(agent, fg, argv, cwd, root, terminal)
    kind, value = rule(subject)
    # The process that is the agent itself when it is not the foreground: a
    # Node wrapper's own binary (`codex`), OMH's TUI. Herdr names that one.
    if subject.process is None and name_of(fg) not in NAMES.get(agent, ()):
        subject.process = next(
            (pid for pid in subject.tree if pid != fg and name_of(pid) in NAMES.get(agent, ())), None
        )
    process = None
    if subject.process is not None and subject.process != fg:
        process = {
            "name": name_of(subject.process),
            "pid": subject.process,
            "argv": argv_of(subject.process),
            "cwd": cwd_of(subject.process),
        }
    return {"kind": kind, "value": value, "proof": subject.proof, "process": process, "start": subject.start, **subject.extra}
