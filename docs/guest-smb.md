# Copying shared files to SMB storage

Open **SMB copies** on the phone’s Overview screen. This option is off by default.

1. Use a trusted Wi-Fi network and a writable SMB share with a named account and password. Disable guest access and limit the account to the destination folder where possible. Create a dedicated subfolder for this phone. Never expose the share to the internet.
2. Create an empty file with the exact name shown on the phone in that subfolder. The name stays the same when the sheet is reopened. This helps detect a missing or different drive. Anyone with access to the share can see the name, so it cannot authenticate a server.
3. Enter a private IPv4 address followed by the share and subfolder, for example `192.168.1.20/Media/Phone`, then enter the named SMB username and password. Guest accounts and blank passwords are rejected. The password is stored encrypted with Android Keystore and passed to rclone in obscured form through the child process environment, not its command arguments or logs.
4. Grant shared storage access and choose **Enable and copy**. Start the Homedroid server. The first run installs rclone through Alpine’s package manager, which needs internet access.
5. Reopen **SMB copies** to check the latest status or turn off future copies. Allow up to 30 seconds for a new run to start.

The server copies shared storage’s Homedroid folder and completed .hdmove archives under Homedroid backups. It skips very recent files, uses a single transfer at a time and retries failures after 15 minutes. A successful run schedules the next check six hours later. Copies require Wi-Fi and the server to be running. Check space on the destination periodically.

Copies preserve the folder layout. Source deletions leave remote files in place. Changed files may overwrite the previous remote version. Use a separate drive or folder for each phone. This feature does not create backups, mount the remote drive, move live libraries, or free phone storage. Configure archive creation separately under Backups.

**Privacy** — Shared archives can contain passwords, personal media and database contents. Share authentication protects them only when guest access is disabled and the SMB server grants access only to trusted accounts. Anyone who can authenticate to the share can read the copied backups. Homedroid does not change the server’s share permissions.
