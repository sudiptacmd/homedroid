# Surfaces to update for a new module

Use the AFFiNE or Gitea commit as a template (`git log --grep 'Add .* module'`).
For a catalog id `<id>` (e.g. `gitea`) and display name `<Name>`:

| File | What to add |
|---|---|
| `app/src/main/assets/apps.json` | The catalog entry (last array element, update the previous closing brace). |
| `app/src/main/assets/resources.json` | `<id>` estimate: `ram`, `cpu` (low/medium/high), `note` ending in `.`. |
| `app/src/main/assets/dashboard.html` | `<id>` in `MODULE_LOGOS` (alphabetical) and a `localizedModules.<id>` entry with `en`, `pt-BR`, `ar`, `ru` description + note (same text as `apps.json`/`resources.json`). |
| `app/src/main/assets/module-icons/<id>.png` | 96×96 RGBA PNG from upstream artwork (PIL `resize((96,96), LANCZOS)`). Every PNG must be in `MODULE_LOGOS` and vice versa. |
| `app/src/main/assets/module-icons/LICENSES.txt` | Short attribution section for the icon; license text is already in the file, reference it instead of duplicating. |
| `THIRD_PARTY.md` | Icon row in the table (upstream file URL + license) and a "Downloaded at run time" bullet for the image. |
| `app/src/main/res/values/strings.xml` | `apps_<id>_description`, `apps_<id>_resource_note`. |
| `values-pt-rBR`, `values-ar`, `values-es`, `values-zh-rTW`, `values-ru` | The same two keys translated. `tests/i18n.test.cjs` fails on missing/extra keys or changed placeholders. |
| `app/src/main/java/dev/homedroid/AppsActivity.kt` | Two `when` branches: `"<id>" -> getString(R.string.apps_<id>_...)`. |
| `docs/i18n.md` | Name the module in the `AppsActivity` coverage row. |
| `README.md` | Service table row, resource table row, and a `##` section with setup/first-run/storage/security notes. |
| `README.zh-TW.md` | Resource table row (the table is partial; keep it translated). |
| `site/index.html` | Resource table row (numbers must match `resources.json`). |
| `site/faq/index.html` | Port table row. |
| `site/pt-br/faq/index.html` | Service list (JSON-LD + `<details>`; `replaceAll` on one shared sentence). |
| `site/ru/faq/index.html` | Same. |
| `site/pt-br/index.html`, `site/ru/index.html` | One sentence in the services feature article. |
| `site/llms-full.txt` | Resource line and service/port line. |
| `tests/<id>-stack.test.cjs` | New catalog-shape test. |
| `tests/dashboard-mock.test.cjs` | One install test after the closest module test. |
| `tests/module-hardening.test.cjs` | Setup-notice expectation, if `setupNotice: true`. |
| `app/src/test/java/dev/homedroid/SetupNoticeCoreTest.kt` | Setup-notice set, if `setupNotice: true`. |
| `app/src/test/java/dev/homedroid/AppsTest.kt` | Catalog count +1 and module assertions. |

Keep copies in sync: `resources.test.cjs` checks the memory figure in `README.md`
and `site/index.html`; `dashboard-redesign.test.cjs` checks logos; `i18n.test.cjs`
checks locale parity.
