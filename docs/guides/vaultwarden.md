# Vaultwarden (Bitwarden password manager)

Vaultwarden is an open-source, Bitwarden-compatible password manager server written in Rust.
Homedroid installs Vaultwarden (`vaultwarden` + `vaultwarden-web-vault` from Alpine Linux)
bound to loopback (`127.0.0.1:8000`), with all encrypted vault entries, attachments, and
keys stored locally on your phone inside `/var/lib/vaultwarden`. Because Vaultwarden binds
only to `127.0.0.1`, credentials and `/admin` logins are never exposed over plaintext LAN
HTTP.

Official **Bitwarden** apps (Android, iOS, desktop, browser extensions, and CLI) connect to it
using the **Self-hosted** server option.

## Install

1. Open **Modules** in the Homedroid web dashboard (or **Apps** in the Homedroid phone app).
2. Select **Install** on **Vaultwarden**.
3. When installation finishes, the card shows **running** on port **8000**. On first install,
   Homedroid generates a random 24-character admin token, stores its Argon2id hash in
   `/var/lib/vaultwarden/.env`, and writes the initial plaintext token only to
   `/var/lib/vaultwarden/.admin-token` (permissions `0600`) without logging it.

## Choose how to reach Vaultwarden over HTTPS

Bitwarden Web Vault (`2026.10.1`) and all modern Bitwarden clients strictly require
**`https://`** for API requests and Web Crypto. Plain HTTP — including `http://<phone-ip>:8000`
and even `http://localhost:8000` — is rejected by the Web Vault with
*"Insecure URL not allowed. All URLs must use HTTPS."* Because Vaultwarden binds to
`127.0.0.1:8000`, reach it through one of the HTTPS options below:

### Option 1: Cloudflare Tunnel (recommended for all Bitwarden apps)

Cloudflare Tunnel gives your phone a valid public `https://` address with no router port
forwarding, even behind CGNAT or on mobile data, and stays active across Homedroid restarts:

1. **Bootstrap or gate signups before opening a public route:** fresh installs have open
   signups off, but installs from before that change still allow them, and disabling signups
   does not delete accounts already created. Before exposing your public hostname, either:
   - Create your accounts privately first (using **Option 2** or an SSH-tunneled **Option 3**
     session) and uncheck **Allow new signups** in `/admin`, **or**
   - Attach a **Cloudflare Access** policy restricting `vault.example.com` to yourself until
     you finish account setup and turn off signups.
2. Enable **Cloudflare Tunnel** in Homedroid **Modules** (open its **Setup guide** in the
   dashboard if you haven't created a tunnel yet).
3. In Cloudflare Zero Trust, open your tunnel's **Public hostnames** (or **Published
   application routes**) and click **Add**.
4. Pick a subdomain on your domain, such as `vault.example.com`.
5. Set **Service Type** to `HTTP` and **URL** to `http://127.0.0.1:8000`.
6. Save. Your vault is live at `https://vault.example.com`.

If you want extra protection on the admin page after opening the vault, keep `/admin`
covered by its Argon2id token and optionally keep a Cloudflare Access policy on `/admin*`.

### Option 2: Private HTTPS with Tailscale Serve

If you prefer to keep Vaultwarden private on your own tailnet (off the public internet):

1. Enable **Tailscale** in Homedroid **Modules** and sign in.
2. In the [Tailscale DNS settings](https://login.tailscale.com/admin/dns), turn on both
   **MagicDNS** and **HTTPS Certificates**.
3. Over SSH (or on an HTTPS dashboard), run:

   ```sh
   tailscale serve --bg --https=8443 http://127.0.0.1:8000
   ```

4. Your vault is now reachable on your tailnet at
   `https://<device-name>.<your-tailnet>.ts.net:8443` with a valid HTTPS certificate.

Note: When Homedroid's **HTTPS address for this dashboard** Tailscale setting is **Off** or
**Tailnet**, Homedroid resets Serve routes (`serve reset` / `funnel reset`) whenever the
server starts, restarts, or installs an app, and only restores the dashboard route in
**Tailnet** mode — removing port `8443`. After any server restart or app install, repeat
the command above (`tailscale serve --bg --https=8443 http://127.0.0.1:8000`, not a reset
command), or use Option 1 for persistent HTTPS across restarts.

### Option 3: Loopback HTTPS test with Homedroid's bundled Caddy (disposable test credentials only)

For quick local verification without Cloudflare or Tailscale, forward a loopback Caddy TLS
proxy over SSH or ADB so traffic never traverses your LAN unauthenticated:

1. Over SSH or ADB on the phone shell, start Caddy bound to loopback:

   ```sh
   caddy reverse-proxy --from https://127.0.0.1:8443 --to http://127.0.0.1:8000 --internal-certs --disable-redirects
   ```

   *(Pass `--disable-redirects` because unrooted Android cannot bind port 80. Homedroid's
   managed `Caddyfile` disables `auto_https`, so run this temporary CLI listener rather than
   editing `~/../etc/Caddyfile`.)*
2. From your computer, tunnel port `8443` over SSH (or `adb forward tcp:8443 tcp:8443`):

   ```sh
   ssh -L 8443:127.0.0.1:8443 -p 8022 <phone-ip>
   ```

3. Open `https://127.0.0.1:8443` in your browser. Restrict unverified self-signed certificate
   warnings to disposable test accounts over this local tunnel; before entering real
   passwords, trust Caddy's local root CA (`$XDG_DATA_HOME/caddy/pki/authorities/local/root.crt`
   copied over SSH/ADB after verifying its fingerprint) or switch to Option 1 or Option 2.
   Official Bitwarden mobile/desktop apps also require a publicly or tailnet-trusted
   certificate from Option 1 or Option 2.

