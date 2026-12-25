# IR-Blaster

Manche Handys (viele Xiaomi-Modelle und einige von anderen Herstellern) haben einen Infrarotsender,
wie er auch in TV-Fernbedienungen zum Einsatz kommt. Das Modul IR-Blaster sendet darüber IR-Codes, sodass eine Home-Assistant-Automation
einen Fernseher, eine Klimaanlage oder einen Ventilator ein- und ausschalten kann.

Es nutzt nur Androids eigenen `ConsumerIrManager` (die normale Berechtigung `TRANSMIT_IR`). Kein Root nötig,
und das Modul stellt selbst keine Netzwerkverbindungen her.

> **Noch nicht auf echter IR-Hardware getestet.** Der Code ist durch Unit-Tests und den Dashboard-Mock
> abgedeckt; der Emulator hat keinen IR-Sender. Bitte melde, was du auf deinem Handy beobachtest.

## Einschalten

1. Öffne im Dashboard **Module** und suche **IR-Blaster**. Er ist standardmäßig aus.
2. Wenn die Karte meldet, dass das Handy keinen IR-Sender hat, kann dieses Handy ihn nicht nutzen. Der Schalter bleibt aus.
3. Schalte ihn ein und öffne die Seite **IR-Blaster**. Sie listet die Trägerfrequenzen auf,
   die der Sender unterstützt, und hat ein Formular **Testcode senden**.

## Einen Code senden

Richte die Oberseite des Handys auf das Gerät. Fülle entweder einen Pronto-Hex-Code oder eine Frequenz und ein
Muster aus. Ein Pronto-Code hat Vorrang, wenn beides ausgefüllt ist.

- **Pronto-Code**: nur gelernte Codes (sie beginnen mit `0000`), zum Beispiel `0000 006D 0022 0002 …`.
  Die „Once“-Sequenz wird gesendet; ein Code mit nur einer „Repeat“-Sequenz sendet diese Sequenz einmal.
- **Frequenz und Muster**: eine Trägerfrequenz in Hertz (meist 38000) und eine Liste von
  Dauern in Mikrosekunden, abwechselnd an und aus, beginnend mit an: `9000 4500 560 560 …`.

Grenzen (sonst antwortet das Handy mit 400): Die Frequenz muss in den Bereichen des Senders liegen (30–60 kHz,
wenn er keine meldet), 1 bis 1024 Werte, jeweils 1 bis 1.000.000 Mikrosekunden, und höchstens 2 Sekunden
insgesamt. Anfragen werden nacheinander gesendet.

## Aus Skripten und Home Assistant

Erstelle unter **Settings → API tokens** ein **Admin**-API-Token und sende es als Bearer-Token. Das
Dashboard-Passwort funktioniert für bestehende Skripte auf diesem Weg noch, ist aber veraltet.

```sh
curl -X POST http://<phone-address>:8800/api/ir/transmit \
  -H "Authorization: Bearer <API token>" -H "Content-Type: application/json" \
  -d '{"frequency": 38000, "pattern": [9000, 4500, 560, 560, 560, 1690]}'
```

`GET /api/ir` liefert `available`, `enabled` und die unterstützten `frequencies`.

Füge in Home Assistant Folgendes in die `configuration.yaml` ein (das Token gehört in die `secrets.yaml`):

```yaml
rest_command:
  homedroid_ir_pronto:
    url: "http://<phone-address>:8800/api/ir/transmit"
    method: POST
    headers:
      Authorization: "Bearer YOUR_API_TOKEN"
      Content-Type: "application/json"
    payload: '{"pronto": "{{ pronto }}"}'
  homedroid_ir_raw:
    url: "http://<phone-address>:8800/api/ir/transmit"
    method: POST
    headers:
      Authorization: "Bearer YOUR_API_TOKEN"
      Content-Type: "application/json"
    payload: '{"frequency": {{ frequency | default(38000) }}, "pattern": {{ pattern | tojson }}}'
```

Rufe dann `rest_command.homedroid_ir_pronto` (mit `pronto: "0000 006D …"`) oder
`rest_command.homedroid_ir_raw` aus einer Automation auf.
