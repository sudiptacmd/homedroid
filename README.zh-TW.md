# Homedroid：讓舊 Android 手機變成家用伺服器

**[English](README.md) | [العربية](README.ar.md) | 繁體中文（台灣）**

[![版本](https://img.shields.io/github/v/release/sudiptacmd/homedroid?include_prereleases&label=release&color=2ea043)](https://github.com/sudiptacmd/homedroid/releases)
[![建置](https://img.shields.io/github/actions/workflow/status/sudiptacmd/homedroid/build.yml?branch=main)](https://github.com/sudiptacmd/homedroid/actions/workflows/build.yml)
[![GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-3ddc84)](LICENSE)
![Android 8+](https://img.shields.io/badge/Android-8%2B-3ddc84)
![免 root](https://img.shields.io/badge/root-not%20needed-00e5ff)

**[官方網站](https://homedroid.seltiv.com/) · [影片指南](https://homedroid.seltiv.com/guides/) · [下載 1.0.0](https://github.com/sudiptacmd/homedroid/releases/tag/v1.0.0) · [桌面伴侶程式](#homedroid-desktop) · [回報問題](https://github.com/sudiptacmd/homedroid/issues/new/choose)**

抽屜裡那支舊手機仍有處理器、相機、Wi-Fi 和儲存空間，不必只用來充電。**Homedroid 能把舊 Android 手機變成自架家用伺服器**：可執行 Jellyfin、USB 隨身碟與 microSD 卡的 NAS、相片備份、網站、區域 AI 和智慧家庭服務。安裝一個 APK、啟動伺服器，再從瀏覽器開啟控制台。**不需要 root 或 Termux。**

從 **0.9.6** 起，手機也能當作桌面伴侶：待機時鐘、MacroPads 按鈕面板，以及無線網路攝影機。Homedroid Desktop 可搭配使用。Homedroid 是由 Sudipta Goswami 製作的自由軟體。

## 適合哪些用途

- **不必讓電腦 24 小時開機的個人檔案伺服器。** 將文件、照片和備份存放於家用 NAS，透過家庭網路存取。
- **讓備用 Android 手機重新派上用場。** 用它分享檔案、執行 Jellyfin 或備份相片。
- **小型團隊的自架工具。** 在辦公室網路中的備用手機上執行輕量內部網站、團隊儀表板和內網頁面。

## 最新消息

**1.0.0** 是第一個正式穩定版。Minecraft（Paper）支援選擇 Paper 版本、自動安裝相符的 Java 執行環境，以及一鍵接受 EULA。此版本也修正部分 ARM64 核心上的 Immich Valkey 重新啟動問題，以及 Syncthing 網頁介面無法載入的問題。詳細內容請見[發行說明](docs/releases/v1.0.0.md)。

**0.9.8.2 beta** 新增 Android 9 支援、filex、Minecraft（Paper）及 Direct Share 批次傳輸；Safari 可透過可信任的 HTTPS 接收大型檔案。此版本也修正 Jellyfin 藝術作品相依性、Arr 應用程式首次登入，以及 Windows 10 伴侶程式啟動問題。詳見[發行說明](docs/releases/v0.9.8.2-beta.md)。

完整版本記錄請見[變更記錄](CHANGELOG.md)。

## 下載

目前版本為 **1.0.0**，需求為 Android 8.0 以上。Android 7 以下的手機安裝 APK 時會出現「There was a problem parsing the package」，這是因為手機版本過舊，並非檔案損毀。大多數較新的手機請選 ARM64；Immich 和本機 LiteRT-LM 需要 64 位元。各 ABI APK 約 50–60 MB，通用版較大。伺服器應用程式與 AI 模型會另外下載。

| 手機 | APK |
|---|---|
| 大多數 64 位元 ARM 手機 | [homedroid-1.0.0-arm64-v8a.apk](https://github.com/sudiptacmd/homedroid/releases/download/v1.0.0/homedroid-1.0.0-arm64-v8a.apk) |
| 舊款 32 位元 ARM 手機 | [homedroid-1.0.0-armeabi-v7a.apk](https://github.com/sudiptacmd/homedroid/releases/download/v1.0.0/homedroid-1.0.0-armeabi-v7a.apk) |
| x86_64 模擬器／相容 Chromebook | [homedroid-1.0.0-x86_64.apk](https://github.com/sudiptacmd/homedroid/releases/download/v1.0.0/homedroid-1.0.0-x86_64.apk) |
| 不確定要選哪個；檔案較大 | [homedroid-1.0.0-universal.apk](https://github.com/sudiptacmd/homedroid/releases/download/v1.0.0/homedroid-1.0.0-universal.apk) |

在手機上開啟 APK，允許瀏覽器或檔案管理員安裝應用程式；也可使用：

```sh
adb install homedroid-1.0.0-arm64-v8a.apk
```

請依 [SHA256SUMS](https://github.com/sudiptacmd/homedroid/releases/download/v1.0.0/SHA256SUMS) 驗證下載檔案。相同簽章的正式版本可直接覆蓋舊版，並保留已安裝的應用程式與資料。

**更新 Homedroid：** 控制台 → 設定 → 應用程式更新。Android 可能會要求你在手機上確認。**更新已安裝的伺服器應用程式：** 在「應用程式」或「模組」中使用該應用程式的「更新」按鈕。

### Homedroid Desktop 下載

桌面伴侶程式是約 1 MB 的 Rust 執行檔（Linux），不需要額外語言執行環境。解壓縮後執行 `homedroid-desktop`（Windows 使用 `homedroid-desktop.exe`）。不帶參數執行時，會在 `http://127.0.0.1:8891` 開啟本機控制頁面。

| 電腦 | 1.0.0 下載 |
|---|---|
| Linux x86_64 | [homedroid-desktop-v1.0.0-linux-x86_64.tar.gz](https://github.com/sudiptacmd/homedroid/releases/download/v1.0.0/homedroid-desktop-v1.0.0-linux-x86_64.tar.gz) |
| Linux ARM64 | [homedroid-desktop-v1.0.0-linux-aarch64.tar.gz](https://github.com/sudiptacmd/homedroid/releases/download/v1.0.0/homedroid-desktop-v1.0.0-linux-aarch64.tar.gz) |
| Windows x86_64 | [homedroid-desktop-v1.0.0-windows-x86_64.zip](https://github.com/sudiptacmd/homedroid/releases/download/v1.0.0/homedroid-desktop-v1.0.0-windows-x86_64.zip) |
| macOS Intel 與 Apple Silicon | [homedroid-desktop-v1.0.0-macos-universal.tar.gz](https://github.com/sudiptacmd/homedroid/releases/download/v1.0.0/homedroid-desktop-v1.0.0-macos-universal.tar.gz) |

[所有版本](https://github.com/sudiptacmd/homedroid/releases) · [桌面版設定與權限](desktop/README.md) · [桌面版通訊協定](docs/desktop-protocol.md)

## 開始使用

1. 安裝 APK 並開啟 Homedroid。
2. 點選 **啟動伺服器**。複製控制台網址，例如 `http://192.168.1.20:8800`。控制台登入密碼可在「控制台登入」中查看。
3. 允許 Homedroid 在背景執行：**設定 → 電池設定 → 允許**。Samsung 手機可將 Homedroid 加入「永不休眠的應用程式」。請依應用程式中的 Android 12 以上程序數量限制指引操作。
4. 在同一個可信任網路的瀏覽器開啟該網址，或在手機上點選 **開啟控制台**，再安裝需要的模組。
5. 若要使用 SSH，請在 **設定 → SSH 公開金鑰** 加入公開金鑰（例如 `~/.ssh/id_ed25519.pub`）。
6. 保持手機通風。若製造商提供充電上限設定，建議啟用。請勿讓損壞或膨脹的電池繼續供電。

```sh
ssh -p 8022 <phone-ip>                     # shell；輸入 `alpine` 可進入 Alpine Linux
sftp -P 8022 <phone-ip>                    # 檔案傳輸；將網站放入 www/
ssh -p 8022 <phone-ip> torrent 'magnet:?…' # 下載到 Media/Downloads
ssh -p 8022 <phone-ip> torrent list        # 查看進度
```

若要使用內建模組以外的 Linux 工具，請參考 [Alpine 套件指南](https://homedroid.seltiv.com/guides/alpine-packages/)。若 Alpine 解壓縮後模組安裝失敗，請開啟新的 Terminal 或 SSH 工作階段，執行 `PROOT_VERBOSE=2 alpine` 以查看 PRoot 啟動 Alpine Shell 時的錯誤。

遠端存取可啟用 **Tailscale** 並依登入連結操作，或設定指向服務本機連接埠的 **Cloudflare Tunnel** 網域。兩者都能在 CGNAT 網路下使用，不必設定路由器連接埠轉送。各模組均附設定指南。區域網路網址使用 HTTP，請只在可信任網路使用，或透過加密通道連線。

## 手機上可執行的服務

| 服務 | 用途 | 預設連接埠 |
|---|---|---|
| 控制台 | 即時狀態、模組、檔案、終端機、設定與更新 | 8800 |
| SSH 與 SFTP | 公開金鑰登入、檔案傳輸與 SSH 連接埠轉送 | 8022，可設定 |
| Caddy | 代管 `~/www` 與網站 | 8080 |
| Jellyfin | 媒體庫；支援透過 MediaCodec 使用手機硬體編碼 | 8096 |
| Immich | 相片／影片備份；已停用機器學習 | 2283 |
| qBittorrent | 將下載內容放入 Jellyfin 共用的 Media 資料夾 | 8081 |
| aria2 | 輕量下載工具，可由 Radarr／Sonarr 透過 RPC 控制 | 6800 |
| Prowlarr | 集中管理 Torrent 索引器，並同步至 Radarr／Sonarr | 9696 |
| Cloudflare solver | 使用手機 WebView 協助通過 Prowlarr 索引器的瀏覽器檢查 | 8191 |
| Radarr／Sonarr | 搜尋、下載並整理電影／電視節目 | 7878／8989 |
| Jellyseerr（Seerr） | 提出電影和節目請求，並傳送給 Radarr／Sonarr | 5055 |
| Home Assistant | 網路與雲端整合 | 8123 |
| IPCam | 即時相機、照片、動態影像、麥克風與語音公告 | 8800 |
| 本機 AI | LiteRT-LM（NPU → GPU → CPU）、聊天、例行工作及 OpenAI 相容 `/v1` API | 8090 |
| AdGuard Home | DNS 過濾、封鎖清單與查詢記錄 | 網頁介面 3000，DNS 1053 |
| Eclipse Mosquitto | Home Assistant 與智慧家庭裝置使用的 MQTT Broker | 18830 |
| 網路工具 | 裝置探索、ping、traceroute、DNS、nmap、HTTP、whois、速度測試 | 8800 |
| Wake on LAN | 對已儲存的電腦傳送 Magic Packet | 8800 |
| IR blaster | 以手機本身的紅外線發射器傳送紅外線碼（限有發射器的手機；預設關閉） | 8800 |
| 叢集 | 配對手機、管理服務，以及透過雙向 TLS 移動檔案／應用程式 | 8801 |
| MCP 伺服器 | 助理工具，使用獨立權杖，預設關閉 | 8800、`/mcp` |
| Stalwart 郵件伺服器 | 自有網域的 SMTP、IMAP、JMAP 與網頁管理介面 | 2525、2587、4650、9930、8825 |
| Syncthing | 手機與電腦之間的點對點資料夾同步，不需雲端帳戶 | 8384、22000、21027 |
| Vaultwarden | 自架 Bitwarden 密碼管理員（[指南](docs/guides/vaultwarden.md)） | 8000 |
| filex | 透過連結、檔案請求和帳戶分享檔案；WebDAV 位於 `/dav/Files/` | 5212 |
| Minecraft（Paper） | 64 位元手機上的 Minecraft Java Edition 伺服器 | TCP 25565 |
| Wi-Fi 訊號延伸器 | Wi-Fi Direct 網路與 HTTP、SOCKS5、PAC Proxy | 8282、8283、8284 |
| Tailscale／Cloudflare Tunnel | 私人或公開遠端存取 | 依服務而異 |

關閉的服務不會繼續執行。前景服務會監控已啟用的程序、在失敗後延遲重試並保存記錄。開機自動啟動為選用功能。

### 資源需求參考

下列數值僅供估算，用來判斷手機是否適合執行模組。記憶體是模組執行時的 RAM 用量；閒置值來自模擬器，其餘數據依專案文件估算。模組大多數時間接近閒置，關閉的模組不會使用資源。實際用量會因裝置和工作負載而異。

| 模組 | 記憶體參考值 | 負載較高時 |
|---|---:|---|
| SSH／SFTP | 約 10 MB | SFTP 傳檔時略增 |
| Caddy 網站代管 | 40–60 MB | 隨網站流量增加 |
| Cloudflare Tunnel | 30–60 MB | 隨通道流量增加 |
| Tailscale | 40–80 MB | 軟體加密大量傳輸時會占用 CPU |
| IPCam | 50–120 MB | 串流或錄影時耗電與發熱增加 |
| LiteRT-LM 本機 AI | 模型大小 + 0.4–1 GB | 依序使用 NPU → GPU → CPU；LFM2.5 1.2B 約需 1.3 GB，Gemma 4 E2B 約需 2.2 GB |
| Jellyfin | 200–450 MB | 軟體轉碼可能使用所有核心 |
| Immich | 0.8–1.5 GB | 上傳後建立縮圖和轉影片會使用多個核心；臉部與物件辨識關閉 |
| Home Assistant | 300–500 MB | 依整合項目而異 |
| Minecraft（Paper） | 最多 1 GB Java Heap，另加 Java 用量 | 產生世界時 CPU 用量較高 |

Homedroid 本身約使用 75 MB。一般來說，3 GB RAM 的手機可舒適執行檔案伺服器、Jellyfin、qBittorrent 和幾項小型服務；整套媒體自動化建議 4 GB；Immich 或本機 AI 建議 6 GB 以上。Android 記憶體不足時會關閉背景應用程式，請預留空間。

## 手機應用程式與網頁控制台

<p>
  <img src="docs/screenshots/phone-main.png" width="210" alt="Homedroid 手機總覽畫面，顯示伺服器狀態">
  <img src="docs/screenshots/phone-apps.png" width="210" alt="Homedroid 應用程式庫及安裝、更新控制項">
  <img src="docs/screenshots/phone-settings.png" width="210" alt="OLED 黑色主題下的 Homedroid 設定畫面">
</p>

Android 12 以上版本可讓手機應用程式配合桌布色彩，也可使用淺色、深色和 OLED 黑色主題。閒置的總覽畫面可切換為緩慢移動的暗色時鐘。應用程式鎖定支援 PIN 碼或生物辨識。

**語言支援：** 手機應用程式預設使用英文。**總覽、設定、共用導覽介面與應用程式鎖定畫面**另有巴西葡萄牙文、阿拉伯文和繁體中文（台灣）翻譯。阿拉伯文介面採用由右至左的版面。請前往 **設定 → 語言** 切換語言，或跟隨手機系統語言。英文是來源目錄和未翻譯內容的預設語言。Direct Share、模組搜尋和部分模組對話框會依瀏覽器語言顯示英文、巴西葡萄牙文或阿拉伯文；控制台大多數頁面、應用程式庫、Widget 內容和應用程式內說明目前仍為英文。網站首頁、FAQ 和社群展示頁提供英文與巴西葡萄牙文路徑，尚無繁體中文網站。翻譯涵蓋範圍及規則詳見 [docs/i18n.md](docs/i18n.md)。

控制台內建於 APK，因此無須網際網路即可在區域網路使用。可選擇側邊欄、導覽軌、頂端工具列、分割、專注或 Kiosk 版面；選擇主題、排列總覽 Widget，並用 Ctrl/Cmd+K 快速切換頁面。

### Direct Share

在 **檔案與資料 → Direct Share** 開啟，或在各裝置直接前往 `http://<phone-ip>:8800/share/`。同一區域網路上開啟此頁的其他瀏覽器會列在清單中。選擇裝置和最多 32 個檔案，接收者只需接受一次即可收取整批檔案。區域網路裝置清單不需要控制台密碼。

手機會交換連線設定訊息；WebRTC 會透過加密且可靠的通道，直接在瀏覽器之間傳送檔案。使用純 HTTP 網址時，瀏覽器無法驗證分享頁面或另一台裝置的身分，請只在可信任網路使用。也可透過可信任的 HTTPS 反向 Proxy 或 Tailscale 私人 HTTPS 網址開啟頁面。若要在 iPhone 或 iPad 傳送大型檔案，請在兩台裝置上使用 Safari 開啟 HTTPS 網址並保持頁面開啟。Safari 會先將檔案存入暫存瀏覽器空間，再逐一提供下載；清除下載記錄前請先保存檔案。容量上限取決於 Safari 儲存配額與裝置可用空間。無磁碟儲存空間的瀏覽器，每次傳輸最多可接收 128 MiB。

### Dock 模式

<img src="docs/screenshots/phone-dock.png" width="900" alt="Homedroid Dock 模式：Android 待機時鐘與伺服器、電池、CPU、記憶體資訊">

充電中的伺服器手機可當作時鐘。五種時鐘樣式可搭配伺服器狀態、電池、CPU、記憶體、儲存空間、網路、運作時間、Tailscale 或下一個鬧鐘 Widget。可使用床邊紅色夜間模式、設定充電時自動開啟，或設為 Android 螢幕保護程式。

OLED 保護功能包括像素位移、時鐘／Widget 輪替、調暗和螢幕關閉時段，可降低靜態畫面造成的累積影響，但不保證完全不會烙印。重新設計的狀態 Widget 提供四種尺寸，另有可開啟 Dock 模式的時鐘 Widget。詳見 [Dock 模式與電池保護](https://homedroid.seltiv.com/dock/)。

### MacroPads：自訂電腦快捷按鈕

<img src="docs/screenshots/phone-macropads.png" width="240" alt="Homedroid MacroPads，以自訂媒體鍵與捷徑控制電腦">

開啟 **工具 → MacroPads**。長按按鈕可設定快速鍵、媒體鍵、文字、應用程式、網址、滑鼠動作或指令。可建立設定檔與頁面、變更圖示與色彩，或將多個桌面操作串成序列。版面格數從 2×2 到 6×8。匯入／匯出 JSON 可備份按鈕配置。還可自訂背景色、漸層或相片、字型、按鈕圓角和發光效果；圖示可選 88 種內建圖示或自備圖片。

點選電腦圖示，以六位數代碼將 Homedroid Desktop 配對。代碼有效五分鐘，最多可配對八台電腦。伴侶程式會保持連線並確認每個操作。**必須先在電腦啟用「允許指令」，程式才會執行指令。** 手機端 HTTP 按鈕可呼叫 Home Assistant Webhook；範例設定預設關閉，需自行設定後才能使用。

切換按鈕的顏色只代表本機操作回饋，不是電腦實際的靜音或播放狀態。起始捷徑可能需要依作業系統和應用程式調整。詳見 [MacroPads 編輯、配對與操作指南](docs/guides/macropads.md)。

## Homedroid Desktop

Homedroid Desktop 可將舊 Android 手機當作無線網路攝影機，也能從電腦執行 MacroPads 操作。電腦會連線至手機的 8800 連接埠。請在可信任的區域網路或 Tailscale 上配對；純 HTTP 不會加密權杖或影片。

```sh
homedroid-desktop pair 192.168.1.20 123456
homedroid-desktop webcam --camera back --size 1280x720 --fps 30
homedroid-desktop run       # 不啟動網路攝影機，只使用 MacroPads
homedroid-desktop status
```

- **Linux：** v4l2loopback 會將網路攝影機提供給桌面應用程式。未安裝此模組時，預覽畫面和網路串流仍可使用。MacroPads 在 X11 使用 XTEST，在 Wayland 使用 uinput；uinput 需要裝置權限。
- **Windows 11：** 虛擬相機仍為 beta。請將 DLL 放在執行檔旁，並以系統管理員身分執行一次 `homedroid-desktop.exe install-camera`。之後 Windows 應用程式會看到「Homedroid Camera」，支援 1280×720、30 fps 的 NV12、YUY2 和 RGB32。已透過 WinRT、Media Foundation 和 DirectShow 在 Windows 11 測試，尚未直接於 Teams 或 Zoom 測試。
- **macOS 與 Windows 10：** 將 `http://127.0.0.1:8891/stream` 加入 OBS，再啟動 OBS Virtual Camera。macOS 版沒有附上已簽署的相機擴充功能。macOS 輸入需要「輔助使用」權限，目前仍屬實驗性功能，且尚未在實體裝置測試。

請先在手機啟用 Desktop 網路攝影機存取權。每支手機一次只能提供一個影像串流；IPCam 會獨占相機，啟動網路攝影機前請先停止 IPCam。相機會選擇接近且受支援的解析度和影格率。「相機」面板可設定縮放、手電筒、對焦（點選預覽畫面）、曝光、白平衡、旋轉和鏡像，也會只顯示手機支援的選項並儲存預設值。

[Desktop 下載表](#homedroid-desktop-下載) · [完整桌面版說明](desktop/README.md)

## USB 隨身碟、SD 卡與 NAS

連接 USB OTG 隨身碟或插入 microSD 卡。「檔案」頁面會在手機儲存空間旁顯示外接裝置，可上傳資料夾、串流媒體、預覽圖片／PDF，並將資料夾下載為 ZIP。SFTP 會在 `/storage/<volume-id>` 提供可存取的磁碟區，適用於 sshfs、rclone、WinSCP 或 Cyberduck。

每個應用程式可分別選擇儲存位置。媒體檔案可放在卸除式儲存裝置；設定和資料庫仍留在內部儲存空間，因為外接磁碟常使用 FAT32 或 exFAT。Android 11 以上版本授予「所有檔案存取權」後，可看到 `Homedroid/<name>` 資料夾。Android 10 上，解除安裝 Homedroid 時，卸除式儲存空間中的應用程式專屬資料夾也會被刪除；檔案選擇器會說明此限制。FAT32 不支援超過 4 GB 的檔案。磁碟中斷時，應用程式會等待磁碟重新連線，不會擅自改寫至其他位置。

可從「模組」安裝 **Syncthing**，透過加密點對點連線直接與電腦或其他手機同步資料夾，不需雲端帳戶。使用 Syncthing 卡片顯示的登入資料開啟 8384 連接埠網頁介面，並透過 **Actions → Show ID** 配對裝置。新資料夾預設位於 **Synced folders**；可移至 SD 卡或 USB 隨身碟（FAT32／exFAT 會忽略權限）。同步使用 22000 連接埠，本機探索使用 UDP 21027。

可安裝 **filex** 與他人分享手機上的檔案：分享連結可設定 PIN、到期時間和下載次數，也可讓未註冊者上傳檔案，或建立具有個別資料夾權限的帳戶。透過控制台 filex 卡片中的 **Connection details** 初始登入 filex 5212 連接埠網頁介面，第一次登入後請變更密碼。連結會使用 filex 的公開網址；請在 filex **Admin → Settings → General → Public address** 設定手機 Wi-Fi 位址或 Tunnel 網址。未設定前，複製的連結會採用你目前開啟 filex 的網址，寄出的郵件連結則會指向 `localhost`。相同檔案也可透過 `/dav/Files/` 使用 WebDAV（rclone、Cyberduck 或電腦檔案管理員）。filex 的 **Files** 資料夾可移至 SD 卡或 USB 隨身碟。WebDAV 每次要求都會傳送密碼，請僅在可信任網路或加密通道使用。

## Minecraft Java Edition

在 64 位元手機安裝 **Minecraft（Paper）**，即可架設 Java Edition 伺服器。可選擇 Paper 版本（1.17.1 或更新版本；Homedroid 會自動安裝 Java 17、21 或 25），在模組卡片接受 [Minecraft EULA](https://aka.ms/MinecraftEULA)（或在「檔案」中的 **Minecraft** 資料夾將 `eula=true`），再以相符的 Java Edition 用戶端連線至手機位址的 TCP 25565 連接埠。切換版本時會保留世界和 `server.properties`。模組卡片可設定記憶體、玩家人數上限、線上驗證和伺服器名稱；Java Heap 預設為 1 GB。

## Jellyfin、Immich 與智慧家庭

Jellyfin 與 qBittorrent 共用 Media 資料夾；完成的下載會顯示於 Jellyfin 的 Downloads 媒體庫。安裝 **Prowlarr、Radarr、Sonarr 和 Jellyseerr** 後，即可使用完整的 *arr 媒體自動化：提出電影或節目請求後，系統會搜尋、下載、重新命名並分類到 Jellyfin 的 Movies 或 Shows 媒體庫。Homedroid 會代為串接這些應用程式、qBittorrent 和 Jellyfin。詳見[媒體自動化指南](docs/guides/media-automation.md)。需要通過 Cloudflare 檢查的索引器請參閱[下方說明](#cloudflare-檢查後方的索引器)。

**硬體轉碼只用於編碼端：** 支援的手機會使用 MediaCodec 編碼 H.264 和 HEVC。解碼、縮放、字幕燒錄及 HDR 色調映射仍使用軟體。請先用實際影片測試手機，再評估播放效果。

Immich 可備份相片和影片，機器學習功能（人臉與智慧搜尋）已停用。Home Assistant 支援網路與雲端整合；Linux 應用程式無法使用 USB Zigbee／Z-Wave 無線電或 Bluetooth。IPCam 提供即時影像、拍攝和動態偵測片段。必須先在手機授予相機／麥克風存取權，手機重新啟動後也需要再次授權。

從「模組」安裝 **Eclipse Mosquitto** 作為智慧家庭訊息 Broker。在其卡片的 **Connection details** 或手機應用程式的 **Manage** 查看使用者名稱和系統產生的密碼。在 Home Assistant MQTT 整合或其他 MQTT 用戶端中，使用手機的區域網路或 Tailscale 位址及連接埠 `18830`。Broker 需要驗證，重新啟動後會保留訊息。預設 MQTT 監聽器使用未加密的 TCP，請只在可信任區域網路或加密 Tailnet 上使用。

### Cloudflare 檢查後方的索引器

部分索引器會顯示 Cloudflare「正在檢查您的瀏覽器」頁面。請在「模組」啟用 **Cloudflare solver**；它會使用手機內建 WebView 通過檢查，並由 Homedroid 自動連接到 Prowlarr，作為 FlareSolverr Proxy。

- Homedroid 會為每個 Prowlarr 索引器加上 `flaresolverr` 標籤（只新增一次）。Prowlarr 只會將 Proxy 用於已標記的索引器，而且只在網站確實出現檢查頁時使用。
- 新增的索引器約 15 秒後會自動加上標籤。若移除某個索引器的標籤，系統會保留你的設定。

> [!IMPORTANT]
> **新增一個位於 Cloudflare 檢查後方的索引器？** Prowlarr 會先測試索引器，Homedroid 尚未來得及加上標籤，因此第一次按 **Save** 可能會顯示「blocked by CloudFlare Protection」並拒絕儲存。你可以：
> 1. 不變更任何內容，再按一次 **Save**（此時會儲存）；等待約 15 秒後按 **Test**；或
> 2. 第一次按 Save 前，先在表單的 **Tags** 欄輸入 `flaresolverr`，即可通過首次測試。

需要點選操作的檢查頁，以及直接封鎖連線的網站，仍可能失敗。詳見[媒體自動化指南](docs/guides/media-automation.md#cloudflare-solver-indexers-behind-a-cloudflare-check)。

## 從 GitHub 代管與部署

<img src="docs/screenshots/dashboard-deploys-dark.png" width="900" alt="Homedroid 部署控制台，顯示建置流程與近期執行紀錄">

提供 Git 儲存庫網址、分支和連接埠。可視需要設定建置／啟動指令及環境變數；應用程式會收到 `$PORT`。建置失敗時會保留前一個版本。自動部署每五分鐘檢查一次分支。執行環境支援 Node.js、Python、Go、PHP、Bun、Deno 和靜態網站。

控制台也提供已驗證網域與路徑路由、DuckDNS／Cloudflare 動態 DNS、防火牆規則和要求記錄。可透過 ZIP／tar 封存檔或 CI 部署，並為每次部署使用獨立權杖。Hook 支援 GitHub Actions、GitLab 和 CircleCI；GitHub Push Webhook 會驗證簽章。`.homedroid/pipeline.json` 可列出建置後、啟動前要執行的步驟；步驟失敗會停止部署。輪替部署與負載平衡可使用已配對的叢集手機。每次部署的 Pipelines 頁籤會顯示執行紀錄與各步驟時間。

詳見[部署 Hook、封存檔上傳與 Pipeline 範例](docs/guides/deploy-hooks.md)。負載平衡已在模擬器驗證，尚未在兩支實體手機上驗證。

## 本機 AI、MCP 與資料庫

**本機 AI：** 在 Android 10 以上的 64 位元手機安裝 LiteRT-LM 和 `.litertlm` 模型（如 Liquid AI LFM2.5 1.2B Instruct）。預設使用固定順序 `NPU → GPU → CPU`（下載 NPU 版本前請先檢查裝置是否支援 NPU）。可在本機聊天，或使用有權杖保護、與 OpenAI API 相容的 `http://<phone-ip>:8090/v1`。選用的雲端服務供應商和排程例行工作可摘要訂閱內容、電子郵件與伺服器狀態。本機推論留在手機上；雲端要求會傳送至你選擇的供應商。

**MCP：** Claude、Cursor 和 VS Code 等助理可讀取狀態、記錄、部署與檔案。`/mcp` 使用獨立權杖保護，預設關閉；寫入工具需啟用「允許寫入」。控制台助理後端使用相同工具，並會在套用變更前等待核准。控制台的 **MCP** 頁面提供切換開關、伺服器網址、權杖與稽核記錄。用戶端設定請見 [MCP 指南](docs/guides/mcp.md)。

**資料庫：** **Databases** 頁面列出應用程式使用的 SQLite 檔案，繪製含外鍵的結構、檢視資料列並提供 SQL 主控台。預設為讀取；寫入需明確確認，且資料庫所屬應用程式執行時會拒絕寫入。旁邊的 **Documents** 提供 JSON 文件儲存。

## 自架郵件伺服器

<img src="docs/screenshots/dashboard-mail-dark.png" width="900" alt="Homedroid 郵件頁面，顯示舊 Android 手機上的 Stalwart 郵件伺服器與可複製 DNS 記錄">

從「模組」安裝 **Mail server（Stalwart）**，再於控制台開啟 **Mail**。設定精靈會詢問網域、主機名稱和郵件如何到達手機；完成後會提供 MX、SPF、DKIM、DMARC DNS 記錄的複製按鈕、健康檢查、信箱，以及手機與電腦郵件應用程式使用的 IMAP／SMTP 設定。RAM 不超過 2 GB 的手機可能難以負荷；Stalwart 比大多數模組需要更多記憶體。

在家中架設郵件常會遇到限制，手機無法解除這些限制。多數家用網路供應商會封鎖連接埠 25；許多網路沒有公用 IP 位址（CGNAT）；Gmail 和 Outlook 需要只有網路供應商能設定的反向 DNS。設定精靈提供三種方式：直接傳送、透過 Mailgun 或 Amazon SES 等 Relay 傳送，或透過小型 VPS 接收。使用 Relay 傳送通常較可靠。健康檢查會從手機執行，請從其他供應商寄出實際郵件測試。詳見[郵件伺服器指南](docs/guides/mail.md)。

## Wi-Fi 訊號延伸器

手機不需 root 即可透過自己的 Wi-Fi 網路分享連線。它會建立 Wi-Fi Direct 群組，並在連接埠 8282 執行 HTTP／HTTPS Proxy、8284 執行 SOCKS5 Proxy，以及在 8283 提供 PAC 檔案。掃描 QR code 加入網路後，在裝置 Proxy 設定中填入手機位址，通常為 `192.168.49.1`。

這是 Proxy，不是 Hotspot。瀏覽器和大多數使用系統網路功能的應用程式可正常使用；遊戲、通話、VPN 用戶端，以及忽略 Proxy 設定的程式則無法使用。因同一個無線電需同時處理兩段連線，速度會低於網路線路本身。請從 **設定 → 服務與連線 → Wi-Fi 訊號延伸器** 或控制台的「模組」啟用。詳見 [Wi-Fi 訊號延伸器指南](docs/guides/wifi-repeater.md)。

## 網路服務與手機叢集

**AdGuard Home** 使用 **1053** 連接埠，因為未 root 的 Android 應用程式無法監聽連接埠 53。Homedroid 的 Tailscale 會將 Tailnet DNS 的 53 連接埠轉送至此服務。可將手機設為自訂名稱伺服器並在 Tailscale 啟用 Override DNS servers，或使用支援上游 DNS 連接埠的路由器。AdGuard 網頁介面使用 3000 連接埠。

**IR blaster** 讓具備紅外線發射器的手機可傳送紅外線碼給電視、冷氣等設備，例如由 Home Assistant 自動化觸發。預設關閉，只有手機回報有發射器時才可使用，否則模組卡片會說明此手機沒有紅外線發射器。它只使用 Android 的 `ConsumerIrManager`（一般的 `TRANSMIT_IR` 權限），不需要 root，也不會自行連線網路。可用 `POST /api/ir/transmit` 搭配 `Authorization: Bearer <控制台密碼>`，內容為 `{"frequency": 38000, "pattern": [9000, 4500, 560, 560]}` 或 `{"pronto": "0000 006D …"}`。目前只經過單元測試與控制台模擬測試，尚未在真正的紅外線硬體上測試。

**Wake on LAN** 可從任何能連到控制台的位置，對已儲存的電腦傳送 Magic Packet。**網路工具**直接在手機上執行裝置探索、ping、traceroute、DNS、nmap、HTTP 檢查、whois 和 iperf3／網際網路速度測試。不包含需要 root 的封包擷取功能。

使用 **叢集 → 新增手機** 並輸入相同代碼配對裝置。可在同一個控制台切換手機、連同資料搬移應用程式、在手機間直接複製檔案，並同時檢視所有相機。叢集流量使用 8801 連接埠和雙向 TLS。配對的手機可以互相控制，請保護每一台手機的控制台。一般應用程式故障轉移不會自動進行。

## 需求與限制

- Android 8.0 以上；建議使用 64 位元手機。Android 7.1 以下無法安裝 APK，並會顯示「There was a problem parsing the package」。除了媒體以外，請預留應用程式空間：Jellyfin 約 420 MB（建議至少剩餘 2 GB）、Immich 約 1.6 GB、Home Assistant 約 900 MB。大小會隨上游套件更新而異。
- Linux 應用程式使用 proot。安裝套件和資料庫等系統呼叫密集工作會有額外負擔，無法取代完整的 Linux 硬體存取。
- 控制台 CPU 數值是 Homedroid 程序的負載。溫度數值包含電池溫度和溫控狀態，部分手機也會提供 CPU 溫度。
- 省電模式可能停止伺服器。請依設定指引操作、在高負載時留意溫度並使用健康電池。Homedroid 不使用 root，無法增加充電上限控制。
- 本機 HTTP 未加密。遠端存取請使用 Tailscale 或 Cloudflare Tunnel。
- 遠端存取在 userspace 執行：Tailscale 使用 `--tun=userspace-networking`，因此不需要 root、VPN 名額或 TUN 裝置。ZeroTier 無法如此運作，它需要把網路呈現為 TUN/TAP 介面，而 Android 只會把 TUN 裝置交給透過 `VpnService` 佔用 VPN 名額的應用程式，Homedroid 不佔用該名額。Alpine 3.18 起也不再收錄 `zerotier-one`，Homedroid 執行的是 Alpine 3.25。請改用 Tailscale 或 Cloudflare Tunnel。

手機適合用於檔案、媒體和小型服務。若需要 GPIO、USB 無線電或不受限制的 Linux 系統，Raspberry Pi 會更合適。比較請見[舊手機與 Raspberry Pi](https://homedroid.seltiv.com/compare/)。

## 運作方式

Android 不允許從應用程式儲存空間直接執行下載的執行檔。Homedroid 將原生伺服器包裝為 `lib*.so` 檔案，讓 Android 解壓縮到可執行的原生程式庫路徑。Linux 應用程式在 Alpine 和 proot 中執行。容器映像會先解開，再由 proot 執行其程序；不包含 Docker Daemon。

Jellyfin 使用 FFmpeg Shim 將硬體編碼轉給 Android 建置的 FFmpeg 和 MediaCodec，其餘工作仍交由 Jellyfin 自帶的 FFmpeg。修補程式和建置腳本位於 [`native/`](native/)。監控服務會管理程序群組，避免停止 proot 後留下子伺服器程序。

## 安全性

**不含遙測。** Homedroid 沒有分析、追蹤、當機回報或帳戶，也不會傳送任何關於你、手機或檔案的資訊。只有在你使用功能時才會連線至網際網路，例如下載應用程式和 AI 模型、使用自己的 Tunnel、Tailscale、動態 DNS、你設定的通知，以及以不含識別碼的純要求檢查 GitHub 公開版本清單。Homedroid 會關閉 Radarr、Sonarr、Prowlarr 和 Syncthing 的使用狀況回報。

SSH 僅接受公開金鑰。控制台使用系統產生的密碼和會過期的 HttpOnly／SameSite 工作階段。該密碼也能開啟網頁終端機，請像 SSH 金鑰一樣妥善保管。登入嘗試有速率限制；變更密碼會撤銷工作階段。

PIN／生物辨識應用程式鎖定可保護手機介面，Android Keystore 會加密已儲存的秘密。MCP 使用獨立權杖與呼叫稽核記錄。桌面指令執行需在本機明確啟用。只配對信任的電腦和叢集手機。其他 Android 應用程式仍能連到 localhost；qBittorrent 的 localhost 驗證例外供 `torrent` 輔助程式及 Radarr、Sonarr、Prowlarr 使用。若這三個應用程式啟用 Forms 驗證且尚未建立帳戶，Homedroid 會建立初始登入資料。登入後請在應用程式設定中變更初始密碼。現有登入資料不會被覆寫。

另見 [0.8.5 安全性檢視](docs/SECURITY-REVIEW-0.8.5.md)、[0.9.0 安全性檢視](docs/SECURITY-REVIEW-0.9.0.md)及[桌面版安全性說明](desktop/README.md#security-notes)。

## 建置

需要 JDK 17 以上、Go 1.23 以上，以及含 NDK r27 以上的 Android SDK。Linux／macOS 設定輔助程式會安裝專案專用工具（目前為 JDK 21、SDK 36 和 NDK 30）：

```sh
tools/setup-dev.sh --ndk --go
source tools/dev.sh
native/build-all.sh
./gradlew assembleRelease
adb install app/build/outputs/apk/release/app-arm64-v8a-release.apk
```

Windows 可使用 `tools/dev.ps1` 選擇已安裝的專案工具。原生建置腳本接受 ABI 參數，例如 `native/build-ffmpeg.sh arm64-v8a`。若要使用自己的簽署金鑰，請將 `keystore.properties.example` 複製為 `keystore.properties`；否則本機建置會使用 Debug 金鑰，無法更新官方簽署版本。CI 推送 `v1.0.0` 等標籤後會發布簽署 APK 與執行環境封存檔；Desktop 工作流程會發布伴侶程式封存檔。

**發行流程：** 下載連結不得指向尚不存在的檔案，因此文件會等發行內容齊全後才切換至新版本。

1. 在發行 PR 中執行 `node tools/release-docs.mjs 1.0.1 --app`。此命令只變更應用程式版本，不會更動任何下載連結。接著撰寫 `docs/releases/v1.0.1.md`、變更記錄項目及 README「最新消息」（下載區仍指向前一版本）。合併後推送 `v1.0.1` 標籤。
2. Release 與 Desktop 工作流程會建置和上傳檔案；完成後各自啟動 Website 與 Release docs 工作流程。網站只連到所有檔案均已上傳的最新版本，完成前仍使用舊版。
3. 最後一個檔案上傳後，Release docs 會推送 `docs/release-v1.0.1` 分支，並在執行摘要列出 PR 連結。請檢查並合併，更新 README 和網站的連結、標籤及日期。工作流程不會自行開啟 PR 或推送至 `main`。本機可執行 `node tools/release-docs.mjs 1.0.1`；若 GitHub 發行尚未完成，命令會以結束碼 3 停止且不作修改。

```sh
./gradlew testDebugUnitTest
node --test tests/*.test.cjs
cd desktop
cargo build --release
cargo test
```

行銷網站使用靜態 HTML／CSS／JS，位於 [`site/`](site/)，並由 [GitHub Pages](.github/workflows/pages.yml) 發布於 <https://homedroid.seltiv.com/>。[網站驗證與媒體擷取工具](tools/marketing/README.md)不需要 npm 相依套件。

## 貢獻與回饋

最有幫助的貢獻是在手機上實際測試並回報結果。請附上手機型號、Android 版本和服務記錄。 [`tools/bench.py`](tools/bench.py) 可測量裝置效能；模擬器速度不能代表實際 Wi-Fi 效能。

- 💬 [提問](https://github.com/sudiptacmd/homedroid/discussions/categories/q-a)或在 [GitHub Discussions](https://github.com/sudiptacmd/homedroid/discussions) 交流
- 🐛 [回報錯誤](https://github.com/sudiptacmd/homedroid/issues/new?template=bug_report.yml)
- 📱 [分享手機資訊](https://github.com/sudiptacmd/homedroid/discussions/categories/phones-benchmarks)
- 📦 [請求新增模組](https://github.com/sudiptacmd/homedroid/discussions/categories/module-requests)，或為現有請求投票
- 💡 [建議功能](https://github.com/sudiptacmd/homedroid/issues/new?template=feature_request.yml)
- 🌍 [協助翻譯](https://github.com/sudiptacmd/homedroid/discussions/categories/translations)
- 🛠️ 將應用程式加入 [`apps.json`](app/src/main/assets/apps.json)、修正錯誤或改善文件。請先閱讀 [CONTRIBUTING.md](CONTRIBUTING.md)。

## 致謝與授權

由 **Sudipta Goswami** 與貢獻者共同製作。Homedroid 和 Homedroid Desktop 是採用 [GNU General Public License v3.0](LICENSE) 授權的自由軟體。內含元件保留各自授權，詳見 [THIRD_PARTY.md](THIRD_PARTY.md)。先前的媒體示範影片使用 Blender Foundation 開放電影（*Sintel*、*Big Buck Bunny*、*Elephants Dream*、*Tears of Steel*），© Blender Foundation，[CC BY](https://creativecommons.org/licenses/by/3.0/)。
