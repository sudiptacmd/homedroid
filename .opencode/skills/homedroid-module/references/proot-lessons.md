# proot lessons from real modules

Homedroid runs every module under `proot -0`: the process sees itself as
**uid 0**, but there is no real privilege change. `chown` is a no-op, `setuid`
to another user does not give a clean multi-user environment, and an Android
app cannot bind ports below 1024 even as fake root.

## What breaks

- Images that start as root and then drop privileges with
  `su-exec`/`gosu`/`s6`/`runuser`: the target user cannot really own or write
  the data folders, because `chown` did nothing.
- Multi-user sandboxes (each plugin as its own Linux user).
- `sshd` on port 22 (privileged port).
- Anything that expects a real `docker`/`systemd`/capabilities.

## What to do instead

Run the app as the one fake-root user and bypass only the privilege-dropping
wrapper, keeping as much of the image's own entrypoint as possible.

- **Gitea** (`gitea/gitea`): the s6 tree runs `su-exec git gitea` and `sshd -D`
  on 22. The module passes its own command to `/usr/bin/entrypoint`, which then
  `exec`s it: regenerate `app.ini` from `/etc/templates/app.ini` with
  `envsubst`, apply `GITEA__*` overrides with `environment-to-ini`, run
  `gitea web` on the catalog port, disable SSH.
- **Termix** (`ghcr.io/termix-ssh/termix`): the entrypoint's root branch starts a
  plugin launcher that spawns each plugin as its own uid. Setting
  `TERMIX_PLUGIN_LAUNCHER=1` selects the plain-Node path; plugins share the
  module user, documented as one trust boundary.
- **Gramps Web** (`ghcr.io/gramps-project/grampsweb`): the entrypoint only
  migrates the user DB and `exec`s its command. Keep it and override the
  command with gunicorn on the catalog port; no privilege drop involved.

## Ports

Every module shares the phone's network namespace. Check the catalog and
`PortForwardCore.BUILTIN_PORTS` before choosing one, and make the process
listen on exactly the catalog `port` (the dashboard links there). When the
image hardcodes a port, override the command (e.g. `gunicorn -b 0.0.0.0:8093`).
Internal helper ports (a database, a cache, a backend behind nginx) must also
be unique: search the catalog for the number first.

## Secrets and private helpers

- `{{secret}}` gives each app a stable generated secret (stored in its data).
- Never put a password in argv: write a config file with `umask 077` and pass
  the file path. `tests/module-hardening.test.cjs` enforces this for
  valkey/redis services.
- Bind private services to `127.0.0.1`; loopback is not a trust boundary on
  Android, so keep the password requirement anyway.

## Binds

Prefer non-overlapping mounts: `@data/gitea` → `/data/gitea` and `@storage` →
`/data/git` instead of mounting `@data` at `/data` and `@storage` at
`/data/git/repositories`. Nested binds depend on proot ordering.

`@storage` is the folder users can move to another volume - put the library
there (media, repositories, documents), not the database or configuration.
`@data` is backed up/cleared with the module.

## Verification limits

Static tests (Node + JVM) check the catalog shape and dashboard, not proot
runtime. A real emulator/phone smoke test is required for install, first-run
wizard, persistence after restart and module interactions; the PR must say
when that was not possible.
