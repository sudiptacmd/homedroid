# Homedroid Agent Standards

Repository guidelines for contributors and coding agents working in Homedroid.

## Core Architecture & Constraints

- **Minimal dependencies:** The Android app (`app/src/main/java/dev/homedroid/`) uses only the Android SDK and Kotlin standard library. Do not add third-party Android/Kotlin libraries (only `junit` and `org.json` are used for JVM `testImplementation`).
- **Testable core split:** Keep pure validation, parsing, version comparison, and formatting logic in `*Core.kt` files with zero Android imports, paired with JVM unit tests in `app/src/test/java/dev/homedroid/*CoreTest.kt`.
- **Single-file dashboard:** `app/src/main/assets/dashboard.html` has no build step. Preserve all `// ---- ...` section markers and method boundaries sliced by `tests/*.test.cjs` (notably `ACT.updateMod` ending right before `\n  retry:` and `ACT.checkModUpdates`–`ACT.updateAllMods` ending right before `\n  toggleMod,` in `tests/dashboard-redesign.test.cjs`).
- **Zero telemetry:** Never contact external services on behalf of uninstalled apps, and never include identifying device/user metadata in update checks.
- **Non-blocking status endpoints:** `GET /api/modules` and `GET /api/overview` are polled every 5 s and forwarded across cluster phones. Never perform network I/O or run `proot` synchronously inside them — always serve the cached status immediately and trigger background checks explicitly (`GET /api/modules?check=1`, `POST /api/modules/check-updates`).

## App Catalog & Update Standards (`apps.json`)

Every app in `app/src/main/assets/apps.json` MUST declare an `"update"` object matching one of the standard drivers below, evaluated by `AppUpdatesCore` / `AppUpdates` and enforced by `tests/apps-update.test.cjs`.

Choose the highest-priority driver that works cleanly inside unrooted Android/proot:

1. **`apk` (Default for Alpine packages)**
   ```json
   "update": { "kind": "apk", "packages": ["<primary-pkg>", "..."] }
   ```
   - `packages[0]` must be the primary package installed by `apk add` in `install`.
   - Checked together for all installed `apk` apps via one shared background `apk update && apk version -l '<'`.

2. **`oci` (Container images)**
   ```json
   "update": { "kind": "oci" }
   ```
   - All image refs in `"images"` MUST use pinned immutable version tags or digests (never `:latest`).
   - `Oci.pull()` writes `ref` and `digest` to `.homedroid-image-meta.json` (`Oci.META_FILE`) without modifying `.homedroid-image.json` (`ImageConfig`). `installApp()` skips re-pulling images whose `installedRef` matches.
   - Checked offline by comparing `.homedroid-image-meta.json` against `app.images`. Older installs lacking `.homedroid-image-meta.json` report `unknown`.

3. **`stamp` (Pinned upstream binaries / archives)**
   ```json
   "update": { "kind": "stamp", "file": "/path/to/stamp", "source": "media-stack" }
   ```
   or
   ```json
   "update": { "kind": "stamp", "file": "/path/to/stamp", "target": "<version-stamp>" }
   ```
   - Keep a **single source of truth** for pinned versions/hashes: `source: "media-stack"` reads the pinned SHA-256 and version directly from `app/src/main/assets/media-stack.sh` instead of duplicating hashes in `apps.json`.
   - Install scripts MUST verify SHA-256 checksums, unpack atomically beside the existing directory, and write `"file"` **last** only after installation succeeds.

4. **`pypi` (Exception for Python/uv apps without Alpine packages)**
   ```json
   "update": { "kind": "pypi", "package": "<pypi-package>", "venv": "/opt/<app>" }
   ```
   - Set `UV_LINK_MODE=copy` (because `proot` fakes hard links).
   - Reads `.dist-info/METADATA` and `pyvenv.cfg` locally, and checks `https://pypi.org/pypi/<package>/json` filtering releases by `requires_python` against the venv's Python version.

5. **`npm` (Global npm packages)**
   ```json
   "update": { "kind": "npm", "package": "<npm-package>" }
   ```
   - `install` must install that package with `npm install -g` (scoped names are allowed).
   - If `install` brings more global packages, list every other one in `"extraPackages"`: the app is
     `current` only when all of them were verified.
   - Reads the installed version from the global `node_modules/<package>/package.json` in Alpine and
     compares it with `https://registry.npmjs.org/<package>/latest`.

6. **`manual` (Explicit escape hatch)**
   ```json
   "update": { "kind": "manual" }
   ```
   - Always reports `unknown`. Keeps the manual **Update** button enabled while excluding the app from `Update all`.

