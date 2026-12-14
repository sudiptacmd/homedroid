#!/system/bin/sh
# Homedroid's experimental chroot launcher. The app writes this file on every start; edits are overwritten.
#
# Runs as REAL root (through the user's `su`), never as the app. Modules started this way see the
# phone's kernel directly instead of going through proot, which is faster for I/O, but they run as
# uid 0 with the root manager's SELinux context: a compromised module is a compromised phone.
#
#   run:    launcher.sh NAME WATCHPID ROOTFS WORKDIR [-a ALIAS]... [-b|-o HOST GUEST]... -- ENV... COMMAND...
#   stop:   launcher.sh --stop SIGNAL NAME...
#   sweep:  launcher.sh --sweep SIGNAL [KEEPNAME...]     (signals every daemon not named in KEEPNAME)
#   probe:  launcher.sh --probe ROOTFS PROBEDIR [ALIAS...]
#
# `run` is started as `unshare -m sh launcher.sh ...`, so it begins in its own mount namespace. It makes
# every mount private (a shared mount would leak our binds into the system and the owner's files),
# binds the rootfs onto itself at each ALIAS (proot's hard-link emulation left symlinks holding the
# absolute host path of the rootfs; they only resolve if that path exists inside the chroot too),
# binds /dev, /proc, /sys, Android's own directories and the module's folders (-b must succeed, -o is
# optional), records "PID MOUNT-NAMESPACE" in RUNDIR/NAME.pid and replaces itself with the daemon.
# A background watcher ends everything in the namespace within seconds once WATCHPID (the app's `su`
# client) is gone, so a killed app leaves no root daemons behind.
#
# Exit status 111: the setup failed (the app counts these and falls back to proot). 112: no WORKDIR.

PATH=/system/bin:/system/xbin:/vendor/bin:$PATH
RUN=${0%/*}

ns_of() { stat -L -c %i "/proc/$1/ns/mnt" 2>/dev/null; }

# kill_ns INODE SIGNAL: signal every process whose mount namespace is INODE.
kill_ns() {
    pids=$(stat -L -c '%i %n' /proc/[0-9]*/ns/mnt 2>/dev/null | while read -r i p; do
        [ "$i" = "$1" ] || continue
        p=${p#/proc/}
        echo "${p%%/*}"
    done)
    [ -n "$pids" ] && /system/bin/toybox kill -"$2" $pids 2>/dev/null
    return 0
}

# live_ns NAME: print the namespace of NAME's recorded daemon while it is still running. Never prints
# the system's own namespace (a stale pid reused by an ordinary process), so nothing here can signal the system.
live_ns() {
    [ -f "$RUN/$1.pid" ] || return 1
    read -r pid ns < "$RUN/$1.pid" || return 1
    case $pid$ns in '' | *[!0-9]*) return 1 ;; esac
    [ "$(ns_of "$pid")" = "$ns" ] || return 1
    [ "$ns" != "$(ns_of self)" ] && [ "$ns" != "$(ns_of 1)" ] || return 1
    echo "$ns"
}

# stop_name NAME SIGNAL
stop_name() {
    ns=$(live_ns "$1") && kill_ns "$ns" "$2"
    [ "$2" = KILL ] && rm -f "$RUN/$1.pid"
    return 0
}

case $1 in
--stop)
    sig=$2
    shift 2
    for n in "$@"; do stop_name "$n" "$sig"; done
    exit 0
    ;;
--sweep)
    sig=$2
    shift 2
    for f in "$RUN"/*.pid; do
        [ -f "$f" ] || continue
        n=${f##*/}
        n=${n%.pid}
        keep=0
        for k in "$@"; do [ "$k" = "$n" ] && keep=1; done
        [ $keep = 1 ] || stop_name "$n" "$sig"
    done
    exit 0
    ;;
--probe)
    for t in unshare chroot mount stat readlink; do
        command -v $t > /dev/null || { echo "fail tools"; exit 0; }
    done
    echo "ok tools"
    root=$2
    pd=$3
    shift 3
    exec unshare -m /system/bin/sh "$0" --probe-inner "$root" "$pd" "$@"
    ;;
