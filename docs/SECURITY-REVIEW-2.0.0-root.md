# v2.0.0 security review: root features

Source review of everything root executes: `Root`, `RootShell`, `RootCore`, the seven features (keep-alive, ports,
repeater routing, disks, CPU, reboot, chroot), `chroot-launcher.sh`, the root half of Battery guard, the `/api/root`
route and the dashboard Root page. Not a penetration test; nothing was run on a device.

Threat model: anything running as the app uid (a module, the SSH user, a deployment) can write the app's files dir,
including every `files/root-*.json` state file and the Alpine rootfs. A USB disk's contents are attacker controlled.

## Findings

| # | Severity | Finding | Status |
|---|----------|---------|--------|
| 1 | Medium | Repeater routing created its forwarding marker with `: > file` as root in the app's files dir. A symlink planted there makes root truncate any file the link points to. | Fixed: the link is removed and the marker created with `set -C` (O_EXCL), which never opens through a link. Test runs the real command against a planted symlink. |
| 2 | Medium | Standard ports REDIRECT rules matched any packet from a private source arriving on a non-excluded interface, not only packets addressed to the phone, so forwarded traffic (for example a client behind a tether or repeater whose interface is not in the exclusion list) could be pulled into Homedroid's web and DNS ports, contrary to the documented behaviour. | Fixed: every rule now carries `-m addrtype --dst-type LOCAL` when the kernel has xt_addrtype (probed at apply time; without it only the interface exclusions apply, as before). |
| 3 | Medium | Disks "own" action ran `chmod 770` as root on `<disk>/Homedroid` after a symlink check; the folder is on a disk a module may be able to write, so swapping it for a symlink between check and chmod made root chmod an arbitrary path (chmod follows links). | Fixed: the mode is set at creation (`mkdir -p -m 770`) and chmod is gone; `chown -h` never follows. |
| 4 | Medium | Master switch off: a refresh queued on the root worker behind the revert could run before `rootEnabled` was cleared and open a fresh `su` session with features re-applied. | Fixed: the switch is cleared inside the worker task, right after the revert. |
| 5 | Medium | `POST /api/battery-guard` had no cluster-peer check, so another phone could switch this phone's charging control to root, or change its thresholds while on root control, although `/api/root` refuses peers. | Fixed: peers get 403 when the request or the saved setting is root control. Needs a request-level test on a device or emulator (the handler is Android coupled). |
| 6 | Low | Keep-alive state file (`root-keep-alive.json`) was restored to system settings without validation; values are quoted but arbitrary. | Fixed: `Snapshot.fromJson` rejects anything but the shapes the settings can hold; unit test added. |
| 7 | High (by design) | Chroot feature: daemons run as real root inside the Alpine rootfs, which every app-uid process can write (binaries, `/bin/busybox` run by the probe, libraries). Any code running as the app can therefore obtain root once the feature is on. The launcher itself, its pid files and its install path are root-only under `/data/adb/homedroid` and hash-checked against the APK, so that part is sound. | Accepted: documented trade-off, opt-in, labelled experimental; mitigation would require a root-owned rootfs copy. Do not enable on a phone running untrusted modules. |
| 8 | Low | Chroot `chownCommand` (`find ... -exec chown -h`) follows intermediate directories, so an app-uid race could redirect a chown. | Accepted: only reachable by code that, per finding 7, already has root through the rootfs. |
| 9 | Low | Disks: mount point could be swapped for a symlink between `realDirCheck` and `mount`. The mount happens in the app's own namespace, which the app already controls. | Accepted. |
| 10 | Low | Battery guard cannot resume charging if the app process is killed while charging is held off (no code runs). The log tells the user to replug; a kernel watchdog is not available. | Accepted. Stop, disable, switch to plug and master-off paths all resume charging first (checked). |
| 11 | Low | Repeater marker could be created by an app-uid process to make revert write `0` to `ip_forward`. | Accepted: nuisance only. |

## Reviewed and found sound

- Every shell interpolation of a variable value uses `RootCore.quote` or a strict regex (interface names, UUIDs, tables,
  governors, policy names, package names, hashes, IPv4 addresses). The `su` command wraps arguments with `quote`.
- Chroot launcher: root-owned, SHA-256 verified before install, pid files and `--stop`/`--sweep` only read root-only
  files and signal processes by recorded mount namespace inode (never the system's or init's), mounts are made
  private and verified before any bind, bind targets must resolve inside the rootfs.
- Disks: only `sdX` devices below a `/usb` sysfs path, UUIDs validated before use in a path, `nosuid,nodev,noexec`,
  `context=` fixed, unmount only of `<files>/disks/<uuid>`, own never follows links.
- Ports/repeater: loopback, Tailscale and tether interfaces excluded; REDIRECT cannot reach loopback-only listeners;
  repeater rules are limited to the group interface and subnet, own chains, own `ip rule` priorities, revert complete.
- `/api/root`: POST refused for peers; viewers only reach read-only GETs; no `su` is started when the master switch is off.
- Dashboard Root page: every server value (disk labels, UUIDs, module names, details) goes through `esc` with
  `translate="no"`.

## Not reviewed

Android runtime behaviour (su managers, SELinux, iptables on real kernels), Battery guard plug (non-root) code.
