#!/system/bin/sh
# Homedroid's experimental chroot launcher. The app writes this file on every start; edits are overwritten.
#
# Runs as REAL root (through the user's `su`), never as the app. Modules started this way see the
# phone's kernel directly instead of going through proot, which is faster for I/O, but they run as
# uid 0 with the root manager's SELinux context: a compromised module is a compromised phone.
#
#   enter:  launcher.sh --enter NAME WATCHPID ROOTFS WORKDIR ...   (re-runs `run` in a fresh namespace)
#   run:    launcher.sh NAME WATCHPID ROOTFS WORKDIR [-d SHMDIR] [-M] [-e ENVBIN] [-a ALIAS]... [-b|-o HOST GUEST]... -- ENV... COMMAND...
#   stop:   launcher.sh --stop SIGNAL NAME...
#   sweep:  launcher.sh --sweep SIGNAL [KEEPNAME...]     (signals every daemon not named in KEEPNAME)
#   gone:   launcher.sh --gone [NAME...]     (exit 113, naming them, while any of these daemons has a live process)
#   probe:  launcher.sh --probe ROOTFS PROBEDIR [ALIAS...]
#
# `run` is started as `unshare -m sh launcher.sh ...`, so it begins in its own mount namespace. It makes
# every mount private (a shared mount would leak our binds into the system and the owner's files),
# binds the rootfs onto itself at each ALIAS (proot's hard-link emulation left symlinks holding the
# absolute host path of the rootfs; they only resolve if that path exists inside the chroot too),
# binds /dev, /proc, /sys, Android's own directories and the module's folders (-b must succeed, -o is
# optional), records "PID MOUNT-NAMESPACE WATCHERPID" in RUNDIR/NAME.pid and replaces itself with the daemon.
# That file is only removed once nothing is left in the namespace, so it also tells whether a stop worked.
# With -d it gives the rootfs a private, size-limited /dev (only the core device nodes are recreated with
# mknod, plus devpts) instead of the host's whole /dev, and mounts SHMDIR at /dev/shm; -M adds the device
# nodes Android's MediaCodec needs; -e picks the `env` that runs the daemon.
# A background watcher ends everything in the namespace within seconds once WATCHPID (the app's `su`
# client) is gone, so a killed app leaves no root daemons behind.
#
# Exit status 111: the setup failed (the app counts these and falls back to proot). 112: no WORKDIR.

PATH=/system/bin:/system/xbin:/vendor/bin:$PATH
RUN=${0%/*}


ns_of() { stat -L -c %i "/proc/$1/ns/mnt" 2>/dev/null; }

# pids_in INODE: the processes whose mount namespace is INODE.
pids_in() {
    stat -L -c '%i %n' /proc/[0-9]*/ns/mnt 2>/dev/null | while read -r i p; do
        [ "$i" = "$1" ] || continue
        p=${p#/proc/}
        echo "${p%%/*}"
    done
}

# kill_ns INODE SIGNAL: signal every process whose mount namespace is INODE.
kill_ns() {
    pids=$(pids_in "$1")
    [ -n "$pids" ] && /system/bin/toybox kill -"$2" $pids 2>/dev/null
    return 0
}

# live_ns NAME: print the namespace of NAME's recorded daemon while it, or its watcher, is still running (a
# daemon's children can outlive it). The inode alone proves nothing: the kernel reuses it. Never prints
# the system's own namespace (a stale pid reused by an ordinary process), so nothing here can signal the system.
live_ns() {
    [ -f "$RUN/$1.pid" ] || return 1
    wpid=
    read -r pid ns wpid < "$RUN/$1.pid" || return 1
    [ -n "$pid" ] && [ -n "$ns" ] || return 1
    case $pid$ns$wpid in *[!0-9]*) return 1 ;; esac
    [ "$(ns_of "$pid")" = "$ns" ] || { [ -n "$wpid" ] && [ "$(ns_of "$wpid")" = "$ns" ]; } || return 1
    [ "$ns" != "$(ns_of self)" ] && [ "$ns" != "$(ns_of 1)" ] || return 1
    echo "$ns"
}

fail() { echo "homedroid-chroot: $*" >&2; exit 111; }

