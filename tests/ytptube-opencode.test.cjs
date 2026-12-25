'use strict';
// YTPTube and opencode catalog entries: static safety properties, plus the opencode install and
// start scripts from apps.json run against fakes (no network, no root, paths moved into a temp dir).
// Run with node --test tests/ytptube-opencode.test.cjs (no dependencies).
const {test} = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {spawnSync} = require('node:child_process');

const catalog = JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'app/src/main/assets/apps.json'), 'utf8'));
const byId = Object.fromEntries(catalog.map(a => [a.id, a]));
const ytptube = byId.ytptube;
const opencode = byId.opencode;

test('every catalog module has its own port', () => {
  const seen = new Map();
  for (const a of catalog.filter(x => x.port)) { // 0: a command-line program, without a port
    assert.ok(!seen.has(a.port), `${a.id} and ${seen.get(a.port)} both use port ${a.port}`);
    seen.set(a.port, a.id);
  }
  assert.ok(![8080, 8090, 8091, 8191, 8800, 8801].includes(ytptube.port));
  assert.ok(![8080, 8090, 8091, 8191, 8800, 8801].includes(opencode.port));
});

test('YTPTube is pinned by digest, keeps data and downloads apart and does not phone home for updates', () => {
  assert.match(ytptube.images.server, /^ghcr\.io\/arabcoders\/ytptube@sha256:[0-9a-f]{64}$/);
  assert.equal(ytptube.update.kind, 'oci');
  assert.equal(ytptube.setupNotice, true, 'the first visitor creates the admin account');
  const svc = ytptube.services[0];
  assert.equal(ytptube.services.length, 1);
  assert.equal(svc.env.YTP_PORT, String(ytptube.port));
  assert.equal(svc.env.YTP_CHECK_FOR_UPDATES, 'false');
  assert.equal(svc.env.YTP_CONSOLE_ENABLED, 'false');
  assert.equal(svc.env.YTP_BGUTIL_ENABLED, 'false');
  // File-browser actions stay at YTPTube's own default (off); the catalog must not force it so the user's config/.env can turn it on.
  assert.ok(!('YTP_BROWSER_CONTROL_ENABLED' in svc.env), 'the user\'s .env decides YTP_BROWSER_CONTROL_ENABLED');
  assert.deepEqual(svc.binds, [['@data/config', '/config'], ['@storage', '/downloads']]);
  assert.equal(ytptube.storage.path, '/downloads');
  // Starting never fetches code: yt-dlp is the one in the pinned image, updated by pinning a newer image.
  const run = svc.run[2];
  const code = run.split('\n').filter(l => !l.startsWith('#')).join('\n');
  assert.ok(!/upgrader|pip |uv /.test(code), 'start must not install packages');
  assert.match(code, /exec \/opt\/python\/bin\/python \/app\/app\/main\.py --ytp-process$/);
  assert.equal(svc.env.YTP_YTDLP_AUTO_UPDATE, 'false');
});

test('opencode listens on loopback only and never takes its password from the module settings', () => {
  assert.equal(opencode.openable, false);
  const run = opencode.run[2];
  assert.match(run, /exec \/usr\/local\/bin\/opencode serve --hostname 127\.0\.0\.1 --port 4096$/);
  assert.equal(opencode.port, 4096);
  assert.ok(!Object.keys(opencode.env).some(k => /PASSWORD|KEY|TOKEN/i.test(k)), 'secrets stay out of Spec.env');
  assert.ok(!/0\.0\.0\.0|--mdns|--cors|--service/.test(run + JSON.stringify(opencode.env)));
  assert.equal(opencode.env.OPENCODE_DISABLE_AUTOUPDATE, '1', 'opencode reads its update setting only from the user config folder');
  assert.equal(opencode.env.OPENCODE_DISABLE_FREE_MODELS, '1', 'without this it sends code to opencode\'s free models with no provider configured');
  assert.deepEqual(opencode.connection, {username: 'opencode', passwordFile: '/var/lib/opencode/.homedroid-password'});
  assert.deepEqual(opencode.data, ['/var/lib/opencode']);
  assert.equal(opencode.storage.path, '/srv/opencode', 'default working folder is a module folder, not the phone');
});

