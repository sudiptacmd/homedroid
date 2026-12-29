'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {createMockServer} = require('./dashboard-mock/server.cjs');

const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];

test('dashboard renders Add container button and custom module card controls', () => {
  const start = script.indexOf('// ---- Modules');
  const end = script.indexOf('const findMod =', start);
  const ctx = vm.createContext({
    esc: s => String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c])),
    icon: name => `<i-${name}/>`,
    badge: st => `<badge>${st}</badge>`,
    appUrl: p => `http://host:${p}`,
    GUIDES: {},
    tailscaleInfo: () => '',
    setHTML() {},
    renderJob() {},
    $: () => ({}),
    api: async () => ({}),
    node: null,
  });
  vm.runInContext(script.slice(start, end) + '\nthis.exports = {renderModAppsActsMarkup, modCard, setModules: m => { modules = m; }};', ctx);
  const {renderModAppsActsMarkup, modCard, setModules} = ctx.exports;

  // Add container sits in the filter toolbar, outside everything a filter or search can hide.
  const tools = html.slice(html.indexOf('<div class="mod-tools">'), html.indexOf('id="modNoMatches"'));
  assert.match(tools, /data-act="addCustomMod">Add container</);
  assert.equal(renderModAppsActsMarkup({job: {running: false}, apps: []}), '');

  setModules({job: {running: false}, core: [], apps: []});
  const uninstalled = modCard({
    id: 'whoami', name: 'Whoami', description: 'Echo', port: 8088, kind: 'app',
    custom: true, image: 'traefik/whoami:v1.10.3', installed: false, enabled: true, state: 'stopped',
  });
  assert.match(uninstalled, /Custom/);
  assert.match(uninstalled, /traefik\/whoami:v1\.10\.3/);
  assert.match(uninstalled, /data-act="editCustomMod" data-id="whoami"/);
  assert.match(uninstalled, /data-act="deleteCustomMod" data-id="whoami"/);

  const installed = modCard({
    id: 'whoami', name: 'Whoami', description: 'Echo', port: 8088, kind: 'app',
    custom: true, image: 'traefik/whoami:v1.10.3', installed: true, enabled: true, state: 'running',
    update: {status: 'current', installedVersion: 'v1.10.3'},
  });
  assert.match(installed, /data-act="editCustomMod" data-id="whoami"/);
  assert.doesNotMatch(installed, /data-act="deleteCustomMod"/);
  assert.match(installed, /href="http:\/\/host:8088"/);
});

test('custom container helper parsers handle env, volumes, and args cleanly', () => {
  const start = script.indexOf('// ---- Custom containers');
  const end = script.indexOf('// ---- End custom containers', start);
  assert.ok(start > 0 && end > start);
  const ctx = vm.createContext({t: (s, a) => s.replace('%1', a)});
  vm.runInContext(script.slice(start, end) + '\nthis.exports = {customFormatEnv, customParseEnv, customFormatVolumes, customParseVolumes, customFormatArgs};', ctx);
  const {customFormatEnv, customParseEnv, customFormatVolumes, customParseVolumes, customFormatArgs} = ctx.exports;

  assert.deepEqual(JSON.parse(JSON.stringify(customParseEnv('# comment\nPORT=8088\nTOKEN=a=b=c\n'))), {PORT: '8088', TOKEN: 'a=b=c'});
  assert.equal(customFormatEnv({PORT: '8088', FOO: 'bar'}), 'PORT=8088\nFOO=bar');
  assert.throws(() => customParseEnv('MISSING_EQUALS'), /Invalid environment line/);

  assert.deepEqual(JSON.parse(JSON.stringify(customParseVolumes('config:/config\ndata:/app/data\n'))), [
    {name: 'config', guestPath: '/config'},
    {name: 'data', guestPath: '/app/data'},
  ]);
  assert.equal(customFormatVolumes([{name: 'data', guestPath: '/data'}]), 'data:/data');
  assert.throws(() => customParseVolumes('/no-name'), /Invalid folder mapping/);

  assert.equal(customFormatArgs(['--port', '8088', '--name', 'hello world']), '--port 8088 --name "hello world"');
});

