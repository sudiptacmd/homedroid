#!/usr/bin/env bash
# Builds every bundled binary into app/src/main/jniLibs/. Pass ABIs to limit the build:
#   native/build-all.sh arm64-v8a
#
# Runs the three independent toolchains (Go daemons, proot/talloc, FFmpeg) in parallel so
# downloads and single-threaded configure/link phases overlap. Set NATIVE_BUILD_SERIAL=1 to
# run them one at a time on memory-constrained machines.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"

if [[ "${NATIVE_BUILD_SERIAL:-0}" == "1" ]]; then
  "$here/build.sh" "$@"
  "$here/build-proot.sh" "$@"
  "$here/build-ffmpeg.sh" "$@"
  exit 0
fi

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

"$here/build.sh" "$@" >"$tmp/go.log" 2>&1 &
p_go=$!
"$here/build-proot.sh" "$@" >"$tmp/proot.log" 2>&1 &
p_proot=$!
"$here/build-ffmpeg.sh" "$@" >"$tmp/ffmpeg.log" 2>&1 &
p_ffmpeg=$!

fail=0
for pair in "go:$p_go" "proot:$p_proot" "ffmpeg:$p_ffmpeg"; do
  name="${pair%%:*}"
  pid="${pair##*:}"
  if wait "$pid"; then
    echo "=== native $name ==="
    cat "$tmp/$name.log"
  else
    rc=$?
    echo "=== native $name FAILED (exit $rc) ===" >&2
    cat "$tmp/$name.log" >&2
    fail=$rc
  fi
done
exit "$fail"
