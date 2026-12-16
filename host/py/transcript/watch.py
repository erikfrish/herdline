"""Tells Chat at once when a session it shows changes (crates/herdline-core/src/watch.rs).

One process per connection, run as `python3 -c <script>` on a long-lived exec
channel. stdin lines: `a <id> <hex path>` watches that file, `x <id> <hex
script>` runs that shell script (an agent server's event stream, gated on
the pane's instance) and takes each line it prints as a change, `d <id>`
stops either. stdout lines: `r` once running, `c <id>` when the file
changed, was replaced or a new file appeared beside it (a new session in the
same folder), or the script printed; `g <id>` once that script ended. Each
`a` is answered with one `c`, so the phone reads once the watch holds. A
SQLite database's writes land in its `<name>-wal` first: a change there is
one of the file too. A path ending in `/` is a folder, any change in it one.
Changes within a few milliseconds of each other go out as one line. Exits
when stdin closes, stopping every script. Inotify on Linux; elsewhere a stat
poll.

`o <id> <hex path> <pid> <hex session>` watches that file as `a` does and
also relays the reply the OMP (or Pi) `pid` is writing: it subscribes on the
herdline-ingress endpoint that OMP published for `session` (its sidecar in
`$XDG_RUNTIME_DIR/herdline-ingress`, else `/run/user/<uid>`'s) and prints each
push it gets there as `l <id> <json>`, the push's `live` value as it came;
`l <id> {"gone":true}` once that endpoint closes. No endpoint yet is looked
for again every few seconds; an endpoint that does not know the op is left.
"""
import ctypes
import ctypes.util
import os
import select
import struct
import sys
import signal
import subprocess
import time
import json
import socket
import stat
import uuid

IN_MODIFY = 0x2
IN_CLOSE_WRITE = 0x8
IN_MOVED_FROM = 0x40
IN_MOVED_TO = 0x80
IN_CREATE = 0x100
IN_DELETE = 0x200
IN_DELETE_SELF = 0x400
IN_MOVE_SELF = 0x800
IN_Q_OVERFLOW = 0x4000
IN_IGNORED = 0x8000
IN_NONBLOCK = 0o4000
IN_CLOEXEC = 0o2000000
MASK = IN_MODIFY | IN_CLOSE_WRITE | IN_MOVED_FROM | IN_MOVED_TO | IN_CREATE | IN_DELETE | IN_DELETE_SELF | IN_MOVE_SELF
# A new name in the folder: another session file the pane may have moved to.
APPEARED = IN_CREATE | IN_MOVED_TO
# The folder itself went: every file in it changed.
GONE = IN_DELETE_SELF | IN_MOVE_SELF | IN_IGNORED
# One write of a long line arrives as several events; they go out as one.
COALESCE = 0.012
POLL = 0.1
# How soon an ingress endpoint not there yet, or gone, is looked for again.
LIVE_RETRY = 2.0
# A push longer than this without its newline is a broken endpoint.
LIVE_LINE = 1 << 21

files = {}  # id -> (folder, name), both bytes; name None for the whole folder
folders = {}  # folder -> inotify watch descriptor
watched = {}  # watch descriptor -> folder
stats = {}  # id -> last stat snapshot (poll mode)
scripts = {}  # id -> running script (Popen)
lives = {}  # id -> Live


class Live:
    """The reply relay of one `o` watch: the OMP it follows and its endpoint's socket once open."""

    def __init__(self, pid, session):
        self.pid = pid
        self.session = session
        self.sock = None
        self.buf = b""
        self.retry = 0.0
        # The endpoint answered that it has no live op: nothing more is tried.
        self.done = False


