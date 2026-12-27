// Run with node --test tests/flow-sync-run.test.cjs (no dependencies).
// Exercise the Flow Sync OCI entry wrapper without pulling or running the upstream image.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {spawnSync} = require('node:child_process');
const catalog = JSON.parse(fs.readFileSync(path.join(__dirname, '../app/src/main/assets/apps.json'), 'utf8'));
const app = catalog.find(a => a.id === 'flow-sync');

test('Flow Sync creates one persistent claim token and passes it to the upstream entrypoint', t => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flow-sync-run-'));
  t.after(() => fs.rmSync(dir, {recursive: true, force: true}));
  const entry = path.join(dir, 'node.cjs');
  const captured = path.join(dir, 'captured.json');
  fs.writeFileSync(entry, 'require("node:fs").writeFileSync(process.env.CAPTURE, JSON.stringify({token: process.env.FLOW_SYNC_ADMIN_TOKEN}));\n');
  const wrapper = app.services[0].run[1]
    .replace("'/data/admin_token'", JSON.stringify(path.join(dir, 'admin_token')))
    .replace("'/app/node.cjs'", JSON.stringify(entry));
  const run = () => spawnSync(process.execPath, ['-e', wrapper], {
    encoding: 'utf8', env: {...process.env, CAPTURE: captured},
  });
  const first = run();
  assert.equal(first.status, 0, first.stderr);
  const tokenPath = path.join(dir, 'admin_token');
  const token = fs.readFileSync(tokenPath, 'utf8').trim();
  assert.match(token, /^[0-9a-f]{64}$/);
  assert.equal(fs.statSync(tokenPath).mode & 0o777, 0o600);
  assert.deepEqual(JSON.parse(fs.readFileSync(captured, 'utf8')), {token});
  fs.rmSync(captured);
  const second = run();
  assert.equal(second.status, 0, second.stderr);
  assert.equal(fs.readFileSync(tokenPath, 'utf8').trim(), token);
  assert.deepEqual(JSON.parse(fs.readFileSync(captured, 'utf8')), {token});
});
