# Contributing

Thanks for helping. Bug reports from real phones are especially valuable; include the phone
model, Android version, and the service's log (dashboard → Logs, or `files/logs/` over SFTP).

## Where to post

- **Issues** are for bugs and for changes to Homedroid itself.
- **[Discussions](https://github.com/sudiptacmd/homedroid/discussions)** are for everything else:
  - [Q&A](https://github.com/sudiptacmd/homedroid/discussions/categories/q-a) for setup help;
  - [Module requests](https://github.com/sudiptacmd/homedroid/discussions/categories/module-requests) for new apps; upvote an existing request instead of opening a new one;
  - [Phones & benchmarks](https://github.com/sudiptacmd/homedroid/discussions/categories/phones-benchmarks) for reports from your phone;
  - [Translations](https://github.com/sudiptacmd/homedroid/discussions/categories/translations) to coordinate a language before you open a pull request (see [`docs/i18n.md`](docs/i18n.md)).
- Pull requests that add a module should link the request they implement.

## Development setup

### Dashboard changes without a phone

For dashboard-only work, run the mock server from the repository root with Node.js:

```sh
node tests/dashboard-mock/server.cjs
```

Open `http://127.0.0.1:8787` and sign in with the mock password `demo`. The
mock serves the real dashboard with simulated phone responses and requires no
Android SDK or emulator. To run the dashboard rendering and action tests:

```sh
node --test tests/dashboard-redesign.test.cjs
```

See the [dashboard mock guide](tests/dashboard-mock/README.md) for optional
browser checks. Use the device setup below to verify actual Android behavior.

### Android app setup

1. Install JDK 21+, Go, the Android SDK and NDK; set `ANDROID_NDK_HOME`.
2. `native/build-all.sh` builds the bundled binaries into `app/src/main/jniLibs/` (ignored by git).
3. `./gradlew assembleDebug` and install the APK for your phone or emulator's ABI.

An x86_64 emulator with KVM is the fastest way to iterate; `adb forward tcp:8800 tcp:8800`
makes the dashboard reachable on your computer. Emulator MediaCodec is a software codec,
so hardware-transcoding speed has to be checked on a real phone.

On a Windows checkout with project-local tools installed, run:

```powershell
. .\tools\dev.ps1
.\gradlew.bat assembleDebug testDebugUnitTest lintDebug
node tests/ipcam-dashboard.test.cjs
```

The tools live in the ignored `.tools` folder (JDK 21, SDK platform/build-tools 36, NDK
30.0.16248370, platform-tools and Go). `tools/dev.ps1` selects them for the current shell.
`tools/build-go-native.ps1` builds SSH, Caddy, Cloudflare and Tailscale on Windows with the
Windows NDK. It applies the same security dependency pins as `native/build.sh`. The proot and
FFmpeg build scripts require Linux, the Linux NDK and standard compiler tools; run those in
WSL or Linux. For Kotlin/dashboard-only changes, unchanged native libraries can
be extracted from a checksum-verified matching project release into `app/src/main/jniLibs`.
Do not use cached release binaries to validate changes to native sources.

### Running the tests

One command runs every suite this computer can run, on Linux, macOS or Windows:

```sh
node tools/test.mjs                 # Node, Kotlin (JVM) and desktop (Rust) tests
node tools/test.mjs --suite node    # just one suite: node, jvm or desktop
node tools/test.mjs --list          # what it found and what would run
```

It works out the platform for you. It finds `sh` (Git for Windows' on Windows), uses `gradlew`
or `gradlew.bat`, and finds the Android SDK from `ANDROID_HOME`, `ANDROID_SDK_ROOT` or
`local.properties`. A suite whose tools are missing is skipped with the reason, not failed.

The media-stack helper tests need `curl`, `jq`, `flock`, `sleep` and `sed` from the shell. If
`jq` is missing, the runner downloads a pinned release into `.tools/` (ignored by git), checks
its SHA-256, and uses it only for the tests; pass `--no-install` (or set `HOMEDROID_NO_INSTALL=1`)
to never download. On Windows it runs `jq.exe` with `-b`, because otherwise jq writes CRLF line
endings. `flock` and `sleep` come with a standard Git for Windows; a trimmed portable Git
lacks them, so those tests are skipped there (use WSL or install Git for Windows to run them).

Local debug APKs use a local debug signing key. Updating an installed release while preserving
its data requires its original signing key; restore `keystore.properties` and that keystore
from the signing computer before building a release update. Do not uninstall the existing app
to work around a signing mismatch.

For camera hardware verification on a USB-connected ARM64 phone with USB debugging enabled,
run `./tools/camera-hardware-test.ps1`. It installs a separate `dev.homedroid.cameratest`
package, tests dashboard authentication, live frames, rotation, bounded playable motion clips and each exposed camera,
then removes only those test packages. It never replaces the release app. Rebuild with
`./gradlew.bat assembleDebug` afterward to produce the normal application ID.

## Code layout

| Path | What |
|------|------|
| `app/src/main/java/dev/homedroid/` | The app: service, supervisor, dashboard, Alpine/proot, image puller |
| `app/src/main/assets/apps.json` | The app catalog |
| `app/src/main/assets/dashboard.html` | The web dashboard (single file, no build step) |
| `native/` | Build scripts for bundled binaries, the SSH server, and upstream patches |

The app has no third-party dependencies beyond the Kotlin standard library, and that's
deliberate: keep it light.

## Adding an app to the catalog

A single-process app runs in Alpine:

```json
{
  "id": "myapp", "name": "My App", "description": "…", "port": 1234, "size": "≈ 50 MB",
  "install": "apk add --no-cache myapp",
  "uninstall": "apk del myapp",
  "run": ["/usr/bin/myapp", "--port", "1234"],
  "env": {},
  "storage": {"path": "/var/lib/myapp/files", "label": "Files"}
}
```

A multi-process app can run container images (see `immich` in `apps.json`). Use `images`,
`services` and `arches`; `binds` take `@data/<dir>` (kept in the app's data folder) or
`@storage` (the user's chosen location), and env values may use `{{secret}}`.

Catalog apps are isolated by default under `Supervisor.reconcile`: installing, uninstalling,
enabling, disabling, updating, or clearing an app normally cycles only the affected process(es)
without restarting unrelated modules or core services. Keep `run`, `env`, `binds`, and persisted
secrets (`{{secret}}`) deterministic so unrelated reconciles normally leave the app running
(exception: adding/removing storage volumes or changing All Files Access alters every `proot` `-b`
mount flag, so the next reconcile restarts all `proot` daemons). Multi-service apps (`services`),
apps sharing `storageShared`, and `apk` apps during `apk` updates (single update or `Update all`)
are grouped automatically — no extra supervisor registration is needed.

Things that don't work in an Android app sandbox, and how the catalog works around them:

- **No hard links.** proot fakes them, but tools that rely on them should be told not to
  (e.g. `UV_LINK_MODE=copy`, `git config core.createObject rename`). A program that links files out of
  a folder and then deletes that folder loses them: give its service a persistent
  `"linkStore": "@data/links"` (see `t3code`).
- **No Chrome sandbox.** Chromium, and what is built on it (Playwright, Electron), starts only with
  `--no-sandbox`. Say so where users read about the module (see `t3code`).
- **No System V IPC.** Services that need it (PostgreSQL) set `"sysvipc": true`.
- **No `/dev/ashmem`, no raw USB or Bluetooth devices, no ports below 1024.**
- **Some `/proc` files are hidden.** Homedroid provides stand-ins for `stat`, `loadavg`, `uptime`,
  `version` and `vmstat`.

## Pull requests

Keep changes focused, match the surrounding style, and describe how you tested (device,
Android version). Patches to upstream projects go in `native/patches/` as unified diffs,
with a comment explaining why.
