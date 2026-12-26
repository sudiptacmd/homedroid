# WLAN-Repeater

**Video:** [Die Einrichtung auf der Homedroid-Webseite ansehen](https://homedroid.seltiv.com/guides/wifi-repeater/)

Das Handy kann seine Internetverbindung über ein eigenes WLAN mit anderen Geräten teilen,
ohne Root. Es nutzt dafür eine Wi-Fi-Direct-Gruppe und einen eingebauten Proxy, ist also kein echter Repeater und kein
Hotspot: Geräte, die dem Netzwerk beitreten, müssen so eingestellt werden, dass sie das Handy als Proxy nutzen.

## Warum ein Proxy

Android erlaubt nur Apps mit besonderen Rechten, eine Verbindung weiterzuleiten oder zu teilen (der System-
Hotspot oder Root). Homedroid ist eine gewöhnliche App. Es kann aber ein WLAN-Netzwerk erstellen
(Wi-Fi Direct), auf der Adresse dieses Netzwerks lauschen und Datenverkehr stellvertretend für die Clients weiterleiten.
Ein Gerät, dessen Proxy-Einstellung auf das Handy zeigt, kommt darüber ins Internet.

## Was du brauchst

- Android 10 oder neuer und ein Handy mit Wi-Fi Direct (fast alle haben es).
- Das Handy sollte mit dem WLAN verbunden sein (oder mobile Daten haben), damit es etwas zu teilen gibt.
  Die meisten Handys können die Gruppe hosten und gleichzeitig mit ihrem eigenen WLAN verbunden bleiben.
  Einige trennen ihr WLAN, wenn die Gruppe startet; dann kann der Repeater nur mobile Daten
  anbieten. Die Seite zeigt wenige Sekunden nach dem Start, was zutrifft.
- Berechtigung: **Geräte in der Nähe** ab Android 13, **Standort** bei älteren Versionen.
  Android verlangt das, um ein WLAN-Netzwerk zu erstellen. Homedroid nutzt deinen Standort nicht.
- Der laufende Homedroid-Server. Der Repeater startet und stoppt mit ihm und kommt nach einem Neustart
  wieder.

## Einschalten

Am Handy: **Einstellungen → Dienste & Verbindungen → WLAN-Repeater**. Beim ersten Mal
fragt Android nach der Berechtigung. Die Zeile **Repeater-Netzwerk** darunter zeigt Netzwerk-
name, Passphrase und Proxy-Adresse.

Oder im Dashboard: **Module → WLAN-Repeater**. Das Dashboard kann die
Berechtigung nicht selbst anfragen; fehlt sie, erteile sie zuerst in den Einstellungen des Handys.

Einstellungen (im Dashboard oder über die API unten): der Netzwerkname (er beginnt immer mit
`DIRECT-xy-`, was Android verlangt; der Standard ist `DIRECT-hd-Homedroid`), die
Passphrase (eine zufällige wird für dich erzeugt), das Band (automatisch, 2,4 GHz oder 5 GHz) und
ob Clients auch andere Geräte in deinem Heimnetz erreichen dürfen (standardmäßig aus).

## Ein Gerät verbinden

1. Tritt dem auf der Seite genannten WLAN-Netzwerk mit der Passphrase bei oder scanne den QR-Code (der
   Code enthält `WIFI:T:WPA;S:<name>;P:<passphrase>;;`).
2. Stelle den Proxy des Geräts ein. Die Adresse des Handys in seinem Netzwerk ist normalerweise `192.168.49.1`;
   die Seite zeigt die tatsächliche Adresse.

| | |
|---|---|
| HTTP- und HTTPS-Proxy | `192.168.49.1`, Port **8282** |
| SOCKS5-Proxy | `192.168.49.1`, Port **8284** |
| Automatische Konfiguration (PAC) | `http://192.168.49.1:8283/proxy.pac` |

**Android**: WLAN-Einstellungen → das Netzwerk → Erweitert → Proxy → Manuell oder Proxy-Autokonfiguration
mit der PAC-Adresse. Wenn Android warnt, dass das Netzwerk kein Internet hat, wähle „Verbunden bleiben“.

**iPhone und iPad**: Einstellungen → WLAN → (i) neben dem Netzwerk → Proxy konfigurieren → Manuell
(Server und Port, Authentifizierung aus) oder Automatisch (die PAC-Adresse).

**Windows 11**: Einstellungen → Netzwerk & Internet → Proxy → Manuelle Proxyeinrichtung → Einrichten oder
ein Setupskript mit der PAC-Adresse nutzen.

**macOS**: Systemeinstellungen → Netzwerk → WLAN → Details → Proxys. Schalte Web-Proxy (HTTP)
und Sicherer Web-Proxy (HTTPS) mit Adresse und Port ein oder die automatische Proxy-Konfiguration.

**Linux (GNOME)**: Einstellungen → Netzwerk → Netzwerk-Proxy → Manuell (HTTP, HTTPS und SOCKS) oder
Automatisch mit der PAC-Adresse. Für die Kommandozeile: `export http_proxy=http://192.168.49.1:8282
https_proxy=http://192.168.49.1:8282` oder `curl --socks5-hostname 192.168.49.1:8284 <url>`.

**Firefox** hat eine eigene Einstellung (Einstellungen → Netzwerk-Einstellungen) und kann SOCKS5 mit
„Proxy-DNS bei Verwendung von SOCKS v5“ nutzen.

## Was angezeigt wird

Verbundene Geräte, die Anzahl der Verbindungen und die in jede Richtung weitergeleiteten Bytes.
Das steht im Dashboard (Module → WLAN-Repeater) und in `GET /api/repeater`.

## Ehrliche Grenzen

- **Nur Proxy.** Apps, die dem System-Proxy folgen, funktionieren (Browser, die meisten Apps auf Basis der
  System-Netzwerkfunktionen). Viele tun das nicht: Spiele, Sprach- und Videoanrufe, manche Streaming-Apps,
  VPN-Clients und Apps, die die Proxy-Einstellung ignorieren. Sie zeigen „Kein Internet“.
- **UDP.** Der HTTP-Proxy transportiert nur TCP. UDP (manche Spiele, Anrufe, HTTP/3 und QUIC,
  DNS zu eigenen Servern) funktioniert nur bei Apps, die den SOCKS5-Proxy und dessen UDP-
  Unterstützung nutzen. Die meisten Browser wechseln von selbst von QUIC auf normales HTTPS.
- **Geschwindigkeit.** Das eine WLAN-Funkmodul des Handys bedient seine eigene Verbindung und die Gruppe. Rechne mit einem
  Bruchteil der Leitungsgeschwindigkeit, und mit weniger bei mehreren Geräten. Das 5-GHz-Band ist schneller,
  wenn das eigene WLAN des Handys ebenfalls 5 GHz nutzt; manche Handys können die Gruppe nur auf demselben
  Kanal wie ihre eigene Verbindung betreiben.
- **Handys unterscheiden sich.** Manche Handys können nicht beides gleichzeitig, beschränken die Gruppe auf 2,4 GHz oder
  brauchen eingeschalteten Standort, um das Netzwerk zu erstellen. Android kann die Gruppe auch selbst
  schließen (eine andere App nutzt Wi-Fi Direct, WLAN ausgeschaltet); Homedroid versucht es dann
  alle paar Sekunden erneut, höchstens einmal pro Minute.
- **Akku und Hitze.** Lass das Handy laden.
- **Sicherheit.** Die WLAN-Passphrase ist die einzige Zugriffskontrolle: Wer sie hat, kann den Proxy nutzen.
  Die Proxys lauschen nur auf der Adresse der Gruppe, nicht in deinem Heim-WLAN. Standardmäßig
  lehnen sie Ziele in deinem Heimnetz, die eigenen Dienste dieses Handys und
  alles Private ab, sodass ein Gast ins Internet kommt, aber nicht an dein NAS oder das Dashboard. Der
  Proxy protokolliert nicht, welche Seiten besucht werden. Der Datenverkehr zwischen Client und Handy wird
  vom WLAN verschlüsselt; der Verkehr zu reinen HTTP-Seiten ist darüber hinaus nicht verschlüsselt.
- **Namen.** Der Proxy löst Namen für die Geräte auf, die ihn nutzen. Alles, was den Proxy nicht nutzt,
  kann in diesem Netzwerk eventuell keine Namen auflösen.

## Für Skripte

`GET /api/repeater` liefert den Status. `POST /api/repeater` mit `{"enabled": true}` schaltet ihn
ein oder aus und akzeptiert `name`, `passphrase`, `band` (`auto`, `2.4`, `5`), `allowLan` und
`"regenerate": true` für eine neue Passphrase.
