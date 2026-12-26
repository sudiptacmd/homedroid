// Run with node --test tests/apps-update.test.cjs (no dependencies).
// Keeps every catalog app in app/src/main/assets/apps.json aligned with Homedroid's
// declarative update standards in AGENTS.md.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');

const catalog = JSON.parse(fs.readFileSync('app/src/main/assets/apps.json', 'utf8'));
const mediaStack = fs.readFileSync('app/src/main/assets/media-stack.sh', 'utf8');
const validKinds = new Set(['apk', 'oci', 'stamp', 'pypi', 'manual']);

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
});

test('the catalog never uses what is reserved for user containers', () => {
  for (const app of catalog) {
    assert.ok(!app.id.startsWith('custom-'), `${app.id}: ids starting with custom- belong to user containers`);
    assert.notEqual(app.update.kind, 'oci-remote', `${app.id}: oci-remote is only for user containers`);
  }
});

test('apps declaring envFields follow the safe declarative schema without env collisions', () => {
  const keyRe = /^[A-Z_][A-Z0-9_]{0,127}$/;
  const reservedExact = new Set([
    'PATH', 'HOME', 'SHELL', 'USER', 'LOGNAME', 'PWD', 'OLDPWD',
    'TMPDIR', 'TEMP', 'TMP', 'IFS', 'ENV', 'BASH_ENV', 'CDPATH',
    'GLOBIGNORE', 'PROMPT_COMMAND', 'PS1', 'PS2', 'PS4',
    'HOSTALIASES', 'LOCALDOMAIN', 'RES_OPTIONS', 'RESOLV_HOST_CONF',
    'GCONV_PATH', 'LOCPATH', 'NLSPATH',
    'PYTHONPATH', 'PYTHONHOME', 'PYTHONSTARTUP',
    'NODE_OPTIONS', 'NODE_PATH', 'RUBYOPT', 'RUBYLIB', 'PERL5OPT', 'PERL5LIB',
    'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS',
    'OPENSSL_CONF', 'OPENSSL_ENGINES', 'SSL_CERT_FILE', 'SSL_CERT_DIR',
    'GIT_SSH', 'GIT_SSH_COMMAND', 'GIT_ASKPASS', 'GIT_EXEC_PATH',
    'MALLOC_OPTIONS', 'MALLOC_CONF',
    'TERM', 'TZ', 'LANG',
    'HTTP_PROXY', 'HTTPS_PROXY', 'ALL_PROXY', 'NO_PROXY', 'FTP_PROXY',
  ]);
  const reservedPrefixes = ['LD_', 'DYLD_', 'PROOT_', 'HOMEDROID_', 'LC_', 'GLIBC_'];
  for (const app of catalog) {
    if (app.envFields === undefined) continue;
    assert.ok(Array.isArray(app.envFields), `${app.id}: envFields must be an array`);
    assert.ok(app.envFields.length <= 32, `${app.id}: too many envFields`);
    const serviceNames = new Set((app.services || []).map(s => s.name));
    const seen = new Set();
    for (const f of app.envFields) {
      assert.ok(f && typeof f === 'object' && !Array.isArray(f), `${app.id}: envFields entry must be an object`);
      assert.equal(typeof f.key, 'string', `${app.id}: envFields key must be a string`);
      assert.match(f.key, keyRe, `${app.id}: invalid envFields key "${f.key}"`);
      assert.ok(!reservedExact.has(f.key), `${app.id}: reserved envFields key "${f.key}"`);
      assert.ok(!reservedPrefixes.some(p => f.key.startsWith(p)), `${app.id}: reserved envFields prefix "${f.key}"`);
      assert.ok(!seen.has(f.key), `${app.id}: duplicate envFields key "${f.key}"`);
      seen.add(f.key);
      assert.ok(typeof f.label === 'string' && f.label.trim().length > 0 && f.label.trim().length <= 80, `${app.id}: invalid label for ${f.key}`);
      assert.equal(typeof f.secret, 'boolean', `${app.id}: secret must be boolean for ${f.key}`);
      if (f.hint !== undefined) {
        assert.ok(typeof f.hint === 'string' && f.hint.trim().length <= 240 && !/[\u0000-\u001f\u007f]/.test(f.hint), `${app.id}: invalid hint for ${f.key}`);
      }
      if (f.url !== undefined) {
        assert.ok(typeof f.url === 'string' && f.url.startsWith('https://') && f.url.length <= 256 && !/[\s\u0000-\u001f\u007f]/.test(f.url), `${app.id}: invalid url for ${f.key}`);
      }
      let targets = app.services?.length ? app.services : [app];
      if (f.services !== undefined) {
        assert.ok(Array.isArray(f.services) && f.services.length > 0, `${app.id}: services must be non-empty array for ${f.key}`);
        assert.equal(new Set(f.services).size, f.services.length, `${app.id}: duplicate service in ${f.key}`);
        for (const s of f.services) assert.ok(serviceNames.has(s), `${app.id}: unknown service "${s}" in ${f.key}`);
        targets = app.services.filter(s => f.services.includes(s.name));
      }
      for (const target of targets) {
        assert.equal(target.env?.[f.key], undefined, `${app.id}: envFields key ${f.key} collides with hardcoded env`);
      }
    }
  }
  const romm = catalog.find(a => a.id === 'romm');
  assert.deepEqual(
    romm.envFields.map(f => f.key),
    ['IGDB_CLIENT_ID', 'IGDB_CLIENT_SECRET', 'SCREENSCRAPER_USER', 'SCREENSCRAPER_PASSWORD', 'MOBYGAMES_API_KEY', 'STEAMGRIDDB_API_KEY', 'RETROACHIEVEMENTS_API_KEY'],
  );
  for (const f of romm.envFields) assert.deepEqual(f.services, ['api', 'worker']);
});
