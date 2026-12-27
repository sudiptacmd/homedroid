'use strict';
// The coding agent modules (Claude Code, Codex, Antigravity CLI, T3 Code): static safety properties, plus
// their helper app/src/main/assets/coding-agents.sh run against fakes (no network, no root, in a temp dir).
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
const COMMANDS = {'claude-code': 'claude', codex: 'codex', antigravity: 'agy', t3code: 't3'};
const MAIN = {'claude-code': 'claude', codex: 'bin/codex', antigravity: 'antigravity', t3code: 't3-9/t3'};
const TOOLS = ['claude-code', 'codex', 'antigravity'];

test('the agents are tools without a port or a process; T3 Code is a loopback server', () => {
  for (const id of TOOLS) {
    assert.equal(byId[id].port, 0);
    assert.deepEqual(byId[id].run, []);
    assert.equal(byId[id].command, COMMANDS[id]);
  }
  assert.equal(byId.t3code.port, 3773);
  assert.match(helper, /start --host 127\.0\.0\.1 --port 3773 --no-browser/);
  assert.doesNotMatch(helper, /0\.0\.0\.0|--lan|--tailscale-serve/);
  for (const id of Object.keys(COMMANDS)) assert.equal(byId[id].openable, false);
});

test('each description says what the agent does and how far it reaches', () => {
  for (const id of Object.keys(COMMANDS)) {
    assert.match(byId[id].description, /runs commands on this phone/);
    assert.match(byId[id].description, /sends? your code to/);
  }
  assert.match(byId.codex.description, /sandbox does not work here/);
  for (const id of ['claude-code', 'antigravity', 't3code']) assert.match(byId[id].description, /not a sandbox/);
  assert.match(byId.t3code.description, /Tailnet \(never Funnel\)/);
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
  assert.deepEqual(byId.t3code.run, [at, 'run', 't3code']);
  // T3 Code runs a small Node.js helper to sign in to Antigravity and to start its sessions.
  assert.match(byId.t3code.install, /^apk add [^\n]*\bnodejs\b/);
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
const HOST_TOOLS = ['sh', 'tar', 'xz', 'sha256sum', 'dd', 'mkfifo'].every(x => spawnSync('sh', ['-c', `command -v ${x}`]).status === 0);
const skip = process.platform === 'win32' ? 'needs a POSIX shell' : !HOST_TOOLS ? 'needs sh, tar, xz, sha256sum, dd and mkfifo' : false;

/** A .deb: an ar archive with debian-binary, control.tar.xz (odd-sized, so it is padded) and data.tar.xz. */
function deb(file, dataTar) {
  const member = (name, data) => Buffer.concat([Buffer.from(name.padEnd(16) + '0'.padEnd(12) + '0'.padEnd(6) + '0'.padEnd(6) + '100644'.padEnd(8) + String(data.length).padEnd(10) + '`\n'), data, Buffer.alloc(data.length % 2, '\n')]);
  fs.writeFileSync(file, Buffer.concat([Buffer.from('!<arch>\n'), member('debian-binary', Buffer.from('2.0\n')), member('control.tar.xz', Buffer.from('odd')), member('data.tar.xz', fs.readFileSync(dataTar))]));
}

function sandbox(t, arch = 'aarch64') {
  const top = fs.mkdtempSync(path.join(os.tmpdir(), 'coding-agents-'));
  t.after(() => fs.rmSync(top, {recursive: true, force: true}));
  const root = path.join(top, 'root'), bin = path.join(top, 'fakebin'), files = path.join(top, 'files'), log = path.join(top, 'calls.log');
  for (const d of [root, path.join(root, 'tmp'), bin, files]) fs.mkdirSync(d);
  fs.writeFileSync(log, '');
  fs.writeFileSync(path.join(bin, 'apk'), '#!/bin/sh\ncase "$*" in\n--print-arch) echo "$FAKE_ARCH" ;;\n"info -e gcompat") [ -n "$FAKE_GCOMPAT" ] ;;\nesac\n', {mode: 0o755});
  // Serves files/<last part of the address>; an address listed in $FAKE_DOWN fails.
  fs.writeFileSync(path.join(bin, 'wget'), `#!/bin/sh\necho "$4" >> "${log}"\ncase $4 in "\${FAKE_DOWN:-none}"*) exit 1 ;; esac\ncp "${files}/\${4##*/}" "$3"\n`, {mode: 0o755});
  let script = helper;
  const pack = (args, cwd) => assert.equal(spawnSync('tar', args, {cwd}).status, 0);
  for (const line of helper.split('\n')) {
    const pin = /^\s+([a-z0-9-]+)\/(\w+)\)\s+v=([\d.]+); echo "\$v (\S+) ([0-9a-f]{64})"/.exec(line);
    if (!pin || pin[2] !== arch) continue;
    const [, id, , version, url, sum] = pin, src = path.join(top, 'src-' + id), main = path.join(src, MAIN[id]);
    fs.mkdirSync(path.dirname(main), {recursive: true});
    // Records how it was started.
    fs.writeFileSync(main, `#!/bin/sh\nprintf '%s|%s\\n' "$*" "$(pwd)" >> "${top}/started.log"\nenv > "${top}/env.log"\necho "hello"\necho "  pairingUrl: http://127.0.0.1:3773/pair#token=SECRET"\necho "Token: SECRET" >&2\necho "bye"\n`, {mode: 0o755});
    const file = path.join(files, path.basename(url).replace('$v', version));
    pack(['czf', file, '-C', src, ...fs.readdirSync(src)]);
    script = script.replace(sum, sha(file));
  }
  const triplet = arch === 'aarch64' ? 'aarch64-linux-gnu' : 'x86_64-linux-gnu';
  const libs = {libc6: ['libc.so.6', 'ld-linux-aarch64.so.1', 'ld-linux-x86-64.so.2'], 'libgcc-s1': ['libgcc_s.so.1'], 'libstdc++6': ['libstdc++.so.6']};
  const versions = {GLIBC: /^GLIBC=(\S+)$/m.exec(helper)[1], GCC: /^GCC=(\S+)$/m.exec(helper)[1]};
  for (const m of helper.matchAll(/^main\/\S+\/([^_/]+)_\$\{(GLIBC|GCC)\}_(arm64|amd64)\.deb ([0-9a-f]{64})$/gm)) {
    if ((m[3] === 'arm64') !== (arch === 'aarch64')) continue;
    const src = path.join(top, 'deb-' + m[1]), dir = path.join(src, 'usr/lib', triplet), tar = path.join(top, m[1] + '.tar.xz');
    fs.mkdirSync(dir, {recursive: true});
    for (const l of libs[m[1]]) fs.writeFileSync(path.join(dir, l), m[1]);
    pack(['cJf', tar, '-C', src, './usr']);
    const file = path.join(files, `${m[1]}_${versions[m[2]]}_${m[3]}.deb`);
    deb(file, tar);
    script = script.replace(m[4], sha(file));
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
  return {top, root, files, triplet, run, read, has, downloads, command};
}

for (const arch of ['aarch64', 'x86_64']) {
  test(`installs all four on ${arch}, with stamps the catalog expects, and removes them without a trace`, {skip}, t => {
    const sb = sandbox(t, arch);
    for (const id of Object.keys(COMMANDS)) {
      const r = sb.run(['install', id]);
      assert.equal(r.status, 0, r.stdout + r.stderr);
      assert.equal(sb.read(`usr/local/share/${id}.version`), byId[id].update.target);
      assert.ok(fs.statSync(path.join(sb.root, 'usr/local/bin', COMMANDS[id])).mode & 0o111);
      assert.ok(!sb.has(`opt/.${id}-new`), 'no temporary files left behind');
    }
    const ld = arch === 'aarch64' ? 'lib/ld-linux-aarch64.so.1' : 'lib64/ld-linux-x86-64.so.2';
    assert.equal(fs.readlinkSync(path.join(sb.root, ld)), `/usr/lib/${sb.triplet}/${path.basename(ld)}`);
    assert.equal(sb.downloads().length, 7, 'four programs and one glibc of three packages');

    // Reinstalling, or updating to the same pin, downloads nothing.
    for (const id of Object.keys(COMMANDS)) assert.equal(sb.run(['install', id]).status, 0);
    assert.equal(sb.downloads().length, 7);

    // glibc stays for as long as one module needs it.
    assert.equal(sb.run(['remove', 'antigravity']).status, 0);
    assert.ok(sb.has(`usr/lib/${sb.triplet}/libc.so.6`));
    for (const id of ['t3code', 'codex', 'claude-code']) assert.equal(sb.run(['remove', id]).status, 0);
    assert.ok(!sb.has(`usr/lib/${sb.triplet}`));
    assert.throws(() => fs.lstatSync(path.join(sb.root, ld)));
    for (const d of ['opt', 'usr/local/bin', 'usr/local/share']) assert.deepEqual(fs.readdirSync(path.join(sb.root, d)), []);
    assert.ok(sb.has('srv/t3code'), 'projects are kept');
  });
}

test('a failed update keeps the installed version', {skip}, t => {
  const sb = sandbox(t);
  assert.equal(sb.run(['install', 'codex']).status, 0);
  fs.writeFileSync(path.join(sb.root, 'usr/local/share/codex.version'), '0.1.0');
  const archive = fs.readdirSync(sb.files).find(f => f.startsWith('codex-'));
  fs.appendFileSync(path.join(sb.files, archive), 'tampered');
  const r = sb.run(['install', 'codex']);
  assert.notEqual(r.status, 0);
  assert.match(r.stdout, /Checksum mismatch/);
  assert.equal(sb.read('usr/local/share/codex.version'), '0.1.0', 'still reported as outdated');
  assert.ok(sb.has('opt/codex/bin/codex'));
  assert.ok(!sb.has('opt/.codex-new'));
});

test('glibc comes from Debian’s mirror when the snapshot archive is down, and not over gcompat', {skip}, t => {
  const sb = sandbox(t);
  const refused = sb.run(['install', 'antigravity'], {FAKE_GCOMPAT: '1'});
  assert.notEqual(refused.status, 0);
  assert.match(refused.stdout, /gcompat/);
  assert.equal(sb.downloads().length, 0);
  const r = sb.run(['install', 'antigravity'], {FAKE_DOWN: 'https://snapshot.debian.org'});
  assert.equal(r.status, 0, r.stdout + r.stderr);
  assert.ok(sb.downloads().some(u => u.startsWith('https://deb.debian.org/')));
});

test('a CPU without a build stops before downloading, and so does an unknown module', {skip}, t => {
  const sb = sandbox(t);
  for (const id of Object.keys(COMMANDS)) {
    const r = sb.run(['install', id], {FAKE_ARCH: 'armv7'});
    assert.notEqual(r.status, 0);
    assert.match(r.stdout, /no build for this phone's CPU/);
  }
  assert.equal(sb.run(['install', '../x']).status, 2);
  assert.equal(sb.run(['run', 'codex']).status, 2);
  assert.equal(sb.downloads().length, 0);
});

test('the commands turn off self-updates and pass their arguments on', {skip}, t => {
  const sb = sandbox(t);
  for (const id of Object.keys(COMMANDS)) assert.equal(sb.run(['install', id]).status, 0);
  const env = () => fs.readFileSync(path.join(sb.top, 'env.log'), 'utf8');

  assert.equal(sb.command('claude', ['-p', 'two words']).status, 0);
  assert.match(fs.readFileSync(path.join(sb.top, 'started.log'), 'utf8'), /^-p two words\|/);
  assert.match(env(), /^DISABLE_AUTOUPDATER=1$/m);
  const settings = path.join(sb.root, 'root/.claude/.claude.json');
  assert.equal(fs.readFileSync(settings, 'utf8'), '{}\n');
  assert.equal(fs.statSync(settings).mode & 0o777, 0o600);
  fs.writeFileSync(settings, '{"mine": 1}');
  assert.equal(sb.command('claude').status, 0);
  assert.equal(fs.readFileSync(settings, 'utf8'), '{"mine": 1}', 'existing settings are left alone');

  assert.equal(sb.command('agy').status, 0);
  assert.match(env(), /^AGY_CLI_DISABLE_AUTO_UPDATE=1$/m);
  assert.equal(sb.command('t3').status, 0);
  assert.match(env(), /^T3CODE_TELEMETRY_ENABLED=false$/m);
  assert.match(sb.read('etc/codex/config.toml'), /^check_for_update_on_startup = false$/m);
  assert.doesNotMatch(sb.read('etc/codex/config.toml'), /sandbox_mode|approval_policy/);
  assert.equal(JSON.parse(sb.read('etc/t3code/policy.json')).settings.defaultRuntimeMode.value, 'approval-required');

  // The user's own changes survive an update.
  fs.writeFileSync(path.join(sb.root, 'etc/codex/config.toml'), 'mine = true\n');
  assert.equal(sb.run(['install', 'codex']).status, 0);
  assert.equal(sb.read('etc/codex/config.toml'), 'mine = true\n');
});

test('T3 Code starts in Projects, with IDs that stay the same, and keeps pairing tokens out of the log',
  {skip: skip || !fs.existsSync('/proc/sys/kernel/random/uuid') && 'needs Linux'}, t => {
    const sb = sandbox(t);
    assert.equal(sb.run(['install', 't3code']).status, 0);
    const wrapper = path.join(sb.root, 'usr/local/bin/t3');
    fs.writeFileSync(wrapper, fs.readFileSync(wrapper, 'utf8').replace('exec /opt/', `exec ${sb.root}/opt/`));
    const ids = () => ['root/.t3/userdata/environment-id', 'root/.t3/usage-host-id'].map(sb.read);
    const first = sb.run(['run', 't3code']);
    assert.equal(first.status, 0, first.stderr);
    const made = ids();
    for (const id of made) assert.match(id, /^[0-9a-f-]{36}\n$/);
    assert.equal(sb.run(['run', 't3code']).status, 0);
    assert.deepEqual(ids(), made);
    for (const r of [first]) {
      assert.match(r.stdout, /hello\nbye/);
      assert.ok(!(r.stdout + r.stderr).includes('SECRET'), 'a pairing token must not reach the log');
    }
    const [args, cwd] = fs.readFileSync(path.join(sb.top, 'started.log'), 'utf8').split('\n')[0].split('|');
    assert.match(args, /^start --host 127\.0\.0\.1 --port 3773 --no-browser /);
    assert.equal(fs.realpathSync(cwd), fs.realpathSync(path.join(sb.root, 'srv/t3code')));
    assert.ok(!sb.has('tmp/.t3code-log'));
  });
