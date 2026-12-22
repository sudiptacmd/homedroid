'use strict';
// Checks the ByteStash catalog entry and exercises its start wrapper: the admin is seeded once
// from a private generated password, sign-ups stay closed, and a failed seed does not start the
// server. Run with node --test tests/bytestash.test.cjs (no dependencies).
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {spawnSync} = require('node:child_process');

const catalog = JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'app/src/main/assets/apps.json'), 'utf8'));
const bytestash = catalog.find(a => a.id === 'bytestash');
const server = bytestash.services[0];

test('ByteStash pins a versioned image, uses port 5000 and keeps snippets in the module data folder', () => {
  assert.ok(bytestash, 'bytestash catalog entry missing');
  assert.equal(bytestash.port, 5000);
  assert.equal(bytestash.update.kind, 'oci');
  for (const ref of Object.values(bytestash.images)) {
    assert.match(ref, /:1\.6\.3$/, `${ref} must pin the release tag`);
    assert.ok(!ref.endsWith(':latest'));
  }
  assert.deepEqual(server.binds, [['@data/bytestash', '/data/snippets']]);
  assert.deepEqual(bytestash.connection, {username: 'admin', passwordFile: '@data/bytestash/.homedroid-password'});
});

test('the service closes sign-ups and creates its admin from a private password', () => {
  assert.equal(server.env.ALLOW_NEW_ACCOUNTS, 'false');
  assert.equal(server.env.ALLOW_PASSWORD_CHANGES, 'true');
  assert.equal(server.env.JWT_SECRET, '{{secret}}');
  const run = server.run[2];
  assert.match(run, /userRepository\.create\('admin', pw\)/);
  assert.match(run, /setAdmin\(user\.id, true\)/);
  assert.match(run, /updatePassword\(existing\.id, pw\)/);
  // The seed finishes before the server starts, and the marker is written only after it succeeds.
  assert.ok(run.indexOf('node /tmp/homedroid-seed.mjs') < run.indexOf('exec node src/app.js'));
  assert.ok(run.indexOf('> "$d/.homedroid-admin"') > run.indexOf('node /tmp/homedroid-seed.mjs'));
});

function sandbox(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'bytestash-run-'));
  t.after(() => fs.rmSync(dir, {recursive: true, force: true}));
  const bin = path.join(dir, 'bin');
  fs.mkdirSync(bin);
  const log = path.join(dir, 'calls.log');
  fs.writeFileSync(path.join(bin, 'node'), `#!/bin/sh
echo "$*" >> "${log}"
case "$1" in
  *seed.mjs) cp "$1" "${log}.seed"; [ "$FAIL_SEED" = 1 ] && exit 1 ;;
esac
exit 0
`, {mode: 0o755});
  const script = server.run[2]
    .replaceAll('/data/snippets', path.join(dir, 'data'))
    .replaceAll('/tmp/homedroid-seed.mjs', path.join(dir, 'seed.mjs'));
  const run = (env = {}) => spawnSync('sh', ['-ec', script], {encoding: 'utf8', env: {...process.env, PATH: `${bin}:${process.env.PATH}`, ...env}});
  return {
    dir, run,
    data: path.join(dir, 'data'),
    password: () => fs.readFileSync(path.join(dir, 'data/.homedroid-password'), 'utf8').trim(),
    calls: () => fs.existsSync(log) ? fs.readFileSync(log, 'utf8').trim().split('\n') : [],
    seeded: () => fs.existsSync(path.join(dir, 'data/.homedroid-admin')),
  };
}

test('the first start seeds one admin, then reuses its password', t => {
  const sb = sandbox(t);
  const first = sb.run();
  assert.equal(first.status, 0, first.stderr);
  const password = sb.password();
  assert.match(password, /^[0-9a-f]{32}$/);
  if (process.platform !== 'win32') assert.equal(fs.statSync(path.join(sb.data, '.homedroid-password')).mode & 0o777, 0o600);
  assert.ok(sb.seeded());
  assert.deepEqual(sb.calls(), [path.join(sb.dir, 'seed.mjs'), 'src/app.js']);
  const seed = fs.readFileSync(path.join(sb.dir, 'calls.log.seed'), 'utf8');
  assert.match(seed, /initializeDatabase\(\{backup: false\}\)/);
  assert.match(seed, /userRepository\.create\('admin', pw\)/);

  assert.equal(sb.run().status, 0);
  assert.deepEqual(sb.calls().slice(2), ['src/app.js'], 'no second seed');
  assert.equal(sb.password(), password);
});

test('a deleted password is replaced and the admin re-seeded', t => {
  const sb = sandbox(t);
  assert.equal(sb.run().status, 0);
  const first = sb.password();
  fs.rmSync(path.join(sb.data, '.homedroid-password'));
  assert.equal(sb.run().status, 0);
  assert.notEqual(sb.password(), first);
  assert.deepEqual(sb.calls().slice(2), [path.join(sb.dir, 'seed.mjs'), 'src/app.js']);
});

test('a failed seed exits without starting the server', t => {
  const sb = sandbox(t);
  const r = sb.run({FAIL_SEED: '1'});
  assert.notEqual(r.status, 0);
  assert.match(r.stdout, /Could not create the ByteStash admin account/);
  assert.ok(!sb.seeded());
  assert.ok(!sb.calls().includes('src/app.js'));
});
