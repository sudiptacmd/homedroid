#!/usr/bin/env python3
"""Keep one existing Cloudflare AAAA record pointed at this host's public IPv6."""
import argparse
import ipaddress
import json
from pathlib import Path
import re
import subprocess
import sys
import time
from urllib.error import URLError
from urllib.request import Request, urlopen

IP_SOURCES = ("https://api6.ipify.org", "https://ipv6.icanhazip.com")
INTERVAL = 120


def public_ipv6():
    for source in IP_SOURCES:
        try:
            response = subprocess.check_output(
                ["curl", "-6fsS", "--max-time", "12", source],
                stderr=subprocess.DEVNULL, text=True,
            )
            address = ipaddress.IPv6Address(response.strip())
            if address.is_global and not address.is_multicast and not address.scope_id:
                return address
        except (OSError, subprocess.CalledProcessError, ValueError):
            continue
    raise ValueError("Public IPv6 lookup failed")


def cloudflare(url, token, content=None):
    data = None if content is None else json.dumps({"content": str(content)}).encode()
    request = Request(
        url, data=data, method="GET" if data is None else "PATCH",
        headers={"Authorization": f"Bearer {token}", "Content-Type": "application/json"},
    )
    with urlopen(request, timeout=15) as response:
        payload = json.load(response)
    if payload.get("success") is not True:
        raise ValueError("Cloudflare did not confirm the request")
    return payload["result"]


def update(url, token):
    address = public_ipv6()
    record = cloudflare(url, token)
    if record["type"] != "AAAA":
        raise ValueError("The configured record must be an AAAA record")
    if ipaddress.IPv6Address(record["content"]) == address:
        return False
    updated = cloudflare(url, token, address)
    if ipaddress.IPv6Address(updated["content"]) != address:
        raise ValueError("Cloudflare returned a different address after the update")
    return True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--zone-id", required=True)
    parser.add_argument("--record-id", required=True)
    parser.add_argument("--token-file", required=True, type=Path)
    parser.add_argument("--once", action="store_true", help="Check once and exit")
    args = parser.parse_args()
    if not all(re.fullmatch(r"[a-fA-F0-9]{32}", value) for value in (args.zone_id, args.record_id)):
        parser.error("Cloudflare zone and record IDs must be 32 hexadecimal characters")
    endpoint = f"https://api.cloudflare.com/client/v4/zones/{args.zone_id}/dns_records/{args.record_id}"
    while True:
        try:
            token = args.token_file.read_text().strip()
            if not token or any(char.isspace() for char in token):
                raise ValueError("Invalid Cloudflare token file")
            changed = update(endpoint, token)
            if changed or args.once:
                print("Cloudflare AAAA updated" if changed else "Cloudflare AAAA already matches", flush=True)
        except (OSError, URLError, ValueError, KeyError, TypeError) as error:
            print(f"Cloudflare AAAA check failed: {type(error).__name__}", file=sys.stderr, flush=True)
            if args.once:
                return 1
        if args.once:
            return 0
        time.sleep(INTERVAL)


if __name__ == "__main__":
    sys.exit(main())
