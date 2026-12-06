"""Tells Chat at once when a session it shows changes (crates/herdline-core/src/watch.rs).

One process per connection, run as `python3 -c <script>` on a long-lived exec
channel. stdin lines: `a <id> <hex path>` watches that file, `x <id> <hex
script>` runs that shell script (an agent server's event stream, gated on
the pane's instance) and takes each line it prints as a change, `d <id>`
stops either. stdout lines: `r` once running, `c <id>` when the file
changed, was replaced or a new file appeared beside it (a new session in the
same folder), or the script printed; `g <id>` once that script ended. Each
`a` is answered with one `c`, so the phone reads once the watch holds.
Changes within a few milliseconds of each other go out as one line. Exits
when stdin closes, stopping every script. Inotify on Linux; elsewhere a stat
poll.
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

files = {}  # id -> (folder, name), both bytes
folders = {}  # folder -> inotify watch descriptor
watched = {}  # watch descriptor -> folder
stats = {}  # id -> last stat snapshot (poll mode)
scripts = {}  # id -> running script (Popen)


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
    try:
        s = os.stat(os.path.join(folder, name))
        found = (s.st_ino, s.st_size, s.st_mtime_ns)
    except OSError:
        found = None
    try:
        listed = os.stat(folder).st_mtime_ns
    except OSError:
        listed = None
    return found, listed


def watch(id_, path):
    folder, name = os.path.split(os.path.normpath(path))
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
    if len(parts) == 3 and parts[0] == b"a":
        try:
            path = bytes.fromhex(parts[2].decode("ascii"))
        except ValueError:
            return
        watch(parts[1], path)
        changed.add(parts[1])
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
                if f == folder and (mask & (GONE | APPEARED) or name == n):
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
    os.write(1, line)


def main():
    say(b"r\n")
    pending = b""
    sources = [0] if INO is None else [0, INO[0]]
    while True:
        streams = {running.stdout.fileno(): (id_, running) for id_, running in scripts.items()}
        ready, _, _ = select.select(sources + list(streams), [], [], POLL if stats else None)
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
