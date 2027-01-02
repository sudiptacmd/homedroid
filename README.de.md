<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/logo/homedroid-logo-dark.svg">
    <img src="docs/logo/homedroid-logo-light.svg" alt="Homedroid: Verwandle ein altes Android-Handy in einen Home-Server" width="520">
  </picture>
</p>

# Homedroid: Verwandle ein altes Android-Handy in einen Home-Server

[![Release](https://img.shields.io/github/v/release/sudiptacmd/homedroid?include_prereleases&label=release&color=2ea043)](https://github.com/sudiptacmd/homedroid/releases)
[![Build](https://img.shields.io/github/actions/workflow/status/sudiptacmd/homedroid/build.yml?branch=main)](https://github.com/sudiptacmd/homedroid/actions/workflows/build.yml)
[![GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-3ddc84)](LICENSE)
![Android 8+](https://img.shields.io/badge/Android-8%2B-3ddc84)
![Kein Root](https://img.shields.io/badge/root-not%20needed-00e5ff)

**[English](README.md) | [Deutsch](README.de.md) | [العربية](README.ar.md) | [繁體中文（台灣）](README.zh-TW.md)**

**[Website](https://homedroid.seltiv.com/) · [Videoanleitungen](https://homedroid.seltiv.com/guides/) · [Download 1.3.0](https://github.com/sudiptacmd/homedroid/releases/tag/v1.3.0) · [Desktop-Begleiter](#homedroid-desktop) · [Feedback senden](https://github.com/sudiptacmd/homedroid/issues/new/choose)**

Das Handy in deiner Schublade hat immer noch eine CPU, eine Kamera, WLAN und Speicher. Es kann mehr,
als nur gerade so eine Akkuladung zu halten. **Homedroid verwandelt ein altes Android-Handy in einen selbst gehosteten Home-Server**:
Jellyfin, ein NAS für USB-Laufwerke und microSD-Karten, Foto-Backup, Web-Apps, lokale KI und Hausautomation.
Du installierst eine APK, startest den Server und öffnest das Web-Dashboard. **Ohne Root und ohne Termux.**

Seit **0.9.6** macht es sich auch auf dem Schreibtisch nützlich: mit einer Standby-Uhr, einem MacroPads-Tastenfeld
und einer kabellosen Webcam über Homedroid Desktop. Freie Software, entwickelt von Sudipta Goswami.

## Für wen ist Homedroid?

- **Ein persönlicher Dateiserver, ohne dass ein PC rund um die Uhr läuft.** Mach aus einem alten Android-Handy ein Heim-NAS für Dokumente, Fotos und Backups. Du greifst in deinem Heimnetz auf deine Dateien zu, ohne einen Desktop-PC dauerhaft eingeschaltet zu lassen.
- **Ein zweites Leben für ausrangierte Android-Handys.** Gib dem Handy, das in der Schublade verstaubt, eine neue Aufgabe als Home-Server für Dateifreigabe, Jellyfin oder Foto-Backups.
- **Selbst gehostete Werkzeuge für kleine Teams.** Betreibe schlanke interne Web-Apps, Team-Dashboards und Intranet-Seiten für dein kleines Unternehmen auf einem Ersatz-Handy. Dein Team öffnet sie im Browser im Büronetz.

<img src="docs/screenshots/dashboard-overview-dark.png" width="1000" alt="Homedroid-0.9.6-Web-Dashboard: ein alter Android-Handy-Home-Server, Forest-Design, Serverzustand und Live-Vitalwerte">

*Handy-Screenshots stammen aus einem Emulator. Dashboard-Screenshots zeigen das echte Dashboard mit
Mock-API-Daten, keine Hardware-Benchmarks. Zuletzt aktualisiert: 14. Dezember 2026.*

## Neuigkeiten

**2.1.1** hält das Dashboard erreichbar, wenn ein Gerät im Netzwerk viele langsame Verbindungen offen hält, und behebt, dass Module
nach dem Ausschalten des experimentellen Chroot nicht mehr auf ihre Dateien zugreifen konnten. Siehe die [Release Notes zu 2.1.1](docs/releases/v2.1.1.md).

**2.1.0** verhindert, dass Dienste in einer Neustartschleife hängen bleiben, nachdem Android die App beendet hat, schützt die Seiten von
Syncthing und AdGuard Home mit dem Dashboard-Passwort und ergänzt API-Tokens, eigene Container, Navidrome, HolyArrs, einen Modulfilter
sowie Ukrainisch, Koreanisch, Deutsch und vereinfachtes Chinesisch. Siehe die [Release Notes zu 2.1.0](docs/releases/v2.1.0.md).

**2.0.2** behebt die Installation von Romm und Immich auf älteren Alpine-Systemen, verbessert die mobile Navigation,
kürzt die Sprachzeile in den Einstellungen und isoliert Verbindungsfehler. Siehe die [Release Notes zu 2.0.2](docs/releases/v2.0.2.md).

**2.0.1** behebt drei Fehler: Das Web-Dashboard öffnete sich in 2.0.0 als leere Seite, die App schloss sich, wenn ein Hilfsprozess in ein Timeout lief,
und die Job-Warteschlangen von Immich und Romm fielen ohne das Lua-Modul von Valkey aus. Siehe die [Release Notes zu 2.0.1](docs/releases/v2.0.1.md).

**2.0.0** bringt optionale Funktionen für gerootete Handys, geplante Backups, sicherere Updates und viele kleinere Einstellungen. Homedroid
braucht weiterhin keinen Root und rootet ein Handy nie.

- **Root-Funktionen (optional, standardmäßig aus).** Eine Root-Seite mit Schaltern für Keep-alive, die Standardports 80 und 53, WLAN-Repeater-Routing
  ohne Proxy, USB-Datenträger mit ext4, f2fs, exFAT oder NTFS, ein CPU-Leistungsprofil, einen geplanten Neustart und einen
  experimentellen Chroot-Modus sowie eine Root-Ladesteuerung für den Battery guard. Siehe [Root-Funktionen](#root-funktionen-optional).
- **Modul-Backups und Wiederherstellung.** Sichere ausgewählte Module täglich oder wöchentlich in einen Ordner oder auf ein USB-Laufwerk und stelle ein Modul
  aus einer Backup-Datei wieder her. Siehe [Modul-Backups](#modul-backups-und-wiederherstellung).
- **Portweiterleitung.** Leite einen Port des Handys an ein Gerät in deinem Heimnetz weiter. Siehe [Portweiterleitung](#portweiterleitung).
- **Updates.** Optional werden Homedroid-Updates auf Android 12+ still installiert (mit optionalem täglichem automatischem Update), dazu kommt ein
  optionales tägliches Zeitfenster für automatische Modul-Updates. Siehe [Updates](#automatische-updates).
- **Modul-Startreihenfolge.** Ein Modul kann vor dem ersten Start warten, bis andere Verbindungen annehmen; Home Assistant wartet jetzt auf
  Mosquitto. Siehe [Modul-Startreihenfolge](#modul-startreihenfolge).
- **Kleinere Änderungen.** Morning-Briefing-Optionen (Artikel pro Feed, Zeichen pro Artikel, Zwischenzusammenfassungen überspringen,
  bearbeitbare Prompts, ein Verarbeitungs-Timeout), Speicher-Kacheln im Dock-Modus für jedes Laufwerk oder jeden Ordner, ein Login-Server für selbst gehostetes
  Headscale in den Tailscale-Einstellungen, YTPTube-Dateiaktionen, die du über die `.env` aktivieren kannst, und eine Korrektur am WLAN-Repeater: Die
  Wi-Fi-Direct-Gruppe von Homedroid wird jetzt immer entfernt, wenn der Repeater stoppt oder nicht startet.
- **Play Protect und Berechtigungen.** Homedroid erklärt jede sensible Berechtigung, bevor Android danach fragt, und
  [docs/permissions.de.md](docs/permissions.de.md) sowie [die Play-Protect-Anleitung](docs/guides/play-protect.de.md) beschreiben, wofür jede gedacht ist.
- **32-Bit-Handys.** Eine Korrektur für die Uhr-Systemaufrufe, durch die manche armeabi-v7a-Handys in Alpine scheiterten
  ([#258](https://github.com/sudiptacmd/homedroid/issues/258)). Sie ist geschrieben und per Unit-Test geprüft, aber noch nicht auf einem
  32-Bit-Gerät bestätigt. Bitte melde, ob sie geholfen hat.
- **Neue Module:** Node-RED und BrightBean Studio.

Siehe die [Release Notes zu 2.0.0](docs/releases/v2.0.0.md).

**1.3.0** wechselt zu Alpine Linux 3.25 (AdGuard Home 1.0), ergänzt ein schreibgeschütztes Betrachter-Passwort, einen Download-Fortschrittsbalken,
ein IR-Blaster-Modul sowie die Module YTPTube und opencode, übersetzt den Großteil des Web-Dashboards ins Portugiesische, Arabische
und Russische, behebt einen Absturz in der Diagnose und schließt die Ergebnisse eines Sicherheitsaudits. Siehe die
[Release Notes](docs/releases/v1.3.0.md).

**1.2.3** hält generierte Zugangsdaten aus den Dienst-Logs heraus (die Modulkarte liest sie stattdessen aus ihren Dateien), maskiert Geheimnisse in
dem MCP-Log-Tool, ergänzt Russisch, macht den Button „Passwort anzeigen“ mit TV-Fernbedienung oder Tastatur erreichbar und formuliert die Anforderung
Android 8.0+ deutlicher. Siehe die [Release Notes](docs/releases/v1.2.3.md).

**1.2.2** ist der erste veröffentlichte Build mit den Änderungen aus 1.2.1. Es aktualisiert außerdem die mitgelieferten Bibliotheken für SSH-Server, Caddy,
cloudflared und Tailscale wegen neu veröffentlichter Schwachstellen, zeigt bei Handys mit mehreren Netzwerken die richtige Dashboard-Adresse an,
hält Apps ohne Admin-Konto von Tailscale fern und behebt die Neuinstallation von Home Assistant nach einem fehlgeschlagenen Versuch.
Siehe die [Release Notes](docs/releases/v1.2.2.md).

**1.2.1** startet nur noch die Dienste neu, die von einer Änderung betroffen sind. Installieren, Aktualisieren oder Umschalten eines Moduls startet also nicht
mehr den ganzen Server neu. Es ergänzt die Option **Logs nur im Arbeitsspeicher halten** und schreibt Logs deutlich seltener, fügt das Modul OpenTubeX-Sync-Server hinzu,
maskiert IP-Adressen und Kennungen in Diagnoseberichten, hält IPCam über Server-Neustarts hinweg scharf und repariert den ersten Start von Romm.
Lokale KI braucht jetzt Android 10+, Home Assistant ein 64-Bit-Handy. Siehe die [Release Notes](docs/releases/v1.2.1.md).

**1.2.0** ist ein Sicherheits-Release: Verbindungen von 127.0.0.1 gelten nicht mehr als vertrauenswürdig. Das verschärft
qBittorrent, Caddy, die Dashboard-Firewall, die Kopplung und mehrere Module. Außerdem kommen ein Diagnosebericht
für Fehlermeldungen, das Design „El Capitane“ sowie die Module Romm und Fireshare hinzu. Wenn du eine Dashboard-Allowlist
nutzt, füge 127.0.0.1 hinzu, damit Tailscale- und Tunnelzugriff erhalten bleiben. Siehe die [Release Notes](docs/releases/v1.2.0.md).

**1.1.0** ergänzt die Module n8n und Audiobookshelf, den Battery guard (experimentelle Ladebegrenzung über Smart-Plugs), Android-8-Unterstützung und
Traditionelles Chinesisch. Java 21 und 25 starten jetzt auch auf Handys, auf denen neuere Paper-Versionen scheiterten, das Aktualisieren eines Moduls
startet nur dieses Modul neu und lässt es installiert, und Logs überstehen App-Updates. Siehe die [Release Notes](docs/releases/v1.1.0.md).

**1.0.0** ist das erste stabile Release. Bei Minecraft (Paper) wählst du die Paper-Version, mit passender Java-Laufzeit und EULA-Bestätigung
mit einem Fingertipp. Außerdem behebt es den Valkey-Absturz-Loop von Immich auf manchen ARM64-Kernels und die hängende Weboberfläche von Syncthing und ergänzt Arabisch in der Handy-App. Siehe die
[Release Notes](docs/releases/v1.0.0.md).

**0.9.8.2 Beta** ergänzt Android-9-Unterstützung, filex, Minecraft (Paper) und Stapelübertragungen in Direct
Share. Safari kann große Dateien über vertrauenswürdiges HTTPS empfangen. Diese Beta behebt außerdem Abhängigkeiten für Jellyfin-Artwork, den ersten Login in den Arr-Apps und den Start des Windows-10-Begleiters. Siehe die
[Release Notes](docs/releases/v0.9.8.2-beta.md).

**0.9.8.1 Beta** fügt Direct Share eine Gästegeräteliste hinzu. Öffne dieselbe LAN-Adresse in beiden
Browsern, wähle ein Gerät und sende Dateien direkt. Siehe die [Release Notes](docs/releases/v0.9.8.1-beta.md).

**0.9.8 Beta** bringt Direct Share für verschlüsselte Browser-zu-Browser-Übertragungen, App-Logos auf der Modulseite
des Dashboards und ein Eclipse-Mosquitto-Modul für MQTT. Dateien finden außerdem mehr
USB-Mounts, wenn Android die Verzeichnisauflistung einschränkt. Siehe die [Release Notes](docs/releases/v0.9.8-beta.md).

**0.9.7 Beta** ergänzt die Suche in der Android-App-Bibliothek und in den Dashboard-Modulen, korrigiert CPU-Temperaturwerte auf Handys mit einem Batterie-Ladestandsmesser namens `soc`
und erkennt unter Android 11 und höher mehr USB-Laufwerke. Siehe die [Release Notes](docs/releases/v0.9.7-beta.md).

**0.9.6.9 Beta** behebt Web-Hosting auf Android-Geräten, die `localhost` beim Start von Caddy nicht auflösen können
([#44](https://github.com/sudiptacmd/homedroid/issues/44)).
**0.9.6.8 Beta** ergänzt vier Community-Module: Vaultwarden (Passwortmanager), Syncthing (Ordner-Synchronisierung), aria2 (ein schlanker Torrent-Client) und einen Cloudflare-Solver für Prowlarr, deren
Adressfilter und RPC-Bindung gehärtet wurden.
**0.9.6.6 Beta** verhindert Neustart-Schleifen des Servers auf manchen Android-11- und -12-Handys
([#31](https://github.com/sudiptacmd/homedroid/issues/31)), lässt 32-Bit-Handys wieder Apps installieren
([#28](https://github.com/sudiptacmd/homedroid/issues/28)) und zeigt USB-Laufwerke in Dateien
([#24](https://github.com/sudiptacmd/homedroid/issues/24)).
**0.9.6.5 Beta** behebt Abstürze der lokalen KI unter Android 17
([#27](https://github.com/sudiptacmd/homedroid/issues/27)) und verlangt, dass du „delete“ eintippst, bevor die Bibliothek einer
App gelöscht wird. Homedroid Desktop friert nach „Kopplung aufheben“ nicht mehr ein, und die virtuelle Kamera unter Windows 11
erscheint jetzt in Windows-Apps.
**0.9.6.4 Beta** zeigt an, ob eine installierte App wirklich ein Update hat (Update hervorgehoben, Aktuell
oder Prüfe…), und ergänzt eine Schaltfläche „Nach Updates suchen“ sowie eine Schaltfläche „Alle aktualisieren“, die nur die
veralteten Apps nacheinander aktualisiert, jeweils im Dashboard und in der Android-App
([#22](https://github.com/sudiptacmd/homedroid/pull/22)). Außerdem schließt es die Tailscale-Korrektur für Handys ab, die die
Netzwerkschnittstellenliste blockieren ([#17](https://github.com/sudiptacmd/homedroid/issues/17),
[#20](https://github.com/sudiptacmd/homedroid/issues/20)): 0.9.6.2 stürzte auf manchen noch ab. **0.9.6.2 Beta** brachte den ersten Fallback. **0.9.6.1 Beta** beruhigt die
Seitenleisten-Scrollleiste des Dashboards und nutzt breite Bildschirme besser. Im **[Changelog](CHANGELOG.md)** findest du jedes
Release.

## Download

Homedroid ist **1.3.0**. Android 8.0+ ist erforderlich. Unter Android 7 oder älter schlägt die Installation der APK mit
„Beim Parsen des Pakets ist ein Problem aufgetreten“ fehl, weil das Handy zu alt ist; der Download ist nicht beschädigt. Nimm ARM64 für die meisten modernen Handys;
Immich, Home Assistant, Jellyfin und lokales llama.cpp brauchen 64-Bit, lokales llama.cpp zusätzlich Android 10+. APKs pro ABI sind etwa 50 bis 60 MB groß, die Universal-APK
ist größer. Apps und KI-Modelle werden separat heruntergeladen.

| Handy | APK |
|---|---|
| Die meisten Handys, 64-Bit-ARM | [homedroid-1.3.0-arm64-v8a.apk](https://github.com/sudiptacmd/homedroid/releases/download/v1.3.0/homedroid-1.3.0-arm64-v8a.apk) |
| Ältere 32-Bit-ARM-Handys | [homedroid-1.3.0-armeabi-v7a.apk](https://github.com/sudiptacmd/homedroid/releases/download/v1.3.0/homedroid-1.3.0-armeabi-v7a.apk) |
| x86_64-Emulatoren / kompatible Chromebooks | [homedroid-1.3.0-x86_64.apk](https://github.com/sudiptacmd/homedroid/releases/download/v1.3.0/homedroid-1.3.0-x86_64.apk) |
| Unbekannt; größerer Download | [homedroid-1.3.0-universal.apk](https://github.com/sudiptacmd/homedroid/releases/download/v1.3.0/homedroid-1.3.0-universal.apk) |

Öffne die APK auf dem Handy und erlaube die Installation über deinen Browser oder Dateimanager, oder nutze:

```sh
adb install homedroid-1.3.0-arm64-v8a.apk
```

Prüfe die APK-Downloads gegen [SHA256SUMS](https://github.com/sudiptacmd/homedroid/releases/download/v1.3.0/SHA256SUMS).
Signierte Releases lassen sich über frühere signierte Releases installieren und behalten deine Apps und Daten.
**Homedroid aktualisieren:** Dashboard → Einstellungen → App-Updates. Android fragt eventuell auf dem Handy
nach Bestätigung. **Installierte Server-Apps aktualisieren:** über deren Update-Schaltfläche unter Apps bzw. Module.

### Homedroid-Desktop-Downloads

Der Begleiter ist eine kleine Rust-Binärdatei, unter Linux etwa 1 MB, ohne separate Laufzeitumgebung.
Entpacke sie und starte `homedroid-desktop` (unter Windows `homedroid-desktop.exe`). Ohne Argumente
öffnet sie eine lokale Steuerseite unter `http://127.0.0.1:8891`.

| Computer | Download ab 0.9.6 |
|---|---|
| Linux x86_64 | [homedroid-desktop-v1.3.0-linux-x86_64.tar.gz](https://github.com/sudiptacmd/homedroid/releases/download/v1.3.0/homedroid-desktop-v1.3.0-linux-x86_64.tar.gz) |
| Linux ARM64 | [homedroid-desktop-v1.3.0-linux-aarch64.tar.gz](https://github.com/sudiptacmd/homedroid/releases/download/v1.3.0/homedroid-desktop-v1.3.0-linux-aarch64.tar.gz) |
| Windows x86_64 | [homedroid-desktop-v1.3.0-windows-x86_64.zip](https://github.com/sudiptacmd/homedroid/releases/download/v1.3.0/homedroid-desktop-v1.3.0-windows-x86_64.zip) |
| macOS Intel + Apple Silicon | [homedroid-desktop-v1.3.0-macos-universal.tar.gz](https://github.com/sudiptacmd/homedroid/releases/download/v1.3.0/homedroid-desktop-v1.3.0-macos-universal.tar.gz) |

[Alle Releases](https://github.com/sudiptacmd/homedroid/releases) ·
[Desktop-Einrichtung und Berechtigungen](desktop/README.de.md) ·
[Desktop-Protokoll](docs/desktop-protocol.md)

## Erste Schritte

1. Installiere die APK und öffne Homedroid.
2. Tippe auf **Server starten**. Kopiere die Dashboard-Adresse, z. B. `http://192.168.1.20:8800`.
   Unter **Dashboard-Login** siehst du das Passwort.
3. Lass es im Hintergrund laufen: **Einstellungen → Akkueinstellungen → erlauben**. Füge Homedroid auf Samsung-Geräten zu
   *Nie schlafende Apps* hinzu. Folge der App-Anleitung zum Prozesslimit ab Android 12.
4. Öffne diese Adresse in einem Browser im selben vertrauenswürdigen Netzwerk oder tippe am Handy auf **Dashboard öffnen**.
   Installiere die gewünschten Module.
5. Für SSH füge deinen öffentlichen Schlüssel (`~/.ssh/id_ed25519.pub`) unter **Einstellungen → Öffentliche SSH-Schlüssel** hinzu.
6. Halte das Handy belüftet. Nutze ein Ladelimit des Herstellers, falls vorhanden. Lass keinen
   beschädigten oder aufgeblähten Akku in Betrieb.

```sh
ssh -p 8022 <phone-ip>                     # Shell; `alpine` öffnet Alpine Linux
sftp -P 8022 <phone-ip>                    # Dateien; lege eine Website in www/ ab
ssh -p 8022 <phone-ip> torrent 'magnet:?…' # Download nach Media/Downloads
ssh -p 8022 <phone-ip> torrent list        # Fortschritt
```

Wie du Linux-Tools jenseits der eingebauten Module ausführst, steht in der [Alpine-Paketanleitung](https://homedroid.seltiv.com/guides/alpine-packages/).

Schlägt eine Modulinstallation fehl, nachdem Alpine entpackt wurde, öffne ein neues Terminal oder eine neue SSH-Sitzung und
führe `PROOT_VERBOSE=2 alpine` aus, um zu sehen, wo PRoot beim Start der Alpine-Shell scheitert.

Für Fernzugriff aktivierst du **Tailscale** und folgst dem Login-Link, oder du richtest einen **Cloudflare
Tunnel** mit einem Hostnamen ein, der auf den lokalen Port des Dienstes zeigt. Beides funktioniert hinter CGNAT ohne
Portweiterleitung im Router. Jedes Modul enthält eine Einrichtungsanleitung. Die direkte LAN-Adresse nutzt HTTP;
verwende ein vertrauenswürdiges Netzwerk oder einen verschlüsselten Tunnel. Andere VPN-Dienste wie ZeroTier laufen nicht
auf dieselbe Weise; siehe [Anforderungen und Einschränkungen](#anforderungen-und-einschränkungen).

Um einen selbst gehosteten Headscale-Server statt Tailscales eigenem zu nutzen, trage seine `https://`-Adresse als **Login server** in den Tailscale-Einstellungen ein (Dashboard oder Handy). Die Änderung meldet das Handy vom alten Server ab, du musst dich danach neu anmelden; lass das Feld leer, um Tailscale zu nutzen.

## Was auf dem Handy läuft

| Dienst | Funktion | Standardport |
|---|---|---|
| Dashboard | Live-Werte, Module, Dateien, Terminal, Einstellungen und Updates | 8800 |
| SSH & SFTP | Public-Key-Login, Dateiübertragung und SSH-Portweiterleitung | 8022, konfigurierbar |
| Caddy | Liefert `~/www` und gehostete Seiten aus | 8080 |
| Jellyfin | Medienbibliothek mit Hardware-Encoding des Handys über MediaCodec | 8096 |
| Navidrome | Musik im Browser oder in einem Subsonic-Client streamen | 4533 |
| Audiobookshelf | Hörbuch- und Podcast-Bibliotheken mit geräteübergreifendem Hörfortschritt | 13378 |
| Immich | Foto-/Video-Backup; maschinelles Lernen deaktiviert | 2283 |
| qBittorrent | Downloads in Jellyfins gemeinsamen Media-Ordner | 8081 |
| aria2 | Leichter Torrent-Client für denselben Ordner, über RPC von Radarr/Sonarr gesteuert | 6800 |
| Prowlarr | Torrent-Indexer an einem Ort, mit Radarr und Sonarr synchronisiert | 9696 |
| Cloudflare solver | Besteht Cloudflare-Browserprüfungen für Prowlarr-Indexer mit der WebView des Handys (FlareSolverr-kompatibel); nur dieses Handy | 8191 |
| Radarr / Sonarr | Filme / Serien finden, herunterladen und ablegen | 7878 / 8989 |
| Jellyseerr (Seerr) | Such- und Anfrageseite, die Radarr und Sonarr speist | 5055 |
| HolyArrs | All-in-one-Alternative zu Radarr, Sonarr, Prowlarr und Seerr. Es kontaktiert `api.holyarrs.com` sofort beim Start und registriert die Installation dort; dieser Server zählt Installationen nach Land. **Count this install** (HolyArrs **Settings > General**) lässt sich erst nach diesem ersten Kontakt ausschalten | 6262 |
| Home Assistant | Netzwerk- und Cloud-Integrationen (64-Bit-Handys) | 8123 |
| IPCam | Live-Kamera, Fotos, Bewegungsclips, Mikrofon und gesprochene Durchsagen | 8800 |
| Local AI | llama.cpp, Chat, Routinen, OpenAI-kompatible API unter `/v1` | 8090 |
| AdGuard Home | DNS-Filterung, Sperrlisten und Abfrageprotokolle | UI 3000, DNS 1053 |
| Eclipse Mosquitto | Passwortgeschützter MQTT-Broker für Home Assistant und andere Smart-Home-Geräte | 18830 |
| Network tools | Erkennung, Ping, Traceroute, DNS, nmap, HTTP-Checks, whois, Speedtests | 8800 |
| Wake on LAN | Magic Packets für gespeicherte Computer | 8800 |
| Battery guard | Schaltet einen Smart-Plug, sodass der Akku eines angesteckten Handys zwischen zwei Ladeständen bleibt | 8800 |
| IR blaster | Sendet Infrarotcodes vom eigenen Sender des Handys (nur Handys mit Sender; standardmäßig aus; [Anleitung](docs/guides/ir-blaster.de.md)) | 8800 |
| Cluster | Gekoppelte Handys, Dienstverwaltung und Datei-/App-Verschiebungen über gegenseitiges TLS | 8801 |
| MCP server | Assistenten-Werkzeuge, eigenes Token, standardmäßig aus | 8800, `/mcp` |
| Mail (Stalwart) | SMTP, IMAP und JMAP für deine eigene Domain; Web-Administration | 2525, 2587, 4650, 9930, 8825 |
| Syncthing | Peer-to-Peer-Ordnersynchronisierung mit deinen Computern und Handys, ohne Cloud-Konto | UI 8384, Sync 22000, Erkennung 21027 |
| Vaultwarden | Selbst gehosteter Bitwarden-Passwortmanager ([Anleitung](docs/guides/vaultwarden.de.md)) | 8000 |
| filex | Dateifreigabe mit Links, Dateianfragen und Konten; WebDAV unter `/dav/Files/` | 5212 |
| Minecraft (Paper) | Minecraft-Java-Edition-Server auf 64-Bit-Handys | TCP 25565 |
| n8n | Visuelle Workflow-Automatisierung mit Webhooks, Zeitplänen und API-Integrationen | 5678 |
| Node-RED | Low-Code-Flow-Editor für IoT, MQTT und Hausautomation | 1880 |
| Romm | ROM-Bibliothek für Retro-Spiele mit Metadatenabruf und Spielen im Browser (64-Bit-Handys) | 8095 |
| Fireshare | Spielclips und Videos als durchsuchbare Galerie mit öffentlichen Links teilen | 8010 |
| OpenTubeX Sync | Sync-Server für OpenTubeX-Abos, Playlists, Verlauf und Einstellungen | 8180 |
| YTPTube | Weboberfläche für yt-dlp: Downloads von YouTube und anderen Seiten einreihen, planen und ansehen (64-Bit-Handys) | 8480 |
| opencode | KI-Coding-Agent mit Weboberfläche, erreichbar über Tailscale-HTTPS oder eine private Domain (64-Bit-Handys) | 4096 |
| BrightBean Studio | Social-Media-Planung, Freigaben, Posteingang und Mediathek für über 10 Plattformen (64-Bit-Handys) | 8020 |
| iSponsorBlockTV | Headless-SponsorBlock-Client für YouTube-TV-Apps (nur ausgehendes HTTPS, Kopplung per TV-Code) | — |
| Wi-Fi repeater | Wi-Fi-Direct-Netzwerk mit HTTP-, SOCKS5- und PAC-Proxys | 8282, 8283, 8284 |
| Tailscale / Cloudflare Tunnel | Privater / öffentlicher Fernzugriff | je nach Dienst |

Nichts, was du ausschaltest, muss weiterlaufen. Ein Vordergrunddienst überwacht aktivierte Prozesse,
startet fehlgeschlagene mit Backoff neu und führt Logs. Start beim Booten ist optional.

**Logs und Speicherverschleiß.** Dienst- und Installations-Logs werden in Stapeln nach `files/logs/` geschrieben
(alle paar Sekunden und wenn ein Dienst stoppt), nicht Zeile für Zeile. Um den Flash-Speicher des Handys weiter zu
schonen, aktiviere am Handy **Einstellungen → Logs nur im Arbeitsspeicher halten**. Im Web-Dashboard heißt die entsprechende Einstellung **Keep logs in memory only**. Dann
bleiben Dienst- und Installationsausgaben, das Caddy-Zugriffslog, der SSH-Sitzungsverlauf, der Shell-Befehlsverlauf
und das MCP-Audit-Log im Arbeitsspeicher: Die Log-Ansichten und der Diagnosebericht funktionieren weiter für den aktuellen Lauf,
aber alles geht verloren, wenn Server oder App neu starten, das Anfrage-Log des Dashboards zeigt nichts an und neue SSH-Sitzungen oder Shell-Befehle werden nicht aufgelistet. Die Änderung der Einstellung startet
nur sshd neu (offene SSH- und Terminalsitzungen brechen ab); Caddy lädt ohne Neustart neu. Logs, die
von installierten Apps geschrieben werden, und Tailscales eigener Log-Puffer sind nicht betroffen.

## Wie viel Speicher und CPU jedes Modul braucht

Typische Werte, damit du siehst, was auf dein Handy passt. Der Speicher ist das, was ein Modul im Betrieb im RAM hält;
Leerlaufwerte wurden auf einem Emulator gemessen, die übrigen stammen aus den Empfehlungen der jeweiligen Projekte.
Die CPU gibt an, was du erwarten kannst, während das Modul ausgelastet ist; fast alles liegt sonst nahe am Leerlauf.
Ausgeschaltete Module verbrauchen nichts. Das Dashboard zeigt dieselben Werte auf jeder Modulkarte, die Handy-App
bei jeder App.

Unter Module steht zuerst, was läuft, dann, was installiert ist. Der Filter **All / Running / Installed**
auf der Seite Modules im Dashboard und im Tab Apps der Handy-App wird auf dem jeweiligen Gerät gemerkt.

| Modul | Speicher | CPU | Wann es am meisten arbeitet |
|---|---|---|---|
| SSH & SFTP | ca. 10 MB | niedrig | Etwas mehr beim Kopieren von Dateien über SFTP. |
| Web-Hosting (Caddy) | 40–60 MB | niedrig | Wächst mit dem Traffic zu deinen Seiten. |
| Cloudflare Tunnel | 30–60 MB | niedrig | Wächst mit dem übertragenen Traffic. |
| Tailscale | 40–80 MB | mittel | Verschlüsselt Traffic in Software, große Übertragungen belasten also einen Kern. |
| IPCam | 50–120 MB | mittel | Nur beim Streamen oder Aufnehmen. Mehr Akkuverbrauch, das Handy wird warm. |
| Local AI (llama.cpp) | Modellgröße + 0,3–1 GB | hoch | Alle Kerne, während es antwortet, dazwischen nichts. Ein 1,5B-Modell braucht insgesamt etwa 1,5 GB, ein 3B-Modell etwa 2,5 GB. |
| Wake on LAN | unter 1 MB | niedrig | Läuft nur beim Senden eines Weckpakets. |
| Battery guard | unter 1 MB | niedrig | Prüft einmal pro Minute den Akku und sendet eine Anfrage, wenn der Stecker schalten muss. |
| IR blaster | unter 1 MB | niedrig | Läuft nur beim Senden eines Infrarotsignals. |
| Wi-Fi repeater | 10–30 MB | mittel | Wächst mit dem Traffic der Geräte in seinem Netz. |
| Network tools | ca. 5 MB | niedrig | Scans und Speedtests laufen nur, wenn du sie startest. |
| Jellyfin | 200–450 MB | hoch | Leicht, wenn deine Geräte Dateien unverändert abspielen. Die Videokonvertierung dekodiert in Software und kann alle Kerne auslasten. |
| Navidrome | 45–60 MB | niedrig | Direktes Streaming braucht wenig CPU. Scannen und Transkodieren brauchen mehr. |
| Audiobookshelf | 115–125 MB | niedrig | Direktwiedergabe braucht wenig CPU. Scans und Audiokonvertierung können mehr brauchen. |
| qBittorrent | 40–150 MB | mittel | Wächst mit der Zahl aktiver Torrents. Die Prüfung eines fertigen Downloads ist kurz ausgelastet. |
| aria2 | 10–30 MB | niedrig | Wächst mit der Zahl aktiver Torrents; keine eigene Webseite im Speicher. |
| Prowlarr | 150–200 MB | niedrig | Bei jeder Suche einige Sekunden ausgelastet. |
| Cloudflare solver | 20–40 MB im Leerlauf, 100–250 MB bei Prüfung | mittel | Öffnet nur dann eine Seite in der WebView dieses Handys, wenn Prowlarr eine Cloudflare-Prüfung bestehen muss. |
| Radarr | 180–300 MB | niedrig | Mehr Last beim Import von Downloads oder beim erneuten Scannen einer großen Bibliothek. |
| Sonarr | 200–300 MB | niedrig | Mehr Last beim Import von Downloads oder beim erneuten Scannen einer großen Bibliothek. |
| Jellyseerr (Seerr) | 190–300 MB | niedrig | Meist im Leerlauf; sucht Filme und Serien, wenn du stöberst. |
| HolyArrs | 90–200 MB | niedrig | Eine einzelne Go-App mit SQLite; stärker ausgelastet bei Suchen, Bibliotheksscans oder beim Entpacken von Archiven. |
| Home Assistant | 300–500 MB | mittel | Hängt von deinen Integrationen ab; für die meisten Haushalte niedrig. |
| Immich | 0,8–1,5 GB | hoch | Vorschaubilder und Videokonvertierung nach Uploads nutzen alle Kerne, dann beruhigt es sich. Gesichts- und Objekterkennung bleiben aus. |
| AdGuard Home | 40–100 MB | niedrig | Größere Sperrlisten brauchen mehr Speicher. |
| Eclipse Mosquitto | 5–15 MB (Schätzung) | niedrig | Hängt von verbundenen Geräten und wartenden Nachrichten ab. |
| Mail (Stalwart) | 80–200 MB | niedrig | Spam-Prüfungen kosten pro Nachricht etwas mehr. |
| Syncthing | 40–150 MB | mittel | Wächst mit der Zahl synchronisierter Dateien. Das Scannen und Hashen neuer oder geänderter Dateien belastet einen Kern eine Weile. |
| Vaultwarden | 30–90 MB | niedrig | Etwa 32 MB im Leerlauf; steigt kurz bei Argon2-Logins oder Tresor-Sync. |
| filex | 70–200 MB | mittel | Etwa 70 MB im Leerlauf. Nach großen Uploads belasten Suchindizierung und Vorschaubilder einen Kern eine Weile. |
| Minecraft (Paper) | bis 1 GB Heap + Java-Overhead | hoch | Die Weltgenerierung erhöht die CPU-Last. Der Java-Heap beträgt standardmäßig 1 GB; ändere ihn in den Servereinstellungen. |
| n8n | 400–650 MB | mittel | Etwa 400 MB im Leerlauf; steigt bei laufenden Workflows und Code-Knoten. |
| Node-RED | 110–150 MB | niedrig | Etwa 115 MB im Leerlauf; steigt bei ausgelasteten Flows und zusätzlichen Palette-Knoten. Knoten, die native Builds brauchen, lassen sich nicht aus der Palette installieren. |
| Romm | 450–800 MB | mittel | MariaDB und die Python-Prozesse bleiben resident; das Einlesen einer neuen Bibliothek belastet einen Kern eine Weile. |
| Fireshare | 200–400 MB | mittel | Etwa 200 MB im Leerlauf; Vorschaubilder und transkodierte Vorschauen nach einem Upload belasten einen Kern eine Weile. |
| OpenTubeX Sync | 20–40 MB | niedrig | Etwa 21 MB im Leerlauf; ein Sync braucht kurz etwas CPU. |
| YTPTube | 135–400 MB | mittel | Meist im Leerlauf zwischen Downloads; Herunterladen, Zusammenfügen und Konvertieren mit ffmpeg belasten einen Kern, solange ein Video verarbeitet wird. |
| opencode | 340–600 MB | mittel | Meist im Leerlauf zwischen Anfragen; wenn der Agent ein Projekt baut oder indiziert oder Befehle ausführt, steigen CPU- und Speicherverbrauch. |
| BrightBean Studio | 220–450 MB | mittel | PostgreSQL, Gunicorn und der Hintergrund-Worker bleiben resident; die Verarbeitung hochgeladener Medien und geplanter Posts braucht kurz mehr CPU. |
| iSponsorBlockTV | 35–65 MB | niedrig | Schätzung vor Benchmark auf dem Gerät; meist im Leerlauf beim Warten auf YouTube-TV-Wiedergabeereignisse. |

Homedroid selbst braucht etwa 75 MB. Als Faustregel gilt: Ein Handy mit 3 GB RAM führt den Dateiserver,
Jellyfin, qBittorrent und einige kleine Dienste bequem aus. Mit dem kompletten Medien-Automatisierungs-Set
brauchst du 4 GB; Immich oder ein lokales KI-Modell wollen 6 GB oder mehr. Android schließt
Hintergrund-Apps, wenn der Speicher knapp wird, lass also etwas Spielraum.

## Die Handy-App und das Dashboard

<p>
  <img src="docs/screenshots/phone-main.png" width="210" alt="Homedroid-Material-3-Handy-Übersicht mit Servervitalwerten">
  <img src="docs/screenshots/phone-apps.png" width="210" alt="Homedroid-App-Bibliothek mit Installations- und Update-Steuerung">
  <img src="docs/screenshots/phone-settings.png" width="210" alt="Homedroid-Einstellungen im OLED-Schwarz-Design">
</p>

Die Handy-App folgt unter Android 12+ den Farben deines Hintergrundbilds oder nutzt helle, dunkle und OLED-schwarze
Designs. Eine untätige Übersicht kann zu einer gedimmten, wandernden Uhr werden. Die App-Sperre schützt die Handy-Oberfläche
mit PIN oder Biometrie.

**Sprachen.** Die Handy-App startet auf Englisch. Übersicht, Einstellungen, gemeinsame Oberfläche und App-Sperre gibt es auch auf
Deutsch, Brasilianisch-Portugiesisch, Arabisch, Traditionellem Chinesisch (Taiwan), Vereinfachtem Chinesisch, Spanisch,
Russisch, Ukrainisch und Koreanisch. Unter **Einstellungen → Sprache** wählst du eine Sprache oder folgst der des Handys.
Arabisch nutzt ein Rechts-nach-links-Layout. Englisch ist der Quellkatalog und der Fallback.
Die Hauptseiten des Web-Dashboards und Direct Share folgen der Browsersprache auf Deutsch, Brasilianisch-Portugiesisch,
Arabisch und Russisch. Die Fortschrittsanzeige unterstützt zusätzlich Spanisch und Traditionelles Chinesisch. Vereinfachtes
Chinesisch, Ukrainisch und Koreanisch gibt es nur in der Handy-App. Teile des Dashboards, ein großer Teil der
App-Bibliothek, Widget-Inhalte und die In-App-Hilfe bleiben überall auf Englisch.
Die Website (Startseite, FAQ und Community-Galerie) gibt es auf Englisch, Brasilianisch-Portugiesisch und Russisch; die
[README auf Traditionellem Chinesisch](README.zh-TW.md) beschreibt die Übersetzung in dieser Sprache.
Abdeckung und Übersetzungsregeln stehen in [docs/i18n.md](docs/i18n.md).

Das Dashboard ist in der APK enthalten und funktioniert deshalb im LAN ohne Internet. Wähle
Seitenleiste, Rail, Kopfleiste, Split, Fokus oder Kiosk-Modus, such ein Design aus und ordne die Übersichts-Widgets an.
Mit Strg/Cmd+K springst du zwischen Seiten.

Jedes Menü hat außerdem eine eigene Adresse. Halte einen Menüeintrag auf dem Handy gedrückt (oder klicke am Computer mit rechts)
und wähle **Copy direct link**, um genau diese Seite als Lesezeichen zu speichern, etwa `http://<phone-ip>:8800/ai` oder
`http://<phone-ip>:8800/files`. Ein direkter Link öffnet nur dieses Menü, mit **Open dashboard**, um zum
ganzen Dashboard zurückzukehren, und verlangt wie die Hauptadresse das Dashboard-Passwort. MCP behält
`/mcp` für KI-Clients und hat deshalb keinen direkten Link.

### Betrachter-Passwort

Lege optional ein zweites, schreibgeschütztes Passwort fest, unter **Einstellungen → Viewer password** im Dashboard oder
**Einstellungen → Access → Viewer password** in der Handy-App. Wer sich damit anmeldet, sieht ein Abzeichen
**View only** und kann nur die Seiten Übersicht, Module und Deployments ansehen, sonst nichts:
Das Handy lehnt jede andere Anfrage mit 403 ab (kein Terminal, keine Dateien, Logs, KI, MCP, Cluster oder Änderungen) und lässt generierte Zugangsdaten, Verbindungsdetails, Schlüssel und Tokens weg. Es braucht 12–128
Zeichen, muss sich vom Dashboard-Passwort unterscheiden, wird nur als gesalzener Hash gespeichert, teilt sich die
Versuchslimits mit dem Dashboard-Passwort, und beim Setzen oder Entfernen werden Betrachter abgemeldet. Skripte können es nicht
als Bearer-Token verwenden.

### API-Tokens

Skripte und andere Programme sollten **API-Tokens** verwenden, die du unter **Settings → API tokens** erstellst: Sende eines als
`Authorization: Bearer hdt_…`. Jedes hat einen Namen, ein Ablaufdatum (30, 90 oder 365 Tage oder nie) und einen Umfang:
**read** bekommt genau das, was eine Nur-Ansicht-Anmeldung bekommt, mit denselben Schwärzungen; **admin** kann alles, was das
Dashboard kann, außer Tokens verwalten. Das Token wird nur einmal angezeigt und nur sein SHA-256-Hash gespeichert; jedes kann
einzeln widerrufen werden, und die letzte Verwendung wird angezeigt. Nur ein auf diesem Handy angemeldeter Browser verwaltet Tokens.
Das Dashboard-Passwort als Bearer-Token funktioniert weiterhin, damit bestehende Skripte weiterlaufen, ist aber
**veraltet** und wird in einer späteren Version entfernt; Antworten darauf tragen einen `Deprecation`-Header, und
die Einstellungen zeigen, wann es zuletzt verwendet wurde.

### Anmeldung vor Syncthing und AdGuard Home

Die Weboberflächen von Syncthing (8384) und AdGuard Home (3000) liegen hinter der Homedroid-Anmeldung: Die Apps lauschen
nur auf dem Handy selbst (auf 127.0.0.2, das die Weiterleitung von Tailscale nicht erreicht), ein am Dashboard angemeldeter
Browser kommt direkt durch, und ein Browser ohne Sitzung wird nach dem Dashboard-Passwort gefragt. Ohne Sitzung kommen nur
zwei Dinge durch, die Homedroid jeweils vorher prüft: der echte API-Schlüssel von Syncthing (`X-API-Key` oder
`Authorization: Bearer`; Benutzername und Passwort allein genügen nicht) und ein AdGuard-Home-Benutzername mit Passwort,
die AdGuard akzeptiert, während es dieselbe Anfrage ohne sie ablehnt. Wiederholte falsche Schlüssel oder Passwörter
werden gesperrt, ohne angemeldete Browser zu beeinträchtigen. Die Anmeldeseite folgt der Sprache des Browsers. Home
Assistant und der Mailserver liegen nicht dahinter und behalten ihre eigenen Anmeldungen.

**Turn off Homedroid login** auf der Karte eines Moduls lässt alles durch: Dann kann jeder im Netzwerk die Seite erreichen.
Eine App, deren eigene Einstellungen sie woanders belassen, bleibt unangetastet, und die Karte sagt das: eine von dir
geänderte Webadresse, AdGuard Home mit aktivierter Verschlüsselung (DNS-over-HTTPS teilt sich die Webadresse; starte das
Modul nach dem Einschalten der Verschlüsselung neu) oder Syncthing mit HTTPS (ebenfalls neu starten). Die Anmeldesperre
spricht einfaches HTTP und akzeptiert keine Anfragen mit Chunked-Body. qBittorrent bekommt ein eigenes erzeugtes
Web-UI-Passwort, mit dem sich Homedroids Befehl `torrent`, Radarr, Sonarr und Prowlarr anmelden.

### Direct Share

Öffne **Files & Data → Direct Share** oder gehe auf jedem Gerät direkt zu `http://<phone-ip>:8800/share/`.
Die Seite listet andere Browser auf, die sie im selben LAN geöffnet haben. Wähle ein Gerät, wähle
bis zu 32 Dateien, und der Empfänger nimmt den Stapel einmal an. Die LAN-Geräteliste braucht kein
Dashboard-Passwort.

Das Handy tauscht Nachrichten zum Verbindungsaufbau aus. WebRTC sendet die Dateidaten direkt zwischen den
Browsern über einen verschlüsselten, zuverlässigen Kanal. Bei einer reinen HTTP-Adresse kann der Browser
weder die Freigabeseite noch die Identität des anderen Geräts prüfen. Nutze HTTP nur in einem Netzwerk, dem du vertraust. Du kannst die Seite auch
über einen vertrauenswürdigen HTTPS-Reverse-Proxy oder die private Tailscale-HTTPS-Adresse des Dashboards öffnen. Für große Übertragungen auf iPhone oder iPad öffne diese HTTPS-Adresse
in Safari auf beiden Geräten und lass die Seiten geöffnet. Safari empfängt in temporären Browserspeicher und bietet dann einen Download
für jede Datei an. Speichere deine Dateien, bevor du Downloads löschst. Safaris Speicherkontingent und der
freie Platz auf dem Gerät bestimmen die maximale Größe. Browser ohne Festplattenspeicher können
bis zu 128 MiB pro Übertragung empfangen.

<p>
  <img src="docs/screenshots/dashboard-overview-light.png" width="440" alt="Homedroid-Web-Dashboard mit Kopfleisten-Layout und hellem Design">
  <img src="docs/screenshots/dashboard-customize.png" width="440" alt="Dashboard-Anpassungsfenster für Designs, Schriften und Layouts">
</p>

Das Dashboard hat Seiten für Domains, Datenbanken, MCP, Mail und Desktop & MacroPads:

<p>
  <img src="docs/screenshots/dashboard-domains-dark.png" width="440" alt="Homedroid-Seite Domains für eigene Domains mit Verifizierung">
  <img src="docs/screenshots/dashboard-desktop-dark.png" width="440" alt="Homedroid-Desktop- und MacroPads-Seite mit dem Deck-Editor">
</p>

[Sieh dir die aktuellen kurzen Handy- und Dashboard-Aufnahmen an](https://homedroid.seltiv.com/#tour).
Die [ältere 0.9.4-Vorführung](https://github.com/sudiptacmd/homedroid/releases/download/v0.9.4-beta/homedroid-walkthrough.mp4)
zeigt noch Medien, Speicher, KI und Cluster, ihre Oberfläche stammt aber aus einer früheren Version.

## Dock-Modus

<img src="docs/screenshots/phone-dock.png" width="900" alt="Homedroid-Dock-Modus: Android-Standby-Uhr mit Kacheln für Server, Akku, CPU und Speicher">

Das Server-Handy kann beim Laden als Uhr dienen. Wähle eines von fünf Zifferblättern und füge Kacheln hinzu für
Serverstatus, Akku, CPU, Arbeitsspeicher, Ablage, Netzwerk, Betriebszeit, Tailscale oder den nächsten Wecker.
Nutze den roten Nachtmodus am Bett, öffne ihn beim Laden oder lege ihn als Android-Bildschirmschoner fest.

Zur OLED-Schonung gehören Pixelverschiebung, Tausch von Uhr/Kacheln, Dimmen und Bildschirm-aus-Zeiten. Das verringert
statische Belastung; einen Schutz vor Einbrennen garantiert es nicht. Das überarbeitete Status-Widget hat vier
Größen, und ein separates Uhr-Widget öffnet den Dock-Modus.

**Speicher-Kacheln.** Füge in den Dock-Einstellungen beliebig viele Speicher-Kacheln hinzu. Jede zeigt den freien Platz eines erkannten Laufwerks
(interner Speicher, SD-Karte, USB-Laufwerk oder ein per Root eingehängter Datenträger) oder eines Ordners, dessen Pfad du eintippst. Sie zählen zum
selben Kachellimit wie die anderen Kacheln.
[Dock-Modus und Akkupflege](https://homedroid.seltiv.com/dock/).

## MacroPads: eigene Tasten für deinen Computer

<img src="docs/screenshots/phone-macropads.png" width="240" alt="MacroPads: Android-Alternative zum Stream Deck mit eigenen Medientasten und Tastenkürzeln">

Öffne **Tools → MacroPads**. Halte eine Taste gedrückt, um ein Tastenkürzel, eine Medientaste, Text, eine App, eine URL,
eine Mausaktion oder einen Befehl festzulegen. Erstelle Profile und Seiten, ändere Symbole und Farben oder verkette Desktop-Aktionen
zu Abläufen. Die Raster reichen von 2×2 bis 6×8. Import/Export als JSON sichert dein Deck. Gestalte das Deck mit
Hintergrundfarbe, Verlauf oder Foto, eigener Schrift, Tastenecken, Leuchteffekt, 88 Symbolen oder eigenen Bildern um.

Tippe auf das Computersymbol, um Homedroid Desktop mit einem sechsstelligen Code zu koppeln. Codes gelten fünf Minuten,
und du kannst bis zu acht Computer koppeln. Der Begleiter bleibt verbunden und bestätigt jede Aktion.
**Befehle werden abgelehnt, bis „Allow commands“ auf dem Computer aktiviert ist.** Tasten, Text und Maus
funktionieren immer und können alles, was eine Person an der Tastatur kann: Kopple nur dein eigenes Handy. HTTP-Tasten auf dem Handy
können Home-Assistant-Webhooks aufrufen; das Beispiel ist deaktiviert, bis es konfiguriert wird.

Die Farbe einer Umschalttaste ist lokales Feedback, nicht der gemessene Stumm-/Wiedergabestatus des Computers.
Die Starter-Kürzel müssen je nach Betriebssystem und Apps eventuell angepasst werden.
[MacroPads-Anleitung zu Bearbeitung, Kopplung und Aktionen](docs/guides/macropads.de.md).

## Homedroid Desktop

Nutze das alte Android-Handy als kabellose Webcam und führe MacroPads-Aktionen über denselben Begleiter aus.
Der Computer verbindet sich mit Port 8800 des Handys. Koppel in einem vertrauenswürdigen LAN oder nutze Tailscale; reines
HTTP verschlüsselt weder Tokens noch Video.

```sh
homedroid-desktop pair 192.168.1.20 123456
homedroid-desktop webcam --camera back --size 1280x720 --fps 30
homedroid-desktop run       # MacroPads ohne Webcam
homedroid-desktop status
```

- **Linux:** v4l2loopback stellt die Webcam Desktop-Apps zur Verfügung. Ohne das Modul funktionieren Vorschau und
  Netzwerkstream weiterhin. MacroPads nutzt XTEST unter X11 oder uinput unter Wayland; uinput braucht
  Gerätberechtigungen.
- **Windows 11:** virtuelle Kamera (Beta). Lege die DLL neben die ausführbare Datei und führe
  einmal `homedroid-desktop.exe install-camera` als Administrator aus. „Homedroid Camera“ erscheint dann
  in Windows-Apps und bietet NV12, YUY2 und RGB32 bei 1280x720 und 30 fps. Getestet unter Windows 11
  über WinRT, Media Foundation und DirectShow; noch nicht in Teams oder Zoom selbst ausprobiert.
- **macOS und Windows 10:** füge `http://127.0.0.1:8891/stream` zu OBS hinzu und starte die OBS Virtual Camera.
  Es wird keine signierte macOS-Kameraerweiterung mitgeliefert. Die macOS-Eingabe braucht die Bedienungshilfen-Berechtigung und
  bleibt experimentell und auf Hardware ungetestet.

Aktiviere zuerst auf dem Handy „Desktop webcam access“. Es gibt einen Stream pro Handy; stoppe IPCam,
bevor du die Webcam startest, weil beide die Kamera exklusiv belegen. Die Kamera wählt eine
nahe unterstützte Auflösung und Bildrate.
Das Kamera-Panel stellt Zoom, Taschenlampe, Fokus (zum Fokussieren die Vorschau antippen), Belichtung, Weißabgleich, Drehung
und Spiegelung ein, zeigt nur, was dein Handy unterstützt, und speichert Voreinstellungen.
[Download-Tabelle](#homedroid-desktop-downloads) · [Vollständige Desktop-Anleitung](desktop/README.de.md).

## USB-Laufwerke und SD-Karten als NAS

Schließe ein USB-OTG-Laufwerk an oder stecke eine microSD-Karte ein. **Files** zeigt sie neben dem Speicher des Handys:
Du kannst Ordner hochladen, Medien streamen, Bilder/PDFs ansehen und Ordner als ZIP herunterladen. SFTP stellt
zugängliche Volumes unter `/storage/<volume-id>` für sshfs, rclone, WinSCP oder Cyberduck bereit.

Wähle pro App einen Speicherort. Medien können auf Wechseldatenträger; Einstellungen und Datenbanken
bleiben intern, weil Wechseldatenträger oft FAT32 oder exFAT sind. Unter Android 11+ erlaubt der Zugriff auf
alle Dateien einen sichtbaren Ordner `Homedroid/<name>`. Unter Android 10 werden app-eigene Ordner
auf Wechseldatenträgern beim Deinstallieren von Homedroid gelöscht. Die Auswahl erklärt die Einschränkung.
FAT32 kann keine Dateien über 4 GB speichern. Verschwindet ein Laufwerk, warten Apps darauf, statt
unerwartet woanders zu schreiben.

Installiere **Syncthing** aus den Modulen, um Ordner zwischen dem Handy und deinen Computern
oder anderen Handys direkt über verschlüsselte Peer-to-Peer-Verbindungen zu synchronisieren, ohne Cloud-Konto. Öffne die Weboberfläche
auf Port 8384 (hinter der Dashboard-Anmeldung) mit dem generierten Login von der Syncthing-Karte und koppel Geräte über
**Actions → Show ID**. Neue Ordner liegen standardmäßig unter **Synced folders** (diese lassen sich auf eine SD-Karte
oder ein USB-Laufwerk verschieben, wobei Berechtigungen bei FAT32/exFAT ignoriert werden); der Sync-Traffic nutzt Port 22000 und
die lokale Erkennung UDP 21027.

Installiere **filex** aus den Modulen, um Dateien vom Handy mit anderen Menschen zu teilen: Links mit
PIN, Ablaufdatum und Download-Limit, Dateianfragen für Personen ohne Konto und eigene Konten
mit Zugriff pro Ordner. Öffne die Weboberfläche auf Port 5212 mit dem Erst-Login unter
**Verbindungsdetails** auf der filex-Karte des Dashboards und ändere dieses Passwort nach der ersten Anmeldung. Freigabelinks werden aus der
öffentlichen Adresse von filex gebaut: Trage die WLAN-Adresse des Handys oder die deines Tunnels in filex unter **Admin →
Settings → General → Public address** ein. Solange sie nicht gesetzt ist, nutzt ein kopierter Link die Adresse, unter der du
filex geöffnet hast, und Links, die filex per E-Mail verschickt, zeigen auf `localhost`. Dieselben Dateien werden
über WebDAV unter `/dav/Files/` eingehängt (rclone, Cyberduck oder der Dateimanager eines Computers). Der Ordner **Files**
lässt sich auf eine SD-Karte oder ein USB-Laufwerk verschieben. WebDAV sendet das Passwort mit jeder Anfrage,
nutze es also in einem vertrauenswürdigen Netzwerk oder über einen verschlüsselten Tunnel.

## Minecraft Java Edition

Installiere **Minecraft (Paper)** auf einem 64-Bit-Handy für einen Java-Edition-Server. Wähle ein beliebiges Paper-Release
(`1.17.1` oder neuer; Homedroid installiert Java 17, 21 oder 25 automatisch), akzeptiere
[Minecrafts EULA](https://aka.ms/MinecraftEULA) auf der Modulkarte (oder setze `eula=true` im
Ordner **Minecraft** unter Dateien) und tritt der Adresse des Handys auf TCP-Port 25565 mit einem passenden
Java-Edition-Client bei. Welten und `server.properties` bleiben bei Versionswechseln erhalten. Speicher,
Spielerlimit, Online-Authentifizierung und Servername sind Einstellungen auf der Modulkarte; der Standard-Java-Heap
beträgt 1 GB. Die Standardeinstellungen bleiben einfach, und ein ausklappbares Menü **Advanced** am
Ende des Einstellungsdialogs enthält Leistungsprofile (**Low-RAM** oder **Balanced**) mit einer
Live-Lastanzeige, Sicht- und Simulationsdistanz, den Nether, Netzwerkkompression, Garbage Collector
und Entity-Dichte, ein optionales Texturpaket mit Entfernen per Fingertipp sowie das Hochladen, Umschalten oder
Löschen von Paper-`.jar`-Plugins. Paper führt Bukkit-, Spigot- und Paper-`.jar`-Plugins und Welt-Datapacks aus;
Forge- und Fabric-Mods brauchen einen modifizierten Client und werden nicht unterstützt.

## Workflow-Automatisierung (n8n)

Installiere **n8n** auf einem 64-Bit-Handy, um visuelle Workflows zu bauen, die Webhooks, APIs und Zeitpläne verbinden.
Homedroid legt das Besitzerkonto an, bevor Port 5678 geöffnet wird: Den Erst-Login (`admin@homedroid.local`
und das generierte Passwort) findest du unter **Verbindungsdetails** auf der n8n-Karte (oder **Manage** in der Handy-App),
und du änderst ihn nach der Anmeldung unter **Settings → Personal**. Nutze n8n in einem vertrauenswürdigen Netzwerk
oder mache es über **Domains** oder einen Tunnel per HTTPS erreichbar, für öffentliche Webhooks und OAuth-Callbacks.

## Flow-basierte Automatisierung (Node-RED)

Installiere **Node-RED** auf einem 64-Bit-Handy, um MQTT, HTTP, Webhooks, Zeitpläne und Geräte
in einem Flow-Editor im Browser auf Port 1880 zu verbinden. Der Editor kann Code auf dem Handy ausführen, deshalb richtet Homedroid vor dem Öffnen des Ports einen
`admin`-Login ein: Das generierte Passwort steht unter **Verbindungsdetails** auf der
Node-RED-Karte (oder **Manage** in der Handy-App). Flows, Zugangsdaten und Palette-Knoten liegen in den
Daten des Moduls und überstehen Neustarts und Updates; `settings.js` wird einmal geschrieben und nie überschrieben,
bearbeite sie also, um den Login zu ändern (`node-red admin hash-pw`). Um **Eclipse Mosquitto** zu nutzen, füge einen MQTT-Broker
unter `127.0.0.1:18830` mit Benutzer und Passwort von der Mosquitto-Karte hinzu. Das Image hat keinen
Compiler, deshalb lassen sich Palette-Knoten, die native Builds brauchen (zum Beispiel `serialport`), nicht installieren.

## Retro-Spiele (Romm) und Videoclips (Fireshare)

Installiere **Romm** auf einem 64-Bit-Handy, um eine ROM-Bibliothek mit Covern und Metadaten zu führen. Es startet
MariaDB und einen Cache neben der App, lass also etwa 2 GB frei und rechne mit dem oben genannten Speicherwert.
Lege deine Spiele im Ordner **Game library** der Karte ab (im Modul `/romm/library`), ein Ordner
pro Plattform, und starte dann einen Scan in Romm. Beim ersten Besuch wird das Administratorkonto angelegt:
Es gibt kein Standardpasswort, und Port 8095 antwortet nur in deinem Netzwerk. Anbieter für Artwork und Metadaten
(ScreenScraper, RetroAchievements, SteamGridDB, IGDB) sind optional. Romm liest
deren Schlüssel aus seinen Startwerten; Homedroid bietet dafür noch kein Eingabefeld, daher bleiben sie vorerst aus.

Installiere **Fireshare** auf einem 64-Bit-Handy, um Spielclips und Videos als Galerie mit öffentlichen
Links zu teilen. Lege die Dateien im Ordner **Video library** der Karte ab (im Modul `/videos`); Homedroid
durchsucht ihn alle 15 Minuten neu und erstellt Vorschaubilder, eine lange Bibliothek hält das Handy also eine
Weile beschäftigt. Melde dich als `admin` mit dem generierten Passwort von **Verbindungsdetails** auf der
Fireshare-Karte (oder **Manage** in der Handy-App) an und ändere es nach der ersten Anmeldung. Freigegebene
Links nutzen die Adresse, unter der du Fireshare öffnest. Erreiche es also über **Domains** oder einen Tunnel, wenn
Personen außerhalb deines Netzwerks die Links brauchen. Transkodierung bleibt aus: Dateien werden unverändert ausgeliefert.

## OpenTubeX-Sync-Server

Installiere **OpenTubeX Sync**, um die Abos, Playlists, den Verlauf und die Einstellungen von [OpenTubeX](https://github.com/OpenTubeX/OpenTubeX)
auf deinen Geräten über dein eigenes Handy synchron zu halten. Öffne in OpenTubeX **Settings → Accounts & sync**, schalte den Sync ein, stelle den Server auf die
Adresse des Handys an Port 8180 ein (zum Beispiel `http://192.168.1.20:8180`) und registriere dich. OpenTubeX
verschlüsselt synchronisierte Daten mit deiner Datenschutz-Passphrase, bevor sie das Gerät verlassen, das Handy speichert also nur
verschlüsselte Sammlungen. Jeder, der Port 8180 erreicht, kann ein Konto registrieren: Halte ihn in
deinem Netzwerk oder erreiche ihn per HTTPS über **Domains** oder einen Tunnel, was auch das Koppeln eines Geräts per
QR-Code braucht. Der Server kontaktiert zwei externe Dienste: Um kompromittierte Passwörter abzulehnen, sendet er
die ersten fünf Zeichen des SHA-1-Hashes eines neuen Passworts an Have I Been Pwned, und er prüft
die Kanal- und Videodetails, die Clients übermitteln, gegen YouTube. Die Konten-Datenbank bleibt im Datenordner des Moduls.
Bringt ein Update Datenbankänderungen mit, kopiert der Server die Datenbank zuerst nach
`db.sqlite.pre-migration-<version>` daneben.

## YouTube- und andere Video-Downloads (YTPTube)

Installiere **YTPTube** auf einem 64-Bit-Handy für eine Weboberfläche zu [yt-dlp](https://github.com/yt-dlp/yt-dlp):
Füge Links ein, wähle eine Voreinstellung, plane Kanal- oder Playlist-Aufgaben und sieh dir die Ergebnisse an oder lade sie herunter.
Öffne es unter der Adresse des Handys an Port 8480 (zum Beispiel `http://192.168.1.20:8480`). Die erste
Person, die es öffnet, legt das Administratorkonto an, tu das also direkt nach der Installation; die Karte
weist darauf hin, bis du den Hinweis schließt. Downloads landen im Ordner **Downloads**, den du unter Speicher auf
ein USB-Laufwerk oder eine SD-Karte verschieben kannst; Einstellungen und die Verlaufsdatenbank bleiben im Datenordner des Moduls.
YTPTube führt das yt-dlp aus, das in seinem festgelegten Image enthalten ist, und holt beim Start nie eine neuere Version,
daher funktioniert der Start offline und führt nur Code aus, den der Katalog festgelegt hat. Seiten ändern sich oft,
yt-dlp-Korrekturen kommen also, wenn Homedroid ein neueres YTPTube-Image festlegt: Drücke auf der Karte **Update**, wenn
sie eines anzeigt. Homedroid legt das Image per Digest fest und prüft es offline, **Up to date** bedeutet also, dass das
Image dem Katalog entspricht, nicht dass yt-dlp das neueste Release ist. Zwei Upstream-Funktionen sind ausgeschaltet, damit es schlank bleibt: der mitgelieferte YouTube-Token-Helfer und die
Konsole. YouTube-Downloads, die diesen Helfer brauchen, können fehlschlagen; das ist eine Entscheidung von yt-dlp, keine Homedroid-
Einstellung. Der Administrator kann jede yt-dlp-Option übergeben, auch solche, die Befehle ausführen, nutze also ein
starkes Passwort und halte das Modul in deinem Netzwerk oder erreiche es per HTTPS über **Domains** oder einen
Tunnel. YTPTube kontaktiert nur die Seiten, von denen du herunterlädst; es sucht nicht selbst nach Updates.

Die Dateibrowser-Aktionen von YTPTube (Umbenennen, Löschen) sind ausgeschaltet, so wie Upstream sie ausliefert; um sie zu erlauben, füge `YTP_BROWSER_CONTROL_ENABLED=true` zu `appdata/ytptube/config/.env` im Datenordner des Moduls hinzu und starte das Modul neu. Jeder, der YTPTube öffnen kann, kann dann Dateien in seinem Download-Ordner ändern.

## iSponsorBlockTV

Installiere **iSponsorBlockTV** auf einem 64-Bit-Handy (`arm64`/`amd64`), um SponsorBlock-Abschnitte
in einer YouTube-TV-App (Smart-TVs, Konsolen, Streaming-Sticks und ähnliche Clients) automatisch zu
überspringen. Es läuft als Headless-Hintergrundcontainer (`ghcr.io/dmunozv04/isponsorblocktv:v2.11.0`,
GPL-3.0, per Digest festgelegt) **ohne Weboberfläche und ohne offenen Port**: Es baut nur ausgehende
HTTPS-Verbindungen zu YouTube und SponsorBlock auf und startet keine mDNS-/SSDP-Erkennung.

Beim ersten Start wird eine Standarddatei `config.json` (Modus `0600`) im Datenordner des Moduls
(`appdata/isponsorblocktv/config/config.json`) angelegt; der Dienst wartet sauber ohne Absturzschleife,
bis ein Fernseher gekoppelt ist. So koppelst du ihn:

1. Öffne in YouTube auf dem Fernseher **Einstellungen → Mit TV-Code verknüpfen**, um den 12-stelligen Code zu erhalten.
2. Führe in der **Telefon-Shell** (SSH oder **Dashboard → Terminal → Telefon-Shell**, nicht in Alpine) folgenden Befehl aus:
   ```sh
   isponsorblocktv_pair 123-456-789-012 "Wohnzimmer-TV"
   ```
   Der Helfer tauscht den Code bei YouTube ein, speichert die erhaltene `screen_id` atomar mit Modus
   `0600` und gibt nur den TV-Namen aus (niemals `screen_id` oder Kopplungscode).
3. Wenn iSponsorBlockTV auf den ersten Fernseher wartet, erkennt es das gekoppelte Gerät innerhalb
   weniger Sekunden und startet automatisch. Nach dem Koppeln eines weiteren Fernsehers das Modul neu starten.

Standardmäßig sind `skip_count_tracking`, `mute_ads` und `skip_ads` ausgeschaltet (`false`), und die
Kategorie `sponsor` wird übersprungen. Bearbeite `config.json` im Datenordner des Moduls und starte
das Modul neu, um weitere Kategorien oder Stummschalten/Überspringen von Werbung zu aktivieren.
Speicher- und CPU-Werte (`35–65 MB`, niedrig) sind Schätzungen vor einem Benchmark auf dem Gerät.

## KI-Coding-Agent (opencode)

Installiere **opencode** auf einem 64-Bit-Handy für den [opencode](https://github.com/anomalyco/opencode)-Coding-Agenten
mit Weboberfläche. **Er bearbeitet Dateien und führt Befehle auf dem Handy aus und sendet deinen Code
an den von dir konfigurierten KI-Anbieter**, behandle den Zugriff darauf also wie eine Shell auf dem Handy.

Homedroid hat keinen Login-Proxy vor den Modulseiten, daher ist das eigene Passwort von opencode die Sperre:
Sein Server lehnt jede Anfrage ohne es ab. Homedroid erzeugt bei der Installation ein langes zufälliges Passwort
(melde dich als `opencode` an; es steht unter Verbindungsdetails, wofür du dein Dashboard-Login brauchst) und hält
es aus den Moduleinstellungen und Logs heraus. Der Server lauscht außerdem nur auf `127.0.0.1`, und die Karte
hat keinen Open-Button, sodass nichts in deinem LAN ihn direkt erreichen kann. Loopback allein ist keine Grenze:
Tailscale, Tunnel und andere Apps auf dem Handy erreichen `127.0.0.1` ebenfalls, deshalb ist das Passwort
wichtig. Erreiche ihn über die **App HTTPS addresses** der Tailscale-Karte, für opencode auf **Tailnet** gestellt,
oder über eine private Domain, und stelle ihn nie auf **Public** (Funnel).

Die Weboberfläche fragt bei der ersten Nutzung nach einem Anbieter und Schlüssel; Schlüssel bleiben im Datenordner des Moduls.
Homedroid schaltet die kostenlosen gehosteten Modelle von opencode aus (damit nichts irgendwohin gesendet wird, bis du einen
Anbieter hinzufügst), ebenso Sitzungsfreigabe, Selbst-Updates und zeitgesteuerte Automatisierungen. opencode lädt seine Modellliste weiterhin
von models.dev und spricht mit dem Anbieter, den du wählst. Sein Arbeitsordner ist **Projects**
(`/srv/opencode`), den du auf anderen Speicher verschieben kannst; dort startet er, es ist keine Sandbox,
denn er läuft als Root-Benutzer des Moduls in Alpine und kann alles erreichen, was Alpine erreichen kann. Das
Modul legt ein opencode-Release fest (geprüft gegen dessen SHA-256), und **Update** installiert das Release,
das der Katalog festlegt.

## Social-Media-Studio (BrightBean Studio)

Installiere **BrightBean Studio** auf einem 64-Bit-Handy, um Beiträge zu planen, Freigaben zu verwalten und
deine Medien über 10+ Social-Plattformen zu organisieren. Die erste Installation dauert eine Weile (etwa 450 MB, einschließlich
des Erstellens der Web-Assets). Es startet PostgreSQL, Gunicorn und einen Hintergrund-Worker
im Modul (PostgreSQL lauscht nur auf 127.0.0.1 und jede Verbindung braucht ein Passwort;
sein Unix-Socket liegt in einem privaten Verzeichnis) und legt hochgeladene Assets im Ordner **Media library** der Karte ab (im Modul
`/var/lib/brightbean-studio/media`). Melde dich als `admin@homedroid.local` mit dem generierten
Passwort unter **Verbindungsdetails** (oder **Manage** in der Handy-App) an und ändere es nach der ersten
Anmeldung. Die offene Registrierung ist zunächst aus (`SIGNUP_MODE=invite`); bearbeite `/var/lib/brightbean-studio/config/env`,
um deine öffentliche `APP_URL`, SMTP oder OAuth-Zugangsdaten der Plattformen einzutragen, wenn du es hinter
**Domains** oder einem Tunnel für OAuth-Callbacks und Webhooks erreichbar machst.

## Jellyfin, Immich und Hausautomation

Jellyfin und qBittorrent teilen sich den Media-Ordner. Abgeschlossene Downloads erscheinen in Jellyfins
Downloads-Bibliothek. Füge **Prowlarr, Radarr, Sonarr und Jellyseerr** hinzu, und das Handy betreibt den ganzen
*arr-Stack: Du fragst einen Film oder eine Serie an, und sie wird gefunden, heruntergeladen, umbenannt und in einer Filme-
oder Serien-Bibliothek in Jellyfin abgelegt. Homedroid verbindet die Apps untereinander sowie mit qBittorrent und
Jellyfin für dich. Das Web-UI-Login von qBittorrent (Benutzer `admin`) steht auf seiner Modulkarte; die Apps nutzen es
für dich. Siehe die [Anleitung zur Medienautomatisierung](docs/guides/media-automation.de.md). Indexer,
die hinter einer Cloudflare-Prüfung liegen, werden [unten](#indexer-hinter-einer-cloudflare-prüfung) behandelt.

**HolyArrs** ist eine All-in-one-Alternative zu Radarr, Sonarr, Prowlarr und Seerr. Öffne in einem
vertrauenswürdigen Netzwerk Port **6262** über die Modulkarte und erstelle sofort das Eigentümerkonto:
Der erste Besucher wird Eigentümer. HolyArrs teilt sich den Media-Ordner mit Jellyfin und qBittorrent/aria2.
Lass es nicht dieselben Ordner wie Radarr oder Sonarr verwalten, sonst können sie gegenseitig Dateien
umbenennen, ersetzen oder erneut herunterladen; nutze getrennte Ordner, den Hands-off-Modus von HolyArrs,
oder importiere und schalte danach die alten Apps aus. Homedroid aktualisiert das Programm, deshalb sind
der eigene Updater und die Update-Prüfung von HolyArrs ausgeschaltet. HolyArrs kontaktiert
`api.holyarrs.com` sofort beim Start und registriert die Installation dort, um Titel und Cover
nachzuschlagen; dieser Server zählt Installationen nach Land. Du kannst **Count this install** in
HolyArrs unter **Settings > General** ausschalten, aber erst nach diesem ersten Kontakt. Um Einstellungen
über eine Domain oder einen Hostnamen zu speichern, trage ihn zuerst unter
**Settings > Sign-in > Allowed host names** ein.

Für Musik installiere **Navidrome** in einem vertrauenswürdigen Netzwerk. Öffne Port **4533** über die
Modulkarte und erstelle sofort das Administratorkonto. Der erste Besucher kann es beanspruchen.
Lade deine Musik unter **Files → Music library (Navidrome)** hoch. Navidrome durchsucht diesen Ordner
als `/music`. Du kannst die Bibliothek auf ein anderes Volume verschieben, während Datenbank, Konten und
Cache im privaten App-Speicher bleiben. Verwende in einem Subsonic-Client dieselbe Serveradresse.
Alpine installiert FFmpeg zum Transkodieren. Externe Metadatendienste und Nutzungsberichte sind
standardmäßig deaktiviert. Die Speicherschätzung stammt aus einer kleinen Testbibliothek unter x86-64-Alpine.

Für Hörbücher und Podcasts installiere **Audiobookshelf** aus den Modulen auf einem 64-Bit-Gerät. Port
**13378** bleibt geschlossen – und eigene Domains bleiben gesperrt –, bis du das erste Administratorkonto
über **Set up login** auf der Audiobookshelf-Karte im Homedroid-Dashboard oder in der Handy-App erstellst;
danach öffnet sich Audiobookshelf auf Port **13378** in deinem Netzwerk. Öffne im Homedroid-Dashboard
**Files → Audiobook library** und lade deine Bücher nach `Audiobooks` hoch, mit einem Ordner pro
Buch. Erstelle in Audiobookshelf eine Hörbuch-Bibliothek, die auf `/media/Audiobooks` zeigt, und bei Bedarf eine Podcast-
Bibliothek, die auf `/media/Podcasts` zeigt. Füge Podcast-Feeds im
Audiobookshelf-Dashboard hinzu oder importiere sie. Kontoeinstellungen, Hörfortschritt und Metadaten bleiben beim Modul
über Neustarts und Updates hinweg erhalten. Siehe die
[Audiobookshelf-Dokumentation](https://www.audiobookshelf.org/docs/) für die Einrichtung von Bibliotheken und mobile Clients.

**Hardware-Transkodierung betrifft nur das Encoding:** H.264 und HEVC nutzen den MediaCodec-Encoder
des Handys, wo unterstützt. Dekodierung, Skalierung, eingebrannte Untertitel und HDR-Tone-Mapping
laufen weiterhin in Software. Teste dein Handy mit deinen echten Videos, bevor du einen Filmabend versprichst.

Immich sichert Fotos und Videos, mit deaktiviertem maschinellem Lernen (Gesichter und intelligente Suche).
Home Assistant unterstützt Netzwerk- und Cloud-Integrationen; die Linux-App kann nicht auf USB-
Zigbee-/Z-Wave-Funkmodule oder Bluetooth zugreifen. Homedroid installiert **Home Assistant Core** (eine Python-
Umgebung in Alpine) nur auf 64-Bit-Handys: 32-Bit-ARM hat dafür keine vorgebauten Python-Wheels,
jede Abhängigkeit müsste also auf dem Handy kompiliert werden. Home Assistant OS, Supervised und Container
brauchen eine VM, Docker oder einen Supervisor, was eine Android-App ohne Root nicht ausführen kann, daher gibt es keine Add-ons. Home Assistant
zeigt für Core einen Reparaturhinweis „nicht unterstützte Installationsmethode“; das hindert es nicht am
Laufen, und die Schaltfläche **Update** des Moduls hält es aktuell. IPCam bietet Live-Ansicht, Aufnahmen und bewegungsgesteuerte Clips.
Der Kamera-/Mikrofonzugriff muss am Handy aktiviert werden, auch nach einem Neustart erneut.

**Schließe die Ersteinrichtung sofort ab.** Bei Jellyfin, Immich, Home Assistant, Romm und Seerr legt
der Erste, der sie öffnet, das Administratorkonto an. Ihre Modulkarten zeigen einen Hinweis, bis
du ihn schließt: Installiere, öffne die App und erstelle dein Konto, bevor es jemand anderes in deinem Netzwerk
tun kann. Immich und Romm halten ihre Job-Warteschlangen (Valkey) hinter einem generierten Passwort, und Immichs
Datenbank verlangt dieses Passwort auch auf Loopback, weil andere Apps auf dem Handy und Tailnet-
Traffic `127.0.0.1` erreichen. **Vaultwarden** startet mit ausgeschalteter offener Registrierung: Erstelle dein erstes
Konto, indem du deine eigene E-Mail unter `/admin` einlädst (siehe die [Anleitung](docs/guides/vaultwarden.de.md)).
Neue AdGuard-Home-Konfigurationen begrenzen jede Client-Adresse auf 100 Abfragen pro Sekunde.

Installiere **Eclipse Mosquitto** aus den Modulen für Smart-Home-Nachrichten. Öffne **Verbindungsdetails**
auf seiner Karte oder **Manage** in der Handy-App, um Benutzername und generiertes Passwort zu bekommen. Nutze in der MQTT-Integration von Home
Assistant oder einem anderen MQTT-Client die LAN- oder Tailscale-Adresse des Handys und
Port `18830`. Der Broker verlangt Authentifizierung und behält gespeicherte Nachrichten über Neustarts hinweg.
Der Standard-MQTT-Listener nutzt reines TCP, nutze ihn also in deinem vertrauenswürdigen LAN oder verschlüsselten Tailnet.

### Indexer hinter einer Cloudflare-Prüfung

Manche Indexer zeigen eine Cloudflare-Seite „Überprüfung Ihres Browsers“. Schalte **Cloudflare solver** in den Modulen ein:
Er besteht die Prüfung mit der eigenen WebView des Handys und wird für dich als FlareSolverr-
Proxy mit Prowlarr verbunden.

- Homedroid gibt jedem Prowlarr-Indexer einmalig das Tag `flaresolverr`, weil Prowlarr den
  Proxy nur für getaggte Indexer nutzt, und dann nur, wenn eine Seite tatsächlich eine Prüfung zeigt.
- Ein später hinzugefügter Indexer wird innerhalb von etwa 15 Sekunden getaggt. Einer, dessen Tag du entfernst, bleibt, wie er ist.

> [!IMPORTANT]
> **Du fügst einen neuen Indexer hinter einer Cloudflare-Prüfung hinzu?** Prowlarr testet ihn, bevor Homedroid ihn
> taggen kann, das erste **Save** wird also mit „blocked by CloudFlare Protection“ abgelehnt. Entweder:
> 1. Drücke ein zweites Mal **Save**, ohne etwas zu ändern (dann wird gespeichert), warte etwa 15 Sekunden und
>    drücke **Test**; oder
> 2. tippe `flaresolverr` vor dem ersten Speichern in das Feld **Tags** des Formulars, dann besteht der erste Test.

Prüfungen, die einen Klick brauchen, und Seiten, die komplett blockieren, schlagen weiterhin fehl. Mehr in der
[Anleitung zur Medienautomatisierung](docs/guides/media-automation.de.md#cloudflare-solver-indexer-hinter-einer-cloudflare-prüfung).

## Hosting und Deployment von GitHub

<img src="docs/screenshots/dashboard-deploys-dark.png" width="900" alt="Homedroid-Deployments-Dashboard mit einer Build-Pipeline und ihren letzten Läufen">

Gib Homedroid eine Repository-URL, einen Branch und einen Port. Lege bei Bedarf Build-/Startbefehle und Umgebungsvariablen
fest; Apps erhalten `$PORT`. Ein fehlgeschlagener Build lässt die vorherige Version weiterlaufen.
Auto-Deploy prüft den Branch alle fünf Minuten. Das Runtime-Backend unterstützt Node.js,
Python, Go, PHP, Bun, Deno und statische Seiten.

Das Dashboard hat außerdem Seiten für verifizierte Domains und Pfad-Routen, dynamisches DNS über DuckDNS/Cloudflare,
Firewall-Regeln und Anfrage-Logs. Deploye aus ZIP-/tar-Archiven oder per CI mit Tokens pro Deployment. Hooks
funktionieren mit GitHub Actions, GitLab und CircleCI; GitHub-Push-Webhooks nutzen Signaturprüfung.
Eine `.homedroid/pipeline.json` listet Schritte nach dem Build und vor dem Start auf. Ein fehlgeschlagener Schritt
bricht das Deployment ab. Rolling Deployment und Lastverteilung richten sich an gekoppelte Cluster-Handys. Jedes
Deployment hat einen Pipelines-Tab mit Laufverlauf und Zeiten pro Schritt.

[Deploy-Hooks, Archiv-Uploads und Pipeline-Beispiele](docs/guides/deploy-hooks.de.md).
Die Lastverteilung wurde im Emulator verifiziert, nicht über zwei physische Handys hinweg.

## Lokale KI, MCP und Datenbanken

**Lokale KI:** Installiere llama.cpp und ein GGUF-Modell auf einem 64-Bit-Handy mit Android 10 oder neuer. Teste CPU und GPU, um
die schnellere zu wählen; die GPU-Unterstützung hängt von den Treibern ab. Chatte lokal oder stelle die per Schlüssel geschützte,
OpenAI-kompatible API unter `http://<phone-ip>:8090/v1` bereit. Optionale Cloud-Anbieter und geplante
Routinen können Feeds, E-Mails und den Serverzustand zusammenfassen. Lokale Inferenz bleibt auf dem Handy;
Cloud-Anfragen gehen an den Anbieter, den du wählst.

**MCP:** Assistenten wie Claude, Cursor und VS Code können Status, Logs, Deployments und
Dateien lesen. Ein separates Token schützt `/mcp`; es ist standardmäßig aus. Schreibwerkzeuge erfordern „Allow write“.
Das Dashboard-Agent-Backend nutzt dieselben Werkzeuge und hält Änderungen zur Freigabe zurück.
Die **MCP**-Seite des Dashboards hat die Schalter, Serveradressen, das Token und ein Audit-Log. Die
[MCP-Anleitung](docs/guides/mcp.de.md) enthält Client-Konfigurationen.

**Morning-Briefing-Optionen:** Das Formular einer Routine hat einen Abschnitt **Briefing options**: Artikel pro Feed (1 bis 50), Zeichen pro
Artikel (200 bis 20000), ein optionales Verarbeitungs-Timeout (30 bis 1800 Sekunden), ein Schalter zum Überspringen der Zwischenzusammenfassungen (schneller, aber ein
langer Feed wird passend zum Modell gekürzt) und bearbeitbare Prompts für den letzten Schritt und für die Zwischenzusammenfassungen. Lass einen Prompt leer,
um den eingebauten zu nutzen. Wie viel das Modell liest, folgt seiner Kontextgröße; ohne Optionen gespeicherte Routinen verhalten sich wie zuvor.

**Datenbanken:** Die Seite **Databases** listet die SQLite-Dateien deiner Apps auf, zeichnet das Schema
mit seinen Fremdschlüsseln, zeigt Zeilen und hat eine SQL-Konsole. Lesen ist der Standard; Schreiben braucht
ausdrückliche Bestätigung und wird abgelehnt, solange die zugehörige App läuft. Ein JSON-Dokumentenspeicher
liegt daneben unter **Documents**.

<p>
  <img src="docs/screenshots/dashboard-databases-dark.png" width="440" alt="Homedroid-Seite Datenbanken mit einem SQLite-Schemadiagramm aus Tabellen und Fremdschlüsseln">
  <img src="docs/screenshots/dashboard-mcp-dark.png" width="440" alt="Homedroid-MCP-Seite mit Serveradressen, Token und Schreibzugriffs-Schalter für KI-Assistenten">
</p>

## Dein eigener Mailserver

<img src="docs/screenshots/dashboard-mail-dark.png" width="900" alt="Homedroid-Mail-Seite für einen Stalwart-Mailserver auf einem alten Android-Handy, mit zu kopierenden DNS-Einträgen">

Installiere **Mail server (Stalwart)** aus den Modulen und öffne dann **Mail** im Dashboard. Ein Assistent
fragt nach deiner Domain, deinem Hostnamen und danach, wie Mail das Handy erreicht. Danach erhältst du die DNS-
Einträge (MX, SPF, DKIM, DMARC) mit Kopier-Buttons, Zustandsprüfungen, Postfächer und die IMAP-/SMTP-
Einstellungen für die Mail-Apps auf deinem Handy und Computer. Handys mit 2 GB RAM oder weniger könnten Probleme haben; Stalwart braucht
mehr Speicher als die meisten Apps hier.

Mail zu Hause zu betreiben funktioniert oft nicht, und das Handy kann den Grund nicht ändern. Die meisten Heim-
Anbieter sperren Port 25. Viele haben gar keine öffentliche Adresse (CGNAT), und Gmail und Outlook
wollen Reverse-DNS, das nur dein Anbieter setzen kann. Der Assistent bietet drei Wege: direkt,
Versand über ein Relay wie Mailgun oder Amazon SES oder Empfang über einen kleinen VPS. Ein Relay ist
die verlässliche Wahl für den Versand. Die Prüfungen laufen vom Handy aus, sende also zur Bestätigung eine echte Nachricht von
einem anderen Anbieter.
[Mailserver-Anleitung](docs/guides/mail.de.md).

## WLAN-Repeater

Das Handy kann seine Verbindung über ein eigenes WLAN-Netzwerk teilen, ohne Root. Es erstellt eine
Wi-Fi-Direct-Gruppe und betreibt einen HTTP-/HTTPS-Proxy auf Port 8282, einen SOCKS5-Proxy auf 8284 und eine PAC-
Datei auf 8283. Tritt dem Netzwerk per QR-Code bei und richte dann die Proxy-Einstellung des Geräts
auf das Handy aus, normalerweise `192.168.49.1`.

Das ist ein Proxy, kein Hotspot. Browser und die meisten Apps, die auf dem Systemnetzwerk aufbauen, funktionieren.
Spiele, Anrufe, VPN-Clients und alles, was die Proxy-Einstellung ignoriert, funktionieren nicht. Die Geschwindigkeit ist ein
Bruchteil deiner Leitungsgeschwindigkeit, weil ein Funkmodul beide Verbindungen bedient. Schalte ihn ein unter
**Einstellungen → Services & connections → Wi-Fi repeater** oder über **Modules** im Dashboard.
[WLAN-Repeater-Anleitung](docs/guides/wifi-repeater.de.md).

## Eigene Container-Images

**Modules → Add container** führt ein Linux-Image von Docker Hub, ghcr.io oder einer privaten Registry aus. Du kannst einen `docker run`-Befehl oder einen Compose-Dienst einfügen; Einstellungen, die Homedroid nicht umsetzen kann, werden als Warnungen aufgeführt.

> [!WARNING]
> Homedroid hat kein Docker. Ein Image läuft mit `proot` im Android-Konto von Homedroid und ist **nicht isoliert**: Es kann die Dateien von Homedroid lesen und ändern, auch die Daten anderer Module und gespeicherte Passwörter, den gemeinsamen Speicher und die SD-Karte lesen, sofern Homedroid das kann, und Root verwenden, falls du Homedroid Root gewährt hast. Führe nur Images aus, denen du vertraust.

- Ports müssen 1024 oder höher und frei sein. Images, die Root-Rechte, Linux-Capabilities oder ein eigenes Netzwerk brauchen, funktionieren möglicherweise nicht.
- Ein Tag wie `:latest` kann sich ändern. Homedroid vergleicht den Digest der Registry und bietet dann **Update** (und **Update all**) an. Automatische Modul-Updates überspringen deine eigenen Images, neuer Code kommt also nur, wenn du ihn anforderst. Lege `@sha256:…` fest, damit sich nie etwas ändert.
- Registries müssen HTTPS verwenden. Ein gespeichertes Registry-Passwort wird verschlüsselt auf dem Handy abgelegt und gelöscht, wenn das Image zu einer anderen Registry wechselt.
- Deine Container-Definitionen sind nicht Teil der Modul-Backups, und diese Container lassen sich nicht zwischen Handys im Cluster verschieben.

## Modul-Backups und Wiederherstellung

Homedroid kann ausgewählte Module nach Zeitplan sichern, ohne Root. Öffne **Backups** im Dashboard (oder **Einstellungen → Module
backups** am Handy), wähle einen Ordner oder ein USB-Laufwerk, die Module, eine tägliche oder wöchentliche Zeit und wie viele Backups pro
Modul behalten werden (1 bis 50), und schalte geplante Backups ein. **Back up now** startet sofort eines. Jedes Modul wird im selben
Format wie **Move** archiviert, nach `Homedroid backups/<module>/<module>-<time>.hdmove` auf dem Laufwerk. Das Modul wird nur gestoppt, solange sein eigenes
Archiv geschrieben wird; Homedroid prüft zuerst den freien Platz, zeigt das Ergebnis für jedes Modul und löscht beim Aufräumen alter Backups
nur seine eigenen Dateien in diesem Ordner.

Zum Wiederherstellen öffne die Backups eines Moduls auf derselben Seite, drücke **Restore** und tippe zur Bestätigung den Namen des Moduls ein. Homedroid prüft, dass
die Datei eines der Backups dieses Moduls ist und dass die CPU des Handys sie ausführen kann, installiert das Modul zuerst, falls es fehlt, behält den
aktuellen Zustand als `.pre-restore.hdmove`-Datei neben den Backups (wird nie aufgeräumt) und ersetzt dann die Einstellungen, die Datenbank und die
Bibliothek des Moduls. Backups sind einfache Dateien auf deinem Laufwerk, nicht verschlüsselt: Halte das Laufwerk privat. Ein Backup auf dem eigenen Laufwerk des Handys ist keine Kopie auf einem anderen Gerät.

## Modul-Startreihenfolge

Manche Module brauchen, dass ein anderes bereit ist. Ein Modul kann so eingestellt werden, dass es nach anderen startet: Es wartet beim ersten Start, bis jedes
davon Verbindungen annimmt, sodass ein Dienst, der sich beim Start verbindet, nicht mehr scheitert und neu startet. Der Katalog tut das bereits dort, wo es
nötig ist (Home Assistant startet nach Mosquitto). Um eigene hinzuzufügen, öffne die Karte eines Moduls unter **Modules** und nutze **Start order**; die
Karte zeigt dann „Starts after: ...“. Homedroid lehnt unbekannte Module und Schleifen ab. Die Reihenfolge ist nur ein Warten beim Start: Das Neustarten oder
Aktualisieren des Moduls, von dem du abhängst, startet das wartende nicht neu.

## Automatische Updates

Beide sind standardmäßig aus, unter **Einstellungen → App updates** (Dashboard oder Handy).

- **Install app updates without asking** (Android 12+) lässt Homedroid sein eigenes Update ohne den Bestätigungsbildschirm von Android
  installieren, und **Check for app updates daily** installiert dann eine neue Version selbstständig. Android wendet das nur an, wenn Homedroid die
  zu ersetzende Version installiert hat und das Update mit demselben Schlüssel signiert ist; sonst fragt es weiterhin, und das Dashboard
  zeigt „Confirm the update on the phone“. Homedroid installiert nie ein Downgrade, eine anders signierte APK oder ein Release ohne
  passende `SHA256SUMS`. Lass beide aus, um jedes Update selbst zu genehmigen.
- **Update modules automatically** führt die normale Update-Prüfung einmal täglich in einem von dir gewählten Zeitfenster aus (eine Startzeit, 1 bis 6 Stunden
  und die Tage). Sind installierte Module veraltet, führt es **Update all** aus. Es wartet, solange ein anderer Job läuft oder der Server
  gestoppt ist, und überspringt Alpine-Paket-Updates, die noch deine Bestätigung brauchen.

## Portweiterleitung

Das Handy kann einen Port an ein Gerät in deinem Heimnetz weiterleiten, ohne Root und ohne Modul: zum Beispiel
`phone:12345` an `192.168.2.2:224`, von außen erreichbar über Tailscale oder einen Cloudflare Tunnel.
Öffne **Port forwarding** in der Gruppe Network des Dashboards (oder **Einstellungen → Services & connections →
Port forwarding**) und füge bis zu 32 Regeln hinzu, jede mit einem Listen-Port, einer Zieladresse und einem Zielport,
einem Protokoll (TCP, UDP oder beides), einem Ein-/Aus-Schalter und der Angabe, wo gelauscht wird. Nur geänderte Regeln starten neu, und
jede Karte zeigt, ob sie lauscht (oder warum nicht, etwa weil ein Port bereits belegt ist), und ihre
aktiven Verbindungen.

- **Listen port:** 1024 bis 65535, keiner, der von Homedroid oder einem Modul genutzt wird, und nicht doppelt für dasselbe
  Protokoll.
- **Destination:** nur eine private Adresse: `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`,
  `169.254.0.0/16`, Tailscales `100.64.0.0/10` oder IPv6 `fc00::/7` und `fe80::/10`. Ein Hostname wird
  bei jeder Verbindung aufgelöst und muss in einen davon auflösen. Loopback und die eigenen Adressen dieses Handys
  werden abgelehnt, sodass eine Regel nie einen Dienst offenlegen kann, der nur auf dem Handy lauscht.
- **Listen on:** *All networks* (Standard); *This phone only* (127.0.0.1), was Tailscale
  in Homedroid, ein Cloudflare Tunnel oder Caddy auf dem Handy erreichen, andere Geräte in deinem WLAN dagegen
  nicht; oder *Tailscale address*, was ein Tailscale braucht, das als VPN auf dem Handy läuft (eine Schnittstelle namens
  `tailscale0` oder `tun*` mit einer 100.64.0.0/10-Adresse); das eigene Tailscale von Homedroid läuft im Userspace und hat
  keine, nutze dort also *This phone only*.
- **Firewall:** Besucher werden anhand der Firewall-Regeln beurteilt, die für **Web sites** oder **Everything** gelten
  (Regeln nur für das Dashboard gelten nicht). Regeln, die auf *This phone only* lauschen, überspringen diese Prüfung.
- **Limits:** 64 Verbindungen pro Regel und 256 insgesamt, ungenutzte Verbindungen schließen nach 5 Minuten, und
  UDP-Clients laufen nach 1 Minute ab. Nur der angemeldete Admin kann die Regeln sehen oder ändern; der
  schreibgeschützte Betrachter-Login und andere Handys in einem Cluster können sie nicht ändern.

## Netzwerkdienste und Handy-Cluster

**AdGuard Home** antwortet auf **1053**, weil Android-Apps ohne Root Port 53 nicht binden können.
Das Tailscale von Homedroid leitet Tailnet-DNS-Port 53 dorthin weiter. Lege das Handy als benutzerdefinierten Nameserver fest
und aktiviere in Tailscale „Override DNS servers“, oder nutze einen Router, der einen Upstream-DNS-
Port unterstützt. Die Oberfläche von AdGuard liegt auf 3000, hinter der Dashboard-Anmeldung.

**Battery guard** ist für ein Handy, das nie sein Ladegerät verlässt, was Akkus abnutzt und
aufbläht. Android kann das Laden ohne Root nicht stoppen, stecke das Ladegerät also in einen Smart-
Plug und gib Homedroid die zwei Webadressen, die ihn schalten (Shelly, Tasmota, ein Home-Assistant-
Webhook). Solange der Server läuft, bittet das Handy den Plug, sich beim oberen Ladestand auszuschalten
(standardmäßig 80 %) und beim unteren wieder einzuschalten (30 %). Nur diese beiden Adressen werden kontaktiert,
und Weiterleitungen werden nicht verfolgt. Die Adressen können ein Token enthalten, deshalb bleiben sie auf dem Handy: Das
Dashboard zeigt nur den Host, und um eine zu ändern, tippst du sie erneut ein. Eine Anfrage, die der Plug nicht
beantwortet, wird alle zwei Minuten wiederholt, so lange es dauert. Ein Plug, der im ausgeschalteten Zustand nicht erreichbar ist,
lässt den Akku trotzdem leerlaufen, nimm also bevorzugt einen in deinem eigenen Netzwerk. Kein Smart-Plug?
Auf einem gerooteten Handy stoppt und setzt die **Root**-Steuerung des Battery guard das Laden direkt fort (siehe die
[Root-Anleitung](docs/guides/root.de.md)). Ohne Root hält die Community-App
[SmartPlug](https://github.com/fattymango/smartplug) (MIT, nicht Teil von Homedroid) den Akku zwischen zwei
Ladeständen, indem sie die Strom-Rolle des USB-C-Anschlusses umschaltet, und sie kann als Plug für den Battery guard dienen. Die Seite
folgt der Browsersprache (Englisch, Brasilianisch-Portugiesisch, Arabisch, Russisch).

**Wake on LAN** sendet Magic Packets an gespeicherte Computer von überall, wo du das
Dashboard erreichen kannst. **Network tools** laufen auf dem Handy: Erkennung, Ping, Traceroute, DNS, nmap, HTTP-
Checks, whois und iperf3-/Internet-Speedtests. Paketmitschnitte brauchen Root und sind nicht enthalten.

**IR blaster** lässt ein Handy mit Infrarotsender (viele Xiaomi- und einige andere Android-Handys) IR-
Codes an Fernseher, Klimaanlagen und ähnliche Geräte senden, zum Beispiel aus einer Home-Assistant-Automatisierung. Er ist standardmäßig
aus und erscheint nur als verfügbar, wenn das Handy einen Sender meldet; andernfalls sagt seine Karte, das Handy habe
keinen IR-Sender. Er nutzt nur Androids `ConsumerIrManager` (die normale `TRANSMIT_IR`-Berechtigung): kein Root und keine eigenen Netzwerk-
aufrufe. Die Seite **IR blaster** des Dashboards zeigt die Trägerfrequenzen des Senders, sendet einen Testcode und
zeigt ein Home-Assistant-Snippet. Von Skripten und Home Assistant aus sendest du `POST /api/ir/transmit` mit
`Authorization: Bearer <API token>` (ein Admin-Token aus Settings → API tokens) und entweder `{"frequency": 38000, "pattern": [9000, 4500, 560, 560]}`
(Mikrosekunden, abwechselnd an und aus, beginnend mit an) oder `{"pronto": "0000 006D …"}` (ein gelernter Pronto-Hex-Code).
`GET /api/ir` meldet die Verfügbarkeit und die Frequenzbereiche. Anfragen werden streng geprüft (Frequenz innerhalb der
Bereiche des Senders oder 30–60 kHz, falls er keine meldet; 1 bis 1024 Werte von 1 bis 1.000.000 Mikrosekunden; höchstens 2 Sekunden
insgesamt) und nacheinander gesendet. Die Seite folgt der Browsersprache (Englisch, Brasilianisch-Portugiesisch, Arabisch, Russisch).
Dieses Modul wurde nur mit Unit-Tests und dem Dashboard-Mock getestet; der Emulator hat keinen IR-Sender, es
braucht also noch eine Prüfung auf einem Handy, das einen hat.

**Cluster → Add a phone** koppelt Geräte mit einem passenden Code. Wechsle zwischen Handys in einem Dashboard,
verschiebe Apps samt Daten, kopiere Dateien direkt zwischen Handys und sieh alle Kameras gemeinsam an.
Der Cluster-Traffic nutzt gegenseitiges TLS auf 8801. Gekoppelte Handys können einander steuern, schütze also
jedes Dashboard. Ein allgemeiner App-Failover erfolgt nicht automatisch.

## Root-Funktionen (optional)

Auf einem Handy mit Root über Magisk, KernelSU oder APatch kann Homedroid mehr: Module davor schützen, von Android beendet zu werden, auf den Ports 80 und 53 antworten, WLAN-Repeater-Clients ohne Proxy routen, USB-
Datenträger mit ext4, f2fs, exFAT oder NTFS einhängen, das Laden für den Battery guard direkt stoppen, den CPU-
Governor setzen, nach Zeitplan neu starten und (experimentell) Module in einer Chroot statt in proot ausführen. Alles
bleibt aus, bis du **Root features** in den Einstellungen einschaltest; Homedroid rootet nie ein Handy und liefert kein `su` mit.
Siehe [docs/guides/root.de.md](docs/guides/root.de.md).

Zum Einschalten öffne **Einstellungen → Root** am Handy (es öffnet die Root-Seite des Dashboards) oder **System → Root** im Dashboard,
lies die Erklärung und schalte **Root features** ein; dein Root-Manager fragt dann, ob Homedroid Root nutzen darf. Jede Funktion hat
ihren eigenen Schalter, und das Ausschalten macht rückgängig, was sie geändert hat. Zu beachtende Grenzen: Der Chroot-Modus führt Modul-Daemons als echter Root aus, ein
kompromittiertes Modul ist also ein kompromittiertes Handy, und Module, die System V IPC brauchen, Container-Image-Module, das Terminal, Installationen
und Deployments bleiben auf proot; Port 443 wird nicht umgeleitet; der geplante Neustart wartet auf eine Mindest-Betriebszeit und bringt den
Server nur zurück, wenn **Start on boot** an ist; die Root-Ladesteuerung des Battery guard schreibt in den Lade-Schalter deines Kernels, der
je nach Handy verschieden ist, und wenn Android Homedroid beendet, während das Laden gehalten wird, bleibt das Laden aus, bis Homedroid wieder startet oder das Handy
neu startet. Nichts davon wurde auf jedem Handy geprüft: Root-Funktionen hängen von deinem Kernel und Root-Manager ab. Nur der angemeldete Admin des Handys
kann sie ändern; andere Handys in einem Cluster und der schreibgeschützte Betrachter nicht.

## Berechtigungen

Homedroid fragt nur nach den Berechtigungen, die seine Funktionen brauchen, und erklärt jede sensible in der App
(Kamera, Mikrofon, Speicher, Akku, Vollbild, WLAN-Geräte in der Nähe und Installieren von Updates), bevor die eigene Abfrage von Android erscheint.
Du kannst **Nicht jetzt** sagen und alles andere weiter nutzen. Siehe [docs/permissions.de.md](docs/permissions.de.md)
für jede Berechtigung, was sie nutzt und wie du vermeidest, sie zu erteilen. Wenn Google Play Protect vor einem
per Sideload installierten Build warnt, siehe [docs/guides/play-protect.de.md](docs/guides/play-protect.de.md): Tippe auf **Weitere Details** und dann auf **Trotzdem installieren**,
nachdem du die `sha256sum` der APK gegen die `SHA256SUMS` des Releases geprüft hast. `UPDATE_PACKAGES_WITHOUT_USER_ACTION` ist für das
oben beschriebene optionale stille Update deklariert und bewirkt nichts, solange du diese Einstellung nicht einschaltest.

<a id="known-limitations"></a>

## Anforderungen und Einschränkungen

- Android 8.0+; ein 64-Bit-Handy wird empfohlen. Android 7.1 und älter können die APK nicht installieren und zeigen
  „Beim Parsen des Pakets ist ein Problem aufgetreten“. Plane Platz für Apps ebenso wie für Medien ein:
  Jellyfin etwa 420 MB (2 GB frei empfohlen), Immich etwa 1,6 GB und Home Assistant
  etwa 900 MB. Die Größen schwanken, wenn sich Upstream-Pakete ändern.
- Linux-Apps nutzen proot. Systemaufruf-lastige Arbeit, etwa Paketinstallation und Datenbanken,
  hat Mehraufwand. Es ist kein Ersatz für vollen Linux-Hardwarezugriff.
- Die Dashboard-CPU ist die Last der Homedroid-Prozesse. Die Temperatur ist die Akkutemperatur und
  der thermische Status, plus die CPU-Temperatur, wo das Handy sie bereitstellt.
- 32-Bit-ARM-Handys (armeabi-v7a) hatten Probleme mit Alpines Uhr-Aufrufen (#258); 2.0 enthält eine Korrektur, die auf
  einem echten 32-Bit-Handy noch nicht bestätigt ist. Melde, was du siehst.
- Akkusparer können Server stoppen. Folge der Einrichtungsanleitung, beobachte die Hitze unter Last und nutze einen
  gesunden Akku. Homedroid kann ohne Root keine Ladebegrenzung hinzufügen.
- Die lokale HTTP-Adresse des Dashboards ist unverschlüsselt. Siehe [Dashboard-HTTPS](#dashboard-https)
  für verschlüsselten Fernzugriff.
- Fernzugriff funktioniert, weil er im Userspace bleibt. Tailscale läuft mit
  `--tun=userspace-networking`, braucht also kein Root, keinen VPN-Slot und kein TUN-Gerät. ZeroTier
  kann das nicht: Sein Dienst stellt dem Host ein Netzwerk als TUN/TAP-Schnittstelle bereit, und sein
  eigenes Handbuch sagt, dass er als Root laufen muss, es sei denn, du planst nicht, Netzwerken beizutreten. Android gibt
  ein TUN-Gerät nur an eine App, die den VPN-Slot des Handys über `VpnService` belegt, was
  Homedroid nicht tut. Alpine hat außerdem nach 3.17 aufgehört, `zerotier-one` zu paketieren, und Homedroid
  nutzt Alpine 3.25, `apk add zerotier-one` findet also nichts zu installieren. Nutze Tailscale für privaten
  Zugriff oder Cloudflare Tunnel für einen öffentlichen Hostnamen.

Ein Handy eignet sich für Dateien, Medien und kleine Dienste. Ein Raspberry Pi passt besser für
GPIO, USB-Funkmodule und ein uneingeschränktes Linux-System.
[Altes Handy oder Raspberry Pi](https://homedroid.seltiv.com/compare/).

### Dashboard-HTTPS

Das Dashboard auf Port `8800` nutzt im LAN HTTP. Wenn du aus der Ferne auf Homedroid zugreifst,
nutze eine seiner HTTPS-Optionen und halte den rohen Dashboard-Port aus dem öffentlichen Internet heraus.

- **Privater Zugriff:** Aktiviere MagicDNS und HTTPS-Zertifikate in Tailscale. Öffne im
  Homedroid-Dashboard die **Settings** des Tailscale-Moduls und wähle
  **Tailnet only** für das Dashboard. Öffne die dort angezeigte HTTPS-Adresse von einem
  Gerät in deinem Tailnet.
- **Zugriff über deinen eigenen Hostnamen:** Nutze die Einrichtungsanleitung des Moduls **Cloudflare Tunnel**
  im Dashboard. Richte eine Cloudflare-Access-Richtlinie ein, bevor du
  den Hostnamen für private Dienste wie die Kamera nutzt.

## Wie es funktioniert

Android führt keine heruntergeladenen ausführbaren Dateien aus dem App-Speicher aus. Die nativen Server von Homedroid sind
als `lib*.so`-Dateien verpackt, damit Android sie in den ausführbaren Pfad für native Bibliotheken entpackt.
Linux-Apps laufen in Alpine unter proot. Container-Images werden entpackt, und ihre Prozesse laufen
unter proot; es gibt keinen Docker-Daemon.

Für Jellyfin leitet ein FFmpeg-Shim das Hardware-Encoding an ein für Android gebautes FFmpeg mit
MediaCodec um. Der Rest geht an Jellyfins eigenes FFmpeg. Patches und Build-Skripte liegen in
[`native/`](native/). Der Supervisor verwaltet Prozessgruppen, damit das Stoppen von proot
seine Kindserver nicht zurücklässt.

<img src="docs/architecture.svg" width="900" alt="Homedroid-Architektur: Android-App, native Dienste, Alpine-Apps und Web-Dashboard">

## Sicherheit

**Keine Telemetrie.** Homedroid hat keine Analyse, kein Tracking, keine Absturzberichte und keine Konten und sendet
nichts über dich, dein Handy oder deine Dateien irgendwohin. Es verbindet sich nur für
Funktionen, die du nutzt, mit dem Internet: Herunterladen von Apps und KI-Modellen, dein eigener Tunnel, Tailscale oder dynamisches DNS,
Benachrichtigungen, die du einrichtest, und die Prüfung der öffentlichen Release-Liste von GitHub auf Updates (eine einfache
Anfrage ohne Kennung). Es schaltet die Nutzungsberichte von Radarr, Sonarr, Prowlarr und Syncthing aus.

SSH akzeptiert nur öffentliche Schlüssel. Das Dashboard hat ein generiertes Passwort und ablaufende
HttpOnly-/SameSite-Sitzungen. Dieses Passwort öffnet auch das Web-Terminal, behandle es also wie einen
SSH-Schlüssel. Die Anzahl der Authentifizierungsversuche ist begrenzt; das Ändern des Passworts widerruft Sitzungen.

Die PIN-/Biometrie-App-Sperre schützt die Handy-Oberfläche, und der Android Keystore verschlüsselt gespeicherte Geheimnisse.
MCP hat ein eigenes Token und ein Aufruf-Audit-Log. Die Befehlsausführung von Desktop erfordert eine lokale Zustimmung.
Koppel nur Computer und Cluster-Handys, denen du vertraust. Andere Android-Apps können localhost erreichen, und
Traffic von Tailscale, Caddy und Cloudflare kommt ebenfalls von localhost, daher verlangt qBittorrent bei
jeder Verbindung ein Login, dieses Handy eingeschlossen. Sein zufälliges Passwort steht auf der Modulkarte (und in
`/var/lib/qbittorrent/.homedroid-webui`); der `torrent`-Helfer, Radarr, Sonarr und Prowlarr nutzen
es. Ältere Installationen erhalten ein Login, wenn qBittorrent das nächste Mal aktualisiert wird. Radarr, Sonarr und Prowlarr legen
einen Erst-Login nur an, wenn die Formular-Authentifizierung
aktiviert ist und die App kein Konto hat. Öffne **Verbindungsdetails** auf der Modulkarte im Dashboard
und ändere nach der Anmeldung das Erstpasswort in den Einstellungen der App. Bestehende Logins bleiben
erhalten.

Siehe das [Sicherheits-Review zu 0.8.5](docs/SECURITY-REVIEW-0.8.5.md),
das [Sicherheits-Review zu 0.9.0](docs/SECURITY-REVIEW-0.9.0.md) und die [Desktop-Sicherheitshinweise](desktop/README.de.md#sicherheitshinweise).

## Bauen

Benötigt JDK 17+, Go 1.23+ und das Android SDK mit NDK r27+. Die Einrichtungshelfer für Linux/macOS installieren
projektlokale Werkzeuge (derzeit JDK 21, SDK 36 und NDK 30):

```sh
tools/setup-dev.sh --ndk --go
source tools/dev.sh
native/build-all.sh
./gradlew assembleRelease
adb install app/build/outputs/apk/release/app-arm64-v8a-release.apk
```

Unter Windows wählt `tools/dev.ps1` bereits installierte projektlokale Werkzeuge aus. Native Build-Skripte akzeptieren ABI-
Argumente, zum Beispiel `native/build-ffmpeg.sh arm64-v8a`. Um mit deinem eigenen Schlüssel zu signieren, kopiere
`keystore.properties.example` nach `keystore.properties`; andernfalls nutzen lokale Builds den Debug-
Schlüssel und können kein offizielles signiertes Release aktualisieren. CI-Tags wie `v1.3.0` veröffentlichen signierte
APKs und Laufzeitarchive; der Desktop-Workflow veröffentlicht die Begleiter-Archive.

**Releasing:** Download-Links dürfen nie auf Dateien zeigen, die es noch nicht gibt, daher werden die Docs erst
auf ein Release umgestellt, wenn es vollständig ist (vier APKs, `SHA256SUMS` und die vier Desktop-Archive).

1. Führe im Release-PR `node tools/release-docs.mjs 1.0.1 --app` aus. Es ändert nur die
   App-Version, nicht einen einzigen Download-Link. Schreibe `docs/releases/v1.0.1.md`, den
   Changelog-Eintrag und die „Neuigkeiten“ der README (der Download-Abschnitt der README zeigt weiterhin das
   vorherige Release). Merge, dann pushe den Tag `v1.0.1`.
2. Die Workflows Release und Desktop bauen und laden die Dateien hoch. Jeder startet nach Abschluss die Workflows Website und
   Release docs; die Website verlinkt dann auf das neueste Release, das alle seine Dateien hat
   (`release-docs.mjs --releases ... --any` auf der Kopie, die sie bereitstellt, nichts
   committet), und bleibt bis dahin beim vorherigen Release.
3. Wenn die letzte Datei hochgeladen ist, pusht Release docs den Branch `docs/release-v1.0.1`
   und gibt einen Link zum Öffnen seines Pull Requests aus (siehe die Zusammenfassung des Laufs). Prüfe und merge ihn: Er
   stellt die Links, Labels und Daten der README und der Website um. Ein Workflow kann diesen Pull
   Request nicht selbst öffnen oder auf `main` pushen. Lokal macht `node tools/release-docs.mjs 1.0.1` dasselbe;
   es bricht ab (Exit-Code 3) und ändert nichts, solange das GitHub-Release unvollständig ist.

```sh
./gradlew testDebugUnitTest
node --test tests/*.test.cjs
cd desktop
cargo build --release
cargo test
```

Die Marketing-Website ist statisches HTML/CSS/JS in [`site/`](site/), veröffentlicht über
[GitHub Pages](.github/workflows/pages.yml) unter <https://homedroid.seltiv.com/>.
[Website-Validierung und Medienaufnahme](tools/marketing/README.md) brauchen keine npm-Abhängigkeiten.

## Mitwirken und Feedback

Der nützlichste Beitrag ist, es auf einem Handy auszuprobieren und zu berichten, was passiert ist. Nenne das
Modell, die Android-Version und den Diagnosebericht (Dashboard → Settings → Diagnostics; Passwörter, Schlüssel, Tokens, öffentliche IP-Adressen, E-Mail-Adressen und Geräte-IDs werden entfernt, lies ihn aber, bevor du ihn teilst). [`tools/bench.py`](tools/bench.py) misst dein Gerät;
der Durchsatz im Emulator ist kein Beleg für die echte WLAN-Leistung.

- 💬 [Stelle eine Frage](https://github.com/sudiptacmd/homedroid/discussions/categories/q-a) oder chatte in den [GitHub Discussions](https://github.com/sudiptacmd/homedroid/discussions).
- 🐛 [Melde einen Fehler](https://github.com/sudiptacmd/homedroid/issues/new?template=bug_report.yml).
- 📱 [Teile dein Handy](https://github.com/sudiptacmd/homedroid/discussions/categories/phones-benchmarks).
- 📦 [Wünsche dir ein Modul](https://github.com/sudiptacmd/homedroid/discussions/categories/module-requests) oder stimme für einen bestehenden Wunsch.
- 💡 [Schlage eine Funktion vor](https://github.com/sudiptacmd/homedroid/issues/new?template=feature_request.yml).
- 🌍 [Hilf beim Übersetzen](https://github.com/sudiptacmd/homedroid/discussions/categories/translations).
- 🛠️ Füge Apps zu [`apps.json`](app/src/main/assets/apps.json) hinzu, behebe einen Fehler oder verbessere die Docs.
  Beginne mit [CONTRIBUTING.md](CONTRIBUTING.md).

## Credits und Lizenz

Entwickelt von **Sudipta Goswami** und Mitwirkenden. Homedroid und Homedroid Desktop sind freie Software
unter der [GNU General Public License v3.0](LICENSE). Mitgelieferte Komponenten behalten ihre eigenen
Lizenzen; siehe [THIRD_PARTY.md](THIRD_PARTY.md). Die frühere Medien-Vorführung nutzt offene Filme der Blender
Foundation (*Sintel*, *Big Buck Bunny*, *Elephants Dream*, *Tears of Steel*),
© Blender Foundation, [CC BY](https://creativecommons.org/licenses/by/3.0/).