--probe-inner)
    ROOT=$2
    PD=$3
    shift 3
    bad() { echo "fail $1"; exit 0; }
    [ -x "$ROOT/bin/busybox" ] || bad rootfs
    echo "ok rootfs"
    [ "$(ns_of self)" != "$(ns_of 1)" ] || bad private
    mount -o rprivate none / || bad private
    grep -q ' shared:' /proc/self/mountinfo && bad private
    echo "ok private"
    mount -o rbind /system "$PD" || bad bind
    echo "ok bind"
    chroot "$ROOT" /bin/busybox true || bad chroot
    echo "ok chroot"
    line=$(ls -l "$ROOT/usr/bin" 2> /dev/null | grep -m 1 -e '-> .*/\.l2s\.')
    if [ -n "$line" ]; then
        link=${line% -> *}
        link=${link##* }
        for a in "$@"; do mount -o bind "$ROOT" "$ROOT$a" 2> /dev/null; done
        chroot "$ROOT" /bin/busybox test -e "/usr/bin/$link" || bad links
        echo "ok links"
    else
        echo "ok nolinks"
    fi
    exit 0
    ;;
esac

# ---- run --------------------------------------------------------------------------------------
fail() { echo "homedroid-chroot: $*" >&2; exit 111; }

[ $# -ge 6 ] || fail "bad arguments"
NAME=$1
WATCH=$2
ROOT=$3
WORK=$4
shift 4
case $NAME in '' | *[!A-Za-z0-9._-]*) fail "bad name" ;; esac
case $WATCH in '' | *[!0-9]*) fail "bad watch pid" ;; esac
[ -d "$ROOT/bin" ] || fail "the rootfs $ROOT is missing"
ROOTREAL=$(readlink -f "$ROOT") || fail "cannot resolve $ROOT"

OWN=$(ns_of self)
[ -n "$OWN" ] && [ "$OWN" != "$(ns_of 1)" ] || fail "not in a private mount namespace"
mount -o rprivate none / || fail "could not make mounts private"
grep -q ' shared:' /proc/self/mountinfo && fail "mounts are still shared with the system"

# A daemon of this name left over from an earlier run (an app that was killed, or a restart that
# raced its predecessor): end it, gently first.
stop_name "$NAME" TERM
i=0
while [ $i -lt 5 ] && live_ns "$NAME" > /dev/null; do sleep 1; i=$((i + 1)); done
stop_name "$NAME" KILL

# inside PATH: PATH resolves to somewhere under the rootfs. An absolute symlink in the rootfs would
# otherwise send a mount to the system's own files.
inside() {
    real=$(readlink -f "$1" 2> /dev/null) || return 1
    case $real in "$ROOTREAL" | "$ROOTREAL"/*) return 0 ;; esac
    return 1
}

alias_one() {
    if [ -d "$ROOT$1" ] && inside "$ROOT$1"; then
        mount -o bind "$ROOT" "$ROOT$1" || echo "homedroid-chroot: could not bind the rootfs at $1" >&2
    else
        echo "homedroid-chroot: no mount point $1 for the rootfs; hard-link emulation symlinks may not resolve" >&2
    fi
}

bind_one() {
    req=$1
    host=$2
    target=$ROOT$3
    if [ ! -e "$host" ]; then
        [ "$req" = 1 ] && fail "$host does not exist"
        return 0
    fi
    if [ ! -e "$target" ] || ! inside "$target"; then
        [ "$req" = 1 ] && fail "no mount point for $host at $3"
        echo "homedroid-chroot: skipped $host (no mount point $3)" >&2
        return 0
    fi
    if ! mount -o rbind "$host" "$target"; then
        [ "$req" = 1 ] && fail "could not mount $host at $3"
        echo "homedroid-chroot: could not mount $host at $3" >&2
    fi
    return 0
}

while [ $# -gt 0 ] && [ "$1" != -- ]; do
    case $1 in
    -a) alias_one "$2"; shift 2 ;;
    -b) bind_one 1 "$2" "$3"; shift 3 ;;
    -o) bind_one 0 "$2" "$3"; shift 3 ;;
    *) fail "bad option $1" ;;
    esac
done
[ "$1" = -- ] || fail "missing --"
shift
[ $# -gt 0 ] || fail "nothing to run"

printf '%s %s\n' "$$" "$OWN" > "$RUN/$NAME.pid.tmp" && mv -f "$RUN/$NAME.pid.tmp" "$RUN/$NAME.pid" || fail "cannot write the pid file"

# Watcher: outlives the exec below. Ends everything in this namespace once the app's su client is gone.
(
    trap '' TERM HUP
    while [ -e "/proc/$WATCH" ]; do sleep 3; done
    kill_ns "$OWN" TERM
    sleep 3
    kill_ns "$OWN" KILL
) < /dev/null > /dev/null 2>&1 &

exec chroot "$ROOT" /bin/sh -c 'cd "$1" || exit 112; shift; exec /usr/bin/env -i "$@"' sh "$WORK" "$@"