test('opencode description says plainly what it can do and how to keep it private', () => {
  const d = opencode.description;
  assert.match(d, /runs commands/);
  assert.match(d, /sends your code to the AI provider you configure/);
  assert.match(d, /Tailnet \(never Funnel\)/);
  assert.match(d, /not a sandbox/);
});

// ---- the opencode install and start scripts, run against fakes ------------------------------

const REAL_ARCHIVE_NAME = {aarch64: 'opencode-linux-arm64-musl.tar.gz', x86_64: 'opencode-linux-x64-musl.tar.gz'};

function sandbox(t) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'opencode-run-'));
  t.after(() => fs.rmSync(root, {recursive: true, force: true}));
  const bin = path.join(root, 'fakebin');
  fs.mkdirSync(bin);
  const log = path.join(root, 'calls.log');
  fs.writeFileSync(path.join(bin, 'apk'), `#!/bin/sh\nif [ "$1" = --print-arch ]; then echo "$FAKE_ARCH"; exit 0; fi\necho "apk $*" >> "${log}"\n`, {mode: 0o755});
  fs.writeFileSync(path.join(bin, 'wget'), `#!/bin/sh\necho "wget $*" >> "${log}"\nout=""\nwhile [ $# -gt 0 ]; do case $1 in -O) out=$2; shift ;; esac; shift; done\ncp "$FAKE_TGZ" "$out"\n`, {mode: 0o755});
  // A tiny program that records how it was started.
  const src = path.join(root, 'src');
  fs.mkdirSync(src);
  fs.writeFileSync(path.join(src, 'opencode'),
    `#!/bin/sh\nprintf '%s|%s|%s|%s\\n' "$*" "$OPENCODE_PASSWORD" "$(pwd)" "$HOME" > "${root}/started.log"\n`, {mode: 0o755});
  const tgz = path.join(root, 'opencode.tgz');
  assert.equal(spawnSync('tar', ['czf', tgz, '-C', src, 'opencode']).status, 0);
  const sha = crypto.createHash('sha256').update(fs.readFileSync(tgz)).digest('hex');
  return {root, bin, log, tgz, sha};
}

// Moves the guest paths into the sandbox and swaps the pinned checksum of the real release for the fake archive's.
function localize(script, sb, arch, pinnedSha) {
  let s = script.replace(/\/(usr\/local|etc\/opencode|var\/lib\/opencode|srv\/opencode)/g, `${sb.root}/$1`);
  const real = new RegExp(`(SUM=)[0-9a-f]{64}`, 'g');
  if (pinnedSha) s = s.replace(real, `$1${pinnedSha}`);
  return s;
}

function mk(sb) {
  for (const d of ['usr/local/bin', 'usr/local/share', 'etc/opencode']) fs.mkdirSync(path.join(sb.root, d), {recursive: true});
}

function runInstall(sb, arch, pinnedSha) {
  mk(sb);
  return spawnSync('sh', ['-ec', localize(opencode.install, sb, arch, pinnedSha)], {
    encoding: 'utf8',
    env: {...process.env, PATH: `${sb.bin}:${process.env.PATH}`, FAKE_ARCH: arch, FAKE_TGZ: sb.tgz},
  });
}

test('the pinned release checksums and URLs match the version and the CPU', () => {
  for (const [arch, name] of Object.entries(REAL_ARCHIVE_NAME)) {
    const line = new RegExp(`${arch}\\)\\s+T=([a-z0-9-]+); SUM=([0-9a-f]{64})`).exec(opencode.install);
    assert.ok(line, `pinned entry for ${arch}`);
    assert.equal(`opencode-${line[1]}.tar.gz`, name, 'musl builds only: Alpine is musl');
  }
  assert.match(opencode.install, /releases\/download\/v\$VER\/opencode-\$T\.tar\.gz/);
  assert.match(opencode.install, /no build for this CPU/);
});

