'use strict';
// The optional read-only "viewer" dashboard login: the mock enforces it like the phone does (ViewerAccessCore.kt,
// Dashboard.viewerRoute), and the page shows a badge and dims what the phone would refuse.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {createMockServer} = require('./dashboard-mock/server.cjs');
const V = require('./dashboard-mock/viewer.cjs');

async function fixture(t) {
  const server = createMockServer({log: () => {}, delayMs: 15, jobStepMs: 1, stopMs: 80});
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  t.after(() => { server.closeAllConnections(); server.close(); });
  const call = async (route, {method = 'GET', body, cookie, bearer} = {}) => {
    const res = await fetch(`${base}/api/${route}`, {method, headers: {
      ...(cookie ? {Cookie: cookie} : {}), ...(bearer ? {Authorization: `Bearer ${bearer}`} : {}),
      ...(body === undefined ? {} : {'Content-Type': 'application/json'})}, body: body === undefined ? undefined : JSON.stringify(body)});
    return {status: res.status, data: await res.json().catch(() => null), headers: res.headers};
  };
  const login = async password => {
    const r = await call('login', {method: 'POST', body: {password}});
    return {...r, cookie: r.headers.get('set-cookie')?.split(';')[0]};
  };
  return {call, login};
}

test('the password decides the role, and a wrong one is refused', async t => {
  const f = await fixture(t);
  assert.equal((await f.login('nope')).status, 401);
  const admin = await f.login('demo'), viewer = await f.login('viewer-demo-1');
  assert.equal(admin.data.role, 'admin');
  assert.equal(viewer.data.role, 'viewer');
  assert.equal((await f.call('session', {cookie: admin.cookie})).data.role, 'admin');
  assert.equal((await f.call('session', {cookie: viewer.cookie})).data.role, 'viewer');
  assert.equal((await f.call('status', {cookie: viewer.cookie})).data.role, 'viewer', 'a page reload learns the role from status');
  assert.equal((await f.call('status', {cookie: admin.cookie})).data.role, undefined);
  assert.equal((await f.call('status', {bearer: 'viewer-demo-1'})).status, 401, 'scripts cannot use the viewer password');
});

test('a viewer may read the dashboard and nothing else', async t => {
  const f = await fixture(t), {cookie} = await f.login('viewer-demo-1');
  for (const route of ['status', 'overview', 'modules', 'job', 'services', 'deploys', 'settings', 'update']) {
    assert.equal((await f.call(route, {cookie})).status, 200, route);
  }
  const denied = [
    ['modules?check=1'], ['update?refresh=1'], ['terminal'], ['files'], ['files/storage/x'], ['ssh/sessions'], ['ai'], ['mcp/token'], ['tailscale'],
    ['cluster'], ['ir'], ['ir', {method: 'POST', body: {}}], ['ir/transmit', {method: 'POST', body: {}}], ['modules/ir/enable', {method: 'POST', body: {}}], ['modules/ir/disable', {method: 'POST', body: {}}], ['nodes/q3f8d2c6e1a7/status'], ['nodes/q3f8d2c6e1a7/terminal'], ['diagnostics'], ['services/web/logs'], ['modules/mosquitto/connection'],
    ['modules/mosquitto/export'], ['ui/prefs'], ['modules/'], ['deploys/x/config'], ['unknown'],
    ['settings', {method: 'POST', body: {password: 'a-brand-new-password', currentPassword: 'viewer-demo-1'}}],
    ['settings/viewer-password', {method: 'POST', body: {currentPassword: 'viewer-demo-1', clear: true}}],
    ['modules/update-all', {method: 'POST', body: {}}], ['modules/jellyfin/install', {method: 'POST', body: {}}],
    ['modules/romm/env', {method: 'POST', body: {values: {IGDB_CLIENT_ID: 'x'}}}],
    ['services/web/restart', {method: 'POST'}], ['server/restart', {method: 'POST'}], ['deploys', {method: 'POST', body: {}}],
    ['deploys/x', {method: 'DELETE'}], ['ui/prefs', {method: 'PUT', body: {}}], ['cluster/leave', {method: 'POST'}], ['login', {method: 'PUT', body: {}}],
  ];
  for (const [route, options = {}] of denied) assert.equal((await f.call(route, {...options, cookie})).status, 403, `${options.method || 'GET'} ${route}`);
  // The refused write really did nothing: the admin password still works and the viewer password is unchanged.
  assert.equal((await f.login('demo')).data.role, 'admin');
  assert.equal((await f.login('viewer-demo-1')).data.role, 'viewer');
});

