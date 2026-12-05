#!/usr/bin/env bash
# End to end for the `tern` backend's daemon-socket transport over real SSH
# (russh), against the sandboxed Tern lab's daemon (default
# /tmp/herdline-lab/tern-lab, override with TERN_LAB; start it first with
# `NOSERVE=1 $TERN_LAB/start.sh`). Two throwaway user-level sshd instances
# (via socat, as the lab's own SSH does) are started on loopback, both running
# as you but with the lab's daemon socket as the only Tern they can see: one
# allows stream-local forwarding (a `direct-streamlocal` channel), the other
# forbids it (the `python3` relay on an exec channel). tests/tern_lab.rs then
# connects the backend through each, types, sizes the pane and times
# keystroke to frame. Nothing outside the lab is touched.
set -euo pipefail
L=${TERN_LAB:-/tmp/herdline-lab/tern-lab}
cd "$(dirname "$0")/.."
[ -S "$L/run/daemon.sock" ] || { echo "the lab daemon is not running: NOSERVE=1 $L/start.sh" >&2; exit 2; }
W=$(mktemp -d)
trap 'kill $(jobs -p) 2>/dev/null || true; rm -rf "$W"' EXIT
ssh-keygen -q -t ed25519 -N '' -f "$W/client_key"
ssh-keygen -q -t ed25519 -N '' -f "$W/host_key"
cp "$W/client_key.pub" "$W/authorized_keys"
conf() { # name port forwarding
  cat > "$W/sshd_$1" <<CONF
HostKey $W/host_key
AuthorizedKeysFile $W/authorized_keys
PasswordAuthentication no
KbdInteractiveAuthentication no
UsePAM no
StrictModes no
AllowTcpForwarding $3
AllowStreamLocalForwarding $3
SetEnv HOME=$L/home XDG_RUNTIME_DIR=$L/run TERN_DAEMON_SOCKET=$L/run/daemon.sock TERN_CONFIG_DIR=$L/home/.config/tern PATH=$L/bin:/usr/bin
CONF
  socat TCP-LISTEN:$2,bind=127.0.0.1,fork,reuseaddr EXEC:"/usr/bin/sshd -i -e -f $W/sshd_$1" &
}
conf fwd 22221 yes
conf nofwd 22222 no
sleep 0.5
T_CARGO=${CARGO_HOME:-$HOME/.local/share/mobile-trials/tools/cargo}
export PATH="$HOME/.rustup/toolchains/1.96.1-x86_64-unknown-linux-gnu/bin:$T_CARGO/bin:$PATH" CARGO_NET_OFFLINE=true
HERDLINE_TERN_LAB_ENTER="$L/enter.sh" \
HERDLINE_TERN_SSH_PORT=22221 HERDLINE_TERN_SSH_NOFWD_PORT=22222 \
HERDLINE_TERN_SSH_KEY="$W/client_key" HERDLINE_TERN_SSH_USER=$(id -un) \
HERDLINE_TERN_SSH_FINGERPRINT=$(ssh-keygen -lf "$W/host_key.pub" | awk '{print $2}') \
  cargo test --offline -p herdline-core --test tern_lab over_ssh -- --nocapture --test-threads=1
