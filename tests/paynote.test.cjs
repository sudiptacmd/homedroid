'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {spawnSync} = require('node:child_process');

const root = path.join(__dirname, '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');
const catalog = JSON.parse(read('app/src/main/assets/apps.json'));
const byId = Object.fromEntries(catalog.map(a => [a.id, a]));
const paynote = byId.paynote;
const dashboard = read('app/src/main/assets/dashboard.html').replace(/\r\n/g, '\n');
const licenses = read('app/src/main/assets/module-icons/LICENSES.txt').replace(/\r\n/g, '\n');

test('PayNote has its own port and isolated stamp/connection settings', () => {
  const seen = new Map();
  for (const a of catalog) {
    assert.ok(!seen.has(a.port), `${a.id} and ${seen.get(a.port)} both use port ${a.port}`);
    seen.set(a.port, a.id);
  }
  assert.equal(paynote.port, 8787);
  assert.deepEqual(paynote.arches, ['arm64', 'amd64']);
  assert.equal(paynote.setupNotice, undefined);
  assert.deepEqual(paynote.data, ['/var/lib/paynote']);
  assert.equal(paynote.storage, undefined);
  assert.deepEqual(paynote.update, {kind: 'stamp', file: '/usr/local/share/paynote.version', target: '0.4.0'});
  assert.deepEqual(paynote.connection, {username: 'admin@paynote.local', passwordFile: '/var/lib/paynote/.homedroid-password'});
  assert.deepEqual(paynote.run, ['node', '--experimental-strip-types', '/opt/paynote/server/src/index.ts']);
  assert.equal(paynote.env.PORT, '8787');
  assert.equal(paynote.env.PAYNOTE_DATA_DIR, '/var/lib/paynote');
  assert.ok(!Object.keys(paynote.env).some(k => /PASSWORD|KEY|TOKEN/i.test(k)), 'secrets stay out of Spec.env');
});

test('PayNote install verifies a pinned SHA-256, bootstraps privately and writes the stamp last', () => {
  const s = paynote.install;
  assert.match(s, /^VER=0\.4\.0$/m);
  assert.match(s, /^SUM=[0-9a-f]{64}$/m);
  assert.match(s, /URL=https:\/\/github\.com\/NeedEvery\/PayNote\/releases\/download\/v\$VER\/paynote-homedroid-v\$VER\.tar\.gz$/m);
  assert.match(s, /echo "\$SUM  paynote\.tgz" \| sha256sum -c - >\/dev\/null \|\|/);
  assert.match(s, /--email=admin@paynote\.local .*--password-file=\/var\/lib\/paynote\/\.homedroid-password --disable-public-signup --quiet/);
  assert.ok(!/npm (install|ci|run build)/.test(s), 'no on-device build');
  assert.ok(s.indexOf('mv /usr/local/share/paynote.version.new /usr/local/share/paynote.version') >
    s.indexOf('/opt/paynote/scripts/admin.mjs'), 'stamp is written after bootstrap succeeds');
});

test('PayNote icon, dashboard copy and docs are wired', () => {
  assert.ok(fs.existsSync(path.join(root, 'app/src/main/assets/module-icons/paynote.png')));
  assert.match(licenses, /PayNote\n=======\n\nMIT License\n\nCopyright \(c\) 2026 hemanta-gayen/);
  assert.match(read('THIRD_PARTY.md'), /paynote\.png \| \[NeedEvery\/PayNote\/public\/paynote\.png\]/);
  assert.ok(dashboard.includes("'paynote'"));
  const paynoteBlock = /paynote: \{\n([\s\S]*?)\n  \},/.exec(dashboard);
  assert.ok(paynoteBlock, 'localizedModules.paynote exists');
  for (const locale of ['en', "'pt-BR'", 'ar', 'ru']) {
    assert.match(paynoteBlock[1], new RegExp(`^    ${locale}: \\{description: .*note: .*\\},$`, 'm'), `${locale} has paynote copy`);
  }
  assert.ok(read('README.md').includes('| PayNote |') && read('README.md').includes('## Receipts and payments (PayNote)'));
  assert.ok(read('site/index.html').includes('<th scope="row">PayNote</th>'));
  assert.ok(read('site/faq/index.html').includes('<th scope="row">PayNote (receipts and payments)</th>'));
  assert.ok(read('site/llms-full.txt').includes('PayNote: 8787 ('));
});

