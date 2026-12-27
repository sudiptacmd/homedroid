// Run with node --test tests/module-install-recovery.test.cjs (needs a POSIX sh).
// Runs the catalog's real shell scripts with stubbed tools and their paths moved into a temp folder.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');

const catalog = JSON.parse(fs.readFileSync(path.join(__dirname, '../app/src/main/assets/apps.json'), 'utf8'));
const app = id => catalog.find(a => a.id === id);
const posix = process.platform !== 'win32';

function sandbox(t, stubs) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'hd-recovery-'));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  const bin = path.join(root, 'bin');
  fs.mkdirSync(bin);
  for (const [name, body] of Object.entries(stubs)) {
    fs.writeFileSync(path.join(bin, name), `#!/bin/sh\n${body}\n`, { mode: 0o755 });
  }
  const file = p => path.join(root, p);
  const write = (p, text = '') => {
    fs.mkdirSync(path.dirname(file(p)), { recursive: true });
    fs.writeFileSync(file(p), text);
  };
  const run = (script, env = {}) => spawnSync('/bin/sh', ['-euc', script], {
    env: { ...process.env, ...env, ROOT: root, PATH: `${bin}:${process.env.PATH}` }, encoding: 'utf8',
  });
  return { root, file, write, run };
}

// --- Home Assistant -------------------------------------------------------------------------

const uv = `case $1 in
venv) for d; do :; done; mkdir -p "$d/bin"; printf new > "$d/bin/python" ;;
pip) [ -z "\${FAIL_PIP:-}" ] || { [ "$FAIL_PIP" = kill ] && kill -9 $PPID; exit 1; }; d=\${4%/bin/python}; printf new > "$d/bin/hass" ;;
esac`;

function homeAssistant(t) {
  const box = sandbox(t, { apk: ':', uv });
  const script = app('homeassistant').install
    .replaceAll('/opt/homeassistant', box.file('venv'))
    .replaceAll('/root/.cache/uv', box.file('uv-cache'))
    .replaceAll('/var/lib/homeassistant', box.file('data'));
  const hass = () => fs.existsSync(box.file('venv/bin/hass')) ? fs.readFileSync(box.file('venv/bin/hass'), 'utf8') : null;
  return { ...box, install: env => box.run(script, env), hass };
}

test('a failed Home Assistant update keeps the installed version', { skip: !posix }, t => {
  const ha = homeAssistant(t);
  ha.write('venv/bin/hass', 'old');
  assert.notEqual(ha.install({ FAIL_PIP: '1' }).status, 0);
  assert.equal(ha.hass(), 'old');
  assert.ok(!fs.existsSync(ha.file('venv.previous')));
});

test('an interrupted Home Assistant update is undone by the next run', { skip: !posix }, t => {
  const ha = homeAssistant(t);
  ha.write('venv/bin/hass', 'old');
  assert.notEqual(ha.install({ FAIL_PIP: 'kill' }).status, 0);
  assert.equal(ha.hass(), null);
  assert.notEqual(ha.install({ FAIL_PIP: '1' }).status, 0);
  assert.equal(ha.hass(), 'old');
});

test('a successful Home Assistant update drops the old venv', { skip: !posix }, t => {
  const ha = homeAssistant(t);
  ha.write('venv/bin/hass', 'old');
  const res = ha.install();
  assert.equal(res.status, 0, res.stderr);
  assert.equal(ha.hass(), 'new');
  assert.ok(fs.existsSync(ha.file('venv/.homedroid-ready')));
  assert.ok(!fs.existsSync(ha.file('venv.previous')));
  // Interrupted after the marker, before the old venv was dropped: the new one stays.
  ha.write('venv.previous/bin/hass', 'old');
  assert.notEqual(ha.install({ FAIL_PIP: '1' }).status, 0);
  assert.equal(ha.hass(), 'new');
});

