# Berechtigungen

Hier findest du jede Berechtigung, die Homedroid in `app/src/main/AndroidManifest.xml` deklariert, sowie Informationen dazu, warum sie benötigt wird, welche
Funktion sie nutzt, wann Android danach fragt und wie du vermeiden kannst, sie zu erteilen. Homedroid hat keine
Analyse und keine Telemetrie. Nichts unten sendet Daten an die Autoren von Homedroid; wo Daten das
Handy verlassen, gehen sie dorthin, wohin du sie konfiguriert hast (dein eigenes Netzwerk, deine eigene Domain, dein eigenes Tailscale).

Bevor Homedroid Android um eine sensible Berechtigung oder einen Sonderzugriff bittet, zeigt es zuerst eine eigene
Erklärung (wofür sie dient, dass nichts das Handy verlässt außer dorthin, wohin du es konfiguriert hast, und
dass du sie ausschalten kannst). Tippe auf **Weiter**, um zu Androids Anfrage zu gehen, oder auf **Nicht jetzt**, um abzubrechen.
Die Erklärungen stehen in den `disclosure_*`-Strings (`DisclosureCore.kt`, `MobileUi.disclose`). Sie werden
nur angezeigt, solange die Berechtigung noch nicht erteilt ist.

Berechtigungen, die bei der Installation automatisch erteilt werden, erfordern keine Abfrage.

## Sensible Berechtigungen (mit Abfrage, zuerst mit Erklärung)

| Berechtigung | Warum | Funktion | Wann angefragt | Wie du sie vermeidest |
| --- | --- | --- | --- | --- |
| `CAMERA` | Video aufnehmen. | IP-Kamera (Kamera-Schalter auf dem Startbildschirm), Desktop-Webcam (MacroPad-Bildschirm). | Beim ersten Scharfschalten der IP-Kamera oder Aktivieren der Desktop-Webcam. | Nutze diese Funktionen nicht. Alles andere funktioniert ohne sie. |
| `RECORD_AUDIO` | Ton für den IP-Kamera-Stream und Bewegungsclips aufnehmen. | IP-Kamera. | Zusammen mit `CAMERA` beim Scharfschalten der IP-Kamera. | Nutze die IP-Kamera nicht. Lehne sie ab, und die Kamerafunktion bleibt aus. |
| `FOREGROUND_SERVICE_CAMERA`, `FOREGROUND_SERVICE_MICROPHONE` | Android 14+ verlangt diese Typen für einen Dienst, der Kamera oder Mikrofon im Hintergrund nutzt. | IP-Kamera- und Desktop-Webcam-Dienste. | Wird bei der Installation automatisch erteilt; keine Abfrage. Wird erst nach Erteilen von `CAMERA` / `RECORD_AUDIO` genutzt. | Nicht nötig, außer du nutzt diese Funktionen. |
| `NEARBY_WIFI_DEVICES` (Android 13+), `ACCESS_FINE_LOCATION` und `ACCESS_COARSE_LOCATION` (nur Android 12 und älter, `maxSdkVersion=32`) | Das Erstellen einer Wi-Fi-Direct-Gruppe ist von Android hinter diesen Berechtigungen versperrt. `NEARBY_WIFI_DEVICES` ist als `neverForLocation` deklariert: Homedroid leitet deinen Standort nicht ab. | WLAN-Repeater (Einstellungen). | Beim ersten Einschalten des Repeaters. | Lass den Repeater aus. |
| `MANAGE_EXTERNAL_STORAGE` (Android 11+), `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE` (beide `maxSdkVersion=29`: Android 11 und neuer nutzen nur Zugriff auf alle Dateien) | Moduldaten und Medienbibliotheken auf einem USB-Laufwerk, einer SD-Karte oder einem freigegebenen Ordner halten. | Den Speicher eines Moduls auf ein anderes Volume verschieben; Einstellungen, Speicher. | Wenn du ein Volume wählst, das sie braucht, oder Einstellungen, Speicher öffnest. | Behalte alles im eigenen Speicher der App; der Standardort des Moduls braucht keinen Zugriff. |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Verhindert, dass Android den Server schlafen legt, während der Bildschirm aus ist. | Immer laufender Server. | Wenn du auf dem Startbildschirm oder in Einstellungen, Hintergrund die Akkusparer-Warnung antippst. | Lass die Akkuoptimierung an; Server können dann pausieren, wenn das Handy schläft. |
| `USE_FULL_SCREEN_INTENT` | Der Dock-Modus öffnet sich über dem Sperrbildschirm, wenn das Handy eingesteckt wird. | Dock-Modus, „Beim Laden öffnen“. | Android 14+ verlangt eventuell, dass du es in den Einstellungen erlaubst; Homedroid fragt, wenn du „Beim Laden öffnen“ aktivierst. | Aktiviere „Beim Laden öffnen“ nicht oder nutze stattdessen die Bildschirmschoner-Option. |
| `REQUEST_INSTALL_PACKAGES` | Ein Homedroid-Update installieren, das du im Dashboard startest (oder hochlädst). Standardmäßig zeigt Android seine eigene Installationsabfrage (siehe `UPDATE_PACKAGES_WITHOUT_USER_ACTION` unten für die optionale Ausnahme). | Einstellungen, Updates im Web-Dashboard. | Solange Android „Unbekannte Apps installieren“ für Homedroid nicht erlaubt hat, zeigt Einstellungen, Updates im Dashboard eine Erklärung (sie wird nur für Homedroids eigene Updates genutzt, gegen `SHA256SUMS` geprüft und mit demselben Schlüssel signiert) und eine Schaltfläche **Auf dem Handy anzeigen**. Das Handy zeigt dann Homedroids Erklärung (`disclosure_install_updates_*`), bevor es Androids Seite „Unbekannte Apps installieren“ öffnet; ist die App nicht auf dem Bildschirm, trägt eine Benachrichtigung sie. | Aktualisiere, indem du das APK selbst installierst oder über deinen eigenen Store. Erteile Homedroid nie „Unbekannte Apps installieren“, dann bleibt das In-App-Update nicht verfügbar. |

