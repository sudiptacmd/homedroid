#!/usr/bin/env bash
# Fetches the pinned Caddy, cloudflared and Tailscale sources into native/.work and applies the
# dependency pins (go-security-deps.txt) and patches. Needs only git and Go, no NDK, so CI can
# run native/security-check.sh without a full native build. native/build.sh runs this first.
set -euo pipefail

source "$(dirname "${BASH_SOURCE[0]}")/versions.env"
here="$(cd "$(dirname "$0")" && pwd)"
work="$here/.work"

fetch() { # url tag dir
  if [[ -d "$work/$3" ]]; then
    (cd "$work/$3" && git checkout -- . && git clean -fd >/dev/null)
  else
    git clone --quiet --depth 1 --branch "$2" "$1" "$work/$3"
  fi
}

mkdir -p "$work"
fetch https://github.com/caddyserver/caddy.git "$CADDY_VERSION" "caddy-$CADDY_VERSION"
fetch https://github.com/cloudflare/cloudflared.git "$CLOUDFLARED_VERSION" "cloudflared-$CLOUDFLARED_VERSION"
fetch https://github.com/tailscale/tailscale.git "$TAILSCALE_VERSION" "tailscale-$TAILSCALE_VERSION"
(cd "$here/sshd" && go mod tidy)

# Upstream release tags can lag dependency security fixes. Use the same explicit pins
# as the Windows builder, and module mode rather than stale upstream vendor trees.
patchdeps() {
  local name=$1 src=$2 service dep
  local deps=()
  while read -r service dep; do
    if [[ "$service" == "$name" ]]; then deps+=("$dep"); fi
  done < "$here/go-security-deps.txt"
  (cd "$src" && go get "${deps[@]}")
}
patchdeps caddy "$work/caddy-$CADDY_VERSION"
patchdeps cloudflared "$work/cloudflared-$CLOUDFLARED_VERSION"
patchdeps tailscaled "$work/tailscale-$TAILSCALE_VERSION"
(cd "$work/caddy-$CADDY_VERSION" && {
  for name in caddy-cel-v2 caddy-cloudflare-dns; do
    patch="$here/patches/$name.patch"
    if ! git apply --reverse --check "$patch" 2>/dev/null; then git apply "$patch"; fi
  done
  go get "github.com/caddy-dns/cloudflare@$CADDY_DNS_VERSION"
})
(cd "$work/tailscale-$TAILSCALE_VERSION" && {
  for name in tailscale-local-port-map tailscale-android-interfaces; do
    patch="$here/patches/$name.patch"
    if ! git apply --reverse --check "$patch" 2>/dev/null; then git apply "$patch"; fi
  done
})
