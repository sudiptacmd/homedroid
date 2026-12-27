// Run with node --test tests/apps-update.test.cjs (no dependencies).
// Keeps every catalog app in app/src/main/assets/apps.json aligned with Homedroid's
// declarative update standards in AGENTS.md.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');

const catalog = JSON.parse(fs.readFileSync('app/src/main/assets/apps.json', 'utf8'));
const mediaStack = fs.readFileSync('app/src/main/assets/media-stack.sh', 'utf8');
const validKinds = new Set(['apk', 'oci', 'stamp', 'pypi', 'npm', 'manual']);

test('every catalog app declares a valid update spec', () => {
  for (const app of catalog) {
    assert.ok(app.update && typeof app.update === 'object' && !Array.isArray(app.update), `${app.id} is missing an update spec`);
    assert.ok(validKinds.has(app.update.kind), `${app.id} has unknown update.kind "${app.update.kind}"`);
  }
});

test('apk apps list non-empty packages matching their install script', () => {
  for (const app of catalog.filter(a => a.update.kind === 'apk')) {
    assert.ok(Array.isArray(app.update.packages) && app.update.packages.length > 0, `${app.id} apk packages must be non-empty`);
    for (const pkg of app.update.packages) {
      assert.match(pkg, /^[a-z0-9._+-]+$/, `${app.id} invalid apk package name "${pkg}"`);
    }
    assert.ok(app.install.includes(app.update.packages[0]), `${app.id} install script must install primary package "${app.update.packages[0]}"`);
  }
});

test('oci apps pin every image by digest (never :latest)', () => {
  for (const app of catalog.filter(a => a.update.kind === 'oci')) {
    const entries = Object.entries(app.images || {});
    assert.ok(entries.length > 0, `${app.id} oci update requires non-empty images`);
    for (const [key, ref] of entries) {
      assert.ok(!ref.endsWith(':latest'), `${app.id} image "${key}" must not use :latest (${ref})`);
      // The digest makes it that exact image (Oci checks it); a tag in front, when the image has
      // version tags, says which version it is.
      assert.match(ref, /^[^@]+@sha256:[0-9a-f]{64}$/, `${app.id} image "${key}" must be pinned by digest, name[:tag]@sha256:<digest> (${ref})`);
    }
  }
});

test('stamp apps match their single source of truth', () => {
  const builds = [...mediaStack.matchAll(/^\s+(\w+)\/(\w+)\)\s+v=([\d.]+);\s*echo\s+"(\S+)\s+([0-9a-f]{64})"/gm)];
  const archMap = {arm64: 'aarch64', arm: 'armv7', amd64: 'x86_64'};
  for (const app of catalog.filter(a => a.update.kind === 'stamp')) {
    assert.ok(app.update.file && app.update.file.startsWith('/'), `${app.id} stamp file must be an absolute guest path`);
    if (app.update.source === 'media-stack') {
      const arches = app.arches?.length ? app.arches : Object.keys(archMap);
      for (const a of arches) {
        assert.ok(builds.some(b => b[1] === app.id && b[2] === archMap[a]), `${app.id} missing media-stack build for ${a}`);
      }
      assert.ok(mediaStack.includes('.homedroid-build'), `${app.id} expected .homedroid-build marker in media-stack.sh`);
    } else {
      assert.ok(app.update.target && typeof app.update.target === 'string', `${app.id} stamp update needs source or target`);
      if (app.id === 'stalwart') {
        const ver = /VER=(\S+)/.exec(app.install)?.[1];
        const cli = /CLI_VER=(\S+)/.exec(app.install)?.[1];
        assert.equal(app.update.target, `${ver}/${cli}`, 'stalwart update.target must match VER/CLI_VER in install script');
        assert.ok(app.install.includes(app.update.file), 'stalwart install script must write update.file');
      }
      if (app.id === 'filex' || app.id === 'holyarrs') {
        const ver = /^VER=(\S+)$/m.exec(app.install)?.[1];
        assert.equal(app.update.target, ver, `${app.id} update.target must match VER in install script`);
        assert.ok(app.install.includes(app.update.file), `${app.id} install script must write update.file`);
        assert.ok(app.arches?.length, `${app.id} lists the CPUs it has builds for`);
        for (const a of app.arches) {
          const line = new RegExp(`^\\s+${archMap[a]}\\)\\s.*\\bSUM=([0-9a-f]{64})\\b`, 'm');
          assert.ok(line.test(app.install), `${app.id} install script pins a SHA-256 for ${a}`);
        }
      }
      if (app.id === 'opencode') {
        const ver = /^VER=(\S+)$/m.exec(app.install)?.[1];
        assert.equal(app.update.target, ver, 'opencode update.target must match VER in install script');
        assert.ok(app.install.includes(app.update.file), 'opencode install script must write update.file');
        assert.deepEqual(app.arches, ['arm64', 'amd64'], 'opencode publishes no 32-bit Linux build');
        for (const a of app.arches) {
          const line = new RegExp(`^\\s+${archMap[a]}\\)\\s.*\\bSUM=([0-9a-f]{64})\\b`, 'm');
          assert.ok(line.test(app.install), `opencode install script pins a SHA-256 for ${a}`);
        }
        const stampAt = app.install.lastIndexOf(app.update.file);
        assert.ok(stampAt > app.install.indexOf('mv /usr/local/bin/opencode.new'), 'opencode writes its stamp after the binary is in place');
      }
      if (app.id === 'brightbean') {
        const ver = /^VER=([0-9a-f]{40})$/m.exec(app.install)?.[1];
        assert.equal(app.update.target, ver, 'brightbean update.target must match pinned commit VER in install script');
        assert.ok(/^SUM=([0-9a-f]{64})$/m.test(app.install), 'brightbean install script pins a SHA-256');
        assert.ok(app.install.includes(app.update.file), 'brightbean install script must write update.file');
      }
    }
  }
});