def live_socket(pid, session):
    """The socket of the endpoint OMP `pid` published for `session`, from its sidecar; None without one."""
    run = os.environ.get("XDG_RUNTIME_DIR") or ""
    if not os.path.isabs(run):
        run = "/run/user/%d" % os.getuid()
    folder = os.path.join(run, "herdline-ingress")
    try:
        info = os.lstat(folder)
        names = os.listdir(folder)
    except OSError:
        return None
    if not stat.S_ISDIR(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
        return None
    tail = "-%s.json" % pid
    for name in names:
        if not name.endswith(tail):
            continue
        sid = name[: -len(tail)]
        try:
            fd = os.open(os.path.join(folder, name), os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
            with os.fdopen(fd, "rb") as f:
                info = os.fstat(f.fileno())
                if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
                    continue
                raw = f.read(4097)
            side = json.loads(raw) if len(raw) <= 4096 else None
        except (OSError, ValueError):
            continue
        if isinstance(side, dict) and side.get("v") == 1 and side.get("pid") == int(pid) and side.get("sessionId") == sid and side.get("sessionFile") == session:
            path = os.path.join(folder, "%s-%s.sock" % (sid, pid))
            try:
                info = os.lstat(path)
            except OSError:
                return None
            if not stat.S_ISSOCK(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
                return None
            return path
    return None


def live_open(live):
    live.retry = time.monotonic() + LIVE_RETRY
    path = live_socket(live.pid, live.session)
    if path is None:
        return
    conn = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    try:
        conn.settimeout(1.0)
        conn.connect(path)
        conn.sendall((json.dumps({"v": 1, "id": str(uuid.uuid4()), "op": "live"}) + "\n").encode())
        conn.setblocking(False)
    except OSError:
        conn.close()
        return
    live.sock = conn
    live.buf = b""


def live_close(live):
    if live.sock is not None:
        live.sock.close()
    live.sock = None
    live.buf = b""
    live.retry = time.monotonic() + LIVE_RETRY


def live_read(id_, live):
    """Relay what endpoint `id_` pushed: each `{"live":…}` line as `l`, its end as `gone`."""
    try:
        data = live.sock.recv(1 << 16)
    except BlockingIOError:
        return
    except OSError:
        data = b""
    if not data:
        live_close(live)
        say(b"l " + id_ + b' {"gone":true}\n')
        return
    live.buf += data
    while b"\n" in live.buf:
        line, live.buf = live.buf.split(b"\n", 1)
        if line.startswith(b'{"live":') and line.endswith(b"}"):
            say(b"l " + id_ + b" " + line[8:-1] + b"\n")
        elif line.startswith(b'{"id":') and b'"live":1' not in line:
            # An older endpoint: it has no live reply, now or later.
            live_close(live)
            live.done = True
            return
    if len(live.buf) > LIVE_LINE:
        live_close(live)


def live_drop(id_):
    live = lives.pop(id_, None)
    if live is not None:
        live_close(live)


def inotify():
    try:
        libc = ctypes.CDLL(ctypes.util.find_library("c") or "libc.so.6", use_errno=True)
        init = libc.inotify_init1
        add = libc.inotify_add_watch
        remove = libc.inotify_rm_watch
    except (OSError, AttributeError):
        return None
    add.argtypes = [ctypes.c_int, ctypes.c_char_p, ctypes.c_uint32]
    add.restype = ctypes.c_int
    remove.argtypes = [ctypes.c_int, ctypes.c_int]
    fd = init(IN_NONBLOCK | IN_CLOEXEC)
    if fd < 0:
        return None
    return fd, add, remove


INO = inotify()


def snapshot(folder, name):
    def stat_of(path):
        try:
            s = os.stat(path)
            return (s.st_ino, s.st_size, s.st_mtime_ns)
        except OSError:
            return None

    if name is None:
        try:
            names = sorted(os.listdir(folder))
        except OSError:
            names = []
        found = tuple((n, stat_of(os.path.join(folder, n))) for n in names)
    else:
        found = stat_of(os.path.join(folder, name)), stat_of(os.path.join(folder, name + b"-wal"))
    try:
        listed = os.stat(folder).st_mtime_ns
    except OSError:
        listed = None
    return found, listed


def watch(id_, path):
    folder, name = os.path.split(os.path.normpath(path))
    if path.endswith(b"/"):
        folder, name = os.path.normpath(path), None
    files[id_] = (folder, name)
    if INO is not None and folder not in folders:
        fd, add, _ = INO
        wd = add(fd, folder, MASK)
        if wd >= 0:
            folders[folder] = wd
            watched[wd] = folder
    # No inotify, or none for this folder: its file is polled instead.
    if folder not in folders:
        stats[id_] = snapshot(folder, name)


def unwatch(id_):
    gone = files.pop(id_, None)
    stats.pop(id_, None)
    if gone is None or INO is None:
        return
    folder = gone[0]
    if any(f == folder for f, _ in files.values()):
        return
    wd = folders.pop(folder, None)
    if wd is not None:
        watched.pop(wd, None)
        fd, _, remove = INO
        remove(fd, wd)


def command(line, changed):
    parts = line.split()
    if len(parts) == 3 and parts[0] == b"a" or len(parts) == 5 and parts[0] == b"o":
        try:
            path = bytes.fromhex(parts[2].decode("ascii"))
            live = Live(parts[3].decode("ascii"), bytes.fromhex(parts[4].decode("ascii")).decode("utf-8")) if parts[0] == b"o" else None
        except ValueError:
            return
        if live is not None and not live.pid.isdigit():
            return
        live_drop(parts[1])
        watch(parts[1], path)
        changed.add(parts[1])
        if live is not None:
            lives[parts[1]] = live
            live_open(live)
    elif len(parts) == 3 and parts[0] == b"x":
        try:
            script = bytes.fromhex(parts[2].decode("ascii"))
        except ValueError:
            return
        stop(parts[1])
        scripts[parts[1]] = subprocess.Popen(
            ["/bin/sh", "-c", script], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, start_new_session=True
        )
    elif len(parts) == 2 and parts[0] == b"d":
        unwatch(parts[1])
        stop(parts[1])
        live_drop(parts[1])


def stop(id_):
    """End the script `id_` runs, its whole process group."""
    running = scripts.pop(id_, None)
    if running is None:
        return
    try:
        os.killpg(running.pid, signal.SIGTERM)
    except OSError:
        pass
    running.stdout.close()
    try:
        running.wait(timeout=1.0)
    except subprocess.TimeoutExpired:
        try:
            os.killpg(running.pid, signal.SIGKILL)
        except OSError:
            pass
        running.wait()


def printed(id_, changed):
    """Read what script `id_` printed: each line a change, its end `g`."""
    data = os.read(scripts[id_].stdout.fileno(), 65536)
    if data:
        changed.add(id_)
        return
    stop(id_)
    say(b"g " + id_ + b"\n")


def events(changed):
    fd = INO[0]
    while True:
        try:
            data = os.read(fd, 65536)
        except OSError:
            return
        if not data:
            return
        at = 0
        while at + 16 <= len(data):
            wd, mask, _, size = struct.unpack_from("iIII", data, at)
            name = data[at + 16 : at + 16 + size].split(b"\0", 1)[0]
            at += 16 + size
            if mask & IN_Q_OVERFLOW:
                changed.update(files)
                continue
            folder = watched.get(wd)
            if folder is None:
                continue
            for id_, (f, n) in files.items():
                if f == folder and (mask & (GONE | APPEARED) or n is None or name == n or name == n + b"-wal"):
                    changed.add(id_)
            if mask & IN_IGNORED:
                watched.pop(wd, None)
                folders.pop(folder, None)


def polled(changed):
    for id_ in stats:
        folder, name = files[id_]
        now = snapshot(folder, name)
        if stats.get(id_) != now:
            stats[id_] = now
            changed.add(id_)


def say(line):
    view = memoryview(line)
    while view:
        view = view[os.write(1, view) :]


def main():
    say(b"r\n")
    pending = b""
    sources = [0] if INO is None else [0, INO[0]]
    while True:
        streams = {running.stdout.fileno(): (id_, running) for id_, running in scripts.items()}
        relays = {live.sock.fileno(): (id_, live) for id_, live in lives.items() if live.sock is not None}
        waiting = [live.retry for live in lives.values() if live.sock is None and not live.done]
        wait = POLL if stats else None
        if waiting:
            wait = max(0.0, min(waiting) - time.monotonic()) if wait is None else min(wait, max(0.0, min(waiting) - time.monotonic()))
        ready, _, _ = select.select(sources + list(streams) + list(relays), [], [], wait)
        changed = set()
        if 0 in ready:
            data = os.read(0, 65536)
            if not data:
                return
            pending += data
            while b"\n" in pending:
                line, pending = pending.split(b"\n", 1)
                command(line, changed)
        if INO is not None and INO[0] in ready:
            time.sleep(COALESCE)
            events(changed)
        polled(changed)
        for fd in ready:
            # A script stopped or replaced meanwhile is not read.
            if fd in streams and scripts.get(streams[fd][0]) is streams[fd][1]:
                printed(streams[fd][0], changed)
            # A relay closed or replaced meanwhile is not read.
            elif fd in relays and lives.get(relays[fd][0]) is relays[fd][1] and relays[fd][1].sock is not None:
                live_read(*relays[fd])
        now = time.monotonic()
        for live in list(lives.values()):
            if live.sock is None and not live.done and now >= live.retry:
                live_open(live)
        for id_ in sorted(changed):
            if id_ in files or id_ in scripts:
                say(b"c " + id_ + b"\n")


try:
    main()
except (BrokenPipeError, KeyboardInterrupt):
    pass
finally:
    for id_ in list(scripts):
        stop(id_)