function sandbox(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'paynote-run-'));
  t.after(() => fs.rmSync(dir, {recursive: true, force: true}));
  fs.mkdirSync(path.join(dir, 'usr/local/share'), {recursive: true});
  const bin = path.join(dir, 'fakebin');
  fs.mkdirSync(bin);
  const log = path.join(dir, 'calls.log');
  fs.writeFileSync(path.join(bin, 'apk'), `#!/bin/sh\necho "apk $*" >> "${log}"\n`, {mode: 0o755});
  fs.writeFileSync(path.join(bin, 'wget'), `#!/bin/sh\necho "wget $*" >> "${log}"\nout=""\nwhile [ $# -gt 0 ]; do case $1 in -O) out=$2; shift ;; esac; shift; done\ncp "$FAKE_TGZ" "$out"\n`, {mode: 0o755});
  fs.writeFileSync(path.join(bin, 'node'), `#!/bin/sh\necho "node $*" >> "${log}"\n`, {mode: 0o755});
  const pkg = path.join(dir, 'pkg', 'paynote-homedroid-v0.4.0');
  fs.mkdirSync(path.join(pkg, 'server/src'), {recursive: true});
  fs.mkdirSync(path.join(pkg, 'scripts'), {recursive: true});
  fs.mkdirSync(path.join(pkg, 'dist'), {recursive: true});
  fs.writeFileSync(path.join(pkg, 'server/src/index.ts'), 'export {};\n');
  fs.writeFileSync(path.join(pkg, 'scripts/admin.mjs'), '// fake\n');
  fs.writeFileSync(path.join(pkg, 'dist/index.html'), '<html></html>\n');
  const tgz = path.join(dir, 'paynote.tgz');
  const tarPath = p => process.platform === 'win32' ? p.replace(/^([A-Za-z]):/, m => '/' + m[0].toLowerCase()) : p;
  assert.equal(spawnSync('tar', ['czf', tarPath(tgz), '-C', tarPath(path.join(dir, 'pkg')), 'paynote-homedroid-v0.4.0']).status, 0);
  const sha = crypto.createHash('sha256').update(fs.readFileSync(tgz)).digest('hex');
  return {dir, bin, log, tgz, sha};
}

function localize(script, sb, pinnedSha) {
  const base = process.platform === 'win32' ? sb.dir.replace(/^([A-Za-z]):/, m => '/' + m[0].toLowerCase()).replace(/\\/g, '/') : sb.dir;
  let s = script.replace(/\/(usr\/local|var\/lib|opt)/g, `${base}/$1`).replace(/\bcd \/;/g, `cd ${base};`);
  if (pinnedSha) s = s.replace(/SUM=[0-9a-f]{64}/g, `SUM=${pinnedSha}`);
  return s;
}

function runInstall(sb, pinnedSha) {
  return spawnSync('sh', ['-ec', localize(paynote.install, sb, pinnedSha)], {
    encoding: 'utf8',
    env: {...process.env, PATH: `${sb.bin}:${process.env.PATH}`, FAKE_TGZ: sb.tgz},
  });
}

test('PayNote install unpacks, generates one password, bootstraps privately and keeps it on reinstall', t => {
  const sb = sandbox(t);
  const r = runInstall(sb, sb.sha);
  assert.equal(r.status, 0, r.stderr + r.stdout);
  assert.equal(fs.readFileSync(path.join(sb.dir, 'usr/local/share/paynote.version'), 'utf8'), '0.4.0');
  assert.ok(fs.existsSync(path.join(sb.dir, 'opt/paynote/server/src/index.ts')));
  assert.ok(!fs.existsSync(path.join(sb.dir, 'opt/paynote-dl')));
  assert.ok(!fs.existsSync(path.join(sb.dir, 'opt/paynote.old')));

  const pw = path.join(sb.dir, 'var/lib/paynote/.homedroid-password');
  const password = fs.readFileSync(pw, 'utf8').trim();
  assert.match(password, /^[0-9a-f]{48}$/);
  if (process.platform !== 'win32') assert.equal(fs.statSync(pw).mode & 0o777, 0o600);

  const calls = fs.readFileSync(sb.log, 'utf8').split('\n').filter(Boolean);
  const bootstrap = calls.find(l => l.startsWith('node ') && l.includes('admin.mjs'));
  assert.ok(bootstrap, 'runs admin bootstrap');
  assert.match(bootstrap, /--password-file=[^ ]+\.homedroid-password --disable-public-signup --quiet$/);
  assert.ok(!r.stdout.includes(password) && !r.stderr.includes(password), 'password is never printed');

  assert.equal(runInstall(sb, sb.sha).status, 0);
  assert.equal(fs.readFileSync(pw, 'utf8').trim(), password, 'reinstall keeps the password');
  const after = fs.readFileSync(sb.log, 'utf8').split('\n').filter(Boolean);
  assert.equal(after.filter(l => l.startsWith('wget')).length, 2, 'one download per install');
});

test('a PayNote bundle that fails SHA-256 verification installs nothing and writes no stamp', t => {
  const sb = sandbox(t);
  const r = runInstall(sb, null);
  assert.notEqual(r.status, 0);
  assert.match(r.stdout, /Checksum mismatch/);
  assert.ok(!fs.existsSync(path.join(sb.dir, 'opt/paynote')));
  assert.ok(!fs.existsSync(path.join(sb.dir, 'usr/local/share/paynote.version')));
  assert.ok(!fs.existsSync(path.join(sb.dir, 'opt/paynote-dl')));
});
