#!/bin/sh
# Homedroid's helper for the coding agents: Claude Code, Codex, Antigravity and T3 Code.
# Written into Alpine by Homedroid on every start; edits are overwritten.
#
#   coding-agents install <app>   download the pinned build (claude-code, codex, antigravity or t3code)
#   coding-agents remove <app>    delete its program; sign-ins and projects are kept
#   coding-agents run t3code      start the T3 Code server on 127.0.0.1
#
# Each command in /usr/local/bin is a small wrapper that turns off the program's own updater:
# the module's Update button replaces the pinned build instead.
set -u

# CODING_AGENTS_ROOT puts the files somewhere else, for the tests (tests/coding-agents.test.cjs).
# Never empty, and every deletion below insists on that with ${…:?}.
R=${CODING_AGENTS_ROOT:-/}
BIN=$R/usr/local/bin
STAMPS=$R/usr/local/share

# Google and T3 Code publish builds for glibc only and Alpine uses musl, so those two get Debian's
# glibc in Debian's own folders (/usr/lib/<cpu>-linux-gnu), where no musl program looks. Debian's
# mirrors drop old versions; the snapshot archive keeps them.
GLIBC=2.41-12+deb13u5
GCC=14.2.0-19
SNAPSHOT=https://snapshot.debian.org/archive/debian/20261220T000000Z
MIRROR=https://deb.debian.org/debian

title() { case $1 in claude-code) echo "Claude Code" ;; codex) echo Codex ;; antigravity) echo "Antigravity CLI" ;; t3code) echo "T3 Code" ;; esac; }
command_of() { case $1 in claude-code) echo claude ;; codex) echo codex ;; antigravity) echo agy ;; t3code) echo t3 ;; esac; }
needs_glibc() { case $1 in antigravity|t3code) return 0 ;; esac; return 1; }
log() { echo "coding-agents: $*"; }
tmp=
clean() { [ -z "$tmp" ] || rm -rf "${tmp:?}"; }
fail() { echo "$*"; clean; exit 1; }

# Pinned upstream builds, checked against their SHA-256.
build() { # app arch -> "version url sha256", empty if there is no build for this CPU
  case $1/$2 in
  claude-code/aarch64) v=2.1.358; echo "$v https://github.com/anthropics/claude-code/releases/download/v$v/claude-linux-arm64-musl.tar.gz bd97fe39c8b96ef7e6e70c35ec78630a1bfce5aa72e1654785626e34566d0991" ;;
  claude-code/x86_64)  v=2.1.358; echo "$v https://github.com/anthropics/claude-code/releases/download/v$v/claude-linux-x64-musl.tar.gz 9112020fd832f8fc4de8402aafb41d12ba0b81266abcab73d0349f4c50fbe6e3" ;;
  codex/aarch64)       v=0.180.0; echo "$v https://github.com/openai/codex/releases/download/rust-v$v/codex-package-aarch64-unknown-linux-musl.tar.gz bb96fb69894e0047233cb116a231cb14048c48245dd3a78cc4133925e5c580d8" ;;
  codex/x86_64)        v=0.180.0; echo "$v https://github.com/openai/codex/releases/download/rust-v$v/codex-package-x86_64-unknown-linux-musl.tar.gz 2cb8bcc392ab7d5a18e767bbd7350fbd88d499ada25d6ba7baaf33dc10b70cb2" ;;
  antigravity/aarch64) v=1.6.4; echo "$v https://storage.googleapis.com/antigravity-public/antigravity-cli/$v-4620199824064512/linux-arm/cli_linux_arm64.tar.gz eeade1b2b4f13bb950c1eceea202ba3ed3476ddc09a356ee442c711293361564" ;;
  antigravity/x86_64)  v=1.6.4; echo "$v https://storage.googleapis.com/antigravity-public/antigravity-cli/$v-4620199824064512/linux-x64/cli_linux_x64.tar.gz 67034c90fbd89a50bf474a1031c2aef8a4af9233ee9bab085a103636cd417ff0" ;;
  t3code/aarch64)      v=0.1.17; echo "$v https://github.com/pingdotgg/t3code/releases/download/v$v/t3-$v-linux-arm64.tar.gz 16e3f22dcad0a3263d8c8908961ab085a7ccdfcbc69abd9400f262a7def0f931" ;;
  t3code/x86_64)       v=0.1.17; echo "$v https://github.com/pingdotgg/t3code/releases/download/v$v/t3-$v-linux-x64.tar.gz bf4f5fb427ccc44d980f67884252febc8f34f5902ac07734c1cac2b2b33f332e" ;;
  esac
}

