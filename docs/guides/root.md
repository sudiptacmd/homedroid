# Root features

Extra features for phones rooted with Magisk, KernelSU or APatch. Everything is **off by default**.
Homedroid never roots a phone, never ships an `su` binary, and never runs `su` until you turn on
**Root features** (phone: Settings → Root; dashboard: System → Root). Turning it on makes your root
manager ask whether Homedroid may use root.

Each feature has its own switch. Turning a feature off undoes what it changed; turning the master
switch off undoes every feature first. Root features can only be changed on the phone itself or from
its own dashboard, never by another phone in a cluster, and the read-only viewer login can't see them.

| Feature | What it does | Undone by switching off |
| --- | --- | --- |
| Keep modules alive | Lifts Android 12+'s phantom process limit, adds Homedroid to the battery-optimization allowlist, allows background running and puts the app in the active standby bucket. The dashboard also shows the equivalent `adb` commands for phones without root. | Restores the recorded previous values |
| Standard ports | Redirects ports 80 (web) and 53 (DNS, when AdGuard Home is installed) from the local network to Homedroid's own unprivileged ports with iptables. Never applied to loopback, Tailscale, the Wi-Fi repeater or tethering interfaces. Port 443 needs an HTTPS listener Homedroid doesn't have yet. | Removes its own `HD_PORTS` chains |
| Repeater without a proxy | While the Wi-Fi repeater runs, routes its clients through the phone (forwarding, NAT, policy routing, DNS), so they don't need the proxy settings. Keeps the repeater's "home network" rule. | Removes its chains and routing rules |
| USB disks | Scans USB mass storage (never internal storage) and mounts ext4, f2fs, vfat, exFAT and NTFS partitions inside Homedroid's storage, where they appear as storage volumes for modules. | Syncs and unmounts the disks it mounted |
| CPU power profile | Sets a CPU governor the phone offers. | Restores the previous governors |
| Scheduled reboot | Restarts the phone at a set time and days, only after a minimum uptime (never a reboot loop). Turn on **Start on boot** so the server comes back. | Stops the schedule |
| Run modules with chroot (experimental) | Select trusted modules individually. The initial selection is empty, including after an upgrade. Modules requiring file mounts stay on proot. Runs selected module daemons in a real chroot instead of proot: faster, but **modules then run as real root on the phone**. Modules that need System V IPC, the terminal, installs and deployments stay on proot. Container-image modules stay on proot too unless you turn on "Also run container images in the chroot". A module with several services (Immich, Fireshare) stays on proot as a whole if one of them can't use the chroot. A module whose chroot launch keeps failing falls back to proot. | Modules restart under proot |

Battery guard also gains a **Root** control: instead of switching a smart plug, it stops and resumes
charging through the kernel's charging control (Samsung `batt_slate_mode`, Qualcomm
`input_suspend`/`charging_enabled`, MediaTek `current_cmd` and others). Charging is resumed whenever
the guard, root features or the server stop normally, and the guard writes "charge" first whenever it
starts. If Android kills Homedroid outright while charging is held (force stop, crash) and it isn't
started again, charging stays off until Homedroid starts or the phone reboots.

## Notes

- Root commands run one at a time in one `su` session, so the root manager asks once.
- Features are re-applied when the server starts and whenever its services are reconciled.
- On phones whose root manager runs `su` in a separate mount namespace, disks are mounted inside
  Homedroid's namespace with `nsenter`.
- Chroot mode trades isolation for speed. While it is on, root runs programs from Homedroid's Alpine
  files, and anything that runs as Homedroid (any module, including ones still on proot, a deployment,
  or the SSH user) can change those files. So with chroot mode on, **any compromised module or
  deployment can take over the whole phone**. Leave it off unless you trust everything you run and
  need the performance.
