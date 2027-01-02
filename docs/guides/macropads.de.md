# MacroPads und Desktop-Webcam

**Video:** [Die Einrichtung auf der Homedroid-Webseite ansehen](https://homedroid.seltiv.com/guides/desktop/)

MacroPads macht dein Handy zu einem Deck aus eigenen Tasten für deine Computer. Öffne
**Werkzeuge → MacroPads** in Homedroid. Das Deck füllt den Bildschirm, funktioniert im Hoch- oder
Querformat und hält das Display wach, solange es offen ist. Es folgt dem Design, den
dynamischen Farben und der App-Sperre von Homedroid.

## Einen Computer koppeln

1. Starte den Homedroid-Server. Verbinde den Computer mit einer Adresse, die den
   Dashboard-Port des Handys erreichen kann (standardmäßig 8800).
2. Tippe in MacroPads auf das Computersymbol, dann auf **Computer koppeln**.
3. Installiere Homedroid Desktop aus den
   [Homedroid-Releases](https://github.com/sudiptacmd/homedroid/releases).
4. Führe den Befehl aus, der auf dem Handy angezeigt wird, zum Beispiel:

   ```sh
   homedroid-desktop pair http://192.168.1.20:8800 123456
   ```

   Du kannst Handy-Adresse und Code auch auf der lokalen Seite des Begleiters eingeben.
5. Lass den Desktop-Begleiter laufen. Die Verbindungszeile auf dem Handy zeigt jeden
   Computer als online oder offline. Tippe darauf, um Computer zu verwalten.

Codes laufen nach fünf Minuten ab und funktionieren nur einmal. Ein neuer Code ersetzt den alten.
Nach fünf falschen Versuchen von einer Adresse warte, bis das Ein-Minuten-Fenster
abgelaufen ist. Du kannst bis zu acht Computer koppeln. **Entkoppeln** widerruft das Token des Computers,
schließt seine Streams und lässt seine ausstehenden Aktionen fehlschlagen; zum erneuten Verbinden ist ein neuer Code nötig.
Das Handy speichert nur Token-Hashes. Nutze ein vertrauenswürdiges LAN oder Tailscale: Der einfache
HTTP-Port des Dashboards verschlüsselt weder Kopplungscodes noch Bearer-Tokens oder Webcam-Bilder.

## Das Deck nutzen und anpassen

Tippe auf eine Taste, um sie auszuführen. Grünes Feedback bedeutet, dass der Computer den Erfolg bestätigt hat; rotes
Feedback und eine Meldung erklären einen Fehler. Ein getrennter Computer oder eine Aktion ohne
Bestätigung innerhalb von zehn Sekunden schlägt fehl. Ohne Ziel geht eine Aktion an alle
verbundenen Computer und gelingt nur, wenn alle sie bestätigen. Ein Fehler bei einer Rundsendung
kann bedeuten, dass manche Computer die Aktion bereits ausgeführt haben.

Das Startprofil enthält Medientasten, Lautstärke, Mikrofon stummschalten, Screenshot, Sperren,
Browser, Kopieren/Einfügen und Rückgängig/Wiederholen. Tastenkürzel unterscheiden sich je nach Betriebssystem und Anwendung:
Zum Beispiel ist Mikrofon stummschalten zunächst Strg+Umschalt+M und Sperren Meta+L. Passe diese
an deinen Computer an. Auf einem Mac übersetzt Homedroid Desktop PC-Kürzel (Strg+C wird zu
Cmd+C, Meta+L sperrt den Bildschirm), sodass dasselbe Deck unter Windows, Linux und macOS funktioniert. Das Home-Assistant-Webhook-Beispiel ist **deaktiviert**, bis du
seine URL ersetzt und die Taste ausdrücklich aktivierst.

- **Taste lange drücken**, um den Editor zu öffnen. Wähle Beschriftung, eines der eingebauten Linien-
  symbole oder ein Emoji, Tasten-/Textfarben, Aktion und Zielcomputer.
- **Deck bearbeiten** (Reglersymbol) erlaubt, Tasten zum Bearbeiten anzutippen, eine leere Zelle zum Hinzufügen anzutippen oder
  eine Taste zu halten und zu ziehen, um sie zu verschieben. Wird sie auf einer anderen Taste abgelegt, tauschen beide die Plätze.
  Tippe auf das Häkchen, um die Bearbeitung zu beenden.
- Tippe auf einen **Seitenpunkt** oder wische seitlich, um Seiten zu wechseln. Tippe auf den Profilnamen, um
  Profile zu wechseln oder eines zu erstellen.
- Die **Deck-Einstellungen** (Zahnradsymbol) benennen Profile/Seiten um, fügen Seiten hinzu/entfernen sie und ändern
  das Raster von 2×2 bis 6×8 (Zeilen × Spalten). Ein kleineres Raster kann vorhandene
  Tasten nicht verstecken: Verschiebe oder entferne zuerst Tasten außerhalb der vorgeschlagenen Grenzen. Behalte mindestens eine
  Seite. Entferne Navigationslinks auf eine Seite, bevor du sie löschst.
- Das optionale **Status-Design** ändert Beschriftung, Symbol und Farbe nach erfolgreichen
  Betätigungen. Das ist ein lokaler visueller Zustand, keine Messung des Stummschalt- oder
  Wiedergabezustands des Computers. Er wird zurückgesetzt, wenn das Deck geschlossen wird, und beim Drehen beibehalten.

## Aktionen

| Aktion | Editorfelder / Verhalten |
| --- | --- |
| Tastenkürzel | Modifikator-Chips (Strg, Umschalt, Alt, Meta) und ein Tastenfeld; weitere Tasten können kommagetrennt sein |
| Einzelne Taste | Tastenname und Wiederholungszahl (1–100) |
| Text eingeben | Unicode-Text, bis zu 8.192 Zeichen |
| Mediensteuerung | Wiedergabe/Pause, zurück, weiter, Stopp, lauter/leiser oder stumm |
| Öffnen | URL, Datei oder Ordner auf dem Computer |
| App starten | Anwendungspfad und Argumente, eines pro Zeile |
| Befehl ausführen | Befehl und Shell-Option; erfordert **Befehle erlauben** im Desktop-Begleiter |
| Maus | Klick, Rechtsklick, Bewegen mit X/Y oder Scrollen mit einem Betrag |
| Sequenz | Desktop-Aktionen und Verzögerungen vor jedem Schritt hinzufügen/bearbeiten/entfernen/umordnen; bis zu 32 Schritte pro Sequenz, 64 Aktionen insgesamt und drei Verschachtelungsebenen |
| Seite / Profil / Zurück | Im Handy-Deck navigieren; Zurück geht durch den Verlauf der Navigationstasten zurück |
| HTTP | Eine HTTP/HTTPS-Anfrage vom Handy aus mit Methode, URL und optionalem JSON-Body ausführen |

Alle Schritte einer Sequenz laufen auf den ausgewählten Computern. Handy-lokale Aktionen und
Computer-Überschreibungen pro Schritt sind in Sequenzen nicht erlaubt. Die Bestätigungsfrist von zehn Sekunden
gilt für die gesamte Aktion, auch eine Sequenz; halte Verzögerungen kurz. Eine Zeitüberschreitung ist
Feedback, kein Abbruch bereits an den Computer gesendeter Arbeit.

HTTP-Aktionen unterstützen GET, POST, PUT, PATCH, DELETE und HEAD. Bodys werden bei anderen
Methoden als GET und HEAD mit JSON-Content-Type gesendet. Eine 2xx-Antwort gilt als Erfolg.
Anfragen haben Verbindungs-/Lese-Timeouts von vier Sekunden und eine Abbruchfrist von acht Sekunden für die Verbindung.
Höchstens zwei Handy-Anfragen laufen gleichzeitig; überzählige Anfragen
schlagen sofort fehl. Weiterleitungen werden nicht verfolgt. URLs müssen HTTP/HTTPS nutzen und dürfen keine
eingebetteten Zugangsdaten enthalten. Webhook-URLs sind für Home Assistant praktisch;
eigene Authorization-Header sind nicht Teil des Aktionsformats dieser Version.

## Aussehen

Tippe auf das Palettensymbol in der Deck-Kopfzeile (oder nutze den Abschnitt **Look** des Dashboards), um das Deck
neu zu gestalten. Der Geltungsbereich kann das ganze Deck, ein Profil oder eine Seite sein; der speziellere
Bereich überschreibt einzelne Einstellungen des allgemeineren Bereichs. Änderungen werden hinter dem Sheet live in der Vorschau gezeigt
und gelten, wenn du **Look speichern** antippst.

- **Themes**: Studio, Neon, Minimal, Paper, OLED, Sunset und Ocean gelten mit einem Tipp;
  wer danach eine Option anpasst, macht den Look benutzerdefiniert.
- **Hintergrund**: der App-Standard, eine einfarbige Fläche, ein Farbverlauf (2–3 Stopps, Winkel in Schritten
  von 45 Grad), OLED-Schwarz oder ein eigenes Bild mit Unschärfe (0–25) und Abdunkelung (0–90 Prozent).
  Bilder werden aus der Galerie gewählt, passend skaliert und auf dem Handy gespeichert.
- **Schrift**: Familie (System, Sans, Serif, Monospace, abgerundet, schmal oder eine importierte
  `.ttf`/`.otf`-Datei bis 1 MB), Stärke, Größe (50–200 Prozent), Beschriftungsposition
  (unter dem Symbol, daneben oder ausgeblendet), Textfarbe und Großbuchstaben.
- **Tasten**: Eckenradius, Abstand, Rahmen und seine Farbe, Leuchten, Schatten, Verlauf an oder aus
  und eine Tastenfarbe, die die eigene Farbe jeder Taste ersetzt. Pro Taste lassen sich Beschriftungsgröße
  und Inhaltsausrichtung einstellen.
- **Symbole**: Größe und Tönung, 88 eingebaute Liniensymbole mit durchsuchbarer Auswahl, ein Emoji
  oder ein Bild aus der Galerie (quadratisch zugeschnitten, nie getönt).

Der Kopfzeilentext folgt der Helligkeit des Hintergrunds, damit er lesbar bleibt.

### Look in macropads.json

Alle Felder sind optional; fehlt eines, gilt der angegebene Standard. Dasselbe `look`-Objekt kann
am Deck (oberste Ebene), an einem Profil und an einer Seite stehen.

```json
{"version": 2, "look": {
  "theme": "neon",
  "bg":   {"type": "color|gradient|image|oled", "color": "#101418", "colors": ["#1B2230", "#0E121A"],
           "angle": 135, "image": "a-0123456789abcdef", "blur": 0, "dim": 0},
  "font": {"family": "system|sans|serif|mono|rounded|condensed|custom", "custom": "a-...", "weight": 500,
           "scale": 100, "position": "below|inside|none", "color": "#FFFFFF", "upper": false},
  "key":  {"radius": 20, "gap": 6, "border": 1, "borderColor": "#FFFFFF", "glow": 0, "shadow": 0,
           "gradient": true, "color": "#263142"},
  "icon": {"size": 30, "tint": "#00F0FF"}}}
```

Tasten erhalten `image` (Asset-ID eines eigenen Symbols), `textSize` (6–40 sp) und `align`
(`center|start|end`). Bild- und Schriftdateien werden nicht in `macropads.json` gespeichert; sie werden
über die Asset-ID referenziert und in den privaten Dateien der App gehalten (höchstens 40 Dateien mit je 1 MB;
Dateien, die kein Deck referenziert, werden nach zehn Minuten entfernt). Die API:

- `GET /api/macropads/themes` liefert `[{id, name, look}]`.
- `GET /api/macropads/assets` listet `{id, kind, bytes, name}`.
- `POST /api/macropads/assets?kind=image|font&name=...` speichert den rohen Request-Body
  (JPEG, PNG oder WebP; TTF oder OTF; höchstens 1 MB) und liefert die Asset-Beschreibung.
- `GET /api/macropads/assets/<id>` liefert die Datei; `DELETE` entfernt sie, sofern das Deck sie nicht nutzt.

**JSON kopieren** und **JSON teilen** betten die genutzten Bilder und Schriften als Base64 unter einem obersten
Objekt `assets` ein, wenn sie zusammen 1,5 MB oder weniger ausmachen; sonst werden sie weggelassen (die App sagt es dir),
und der Look funktioniert nur auf diesem Handy. **JSON importieren** speichert zuerst die eingebetteten Assets.

## Import und Export

Nutze in den **Deck-Einstellungen** **JSON kopieren**, um in die Zwischenablage zu sichern, oder **JSON teilen**,
um den JSON-Text über Androids Teilen-Menü zu senden. **JSON importieren** öffnet ein Textfeld,
das aus der Zwischenablage vorbefüllt ist. Prüfe es und tippe auf Importieren, um alle Profile zu ersetzen.
Ungültige Importe lassen das gespeicherte Deck unangetastet. Exporte können Befehlstexte und
private Webhook-URLs enthalten; teile sie nur mit den vorgesehenen Empfängern.

Das Dokument nutzt Schemaversion 2 (Decks der Version 1 werden beim Lesen migriert; sie haben keinen Look) und wird atomar in
`files/macropads.json` gespeichert. IDs sind global eindeutig, mit höchstens 16 Profilen und 16 Seiten
pro Profil. Jede Taste belegt eine Rasterzelle. Das Dokument ist auf 512K
Zeichen begrenzt. Beschriftungen und Namen sind auf 80 Zeichen begrenzt; Farben nutzen `#RRGGBB`.
Das boolesche `disabled` ist eine handyseitige Erweiterung für nicht konfigurierte Beispiele.
Die vollständige JSON-Form und das Desktop-Aktionsschema stehen in `docs/desktop-protocol.md`.

## Das Handy als Webcam nutzen

1. Tippe im Computerbereich von MacroPads auf **Desktop-Webcam aktivieren** und erteile die Kamera-
   berechtigung. Android verlangt, den Kamerazugriff im Vordergrund vom Handy aus zu aktivieren.
2. Wähle im Desktop-Begleiter die Handykamera, Auflösung, Bildrate und JPEG-
   Qualität. Das Handy wählt einen nahegelegenen unterstützten Größen-/Bildratenbereich.
3. Lass den Begleiter verbunden. Eine laufende Benachrichtigung zeigt, dass der Webcam-
   Zugriff aktiviert ist. Das Schließen des Streams gibt die Kamera frei; der Zugriff bleibt für die erneute Verbindung
   bereit, bis du **Desktop-Webcam deaktivieren** wählst oder in der Benachrichtigung auf **Webcam stoppen**
   tippst.

Es gibt einen Webcam-Stream pro Handy. Beende die IPCam-Live-Ansicht, Überwachung, Aufnahme oder
ihre Taschenlampe, bevor du ihn startest. IPCam und Desktop-Webcam reservieren die Kamera exklusiv;
bei einem Konflikt kommt 409 mit einer Erklärung. Langsame Clients erhalten das neueste Bild,
keinen Rückstau. Stream-Trennungen geben Aufnahmeressourcen frei, sobald sie erkannt werden; hängende
Socket-Schreibvorgänge werden nach 30 Sekunden geschlossen. Das Kamera-Panel des Desktop-Begleiters
(und `homedroid-desktop webcam --zoom 1.5 --torch --ev 1 --wb daylight --rotate 90`) bietet
nur, was die gewählte Handykamera als unterstützt meldet: Quelle, Auflösung und Bildrate, Zoom, Taschenlampe, Fokus (kontinuierlich, automatisch, manueller Abstand, Tippen zum Fokussieren), Belichtungs-
korrektur, AE/AWB-Sperre, Weißabgleich, manuelle ISO und Verschlusszeit, Stabilisierung,
Anti-Banding und Spiegeln/Kippen/Drehen, was auf dem Handy vor der JPEG-
Kodierung angewendet wird. Nicht unterstützte Anfragen werden mit einer klaren Fehlermeldung abgelehnt. Die Steuerfelder und die Form der Fähigkeiten
stehen in `docs/desktop-protocol.md`.

## Dashboard-Integration

Die Dashboard-Seiten nutzen die bestehende Sitzungsauthentifizierung:

- `POST /api/desktop/pair` liefert `{code, expires}` (Epoch-Millisekunden).
- `GET /api/desktop/computers` liefert ein Array aus `{id, name, os, online, lastSeen}`.
- `DELETE /api/desktop/computers/<id>` entkoppelt sofort.
- `GET /api/macropads` liefert das Deck plus `computers`.
- `PUT /api/macropads` validiert und ersetzt das ganze Deck atomar; das zusätzliche
  Feld `computers` aus GET wird beim Speichern ignoriert.
- `POST /api/macropads/press` nimmt `{profile, page, button}` und wartet auf das Ergebnis.
  Es liefert bei Erfolg `{ok:true}` oder einen Fehler. Navigationstasten liefern außerdem
  `navigation` mit der lokalen Aktion, die das Dashboard auf seine eigene Ansicht anwendet.

Der native Einstiegspunkt ist `MacroPadActivity.open(context)`. Die Werkzeug-Kachel der MainActivity, die
Manifest-Registrierung und das Dashboard-Routing sind bereits verbunden. Ein eigener
Einstellungs-Hook ist nicht nötig; Koppeln, Entkoppeln und Aktivieren/Deaktivieren der Webcam sind im Deck
enthalten. Desktop-Clients nutzen `/desktop/v1/pair`, `/hello`, `/events`, `/ack`, `/webcam`
und `/webcam/control`, authentifiziert mit ihrem Desktop-Bearer-Token, außer bei der Kopplung.
