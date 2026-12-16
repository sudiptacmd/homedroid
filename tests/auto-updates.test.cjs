'use strict';
// Opt-in app update without Android's prompt (Android 12+) and the daily automatic app update. The
// PackageInstaller wiring and the install decisions are JVM-tested (UpdaterCoreTest); this covers the
// mock API and the dashboard UI.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {createMockServer} = require('./dashboard-mock/server.cjs');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];
const section = (from, to) => script.slice(script.indexOf(from), script.indexOf(to, script.indexOf(from)));

async function fixture(t) {
  const server = createMockServer({log() {}, delayMs: 5, jobStepMs: 1, stopMs: 20});
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  t.after(() => { server.closeAllConnections(); server.close(); });
  const request = async (route, method = 'GET', body) => {
    const res = await fetch(base + '/api/' + route, {method, headers: {Authorization: 'Bearer demo', ...(body === undefined ? {} : {'Content-Type': 'application/json', 'X-Homedroid-Request': '1'})}, body: body === undefined ? undefined : JSON.stringify(body)});
    return {status: res.status, data: await res.json()};
  };
  const waitFor = async ready => {
    for (let i = 0; i < 200; i++) { const {data} = await request('update'); if (ready(data)) return data; await new Promise(r => setTimeout(r, 10)); }
    assert.fail('update did not reach the expected state');
  };
  return {server, request, waitFor};
}

test('every automatic update setting is off by default', async t => {
  const f = await fixture(t);
  const u = (await f.request('update')).data;
  assert.equal(u.silentSupported, true);
  assert.equal(u.silentInstall, false);
  assert.equal(u.autoUpdate, false);
  assert.equal(u.confirmReason, null);
});

test('update/settings saves only what is posted and rejects bad input', async t => {
  const f = await fixture(t);
  assert.equal((await f.request('update/settings', 'POST', {silentInstall: true})).status, 200);
  assert.equal((await f.request('update')).data.silentInstall, true);
  assert.equal((await f.request('update/settings', 'POST', {autoUpdate: true})).status, 200);
  assert.equal((await f.request('update')).data.autoUpdate, true);
  // The daily automatic update is an extra of the silent install: turning that off turns it off.
  await f.request('update/settings', 'POST', {silentInstall: false});
  const off = (await f.request('update')).data;
  assert.equal(off.silentInstall, false); assert.equal(off.autoUpdate, false);
  for (const bad of [{silentInstall: 'yes'}, {autoUpdate: 1}, {silentInstall: null}]) {
    assert.equal((await f.request('update/settings', 'POST', bad)).status, 400, JSON.stringify(bad));
  }
});

test('a silent install that Android still asks about reports the confirm state with its reason', async t => {
  const f = await fixture(t);
  f.server.state.self.update.androidAsks = true;
  await f.request('update/settings', 'POST', {silentInstall: true});
  assert.equal((await f.request('update/install', 'POST')).status, 200);
  const waiting = await f.waitFor(u => u.state === 'confirm');
  assert.equal(waiting.confirmReason, 'silent-declined');
  assert.equal(waiting.version, f.server.state.self.version);
  // Without the setting the same prompt is the ordinary one.
  const g = await fixture(t);
  g.server.state.self.update.androidAsks = true; g.server.state.self.update.state = 'confirm';
  assert.equal((await g.request('update')).data.confirmReason, 'manual');
});

test('a silent install that Android allows goes straight through to the new version', async t => {
  const f = await fixture(t);
  await f.request('update/settings', 'POST', {silentInstall: true});
  await f.request('update/install', 'POST');
  const done = await f.waitFor(u => u.version === u.latest.version && u.state === 'idle');
  assert.equal(done.available, false);
});

test('viewers can read the settings but not change them', () => {
  // Mock viewer rules (tests/dashboard-mock/viewer.cjs) mirror ViewerAccessCore: POST is never allowed.
  const V = require('./dashboard-mock/viewer.cjs');
  assert.equal(V.allowed('GET', '/api/update', new URLSearchParams()), true);
  assert.equal(V.allowed('POST', '/api/update/settings', new URLSearchParams()), false);
});