test('answers for a viewer carry no secrets', async t => {
  const f = await fixture(t), admin = await f.login('demo'), viewer = await f.login('viewer-demo-1');
  // The admin's own answers do have the fields, so the viewer's lacking them is the redaction, not an empty fixture.
  const adminOverview = (await f.call('overview', {cookie: admin.cookie})).data;
  const adminSettings = (await f.call('settings', {cookie: admin.cookie})).data;
  assert.equal(adminSettings.viewerPasswordSet, true);
  const everyKey = value => value && typeof value === 'object' ? Object.entries(value).flatMap(([k, v]) => [k, ...everyKey(v)]) : [];
  const secretKeys = /pass(word|phrase)?|secret|token|api_?key|auth_?key|private_?key|credential/i;
  const hasNotice = list => list.some(m => m.notice || m.setupNotice || m.loginSetup);
  assert.ok(hasNotice(adminOverview.modules.apps) || hasNotice(adminOverview.modules.core) || adminOverview.deploys.some(d => d.env), 'the fixtures contain something to hide');
  for (const route of ['overview', 'modules', 'deploys', 'job', 'settings', 'status', 'services', 'update']) {
    const {data} = await f.call(route, {cookie: viewer.cookie});
    assert.deepEqual(everyKey(data).filter(k => secretKeys.test(k) && !['hasConnection', 'hasAuthKey'].includes(k)), [], route);
    const text = JSON.stringify(data);
    assert.ok(!text.includes('viewer-demo-1') && !text.includes('"demo"'), route);
  }
  const overview = (await f.call('overview', {cookie: viewer.cookie})).data;
  for (const m of [...overview.modules.apps, ...overview.modules.core]) for (const k of ['notice', 'setupNotice', 'loginSetup', 'tailscale', 'envFields']) assert.ok(!(k in m), `${m.id} ${k}`);
  for (const d of overview.deploys) for (const k of ['env', 'repo', 'build', 'start', 'hooks', 'hasToken', 'hasWebhookSecret']) assert.ok(!(k in d), `${d.id} ${k}`);
  assert.ok(!JSON.stringify(overview).includes('vpnConflict'));
  assert.deepEqual(overview.modules.job.log, []);
  assert.ok(!('viewerPasswordSet' in (await f.call('settings', {cookie: viewer.cookie})).data));
  assert.equal(overview.status.role, 'viewer');
});

test('the owner sets, changes and clears the viewer password; that signs viewers out but not admins', async t => {
  const f = await fixture(t), admin = await f.login('demo'), viewer = await f.login('viewer-demo-1');
  const set = (body, cookie = admin.cookie) => f.call('settings/viewer-password', {method: 'POST', body, cookie});
  assert.equal((await set({currentPassword: 'wrong', password: 'another-viewer-pw'})).status, 403);
  assert.equal((await set({currentPassword: 'demo', password: 'short'})).status, 400);
  assert.equal((await set({currentPassword: 'demo', password: 'x'.repeat(129)})).status, 400);
  assert.equal((await set({currentPassword: 'demo', password: 'demo'})).status, 400);
  assert.equal((await f.call('status', {cookie: viewer.cookie})).status, 200, 'failed attempts leave viewers alone');
  assert.equal((await set({currentPassword: 'demo', password: 'another-viewer-pw'})).status, 200);
  assert.equal((await f.call('status', {cookie: viewer.cookie})).status, 401, 'changing it signs viewers out');
  assert.equal((await f.call('status', {cookie: admin.cookie})).status, 200, 'admins stay in');
  assert.equal((await f.login('viewer-demo-1')).status, 401);
  const again = await f.login('another-viewer-pw');
  assert.equal(again.data.role, 'viewer');
  assert.equal((await f.call('settings', {cookie: admin.cookie})).data.viewerPasswordSet, true);
  assert.equal((await set({currentPassword: 'demo', clear: true})).status, 200);
  assert.equal((await f.call('status', {cookie: again.cookie})).status, 401, 'clearing signs viewers out');
  assert.equal((await f.login('another-viewer-pw')).status, 401);
  assert.equal((await f.call('settings', {cookie: admin.cookie})).data.viewerPasswordSet, false);
});