7. **`oci-remote` (user containers only, never in `apps.json`)**
   - Set by `CustomAppsCore.toAppDef` for images the user adds. Their tags may move, so `"current"`
     is reported only after the registry's digest for the tag matched the one recorded at install;
     before a check it is `unknown`, a failed check is `error`, and an edited image reference is
     `outdated` without any network call. A `@sha256:` reference never moves.
   - Ids of user containers start with `custom-`; no catalog id may. They run with Homedroid's own
     access (proot is not a security boundary), and the UI must keep saying so.

### When an app cannot be standardized under existing drivers

1. **Never** add per-app `if (app.id == ...)` branches in `AppUpdates.kt`, `Dashboard.kt`, or `ServerService.kt`.
2. **Never** report `"current"` (`Up to date`) unless the installed version/stamp was actually verified against the target.
3. If multiple apps share a new ecosystem (for example, Cargo), implement a new reusable driver in `AppUpdatesCore.kt` + `AppUpdates.kt`, unit-test it in `AppUpdatesCoreTest.kt`, and add its schema rules to `tests/apps-update.test.cjs`.
4. If the app is a one-off whose upstream version cannot be safely verified on-device, declare `"update": { "kind": "manual" }` so users still have manual **Update** access without false warnings or broken `Update all` runs.

## Update Execution & UI Rules

- **Job serialization:** Single (`POST /api/modules/<id>/update`) and batch (`POST /api/modules/update-all`) updates run sequentially on `ServerService`'s single-threaded `installer` executor and publish progress through `Jobs`.
- **`Update all` contract:** Must target only installed apps with status `outdated` (never `current`, `checking`, `error`, or `unknown`), update them one by one, continue past individual app failures with a combined summary (`AppUpdatesCore.formatBatchSummary`), and invalidate + refresh `AppUpdates` after `Jobs.finish`.
- **Supervisor restart model:**
  - Prefer `ServerService.reconcile(ctx)` for module enable/disable, install/uninstall, single update, clear data, move, storage changes, deployments, and core/service/AI setting changes so unchanged daemons keep running. Pass `forceRestart` only when on-disk config files or external binaries change without altering `Spec` (e.g., AI runtime upload/install, `runDeployJob`, `ACTION_CLEAR`, `ACTION_UPDATE`). Reserve `ServerService.restart(ctx)` (`POST /api/server/restart`) strictly for explicit full server restarts.
  - Keep `Spec` (`SupervisorCore.kt`) deterministic (`data class` compared by value in `SupervisorCore.plan`): never put per-call random values, timestamps, or non-deterministic ordering into `Spec.command`, `Spec.env`, or `Spec.workdir` (persist generated secrets once on disk, e.g., `Apps.secret`).
  - Handle live side effects outside `Spec`: `reconcileSupervisor` calls `refreshAlpine` (updating Alpine/image `resolv.conf` and `/proc/meminfo` when Alpine is installed) and `syncDomainsAndGate` (live-syncing domain auth gates); Tailscale hostname/authKey and Serve/Funnel route edits call `Tailscale.apply()` without restarting `tailscaled` (and `reconcileSupervisor` runs `Tailscale.apply()` whenever `tailscaled` is in `plan.toStart`).
  - **`Update all` / `apk` upgrade policy (replaces the earlier Option 3A full `shutdown(); launch()`):** Both single-app `ACTION_UPDATE` and `Update all` use `SupervisorCore.updateRestartGroup` to pause (`PausedApps`) and restart only target apps plus sibling installed `apk`-kind apps while `apk upgrade` runs (because `apk upgrade` replaces their primary packages/assets on disk and updates their `AppUpdates` status to `current`). Stamp apps, OCI/PyPI/manual apps, Alpine deploys, AI, and core daemons intentionally keep running during `apk upgrade`. `Supervisor.halt` stops multiple daemons under one shared `GRACE_MS` deadline (plus a short `KILL_WAIT_MS` reap window) before removing them from `daemons`. Keep pure diff/grouping/state logic in `SupervisorCore.kt` paired with `SupervisorCoreTest.kt`.
- **Web & Phone UI parity:** `#modules` in `dashboard.html` and `AppsActivity.kt` must handle all five statuses consistently (`outdated`: enabled primary Update; `current`: disabled "Up to date"; `checking`: disabled "Checking…"; `error`: warning notice + clickable warning Update fallback; `unknown`: enabled default Update).

## Localization (i18n)

Read `docs/i18n.md` before adding or changing user-facing copy. **Every new user-visible UI string
must be internationalizable from its first change.** Do not add visible copy as a literal and plan
to translate it later.

