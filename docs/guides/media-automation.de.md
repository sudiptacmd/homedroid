# Medienautomatisierung: Prowlarr, Radarr, Sonarr und Seerr

**Video:** [Die Einrichtung auf der Homedroid-Webseite ansehen](https://homedroid.seltiv.com/guides/media-automation/)

Homedroid betreibt bereits Jellyfin und qBittorrent. Mit den zusätzlichen Apps kümmert sich das Handy
um deine Film- und Serienbibliothek:

1. Du wünschst dir einen Film oder eine Serie in **Seerr** (früher Jellyseerr).
2. **Radarr** (Filme) oder **Sonarr** (Serien) durchsucht die Seiten, die **Prowlarr** kennt, und wählt
   die am besten zu deinen Qualitätseinstellungen passende Veröffentlichung.
3. **qBittorrent** lädt sie herunter.
4. Radarr oder Sonarr benennt sie um und legt sie in `Movies` oder `Shows` ab. **Jellyfin** zeigt sie anschließend an.

Sonarr sucht weiterhin nach neuen Folgen der Serien, denen du folgst, und Radarr nach Filmen, die zum Zeitpunkt deiner
Anfrage noch nicht erschienen waren.

## Installieren

Öffne in der Handy-App oder im Dashboard **Apps** und installiere in beliebiger Reihenfolge:

| App | Was sie tut | Port |
| --- | --- | --- |
| Jellyfin | Gibt Inhalte aus der Bibliothek wieder | 8096 |
| qBittorrent | Lädt herunter | 8081 |
| Prowlarr | Deine Indexer (Torrent-Seiten) an einem Ort | 9696 |
| Radarr | Filme | 7878 |
| Sonarr | Serien | 8989 |
| Jellyseerr (Seerr) | Such- und Anfrageseite für dich und deine Familie | 5055 |

Du brauchst nicht alle. Radarr oder Sonarr mit qBittorrent reicht, um Downloads zu automatisieren;
Prowlarr erspart dir, jeden Indexer doppelt hinzuzufügen; Seerr bietet eine komfortable Oberfläche.

Sonarr und Seerr brauchen ein 64-Bit-Handy (ARM64). Prowlarr und Radarr laufen auch auf 32-Bit-ARM.

Homedroid installiert **Sonarr 5**, das sich noch in der Testphase befindet. Sonarr 4 läuft unter Android nicht: Es basiert auf .NET 6, das innerhalb der Android-App-Sandbox nicht gestartet werden kann. Sonarr 5 verwendet eine neuere .NET-Version und bietet für alle hier beschriebenen Funktionen denselben Funktionsumfang. Homedroid wechselt auf das
stabile Sonarr 5, sobald es erscheint; deine Serien und Einstellungen bleiben erhalten.
Prowlarr, Radarr und Sonarr brauchen im Betrieb jeweils etwa 150 bis 250 MB Arbeitsspeicher, Seerr
etwa 200 MB; mit einem Handy mit mindestens 4 GB RAM kommt das gesamte Paket gut zurecht.

## Was Homedroid automatisch miteinander verbindet

Wenn die Apps starten, verbindet Homedroid sie und prüft alle paar Minuten, ob du inzwischen weitere Apps
installiert hast. Jede Verbindung wird nur einmal hergestellt: Was du danach in den Apps
änderst, bleibt erhalten, und eine gelöschte Verbindung bleibt gelöscht, bis du sie selbst
wieder hinzufügst.

- **Radarr** bekommt qBittorrent als Download-Client (Kategorie `radarr`) und `/media/Movies`
  als Stammordner.
- **Sonarr** bekommt qBittorrent (Kategorie `tv-sonarr`) und `/media/Shows`.
- **Prowlarr** bekommt Radarr und Sonarr als Apps (vollständige Synchronisierung, sodass jeder Indexer, den du in Prowlarr hinzufügst,
  in beiden erscheint) und qBittorrent für Downloads, die du in Prowlarr selbst auslöst.
- **aria2**, der schlankere Torrent-Client, wird auf dieselbe Weise zu Radarr, Sonarr und Prowlarr hinzugefügt,
  wenn er installiert ist, anstelle von qBittorrent oder zusätzlich dazu. Er hat keine Kategorien, daher landet alles, was er
  lädt, in `/media/Downloads`, wo Radarr und Sonarr es abholen.
- **Prowlarr** bekommt außerdem **FlareSolverr** als Indexer-Proxy, falls du es installiert hast (siehe
  unten).
- **Jellyfin** erhält für diese Ordner jeweils eine Bibliothek: **Movies** und **Shows**. Jellyfin liest sie beim
  nächsten Start ein; ein solcher Start erfolgt, wenn eine App installiert wird.
- **Seerr** bekommt Radarr und Sonarr mit dem Profil `HD-1080p`, sobald du den
  Einrichtungsassistenten abgeschlossen hast (siehe unten).

Alles liegt im gemeinsamen Ordner **Media**. Wenn du die Medienbibliothek auf eine microSD-
Karte oder ein USB-Laufwerk verschoben hast, landen Downloads und Bibliothek ebenfalls dort.

## Erste Schritte

1. **Logins anlegen.** Prowlarr, Radarr und Sonarr fragen beim ersten Öffnen nach Benutzername und Passwort.
   Lege sie sofort fest, bevor es jemand anderes in deinem Netzwerk tut.
2. **Indexer in Prowlarr hinzufügen.** Indexers → Add Indexer. Öffentliche Tracker funktionieren ohne
   Konto. Nach dem Speichern erscheinen sie innerhalb einer Minute in Radarr und Sonarr
   (Settings → Indexers).
3. **Seerr einrichten.** Öffne es und wähle **Jellyfin**. Melde dich mit deinem Jellyfin-Konto an und
   gib `127.0.0.1` als Adresse und `8096` als Port ein. Wähle die zu synchronisierenden Bibliotheken und
   schließe den Assistenten ab; den Schritt für Radarr und Sonarr kannst du überspringen, Homedroid fügt sie
   wenige Sekunden nach dem Ende des Assistenten für dich hinzu.
4. **Etwas wünschen.** Suche in Seerr und drücke Request. Beobachte, wie es in der Warteschlange von Radarr oder
   Sonarr, in qBittorrent und dann in Jellyfin erscheint.

## Cloudflare-Solver: Indexer hinter einer Cloudflare-Prüfung

Manche Indexer liegen hinter einer Cloudflare-Seite „Browser wird überprüft“, und Prowlarr meldet sie
als blockiert. Prowlarr kann solche Anfragen an einen FlareSolverr-ähnlichen Dienst übergeben. Homedroid bringt einen eigenen mit: das Modul **Cloudflare-Solver** (Module, einschalten). Es öffnet die Seite in der WebView des Handys, wartet, bis die Prüfung erfolgreich abgeschlossen ist, und gibt Prowlarr die Cookies und den User-Agent,
die es benötigt. Es wird nichts heruntergeladen, und in Alpine läuft kein zweiter Browser.

1. Schalte **Cloudflare-Solver** in den Modulen ein.
2. Innerhalb weniger Minuten bekommt Prowlarr einen **FlareSolverr**-Proxy (Host `http://127.0.0.1:8191/`)
   und einen Tag namens `flaresolverr` (Settings → Indexers).
3. Homedroid weist jedem Indexer in Prowlarr diesen Tag einmalig zu, denn Prowlarr schickt einen
   Indexer nur dann über einen Proxy, wenn beide denselben Tag haben. Du musst nichts taggen. Ein
   Indexer, den du später hinzufügst, bekommt den Tag nach etwa 15 Sekunden, du kannst also das Tags-Feld des
   Formulars „Add Indexer“ leer lassen.
   Der Proxy wird nur genutzt, wenn eine Seite tatsächlich mit einer Cloudflare-Prüfung antwortet, Indexer
   ohne Cloudflare-Prüfung verhalten sich weiterhin wie bisher, und der Tag hindert einen Indexer nicht daran, mit Radarr
   und Sonarr zu synchronisieren (die Apps, die Homedroid einrichtet, haben keine Tags).

Wenn ein Indexer den Solver nie nutzen soll, entferne seinen Tag `flaresolverr`: Homedroid
merkt sich, dass es diesen Indexer getaggt hat, und setzt den Tag nicht wieder.

> [!IMPORTANT]
> **Einen neuen Indexer hinter einer Cloudflare-Prüfung hinzufügen?** Prowlarr testet ihn beim Hinzufügen,
> bevor Homedroid ihn taggen kann (der Indexer existiert noch nicht), daher wird das erste **Save** mit
> „blocked by CloudFlare Protection“ abgelehnt. Entweder:
> 1. Klicke ein zweites Mal auf **Save**, ohne etwas zu ändern: Prowlarr speichert ihn dann trotzdem. Warte etwa
>    15 Sekunden, bis der Tag zugewiesen wurde, und klicke beim Indexer auf **Test**; oder
> 2. gib vor dem ersten Speichern `flaresolverr` in das Feld **Tags** des Formulars ein, dann besteht der erste Test.

Der Dienst lauscht nur auf diesem Handy (Loopback-Adresse) und akzeptiert ausschließlich öffentliche Webadressen, sodass
nichts in deinem Netzwerk ihn nutzen kann. Er kontaktiert eine Seite nur, wenn Prowlarr ihn darum bittet, und der
Button **Logs** auf der Karte des Moduls zeigt jede Anfrage und ob die Prüfung erfolgreich war. Er funktioniert bei Cloudflare-Prüfungen, die sich automatisch bestehen lassen.
Prüfungen, bei denen ein Mensch eingreifen muss, sowie Seiten, die Anfragen vollständig blockieren, schlagen weiterhin fehl – wie
bei FlareSolverr. Cloudflare ändert diese Prüfungen häufig. Benötigt wird die WebView des Handys (Android System WebView oder Chrome), die auf jedem aktuellen Handy vorhanden ist.
Es wird jeweils nur eine Prüfung gleichzeitig ausgeführt.

## Gut zu wissen

- **Speicherplatz.** qBittorrent stellt abgeschlossene Downloads weiterhin zum Seeden bereit. Radarr und Sonarr versuchen, beim Einordnen eines Downloads einen
  Hardlink zu verwenden, der keinen zusätzlichen Speicherplatz benötigt. Wenn das Dateisystem einer microSD-Karte oder eines USB-Laufwerks keine Hardlinks unterstützt, kopieren sie die Dateien stattdessen.
  Dadurch belegt ein Film vorübergehend doppelt so viel Speicherplatz, bis du den Torrent entfernst. Um das zu vermeiden, lege in qBittorrent ein Seeding-Limit fest (Options →
  BitTorrent → Seeding Limits) und schalte beim Download-Client in
  Radarr und Sonarr **Remove Completed** ein.
- **API-Schlüssel.** Der Schlüssel jeder App steht unter Settings → General. Im Terminal gibt der Befehl
  `/usr/local/lib/homedroid/media-stack keys` alle API-Schlüssel aus.
- **Updates.** Diese Apps aktualisieren sich nicht selbst; ihr integrierter Updater ist deaktiviert. Nutze
  **Aktualisieren** bei der App in Homedroid, wenn ein neues Homedroid-Release neuere Versionen mitbringt.
- **qBittorrent-Login.** Seine Web-Oberfläche verlangt bei jeder Verbindung ein Passwort, auch vom
  Handy selbst. Homedroid erzeugt eines (Benutzer `admin`), zeigt es auf der qBittorrent-Karte an und nutzt
  es für Radarr, Sonarr, Prowlarr und den Befehl `torrent`. Wenn du es in qBittorrent änderst, trage das
  neue in `/var/lib/qbittorrent/.homedroid-webui` und in den Download-Client-Einstellungen dieser Apps ein.
- **Neu verbinden.** Damit Homedroid eine Verbindung erneut herstellt, lösche im Terminal die Verbindungsmarkierung
  und warte ein paar Minuten, zum Beispiel
  `rm /var/lib/radarr/.homedroid-linked-qbittorrent` für Radarrs qBittorrent-Verbindung.
- **Von außerhalb deines Zuhauses.** Über Tailscale funktionieren die Apps wie zu Hause. Stelle
  Prowlarr, Radarr oder Sonarr nicht über einen Cloudflare-Tunnel im Internet bereit; Seerr ist die App, die
  für andere zugänglich gemacht werden soll.

Nutze diese Apps nur für Inhalte, die du herunterladen darfst.