test('the admin password cannot be changed to the viewer password, and changing it keeps viewers signed in', async t => {
  const f = await fixture(t), admin = await f.login('demo'), viewer = await f.login('viewer-demo-1');
  const change = password => f.call('settings', {method: 'POST', cookie: admin.cookie, body: {password, currentPassword: 'demo'}});
  assert.equal((await change('viewer-demo-1')).status, 400);
  assert.equal((await change('a-new-admin-password')).status, 200);
  assert.equal((await f.login('demo')).status, 401);
  assert.equal((await f.call('status', {cookie: viewer.cookie})).status, 200);
});

test('a viewer can sign out', async t => {
  const f = await fixture(t), viewer = await f.login('viewer-demo-1');
  assert.equal((await f.call('logout', {method: 'POST', cookie: viewer.cookie})).status, 200);
  assert.equal((await f.call('status', {cookie: viewer.cookie})).status, 401);
});

test('the mock allowlist stays in step with ViewerAccessCore.kt', () => {
  const kotlin = fs.readFileSync('app/src/main/java/dev/homedroid/ViewerAccessCore.kt', 'utf8');
  const block = kotlin.slice(kotlin.indexOf('READ_ONLY_GET = setOf('), kotlin.indexOf('/** True when a viewer session'));
  const endpoints = [...block.matchAll(/listOf\("([a-z-]+)"\)/g)].map(m => m[1]).sort();
  assert.deepEqual(endpoints, [...V.READ_ONLY_GET].sort());
  const work = Object.fromEntries([...kotlin.matchAll(/"(\w+)" to "(\w+)"/g)].map(m => [m[1], m[2]]));
  assert.deepEqual(work, {modules: 'check', update: 'refresh'});
  const ok = (m, p, q = '') => V.allowed(m, p, new URLSearchParams(q));
  assert.ok(ok('GET', '/api/status') && ok('POST', '/api/logout'));
  assert.ok(!ok('POST', '/api/status') && !ok('GET', '/api/status/') && !ok('GET', '/api//status') && !ok('GET', '/status') && !ok('GET', '/api/modules', 'check=1'));
});

// --- the page ---------------------------------------------------------------------------------
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];
const start = script.indexOf('// ---- Viewer access ---'), end = script.indexOf('// ---- End viewer access ---');
const section = script.slice(start, end);

function page(language = 'en') {
  const nodes = new Map(), added = [];
  const el = key => {
    if (!nodes.has(key)) {
      const classes = new Set();
      nodes.set(key, {dataset: {}, textContent: '', title: '', value: '', classList: {toggle: (c, on) => on ? classes.add(c) : classes.delete(c), contains: c => classes.has(c)}});
    }
    return nodes.get(key);
  };
  const documentElement = {dataset: {}}, labelled = [
    {dataset: {viewerT: 'title'}, textContent: ''}, {dataset: {viewerT: 'set'}, textContent: ''}, {dataset: {viewerT: 'clear'}, textContent: ''}];
  const requests = [];
  const ctx = vm.createContext({
    document: {documentElement, head: {append: x => added.push(x)}, createElement: () => ({}), addEventListener() {}},
    $: sel => sel === '#viewerStyle' ? added.find(x => x.id === 'viewerStyle') : el(sel), $$: sel => sel === '[data-viewer-t]' ? labelled : [], ACT: {}, moduleConnectionLocale: () => language, addPasswordToggle() {},
    prefsRemote: null, settingsLoaded: true, renderSettings: async () => {},
    api: async (route, options) => { requests.push({route, options}); return {}; },
  });
  vm.runInContext(section, ctx);
  return {ctx, el, documentElement, labelled, requests, run: code => vm.runInContext(code, ctx), added};
}