glibc_debs() { # arch -> one "pool-path sha256" per line
  case $1 in
  aarch64) cat <<EOF
main/g/glibc/libc6_${GLIBC}_arm64.deb 0966fc3da1a26cc57647c68b5736f791b6e7eb498173a7993f63b6c89b4ed4f5
main/g/gcc-14/libgcc-s1_${GCC}_arm64.deb 1108bc87879833d6d9a145f22a4a15cddb34e065b4b5f4b97bee586adbac2851
main/g/gcc-14/libstdc++6_${GCC}_arm64.deb 6669b0c52a2e7c6af9adfdabce3ff6e286065cdfbc7b85280862b5f799daebee
EOF
  ;;
  x86_64) cat <<EOF
main/g/glibc/libc6_${GLIBC}_amd64.deb b59b0625cd1a791375d40dab23a4d5d3d0641e3d0a773501becdc3725b7f99cf
main/g/gcc-14/libgcc-s1_${GCC}_amd64.deb 3c71917b490d1a17aed43196a2787a256ecf060526cdb20216a74bedc061b150
main/g/gcc-14/libstdc++6_${GCC}_amd64.deb ab1fa05837aa7a92aae748fd07a18a35f7d18bb4a71c4724fe2bbf0e32089de0
EOF
  ;;
  esac
}
triplet() { case $1 in aarch64) echo aarch64-linux-gnu ;; x86_64) echo x86_64-linux-gnu ;; esac; }
# The loader's path is fixed inside every glibc program.
loader() { case $1 in aarch64) echo lib/ld-linux-aarch64.so.1 ;; x86_64) echo lib64/ld-linux-x86-64.so.2 ;; esac; }

# sh has no local variables: the helpers below use names of their own (f_…).
fetch() { # file sha256 url [url]: the first address that has the expected file wins
  f_file=$1 f_sum=$2; shift 2
  for f_url; do
    if ! wget -q -O "$f_file" "$f_url"; then echo "Download failed: $f_url"
    elif echo "$f_sum  $f_file" | sha256sum -c - >/dev/null 2>&1; then return 0
    else echo "Checksum mismatch for $f_url"; fi
    rm -f "${f_file:?}"
  done
  return 1
}

# A .deb is an ar archive: debian-binary, control.tar.xz, then data.tar.xz with the files. BusyBox has
# no ar, and dpkg brings GNU tar, which fails on links under proot, so find data.tar.xz by its offset.
undeb() { # deb dir path-inside
  ctl=$(dd if="$1" bs=1 skip=120 count=10 2>/dev/null | tr -d ' ')
  case $ctl in ''|*[!0-9]*) return 1 ;; esac
  at=$((132 + ctl + ctl % 2))
  [ "$(dd if="$1" bs=1 skip="$at" count=11 2>/dev/null)" = data.tar.xz ] || return 1
  tail -c +$((at + 61)) "$1" | tar xJf - -C "$2" "$3"
}

our_loader() { [ "$(readlink "$R/$ld")" = "/usr/lib/$tri/${ld##*/}" ]; }

install_glibc() { # arch; uses $tmp
  tri=$(triplet "$1") ld=$(loader "$1")
  [ "$(cat "$R/usr/lib/$tri/.homedroid-build" 2>/dev/null)" = "$GLIBC/$GCC" ] && our_loader && return 0
  # gcompat puts its own loader at the same path.
  apk info -e gcompat >/dev/null 2>&1 && fail "Remove the gcompat package first (apk del gcompat): it takes the place of the glibc this module needs"
  log "downloading glibc $GLIBC from Debian…"
  mkdir -p "$tmp/glibc" "$tmp/debs"
  glibc_debs "$1" > "$tmp/debs/list"
  while read -r deb sum; do
    fetch "$tmp/debs/one.deb" "$sum" "$SNAPSHOT/pool/$deb" "$MIRROR/pool/$deb" </dev/null || fail "Can't download glibc"
    undeb "$tmp/debs/one.deb" "$tmp/glibc" "./usr/lib/$tri" || fail "Unpacking glibc failed (is the phone out of space?)"
  done < "$tmp/debs/list"
  new=$tmp/glibc/usr/lib/$tri
  [ -e "$new/libc.so.6" ] && [ -e "$new/libstdc++.so.6" ] && [ -e "$new/libgcc_s.so.1" ] && [ -e "$new/${ld##*/}" ] || fail "The glibc download is incomplete"
  mkdir -p "$R/usr/lib" "$R/${ld%/*}"
  rm -rf "${R:?}/usr/lib/${tri:?}"
  mv "$new" "$R/usr/lib/$tri" || fail "Can't install glibc"
  ln -sfn "/usr/lib/$tri/${ld##*/}" "$R/$ld" || fail "Can't install glibc"
  printf '%s' "$GLIBC/$GCC" > "$R/usr/lib/$tri/.homedroid-build"
}

