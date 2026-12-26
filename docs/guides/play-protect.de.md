# Google Play Protect: warum es Homedroid markiert und was du tun kannst

Diese Anleitung richtet sich an die Maintainer. Per Sideload installierte Homedroid-Builds können Warnungen von Google Play Protect
auslösen („Von Play Protect blockiert“, „Unsichere App blockiert“ oder die Aufforderung, die App zu scannen). Diese Seite
erklärt, warum das passiert und was wir dagegen tun, ohne eine Funktion zu entfernen.

## Warum es passiert

Play Protect bewertet Apps anhand von Signalen, nicht anhand von Beweisen. Mehrere davon treffen auf Homedroid zu:

1. **Berechtigungskombination.** Kamera, Mikrofon, Start beim Booten, Vollbild-Intents, Ausnahme von der Akkuoptimierung, Installieren von Paketen und
   Zugriff auf alle Dateien in einer App wirken auf Heuristiken wie Stalkerware, obwohl
   jede einen dokumentierten, für Nutzer sichtbaren Zweck hat (siehe [../permissions.de.md](../permissions.de.md)).
2. **Heruntergeladener und ausgeführter Code.** Homedroid lädt nach der Installation proot, ein Alpine-Rootfs und Modul-
   Binärdateien herunter und führt sie aus. Alles, was Code holt und ausführt, wird genauer geprüft.
3. **Sideloading und kleine Nutzerbasis.** Eine App außerhalb von Google Play mit wenigen Installationen und ohne Historie
   hat keinen Ruf, und unbekannte Signaturidentitäten werden vorsichtig behandelt.
4. **Selbst-Update.** `REQUEST_INSTALL_PACKAGES` (genutzt von `Updater.kt`) ist ein klassisches Dropper-Signal.

Homedroid behält sein einzelnes APK und jede Berechtigung. Stattdessen legen wir offen, was passiert, dokumentieren
alles und bauen Reputation auf.

## Was die App selbst tut

Vor jeder sensiblen Berechtigung oder Sonderzugriffsanfrage (Kamera und Mikrofon, nur Kamera,
WLAN-Geräte in der Nähe, Speicher, Akkuoptimierung, Vollbild-Intent) zeigt Homedroid eine kurze
Erklärung mit **Weiter** und **Nicht jetzt**. Der Text steht in den `disclosure_*`-Strings in allen sechs
Katalogen, und die Logik, die die Erklärung auswählt, steckt in `DisclosureCore.kt`. Das Selbst-Update startet
im Web-Dashboard, das selbst keinen Handybildschirm anzeigen kann. Solange Android
„Unbekannte Apps installieren“ für Homedroid nicht erlaubt hat, zeigt der Bereich **Einstellungen → Updates** im Dashboard dieselbe Art
Erklärung (sie wird nur für Homedroids eigene Updates genutzt, gegen `SHA256SUMS` geprüft, mit demselben
Schlüssel signiert; nichts anderes wird installiert) mit einer Schaltfläche **Auf dem Handy anzeigen**. Sie bittet das Handy, die
`INSTALL_UPDATES`-Erklärung anzuzeigen und danach Androids Einstellung zu öffnen. Die Prüfung läuft lokal (`canRequestPackageInstalls()`),
ohne Netzwerk.

Das Manifest bleibt minimal: Jede Berechtigung wird genutzt (siehe die Audit-Notizen in
[../permissions.de.md](../permissions.de.md)), Berechtigungen nur für alte Android-Versionen tragen `maxSdkVersion`, interne
Komponenten sind `exported="false"`, und Backups sind aus, damit Geheimnisse nie vom Handy kopiert werden.

## Schritte für die Maintainer

### (a) Android-Entwicklerverifizierung

Google führt eine Entwicklerverifizierung für Apps ein, die außerhalb von Play auf zertifizierten Android-
Geräten installiert werden. Registriere die Entwickleridentität, dann den Paketnamen `dev.homedroid` und das
Release-Signaturzertifikat in der Android Developer Console. Einführungstermine, Kontotypen
(auch ein kostenloser Tarif für Hobbyisten und Studierende) und genaue Anforderungen ändern sich, also prüfe
Googles aktuelle Android-Entwicklerdokumentation (Suche nach „Android developer verification“),
bevor du handelst, und verlass dich nicht auf Daten, die irgendwo in diesem Repository stehen. Nutze überall dieselbe rechtliche
Identität und dieselben Kontaktdaten (GitHub, Release Notes, Console).