## Weitere Berechtigungen

| Berechtigung | Warum | Funktion | Hinweise |
| --- | --- | --- | --- |
| `INTERNET` | Server, Dashboard, Downloads von Modulen, die Update-Prüfung bei GitHub. | Alles. | Keine Telemetrie. Update-Prüfungen senden keine Geräte- oder Nutzerkennungen. |
| `UPDATE_PACKAGES_WITHOUT_USER_ACTION` (Android 12+) | Lässt Android ein Homedroid-Update ohne Bestätigungsabfrage installieren. | Einstellungen, Updates, „App-Updates ohne Nachfrage installieren“ (und das optionale tägliche automatische Update). | Wird bei der Installation automatisch erteilt und nicht abgefragt. Sie bewirkt nichts, solange du diese Einstellung nicht einschaltest (standardmäßig aus); Homedroid setzt dann nur bei eigenen Updates `setRequireUserAction(USER_ACTION_NOT_REQUIRED)`. Android wendet sie nur an, wenn Homedroid die zu ersetzende Version installiert hat (Installer of Record) und das Update vom selben Signierer stammt; sonst fragt es weiterhin, und das Dashboard sagt „Update am Handy bestätigen“. Homedroid installiert nie ein Downgrade, ein mit anderem Schlüssel signiertes APK oder eines, das die `SHA256SUMS` des Releases nicht besteht, und das tägliche automatische Update lehnt auch ein Release ohne `SHA256SUMS` ab. | Lass „App-Updates ohne Nachfrage installieren“ aus (Standard) oder installiere das APK selbst. |
| `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE` | Die Adressen des Handys anzeigen, auf Netzwerkänderungen reagieren, den WLAN-Repeater betreiben. | Dashboard, WLAN-Repeater, Cluster. | Wird bei der Installation automatisch erteilt. |
| `CHANGE_WIFI_MULTICAST_STATE` | mDNS-Erkennung anderer Homedroid-Handys und Direct Share. | Cluster, Direct Share. | Wird bei der Installation automatisch erteilt. |
| `WAKE_LOCK` | Die CPU anlassen, solange Server laufen. | Immer laufender Server. | Wird bei der Installation automatisch erteilt. |
| `USE_BIOMETRIC`, `USE_FINGERPRINT` (Android 9 und älter) | Optionale Entsperrung per Fingerabdruck oder Gesicht für die App-Sperre. | App-Sperre. | Wird nur genutzt, wenn du die Sperre einschaltest. |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` | Den Server als Vordergrunddienst mit Benachrichtigung betreiben. | Immer laufender Server. | Wird bei der Installation automatisch erteilt. |
| `RECEIVE_BOOT_COMPLETED` | Den Server nach dem Booten des Handys starten. | „Beim Start starten“. | Wird bei der Installation automatisch erteilt; sie startet den Server nur, wenn du es aktiviert gelassen hast, und startet nichts anderes. Der Receiver ist nicht exportiert und ignoriert jede Aktion außer Boot abgeschlossen und dem Ersetzen des eigenen Pakets. |
| `POST_NOTIFICATIONS` | Die Statusbenachrichtigung und Warnungen des Servers anzeigen. | Immer laufender Server. | Wird ab Android 13+ abgefragt. Kein Erklärungsbildschirm: Sie zeigt nur Homedroids eigenen Status. |
| `TRANSMIT_IR` | Infrarotcodes über den IR-Blaster des Handys senden. | Modul IR-Blaster. | Wird bei der Installation automatisch erteilt; hat auf Handys ohne IR-Blaster keine Wirkung. |

## Audit-Notizen (2.0)

Jede deklarierte Berechtigung wurde gegen den Code geprüft. Jede wird weiterhin genutzt; keine wurde entfernt, und die
Berechtigungen, die der Projektinhaber behalten wollte (Kamera, Mikrofon, IR, Vollbild-Intent, Boot, Akku-
Ausnahme, Pakete installieren, Zugriff auf alle Dateien), sind unverändert. Was sich geändert hat:

- `READ_EXTERNAL_STORAGE` hat jetzt `maxSdkVersion="29"`. `Storage.kt` fragt sie nur unterhalb von Android 11 an
  (zusammen mit `WRITE_EXTERNAL_STORAGE`); ab Android 11 nutzt die App `MANAGE_EXTERNAL_STORAGE`.
- `BootReceiver` ist `exported="false"`. Boot- und Paket-ersetzt-Broadcasts kommen vom System, das
  an einen nicht exportierten Receiver zustellen kann, und der Receiver prüft die Aktion zusätzlich.
- Verbleibende exportierte Komponenten und warum: `MainActivity` (Launcher), der `DockSettings`-Alias (das
  Zahnrad der Bildschirmschoner-Einstellungen, vom System gestartet), `DockDream` (geschützt durch `BIND_DREAM_SERVICE`) und
  die beiden App-Widget-Provider (vom Launcher aufgerufen; sie behandeln nur die App-Widget-Aktionen).
  Alles andere (weitere Activities, Services, `UpdateReceiver`, `ClusterReceiver`) ist `exported="false"`.
- Backups: `allowBackup="false"`, und `data_extraction_rules.xml` schließt jede Domain (Dateien, Datenbanken,
  Shared Preferences, extern) von Cloud-Backup und Geräteübertragung aus, sodass Schlüssel, Tokens und `SecretStore`-
  Inhalte nie von Android vom Handy kopiert werden.

## Was Homedroid nicht anfragt

Homedroid fragt nicht nach Kontakten, SMS, Anrufliste, Bedienungshilfen, Geräteadministrator, Nutzungszugriff,
Überlagerung („über anderen Apps einblenden“), VPN oder `QUERY_ALL_PACKAGES`. Die geplanten optionalen Root-Funktionen rufen nur
ein `su` auf, das du bereits installiert hast; Homedroid liefert nie `su` oder einen Exploit mit
(siehe [Google Play Protect](guides/play-protect.de.md)).

## Eine Berechtigung später widerrufen

Einstellungen, Handy & Berechtigungen, Berechtigungen öffnet Androids App-Berechtigungsbildschirm für Homedroid.
Akkuzugriff und Speicherzugriff haben dort eigene Zeilen. Jede Funktion in der Tabelle fällt auf
„aus“ zurück, wenn ihre Berechtigung fehlt; nichts anderes hört auf zu funktionieren.