test('pypi apps declare package and venv matching install script', () => {
  for (const app of catalog.filter(a => a.update.kind === 'pypi')) {
    assert.ok(app.update.package && /^[a-zA-Z0-9._-]+$/.test(app.update.package), `${app.id} invalid pypi package`);
    assert.ok(app.update.venv && app.update.venv.startsWith('/'), `${app.id} pypi venv must be an absolute guest path`);
    assert.ok(app.install.includes(app.update.venv), `${app.id} install script must create ${app.update.venv}`);
    assert.ok(app.install.includes(app.update.package), `${app.id} install script must install ${app.update.package}`);
  }
});

test('npm apps declare package matching install script', () => {
  for (const app of catalog.filter(a => a.update.kind === 'npm')) {
    assert.ok(app.update.package && /^(@[a-z0-9._-]+\/)?[a-z0-9._-]+$/.test(app.update.package), `${app.id} invalid npm package`);
    assert.ok(app.install.includes(app.update.package), `${app.id} install script must install ${app.update.package}`);
    // Every package the script installs globally is checked, or "Up to date" would be a guess.
    const installed = [...app.install.matchAll(/^\s*npm (?:install|i) (?=.*(?:-g|--global)\b)(.*)$/gm)]
      .flatMap(m => m[1].split(/\s+/))
      .filter(word => word && !word.startsWith('-'))
      .map(word => word.replace(/(?<=.)@[^@/]*$/, ''));
    const declared = [app.update.package, ...(app.update.extraPackages ?? [])];
    assert.equal(new Set(declared).size, declared.length, `${app.id} lists an npm package twice`);
    assert.deepEqual(installed.sort(), declared.sort(), `${app.id} update.package + extraPackages must match what npm installs`);
  }
});

test('minecraft pins default Paper install and routes upgrades through the version picker', () => {
  const minecraft = catalog.find(a => a.id === 'minecraft');
  assert.ok(minecraft, 'minecraft catalog entry missing');
  assert.equal(minecraft.update.kind, 'manual', 'minecraft uses user-selected versions instead of forced stamp updates');
  assert.ok(/^VER=(\S+)$/m.test(minecraft.install), 'minecraft install script pins a default VER');
  assert.ok(/^SUM=([0-9a-f]{64})$/m.test(minecraft.install), 'minecraft install script pins a SHA-256');
  assert.ok(/^apk add --no-cache openjdk25-jre-headless/m.test(minecraft.install), 'minecraft default install uses Java 25');
  assert.ok(minecraft.run.join(' ').includes('/opt/homedroid-paper/.java'), 'minecraft run selects Java via .java');
});