## First-run setup and locking down signups

New installs start with open sign-up **off** (`SIGNUPS_ALLOWED=false` and
`INVITATIONS_ALLOWED=true` in `/var/lib/vaultwarden/.env`, written once, on first install), so
nobody who finds the address before you can register. Installs from before this change keep
their existing settings. You create the first account by inviting your own email address from
the admin panel; no mail server is needed, because the invited address can then register
normally.

1. Read your initial **Admin (`/admin`) token** over a protected session — **SSH** (`ssh -p 8022 <phone-ip>` then `alpine`), **ADB / on-device shell**, or an **HTTPS dashboard**. Do **not** run `cat` inside the default `http://` dashboard web terminal, because its `ws://` WebSocket sends terminal output over the LAN in plaintext:

   ```sh
   cat /var/lib/vaultwarden/.admin-token
   ```

2. Open `<your-https-url>/admin` (your private Tailscale / tunneled loopback or
   Cloudflare-Access-gated `https://...` URL) and sign in using that token.
3. Under **General settings**, set **Domain URL** to your real `https://...` address (for
   example `https://vault.example.com`) and click **Save**.
4. Under **Users**, invite your own email address, then open the vault URL, select **Create
   account**, and register with that address and a strong master password. Neither Vaultwarden
   nor Homedroid can recover your encrypted vault if the master password is lost.
5. On an install from before this change, also uncheck **Allow new signups** under **General
   settings** (and check **Users** lists only your accounts) before opening a public
   Cloudflare route.
6. Once you have saved your admin token elsewhere (for example inside your new Bitwarden
   vault), delete the plaintext file inside Alpine:

   ```sh
   rm -f /var/lib/vaultwarden/.admin-token
   ```

## Connect Bitwarden apps

Official Bitwarden clients work out of the box:

1. Install **Bitwarden** on Android, iOS, desktop, or as a browser extension.
2. On the login screen, tap **Logging in on** (or **Server URL**) and select **Self-hosted**.
3. Enter your Vaultwarden HTTPS URL (for example `https://vault.example.com` or
   `https://homedroid.<tailnet>.ts.net:8443`) and save.
4. Sign in with your email and master password, then enable Autofill and biometrics/PIN
   unlock in the Bitwarden app.

For the Bitwarden CLI:

```sh
bw config server https://vault.example.com
bw login
```

## Backups and maintenance

- **Encrypted exports:** From the Bitwarden web vault or desktop app, open **Tools → Export
  vault**, pick **.json (Encrypted)** (Password protected), and save copies off the phone.
- **Server data:** Vaultwarden keeps its SQLite database (`db.sqlite3`), attachments, RSA
  signing keys (`rsa_key.pem`), and admin overrides (`config.json`) in
  `/var/lib/vaultwarden` inside Alpine. You can inspect tables read-only in Homedroid's
  **Databases** page or create an online SQLite backup (`db_YYYYMMDD_HHMMSS.sqlite3` inside
  `/var/lib/vaultwarden`) from Alpine:

  ```sh
  DATA_FOLDER=/var/lib/vaultwarden vaultwarden backup
  ```

- **Cluster migration:** Because `/var/lib/vaultwarden` is declared in the module's `data`
  paths, Homedroid's **Cluster** move transfers your entire vault and keys to another paired
  phone while Vaultwarden is paused.
- **Updates:** Use **Check for updates** and **Update** in Homedroid **Modules** or **Apps**
  to update `vaultwarden` and `vaultwarden-web-vault` via Alpine without losing data.

## Troubleshooting

- **"Insecure URL not allowed. All URLs must use HTTPS." or "This browser requires HTTPS to
  use the web vault":** Bitwarden Web Vault `2026.10.1` rejects plain HTTP (including
  `http://localhost:8000` and `http://127.0.0.1:8000`). Use `https://` via Cloudflare
  Tunnel, Tailscale Serve, or a tunneled local Caddy HTTPS reverse proxy (`Option 3` above).
- **Forgot your `/admin` token or want to rotate it:** Saving settings inside `/admin` writes
  `"admin_token"` into `/var/lib/vaultwarden/config.json`, which **takes precedence** over
  `ADMIN_TOKEN` in `/var/lib/vaultwarden/.env` (updating `.env` alone will leave the old
  token active).
  - If you can still sign in to `/admin`, set the new token directly under **General settings**
    or clear it there.
  - Otherwise, connect over **SSH** (`alpine`) and rotate both cleanly without discarding your
    other `/admin` settings:

    ```sh
    umask 077
    read -r -p "New admin token: " tok
    salt=$(tr -dc A-Za-z0-9 </dev/urandom 2>/dev/null | head -c 32)
    hash=$(printf '%s' "$tok" | argon2 "$salt" -e -id -k 19456 -t 2 -p 1)
    printf "ADMIN_TOKEN='%s'\n" "$hash" > /var/lib/vaultwarden/.env
    ```

    If `/var/lib/vaultwarden/config.json` exists and contains an `"admin_token"` entry, open it
    with `vi /var/lib/vaultwarden/config.json` and delete only the `"admin_token"` key (leaving
    valid JSON with no trailing comma before `}` so all unrelated `/admin` settings remain
    intact). Then restart **Vaultwarden** from **Modules**, and verify that the previous token
    is rejected while the new token signs in to `/admin`.
- **No emails for verification or password hints:** Vaultwarden does not configure SMTP by
  default. You can add SMTP credentials in `/admin` under **SMTP Email Settings** (or use the
  Homedroid **Mail server (Stalwart)** module) if you want email notifications and invites.
