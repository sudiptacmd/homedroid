#!/usr/bin/env bash
# Host test for the pure helpers of native/patches/proot-time64-clock.patch (#258).
# Extract the helpers and the added case in fake_id0's auxv switch.
# Needs only a C compiler (cc/gcc/clang); exits 77 when there is none.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
patchfile="$here/../patches/proot-time64-clock.patch"
cc="${CC:-$(command -v cc || command -v gcc || command -v clang || true)}"
[[ -n "$cc" ]] || { echo "no C compiler; skipping" >&2; exit 77; }
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
awk '/^\+\+\+ b\/src\/syscall\/time64\.h/{f=1;next} f&&/^@@/{h=1;next} f&&h&&/^\+/{print substr($0,2);next} f&&h{exit}' "$patchfile" > "$tmp/time64.h"
[[ -s "$tmp/time64.h" ]] || { echo "could not extract time64.h from $patchfile" >&2; exit 1; }
awk '/^\+\+\+ /{f=($2=="b/src/extension/fake_id0/fake_id0.c"); next}
     f&&/^\+/{print substr($0,2); if (/^\+#endif/) exit}' "$patchfile" > "$tmp/auxv.inc"
"$cc" -std=c11 -Wall -Wextra -Werror -I"$tmp" -o "$tmp/t" "$here/time64-test.c"
"$tmp/t"
