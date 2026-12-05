#!/usr/bin/env python3
"""Records the wire fixtures from the sandboxed Tern lab (tern-lab/start.sh).

For each scenario a raw-mode `cat` pane is fed `<name>.in`, then a viewer
subscribes and the snapshot message body (the value inside S->C type 2) is
written as hex to `<name>.snap`. Run from this directory with the lab daemon up:
    python3 record.py
The pane is 80x24 unless the scenario resizes it first.
"""
import json, socket, struct, subprocess, sys, time

LAB = "/tmp/herdline-lab/tern-lab"
SOCK = LAB + "/run/daemon.sock"

SCENARIOS = {
    "styled": (None, b"\x1b[2J\x1b[H\x1b[1;31mbold red\x1b[0m plain \x1b[38;2;10;20;30;48;5;200mtc on 256\x1b[0m\r\n"
               b"\x1b[3;4:3mitalic curly\x1b[0m \xe4\xb8\xad\xe6\x96\x87 wide, e\xcc\x81 combining, \xf0\x9f\x91\xa8\xe2\x80\x8d\xf0\x9f\x91\xa9 zwj\r\n"
               b"\x1b[7minverse\x1b[0m \x1b[9mstrike\x1b[0m \x1b[2mfaint\x1b[0m \x1b]8;;http://example.com\x1b\\link\x1b]8;;\x1b\\\r\nlast"),
    "alt": (None, b"primary line 1\r\nprimary line 2\x1b[?1049h\x1b[2J\x1b[Halternate screen\x1b[5;10Hat 5,10\x1b[31m"),
    "wrap": (None, b"\x1b[2J\x1b[H\x1b[1;32m" + b"g" * 80),
    "modes": (None, b"\x1b[2J\x1b[H\x1b]2;a title\x07\x1b[?1h\x1b[?2004h\x1b[?1002h\x1b[?1006h\x1b[?1004h\x1b[5 q\x1b[4;18r"
              b"\x1b[?6h\x1b[2;3Hin region\x1b(0qqq\x1b(B"),
    "hidden": (None, b"\x1b[2J\x1b[Hprompt$ \x1b[?25l\x1b[?7l"),
    "small": ((40, 10), b"\x1b[2J\x1b[Hsmall pane\r\n" + b"x" * 40 + b"\r\nnext"),
    "scrolled": (None, b"".join(b"line %d\r\n" % n for n in range(60)) + b"tail"),
}


def varint(n):
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        out.append(b | 0x80 if n else b)
        if not n:
            return bytes(out)


def field(num, value):
    if isinstance(value, int):
        return varint(num << 3) + varint(value)
    return varint(num << 3 | 2) + varint(len(value)) + value


def frame(kind, *fields):
    body = field(kind, b"".join(field(n, v) for n, v in fields))
    return struct.pack("<I", len(body)) + body


def parse(buf):
    out, i = [], 0
    while i < len(buf):
        key, i = rv(buf, i)
        n, w = key >> 3, key & 7
        if w == 0:
            v, i = rv(buf, i)
        elif w == 2:
            l, i = rv(buf, i)
            v, i = buf[i:i + l], i + l
        else:
            raise ValueError(w)
        out.append((n, v))
    return out


def rv(b, i):
    r = s = 0
    while True:
        c = b[i]; i += 1
        r |= (c & 0x7F) << s; s += 7
        if not c & 0x80:
            return r, i


def read_frames(s, wait):
    s.settimeout(wait)
    buf, out = b"", []
    try:
        while True:
            d = s.recv(65536)
            if not d:
                break
            buf += d
            while len(buf) >= 4 and len(buf) >= 4 + struct.unpack("<I", buf[:4])[0]:
                n = struct.unpack("<I", buf[:4])[0]
                out.append(buf[4:4 + n]); buf = buf[4 + n:]
    except socket.timeout:
        pass
    return out


def connect():
    s = socket.socket(socket.AF_UNIX)
    s.connect(SOCK)
    s.sendall(frame(1, (1, 67), (3, 1)))
    token = None
    for p in read_frames(s, 0.4):
        k, v = parse(p)[0]
        if k == 47:
            token = dict(parse(v)).get(1)
    return s, token


def tern(*args):
    return subprocess.run([LAB + "/tern.sh", *args], capture_output=True, text=True).stdout


for name, (size, data) in SCENARIOS.items():
    made = json.loads(tern("new", "session", "hl-fx-" + name, "--json", "--", "sh", "-c", "stty raw -echo; exec cat"))
    pane = made["block"]
    s, token = connect()
    if size:
        s.sendall(frame(4, (1, pane), (2, size[0]), (3, size[1])) + frame(9))
        time.sleep(0.2)
    s.sendall(frame(3, (1, pane), (2, data)))
    time.sleep(0.4)
    s2, token = connect()
    s2.sendall(frame(59, (1, pane), (2, token)))
    snap = None
    for p in read_frames(s2, 0.6):
        k, v = parse(p)[0]
        if k == 2:
            snap = v
    open(name + ".in", "wb").write(data)
    open(name + ".size", "w").write("%d %d\n" % tuple(size or (80, 24)))
    open(name + ".snap", "w").write(snap.hex() + "\n")
    s.close(); s2.close()
    tern("kill", "session", str(made["session"]))
    print(name, len(snap))
