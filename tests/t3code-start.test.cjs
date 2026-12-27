// Run with node --test tests/t3code-start.test.cjs (no dependencies).
// Runs T3 Code's start script against a fake phone: offline, and with what the module's first version left behind.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {spawnSync} = require('node:child_process');

const script = JSON.parse(fs.readFileSync('app/src/main/assets/apps.json', 'utf8')).find(a => a.id === 't3code').services[0].run[2];

function phone(t) {
  const r = fs.mkdtempSync(path.join(os.tmpdir(), 't3code-start-'));
  t.after(() => fs.rmSync(r, {recursive: true, force: true}));
  const at = p => path.join(r, p);
  const put = (p, text, mode) => { fs.mkdirSync(path.dirname(at(p)), {recursive: true}); fs.writeFileSync(at(p), text, {mode}); };
  const sh = '#!/bin/sh\n';
  put('bin/curl', sh + 'exit 22\n', 0o755);
  // Debian's package tools: `missing` lists what is not installed, `calls` what was run. Offline, apt-get fails.
  put('missing', '');
  put('bin/dpkg-query', `${sh}shift 3\nfor p; do s=$(sed -n "s/^$p //p" '${at('missing')}'); echo "$p \${s:-installed}"; done\n`, 0o755);
  put('bin/dpkg', `${sh}echo "dpkg $*" >> '${at('calls')}'\n`, 0o755);
  put('bin/apt-get', `${sh}echo "apt-get $*" >> '${at('calls')}'\nif [ -e '${at('offline')}' ]; then echo 'E: no network' >&2; exit 100; fi
case "$*" in *install*) : > '${at('missing')}';; esac\necho 'Reading package lists...'\n`, 0o755);
  put('opt/t3', sh + 'exit 0\n', 0o755);
  put('opt/.version', '0.1.18');
  fs.mkdirSync(at('image'), {recursive: true}); fs.mkdirSync(at('home'), {recursive: true});
  const text = script.replaceAll('/mnt/image-root', '@I').replaceAll('/usr/local/bin', '@B').replaceAll('/usr/lib/', '@L/').replaceAll('/opt/t3code', '@O')
    .replaceAll('/srv/projects', '@P').replaceAll('/root', '@H').replace(/^exec .*$/m, 'echo STARTED "$T3CODE_HOST_ID"')
    .replaceAll('@I', at('image')).replaceAll('@B', at('local')).replaceAll('@L', at('lib')).replaceAll('@O', at('opt')).replaceAll('@P', at('projects')).replaceAll('@H', at('home'));
  const start = (extra = '') => spawnSync('/bin/sh', ['-ec', text], {env: {PATH: `${extra ? at(extra) + ':' : ''}${at('bin')}:/usr/bin:/bin`}, encoding: 'utf8'});
  return {at, put, start, read: p => fs.readFileSync(at(p), 'utf8'), has: p => fs.existsSync(at(p))};
}

test('agents and logins move out of the image once and never replace newer ones', t => {
  const p = phone(t);
  p.put('image/.claude/login', 'old'); p.put('image/.codex/auth', 'codex'); p.put('image/.codex/.tmp/x', 'cache'); p.put('image/.profile', 'image');
  p.put('home/.profile', 'mine');
  const first = p.start();
  assert.equal(first.status, 0, first.stderr);
  assert.equal(p.read('home/.claude/login'), 'old'); assert.equal(p.read('home/.codex/auth'), 'codex');
  assert.equal(p.has('home/.codex/.tmp'), false); assert.equal(p.read('home/.profile'), 'mine');
  p.put('image/.late/x', 'late');
  assert.equal(p.start().stdout, first.stdout, 'same host id on the next start');
  assert.match(first.stdout, /STARTED [0-9a-f]{32}\n$/);
  assert.equal(p.has('home/.late'), false, 'moved only once');
});

test('a move that fails stops the start, keeps the login and is finished next time', t => {
  const p = phone(t);
  p.put('image/.claude/login', 'old');
  p.put('broken/mv', '#!/bin/sh\nexit 1\n', 0o755);
  assert.notEqual(p.start('broken').status, 0);
  assert.equal(p.read('image/.claude/login'), 'old');
  assert.equal(p.start().status, 0);
  assert.equal(p.read('home/.claude/login'), 'old');
});

test('without a network T3 Code still starts and a Node.js already there keeps working', t => {
  const p = phone(t);
  p.put('opt/nodejs/bin/node', '#!/bin/sh\necho mine\n', 0o755);
  fs.symlinkSync('nodejs/bin/node', p.at('opt/node'));
  const res = p.start();
  assert.equal(res.status, 0, res.stderr);
  assert.match(res.stdout, /Could not install node.*\n[\s\S]*STARTED/);
  assert.equal(fs.readlinkSync(p.at('opt/node')), 'nodejs/bin/node');
  assert.equal(p.has('opt/gh'), false);
});

test('a Codex cache that proot cannot delete does not stop the start', t => {
  const p = phone(t);
  p.put('image/.codex/auth', 'codex'); p.put('image/.codex/.tmp/plugins/x', 'cache');
  p.put('stuck/rm', '#!/bin/sh\ncase "$*" in *.codex/.tmp*) echo "Directory not empty" >&2; exit 1;; esac\nexec /bin/rm "$@"\n', 0o755);
  const res = p.start('stuck');
  assert.equal(res.status, 0, res.stderr);
  assert.equal(p.read('home/.codex/auth'), 'codex');
  assert.equal(p.has('home/.codex/.tmp'), false);
});

test("the packages T3 Code's browser needs are installed once", t => {
  const p = phone(t);
  p.put('missing', 'libnss3 not-installed\n');
  const first = p.start();
  assert.equal(first.status, 0, first.stderr);
  assert.match(first.stdout, /^Installing what T3 Code's browser needs\.\.\.\nSTARTED/m, 'a success adds nothing else to the log');
  const calls = p.read('calls').trim().split('\n');
  assert.equal(calls.length, 3);
  assert.match(calls[0], /^dpkg .*--configure -a$/, 'finishes an install that a killed app left half done');
  assert.match(calls[1], /^apt-get .*update$/);
  assert.match(calls[2], /^apt-get .*install -y --no-install-recommends libnss3 .*libgbm1 .*fonts-liberation$/);
  assert.equal(p.start().status, 0);
  assert.equal(p.read('calls').trim().split('\n').length, 3, 'the next start runs no package tool');
});

test("a package that is only half installed is not taken for installed", t => {
  const p = phone(t);
  p.put('missing', 'fonts-liberation half-configured\n');
  assert.equal(p.start().status, 0);
  assert.match(p.read('calls'), /install -y/);
});

test("without a network T3 Code starts without its browser's packages and tries again next time", t => {
  const p = phone(t);
  p.put('missing', 'libnss3 not-installed\n'); p.put('offline', '');
  const res = p.start();
  assert.equal(res.status, 0, res.stderr);
  assert.match(res.stdout, /E: no network\nCould not install it; trying again on the next start\nSTARTED/);
  fs.rmSync(p.at('offline'));
  const next = p.start();
  assert.doesNotMatch(next.stdout, /Could not install it/);
  assert.equal(p.read('missing'), '');
});
