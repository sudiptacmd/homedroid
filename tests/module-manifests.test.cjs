// Run with node --test tests/module-manifests.test.cjs (no dependencies).
// Enforces schema rules, drift detection, and sync between modules/*/ and generated assets.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {execFileSync} = require('node:child_process');

const ROOT = path.resolve(__dirname, '..');
const TOOL = path.join(ROOT, 'tools/build-modules.mjs');
const VALID_PNG = Buffer.from([
  0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a,
  0x00, 0x00, 0x00, 0x0d, 0x49, 0x48, 0x44, 0x52,
]);

let modTool;
async function tool() {
  if (!modTool) modTool = await import('file://' + TOOL);
  return modTool;
}

function makeTempRepo(fn) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'homedroid-manifests-'));
  try {
    fs.mkdirSync(path.join(dir, 'app/src/main/assets/module-icons'), {recursive: true});
    fs.mkdirSync(path.join(dir, 'modules'), {recursive: true});
    return fn(dir);
  } finally {
    fs.rmSync(dir, {recursive: true, force: true});
  }
}

function writeJson(file, value) {
  fs.mkdirSync(path.dirname(file), {recursive: true});
  fs.writeFileSync(file, JSON.stringify(value, null, 2) + '\n', 'utf8');
}

function sampleApp(id, overrides = {}) {
  return {
    id,
    name: `Sample ${id}`,
    description: `Description for ${id}.`,
    port: 9001,
    install: `apk add --no-cache ${id}`,
    uninstall: `apk del ${id}`,
    data: [`/var/lib/${id}`],
    run: [`/usr/bin/${id}`],
    update: {kind: 'apk', packages: [id]},
    ...overrides,
  };
}

function sampleManifest(id, overrides = {}) {
  return {
    schemaVersion: 1,
    app: sampleApp(id),
    resources: {ram: '10–20 MB', cpu: 'low', note: 'Lightweight test service.'},
    ...overrides,
  };
}

