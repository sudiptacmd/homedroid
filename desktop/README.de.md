# Homedroid Desktop

Ein kleines Begleitprogramm (eine statische Binärdatei, etwa 1 MB, keine Laufzeitumgebung, kein Async-Framework), das
deinen Computer mit deinem Homedroid-Handy verbindet:

- **Webcam**: Die Kamera des Handys wird zur Webcam. Unter Linux speist sie ein `v4l2loopback`-Gerät,
  unter Windows 11 eine virtuelle Kamera (Beta), und überall wird sie als MJPEG-
  Netzwerkkamera unter `http://127.0.0.1:8891/stream` für OBS und Co. bereitgestellt.
- **MacroPads**: Tasten auf dem Handy lösen Hotkeys und Medientasten aus, tippen Text, öffnen Dateien und
  URLs, starten Programme und (wenn du es erlaubst) führen Befehle auf dem Computer aus.

Der Computer verbindet sich immer **mit dem Handy** (unverschlüsseltes HTTP über den Dashboard-Port 8800). Daher ist am Computer keine
Firewall-Abfrage nötig. Nutze Tailscale, wenn du es von unterwegs brauchst. Das Übertragungs-
format steht in [`docs/desktop-protocol.md`](../docs/desktop-protocol.md).

## Installieren

Lade `homedroid-desktop-<version>-<platform>` von der
[GitHub-Releases](https://github.com/sudiptacmd/homedroid/releases)-Seite herunter (Linux x86_64/aarch64
statisch, Windows x86_64, macOS universal) und entpacke es.

