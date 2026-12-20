# Cloudflare DNS-01 and IPv6 DDNS

The bundled Caddy includes the Cloudflare DNS provider. DNS-01 lets Caddy obtain and renew a
wildcard certificate by writing temporary TXT records. A separate DDNS process keeps the
origin's Cloudflare AAAA record pointed at its changing public IPv6 address.

Create a Cloudflare API token scoped to one zone with **Zone → DNS → Edit** and
**Zone → Zone → Read**. Supply the token through Caddy's environment and keep the DDNS copy
in a file readable only by the updater. Keep both credentials out of configuration shared
with others.

## Caddy

Run the bundled Caddy binary with the following site configuration, replacing the example
names. Caddy needs persistent storage for its certificates and ACME account. For direct
public access it must be reachable on TCP 443. This deployment also listens on TCP 80 for the
HTTPS redirect. On the tested rooted Android phone, Caddy bound both ports directly because
the kernel lacked IPv6 NAT support.

```caddyfile
*.example.com {
    tls {
        dns cloudflare {env.CLOUDFLARE_API_TOKEN}
    }

    @dashboard host home.example.com
    handle @dashboard {
        reverse_proxy 127.0.0.1:8800
    }

    @jellyfin host media.example.com
    handle @jellyfin {
        reverse_proxy 127.0.0.1:8096
    }

    handle {
        respond "Not found" 404
    }
}
```

Caddy's automatic HTTPS adds the port 80 redirect. A DNS-only CNAME for the media hostname
can point to the dashboard hostname so both follow one AAAA record. Check that the wildcard
certificate covers both names and that the router permits inbound IPv6 on the ports you use.

## Automatic AAAA updates

Create a DNS-only AAAA record for the dashboard hostname. Run the helper on the origin host
or in its Alpine environment so it sees the origin's IPv6 address. It needs Python 3.9 or later and
curl and can run as an unprivileged user. Use a service supervisor to start it at boot.

```sh
python3 tools/cloudflare-aaaa.py \
  --zone-id YOUR_ZONE_ID --record-id YOUR_AAAA_RECORD_ID \
  --token-file /path/to/cloudflare-token
```

The helper checks the public IPv6 and Cloudflare's record every two minutes. It sends an
update only when the IP address differs, preserving the record's name, proxy setting and
TTL. Add `--once` for an initial check. Recursive DNS resolvers can retain the old address
until its TTL expires.

This helper runs as a separate process. Homedroid's dashboard DDNS configuration has its
own schedule, so leave the same record out of that configuration when using this helper.
