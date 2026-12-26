#!/usr/bin/env bash
# Cross-compiles netbirdd (native/netbirdd, the NetBird client embedded in a small daemon) for
# Android.
#
# The result isn't bundled in the APK: native/out/netbird-runtime-<abi>.tar.gz is attached to
# the GitHub release and downloaded by phones that turn on NetBird. Its SHA-256 goes into
# app/src/main/assets/netbird-runtime.json, so the app only accepts the binary it was built with.
#
#   native/build-netbird.sh                          # arm64-v8a armeabi-v7a x86_64
#   native/build-netbird.sh arm64-v8a                # just one ABI
set -euo pipefail

API=26

here="$(cd "$(dirname "$0")" && pwd)"
work="$here/.work/netbird"
out="$here/out"
assets="$(dirname "$here")/app/src/main/assets"

ndk="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "$ndk" ]]; then
  sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
  ndk="$(ls -d "$sdk"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
fi
[[ -d "$ndk" ]] || { echo "Android NDK not found; set ANDROID_NDK_HOME" >&2; exit 1; }
toolchain="$(ls -d "$ndk"/toolchains/llvm/prebuilt/*/bin | head -1)"

if (($#)); then abis=("$@"); else abis=(arm64-v8a armeabi-v7a x86_64); fi

mkdir -p "$work" "$out"
manifest='{"abis": {'
first=1
for abi in "${abis[@]}"; do
  case $abi in
    arm64-v8a)   goarch=arm64; goarm=""; cc=aarch64-linux-android$API-clang ;;
    armeabi-v7a) goarch=arm; goarm=7; cc=armv7a-linux-androideabi$API-clang ;;
    x86_64)      goarch=amd64; goarm=""; cc=x86_64-linux-android$API-clang ;;
    *) echo "unsupported ABI: $abi" >&2; exit 1 ;;
  esac
  bundle="$work/$abi"
  rm -rf "$bundle" && mkdir -p "$bundle"
  echo "==> netbirdd ($abi)"
  # cgo against the NDK, so lookups use bionic's resolver (see build.sh). -mod=readonly: go.mod
  # and go.sum are the pinned versions; the build fails rather than change them.
  # -checklinkname=0: NetBird's wlynxg/anet reaches into net's internals with go:linkname to list
  # interfaces on Android 11+, which the linker refuses since Go 1.23 unless told not to check.
  # It is a linker-wide flag; this binary is the only one built with it.
  (cd "$here/netbirdd" && GOOS=android GOARCH=$goarch GOARM=$goarm CGO_ENABLED=1 CC="$toolchain/$cc" \
    go build -mod=readonly -trimpath -buildvcs=false -ldflags="-s -w -checklinkname=0" -o "$bundle/netbirdd" .)

  tarball="$out/netbird-runtime-$abi.tar.gz"
  # Reproducible: fixed order, owners and times.
  tar --sort=name --owner=0 --group=0 --numeric-owner --mtime=@0 -C "$bundle" -cf - . | gzip -n > "$tarball"
  sha=$(sha256sum "$tarball" | cut -d' ' -f1)
  size=$(wc -c < "$tarball" | tr -d ' ')
  echo "$abi: $(basename "$tarball") $size bytes $sha"
  ((first)) || manifest+=", "
  first=0
  manifest+="\"$abi\": {\"file\": \"$(basename "$tarball")\", \"sha256\": \"$sha\", \"bytes\": $size}"
done
manifest+="}}"
echo "$manifest" > "$assets/netbird-runtime.json"
echo "wrote $assets/netbird-runtime.json"
