'use strict';
// Checks the Frigate catalog entry and exercises its start wrapper: loopback-only listeners,
// first-run config, and capturing Frigate's generated admin password for Connection details.
// Run with node --test tests/frigate.test.cjs (no dependencies).
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {spawnSync} = require('node:child_process');

const catalog = JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'app/src/main/assets/apps.json'), 'utf8'));
const frigate = catalog.find(a => a.id === 'frigate');
const server = frigate.services[0];

test('Frigate pins its image by digest, exposes only the authenticated UI and keeps media movable', () => {
  assert.ok(frigate, 'frigate catalog entry missing');
  assert.equal(frigate.port, 8971, 'port 8971 is the authenticated UI; 5000 is internal');
  assert.deepEqual(frigate.arches, ['arm64', 'amd64']);
  assert.equal(frigate.update.kind, 'oci');
  for (const ref of Object.values(frigate.images)) {
    assert.match(ref, /@sha256:[0-9a-f]{64}$/, 'images must pin an immutable digest');
    assert.ok(!ref.endsWith(':latest'));
  }
  assert.deepEqual(server.binds.map(([, guest]) => guest), ['/config', '/media/frigate', '/tmp/cache']);
  assert.equal(server.binds[0][0], '@data/frigate/config', 'config and database stay in the module data folder');
  assert.equal(server.binds[1][0], '@storage', 'recordings live in the movable storage folder');
  assert.equal(frigate.storage.path, '/media/frigate');
  assert.deepEqual(frigate.connection, {username: 'admin', passwordFile: '@data/frigate/config/.homedroid-password'});
});

test('the default config binds Frigate and go2rtc to loopback only', () => {
  const run = server.run.join(' ');
  for (const line of [
    'internal: 127.0.0.1:5000', 'external: 8971',
    'api:\n    listen: 127.0.0.1:1984', 'rtsp:\n    listen: 127.0.0.1:8554', 'webrtc:\n    listen: 127.0.0.1:8555',
  ]) assert.ok(run.includes(line), `missing ${line}`);
  assert.doesNotMatch(run, /0\.0\.0\.0/, 'nothing may listen on every interface');
  assert.match(run, /enabled: false/, 'MQTT is off until the user configures a broker');
  assert.match(run, /tls:\n  enabled: false/, '8971 is plain HTTP behind Homedroid/Tailscale, like other modules');
  assert.equal(server.env.FRIGATE_DEVICE_ACLS, 'false', 'device ACL setup is skipped: there is no device to pass');
  assert.equal(server.env.FRIGATE_RUN_AS_ROOT, 'true', 'proot has one real uid, so privilege drops are skipped');
});

test('the start script boots the s6-rc graph directly, since /init requires PID 1', () => {
  const run = server.run[2];
  for (const line of [
    'env UID=0 USER=root EUID=0 GID=0 GROUP=root EGID=0 /package/admin/s6-overlay/libexec/preinit',
    's6-svscan /run/service &', 's6-rc-compile', 's6-rc-init -c /run/s6/db /run/service',
    's6-rc -u change top', 's6-svscanctl -t /run/service',
  ]) assert.ok(run.includes(line), `missing ${line}`);
  // The supervision tree must be up before s6-rc initializes, as in s6-overlay stage 2.
  assert.ok(run.indexOf('s6-svscan /run/service') < run.indexOf('s6-rc-compile'));
  assert.ok(run.indexOf('s6-rc-init') < run.indexOf('s6-rc -u change top'));
});

function runWrapper(t, initBody, {existingConfig, existingPassword} = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'frigate-run-'));
  t.after(() => fs.rmSync(dir, {recursive: true, force: true}));
  const configDir = path.join(dir, 'config');
  fs.mkdirSync(configDir);
  if (existingConfig) fs.writeFileSync(path.join(configDir, 'config.yml'), existingConfig);
  if (existingPassword) fs.writeFileSync(path.join(configDir, '.homedroid-password'), existingPassword);
  const init = path.join(dir, 'fake-init');
  fs.writeFileSync(init, initBody, {mode: 0o755});
  // Test the config/password preamble only, then run a fake init instead of the s6 graph.
  // "/config/" keeps the ".yml" in "/config/config.yml" from being replaced too.
  const preamble = server.run[2].split("# Frigate's /init")[0];
  const script = preamble.replaceAll('/config/', configDir + '/') + `exec ${init}\n`;
  const r = spawnSync('bash', ['-c', script], {encoding: 'utf8'});
  return {dir, configDir, r, config: () => fs.readFileSync(path.join(configDir, 'config.yml'), 'utf8')};
}

test('first start writes the loopback config and captures the generated admin password', t => {
  const {configDir, r, config} = runWrapper(t,
    `printf '%s\\n' '***    Auth is enabled, but no users exist.          ***' '***    Password: 0123456789abcdef0123456789abcdef   ***' 'ready'; exit 0`);
  assert.equal(r.status, 0, r.stderr);
  assert.match(config(), /external: 8971/);
  assert.match(config(), /version: 0\.18-0/);
  assert.equal(fs.readFileSync(path.join(configDir, '.homedroid-password'), 'utf8'), '0123456789abcdef0123456789abcdef\n');
  // The whole log is still forwarded to Homedroid's service log.
  assert.match(r.stdout, /Auth is enabled, but no users exist/);
  assert.match(r.stdout, /ready/);
});

test('an existing config is never overwritten, and a saved password is never replaced', t => {
  const first = runWrapper(t,
    `printf '%s\\n' '***    Password: fedcba9876543210fedcba9876543210   ***'; exit 0`,
    {existingConfig: 'mqtt:\n  enabled: false\n# my cameras\n'});
  assert.equal(first.config(), 'mqtt:\n  enabled: false\n# my cameras\n');
  const second = runWrapper(t,
    `printf '%s\\n' '***    Password: fedcba9876543210fedcba9876543210   ***'; exit 0`,
    {existingPassword: 'saved\n'});
  assert.equal(fs.readFileSync(path.join(second.configDir, '.homedroid-password'), 'utf8'), 'saved\n');
});

test('a short or non-hex password line is ignored', t => {
  for (const line of ['***    Password: abc   ***', '***    Password: zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz   ***']) {
    const {configDir, r} = runWrapper(t, `printf '%s\\n' '${line}'; exit 0`);
    assert.equal(r.status, 0);
    assert.ok(!fs.existsSync(path.join(configDir, '.homedroid-password')), line);
  }
});