test('apps declaring authSetup specify a valid driver and required config', () => {
  const validAuthKinds = new Set(['audiobookshelf']);
  for (const app of catalog.filter(a => a.authSetup !== undefined)) {
    assert.ok(app.authSetup && typeof app.authSetup === 'object' && !Array.isArray(app.authSetup), `${app.id} authSetup must be an object`);
    assert.ok(validAuthKinds.has(app.authSetup.kind), `${app.id} has unknown authSetup.kind "${app.authSetup.kind}"`);
    if (app.authSetup.kind === 'audiobookshelf') {
      assert.ok(typeof app.authSetup.dataDir === 'string' && app.authSetup.dataDir.length > 0, `${app.id} audiobookshelf authSetup requires dataDir`);
    }
  }
});

test('"after" lists name other catalog apps and never form a cycle', () => {
  const ids = new Set(catalog.map(a => a.id));
  const graph = new Map();
  for (const app of catalog) {
    if (app.after === undefined) continue;
    assert.ok(Array.isArray(app.after) && app.after.length > 0, `${app.id} "after" must be a non-empty array`);
    assert.equal(new Set(app.after).size, app.after.length, `${app.id} "after" repeats an id`);
    for (const dep of app.after) {
      assert.equal(typeof dep, 'string', `${app.id} "after" entries must be strings`);
      assert.ok(ids.has(dep), `${app.id} starts after unknown module "${dep}"`);
      assert.notEqual(dep, app.id, `${app.id} cannot start after itself`);
      assert.ok(Number.isInteger(catalog.find(a => a.id === dep).port), `${dep} needs a port to be waited for`);
    }
    graph.set(app.id, app.after);
  }
  const done = new Set(), path = [];
  const visit = id => {
    assert.ok(!path.includes(id), `"after" cycle: ${[...path, id].join(' -> ')}`);
    if (done.has(id)) return;
    path.push(id);
    (graph.get(id) || []).forEach(visit);
    path.pop();
    done.add(id);
  };
  [...graph.keys()].forEach(visit);
  assert.deepEqual(catalog.find(a => a.id === 'homeassistant').after, ['mosquitto']);
  assert.deepEqual(catalog.find(a => a.id === 'gentle-shell').after, ['gentle-engram']);
});

test('"requires" lists name other catalog apps and never form a cycle', () => {
  const ids = new Set(catalog.map(a => a.id));
  const graph = new Map();
  for (const app of catalog) {
    if (app.requires === undefined) continue;
    assert.ok(Array.isArray(app.requires) && app.requires.length > 0, `${app.id} "requires" must be a non-empty array`);
    assert.equal(new Set(app.requires).size, app.requires.length, `${app.id} "requires" repeats an id`);
    for (const dep of app.requires) {
      assert.equal(typeof dep, 'string', `${app.id} "requires" entries must be strings`);
      assert.ok(ids.has(dep), `${app.id} requires unknown module "${dep}"`);
      assert.notEqual(dep, app.id, `${app.id} cannot require itself`);
    }
    graph.set(app.id, app.requires);
  }
  const done = new Set(), path = [];
  const visit = id => {
    assert.ok(!path.includes(id), `"requires" cycle: ${[...path, id].join(' -> ')}`);
    if (done.has(id)) return;
    path.push(id);
    (graph.get(id) || []).forEach(visit);
    path.pop();
    done.add(id);
  };
  [...graph.keys()].forEach(visit);
  assert.deepEqual(catalog.find(a => a.id === 'gentle-shell').requires, ['gentle-engram']);
});

test('the catalog never uses what is reserved for user containers', () => {
  for (const app of catalog) {
    assert.ok(!app.id.startsWith('custom-'), `${app.id}: ids starting with custom- belong to user containers`);
    assert.notEqual(app.update.kind, 'oci-remote', `${app.id}: oci-remote is only for user containers`);
  }
});

// AppUpdates is Android-coupled, so its polled paths are checked in the source.
test('local update status carries no per-call time, so the /api/modules ETag can match', () => {
  const src = require('node:fs').readFileSync(require('node:path').join(__dirname, '../app/src/main/java/dev/homedroid/AppUpdates.kt'), 'utf8');
  for (const [from, to] of [['fun statusFor(', 'fun eligibleApps('], ['private fun stampStatus(', 'private fun mediaTargets(']]) {
    const start = src.indexOf(from), end = src.indexOf(to, start);
    assert.ok(start >= 0 && end > start, `${from} not found`);
    assert.doesNotMatch(src.slice(start, end), /currentTimeMillis|nanoTime|nowSec|checkedAt\s*=/);
  }
});
