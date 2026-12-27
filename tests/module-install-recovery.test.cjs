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

// --- BrightBean's database ------------------------------------------------------------------

function brightbean(t) {
  const box = sandbox(t, {
    'su-exec': 'shift; exec "$@"',
    chown: ':',
    initdb: 'echo initdb >> "$ROOT/calls"; echo 17 > "$2/PG_VERSION"',
    pg_ctl: ':',
    psql: '[ ! -e "$ROOT/db" ] || echo 1',
    createdb: 'echo createdb >> "$ROOT/calls"; [ -z "${FAIL_CREATEDB:-}" ] || exit 1; [ ! -e "$ROOT/db" ] || exit 1; : > "$ROOT/db"',
    postgres: 'echo serve >> "$ROOT/calls"',
  });
  const script = app('brightbean').services.find(s => s.name === 'db').run[2]
    .replaceAll('/var/lib/brightbean-studio/postgres', box.file('pg'))
    .replaceAll('/run/brightbean-postgres', box.file('sock'));
  const start = env => box.run(script, { POSTGRES_PASSWORD: 'x', ...env });
  const calls = () => fs.readFileSync(box.file('calls'), 'utf8').trim().split('\n');
  return { ...box, start, calls };
}

test('BrightBean creates its database again after dying between initdb and createdb', { skip: !posix }, t => {
  const db = brightbean(t);
  assert.notEqual(db.start({ FAIL_CREATEDB: '1' }).status, 0);
  const res = db.start();
  assert.equal(res.status, 0, res.stderr);
  assert.deepEqual(db.calls(), ['initdb', 'createdb', 'createdb', 'serve']);
  assert.ok(fs.existsSync(db.file('pg/.homedroid-db-ready')));
});

test('an existing BrightBean database without the marker is kept', { skip: !posix }, t => {
  const db = brightbean(t);
  db.write('pg/PG_VERSION', '17\n');
  db.write('pg/base/rows', 'data');
  db.write('db');
  const res = db.start();
  assert.equal(res.status, 0, res.stderr);
  assert.deepEqual(db.calls(), ['serve']);
  assert.equal(fs.readFileSync(db.file('pg/base/rows'), 'utf8'), 'data');
  assert.ok(fs.existsSync(db.file('pg/.homedroid-db-ready')));
});
