#!/usr/bin/env bash
# Host test for is_kernel_older_than() of native/patches/proot-rerun-interrupted-syscalls.patch.
# Extract the function from the patch, answer uname(2) from the test, and check the version rules.
# Needs only a C compiler (cc/gcc/clang); exits 77 when there is none.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
patchfile="$here/../patches/proot-rerun-interrupted-syscalls.patch"
cc="${CC:-$(command -v cc || command -v gcc || command -v clang || true)}"
[[ -n "$cc" ]] || { echo "no C compiler; skipping" >&2; exit 77; }
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
awk '/^\+bool is_kernel_older_than\(int major, int minor\)/{f=1}
     f&&/^\+}/{print substr($0,2); exit}
     f{print substr($0,2)}' "$patchfile" > "$tmp/is_kernel.inc"
[[ -s "$tmp/is_kernel.inc" ]] || { echo "could not extract is_kernel_older_than() from $patchfile" >&2; exit 1; }
grep -q 'sscanf' "$tmp/is_kernel.inc" || { echo "extracted function has no sscanf: $patchfile" >&2; exit 1; }
"$cc" -std=c11 -Wall -Wextra -Werror -I"$tmp" -o "$tmp/t" "$here/rerun-kernel-test.c"
"$tmp/t"