const markupContext = extra => {
  const calls = [], toasts = [];
  const ctx = vm.createContext({
    esc: s => String(s ?? '').replaceAll('<', '&lt;'), dashLocale: () => 'en', toast: (m, bad) => toasts.push([m, bad]),
    api: async (path, options) => { calls.push({path, options}); return {}; }, renderUpdate: async () => {}, ...extra,
  });
  vm.runInContext(section('// ---- Automatic updates', '// ---- End automatic updates'), ctx);
  return {ctx, calls, toasts};
};

test('the Updates card shows the two app update switches, off, the daily one needing the first', () => {
  const {ctx} = markupContext();
  const off = vm.runInContext(`autoUpdateMarkup({silentSupported: true, silentInstall: false, autoUpdate: false})`, ctx);
  assert.match(off, /Install app updates without asking/);
  assert.match(off, /data-key="silentInstall" >/);
  assert.match(off, /data-key="autoUpdate" +disabled>/, 'the daily update needs the silent install first');
  const on = vm.runInContext(`autoUpdateMarkup({silentSupported: true, silentInstall: true, autoUpdate: true})`, ctx);
  assert.match(on, /data-key="silentInstall" checked/);
  assert.match(on, /data-key="autoUpdate" checked >/);
});

test('older Android versions get no app update switches', () => {
  const {ctx} = markupContext();
  const old = vm.runInContext(`autoUpdateMarkup({silentSupported: false})`, ctx);
  assert.doesNotMatch(old, /silentInstall|autoUpdate/);
});

test('changing a switch posts to update/settings and refreshes the card', async () => {
  const {ctx, calls} = markupContext();
  await vm.runInContext(`updSettingChange({dataset: {key: 'silentInstall'}, checked: true})`, ctx);
  assert.deepEqual(JSON.parse(JSON.stringify(calls.map(c => [c.path, c.options.method, c.options.body]))), [['update/settings', 'POST', {silentInstall: true}]]);
});

test('a failed save shows the phone\'s message', async () => {
  const {ctx, toasts} = markupContext({api: async () => { throw new Error('Installing updates without asking needs Android 12 or later'); }});
  await vm.runInContext(`updSettingChange({dataset: {key: 'silentInstall'}, checked: true})`, ctx);
  assert.equal(toasts.at(-1)[0], 'Installing updates without asking needs Android 12 or later'); assert.equal(toasts.at(-1)[1], true);
});

test('the update card explains a prompt Android still insists on', async () => {
  const out = [];
  const box = {};
  const ctx = vm.createContext({
    $: () => box, $$: () => [], clearTimeout() {}, setTimeout() { return 0; }, esc: s => String(s ?? ''), icon: () => '', bytes: n => String(n),
    setHTML: (el, h) => out.push(h), tab: 'settings', dashLocale: () => 'en', apiBase: () => '/api/', fetch: () => new Promise(() => {}),
    autoUpdateMarkup: () => '', toast() {}, api: async () => ({version: '1.3.0', latest: {version: '1.4.0'}, available: true, state: 'confirm', confirmReason: 'silent-declined', checkedAt: 0}),
  });
  vm.runInContext(section('// ---- App updates', '// ---- Automatic updates'), ctx);
  await vm.runInContext('renderUpdate()', ctx);
  assert.match(out.at(-1), /Confirm the update on the phone/);
  assert.match(out.at(-1), /Install app updates without asking/);
  vm.runInContext(`api = async () => ({version: '1.3.0', latest: {version: '1.4.0'}, available: true, state: 'confirm', confirmReason: 'manual', checkedAt: 0})`, ctx);
  await vm.runInContext('renderUpdate()', ctx);
  assert.match(out.at(-1), /Confirm on the phone:/);
  assert.doesNotMatch(out.at(-1), /Android still needs your OK/);
});

test('the permission is declared, documented and used only behind the setting', () => {
  const manifest = fs.readFileSync('app/src/main/AndroidManifest.xml', 'utf8');
  assert.match(manifest, /android\.permission\.UPDATE_PACKAGES_WITHOUT_USER_ACTION/);
  assert.match(fs.readFileSync('docs/permissions.md', 'utf8'), /UPDATE_PACKAGES_WITHOUT_USER_ACTION/);
  const updater = fs.readFileSync('app/src/main/java/dev/homedroid/Updater.kt', 'utf8');
  assert.doesNotMatch(updater, /^\s*if \(Build\.VERSION\.SDK_INT >= 31\) setRequireUserAction/m, 'never set unconditionally');
  assert.match(updater, /if \(silent && Build\.VERSION\.SDK_INT >= 31\) setRequireUserAction/);
});
