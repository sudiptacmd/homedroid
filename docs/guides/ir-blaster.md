# IR blaster

Some phones (many Xiaomi models, and a few from other makers) have an infrared emitter,
the same kind a TV remote uses. The IR blaster module sends IR codes through it, so a Home
Assistant automation can switch a TV, air conditioner or fan on and off.

It uses only Android's own `ConsumerIrManager` (the normal `TRANSMIT_IR` permission). No root,
and the module makes no network calls of its own.

> **Not yet tested on real IR hardware.** The code is covered by unit tests and the dashboard
> mock; the emulator has no IR emitter. Please report what you see on your phone.

## Turn it on

1. Open **Modules** in the dashboard and find **IR blaster**. It is off by default.
2. If the card says the phone has no IR emitter, this phone can't use it. The switch stays off.
3. Turn it on and open the **IR blaster** page. It lists the carrier frequencies the emitter
   supports and has a **Send test code** form.

## Send a code

Point the top of the phone at the device. Fill in either a Pronto hex code, or a frequency and a
pattern. A Pronto code takes priority when both are filled in.

- **Pronto code**: learned codes only (they start with `0000`), for example `0000 006D 0022 0002 …`.
  The "once" sequence is sent; a code with only a "repeat" sequence sends that sequence once.
- **Frequency and pattern**: a carrier frequency in hertz (usually 38000) and a list of
  microsecond durations, alternating on and off, starting with on: `9000 4500 560 560 …`.

Limits (the phone answers 400 otherwise): the frequency must be inside the emitter's ranges (30–60 kHz
if it doesn't report any), 1 to 1024 values, each 1 to 1,000,000 microseconds, and at most 2 seconds
in total. Requests are sent one at a time.

## From scripts and Home Assistant

Make an **admin** API token under **Settings → API tokens** and send it as a Bearer token. The
dashboard password still works this way for existing scripts, but is deprecated.

```sh
curl -X POST http://<phone-address>:8800/api/ir/transmit \
  -H "Authorization: Bearer <API token>" -H "Content-Type: application/json" \
  -d '{"frequency": 38000, "pattern": [9000, 4500, 560, 560, 560, 1690]}'
```

`GET /api/ir` returns `available`, `enabled` and the supported `frequencies`.

In Home Assistant, add this to `configuration.yaml` (keep the token in `secrets.yaml`):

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

Then call `rest_command.homedroid_ir_pronto` (with `pronto: "0000 006D …"`) or
`rest_command.homedroid_ir_raw` from an automation.
