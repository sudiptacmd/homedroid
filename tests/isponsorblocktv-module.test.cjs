'use strict';
// iSponsorBlockTV catalog module: digest pin, headless layout, non-crash-looping startup script,
// pairing helper validation/atomic 0600 write/no secret leak, notice pattern, and surface parity.
// Run with node --test tests/isponsorblocktv-module.test.cjs (no dependencies).
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {spawnSync} = require('node:child_process');

const root = path.join(__dirname, '..');
const catalog = JSON.parse(fs.readFileSync(path.join(root, 'app/src/main/assets/apps.json'), 'utf8'));
const resources = JSON.parse(fs.readFileSync(path.join(root, 'app/src/main/assets/resources.json'), 'utf8'));
const ispb = catalog.find(a => a.id === 'isponsorblocktv');
const svc = ispb.services[0];
const runScript = svc.run[2];

function extractPairHelper() {
  const m = runScript.match(/cat > \/usr\/local\/bin\/homedroid-isponsorblocktv-pair\.new <<'PY'\n([\s\S]*?)\nPY\n/);
  assert.ok(m, 'startup script must install /usr/local/bin/homedroid-isponsorblocktv-pair');
  return m[1] + '\n';
}

function sandbox(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'ispbtv-test-'));
  t.after(() => fs.rmSync(dir, {recursive: true, force: true}));
  const data = path.join(dir, 'data');
  const app = path.join(dir, 'app');
  const bin = path.join(dir, 'bin');
  const fakebin = path.join(dir, 'fakebin');
  for (const d of [data, app, bin, fakebin]) fs.mkdirSync(d, {recursive: true});
  return {dir, data, app, bin, fakebin};
}

function localizeStartScript(sb) {
  return runScript
    .replaceAll('/usr/local/bin/homedroid-isponsorblocktv-pair', path.join(sb.bin, 'homedroid-isponsorblocktv-pair'))
    .replaceAll('cd /app', `cd ${JSON.stringify(sb.app)}`);
}

test('isponsorblocktv catalog entry is pinned by digest, headless, and handles .pyc-only layout', () => {
  assert.ok(ispb, 'isponsorblocktv entry exists in apps.json');
  assert.equal(ispb.port, 0);
  assert.equal(ispb.openable, false);
  assert.equal(ispb.setupNotice, undefined, 'headless module uses notice pairing text, not first-visitor admin wizard banner');
  assert.deepEqual(ispb.arches, ['arm64', 'amd64']);
  assert.equal(ispb.update.kind, 'oci');
  assert.equal(
    ispb.images.server,
    'ghcr.io/dmunozv04/isponsorblocktv:v2.11.0@sha256:d1e876636754fb2b54490feebe3af4a321f7f2a932a2d57b67b2a667eea40823',
  );
  assert.equal(ispb.services.length, 1);
  assert.equal(svc.image, 'server');
  assert.equal(svc.env.iSPBTV_docker, 'True');
  assert.equal(svc.env.iSPBTV_data_dir, '/data');
  assert.deepEqual(svc.binds, [['@data/config', '/data']]);
  assert.deepEqual(svc.run.slice(0, 2), ['/bin/sh', '-ec']);
  assert.match(runScript, /exec python3 -u main\.pyc$/);
  // Upstream Dockerfile deletes .py files; startup wrapper must never depend on main.py.
  assert.doesNotMatch(runScript, /main\.py\b(?!c)/);
});

