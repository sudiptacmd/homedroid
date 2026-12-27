'use strict';
// The coding agent modules (for now Claude Code): static safety properties, plus their helper
// app/src/main/assets/coding-agents.sh run against fakes (no network, no root, in a temp dir).
// Run with node --test tests/coding-agents.test.cjs (no dependencies).
const {test} = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {spawnSync} = require('node:child_process');

const ASSETS = path.join(__dirname, '..', 'app/src/main/assets');
const catalog = JSON.parse(fs.readFileSync(path.join(ASSETS, 'apps.json'), 'utf8'));
const helper = fs.readFileSync(path.join(ASSETS, 'coding-agents.sh'), 'utf8');
const byId = Object.fromEntries(catalog.map(a => [a.id, a]));
const COMMANDS = {'claude-code': 'claude'};
const MAIN = {'claude-code': 'claude'};

test('the agents are tools without a port, a process or an Open button', () => {
  for (const id of Object.keys(COMMANDS)) {
    assert.equal(byId[id].port, 0);
    assert.deepEqual(byId[id].run, []);
    assert.equal(byId[id].services, undefined);
    assert.equal(byId[id].command, COMMANDS[id]);
    assert.equal(byId[id].openable, false);
  }
  assert.doesNotMatch(helper, /0\.0\.0\.0|--host|--port/, 'the helper starts no server');
});

test('each description says what the agent does and how far it reaches', () => {
  for (const id of Object.keys(COMMANDS)) {
    assert.match(byId[id].description, /runs commands on this phone/);
    assert.match(byId[id].description, /sends? your code to/);
    assert.match(byId[id].description, /not a sandbox/);
  }
});

test('the phone, the dashboard and the catalog say the same', () => {
  const strings = fs.readFileSync(path.join(__dirname, '..', 'app/src/main/res/values/strings.xml'), 'utf8');
  const dashboard = fs.readFileSync(path.join(ASSETS, 'dashboard.html'), 'utf8');
  for (const id of Object.keys(COMMANDS)) {
    const text = byId[id].description;
    assert.ok(strings.includes(`<string name="apps_${id.replace('-', '_')}_description">${text}</string>`), `${id} on the phone`);
    assert.ok(dashboard.includes(`en: {description: '${text}'`), `${id} on the dashboard`);
  }
});

test('Alpine keeps the helper where the catalog calls it', () => {
  const alpine = fs.readFileSync(path.join(__dirname, '..', 'app/src/main/java/dev/homedroid/Alpine.kt'), 'utf8');
  const at = /const val CODING_AGENTS = "([^"]+)"/.exec(alpine)[1];
  assert.match(alpine, /writeGuestHelper\("coding-agents\.sh", CODING_AGENTS\)/);
  for (const id of Object.keys(COMMANDS)) {
    assert.ok(byId[id].install.endsWith(`\n${at} install ${id}`));
    assert.equal(byId[id].uninstall, `${at} remove ${id}`);
  }
});

test('every deletion insists on a non-empty path', () => {
  for (const line of helper.split('\n').filter(l => /\brm -/.test(l))) {
    for (const v of line.slice(line.indexOf('rm -')).matchAll(/"\$[A-Za-z{][^"]*"/g)) {
      assert.match(v[0], /^"\$\{[A-Za-z_]+:\?\}/, line.trim());
    }
  }
});

// ---- the helper, run against fakes ----------------------------------------------------------

const sha = file => crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
const HOST_TOOLS = ['sh', 'tar', 'sha256sum'].every(x => spawnSync('sh', ['-c', `command -v ${x}`]).status === 0);
const skip = process.platform === 'win32' ? 'needs a POSIX shell' : !HOST_TOOLS ? 'needs sh, tar and sha256sum' : false;

function sandbox(t, arch = 'aarch64') {
  const top = fs.mkdtempSync(path.join(os.tmpdir(), 'coding-agents-'));
  t.after(() => fs.rmSync(top, {recursive: true, force: true}));
  const root = path.join(top, 'root'), bin = path.join(top, 'fakebin'), files = path.join(top, 'files'), log = path.join(top, 'calls.log');
  for (const d of [root, bin, files]) fs.mkdirSync(d);
  fs.writeFileSync(log, '');
  fs.writeFileSync(path.join(bin, 'apk'), '#!/bin/sh\ncase "$*" in\n--print-arch) echo "$FAKE_ARCH" ;;\nesac\n', {mode: 0o755});
  // Serves files/<last part of the address>.
  fs.writeFileSync(path.join(bin, 'wget'), `#!/bin/sh\necho "$4" >> "${log}"\ncp "${files}/\${4##*/}" "$3"\n`, {mode: 0o755});
  let script = helper;
  for (const line of helper.split('\n')) {
    const pin = /^\s+([a-z0-9-]+)\/(\w+)\)\s+v=([\d.]+); echo "\$v (\S+) ([0-9a-f]{64})"/.exec(line);
    if (!pin || pin[2] !== arch) continue;
    const [, id, , version, url, sum] = pin, src = path.join(top, 'src-' + id), main = path.join(src, MAIN[id]);
    fs.mkdirSync(path.dirname(main), {recursive: true});
    // Records how it was started.
    fs.writeFileSync(main, `#!/bin/sh\nprintf '%s\\n' "$*" >> "${top}/started.log"\nenv > "${top}/env.log"\n`, {mode: 0o755});
    const file = path.join(files, path.basename(url).replace('$v', version));
    assert.equal(spawnSync('tar', ['czf', file, '-C', src, ...fs.readdirSync(src)]).status, 0);
    script = script.replace(sum, sha(file));
  }
  const sh = path.join(top, 'coding-agents.sh');
  fs.writeFileSync(sh, script);
  const run = (args, env = {}) => spawnSync('sh', [sh, ...args], {encoding: 'utf8',
    env: {...process.env, PATH: `${bin}:${process.env.PATH}`, HOME: path.join(root, 'root'), CODING_AGENTS_ROOT: root, FAKE_ARCH: arch, ...env}});
  const read = p => fs.readFileSync(path.join(root, p), 'utf8');
  const has = p => fs.existsSync(path.join(root, p));
  const downloads = () => fs.readFileSync(log, 'utf8').split('\n').filter(Boolean);
  // The wrappers name the real /opt; point the copy under test into the sandbox.
  const command = (name, args = [], env = {}) => {
    const file = path.join(top, 'run-' + name);
    fs.writeFileSync(file, read('usr/local/bin/' + name).replaceAll('exec /opt/', `exec ${root}/opt/`));
    return spawnSync('sh', [file, ...args], {encoding: 'utf8', env: {PATH: process.env.PATH, HOME: path.join(root, 'root'), ...env}});
  };
  return {top, root, files, run, read, has, downloads, command};
}

