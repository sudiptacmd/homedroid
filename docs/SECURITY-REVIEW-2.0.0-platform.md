# Homedroid 2.0.0 security review: platform

Source review of the platform changes in `6513bd5..release/2.0` (proot time64 patch, Alpine clock
probe, manifest, app updater, disclosures, dock storage tiles, catalog, secrets and logs). Not a
penetration test; nothing was run on a device.

## Findings

No critical, high or medium findings. No code changes were needed.

| # | Sev | Where | Finding | Status |
|---|-----|-------|---------|--------|
| 1 | Low | MainActivity (exported launcher) | Any app can start it with extra `dev.homedroid.ALLOW_INSTALLS=true`. Effect: Homedroid's own explanation sheet, then (only on the user's tap) Android's "Install unknown apps" page for Homedroid, and it cancels notification id 3. It cannot grant anything or start another action. | Accepted |
| 2 | Low | `.DockSettings` activity-alias (exported) | Lets any app open the dock/settings UI (existing behaviour, needed for the screen-saver gear). Unchanged in 2.0. | Accepted |
| 3 | Low | DockSettings storage tiles | The path is typed on the phone itself. `DockCore.checkPath` refuses relative paths, `.`/`..`, control characters and over 512 characters. A tile only shows label, free and total space from `StatFs`, so the worst case is the size of any filesystem the app uid can stat, and whether a directory exists (error text). No file names or contents are read. Saved paths are re-validated on load (`parseStorageTiles`). | Accepted |
| 4 | Info | Auto-update | `UPDATE_PACKAGES_WITHOUT_USER_ACTION` is a normal permission and only works when Homedroid is installer of record. The unattended path requires SHA256SUMS (`requireSums`), the same signer set (`sameSigners` now also rejects an empty signer set) and no downgrade. The sums and the APK come from the same release, so the checksum is integrity only; the signature check is the real gate. | OK |
| 5 | Info | Catalog | The only 2.0 changes are `after: ["mosquitto"]` on Home Assistant (validated by `tests/apps-update.test.cjs`, no cycles or unknown ids, the wait is bounded at 60 s) and removal of `YTP_BROWSER_CONTROL_ENABLED=false` from YTPTube. Upstream's default for that setting is `False` (`browser_control_enabled: bool = False` in YTPTube `config.py`), so rename/delete in the file browser stays off. | OK |

## 1. proot time64 patch

Reviewed `native/patches/proot-time64-clock.patch` against proot 5.1.107.95 sources.

- ARM EABI only: every hook is under `#if defined(ARCH_ARM_EABI)`, which `arch.h` defines only for
  a 32-bit ARM build (`__ARM_EABI__`). The arm64 and x86 builds do not contain the code. A 32-bit
  proot only traces 32-bit tracees. Numbers 403..423 are therefore only read from r7 of an EABI task.
- Guest memory: exactly 16 bytes are written with `write_data` (process_vm_writev, ptrace POKE
  fallback). The size is a constant and the address is the guest's, so no host memory is touched; an
  invalid guest address returns a negative errno (-EFAULT) as the result, and a partial write is
  not reported as success. No alignment requirement (byte-wise). `clock_getres` with a NULL pointer
  returns 0 without writing, as the kernel does.
- Clock ids: signed 32-bit; only REALTIME, MONOTONIC, MONOTONIC_RAW, the COARSE pair, BOOTTIME and
  TAI are answered. Invalid, negative (dynamic/CPU-time) ids return -ENOSYS, so musl falls back to
  the 32-bit syscall and the kernel returns the proper EINVAL/answer. Host `clock_gettime` errors
  are returned as -errno.
- Other time64 numbers return -ENOSYS (what musl's fallback expects); 415 is unassigned and left
  alone. `clock_settime64` becoming -ENOSYS instead of -EPERM is behaviour only, not a privilege.
- Isolation: no new path translation, no file or fd access, no new capability. The result is the
  host's system-wide time, which the guest could already read through the 32-bit syscalls. The
  syscall is voided with the same `PR_void` plus `SYSARG_RESULT` pattern proot already uses.
  Seccomp path: runs in the SIGSYS handler only for syscalls the outer policy trapped. In
  seccomp mode an outer policy that answers with another errno without trapping is not corrected;
  that is what the probe below detects.
- `native/tests/time64-test.c` covers the classification and encoding (host-side only).

`AlpineClockCore` / `seccompWorks()`: the probe runs `date +%s` as a fixed argv (no user input),
parses the last all-digit line (max 18 chars) and compares it with the host within a day; a failure
only selects the slower plain ptrace mode. It cannot weaken isolation.

## 2. Manifest and entry points

- Exported: MainActivity (launcher), `.DockSettings` alias, DockDream (protected by
  `BIND_DREAM_SERVICE`), StatusWidget and DockClockWidget (APPWIDGET_UPDATE only; they refresh from
  local state and read no extras). Everything else, including ServerService, CameraService,
  UpdateReceiver and ClusterReceiver, is `exported="false"`.
- BootReceiver `exported="false"`: system broadcasts (BOOT_COMPLETED, MY_PACKAGE_REPLACED) are sent
  by the system with its own privileges and are delivered to non-exported receivers, so autostart
  and resume-after-update keep working; the change only stops other apps from sending those
  actions. (Android documentation; needs a device boot to confirm in practice.) The receiver still
  checks the action.
- Backup: `allowBackup="false"` and data extraction rules exclude root, file, database, sharedpref
  and external in both cloud backup and device transfer.
- Permissions: `READ_EXTERNAL_STORAGE` is now `maxSdkVersion=29`; `UPDATE_PACKAGES_WITHOUT_USER_ACTION`
  added (see finding 4).
- `cleartext` stays on as before (LAN services).
- `DisclosureCore` / `MobileUi.disclose` are pure UI: "Continue" runs the existing request, "Not
  now" does nothing. No data leaves the app.
- `POST /api/update/allow-installs`, `/update/settings` are behind the normal login; a viewer
  session is default-deny (`ViewerAccessCore.allowed` allows only listed GETs), and that file did
  not change in 2.0.

## 3. Catalog

All 23 modules pin their images (23 checked: digests or exact version tags, no `:latest`);
`tests/apps-update.test.cjs` passes (8/8). New listeners on 0.0.0.0 in this range: none. Existing
ones (Mosquitto password-only, AdGuard Home, Syncthing, n8n, YTPTube first-run admin) are unchanged.
Node-RED and BrightBean: `git log release/2.0` does not contain them, so they were skipped.

## 4. Secrets and logs

Grepped the 2.0 diff for logging and API output of secrets: `Jobs.line` calls carry names, sizes,
paths and error text only; Tailscale auth key is returned only as `hasAuthKey`, written to a file
that is owner-readable only (existing), passed as `file:`; `loginServer` is validated by
`TailscaleLoginCore.normalize` (https, no userinfo, query or fragment), so it cannot carry
credentials. The update JSON has no tokens. New files: `RootChroot.ensureLauncher` makes the
launcher script world-readable (`setReadable(true,false)`); it is the public asset script and the
root side verifies its SHA-256 before use (see the root review). Backup archives are written to the
user-chosen destination with the default umask; they hold module data, so on shared storage other
apps with All files access can read them (documented limitation of the destination choice, covered
by the backup review).

## Not reviewed

Root features, backups, port forwarding and the dashboard JS (other areas); on-device behaviour of
proot, BootReceiver delivery and the installer flow.
