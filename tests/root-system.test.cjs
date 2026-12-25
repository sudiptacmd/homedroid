'use strict';
// Root features "keep-alive", "cpu" and "reboot": their dashboard blocks (drawn and driven in node:vm) and mock endpoints.
// The phone's side is covered by RootKeepAliveCoreTest, RootCpuCoreTest and RootRebootCoreTest.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const {rootPage, STATUS, COPY} = require('./root-dashboard.test.cjs');
const {createMockServer} = require('./dashboard-mock/server.cjs');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8').replace(/\r\n/g, '\n');

const LOCALES = ['en', 'pt-BR', 'ar', 'ru', 'de', 'es'];
const IDS = ['keep-alive', 'cpu', 'reboot'];
const placeholders = text => [...String(text).matchAll(/\{(\w+)\}/g)].map(m => m[1]).sort().join(',');
const plain = x => JSON.parse(JSON.stringify(x));

/** A GET /api/root answer with [status] and [settings] for one feature. */
function status(id, over = {}, enabled = true) {
  const s = STATUS();
  s.features[id] = {enabled, settings: over.settings || {}, status: over.status || {}, last: null};
  return s;
}
async function page(id, over, {language = 'en', enabled = true} = {}) {
  const p = rootPage(language, {status: status(id, over, enabled)});
  await p.P.renderRoot();
  return p;
}
const card = (p, id) => {
  const h = p.nodes['#rtFeatures'].innerHTML, at = h.indexOf(`data-root-feature="${id}"`);
  return h.slice(at, h.indexOf('data-root-feature=', at + 10) < 0 ? undefined : h.indexOf('data-root-feature=', at + 10));
};

test('each block sits between its markers and has the same copy keys in all four languages', async () => {
  const p = rootPage('en');
  for (const id of IDS) {
    const a = html.indexOf(`// ---- Root feature: ${id} ----`), b = html.indexOf(`// ---- End root feature: ${id} ----`);
    assert.ok(a > 0 && b > a, id);
    const copy = p.P.ROOT_UI[id].copy, en = copy.en;
    assert.deepEqual(Object.keys(copy), LOCALES);
    for (const locale of LOCALES.slice(1)) {
      assert.deepEqual(Object.keys(copy[locale]), Object.keys(en), `${id} ${locale}`);
      for (const k of Object.keys(en)) {
        assert.ok(String(copy[locale][k]).trim(), `${id}.${locale}.${k}`);
        assert.equal(placeholders(copy[locale][k]), placeholders(en[k]), `${id}.${locale}.${k}`);
      }
    }
  }
});

test('keep-alive shows the adb commands for the real package, as copyable text', async () => {
  const p = await page('keep-alive', {status: {applied: true, package: 'dev.homedroid.test', sdk: 35, phantom: true}});
  const h = card(p, 'keep-alive');
  for (const cmd of ['adb shell device_config set_sync_disabled_for_tests persistent', 'adb shell device_config put activity_manager max_phantom_processes 2147483647',
    'adb shell settings put global settings_enable_monitor_phantom_procs false', 'adb shell dumpsys deviceidle whitelist +dev.homedroid.test',
    'adb shell cmd appops set dev.homedroid.test RUN_ANY_IN_BACKGROUND allow', 'adb shell am set-standby-bucket dev.homedroid.test active'])
    assert.ok(h.includes(cmd), cmd);
  assert.match(h, /<pre [^>]*translate="no"/);
  const old = card(await page('keep-alive', {status: {package: 'dev.homedroid', phantom: false}}), 'keep-alive');
  assert.ok(!old.includes('device_config') && old.includes('whitelist +dev.homedroid'));
  const copied = [];
  p.box.copyText = (text, what) => copied.push([text, what]);
  const text = h.match(/data-text="([^"]*)"/)[1].replace(/&#39;/g, "'");
  p.ACT.rtKaCopy({dataset: {text, what: 'Commands copied'}});
  assert.equal(copied[0][1], 'Commands copied');
  assert.equal(copied[0][0].split('\n').length, 6);
});

test('keep-alive is drawn in every language', async () => {
  for (const [lang, locale] of [['pt-BR', 'pt-BR'], ['ar', 'ar'], ['ru', 'ru']]) {
    const h = card(await page('keep-alive', {}, {language: lang}), 'keep-alive');
    assert.ok(h.includes(rootPage(lang).P.ROOT_UI['keep-alive'].copy[locale].title), locale);
  }
});