# stop_name NAME SIGNAL. After KILL it waits briefly for the processes to be gone. One that survives (stuck in
# disk I/O) stays recorded, so --gone still reports it, and the status is 1.
stop_name() {
    if ns=$(live_ns "$1"); then
        kill_ns "$ns" "$2"
        [ "$2" = KILL ] || return 0
        t=0
        while left=$(pids_in "$ns") && [ -n "$left" ]; do
            # Recorded at once, in case nobody waits for the end; replaced in one step, so a reader never sees half of it.
            printf '%s %s\n' "${left%%[!0-9]*}" "$ns" > "$RUN/$1.pid.$$" && mv -f "$RUN/$1.pid.$$" "$RUN/$1.pid"
            [ $t -lt 3 ] || return 1
            sleep 1
            t=$((t + 1))
        done
    fi
    [ "$2" = KILL ] && rm -f "$RUN/$1.pid"
    return 0
}

case $1 in
--enter)
    # Called as `su -c "sh launcher.sh --enter NAME $$ ROOTFS ..."`: enter the app's mount namespace first (where
    # a USB disk mounted by the app is visible), then always make a fresh private one with unshare -m.
    ename=$2
    ewatch=$3
    shift 3
    case $ename in '' | *[!A-Za-z0-9._-]*) fail "bad name" ;; esac
    case $ewatch in '' | *[!0-9]*) fail "bad watch pid" ;; esac
    wns=$(ns_of "$ewatch")
    if [ -n "$wns" ] && [ "$wns" != "$(ns_of self)" ] && command -v nsenter > /dev/null 2>&1; then
        # The `--` matters: toybox's nsenter otherwise takes options meant for the command (-d, -b...) for its own.
        exec nsenter -t "$ewatch" -m -- unshare -m /system/bin/sh "$0" "$ename" "$ewatch" "$@"
    fi
    exec unshare -m /system/bin/sh "$0" "$ename" "$ewatch" "$@"
    ;;
--stop)
    sig=$2
    shift 2
    rc=0
    for n in "$@"; do stop_name "$n" "$sig" || rc=113; done
    exit $rc
    ;;
--gone)
    shift
    if [ $# = 0 ]; then
        for f in "$RUN"/*.pid; do
            [ -f "$f" ] || continue
            n=${f##*/}
            set -- "$@" "${n%.pid}"
        done
    fi
    alive=
    for n in "$@"; do live_ns "$n" > /dev/null && alive="$alive $n"; done
    [ -z "$alive" ] && exit 0
    echo "still running:$alive"
    exit 113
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
    for t in unshare chroot mount mknod stat readlink; do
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
    # The private /dev the run path builds: a fresh tmpfs, a bound device node and a shm folder in it.
    mount -t tmpfs -o nosuid,noexec,mode=755,size=4m tmpfs "$PD" || bad bind
    mknod -m 666 "$PD/null" c 1 3 && [ -c "$PD/null" ] && (: > "$PD/null") 2>/dev/null || bad bind
    mkdir -p "$PD/shm" && mount -o rbind /system "$PD/shm" || bad bind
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
stop_name "$NAME" KILL || fail "an earlier $NAME is still running"

# Recorded before anything is mounted, so a stop that arrives during the setup finds this process too.
record() { printf '%s %s %s\n' "$$" "$OWN" "$1" > "$RUN/$NAME.pid.tmp" && mv -f "$RUN/$NAME.pid.tmp" "$RUN/$NAME.pid" || fail "cannot write the pid file"; }
record ""
[ -e "/proc/$WATCH" ] || fail "the app stopped waiting for $NAME"