test('install verifies the download, installs atomically, writes the stamp last and keeps one password', t => {
  const sb = sandbox(t);
  const r = runInstall(sb, 'aarch64', sb.sha);
  assert.equal(r.status, 0, r.stderr + r.stdout);
  const bin = path.join(sb.root, 'usr/local/bin/opencode');
  assert.ok(fs.existsSync(bin) && (fs.statSync(bin).mode & 0o111) !== 0);
  assert.equal(fs.readFileSync(path.join(sb.root, 'usr/local/share/opencode.version'), 'utf8'), opencode.update.target);
  assert.deepEqual(fs.readdirSync(path.join(sb.root, 'usr/local/bin')), ['opencode'], 'no temporary files left behind');
  assert.ok(!fs.existsSync(path.join(sb.root, 'usr/local/share/opencode-dl')));

  const pw = path.join(sb.root, 'var/lib/opencode/.homedroid-password');
  const password = fs.readFileSync(pw, 'utf8').trim();
  assert.match(password, /^[0-9a-f]{48}$/);
  if (process.platform !== 'win32') assert.equal(fs.statSync(pw).mode & 0o777, 0o600);

  const policy = JSON.parse(fs.readFileSync(path.join(sb.root, 'etc/opencode/opencode.json'), 'utf8'));
  assert.deepEqual(policy, {share: 'disabled', update: 'disable', automations: false});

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
  assert.ok(!fs.existsSync(path.join(sb.root, 'usr/local/bin/opencode')));
  assert.ok(!fs.existsSync(path.join(sb.root, 'usr/local/share/opencode.version')));
  assert.ok(!fs.existsSync(path.join(sb.root, 'usr/local/share/opencode-dl')));
});

test('a CPU without a build stops before downloading anything', t => {
  const sb = sandbox(t);
  const r = runInstall(sb, 'armv7', sb.sha);
  assert.notEqual(r.status, 0);
  assert.match(r.stdout, /no build for this CPU/);
  assert.ok(!fs.existsSync(sb.log) || !/wget/.test(fs.readFileSync(sb.log, 'utf8')));
});

test('start reads the password from its file, binds loopback and works from the projects folder', t => {
  const sb = sandbox(t);
  assert.equal(runInstall(sb, 'aarch64', sb.sha).status, 0);
  const password = fs.readFileSync(path.join(sb.root, 'var/lib/opencode/.homedroid-password'), 'utf8').trim();
  // The fake binary from the archive records its start; run the module's own start script.
  const r = spawnSync('sh', ['-ec', localize(opencode.run[2], sb)], {encoding: 'utf8', env: {...process.env, HOME: path.join(sb.root, 'var/lib/opencode/home')}});
  assert.equal(r.status, 0, r.stderr);
  const [args, pw, cwd, home] = fs.readFileSync(path.join(sb.root, 'started.log'), 'utf8').trim().split('|');
  assert.equal(args, 'serve --hostname 127.0.0.1 --port 4096');
  assert.equal(pw, password);
  assert.equal(fs.realpathSync(cwd), fs.realpathSync(path.join(sb.root, 'srv/opencode')));
  assert.ok(home.endsWith('/var/lib/opencode/home'));
  assert.ok(!r.stdout.includes(password) && !r.stderr.includes(password), 'the password is never printed');
});

test('start refuses to run without a password file instead of letting opencode make its own', t => {
  const sb = sandbox(t);
  mk(sb);
  fs.mkdirSync(path.join(sb.root, 'var/lib/opencode'), {recursive: true});
  const r = spawnSync('sh', ['-ec', localize(opencode.run[2], sb)], {encoding: 'utf8'});
  assert.notEqual(r.status, 0);
  assert.match(r.stdout, /Missing the opencode password/);
});
