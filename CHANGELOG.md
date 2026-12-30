# Changelog

What changed in each Homedroid release, newest first. Each release also has fuller notes in
[`docs/releases`](docs/releases) and on the [releases page](https://github.com/sudiptacmd/homedroid/releases).

## Unreleased

- Experimental chroot: choose in the dashboard which modules run in it. Nothing is chosen at first: after this update, modules that ran in the chroot return to proot until you choose them. Modules that mount a single file stay on proot.
- Experimental chroot: optionally run container-image modules in it too (off by default; modules in the chroot run as real root).
- Experimental chroot: modules get their own `/dev` with a working `/dev/shm`, and see USB disks mounted by Homedroid.
- Experimental chroot: backups, restores, updates, moves and uninstalls first get back files a module wrote as root. A USB disk is only unmounted once the modules using it have really stopped.
- Experimental chroot: a module's services all run the same way, chroot or proot, and a module going back to proot waits until its old root processes have ended.
- Experimental chroot: fix modules not finding files that proot had stored as links in their data folders.
- Experimental chroot: Git works with repositories made under proot, and container images get their own `/tmp`, which is emptied when their files go back to Homedroid.
- Fix USB disks not mounting on phones where root and Homedroid see separate mounts (not tried with a physical disk).

## 2.1.1

- Security: a device on your network could keep the dashboard from answering by holding many slow connections open; each address now gets a limited share.
- Fix modules losing access to their files when the experimental chroot was turned off, and finish the switch later if it was interrupted (#394).
- Chroot steps are kept in a log that survives a sudden restart, shown under "Root steps" in Diagnostics (#394).
- 32-bit ARM: try another way to read the time when Alpine's clock is wrong (#258, unconfirmed on a device).

See the [2.1.1 release notes](docs/releases/v2.1.1.md).

## 2.1.0

- New: run your own containers from an image, a `docker run` command or a Compose file (#354 by @ParthibGupta).
- New: the Syncthing and AdGuard Home pages ask for the dashboard password (#286), and scripts can use API tokens (#273), both by @kireetrastogi.
- New modules: Navidrome (#377 by @noobs1100) and HolyArrs (#327 by @juniormichieletto).
- New: running and installed modules first, with a filter (#322).
- New languages: Ukrainian (#363 by @VoronUA1), Korean (#364 by @kimjhjjang), German (#371 by @Bender2403) and Simplified Chinese (#306 by @hacker20181208).
- New: themed launcher icon (#355 by @Idogun-Success-Omokhagbor).
- Fix services stuck restarting after Android closed the app, because old copies still held their ports.
- Fix the Apps screen freezing on slow phones.
- Fix Battery guard losing control when the kernel turns charging back on (#378 by @Healyface), and warn when the phone isn't getting power (#264).
- Fix the Sonarr 5 login (#308 by @anganevagg) and cluster phones losing a working Tailscale address (#375 by @huytdps13400).
- Security: fix a request without a password that could crash the app over the network; affects 2.0.2 too.
- Security: encrypted routine passwords and tokens (#265), pinned and verified images (#271), and a confirmation on the computer before desktop commands (#267).

See the [2.1.0 release notes](docs/releases/v2.1.0.md).

## 2.0.2

- Fix Romm and Immich installation on older Alpine systems with Lua built into Valkey (#314, #318).
- Fix mobile dashboard drawer focus and scrolling (#256, #317).
- Move the language explanation into the Settings picker (#301, #304).
- Keep a failed HTTP connection from taking down the server (#269).

See the [2.0.2 release notes](docs/releases/v2.0.2.md).

## 2.0.1

- Fix the web dashboard opening to a blank page in 2.0.0 (#278); a new test compiles the whole dashboard script so a clash like this fails the build.
- Fix the app closing ("Homedroid keeps stopping") when a Tailscale, Caddy or llama.cpp helper timed out (#262).
- Immich and Romm install and load Valkey's Lua module, which Alpine 3.25 ships separately (#253, #254 by @morrolinux).

See the [2.0.1 release notes](docs/releases/v2.0.1.md).

## 2.0.0

- New: optional root features (keep-alive, standard ports, repeater routing, USB disks, CPU profile, scheduled reboot, experimental chroot, Battery guard root control); off by default, Homedroid never roots a phone.
- New: scheduled module backups with restore (#137), port forwarding (#112), module start order (#78).
- New: opt-in silent self-update on Android 12+ (#259) and a daily window for automatic module updates (#131).
- New modules: Node-RED (#251) and BrightBean Studio (#236).
- New: Tailscale login server for Headscale (#162), Morning Briefing options (#222), Dock storage tiles (#75).
- Homedroid explains each sensitive permission before Android asks.
- Fix the Wi-Fi repeater leaving its network up (#234), YTPTube file actions through `.env` (#249), and the 32-bit clock (#258, unconfirmed on a device).
- Security review of everything new in 2.0.

See the [2.0.0 release notes](docs/releases/v2.0.0.md).

## 1.3.0

- Alpine Linux 3.25 with AdGuard Home 1.0.0; existing installs move over on their first Alpine-package update, after a confirmation (#199).
- New: optional read-only viewer password for the dashboard (#219).
- New: download progress bar for module installs and updates, on the dashboard and the phone.
- New modules: IR blaster (#216), YTPTube (#191) and opencode (#218).
- New: the Tailscale card warns when another VPN app holds a tailnet address (#206).
- Most of the web dashboard is translated into Portuguese (Brazil), Arabic and Russian.
- Security: logins out of the polled status, no `.git` in served deploys, no forged visitor IP, no SSH home in modules, separate panel cookie, body limits, unlock to approve pairing, encrypted AI keys, checked app updates.
- Fix a crash in diagnostics and the MCP log tool on Android (#235).
- Fix the clock in 32-bit Alpine on older kernels (#203), local AI in CPU mode on phones with old Vulkan drivers (#213), and Jellyfin on 32-bit phones (#238).

See the [1.3.0 release notes](docs/releases/v1.3.0.md).

## 1.2.3

- Security: generated logins (AdGuard Home, qBittorrent, Syncthing, aria2, Stalwart mail) are read from their files for the module card and are no longer printed to service logs.
- Security: the MCP `get_service_logs` tool masks logins, tokens and keys before returning log lines (#207).
- New language: Russian in the Android app, web dashboard, Direct Share and website (#208).
- The show-password button can be reached with a D-pad, remote or keyboard, on the phone and on the web dashboard login (#200).
- Tailscale logs the DNS port mapping it starts with, to help diagnose tailnet DNS on port 53 (#206).
- The README and website state that Android 8.0 or newer is required, and what older phones show when installing (#204).

See the [1.2.3 release notes](docs/releases/v1.2.3.md).

## 1.2.2

- First published build with the 1.2.1 changes; the 1.2.1 build stopped at its security check and was never released.
- Security: update the libraries in the bundled SSH server, Caddy, cloudflared and Tailscale to fix newly published vulnerabilities (`pkg/sftp`, `x/net`, `x/crypto`, `go-jose`). Caddy no longer includes go-jose v3 (#192).
- Security: an app whose first-run login doesn't exist yet (Audiobookshelf) can't be published over Tailscale Serve or Funnel, and **Clear data** removes its Tailscale route.
- Show the active Wi-Fi or Ethernet address as the dashboard link instead of the first network interface (#185).
- Fix a Home Assistant reinstall stopping at `rm: can't stat ... .l2s` after an earlier failed attempt (#190).

See the [1.2.2 release notes](docs/releases/v1.2.2.md).

## 1.2.1

- Updating, installing, enabling or disabling a module, and most setting changes, now restart only the services they affect. Other modules, SSH sessions, streams and tunnels keep running instead of the whole server restarting.
- Add the OpenTubeX sync server module (#132).
- Add **Keep logs in memory only** (Settings → Server), off by default: service, install, Caddy access, SSH session and MCP audit logs stay in memory and are lost on restart (#146). With it off, logs are now written every few seconds instead of line by line, which cuts storage writes.
- Local AI models now need Android 10 or newer. On Android 8 and 9, llama.cpp could not start and restarted forever; the AI page now says why instead (#175).
- Home Assistant is offered only on 64-bit phones. On 32-bit ARM its Python packages had to compile on the phone and the install failed (#177).
- The diagnostics report also masks public and tailnet IP addresses, email addresses, MAC addresses, UUIDs and Tailscale node keys and names, not only passwords, keys and tokens.
- IPCam stays armed across server restarts (#141). If you armed it on the phone, it comes back when the server starts again; on Android 11 and later, after a reboot it comes back the next time Homedroid is opened. Turning it off on the phone, from its notification or by disabling IPCam keeps it off.
- Fix Romm's database failing its first start on Android, which left Romm unable to sign in to MariaDB. Installs stuck in that state repair themselves on the next start.

See the [1.2.1 release notes](docs/releases/v1.2.1.md).

## 1.2.0

- Security: stop treating connections from 127.0.0.1 as trusted. qBittorrent requires its login, Caddy's admin API moves to a private socket, and the dashboard firewall applies to tunnel and tailnet traffic. Pairing codes, the local AI port, Immich and Romm data stores, Vaultwarden sign-up and AdGuard Home are tightened too.
- Warn on the module card that the first visitor to Home Assistant, Immich, Jellyfin, Romm or Seerr becomes its administrator.
- Add a redacted diagnostics report (Settings → Diagnostics) for bug reports.
- Add the El Capitane theme (light and dark) and preset.
- Fix the Cloudflare solver listening on IPv6 only, which stopped Prowlarr linking to it (#136).
- Refuse to empty a "library" that is a whole storage volume or a shared folder (#25).
- Tailscale: per-app Serve and Funnel routes now persist across restarts and updates. Routes added by hand with `tailscale serve` are replaced on each apply, so set them in the Tailscale settings instead.
- Bookmark a single dashboard menu: hold (or right-click) a menu item and choose **Copy direct link**, then open `http://<phone>:8800/ai`, `/files`, `/deploys` and so on. A direct link shows just that page, with **Open dashboard** back to the full dashboard, and asks for the dashboard password as usual.
- Fix Jellyfin and other services appearing only intermittently on the network: Homedroid keeps
  the multicast lock while the server runs, so SSDP and mDNS discovery is no longer filtered.
- The home screen warns while the server runs and battery optimization may cut the connection with
  the screen off, and opens the allow-background-activity prompt.
- Add the Romm and Fireshare modules, Minecraft low-RAM presets and plugin manager, and Spanish in the phone app.

See the [1.2.0 release notes](docs/releases/v1.2.0.md).

## 1.1.0

- Add the n8n workflow automation and Audiobookshelf modules, both with no exposed first-run page.
- Add Battery guard (experimental): a smart plug keeps a plugged-in phone between two battery levels.
- Support Android 8.0 and 8.1, and add Traditional Chinese (Taiwan) to the phone app.
- Fix Java 21 and 25 failing to start on some Android 12 and 13 phones, so newer Paper versions run.
- Updating a module restarts only that module, keeps it installed throughout, and logs survive restarts and app updates.
- Homedroid Desktop on macOS translates PC shortcuts and presses real media keys.

See the [1.1.0 release notes](docs/releases/v1.1.0.md).

## 1.0.0

- First stable release: everything from the 0.9 betas.
- Minecraft: choose the Paper version, with the matching Java 17, 21 or 25 runtime, and accept the EULA from the module card.
- Fix Immich's Valkey crash-loop on ARM64 kernels with the copy-on-write bug.
- Fix Syncthing's web UI hanging on Android.
- Add Arabic to the phone app, Direct Share and module search.

See the [1.0.0 release notes](docs/releases/v1.0.0.md).

## 0.9.8.2 beta

- Direct Share sends a batch with one acceptance and can receive large files in Safari over HTTPS.
- Support Android 9 and add filex for share links, file requests and WebDAV.
- Add a Minecraft Java Edition 1.21.4 server with Paper for 64-bit phones.
- Repair Jellyfin artwork dependencies and first login for Radarr, Sonarr and Prowlarr.
- Keep Android responsive during server shutdown and restore Windows 10 Desktop startup.
- Show the total GitHub app downloads on the website.

See the [0.9.8.2 release notes](docs/releases/v0.9.8.2-beta.md).

## 0.9.8.1 beta

- **Direct Share:** browsers with the sharing page open can discover one another on the LAN
  and transfer files without a dashboard login. Plain HTTP works on a trusted LAN, with
  file data encrypted by WebRTC and a notice about device identity.

See the [0.9.8.1 release notes](docs/releases/v0.9.8.1-beta.md).

## 0.9.8 beta

- **Direct Share:** pair browsers with a one-time invitation and send files over an encrypted,
  direct WebRTC connection on the local network.
- **Modules:** the dashboard displays bundled app logos. Eclipse Mosquitto is available with a
  unique default password for MQTT clients. Requested in [#46](https://github.com/sudiptacmd/homedroid/issues/46).
- **USB storage:** Files can probe known removable mount paths when Android prevents listing
  `/mnt/media_rw`. This follows up on [#42](https://github.com/sudiptacmd/homedroid/issues/42).

See the [0.9.8 release notes](docs/releases/v0.9.8-beta.md).

## 0.9.7 beta

- **Apps and Modules:** Search by name or ID. The Android app library and web dashboard sort their
  lists alphabetically. Contributed in [#51](https://github.com/sudiptacmd/homedroid/pull/51).
- **Temperature:** The dashboard and Dock mode skip battery charge gauges when selecting a CPU
  temperature. Contributed in [#49](https://github.com/sudiptacmd/homedroid/pull/49).
- **USB storage:** Homedroid can discover readable drives that Android mounts under `/mnt/media_rw`
  without publishing an alias under `/storage`. Reported in [#42](https://github.com/sudiptacmd/homedroid/issues/42).

See the [0.9.7 release notes](docs/releases/v0.9.7-beta.md).

## 0.9.6.9 beta

- **Web hosting:** Caddy defaults to the numeric loopback address `127.0.0.1:2019` for its
  admin API, so startup and reload work on Android devices that cannot resolve `localhost`.
  Existing Caddyfiles keep their contents, and any explicit admin setting still takes precedence.
  Reported in [#44](https://github.com/sudiptacmd/homedroid/issues/44), with the fix started in
  [#45](https://github.com/sudiptacmd/homedroid/pull/45).

See the [0.9.6.9 release notes](docs/releases/v0.9.6.9-beta.md).

## 0.9.6.8 beta

- **Vaultwarden:** a self-hosted Bitwarden-compatible password manager, loopback-only with a
  hashed admin token and a setup guide for HTTPS. Apps can declare `"openable": false`.
  By @juniormichieletto in [#39](https://github.com/sudiptacmd/homedroid/pull/39).
- **Syncthing:** peer-to-peer folder sync with a generated web UI login and telemetry off.
  By @juniormichieletto in [#38](https://github.com/sudiptacmd/homedroid/pull/38).
- **aria2:** a lightweight torrent client that Radarr, Sonarr and Prowlarr connect to.
  By @blackout314 in [#21](https://github.com/sudiptacmd/homedroid/pull/21).
- **Cloudflare solver:** passes Cloudflare checks for Prowlarr with the phone's WebView, off by
  default and loopback-only. By @UjjwalBudha in [#36](https://github.com/sudiptacmd/homedroid/pull/36).
- **Security:** the solver refuses every spelling of a local address and names that resolve to
  one; aria2's RPC listens on this phone only.
- **Website:** the language switcher sits in the top right on phones.

See the [0.9.6.8 release notes](docs/releases/v0.9.6.8-beta.md).

## 0.9.6.6 beta

- **Servers stop restarting in a loop on Android 11 and 12:** where Android's `setsid` forks and
  exits at once, Homedroid now waits with `setsid -w` and stops the real process group.
  Reported in [#31](https://github.com/sudiptacmd/homedroid/issues/31), fixed in
  [#34](https://github.com/sudiptacmd/homedroid/pull/34).
- **32-bit phones can install apps again:** on "TLS: server certificate not trusted", Homedroid
  adds the phone's trusted certificates to Alpine's and retries, then falls back to http (package
  signatures are still checked). Reported in [#28](https://github.com/sudiptacmd/homedroid/issues/28).
- **USB drives show up in Files:** read-only drives and drives missing from Android's storage list
  are now found and labelled "USB drive". Reported in [#24](https://github.com/sudiptacmd/homedroid/issues/24).
- **Website download links only move once a release is built:** no more "Page not found" while
  the APKs are building. Reported in [#33](https://github.com/sudiptacmd/homedroid/issues/33).

See the [0.9.6.6 release notes](docs/releases/v0.9.6.6-beta.md).

## 0.9.6.5 beta

- **Local AI starts on Android 17:** every model crashed in a restart loop with
  `CANNOT LINK EXECUTABLE "/system/bin/setsid": cannot locate symbol "_ZNSt3__113__hash_memoryEPKvm"`,
  because the AI runtime's library path also reached Android's own `setsid`. It now reaches only
  llama.cpp. Reported in [#27](https://github.com/sudiptacmd/homedroid/issues/27).
- **Deleting an app's library takes a typed confirmation:** removing an app or clearing its data
  with "Also delete everything in the library" ticked now shows the folder and every other app
  that uses it, and needs the word "delete" typed, in the Android app and the web dashboard. The
  server refuses the request without it. Prompted by
  [#25](https://github.com/sudiptacmd/homedroid/issues/25).
- **Homedroid Desktop no longer freezes after Unpair:** Unpair deadlocked the companion, so its
  control page stopped updating and the webcam could not connect. The status page also no longer
  waits on camera settings while holding other locks.
- **The Windows 11 virtual camera works:** "Homedroid Camera" now appears to Windows apps and
  delivers 1280x720 at 30 fps in NV12, YUY2 or RGB32. Before, Windows could not activate it, and
  frames could not reach the Frame Server service that hosts it.
- **Dashboard switches are clear in single-colour themes:** off is an outlined track, on a filled
  one.

See the [0.9.6.5 release notes](docs/releases/v0.9.6.5-beta.md).

## 0.9.6.4 beta

- **Installed apps show whether an update is really available:** each app now shows Update
  (highlighted), Up to date or Checking..., or a notice when the check failed, in which case Update
  stays clickable. A new "Check for updates" button rechecks, and "Update all" updates only the
  outdated apps, one by one, within one restart. Works in both the web dashboard and the Android app.
  Contributed by [@juniormichieletto](https://github.com/juniormichieletto) in
  [#22](https://github.com/sudiptacmd/homedroid/pull/22).
- **Tailscale now starts on the phones 0.9.6.2 missed:** on some Android 11+ phones Tailscale still
  crashed at startup with `netmon.New: route ip+net: netlinkrib: permission denied`. The fallback
  added in 0.9.6.2 asked Android to open the same kind of network socket that Android blocks, so it
  failed too. It now asks for the address list without that step, the way Android's own
  `getifaddrs` does. If the fallback ever fails, the Tailscale log now shows why instead of only
  the first error. Phones where Tailscale already worked are unaffected. Reported in
  [#17](https://github.com/sudiptacmd/homedroid/issues/17) and
  [#20](https://github.com/sudiptacmd/homedroid/issues/20); fix by
  [@juniormichieletto](https://github.com/juniormichieletto) in
  [#23](https://github.com/sudiptacmd/homedroid/pull/23).
- **Rebuilding native binaries after a patch change** now starts from a clean copy of the cached
  source, so a changed patch no longer clashes with an older one.

See the [0.9.6.4 release notes](docs/releases/v0.9.6.4-beta.md).

## 0.9.6.2 beta

- **Tailscale starts on more phones:** on some Android 11+ phones (reported on Samsung One UI,
  Android 15) the Tailscale module crashed at startup with
  `netmon.New: route ip+net: netlinkrib: permission denied`, because Android blocks the call that
  lists network interfaces. Tailscale now falls back to a call Android still allows. Phones where
  it already worked are unaffected. Reported in
  [#17](https://github.com/sudiptacmd/homedroid/issues/17).

See the [0.9.6.2 release notes](docs/releases/v0.9.6.2-beta.md).

## 0.9.6.1 beta

- **A calmer sidebar:** the heavy scrollbar on the slim Rail and the sidebar is gone. A soft
  fade on the cut-off edge and a small chevron now show that the menu scrolls.
- **Less empty space on big screens:** the Overview fills wide monitors (the Terminal theme's list
  style used to stop at 820 px), services flow into columns, vitals sit side by side, and content
  is centred instead of hugging the left edge.
- **Fixed:** a stray 1 px page scrollbar on short pages.

See the [0.9.6.1 release notes](docs/releases/v0.9.6.1-beta.md).

## 0.9.6 beta

- **Automated movies and TV:** Prowlarr, Radarr, Sonarr and Jellyseerr (now called Seerr) join
  the app library. Ask for a movie or show and the phone finds it, downloads it with
  qBittorrent and files it in Jellyfin. Homedroid wires the apps together, so there are no API
  keys to copy between them. Sonarr is version 5, Sonarr's test release, because version 4
  can't run on Android. Requested in
  [#15](https://github.com/sudiptacmd/homedroid/issues/15).
- **Know what each module costs:** typical memory and CPU use on every module, in the
  dashboard, the phone app and [the module table in the README](README.md#how-much-memory-and-cpu-each-module-needs).
- **A tighter phone app:** a denser Overview that fits small phones and spreads out on
  tablets, one-row app actions, and less empty space throughout.
- **Fixed:** the web terminal, which didn't open in 0.9.5.
- **Security updates** for the Go libraries inside Caddy, cloudflared and Tailscale.

See the [0.9.6 release notes](docs/releases/v0.9.6-beta.md).

## 0.9.5 beta

- **A redesigned phone app:** Material 3, wallpaper colours on Android 12+, OLED black and
  burn-in protection. The app library and settings have been rebuilt too.
- **A dashboard you can arrange:** six layouts (sidebar, rail, top bar, split, focus and kiosk),
  13 themes, font choices, overview widgets and a Ctrl/Cmd+K command palette. Preferences live
  on the phone and follow you between browsers.
- **Dock mode:** five clock faces, live server tiles, a red night mode and OLED care. Works
  while charging or as Android’s screen saver. Four status widget sizes and a new clock widget.
- **MacroPads + Homedroid Desktop:** custom phone buttons for your computer, plus a wireless
  phone webcam. Linux, Windows and macOS companion downloads below.
- **Hosting from the dashboard:** add your own domain, keep dynamic DNS (DuckDNS or Cloudflare)
  updated, set firewall rules and read request logs. Go, PHP, Bun and Deno join Node.js, Python
  and static deployments. Upload ZIP/tar archives, trigger deploys from CI, run build pipelines
  and roll deployments across load-balanced cluster phones.
- **MCP and databases:** let AI assistants such as Claude, Cursor and VS Code manage the server
  over MCP, with write tools off until you allow them and an on-phone agent that asks before
  it changes anything. Browse SQLite databases with a schema diagram and a SQL console, or use
  the JSON document store.
- **Your own mail server:** install Stalwart from the app catalog and follow the guided setup
  in the dashboard. It lists the DNS records to copy, runs health checks and shows the settings
  for your mail apps. Many home internet providers block port 25, so you may need a relay.
- **Wi-Fi repeater:** the phone hosts a Wi-Fi Direct network and shares its connection through
  a built-in HTTP, SOCKS5 and PAC proxy. Join with a QR code. It is proxy-based, so apps that
  ignore proxy settings will not work.
- **Security and fixes:** PIN/biometric app lock, Keystore-encrypted secrets, DNS install fixes,
  configurable SSH port, a terminal that works with SSH off, and installed-app updates from
  the phone or dashboard.

- **Camera controls and a custom MacroPads look:** zoom, torch, focus, exposure, white balance
  and presets for the PC webcam; backgrounds, fonts and icons for the button deck.

See the [0.9.5 release notes](docs/releases/v0.9.5-beta.md).

## Older releases

- [0.9.4 beta](docs/releases/v0.9.4-beta.md)
- [0.9.3 beta](docs/releases/v0.9.3-beta.md)
- [0.9.2 beta](docs/releases/v0.9.2-beta.md)
- [0.9.1 beta](docs/releases/v0.9.1-beta.md)
- [0.9.0 beta](docs/releases/v0.9.0-beta.md)
- [0.8.5 beta](docs/releases/v0.8.5-beta.md)
- [0.8.4](docs/releases/v0.8.4.md)
- [0.8.3](docs/releases/v0.8.3.md)
- [0.8.1 beta](docs/releases/v0.8.1-beta.md)
- [0.4.1 beta](docs/releases/v0.4.1-beta.md)
