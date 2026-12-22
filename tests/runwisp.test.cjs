'use strict';
// Exercises the RunWisp catalog entry: the pinned release, then its install and start scripts
// against fake apk/wget commands and a fake runwisp binary.
// Run with node --test tests/runwisp.test.cjs (no dependencies).
const {test} = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {spawnSync} = require('node:child_process');

const catalog = JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'app/src/main/assets/apps.json'), 'utf8'));
const runwisp = catalog.find(a => a.id === 'runwisp');

test('RunWisp is a 64-bit-only loopback web app with its own data folder and password', () => {
  assert.ok(runwisp, 'runwisp catalog entry missing');
  assert.equal(runwisp.port, 9477);
  assert.deepEqual(runwisp.arches, ['arm64', 'amd64'], 'RunWisp publishes no 32-bit Linux build');
  assert.deepEqual(runwisp.data, ['/var/lib/runwisp']);
  assert.equal(runwisp.update.kind, 'stamp');
  assert.equal(runwisp.update.file, '/usr/local/share/runwisp.version');
  assert.equal(runwisp.connection.passwordFile, '/var/lib/runwisp/.homedroid-password');
  assert.match(runwisp.run[2], /--host 127\.0\.0\.1 --port 9477/);
  assert.match(runwisp.install, /check_updates = false/, 'the upstream update check is off: Homedroid updates the module');
});

// The real archive names and checksums of the pinned release, from its checksums-sha256.txt.
const REAL_ARCHIVE = {
  aarch64: ['arm64', '4f9d6247520037232910478c2d0a77283a92ce5096944e9f7ed37f4fb980fdf3'],
  x86_64: ['x64', '778bfa1c5e4f5b1f0444fec6b5164fff72fd273cd409657858c6bb3aecc07089'],
};

test('the pinned release checksums and URLs match the version and the CPU', () => {
  const ver = /^VER=(\S+)$/m.exec(runwisp.install)?.[1];
  assert.equal(runwisp.update.target, ver, 'update.target must match VER in the install script');
  for (const [arch, [name, sha]] of Object.entries(REAL_ARCHIVE)) {
    const line = new RegExp(`${arch}\\)\\s+T=(\\w+);\\s+SUM=([0-9a-f]{64})`).exec(runwisp.install);
    assert.ok(line, `pinned entry for ${arch}`);
    assert.equal(line[1], name);
    assert.equal(line[2], sha, `SHA-256 for ${arch} must match the published checksums-sha256.txt`);
  }
  assert.match(runwisp.install, /releases\/download\/v\$VER\/runwisp-linux-\$T\.tar\.gz/);
  assert.match(runwisp.install, /no build for this CPU/);
  // The checksum is verified before unpacking, and the stamp is written only after the binary is in place.
  assert.ok(runwisp.install.indexOf('sha256sum -c') < runwisp.install.indexOf('tar xzf'));
  assert.ok(runwisp.install.lastIndexOf(runwisp.update.file) > runwisp.install.indexOf('mv /usr/local/bin/runwisp.new'));
});

function sandbox(t) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'runwisp-'));
  t.after(() => fs.rmSync(root, {recursive: true, force: true}));
  const bin = path.join(root, 'fakebin');
  fs.mkdirSync(bin);
  const log = path.join(root, 'calls.log');
  fs.writeFileSync(path.join(bin, 'apk'), `#!/bin/sh\nif [ "$1" = --print-arch ]; then echo "$FAKE_ARCH"; exit 0; fi\necho "apk $*" >> "${log}"\n`, {mode: 0o755});
  fs.writeFileSync(path.join(bin, 'wget'), `#!/bin/sh\necho "wget $*" >> "${log}"\nout=""\nwhile [ $# -gt 0 ]; do case $1 in -O) out=$2; shift ;; esac; shift; done\ncp "$FAKE_TGZ" "$out"\n`, {mode: 0o755});
  // A tiny program that records how it was started.
  const src = path.join(root, 'src');
  fs.mkdirSync(src);
  fs.writeFileSync(path.join(src, 'runwisp'),
    `#!/bin/sh\nprintf '%s|%s|%s\\n' "$*" "$RUNWISP_PASSWORD" "$(pwd)" > "${root}/started.log"\n`, {mode: 0o755});
  const tgz = path.join(root, 'runwisp.tgz');
  assert.equal(spawnSync('tar', ['czf', tgz, '-C', src, 'runwisp']).status, 0);
  const sha = crypto.createHash('sha256').update(fs.readFileSync(tgz)).digest('hex');
  return {root, bin, log, tgz, sha};
}

// Moves the guest paths into the sandbox and swaps the pinned checksum for the fake archive's.
function localize(script, sb, pinnedSha) {
  let s = script.replace(/\/(usr\/local|var\/lib\/runwisp|tmp\/runwisp-dl)/g, `${sb.root}/$1`);
  if (pinnedSha) s = s.replace(/(SUM=)[0-9a-f]{64}/g, `$1${pinnedSha}`);
  return s;
}

