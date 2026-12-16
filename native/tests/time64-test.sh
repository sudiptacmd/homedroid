#!/usr/bin/env bash
# Host test for the pure helpers of native/patches/proot-time64-clock.patch (#258).
# Extracts src/syscall/time64.h from the patch, compiles time64-test.c against it and runs it.
# Needs only a C compiler (cc/gcc/clang); exits 77 when there is none.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
patchfile="$here/../patches/proot-time64-clock.patch"
cc="${CC:-$(command -v cc || command -v gcc || command -v clang || true)}"
[[ -n "$cc" ]] || { echo "no C compiler; skipping" >&2; exit 77; }
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
awk '/^\+\+\+ b\/src\/syscall\/time64\.h/{f=1;next} f&&/^@@/{h=1;next} f&&h&&/^\+/{print substr($0,2);next} f&&h{exit}' "$patchfile" > "$tmp/time64.h"
[[ -s "$tmp/time64.h" ]] || { echo "could not extract time64.h from $patchfile" >&2; exit 1; }
"$cc" -std=c11 -Wall -Wextra -Werror -I"$tmp" -o "$tmp/t" "$here/time64-test.c"
"$tmp/t"
