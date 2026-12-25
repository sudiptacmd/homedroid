# Third-party components

The Homedroid APK contains binaries built from these projects by the scripts in `native/`.
Their source code is available from the upstream projects below; Homedroid's modifications
are the patch files in `native/patches/`.

| Component | Version | License | Source |
|-----------|---------|---------|--------|
| Caddy | v2.11.4 | Apache-2.0 | https://github.com/caddyserver/caddy |
| cloudflared | 2026.9.3 | Apache-2.0 | https://github.com/cloudflare/cloudflared |
| Tailscale (tailscaled and CLI) | v1.102.5 | BSD-3-Clause | https://github.com/tailscale/tailscale |
| llama.cpp (server and llama-bench, built by `native/build-llama.sh`; downloaded when local AI is turned on, not in the APK) | v0.5.0 (see `native/build-llama.sh`) | MIT | https://github.com/ggml-org/llama.cpp |
| PRoot (Termux fork) | 5.1.107.95 | GPL-2.0-or-later | https://github.com/termux/proot |
| talloc | 2.4.3 | LGPL-3.0-or-later | https://talloc.samba.org |
| FFmpeg | 9.0.2 (LGPL build, no GPL components enabled) | LGPL-2.1-or-later | https://ffmpeg.org |
| golang.org/x/crypto | see `native/sshd/go.sum` | BSD-3-Clause | https://go.googlesource.com/crypto |
| github.com/creack/pty | see `native/sshd/go.sum` | MIT | https://github.com/creack/pty |
| github.com/pkg/sftp | see `native/sshd/go.sum` | BSD-2-Clause | https://github.com/pkg/sftp |
| xterm.js and its fit addon (web terminal, in `app/src/main/assets/vendor`) | 6.0.0 / 0.11.0 | MIT | https://github.com/xtermjs/xterm.js |
| JetBrains Mono (bundled terminal font) | 2.304 | OFL-1.1 | https://github.com/JetBrains/JetBrainsMono |

## Dashboard module artwork

The marks in `app/src/main/assets/module-icons` identify the corresponding upstream projects.
They belong to their respective owners. The SVG sources linked below were rasterized to PNG
at their original aspect ratios for the dashboard. Their license texts are also bundled in
[`module-icons/LICENSES.txt`](app/src/main/assets/module-icons/LICENSES.txt).

