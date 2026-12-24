# Homedroid Desktop

A small companion program (one static binary, about 1 MB, no runtime, no async framework) that
connects your computer to your Homedroid phone:

- **Webcam**: the phone's camera becomes a webcam. On Linux it feeds a `v4l2loopback` device,
  on Windows 11 a virtual camera (beta), and everywhere it is re-served as an MJPEG
  network camera at `http://127.0.0.1:8891/stream` for OBS and friends.
- **MacroPads**: buttons on the phone press hotkeys, media keys, type text, open files and
  URLs, launch programs and (if you allow it) run commands on the computer.

The computer always connects **to the phone** (plain HTTP on the dashboard port, 8800), so no
firewall prompt is needed on the computer. Use Tailscale if you want it away from home. The wire
format is in [`docs/desktop-protocol.md`](../docs/desktop-protocol.md).

## Install

Download `homedroid-desktop-<version>-<platform>` from the
[GitHub releases](https://github.com/sudiptacmd/homedroid/releases) page (Linux x86_64/aarch64
static, Windows x86_64, macOS universal) and unpack it.

Check what you downloaded before running it. `SHA256SUMS-desktop.txt` in the same release lists
each archive's checksum, and every archive has a signed build provenance from GitHub, which
shows it was built by this repository's Desktop workflow (needs the [GitHub CLI](https://cli.github.com)):

```sh
sha256sum -c --ignore-missing SHA256SUMS-desktop.txt
gh attestation verify homedroid-desktop-*-linux-x86_64.tar.gz --repo sudiptacmd/homedroid
```

On Windows, `Get-FileHash homedroid-desktop-*.zip` gives the checksum to compare. The binaries
themselves are not code-signed (that needs a paid certificate), so Windows SmartScreen and macOS
Gatekeeper still warn on first run; the provenance above is what ties them to this source.

On Linux/macOS:

```sh
tar xf homedroid-desktop-*-linux-x86_64.tar.gz
./homedroid-desktop
```

With no arguments it starts the local control page at <http://127.0.0.1:8891> (and opens it in
your browser) where you can pair, start the webcam, pick camera/size/fps, allow commands, watch
a live preview and see the recent MacroPads actions.

## Pair

On the phone open **Desktop** and tap **Pair a computer**; it shows a 6-digit code valid for five
minutes. Then either use the page above or:

```sh
homedroid-desktop pair 192.168.1.20 123456      # port 8800 is the default
homedroid-desktop run                           # MacroPads
homedroid-desktop webcam --camera back --size 1280x720 --fps 30 --quality 80 [--mirror]
homedroid-desktop status                        # connection, fps, latency, virtual camera
homedroid-desktop unpair                        # forget the pairing on this computer
```

`webcam` and `run --webcam` also run MacroPads and the local page. `--no-browser` stops the page
opening a browser, `--dry-run` validates and logs MacroPads actions without performing them.
Remove the computer on the phone to revoke its token.

Config (token, address, "Allow commands") is a JSON file, mode 0600:
`~/.config/homedroid-desktop/config.json` (`$XDG_CONFIG_HOME` respected), or
`%APPDATA%\Homedroid\desktop.json` on Windows. `"allowCommands": false` and
`"askBeforeCommands": true` by default.

## Linux webcam (v4l2loopback)

Install the kernel module, then create a device:

```sh
# Debian / Ubuntu            sudo apt install v4l2loopback-dkms
# Fedora (RPM Fusion)        sudo dnf install akmod-v4l2loopback
# Arch                       sudo pacman -S v4l2loopback-dkms linux-headers
sudo modprobe v4l2loopback exclusive_caps=1 card_label="Homedroid Camera"
```

To load it at every boot: `echo v4l2loopback | sudo tee /etc/modules-load.d/v4l2loopback.conf`
and `echo 'options v4l2loopback exclusive_caps=1 card_label="Homedroid Camera"' | sudo tee
/etc/modprobe.d/v4l2loopback.conf`. The first loopback device found is used (`--device
/dev/videoN` picks one). Frames are JPEG-decoded on the computer and written as YUYV; when
frames arrive faster than they are consumed only the newest is kept (no queueing). Without the
module the preview and `/stream` still work, and `status` says how to fix it.

## MacroPads input backends

- **X11**: XTEST through a pure-Rust X11 client. Unicode text works by briefly remapping a spare
  keycode.
- **Wayland / no X**: `/dev/uinput` (a virtual keyboard and mouse). Your user needs access:

  ```sh
  sudo modprobe uinput
  echo 'KERNEL=="uinput", SUBSYSTEM=="misc", GROUP="input", MODE="0660"' | sudo tee /etc/udev/rules.d/70-homedroid-input.rules
  sudo udevadm control --reload-rules && sudo udevadm trigger
  sudo usermod -aG input $USER      # then log out and in
  ```

  uinput types ASCII directly; other characters use the GTK/IBus `Ctrl+Shift+U` hex entry.
  `mouse` `move` is relative here (a virtual device cannot know the screen).