remove_glibc() { # only once no module needs it
  if [ -e "$STAMPS/antigravity.version" ] || [ -e "$STAMPS/t3code.version" ]; then return 0; fi
  arch=$(apk --print-arch); tri=$(triplet "$arch") ld=$(loader "$arch")
  [ -n "$tri" ] && [ -f "$R/usr/lib/$tri/.homedroid-build" ] || return 0
  if our_loader; then rm -f "${R:?}/${ld:?}"; fi
  rm -rf "${R:?}/usr/lib/${tri:?}"
}

# What the update check compares: glibc is part of it, so a newer pin reaches installed modules.
stamp_of() { if needs_glibc "$1"; then echo "$2/glibc-$GLIBC"; else echo "$2"; fi; }

wrapper() { # app: its command, printed
  echo '#!/bin/sh'
  echo "# Written by Homedroid's $(title "$1") module; replaced on update."
  case $1 in
  claude-code) cat <<'EOF'
export DISABLE_AUTOUPDATER=1 USE_BUILTIN_RIPGREP=0
export CLAUDE_CONFIG_DIR="${CLAUDE_CONFIG_DIR:-$HOME/.claude}"
# Claude Code creates this file through a hard link. Android has none, proot imitates them, and the
# next save would then fail and lose the settings. A file that already exists is simply replaced.
if [ ! -e "$CLAUDE_CONFIG_DIR/.claude.json" ]; then
  (umask 077; mkdir -p "$CLAUDE_CONFIG_DIR" && printf '{}\n' > "$CLAUDE_CONFIG_DIR/.claude.json")
fi
exec /opt/claude-code/claude "$@"
EOF
  ;;
  codex) echo 'exec /opt/codex/bin/codex "$@"' ;;
  antigravity) cat <<'EOF'
export AGY_CLI_DISABLE_AUTO_UPDATE=1
exec /opt/antigravity/antigravity "$@"
EOF
  ;;
  t3code) cat <<'EOF'
export T3CODE_TELEMETRY_ENABLED=false
exec /opt/t3code/t3 "$@"
EOF
  ;;
  esac
}

# Defaults the user can change, written only when missing.
defaults() {
  case $1 in
  codex)
    # Its sandbox and approval settings are left at Codex's own defaults on purpose.
    if [ ! -e "$R/etc/codex/config.toml" ]; then
      mkdir -p "$R/etc/codex"
      cat > "$R/etc/codex/config.toml.new" <<'EOF'
# Written by Homedroid's Codex module. Your own settings go in ~/.codex/config.toml and win over these.
check_for_update_on_startup = false
EOF
      mv "$R/etc/codex/config.toml.new" "$R/etc/codex/config.toml"
    fi ;;
  t3code)
    # T3 Code starts new threads with full access otherwise, and Claude Code refuses that as root,
    # which every program in Alpine seems to be. Not locked: the user can pick another mode.
    if [ ! -e "$R/etc/t3code/policy.json" ]; then
      mkdir -p "$R/etc/t3code"
      cat > "$R/etc/t3code/policy.json.new" <<'EOF'
{
  "schemaVersion": 1,
  "organization": "Homedroid",
  "settings": {
    "defaultRuntimeMode": { "value": "approval-required", "locked": false }
  }
}
EOF
      mv "$R/etc/t3code/policy.json.new" "$R/etc/t3code/policy.json"
    fi
    mkdir -p "$R/srv/t3code" ;;
  esac
}

