// Guards the proot patch that has the kernel kill a module's programs when its proot gets killed. Without it
// those in a session of their own stay behind, and Chromium's keep a CPU core busy each.
const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const { spawnSync } = require('node:child_process');

const root = path.join(__dirname, '..');

test('a killed proot leaves no program behind', (t) => {
  const r = spawnSync('bash', [path.join(root, 'native/tests/exit-kill-test.sh')], { encoding: 'utf8' });
  if (r.status === 77) return t.skip(r.stderr.trim());
  assert.equal(r.status, 0, r.stdout + r.stderr);
  assert.match(r.stdout, /exit-kill ok/);
});
