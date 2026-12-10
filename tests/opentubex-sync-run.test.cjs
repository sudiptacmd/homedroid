'use strict';
// Runs the OpenTubeX Sync start script from apps.json against a fake server: the secret is made
// once and kept, and a database migration that the server refuses is approved with exactly the
// versions it asks for, once.
// Run with node --test tests/opentubex-sync-run.test.cjs (no dependencies).
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {spawnSync} = require('node:child_process');

const apps = JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'app/src/main/assets/apps.json'), 'utf8'));
const server = apps.find(a => a.id === 'opentubex-sync').services.find(s => s.name === 'server');

// Records the secrets and approval it was started with, then behaves like the real server would
// for the pending migrations in $FAKE_PENDING: refuse without the exact approval, else "serve".
const FAKE_SERVER = `#!/bin/sh
printf '%s %s %s\\n' "$SECRET_KEY" "$USERNAME_SECRET" "\${MIGRATION_APPROVAL:-none}" >> starts.log
if [ -n "$FAKE_PENDING" ] && [ "\${MIGRATION_APPROVAL:-}" != "$FAKE_PENDING" ]; then
  echo "thread 'tokio-rt-worker' panicked at src/main.rs:317:39:" >&2
  echo "refusing to migrate an existing database; create and verify a backup, then set MIGRATION_APPROVAL=$FAKE_PENDING for this deployment" >&2
  exit 101
fi
echo "starting HTTP server at http://localhost:$PORT"
exit 0
`;

function start(t, dir, env = {}) {
  if (!dir) {
    dir = fs.mkdtempSync(path.join(os.tmpdir(), 'opentubex-sync-run-'));
    t.after(() => fs.rmSync(dir, {recursive: true, force: true}));
    fs.mkdirSync(path.join(dir, 'data'));
    fs.writeFileSync(path.join(dir, 'opentubex-sync-server'), FAKE_SERVER, {mode: 0o755});
  }
  const r = spawnSync('sh', ['-ec', server.run[2]], {cwd: dir, env: {...process.env, PORT: '8180', ...env}, encoding: 'utf8'});
  const starts = fs.readFileSync(path.join(dir, 'starts.log'), 'utf8').trim().split('\n').map(l => l.split(' '));
  return {dir, status: r.status, stdout: r.stdout, starts};
}

test('the secret is 32 random bytes, private, used for both secrets and kept across starts', t => {
  const first = start(t);
  const key = path.join(first.dir, 'data/.secret-key');
  const secret = fs.readFileSync(key, 'utf8');
  assert.match(secret, /^[0-9a-f]{64}$/);
  if (process.platform !== 'win32') assert.equal(fs.statSync(key).mode & 0o777, 0o600);
  assert.deepEqual(first.starts, [[secret, secret, 'none']]);

  const second = start(t, first.dir);
  assert.equal(fs.readFileSync(key, 'utf8'), secret);
  assert.deepEqual(second.starts.at(-1), [secret, secret, 'none']);
});

test('a refused migration is approved with exactly the versions the server names', t => {
  const r = start(t, null, {FAKE_PENDING: '202611140000000000,202612010000000000'});
  assert.deepEqual(r.starts.map(s => s[2]), ['none', '202611140000000000,202612010000000000']);
  assert.match(r.stdout, /applying database migrations 202611140000000000,202612010000000000/);
  assert.match(r.stdout, /starting HTTP server at http:\/\/localhost:8180/);
  assert.equal(fs.existsSync(path.join(r.dir, 'data/.migration-approval')), false);
});

test('a server that keeps refusing the same approval exits instead of retrying forever', t => {
  // The fake asks for a version but never accepts it, so the second start is refused again.
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'opentubex-sync-run-'));
  t.after(() => fs.rmSync(dir, {recursive: true, force: true}));
  fs.mkdirSync(path.join(dir, 'data'));
  fs.writeFileSync(path.join(dir, 'opentubex-sync-server'), FAKE_SERVER.replace('"$FAKE_PENDING" ]; then', '"$FAKE_PENDING-never" ]; then'), {mode: 0o755});
  const r = start(t, dir, {FAKE_PENDING: '202611140000000000'});
  assert.notEqual(r.status, 0);
  assert.deepEqual(r.starts.map(s => s[2]), ['none', '202611140000000000']);
});

test('a server that stops without asking for a migration fails the service', t => {
  const r = start(t);
  assert.notEqual(r.status, 0, 'the supervisor restarts a stopped server with backoff');
  assert.equal(r.starts.length, 1);
});
