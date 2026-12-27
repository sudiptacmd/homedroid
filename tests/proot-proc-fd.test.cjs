// Guards the proot patch that lets a program reopen its own file read-only. Without it Chromium,
// Playwright and Electron abort in every module, because they get a writable descriptor back.
const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const { spawnSync } = require('node:child_process');

const root = path.join(__dirname, '..');

test('a file reopened read-only through /proc/self/fd is read-only under proot', (t) => {
  const r = spawnSync('bash', [path.join(root, 'native/tests/proc-fd-test.sh')], { encoding: 'utf8' });
  if (r.status === 77) return t.skip(r.stderr.trim());
  assert.equal(r.status, 0, r.stdout + r.stderr);
  assert.match(r.stdout, /proc-fd ok/);
});