### (b) Den Fehlalarm melden

Reiche das Release-APK über den offiziellen Einspruchsweg in der Play-Console-Hilfe bei Google zur Analyse ein
(suche nach dem Hilfeartikel zu Play-Protect-Einsprüchen / „App von Play Protect markiert“ und dessen Formular). Gib an:
den Paketnamen, den SHA-256 des Signaturzertifikats, den APK-Hash, die GitHub-Release-URL, das Quell-
Repository und eine kurze Erklärung, dass die Berechtigungen für Kamera, Mikrofon, Boot, Vollbild, Akku und
Installation jeweils zu einer sichtbaren Funktion gehören (verlinke [../permissions.de.md](../permissions.de.md)).
Wiederhole das für jedes markierte Release; ein neuer Version Code ist eine neue Analyse.

### (c) Den Release-Schlüssel nie wechseln

Die Reputation hängt am Signaturzertifikat. Signiere in der CI (`.github/workflows/release.yml`)
mit demselben stabilen Schlüssel, signiere Releases nie lokal und ändere den Schlüssel nie, außer er ist
kompromittiert. Falls du es doch musst, kündige es an und rechne damit, Reputation und Entwickler-
verifizierung von vorn aufzubauen.

### (d) Reputation aufbauen (optional)

- Veröffentliche in einem internen oder geschlossenen Testkanal von Google Play, wodurch das Paket unter einer verifizierten Identität in Googles
  Systemen landet. Dann gelten Plays eigene Richtlinien zu Berechtigungen (Kamera, Mikrofon,
  Zugriff auf alle Dateien, Pakete installieren, Vollbild-Intent), und jede braucht ein Deklarationsformular;
  lies sie zuerst, denn manche lassen sich eventuell nicht gewähren.
- Veröffentliche bei F-Droid mit reproduzierbaren Builds und behalte die GitHub-Releases mit `SHA256SUMS` bei.
- Halte Changelog und Berechtigungsdokumentation aktuell.

### (e) Regeln für Root-Funktionen

Die optionalen Root-Funktionen sind bei unvorsichtiger Umsetzung ein Risiko für Play Protect und für das Vertrauen. Halte diese Regeln ein:

- Bündle nie `su`, Magisk, einen Root-Exploit oder Code zur Rechteausweitung im APK, in einem
  heruntergeladenen Modul oder in einem Release-Asset.
- Rufe nur eine `su`-Binärdatei auf, die der Nutzer schon installiert hat, und erst, nachdem der Nutzer die Funktion
  ausdrücklich eingeschaltet hat. Standardmäßig aus; kein Root-Probing beim Start und kein Root-Aufruf auf einem anderen Pfad.
- Zeige vor der ersten `su`-Anfrage eine Erklärung (dasselbe `disclosure_*`-Muster) und lass den Nutzer sie
  jederzeit ausschalten.
- Füge für Root keine zusätzlichen Berechtigungen und kein zweites APK hinzu.

## Nutzern Bescheid geben

Warnt Play Protect bei der Installation, können Nutzer **Weitere Details** und dann **Trotzdem installieren** wählen oder
„Apps mit Play Protect überprüfen“ vorübergehend ausschalten.

Android-9-Handys mit alter Play-Protect-Version können das APK unabhängig vom Inhalt der App markieren.
Umgehungen: Play Protect pausieren (Play Store, Profilsymbol, Play Protect, Zahnrad, „Apps mit
Play Protect überprüfen“) während der Installation, oder bei Installationen über `adb` „Apps über USB überprüfen“ ausschalten (Einstellungen,
Entwickleroptionen) oder `adb install` nach `adb shell settings put global verifier_verify_adb_installs 0` ausführen.
Prüfe den Download immer zuerst: Vergleiche `sha256sum <apk>` mit der passenden Zeile in der Datei `SHA256SUMS` des Releases. Die README verlinkt die Berechtigungsliste, damit
Leute sehen können, wofür jede Berechtigung da ist, bevor sie sich entscheiden.
