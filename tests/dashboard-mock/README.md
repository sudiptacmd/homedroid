# Dashboard mock server

A dependency-free simulation of the Homedroid phone API for developing and screenshotting `app/src/main/assets/dashboard.html`
without a phone. It never runs commands, sends packets or contacts providers; uploads stay in memory.

```
node tests/dashboard-mock/server.cjs          # http://127.0.0.1:8787, password "demo"
PORT=9000 node tests/dashboard-mock/server.cjs
MOCK_NO_PREFS=1 node tests/dashboard-mock/server.cjs   # behave like an older phone without /api/ui/prefs
```

Serves the dashboard (also on each menu's direct-link path, `/ai`, `/files`, … but never `/mcp`, which belongs to MCP clients), `/vendor`, `/guides` and `/favicon.svg` from `app/src/main/assets` with the phone's CSP, and mocks every `/api` route
the page calls with fixtures from `fixtures.cjs` (mutable, in-memory; metrics vary). Unknown routes are logged and answered with 404 JSON.

Notable endpoints: settings (`sshPort`, `appsDns` validation), `modules/<id>/update`, cluster pairing, Wake on LAN, IPCam, AI, files, terminal
WebSocket, `GET/PUT/DELETE /api/ui/prefs` (JSON object up to 256 KB; writes need the `X-Homedroid-Request: 1` header and return the saved
object with `updated`), and `GET/POST /api/tokens` plus `DELETE /api/tokens/<id>` (API tokens: managed only with a browser session on this
phone; `hdt_` tokens work as `Authorization: Bearer`, read tokens only for GET and never the terminal). The mock also still takes
`Authorization: Bearer <password>`, deprecated, as the phone does.

Direct Share (`/share/`) uses `/api/direct-share/{enter,devices,connect,depart}` for the guest device list and `{create,join,signal,poll,leave}` for pairing. The mock groups devices by same-origin browser requests and mirrors room and presence expiry. Production also checks the client’s directly connected network. Browsers running the mock exchange files directly over WebRTC.

`visual-check.cjs` is optional browser QA (needs a Playwright module and Chrome). `node --test tests/` covers the server shapes.

Console pages (`extras.cjs`): `/api/db` (files, schema, rows, query with 400/408/409 cases), `/api/docs`, `/api/domains` (+ verify, logs), `/api/ddns`, `/api/firewall` (409 on lock-out), `/api/mcp/*` (settings, token, audit, agent with approvals),
deployment `settings`, `token`, `upload`, `pipeline` and `runs`, and `/api/macropads` plus `/api/desktop/*` (the deck is validated with the dashboard's own helper code). `shots.cjs console-` screenshots every one of these pages at desktop and mobile, dark and light.

Mail and Wi-Fi repeater (`extras.cjs`): `/api/mail` follows the Stalwart module (install it through Modules, answer `/api/mail/setup`, it is "starting" for a few seconds, then ready) with `dns`, `check`, `clients`, `accounts` and `certificate`; `/api/repeater` has the switch, permission and settings. The dashboard's own helper code validates the setup. Mock-only: `POST /api/mail/_mock {phase}` and `POST /api/repeater/_mock {state, ...}` jump to a state (the screenshots use them). `shots.cjs console-mail,console-repeater` screenshots every phase.

`GET /api/diagnostics` (also under `/api/nodes/<id>/`) returns the synthetic plain-text report that Settings → Diagnostics copies or downloads: `text/plain` with a `Content-Disposition` attachment named `homedroid-diagnostics-<timestamp>.txt`, laid out like `DiagnosticsCore.format` (app, device, server, modules, job, then each service's last 60 log lines). It needs a login like every other `/api` route.

`GET /api/modules/mosquitto/connection` returns synthetic broker credentials after installation. Module and overview polling show whether connection details are available and omit the credentials; `postgresql` works the same way (`postgres` on port 5432).

Engram Cloud's status reports `sharedPostgres`: when the `postgresql` module is installed and on, `gentle-engram` supervises no PostgreSQL daemon of its own and its database lives in that module.

Apps whose login is generated into a file (AdGuard Home, qBittorrent, Syncthing) show a masked `notice` plus `hasLoginNotice` in `/api/modules` and `/api/overview`; `GET /api/modules/<id>/notice` returns the real text (`no-store`) for the card's Connection button.

Backups (`backups.cjs`): `GET/POST /api/backups` (settings validated like BackupsCore, volumes, last results, `nextRun`) and `POST /api/backups/run` (a job; a destination under a folder named `full` or `gone` simulates a full or unplugged drive, `/storage/ABCD-1234` one that needs All files access).
