'use strict';
// Battery guard page: its pure helpers, the page wiring in dashboard.html, and the mock endpoints it uses.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {createMockServer} = require('./dashboard-mock/server.cjs');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const a = html.indexOf('// ---- Battery guard helpers'), b = html.indexOf('// ---- End battery guard helpers');
const ctx = vm.createContext({});
vm.runInContext(html.slice(a, b) + `\nthis.api = {${[...html.slice(a, b).matchAll(/^(?:async )?(?:function|const) (\w+)/gm)].map(m => m[1]).join(',')}};`, ctx);
const H = ctx.api, plain = x => JSON.parse(JSON.stringify(x));
const ON = 'http://192.168.1.50/relay/0?turn=on', OFF = 'http://192.168.1.50/relay/0?turn=off';

test('markers are present and the page is wired into the dashboard', () => {
  assert.ok(a > 0 && b > a); assert.ok(b < html.indexOf('// ---- IPCam and settings'));
  assert.match(html, /<a title="Battery guard" href="#battery" data-tab="battery">/);
  assert.match(html, /<section data-view="battery" class="hidden">/);
  assert.match(html, /registerPage\('battery', renderBattery, 5000\);/);
  for (const id of ['bgHead', 'bgPlug', 'bgHow']) assert.ok(html.includes(`id="${id}"`), id);
  for (const act of ['bgToggle', 'bgTest', 'bgEdit']) { assert.ok(html.includes(`data-act="${act}"`) || html.includes(`'${act}'`), act); assert.match(html, new RegExp(`\\b${act}\\(`), act); }
  assert.ok(html.includes('<symbol id="i-battery"'));
});

test('every state has a badge and a sentence', () => {
  const base = {low: 30, high: 80, battery: {level: 55, charging: true}};
  for (const state of ['off', 'needs_setup', 'charging', 'holding', 'waiting']) {
    assert.ok(H.BG_STATES[state].label, state); assert.ok(H.bgSummary({...base, state}).length > 10, state);
  }
  assert.match(H.bgSummary({...base, state: 'charging'}), /at 55%.*off at 80%/);
  assert.match(H.bgSummary({...base, state: 'holding', battery: {level: 42, charging: false}}), /at 42%.*on at 30%/);
  assert.match(H.bgSummary({...base, state: 'waiting', battery: {level: 81, charging: true}}), /switch off/);
  assert.match(H.bgSummary({...base, state: 'waiting', battery: {level: 29, charging: false}}), /switch on/);
  assert.match(H.bgSummary({...base, state: 'off'}), /^Off\..*55% and charging/);
  assert.match(H.bgSummary({...base, state: 'something new'}), /^Off\./);
});

test('the form is checked the way BatteryGuardCore checks it', () => {
  assert.deepEqual(plain(H.bgBody({low: '30', high: '80', method: 'GET', onUrl: ` ${ON} `, offUrl: OFF})), {low: 30, high: 80, method: 'GET', onUrl: ON, offUrl: OFF});
  assert.equal(H.bgBody({low: '30', high: '80', method: 'POST', onUrl: '', offUrl: ''}).method, 'POST');
  assert.equal(H.bgBody({low: '30', high: '80', method: 'DELETE', onUrl: '', offUrl: ''}).method, 'GET');
  assert.throws(() => H.bgBody({low: '4', high: '80'}), /5% and 90%/); assert.throws(() => H.bgBody({low: '', high: '80'}), /5% and 90%/);
  assert.throws(() => H.bgBody({low: '30.5', high: '80'}), /5% and 90%/); assert.throws(() => H.bgBody({low: '30', high: '101'}), /20% and 100%/);
  assert.throws(() => H.bgBody({low: '75', high: '80'}), /at least 10%/);
  assert.throws(() => H.bgBody({low: '30', high: '80', onUrl: '192.168.1.50/on'}), /"on" address/);
  assert.throws(() => H.bgBody({low: '30', high: '80', onUrl: ON, offUrl: 'ftp://plug/off'}), /"off" address/);
  for (const ok of [ON, 'https://ha.example.org:8123/api/webhook/abc', 'HTTP://plug.lan/cm?cmnd=Power%20On', 'http://[fe80::1]/on']) assert.equal(H.bgUrlOk(ok), true, ok);
  for (const bad of ['', 'plug.lan/on', 'ftp://plug.lan', 'javascript:alert(1)', 'http://', 'http:///on', 'http://plug.lan/a b', 'http://' + 'a'.repeat(2000), null]) assert.equal(H.bgUrlOk(bad), false, String(bad));
});

