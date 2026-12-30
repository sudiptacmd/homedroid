# Root-Funktionen

Zusätzliche Funktionen für Handys mit Root über Magisk, KernelSU oder APatch. Alles ist **standardmäßig aus**.
Homedroid rootet nie ein Handy, liefert nie eine `su`-Binärdatei mit und führt nie `su` aus, bis du
die **Root-Funktionen** einschaltest (Handy: Einstellungen → Root; Dashboard: System → Root). Beim Einschalten fragt
dein Root-Manager, ob Homedroid Root nutzen darf.

Jede Funktion hat einen eigenen Schalter. Wird eine Funktion ausgeschaltet, macht das ihre Änderungen rückgängig; wird der Hauptschalter
ausgeschaltet, werden zuerst alle Funktionen rückgängig gemacht. Root-Funktionen lassen sich nur am Handy selbst oder über
das eigene Dashboard ändern, nie von einem anderen Handy in einem Cluster aus, und der schreibgeschützte Viewer-Login sieht sie nicht.

| Funktion | Was sie tut | Beim Ausschalten rückgängig gemacht |
| --- | --- | --- |
| Module am Leben halten | Hebt das Phantom-Prozess-Limit von Android 12+ auf, setzt Homedroid auf die Ausnahmeliste der Akkuoptimierung, erlaubt Hintergrundbetrieb und legt die App in den Standby-Bucket „aktiv“. Das Dashboard zeigt auch die entsprechenden `adb`-Befehle für Handys ohne Root. | Stellt die gespeicherten vorherigen Werte wieder her |
| Standardports | Leitet die Ports 80 (Web) und 53 (DNS, wenn AdGuard Home installiert ist) aus dem lokalen Netzwerk per iptables auf Homedroids eigene unprivilegierte Ports um. Wird nie auf Loopback, Tailscale, den WLAN-Repeater oder Tethering-Schnittstellen angewendet. Port 443 braucht einen HTTPS-Listener, den Homedroid noch nicht hat. | Entfernt die eigenen `HD_PORTS`-Chains |
| Repeater ohne Proxy | Leitet, solange der WLAN-Repeater läuft, dessen Clients über das Handy (Weiterleitung, NAT, Policy-Routing, DNS), sodass sie keine Proxy-Einstellungen brauchen. Behält die „Heimnetz“-Regel des Repeaters bei. | Entfernt seine Chains und Routing-Regeln |
| USB-Datenträger | Durchsucht USB-Massenspeicher (nie den internen Speicher) und bindet ext4-, f2fs-, vfat-, exFAT- und NTFS-Partitionen in Homedroids Speicher ein, wo sie als Speichervolumes für Module erscheinen. | Synchronisiert und hängt die eingebundenen Datenträger aus |
| CPU-Energieprofil | Setzt einen CPU-Governor, den das Handy anbietet. | Stellt die vorherigen Governors wieder her |
| Geplanter Neustart | Startet das Handy zu einer festgelegten Zeit und an bestimmten Tagen neu, erst nach einer Mindestlaufzeit (nie eine Neustartschleife). Schalte **Beim Start starten** ein, damit der Server wieder hochkommt. | Beendet den Zeitplan |
| Module mit chroot ausführen (experimentell) | Vertrauenswürdige Module einzeln auswählen. Auch nach einem Upgrade ist die erste Auswahl leer. Module mit Dateimounts bleiben bei proot. Führt ausgewählte Modul-Daemons in einem echten chroot statt in proot aus: schneller, aber **Module laufen dann als echter Root auf dem Handy**. Module, die System-V-IPC brauchen, das Terminal, Installationen und Deployments bleiben bei proot. Auch Container-Image-Module bleiben bei proot, solange „Auch Container-Images im chroot ausführen“ aus ist. Ein Modul mit mehreren Diensten (Immich, Fireshare) bleibt ganz bei proot, wenn einer davon chroot nicht nutzen kann. Ein Modul, dessen chroot-Start immer wieder fehlschlägt, fällt auf proot zurück. | Module starten unter proot neu |

Der Akkuwächter bekommt außerdem eine **Root**-Steuerung: Statt eine smarte Steckdose zu schalten, unterbricht er
den Ladevorgang über die Ladesteuerung des Kernels und setzt ihn wieder fort (Samsung `batt_slate_mode`, Qualcomm
`input_suspend`/`charging_enabled`, MediaTek `current_cmd` und andere). Das Laden wird fortgesetzt, sobald
der Wächter, die Root-Funktionen oder der Server normal enden, und der Wächter schreibt beim Start immer zuerst „charge“.
Wenn Android Homedroid hart beendet, während das Laden angehalten ist (Beenden erzwingen, Absturz), und es nicht
wieder gestartet wird, bleibt das Laden aus, bis Homedroid startet oder das Handy neu startet.

## Hinweise

- Root-Befehle laufen nacheinander in einer `su`-Sitzung, daher fragt der Root-Manager nur einmal.
- Funktionen werden beim Start des Servers und bei jedem Abgleich seiner Dienste erneut angewendet.
- Auf Handys, deren Root-Manager `su` in einem eigenen Mount-Namespace ausführt, werden Datenträger mit `nsenter`
  in Homedroids Namespace eingebunden.
- Der chroot-Modus tauscht Isolation gegen Geschwindigkeit. Solange er an ist, führt Root Programme aus Homedroids Alpine-
  Dateien aus, und alles, was als Homedroid läuft (jedes Modul, auch solche, die noch auf proot laufen, ein Deployment
  oder der SSH-Benutzer), kann diese Dateien ändern. Bei eingeschaltetem chroot-Modus kann daher **jedes kompromittierte Modul oder
  Deployment das ganze Handy übernehmen**. Lass ihn aus, es sei denn, du vertraust allem, was du ausführst, und
  brauchst die Leistung.