function runCli(args) {
  try {
    const stdout = execFileSync(process.execPath, [TOOL, ...args], {encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe']});
    return {status: 0, stdout, stderr: ''};
  } catch (e) {
    return {status: e.status ?? 1, stdout: e.stdout ?? '', stderr: e.stderr ?? ''};
  }
}

test('committed module manifests match generated assets with zero drift', async () => {
  const {buildModules} = await tool();
  const res = buildModules({root: ROOT, check: true});
  assert.deepEqual(res.manifests, ['aria2', 'mosquitto']);
  assert.deepEqual(res.drifts, []);

  const cli = runCli(['--check']);
  assert.equal(cli.status, 0, cli.stderr);
  assert.match(cli.stdout, /Module manifests OK \(2 checked: aria2, mosquitto\)/);
});

test('mosquitto and aria2 manifests match shipped assets byte-for-byte', () => {
  const mosqManifest = JSON.parse(fs.readFileSync(path.join(ROOT, 'modules/mosquitto/manifest.json'), 'utf8'));
  const ariaManifest = JSON.parse(fs.readFileSync(path.join(ROOT, 'modules/aria2/manifest.json'), 'utf8'));
  const apps = JSON.parse(fs.readFileSync(path.join(ROOT, 'app/src/main/assets/apps.json'), 'utf8'));
  const resources = JSON.parse(fs.readFileSync(path.join(ROOT, 'app/src/main/assets/resources.json'), 'utf8'));

  assert.equal(mosqManifest.catalogOrder, 11);
  assert.deepEqual(apps[11], mosqManifest.app);
  assert.deepEqual(resources.mosquitto, mosqManifest.resources);
  assert.ok(fs.readFileSync(path.join(ROOT, 'modules/mosquitto/icon.png'))
    .equals(fs.readFileSync(path.join(ROOT, 'app/src/main/assets/module-icons/mosquitto.png'))));

  assert.equal(ariaManifest.catalogOrder, 4);
  assert.deepEqual(apps[4], ariaManifest.app);
  assert.deepEqual(resources.aria2, ariaManifest.resources);
  assert.equal(fs.existsSync(path.join(ROOT, 'modules/aria2/icon.png')), false);
  assert.equal(ariaManifest.iconLicense, undefined);
});

test('parseLicenses round-trips the real LICENSES.txt without changing a byte', async () => {
  const {parseLicenses} = await tool();
  const orig = fs.readFileSync(path.join(ROOT, 'app/src/main/assets/module-icons/LICENSES.txt'), 'utf8');
  const parsed = parseLicenses(orig);
  const rebuilt = parsed.preamble + parsed.sections
    .map(s => `${s.heading}\n${s.underline}${s.gapAfterUnderline}${s.body}${s.gapAfterSection}`)
    .join('');
  assert.equal(rebuilt, orig);
  assert.ok(parsed.sections.some(s => s.heading === 'Eclipse Mosquitto'));
  assert.ok(parsed.sections.some(s => s.heading === 'Syncthing' && s.body.includes('Mozilla Public License Version 2.0')));
});

test('validateManifest enforces schema, update specs, resources, and icon rules', async () => {
  const {validateManifest} = await tool();

  assert.deepEqual(validateManifest({dirName: 'demo', manifest: sampleManifest('demo')}), []);

  const cases = [
    ['bad dir name', {dirName: 'Bad_Name', manifest: sampleManifest('Bad_Name')}, /directory name/],
    ['reserved custom prefix', {dirName: 'custom-app', manifest: sampleManifest('custom-app')}, /custom-/],
    ['unknown top-level key', {dirName: 'demo', manifest: {...sampleManifest('demo'), extra: true}}, /unknown top-level/],
    ['wrong schemaVersion', {dirName: 'demo', manifest: sampleManifest('demo', {schemaVersion: 2})}, /schemaVersion/],
    ['negative catalogOrder', {dirName: 'demo', manifest: sampleManifest('demo', {catalogOrder: -1})}, /catalogOrder/],
    ['id mismatch', {dirName: 'demo', manifest: sampleManifest('other')}, /must match directory name/],
    ['invalid port', {dirName: 'demo', manifest: sampleManifest('demo', {app: sampleApp('demo', {port: 0})})}, /app\.port/],
    ['oci-remote rejected', {dirName: 'demo', manifest: sampleManifest('demo', {app: sampleApp('demo', {update: {kind: 'oci-remote'}})})}, /oci-remote/],
    ['apk package missing from install', {dirName: 'demo', manifest: sampleManifest('demo', {app: sampleApp('demo', {install: 'true', update: {kind: 'apk', packages: ['demo']}})})}, /primary apk package/],
    ['oci latest rejected', {dirName: 'demo', manifest: sampleManifest('demo', {app: sampleApp('demo', {images: {server: 'ghcr.io/a/b:latest'}, update: {kind: 'oci'}})})}, /:latest/],
    ['stamp missing target/source', {dirName: 'demo', manifest: sampleManifest('demo', {app: sampleApp('demo', {update: {kind: 'stamp', file: '/opt/demo/ver'}})})}, /source or target/],
    ['pypi install mismatch', {dirName: 'demo', manifest: sampleManifest('demo', {app: sampleApp('demo', {update: {kind: 'pypi', package: 'demo', venv: '/opt/demo'}})})}, /venv/],
    ['bad resources cpu', {dirName: 'demo', manifest: sampleManifest('demo', {resources: {ram: '10 MB', cpu: 'extreme', note: 'Ok.'}})}, /resources\.cpu/],
    ['bad resources note', {dirName: 'demo', manifest: sampleManifest('demo', {resources: {ram: '10 MB', cpu: 'low', note: 'No period'}})}, /ending with/],
    ['invalid png header', {dirName: 'demo', manifest: sampleManifest('demo', {iconLicense: {section: 'Demo'}}), hasIcon: true, iconBytes: Buffer.from('not-a-png')}, /valid PNG/],
    ['icon missing iconLicense', {dirName: 'demo', manifest: sampleManifest('demo'), hasIcon: true, iconBytes: VALID_PNG}, /iconLicense is required/],
    ['iconLicense without icon', {dirName: 'demo', manifest: sampleManifest('demo', {iconLicense: {section: 'Demo'}}), hasIcon: false}, /must not be set/],
    ['iconLicense path traversal', {dirName: 'demo', manifest: sampleManifest('demo', {iconLicense: {section: 'Demo', file: '../secret.txt'}}), hasIcon: true, iconBytes: VALID_PNG}, /relative path/],
  ];

  for (const [label, input, re] of cases) {
    const errs = validateManifest(input);
    assert.ok(errs.some(e => re.test(e)), `${label}: expected error matching ${re}, got ${JSON.stringify(errs)}`);
  }
});

test('loadManifests rejects duplicate ids, duplicate catalogOrder, missing manifest, and bad JSON', async () => {
  const {loadManifests} = await tool();

  makeTempRepo(dir => {
    writeJson(path.join(dir, 'modules/alpha/manifest.json'), sampleManifest('alpha'));
    writeJson(path.join(dir, 'modules/beta/manifest.json'), sampleManifest('alpha'));
    assert.throws(() => loadManifests(dir), /duplicate module id "alpha"/);
  });

  makeTempRepo(dir => {
    writeJson(path.join(dir, 'modules/alpha/manifest.json'), sampleManifest('alpha', {catalogOrder: 2}));
    writeJson(path.join(dir, 'modules/beta/manifest.json'), sampleManifest('beta', {catalogOrder: 2}));
    assert.throws(() => loadManifests(dir), /duplicate catalogOrder 2/);
  });

  makeTempRepo(dir => {
    fs.mkdirSync(path.join(dir, 'modules/empty'));
    assert.throws(() => loadManifests(dir), /empty: missing manifest\.json/);
  });

  makeTempRepo(dir => {
    fs.mkdirSync(path.join(dir, 'modules/broken'));
    fs.writeFileSync(path.join(dir, 'modules/broken/manifest.json'), '{not json');
    assert.throws(() => loadManifests(dir), /invalid JSON/);
  });
});

test('build-modules CLI detects drift, preserves unmigrated modules, and regenerates cleanly', () => {
  makeTempRepo(dir => {
    const appsPath = path.join(dir, 'app/src/main/assets/apps.json');
    const resPath = path.join(dir, 'app/src/main/assets/resources.json');
    const iconsDir = path.join(dir, 'app/src/main/assets/module-icons');
    const licPath = path.join(iconsDir, 'LICENSES.txt');

    const keepRaw = '  {\n    "id": "unmigrated",\n    "data": ["/var/lib/u"],\n    "run": ["/usr/bin/u"],\n    "name": "Unmigrated",\n    "description": "Keep verbatim.",\n    "port": 7000,\n    "install": "true",\n    "update": {"kind": "manual"}\n  }';
    fs.writeFileSync(appsPath, `[\n${keepRaw}\n]\n`, 'utf8');
    fs.writeFileSync(resPath, '{\n  "_about": "test",\n  "unmigrated": {"ram": "5 MB", "cpu": "low", "note": "Unchanged."}\n}\n', 'utf8');
    fs.writeFileSync(licPath, 'Test licenses\n\nExisting\n========\n\nExisting license text.\n', 'utf8');

    // Add a new module with icon + new license section inserted at slot 0.
    writeJson(path.join(dir, 'modules/alpha/manifest.json'), sampleManifest('alpha', {
      catalogOrder: 0,
      iconLicense: {section: 'Alpha App', file: 'icon-license.txt'},
    }));
    fs.writeFileSync(path.join(dir, 'modules/alpha/icon.png'), VALID_PNG);
    fs.writeFileSync(path.join(dir, 'modules/alpha/icon-license.txt'), 'MIT License for Alpha.\n');

    // Add a module referencing an existing shared license section without file.
    writeJson(path.join(dir, 'modules/beta/manifest.json'), sampleManifest('beta', {
      catalogOrder: 2,
      iconLicense: {section: 'Existing'},
    }));
    fs.writeFileSync(path.join(dir, 'modules/beta/icon.png'), VALID_PNG);

    // Before generating, --check must exit non-zero and hint how to fix.
    const drift1 = runCli(['--root', dir, '--check']);
    assert.equal(drift1.status, 1);
    assert.match(drift1.stderr, /apps\.json/);
    assert.match(drift1.stderr, /resources\.json/);
    assert.match(drift1.stderr, /alpha\.png/);
    assert.match(drift1.stderr, /beta\.png/);
    assert.match(drift1.stderr, /LICENSES\.txt/);
    assert.match(drift1.stderr, /Run: node tools\/build-modules\.mjs/);

    // Generate.
    const gen = runCli(['--root', dir]);
    assert.equal(gen.status, 0, gen.stderr);

    // Unmigrated raw slice stays untouched and ordering is alpha (0), unmigrated (1), beta (2).
    const appsText = fs.readFileSync(appsPath, 'utf8');
    assert.ok(appsText.includes(keepRaw), 'unmigrated app slice must stay byte-for-byte intact');
    assert.deepEqual(JSON.parse(appsText).map(a => a.id), ['alpha', 'unmigrated', 'beta']);
    assert.ok(fs.readFileSync(path.join(iconsDir, 'alpha.png')).equals(VALID_PNG));
    assert.match(fs.readFileSync(licPath, 'utf8'), /Alpha App\n=========\n\nMIT License for Alpha\.\n$/);
    assert.match(fs.readFileSync(resPath, 'utf8'), /"unmigrated": \{"ram": "5 MB", "cpu": "low", "note": "Unchanged\."\}/);

    // --check passes after generation.
    assert.equal(runCli(['--root', dir, '--check']).status, 0);

    // Drift in apps.json is detected.
    const mutated = JSON.parse(appsText);
    mutated[0].port = 9999;
    writeJson(appsPath, mutated);
    const drift2 = runCli(['--root', dir, '--check']);
    assert.equal(drift2.status, 1);
    assert.match(drift2.stderr, /apps\.json \(modules: alpha\)/);

    // Drift in resources.json and LICENSES.txt is detected.
    const mutatedRes = JSON.parse(fs.readFileSync(resPath, 'utf8'));
    mutatedRes.alpha.cpu = 'high';
    writeJson(resPath, mutatedRes);
    const origLic = fs.readFileSync(licPath, 'utf8');
    fs.writeFileSync(licPath, origLic.replace('MIT License for Alpha.', 'Tampered.'), 'utf8');
    const drift3 = runCli(['--root', dir, '--check']);
    assert.equal(drift3.status, 1);
    assert.match(drift3.stderr, /resources\.json \(modules: alpha\)/);
    assert.match(drift3.stderr, /LICENSES\.txt \(modules: alpha\)/);

    // Regenerate restores all three, then remove alpha/icon.png -> stale icon flagged & cleaned.
    assert.equal(runCli(['--root', dir]).status, 0);
    assert.equal(runCli(['--root', dir, '--check']).status, 0);
    fs.unlinkSync(path.join(dir, 'modules/alpha/icon.png'));
    const alphaManifest = JSON.parse(fs.readFileSync(path.join(dir, 'modules/alpha/manifest.json'), 'utf8'));
    delete alphaManifest.iconLicense;
    writeJson(path.join(dir, 'modules/alpha/manifest.json'), alphaManifest);
    const stale = runCli(['--root', dir, '--check']);
    assert.equal(stale.status, 1);
    assert.match(stale.stderr, /stale icon/);
    assert.equal(runCli(['--root', dir]).status, 0);
    assert.equal(fs.existsSync(path.join(iconsDir, 'alpha.png')), false);
    assert.equal(runCli(['--root', dir, '--check']).status, 0);
  });
});

test('mergeLicensesText rejects missing section without file and conflicting shared section files', async () => {
  const {mergeLicensesText} = await tool();
  const base = 'Header\n\nShared\n======\n\nText A.\n';

  assert.throws(
    () => mergeLicensesText(base, [{id: 'a', iconLicense: {section: 'Missing'}, iconLicenseBody: null}]),
    /not found in LICENSES\.txt/,
  );

  assert.throws(
    () => mergeLicensesText(base, [
      {id: 'a', iconLicense: {section: 'Shared'}, iconLicenseBody: 'Text A.'},
      {id: 'b', iconLicense: {section: 'Shared'}, iconLicenseBody: 'Text B.'},
    ]),
    /conflicting iconLicense\.file/,
  );
});

test('mergeAppsJson rejects duplicate ids in apps.json', async () => {
  const {mergeAppsJson} = await tool();
  const dup = JSON.stringify([sampleApp('dup'), sampleApp('dup')], null, 2) + '\n';
  assert.throws(() => mergeAppsJson(dup, []), /duplicate id "dup"/);
});

test('mergeResourcesJson rejects duplicate keys in resources.json', async () => {
  const {mergeResourcesJson} = await tool();
  const manifest = sampleManifest('aria2');
  const r = manifest.resources;
  const matching = `{"ram": ${JSON.stringify(r.ram)}, "cpu": ${JSON.stringify(r.cpu)}, "note": ${JSON.stringify(r.note)}}`;
  const conflicting = '{"ram": "99–120 MB", "cpu": "high", "note": "Conflicting entry."}';
  const unmigratedA = '{"ram": "5 MB", "cpu": "low", "note": "Unmigrated entry."}';
  const unmigratedB = '{"ram": "50 MB", "cpu": "medium", "note": "Different unmigrated entry."}';

  const cases = [
    ['migrated key with identical values', `{\n  "aria2": ${matching},\n  "aria2": ${matching}\n}\n`, /resources\.json contains duplicate key "aria2"/],
    ['migrated key with conflicting values', `{\n  "aria2": ${matching},\n  "aria2": ${conflicting}\n}\n`, /resources\.json contains duplicate key "aria2"/],
    ['unmigrated key with identical values', `{\n  "other": ${unmigratedA},\n  "other": ${unmigratedA}\n}\n`, /resources\.json contains duplicate key "other"/],
    ['unmigrated key with conflicting values', `{\n  "other": ${unmigratedA},\n  "other": ${unmigratedB}\n}\n`, /resources\.json contains duplicate key "other"/],
  ];

  for (const [label, json, re] of cases) {
    assert.throws(
      () => mergeResourcesJson(json, [{id: 'aria2', resources: r}]),
      re,
      label,
    );
  }
});
