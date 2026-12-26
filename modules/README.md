# Module manifests

Each migrated module has one self-contained directory under `modules/<id>/`.
A zero-dependency build script (`tools/build-modules.mjs`) validates these manifests and merges
them into the shipped assets without touching unmigrated entries.

## Layout

```text
modules/
  README.md
  <id>/
    manifest.json        # required
    icon.png             # optional (for modules with a bundled dashboard logo)
    icon-license.txt     # optional (body text for the module's LICENSES.txt section)
```

- **`app/src/main/assets/apps.json`** — merged from each manifest's `app` object, preserving exact
  positions via `catalogOrder` (or the existing position when `catalogOrder` is omitted).
- **`app/src/main/assets/resources.json`** — merged from each manifest's `resources` object.
- **`app/src/main/assets/module-icons/<id>.png`** — copied from `modules/<id>/icon.png` when present.
  If a migrated module has no `icon.png`, any stale `module-icons/<id>.png` for that id is flagged
  in `--check` mode and removed in build mode.
- **`app/src/main/assets/module-icons/LICENSES.txt`** — checked and updated from
  `iconLicense.section` and optional `iconLicense.file`. Unrelated sections remain byte-for-byte
  unchanged.
- **`tests/dashboard-mock/`** — reads `apps.json`, `resources.json`, and `module-icons/*.png`
  directly at runtime, so no separate mock catalog file is generated.

Unmigrated modules remain in `app/src/main/assets/` and are left untouched until converted.

## `manifest.json` schema (`schemaVersion: 1`)

```json
{
  "schemaVersion": 1,
  "catalogOrder": 11,
  "app": {
    "id": "mosquitto",
    "name": "Eclipse Mosquitto",
    "description": "MQTT broker for Home Assistant, Zigbee2MQTT and other smart home devices.",
    "port": 18830,
    "install": "...",
    "uninstall": "...",
    "data": ["/var/lib/homedroid-mosquitto"],
    "run": ["/usr/sbin/mosquitto", "-c", "/var/lib/homedroid-mosquitto/mosquitto.conf"],
    "update": { "kind": "apk", "packages": ["mosquitto", "mosquitto-clients"] }
  },
  "resources": {
    "ram": "5–15 MB",
    "cpu": "low",
    "note": "Memory use grows with connected devices and queued messages."
  },
  "iconLicense": {
    "section": "Eclipse Mosquitto",
    "file": "icon-license.txt",
    "license": "EPL-2.0 or BSD-3-Clause",
    "upstream": "https://github.com/eclipse-mosquitto/mosquitto/blob/6e68a2bd405bd8c87313e865ada9c954ded7ca32/logo/mosquitto-logo-only.svg"
  }
}
```

### Top-level fields

| Field | Required | Description |
| --- | --- | --- |
| `schemaVersion` | Yes | Must be `1`. |
| `catalogOrder` | No | Non-negative, unique integer slot in `apps.json`. Preserves exact catalog ordering even when modules are added or rebuilt. |
| `app` | Yes | Catalog entry copied into `apps.json`. `app.id` must match the folder name and never start with `custom-`. Must include a valid `update` spec (`apk`, `oci`, `stamp`, `pypi`, or `manual`; never `oci-remote`). |
| `resources` | No | Memory/CPU estimate copied into `resources.json` (`ram` with a digit, `cpu` of `low`/`medium`/`high`, `note` ending with `.`). |
| `iconLicense` | Required iff `icon.png` exists | License declaration for `app/src/main/assets/module-icons/LICENSES.txt`. `section` must match an underlined section heading in `LICENSES.txt`. `file` is an optional relative sibling text file (e.g. `icon-license.txt`) holding the exact section body; it is required if `section` does not yet exist in `LICENSES.txt`. Multiple modules sharing the same `section` with `file` must have identical file contents. |

### Modules without a PNG logo

Modules that use a built-in fallback glyph in `dashboard.html` (such as `aria2`) simply omit
`icon.png`, `icon-license.txt`, and `iconLicense`.

## Usage

```sh
# Validate manifests and regenerate managed asset files
node tools/build-modules.mjs

# Verify committed assets match modules/*/ (exits non-zero on drift)
node tools/build-modules.mjs --check
```

`tests/module-manifests.test.cjs` runs the check automatically as part of `node --test tests/*.test.cjs`.

## Current status (Phase 1)

Converted modules: `aria2`, `mosquitto`.

When migrating additional modules later, also keep `MODULE_LOGOS` in
`app/src/main/assets/dashboard.html`, `THIRD_PARTY.md`, `README.md`, and `site/index.html` in sync
as enforced by the existing Node tests.
