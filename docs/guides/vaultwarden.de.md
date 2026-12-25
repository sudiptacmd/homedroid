# Vaultwarden (Bitwarden-Passwortmanager)

Vaultwarden ist ein quelloffener, Bitwarden-kompatibler Passwortmanager-Server, geschrieben in Rust.
Homedroid installiert Vaultwarden (`vaultwarden` + `vaultwarden-web-vault` aus Alpine Linux),
gebunden an Loopback (`127.0.0.1:8000`), wobei alle verschlüsselten Tresoreinträge, Anhänge und
Schlüssel lokal auf deinem Handy in `/var/lib/vaultwarden` gespeichert werden. Da Vaultwarden nur an
`127.0.0.1` bindet, werden Zugangsdaten und `/admin`-Logins nie über unverschlüsseltes LAN-
HTTP offengelegt.

Die offiziellen **Bitwarden**-Apps (Android, iOS, Desktop, Browser-Erweiterungen und CLI) verbinden sich damit
über die Option **Selbst gehostet**.

## Installieren

1. Öffne im Homedroid-Web-Dashboard **Module** (oder in der Homedroid-Handy-App **Apps**).
2. Wähle **Installieren** bei **Vaultwarden**.
3. Wenn die Installation abgeschlossen ist, zeigt die Karte **läuft** auf Port **8000**. Bei der Erstinstallation
   erzeugt Homedroid ein zufälliges Admin-Token mit 24 Zeichen, speichert dessen Argon2id-Hash in
   `/var/lib/vaultwarden/.env` und schreibt das anfängliche Klartext-Token nur in
   `/var/lib/vaultwarden/.admin-token` (Berechtigungen `0600`), ohne es zu protokollieren.

## Wähle, wie du Vaultwarden per HTTPS erreichst

Der Bitwarden Web Vault (`2026.10.1`) und alle modernen Bitwarden-Clients verlangen für API-Anfragen und Web Crypto strikt
**`https://`**. Einfaches HTTP, auch `http://<phone-ip>:8000`
und sogar `http://localhost:8000`, wird vom Web Vault abgelehnt mit
„Insecure URL not allowed. All URLs must use HTTPS.“ Da Vaultwarden an
`127.0.0.1:8000` bindet, erreichst du es über eine der folgenden HTTPS-Optionen:

### Option 1: Cloudflare Tunnel (empfohlen für alle Bitwarden-Apps)

Cloudflare Tunnel gibt deinem Handy eine gültige öffentliche `https://`-Adresse ohne Router-Port-
Weiterleitung, auch hinter CGNAT oder mit mobilen Daten, und bleibt über Homedroid-Neustarts hinweg aktiv:

1. **Richte vor dem Öffnen einer öffentlichen Route die Konten ein oder sperre Registrierungen:** Frische Installationen haben offene
   Registrierungen aus, Installationen von vor dieser Änderung erlauben sie aber noch, und das Deaktivieren von Registrierungen
   löscht bereits erstellte Konten nicht. Bevor du deinen öffentlichen Hostnamen freigibst, tu entweder Folgendes:
   - Lege deine Konten zuerst privat an (mit **Option 2** oder einer per SSH getunnelten **Option 3**-
     Sitzung) und entferne in `/admin` den Haken bei **Allow new signups**, **oder**
   - Hänge eine **Cloudflare-Access**-Richtlinie an, die `vault.example.com` auf dich beschränkt, bis
     du die Kontoeinrichtung abgeschlossen und Registrierungen ausgeschaltet hast.
2. Schalte **Cloudflare Tunnel** in den Homedroid-**Modulen** ein (öffne im
   Dashboard die **Einrichtungsanleitung**, falls du noch keinen Tunnel erstellt hast).
3. Öffne in Cloudflare Zero Trust die **Public hostnames** deines Tunnels (oder **Published
   application routes**) und klicke auf **Add**.