test('mock server supports custom container import, create, edit, install, remove and delete', async () => {
  const srv = createMockServer({jobStepMs: 5, delayMs: 5, stopMs: 5});
  await new Promise(resolve => srv.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${srv.address().port}`;
  try {
    const req = async (method, p, body) => {
      const res = await fetch(`${base}${p}`, {
        method,
        headers: {
          Authorization: 'Bearer demo',
          ...(body ? {'Content-Type': 'application/json'} : {}),
          'X-Homedroid-Request': '1',
        },
        body: body ? JSON.stringify(body) : undefined,
      });
      return {status: res.status, data: await res.json()};
    };

    // Import docker run
    const imp = await req('POST', '/api/modules/custom/import', {text: 'docker run -p 8088:8088 -e FOO=bar traefik/whoami:v1.10.3 --port 8088'});
    assert.equal(imp.status, 200);
    assert.equal(imp.data.config.image, 'traefik/whoami:v1.10.3');
    assert.equal(imp.data.config.port, 8088);
    assert.equal(imp.data.config.env.FOO, 'bar');

    // Create without installing
    const created = await req('POST', '/api/modules/custom', {
      name: 'Whoami', image: 'traefik/whoami:v1.10.3', port: 8088, env: {WHOAMI_PORT_NUMBER: '8088'},
    });
    assert.equal(created.status, 200);
    assert.equal(created.data.app.id, 'custom-whoami');

    // Appears in GET /api/modules with custom: true and image
    const mods = await req('GET', '/api/modules');
    const card = mods.data.apps.find(a => a.id === 'custom-whoami');
    assert.ok(card);
    assert.equal(card.custom, true);
    assert.equal(card.image, 'traefik/whoami:v1.10.3');
    assert.equal(card.installed, false);

    // Edit
    const edited = await req('PUT', '/api/modules/custom/custom-whoami', {
      name: 'Whoami Updated', image: 'traefik/whoami:v1.11.0', port: 8089, env: {WHOAMI_PORT_NUMBER: '8089'},
    });
    assert.equal(edited.status, 200);
    assert.equal(edited.data.imageChanged, true);
    assert.equal(edited.data.app.port, 8089);

    // Delete definition
    const del = await req('DELETE', '/api/modules/custom/custom-whoami');
    assert.equal(del.status, 200);
    const afterDel = await req('GET', '/api/modules');
    assert.equal(afterDel.data.apps.find(a => a.id === 'custom-whoami'), undefined);
  } finally {
    srv.closeAllConnections();
    srv.close();
  }
});

test('every import warning and the isolation wording have a dashboard translation row', () => {
  const core = fs.readFileSync('app/src/main/java/dev/homedroid/CustomAppsCore.kt', 'utf8');
  const templates = [
    ...[...core.matchAll(/warning\("((?:[^"\\]|\\.)*)"/g)].map(m => m[1]),
    ...[...core.matchAll(/const val (?:NOT_APPLIED|IGNORED|NETWORK|DOCKER_SOCKET) = "([^"]*)"/g)].map(m => m[1]),
  ].map(s => s.replace(/\\\$/g, '$'));
  assert.ok(templates.length > 15, `found ${templates.length}`);
  const rows = html.slice(html.indexOf('const DASH_ROWS = ['), html.indexOf('// ---- rows end'));
  for (const text of templates) assert.ok(rows.includes(`['${text}',`), `no DASH_ROWS row for: ${text}`);
  for (const text of ['Not isolated like Docker: runs with Homedroid’s own access.', 'A custom image runs with Homedroid’s own access.']) {
    assert.ok(script.includes(text) && rows.includes(`['${text}`), text);
  }
});

test('mock server forgets a registry password when the image changes registry', async () => {
  const srv = createMockServer({jobStepMs: 5, delayMs: 5, stopMs: 5});
  await new Promise(resolve => srv.listen(0, '127.0.0.1', resolve));
  try {
    const req = async (method, p, body) => (await fetch(`http://127.0.0.1:${srv.address().port}${p}`, {
      method, headers: {Authorization: 'Bearer demo', 'Content-Type': 'application/json', 'X-Homedroid-Request': '1'},
      body: JSON.stringify(body),
    })).json();
    await req('POST', '/api/modules/custom', {name: 'Private', image: 'ghcr.io/a/b:1', registryPassword: 'pw'});
    const same = await req('PUT', '/api/modules/custom/custom-private', {name: 'Private', image: 'ghcr.io/a/b:2'});
    assert.equal(same.app.hasRegistryPassword, true);
    const moved = await req('PUT', '/api/modules/custom/custom-private', {name: 'Private', image: 'evil.example/a/b:2'});
    assert.equal(moved.app.hasRegistryPassword, false);
  } finally {
    srv.closeAllConnections();
    srv.close();
  }
});

test('hostile names, descriptions, images and labels are escaped on the card and in start order', () => {
  const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c]));
  const start = script.indexOf('// ---- Modules');
  const end = script.indexOf('const findMod =', start);
  const ctx = vm.createContext({esc, icon: () => '', badge: () => '', appUrl: p => `http://host:${p}`, GUIDES: {}, tailscaleInfo: () => '', setHTML() {}, renderJob() {}, $: () => ({}), api: async () => ({}), node: null});
  vm.runInContext(script.slice(start, end) + '\nthis.exports = {modCard, setModules: m => { modules = m; }};', ctx);
  const evil = '"><img src=x onerror=alert(1)>';
  ctx.exports.setModules({job: {running: false}, core: [], apps: []});
  for (const installed of [false, true]) {
    const out = ctx.exports.modCard({id: 'custom-x', name: evil, description: evil, image: evil, storageLabel: evil, storageDir: evil, port: 8088, kind: 'app',
      custom: true, installed, enabled: true, state: 'running', update: {status: 'error', error: evil, installedVersion: evil}});
    assert.doesNotMatch(out, /<img/);
  }
});