- Android: add every visible string to the English base resources and the matching resource file
  under each supported locale (currently `values-pt-rBR/`) in the same change. This includes
  `strings.xml`, widget/manifest labels, descriptions and accessibility text; use `getString(R.string.key)`
  or `resources.getQuantityString(...)` at call sites. English is the source catalogue and fallback;
  a fresh app defaults to English, and PT-BR remains selectable.
- Website and web UI: put copy in the surface's locale catalogue/locale route and provide the same
  UI in English and PT-BR for any new or changed page/component. Follow the route/catalogue pattern
  documented in `docs/i18n.md`; keep the language selector, canonical URLs and `hreflang` links in
  sync. Do not create language-specific FAQ questions as a substitute for locale selection.
- Keep all supported catalogues in parity for keys, placeholders, plurals and accessible names;
  Android lint must pass without suppressing missing translations for visible strings.
  New language catalogues must include every visible string for that surface before the language is
  offered. A missing entry may use English fallback only when the surface's documented fallback
  mechanism is in use; it must not silently omit the key from a supported catalogue.
- **Use resources at call sites:** no user-facing literal in Android `design.*`, sheet titles,
  snackbars, content descriptions or validation messages. Preserve placeholders (`%1$s`, `%1$d`)
  exactly; use `<plurals>` for counts.
- **Migrate whole screens, not lines.** Add an Android screen to `tests/i18n-migrated.txt` only
  when every visible string is translated.
- **Do not translate:** app ids, JSON keys, API names, shell/log output, user data, upstream product
  names (Caddy, Tailscale, Cloudflare, MCP, SSH, SFTP, SOCKS5, APK) or URLs.
- **Verify** catalogue parity and page routes with `node --test tests/i18n.test.cjs`, all Node tests,
  and Android resource/unit checks as described in `docs/i18n.md`. Update its coverage table and
  README/site copy for actual shipped coverage. Never claim full product localization while any
  major surface remains English.

## Testing Standards