4. Wähle eine Subdomain deiner Domain, etwa `vault.example.com`.
5. Setze **Service Type** auf `HTTP` und **URL** auf `http://127.0.0.1:8000`.
6. Speichern. Dein Tresor ist unter `https://vault.example.com` erreichbar.

Für zusätzlichen Schutz der Admin-Seite nach dem Öffnen des Tresors lass `/admin` weiter
durch sein Argon2id-Token geschützt und behalte optional eine Cloudflare-Access-Richtlinie auf `/admin*`.

### Option 2: Privates HTTPS mit Tailscale Serve

Wenn du Vaultwarden lieber privat in deinem eigenen Tailnet halten willst (nicht im öffentlichen Internet):

1. Schalte **Tailscale** in den Homedroid-**Modulen** ein und melde dich an.
2. Schalte in den [Tailscale-DNS-Einstellungen](https://login.tailscale.com/admin/dns) sowohl
   **MagicDNS** als auch **HTTPS Certificates** ein.
3. Führe über SSH (oder in einem HTTPS-Dashboard) aus:

   ```sh
   tailscale serve --bg --https=8443 http://127.0.0.1:8000
   ```

4. Dein Tresor ist nun in deinem Tailnet unter
   `https://<device-name>.<your-tailnet>.ts.net:8443` mit einem gültigen HTTPS-Zertifikat erreichbar.

Hinweis: Wenn die Tailscale-Einstellung **HTTPS-Adresse für dieses Dashboard** in Homedroid auf **Aus** oder
**Tailnet** steht, setzt Homedroid die Serve-Routen zurück (`serve reset` / `funnel reset`), sobald der
Server startet, neu startet oder eine App installiert wird, und stellt nur im Modus
**Tailnet** die Dashboard-Route wieder her, wodurch Port `8443` entfällt. Wiederhole nach jedem Server-Neustart oder jeder App-Installation
den obigen Befehl (`tailscale serve --bg --https=8443 http://127.0.0.1:8000`, nicht einen Reset-
Befehl) oder nutze Option 1 für dauerhaftes HTTPS über Neustarts hinweg.

### Option 3: Loopback-HTTPS-Test mit Homedroids mitgeliefertem Caddy (nur Wegwerf-Testzugangsdaten)

Für eine schnelle lokale Prüfung ohne Cloudflare oder Tailscale leitest du einen Loopback-Caddy-TLS-
Proxy per SSH oder ADB weiter, damit der Datenverkehr dein LAN nie unauthentifiziert durchläuft:

1. Starte über SSH oder ADB in der Handy-Shell Caddy, gebunden an Loopback:

   ```sh
   caddy reverse-proxy --from https://127.0.0.1:8443 --to http://127.0.0.1:8000 --internal-certs --disable-redirects
   ```

   *(Gib `--disable-redirects` an, weil Android ohne Root Port 80 nicht binden kann. Homedroids
   verwaltetes `Caddyfile` schaltet `auto_https` aus, also nutze diesen temporären CLI-Listener, statt
   `~/../etc/Caddyfile` zu bearbeiten.)*
2. Richte von deinem Computer aus einen SSH-Tunnel für Port `8443` ein (oder nutze `adb forward tcp:8443 tcp:8443`):

   ```sh
   ssh -L 8443:127.0.0.1:8443 -p 8022 <phone-ip>
   ```

3. Öffne `https://127.0.0.1:8443` in deinem Browser. Beschränke die Warnungen vor nicht verifizierten selbstsignierten Zertifikaten
   über diesen lokalen Tunnel auf Wegwerf-Testkonten; bevor du echte
   Passwörter eingibst, vertraue Caddys lokaler Root-CA (`$XDG_DATA_HOME/caddy/pki/authorities/local/root.crt`,
   nach Prüfung des Fingerabdrucks per SSH/ADB kopiert) oder wechsle zu Option 1 oder Option 2.
   Die offiziellen Bitwarden-Mobil-/Desktop-Apps verlangen außerdem ein öffentlich oder im Tailnet vertrauenswürdiges
   Zertifikat aus Option 1 oder Option 2.

## Ersteinrichtung und Registrierungen sperren

Neue Installationen starten mit **ausgeschalteter** offener Registrierung (`SIGNUPS_ALLOWED=false` und
`INVITATIONS_ALLOWED=true` in `/var/lib/vaultwarden/.env`, einmalig bei der Erstinstallation geschrieben), damit
niemand, der die Adresse vor dir findet, sich registrieren kann. Installationen von vor dieser Änderung behalten
ihre bestehenden Einstellungen. Das erste Konto legst du an, indem du deine eigene E-Mail-Adresse im
Admin-Bereich einlädst; ein Mailserver ist nicht nötig, denn die eingeladene Adresse kann sich danach
normal registrieren.

1. Lies dein anfängliches **Admin-Token (`/admin`)** über eine geschützte Sitzung — **SSH** (`ssh -p 8022 <phone-ip>`, dann `alpine`), **ADB / Shell auf dem Gerät** oder ein **HTTPS-Dashboard**. Führe `cat` **nicht** im standardmäßigen `http://`-Web-Terminal des Dashboards aus, denn dessen `ws://`-WebSocket sendet die Terminalausgabe im Klartext über das LAN:

   ```sh
   cat /var/lib/vaultwarden/.admin-token
   ```

2. Öffne `<your-https-url>/admin` (deine private Tailscale- / getunnelte Loopback- oder
   durch Cloudflare Access geschützte `https://...`-Adresse) und melde dich mit diesem Token an.
3. Setze unter **General settings** die **Domain URL** auf deine echte `https://...`-Adresse (zum
   Beispiel `https://vault.example.com`) und klicke auf **Save**.
4. Lade unter **Users** deine eigene E-Mail-Adresse ein, öffne dann die Tresor-URL, wähle **Create
   account** und registriere dich mit dieser Adresse und einem starken Master-Passwort. Weder Vaultwarden
   noch Homedroid können deinen verschlüsselten Tresor wiederherstellen, wenn das Master-Passwort verloren geht.
5. Entferne bei einer Installation von vor dieser Änderung außerdem den Haken bei **Allow new signups** unter **General
   settings** (und prüfe, dass **Users** nur deine Konten auflistet), bevor du eine öffentliche
   Cloudflare-Route öffnest.
6. Sobald du dein Admin-Token anderswo gespeichert hast (zum Beispiel in deinem neuen Bitwarden-
   Tresor), lösche die Klartextdatei in Alpine:

   ```sh
   rm -f /var/lib/vaultwarden/.admin-token
   ```

## Bitwarden-Apps verbinden

Die offiziellen Bitwarden-Clients funktionieren sofort:

1. Installiere **Bitwarden** auf Android, iOS, Desktop oder als Browser-Erweiterung.
2. Tippe auf dem Anmeldebildschirm auf **Anmelden bei** (oder **Server-URL**) und wähle **Selbst gehostet**.
3. Gib deine Vaultwarden-HTTPS-URL ein (zum Beispiel `https://vault.example.com` oder
   `https://homedroid.<tailnet>.ts.net:8443`) und speichere.
4. Melde dich mit deiner E-Mail-Adresse und deinem Master-Passwort an und aktiviere dann in der Bitwarden-App Autofill und die Entsperrung per Biometrie/PIN.

Für die Bitwarden-CLI:

```sh
bw config server https://vault.example.com
bw login
```

## Backups und Wartung

- **Verschlüsselte Exporte:** Öffne im Bitwarden-Web-Vault oder in der Desktop-App **Werkzeuge → Tresor
  exportieren**, wähle **.json (verschlüsselt)** (passwortgeschützt) und speichere Kopien außerhalb des Handys.
- **Serverdaten:** Vaultwarden hält seine SQLite-Datenbank (`db.sqlite3`), Anhänge, RSA-
  Signaturschlüssel (`rsa_key.pem`) und Admin-Überschreibungen (`config.json`) in
  `/var/lib/vaultwarden` in Alpine. Du kannst Tabellen schreibgeschützt auf der Seite **Datenbanken** von Homedroid ansehen oder aus Alpine ein Online-SQLite-Backup
  (`db_YYYYMMDD_HHMMSS.sqlite3` in
  `/var/lib/vaultwarden`) erstellen:

  ```sh
  DATA_FOLDER=/var/lib/vaultwarden vaultwarden backup
  ```

- **Cluster-Umzug:** Da `/var/lib/vaultwarden` in den `data`-
  Pfaden des Moduls deklariert ist, überträgt der **Cluster**-Umzug von Homedroid deinen gesamten Tresor samt Schlüsseln auf ein anderes gekoppeltes
  Handy, während Vaultwarden pausiert.
- **Updates:** Nutze **Nach Updates suchen** und **Aktualisieren** in den Homedroid-**Modulen** oder **Apps**,
  um `vaultwarden` und `vaultwarden-web-vault` über Alpine ohne Datenverlust zu aktualisieren.

## Fehlerbehebung

- **„Insecure URL not allowed. All URLs must use HTTPS.“ oder „This browser requires HTTPS to
  use the web vault“:** Der Bitwarden Web Vault `2026.10.1` lehnt einfaches HTTP ab (auch
  `http://localhost:8000` und `http://127.0.0.1:8000`). Nutze `https://` über Cloudflare
  Tunnel, Tailscale Serve oder einen getunnelten lokalen Caddy-HTTPS-Reverse-Proxy (`Option 3` oben).
- **Du hast dein `/admin`-Token vergessen oder willst es rotieren:** Das Speichern von Einstellungen in `/admin` schreibt
  `"admin_token"` in `/var/lib/vaultwarden/config.json`, was **Vorrang** vor
  `ADMIN_TOKEN` in `/var/lib/vaultwarden/.env` hat (nur `.env` zu ändern, lässt das alte
  Token aktiv).
  - Wenn du dich noch bei `/admin` anmelden kannst, setze das neue Token direkt unter **General settings**
    oder lösche es dort.
  - Verbinde dich sonst per **SSH** (`alpine`) und rotiere beide sauber, ohne deine
    übrigen `/admin`-Einstellungen zu verwerfen:

    ```sh
    umask 077
    read -r -p "New admin token: " tok
    salt=$(tr -dc A-Za-z0-9 </dev/urandom 2>/dev/null | head -c 32)
    hash=$(printf '%s' "$tok" | argon2 "$salt" -e -id -k 19456 -t 2 -p 1)
    printf "ADMIN_TOKEN='%s'\n" "$hash" > /var/lib/vaultwarden/.env
    ```

    Wenn `/var/lib/vaultwarden/config.json` existiert und einen Eintrag `"admin_token"` enthält, öffne sie
    mit `vi /var/lib/vaultwarden/config.json` und lösche nur den Schlüssel `"admin_token"` (lass gültiges
    JSON ohne Komma vor `}` zurück, damit alle anderen `/admin`-Einstellungen
    erhalten bleiben). Starte dann **Vaultwarden** in den **Modulen** neu und prüfe, dass das bisherige Token
    abgelehnt wird, während das neue Token sich bei `/admin` anmeldet.
- **Keine E-Mails zur Verifizierung oder für Passwort-Hinweise:** Vaultwarden konfiguriert SMTP standardmäßig
  nicht. Du kannst SMTP-Zugangsdaten in `/admin` unter **SMTP Email Settings** hinterlegen (oder das
  Homedroid-Modul **Mailserver (Stalwart)** nutzen), wenn du E-Mail-Benachrichtigungen und Einladungen willst.