test('cpu: offers the scanned governors, saves the choice and scans on request', async () => {
  const p = await page('cpu', {settings: {governor: 'performance'}, status: {governors: ['schedutil', 'performance'], scanned: 5, applied: 'performance',
    policies: [{name: 'policy0', current: 'performance', available: ['schedutil', 'performance']}]}});
  const h = card(p, 'cpu');
  assert.match(h, /<option value="performance" selected>performance<\/option>/);
  assert.match(h, /<option value="schedutil">schedutil<\/option>/);
  assert.match(h, /<option value="">Leave the phone’s own<\/option>/);
  const picked = {value: 'schedutil'};
  await p.ACT.rtCpuSave({closest: () => ({querySelector: sel => { assert.equal(sel, '[data-rt-cpu]'); return picked; }})});
  assert.deepEqual(plain(p.calls.at(-1)), ['root/cpu', 'POST', {settings: {governor: 'schedutil'}}]);
  await p.ACT.rtCpuScan();
  assert.deepEqual(plain(p.calls.at(-1)), ['root/cpu/scan', 'POST', {}]);
  assert.deepEqual(p.toasts.at(-1), ['Scan finished', false]);
});

test('cpu: says what to do before a scan, and when a phone offers a single governor', async () => {
  assert.ok(card(await page('cpu', {}), 'cpu').includes('Scan the phone to see which governors it offers.'));
  const one = card(await page('cpu', {status: {governors: ['schedutil'], scanned: 5, policies: [{name: 'policy0', current: 'schedutil', available: ['schedutil']}]}}), 'cpu');
  assert.ok(one.includes('offers only “schedutil”'));
  assert.ok(one.includes('translate="no">schedutil</bdi>'));
  const saved = card(await page('cpu', {settings: {governor: 'interactive'}, status: {governors: ['schedutil'], scanned: 5, policies: [{name: 'policy0', current: 'schedutil', available: ['schedutil']}]}}), 'cpu');
  assert.match(saved, /<option value="interactive" selected>/, 'a saved governor stays selectable');
  for (const lang of ['pt-BR', 'ar', 'ru', 'de', 'es']) assert.doesNotMatch(card(await page('cpu', {}, {language: lang}), 'cpu'), /[{}]/);
});

const DAYS = [1, 3, 5];
test('reboot: shows the next reboot and warns when Homedroid will not start again', async () => {
  const next = Math.floor(Date.parse('2030-01-07T04:00:00Z') / 1000);
  const ok = card(await page('reboot', {status: {time: '04:00', days: DAYS, minUptimeHours: 12, nextRun: next, running: true, autostart: true}}), 'reboot');
  assert.ok(ok.includes('Next reboot: <bdi translate="no">'), ok);
  assert.ok(!ok.includes('does not start by itself'));
  assert.ok(ok.includes('at least 12 h'));
  const warn = card(await page('reboot', {status: {time: '04:00', days: DAYS, minUptimeHours: 12, nextRun: next, running: true, autostart: false}}), 'reboot');
  assert.match(warn, /class="notice [^"]*">.*does not start by itself/s);
  assert.ok(warn.includes('“Start on boot”'));
  const off = card(await page('reboot', {status: {time: '04:00', days: DAYS, minUptimeHours: 12, nextRun: next, autostart: false}}, {enabled: false}), 'reboot');
  assert.ok(off.includes('No reboot is planned') && !off.includes('does not start by itself'));
});

