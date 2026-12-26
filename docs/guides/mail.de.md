# Dein eigener Mailserver

**Video:** [Die Einrichtung auf der Homedroid-Webseite ansehen](https://homedroid.seltiv.com/guides/mail/)

Homedroid kann [Stalwart](https://stalw.art) betreiben, einen Mailserver mit SMTP (Senden und
Empfangen zwischen Servern), IMAP und JMAP (für deine Mail-Apps) und einer Web-Verwaltung. Installiere ihn
unter **Module → Mailserver (Stalwart)** und öffne dann **Mail** im Dashboard: Ein Einrichtungs-
assistent stellt ein paar Fragen, zeigt die DNS-Einträge, die du hinzufügen musst, prüft, ob alles
stimmt, und listet die Einstellungen für die Mail-Apps auf Handy und Computer auf.

Lies den nächsten Abschnitt, bevor du anfängst. Einen Mailserver zu Hause zu betreiben, funktioniert oft nicht, aus
Gründen, die das Handy nicht ändern kann.

## Was zuerst schiefgehen kann

- **Port 25.** Andere Mailserver liefern auf Port 25 an deinen Server. Die meisten Heim-Internet-
  anbieter blockieren ihn, in eine oder beide Richtungen. Ist das bei dir so, kann Mail das
  Handy nicht direkt erreichen, und direktes Senden schlägt ebenfalls fehl.
- **Keine öffentliche Adresse.** Handys mit mobilen Daten und manche Heimanschlüsse (Carrier-Grade-
  NAT, „CGNAT“) haben keine Adresse, die das Internet erreichen kann. Portweiterleitung kann das nicht beheben.
- **Reverse DNS.** Große Anbieter (Gmail, Outlook) prüfen, ob der Reverse DNS (PTR) deiner IP-Adresse
  deinen Mailserver nennt. Das kann nur dein Internetanbieter einstellen, und Heimanbieter tun das selten.
  Ohne das landet deine Mail oft im Spam.
- **Reputation.** Heim-IP-Adressen stehen oft auf Spam-Listen, egal was du tust.
- **Verfügbarkeit.** Mail wird nur empfangen, solange das Handy an, geladen und online ist. Andere
  Server versuchen es einige Tage erneut und weisen die Nachricht dann zurück.

Wähle also die Route, die zu deiner Situation passt:

| Du hast | Nutze |
|---|---|
| Eine echte öffentliche IP, Port 25 in beide Richtungen offen und einen Anbieter, der den PTR setzt | **Direkt über meinen Heim-Internetanschluss** |
| Eine echte öffentliche IP, aber Port 25 gesperrt oder Gmail weist dich ab | **Über ein Relay senden**. Eingehende Mail kommt weiter über deinen Router. |
| Keine öffentliche IP oder Port 25 gesperrt | **Nur empfangen, über einen kleinen Server (VPS)**, plus ein Relay, wenn du auch senden willst |

Das Senden über ein Relay ist für die meisten die zuverlässigste Wahl. Transaktions-Mail-
Dienste (Amazon SES, Mailgun, Brevo, Postmark und andere) geben dir einen SMTP-Server, einen Benutzer-
namen und ein Passwort, meist mit einem kostenlosen Kontingent, das für den privaten E-Mail-Verkehr mehr als ausreicht.

Du brauchst außerdem einen **Domainnamen**, dessen DNS du bearbeiten kannst. Eine Mailadresse lautet `du@deine-domain`.

## 1. Installieren

Module → **Mailserver (Stalwart)** → Installieren. Es lädt etwa 70 MB herunter und braucht etwa
230 MB. Das Programm ist Stalwarts offizieller Build für die CPU deines Handys, auf eine Version festgelegt
und vor der Installation gegen seinen SHA-256 geprüft. Nichts läuft, bis du die
Einrichtung abgeschlossen hast.

## 2. Die Einrichtungsfragen beantworten

Dashboard → **Mail**. Du wirst gefragt nach:

- **Domain**: `example.com`.
- **Hostname**: dem Namen des Mailservers, normalerweise `mail.example.com`. Andere
  Server verbinden sich damit, und er steht im MX-Eintrag.
- **Wie Mail das Handy erreicht**: die drei Routen oben.
- **Adresse** (Direkt- und Relay-Route): deine öffentliche IP-Adresse oder ein Dynamic-DNS-Name
  (wie `myhome.duckdns.org`), wenn sich deine IP ändert. Homedroids Dynamic-DNS-Funktion kann einen
  Namen aktuell halten. Bei der VPS-Route ist das die Adresse des VPS.
- **Relay** (Relay-Route): Servername des Anbieters, Port (üblich ist 587), Benutzername und
  Passwort sowie der **SPF-Include**-Wert, den dir der Anbieter zur Veröffentlichung nennt (zum Beispiel
  `spf.mailgun.org`).
- **DMARC-Richtlinie** und **Berichtsadresse** (optional). Beginne mit `none`.

Speichern. Der erste Start legt die Datenbank an, was ein, zwei Minuten dauert. Danach zeigt die Seite
den Login der Web-Verwaltung: Benutzer `admin@deine-domain` und ein vom Server erzeugtes Passwort.
Bewahre es auf; es steht auch auf der Karte des Mail-Moduls und in `/var/lib/stalwart/admin-password`
in Alpine.

Die Web-Verwaltung liegt unter `http://<phone-ip>:8825/admin`. Die Verbindung verwendet unverschlüsseltes HTTP: Nutze sie aus deinem
Heimnetz oder über Tailscale und **leite Port 8825 nicht ins Internet weiter**.

## 3. Ports im Router weiterleiten (Direkt- und Relay-Route)

Android-Apps können keine Ports unter 1024 öffnen, daher lauscht Stalwart auf hohen Ports. Leite im
Router den Standardport auf die Adresse des Handys weiter (gib dem Handy zuerst im Router eine feste Adresse):

| Router (außen) | Handy | Wofür |
|---|---|---|
| 25 | 2525 | Mail von anderen Servern (SMTP). Zum Empfangen nötig. |
| 465 | 4650 | Senden aus Mail-Apps, TLS |
| 587 | 2587 | Senden aus Mail-Apps, STARTTLS |
| 993 | 9930 | Mail in Apps lesen (IMAP über TLS) |

Die Portweiterleitung für 465, 587 und 993 ist nur nötig, um deine Mail von außerhalb deines Zuhauses zu nutzen.
In deinem eigenen WLAN können sich Mail-Apps direkt mit der Adresse und den Ports des Handys verbinden.
Bei der VPS-Route wird zu Hause nichts geöffnet (siehe unten).

## 4. Die DNS-Einträge hinzufügen

Die Mail-Seite listet jeden Eintrag mit exaktem Namen und Wert auf, mit einem Kopieren-Button neben
jedem. Füge sie dort hinzu, wo das DNS deiner Domain verwaltet wird (dein Registrar oder ein DNS-Host). In der
Dashboard-Sprache ist „Host“ der Name relativ zu deiner Domain (`@` für die Domain selbst).

Für `example.com` mit dem Mailserver `mail.example.com` unter `203.0.113.7`:

| Typ | Host | Wert | Wofür |
|---|---|---|---|
| A | `mail` | `203.0.113.7` | Wo der Mailserver steht. Mit einem Dynamic-DNS-Namen ist das stattdessen ein CNAME darauf. |
| MX | `@` | `10 mail.example.com.` | Sagt anderen Servern, wohin sie Mail für deine Domain liefern sollen. |
| TXT | `@` | `v=spf1 mx ip4:203.0.113.7 ~all` | SPF: welche Server in deinem Namen senden dürfen. |
| TXT | `v1-rsa-…._domainkey` | `v=DKIM1; k=rsa; h=sha256; p=…` | DKIM: der Signaturschlüssel. Vom Server erzeugt. |
| TXT | `_dmarc` | `v=DMARC1; p=none` | DMARC: was Empfänger mit Mail tun, die durchfällt. |

Hinweise:

- **DKIM**-Schlüssel werden beim ersten Start des Servers erzeugt. Sagt die Mail-Seite „ausstehend“,
  starte den Server und lade sie neu. Homedroid nutzt einen 2048-Bit-RSA-Schlüssel und rotiert ihn nicht,
  weil eine Rotation neue DNS-Einträge bräuchte.
- Ein 2048-Bit-DKIM-Wert ist länger als die 255 Zeichen, die ein DNS-String fassen kann. Die meisten DNS-
  Oberflächen teilen ihn für dich, wenn du den ganzen Wert einfügst. Falls deine das nicht tut, zeigt die Seite
  den Wert in Stücken geteilt, und die Zonendatei-Zeile nutzt die Form in Anführungszeichen.
- **SPF**: Mit einem Relay lautet der Wert `v=spf1 include:<provider> ~all`. Ohne den
  Include des Anbieters fällt Mail vom Relay bei SPF durch. `~all` heißt „wahrscheinlich nicht ich“. Sobald
  Mail fließt und du ein paar DMARC-Berichte gelesen hast, kannst du es auf `-all` ändern.
- **DMARC**: Beginne mit `p=none`. Sobald deine Mail durchkommt, wechsle zu `quarantine`, dann zu
  `reject`. Eine Berichtsadresse (`rua`) braucht ein existierendes Postfach.
- Optionale Einträge: `autoconfig`- und `autodiscover`-CNAMEs helfen Thunderbird und Outlook,
  die Einstellungen zu finden, funktionieren aber nur, wenn Port 80 (und für Outlook 443 mit einem vertrauenswürdigen
  Zertifikat) das Handy erreicht, was diese Einrichtung nicht tut. SRV-Einträge sagen Apps die
  Ports. MTA-STS braucht eine HTTPS-Webseite mit vertrauenswürdigem Zertifikat. Überspringe diese, es sei denn, du
  weißt, dass du sie brauchst.
- Änderungen an Einträgen können Minuten bis Stunden dauern, bis andere Server sie sehen. Eine niedrige TTL (300)
  macht Wiederholungen schneller, während du einrichtest.

## 5. Prüfen

Drücke auf der Mail-Seite **Prüfen**. Sie untersucht:

- ob der Server läuft und jeder Port auf dem Handy antwortet,
- das TLS-Zertifikat (selbstsigniert, abgelaufen, falscher Name),
- ob diese Verbindung andere Mailserver auf Port 25 erreichen kann (Direkt-Route)
  oder das Relay,
- deine öffentliche IP-Adresse, ob der Mail-Hostname darauf führt und ob ihr Reverse
  DNS den Server nennt,
- jeden DNS-Eintrag, über öffentliches DNS abgefragt (Cloudflare, mit Google als Ausweichlösung),
  im Vergleich zu dem, was Homedroid erwartet.

Die Prüfungen laufen **vom Handy aus**, können also nicht beweisen, dass das Internet es erreichen kann. Der echte
Test ist, von einem anderen Anbieter (zum Beispiel Gmail) eine Nachricht an `du@deine-domain` zu senden und
eine von deinem Konto an diesen Anbieter. Dienste wie mail-tester.com liefern eine Zustellbarkeits-
Bewertung.

## 6. Postfächer anlegen und Mail-Apps verbinden

Füge auf der Mail-Seite ein Konto hinzu (Name und Passwort; ein erzeugtes Passwort wird einmal angezeigt).
Die Seite zeigt dann, was du in eine Mail-App eingeben musst:

| | Zu Hause (in deinem WLAN) | Von überall (Router-Weiterleitung eingerichtet) |
|---|---|---|
| Eingang (IMAP) | die Adresse des Handys, Port 9930, SSL/TLS | `mail.example.com`, Port 993, SSL/TLS |
| Ausgang (SMTP) | die Adresse des Handys, Port 4650, SSL/TLS (oder 2587, STARTTLS) | `mail.example.com`, Port 465, SSL/TLS (oder 587, STARTTLS) |
| Benutzername | die vollständige Adresse, `alice@example.com` | dieselbe |
| Passwort | das Passwort des Kontos | dasselbe |

Nutze in der App ein „IMAP“- oder „Andere“-Konto, nicht Gmail oder Exchange. Android: Gmail-App →
Weiteres Konto hinzufügen → Andere. iPhone: Einstellungen → Mail → Accounts → Account hinzufügen → Andere.
Thunderbird, K-9 Mail / Thunderbird für Android, Apple Mail und Outlook funktionieren alle.

Stalwart spricht außerdem JMAP unter `http://<phone-ip>:8825/jmap/session` für Clients, die es nutzen.

## 7. Zertifikate

Stalwart startet mit einem selbstsignierten Zertifikat, sodass Mail-Apps einmal warnen und du es akzeptierst.
Andere Mailserver akzeptieren bei der Zustellung an dich im Allgemeinen ein nicht vertrauenswürdiges Zertifikat, aber
ein vertrauenswürdiges ist besser.

Homedroid kann nicht selbst ein Let's-Encrypt-Zertifikat besorgen: Dafür braucht es Port 80 oder 443
(für Apps gesperrt) oder eine DNS-API. Um ein vertrauenswürdiges Zertifikat zu nutzen, besorge eines für
`mail.example.com` anderswo (zum Beispiel eine DNS-Challenge mit `certbot` oder `lego` auf einem Computer)
und füge Zertifikat und privaten Schlüssel in das Zertifikatsformular der Mail-Seite ein.
Stalwart startet neu, um es zu nutzen. Let's-Encrypt-Zertifikate gelten 90 Tage, wiederhole das also
vor Ablauf; die Prüfung warnt, wenn eines abgelaufen ist.

## Über ein Relay senden

Wähle „Über ein Relay senden“ und gib die SMTP-Daten des Anbieters ein. Alle Mail an andere
Domains wird dem Relay übergeben; Mail an deine eigene Domain bleibt lokal. Füge den SPF-
Include des Anbieters hinzu sowie die eigenen DKIM- und Domain-Verifizierungseinträge des Anbieters, wie er sie nennt (der
Anbieter muss wissen, dass dir die Domain gehört). Ist Port 587 des Relays in deinem
Netzwerk gesperrt, bieten viele Anbieter auch 2525 oder 465 an.

## Über einen VPS empfangen (keine Portweiterleitung zu Hause)

Ein VPS mit öffentlicher IP nimmt Mail auf Port 25 an und reicht sie über eine private
Verbindung an das Handy weiter. Tailscale (in Homedroid eingebaut) ist am einfachsten. Auf dem VPS, ebenfalls mit Tailscale:

```sh
socat TCP-LISTEN:25,fork,reuseaddr TCP:<phone-tailscale-ip>:2525
```

Trage die Adresse des VPS im Assistenten ein (damit A-Eintrag und SPF passen) und lass den Mail-
Hostnamen auf den VPS zeigen. Hinweise:

- Der VPS braucht Port 25 offen in der Firewall seines Anbieters. Manche VPS-Anbieter sperren ihn, bis
  du darum bittest.
- Einfaches Weiterleiten verbirgt die Adresse des Absenders: Stalwart sieht den VPS als Absender, wenn es
  SPF und den Reverse DNS prüft. HAProxy mit dem PROXY-Protokoll behält die echte Adresse;
  füge dann die Adresse des VPS in der Web-Verwaltung zu Stalwarts vertrauenswürdigen Proxy-Netzwerken hinzu
  (in den Netzwerkeinstellungen; suche nach trusted proxy networks). Ohne das wirkt mehr deiner eingehenden Mail
  auf den Spamfilter verdächtig.
- Zum Senden braucht es ein Relay oder einen VPS, der auch im Namen des Handys sendet. Der Assistent akzeptiert
  in diesem Modus ein Relay.

## Akku, Verfügbarkeit und Backups

- Der Server läuft, solange Homedroids Server läuft. Lass das Handy laden, mit
  ausgeschalteter Akkuoptimierung für Homedroid, und gib ihm eine feste Adresse in deinem Netzwerk.
  Stalwart braucht merklich mehr Arbeitsspeicher als die meisten anderen Apps hier (Datenbank, Spamfilter und
  Weboberfläche); Handys mit 2 GB RAM oder weniger können Probleme bekommen.
- Beim ersten Start lädt Stalwart seine Weboberfläche und einige Spam- und Standortdaten
  aus dem Internet, daher erscheint die Web-Verwaltung eine Minute nach dem Öffnen der Ports.
- Alles liegt in `/var/lib/stalwart` in Alpine (`files/alpine/var/lib/stalwart` in
  den Daten der App): die Datenbank (`data/stalwart.db`, mit deiner Mail), `etc/config.json`,
  deine Einrichtung in `setup/` und das Admin-Passwort. Nichts kopiert es für dich anderswohin. Für ein
  Backup schaltest du das Modul in Module aus (damit die Datenbank ruht), kopierst diesen Ordner
  vom Handy (SFTP funktioniert) und schaltest es wieder ein. Mach das regelmäßig; ein Handy kann kaputtgehen.
  Der Speicherort der Mail lässt sich mit der Speicher-Einstellung des Moduls auf eine SD-Karte oder ein USB-Laufwerk verlegen.

## Ports

| Zweck | Handy-Port | Öffentlicher Port | Hinweise |
|---|---|---|---|
| SMTP, Mail von anderen Servern | 2525 | 25 | Unverschlüsselt, Upgrade per STARTTLS |
| Submission, STARTTLS | 2587 | 587 | Braucht Login |
| Submission, TLS | 4650 | 465 | Braucht Login |
| IMAP, TLS | 9930 | 993 | Braucht Login |
| Web-Verwaltung, JMAP, Autoconfig | 8825 | 80 (optional) | Einfaches HTTP; im eigenen Netzwerk lassen |

Diese vermeiden die Ports, die Homedroid und seine anderen Apps nutzen (8080, 8800, 8801, 8443, 8022,
3000, 8096, 8081, 8123, 2283, 8282 bis 8284).

## Fehlerbehebung

- **Die Mail-Seite sagt, der Server sei nicht bereit.** Sieh dir Logs → stalwart an. Der erste Start
  kann auf langsamen Handys mehrere Minuten dauern.
- **„Applying the mail settings failed“** im Log: Die Einrichtung konnte nicht angewendet werden.
  Sende die Nachricht danach an einen Fehlerbericht.
- **Mail von Gmail kommt nie an.** Prüfe, dass MX und A-Eintrag auf deine Adresse auflösen,
  dass Port 25 auf 2525 weitergeleitet wird und dass dein Anbieter 25 nicht blockiert.
- **Deine Mail landet im Spam oder wird abgewiesen.** Sieh dir die DNS-Prüfungen (SPF, DKIM, DMARC) und
  die Reverse-DNS-Prüfung (PTR) an. Ein Relay ist die verlässliche Lösung.
- **Admin-Passwort verloren.** Es steht in `/var/lib/stalwart/admin-password` in Alpine und
  auf der Mail-Seite.
- **Neu anfangen.** Module → Mailserver → Daten löschen entfernt Mail und Einstellungen.

## Für Skripte

Die API des Dashboards (gleicher Login wie der Rest, `Authorization: Bearer <API token>`, ein Admin-Token aus Settings → API tokens):

- `GET /api/mail` Status, Ports, Admin-Login, gespeicherte Antworten, Modi und Einschränkungen
- `POST /api/mail/setup` die Antworten des Assistenten
- `GET /api/mail/dns` die DNS-Einträge
- `POST /api/mail/check` die Gesundheitsprüfungen
- `GET /api/mail/clients?user=alice` Einstellungen für Mail-Apps
- `GET`, `POST /api/mail/accounts`, `POST /api/mail/accounts/<id>/password`,
  `DELETE /api/mail/accounts/<id>`
- `POST /api/mail/certificate` ein PEM-Zertifikat und privater Schlüssel
