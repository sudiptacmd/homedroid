# Permissions

Every permission Homedroid declares in `app/src/main/AndroidManifest.xml`, why it is there, which
feature uses it, when Android is asked for it, and how to avoid granting it. Homedroid has no
analytics and no telemetry. Nothing below sends data to Homedroid's authors; where data leaves the
phone, it goes where you configured it (your own network, your own domain, your own Tailscale).

Before Homedroid asks Android for a sensitive permission or special access, it shows its own
explanation first (what it is for, that nothing leaves the phone except where you configured it, and
that you can turn it off). Tap **Continue** to go on to Android's request, or **Not now** to cancel.
The explanations are in `disclosure_*` strings (`DisclosureCore.kt`, `MobileUi.disclose`). They are
shown only while the permission is not already granted.

"Install-time" permissions are granted automatically when you install and have no prompt.

## Sensitive permissions (prompted, with a disclosure first)

| Permission | Why | Feature | When requested | How to avoid it |
| --- | --- | --- | --- | --- |
| `CAMERA` | Capture video. | IP camera (Home screen camera toggle), Desktop webcam (MacroPad screen). | First time you arm the IP camera or enable the Desktop webcam. | Do not use those features. Everything else works without it. |
| `RECORD_AUDIO` | Capture sound for the IP camera stream and motion clips. | IP camera. | Together with `CAMERA` when arming the IP camera. | Do not use the IP camera. Deny it and the camera feature stays off. |
| `FOREGROUND_SERVICE_CAMERA`, `FOREGROUND_SERVICE_MICROPHONE` | Android 14+ requires these types for a service that uses the camera or microphone in the background. | IP camera and Desktop webcam services. | Install-time; no prompt. Only used after you grant `CAMERA` / `RECORD_AUDIO`. | Not needed unless you use those features. |
| `NEARBY_WIFI_DEVICES` (Android 13+), `ACCESS_FINE_LOCATION` and `ACCESS_COARSE_LOCATION` (Android 12 and older only, `maxSdkVersion=32`) | Creating a Wi-Fi Direct group is gated behind these by Android. `NEARBY_WIFI_DEVICES` is declared `neverForLocation`: Homedroid does not derive your location. | Wi-Fi repeater (Settings). | First time you switch the repeater on. | Leave the repeater off. |
| `MANAGE_EXTERNAL_STORAGE` (Android 11+), `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE` (both `maxSdkVersion=29`: Android 11 and newer use All files access only) | Keep module data and media libraries on a USB drive, SD card or shared folder. | Moving a module's storage to another volume; Settings, Storage. | When you pick a volume that needs it, or open Settings, Storage. | Keep everything in the app's own storage; the module's default location needs no access. |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Stops Android from putting the server to sleep while the screen is off. | Always-on server. | When you tap the battery-saver warning on the Home screen or Settings, Background. | Leave battery optimization on; servers may then pause when the phone sleeps. |
| `USE_FULL_SCREEN_INTENT` | Dock mode opens over the lock screen when the phone is plugged in. | Dock mode, "Open when charging". | Android 14+ may need you to allow it in settings; Homedroid asks when you enable "Open when charging". | Do not enable "Open when charging", or use the screen saver option instead. |
| `REQUEST_INSTALL_PACKAGES` | Install a Homedroid update that you start from the dashboard (or upload). By default Android shows its own install prompt (see `UPDATE_PACKAGES_WITHOUT_USER_ACTION` below for the opt-in exception). | Settings, Updates in the web dashboard. | While Android has not allowed "Install unknown apps" for Homedroid, Settings, Updates in the dashboard shows an explanation (it is used only for Homedroid's own updates, checked against `SHA256SUMS` and signed with the same key) and a **Show on the phone** button. The phone then shows Homedroid's disclosure (`disclosure_install_updates_*`) before opening Android's "Install unknown apps" page; if the app is not on screen, a notification carries it. | Update by installing the APK yourself, or through your own store. Never grant "Install unknown apps" to Homedroid and the in-app update stays unavailable. |

## Other permissions

| Permission | Why | Feature | Notes |
| --- | --- | --- | --- |
| `INTERNET` | Servers, dashboard, downloads of modules, the update check against GitHub. | Everything. | No telemetry. Update checks send no device or user identifiers. |
| `UPDATE_PACKAGES_WITHOUT_USER_ACTION` (Android 12+) | Lets Android install a Homedroid update without its confirmation prompt. | Settings, Updates, "Install app updates without asking" (and the optional daily automatic update). | Install-time, no prompt, and it does nothing unless you turn that setting on (off by default); Homedroid only sets `setRequireUserAction(USER_ACTION_NOT_REQUIRED)` on its own updates then. Android applies it only when Homedroid installed the version being replaced (the installer of record) and the update comes from the same signer; otherwise it still asks, and the dashboard says "Confirm the update on the phone". Homedroid never installs a downgrade, an APK signed with a different key, or one that fails the release's `SHA256SUMS`, and the daily automatic update also refuses a release without `SHA256SUMS`. | Leave "Install app updates without asking" off (the default), or install the APK yourself. |
| `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE` | Show the phone's addresses, react to network changes, run the Wi-Fi repeater. | Dashboard, Wi-Fi repeater, cluster. | Install-time. |
| `CHANGE_WIFI_MULTICAST_STATE` | mDNS discovery of other Homedroid phones and Direct Share. | Cluster, Direct Share. | Install-time. |
| `WAKE_LOCK` | Keep the CPU on while servers run. | Always-on server. | Install-time. |
| `USE_BIOMETRIC`, `USE_FINGERPRINT` (Android 9 and older) | Optional fingerprint or face unlock for the app lock. | App lock. | Only used if you turn the lock on. |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` | Run the server as a foreground service with a notification. | Always-on server. | Install-time. |
| `RECEIVE_BOOT_COMPLETED` | Start the server after the phone boots and keep quiet-hours alarms armed across reboots, app updates, clock and time-zone changes. | "Start on boot" and Server schedule. | Install-time; it only starts the server if you left it enabled and not inside a server quiet window, and it does not start anything else. The receiver is not exported and ignores every action except boot completed, package replaced, time set and time-zone changed. |
| `SCHEDULE_EXACT_ALARM` (Android 12+) | Fire scheduled server or module quiet-hours stops and starts on time. | Settings, Server schedule. | Special access on Android 12+; never requested unless you turn on a server schedule. If denied, Homedroid falls back to inexact alarms (`setAndAllowWhileIdle`). |
| `POST_NOTIFICATIONS` | Show the server's status notification and alerts. | Always-on server. | Prompted on Android 13+. No disclosure screen: it only shows Homedroid's own status. |
| `TRANSMIT_IR` | Send infrared codes through the phone's IR blaster. | IR blaster module. | Install-time; has no effect on phones without an IR blaster. |

## Audit notes (2.0)

Every declared permission was checked against the code. Each is still used; none was removed, and the
permissions the project owner chose to keep (camera, microphone, IR, full-screen intent, boot, battery
exemption, install packages, all files access) are unchanged. What changed:

- `READ_EXTERNAL_STORAGE` now has `maxSdkVersion="29"`. `Storage.kt` asks for it only below Android 11
  (together with `WRITE_EXTERNAL_STORAGE`); on Android 11 and newer the app uses `MANAGE_EXTERNAL_STORAGE`.
- `BootReceiver` is `exported="false"`. Boot, package-replaced, time-set and time-zone broadcasts come from the system, which
  can deliver to a non-exported receiver, and the receiver also checks the action.
- Exported components that remain, and why: `MainActivity` (launcher), the `DockSettings` alias (the
  screen saver's settings gear, started by the system), `DockDream` (protected by `BIND_DREAM_SERVICE`) and
  the two app widget providers (called by the launcher; they only handle the app widget actions).
  Everything else (other activities, services, `ScheduleReceiver`, `UpdateReceiver`, `ClusterReceiver`) is `exported="false"`.
- Backups: `allowBackup="false"`, and `data_extraction_rules.xml` excludes every domain (files, databases,
  shared preferences, external) from cloud backup and device transfer, so keys, tokens and `SecretStore`
  contents are never copied off the phone by Android.

## What Homedroid does not request

Homedroid does not ask for contacts, SMS, call log, accessibility, device admin, usage access,
overlay ("draw over other apps"), VPN, or `QUERY_ALL_PACKAGES`. The planned opt-in root features only
call a `su` that you already have installed; Homedroid never ships `su` or an exploit
(see [Google Play Protect](guides/play-protect.md)).

## Revoking a permission later

Settings, Phone & permissions, Permissions opens Android's app-permission screen for Homedroid.
Battery access and storage access have their own rows there. Every feature in the table degrades
to "off" when its permission is missing; nothing else stops working.