async function mock(t) {
  const server = createMockServer({log() {}, delayMs: 5, jobStepMs: 1});
  await new Promise(r => server.listen(0, '127.0.0.1', r)); t.after(() => { server.closeAllConnections(); server.close(); });
  const base = `http://127.0.0.1:${server.address().port}`;
  return async (route, method = 'GET', body) => {
    const res = await fetch(base + '/api/' + route, {method, headers: {Authorization: 'Bearer demo', ...(body === undefined ? {} : {'Content-Type': 'application/json'})}, body: body === undefined ? undefined : JSON.stringify(body)});
    return {status: res.status, data: await res.json().catch(() => null)};
  };
}

test('mock battery guard: status, settings and their checks', async t => {
  const r = await mock(t), s = (await r('battery-guard')).data;
  assert.equal(s.enabled, true); assert.ok(H.BG_STATES[s.state], s.state); assert.equal(typeof s.battery.level, 'number'); assert.equal(typeof s.battery.charging, 'boolean');
  assert.deepEqual([s.low, s.high, s.method], [30, 85, 'GET']); assert.ok(H.bgUrlOk(s.onUrl) && H.bgUrlOk(s.offUrl)); assert.equal(s.last, null);
  assert.ok(H.bgSummary(s).length > 10);
  const set = (await r('battery-guard', 'POST', {low: 40, high: 75, method: 'post'})).data;
  assert.deepEqual([set.low, set.high, set.method, set.onUrl], [40, 75, 'POST', s.onUrl]);
  for (const [body, re] of [[{low: 4}, /5% and 90%/], [{high: 101}, /20% and 100%/], [{low: 70}, /at least 10%/], [{method: 'DELETE'}, /GET or POST/], [{onUrl: 'plug/on'}, /"on" address/], [{offUrl: 'ftp://x/off'}, /"off" address/]]) {
    const bad = await r('battery-guard', 'POST', body); assert.equal(bad.status, 400, JSON.stringify(body)); assert.match(bad.data.error, re);
  }
  assert.equal((await r('battery-guard')).data.low, 40, 'a rejected form changes nothing');
  const cleared = (await r('battery-guard', 'POST', {offUrl: ''})).data; assert.equal(cleared.state, 'needs_setup'); assert.equal(cleared.offUrl, '');
  assert.equal((await r('battery-guard/test', 'POST', {action: 'off'})).status, 409);
  assert.equal((await r('battery-guard/nope')).status, 404);
});

test('mock battery guard: the switch, the module card and the test buttons', async t => {
  const r = await mock(t);
  const mod = async () => (await r('modules')).data.core.find(m => m.id === 'battery');
  assert.deepEqual([(await mod()).enabled, (await mod()).state, (await mod()).kind], [true, 'ready', 'core']);
  assert.equal((await r('battery-guard', 'POST', {enabled: false})).data.state, 'off'); assert.equal((await mod()).enabled, false);
  assert.equal((await r('modules/battery/enable', 'POST', {})).status, 200); assert.equal((await r('battery-guard')).data.enabled, true);
  assert.equal((await r('modules/battery/restart', 'POST', {})).status, 400);

  assert.equal((await r('battery-guard/test', 'POST', {action: 'toggle'})).status, 400);
  const off = await r('battery-guard/test', 'POST', {action: 'off'});
  assert.equal(off.status, 200); assert.deepEqual([off.data.last.action, off.data.last.ok, off.data.battery.charging], ['off', true, false]); assert.match(off.data.last.detail, /HTTP 200/);
  const on = await r('battery-guard/test', 'POST', {action: 'on'}); assert.deepEqual([on.data.last.action, on.data.battery.charging], ['on', true]);
  await r('battery-guard', 'POST', {onUrl: 'http://plug.invalid/on'});
  const lost = await r('battery-guard/test', 'POST', {action: 'on'});
  assert.equal(lost.status, 502); assert.match(lost.data.error, /Couldn't reach the plug/); assert.equal((await r('battery-guard')).data.last.ok, false);
});