- **Windows**: `SendInput` (Unicode text with `KEYEVENTF_UNICODE`, `VK_MEDIA_*`/`VK_VOLUME_*`).
  It cannot type into elevated windows unless Homedroid Desktop is elevated too.
- **macOS**: CoreGraphics events (grant *Accessibility* in System Settings, and again after
  replacing the binary). Media and volume buttons press the hardware media keys, so whatever is
  playing reacts. Pads are written with PC shortcuts and translated on the Mac: Ctrl+… becomes
  Cmd+… (Ctrl+Tab stays, Ctrl+←/→/Backspace become Option+…), Meta+L locks (Ctrl+Cmd+Q),
  Meta alone opens Spotlight, PrintScreen is Cmd+Shift+3, Alt+F4 is Cmd+Q, Alt+Tab is Cmd+Tab.
  Chords that already use Meta (Cmd) are sent as written. A single character key is typed, so
  it works on any layout, including the dead keys of US International.

`mouse` `move` takes absolute screen pixels on X11, Windows and macOS.

## Windows virtual camera (Windows 11, beta)

`homedroid-desktop.exe` plus `homedroid_vcam.dll` (a COM media source for
`MFCreateVirtualCamera`) are in the Windows zip. Keep them in one folder and run **once from an
elevated prompt**:

```bat
homedroid-desktop.exe install-camera
homedroid-desktop.exe webcam
```

"Homedroid Camera (Windows Virtual Camera)" then appears to Windows apps while the webcam runs,
at 1280x720 and 30 fps (scaled and letterboxed). It offers NV12 first and bottom-up RGB32; apps
using DirectShow (such as OBS) also see YUY2 through Windows' bridge. Windows loads the camera
into its Frame Server service, so the companion shares frames through a memory section that only
your account and that service can read. Tested on Windows 11 with WinRT, Media Foundation and
DirectShow clients; not yet tried in Teams or Zoom themselves, so please report problems.
**Windows 10** has no virtual camera API: use the stream URL in OBS and start OBS's own
*Virtual Camera*.

## macOS

macOS only allows virtual cameras that ship as a signed system extension, which this project does
not do. Use `http://127.0.0.1:8891/stream` as a Browser/Media source in OBS and enable
*Start Virtual Camera* there. MacroPads works (see above).

## OBS / any MJPEG consumer

Start the webcam, then add a **Media Source** (untick *Local File*) or **Browser** source with
`http://127.0.0.1:8891/stream`, or open it in VLC/ffplay/a browser `<img>`.

## Security notes

- The local page and `/stream` bind to **127.0.0.1 only**. State-changing requests need a random
  per-run token (embedded in the page) and a matching `Origin`; the page has a strict CSP and
  the Host header is checked.
- The phone token is stored 0600, and only a SHA-256 hash is kept on the phone.
- Traffic to the phone is plain HTTP, like the dashboard. Pair and run on a trusted network or
  over Tailscale.
- `command` and `launch` actions, and `open` of anything other than an `http(s)` web link, are
  refused unless **Allow commands** is enabled locally; the phone cannot change that. With it
  on, each one still asks on this computer first (**Ask on this computer before each one**, on
  by default): a dialog names the phone and what it wants to run, and defaults to Deny. No
  answer within a minute, a request over 1000 characters (too long to show in full), or no
  dialog tool on Linux (`zenity` or `kdialog`; with `kdialog`, pick **Allow** in the list) also
  denies. On Windows the dialog stays open, but an answer after a minute is ignored. While a
  dialog is open the phone's other actions are refused, and the phone itself stops waiting
  after 10 seconds, though an action you allow later still runs. Turn asking off only if
  nobody but you can use the paired phone.
- Keys, text and mouse actions are always allowed, and they can do anything a person at the
  keyboard can, including opening a terminal and typing into it. **Allow commands** does not
  restrict them, so pair only your own phone.
- Everything from the phone is validated (key names, lengths, sizes, nesting, delays) before use;
  malformed input yields a failed acknowledgement, never a panic.

## Build from source

```sh
cd desktop
cargo build --release              # needs a C linker for the host target, e.g. gcc
```

On a machine without a C compiler (static Linux binary):

```sh
rustup target add x86_64-unknown-linux-musl
RUSTFLAGS="-C linker=rust-lld -C link-self-contained=yes" \
  cargo build --release --target x86_64-unknown-linux-musl
```

Windows: `cargo build --release --workspace` (MSVC) produces `homedroid-desktop.exe` and
`homedroid_vcam.dll`. Tests: `cargo test` (parsers, key names, JPEG to YUYV, config, action
validation). `tests/mock_phone.py` is a fake phone for manual end-to-end runs:

```sh
python3 tests/mock_phone.py &                         # pairing code 123456 on 127.0.0.1:18800
homedroid-desktop pair 127.0.0.1:18800 123456
homedroid-desktop webcam --no-browser --dry-run
```

## License

GPL-3.0-only, like the rest of Homedroid.