test('custom containers follow the All, Running and Installed filter, with or without a port', () => {
  const start = script.indexOf('const MOD_FILTERS'), end = script.indexOf('function setModFilter', start);
  const ctx = vm.createContext({});
  vm.runInContext(script.slice(start, end) + '\nthis.exports = {modStage};', ctx);
  const app = {id: 'custom-x', custom: true, port: 0, installed: true, enabled: true, state: 'running'};
  assert.equal(ctx.exports.modStage(app), 0);
  assert.equal(ctx.exports.modStage({...app, enabled: false}), 1);
  assert.equal(ctx.exports.modStage({...app, installed: false, state: 'stopped'}), 2);
});

test('the shared library picker offers only the phone\'s libraries and escapes their names', () => {
  const start = script.indexOf('// ---- Custom containers'), end = script.indexOf('// ---- End custom containers', start);
  const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c]));
  const ctx = vm.createContext({t: s => s, esc});
  vm.runInContext(script.slice(start, end) + '\nthis.field = customLibraryField;', ctx);
  assert.equal(ctx.field([], {}), '', 'hidden without a library');
  assert.equal(ctx.field(undefined, {}), '', 'hidden for an older phone');
  const media = [{key: 'Media', label: 'Media library', apps: ['Jellyfin', 'qBittorrent']}];
  assert.match(ctx.field(media, {}), /<option value="Media" translate="no">Media library \(Jellyfin, qBittorrent\)<\/option>/);
  const saved = ctx.field(media, {sharedLibrary: 'Media', sharedLibraryPath: '/media'});
  assert.match(saved, /<option value="Media" selected/);
  assert.match(saved, /name="sharedLibraryPath"[^>]*value="\/media"/);
  // Its modules were removed since: editing something else must not drop the choice.
  assert.match(ctx.field([], {sharedLibrary: 'Media'}), /<option value="Media" selected/);
  assert.doesNotMatch(ctx.field([{key: '"><img>', label: '<img>', apps: ['<img>']}], {sharedLibraryPath: '"><img>'}), /<img/);
});

test('mock server lists, saves and guards the shared library like the phone', async () => {
  const srv = createMockServer({jobStepMs: 5, delayMs: 5, stopMs: 5});
  await new Promise(resolve => srv.listen(0, '127.0.0.1', resolve));
  try {
    const req = async (method, p, body) => {
      const res = await fetch(`http://127.0.0.1:${srv.address().port}/api/${p}`, {
        method, headers: {Authorization: 'Bearer demo', 'Content-Type': 'application/json', 'X-Homedroid-Request': '1'},
        body: body && JSON.stringify(body),
      });
      return {status: res.status, data: await res.json()};
    };
    const {libraries} = (await req('GET', 'modules/custom')).data;
    const media = libraries.find(l => l.key === 'Media');
    assert.equal(media.label, 'Media library');
    assert.ok(media.apps.includes('Jellyfin'));
    const base = {name: 'copyparty', image: 'copyparty/ac:1.20.29', port: 3923, volumes: [{name: 'cfg', guestPath: '/cfg'}]};
    for (const bad of [{sharedLibrary: '/data', sharedLibraryPath: '/media'}, {sharedLibrary: 'Media'}, {sharedLibrary: 'Media', sharedLibraryPath: '/cfg'}]) {
      assert.equal((await req('POST', 'modules/custom', {...base, ...bad})).status, 400);
    }
    const made = await req('POST', 'modules/custom', {...base, sharedLibrary: 'Media', sharedLibraryPath: '/media', install: true});
    assert.equal(made.status, 200);
    assert.equal((await req('GET', 'modules/custom/custom-copyparty')).data.sharedLibraryPath, '/media');
    let apps;
    for (let i = 0; i < 100; i++) {
      apps = (await req('GET', 'modules')).data.apps;
      if (apps.find(a => a.id === 'custom-copyparty').installed) break;
      await new Promise(r => setTimeout(r, 20));
    }
    const card = apps.find(a => a.id === 'custom-copyparty');
    assert.equal(card.storageLabel, null, 'no "delete the library" choice for a library it does not own');
    assert.ok(apps.find(a => a.id === 'jellyfin').sharedWith.includes('copyparty'), 'deleting the library names the container');
  } finally {
    srv.closeAllConnections();
    srv.close();
  }
});
