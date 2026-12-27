#!/usr/bin/env bash
# Kills proot built with native/patches/proot-exit-kills-tracees.patch and checks that a program in a
# session of its own dies with it. Exits 77 when this computer cannot build proot; see host-proot.sh.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
"$here/host-proot.sh" "$tmp"
cd "$tmp"
# With the arguments that Alpine.kt gives to every module.
PROOT_LOADER="$tmp/loader" "$tmp/proot" -0 --link2symlink --kill-on-exit -r / -w "$tmp" \
  sh -c 'setsid sleep 60 & echo $! > pid.new; mv pid.new pid; wait' &
proot=$!
for _ in {1..100}; do [[ -s pid ]] && break; sleep 0.1; done
pid="$(<pid)"
running() { grep -qs '^State:[[:space:]]*[^ZX]' "/proc/$pid/status"; }
running || { echo "the program did not start"; exit 1; }
kill -KILL "$proot"
for _ in {1..50}; do running || { echo "exit-kill ok"; exit 0; }; sleep 0.1; done
kill -KILL "$pid"
echo "a program was still running 5 s after its proot was killed"
exit 1
