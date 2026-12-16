'use strict';
// The "Install unknown apps" disclosure in Settings, Updates (Play Protect work): the card explains the
// permission and asks the phone to open it, only while Android has not allowed it yet.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {createMockServer} = require('./dashboard-mock/server.cjs');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];

function render(allowed) {
  const start = script.indexOf('async function renderUpdate'), end = script.indexOf('/** While Android installs');
  let out = '';
  const u = {version: '1.0.0', latest: {version: '1.1.0', apk: 'x.apk', size: 10, notes: ''}, available: true, state: 'idle',
    done: 0, total: 0, checkedAt: 0, checkError: null, error: null, allowed, silent: false};
  const ctx = vm.createContext({$: () => ({}), $$: () => [], api: async () => u, icon: n => `<i-${n}/>`, esc: s => String(s), bytes: n => `${n}B`,
    setHTML: (_, h) => { out = h; }, clearTimeout() {}, setTimeout() {}, tab: 'settings', waitForNewVersion() {}, toast() {}, showUpdatePill() {}, autoUpdateMarkup: () => '', t: s => s});
  return vm.runInContext(`let update = null, updateTimer = 0, updateVersion = null, waitingForUpdate = false;
    ${script.slice(start, end)}; renderUpdate().then(() => 0)`, ctx).then(() => out);
}

test('the Updates card explains the permission and offers to open it on the phone while not allowed', async () => {
  const out = await render(false);
  assert.match(out, /id="installAccessNotice"/);
  assert.match(out, /Allow Homedroid to install its own updates/);
  assert.match(out, /SHA256SUMS/);
  assert.match(out, /installs nothing else/);
  assert.match(out, /data-act="updAllow"/);
  assert.match(out, /Install unknown apps, then turn on Allow from this source/, 'the manual steps are shown too');
});

test('the notice is gone once Android allows it', async () => {
  const out = await render(true);
  assert.doesNotMatch(out, /installAccessNotice|updAllow/);
});

test('updAllow posts to update/allow-installs and the strings are translated', async () => {
  const start = script.indexOf('  async updAllow()'), end = script.indexOf('  updUpload', start - 200);
  const calls = [];
  const ctx = vm.createContext({api: async (p, o) => { calls.push([p, o]); return {}; }, toast() {}, renderUpdate() {}});
  await vm.runInContext(`const ACT = {${script.slice(start, script.indexOf('\n  tsSettings', start)).replace(/,\s*$/, '')}}; ACT.updAllow()`, ctx);
  assert.equal(calls[0][0], 'update/allow-installs'); assert.equal(calls[0][1].method, 'POST');
  for (const key of ['Allow Homedroid to install its own updates', 'Show on the phone'])
    assert.ok(script.includes(`['${key}', `), `${key} has a catalogue row`);
  void end;
});

test('the mock accepts the ask for an admin and refuses it for a view-only login', async t => {
  const server = createMockServer({log: () => {}, delayMs: 5, jobStepMs: 1, stopMs: 50});
  await new Promise(r => server.listen(0, '127.0.0.1', r));
  t.after(() => { server.closeAllConnections(); server.close(); });
  const base = `http://127.0.0.1:${server.address().port}/api/`;
  const post = async (route, headers) => fetch(base + route, {method: 'POST', headers});
  assert.equal((await fetch(base + 'update', {headers: {Authorization: 'Bearer demo'}}).then(r => r.json())).allowed, true);
  assert.equal((await post('update/allow-installs', {Authorization: 'Bearer demo'})).status, 200);
  const login = await fetch(base + 'login', {method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify({password: 'viewer-demo-1'})});
  const cookie = login.headers.get('set-cookie').split(';')[0];
  assert.equal((await post('update/allow-installs', {Cookie: cookie})).status, 403);
});