test('reboot: the schedule form posts time, days and minimum uptime', async () => {
  const p = await page('reboot', {status: {time: '05:30', days: DAYS, minUptimeHours: 8, nextRun: 1, autostart: true}});
  p.ACT.rtRebootEdit();
  const d = p.dialogs.at(-1);
  assert.equal(d.title, 'Scheduled reboot');
  assert.match(d.body, /type="time" name="time" value="05:30"/);
  assert.match(d.body, /name="minUptimeHours"[^>]*value="8"/);
  const checked = [...d.body.matchAll(/name="days" value="(\d)"( checked)?/g)].filter(m => m[2]).map(m => Number(m[1]));
  assert.deepEqual(checked, DAYS);
  p.box.FormData = class { constructor(form) { this.form = form; } *[Symbol.iterator]() { yield* this.form.values; } };
  const errors = [];
  assert.equal(await d.submit({values: [['time', '06:15'], ['minUptimeHours', '24']]}, m => errors.push(m)), false);
  assert.deepEqual(errors, ['Choose at least one day.']);
  assert.ok(!p.calls.some(c => c[0] === 'root/reboot'));
  assert.equal(await d.submit({values: [['time', '06:15'], ['days', '0'], ['days', '6'], ['minUptimeHours', '24']]}, m => errors.push(m)), true);
  assert.deepEqual(plain(p.calls.at(-1)), ['root/reboot', 'POST', {settings: {time: '06:15', days: [0, 6], minUptimeHours: 24}}]);
});

test('reboot: an English locale draws weekday names in the form, Arabic is right to left', async () => {
  const en = await page('reboot', {status: {days: [0]}});
  en.ACT.rtRebootEdit();
  assert.match(en.dialogs.at(-1).body, /Sunday/); assert.match(en.dialogs.at(-1).body, /Saturday/);
  const ar = await page('reboot', {status: {days: [0]}}, {language: 'ar'});
  ar.ACT.rtRebootEdit();
  assert.equal(ar.dialogs.at(-1).locale, 'ar');
  assert.equal(ar.dialogs.at(-1).title, COPY.ar && ar.P.ROOT_UI.reboot.copy.ar.title);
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

test('mock: cpu scan lists the three governors and the governor is validated', async t => {
  const r = await mock(t);
  await r('root', 'POST', {enabled: true});
  assert.deepEqual((await r('root')).data.features.cpu.status.governors, []);
  const scan = await r('root/cpu/scan', 'POST', {});
  assert.equal(scan.status, 200);
  const s = scan.data.features.cpu.status;
  assert.deepEqual(s.governors, ['schedutil', 'performance', 'powersave']);
  assert.ok(s.scanned > 0);
  assert.equal((await r('root/cpu/nope', 'POST', {})).status, 404);
  for (const bad of ['Perf', 'a-b', 'x'.repeat(33)]) assert.equal((await r('root/cpu', 'POST', {settings: {governor: bad}})).status, 400, bad);
  const on = (await r('root/cpu', 'POST', {enabled: true, settings: {governor: 'performance'}})).data.features.cpu;
  assert.equal(on.settings.governor, 'performance'); assert.equal(on.status.applied, 'performance');
  assert.equal((await r('root/cpu', 'POST', {enabled: false})).data.features.cpu.status.applied, '');
});

test('mock: reboot validates the schedule and reports the next run and autostart', async t => {
  const r = await mock(t);
  await r('root', 'POST', {enabled: true});
  const first = (await r('root')).data.features.reboot.status;
  assert.equal(first.time, '04:00'); assert.equal(first.minUptimeHours, 12); assert.equal(first.days.length, 7); assert.equal(first.autostart, true);
  for (const bad of [{time: '24:00'}, {time: '4:00'}, {days: []}, {days: [7]}, {days: [1.5]}, {minUptimeHours: 0}, {minUptimeHours: 721}])
    assert.equal((await r('root/reboot', 'POST', {settings: bad})).status, 400, JSON.stringify(bad));
  const saved = (await r('root/reboot', 'POST', {enabled: true, settings: {time: '23:30', days: [6, 0, 6], minUptimeHours: 24}})).data.features.reboot;
  assert.deepEqual(saved.settings, {time: '23:30', days: [0, 6], minUptimeHours: 24});
  assert.ok(saved.status.nextRun * 1000 > Date.now() && saved.status.nextRun * 1000 < Date.now() + 8 * 86400_000);
  assert.ok([0, 6].includes(new Date(saved.status.nextRun * 1000).getDay()));
  assert.equal(saved.status.running, true);
  assert.equal((await r('settings', 'POST', {autostart: false})).status, 200);
  assert.equal((await r('root')).data.features.reboot.status.autostart, false);
});

test('mock: keep-alive reports the package and Android version for the adb commands', async t => {
  const r = await mock(t);
  const s = (await r('root')).data.features['keep-alive'].status;
  assert.equal(s.package, 'dev.homedroid'); assert.equal(s.phantom, true);
});