- **No third-party test frameworks:** JVM unit tests in `app/src/test/java/dev/homedroid/` use only `junit:4.13.2` and `org.json` (no Robolectric or Mockito); Node tests in `tests/*.test.cjs` use only Node built-ins (`node:test`, `node:assert/strict`, `node:vm`).
- **Keep Android-coupled logic thin and extract pure seams:** Never leave parsing, version comparison, path validation, filtering, or state formatting untested inside Android-coupled classes (`Dashboard`, `ServerService`, `AppUpdates`, `AppsActivity`). Extract that logic into `*Core.kt` (zero Android imports) or `Companion` helpers (such as `Apps.parse`, `Oci.writeMeta` / `Oci.isUpToDate`, `AppUpdatesCore.readPypiInstalled`) and test them directly with JUnit + `TemporaryFolder`.
- **Direct JVM tests for shared infrastructure:** Changes to Android-free or file-based classes (`Oci`, `Jobs`, `Apps.parse`, `*Core.kt`) must include unit tests covering both success paths and malformed/legacy/boundary cases (and clean up shared singleton state such as `Jobs` in `@After`).
- **Dashboard & mock API parity:** Every new `/api/*` endpoint, module status, or dashboard action in `dashboard.html` must have matching simulation support in `tests/dashboard-mock/` + `tests/dashboard-mock.test.cjs` and `node:vm` render/action tests in `tests/dashboard-redesign.test.cjs` (or the feature's `tests/*.test.cjs`).
- **Report test scope honestly:** Always distinguish what was verified in automated JVM/Node tests from Android runtime behavior (`proot`, `Service`, `Activity` UI) that requires an emulator or physical phone.

## Sync & Verification Checklist

When changing `apps.json`, `media-stack.sh`, or module endpoints:
- Keep `app/src/main/assets/resources.json`, `README.md`, `site/index.html`, and `tests/dashboard-mock/` in sync.
- Run every suite this machine can run (Node, JVM, desktop), on any OS; it reports skipped suites with the reason and fetches a pinned, checksum-verified `jq` into `.tools/` if needed (see CONTRIBUTING.md):
  ```sh
  node tools/test.mjs
  ```
- Or run all Node checks directly (requires no third-party packages):
  ```sh
  node --test tests/*.test.cjs
  ```
- Run Kotlin compilation, JVM unit tests, and Android lint (when changing Android code/resources):
  ```sh
  source tools/dev.sh && ./gradlew testDebugUnitTest compileDebugKotlin lintDebug
  ```
- When changing `README.md`, `site/` or `tools/marketing/`, run the website check (links, metadata
  and banned marketing words such as "harness"):
  ```sh
  node tools/marketing/check-site.mjs
  ```
- On a phone, keep `org.gradle.workers.max=2` (`gradle.properties`). If memory is tight, lower the
  4 GB heap for that run with `-Dorg.gradle.jvmargs=-Xmx2g` instead of editing the file.

## Working in a fork and with memory

- In a fork, `gh` may have no default repository. Pass `-R <owner>/<repo>` (the fork for its own CI
  runs, upstream for upstream pull requests); `git remote -v` and `gh repo view --json parent` name them.
- With Engram, omit `project` on lookups unless you know the exact existing name. Never pass a
  worktree or scratch directory name.

## Adding a module and opening a pull request

1. **Start with the catalog.** Find a similar app in `app/src/main/assets/apps.json` and use the
   update driver hierarchy above. Check the upstream license, supported CPU architectures, default
   port, launch command and data paths. For OCI images, check the image manifest and pin a version
   or digest. Homedroid unpacks images and launches processes through `proot`, so check entrypoint
   assumptions such as root privileges, Linux capabilities, mounts and low ports. Reuse the
   catalog's services, env and binds. Keep durable configuration and databases in `@data` and
   use `@storage` for a library that users can move to another volume.
   - New catalog modules are isolated by default under `Supervisor.reconcile`: no wiring in
     `Supervisor.kt` or `ServerService.kt` is needed, and there is no manual restart-group field
     in `apps.json`. Grouping happens automatically only for real shared dependencies (`services`,
     `storageShared`, and `update.kind == "apk"` when `apk upgrade` runs).
   - Keep `Spec` inputs (command, env, binds, persisted secrets) deterministic so unrelated
     reconciles normally leave the module running (exception: adding/removing storage volumes or
     granting All Files Access changes every `proot` `-b` mount argument, so the next reconcile
     restarts all `proot` daemons).
   - Multi-service modules (`services` array) start/stop together via `app.serviceNames`; apps
     sharing `storageShared` restart together automatically when the shared storage folder changes;
     set `update.kind` accurately because single and batch `apk` updates restart sibling `apk` apps.
   - If a module modifies on-disk config outside `Spec`, restart only that module's daemons
     (`Daemon.restart()` or `ServerService.reconcile(ctx, forceRestart = app.serviceNames)`), never
     `ServerService.restart(ctx)`.
2. **Wire up the existing surfaces.** Add the module to `resources.json`, the dashboard mock and
   relevant catalog tests. Bundle its dashboard logo under `app/src/main/assets/module-icons/<id>.png`
   (and list it in `MODULE_LOGOS` in `dashboard.html`, `THIRD_PARTY.md`, and `app/src/main/assets/module-icons/LICENSES.txt`).
   Update the README service and resource tables and describe first-run setup, media paths and
   access requirements. Keep the English and PT-BR homepage copy in sync and follow `docs/i18n.md`
   for any Android or dashboard strings.
3. **Exercise the shipped install path.** Use `tools/setup-dev.sh --emulator` if needed, then
   `source tools/dev.sh && ./gradlew assembleDebug`. Install the debug APK on a test emulator,
   start Homedroid, and use `adb forward tcp:8800 tcp:8800` to reach the web dashboard. Install
   the module from its card, open its UI, complete first-run setup and exercise the core feature
   with disposable data. Restart the module and confirm its data persists. Verify that installing,
   toggling (disable/enable), updating, and uninstalling the module leaves other running services
   online with unchanged PIDs and no "Stopped" flash on sibling modules. Check its logs and
   update status. Test a physical device separately when an ABI or hardware feature matters.
4. **Measure and capture.** Sample module process PSS and CPU over a stated interval at idle
   and during a representative workload. Reuse the process sampling in `tools/bench.py` and
   identify the module's processes separately from the rest of Homedroid. Record Android version,
   ABI, test hardware and workload. Keep the same resource estimate in the asset, README and
   website. Capture a screenshot from the running module on the emulator after a successful test.
   Store screenshots, logs and measurement output outside the checkout while working.
5. **Review and open the PR.** Run the sync checklist above and, for new UI copy, the resource
   and lint checks in `docs/i18n.md`. Review the staged diff and keep runtime data, secrets and test
   evidence out of commits. When authorized, push the feature branch to your fork and open a PR
   against the upstream default branch with `gh pr create --body-file <path>`. Include the issue
   reference, setup and storage choices, test results, resource measurements and screenshot
   attachments in the description. Check the published description and changed-files list.