test('the section sits where every other test can still slice around it', () => {
  assert.ok(start > script.indexOf("api('status', {local: true}).then(showApp)"));
  assert.ok(start < script.indexOf('// ---- Password toggle ---'));
  assert.match(script, /function showApp\(status\) \{\s*if \(status\?\.role\) setRole\(status\.role\)/);
  assert.match(script, /setRole\(login\.role\)/);
});

test('a viewer sees the badge and the page marks itself read-only', () => {
  const p = page();
  assert.equal(p.documentElement.dataset.role, 'admin');
  assert.equal(p.el('#viewBadge').classList.contains('hidden'), true);
  p.run("setRole('viewer')");
  assert.equal(p.documentElement.dataset.role, 'viewer');
  assert.equal(p.el('#viewBadge').classList.contains('hidden'), false);
  assert.equal(p.el('#viewBadge').textContent, 'View only');
  assert.match(p.el('#viewBadge').title, /look, but not change/);
  assert.equal(p.run('prefsRemote'), false, 'a viewer never saves the owner\'s layout');
  p.run("setRole('admin')");
  assert.equal(p.el('#viewBadge').classList.contains('hidden'), true);
  assert.equal(p.documentElement.dataset.role, 'admin');
});

test('buttons are dimmed and blocked for a viewer except looking, signing out and closing dialogs', () => {
  const p = page();
  p.run("setRole('viewer')");
  assert.equal(p.run("viewerBlocks('install')"), true);
  assert.equal(p.run("viewerBlocks('updateMod')"), true);
  assert.equal(p.run("viewerBlocks('anything-new')"), true, 'new buttons are blocked until listed');
  for (const act of ['logout', 'theme', 'toggleJob', 'closeLogs']) assert.equal(p.run(`viewerBlocks('${act}')`), false, act);
  const css = p.added.at(-1).textContent;
  assert.match(css, /html\[data-role="viewer"\] \[data-act\].*:not\(\[data-act="logout"\]\)/);
  p.run("setRole('admin')");
  assert.equal(p.run("viewerBlocks('install')"), false);
  assert.equal(p.added.at(-1).textContent, '');
});

test('the copy covers every dashboard language with the same keys, and the page keys exist', () => {
  const p = page();
  const copy = p.run('viewerCopy'), keys = Object.keys(copy.en).sort();
  assert.deepEqual(Object.keys(copy).sort(), ['ar', 'de', 'en', 'pt-BR', 'ru']);
  for (const [lang, table] of Object.entries(copy)) {
    assert.deepEqual(Object.keys(table).sort(), keys, lang);
    for (const [k, v] of Object.entries(table)) assert.ok(v.trim(), `${lang}.${k}`);
  }
  for (const m of html.matchAll(/data-viewer-t="(\w+)"/g)) assert.ok(keys.includes(m[1]), m[1]);
  const pt = page('pt-BR'); pt.run("setRole('viewer')");
  assert.equal(pt.el('#viewBadge').textContent, 'Somente leitura');
  const ru = page('ru'); ru.run("setRole('viewer')");
  assert.equal(ru.el('#viewBadge').textContent, 'Только просмотр');
  assert.equal(ru.labelled[0].textContent, 'Пароль для просмотра');
  const fr = page('fr'); fr.run("setRole('viewer')");
  assert.equal(fr.el('#viewBadge').textContent, 'View only', 'unknown languages fall back to English');
});

test('Settings sets and clears the viewer password through the phone', async () => {
  const p = page();
  p.el('#viewerCurrent').value = ''; p.el('#viewerNew').value = 'a-viewer-password';
  await p.run('viewerPasswordSave(false)');
  assert.equal(p.requests.length, 0, 'the current password is required');
  assert.match(p.el('#viewerMessage').textContent, /current dashboard password/);
  p.el('#viewerCurrent').value = 'demo'; p.el('#viewerNew').value = 'short';
  await p.run('viewerPasswordSave(false)');
  assert.equal(p.requests.length, 0);
  p.el('#viewerNew').value = 'a-viewer-password';
  await p.run('viewerPasswordSave(false)');
  assert.deepEqual(JSON.parse(JSON.stringify(p.requests[0])), {route: 'settings/viewer-password', options: {method: 'POST', body: {currentPassword: 'demo', password: 'a-viewer-password'}}});
  assert.equal(p.el('#viewerCurrent').value, '');
  assert.equal(p.el('#viewerNew').value, '');
  assert.match(p.el('#viewerMessage').textContent, /Viewer password saved/);
  p.el('#viewerCurrent').value = 'demo';
  await p.run('viewerPasswordSave(true)');
  assert.deepEqual(JSON.parse(JSON.stringify(p.requests[1].options.body)), {currentPassword: 'demo', clear: true});
  assert.match(p.el('#viewerMessage').textContent, /removed/);
  p.run("renderViewerStatus({viewerPasswordSet: true})");
  assert.equal(p.el('#viewerStatus').textContent, 'A viewer password is set.');
});