install_app() {
  app=$1 name=$(title "$1") cmd=$(command_of "$1") arch=$(apk --print-arch)
  set -- $(build "$app" "$arch")
  [ $# -eq 3 ] || fail "$name has no build for this phone's CPU"
  version=$1 url=$2 want=$3 stamp=$(stamp_of "$app" "$1")
  tmp=$R/opt/.$app-new
  clean
  mkdir -p "$tmp/app" "$BIN" "$STAMPS" || fail "Can't write to /opt"
  if needs_glibc "$app"; then install_glibc "$arch"; fi
  if [ "$(cat "$STAMPS/$app.version" 2>/dev/null)" != "$stamp" ]; then
    # Everything is prepared beside the installed copy, which is only replaced once the new one
    # is complete; the version stamp is written last.
    log "downloading $name $version…"
    fetch "$tmp/app.tgz" "$want" "$url" || fail "Can't download $name"
    tar xzf "$tmp/app.tgz" -C "$tmp/app" || fail "Unpacking $name failed (is the phone out of space?)"
    # T3 Code's archive holds one folder named after the version.
    if [ "$app" = t3code ]; then src=$(echo "$tmp"/app/t3-*); else src=$tmp/app; fi
    case $app in claude-code) main=claude ;; codex) main=bin/codex ;; antigravity) main=antigravity ;; t3code) main=t3 ;; esac
    [ -f "$src/$main" ] || fail "$name's download is incomplete"
    chmod 755 "$src" "$src/$main"
    rm -f "${STAMPS:?}/${app:?}.version"
    rm -rf "${R:?}/opt/${app:?}"
    mv "$src" "$R/opt/$app" || fail "Can't replace $name"
  fi
  { wrapper "$app" > "$BIN/.$cmd.new" && chmod 755 "$BIN/.$cmd.new" && mv "$BIN/.$cmd.new" "$BIN/$cmd"; } || fail "Can't write the $cmd command"
  defaults "$app" || fail "Can't write $name's defaults"
  { printf '%s' "$stamp" > "$STAMPS/$app.version.new" && mv "$STAMPS/$app.version.new" "$STAMPS/$app.version"; } || fail "Can't write $name's version"
  clean
}

remove_app() {
  rm -rf "${R:?}/opt/${1:?}" "${R:?}/opt/.${1:?}-new"
  rm -f "${BIN:?}/$(command_of "$1")" "${STAMPS:?}/${1:?}.version"
  case $1 in
  codex) rm -f "${R:?}/etc/codex/config.toml" ;;
  t3code) rm -f "${R:?}/etc/t3code/policy.json" ;;
  esac
  if needs_glibc "$1"; then remove_glibc; fi
}

[ -n "$(title "${2:-}")" ] || { echo "usage: coding-agents install|remove <claude-code|codex|antigravity|t3code>, or run t3code"; exit 2; }
case ${1:-}/$2 in
install/*) install_app "$2" ;;
remove/*) remove_app "$2" ;;
run/t3code)
  # Loopback only. Agents started by T3 Code find the same programs and sign-ins as the terminal.
  mkdir -p "$R/srv/t3code"
  # T3 Code creates its two random IDs through hard links, which fail under proot (see Claude Code's
  # wrapper), and then doesn't start. It uses the IDs in these files when they exist.
  for id in "$R/root/.t3/userdata/environment-id" "$R/root/.t3/usage-host-id"; do
    [ -s "$id" ] || (umask 077; mkdir -p "${id%/*}" && cat /proc/sys/kernel/random/uuid > "$id.new" && [ -s "$id.new" ] && mv "$id.new" "$id") || { echo "Can't write $id"; exit 1; }
  done
  cd "$R/srv/t3code" || exit 1
  # Every start makes a pairing token and prints it. Keep it out of the module's log: "t3 pair" makes
  # one when it is needed. Through a named pipe, so T3 Code itself stays the process Homedroid stops.
  # (--log-level warn would hide it too, but the server then never finishes starting.)
  pipe=$R/tmp/.t3code-log
  rm -f "${pipe:?}"
  (umask 077; mkfifo "$pipe") || exit 1
  { rm -f "${pipe:?}"
    while IFS= read -r line; do
      case $line in *pair#token=*|*Token:*) ;; *) printf '%s\n' "$line" ;; esac
    done
  } < "$pipe" &
  export T3CODE_AUTO_BOOTSTRAP_PROJECT_FROM_CWD=false
  exec "$BIN/t3" start --host 127.0.0.1 --port 3773 --no-browser "$R/srv/t3code" > "$pipe" 2>&1 ;;
*) echo "coding-agents: unknown command $1"; exit 2 ;;
esac
