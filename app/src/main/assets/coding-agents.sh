#!/bin/sh
# Homedroid's helper for the coding agent modules (for now Claude Code).
# Written into Alpine by Homedroid on every start; edits are overwritten.
#
#   coding-agents install <app>   download the pinned build
#   coding-agents remove <app>    delete its program; sign-ins and projects are kept
#
# Each command in /usr/local/bin is a small wrapper that turns off the program's own updater:
# the module's Update button replaces the pinned build instead.
set -u

# CODING_AGENTS_ROOT puts the files somewhere else, for the tests (tests/coding-agents.test.cjs).
# Never empty, and every deletion below insists on that with ${…:?}.
R=${CODING_AGENTS_ROOT:-/}
BIN=$R/usr/local/bin
STAMPS=$R/usr/local/share

title() { case $1 in claude-code) echo "Claude Code" ;; esac; }
command_of() { case $1 in claude-code) echo claude ;; esac; }
log() { echo "coding-agents: $*"; }
tmp=
clean() { [ -z "$tmp" ] || rm -rf "${tmp:?}"; }
fail() { echo "$*"; clean; exit 1; }

# Pinned upstream builds, checked against their SHA-256.
build() { # app arch -> "version url sha256", empty if there is no build for this CPU
  case $1/$2 in
  claude-code/aarch64) v=2.1.358; echo "$v https://github.com/anthropics/claude-code/releases/download/v$v/claude-linux-arm64-musl.tar.gz bd97fe39c8b96ef7e6e70c35ec78630a1bfce5aa72e1654785626e34566d0991" ;;
  claude-code/x86_64)  v=2.1.358; echo "$v https://github.com/anthropics/claude-code/releases/download/v$v/claude-linux-x64-musl.tar.gz 9112020fd832f8fc4de8402aafb41d12ba0b81266abcab73d0349f4c50fbe6e3" ;;
  esac
}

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

wrapper() { # app: its command, printed
  echo '#!/bin/sh'
  echo "# Written by Homedroid's $(title "$1") module; replaced on update."
  case $1 in
  claude-code) cat <<'EOW'
export DISABLE_AUTOUPDATER=1 USE_BUILTIN_RIPGREP=0
export CLAUDE_CONFIG_DIR="${CLAUDE_CONFIG_DIR:-$HOME/.claude}"
# Claude Code creates this file through a hard link. Android has none, proot imitates them, and the
# next save would then fail and lose the settings. A file that already exists is simply replaced.
if [ ! -e "$CLAUDE_CONFIG_DIR/.claude.json" ]; then
  (umask 077; mkdir -p "$CLAUDE_CONFIG_DIR" && printf '{}\n' > "$CLAUDE_CONFIG_DIR/.claude.json")
fi
exec /opt/claude-code/claude "$@"
EOW
  ;;
  esac
}

install_app() {
  app=$1 name=$(title "$1") cmd=$(command_of "$1") arch=$(apk --print-arch)
  set -- $(build "$app" "$arch")
  [ $# -eq 3 ] || fail "$name has no build for this phone's CPU"
  version=$1 url=$2 want=$3
  tmp=$R/opt/.$app-new
  clean
  mkdir -p "$tmp/app" "$BIN" "$STAMPS" || fail "Can't write to /opt"
  if [ "$(cat "$STAMPS/$app.version" 2>/dev/null)" != "$version" ]; then
    # Everything is prepared beside the installed copy, which is only replaced once the new one
    # is complete; the version stamp is written last.
    log "downloading $name $version…"
    fetch "$tmp/app.tgz" "$want" "$url" || fail "Can't download $name"
    tar xzf "$tmp/app.tgz" -C "$tmp/app" || fail "Unpacking $name failed (is the phone out of space?)"
    src=$tmp/app
    case $app in claude-code) main=claude ;; esac
    [ -f "$src/$main" ] || fail "$name's download is incomplete"
    chmod 755 "$src" "$src/$main"
    rm -f "${STAMPS:?}/${app:?}.version"
    rm -rf "${R:?}/opt/${app:?}"
    mv "$src" "$R/opt/$app" || fail "Can't replace $name"
  fi
  { wrapper "$app" > "$BIN/.$cmd.new" && chmod 755 "$BIN/.$cmd.new" && mv "$BIN/.$cmd.new" "$BIN/$cmd"; } || fail "Can't write the $cmd command"
  { printf '%s' "$version" > "$STAMPS/$app.version.new" && mv "$STAMPS/$app.version.new" "$STAMPS/$app.version"; } || fail "Can't write $name's version"
  clean
}

remove_app() {
  rm -rf "${R:?}/opt/${1:?}" "${R:?}/opt/.${1:?}-new"
  rm -f "${BIN:?}/$(command_of "$1")" "${STAMPS:?}/${1:?}.version"
}

[ -n "$(title "${2:-}")" ] || { echo "usage: coding-agents install|remove claude-code"; exit 2; }
case ${1:-} in
install) install_app "$2" ;;
remove) remove_app "$2" ;;
*) echo "coding-agents: unknown command $1"; exit 2 ;;
esac
