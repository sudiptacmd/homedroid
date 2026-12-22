---
name: Homedroid Module
description: Add or update a Homedroid service module (apps.json entry, dashboard, docs, i18n, tests) and open the PR. Use when asked to add a new app/service/module to Homedroid.
---

# Homedroid Module

`AGENTS.md` is the source of truth; read it first. This skill is the fast path
and the traps learned from real additions (Termix, Gramps Web, Gitea).

## 1. Branch from upstream `main`

The fork's `main` may carry unrelated work; a PR based on it includes that work.

```sh
git fetch https://github.com/sudiptacmd/homedroid.git main:refs/remotes/upstream/main
git checkout -b feature/<app>-module refs/remotes/upstream/main
```

Keep the PR diff to the new module only: `git diff --stat refs/remotes/upstream/main...HEAD`
before pushing.

## 2. Research the upstream before writing anything

- Official deployment docs / `docker-compose.yml` (how many services, ports, volumes, env).
- Registry and tags: pin an immutable version tag or digest, never `:latest`.
- `docker manifest inspect <ref>` (or the script here) for supported architectures.
- Image config: `Entrypoint`, `Cmd`, `WorkingDir`, `Env`, `ExposedPorts`, `Volumes`.
- Entrypoint scripts: do they `chown`, `su-exec`/`gosu`, use s6, start an SSH daemon,
  or create users? Those break under proot (see `references/proot-lessons.md`).
- First visit: admin wizard? Then `setupNotice: true`.
- License, data paths, what belongs in `@data` (settings/DB) vs `@storage` (movable library).
- Unpacked size with `scripts/measure-image-size.sh <registry> <repo> <tag>`.

## 3. Pick the update driver

Highest priority that fits: `apk` → `oci` → `stamp` → `pypi` → `manual`
(`manual` keeps the Update button and is excluded from Update all).

## 4. Design the catalog entry

Copy the closest existing app in `app/src/main/assets/apps.json`, then check:

- **id/name/description**: description is user-facing and also reused by the dashboard.
- **port**: unique across the catalog and none of `PortForwardCore.BUILTIN_PORTS`
  (8800, 8801, 8080, 8090, 8091, 8191, 8282–8284, 1053, 1055, 8022).
  proot shares the phone's network namespace, so the process must actually listen
  on the catalog port: set the app's `PORT` env and, if the image hardcodes another
  port, override `run` (the dashboard links to `port`).
- **arches**: only what the image really publishes (many are 64-bit only).
- **services**: `run` replaces the image's entrypoint *and* cmd; include the image
  entrypoint explicitly when you still need it. Use `args` to append.
- **env**: `{{secret}}` for generated stable secrets; never secrets in argv.
- **binds**: `@data/<dir>` for durable state, `@storage` for the movable library,
  `@helpers` only for Homedroid helper scripts.
- **storage**: only when users should be able to move the library to another volume.
- **install/uninstall**: `"true"` when the image provides everything.
- **update**: matches the driver and pins the same version as `images`/`install`.

## 5. Wire every surface

The full file-by-file list with insertion points is in `references/surfaces.md`.
Missing one usually fails a test: `resources.test.cjs`, `i18n.test.cjs`,
`dashboard-redesign.test.cjs` (MODULE_LOGOS must equal the PNGs),
`module-hardening.test.cjs` (setup-notice list), `AppsTest` (catalog count).

## 6. Add tests

- New `tests/<app>-stack.test.cjs`: pin, port, service shape, run command, binds,
  and the proot rationale (e.g. no `su-exec`/s6).
- One install test in `tests/dashboard-mock.test.cjs` (mock data is catalog-driven).
- Update setup-notice lists in `tests/module-hardening.test.cjs` and
  `app/src/test/java/dev/homedroid/SetupNoticeCoreTest.kt`.
- Update the catalog count and add assertions in
  `app/src/test/java/dev/homedroid/AppsTest.kt`.

## 7. Verify

```sh
node --test tests/*.test.cjs
source tools/dev.sh && ./gradlew testDebugUnitTest compileDebugKotlin lintDebug
```

With Node 22 add `NODE_OPTIONS=--experimental-sqlite` (the audiobookshelf test
needs it; the project targets Node 26). No dev tools yet: `tools/setup-dev.sh`.
Android runtime behavior (proot, Service, Activity UI) is not covered by these
tests - say so honestly in the PR.

## 8. Commit and open the PR

```sh
git add -A && git commit -m "Add <App> module"
git push -u origin feature/<app>-module
gh pr create --repo sudiptacmd/homedroid --base main \
  --head IFindMe:feature/<app>-module --title "Add <App> module" --body-file <body.md>
```

The PR body: summary, design decisions (especially proot choices), surfaces,
test results, and what still needs an emulator/phone smoke test. Verify it with
`gh api repos/sudiptacmd/homedroid/pulls/<n> --jq '{files, commits, additions}'`.
If `gh pr edit` fails on the Projects-classic GraphQL error, PATCH the body with
`gh api repos/.../pulls/<n> -X PATCH --input body.json`.
