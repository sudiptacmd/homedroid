'use strict';
// The apk and wget progress shims (app/src/main/assets/shims) run under /bin/sh with fake "real"
// programs: outside a job they must be transparent, inside one they must add progress lines and keep
// arguments and exit codes. busybox ash (the phone's shell) is not available here, so this checks the
// POSIX behaviour with the host sh.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');

const shimSrc = path.join(__dirname, '..', 'app', 'src', 'main', 'assets', 'shims');
const core = fs.readFileSync(path.join(__dirname, '..', 'app', 'src', 'main', 'java', 'dev', 'homedroid', 'JobProgressCore.kt'), 'utf8');

function setup() {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'hd-shims-'));
  const shim = path.join(root, 'shim'), bin = path.join(root, 'bin');
  fs.mkdirSync(shim); fs.mkdirSync(bin);
  for (const n of ['apk', 'wget']) { fs.copyFileSync(path.join(shimSrc, n), path.join(shim, n)); fs.chmodSync(path.join(shim, n), 0o755); }
  // Fake apk: echoes its arguments; with --progress-fd 3 it writes two progress lines to fd 3.
  fs.writeFileSync(path.join(bin, 'apk'), `#!/bin/sh
echo "apk args: $*"
case "$1" in --progress-fd) printf '10/100 download\\n100/100 download\\n50/50 install\\n' >&3 ;; esac
[ "$APK_FAIL" = 1 ] && exit 7
exit 0
`);
  // Fake wget: --spider -S prints headers; otherwise it writes the -O file in two steps.
  fs.writeFileSync(path.join(bin, 'wget'), `#!/bin/sh
echo "wget args: $*" >> "$WGET_LOG"
case "$*" in *--spider*) printf '  HTTP/1.1 302 Found\\n  Content-Length: 0\\n  HTTP/1.1 200 OK\\n  Content-Length: 4096\\n' >&2; exit 0 ;; esac
out=; prev=; for a in "$@"; do case $prev in -O|-qO) out=$a ;; esac; prev=$a; done
[ "$out" = - ] && exit 0
head -c 1024 /dev/zero > "$out"; sleep 1.3; head -c 4096 /dev/zero > "$out"
[ "$WGET_FAIL" = 1 ] && exit 4
exit 0
`);
  for (const n of ['apk', 'wget']) fs.chmodSync(path.join(bin, n), 0o755);
  return { root, shim, bin };
}
function run(t, cmd, env = {}) {
  return spawnSync('/bin/sh', ['-c', cmd], {
    encoding: 'utf8',
    env: { PATH: `${t.shim}:${t.bin}:/usr/bin:/bin`, WGET_LOG: path.join(t.root, 'wget.log'), ...env },
  });
}

test('shim constants match the Kotlin core', () => {
  assert.match(core, /SHIM_DIR = "\/usr\/local\/lib\/homedroid\/shim"/);
  assert.match(core, /SHIM_ENV = "HOMEDROID_JOB"/);
  assert.match(core, /MARKER = "@@homedroid-progress"/);
});

test('apk shim is transparent outside a job', () => {
  const t = setup();
  const r = run(t, 'apk add --no-cache foo');
  assert.equal(r.status, 0);
  assert.equal(r.stdout.trim(), 'apk args: add --no-cache foo');
  assert.equal(r.stderr, '');
});

test('apk shim in a job adds --progress-fd 3 sent to stderr and keeps the exit code', () => {
  const t = setup();
  let r = run(t, 'apk add --no-cache foo', { HOMEDROID_JOB: '1' });
  assert.equal(r.status, 0);
  assert.equal(r.stdout.trim(), 'apk args: --progress-fd 3 add --no-cache foo');
  assert.equal(r.stderr, '10/100 download\n100/100 download\n50/50 install\n');
  r = run(t, 'apk add foo', { HOMEDROID_JOB: '1', APK_FAIL: '1' });
  assert.equal(r.status, 7);
  // Output capture is unaffected: progress stays on stderr.
  r = run(t, 'x=$(apk --print-arch 2>/dev/null); echo "[$x]"', { HOMEDROID_JOB: '1' });
  assert.equal(r.stdout.trim(), '[apk args: --progress-fd 3 --print-arch]');
});

test('wget shim is transparent outside a job and for non-file downloads', () => {
  const t = setup();
  let r = run(t, `wget -q -O ${path.join(t.root, 'plain.tgz')} https://example.test/a.tgz`, {});
  assert.equal(r.status, 0);
  assert.equal(r.stderr, '');
  r = run(t, 'wget -q -O - https://example.test/a.json', { HOMEDROID_JOB: '1' });
  assert.equal(r.stderr, '', 'stdout downloads are not tracked');
  const log = fs.readFileSync(path.join(t.root, 'wget.log'), 'utf8');
  assert.ok(!/--spider/.test(log), 'no extra request when there is no file to measure');
});

test('wget shim reports bytes of the output file and total from Content-Length', () => {
  const t = setup();
  const out = path.join(t.root, 'a.tgz');
  const r = run(t, `wget -q -O ${out} https://example.test/a.tgz`, { HOMEDROID_JOB: '1' });
  assert.equal(r.status, 0);
  const lines = r.stderr.trim().split('\n');
  assert.ok(lines.length >= 1);
  for (const l of lines) assert.match(l, /^@@homedroid-progress bytes \d+ 4096$/);
  assert.equal(fs.statSync(out).size, 4096);
  const log = fs.readFileSync(path.join(t.root, 'wget.log'), 'utf8');
  assert.match(log, /--spider -S -q https:\/\/example.test\/a.tgz/);
  assert.match(log, /wget args: -q -O \S+ https:\/\/example.test\/a.tgz/);
});

test('wget shim understands -qO and keeps the real exit code', () => {
  const t = setup();
  const out = path.join(t.root, 'b.tgz');
  const r = run(t, `wget -qO ${out} https://example.test/b.tgz || echo "rc=$?"`, { HOMEDROID_JOB: '1', WGET_FAIL: '1' });
  assert.match(r.stdout, /rc=4/);
});