test('startup wrapper creates 0600 defaults, waits without crash-looping when unpaired, and execs once paired', t => {
  const sb = sandbox(t);
  const startedLog = path.join(sb.dir, 'started.json');
  const countFile = path.join(sb.dir, 'sleeps.txt');
  const cfgPath = path.join(sb.data, 'config.json');

  // Fake sleep writes a valid paired device on the 2nd wait tick, simulating pairing while running.
  fs.writeFileSync(path.join(sb.fakebin, 'sleep'), `#!/bin/sh
n=$(cat "${countFile}" 2>/dev/null || echo 0)
n=$((n + 1))
echo "$n" > "${countFile}"
if [ "$n" -ge 2 ]; then
  printf '{"devices":[{"screen_id":"abc123def456","name":"Living Room","offset":0}],"skip_categories":["sponsor"],"channel_whitelist":[]}\\n' > "${cfgPath}"
fi
exit 0
`, {mode: 0o755});

  // Wrap real python3 so inline helper heredocs work while `python3 -u main.pyc` records invocation.
  const realPython = spawnSync('which', ['python3'], {encoding: 'utf8'}).stdout.trim();
  fs.writeFileSync(path.join(sb.fakebin, 'python3'), `#!/bin/sh
if [ "$1" = "-u" ] && [ "$2" = "main.pyc" ]; then
  exec "${realPython}" -c 'import json, os, sys; open(sys.argv[1], "w").write(json.dumps({"cwd": os.getcwd(), "args": sys.argv[2:], "data_dir": os.environ.get("iSPBTV_data_dir")}))' "${startedLog}" "$@"
fi
exec "${realPython}" "$@"
`, {mode: 0o755});

  const res = spawnSync('/bin/sh', ['-ec', localizeStartScript(sb)], {
    env: {...process.env, iSPBTV_data_dir: sb.data, PATH: `${sb.fakebin}:${process.env.PATH}`},
    encoding: 'utf8',
    timeout: 10000,
  });
  assert.equal(res.status, 0, `stderr:\n${res.stderr}\nstdout:\n${res.stdout}`);
  assert.equal(fs.readFileSync(countFile, 'utf8').trim(), '2');
  const noticeRe = new RegExp(ispb.notice.pattern, 'm');
  const m = noticeRe.exec(res.stdout);
  assert.ok(m, `stdout must emit notice line matching ${ispb.notice.pattern}:\n${res.stdout}`);
  assert.match(m[1], /isponsorblocktv_pair <12-digit-code>/);
  assert.match(m[1], /Phone shell/);
  const started = JSON.parse(fs.readFileSync(startedLog, 'utf8'));
  assert.equal(started.cwd, sb.app);
  assert.deepEqual(started.args, ['-u', 'main.pyc']);
  assert.equal(started.data_dir, sb.data);
  const pairMode = fs.statSync(path.join(sb.bin, 'homedroid-isponsorblocktv-pair')).mode & 0o777;
  assert.equal(pairMode, 0o755);
  const dataMode = fs.statSync(sb.data).mode & 0o777;
  assert.equal(dataMode, 0o700);
});

test('startup wrapper writes valid 0600 default config.json and handles corrupt JSON without crashing', t => {
  const sb = sandbox(t);
  const cfgPath = path.join(sb.data, 'config.json');
  const realPython = spawnSync('which', ['python3'], {encoding: 'utf8'}).stdout.trim();
  const seenDefaults = path.join(sb.dir, 'defaults.json');
  fs.writeFileSync(path.join(sb.fakebin, 'sleep'), `#!/bin/sh
cp "${cfgPath}" "${seenDefaults}"
chmod 600 "${seenDefaults}"
printf '{"devices":[{"screen_id":"sid-999","name":"TV","offset":0}]}\\n' > "${cfgPath}"
exit 0
`, {mode: 0o755});
  fs.writeFileSync(path.join(sb.fakebin, 'python3'), `#!/bin/sh
if [ "$1" = "-u" ] && [ "$2" = "main.pyc" ]; then exit 0; fi
exec "${realPython}" "$@"
`, {mode: 0o755});

  const first = spawnSync('/bin/sh', ['-ec', localizeStartScript(sb)], {
    env: {...process.env, iSPBTV_data_dir: sb.data, PATH: `${sb.fakebin}:${process.env.PATH}`},
    encoding: 'utf8',
    timeout: 10000,
  });
  assert.equal(first.status, 0, first.stderr);
  const defaults = JSON.parse(fs.readFileSync(seenDefaults, 'utf8'));
  assert.deepEqual(defaults.devices, []);
  assert.deepEqual(defaults.channel_whitelist, []);
  assert.equal(defaults.skip_count_tracking, false);
  assert.equal(defaults.mute_ads, false);
  assert.equal(defaults.skip_ads, false);
  assert.deepEqual(defaults.skip_categories, ['sponsor']);

  // Check file mode when created fresh (without overwriting by sleep).
  const sbMode = sandbox(t);
  fs.writeFileSync(path.join(sbMode.fakebin, 'sleep'), `#!/bin/sh\nexit 99\n`, {mode: 0o755});
  const modeRun = spawnSync('/bin/sh', ['-ec', localizeStartScript(sbMode)], {
    env: {...process.env, iSPBTV_data_dir: sbMode.data, PATH: `${sbMode.fakebin}:${process.env.PATH}`},
    encoding: 'utf8',
    timeout: 10000,
  });
  assert.equal(modeRun.status, 99);
  assert.equal(fs.statSync(path.join(sbMode.data, 'config.json')).mode & 0o777, 0o600);

  // Corrupt JSON emits invalid-config notice and waits instead of crashing with traceback.
  const sbBad = sandbox(t);
  fs.writeFileSync(path.join(sbBad.data, 'config.json'), '{not-json');
  fs.writeFileSync(path.join(sbBad.fakebin, 'sleep'), `#!/bin/sh\nexit 77\n`, {mode: 0o755});
  const bad = spawnSync('/bin/sh', ['-ec', localizeStartScript(sbBad)], {
    env: {...process.env, iSPBTV_data_dir: sbBad.data, PATH: `${sbBad.fakebin}:${process.env.PATH}`},
    encoding: 'utf8',
    timeout: 10000,
  });
  assert.equal(bad.status, 77);
  assert.match(bad.stdout, /^Homedroid isponsorblocktv: .*invalid JSON/m);
});

