// Guards the proot patch that answers 32-bit ARM time64 syscalls itself (#258, #203).
// Runs the host C test of its pure helpers (needs a C compiler; skipped without one) and checks
// the patch still wires them into both places proot sees a syscall.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { spawnSync } = require('node:child_process');

const root = path.join(__dirname, '..');
const patch = fs.readFileSync(path.join(root, 'native/patches/proot-time64-clock.patch'), 'utf8');

test('time64 helpers pass the host C test', (t) => {
  const r = spawnSync('bash', [path.join(root, 'native/tests/time64-test.sh')], { encoding: 'utf8' });
  if (r.status === 77) return t.skip('no C compiler');
  assert.equal(r.status, 0, r.stdout + r.stderr);
  assert.match(r.stdout, /time64 ok/);
});

test('patch hooks the ptrace sysenter stage and the SIGSYS handler on ARM EABI only', () => {
  assert.match(patch, /\+\+\+ b\/src\/syscall\/enter\.c/);
  assert.match(patch, /\+\+\+ b\/src\/tracee\/seccomp\.c/);
  assert.match(patch, /\+\+\+ b\/src\/syscall\/time64\.h/);
  // enter.c (PROOT_NO_SECCOMP) and seccomp.c (SIGSYS) both call the emulation on the raw number.
  assert.match(patch, /\+\s+if \(emulate_time64_syscall\(tracee, peek_reg\(tracee, ORIGINAL, SYSARG_NUM\)/);
  assert.match(patch, /\+\s+if \(emulate_time64_syscall\(tracee, peek_reg\(tracee, CURRENT, SYSARG_NUM\)/);
  assert.match(patch, /\+#if defined\(ARCH_ARM_EABI\)/);
});

test('patch is picked up by build-proot.sh and applies after the earlier proot patches', () => {
  const script = fs.readFileSync(path.join(root, 'native/build-proot.sh'), 'utf8');
  assert.match(script, /patches\/proot-\*\.patch/);
  assert.ok(fs.existsSync(path.join(root, 'native/patches/proot-unknown-syscall-sigsys.patch')));
});

test('the ARM fallback hides the vDSO only on request and uses the same flags for the probe and launch', () => {
  assert.match(patch, /\+\+\+ b\/src\/extension\/fake_id0\/fake_id0\.c/);
  assert.match(patch, /\+#if defined\(ARCH_ARM_EABI\)\n\+\s+case AT_SYSINFO_EHDR:[\s\S]*?getenv\("PROOT_NO_VDSO"\)/);
  const kt = fs.readFileSync(
    path.join(root, 'app/src/main/java/dev/homedroid/Alpine.kt'), 'utf8');
  assert.match(kt, /date \+%s/);
  assert.match(kt, /AlpineClockCore\.probePassed/);
  assert.match(kt, /AlpineClockCore\.selectFlags\(paths\.libDir\.name == "arm"/);
  assert.match(kt, /pb\.environment\(\)\.putAll\(flags\)/);
  assert.match(kt, /putAll\(prootFlags\(\)\)/);
});