# inside PATH: PATH resolves to somewhere under the rootfs. An absolute symlink in the rootfs would
# otherwise send a mount to the system's own files.
inside() {
    real=$(readlink -f "$1" 2> /dev/null) || return 1
    case $real in "$ROOTREAL" | "$ROOTREAL"/*) return 0 ;; esac
    return 1
}

# make_node NAME REQ: recreate the host device node /dev/NAME inside the private /dev, with the same
# major/minor, mode and SELinux context. Android's toybox `mount` treats a non-directory bind source as a
# loop image (`losetup: Invalid argument`), so a device node must be made with mknod, never bound. REQ=1
# makes a missing or uncreatable required node fail the launch; otherwise it is skipped. Runs as root.
make_node() {
    mn_name=$1
    mn_req=$2
    mn_src="/dev/$mn_name"
    mn_dst="$ROOT/dev/$mn_name"
    if [ ! -c "$mn_src" ]; then
        [ "$mn_req" = 1 ] && fail "$mn_src does not exist"
        return 0
    fi
    mn_info=$(stat -L -c '%t %T %a' "$mn_src" 2>/dev/null) || mn_info=
    set -- $mn_info
    if [ $# -ne 3 ]; then
        [ "$mn_req" = 1 ] && fail "could not stat $mn_src"
        return 0
    fi
    mn_maj=$((0x$1))
    mn_min=$((0x$2))
    mn_mode=$3
    if ! mknod -m "$mn_mode" "$mn_dst" c "$mn_maj" "$mn_min"; then
        [ "$mn_req" = 1 ] && fail "could not create $mn_dst"
        return 0
    fi
    mn_ctx=$(ls -Zd "$(readlink -f "$mn_src")" 2>/dev/null | cut -d' ' -f1)
    [ -n "$mn_ctx" ] && [ "$mn_ctx" != "?" ] && chcon "$mn_ctx" "$mn_dst" 2>/dev/null || true
}

# setup_dev SHM MEDIADEV: a fresh, private, size-limited /dev for the daemon. Only the core device
# nodes are recreated one by one (never the whole host /dev mounted or bound), devpts is a new instance
# when the kernel allows it, and SHM (when given) becomes /dev/shm. Note: no `nodev`, so device nodes work.
setup_dev() {
    SHM=$1
    MEDIADEV=$2
    [ -d "$ROOT/dev" ] && inside "$ROOT/dev" || fail "no /dev mount point"
    mount -t tmpfs -o nosuid,noexec,mode=755,size=16m tmpfs "$ROOT/dev" || fail "could not mount private /dev"
    for n in null zero full random urandom tty; do make_node "$n" 1; done
    ln -s /proc/self/fd "$ROOT/dev/fd"
    ln -s /proc/self/fd/0 "$ROOT/dev/stdin"
    ln -s /proc/self/fd/1 "$ROOT/dev/stdout"
    ln -s /proc/self/fd/2 "$ROOT/dev/stderr"
    mkdir -p "$ROOT/dev/pts"
    if mount -t devpts -o newinstance,ptmxmode=0666 devpts "$ROOT/dev/pts" 2> /dev/null; then
        ln -s pts/ptmx "$ROOT/dev/ptmx"
    else
        # No new devpts instance: the host's own devpts is a directory bind (which toybox handles) and
        # /dev/ptmx is copied as a device node, never bound (a bind of a non-directory makes toybox loop-mount).
        mount -o bind /dev/pts "$ROOT/dev/pts" 2> /dev/null || true
        make_node ptmx 0
    fi
    mkdir -p "$ROOT/dev/shm"
    if [ -n "$SHM" ]; then
        [ -d "$SHM" ] || fail "no /dev/shm folder"
        mount -o bind "$SHM" "$ROOT/dev/shm" || fail "could not mount /dev/shm"
    else
        chmod 1777 "$ROOT/dev/shm"
    fi
    # MediaCodec (the Alpine FFmpeg): the device nodes Android's codecs need, plus two directories.
    if [ "$MEDIADEV" = 1 ]; then
        for n in binder hwbinder vndbinder ashmem ion kgsl-3d0; do make_node "$n" 0; done
        for d in __properties__ dma_heap; do
            if [ -d "/dev/$d" ]; then
                mkdir -p "$ROOT/dev/$d"
                mount -o rbind "/dev/$d" "$ROOT/dev/$d" 2> /dev/null || true
            fi
        done
    fi
}

# need_dev: build the private /dev once, before the first bind (it can't be undone by later options).
need_dev() {
    if [ "$USE_DEV" = 1 ] && [ "$DEVREADY" = 0 ]; then
        setup_dev "$SHMDIR" "$MEDIADEV"
        DEVREADY=1
    fi
}

alias_one() {
    if [ -d "$ROOT$1" ] && inside "$ROOT$1"; then
        mount -o bind "$ROOT" "$ROOT$1" || echo "homedroid-chroot: could not bind the rootfs at $1" >&2
    else
        echo "homedroid-chroot: no mount point $1 for the rootfs; hard-link emulation symlinks may not resolve" >&2
    fi
}

# bind_submounts HOST TARGET: after HOST was bound at TARGET, bind what is mounted below HOST there too. Some toybox
# versions accept `rbind` but bind only the top mount: /apex would be empty (no linker for Android's programs), and
# so would a USB disk's folder. What is already there is skipped, and so is anything mounted inside the rootfs.
# A mount missing from a data folder fails the launch, also for an optional bind: the module would write to the
# folder underneath, on the phone's own storage. One missing from a system folder is only reported.
MOUNTINFO=/proc/self/mountinfo
bind_submounts() {
    sm_real=$(readlink -f "$1") || return 1
    case $sm_real in
    # Also below them: /product is a link to /system/product on many phones.
    /proc | /sys | /apex | /system | /system/* | /system_ext | /vendor | /vendor/* | /product | /linkerconfig) sm_data=0 ;;
    *) sm_data=1 ;;
    esac
    # mountinfo writes spaces and the like as octal escapes.
    sm_key=$(printf '%s' "$sm_real" | sed 's/\\/\\134/g; s/ /\\040/g; s/	/\\011/g')
    grep -F " $sm_key/" "$MOUNTINFO" | while read -r _ _ _ _ sm_mp _; do
        sm_mp=$(printf '%b' "$sm_mp")
        case $sm_mp in "$ROOTREAL"/*) continue ;; "$sm_real"/*) ;; *) continue ;; esac
        sm_dst=$2/${sm_mp#"$sm_real"/}
        # Not a folder: a mounted file (toybox can't bind one) or a disk that was pulled out.
        [ -d "$sm_mp" ] || continue
        [ "$sm_mp" -ef "$sm_dst" ] && continue
        [ -d "$sm_dst" ] && mount -o bind "$sm_mp" "$sm_dst" && continue
        echo "homedroid-chroot: could not mount $sm_mp" >&2
        [ $sm_data = 0 ] || exit 1
    done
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
        return 0
    fi
    bind_submounts "$host" "$target" || fail "a folder mounted below $host is missing at $3"
    return 0
}

SHMDIR=
MEDIADEV=0
USE_DEV=0
DEVREADY=0
ENVBIN=/usr/bin/env
while [ $# -gt 0 ] && [ "$1" != -- ]; do
    case $1 in
    -a) need_dev; alias_one "$2"; shift 2 ;;
    -b) need_dev; bind_one 1 "$2" "$3"; shift 3 ;;
    -o) need_dev; bind_one 0 "$2" "$3"; shift 3 ;;
    -d) SHMDIR=$2; USE_DEV=1; shift 2 ;;
    -M) MEDIADEV=1; shift ;;
    -e) ENVBIN=$2; shift 2 ;;
    *) fail "bad option $1" ;;
    esac
done
case $ENVBIN in /*) ;; *) fail "bad env binary" ;; esac
case $ENVBIN in *..*) fail "bad env binary" ;; esac
[ "$(printf '%s' "$ENVBIN" | tr -d '[:space:]')" = "$ENVBIN" ] || fail "bad env binary"
[ "$1" = -- ] || fail "missing --"
shift
[ $# -gt 0 ] || fail "nothing to run"
# A call with -d but no binds still gets its private /dev.
need_dev

# Watcher: outlives the exec below. Ends everything in this namespace once the app's su client is gone.
(
    trap '' TERM HUP
    while [ -e "/proc/$WATCH" ]; do sleep 3; done
    kill_ns "$OWN" TERM
    sleep 3
    kill_ns "$OWN" KILL
) < /dev/null > /dev/null 2>&1 &
record "$!"

exec chroot "$ROOT" /bin/sh -c 'cd "$1" || exit 112; envb="$2"; shift 2; exec "$envb" -i "$@"' sh "$WORK" "$ENVBIN" "$@"
