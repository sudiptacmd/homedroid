# v2.0.0 security review: network-facing features and data handling

Source review with unit tests of the new 2.0 features: port forwarding, scheduled backups and restore, app archives
(backup, Move), app updater and automatic updates, Tailscale login server, start order, routines briefing options,
the YTPTube env change, every new `/api/*` endpoint and their dashboard pages. Not a penetration test, and nothing was
run on a device.

## Findings

| # | Severity | Finding | Status |
|---|----------|---------|--------|
| 1 | Medium | `AppArchive.read` let an archive entry of type link or file be named exactly like a root (`appdata`, `data0`). A hostile `.hdmove` (a file on a USB drive, or a Move source) could replace the module's data folder with a symlink to another path on the phone; later entries were refused, but the link stayed, and the restore/Move that follows (`rm -rf` of the folder's children, module data binds) would act through it. | Fixed: `read(..., foldersOnly = true)` (used by backup restore and the Move receiver) refuses any non-folder entry named after a root. Test `aLinkOrFileCannotReplaceAModuleFolder`. The single-file mode used by file transfers is unchanged. |
| 2 | Low | `PortForwarder` accept loop returned on any `IOException`, so a transient failure such as running out of file descriptors under a connection flood ended the listener while the rule still showed "Listening". | Fixed: only a closed listener ends the loop; otherwise it waits 200 ms and continues. |
| 3 | Low (documentation) | Backups (`.hdmove`) are plain archives of module settings and databases (possibly generated passwords, tokens) written to a user-chosen folder, usually on shared storage or a USB drive. Other apps with All files access, or anyone with the drive, can read them; FAT/exFAT drives have no permissions. | Accepted and documented: the Backups page now says archives are not encrypted and should be kept on a drive only the user uses. Encryption was not added: it needs a key the user must keep (losing it makes backups useless) and a key-management UI; keeping archives in app-private storage defeats the purpose (they must survive uninstall and live on a USB drive). Recommend a future opt-in passphrase. |
| 4 | Low | Pre-restore archives (`*.pre-restore.hdmove`) are never pruned by design, so repeated restores grow the backup folder. | Accepted: the user is told they are kept and can delete them. |
| 5 | Low | Backup files carry no module id inside; a file renamed to `<module>-<time>.hdmove` is accepted for that module if its roots fit (`checkRoots`). Restoring needs the typed module name, and contents are confined to the module's own folders. | Accepted: a backup is trusted input from the user's own drive, same trust as installing the module. |
| 6 | Low | Rules that listen on "This phone only" skip the Firewall check (only local programs, tunnels and Tailscale userspace can reach them), so any app on the phone, or a compromised module, can reach LAN devices through them. Such programs can already reach the LAN directly; on Android versions that gate local-network access per app this would be a bypass. | Accepted, as documented in the code; the rule form labels it "This phone only (Tailscale, tunnels)". |
| 7 | Low | `bind = all` with an empty Firewall allows every client that can reach the port (LAN, Tailscale peers, a public IPv6 address). That is the feature; destinations stay limited to private ranges. | Accepted. Users can restrict clients with Firewall "web" rules. |
| 8 | Low | The updater and the daily auto-update consider pre-releases (every beta is one), so a user who enabled silent updates on a stable build is moved to later betas. | Accepted: pre-existing release policy; the settings are opt-in and off by default. |
| 9 | Low | Update download URLs only have to be `https://`; the release JSON comes from api.github.com over TLS, and the signature check (same signers, no downgrade by version code) is what protects the install, plus SHA256SUMS (required for unattended installs). A swap of `cache/update.apk` between verification and the copy to PackageInstaller by something running as the app uid can only produce an APK Android itself accepts as an update (same signer, not older). | Accepted. |
| 10 | Low | Saved Tailscale auth key is sent to whichever login server the admin saves. | Accepted: admin-only setting; the field text says it replaces Tailscale's server. |
| 11 | Info | YTPTube no longer pins `YTP_BROWSER_CONTROL_ENABLED=false`; it relies on upstream's default (off) and the user's `config/.env`. `tests/ytptube-opencode.test.cjs` pins that the catalog does not set it. | Accepted; re-check the upstream default when bumping the image. |
| 12 | Info | Cluster peers may call `backups`, `update` and `tailscale` endpoints (but not change port forwards). Peers are fully trusted by design (they can already open terminals and read files), see the 0.9.0 review. | Accepted. |

## What was reviewed and found sound

- **Port forwarding.** Destinations are checked after name resolution, on every connection, and the connection goes to the
  resolved address that was checked, so DNS rebinding to a public, loopback or own address is refused (IPv4-mapped IPv6 is
  folded to IPv4 first; zero-padded and numeric-only hosts are rejected; `localhost` names are refused). Listen ports are
  1024-65535 and never Homedroid's or a module's. Limits: 32 rules, 64 connections per rule, 256 in all, 128 UDP sessions,
  idle timeouts, 40-character names. Peers can read but never change rules; viewers see nothing (not in the viewer allow-list).
- **Backups and restore.** Module ids are matched by a strict pattern and must be in the catalog; file names are matched
  exactly (regular files only, links ignored); deletion lists only exact backup names inside the module's backup folder
  (resolved path must be that folder); destinations are resolved and must lie inside a known volume; the archive is never
  written inside the data it archives; roots in the archive must belong to the module; the module name must be typed; restore
  keeps the current state first. Archives are uncompressed, so there is no decompression bomb: every file entry must supply its
  declared bytes, and free space is checked first. Entry names with `..`, empty or `.` parts, NUL bytes, unknown roots, or a
  link in the way are refused.
- **Updater.** Same package name, same signers and no lower version code are required before the session is opened; unattended
  installs additionally need SHA256SUMS with an entry for that APK and a newer release; downloads are capped at 512 MB (checked
  against the header and while reading) and SHA256SUMS at 64 KB; the receiver is not exported; settings changes need an admin
  session (viewers can only `GET /api/update` without `refresh`).
- **Tailscale login server.** Only `https://host[:port][/path]` (no user info, query, fragment, spaces, control or non-ASCII
  characters), passed as a single argument (no shell), auth key by file with owner-only permission.
- **Start order.** Waits connect to loopback ports only, time out after a minute, and cycles are refused; module ids come from
  the catalog.
- **Routines briefing options.** Counts, characters, prompt lengths (4000), control characters and the timeout are range-checked
  server-side. Feed fetching (SSRF) is pre-existing and unchanged.
- **Endpoints.** Every new route sits behind the session/bearer check and `AuthSecurity.browserAllowed` (custom header or bearer
  for writes, no cross-site). The viewer allow-list is deny-by-default and contains none of the 2.0 endpoints
  (test added). Dashboard pages escape server values with `esc()`; user data (names, hosts, paths, errors) is in `translate="no"`.

## Not reviewed

Android runtime behaviour (PackageInstaller prompts, USB volumes, proot), the root features (covered by another review), and
whether `NetworkInterface` lists every own address on all Android versions (the own-address refusal is loop prevention, not a
security boundary: services on loopback stay unreachable because loopback destinations are refused).
