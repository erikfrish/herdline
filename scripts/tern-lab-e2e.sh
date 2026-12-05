#!/usr/bin/env bash
# End to end for the `tern` backend against a real Tern daemon, fully sandboxed.
#
# Needs the Tern lab (bubblewrap sandbox with its own daemon; the user's real
# Tern is never touched): by default /tmp/herdline-lab/tern-lab, override with
# TERN_LAB. The script resets the lab, builds three sessions (alpha with a
# 3-pane split tab, an omp-less tab and an exited pane; beta with exit 3 and
# keep-open exit 5 panes; gamma), then runs tests/tern_lab.rs, which drives
# the backend (the same `tern inspect/process/capture/events` commands the SSH
# path runs, here through the lab's enter.sh) and checks the mapped view.
#
#   scripts/tern-lab-e2e.sh            # run
#   KEEP=1 scripts/tern-lab-e2e.sh     # leave the lab running afterwards
set -euo pipefail
L=${TERN_LAB:-/tmp/herdline-lab/tern-lab}
cd "$(dirname "$0")/.."
[ -x "$L/enter.sh" ] || { echo "no Tern lab at $L (see TERN_LAB)" >&2; exit 2; }
T="$L/tern.sh"
"$L/stop.sh" >/dev/null 2>&1 || true
rm -rf "$L"/home/.config/tern "$L"/home/.local/state/tern "$L"/home/tmp/* "$L"/run/daemon.sock.state
NOSERVE=1 "$L/start.sh" >/dev/null
[ "${KEEP:-0}" = 1 ] || trap '"$L/stop.sh" >/dev/null' EXIT
"$T" new session alpha --json > /dev/null
AB=$("$T" ls --json | python3 -c 'import json,sys; print(json.load(sys.stdin)["sessions"][0]["tabs"][0]["blocks"][0]["id"])')
"$T" new session beta --json > /dev/null
"$T" new session gamma --json > /dev/null
S=$("$T" split "$AB" right --json | python3 -c 'import json,sys; print(json.load(sys.stdin)["block"])')
"$T" split "$S" down --json > /dev/null
"$T" new tab alpha --cwd /usr --json > /dev/null
"$T" new tab beta --json -- sh -c 'echo bye; exit 3' > /dev/null
"$T" new tab beta --keep-open --json -- sh -c 'echo kept5; exit 5' > /dev/null
"$T" new tab beta --json -- sleep 300 > /dev/null
"$T" rename "$AB" "my tab" > /dev/null
# omp (mock) in alpha, when the lab has it staged
[ -x "$L/run-omp.sh" ] && "$T" new tab alpha --json -- "$L/run-omp.sh" > /dev/null || true
sleep 3
T_CARGO=${CARGO_HOME:-$HOME/.local/share/mobile-trials/tools/cargo}
export PATH="$HOME/.rustup/toolchains/1.96.1-x86_64-unknown-linux-gnu/bin:$T_CARGO/bin:$PATH" CARGO_NET_OFFLINE=true
# One test at a time: the live-pane tests make their own `hl-` sessions, which the mapping test would count.
HERDLINE_TERN_LAB_ENTER="$L/enter.sh" cargo test --offline -p herdline-core --test tern_lab -- --nocapture --test-threads=1