| Local asset | Upstream artwork | Upstream license |
|-------------|------------------|------------------|
| adguard.png | [AdguardTeam/AdGuardHome/client_v2/public/assets/favicon.svg](https://github.com/AdguardTeam/AdGuardHome/blob/9b0e2cc755c3bcb9aa88a4ee2ee228bdb2407d49/client_v2/public/assets/favicon.svg) | GPL-3.0 |
| navidrome.png | [navidrome/navidrome/resources/logo-192x192.png](https://github.com/navidrome/navidrome/blob/v0.65.0/resources/logo-192x192.png) | GPL-3.0-or-later |
| audiobookshelf.png | [advplyr/audiobookshelf/client/static/icon.svg](https://github.com/advplyr/audiobookshelf/blob/1430c9fc642d586ff91c8d4cbed20aab2c47e473/client/static/icon.svg) | GPL-3.0 |
| filex.png | [BRF-Tech/filex/web/public/favicon.svg](https://github.com/BRF-Tech/filex/blob/5c2050b950a1ff159228fcfcf77c08141843f048/web/public/favicon.svg) | MIT |
| holyarrs.png | [HolyArrs/HolyArrs/app/frontend/static/brand/icon-192.png](https://github.com/HolyArrs/HolyArrs/blob/50f4248cdd8ed7c32efb3410d2651daaba9bbc11/app/frontend/static/brand/icon-192.png) | AGPL-3.0 |
| homeassistant.png | [home-assistant/frontend/public/static/icons/favicon-192x192.png](https://github.com/home-assistant/frontend/blob/fb36af8945d972744bc14c6b3c16bcd2e4e81995/public/static/icons/favicon-192x192.png) | Apache-2.0 |
| immich.png | [immich-app/immich/design/immich-logo.svg](https://github.com/immich-app/immich/blob/97d81caa805c5ef512d7a4b838cf9abee49b3f05/design/immich-logo.svg) | AGPL-3.0 |
| jellyfin.png | [jellyfin/jellyfin-ux/branding/SVG/icon-transparent.svg](https://github.com/jellyfin/jellyfin-ux/blob/69a2b7b1237732a134dd501ff55b9404cf2d1601/branding/SVG/icon-transparent.svg) | CC BY-SA 4.0 |
| mosquitto.png | [eclipse-mosquitto/mosquitto/logo/mosquitto-logo-only.svg](https://github.com/eclipse-mosquitto/mosquitto/blob/6e68a2bd405bd8c87313e865ada9c954ded7ca32/logo/mosquitto-logo-only.svg) | EPL-2.0 or BSD-3-Clause |
| node-red.png | [node-red/node-red/packages/node_modules/@node-red/editor-client/src/images/node-red-256.png](https://github.com/node-red/node-red/blob/f613ba109eff360a1c8f8cb9add7b39531c75f12/packages/node_modules/@node-red/editor-client/src/images/node-red-256.png) | Apache-2.0 |
| opencode.png | [anomalyco/opencode/packages/ui/src/assets/favicon/favicon.svg](https://github.com/anomalyco/opencode/blob/d98c6c183c72d0f9aa66108721b2a27c04936df2/packages/ui/src/assets/favicon/favicon.svg) | MIT |
| opentubex-sync.png | [OpenTubeX/OpenTubeX/_icons/icon.svg](https://github.com/OpenTubeX/OpenTubeX/blob/ece46535319d8cffb81766a944b06e7580a17731/_icons/icon.svg) | AGPL-3.0-or-later |
| prowlarr.png | [Prowlarr/Prowlarr/Logo/64.png](https://github.com/Prowlarr/Prowlarr/blob/a5cc0a70c5560b4ff1b5c4857dcab765fb8b27c2/Logo/64.png) | GPL-3.0 |
| qbittorrent.png | [qbittorrent/qBittorrent/dist/unix/menuicons/64x64/apps/qbittorrent.png](https://github.com/qbittorrent/qBittorrent/blob/7502f6cfa6d62579a8ec372d068bde0b947a28c8/dist/unix/menuicons/64x64/apps/qbittorrent.png) | GPL-3.0-or-later |
| radarr.png | [Radarr/Radarr/Logo/64.png](https://github.com/Radarr/Radarr/blob/33b361f3b2dffe73535387a6798c43c20e48147e/Logo/64.png) | GPL-3.0 |
| seerr.png | [seerr-team/seerr/public/os_icon.svg](https://github.com/seerr-team/seerr/blob/e460211e0f6e0bd43e2a5cd429d46267321a216f/public/os_icon.svg) | MIT |
| sonarr.png | [Sonarr/Sonarr/Logo/64.png](https://github.com/Sonarr/Sonarr/blob/03f822c78293981e6e1459fbce59d11476b2107f/Logo/64.png) | GPL-3.0 |
| stalwart.png | [stalwartlabs/webadmin/src/assets/favicon-32x32.png](https://github.com/stalwartlabs/webadmin/blob/200e34e2484d06ffc9f4a3e87a3804554f8f0024/src/assets/favicon-32x32.png) | AGPL-3.0-only |
| syncthing.png | [syncthing/syncthing/assets/logo-64.png](https://github.com/syncthing/syncthing/blob/76540b6d21c800b81bfd464459ee464b986a3bf3/assets/logo-64.png) | MPL-2.0 |
| tailscale.png | [tailscale/tailscale/client/web/src/assets/icons/tailscale-icon.svg](https://github.com/tailscale/tailscale/blob/82ba6c3623618654160b6bd5d1832e9e57fa8235/client/web/src/assets/icons/tailscale-icon.svg) | BSD-3-Clause |
| vaultwarden.png | [dani-garcia/vaultwarden/resources/vaultwarden-icon.svg](https://github.com/dani-garcia/vaultwarden/blob/e8ad85f774ee5c89350f70ec7cd525f9b60b3da4/resources/vaultwarden-icon.svg) | AGPL-3.0 |
| ytptube.png | [arabcoders/ytptube/ui/public/favicon.svg](https://github.com/arabcoders/ytptube/blob/388aef665cd41e5efb2fbf481543c861e4a36180/ui/public/favicon.svg) | MIT |

### Original Homedroid glyphs

`romm.png`, `fireshare.png` and `brightbean.png` are original glyphs drawn for Homedroid, not the
upstream projects' brand marks: Romm and BrightBean Studio are AGPL-3.0 and Fireshare is GPL-3.0,
but their logos are their own trademarks. These files are part of Homedroid and carry its GPL-3.0
license, like the n8n module's built-in glyph. Claude Code, Codex, Antigravity CLI and T3 Code also
use built-in glyphs, because their logos are trademarks without a free license.

## Downloaded at run time

These are not part of Homedroid. They are downloaded from their official sources when the
user installs the corresponding app, and remain under their own licenses:

- Alpine Linux and its packages (Jellyfin, qBittorrent, Valkey, Python, …): https://alpinelinux.org
- Home Assistant and its Python dependencies: https://www.home-assistant.io
- Immich server and database container images: https://immich.app
- Node-RED container image (Apache-2.0, with Alpine Linux and Node.js inside under their own licenses): https://nodered.org
- n8n container image: https://n8n.io. **n8n is not open source**: it is under n8n's Sustainable
  Use License (and enterprise terms for some features), which limits commercial use and
  redistribution. Homedroid does not bundle or redistribute it; the image is pulled from its
  registry when you install the module, and you accept n8n's license terms by using it.
- Romm and MariaDB container images (AGPL-3.0 and GPL-2.0): https://romm.app and https://mariadb.org
- Fireshare container image (GPL-3.0): https://github.com/fireshare-app/fireshare
- OpenTubeX sync server container image (AGPL-3.0): https://github.com/OpenTubeX/sync-server
- YTPTube container image (MIT, with Debian, Python, ffmpeg and yt-dlp inside under their own licenses): https://github.com/arabcoders/ytptube
- opencode release binary (MIT): https://github.com/anomalyco/opencode. It sends your prompts and code to the AI provider you configure.
- Claude Code release binary: https://github.com/anthropics/claude-code. **Not open source**: it is under Anthropic's commercial terms. It sends your prompts and code to Anthropic.
- Codex release package (Apache-2.0, with ripgrep and bubblewrap inside under their own licenses): https://github.com/openai/codex. It sends your prompts and code to OpenAI.
- Antigravity CLI release binary: https://antigravity.google. **Not open source**: it is under Google's terms. It sends your prompts and code to Google.
- T3 Code release package (MIT): https://github.com/pingdotgg/t3code
- Debian's glibc and GCC runtime libraries (LGPL-2.1-or-later; GPL-3.0 with the GCC Runtime Library Exception), for Antigravity and T3 Code: https://packages.debian.org
- BrightBean Studio source archive (AGPL-3.0): https://github.com/brightbeanxyz/brightbean-studio
- HolyArrs release binary (AGPL-3.0): https://github.com/HolyArrs/HolyArrs
