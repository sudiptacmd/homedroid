# Deployen aus der CI

**Video:** [Die Einrichtung auf der Homedroid-Webseite ansehen](https://homedroid.seltiv.com/guides/deploy/)

Jedes Deployment hat sein eigenes Deploy-Token und sein eigenes GitHub-Webhook-Secret. Sie werden einmal angezeigt, wenn
das Deployment erstellt wird oder wenn du neue erzeugst (`POST /api/deploys/<id>/token`); das
Handy speichert nur einen Hash des Tokens. Damit kann die CI ohne das Dashboard-Passwort deployen:

| Endpunkt | Authentifizierung | Aktion |
|----------|------|------|
| `POST /hooks/deploy/<id>` | `Authorization: Bearer <token>` | Startet ein erneutes Deployment: Bei einem Git-Deployment wird der Branch abgerufen, bei einem Upload-Deployment das zuletzt hochgeladene Archiv erneut entpackt |
| `POST /hooks/deploy/<id>/artifact` | `Authorization: Bearer <token>` | Lädt ein `.zip`, `.tar.gz` oder `.tar` (bis 512 MB) als Body hoch und deployt es (nur hochgeladene Deployments) |
| `POST /hooks/github/<id>` | `X-Hub-Signature-256` | GitHub-Push-Webhook: deployt Pushes auf den Branch des Deployments, ignoriert andere Branches und Tags |

Hänge `?wait=1` an die ersten beiden an, um die Antwort erst zu erhalten, wenn der Build, die Pipeline und (bei einem
replizierten Deployment) der Rollout auf die anderen Handys fertig sind: `200 {"ok":true,"commit":"…"}`
oder `500 {"ok":false,"error":"…"}`, damit der CI-Job fehlschlägt. Ohne den Parameter lautet die Antwort sofort
`{"ok":true,"queued":true}`.

Falsche oder fehlende Tokens bekommen `401`. Nach 5 Fehlversuchen von einer Adresse oder 50 insgesamt antworten die Hooks
15 Minuten lang mit `429` (der Dashboard-Login ist davon nicht betroffen).

Das Handy muss vom CI-Runner erreichbar sein: über das Cloudflare-Tunnel-Modul mit einem öffentlichen Hostnamen für den Dashboard-Port (8800)
oder über Tailscale (zum Beispiel der Schritt
`tailscale/github-action`) für eine private Adresse.

## GitHub Actions: aus Git neu deployen

Speichere das Token als Secret `HOMEDROID_TOKEN` und die Adresse des Handys (etwa
`https://deploy.example.com`) als `HOMEDROID_URL`.

```yaml
name: Deploy
on:
  push:
    branches: [main]
jobs:
  deploy:
    runs-on: ubuntu-latest
    steps:
      - name: Deploy to the phone
        run: |
          curl --fail-with-body -sS -X POST \
            -H "Authorization: Bearer ${{ secrets.HOMEDROID_TOKEN }}" \
            "${{ secrets.HOMEDROID_URL }}/hooks/deploy/my-app?wait=1"
```

## GitHub Actions: in der CI bauen, das Ergebnis hochladen

Für ein Deployment, das mit `"source": "upload"` erstellt wurde. Das Handy installiert dann nur Abhängigkeiten
und startet es; setze `"runtime": "static"`, um eine gebaute Seite mit Caddy auszuliefern.

```yaml
name: Build and deploy
on:
  push:
    branches: [main]
jobs:
  deploy:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-node@v4
        with:
          node-version: 22
      - run: npm ci && npm run build
      - run: tar -czf site.tar.gz -C dist .
      - name: Upload to the phone
        run: |
          curl --fail-with-body -sS -X POST \
            -H "Authorization: Bearer ${{ secrets.HOMEDROID_TOKEN }}" \
            -H "Content-Type: application/octet-stream" \
            --data-binary @site.tar.gz \
            "${{ secrets.HOMEDROID_URL }}/hooks/deploy/my-app/artifact?wait=1"
```

Sende das Archiv mit einer Längenangabe (`--data-binary @file`); Chunked-Uploads werden nicht akzeptiert. Ein
Archiv mit einem einzigen obersten Ordner (wie `repo-main/` bei GitHub) wird von innen heraus entpackt.
Es werden nur Dateien und Ordner entpackt: Symbolische Links werden übersprungen, und Pfade, die das Projekt verlassen, lassen den
Upload fehlschlagen. Ausführbar-Bits bleiben in tar-Dateien erhalten, in zip-Dateien nicht.

## GitLab CI und CircleCI

Dieselbe Anfrage funktioniert überall, wo `curl` läuft:

```yaml
# .gitlab-ci.yml
deploy:
  stage: deploy
  script:
    - 'curl --fail-with-body -sS -X POST -H "Authorization: Bearer $HOMEDROID_TOKEN" "$HOMEDROID_URL/hooks/deploy/my-app?wait=1"'
  rules:
    - if: $CI_COMMIT_BRANCH == "main"
```

```yaml
# .circleci/config.yml
version: 2.1
jobs:
  deploy:
    docker:
      - image: cimg/base:current
    steps:
      - run: curl --fail-with-body -sS -X POST -H "Authorization: Bearer $HOMEDROID_TOKEN" "$HOMEDROID_URL/hooks/deploy/my-app?wait=1"
workflows:
  deploy:
    jobs:
      - deploy:
          filters:
            branches:
              only: main
```

## GitHub-Webhook (ganz ohne CI)

Im Repository: Settings → Webhooks → Add webhook.

- Payload URL: `https://<phone address>/hooks/github/my-app`
- Content type: `application/json` (formularcodierte Payloads werden abgelehnt)
- Secret: das Webhook-Secret des Deployments
- Events: nur das Push-Event

Der Ping, den GitHub beim Speichern sendet, wird mit `{"ok":true,"pong":true}` beantwortet.

## Pipelines

Eine `.homedroid/pipeline.json` im Projekt (oder `pipeline` in den Einstellungen des Deployments, das
Vorrang hat) listet Schritte auf, die nach Installation und Build ausgeführt werden, bevor die neue Version
startet. Ein fehlschlagender Schritt stoppt das Deployment, und die vorherige Version läuft weiter.

```json
{
  "steps": [
    {"name": "Unit tests", "run": "npm test"},
    {"name": "Migrate", "run": "node scripts/migrate.js"}
  ]
}
```

Die Schritte laufen in `/srv/<id>` innerhalb von Alpine mit der Umgebung des Deployments. Die letzten 20 Läufe
mit Status, Zeit und Ausgabe jedes Schritts werden gespeichert und von `GET /api/deploys/<id>/runs` aufgelistet.
