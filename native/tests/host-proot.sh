#!/usr/bin/env bash
# Builds proot with Homedroid's patches for this computer instead of for Android, so a test can
# run it: host-proot.sh <empty-dir> makes <empty-dir>/proot, which needs PROOT_LOADER=<empty-dir>/loader.
# Needs cc, make, patch and talloc (Debian and Ubuntu: libtalloc-dev). Exits 77 when something is
# missing. Only a CI job downloads the source, and there a missing tool is an error.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
out="$1"
skip() { echo "$1" >&2; [[ -n "${CI:-}" ]] && exit 1; exit 77; }

for tool in cc make patch; do command -v "$tool" >/dev/null || skip "no $tool"; done
echo '#include <talloc.h>' | cc -E -xc - >/dev/null 2>&1 || skip "no talloc headers (libtalloc-dev)"

# Sets PROOT_VERSION and PROOT_SHA256.
eval "$(grep -E '^PROOT_(VERSION|SHA256)=' "$here/../build-proot.sh")"
tarball="$here/../.work/proot-$PROOT_VERSION.tar.gz"
if [[ ! -f "$tarball" ]]; then
  [[ -n "${CI:-}" ]] || skip "no proot source; native/build-proot.sh downloads it"
  tarball="$out/proot.tar.gz"
  curl -fsSL --retry 3 --max-time 120 -o "$tarball" \
    "https://github.com/termux/proot/archive/v$PROOT_VERSION.tar.gz"
fi
echo "$PROOT_SHA256  $tarball" | sha256sum -c --quiet
mkdir "$out/src"
tar -xzf "$tarball" -C "$out/src" --strip-components=1

# The same steps as build-proot.sh, plus signal.h first: glibc has its own SYS_SECCOMP, which
# proot's compat.h must see. The loader for 32-bit programs needs another compiler.
cd "$out/src/src"
sed -i '1i #include <string.h>' extension/ashmem_memfd/ashmem_memfd.c
find . -name '*.c' -not -path './loader/*' -exec sed -i '1i #include <signal.h>' {} +
for p in "$here"/../patches/proot-*.patch; do patch -s -p1 -d .. < "$p"; done
PROOT_UNBUNDLE_LOADER=/nonexistent CPPFLAGS="-DARG_MAX=131072" \
  make -k -j"$(nproc)" HAS_LOADER_32BIT= proot >"$out/build.log" 2>&1 || { grep -A3 error "$out/build.log" >&2; exit 1; }
cp proot loader/loader "$out/"
