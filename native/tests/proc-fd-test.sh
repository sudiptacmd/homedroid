#!/usr/bin/env bash
# Runs proc-fd-test.c under proot built with native/patches/proot-proc-fd-access-mode.patch.
# Exits 77 when this computer cannot build proot; see host-proot.sh.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
"$here/host-proot.sh" "$tmp"
cc -std=c11 -Wall -Wextra -Werror -pthread -o "$tmp/t" "$here/proc-fd-test.c"
cd "$tmp"
# With the arguments that Alpine.kt gives to every module.
PROOT_LOADER="$tmp/loader" "$tmp/proot" -0 --link2symlink --kill-on-exit -r / -w "$tmp" "$tmp/t"