test('startup wrapper skips unpaired notice when a TV is already paired', t => {
  const sb = sandbox(t);
  fs.writeFileSync(path.join(sb.data, 'config.json'), JSON.stringify({
    devices: [{screen_id: 'paired-tv-1', name: 'Den', offset: 0}],
    skip_categories: ['sponsor'],
    channel_whitelist: [],
  }));
  const realPython = spawnSync('which', ['python3'], {encoding: 'utf8'}).stdout.trim();
  const marker = path.join(sb.dir, 'ran');
  fs.writeFileSync(path.join(sb.fakebin, 'python3'), `#!/bin/sh
if [ "$1" = "-u" ] && [ "$2" = "main.pyc" ]; then echo ok > "${marker}"; exit 0; fi
exec "${realPython}" "$@"
`, {mode: 0o755});
  fs.writeFileSync(path.join(sb.fakebin, 'sleep'), '#!/bin/sh\nexit 88\n', {mode: 0o755});
  const res = spawnSync('/bin/sh', ['-ec', localizeStartScript(sb)], {
    env: {...process.env, iSPBTV_data_dir: sb.data, PATH: `${sb.fakebin}:${process.env.PATH}`},
    encoding: 'utf8',
    timeout: 10000,
  });
  assert.equal(res.status, 0, res.stderr);
  assert.equal(fs.readFileSync(marker, 'utf8').trim(), 'ok');
  assert.doesNotMatch(res.stdout, /Homedroid isponsorblocktv:/);
});

function writePairDriver(sb) {
  const driver = path.join(sb.dir, 'run_pair.py');
  fs.writeFileSync(driver, `
import contextlib, importlib.machinery, importlib.util, io, json, sys, urllib.request
loader = importlib.machinery.SourceFileLoader("pair_mod", sys.argv[1])
spec = importlib.util.spec_from_loader(loader.name, loader)
mod = importlib.util.module_from_spec(spec)
loader.exec_module(mod)

calls = []
class FakeResp:
    status = 200
    def __init__(self, body): self._b = body
    def read(self): return self._b
    def __enter__(self): return self
    def __exit__(self, *a): return False

def fake_urlopen(req, timeout=0):
    calls.append((req.full_url, req.data.decode("ascii"), timeout, req.get_method()))
    return FakeResp(json.dumps({"screen": {"screenId": "SECRET_SCREEN_ID_1234", "name": "Remote TV", "loungeToken": "SECRET_LOUNGE_TOKEN"}}).encode("utf-8"))

urllib.request.urlopen = fake_urlopen
out, err = io.StringIO(), io.StringIO()
with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
    rc = mod.main(["pair", sys.argv[2], sys.argv[3]])
print(json.dumps({"rc": rc, "out": out.getvalue(), "err": err.getvalue(), "calls": calls}))
`);
  return driver;
}