for (const arch of ['aarch64', 'x86_64']) {
  test(`installs on ${arch}, with the stamp the catalog expects, and removes without a trace`, {skip}, t => {
    const sb = sandbox(t, arch);
    for (const id of Object.keys(COMMANDS)) {
      const r = sb.run(['install', id]);
      assert.equal(r.status, 0, r.stdout + r.stderr);
      assert.equal(sb.read(`usr/local/share/${id}.version`), byId[id].update.target);
      assert.ok(fs.statSync(path.join(sb.root, 'usr/local/bin', COMMANDS[id])).mode & 0o111);
      assert.ok(!sb.has(`opt/.${id}-new`), 'no temporary files left behind');
    }
    const n = Object.keys(COMMANDS).length;
    assert.equal(sb.downloads().length, n);

    // Reinstalling, or updating to the same pin, downloads nothing.
    for (const id of Object.keys(COMMANDS)) assert.equal(sb.run(['install', id]).status, 0);
    assert.equal(sb.downloads().length, n);

    fs.mkdirSync(path.join(sb.root, 'root/.claude'), {recursive: true});
    for (const id of Object.keys(COMMANDS)) assert.equal(sb.run(['remove', id]).status, 0);
    for (const d of ['opt', 'usr/local/bin', 'usr/local/share']) assert.deepEqual(fs.readdirSync(path.join(sb.root, d)), []);
    assert.ok(sb.has('root/.claude'), 'the sign-in is kept');
  });
}

test('a failed update keeps the installed version', {skip}, t => {
  const sb = sandbox(t);
  assert.equal(sb.run(['install', 'claude-code']).status, 0);
  fs.writeFileSync(path.join(sb.root, 'usr/local/share/claude-code.version'), '0.1.0');
  const archive = fs.readdirSync(sb.files).find(f => f.startsWith('claude-'));
  fs.appendFileSync(path.join(sb.files, archive), 'tampered');
  const r = sb.run(['install', 'claude-code']);
  assert.notEqual(r.status, 0);
  assert.match(r.stdout, /Checksum mismatch/);
  assert.equal(sb.read('usr/local/share/claude-code.version'), '0.1.0', 'still reported as outdated');
  assert.ok(sb.has('opt/claude-code/claude'));
  assert.ok(!sb.has('opt/.claude-code-new'));
});

test('a CPU without a build stops before downloading, and so does an unknown module or command', {skip}, t => {
  const sb = sandbox(t);
  for (const id of Object.keys(COMMANDS)) {
    const r = sb.run(['install', id], {FAKE_ARCH: 'armv7'});
    assert.notEqual(r.status, 0);
    assert.match(r.stdout, /no build for this phone's CPU/);
  }
  assert.equal(sb.run(['install', '../x']).status, 2);
  assert.equal(sb.run(['install', 'codex']).status, 2);
  assert.equal(sb.run(['run', 'claude-code']).status, 2);
  assert.equal(sb.downloads().length, 0);
});

test('the command turns off self-updates, passes its arguments on and keeps the settings safe', {skip}, t => {
  const sb = sandbox(t);
  assert.equal(sb.run(['install', 'claude-code']).status, 0);
  const env = () => fs.readFileSync(path.join(sb.top, 'env.log'), 'utf8');

  assert.equal(sb.command('claude', ['-p', 'two words']).status, 0);
  assert.match(fs.readFileSync(path.join(sb.top, 'started.log'), 'utf8'), /^-p two words$/m);
  assert.match(env(), /^DISABLE_AUTOUPDATER=1$/m);
  const settings = path.join(sb.root, 'root/.claude/.claude.json');
  assert.equal(fs.readFileSync(settings, 'utf8'), '{}\n');
  assert.equal(fs.statSync(settings).mode & 0o777, 0o600);
  fs.writeFileSync(settings, '{"mine": 1}');
  assert.equal(sb.command('claude').status, 0);
  assert.equal(fs.readFileSync(settings, 'utf8'), '{"mine": 1}', 'existing settings are left alone');
});
