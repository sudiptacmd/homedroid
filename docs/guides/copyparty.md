# copyparty: file sharing in a container

[copyparty](https://github.com/9001/copyparty) (MIT) is a file server for the browser: resumable
uploads, share links, thumbnails, a media player, search and WebDAV. It is not in the module
catalog. This guide runs its official image as
[your own container](../../README.md#your-own-container-images), which needs Homedroid 2.1 or
newer. An image is not isolated from Homedroid; read the warning there first.

## Install

1. In the dashboard, open **Modules → Add container**.
2. Open **Import from docker run or docker-compose.yml**, paste this and press **Parse**:

   ```sh
   docker run --name copyparty -p 3923:3923 \
     -e PRTY_NO_IFADDR=1 \
     -v cfg:/cfg \
     copyparty/ac:1.20.29 \
     -a admin:change-me -v /w::A,admin \
     --hist /cfg/hist -e2dsa --shr /share
   ```

3. Under **Advanced → Arguments**, replace `change-me` with your own password. Use letters, digits
   and hyphens: copyparty gives `:` a meaning of its own.
4. Set **Library folder** to `/w`. This is where your files go; the import cannot fill it in.
   **Without it, uploads land inside the unpacked image and an update deletes them.**
5. Press **Save & install**, turn the module on, and open port 3923. Log in with the password alone;
   copyparty does not ask for the username.

   Port 3923 is plain HTTP: the password and your files cross the network unencrypted. Log in on it
   only from a network you trust, or reach it through a domain or Tailscale route (see
   [Use it](#use-it)).

## What the settings do

| Setting | Why |
|---|---|
| `PRTY_NO_IFADDR=1` | Keep this. copyparty lists the phone's network interfaces when it starts, and Android restricts that call, so it can fail or hang. This skips it; copyparty then prints only `127.0.0.1` addresses in its log, but still answers on the phone's address. |
| `cfg:/cfg` | Private folder for sessions, share links and copyparty's keys. |
| `-a admin:…` | An account, as `name:password`. Repeat it for more people. |
| `-v /w::A,admin` | Serves the library folder at `/`, with full access for `admin` and none for anyone else. |
| `--hist /cfg/hist` | Keeps the index and thumbnails on internal storage, not on the SD card or USB drive. |
| `-e2dsa` | Indexes the files at startup, for search. |
| `--shr /share` | Lets you create share links, which open without a login. |

The `ac` image includes FFmpeg for video thumbnails and audio conversion. `copyparty/min` is smaller
and has neither.

## Use it

- **Move the files to an SD card or USB drive:** choose the module's storage location, as for any
  other module. Do this before uploading much.
- **WebDAV:** connect to `http://<phone>:3923/` as `admin` with your password.
- **Add a person:** press **Edit** on the card and add to the arguments, for example
  `-a sam:their-password`, then change `-v /w::A,admin` to `-v /w::A,admin:r,sam` so Sam can read.
- **From outside your network:** give the module a domain or a Tailscale route, as for any other
  module, rather than opening port 3923 directly.

## Update

The image is pinned to a version, so Homedroid will not offer newer ones. To update, press **Edit**,
change `1.20.29` in **Container image** to a [newer release](https://github.com/9001/copyparty/releases),
and save with **Update now if the image changes** ticked. Your files and `cfg` stay.

Don't add `--dedup`: it can replace duplicate files with links, which `proot` and FAT or exFAT drives
do not handle properly.

The definition itself is not part of module backups. Keep a copy of the command with your changes,
but leave the passwords out: write a placeholder such as `change-me` in their place, and keep the real
passwords in a password manager.

## If something is wrong

Open **Logs** for the module. These warnings are normal:

- `tried to read config-files from folder '/cfg'`: the settings are in the arguments, not in a file.
- `using default TLS certificate`: only matters if you open copyparty over its own `https://`.
- `uploads temporarily blocked due to indexing`: wait for the scan to finish.

If the port is taken, change **Port** and add `-p <port>` to the arguments; both must match.
