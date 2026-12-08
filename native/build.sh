#!/usr/bin/env bash
# Cross-compiles the bundled daemons into app/src/main/jniLibs/<abi>/lib<name>.so.
#
#   native/build.sh                  # arm64-v8a armeabi-v7a x86_64
#   native/build.sh arm64-v8a        # just one ABI
#
# Binaries are built with GOOS=android and cgo against the NDK so they use bionic's DNS
# resolver: a pure-Go build reads /etc/resolv.conf, which Android doesn't have, and every
# lookup (including cloudflared reaching Cloudflare, or tailscaled its control server) would fail.
set -euo pipefail

# Pinned versions (shared with prepare-go-sources.sh, which fetches and patches the sources).
source "$(dirname "${BASH_SOURCE[0]}")/versions.env"
API=26

here="$(cd "$(dirname "$0")" && pwd)"
work="$here/.work"
out="$(dirname "$here")/app/src/main/jniLibs"

ndk="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "$ndk" ]]; then
  sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
  ndk="$(ls -d "$sdk"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
fi
[[ -d "$ndk" ]] || { echo "Android NDK not found; set ANDROID_NDK_HOME" >&2; exit 1; }
toolchain="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"

if (($#)); then abis=("$@"); else abis=(arm64-v8a armeabi-v7a x86_64); fi

gobuild() { # abi srcdir package name [extra-ldflags] [tags]
  local abi=$1 src=$2 pkg=$3 name=$4 extra=${5:-} tags=${6:-} goarch goarm="" cc
  case $abi in
    arm64-v8a)   goarch=arm64; cc=aarch64-linux-android$API-clang ;;
    armeabi-v7a) goarch=arm; goarm=7; cc=armv7a-linux-androideabi$API-clang ;;
    x86_64)      goarch=amd64; cc=x86_64-linux-android$API-clang ;;
    *) echo "unsupported ABI: $abi" >&2; exit 1 ;;
  esac
  mkdir -p "$out/$abi"
  echo "==> $name ($abi)"
  (cd "$src" && GOOS=android GOARCH=$goarch GOARM=$goarm CGO_ENABLED=1 CC="$toolchain/$cc" \
    go build -mod=mod -trimpath -buildvcs=false -tags="$tags" -ldflags="-s -w $extra" -o "$out/$abi/lib$name.so" "$pkg")
}

"$here/prepare-go-sources.sh"

for abi in "${abis[@]}"; do
  gobuild "$abi" "$here/sshd" . sshd
  # NetBird's wlynxg/anet reaches into net's internals with go:linkname to list interfaces
  # on Android 11+, which the linker refuses since Go 1.23 unless told not to check.
  gobuild "$abi" "$here/netbirdd" . netbirdd "-checklinkname=0"
  gobuild "$abi" "$work/caddy-$CADDY_VERSION" ./cmd/caddy caddy
  gobuild "$abi" "$work/cloudflared-$CLOUDFLARED_VERSION" ./cmd/cloudflared cloudflared \
    "-X main.Version=$CLOUDFLARED_VERSION"
  # One binary for the daemon and, when run as "tailscale", the CLI.
  ts_version="${TAILSCALE_VERSION#v}"
  gobuild "$abi" "$work/tailscale-$TAILSCALE_VERSION" ./cmd/tailscaled tailscaled \
    "-X tailscale.com/version.longStamp=$ts_version -X tailscale.com/version.shortStamp=$ts_version" "$TAILSCALE_TAGS"
done

ls -lh "$out"/*/