Prüfe den Download, bevor du ihn ausführst. `SHA256SUMS-desktop.txt` im selben Release listet die
Prüfsumme jedes Archivs, und jedes Archiv hat eine signierte Build-Herkunft (Provenance) von GitHub,
die zeigt, dass es vom Desktop-Workflow dieses Repositorys gebaut wurde (benötigt die
[GitHub CLI](https://cli.github.com)):

```sh
sha256sum -c --ignore-missing SHA256SUMS-desktop.txt
gh attestation verify homedroid-desktop-*-linux-x86_64.tar.gz --repo sudiptacmd/homedroid
```

Unter Windows liefert `Get-FileHash homedroid-desktop-*.zip` die Prüfsumme zum Vergleichen. Die
Programmdateien selbst sind nicht code-signiert (dafür wäre ein kostenpflichtiges Zertifikat nötig),
deshalb warnen Windows SmartScreen und macOS Gatekeeper beim ersten Start trotzdem; die oben genannte
Provenance ist das, was sie mit diesem Quellcode verbindet.

Unter Linux/macOS:

```sh
tar xf homedroid-desktop-*-linux-x86_64.tar.gz
./homedroid-desktop
```

Ohne Argumente startet es die lokale Steuerseite unter <http://127.0.0.1:8891> (und öffnet sie in
deinem Browser), auf der du den Computer koppeln, die Webcam starten, Kamera, Auflösung und Bildrate wählen, Befehle erlauben,
eine Live-Vorschau sehen und die letzten MacroPads-Aktionen einsehen kannst.

## Koppeln

Öffne am Handy **Desktop** und tippe auf **Computer koppeln**; es zeigt einen sechsstelligen Code, der fünf
Minuten gültig ist. Nutze dann entweder die Seite oben oder:

```sh
homedroid-desktop pair 192.168.1.20 123456      # Standardport: 8800
homedroid-desktop run                           # MacroPads
homedroid-desktop webcam --camera back --size 1280x720 --fps 30 --quality 80 [--mirror]
homedroid-desktop status                        # Verbindung, Bildrate, Latenz, virtuelle Kamera
homedroid-desktop unpair                        # Kopplung auf diesem Computer löschen
```

`webcam` und `run --webcam` starten auch MacroPads und die lokale Seite. `--no-browser` verhindert, dass die Seite
einen Browser öffnet, `--dry-run` prüft und protokolliert MacroPads-Aktionen, ohne sie auszuführen.
Entferne den Computer am Handy, um sein Token zu widerrufen.

Die Konfiguration (Token, Adresse, „Befehle erlauben“) ist eine JSON-Datei mit Modus 0600:
`~/.config/homedroid-desktop/config.json` (`$XDG_CONFIG_HOME` wird beachtet) oder
`%APPDATA%\Homedroid\desktop.json` unter Windows. `"allowCommands": false` und
`"askBeforeCommands": true` sind der Standard.

## Linux-Webcam (v4l2loopback)

Installiere das Kernelmodul und erstelle dann ein Gerät:

```sh
# Debian / Ubuntu            sudo apt install v4l2loopback-dkms
# Fedora (RPM Fusion)        sudo dnf install akmod-v4l2loopback
# Arch                       sudo pacman -S v4l2loopback-dkms linux-headers
sudo modprobe v4l2loopback exclusive_caps=1 card_label="Homedroid Camera"
```

Um es bei jedem Start zu laden: `echo v4l2loopback | sudo tee /etc/modules-load.d/v4l2loopback.conf`
und `echo 'options v4l2loopback exclusive_caps=1 card_label="Homedroid Camera"' | sudo tee
/etc/modprobe.d/v4l2loopback.conf`. Das erste gefundene Loopback-Gerät wird genutzt (`--device
/dev/videoN` wählt eines aus). Die Einzelbilder werden auf dem Computer aus JPEG dekodiert und als YUYV geschrieben. Kommen Bilder schneller an,
als sie verarbeitet werden, bleibt nur das neueste erhalten (keine Warteschlange). Ohne das
Modul funktionieren Vorschau und `/stream` weiterhin, und `status` sagt, wie man es behebt.

## MacroPads-Eingabe-Backends

- **X11**: XTEST über einen reinen Rust-X11-Client. Unicode-Text funktioniert, indem kurz ein freier
  Keycode umbelegt wird.
- **Wayland / kein X**: `/dev/uinput` (eine virtuelle Tastatur und Maus). Dein Benutzer braucht Zugriff:

  ```sh
  sudo modprobe uinput
  echo 'KERNEL=="uinput", SUBSYSTEM=="misc", GROUP="input", MODE="0660"' | sudo tee /etc/udev/rules.d/70-homedroid-input.rules
  sudo udevadm control --reload-rules && sudo udevadm trigger
  sudo usermod -aG input $USER      # danach ab- und wieder anmelden
  ```

  uinput gibt ASCII-Zeichen direkt ein; andere Zeichen werden über die GTK/IBus-Hexadezimaleingabe `Strg+Umschalt+U` eingegeben.
  `mouse` `move` arbeitet hier mit relativen Bewegungen (ein virtuelles Gerät kennt die Bildschirmposition nicht).
- **Windows**: `SendInput` (Unicode-Text mit `KEYEVENTF_UNICODE`, `VK_MEDIA_*`/`VK_VOLUME_*`).
  In Fenstern mit erhöhten Rechten kann es keine Eingaben vornehmen, sofern Homedroid Desktop nicht ebenfalls mit erhöhten Rechten läuft.
- **macOS**: CoreGraphics-Ereignisse (erteile *Bedienungshilfen* in den Systemeinstellungen, und erneut nach dem
  Ersetzen der Binärdatei). Medien- und Lautstärketasten drücken die Hardware-Medientasten, sodass alles, was
  gerade läuft, reagiert. Die MacroPad-Tasten werden mit PC-Tastenkombinationen belegt und auf dem Mac übersetzt: Strg+… wird zu
  Cmd+… (Strg+Tab bleibt, Strg+←/→/Rücktaste werden zu Option+…), Meta+L sperrt (Strg+Cmd+Q),
  Meta allein öffnet Spotlight, Druck entspricht Cmd+Umschalt+3, Alt+F4 ist Cmd+Q, Alt+Tab ist Cmd+Tab.
  Tastenkombinationen, die bereits Meta (Cmd) nutzen, werden wie geschrieben gesendet. Einzelne Zeichen werden als Tasteneingabe gesendet. Daher funktioniert das mit jedem Tastaturlayout,
  auch mit den Tottasten von US International.

`mouse` `move` verwendet unter X11, Windows und macOS absolute Bildschirmkoordinaten in Pixeln.

## Virtuelle Kamera unter Windows 11 (Beta)

`homedroid-desktop.exe` und `homedroid_vcam.dll` (eine COM-Media-Source für
`MFCreateVirtualCamera`) liegen im Windows-Zip. Lege beide Dateien in denselben Ordner und führe den Befehl **einmal in einer
Eingabeaufforderung mit Administratorrechten** aus:

```bat
homedroid-desktop.exe install-camera
homedroid-desktop.exe webcam
```

„Homedroid Camera (Windows Virtual Camera)“ erscheint dann für Windows-Apps, solange die Webcam läuft,
mit 1280x720 und 30 fps (skaliert und mit schwarzen Balken aufgefüllt). Sie bietet zuerst NV12 und Bottom-up-RGB32; Apps,
die DirectShow nutzen (wie OBS), sehen über die Windows-Brücke auch YUY2. Windows lädt die Kamera in seinen Frame-Server-Dienst. Daher teilt der Begleiter die Bilddaten über einen gemeinsam
genutzten Speicherbereich, auf den nur dein Benutzerkonto und dieser Dienst zugreifen können. Getestet unter Windows 11 mit WinRT-, Media-Foundation- und DirectShow-Anwendungen. Teams und Zoom selbst
wurden noch nicht getestet; melde bitte auftretende Probleme.
**Windows 10** hat keine Virtual-Camera-API: Nutze die Stream-URL in OBS und starte OBS' eigene
*virtuelle Kamera*.

## macOS

macOS erlaubt virtuelle Kameras nur als signierte Systemerweiterung, was dieses Projekt
nicht bietet. Nutze `http://127.0.0.1:8891/stream` als Browser-/Medienquelle in OBS und aktiviere dort
*Virtuelle Kamera starten*. MacroPads funktioniert (siehe oben).

## OBS / jeder MJPEG-Verbraucher

Starte die Webcam und füge dann eine **Medienquelle** (*Lokale Datei* abwählen) oder **Browser**-Quelle mit
`http://127.0.0.1:8891/stream` hinzu oder öffne sie in VLC/ffplay/einem Browser-`<img>`.

## Sicherheitshinweise

- Die lokale Seite und `/stream` sind **ausschließlich an 127.0.0.1 gebunden**. Anfragen, die den Zustand verändern,
  benötigen ein zufälliges Token pro Lauf (in die Seite eingebettet) und einen passenden `Origin`-Header. Die Seite hat eine strikte CSP, und
  der Host-Header wird geprüft.
- Das Handy-Token wird mit Dateiberechtigung 0600 gespeichert; auf dem Handy selbst liegt nur der SHA-256-Hash.
- Die Verbindung zum Handy verwendet unverschlüsseltes HTTP, genau wie das Dashboard. Kopple und nutze den Desktop-Begleiter
  daher nur in einem vertrauenswürdigen Netzwerk oder über Tailscale.
- Aktionen vom Typ `command` und `launch` sowie `open` für alles außer einem `http(s)`-Weblink werden
  abgelehnt, solange **Befehle erlauben** lokal nicht aktiviert ist; das Handy kann diese Einstellung nicht
  ändern. Ist sie aktiviert, fragt trotzdem jede Aktion zuerst auf diesem Computer nach (**Auf diesem
  Computer vor jedem Befehl fragen**, standardmäßig an): Ein Dialog nennt das Handy und was es ausführen
  will, die Vorauswahl ist Ablehnen. Keine Antwort innerhalb einer Minute, eine Anfrage mit mehr als
  1000 Zeichen (zu lang, um sie vollständig zu zeigen) oder kein Dialogprogramm unter Linux (`zenity`
  oder `kdialog`; bei `kdialog` wähle **Allow** in der Liste) führen ebenfalls zur Ablehnung. Unter Windows
  bleibt der Dialog offen, eine Antwort nach einer Minute wird aber ignoriert. Solange ein Dialog offen ist,
  werden die übrigen Aktionen des Handys abgelehnt, und das Handy selbst hört nach 10 Sekunden auf zu
  warten, obwohl eine später erlaubte Aktion trotzdem ausgeführt wird. Schalte das Nachfragen nur aus,
  wenn niemand außer dir das gekoppelte Handy benutzen kann.
- Tasten-, Text- und Mausaktionen sind immer erlaubt und können alles, was eine Person an der Tastatur
  kann, auch ein Terminal öffnen und darin tippen. **Befehle erlauben** schränkt sie nicht ein, kopple
  also nur dein eigenes Handy.
- Alle vom Handy empfangenen Daten werden vor der Verwendung geprüft (Tastennamen, Längen, Größen, Verschachtelung und Verzögerungen).
  Fehlerhafte Eingaben führen zu einer negativen Bestätigung, niemals zu einem Panic.

## Aus dem Quellcode bauen

```sh
cd desktop
cargo build --release              # benötigt einen C-Linker für das Host-Ziel, z. B. gcc
```

Auf einem Rechner ohne C-Compiler (statische Linux-Binärdatei):

```sh
rustup target add x86_64-unknown-linux-musl
RUSTFLAGS="-C linker=rust-lld -C link-self-contained=yes" \
  cargo build --release --target x86_64-unknown-linux-musl
```

Windows: `cargo build --release --workspace` (MSVC) erzeugt `homedroid-desktop.exe` und
`homedroid_vcam.dll`. Tests: `cargo test` (Parser, Tastennamen, JPEG zu YUYV, Konfiguration, Aktions-
validierung). `tests/mock_phone.py` simuliert ein Handy für manuelle Ende-zu-Ende-Tests:

```sh
python3 tests/mock_phone.py &                         # Kopplungscode 123456 auf 127.0.0.1:18800
homedroid-desktop pair 127.0.0.1:18800 123456
homedroid-desktop webcam --no-browser --dry-run
```

## Lizenz

GPL-3.0-only, wie der Rest von Homedroid.