test('pairing helper validates input, avoids shell injection, writes 0600 atomically, and redacts secrets', t => {
  const sb = sandbox(t);
  const helper = path.join(sb.bin, 'homedroid-isponsorblocktv-pair');
  fs.writeFileSync(helper, extractPairHelper(), {mode: 0o755});

  // Usage & invalid code checks (never touch network).
  for (const args of [[], ['--help'], ['1', '2', '3']]) {
    const r = spawnSync('python3', [helper, ...args], {encoding: 'utf8'});
    assert.equal(r.status, 2);
  }
  for (const badCode of ['abc', '12345', '123-456-789-0123', '12345678901;id']) {
    const r = spawnSync('python3', [helper, badCode], {
      env: {...process.env, iSPBTV_data_dir: sb.data},
      encoding: 'utf8',
    });
    assert.equal(r.status, 1, `code "${badCode}" must fail`);
    assert.match(r.stderr, /Invalid TV link code/);
  }

  // Test successful pairing, hostile TV name, duplicate screen_id offset preservation, and no secret leaks.
  const driver = writePairDriver(sb);

  // Seed existing config with valid devices, user preferences, and an existing offset for re-pair.
  const cfgPath = path.join(sb.data, 'config.json');
  fs.writeFileSync(cfgPath, JSON.stringify({
    devices: [
      {screen_id: 'other-tv', name: 'Kitchen', offset: 250},
      {screen_id: 'SECRET_SCREEN_ID_1234', name: 'Old', offset: 500},
    ],
    skip_categories: ['sponsor', 'intro'],
    mute_ads: true,
    channel_whitelist: [],
  }));

  const hostileName = `Living'; rm -rf /; $(id) \`uname\``;
  const r = spawnSync('python3', [driver, helper, '123-456 789-012', hostileName], {
    env: {...process.env, iSPBTV_data_dir: sb.data},
    encoding: 'utf8',
  });
  assert.equal(r.status, 0, r.stderr);
  const result = JSON.parse(r.stdout);
  assert.equal(result.rc, 0, result.err);
  assert.doesNotMatch(result.out + result.err, /SECRET_SCREEN_ID_1234|SECRET_LOUNGE_TOKEN|123456789012/);
  assert.deepEqual(result.calls, [
    ['https://www.youtube.com/api/lounge/pairing/get_screen', 'pairing_code=123456789012', 15, 'POST'],
  ]);

  assert.equal(fs.statSync(cfgPath).mode & 0o777, 0o600);
  const cfg = JSON.parse(fs.readFileSync(cfgPath, 'utf8'));
  assert.deepEqual(cfg.skip_categories, ['sponsor', 'intro']);
  assert.equal(cfg.mute_ads, true);
  assert.deepEqual(cfg.devices, [
    {screen_id: 'other-tv', name: 'Kitchen', offset: 250},
    {screen_id: 'SECRET_SCREEN_ID_1234', name: hostileName, offset: 500},
  ]);

  // Refuses to overwrite corrupt config.json.
  fs.writeFileSync(cfgPath, '{broken');
  const bad = spawnSync('python3', [driver, helper, '123456789012', 'Den'], {
    env: {...process.env, iSPBTV_data_dir: sb.data},
    encoding: 'utf8',
  });
  const badResult = JSON.parse(bad.stdout);
  assert.equal(badResult.rc, 1);
  assert.match(badResult.err, /Could not read/);
  assert.equal(fs.readFileSync(cfgPath, 'utf8'), '{broken');
});

