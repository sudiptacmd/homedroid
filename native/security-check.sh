#!/usr/bin/env bash
# Scan the exact Android package imports, including build tags. Module-only advisories
# in packages which are not imported (notably deprecated OpenPGP) are reported separately.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
# The same pinned versions and Tailscale build tags as build.sh, so the scan matches what ships.
source "$here/versions.env"
tc="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
export GOOS=android GOARCH=arm64 CGO_ENABLED=1 CC="$tc/aarch64-linux-android28-clang" GOFLAGS=-mod=mod
failed=()
scan() { local name=$1 dir=$2; shift 2
  echo "=== govulncheck: $name"
  (cd "$dir" && govulncheck -scan=package "$@") || failed+=("$name")
}
scan sshd "$here/sshd" ./...
scan netbirdd "$here/netbirdd" ./...
scan caddy "$here/.work/caddy-$CADDY_VERSION" ./cmd/caddy
scan cloudflared "$here/.work/cloudflared-$CLOUDFLARED_VERSION" ./cmd/cloudflared
scan tailscaled "$here/.work/tailscale-$TAILSCALE_VERSION" -tags="$TAILSCALE_TAGS" ./cmd/tailscaled
if ((${#failed[@]})); then echo "Vulnerable: ${failed[*]}" >&2; exit 1; fi
