# Cloudflare DNS-01

The bundled Caddy includes the Cloudflare DNS provider. DNS-01 lets Caddy obtain and renew a
wildcard certificate by writing temporary TXT records.

Create a Cloudflare API token scoped to one zone with **Zone → DNS → Edit** and
**Zone → Zone → Read**. Supply the token through Caddy's environment and keep it out of
configuration shared with others.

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
