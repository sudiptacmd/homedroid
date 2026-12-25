# KI-Assistenten verbinden (MCP)

**Video:** [Die Einrichtung auf der Homedroid-Webseite ansehen](https://homedroid.seltiv.com/guides/mcp/)

Homedroid hat einen eingebauten [Model Context Protocol](https://modelcontextprotocol.io)-Server, sodass
Assistenten wie Claude, Cursor und VS Code das Handy prüfen und, wenn du es erlaubst,
verwalten können: Status, Dienste und ihre Logs, Module, Deployments, Dateien, das Netzwerk und
Wake on LAN.

Er ist standardmäßig aus.

## Einschalten

1. Öffne das Dashboard → Einstellungen → MCP und schalte den Server ein.
2. Kopiere das **MCP-Token**. Es ist vom Dashboard-Passwort getrennt und erlaubt Clients nur,
   die unten genannten Werkzeuge zu nutzen. **Neu erzeugen** sperrt alle Clients auf einmal aus.
3. Notiere die Serveradresse. In deinem Heimnetz ist das `http://<phone-ip>:8800/mcp`; die
   Einstellungen listen die Adressen des Handys. Von außerhalb nutzt du Tailscale (mit eingeschaltetem Serve:
   `https://<name>.<your-tailnet>.ts.net/mcp`) oder einen Cloudflare-Tunnel-Hostnamen, der auf
   Port 8800 zeigt.

Aus einem Skript, mit einem Admin-API-Token (Settings → API tokens):

```sh
curl -H "Authorization: Bearer $HOMEDROID_API_TOKEN" -H "Content-Type: application/json" \
     -H "X-Homedroid-Request: 1" -d '{"enabled":true}' http://192.168.1.20:8800/api/mcp/settings
curl -H "Authorization: Bearer $HOMEDROID_API_TOKEN" http://192.168.1.20:8800/api/mcp/token
```

## Client einrichten

Ersetze `192.168.1.20` durch die Adresse des Handys und `hdm_…` durch dein Token.

### Claude Code

```sh
claude mcp add --transport http homedroid http://192.168.1.20:8800/mcp \
  --header "Authorization: Bearer hdm_…"
```

### Claude Desktop

Einstellungen → Konnektoren → Benutzerdefinierten Konnektor hinzufügen funktioniert für Server, die über HTTPS erreichbar sind (zum
Beispiel über Tailscale Serve oder einen Cloudflare Tunnel). Für einen Server in deinem Heimnetz
trägst du ihn über die Brücke `mcp-remote` in die `claude_desktop_config.json` ein:

```json
{
  "mcpServers": {
    "homedroid": {
      "command": "npx",
      "args": ["-y", "mcp-remote", "http://192.168.1.20:8800/mcp", "--allow-http",
               "--header", "Authorization: Bearer ${HOMEDROID_MCP_TOKEN}"],
      "env": { "HOMEDROID_MCP_TOKEN": "hdm_…" }
    }
  }
}
```

### Cursor

`~/.cursor/mcp.json` (oder `.cursor/mcp.json` in einem Projekt):

```json
{
  "mcpServers": {
    "homedroid": {
      "url": "http://192.168.1.20:8800/mcp",
      "headers": { "Authorization": "Bearer hdm_…" }
    }
  }
}
```

### VS Code

`.vscode/mcp.json`:

```json
{
  "inputs": [
    { "type": "promptString", "id": "homedroid-token", "description": "Homedroid MCP token", "password": true }
  ],
  "servers": {
    "homedroid": {
      "type": "http",
      "url": "http://192.168.1.20:8800/mcp",
      "headers": { "Authorization": "Bearer ${input:homedroid-token}" }
    }
  }
}
```

### Ältere Clients (HTTP + SSE)

Clients, die nur den Transport von 2024-11-05 sprechen, verbinden sich mit `http://<phone-ip>:8800/mcp/sse`
mit demselben `Authorization`-Header; der Stream sagt ihnen, wohin sie Nachrichten senden sollen.

## Werkzeuge

| Werkzeug | Was es tut | Braucht „Schreiben erlauben“ |
|------|--------------|:---:|
| `get_status` | Akku, Temperatur, Arbeitsspeicher, Speicher, CPU, Laufzeit, Adressen | |
| `network_info` | Netzwerkschnittstellen, Tailscale- und Cloudflare-Tunnel-Status | |
| `list_services` | Dienste und ihr Zustand | |
| `get_service_logs` | Letzte Zeilen des Logs eines Dienstes (`name`, `lines` bis 200) | |
| `list_modules` | Eingebaute Module und Katalog-Apps | |
| `list_deployments` | Git-Deployments | |
| `list_files` | Orte oder ein Ordner darin (`root`, `path`) | |
| `read_text_file` | Anfang einer Textdatei (`root`, `path`, `maxBytes` bis 256 KB) | |
| `restart_service` | Startet einen Dienst neu (`name`) | ja |
| `redeploy` | Zieht und baut ein Deployment neu (`id`) | ja |
| `wake_on_lan` | Weckt ein gespeichertes Gerät (`device`: sein Name oder seine ID) | ja |

Werkzeuge, die etwas verändern, werden erst angeboten, nachdem du in den MCP-Einstellungen **Schreiben erlauben**
eingeschaltet hast. Dateien sind auf die Orte des Dateibrowsers beschränkt, mit denselben Regeln: nichts
außerhalb eines Ortes, auch nicht über `..` oder Symlinks. Beachte, dass dazu der SSH-Home-
Ordner und, falls du Speicherzugriff erlaubt hast, der Speicher des Handys gehören.

## Sicherheit

- Clients brauchen das MCP-Token; fünf falsche Tokens von einer Adresse sperren sie für 15 Minuten.
- Anfragen von Webseiten anderer Seiten werden abgelehnt (der `Origin`-Header muss passen), was
  auch DNS-Rebinding-Angriffe verhindert.
- Jeder Werkzeugaufruf wird in `files/logs/mcp-audit.jsonl` protokolliert (Zeit, Client-Adresse, Werkzeug,
  Argumente, Ergebnis). Das Dashboard zeigt das Protokoll, und `GET /api/mcp/audit?limit=100` liefert es.
- Einfaches `http://` im Heimnetz ist wie das Dashboard selbst: in einem vertrauenswürdigen Netzwerk in Ordnung. Von außen
  nutzt du Tailscale oder einen Cloudflare Tunnel, die HTTPS ergänzen.

## Der Dashboard-Agent

Der KI-Chat des Dashboards kann dieselben Werkzeuge mit den Modellen nutzen, die du unter KI eingerichtet hast (auf dem Handy
oder bei einem Cloud-Dienst; das Modell muss Tool-Aufrufe unterstützen). Schreibgeschützte Werkzeuge laufen sofort;
alles, was etwas verändert, wartet darauf, dass du es im Dashboard genehmigst oder ablehnst.
