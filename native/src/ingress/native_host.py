"""Hand one prompt, stop or state read to the omp-native host that runs a confirmed OMP.

argv: the host's state file, the OMP pid native confirmed, the request id,
the op (`prompt`, `stop` or `state`), the prompt text as base64 of its
UTF-8, and the staged image paths as base64 of a JSON list.

The state file is the host's own (`--state` in its argv, as the core reports
its foreground): this user's, a regular file, not a link. It names the host's
local port and token and the OMP it runs; any other OMP stops here (exit 3).
The answer is the host's one line for this id, printed as it came; no answer
in time prints nothing (exit 4), so the caller cannot tell whether it went.
"""

import base64
import json
import os
import socket
import stat
import sys
import time


def main():
    if len(sys.argv) != 7:
        return 1
    state_path, pid, request_id, op, encoded, encoded_images = sys.argv[1:]
    try:
        text = base64.b64decode(encoded, validate=True).decode("utf-8")
        images = json.loads(base64.b64decode(encoded_images, validate=True).decode("utf-8"))
    except ValueError:
        return 1
    if not isinstance(images, list) or not all(isinstance(path, str) for path in images):
        return 1
    try:
        info = os.lstat(state_path)
    except OSError:
        return 3
    if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid():
        return 3
    try:
        with open(state_path, encoding="utf-8") as f:
            state = json.load(f)
    except (OSError, ValueError):
        return 3
    port, token = state.get("port"), state.get("token")
    if str(state.get("omp")) != pid or type(port) is not int or not isinstance(token, str):
        return 3
    try:
        conn = socket.create_connection(("127.0.0.1", port), timeout=5)
    except OSError:
        return 3
    lines = [{"t": "auth", "token": token}, {"t": op, "id": request_id, "text": text, "images": images}]
    conn.sendall("".join(json.dumps(line) + "\n" for line in lines).encode())
    buf = b""
    end = time.monotonic() + 10
    while time.monotonic() < end:
        conn.settimeout(max(0.1, end - time.monotonic()))
        try:
            chunk = conn.recv(1 << 16)
        except OSError:
            return 4
        if not chunk:
            return 4
        buf += chunk
        while b"\n" in buf:
            line, buf = buf.split(b"\n", 1)
            try:
                answer = json.loads(line)
            except ValueError:
                continue
            if isinstance(answer, dict) and answer.get("t") == op and answer.get("id") == request_id:
                sys.stdout.write(json.dumps(answer))
                return 0
    return 4


sys.exit(main())
