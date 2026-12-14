<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/logo/homedroid-logo-dark.svg">
    <img src="docs/logo/homedroid-logo-light.svg" alt="Homedroid：把旧安卓手机变成家庭服务器" width="520">
  </picture>
</p>

# Homedroid：把旧安卓手机变成家庭服务器

[![版本](https://img.shields.io/github/v/release/sudiptacmd/homedroid?include_prereleases&label=release&color=2ea043)](https://github.com/sudiptacmd/homedroid/releases)
[![构建](https://img.shields.io/github/actions/workflow/status/sudiptacmd/homedroid/build.yml?branch=main)](https://github.com/sudiptacmd/homedroid/actions/workflows/build.yml)
[![GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-3ddc84)](LICENSE)
![Android 8+](https://img.shields.io/badge/Android-8%2B-3ddc84)
![无需 root](https://img.shields.io/badge/root-not%20needed-00e5ff)

**[English](README.md) | [العربية](README.ar.md) | [繁體中文（台灣）](README.zh-TW.md) | 简体中文**

**[网站](https://homedroid.seltiv.com/) · [视频教程](https://homedroid.seltiv.com/guides/) · [下载 1.2.3](https://github.com/sudiptacmd/homedroid/releases/tag/v1.2.3) · [桌面端配套程序](#homedroid-desktop) · [反馈意见](https://github.com/sudiptacmd/homedroid/issues/new/choose)**

抽屉里那台旧手机还有 CPU、摄像头、Wi-Fi 和存储空间，不该只是躺在那里掉电。
**Homedroid 能把旧安卓手机变成自托管的家庭服务器**：运行 Jellyfin、把 U 盘和 microSD 卡
当作 NAS、备份照片、托管 Web 应用、跑本地 AI 和家庭自动化。装一个 APK，启动服务器，
打开 Web 控制面板即可。**无需 root，也不用 Termux。**

从 **0.9.6** 起，它在桌面上也有了用武之地：配合 Homedroid Desktop，可以当待机时钟、
MacroPads 按键面板和无线摄像头。它是自由软件，由 Sudipta Goswami 开发。

## Homedroid 适合谁

- **不用电脑 24 小时开机，也能有个人文件服务器。** 把旧安卓手机变成家庭 NAS，存放文档、照片和备份，在家庭网络里访问文件，不必为台式机全天开机的电费买单。
- **给闲置安卓手机第二次生命。** 让抽屉里吃灰的手机重新上岗，当家庭服务器，用来共享文件、运行 Jellyfin 或备份照片。
- **适合小团队的自托管工具。** 在闲置安卓手机上运行轻量内部 Web 应用、团队控制面板和内网页面，团队成员在办公室网络里用浏览器就能打开。

<img src="docs/screenshots/dashboard-overview-dark.png" width="1000" alt="Homedroid 0.9.6 Web 控制面板：旧安卓手机家庭服务器，Forest 主题，服务器健康状态与实时指标">

*手机截图来自模拟器。控制面板截图使用的是真实控制面板配合模拟 API 数据，不是硬件基准测试。最后更新：2026 年 12 月 13 日。*

## 最新动态

**1.2.3** 让生成的登录信息不再出现在服务日志中（模块卡片改为从其文件中读取），在 MCP 日志工具中遮蔽密钥，新增俄语，让显示密码按钮可用电视遥控器或键盘操作，并更清楚地说明 Android 8.0+ 要求。详见[发行说明](docs/releases/v1.2.3.md)。

**1.2.2** 是首个包含 1.2.1 改动的正式发布版本。它还针对新公布的漏洞更新了内置 SSH 服务器、Caddy、
cloudflared 和 Tailscale 库，在有多张网络的手机上显示正确的控制面板地址，让没有管理员账号的应用无法通过 Tailscale 访问，
并修复 Home Assistant 安装失败后无法重装的问题。详见[发行说明](docs/releases/v1.2.2.md)。

**1.2.1** 只重启受改动影响的服务，安装、更新或开关模块时不再重启整个服务器。它新增**日志仅保留在内存中**选项，
并大幅降低日志写入频率；新增 OpenTubeX 同步服务器模块；在诊断报告中遮蔽 IP 地址和标识符；让 IPCam 在服务器重启后保持布防状态；
并修复 Romm 首次启动的问题。本地 AI 现在需要 Android 10+，Home Assistant 需要 64 位手机。详见[发行说明](docs/releases/v1.2.1.md)。

**1.2.0** 是安全版本：不再信任来自 127.0.0.1 的连接，收紧了 qBittorrent、Caddy、控制面板防火墙、配对功能
和多个模块的安全策略。它还新增了用于提交错误报告的诊断报告、El Capitane 主题，以及 Romm 和 Fireshare 模块。
如果你在使用控制面板允许名单，请把 127.0.0.1 加进去，以保留 Tailscale 和隧道访问。详见[发行说明](docs/releases/v1.2.0.md)。

**1.1.0** 新增 n8n 和 Audiobookshelf 模块、Battery guard（实验性的智能插座充电限制）、Android 8 支持
和繁体中文。Java 21 和 25 现在能在较新 Paper 版本启动失败的手机上正常启动；更新模块时只重启该模块并保持其安装状态；
日志在应用更新后也能保留。详见[发行说明](docs/releases/v1.1.0.md)。

**1.0.0** 是首个稳定版。Minecraft (Paper) 可以选择 Paper 版本，自动配上对应的 Java 运行时，
并支持一键接受 EULA。它还修复了 Immich 的 Valkey 在部分 ARM64 内核上反复崩溃重启、Syncthing Web 界面卡死的问题，
并为手机应用新增阿拉伯语。详见[发行说明](docs/releases/v1.0.0.md)。

**0.9.8.2 beta** 新增 Android 9 支持、filex、Minecraft (Paper)，以及 Direct Share 的批量传输。
Safari 可以通过受信任的 HTTPS 接收大文件。此 beta 还修复了 Jellyfin 的封面图依赖、Arr 应用的首次登录，
以及 Windows 10 配套程序的启动问题。详见[发行说明](docs/releases/v0.9.8.2-beta.md)。

**0.9.8.1 beta** 为 Direct Share 新增访客设备列表。在两个浏览器里打开同一个局域网地址，
选择设备，即可直接发送文件。详见[发行说明](docs/releases/v0.9.8.1-beta.md)。

**0.9.8 beta** 新增 Direct Share，支持浏览器到浏览器的加密传输；在控制面板的模块页显示应用图标；
并新增用于 MQTT 的 Eclipse Mosquitto 模块。当 Android 限制目录列举时，文件功能也能定位到更多 U 盘挂载点。
详见[发行说明](docs/releases/v0.9.8-beta.md)。

**0.9.7 beta** 为安卓应用库和控制面板的模块页新增搜索，修正电池电量计名为 `soc` 的手机上 CPU 温度读数不准的问题，
并能在 Android 11 及更高版本上发现更多 U 盘。详见[发行说明](docs/releases/v0.9.7-beta.md)。

**0.9.6.9 beta** 修复在无法解析 `localhost` 的安卓设备上，Caddy 启动时网站托管失效的问题（[#44](https://github.com/sudiptacmd/homedroid/issues/44)）。
**0.9.6.8 beta** 新增四个社区模块：Vaultwarden（密码管理器）、Syncthing（文件夹同步）、aria2（轻量 BT 客户端）
和用于 Prowlarr 的 Cloudflare 求解器，并加固了它们的地址过滤和 RPC 绑定。
**0.9.6.6 beta** 解决了部分 Android 11 和 12 手机上服务器反复重启的问题
（[#31](https://github.com/sudiptacmd/homedroid/issues/31)），让 32 位手机重新能安装应用
（[#28](https://github.com/sudiptacmd/homedroid/issues/28)），并在文件功能中显示 U 盘
（[#24](https://github.com/sudiptacmd/homedroid/issues/24)）。
**0.9.6.5 beta** 修复本地 AI 在 Android 17 上崩溃的问题
（[#27](https://github.com/sudiptacmd/homedroid/issues/27)），删除应用库前需要输入 "delete" 确认。
Homedroid Desktop 在取消配对后不再卡死，其 Windows 11 虚拟摄像头现在能出现在 Windows 应用中。
**0.9.6.4 beta** 显示已安装应用是否真的有更新（高亮显示“有更新”、“已是最新”或“检查中...”），
新增“检查更新”按钮和“全部更新”按钮，后者只逐个更新过期的应用，控制面板和安卓应用里都有
（[#22](https://github.com/sudiptacmd/homedroid/pull/22)）。它还完善了针对屏蔽网络接口列表的手机的 Tailscale 修复（[#17](https://github.com/sudiptacmd/homedroid/issues/17)、
[#20](https://github.com/sudiptacmd/homedroid/issues/20)）：0.9.6.2 在部分这类手机上仍会崩溃。**0.9.6.2 beta** 加入了首个回退方案。**0.9.6.1 beta** 让控制面板侧边栏滚动条更稳定，
并更好地利用宽屏。所有版本详见 **[更新日志](CHANGELOG.md)**。

## 下载

Homedroid 当前版本是 **1.2.3**，需要 Android 8.0+。在 Android 7 或更旧版本上，安装 APK 会失败并提示
“解析软件包时出现问题”，因为手机太旧；这不是下载文件损坏。大多数现代手机请用 ARM64 版；
Immich、Home Assistant 和本地 llama.cpp 需要 64 位；本地 llama.cpp 还需要 Android 10+。按 ABI 分包的 APK 约 50 到 60 MB，通用 APK 更大。
应用和 AI 模型需另行下载。

| 手机 | APK |
|---|---|
| 大多数手机，64 位 ARM | [homedroid-1.2.3-arm64-v8a.apk](https://github.com/sudiptacmd/homedroid/releases/download/v1.2.3/homedroid-1.2.3-arm64-v8a.apk) |
| 较旧的 32 位 ARM 手机 | [homedroid-1.2.3-armeabi-v7a.apk](https://github.com/sudiptacmd/homedroid/releases/download/v1.2.3/homedroid-1.2.3-armeabi-v7a.apk) |
| x86_64 模拟器 / 兼容的 Chromebook | [homedroid-1.2.3-x86_64.apk](https://github.com/sudiptacmd/homedroid/releases/download/v1.2.3/homedroid-1.2.3-x86_64.apk) |
| 不确定选哪个；下载体积更大 | [homedroid-1.2.3-universal.apk](https://github.com/sudiptacmd/homedroid/releases/download/v1.2.3/homedroid-1.2.3-universal.apk) |

在手机上打开 APK，允许从浏览器或文件管理器安装，或者运行：

```sh
adb install homedroid-1.2.3-arm64-v8a.apk
```

下载 APK 后，请对照 [SHA256SUMS](https://github.com/sudiptacmd/homedroid/releases/download/v1.2.3/SHA256SUMS) 校验。
已签名的版本可以直接覆盖安装在旧的已签名版本上，应用和数据都会保留。
**更新 Homedroid：** 控制面板 → 设置 → 应用更新。Android 可能会在手机上要求确认。
**更新已安装的服务器应用：** 在“应用”或“模块”里使用它们的更新按钮。

### Homedroid Desktop 下载

配套程序是一个小巧的 Rust 二进制文件，在 Linux 上约 1 MB，不需要单独的语言运行时。
解压后运行 `homedroid-desktop`（Windows 上是 `homedroid-desktop.exe`）。不带参数运行时，
它会在 `http://127.0.0.1:8891` 打开本地控制页面。

| 电脑 | 0.9.6 或更新版本下载 |
|---|---|
| Linux x86_64 | [homedroid-desktop-v1.2.3-linux-x86_64.tar.gz](https://github.com/sudiptacmd/homedroid/releases/download/v1.2.3/homedroid-desktop-v1.2.3-linux-x86_64.tar.gz) |
| Linux ARM64 | [homedroid-desktop-v1.2.3-linux-aarch64.tar.gz](https://github.com/sudiptacmd/homedroid/releases/download/v1.2.3/homedroid-desktop-v1.2.3-linux-aarch64.tar.gz) |
| Windows x86_64 | [homedroid-desktop-v1.2.3-windows-x86_64.zip](https://github.com/sudiptacmd/homedroid/releases/download/v1.2.3/homedroid-desktop-v1.2.3-windows-x86_64.zip) |
| macOS Intel + Apple Silicon | [homedroid-desktop-v1.2.3-macos-universal.tar.gz](https://github.com/sudiptacmd/homedroid/releases/download/v1.2.3/homedroid-desktop-v1.2.3-macos-universal.tar.gz) |

[所有版本](https://github.com/sudiptacmd/homedroid/releases) ·
[桌面端设置与权限](desktop/README.md) ·
[桌面端协议](docs/desktop-protocol.md)

## 快速上手

1. 安装 APK 并打开 Homedroid。
2. 点击**启动服务器**。复制控制面板地址，例如 `http://192.168.1.20:8800`。
   **控制面板登录**处会显示密码。
3. 让它在后台运行：**设置 → 电池设置 → 允许**。三星手机上，把
   Homedroid 加入*永不休眠的应用*。按照应用里针对 Android 12+ 进程限制的指引操作。
4. 在同一受信任网络的浏览器中打开该地址，或在手机上点击**打开控制面板**。
   安装你需要的模块。
5. 如需 SSH，在**设置 → SSH 公钥**下添加你的公钥（`~/.ssh/id_ed25519.pub`）。
6. 保持手机通风良好。如有厂商提供的充电上限功能，请开启。电池已损坏或鼓包时，
   不要继续使用。

```sh
ssh -p 8022 <phone-ip>                     # shell; `alpine` enters Alpine Linux
sftp -P 8022 <phone-ip>                    # files; put a website in www/
ssh -p 8022 <phone-ip> torrent 'magnet:?…' # download into Media/Downloads
ssh -p 8022 <phone-ip> torrent list        # progress
```

如需运行内置模块之外的 Linux 工具，请参阅 [Alpine 软件包指南](https://homedroid.seltiv.com/guides/alpine-packages/)。

如果 Alpine 解包后模块安装失败，请打开新的终端或 SSH 会话，
运行 `PROOT_VERBOSE=2 alpine`，查看 PRoot 启动 Alpine shell 时在哪里出错。

远程访问方面，启用 **Tailscale** 并按其登录链接操作，或者设置 **Cloudflare
Tunnel**，将主机名指向服务的本地端口。两者都能在 CGNAT 后工作，无需路由器端口转发。
每个模块都附有设置指南。局域网直连地址是 HTTP，请使用受信任的网络或加密隧道。
ZeroTier 等其他 VPN 服务无法以同样方式运行；详见[系统要求与限制](#系统要求与限制)。
## 手机上能运行什么

| 服务 | 用途 | 默认端口 |
|---|---|---|
| 控制面板 | 实时状态、模块、文件、终端、设置和更新 | 8800 |
| SSH & SFTP | 公钥登录、文件传输和 SSH 端口转发 | 8022，可配置 |
| Caddy | 提供 `~/www` 和托管站点的访问服务 | 8080 |
| Jellyfin | 媒体库，通过 MediaCodec 使用手机硬件编码 | 8096 |
| Audiobookshelf | 有声书和播客库，跨设备同步收听进度 | 13378 |
| Immich | 照片/视频备份；已禁用机器学习 | 2283 |
| qBittorrent | 下载到 Jellyfin 共享的 Media 文件夹 | 8081 |
| aria2 | 轻量级种子客户端，使用同一文件夹，由 Radarr/Sonarr 通过 RPC 驱动 | 6800 |
| Prowlarr | 集中管理种子索引器，并同步到 Radarr 和 Sonarr | 9696 |
| Cloudflare 验证求解器 | 使用手机的 WebView 通过 Cloudflare 浏览器验证，供 Prowlarr 索引器使用（兼容 FlareSolverr）；仅限本机 | 8191 |
| Radarr / Sonarr | 查找、下载并整理电影/电视剧 | 7878 / 8989 |
| Jellyseerr (Seerr) | 搜索和点播页面，将请求送入 Radarr 和 Sonarr | 5055 |
| Home Assistant | 网络与云端集成（64 位手机） | 8123 |
| IPCam | 实时摄像头、拍照、移动侦测片段、麦克风和语音播报 | 8800 |
| 本地 AI | llama.cpp、聊天、例行任务，以及位于 `/v1` 的 OpenAI 兼容 API | 8090 |
| AdGuard Home | DNS 过滤、拦截列表和查询日志 | 界面 3000，DNS 1053 |
| Eclipse Mosquitto | 带密码保护的 MQTT 代理，供 Home Assistant 和其他智能家居设备使用 | 18830 |
| 网络工具 | 设备发现、ping、traceroute、DNS、nmap、HTTP 检查、whois、测速 | 8800 |
| 网络唤醒（Wake on LAN） | 为已保存的电脑发送魔术包 | 8800 |
| 电池守护 | 切换智能插座，使插电手机的电量保持在两个设定值之间 | 8800 |
| 红外发射器 | 通过手机自带的红外发射器发送红外代码（仅限带发射器的手机；默认关闭；[指南](docs/guides/ir-blaster.md)） | 8800 |
| 集群 | 配对手机、服务管理，以及通过双向 TLS 移动文件/应用 | 8801 |
| MCP 服务器 | 助手工具、独立令牌、默认关闭 | 8800，`/mcp` |
| 邮件 (Stalwart) | 适用于自有域名的 SMTP、IMAP 和 JMAP；网页管理后台 | 2525, 2587, 4650, 9930, 8825 |
| Syncthing | 与电脑和手机点对点同步文件夹，无需云账号 | 界面 8384，同步 22000，发现 21027 |
| Vaultwarden | 自托管 Bitwarden 密码管理器（[指南](docs/guides/vaultwarden.md)） | 8000 |
| filex | 通过链接、文件请求和账号分享文件；WebDAV 位于 `/dav/Files/` | 5212 |
| Minecraft (Paper) | 64 位手机上的 Minecraft Java 版服务器 | TCP 25565 |
| n8n | 可视化工作流自动化，支持 webhook、定时任务和 API 集成 | 5678 |
| Romm | 复古游戏 ROM 库，支持刮削和在浏览器中游玩（64 位手机） | 8095 |
| Fireshare | 将游戏片段和视频以可浏览的图库形式通过公开链接分享 | 8010 |
| OpenTubeX Sync | OpenTubeX 订阅、播放列表、历史记录和设置的同步服务器 | 8180 |
| YTPTube | yt-dlp 的 Web 界面：排队、定时并观看 YouTube 和其他站点的下载（64 位手机） | 8480 |
| opencode | 带 Web 界面的 AI 编程智能体，通过 Tailscale HTTPS 或私有域名访问（64 位手机） | 4096 |
| Wi-Fi 中继 | Wi-Fi Direct 网络，带 HTTP、SOCKS5 和 PAC 代理 | 8282, 8283, 8284 |
| Tailscale / Cloudflare Tunnel | 私有/公开远程访问 | 取决于服务 |

关闭的服务不需要继续运行。前台服务会监管已启用的进程，在失败时以退避方式重启，
并保存日志。开机自启为可选项。

**日志与存储损耗。** 服务日志和安装日志会分批写入 `files/logs/`（每隔几秒一次，
服务停止时也会写入），而不是逐行写入。为了进一步减少手机闪存的损耗，可以在手机或
网页控制面板中打开**设置 → 仅在内存中保留日志**。这样，服务和安装输出、网页
（Caddy）访问日志、SSH 会话历史、shell 命令历史和 MCP 审计日志都会只保存在内存中：
本次运行期间，日志视图和诊断报告仍可正常使用，但服务器或应用重启后所有内容都会丢失，
控制面板的请求日志不会显示任何内容，也不会再列出新的 SSH 会话或 shell 命令。更改此
设置只会重启 sshd（已打开的 SSH 和终端会话会断开）；Caddy 只会重新加载配置，不会重启。
你安装的应用所写入的日志，以及 Tailscale 自身的日志缓冲区，不在此范围内。

## 每个模块需要多少内存和 CPU

以下为典型数值，可用来判断手机能装下哪些模块。内存指模块运行时占用的 RAM；
空闲数值在模拟器上测得，其余来自各项目自身的说明。CPU 指模块忙碌时的大致占用；
其余时间几乎所有模块都接近空闲。关闭的模块不占用任何资源。控制面板的每个模块卡片
和手机应用中的每个应用都会显示同样的数值。

| 模块 | 内存 | CPU | 什么时候最忙 |
|---|---|---|---|
| SSH & SFTP | 约 10 MB | 低 | 通过 SFTP 复制文件时略高。 |
| 网站托管 (Caddy) | 40–60 MB | 低 | 随站点访问量增长。 |
| Cloudflare Tunnel | 30–60 MB | 低 | 随所承载的流量增长。 |
| Tailscale | 40–80 MB | 中 | 用软件加密流量，大文件传输会让一个核心持续忙碌。 |
| IPCam | 50–120 MB | 中 | 仅在推流或录制时。更耗电，也会让手机发热。 |
| 本地 AI (llama.cpp) | 模型大小 + 0.3–1 GB | 高 | 回答时用满所有核心，其余时间不占用。1.5B 模型总共约需 1.5 GB，3B 模型约需 2.5 GB。 |
| 网络唤醒（Wake on LAN） | 不到 1 MB | 低 | 仅在发送唤醒包时运行。 |
| 电池守护 | 不到 1 MB | 低 | 每分钟检查一次电量，需要切换插座时发送一次请求。 |
| 红外发射器 | 不到 1 MB | 低 | 仅在发送红外信号时运行。 |
| Wi-Fi 中继 | 10–30 MB | 中 | 随其网络上设备的流量增长。 |
| 网络工具 | 约 5 MB | 低 | 扫描和测速仅在你启动时运行。 |
| Jellyfin | 200–450 MB | 高 | 设备直接播放原文件时占用很低。转换视频需用软件解码，可能用满所有核心。 |
| Audiobookshelf | 115–125 MB | 低 | 直接播放占用很少 CPU。扫描和音频转换会占用更多。 |
| qBittorrent | 40–150 MB | 中 | 随活动种子数量增长。校验已完成的下载时会短暂忙碌。 |
| aria2 | 10–30 MB | 低 | 随活动种子数量增长；没有自己的网页需要常驻内存。 |
| Prowlarr | 150–200 MB | 低 | 每次搜索时会忙碌几秒。 |
| Cloudflare 验证求解器 | 空闲 20–40 MB，验证时 100–250 MB | 中 | 仅在 Prowlarr 需要通过 Cloudflare 验证时，才在本机 WebView 中打开页面。 |
| Radarr | 180–300 MB | 低 | 导入下载内容或重新扫描大型媒体库时更忙。 |
| Sonarr | 200–300 MB | 低 | 导入下载内容或重新扫描大型媒体库时更忙。 |
| Jellyseerr (Seerr) | 190–300 MB | 低 | 大多时候空闲；浏览时查找电影和剧集。 |
| Home Assistant | 300–500 MB | 中 | 取决于你的集成；对大多数家庭来说占用较低。 |
| Immich | 0.8–1.5 GB | 高 | 上传后的缩略图生成和视频转换会用满所有核心，随后恢复平稳。人脸和物体识别保持关闭。 |
| AdGuard Home | 40–100 MB | 低 | 拦截列表越大，占用内存越多。 |
| Eclipse Mosquitto | 5–15 MB（估计） | 低 | 取决于已连接设备和排队的消息。 |
| 邮件 (Stalwart) | 80–200 MB | 低 | 每封邮件的垃圾邮件检查会增加少量占用。 |
| Syncthing | 40–150 MB | 中 | 随需要保持同步的文件数量增长。扫描和计算新增或变更文件的哈希会让一个核心忙碌一段时间。 |
| Vaultwarden | 30–90 MB | 低 | 空闲约 32 MB；Argon2 登录或保险库同步时短暂上升。 |
| filex | 70–200 MB | 中 | 空闲约 70 MB。大文件上传后，为搜索建立索引和生成缩略图会让一个核心忙碌一段时间。 |
| Minecraft (Paper) | 最高 1 GB 堆内存 + Java 开销 | 高 | 生成世界会提高 CPU 占用。Java 堆内存默认 1 GB，可在服务器设置中更改。 |
| n8n | 400–650 MB | 中 | 空闲约 400 MB；运行工作流和代码节点时上升。 |
| Romm | 450–800 MB | 中 | MariaDB 和 Python 进程常驻；刮削新媒体库会让一个核心忙碌一段时间。 |
| Fireshare | 200–400 MB | 中 | 空闲约 200 MB；上传后生成缩略图和转码预览会让一个核心忙碌一段时间。 |
| OpenTubeX Sync | 20–40 MB | 低 | 空闲约 21 MB；同步时会短暂占用少量 CPU。 |
| YTPTube | 150–400 MB（估计） | 中 | 两次下载之间大多空闲；用 ffmpeg 下载、合并和转换时会在处理视频期间占满一个核心。 |
| opencode | 200–500 MB（估计） | 中 | 两次请求之间大多空闲；智能体构建或索引项目、运行命令时，CPU 和内存占用会上升。 |

Homedroid 本身约占 75 MB。经验上，3 GB RAM 的手机可以舒适地运行文件服务器、
Jellyfin、qBittorrent 和几个小型服务。加上整套媒体自动化服务则需要 4 GB；
Immich 或本地 AI 模型需要 6 GB 或更多。内存不足时 Android 会关闭后台应用，
所以要留出一些余量。

## 手机应用与控制面板

<p>
  <img src="docs/screenshots/phone-main.png" width="210" alt="带服务器状态的 Homedroid Material 3 手机概览">
  <img src="docs/screenshots/phone-apps.png" width="210" alt="带安装和更新控件的 Homedroid 应用库">
  <img src="docs/screenshots/phone-settings.png" width="210" alt="OLED 黑色主题下的 Homedroid 设置">
</p>

手机应用在 Android 12+ 上会跟随壁纸颜色，也可使用浅色、深色和 OLED 黑色主题。
空闲的概览页可以变成暗淡、缓慢漂移的时钟。应用锁用 PIN 或生物识别保护手机界面。

**语言。** 手机应用默认以英文启动。其概览、设置、公共界面元素和应用锁界面也提供
巴西葡萄牙语、阿拉伯语、繁体中文（台湾）、简体中文、西班牙语和俄语。阿拉伯语使用从右到左的布局。选择
**设置 → 语言**可切换语言或跟随手机。英文是源语言目录，也是回退语言。Direct Share 直接分享、模块搜索、部分模块对话框、电池守护和红外发射器页面、设置中的诊断卡片，以及
“仅在内存中保留日志”设置，会跟随浏览器语言，提供英文、巴西葡萄牙语、阿拉伯语、俄语和简体中文；控制面板的其余内容通过运行时翻译层提供简体中文（见 [docs/i18n.md](docs/i18n.md)）。
应用库、小组件内容和应用内帮助的大部分内容仍为英文。网站提供英文、巴西葡萄牙语和俄语路由；[繁体中文 README](README.zh-TW.md) 和本简体中文 README 介绍了已发布的手机应用翻译
及其当前限制。
网站首页、常见问题和社区画廊可通过语言选择器以英文、巴西葡萄牙语和俄语查看。
覆盖范围和翻译规则见 [docs/i18n.md](docs/i18n.md)。

控制面板内置在 APK 中，因此在局域网内无需互联网即可使用。可选择侧边栏、窄侧栏、
顶栏、分屏、专注或自助终端模式；选择主题并排列概览小组件。用 Ctrl/Cmd+K 在页面间跳转。

每个菜单也有自己的地址。在手机上长按菜单项（或在电脑上右键点击），选择
**复制直接链接**，即可单独收藏该页面，例如 `http://<phone-ip>:8800/ai` 或
`http://<phone-ip>:8800/files`。直接链接只打开该菜单，并提供**打开控制面板**
以返回完整控制面板；与主地址一样，它会要求输入控制面板密码。MCP 为 AI 客户端保留
`/mcp`，因此没有直接链接。

### 查看密码

在控制面板的**设置 → 查看密码**，或手机应用的**设置 → 访问 → 查看密码**中，设置一个可选的第二个只读密码。用它登录的人会看到**仅查看**徽标，只能查看概览、模块和部署页面，其他一概不行：手机会以 403 拒绝其他所有请求（没有终端、文件、日志、AI、MCP、集群，也不能做任何更改），并隐藏生成的登录信息、连接详情、密钥和令牌。它需要 12–128 个字符，必须与控制面板密码不同，只以加盐哈希形式存储，与控制面板密码共用尝试次数限制，设置或移除它都会退出查看者。脚本不能把它用作 Bearer 令牌。

### Direct Share 直接分享

在每台设备上打开**文件与数据 → Direct Share 直接分享**，或直接访问
`http://<phone-ip>:8800/share/`。该页面会列出同一局域网内打开了此页面的其他浏览器。
选择一台设备，选择最多 32 个文件，让接收方一次性接受这一批文件。局域网设备列表
不需要控制面板密码。

手机负责交换连接建立消息。WebRTC 通过加密、可靠的通道在浏览器之间直接发送文件数据。
在普通 HTTP 地址下，浏览器无法验证分享页面或其他设备的身份。请在可信网络上使用 HTTP。
也可以通过可信的 HTTPS 反向代理，或控制面板的私有 Tailscale HTTPS 地址打开该页面。
在 iPhone 或 iPad 上传输大文件时，请在两台设备的 Safari 中打开该 HTTPS 地址，
并保持页面开启。Safari 会先接收到临时浏览器存储中，然后为每个文件提供下载。
请在清理下载内容之前保存文件。最大文件大小由 Safari 的存储配额和设备可用空间决定。
不支持磁盘存储的浏览器每次传输最多可接收 128 MiB。

<p>
  <img src="docs/screenshots/dashboard-overview-light.png" width="440" alt="顶栏布局和浅色主题下的 Homedroid 网页控制面板">
  <img src="docs/screenshots/dashboard-customize.png" width="440" alt="用于设置主题、字体和布局的控制面板自定义面板">
</p>

控制面板包含域名、数据库、MCP、邮件以及 Desktop 与 MacroPads 等页面：

<p>
  <img src="docs/screenshots/dashboard-domains-dark.png" width="440" alt="带验证功能的 Homedroid 自定义域名页面">
  <img src="docs/screenshots/dashboard-desktop-dark.png" width="440" alt="带面板编辑器的 Homedroid Desktop 与 MacroPads 页面">
</p>

[观看当前的手机与控制面板短录像](https://homedroid.seltiv.com/#tour)。
[较旧的 0.9.4 演示视频](https://github.com/sudiptacmd/homedroid/releases/download/v0.9.4-beta/homedroid-walkthrough.mp4)
仍演示了媒体、存储、AI 和集群，但其界面早于本版本。

## Dock 模式

<img src="docs/screenshots/phone-dock.png" width="900" alt="Homedroid Dock 模式：带服务器、电池、CPU 和内存磁贴的 Android 待机时钟">

服务器手机在充电时可以当作时钟。从五种表盘中选择一种，并添加服务器状态、电池、
CPU、内存、存储、网络、运行时长、Tailscale 或下一个闹钟等磁贴。
可在床边使用红色夜间模式，在充电时自动打开，或将其设为 Android 的屏幕保护程序。

OLED 养护包括像素偏移、时钟/磁贴互换、调暗和熄屏时段。它能减少静态显示的暴露，
但不保证防止烧屏。重新设计的状态小组件有四种尺寸，另一个独立的时钟小组件可打开 Dock 模式。
[Dock 模式与电池养护](https://homedroid.seltiv.com/dock/)。

## MacroPads：为电脑打造自定义按钮

<img src="docs/screenshots/phone-macropads.png" width="240" alt="带自定义媒体键和快捷方式的 MacroPads Android 直播控制台替代方案">

打开**工具 → MacroPads**。长按按钮可设置热键、媒体键、文本、应用、URL、
鼠标动作或命令。创建配置文件和页面，更改图标和颜色，或将桌面动作串联成序列。
网格范围从 2×2 到 6×8。导入/导出 JSON 可备份你的面板。用背景色、渐变或照片、
自己的字体、按键圆角和发光效果，以及 88 个图标或自己的图片重新设计面板。

点按电脑图标，用六位代码与 Homedroid Desktop 配对。代码有效期为五分钟；
最多可配对八台电脑。配套程序保持连接，并确认每个动作。
**在电脑上启用“允许命令”之前，命令会被拒绝。** 手机端的 HTTP
按钮可以调用 Home Assistant webhook；示例在配置之前处于禁用状态。

切换按钮的颜色只是本地反馈，并非电脑实测的静音/播放状态。
预置快捷方式可能需要根据你的操作系统和应用进行修改。
[MacroPads 编辑、配对与动作指南](docs/guides/macropads.md)。

## Homedroid Desktop

把旧安卓手机当作无线摄像头，并通过同一个配套程序运行 MacroPads 动作。
电脑连接手机的 8800 端口。请在可信局域网中配对，或使用 Tailscale；普通
HTTP 不会加密令牌或视频。

```sh
homedroid-desktop pair 192.168.1.20 123456
homedroid-desktop webcam --camera back --size 1280x720 --fps 30
homedroid-desktop run       # MacroPads without webcam
homedroid-desktop status
```

- **Linux：** v4l2loopback 将摄像头暴露给桌面应用。没有该模块时，预览和
  网络流仍可使用。MacroPads 在 X11 上使用 XTEST，在 Wayland 上使用 uinput；uinput 需要
  设备权限。
- **Windows 11：** 虚拟摄像头（测试版）。将 DLL 放在可执行文件旁，并以管理员身份
  运行一次 `homedroid-desktop.exe install-camera`。之后 Windows 应用中会出现
  “Homedroid Camera”，提供 1280x720、30 fps 的 NV12、YUY2 和 RGB32。
  已在 Windows 11 上通过 WinRT、Media Foundation 和 DirectShow 测试；尚未在 Teams 或 Zoom 本身中试用。
- **macOS 和 Windows 10：** 将 `http://127.0.0.1:8891/stream` 添加到 OBS，并启动 OBS Virtual Camera。
  不提供已签名的 macOS 摄像头扩展。macOS 输入需要辅助功能权限，
  且仍为实验性功能，未在硬件上测试。

请先在手机上启用 Desktop 摄像头访问。每部手机只有一个视频流；启动摄像头前请停止 IPCam，
因为两者会独占摄像头。摄像头会选择接近的受支持分辨率和帧率。
摄像头面板可设置缩放、手电筒、对焦（点按预览画面对焦）、曝光、白平衡、旋转
和镜像，只显示手机支持的选项，并可保存预设。
[下载表格](#homedroid-desktop-下载) · [完整的 Desktop 说明](desktop/README.md)。
## 把 U 盘和 SD 卡当作 NAS

连接 USB OTG 存储设备，或插入 microSD 卡。**文件**会在手机存储旁边显示它：
可以上传文件夹、串流播放媒体、预览图片/PDF，也可以把文件夹下载为 ZIP。SFTP 会在
`/storage/<volume-id>` 下公开可访问的存储卷，供 sshfs、rclone、WinSCP 或 Cyberduck 使用。

可以为每个应用单独选择存储位置。媒体可以放在可移动存储上；设置和数据库则留在内部存储，
因为可移动存储设备通常是 FAT32 或 exFAT 格式。在 Android 11 及更高版本上，授予
“所有文件访问权限”后，可以使用一个可见的 `Homedroid/<name>` 文件夹。在 Android 10 上，
可移动存储上属于应用的文件夹会在卸载 Homedroid 时被删除。选择器会说明这一限制。
FAT32 无法存放超过 4 GB 的文件。如果某个存储设备消失，应用会等待它重新出现，
而不是把文件写到意想不到的地方。

从**模块**安装 **Syncthing**，即可在手机与你的电脑或其他手机之间通过加密的点对点连接
直接同步文件夹，无需云账户。用 Syncthing 卡片上显示的生成登录信息，在 8384 端口打开它的
网页界面，并通过**操作 → 显示 ID** 配对设备。新文件夹默认位于**同步文件夹**中
（可以移到 SD 卡或 U 盘，对于 FAT32/exFAT 会忽略权限）；同步流量使用 22000 端口，
本地发现使用 UDP 21027 端口。

从**模块**安装 **filex**，即可把手机上的文件分享给其他人：带 PIN 码、有效期和下载次数
限制的链接、供无账户用户使用的文件请求，以及带按文件夹访问权限的个人账户。用控制面板
filex 卡片**连接详情**中的初始登录信息，在 5212 端口打开它的网页界面，并在首次登录后
修改该密码。分享链接基于 filex 的公开地址生成：在 filex 的**管理 → 设置 → 通用 →
公开地址**中，设置手机的 Wi-Fi 地址或你的隧道地址。在设置之前，你复制的链接会使用你
打开 filex 时所用的地址，而 filex 通过邮件发送的链接会指向 `localhost`。同一批文件还会
通过 WebDAV 挂载在 `/dav/Files/`（可供 rclone、Cyberduck 或电脑的文件管理器使用）。
它的**文件**文件夹可以移到 SD 卡或 U 盘。WebDAV 每次请求都会发送密码，因此请在
可信网络上使用，或通过加密隧道使用。
## Minecraft Java 版

在 64 位手机上安装 **Minecraft (Paper)**，即可运行 Java 版服务器。选择任意 Paper 版本
（`1.17.1` 或更高版本；Homedroid 会自动安装 Java 17、21 或 25），在模块卡片上接受
[Minecraft 的 EULA](https://aka.ms/MinecraftEULA)（或在**文件**下的 **Minecraft** 文件夹中
设置 `eula=true`），然后用版本匹配的 Java 版客户端连接手机的 25565 TCP 端口。更换版本时，
世界和 `server.properties` 都会保持不变。内存、玩家上限、在线验证和服务器名称都可以在
模块卡片上设置；默认 Java 堆内存为 1 GB。默认设置保持简单，设置对话框底部有一个可折叠的
**高级**下拉区，里面有性能预设（**Low-RAM** 或 **Balanced**）和实时负载仪表、视距与
模拟距离、下界、网络压缩、垃圾回收器和实体密度、可选的材质包（可一键移除），以及
上传、启用/停用或删除 Paper `.jar` 插件的功能。Paper 可以运行 Bukkit、Spigot 和 Paper 的
`.jar` 插件以及世界数据包；Forge 和 Fabric 模组需要带模组的客户端，不受支持。

## 工作流自动化（n8n）

在 64 位手机上安装 **n8n**，即可构建连接 Webhook、API 和定时任务的可视化工作流。
Homedroid 会在开放 5678 端口之前预置所有者账户：从 n8n 卡片的**连接详情**（或手机应用中的
**管理**）获取初始登录信息（`admin@homedroid.local` 和生成的密码），登录后在
**设置 → 个人**中修改它。请在可信网络上使用 n8n，或通过**域名**或隧道以 HTTPS 对外提供
服务，用于公开 Webhook 和 OAuth 回调。

## 复古游戏（Romm）与视频片段（Fireshare）

在 64 位手机上安装 **Romm**，即可管理带封面图和元数据的 ROM 游戏库。它会在应用旁运行
MariaDB 和一个缓存，因此请预留约 2 GB 空间，并参考上文的内存占用数据。把游戏放进卡片的
**游戏库**文件夹（即模块的 `/romm/library`），每个平台一个文件夹，然后从 Romm 开始扫描。
首次访问时会创建管理员账户：没有默认密码，8095 端口只在你的网络内响应。封面图和元数据
提供方（ScreenScraper、RetroAchievements、SteamGridDB、IGDB）都是可选的，在 Romm 内部配置。

在 64 位手机上安装 **Fireshare**，即可把游戏片段和视频以画廊形式分享，并生成公开链接。
把文件放进卡片的**视频库**文件夹（即模块的 `/videos`）；Homedroid 每 15 分钟重新扫描一次
并生成缩略图，因此大型视频库会让手机忙上一阵。用 Fireshare 卡片**连接详情**（或手机应用中的
**管理**）里生成的密码，以 `admin` 登录，并在首次登录后修改密码。分享链接使用你打开
Fireshare 时所用的地址，因此当网络外的人需要这些链接时，请通过**域名**或隧道访问它。
转码保持关闭：文件按原样提供。

## OpenTubeX 同步服务器

安装 **OpenTubeX Sync**，即可在自己的手机上让各设备间的
[OpenTubeX](https://github.com/OpenTubeX/OpenTubeX) 订阅、播放列表、观看历史和设置保持同步。
在 OpenTubeX 中打开**设置 → 账户与同步**，开启同步，把服务器设为手机的 8180 端口地址
（例如 `http://192.168.1.20:8180`），然后注册。OpenTubeX 会在同步数据离开设备之前，
用你的隐私口令对其加密，因此手机只存储加密后的数据集合。任何能访问 8180 端口的人都可以
注册账户：请把它留在你的网络内，或通过**域名**或隧道以 HTTPS 访问，用二维码配对设备也
需要这样做。该服务器会联系两个外部服务：为拒绝已泄露的密码，它会把新密码 SHA-1 哈希的
前五个字符发送给 Have I Been Pwned；它还会对照 YouTube 核查客户端提交的频道和视频详情。
账户数据库保存在模块的数据文件夹中。当更新带来数据库变更时，服务器会先把数据库复制为
旁边的 `db.sqlite.pre-migration-<version>`。

## YouTube 和其他视频下载（YTPTube）

在 64 位手机上安装 **YTPTube**，即可获得 [yt-dlp](https://github.com/yt-dlp/yt-dlp) 的 Web 界面：粘贴链接、选择预设、安排频道或播放列表任务，并观看或下载结果。在手机的 8480 端口打开它（例如 `http://192.168.1.20:8480`）。第一个打开它的人会创建管理员账户，所以请在安装后立即完成；卡片会一直提示，直到你关闭该提示。下载文件保存在 **Downloads** 文件夹中，你可以在“存储”下将其移到 U 盘或 SD 卡；设置和历史数据库保留在模块的数据文件夹中。YTPTube 运行其固定镜像中捆绑的 yt-dlp，启动时绝不会获取更新的版本，因此离线也能启动，且只运行目录中固定的代码。站点经常变化，所以 yt-dlp 的修复会在 Homedroid 固定更新的 YTPTube 镜像时到来：卡片显示更新时按下**更新**。Homedroid 按摘要固定镜像并离线校验，因此**已是最新**表示镜像与目录一致，而不是 yt-dlp 是最新发布版。两个上游功能为保持轻量而关闭：捆绑的 YouTube 令牌助手和控制台。需要该助手的 YouTube 下载可能会失败，这是 yt-dlp 的选择，不是 Homedroid 的设置。管理员可以传递任何 yt-dlp 选项，包括运行命令的选项，所以请使用强密码，并将模块保留在你的网络内，或通过**域名**或隧道以 HTTPS 访问。YTPTube 只联系你下载的站点；它本身不会检查更新。

## AI 编程智能体（opencode）

在 64 位手机上安装 **opencode**，即可使用带 Web 界面的 [opencode](https://github.com/anomalyco/opencode) 编程智能体。**它会编辑手机上的文件、运行命令，并将你的代码发送给你配置的 AI 提供商**，所以请把对它的访问当作手机上的 shell 来对待。

Homedroid 在模块页面前没有登录代理，所以 opencode 自己的密码就是锁：它的服务器会拒绝所有没有密码的请求。Homedroid 在安装时生成一个长随机密码（以 `opencode` 身份登录；密码在“连接详情”下，需要先登录控制面板），并将其保存在模块设置和日志之外。服务器也只监听 `127.0.0.1`，卡片上没有“打开”按钮，因此局域网上的任何设备都无法直接访问它。仅回环并不是边界：Tailscale、隧道和手机上的其他应用也能访问 `127.0.0.1`，这正是密码重要的原因。通过 Tailscale 卡片的**应用 HTTPS 地址**访问它，并将 opencode 设为 **Tailnet**，或通过私有域名访问，切勿设为**公开**（Funnel）。

Web 界面在首次使用时会要求提供提供商和密钥；密钥保留在模块的数据文件夹中。Homedroid 关闭了 opencode 的免费托管模型（因此在你添加提供商之前不会向任何地方发送内容）、会话分享、自动更新和定时自动化。opencode 仍会从 models.dev 获取模型列表，并与你选择的提供商通信。它的工作文件夹是 **Projects**（`/srv/opencode`），你可以将其移到其他存储位置；那只是它的起始位置，不是沙箱，因为它以模块的 root 用户身份在 Alpine 内运行，可以访问 Alpine 能访问的任何内容。该模块固定一个 opencode 发布版（按 SHA-256 校验），**更新**会安装目录固定的发布版。

## Jellyfin、Immich 与家庭自动化

Jellyfin 和 qBittorrent 共用媒体文件夹。下载完成的内容会出现在 Jellyfin 的 Downloads
媒体库中。再加上 **Prowlarr、Radarr、Sonarr 和 Jellyseerr**，手机就能运行整套 *arr 组合：
点播一部电影或剧集，它就会被找到、下载、重命名，并归入 Jellyfin 的 Movies 或 Shows
媒体库。Homedroid 会替你把这些应用彼此连接，并连接到 qBittorrent 和 Jellyfin。
qBittorrent 的网页界面登录信息（用户 `admin`）在其模块卡片上；这些应用会替你使用它。
参见[媒体自动化指南](docs/guides/media-automation.md)。位于 Cloudflare 验证背后的索引器
见[下文](#cloudflare-验证背后的索引器)。

如需有声书和播客，可在 64 位设备上从**模块**安装 **Audiobookshelf**。在你使用 Homedroid
控制面板或手机应用中 Audiobookshelf 卡片上的**设置登录**创建初始管理员账户之前，
**13378** 端口保持关闭，自定义域名也保持受限；创建之后，Audiobookshelf 会在你的网络上
开放 **13378** 端口。在 Homedroid 控制面板中打开**文件 → 有声书库**，把书籍上传到
`Audiobooks`，每本书一个文件夹。在 Audiobookshelf 中创建一个指向 `/media/Audiobooks` 的
有声书库；如有需要，再创建一个指向 `/media/Podcasts` 的播客库。从 Audiobookshelf
控制面板添加或导入播客订阅源。账户设置、收听进度和元数据会在重启和更新后随模块保留。
媒体库设置和移动客户端见 [Audiobookshelf 文档](https://www.audiobookshelf.org/docs/)。

**硬件转码只在编码侧：**在受支持的情况下，H.264 和 HEVC 会使用手机的 MediaCodec 编码器。
解码、缩放、字幕烧录和 HDR 色调映射仍然使用软件处理。在许诺电影之夜之前，先用你实际
要看的视频在手机上试一试。

Immich 会备份照片和视频，其中机器学习功能（人脸和智能搜索）处于禁用状态。
Home Assistant 支持网络和云端集成；Linux 应用无法访问 USB Zigbee/Z-Wave 无线电设备或蓝牙。
Homedroid 只在 64 位手机上安装 **Home Assistant Core**（Alpine 内的 Python 环境）：
32 位 ARM 没有为其预编译的 Python wheel，因此每个依赖都得在手机上编译。
Home Assistant OS、Supervised 和 Container 需要虚拟机、Docker 或 Supervisor，
未 root 的 Android 应用无法运行这些，因此附加组件不可用。Home Assistant 会为 Core 显示
一条“不支持的安装方式”修复提示；这不会阻止它运行，模块的**更新**按钮会让它保持最新。
IPCam 提供实时画面、抓拍和移动触发的片段。摄像头/麦克风访问必须从手机上启用，
重启后也需要再次启用。

**请立即完成首次访问设置。**Jellyfin、Immich、Home Assistant、Romm 和 Seerr 会让最先
打开它们的人创建管理员账户。在你关闭提示之前，它们的模块卡片会显示一条通知：安装后
打开应用，在你网络上的其他人之前创建好你的账户。Immich 和 Romm 的任务队列（Valkey）
由生成的密码保护，Immich 的数据库在回环地址上也要求该密码，因为手机上的其他应用和
tailnet 流量都能访问 `127.0.0.1`。**Vaultwarden** 启动时关闭开放注册：在 `/admin` 中
邀请你自己的邮箱来创建第一个账户（见[指南](docs/guides/vaultwarden.md)）。
AdGuard Home 的新配置会把每个客户端地址限制为每秒 100 次查询。

从**模块**安装 **Eclipse Mosquitto**，即可用于智能家居消息传递。打开其卡片上的
**连接详情**，或手机应用中的**管理**，获取用户名和生成的密码。在 Home Assistant 的
MQTT 集成或其他 MQTT 客户端中，使用手机的局域网或 Tailscale 地址和 `18830` 端口。
该代理要求身份验证，并在重启后保留保留消息。默认 MQTT 监听器使用明文 TCP，
因此请在可信局域网或加密的 tailnet 上使用。

### Cloudflare 验证背后的索引器

有些索引器会显示 Cloudflare 的“正在检查你的浏览器”页面。在**模块**中开启
**Cloudflare 求解器**：它会用手机自带的 WebView 通过验证，并作为 FlareSolverr 代理
为你连接到 Prowlarr。

- Homedroid 会给每个 Prowlarr 索引器打上 `flaresolverr` 标签，只打一次，因为 Prowlarr 只对
  带标签的索引器使用代理，而且只在站点确实显示验证时才使用。
- 你之后添加的索引器会在约 15 秒内被打上标签。你移除了标签的索引器会保持原样。

> [!IMPORTANT]
> **要添加位于 Cloudflare 验证背后的新索引器？**Prowlarr 会在 Homedroid 能给它打标签之前
> 先测试它，因此第一次**保存**会被拒绝，并提示 “blocked by CloudFlare Protection”。你可以：
> 1. 不做任何修改，再按一次**保存**（这样就能保存），等待约 15 秒后按**测试**；或
> 2. 在第一次保存之前，把 `flaresolverr` 输入表单的**标签**字段，这样第一次测试就能通过。

需要点击的验证，以及直接封锁的站点，仍然会失败。更多内容见
[媒体自动化指南](docs/guides/media-automation.md#cloudflare-solver-indexers-behind-a-cloudflare-check)。

## 网站托管与从 GitHub 部署

<img src="docs/screenshots/dashboard-deploys-dark.png" width="900" alt="Homedroid 部署控制面板，显示构建流水线及其最近的运行记录">

给 Homedroid 一个仓库 URL、分支和端口。按需设置构建/启动命令和环境变量；应用会收到
`$PORT`。构建失败时，上一版本会继续运行。自动部署每五分钟检查一次分支。运行时后端支持
Node.js、Python、Go、PHP、Bun、Deno 和静态网站。

控制面板还有已验证域名和路径路由、DuckDNS/Cloudflare 动态 DNS、防火墙规则和请求日志等
页面。可以使用按部署发放的令牌，从 ZIP/tar 压缩包或 CI 部署。钩子可与 GitHub Actions、
GitLab 和 CircleCI 配合使用；GitHub 推送 Webhook 使用签名验证。
`.homedroid/pipeline.json` 列出构建之后、启动之前的步骤。某个步骤失败会停止部署。
滚动部署和负载均衡面向已配对的集群手机。每个部署都有一个 Pipelines 标签页，
显示运行历史和每一步的耗时。

[部署钩子、压缩包上传与流水线示例](docs/guides/deploy-hooks.md)。
负载均衡已在模拟器上验证，尚未在两台实体手机之间验证。

## 本地 AI、MCP 与数据库

**本地 AI：**在运行 Android 10 或更高版本的 64 位手机上安装 llama.cpp 和 GGUF 模型。
对 CPU 和 GPU 做基准测试，选更快的那个；GPU 支持取决于驱动。可以在本地聊天，或在
`http://<phone-ip>:8090/v1` 暴露带密钥、兼容 OpenAI 的 API。可选的云端提供方和定时
例程可以汇总订阅源、邮件和服务器健康状况。本地推理留在手机上；云端请求会发往你选择的
提供方。

**MCP：**Claude、Cursor 和 VS Code 等助手可以读取状态、日志、部署和文件。`/mcp` 由
单独的令牌保护；它默认关闭。写入工具需要“允许写入”。控制面板智能体后端使用相同的工具，
并把变更留待批准。控制面板的 **MCP** 页面有开关、服务器地址、令牌和审计日志。
[MCP 指南](docs/guides/mcp.md)包含客户端配置。

**数据库：****数据库**页面列出你的应用保存的 SQLite 文件，绘制带外键的关系图，显示数据行，
并提供 SQL 控制台。默认只读；写入需要明确确认，并且在所属应用运行时会被拒绝。旁边还有
一个 JSON 文档存储，位于**文档**下。

<p>
  <img src="docs/screenshots/dashboard-databases-dark.png" width="440" alt="Homedroid 数据库页面，显示带表和外键的 SQLite 关系图">
  <img src="docs/screenshots/dashboard-mcp-dark.png" width="440" alt="Homedroid MCP 页面，显示供 AI 助手使用的服务器地址、令牌和写入访问开关">
</p>
## 你自己的邮件服务器

<img src="docs/screenshots/dashboard-mail-dark.png" width="900" alt="旧安卓手机上 Stalwart 邮件服务器的 Homedroid 邮件页面，附有可复制的 DNS 记录">

从「模块」安装 **邮件服务器（Stalwart）**，然后在控制面板打开**邮件**。向导会询问
你的域名、主机名，以及邮件如何送达手机。之后你会得到 DNS 记录（MX、SPF、DKIM、DMARC），
附复制按钮，还有健康检查、邮箱，以及供手机和电脑邮件应用使用的 IMAP/SMTP 设置。
内存 2 GB 或更少的手机可能吃力；Stalwart 比这里的大多数应用更吃内存。

在家运行邮件经常行不通，而手机改变不了原因。大多数家庭宽带运营商封锁 25 端口。
许多家庭宽带根本没有公网地址（CGNAT），而 Gmail 和 Outlook 要求的反向 DNS
只有运营商能设置。向导提供三条路线：直连、通过 Mailgun 或 Amazon SES 等中继发送，
或通过一台小型 VPS 接收。发送方面，中继是可靠的选择。检查是在手机上运行的，
所以请从其他邮件服务商真发一封邮件来确认。
[邮件服务器指南](docs/guides/mail.md)。

## Wi-Fi 中继

手机无需 root，就能通过自己的 Wi-Fi 网络分享连接。它会创建一个 Wi-Fi Direct 群组，
并在 8282 端口运行 HTTP/HTTPS 代理、8284 端口运行 SOCKS5 代理、8283 端口提供 PAC 文件。
扫描二维码加入该网络，然后把设备的代理设置指向手机，通常是 `192.168.49.1`。

这是代理，不是热点。浏览器和大多数基于系统网络的应用可以工作。游戏、通话、
VPN 客户端，以及任何忽略代理设置的应用都不行。速度只是你宽带速度的一小部分，
因为同一块无线网卡要同时服务两个连接。在**设置 → 服务与连接 → Wi-Fi 中继**开启，
或在控制面板的**模块**中开启。
[Wi-Fi 中继指南](docs/guides/wifi-repeater.md)。

## 网络服务与手机集群

**AdGuard Home** 在 **1053** 端口应答，因为未 root 的安卓应用无法绑定 53 端口。
Homedroid 的 Tailscale 会把 tailnet 的 DNS 53 端口转发给它。把手机设为自定义
名称服务器，并在 Tailscale 中启用「覆盖 DNS 服务器」，或使用支持上游 DNS 端口的路由器。
AdGuard 的界面在 3000 端口。

**电池守护**是为从不离开充电器的手机准备的，长期插电正是电池老化、鼓包的原因。
安卓在没有 root 的情况下无法停止充电，所以把充电器插到智能插座上，并把开关插座的
两个网址交给 Homedroid（Shelly、Tasmota、Home Assistant webhook）。服务器运行时，
手机会在电量达到上限（默认 80%）时请求插座断电，降到下限（30%）时再通电。
只有这两个地址会被访问，且不会跟随重定向。地址里可以带令牌，所以它们只保存在手机上：
控制面板只显示主机名，要修改就重新输入。插座没有应答的请求会每两分钟重复一次，
直到成功为止。如果插座断电后就无法访问，电池仍会耗尽，所以优先选用
你自己网络上的插座。该页面会跟随浏览器语言（英语、巴西葡萄牙语、阿拉伯语、俄语、简体中文）。

**Wake on LAN（网络唤醒）**可以从任何能访问控制面板的地方，向已保存的电脑发送魔术包。
**网络工具**在手机上运行：设备发现、ping、traceroute、DNS、nmap、HTTP 检查、whois，
以及 iperf3/互联网测速。抓包需要 root，因此未包含。

**红外发射器**让带红外发射器的手机（许多小米和一些其他安卓手机）向电视、空调等设备发送红外代码，例如从 Home Assistant 自动化中发送。它默认关闭，仅当手机报告有发射器时才显示为可用；否则其卡片会说明手机没有红外发射器。它只使用 Android 的 `ConsumerIrManager`（普通的 `TRANSMIT_IR` 权限）：不需要 root，本身也不发起网络调用。控制面板的**红外发射器**页面显示发射器的载波频率、发送测试代码，并显示 Home Assistant 代码片段。从脚本和 Home Assistant 中，使用 `Authorization: Bearer <控制面板密码>` 向 `POST /api/ir/transmit` 发送 `{"frequency": 38000, "pattern": [9000, 4500, 560, 560]}`（微秒，开关交替，以开启开头）或 `{"pronto": "0000 006D …"}`（学到的 Pronto 十六进制代码）。`GET /api/ir` 报告可用性和频率范围。请求会严格检查（频率在发射器范围内，或在未报告时为 30–60 kHz；1 到 1024 个值，每个 1 到 1,000,000 微秒；总计最多 2 秒），并逐个发送。该页面会跟随浏览器语言（英语、巴西葡萄牙语、阿拉伯语、俄语、简体中文）。此模块仅通过单元测试和控制面板模拟测试；模拟器没有红外发射器，因此仍需要在带发射器的手机上检查。

**集群 → 添加手机**用配对码把设备配对。在一个控制面板里切换手机、连数据一起迁移应用、
在手机之间直接复制文件，并一起查看所有摄像头。集群流量在 8801 端口使用双向 TLS。
配对的手机可以互相控制，所以要保护好每个控制面板。通用应用故障转移不会自动进行。

<a id="known-limitations"></a>

## 系统要求与限制

- Android 8.0+；推荐使用 64 位手机。Android 7.1 及更旧版本无法安装 APK，会显示“解析软件包时出现问题”。除了媒体文件，也要为应用留出空间：
  Jellyfin 约 420 MB（推荐 2 GB 可用空间）、Immich 约 1.6 GB、Home Assistant 约 900 MB。
  上游软件包变化时，大小也会随之变化。
- Linux 应用使用 proot。系统调用密集的工作，如安装软件包和数据库，会有额外开销。
  这不能替代完整的 Linux 硬件访问。
- 控制面板的 CPU 是 Homedroid 进程的负载。温度是电池温度和热状态，
  外加手机能提供的 CPU 温度。
- 省电功能可能会停止服务器。请按设置指引操作，注意高负载下的发热，并使用健康的电池。
  没有 root，Homedroid 无法添加充电限制。
- 控制面板的本地 HTTP 地址未加密。加密的远程访问见[控制面板 HTTPS](#控制面板-https)。
- 远程访问之所以可行，是因为它停留在用户空间。Tailscale 以
  `--tun=userspace-networking` 运行，所以不需要 root、不需要 VPN 槽位，也不需要 TUN 设备。
  ZeroTier 做不到同样的事：它的服务以 TUN/TAP 接口把网络呈现给宿主机，其手册称，
  除非不打算加入网络，否则必须以 root 运行。安卓只把 TUN 设备交给通过 `VpnService`
  占用手机 VPN 槽位的应用，而 Homedroid 不这样做。Alpine 在 3.17 之后也停止打包
  `zerotier-one`，而 Homedroid 运行 Alpine 3.25，所以 `apk add zerotier-one` 无包可装。
  私有访问请用 Tailscale，公开主机名请用 Cloudflare Tunnel。

手机适合文件、媒体和小型服务。GPIO、USB 无线设备和不受限制的 Linux 系统，
则更适合树莓派。
[旧手机与树莓派对比](https://homedroid.seltiv.com/compare/)。

### 控制面板 HTTPS

`8800` 端口上的控制面板在局域网中使用 HTTP。如果你远程访问 Homedroid，
请使用它的 HTTPS 选项之一，并让原始的控制面板端口远离公共互联网。

- **私有访问：**在 Tailscale 中启用 MagicDNS 和 HTTPS 证书。在 Homedroid 控制面板中，
  打开 Tailscale 模块的**设置**，为控制面板选择**仅限 Tailnet**。从 tailnet 中的设备
  打开那里显示的 HTTPS 地址。
- **通过你自己的主机名访问：**使用控制面板中 **Cloudflare Tunnel** 模块的设置指南。
  在把该主机名用于摄像头等私有服务之前，先配置 Cloudflare Access 策略。

## 工作原理

安卓不会运行从应用存储下载的可执行文件。Homedroid 的原生服务器被打包成 `lib*.so` 文件，
这样安卓就会把它们解压到可执行的原生库路径。Linux 应用在 proot 下的 Alpine 中运行。
容器镜像会被解包，其进程在 proot 下运行；没有 Docker 守护进程。

对于 Jellyfin，一个 FFmpeg 垫片会把硬件编码重定向到使用 MediaCodec 的安卓版 FFmpeg。
其余部分则交给 Jellyfin 自己的 FFmpeg。补丁和构建脚本位于 [`native/`](native/)。
监督进程会处理进程组，这样停止 proot 时不会留下其子服务器。

<img src="docs/architecture.svg" width="900" alt="Homedroid 架构：安卓应用、原生服务、Alpine 应用和网页控制面板">

## 安全

**无遥测。**Homedroid 没有分析、跟踪、崩溃报告或账号，也不会把关于你、你的手机
或你的文件的任何信息发送到任何地方。它只为你使用的功能连接互联网：下载应用和 AI 模型、
你自己的隧道、Tailscale 或动态 DNS、你设置的通知，以及检查 GitHub 的公开版本列表
以获取更新（一个不带任何标识符的普通请求）。它会关闭 Radarr、Sonarr、Prowlarr 和 Syncthing 的使用情况报告。

SSH 只接受公钥。控制面板有生成的密码和会过期的 HttpOnly/SameSite 会话。该密码
也能打开网页终端，所以要像对待 SSH 密钥一样对待它。身份验证尝试有速率限制；
修改密码会撤销会话。

PIN/生物识别应用锁保护手机界面，Android Keystore 加密存储的机密信息。MCP 有自己的
令牌和调用审计日志。Desktop 命令执行需要在本地主动开启。只配对你信任的电脑和集群手机。
其他安卓应用可以访问 localhost，Tailscale、Caddy 和 Cloudflare 的流量也来自 localhost，
所以 qBittorrent 对每个连接都要求登录，包括这部手机本身。它的随机密码在模块卡片上
（也在 `/var/lib/qbittorrent/.homedroid-webui` 中）；`torrent` 辅助工具、Radarr、Sonarr 和
Prowlarr 都会使用它。旧安装会在 qBittorrent 下次更新时获得登录。Radarr、Sonarr 和
Prowlarr 仅在启用 Forms 身份验证且应用没有账号时才创建初始登录。打开控制面板
模块卡片上的**连接详情**，然后登录后在应用设置中修改初始密码。已有的登录保持不变。

见 [0.8.5 安全审查](docs/SECURITY-REVIEW-0.8.5.md)、
[0.9.0 安全审查](docs/SECURITY-REVIEW-0.9.0.md) 和 [Desktop 安全说明](desktop/README.md#security-notes)。

## 构建

需要 JDK 17+、Go 1.23+，以及带 NDK r27+ 的 Android SDK。Linux/macOS 设置辅助脚本会安装
项目本地工具（目前是 JDK 21、SDK 36 和 NDK 30）：

```sh
tools/setup-dev.sh --ndk --go
source tools/dev.sh
native/build-all.sh
./gradlew assembleRelease
adb install app/build/outputs/apk/release/app-arm64-v8a-release.apk
```

在 Windows 上，`tools/dev.ps1` 会选择已安装的项目本地工具。原生构建脚本接受 ABI 参数，
例如 `native/build-ffmpeg.sh arm64-v8a`。要用自己的密钥签名，把
`keystore.properties.example` 复制为 `keystore.properties`；否则本地构建使用调试密钥，
无法更新官方签名的版本。`v1.2.3` 等 CI 标签会发布签名的 APK 和运行时归档；
Desktop 工作流会发布配套归档。

**发布：**下载链接绝不能指向尚不存在的文件，所以文档只在版本完整之后才切换到该版本
（四个 APK、`SHA256SUMS` 和四个 Desktop 归档）。

1. 在发布 PR 中，运行 `node tools/release-docs.mjs 1.0.1 --app`。它只修改应用版本，
   不动任何下载链接。编写 `docs/releases/v1.0.1.md`、更新日志条目和 README 的
   「最新动态」（README 的下载部分仍显示上一个版本）。合并后，推送标签 `v1.0.1`。
2. Release 和 Desktop 工作流构建并上传文件。每个工作流完成时都会启动 Website 和
   Release docs 工作流；网站随后链接到文件齐全的最新版本（在它部署的副本上运行
   `release-docs.mjs --releases ... --any`，不提交任何内容），在此之前一直停留在上一个版本。
3. 最后一个文件上传后，Release docs 会推送分支 `docs/release-v1.0.1`，并打印一个
   打开其拉取请求的链接（见该运行的摘要）。审查并合并它：它会移动 README 和网站的链接、
   标签和日期。工作流无法自己打开该拉取请求，也无法推送到 `main`。在本地，
   `node tools/release-docs.mjs 1.0.1` 做同样的事；GitHub 版本不完整时它会拒绝
   （退出码 3）且不做任何修改。

```sh
./gradlew testDebugUnitTest
node --test tests/*.test.cjs
cd desktop
cargo build --release
cargo test
```

营销网站是 [`site/`](site/) 中的静态 HTML/CSS/JS，由
[GitHub Pages](.github/workflows/pages.yml) 发布在 <https://homedroid.seltiv.com/>。
[网站验证与媒体捕获](tools/marketing/README.md) 不需要 npm 依赖。

## 贡献与反馈

最有用的贡献是在手机上试用并报告发生了什么。请附上型号、Android 版本和诊断报告
（控制面板 → 设置 → 诊断；密码、密钥、令牌、公网 IP 地址、电子邮件和设备 ID 已被移除，
但分享前请先读一遍）。[`tools/bench.py`](tools/bench.py) 可测量你的设备；
模拟器的吞吐量不能证明真实 Wi-Fi 性能。

- 💬 [提问](https://github.com/sudiptacmd/homedroid/discussions/categories/q-a)，或在 [GitHub Discussions](https://github.com/sudiptacmd/homedroid/discussions) 聊天。
- 🐛 [报告错误](https://github.com/sudiptacmd/homedroid/issues/new?template=bug_report.yml)。
- 📱 [分享你的手机](https://github.com/sudiptacmd/homedroid/discussions/categories/phones-benchmarks)。
- 📦 [请求模块](https://github.com/sudiptacmd/homedroid/discussions/categories/module-requests)，或为已有请求投票。
- 💡 [建议功能](https://github.com/sudiptacmd/homedroid/issues/new?template=feature_request.yml)。
- 🌍 [帮助翻译](https://github.com/sudiptacmd/homedroid/discussions/categories/translations)。
- 🛠️ 向 [`apps.json`](app/src/main/assets/apps.json) 添加应用、修复错误或改进文档。
  从 [CONTRIBUTING.md](CONTRIBUTING.md) 开始。

## 致谢与许可证

由 **Sudipta Goswami** 和贡献者构建。Homedroid 和 Homedroid Desktop 是自由软件，
采用 [GNU 通用公共许可证 v3.0](LICENSE)。捆绑组件保留各自的许可证；
见 [THIRD_PARTY.md](THIRD_PARTY.md)。早期的媒体演示使用了 Blender Foundation 的开放电影
（*Sintel*、*Big Buck Bunny*、*Elephants Dream*、*Tears of Steel*），
© Blender Foundation，[CC BY](https://creativecommons.org/licenses/by/3.0/)。