test('pairing helper rejects mixed valid and malformed device entries before contacting YouTube', t => {
  const sb = sandbox(t);
  const helper = path.join(sb.bin, 'homedroid-isponsorblocktv-pair');
  fs.writeFileSync(helper, extractPairHelper(), {mode: 0o755});
  const driver = writePairDriver(sb);
  const cfgPath = path.join(sb.data, 'config.json');

  const cases = [
    {
      name: 'missing screen_id',
      devices: [
        {screen_id: 'other-tv', name: 'Kitchen', offset: 250},
        {name: 'No ID TV', offset: 0},
      ],
      expectedErr: /devices\[1\] is missing a valid screen_id/,
    },
    {
      name: 'blank screen_id',
      devices: [
        {screen_id: 'other-tv', name: 'Kitchen', offset: 250},
        {screen_id: '   ', name: 'Blank TV', offset: 0},
      ],
      expectedErr: /devices\[1\] is missing a valid screen_id/,
    },
    {
      name: 'non-string screen_id',
      devices: [
        {screen_id: 'other-tv', name: 'Kitchen', offset: 250},
        {screen_id: 123, name: 'Numeric TV', offset: 0},
      ],
      expectedErr: /devices\[1\] is missing a valid screen_id/,
    },
    {
      name: 'non-object entry',
      devices: [
        {screen_id: 'other-tv', name: 'Kitchen', offset: 250},
        'not-an-object',
      ],
      expectedErr: /devices\[1\] must be a JSON object/,
    },
  ];

  for (const tc of cases) {
    const original = Buffer.from(JSON.stringify({
      devices: tc.devices,
      skip_categories: ['sponsor', 'intro'],
      mute_ads: true,
      channel_whitelist: [],
    }, null, 2) + '\n', 'utf8');
    fs.writeFileSync(cfgPath, original);

    const r = spawnSync('python3', [driver, helper, '123456789012', 'Den'], {
      env: {...process.env, iSPBTV_data_dir: sb.data},
      encoding: 'utf8',
    });
    assert.equal(r.status, 0, `${tc.name}: ${r.stderr}`);
    const result = JSON.parse(r.stdout);
    assert.equal(result.rc, 1, tc.name);
    assert.deepEqual(result.calls, [], `${tc.name}: must not contact YouTube`);
    assert.match(result.err, tc.expectedErr, tc.name);
    assert.ok(fs.readFileSync(cfgPath).equals(original), `${tc.name}: config.json must remain byte-for-byte intact`);
    assert.deepEqual(fs.readdirSync(sb.data), ['config.json'], `${tc.name}: no temp files left behind`);
  }
});

test('all required surfaces are wired in parity', () => {
  const iconPath = path.join(root, 'app/src/main/assets/module-icons/isponsorblocktv.png');
  assert.ok(fs.existsSync(iconPath));
  const buf = fs.readFileSync(iconPath);
  assert.equal(buf.readUInt32BE(16), 96, 'icon width 96');
  assert.equal(buf.readUInt32BE(20), 96, 'icon height 96');

  assert.equal(resources.isponsorblocktv.ram, '35–65 MB');
  assert.equal(resources.isponsorblocktv.cpu, 'low');

  const dash = fs.readFileSync(path.join(root, 'app/src/main/assets/dashboard.html'), 'utf8');
  assert.match(dash, /'isponsorblocktv'/);
  for (const loc of ['en', "'pt-BR'", 'ar', 'ru', 'de']) {
    assert.match(dash, new RegExp(`isponsorblocktv:\\s*\\{[\\s\\S]*?${loc}:\\s*\\{description:`));
  }

  assert.match(fs.readFileSync(path.join(root, 'THIRD_PARTY.md'), 'utf8'), /isponsorblocktv\.png[\s\S]*GPL-3\.0/);
  assert.match(fs.readFileSync(path.join(root, 'app/src/main/assets/module-icons/LICENSES.txt'), 'utf8'), /isponsorblocktv\.png/);
  assert.match(fs.readFileSync(path.join(root, 'README.md'), 'utf8'), /## iSponsorBlockTV/);
  assert.match(fs.readFileSync(path.join(root, 'README.de.md'), 'utf8'), /## iSponsorBlockTV/);
  for (const f of ['site/index.html', 'site/faq/index.html', 'site/pt-br/index.html', 'site/ru/index.html', 'site/pt-br/faq/index.html', 'site/ru/faq/index.html', 'site/llms-full.txt']) {
    assert.match(fs.readFileSync(path.join(root, f), 'utf8'), /iSponsorBlockTV/, f);
  }
  for (const d of ['values', 'values-pt-rBR', 'values-ar', 'values-zh-rTW', 'values-zh-rCN', 'values-es', 'values-ru', 'values-uk', 'values-ko', 'values-de']) {
    const xml = fs.readFileSync(path.join(root, `app/src/main/res/${d}/strings.xml`), 'utf8');
    assert.match(xml, /name="apps_isponsorblocktv_description">/, d);
    assert.match(xml, /name="apps_isponsorblocktv_resource_note">/, d);
  }
});
