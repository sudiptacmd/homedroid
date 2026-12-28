<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/logo/homedroid-logo-dark.svg">
    <img src="docs/logo/homedroid-logo-light.svg" alt="Homedroid: turn an old Android phone into a home server" width="520">
  </picture>
</p>

# Homedroid: turn an old Android phone into a home server

[![Release](https://img.shields.io/github/v/release/sudiptacmd/homedroid?include_prereleases&label=release&color=2ea043)](https://github.com/sudiptacmd/homedroid/releases)
[![Build](https://img.shields.io/github/actions/workflow/status/sudiptacmd/homedroid/build.yml?branch=main)](https://github.com/sudiptacmd/homedroid/actions/workflows/build.yml)
[![GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-3ddc84)](LICENSE)
![Android 8+](https://img.shields.io/badge/Android-8%2B-3ddc84)
![No root](https://img.shields.io/badge/root-not%20needed-00e5ff)

**[English](README.md) | [Deutsch](README.de.md) | [العربية](README.ar.md) | [繁體中文（台灣）](README.zh-TW.md)**

**[Website](https://homedroid.seltiv.com/) · [Video guides](https://homedroid.seltiv.com/guides/) · [Download 2.1.1](https://github.com/sudiptacmd/homedroid/releases/tag/v2.1.1) · [Desktop companion](#homedroid-desktop) · [Send feedback](https://github.com/sudiptacmd/homedroid/issues/new/choose)**

That phone in your drawer still has a CPU, a camera, Wi-Fi and storage. It can do more than
hold a charge badly. **Homedroid turns an old Android phone into a self-hosted home server**:
Jellyfin, a NAS for USB drives and microSD cards, photo backup, web apps, local AI and home
automation. Install one APK, start the server, open the web dashboard. **No root or Termux.**

Since **0.9.6**, it also earns its place on the desk: a standby clock, a MacroPads button
deck and a wireless webcam through Homedroid Desktop. Free software, built by Sudipta Goswami.

## Who Homedroid is for

- **A personal file server without a PC running 24/7.** Turn an old Android phone into a home NAS for documents, photos, and backups. Access your files on your home network without paying to keep a desktop PC powered on around the clock.
- **A second life for spare Android phones.** Give the phone collecting dust in a drawer a new job as a home server for file sharing, Jellyfin, or photo backups.
- **Self-hosted tools for small teams.** Run lightweight internal web apps, team dashboards, and intranet pages for your small business on a spare Android phone. Your team can open them in a browser on the office network.

<img src="docs/screenshots/dashboard-overview-dark.png" width="1000" alt="Homedroid 0.9.6 web dashboard: an old Android phone home server, Forest theme, server health and live vitals">

*Phone screenshots are from an emulator. Dashboard screenshots use the actual dashboard with
mock API data, not hardware benchmarks. Last updated: 26 December 2026.*

## What’s new

**2.1.1** keeps the dashboard answering when a device on your network holds many slow connections open, and fixes modules losing
access to their files when the experimental chroot is turned off. See the [2.1.1 release notes](docs/releases/v2.1.1.md).

**2.1.0** stops services from getting stuck restarting after Android closes the app, puts the Syncthing and AdGuard Home pages
behind the dashboard password, and adds API tokens, your own containers, Navidrome, HolyArrs, a module filter, and Ukrainian,
Korean, German and Simplified Chinese. See the [2.1.0 release notes](docs/releases/v2.1.0.md).

**2.0.2** fixes Romm and Immich installation on older Alpine systems, improves mobile navigation,
shortens the language row in Settings and isolates connection failures. See the [2.0.2 release notes](docs/releases/v2.0.2.md).

**2.0.1** fixes the web dashboard opening to a blank page in 2.0.0, the app closing when a helper process timed out, and
Immich and Romm job queues failing without Valkey's Lua module. See the [2.0.1 release notes](docs/releases/v2.0.1.md).

**2.0.0** adds optional features for rooted phones, scheduled backups, safer updates and a lot of smaller controls. Homedroid
still needs no root and never roots a phone.

- **Root features (opt-in, off by default).** A Root page with switches for keep-alive, standard ports 80 and 53, Wi-Fi repeater
  routing without a proxy, USB disks formatted as ext4, f2fs, exFAT or NTFS, a CPU power profile, a scheduled reboot and an
  experimental chroot mode, plus a root charge control for Battery guard. See [Root features](#root-features-optional).
- **Module backups and restore.** Back up chosen modules on a daily or weekly schedule to a folder or USB drive, and restore one
  from a backup file. See [Module backups](#module-backups-and-restore).
- **Port forwarding.** Relay a port on the phone to a device on your home network. See [Port forwarding](#port-forwarding).
- **Updates.** Optional silent install of Homedroid updates on Android 12+ (with an optional daily automatic update), and an
  optional daily window for automatic module updates. See [Updates](#automatic-updates).
- **Module start order.** A module can wait for others to accept connections before its first start; Home Assistant now waits for
  Mosquitto. See [Module start order](#module-start-order).
- **Smaller changes.** Morning Briefing options (articles per feed, characters per article, skipping intermediate summaries,
  editable prompts, a processing timeout), storage tiles in Dock mode for any drive or folder, a login server for self-hosted
  Headscale in the Tailscale settings, YTPTube file actions you can turn on through its `.env`, and a Wi-Fi repeater fix: Homedroid's
  Wi-Fi Direct group is now always removed when the repeater stops or fails to start.
- **Play Protect and permissions.** Homedroid explains each sensitive permission before Android asks, and
  [docs/permissions.md](docs/permissions.md) and [the Play Protect guide](docs/guides/play-protect.md) say what each one is for.
- **32-bit phones.** A fix for the clock system calls that made some armeabi-v7a phones fail in Alpine
  ([#258](https://github.com/sudiptacmd/homedroid/issues/258)). It has been written and unit-tested but not yet confirmed on a
  32-bit device, so please report whether it helped.
- **New modules:** Node-RED and BrightBean Studio.

See the [2.0.0 release notes](docs/releases/v2.0.0.md).

**1.3.0** moves to Alpine Linux 3.25 (AdGuard Home 1.0), adds a read-only viewer password, a download progress bar,
an IR blaster module and the YTPTube and opencode modules, translates most of the web dashboard into Portuguese, Arabic
and Russian, fixes a crash in diagnostics, and closes the findings of a security audit. See the
[release notes](docs/releases/v1.3.0.md).

**1.2.3** keeps generated logins out of service logs (the module card reads them from their files instead), masks secrets in
the MCP log tool, adds Russian, makes the show-password button reachable with a TV remote or keyboard, and states the Android 8.0+
requirement more clearly. See the [release notes](docs/releases/v1.2.3.md).

**1.2.2** is the first published build with the 1.2.1 changes. It also updates the bundled SSH server, Caddy,
cloudflared and Tailscale libraries for newly published vulnerabilities, shows the right dashboard address on phones with
several networks, keeps apps without an admin account off Tailscale and fixes a Home Assistant reinstall after a failed attempt.
See the [release notes](docs/releases/v1.2.2.md).

**1.2.1** restarts only the services a change affects, so installing, updating or toggling a module no
longer restarts the whole server. It adds a **Keep logs in memory only** option and writes logs far less often, adds the OpenTubeX
sync server module, masks IP addresses and identifiers in diagnostics reports, keeps IPCam armed across server restarts and fixes Romm's first start.
Local AI now needs Android 10+, and Home Assistant needs a 64-bit phone. See the [release notes](docs/releases/v1.2.1.md).

**1.2.0** is a security release: connections from 127.0.0.1 are no longer trusted, which tightens
qBittorrent, Caddy, the dashboard firewall, pairing and several modules. It also adds a diagnostics report
for bug reports, the El Capitane theme, and the Romm and Fireshare modules. If you use a dashboard
allow-list, add 127.0.0.1 to keep Tailscale and tunnel access. See the [release notes](docs/releases/v1.2.0.md).

**1.1.0** adds the n8n and Audiobookshelf modules, Battery guard (experimental smart-plug
charging limits), Android 8 support and Traditional Chinese. Java 21 and 25 now start on phones
where newer Paper versions failed, updating a module restarts only that module and keeps it
installed, and logs survive app updates. See the [release notes](docs/releases/v1.1.0.md).

**1.0.0** is the first stable release. Minecraft (Paper) lets you pick the Paper version, with the
matching Java runtime and one-tap EULA acceptance. It also fixes Immich's Valkey crash-loop on some
ARM64 kernels and Syncthing's hanging web UI, and adds Arabic to the phone app. See the
[release notes](docs/releases/v1.0.0.md).

**0.9.8.2 beta** adds Android 9 support, filex, Minecraft (Paper), and batch transfers in Direct
Share. Safari can receive large files over trusted HTTPS. This beta also fixes Jellyfin artwork
dependencies, first login in the Arr apps, and Windows 10 companion startup. See the
[release notes](docs/releases/v0.9.8.2-beta.md).

**0.9.8.1 beta** adds a guest device list to Direct Share. Open the same LAN address in both
browsers, choose a device, and send files directly. See the [release notes](docs/releases/v0.9.8.1-beta.md).

**0.9.8 beta** adds Direct Share for encrypted browser-to-browser transfers, app logos on the
dashboard’s Modules page, and an Eclipse Mosquitto module for MQTT. Files can also locate more
USB mounts when Android limits directory listing. See the [release notes](docs/releases/v0.9.8-beta.md).

**0.9.7 beta** adds search to the Android app library and dashboard Modules, corrects CPU
temperature readings on phones with a battery charge gauge named `soc`, and discovers more USB
drives on Android 11 and later. See the [release notes](docs/releases/v0.9.7-beta.md).

**0.9.6.9 beta** fixes web hosting on Android devices that cannot resolve `localhost`
when Caddy starts ([#44](https://github.com/sudiptacmd/homedroid/issues/44)).
**0.9.6.8 beta** adds four community modules: Vaultwarden (password manager), Syncthing (folder
sync), aria2 (a light torrent client) and a Cloudflare solver for Prowlarr, with their address
filter and RPC binding hardened.
**0.9.6.6 beta** stops servers restarting in a loop on some Android 11 and 12 phones
([#31](https://github.com/sudiptacmd/homedroid/issues/31)), lets 32-bit phones install apps
again ([#28](https://github.com/sudiptacmd/homedroid/issues/28)) and shows USB drives in Files
([#24](https://github.com/sudiptacmd/homedroid/issues/24)).
**0.9.6.5 beta** fixes local AI crashing on Android 17
([#27](https://github.com/sudiptacmd/homedroid/issues/27)) and asks you to type "delete" before an
app's library is deleted. Homedroid Desktop no longer freezes after Unpair, and its Windows 11 virtual camera
now shows up in Windows apps.
**0.9.6.4 beta** shows whether an installed app really has an update (Update highlighted, Up to date,
or Checking...), adds a "Check for updates" button and an "Update all" button that updates only the
outdated apps, one by one, in both the dashboard and the Android app
([#22](https://github.com/sudiptacmd/homedroid/pull/22)). It also finishes the Tailscale fix for phones that
block the network interface list ([#17](https://github.com/sudiptacmd/homedroid/issues/17),
[#20](https://github.com/sudiptacmd/homedroid/issues/20)): 0.9.6.2 still crashed on some of them. **0.9.6.2 beta** added the first fallback. **0.9.6.1 beta** calms the dashboard
sidebar scrollbar and uses wide screens better. See the **[changelog](CHANGELOG.md)** for every
release.

## Download

Homedroid is **2.1.1**. Android 8.0+ is required. On Android 7 or older, installing the APK fails with
"There was a problem parsing the package" because the phone is too old; it is not a damaged download. Use ARM64 for most modern phones;
Immich, Home Assistant, Jellyfin and local llama.cpp need 64-bit; local llama.cpp also needs Android 10+. Per-ABI APKs are about 50 to 60 MB and the universal
APK is larger. Apps and AI models download separately.

| Phone | APK |
|---|---|
| Most phones, 64-bit ARM | [homedroid-2.1.1-arm64-v8a.apk](https://github.com/sudiptacmd/homedroid/releases/download/v2.1.1/homedroid-2.1.1-arm64-v8a.apk) |
| Older 32-bit ARM phones | [homedroid-2.1.1-armeabi-v7a.apk](https://github.com/sudiptacmd/homedroid/releases/download/v2.1.1/homedroid-2.1.1-armeabi-v7a.apk) |
| x86_64 emulators / compatible Chromebooks | [homedroid-2.1.1-x86_64.apk](https://github.com/sudiptacmd/homedroid/releases/download/v2.1.1/homedroid-2.1.1-x86_64.apk) |
| Not sure; larger download | [homedroid-2.1.1-universal.apk](https://github.com/sudiptacmd/homedroid/releases/download/v2.1.1/homedroid-2.1.1-universal.apk) |

Open the APK on the phone and allow installation from your browser or file manager, or run:

```sh
adb install homedroid-2.1.1-arm64-v8a.apk
```

Check APK downloads against [SHA256SUMS](https://github.com/sudiptacmd/homedroid/releases/download/v2.1.1/SHA256SUMS).
Signed releases install over earlier signed releases and keep your apps and data.
**Updating Homedroid:** dashboard → Settings → App updates. Android may ask for confirmation
on the phone. **Updating installed server apps:** use their Update button in Apps or Modules.

### Homedroid Desktop downloads

The companion is a small Rust binary, about 1 MB on Linux, with no separate language runtime.
Unpack it and run `homedroid-desktop` (`homedroid-desktop.exe` on Windows). With no arguments,
it opens a local control page at `http://127.0.0.1:8891`.

| Computer | 0.9.6 or newer download |
|---|---|
| Linux x86_64 | [homedroid-desktop-v2.1.1-linux-x86_64.tar.gz](https://github.com/sudiptacmd/homedroid/releases/download/v2.1.1/homedroid-desktop-v2.1.1-linux-x86_64.tar.gz) |
| Linux ARM64 | [homedroid-desktop-v2.1.1-linux-aarch64.tar.gz](https://github.com/sudiptacmd/homedroid/releases/download/v2.1.1/homedroid-desktop-v2.1.1-linux-aarch64.tar.gz) |
| Windows x86_64 | [homedroid-desktop-v2.1.1-windows-x86_64.zip](https://github.com/sudiptacmd/homedroid/releases/download/v2.1.1/homedroid-desktop-v2.1.1-windows-x86_64.zip) |
| macOS Intel + Apple Silicon | [homedroid-desktop-v2.1.1-macos-universal.tar.gz](https://github.com/sudiptacmd/homedroid/releases/download/v2.1.1/homedroid-desktop-v2.1.1-macos-universal.tar.gz) |

[All releases](https://github.com/sudiptacmd/homedroid/releases) ·
[Desktop setup and permissions](desktop/README.md) ·
[Desktop protocol](docs/desktop-protocol.md)

## Getting started

1. Install the APK and open Homedroid.
2. Tap **Start server**. Copy the dashboard address, such as `http://192.168.1.20:8800`.
   **Dashboard login** shows the password.
3. Let it run in the background: **Settings → Battery settings → allow**. On Samsung, add
   Homedroid to *Never sleeping apps*. Follow the app’s Android 12+ process-limit guidance.
4. Open that address from a browser on the same trusted network, or tap **Open control panel**
   on the phone. Install the modules you want.
5. For SSH, add your public key (`~/.ssh/id_ed25519.pub`) under **Settings → SSH public keys**.
6. Keep the phone ventilated. Use a manufacturer charge limit if available. Do not leave a
   damaged or swollen battery in service.

```sh
ssh -p 8022 <phone-ip>                     # shell; `alpine` enters Alpine Linux
sftp -P 8022 <phone-ip>                    # files; put a website in www/
ssh -p 8022 <phone-ip> torrent 'magnet:?…' # download into Media/Downloads
ssh -p 8022 <phone-ip> torrent list        # progress
```

To run Linux tools beyond the built-in modules, see the [Alpine package guide](https://homedroid.seltiv.com/guides/alpine-packages/).

If a module install fails after Alpine is unpacked, open a new Terminal or SSH session and
run `PROOT_VERBOSE=2 alpine` to see where PRoot fails while starting the Alpine shell.

For remote access, enable **Tailscale** and follow its login link, or set up a **Cloudflare
Tunnel** with a hostname pointing to the service’s local port. Both work behind CGNAT without
router port forwarding. Each module includes a setup guide. The direct LAN address is HTTP;
use a trusted network or an encrypted tunnel. Other VPN services, such as ZeroTier, cannot run
the same way; see [Requirements and limitations](#requirements-and-limitations).

To use a self-hosted Headscale server instead of Tailscale's own, enter its `https://` address as the **Login server** in the Tailscale settings (dashboard or phone). Changing it signs the phone out of the old server, so log in again afterwards; leave it empty for Tailscale.

## What runs on the phone

| Service | What it does | Default port |
|---|---|---|
| Dashboard | Live vitals, modules, files, terminal, settings and updates | 8800 |
| SSH & SFTP | Public-key login, file transfer and SSH port forwarding | 8022, configurable |
| Caddy | Serves `~/www` and hosted sites | 8080 |
| Jellyfin | Media library with phone hardware encoding through MediaCodec | 8096 |
| Navidrome | Stream music to a browser or Subsonic client | 4533 |
| Audiobookshelf | Audiobook and podcast libraries with listening progress across devices | 13378 |
| Immich | Photo/video backup; machine learning disabled | 2283 |
| qBittorrent | Downloads into Jellyfin’s shared Media folder | 8081 |
| aria2 | Lightweight torrent client for the same folder, driven by Radarr/Sonarr over RPC | 6800 |
| Prowlarr | Torrent indexers in one place, synced to Radarr and Sonarr | 9696 |
| Cloudflare solver | Passes Cloudflare browser checks for Prowlarr indexers with the phone's WebView (FlareSolverr-compatible); this phone only | 8191 |
| Radarr / Sonarr | Find, download and file movies / TV shows | 7878 / 8989 |
| Jellyseerr (Seerr) | Search and request page that feeds Radarr and Sonarr | 5055 |
| HolyArrs | All-in-one media stack alternative to Radarr, Sonarr, Prowlarr and Seerr. It contacts `api.holyarrs.com` as soon as it starts and registers the install there; that server counts installs by country. **Count this install** (HolyArrs **Settings > General**) can only be turned off after that first contact | 6262 |
| Home Assistant | Network and cloud integrations (64-bit phones) | 8123 |
| IPCam | Live camera, photos, motion clips, microphone and spoken announcements | 8800 |
| Local AI | llama.cpp, chat, routines, OpenAI-compatible API at `/v1` | 8090 |
| AdGuard Home | DNS filtering, blocklists and query logs | UI 3000, DNS 1053 |
| Eclipse Mosquitto | Password-protected MQTT broker for Home Assistant and other smart home devices | 18830 |
| MongoDB | Document database with authentication always on, for the apps and scripts you run (64-bit phones) | 27017 |
| PostgreSQL | Relational SQL database for the apps and scripts you run yourself; every connection needs a password | 5432 |
| Network tools | Discovery, ping, traceroute, DNS, nmap, HTTP checks, whois, speed tests | 8800 |
| Wake on LAN | Magic packets for saved computers | 8800 |
| Battery guard | Switches a smart plug so a plugged-in phone's battery stays between two levels | 8800 |
| IR blaster | Sends infrared codes from the phone's own emitter (phones that have one; off by default; [guide](docs/guides/ir-blaster.md)) | 8800 |
| Cluster | Paired phones, service management and file/app moves over mutual TLS | 8801 |
| MCP server | Assistant tools, separate token, off by default | 8800, `/mcp` |
| Mail (Stalwart) | SMTP, IMAP and JMAP for your own domain; web admin | 2525, 2587, 4650, 9930, 8825 |
| Syncthing | Peer-to-peer folder sync with your computers and phones, no cloud account | UI 8384, sync 22000, discovery 21027 |
| Vaultwarden | Self-hosted Bitwarden password manager ([guide](docs/guides/vaultwarden.md)) | 8000 |
| filex | File sharing with links, file requests and accounts; WebDAV at `/dav/Files/` | 5212 |
| Minecraft (Paper) | Minecraft Java Edition server on 64-bit phones | TCP 25565 |
| n8n | Visual workflow automation with webhooks, schedules and API integrations | 5678 |
| Node-RED | Low-code flow editor for IoT, MQTT and home automation | 1880 |
| Romm | ROM library for retro games with scraping and play in the browser (64-bit phones) | 8095 |
| Fireshare | Share game clips and videos as a browsable gallery with public links | 8010 |
| OpenTubeX Sync | Sync server for OpenTubeX subscriptions, playlists, history and settings | 8180 |
| YTPTube | Web interface for yt-dlp: queue, schedule and watch downloads from YouTube and other sites (64-bit phones) | 8480 |
| opencode | AI coding agent with a web interface, reached over Tailscale HTTPS or a private domain (64-bit phones) | 4096 |
| BrightBean Studio | Social media scheduling, approvals, inbox and media library across 10+ platforms (64-bit phones) | 8020 |
| OpenMausBot | Autonomous AI assistant with a web interface reached over Homedroid's Tailscale (64-bit phones) | 8799 |
| Gentle Engram | Persistent Engram memory HTTP server with optional self-hosted Engram Cloud sync server, PostgreSQL and web dashboard in Settings (64-bit phones) | 7437, 18080 |
| Gentle Shell | Gentle Shell coding agent; automatically installs Gentle Engram and runs the SSH bridge and remote server (64-bit phones) | 2222, 47472 |
| T3 Code | Headless T3 Code server in a Debian container, reached over a private Tailscale address (with optional mobile push) or T3 Connect; brings Node.js, GitHub CLI and a browser for the agents (64-bit phones) | 3773 |
| Wi-Fi repeater | Wi-Fi Direct network with HTTP, SOCKS5 and PAC proxies | 8282, 8283, 8284 |
| Tailscale / Cloudflare Tunnel | Private / public remote access | Service-dependent |

Nothing you turn off needs to keep running. A foreground service supervises enabled processes,
restarts failures with backoff, and keeps logs. Start-on-boot is optional.

**Logs and storage wear.** Service and install logs are written to `files/logs/` in batches
(every few seconds, and when a service stops) rather than line by line. To spare the phone's
flash storage further, turn on **Settings → Keep logs in memory only** on the phone or in the
web dashboard. Then service and install output, the web (Caddy) access log, SSH session history,
shell command history and the MCP audit log stay in memory: the Logs views and diagnostics
report still work for the current run, but everything is lost when the server or app restarts,
the dashboard's request log shows nothing, and no new SSH sessions or shell commands are listed. Changing the setting restarts
only sshd (open SSH and terminal sessions drop); Caddy reloads without a restart. Logs written
by the apps you install, and Tailscale's own log buffer, are not covered.

## How much memory and CPU each module needs

Typical figures, so you can tell what fits on your phone. Memory is what a module keeps in RAM
while running; idle figures were measured on an emulator, the rest come from the projects' own
guidance. CPU is what to expect while the module is busy; almost everything is close to idle
the rest of the time. Modules you turn off use nothing. The dashboard shows the same figures on
each module card, and the phone app on each app.

Modules lists what is running first, then what is installed. The **All / Running / Installed**
filter, on the dashboard's Modules page and in the phone app's Apps tab, is remembered on that
device.

| Module | Memory | CPU | When it works hardest |
|---|---|---|---|
| SSH & SFTP | about 10 MB | low | A little more while copying files over SFTP. |
| Web hosting (Caddy) | 40–60 MB | low | Grows with traffic to your sites. |
| Cloudflare Tunnel | 30–60 MB | low | Grows with the traffic it carries. |
| Tailscale | 40–80 MB | medium | Encrypts traffic in software, so large transfers keep a core busy. |
| IPCam | 50–120 MB | medium | Only while streaming or recording. Uses more battery and warms the phone. |
| Local AI (llama.cpp) | model size + 0.3–1 GB | high | Every core while it answers, nothing in between. A 1.5B model needs about 1.5 GB in all, a 3B model about 2.5 GB. |
| Wake on LAN | under 1 MB | low | Runs only while sending a wake-up packet. |
| Battery guard | under 1 MB | low | Checks the battery once a minute and sends one request when the plug has to switch. |
| IR blaster | under 1 MB | low | Runs only while sending an infrared signal. |
| Wi-Fi repeater | 10–30 MB | medium | Grows with the traffic of the devices on its network. |
| Network tools | about 5 MB | low | Scans and speed tests run only when you start them. |
| Jellyfin | 200–450 MB | high | Light when your devices play files as they are. Converting video decodes it in software and can use every core. |
| Navidrome | 45–60 MB | low | Direct streaming uses little CPU. Scanning and transcoding use more. |
| Audiobookshelf | 115–125 MB | low | Direct playback uses little CPU. Scans and audio conversion can use more. |
| qBittorrent | 40–150 MB | medium | Grows with the number of active torrents. Checking a finished download is busy for a moment. |
| aria2 | 10–30 MB | low | Grows with the number of active torrents; no web page of its own to keep in memory. |
| Prowlarr | 150–200 MB | low | Busy for a few seconds during each search. |
| Cloudflare solver | 20–40 MB idle, 100–250 MB while checking | medium | Opens a page in this phone's WebView only while Prowlarr needs a Cloudflare check passed. |
| Radarr | 180–300 MB | low | Busier while importing downloads or rescanning a large library. |
| Sonarr | 200–300 MB | low | Busier while importing downloads or rescanning a large library. |
| Jellyseerr (Seerr) | 190–300 MB | low | Mostly idle; looks up movies and shows when you browse. |
| HolyArrs | 90–200 MB | low | Single Go app with SQLite; busier during searches, library scans or archive extraction. |
| Home Assistant | 300–500 MB | medium | Depends on your integrations; low for most homes. |
| Immich | 0.8–1.5 GB | high | Thumbnails and video conversion after uploads use every core, then it settles. Face and object recognition stay off. |
| AdGuard Home | 40–100 MB | low | Bigger blocklists use more memory. |
| Eclipse Mosquitto | 5–15 MB (estimate) | low | Depends on connected devices and queued messages. |
| MongoDB | 150–400 MB | low | About 150 MB idle with a 256 MB cache; documents and index builds use more until the cache fills. |
| PostgreSQL | 30–120 MB (estimate) | low | About 30 MB idle with 32 MB shared_buffers; grows with active connections and queries. |
| Mail (Stalwart) | 80–200 MB | low | Spam checks add a little for each message. |
| Syncthing | 40–150 MB | medium | Grows with the number of files it keeps in sync. Scanning and hashing new or changed files keeps a core busy for a while. |
| Vaultwarden | 30–90 MB | low | About 32 MB idle; rises briefly during Argon2 logins or vault sync. |
| filex | 70–200 MB | medium | About 70 MB idle. After large uploads, indexing for search and making thumbnails keep a core busy for a while. |
| Minecraft (Paper) | up to 1 GB heap + Java overhead | high | World generation raises CPU use. The Java heap is 1 GB by default; change it in the server settings. |
| n8n | 400–650 MB | medium | About 400 MB idle; rises while running workflows and code nodes. |
| Node-RED | 110–150 MB | low | About 115 MB idle; rises with busy flows and extra palette nodes. Nodes that need native builds cannot be installed from the palette. |
| Romm | 450–800 MB | medium | MariaDB and the Python processes stay resident; scraping a new library keeps a core busy for a while. |
| Fireshare | 200–400 MB | medium | About 200 MB idle; making thumbnails and transcoded previews after an upload keeps a core busy for a while. |
| OpenTubeX Sync | 20–40 MB | low | About 21 MB idle; a sync uses a little CPU for a moment. |
| YTPTube | 135–400 MB | medium | Mostly idle between downloads; downloading, merging and converting with ffmpeg keep a core busy while a video is processed. |
| opencode | 340–600 MB | medium | Mostly idle between requests; while the agent builds or indexes a project or runs commands, CPU and memory use rise. |
| BrightBean Studio | 220–450 MB | medium | PostgreSQL, Gunicorn and the background worker stay resident; processing uploaded media and scheduled posts uses more CPU briefly. |
| OpenMausBot | 120–260 MB | low | Node.js server and Obscura headless browser stay resident; CPU rises briefly while running tools or live browser view. |
| Gentle Engram | 15–110 MB | low | Static Go memory server (~15–40 MB); enabling optional Engram Cloud adds PostgreSQL and engram cloud serve (~70–110 MB total). |
| Gentle Shell | 65–200 MB | medium | Gentle Shell Server and SSH bridge stay light at idle; active coding agent sessions raise memory and CPU use. |
| T3 Code | from 410 MB | medium | About 410 MB idle, measured in an x86_64 container and not yet on a phone; running coding agents, the built-in browser (220–550 MB while pages are open) and the optional T3 Connect tunnel add more. |

Homedroid itself takes about 75 MB. As a rule of thumb, a phone with 3 GB of RAM runs the file
server, Jellyfin, qBittorrent and a few small services comfortably. Add the whole media
automation set and you want 4 GB; Immich or a local AI model want 6 GB or more. Android closes
background apps when memory runs low, so leave some headroom.

## The phone app and dashboard

<p>
  <img src="docs/screenshots/phone-main.png" width="210" alt="Homedroid Material 3 phone overview with server vitals">
  <img src="docs/screenshots/phone-apps.png" width="210" alt="Homedroid app library with install and update controls">
  <img src="docs/screenshots/phone-settings.png" width="210" alt="Homedroid settings in the OLED black theme">
</p>

The phone app follows your wallpaper colours on Android 12+, or uses light, dark and OLED
black themes. An idle Overview can become a dim, drifting clock. App lock protects the phone
interface with a PIN or biometrics.

**Languages.** The phone app starts in English. Its Overview, Settings, shared chrome and app-lock
screens are also available in German, Brazilian Portuguese, Arabic, Traditional Chinese (Taiwan),
Simplified Chinese, Spanish, Russian, Ukrainian and Korean. Choose **Settings → Language** to switch
languages or follow the phone. Arabic uses a right-to-left layout. English is the source catalogue
and fallback.
The web dashboard follows the browser language for its main pages in German, Brazilian Portuguese,
Arabic and Russian, as does Direct Share. The install progress bar also has Spanish and Traditional
Chinese. Simplified Chinese, Ukrainian and Korean are phone-app only, so the dashboard stays in
English for them. Parts of the dashboard, much of the app library, widget contents and in-app help
remain in English everywhere. The website has English, Brazilian Portuguese and Russian routes
(homepage, FAQ and community gallery); the [Traditional Chinese README](README.zh-TW.md) and
[German README](README.de.md) cover their translations.
Coverage and the translation rules are in [docs/i18n.md](docs/i18n.md).

The dashboard ships inside the APK, so it works on your LAN without internet access. Pick
sidebar, rail, top bar, split, focus or kiosk mode; choose a theme and arrange overview widgets.
Use Ctrl/Cmd+K to jump between pages.

Every menu also has its own address. Hold a menu item on a phone (or right-click it on a computer)
and choose **Copy direct link** to bookmark that page alone, such as `http://<phone-ip>:8800/ai` or
`http://<phone-ip>:8800/files`. A direct link opens just that menu, with **Open dashboard** to get
back to the whole dashboard, and asks for the dashboard password like the main address. MCP keeps
`/mcp` for AI clients, so it has no direct link.

### Viewer password

Set an optional second, read-only password in **Settings → Viewer password** on the dashboard, or
**Settings → Access → Viewer password** in the phone app. Anyone who logs in with it sees a
**View only** badge and can look at the Overview, Modules and Deployments pages, and nothing else:
the phone refuses every other request with 403 (no terminal, files, logs, AI, MCP, cluster or any
change), and leaves out generated logins, connection details, keys and tokens. It needs 12-128
characters, must differ from the dashboard password, is stored only as a salted hash, shares the
dashboard password's attempt limits, and setting or removing it signs viewers out. Scripts cannot
use it as a bearer token.

### API tokens

Scripts and other programs should use **API tokens**, made under **Settings → API tokens**: send one as
`Authorization: Bearer hdt_…`. Each has a name, an expiry (30, 90 or 365 days, or never) and a scope:
**read** gets exactly what a viewer login gets, with the same redactions; **admin** can do what the
dashboard can, except manage tokens. The token is shown once and only its SHA-256 hash is kept; each can
be revoked on its own, and its last use is shown. Only a browser logged in on this phone manages tokens.
The dashboard password as a Bearer token still works, so existing scripts keep running, but it is
**deprecated** and will be removed in a later version; answers to it carry a `Deprecation` header and
Settings says when it was last used.

### Direct Share

Open **Files & Data → Direct Share** or go straight to `http://<phone-ip>:8800/share/` on each
device. The page lists other browsers that have it open on the same LAN. Choose a device, choose
up to 32 files, and let the recipient accept the batch once. The LAN device list needs no
dashboard password.

The phone exchanges connection setup messages. WebRTC sends file data directly between the
browsers on an encrypted, reliable channel. On a plain HTTP address, the browser cannot verify
the sharing page or the other device’s identity. Use HTTP on a network you trust. You can also
open the page over a trusted HTTPS reverse proxy or the dashboard's private Tailscale HTTPS
address. For large transfers on iPhone or iPad, open that HTTPS address in Safari on both devices
and keep the pages open. Safari receives to temporary browser storage, then offers a download
for each file. Save your files before clearing the downloads. Safari's storage quota and the
space available on the device determine the maximum size. Browsers without disk storage can
receive up to 128 MiB per transfer.

<p>
  <img src="docs/screenshots/dashboard-overview-light.png" width="440" alt="Homedroid web dashboard with top bar layout and light theme">
  <img src="docs/screenshots/dashboard-customize.png" width="440" alt="Dashboard customization panel for themes, fonts and layouts">
</p>

The dashboard has pages for Domains, Databases, MCP, Mail and Desktop & MacroPads:

<p>
  <img src="docs/screenshots/dashboard-domains-dark.png" width="440" alt="Homedroid Domains page for custom domains with verification">
  <img src="docs/screenshots/dashboard-desktop-dark.png" width="440" alt="Homedroid Desktop and MacroPads page with the deck editor">
</p>

[Watch the current short phone and dashboard recordings](https://homedroid.seltiv.com/#tour).
The [older 0.9.4 walkthrough](https://github.com/sudiptacmd/homedroid/releases/download/v0.9.4-beta/homedroid-walkthrough.mp4)
still demonstrates media, storage, AI and clusters, but its interface predates this release.

## Dock mode

<img src="docs/screenshots/phone-dock.png" width="900" alt="Homedroid Dock mode: Android standby clock with server, battery, CPU and memory tiles">

The server phone can be a clock while it charges. Pick one of five faces and add tiles for
server status, battery, CPU, memory, storage, network, uptime, Tailscale or the next alarm.
Use the red night mode at the bedside, open it when charging, or set it as Android’s screen saver.

OLED care includes pixel shifts, clock/tile swaps, dimming and screen-off hours. It reduces
static exposure; it is not a guarantee against burn-in. The redesigned status widget has four
sizes, and a separate clock widget opens Dock mode.

**Storage tiles.** Add as many storage tiles as you like in Dock settings, each showing the free space of a detected drive
(internal storage, an SD card, a USB drive or a root-mounted disk) or of a folder whose path you type. They count toward the
same tile limit as the other tiles.
[Dock mode and battery care](https://homedroid.seltiv.com/dock/).

## MacroPads: custom buttons for your computer

<img src="docs/screenshots/phone-macropads.png" width="240" alt="MacroPads Android stream deck alternative with custom media keys and shortcuts">

Open **Tools → MacroPads**. Long-press a button to set a hotkey, media key, text, app, URL,
mouse action or command. Make profiles and pages, change icons and colours, or chain desktop
actions into sequences. Grids range from 2×2 to 6×8. Import/export JSON backs up your deck. Restyle the deck with a
background colour, gradient or photo, your own font, key corners and glow, and 88 icons or your own images.

Tap the computer icon to pair Homedroid Desktop with a six-digit code. Codes last five minutes;
you can pair up to eight computers. The companion stays connected and acknowledges each action.
**Commands are refused until Allow commands is enabled on the computer.** Keys, text and mouse
always work and can do anything a person at the keyboard can, so pair only your own phone. Phone-side HTTP
buttons can call Home Assistant webhooks; the example is disabled until configured.

A toggle button’s colour is local feedback, not the computer’s measured mute/playback state.
The starter shortcuts may need changing for your OS and apps.
[MacroPads editing, pairing and action guide](docs/guides/macropads.md).

## Homedroid Desktop

Use the old Android phone as a wireless webcam and run MacroPads actions from the same companion.
The computer connects to the phone’s port 8800. Pair on a trusted LAN or use Tailscale; plain
HTTP does not encrypt tokens or video.

```sh
homedroid-desktop pair 192.168.1.20 123456
homedroid-desktop webcam --camera back --size 1280x720 --fps 30
homedroid-desktop run       # MacroPads without webcam
homedroid-desktop status
```

- **Linux:** v4l2loopback exposes the webcam to desktop apps. Without the module, preview and
  the network stream still work. MacroPads uses XTEST on X11 or uinput on Wayland; uinput needs
  device permissions.
- **Windows 11:** virtual camera (beta). Keep the DLL beside the executable and run
  `homedroid-desktop.exe install-camera` once as administrator. "Homedroid Camera" then appears
  to Windows apps, offering NV12, YUY2 and RGB32 at 1280x720 and 30 fps. Tested on Windows 11
  through WinRT, Media Foundation and DirectShow; not yet tried in Teams or Zoom themselves.
- **macOS and Windows 10:** add `http://127.0.0.1:8891/stream` to OBS and start OBS Virtual Camera.
  No signed macOS camera extension is shipped. macOS input needs Accessibility permission and
  remains experimental and untested on hardware.

Enable Desktop webcam access on the phone first. There is one stream per phone; stop IPCam
before starting the webcam because they reserve the camera exclusively. The camera picks a
nearby supported resolution and frame rate.
The Camera panel sets zoom, torch, focus (tap the preview to focus), exposure, white balance, rotation
and mirroring, shows only what your phone supports, and saves presets.
[Download table](#homedroid-desktop-downloads) · [Full Desktop instructions](desktop/README.md).

## USB drives and SD cards as a NAS

Connect a USB OTG drive or insert a microSD card. **Files** shows it beside the phone’s storage:
upload folders, stream media, preview pictures/PDFs and download folders as ZIP. SFTP exposes
accessible volumes under `/storage/<volume-id>` for sshfs, rclone, WinSCP or Cyberduck.

Choose a storage location per app. Media can go on removable storage; settings and databases
stay internal because removable drives are often FAT32 or exFAT. On Android 11+, granting
All files access allows a visible `Homedroid/<name>` folder. On Android 10, app-owned folders
on removable storage are deleted when Homedroid is uninstalled. The picker explains the limit.
FAT32 cannot hold files over 4 GB. If a drive disappears, apps wait for it instead of writing
somewhere unexpected.

Install **Syncthing** from Modules to sync folders directly between the phone and your computers
or other phones over encrypted peer-to-peer connections, with no cloud account. Open its web UI
on port 8384 (behind the dashboard login, see Security) with the generated login shown on the Syncthing card and pair devices via
**Actions → Show ID**. New folders default to **Synced folders** (which can be moved to an SD
card or USB drive, with permissions ignored for FAT32/exFAT); sync traffic uses port 22000 and
local discovery uses UDP 21027.

Install **filex** from Modules to share files from the phone with other people: links with a
PIN, an expiry and a download limit, file requests for people without an account, and accounts
of their own with per-folder access. Open its web UI on port 5212 with the initial login under
**Connection details** on the dashboard's filex card and change that password after the first sign-in. Share links are built on filex's
public address: set the phone's Wi-Fi address or your tunnel's in filex under **Admin →
Settings → General → Public address**. Until it is set, a link you copy uses the address you
opened filex at, and links filex sends by email point at `localhost`. The same files mount
over WebDAV at `/dav/Files/` (rclone, Cyberduck, or a computer's file manager). Its **Files**
folder can be moved to an SD card or USB drive. WebDAV sends the password with every request,
so use it on a trusted network or through an encrypted tunnel.
## Minecraft Java Edition

Install **Minecraft (Paper)** on a 64-bit phone for a Java Edition server. Pick any Paper
release (`1.17.1` or newer; Homedroid installs Java 17, 21 or 25 automatically), accept
[Minecraft’s EULA](https://aka.ms/MinecraftEULA) from the module card (or set `eula=true` in the
**Minecraft** folder under Files), and join the phone's address on TCP port 25565 from a matching
Java Edition client. Worlds and `server.properties` stay intact across version changes. Memory,
player limit, online authentication and server name are settings on the module card; the default
Java heap is 1 GB. The default settings stay simple, and a collapsible **Advanced** dropdown at
the bottom of the settings dialog holds performance presets (**Low-RAM** or **Balanced**) with a
live load meter, view and simulation distance, the Nether, network compression, garbage collector
and entity density, an optional texture pack with one-tap removal, and uploading, toggling or
deleting Paper `.jar` plugins. Paper runs Bukkit, Spigot and Paper `.jar` plugins and world
datapacks; Forge and Fabric mods need a modded client and are not supported.

## Workflow automation (n8n)

Install **n8n** on a 64-bit phone to build visual workflows connecting webhooks, APIs and schedules.
Homedroid seeds the owner account before opening port 5678: get the initial login (`admin@homedroid.local`
and the generated password) from **Connection details** on the n8n card (or **Manage** in the phone
app) and change it under **Settings → Personal** after signing in. Use n8n on a trusted network,
or expose it over HTTPS via **Domains** or a tunnel for public webhooks and OAuth callbacks.

## Flow-based automation (Node-RED)

Install **Node-RED** on a 64-bit phone to wire MQTT, HTTP, webhooks, schedules and devices together
in a browser flow editor on port 1880. The editor can run code on the phone, so Homedroid sets up an
`admin` login before the port opens: the generated password is under **Connection details** on the
Node-RED card (or **Manage** in the phone app). Flows, credentials and palette nodes live in the
module's data and survive restarts and updates; `settings.js` is written once and never overwritten,
so edit it to change the login (`node-red admin hash-pw`). To use **Eclipse Mosquitto**, add an MQTT
broker at `127.0.0.1:18830` with the user and password from the Mosquitto card. The image has no
compiler, so palette nodes that need native builds (for example `serialport`) cannot be installed.

## Retro games (Romm) and video clips (Fireshare)

Install **Romm** on a 64-bit phone to keep a ROM library with box art and metadata. It runs
MariaDB and a cache next to the app, so leave about 2 GB free and expect the memory figure above.
Put your games in the card's **Game library** folder (the module's `/romm/library`), one folder
per platform, then start a scan from Romm. The first visit creates the administrator account:
there is no default password, and port 8095 only answers on your network. Artwork and metadata
providers (ScreenScraper, RetroAchievements, SteamGridDB, IGDB) are optional. Romm reads their
keys from its start-up settings, and Homedroid has no place to enter them yet, so they stay off for now.

Install **Fireshare** on a 64-bit phone to share game clips and videos as a gallery with public
links. Put the files in the card's **Video library** folder (the module's `/videos`); Homedroid
rescans it every 15 minutes and makes thumbnails, so a long library keeps the phone busy for a
while. Sign in as `admin` with the generated password from **Connection details** on the
Fireshare card (or **Manage** in the phone app) and change it after the first sign-in. Shared
links use the address you open Fireshare at, so reach it through **Domains** or a tunnel when
people outside your network need the links. Transcoding stays off: files are served as they are.

## OpenTubeX sync server

Install **OpenTubeX Sync** to keep [OpenTubeX](https://github.com/OpenTubeX/OpenTubeX)
subscriptions, playlists, watch history and settings in step across your devices on your own
phone. In OpenTubeX, open **Settings → Accounts & sync**, turn on sync, set the server to the
phone's address on port 8180 (for example `http://192.168.1.20:8180`) and register. OpenTubeX
encrypts synced data with your privacy passphrase before it leaves the device, so the phone only
stores encrypted collections. Anyone who reaches port 8180 can register an account: keep it on
your network, or reach it over HTTPS through **Domains** or a tunnel, which pairing a device with
a QR code also needs. The server contacts two outside services: to reject breached passwords, it
sends the first five characters of a new password's SHA-1 hash to Have I Been Pwned, and it checks
the channel and video details that clients submit against YouTube. The account database stays in the module's data
folder. When an update brings database changes, the server first copies the database to
`db.sqlite.pre-migration-<version>` next to it.

## YouTube and other video downloads (YTPTube)

Install **YTPTube** on a 64-bit phone for a web interface to [yt-dlp](https://github.com/yt-dlp/yt-dlp):
paste links, pick a preset, schedule channel or playlist tasks and watch or download the results.
Open it at the phone's address on port 8480 (for example `http://192.168.1.20:8480`). The first
person to open it creates the administrator account, so do that right after installing; the card
says so until you dismiss the notice. Downloads go to the **Downloads** folder, which you can move to
a USB drive or SD card under Storage; settings and the history database stay in the module's data
folder. YTPTube runs the yt-dlp that ships in its pinned image and never fetches a newer one when
it starts, so starting works offline and runs only code the catalog has pinned. Sites change often,
so yt-dlp fixes arrive when Homedroid pins a newer YTPTube image: press **Update** on the card when
it shows one. Homedroid pins the image by digest and checks it offline, so **Up to date** means the
image matches the catalog, not that yt-dlp is the newest release. Two upstream features are off to keep it light: the bundled YouTube token helper and the
console. YouTube downloads that need that helper can fail, which is yt-dlp's choice, not a Homedroid
setting. The administrator can pass any yt-dlp option, including ones that run commands, so use a
strong password and keep the module on your network or reach it over HTTPS through **Domains** or a
tunnel. YTPTube contacts only the sites you download from; it does not check for updates itself.

YTPTube's file-browser actions (rename, delete) are off, as upstream ships them; to allow them add `YTP_BROWSER_CONTROL_ENABLED=true` to `appdata/ytptube/config/.env` in the module's data folder and restart the module. Anyone who can open YTPTube can then change files in its download folder.

## AI coding agent (opencode)

Install **opencode** on a 64-bit phone for the [opencode](https://github.com/anomalyco/opencode) coding
agent with its web interface. **It edits files and runs commands on the phone and sends your code
to the AI provider you configure**, so treat access to it like a shell on the phone.

Homedroid has no login proxy in front of module pages, so opencode's own password is the lock:
its server refuses every request without it. Homedroid generates a long random password on install
(sign in as `opencode`; it is under Connection details, which needs your dashboard login) and keeps
it out of the module settings and logs. The server also listens on `127.0.0.1` only and the card
has no Open button, so nothing on your LAN can reach it directly. Loopback alone is not a boundary:
Tailscale, tunnels and other apps on the phone reach `127.0.0.1` too, which is why the password
matters. Reach it over the Tailscale card's **App HTTPS addresses** set to **Tailnet** for opencode,
or through a private domain, and never set it to **Public** (Funnel).

The web interface asks for a provider and key on first use; keys stay in the module's data folder.
Homedroid turns off opencode's free hosted models (so nothing is sent anywhere until you add a
provider), session sharing, self-updates and timed automations. opencode still fetches its model
list from models.dev and talks to the provider you choose. Its working folder is **Projects**
(`/srv/opencode`), which you can move to other storage; that is where it starts, not a sandbox,
because it runs as the module's root user inside Alpine and can reach anything Alpine can. The
module pins one opencode release (checked against its SHA-256) and **Update** installs the release
the catalog pins.

## A browser for your agents (T3 Code)

Agents in **T3 Code** can open, use and check web pages in T3 Code's own browser, and you can watch it or take
over from T3 Code. Homedroid adds the packages it needs (about 4 MB to download) when the module starts. T3 Code
downloads the browser itself the first time it opens one (about 280 MB of storage). It takes 220–550 MB of memory
while a page is open.

**This browser runs without Chrome's sandbox**, which can't start inside an Android app. A malicious page that
breaks out of the browser reaches everything the module can, your agents' logins included, and on a phone where
Homedroid has root, possibly the whole phone. Use it for your own apps and for sites you trust.

An optional **Agent tools** switch in T3 Code's settings (off by default) installs common Debian CLI, Python and
build tools (`ripgrep`, `fd-find`, `jq`, `tmux`, `btop`, `build-essential`, `python3-venv`/`pip`, `sqlite3`, `git-lfs`
and others; about 52 MB to download and 200 MB on disk) and adds a phone-tailored environment guide for Claude Code
(`/etc/claude-code/CLAUDE.md`), Codex (`/etc/codex/managed_config.toml`) and Antigravity (via a managed
`homedroid-agent-tools` plugin) without touching your own rule files in `/root`.

## Social media studio (BrightBean Studio)

Install **BrightBean Studio** on a 64-bit phone to schedule posts, manage approvals, and organize
your media across 10+ social platforms. The first install takes a while (about 450 MB, including
building the web assets). It runs PostgreSQL, Gunicorn and a background worker
inside the module (PostgreSQL listens on 127.0.0.1 only and every connection needs a password;
its unix socket sits in a private directory), keeping uploaded assets in the card's **Media library** folder (the module's
`/var/lib/brightbean-studio/media`). Sign in as `admin@homedroid.local` with the generated
password under **Connection details** (or **Manage** in the phone app) and change it after first
sign-in. Open sign-up starts off (`SIGNUP_MODE=invite`); edit `/var/lib/brightbean-studio/config/env`
to set your public `APP_URL`, SMTP, or platform OAuth credentials when exposing it behind
**Domains** or a tunnel for OAuth callbacks and webhooks.

## Jellyfin, Immich and home automation

Jellyfin and qBittorrent share the Media folder. Completed downloads appear in Jellyfin’s
Downloads library. Add **Prowlarr, Radarr, Sonarr and Jellyseerr** and the phone runs the whole
*arr stack: request a movie or show, and it is found, downloaded, renamed and filed in a Movies
or Shows library in Jellyfin. Homedroid connects the apps to each other and to qBittorrent and
Jellyfin for you. qBittorrent's Web UI login (user `admin`) is on its module card; the apps use it
for you. See the [media automation guide](docs/guides/media-automation.md). Indexers
that sit behind a Cloudflare check are covered [below](#indexers-behind-a-cloudflare-check).

**HolyArrs** is an all-in-one alternative to Radarr, Sonarr, Prowlarr and Seerr. Open port
**6262** from its module card on a trusted network and make the owner account at once: the first
visitor becomes the owner. It shares the Media folder with Jellyfin and qBittorrent/aria2. Do not
let it and Radarr or Sonarr manage the same folders, or they can rename, replace or re-download each
other's files; use separate folders, HolyArrs' hands-off mode, or import and then turn the old apps
off. Homedroid updates the program, so HolyArrs' own updater and update check are off. HolyArrs
contacts `api.holyarrs.com` as soon as it starts and registers the install there, to look up titles
and artwork; that server counts installs by country. You can turn off **Count this install** in
HolyArrs under **Settings > General**, but only after that first contact. To save settings through a
domain or host name, first add it under **Settings > Sign-in > Allowed host names**.

For music, install **Navidrome** on a trusted network. Open port **4533** from its module
card and create the administrator account immediately. The first visitor can claim it.
In **Files → Music library (Navidrome)**, upload your music. Navidrome scans this folder
as `/music`. You can move the library to another volume while the database, accounts and
cache stay in private app storage. Use the same server address in a Subsonic client.
Alpine installs FFmpeg for transcoding. External metadata services and usage reporting
are disabled by default. The memory estimate comes from a small x86-64 Alpine test library.

For audiobooks and podcasts, install **Audiobookshelf** from Modules on a 64-bit device. Port
**13378** stays closed—and custom domains stay gated—until you create the initial administrator
account using **Set up login** on the Audiobookshelf card in the Homedroid dashboard or phone app,
after which Audiobookshelf opens on port **13378** on your network. In the Homedroid dashboard,
open **Files → Audiobook library** and upload your books to `Audiobooks`, with one folder per
book. In Audiobookshelf, create an audiobook library pointing at `/media/Audiobooks` and a podcast
library pointing at `/media/Podcasts` if you need one. Add or import podcast feeds from the
Audiobookshelf dashboard. Account settings, listening progress and metadata stay with the module
across restarts and updates. See the
[Audiobookshelf documentation](https://www.audiobookshelf.org/docs/) for library setup and mobile clients.

**Hardware transcoding is encode-side:** H.264 and HEVC use the phone’s
MediaCodec encoder where supported. Decoding, scaling, subtitle burn-in and HDR tone mapping
still use software. Check your phone with your actual videos before promising it movie night.

Immich backs up photos and videos, with machine learning (faces and smart search) disabled.
Home Assistant supports network and cloud integrations; the Linux app cannot access USB
Zigbee/Z-Wave radios or Bluetooth. Homedroid installs **Home Assistant Core** (a Python
environment inside Alpine) on 64-bit phones only: 32-bit ARM has no prebuilt Python wheels for
it, so every dependency would compile on the phone. Home Assistant OS, Supervised and Container
need a VM, Docker or a Supervisor, which an unrooted Android app cannot run, so add-ons are not available. Home Assistant
shows an "unsupported installation method" repair notice for Core; it does not stop it from
running, and the module's **Update** button keeps it current. IPCam offers live view, captures and motion-triggered clips.
Camera/microphone access must be enabled from the phone, including again after a reboot.

**Finish first-visit setup right away.** Jellyfin, Immich, Home Assistant, Romm and Seerr let
whoever opens them first create the administrator account. Their module cards show a notice until
you dismiss it: install, open the app and create your account before anyone else on your network
can. Immich and Romm keep their job queues (Valkey) behind a generated password, and Immich's
database requires that password on loopback too, because other apps on the phone and tailnet
traffic reach `127.0.0.1`. **Vaultwarden** starts with open sign-up off: create your first
account by inviting your own email in `/admin` (see the [guide](docs/guides/vaultwarden.md)).
AdGuard Home's new configs rate-limit each client address to 100 queries per second.

Install **Eclipse Mosquitto** from Modules for smart home messaging. Open **Connection details**
on its card or **Manage** in the phone app to get the username and generated password. In Home
Assistant's MQTT integration or another MQTT client, use the phone's LAN or Tailscale address and
port `18830`. The broker requires authentication and keeps retained messages across restarts.
The default MQTT listener uses plain TCP, so use it on your trusted LAN or encrypted tailnet.

### Indexers behind a Cloudflare check

Some indexers show a Cloudflare "checking your browser" page. Turn on **Cloudflare solver** in Modules:
it passes the check with the phone's own WebView and is connected to Prowlarr for you as a FlareSolverr
proxy.

- Homedroid gives every Prowlarr indexer the `flaresolverr` tag, once, because Prowlarr only uses the
  proxy for tagged indexers, and then only when a site actually shows a check.
- An indexer you add later is tagged within about 15 seconds. One whose tag you remove stays as it is.

> [!IMPORTANT]
> **Adding a new indexer that sits behind a Cloudflare check?** Prowlarr tests it before Homedroid can
> tag it, so the first **Save** is refused with "blocked by CloudFlare Protection". Either:
> 1. press **Save** a second time without changing anything (it then saves), wait about 15 seconds and
>    press **Test**; or
> 2. type `flaresolverr` into the form's **Tags** field before the first Save, and the first test passes.

Checks that need a click, and sites that block outright, still fail. More in the
[media automation guide](docs/guides/media-automation.md#cloudflare-solver-indexers-behind-a-cloudflare-check).

## Hosting and deploying from GitHub

<img src="docs/screenshots/dashboard-deploys-dark.png" width="900" alt="Homedroid deployments dashboard with a build pipeline and its recent runs">

Give Homedroid a repository URL, branch and port. Set build/start commands and environment
variables as needed; apps receive `$PORT`. A failed build keeps the previous version running.
Auto-deploy checks the branch every five minutes. The runtime backend supports Node.js,
Python, Go, PHP, Bun, Deno and static sites.

The dashboard also has pages for verified domains and path routes, DuckDNS/Cloudflare dynamic
DNS, firewall rules and request logs. Deploy from ZIP/tar archives or CI with per-deployment tokens. Hooks
work with GitHub Actions, GitLab and CircleCI; GitHub push webhooks use signature verification.
A `.homedroid/pipeline.json` lists steps after the build and before startup. A failed step
stops the deploy. Rolling deployment and load balancing target paired cluster phones. Each
deployment has a Pipelines tab with run history and per-step timings.

[Deploy hooks, archive uploads and pipeline examples](docs/guides/deploy-hooks.md).
Load balancing has emulator verification, not verification across two physical phones.

## Local AI, MCP and databases

**Local AI:** install llama.cpp and a GGUF model on a 64-bit phone with Android 10 or newer. Benchmark CPU and GPU to
pick the faster; GPU support depends on drivers. Chat locally or expose the keyed,
OpenAI-compatible API at `http://<phone-ip>:8090/v1`. Optional cloud providers and scheduled
routines can summarize feeds, email and server health. Local inference stays on the phone;
cloud requests go to the provider you choose.

**MCP:** assistants such as Claude, Cursor and VS Code can read status, logs, deployments and
files. A separate token protects `/mcp`; it is off by default. Write tools require Allow write.
The dashboard-agent backend uses the same tools and holds changes for approval.
The dashboard's **MCP** page has the switches, server addresses, token and an audit log. The
[MCP guide](docs/guides/mcp.md) includes client configurations.

**Morning Briefing options:** a routine's form has a **Briefing options** section: articles per feed (1 to 50), characters per
article (200 to 20000), an optional processing timeout (30 to 1800 seconds), a switch to skip the intermediate summaries (faster, but a
long feed is cut to fit the model), and editable prompts for the final step and for the intermediate summaries. Leave a prompt empty
to use the built-in one. How much the model reads follows its context size; routines saved without options behave as before.

**Databases:** the **Databases** page lists the SQLite files your apps keep, draws the schema
with its foreign keys, shows rows and has a SQL console. Reads are the default; writes need
explicit confirmation and are refused while the owning app is running. A JSON document store
sits next to it under **Documents**.

**MongoDB:** install **MongoDB** from Modules on a 64-bit phone for a real MongoDB server that
other machines can use, at `mongodb://root:<password>@<phone-ip>:27017/?authSource=admin`. The
password is under **Connection details** and authentication is always on; the module serves on
port 27017 on your network, so use a client on a trusted network or over Tailscale. It is pinned
to 7.0 because 8.0 cannot start on phones whose apps get a 39-bit address space. Its data lives in
the module's own folder (about 300 MB before your own data, mostly WiredTiger preallocation), is
wiped by **Clear data** and is included in module backups; the Databases page only browses SQLite,
so use `mongosh`, MongoDB Compass or your app's driver. The server's own metrics collector (FTDC)
is off: it recorded about 18 KB every second, roughly 1.5 GB of flash writes a day on a phone that
only has to answer queries, and nothing an app can query depends on it.

<p>
  <img src="docs/screenshots/dashboard-databases-dark.png" width="440" alt="Homedroid Databases page with a SQLite schema diagram of tables and foreign keys">
  <img src="docs/screenshots/dashboard-mcp-dark.png" width="440" alt="Homedroid MCP page with server addresses, token and write-access switch for AI assistants">
</p>

## Your own mail server

<img src="docs/screenshots/dashboard-mail-dark.png" width="900" alt="Homedroid Mail page for a Stalwart mail server on an old Android phone, with DNS records to copy">

Install **Mail server (Stalwart)** from Modules, then open **Mail** in the dashboard. A wizard
asks for your domain, hostname and how mail reaches the phone. After that you get the DNS
records (MX, SPF, DKIM, DMARC) with copy buttons, health checks, mailboxes and the IMAP/SMTP
settings for your phone and computer mail apps. Phones with 2 GB of RAM or less may struggle; Stalwart wants
more memory than most apps here.

Running mail at home often does not work, and the phone cannot change why. Most home
providers block port 25. Many have no public address at all (CGNAT), and Gmail and Outlook
want reverse DNS that only your provider can set. The wizard offers three routes: direct,
send through a relay such as Mailgun or Amazon SES, or receive through a small VPS. A relay is
the dependable choice for sending. The checks run from the phone, so send a real message from
another provider to confirm.
[Mail server guide](docs/guides/mail.md).

## Wi-Fi repeater

The phone can share its connection through its own Wi-Fi network, without root. It creates a
Wi-Fi Direct group and runs an HTTP/HTTPS proxy on port 8282, a SOCKS5 proxy on 8284 and a PAC
file on 8283. Join the network by scanning the QR code, then point the device's proxy setting
at the phone, normally `192.168.49.1`.

This is a proxy, not a hotspot. Browsers and most apps built on the system networking work.
Games, calls, VPN clients and anything that ignores the proxy setting will not. Speed is a
fraction of your line speed because one radio serves both connections. Turn it on under
**Settings → Services & connections → Wi-Fi repeater** or from **Modules** in the dashboard.
[Wi-Fi repeater guide](docs/guides/wifi-repeater.md).

## Your own container images

**Modules → Add container** runs a Linux image from Docker Hub, ghcr.io or a private registry. You can paste a `docker run` command or a Compose service; settings Homedroid cannot apply are listed as warnings.

> [!WARNING]
> Homedroid has no Docker. An image runs with `proot` inside Homedroid's own Android account and is **not isolated**: it can read and change Homedroid's files, including other modules' data and saved passwords, read shared storage and the SD card if Homedroid can, and use root if you granted root to Homedroid. Only run images you trust.
>
> A page that lists the phone's network interfaces can hang now and then, because Android restricts that call. The front page
> of the `traefik/whoami` test image does this; ordinary web servers are not affected.

- Ports must be 1024 or higher and free. Images that need root privileges, Linux capabilities or their own network may not work.
- A tag such as `:latest` can change. Homedroid compares the registry's digest and offers **Update** (and **Update all**) when it does. Automatic module updates skip your own images, so new code only arrives when you ask for it. Pin `@sha256:…` to never change.
- Registries must use HTTPS. A saved registry password is encrypted on the phone and cleared when the image moves to another registry.
- Your container definitions are not part of module backups, and these containers cannot be moved between clustered phones.

## Module backups and restore

Homedroid can back up chosen modules on a schedule, without root. Open **Backups** in the dashboard (or **Settings → Module
backups** on the phone), choose a folder or a USB drive, pick the modules, a daily or weekly time and how many backups to keep
per module (1 to 50), and switch scheduled backups on. **Back up now** runs one immediately. Each module is archived in the same
format as **Move**, to `Homedroid backups/<module>/<module>-<time>.hdmove` on the drive. The module is stopped only while its own
archive is written; Homedroid checks for free space first, shows the result for each module, and when it trims old backups it
deletes only its own files in that folder.

To restore, open a module's backups on the same page, press **Restore** and type the module's name to confirm. Homedroid checks that
the file is one of that module's backups and that the phone's CPU can run it, installs the module first if it is missing, keeps the
current state as a `.pre-restore.hdmove` file next to the backups (never trimmed), then replaces the module's settings, database and
library. Backups are plain files on your drive, not encrypted: keep the drive private. A backup on the phone's own drive is not a copy kept on another device.

When Gentle Engram Cloud reuses the **PostgreSQL** module instead of running its own database, its `engram_cloud`
database belongs to that module: it is backed up and restored with **PostgreSQL**'s data folder, not inside Gentle
Engram's own archive. Back up both, or move them together.

## Module start order

Some modules need another one to be ready. A module can be set to start after others: it waits, on its first start, until each of
them accepts connections, so a service that connects on launch no longer fails and restarts. The catalog already does this where it
matters (Home Assistant starts after Mosquitto). To add your own, open a module's card in **Modules** and use **Start order**; the
card then shows "Starts after: ...". Homedroid refuses unknown modules and loops. The order is only a wait at start: restarting or
updating the module you depend on does not restart the one that waits.

## Automatic updates

Both are off by default, under **Settings → App updates** (dashboard or phone).

- **Install app updates without asking** (Android 12+) lets Homedroid install its own update without Android's confirmation
  screen, and **Check for app updates daily** then installs a new version by itself. Android applies this only when Homedroid
  installed the version being replaced and the update is signed with the same key; otherwise it still asks, and the dashboard
  says "Confirm the update on the phone". Homedroid never installs a downgrade, a differently signed APK, or a release without a
  matching `SHA256SUMS`. Leave both off to approve every update yourself.
- **Update modules automatically** runs the normal update check once a day inside a window you choose (a start time, 1 to 6 hours,
  and the days). If installed modules are outdated, it runs **Update all**. It waits while another job runs or the server is
  stopped, and it skips Alpine package updates that still need your confirmation.

## Port forwarding

The phone can relay a port to a device on your home network, without root or a module: for example
`phone:12345` to `192.168.2.2:224`, reachable from outside through Tailscale or a Cloudflare Tunnel.
Open **Port forwarding** in the dashboard's Network group (or **Settings → Services & connections →
Port forwarding**) and add up to 32 rules, each with a listen port, a destination address and port,
a protocol (TCP, UDP or both), an on/off switch and where to listen. Only changed rules restart, and
each card shows whether it is listening (or why it could not, such as a port already in use) and its
active connections.

- **Listen port:** 1024 to 65535, not one used by Homedroid or a module, and not used twice for the
  same protocol.
- **Destination:** a private address only: `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`,
  `169.254.0.0/16`, Tailscale's `100.64.0.0/10` or IPv6 `fc00::/7` and `fe80::/10`. A hostname is
  looked up at each connection and must resolve to one of those. Loopback and this phone's own
  addresses are refused, so a rule can never expose a service that only listens on the phone.
- **Listen on:** *All networks* (the default); *This phone only* (127.0.0.1), which is what Tailscale
  in Homedroid, a Cloudflare Tunnel or Caddy on the phone reach, while other devices on your Wi-Fi do
  not; or *Tailscale address*, which needs a Tailscale that runs as a VPN on the phone (an interface named
  `tailscale0` or `tun*` with a 100.64.0.0/10 address); Homedroid's own Tailscale is userspace and has
  none, so use *This phone only* there.
- **Firewall:** visitors are judged by the Firewall rules that apply to **Web sites** or **Everything**
  (dashboard-only rules don't apply). Rules that listen on *This phone only* skip that check.
- **Limits:** 64 connections per rule and 256 in total, idle connections close after 5 minutes, and
  UDP clients expire after 1 minute. Only the signed-in admin can see or change the rules; the
  read-only viewer login and other phones in a cluster cannot change them.

## Network services and phone clusters

**AdGuard Home** answers on **1053** because unrooted Android apps cannot bind port 53.
Homedroid’s Tailscale forwards tailnet DNS port 53 to it. Set the phone as a custom nameserver
and enable Override DNS servers in Tailscale, or use a router that supports an upstream DNS
port. AdGuard’s UI is on 3000, behind the dashboard login.

**Battery guard** is for a phone that never leaves its charger, which is what wears out and
swells batteries. Android can't stop charging without root, so plug the charger into a smart
plug and give Homedroid the two web addresses that switch it (Shelly, Tasmota, a Home Assistant
webhook). While the server runs, the phone asks the plug to switch off at the upper level
(80% by default) and on again at the lower one (30%). Only those two addresses are contacted,
and redirects are not followed. The addresses can hold a token, so they stay on the phone: the
dashboard shows only the host, and to change one you type it again. A request the plug doesn't
answer is repeated every two minutes for as long as it takes. A plug that can't be reached
while it is off still lets the battery run down, so prefer one on your own network. No smart plug?
On a rooted phone, Battery guard's **Root** control stops and resumes charging directly (see the
[root guide](docs/guides/root.md)). Without root, the community app
[SmartPlug](https://github.com/fattymango/smartplug) (MIT, not part of Homedroid) keeps the battery between two
levels by switching the USB-C port's power role, and it can act as Battery guard's plug. The page
follows the browser language (English, Brazilian Portuguese, Arabic, Russian).

**Wake on LAN** sends magic packets to saved computers from wherever you can reach the
dashboard. **Network tools** run on the phone: discovery, ping, traceroute, DNS, nmap, HTTP
checks, whois and iperf3/internet speed tests. Packet capture needs root and is not included.

**IR blaster** lets a phone with an infrared emitter (many Xiaomi and some other Android phones) send
IR codes to TVs, air conditioners and similar gear, for example from a Home Assistant automation. It is off by
default and appears as available only when the phone reports an emitter; otherwise its card says the phone has
no IR emitter. It uses only Android's `ConsumerIrManager` (the normal `TRANSMIT_IR` permission): no root, and no network
calls of its own. The dashboard's **IR blaster** page shows the emitter's carrier frequencies, sends a test code and
shows a Home Assistant snippet. From scripts and Home Assistant, `POST /api/ir/transmit` with
`Authorization: Bearer <API token>` (an admin token from Settings → API tokens) and either `{"frequency": 38000, "pattern": [9000, 4500, 560, 560]}`
(microseconds, alternating on and off, starting with on) or `{"pronto": "0000 006D …"}` (a learned Pronto hex code).
`GET /api/ir` reports availability and the frequency ranges. Requests are checked strictly (frequency inside the
emitter's ranges, or 30–60 kHz if it does not report any; 1 to 1024 values of 1 to 1,000,000 microseconds; at most 2 seconds in
total) and sent one at a time. The page follows the browser language (English, Brazilian Portuguese, Arabic, Russian).
This module has only been tested with unit tests and the dashboard mock; the emulator has no IR emitter, so it
still needs a check on a phone that has one.

**Cluster → Add a phone** pairs devices with a matching code. Switch phones in one dashboard,
move apps with their data, copy files directly between phones and view every camera together.
Cluster traffic uses mutual TLS on 8801. Paired phones can control one another, so protect
every dashboard. General app failover is not automatic.

## Root features (optional)

On a phone rooted with Magisk, KernelSU or APatch, Homedroid can do more: keep modules from being
killed by Android, answer on ports 80 and 53, route Wi-Fi repeater clients without a proxy, mount USB
disks formatted as ext4, f2fs, exFAT or NTFS, stop charging directly for Battery guard, set the CPU
governor, reboot on a schedule, and (experimental) run modules in a chroot instead of proot. All of it
is off until you turn on **Root features** in Settings; Homedroid never roots a phone or ships `su`.
See [docs/guides/root.md](docs/guides/root.md).

To turn it on, open **Settings → Root** on the phone (it opens the dashboard's Root page) or **System → Root** in the dashboard,
read the explanation, and switch on **Root features**; your root manager then asks whether Homedroid may use root. Each feature has
its own switch, and switching one off undoes what it changed. Limits to know: the chroot mode runs module daemons as real root, so
a compromised module is a compromised phone, and modules that need System V IPC, container-image modules, the terminal, installs
and deployments stay on proot; port 443 is not redirected; the scheduled reboot waits for a minimum uptime and only brings the
server back if **Start on boot** is on; Battery guard's root charge control writes to your kernel's charging switch, which differs
per phone, and if Android kills Homedroid while charging is held, charging stays off until Homedroid starts again or the phone
reboots. None of this has been verified on every phone: root features depend on your kernel and root manager. Only the phone's own
signed-in admin can change them; other phones in a cluster and the read-only viewer cannot.

## Permissions

Homedroid asks only for the permissions its features need, and explains each sensitive one in the app
(camera, microphone, storage, battery, full-screen, nearby Wi-Fi, and installing updates) before Android's own prompt appears.
You can say **Not now** and keep using everything else. See [docs/permissions.md](docs/permissions.md)
for every permission, what uses it and how to avoid granting it. If Google Play Protect warns about a
sideloaded build, see [docs/guides/play-protect.md](docs/guides/play-protect.md): tap **More details**, then **Install anyway**,
after checking the APK's `sha256sum` against the release's `SHA256SUMS`. `UPDATE_PACKAGES_WITHOUT_USER_ACTION` is declared for the
opt-in silent update above and does nothing unless you turn that setting on.

<a id="known-limitations"></a>

## Requirements and limitations

- Android 8.0+; a 64-bit phone is recommended. Android 7.1 and older cannot install the APK and show
  "There was a problem parsing the package". Allow space for apps as well as media:
  Jellyfin roughly 420 MB (2 GB free recommended), Immich roughly 1.6 GB and Home Assistant
  roughly 900 MB. Sizes vary as upstream packages change.
- Linux apps use proot. System-call-heavy work, such as package installation and databases,
  has overhead. This is not a replacement for full Linux hardware access.
- Dashboard CPU is the load of Homedroid’s processes. Temperature is battery temperature and
  thermal status, plus CPU temperature where the phone exposes it.
- 32-bit ARM phones (armeabi-v7a) have had trouble with Alpine's clock calls (#258); 2.0 includes a fix that is not yet confirmed on
  a real 32-bit phone. Report what you see.
- Battery savers can stop servers. Follow setup guidance, watch heat under load, and use a
  healthy battery. Homedroid cannot add charge limiting without root.
- The dashboard's local HTTP address is unencrypted. See [Dashboard HTTPS](#dashboard-https)
  for encrypted remote access.
- Remote access works because it stays in userspace. Tailscale runs with
  `--tun=userspace-networking`, so it needs no root, no VPN slot and no TUN device. ZeroTier
  cannot do the same: its service presents a network to the host as a TUN/TAP interface, and its
  own manual says it must run as root unless you do not plan on joining networks. Android hands
  a TUN device only to an app that takes the phone’s VPN slot through `VpnService`, which
  Homedroid does not do. Alpine also stopped packaging `zerotier-one` after 3.17, and Homedroid
  runs Alpine 3.25, so `apk add zerotier-one` has nothing to install. Use Tailscale for private
  access or Cloudflare Tunnel for a public hostname.

A phone is useful for files, media and small services. A Raspberry Pi is a better fit for
GPIO, USB radios and an unrestricted Linux system.
[Old phone vs Raspberry Pi](https://homedroid.seltiv.com/compare/).

### Dashboard HTTPS

The dashboard on port `8800` uses HTTP on the LAN. If you access Homedroid remotely,
use one of its HTTPS options and keep the raw dashboard port off the public internet.

- **Private access:** Enable MagicDNS and HTTPS Certificates in Tailscale. In the
  Homedroid dashboard, open the Tailscale module's **Settings** and select
  **Tailnet only** for the dashboard. Open the HTTPS address shown there from a
  device on your tailnet.
- **Access through your own hostname:** Use the **Cloudflare Tunnel** module's
  setup guide in the dashboard. Configure a Cloudflare Access policy before
  using the hostname for private services such as the camera.

## How it works

Android will not run downloaded executables from app storage. Homedroid’s native servers are
packaged as `lib*.so` files so Android extracts them into the executable native-library path.
Linux apps run in Alpine under proot. Container images are unpacked and their processes run
under proot; there is no Docker daemon.

For Jellyfin, an FFmpeg shim redirects hardware encoding to an Android-built FFmpeg using
MediaCodec. The rest goes to Jellyfin’s own FFmpeg. Patches and build scripts live in
[`native/`](native/). The supervisor handles process groups so stopping proot does not leave
its child servers behind.

<img src="docs/architecture.svg" width="900" alt="Homedroid architecture: Android app, native services, Alpine apps and web dashboard">

## Security

**No telemetry.** Homedroid has no analytics, tracking, crash reporting or accounts, and sends
nothing about you, your phone or your files anywhere. It connects to the internet only for
features you use: downloading apps and AI models, your own tunnel, Tailscale or dynamic DNS,
notifications you set up, and checking GitHub's public release list for updates (a plain
request with no identifier). It turns off the usage reporting of Radarr, Sonarr, Prowlarr and Syncthing.

SSH accepts public keys only. The dashboard has a generated password and expiring
HttpOnly/SameSite sessions. That password also opens the web terminal, so treat it like an
SSH key. Authentication attempts are rate-limited; changing the password revokes sessions.

The web pages of Syncthing (8384) and AdGuard Home (3000) sit behind Homedroid's login: the apps listen
only on the phone itself (on 127.0.0.2, which Tailscale's forwarding does not reach), a browser logged in
to the dashboard goes straight through, and a browser without a session is asked for the dashboard
password. Without a session only two things pass, each checked by Homedroid first: Syncthing's real API
key (`X-API-Key`, or `Authorization: Bearer`; its username and password are not enough on their own), and
an AdGuard Home username and password that AdGuard accepts, while it refuses the same request without
them. Repeated wrong keys or passwords are locked out, without affecting logged-in browsers. The login
page follows the browser's language. Home Assistant and the mail server are not behind it and keep their
own logins.

**Turn off Homedroid login** on a module's card passes everything on: anyone on the network can then reach the page. An app whose own settings
keep it elsewhere is left alone and the card says so: a web address you changed, AdGuard Home with
encryption on (DNS-over-HTTPS shares the web address; restart the module after turning encryption on) or
Syncthing with HTTPS (restart it too). The gate speaks plain HTTP and does not accept chunked request
bodies. qBittorrent gets its own generated Web UI password, which Homedroid's `torrent` command, Radarr,
Sonarr and Prowlarr log in with.

PIN/biometric app lock protects the phone UI, and Android Keystore encrypts stored secrets.
MCP has its own token and call audit log. Desktop command execution requires local opt-in.
Pair only computers and cluster phones you trust. Other Android apps can reach localhost, and
Tailscale, Caddy and Cloudflare traffic arrives from localhost too, so qBittorrent asks for a login
on every connection, this phone included. Its random password is on the module card (and in
`/var/lib/qbittorrent/.homedroid-webui`); the `torrent` helper, Radarr, Sonarr and Prowlarr use
it. Older installs get a login when qBittorrent is next updated. Radarr, Sonarr and Prowlarr create
an initial login only if Forms authentication is enabled and the app has no account (Sonarr 5
creates its own default Forms account first; Homedroid takes it over only when Sonarr's log
proves InitialUserService created it and its generated password still signs in, leaving any
account named `sonarr` that the user made themselves untouched). Open **Connection details** on the dashboard module card,
then change the initial password in the app's settings after signing in. Existing logins stay
in place.

See the [0.8.5 security review](docs/SECURITY-REVIEW-0.8.5.md),
[0.9.0 security review](docs/SECURITY-REVIEW-0.9.0.md), and [Desktop security notes](desktop/README.md#security-notes).

## Building

Needs JDK 17+, Go 1.23+ and the Android SDK with NDK r27+. Linux/macOS setup helpers install
project-local tools (currently JDK 21, SDK 36 and NDK 30):

```sh
tools/setup-dev.sh --ndk --go
source tools/dev.sh
native/build-all.sh
./gradlew assembleRelease
adb install app/build/outputs/apk/release/app-arm64-v8a-release.apk
```

On Windows, `tools/dev.ps1` selects already-installed project-local tools. Native build scripts accept ABI
arguments, for example `native/build-ffmpeg.sh arm64-v8a`. To sign with your own key, copy
`keystore.properties.example` to `keystore.properties`; otherwise local builds use the debug
key and cannot update an official signed release. CI tags such as `v2.1.1` publish signed
APKs and runtime archives; the Desktop workflow publishes the companion archives.

**Releasing:** download links must never point at files that don't exist yet, so the docs move
to a release only after it is complete (four APKs, `SHA256SUMS` and the four desktop archives).

1. In the release PR, run `node tools/release-docs.mjs 1.0.1 --app`. It changes only the
   app version, not a single download link. Write `docs/releases/v1.0.1.md`, the
   changelog entry and the README's "What's new" (the README's download section still shows the
   previous release). Merge, then push the tag `v1.0.1`.
2. The Release and Desktop workflows build and upload the files. Each starts the Website and
   Release docs workflows when it is done; the website then links to the newest release that
   has all its files (`release-docs.mjs --releases ... --any` on the copy it deploys, nothing
   committed), and stays on the previous release until then.
3. When the last file is uploaded, Release docs pushes the branch `docs/release-v1.0.1`
   and prints a link to open its pull request (see the run's summary). Review and merge it: it
   moves the README's and the website's links, labels and dates. A workflow can't open that pull
   request or push to `main` itself. Locally, `node tools/release-docs.mjs 1.0.1` does the
   same; it refuses (exit code 3) and changes nothing while GitHub's release is incomplete.

```sh
./gradlew testDebugUnitTest
node --test tests/*.test.cjs
cd desktop
cargo build --release
cargo test
```

The marketing site is static HTML/CSS/JS in [`site/`](site/), published by
[GitHub Pages](.github/workflows/pages.yml) at <https://homedroid.seltiv.com/>.
[Site validation and media capture](tools/marketing/README.md) needs no npm dependencies.

## Contributing and feedback

The most useful contribution is trying it on a phone and reporting what happened. Include the
model, Android version and the Diagnostics report (dashboard → Settings → Diagnostics; passwords, keys, tokens, public IP addresses, emails and device IDs are removed, but read it before you share it). [`tools/bench.py`](tools/bench.py) measures your device;
emulator throughput is not evidence of real Wi-Fi performance.

- 💬 [Ask a question](https://github.com/sudiptacmd/homedroid/discussions/categories/q-a) or chat in [GitHub Discussions](https://github.com/sudiptacmd/homedroid/discussions).
- 🐛 [Report a bug](https://github.com/sudiptacmd/homedroid/issues/new?template=bug_report.yml).
- 📱 [Share your phone](https://github.com/sudiptacmd/homedroid/discussions/categories/phones-benchmarks).
- 📦 [Request a module](https://github.com/sudiptacmd/homedroid/discussions/categories/module-requests), or upvote an existing request.
- 💡 [Suggest a feature](https://github.com/sudiptacmd/homedroid/issues/new?template=feature_request.yml).
- 🌍 [Help translate](https://github.com/sudiptacmd/homedroid/discussions/categories/translations).
- 🛠️ Add apps to [`apps.json`](app/src/main/assets/apps.json), fix a bug or improve the docs.
  Start with [CONTRIBUTING.md](CONTRIBUTING.md).

## Credits and license

Built by **Sudipta Goswami** and contributors. Homedroid and Homedroid Desktop are free software
under the [GNU General Public License v3.0](LICENSE). Bundled components keep their own
licenses; see [THIRD_PARTY.md](THIRD_PARTY.md). The earlier media walkthrough uses Blender
Foundation open movies (*Sintel*, *Big Buck Bunny*, *Elephants Dream*, *Tears of Steel*),
© Blender Foundation, [CC BY](https://creativecommons.org/licenses/by/3.0/).