function runInstall(sb, arch, pinnedSha) {
  for (const d of ['usr/local/bin', 'usr/local/share']) fs.mkdirSync(path.join(sb.root, d), {recursive: true});
  return spawnSync('sh', ['-ec', localize(runwisp.install, sb, pinnedSha)], {
    encoding: 'utf8',
    env: {...process.env, PATH: `${sb.bin}:${process.env.PATH}`, FAKE_ARCH: arch, FAKE_TGZ: sb.tgz},
  });
}

function runStart(sb) {
  return spawnSync('sh', ['-ec', localize(runwisp.run[2], sb)], {encoding: 'utf8'});
}

test('install verifies the download, installs atomically, writes the stamp last and keeps one password', t => {
  const sb = sandbox(t);
  const r = runInstall(sb, 'aarch64', sb.sha);
  assert.equal(r.status, 0, r.stderr + r.stdout);
  const bin = path.join(sb.root, 'usr/local/bin/runwisp');
  assert.ok(fs.existsSync(bin) && (fs.statSync(bin).mode & 0o111) !== 0);
  assert.equal(fs.readFileSync(path.join(sb.root, 'usr/local/share/runwisp.version'), 'utf8'), runwisp.update.target);
  assert.deepEqual(fs.readdirSync(path.join(sb.root, 'usr/local/bin')), ['runwisp'], 'no temporary files left behind');
  assert.ok(!fs.existsSync(path.join(sb.root, 'tmp/runwisp-dl')));

  const pw = path.join(sb.root, 'var/lib/runwisp/.homedroid-password');
  const password = fs.readFileSync(pw, 'utf8').trim();
  assert.match(password, /^[0-9a-f]{32}$/);
  if (process.platform !== 'win32') assert.equal(fs.statSync(pw).mode & 0o777, 0o600);

  const cfg = path.join(sb.root, 'var/lib/runwisp/runwisp.toml');
  assert.equal(fs.readFileSync(cfg, 'utf8'), '[daemon]\ncheck_updates = false\n');
  if (process.platform !== 'win32') assert.equal(fs.statSync(cfg).mode & 0o777, 0o600);

  // A second run (an update to the same pin, or a reinstall) neither downloads again nor changes the password.
  const downloads = () => fs.readFileSync(sb.log, 'utf8').split('\n').filter(l => l.startsWith('wget')).length;
  assert.equal(downloads(), 1);
  assert.equal(runInstall(sb, 'aarch64', sb.sha).status, 0);
  assert.equal(downloads(), 1);
  assert.equal(fs.readFileSync(pw, 'utf8').trim(), password);
});

test('a download that does not match the pinned SHA-256 installs nothing and writes no stamp', t => {
  const sb = sandbox(t);
  const r = runInstall(sb, 'x86_64', null); // keeps the real pinned checksum, which the fake archive cannot match
  assert.notEqual(r.status, 0);
  assert.match(r.stdout, /Checksum mismatch/);
  assert.ok(!fs.existsSync(path.join(sb.root, 'usr/local/bin/runwisp')));
  assert.ok(!fs.existsSync(path.join(sb.root, 'usr/local/share/runwisp.version')));
});

test('a CPU without a build stops before downloading anything', t => {
  const sb = sandbox(t);
  const r = runInstall(sb, 'armv7', sb.sha);
  assert.notEqual(r.status, 0);
  assert.match(r.stdout, /no build for this CPU/);
  assert.ok(!fs.existsSync(sb.log) || !/wget/.test(fs.readFileSync(sb.log, 'utf8')));
});

test('start reads the password from its file, binds loopback and keeps the config in the data folder', t => {
  const sb = sandbox(t);
  assert.equal(runInstall(sb, 'aarch64', sb.sha).status, 0);
  const cfg = path.join(sb.root, 'var/lib/runwisp/runwisp.toml');
  const password = fs.readFileSync(path.join(sb.root, 'var/lib/runwisp/.homedroid-password'), 'utf8').trim();
  fs.rmSync(cfg); // the start script recreates a missing config
  const r = runStart(sb);
  assert.equal(r.status, 0, r.stderr);
  assert.equal(fs.readFileSync(cfg, 'utf8'), '[daemon]\ncheck_updates = false\n');
  const [args, pw] = fs.readFileSync(path.join(sb.root, 'started.log'), 'utf8').trim().split('|');
  assert.equal(args, `--config ${cfg} --data ${sb.root}/var/lib/runwisp/data --host 127.0.0.1 --port 9477 daemon`);
  assert.equal(pw, password);
  assert.ok(!r.stdout.includes(password) && !r.stderr.includes(password), 'the password is never printed');
});

test('start refuses to run without a password file', t => {
  const sb = sandbox(t);
  fs.mkdirSync(path.join(sb.root, 'var/lib/runwisp'), {recursive: true});
  const r = runStart(sb);
  assert.notEqual(r.status, 0);
  assert.match(r.stdout, /Missing the RunWisp password/);
});
