#!/usr/bin/env bash
# Unpacked size of a container image, summed from its layer tarballs.
#
#   measure-image-size.sh ghcr.io gramps-project/grampsweb 26.12.1
#   measure-image-size.sh docker.io gitea/gitea 28.5.0 amd64
#
# The catalog "size" field is this sum in decimal units (≈ 200 MB for
# 199350784 bytes). It needs curl, python3 and gzip; zstd for zstd layers.
set -euo pipefail
reg=${1:?usage: measure-image-size.sh <registry> <repository> <tag> [arch]}
repo=${2:?repository}
tag=${3:?tag}
arch=${4:-arm64}

case "$reg" in
  ghcr.io)
    auth_url="https://ghcr.io/token?scope=repository:${repo}:pull&service=ghcr.io"
    api="https://ghcr.io" ;;
  docker.io|registry-1.docker.io)
    auth_url="https://auth.docker.io/token?service=registry.docker.io&scope=repository:${repo}:pull"
    api="https://registry-1.docker.io" ;;
  *) echo "unsupported registry: $reg" >&2; exit 2 ;;
esac

token=$(curl -fsSL "$auth_url" | python3 -c 'import json,sys;print(json.load(sys.stdin)["token"])')
auth="Authorization: Bearer $token"
index_accept='application/vnd.oci.image.index.v1+json, application/vnd.docker.distribution.manifest.list.v2+json'
manifest_accept='application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json'

digest=$(curl -fsSL -H "$auth" -H "Accept: $index_accept" \
  "$api/v2/$repo/manifests/$tag" | python3 -c "
import json, sys
d = json.load(sys.stdin)
ms = d.get('manifests') or []
if not ms:
    print('')  # a single-arch image: the tag is the manifest
    raise SystemExit
print(next(m['digest'] for m in ms if m.get('platform', {}).get('architecture') == '$arch'))")

if [ -n "$digest" ]; then manifest_url="$api/v2/$repo/manifests/$digest"; else manifest_url="$api/v2/$repo/manifests/$tag"; fi

layers=$(curl -fsSL -H "$auth" -H "Accept: $manifest_accept" "$manifest_url" \
  | python3 -c 'import json,sys
for l in json.load(sys.stdin)["layers"]: print(l["digest"], l["mediaType"])')

total=0
while read -r d t; do
  case "$t" in
    *zstd*)
      command -v zstd >/dev/null || { echo "zstd is needed for $d" >&2; exit 1; }
      n=$(curl -fsSL -H "$auth" "$api/v2/$repo/blobs/$d" | zstd -dc | wc -c) ;;
    *)
      n=$(curl -fsSL -H "$auth" "$api/v2/$repo/blobs/$d" | gzip -dc | wc -c) ;;
  esac
  total=$((total + n))
done <<< "$layers"

echo "layers total: $total bytes"
python3 -c "n=$total; print(f'catalog size: ≈ {n/1e9:.1f} GB' if n >= 1e9 else f'catalog size: ≈ {n/1e6:.0f} MB')"
