// The proot patch for Android 4.14 kernels (#311) must stay off when the kernel version is 5.2 or
// newer, or can't be read. Runs the host C test of its version check, which needs a C compiler.
const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const { spawnSync } = require('node:child_process');

test('is_kernel_older_than handles the 5.2 boundary and malformed releases', (t) => {
  const script = path.join(__dirname, '../native/tests/rerun-kernel-test.sh');
  const r = spawnSync('bash', [script], { encoding: 'utf8', timeout: 60_000 });
  if (r.status === 77) return t.skip('no C compiler');
  assert.equal(r.status, 0, r.stdout + r.stderr);
  assert.match(r.stdout, /rerun kernel ok/);
});
