'use strict';
// Scheduled quiet hours (issue #390): mock API parity, validation, viewer read-only access,
// dashboard UI rendering/i18n across all 5 dashboard locales, and Android manifest/receiver guards.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {createMockServer} = require('./dashboard-mock/server.cjs');
const F = require('./dashboard-mock/fixtures.cjs');
const V = require('./dashboard-mock/viewer.cjs');

const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];
const section = (from, to) => {
  const start = script.indexOf(from);
  assert.notEqual(start, -1, `missing marker: ${from}`);
  const end = script.indexOf(to, start);
  assert.notEqual(end, -1, `missing marker: ${to}`);
  return script.slice(start, end);
};

async function fixture(t) {
  const server = createMockServer({log() {}, delayMs: 5, jobStepMs: 1, stopMs: 10});
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  t.after(() => { server.closeAllConnections(); server.close(); });
  const call = async (route, {method = 'GET', body, cookie, bearer = 'demo'} = {}) => {
    const headers = {};
    if (cookie) headers.Cookie = cookie;
    else if (bearer) headers.Authorization = `Bearer ${bearer}`;
    if (body !== undefined) {
      headers['Content-Type'] = 'application/json';
      headers['X-Homedroid-Request'] = '1';
    }
    const res = await fetch(`${base}/api/${route}`, {method, headers, body: body === undefined ? undefined : JSON.stringify(body)});
    return {status: res.status, data: await res.json().catch(() => null), headers: res.headers};
  };
  return {server, call};
}

test('GET /api/schedule returns defaults and status fields', async t => {
  const f = await fixture(t);
  const {status, data} = await f.call('schedule');
  assert.equal(status, 200);
  assert.equal(data.enabled, false);
  assert.equal(data.mode, 'server');
  assert.deepEqual(data.modules, []);
  assert.equal(data.stopTime, '23:00');
  assert.equal(data.startTime, '07:00');
  assert.deepEqual(data.days, [1, 2, 3, 4, 5, 6, 7]);
  assert.equal(data.quiet, false);
  assert.equal(data.pausedBySchedule, false);
  assert.deepEqual(data.pausedModules, []);
  assert.equal(data.nextTransition, null);
  assert.equal(data.exactAlarmAllowed, true);
  assert.equal(data.batteryOptimizationIgnored, true);
  assert.ok(Array.isArray(data.availableModules) && data.availableModules.length > 0);
});

test('POST /api/schedule validates input strictly and saves valid schedules', async t => {
  const f = await fixture(t);
  for (const bad of [
    {stopTime: '07:00', startTime: '07:00'},
    {enabled: 'yes'},
    {mode: 'invalid'},
    {stopTime: '25:00'},
    {startTime: '7:00'},
    {days: []},
    {days: [0]},
    {days: [8]},
    {days: [1.5]},
    {mode: 'modules', modules: []},
    {mode: 'modules', modules: ['does-not-exist']},
    {modules: [123]},
  ]) {
    const res = await f.call('schedule', {method: 'POST', body: bad});
    assert.equal(res.status, 400, `expected 400 for ${JSON.stringify(bad)}`);
  }

  const ok = await f.call('schedule', {
    method: 'POST',
    body: {enabled: true, mode: 'modules', modules: ['jellyfin', 'adguard', 'jellyfin'], stopTime: '22:30', startTime: '06:45', days: [5, 1, 5]},
  });
  assert.equal(ok.status, 200);
  assert.equal(ok.data.enabled, true);
  assert.equal(ok.data.mode, 'modules');
  assert.deepEqual(ok.data.modules, ['jellyfin', 'adguard']);
  assert.deepEqual(ok.data.days, [1, 5]);
  assert.ok(ok.data.nextTransition && ['stop', 'start'].includes(ok.data.nextTransition.action));
  assert.equal(typeof ok.data.nextTransition.at, 'number');
});

test('active module quiet window pauses only enabled selected modules and manual toggle lifts the hold', () => {
  const p = F.createPhone({id: 'self', name: 'Test', model: 'Pixel', ips: ['192.168.1.5'], variant: 'self'});
  const jf = p.apps.find(a => a.def.id === 'jellyfin');
  const ad = p.apps.find(a => a.def.id === 'adguard');
  ad.enabled = false; // user-disabled must stay off and never join pausedModules
  const mondayNight = new Date(2026, 0, 5, 23, 30, 0, 0).getTime(); // local Mon 23:30
  const saved = F.saveSchedule(p, {
    enabled: true, mode: 'modules', modules: ['jellyfin', 'adguard'],
    stopTime: '23:00', startTime: '07:00', days: [1],
  }, mondayNight);
  assert.equal(saved.error, undefined);
  assert.equal(saved.data.quiet, true);
  assert.deepEqual(saved.data.pausedModules, ['jellyfin']);
  assert.equal(saved.data.nextTransition.action, 'start');
  const mods = F.modules(p);
  assert.equal(mods.apps.find(a => a.id === 'jellyfin').pausedBySchedule, true);
  assert.equal(mods.apps.find(a => a.id === 'jellyfin').enabled, true, 'user enabled flag must remain untouched');
  assert.equal(mods.apps.find(a => a.id === 'adguard').pausedBySchedule, undefined);
  assert.equal(mods.apps.find(a => a.id === 'adguard').enabled, false);

  // Tuesday morning 06:59 is still Monday's overnight window; 07:00 ends it.
  assert.equal(F.scheduleJson(p, new Date(2026, 0, 6, 6, 59, 0, 0).getTime()).quiet, true);
  assert.equal(F.scheduleJson(p, new Date(2026, 0, 6, 7, 0, 0, 0).getTime()).quiet, false);
  // Disabling the schedule lifts pausedModules cleanly without touching ad.enabled.
  F.saveSchedule(p, {enabled: false}, mondayNight);
  assert.deepEqual(p.schedule.pausedModules, []);
  assert.equal(jf.enabled, true);
  assert.equal(ad.enabled, false);
});

test('viewers can read GET /api/schedule but cannot modify it', async t => {
  const f = await fixture(t);
  const login = await f.call('login', {method: 'POST', bearer: null, body: {password: 'viewer-demo-1'}});
  assert.equal(login.status, 200);
  const cookie = login.headers.get('set-cookie').split(';')[0];
  assert.equal((await f.call('schedule', {cookie, bearer: null})).status, 200);
  assert.equal((await f.call('schedule', {method: 'POST', cookie, bearer: null, body: {enabled: true}})).status, 403);
  assert.equal(V.allowed('GET', '/api/schedule', new URLSearchParams()), true);
  assert.equal(V.allowed('POST', '/api/schedule', new URLSearchParams()), false);
});

function loadScheduleUi(locale = 'en', apiImpl = async () => ({})) {
  const toasts = [];
  const ctx = vm.createContext({
    esc: s => String(s ?? '').replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;').replaceAll('"', '&quot;'),
    icon: n => `<svg data-icon="${n}"></svg>`,
    moduleConnectionLocale: () => locale,
    toast: (m, bad) => toasts.push([m, !!bad]),
    api: apiImpl,
    setHTML: (el, h) => { el.innerHTML = h; },
    $: () => null,
    $$: () => [],
    CHG: {},
    ACT: {},
    Intl,
    Date,
  });
  vm.runInContext(section('// ---- Server schedule', '// ---- End server schedule'), ctx);
  return {ctx, toasts};
}

test('scheduleCopy covers all 5 dashboard locales with identical keys and RTL support', () => {
  const {ctx} = loadScheduleUi('ar');
  const copy = vm.runInContext('scheduleCopy', ctx);
  assert.deepEqual(Object.keys(copy).sort(), ['ar', 'de', 'en', 'pt-BR', 'ru']);
  const keys = Object.keys(copy.en).sort();
  for (const [lang, table] of Object.entries(copy)) {
    assert.deepEqual(Object.keys(table).sort(), keys, lang);
    for (const [k, v] of Object.entries(table)) assert.ok(v.trim(), `${lang}.${k}`);
  }
  const markup = vm.runInContext(`scheduleMarkup(${JSON.stringify({
    enabled: true, mode: 'modules', modules: ['jellyfin'], stopTime: '23:00', startTime: '07:00',
    days: [1, 2], quiet: true, pausedModules: ['jellyfin'], exactAlarmAllowed: false, batteryOptimizationIgnored: false,
    nextTransition: {action: 'start', at: 1767250800}, timezone: 'UTC',
    availableModules: [{id: 'jellyfin', name: '<Jellyfin>', installed: true, enabled: true}],
  })})`, ctx);
  assert.match(markup, /dir="rtl"/);
  assert.match(markup, /lang="ar"/);
  assert.match(markup, /translate="no">&lt;Jellyfin&gt;<\/span>/);
  assert.match(markup, /translate="no">UTC<\/span>/);
  assert.match(markup, /data-act="schSave"/);
});

test('scheduleMarkup switches module list visibility, warns on missing permissions, and validates form', () => {
  const {ctx} = loadScheduleUi('en');
  const serverMode = vm.runInContext(`scheduleMarkup(${JSON.stringify({
    enabled: false, mode: 'server', modules: [], stopTime: '23:00', startTime: '07:00',
    days: [1, 2, 3, 4, 5, 6, 7], quiet: false, pausedModules: [], exactAlarmAllowed: false, batteryOptimizationIgnored: false,
    nextTransition: null, timezone: 'UTC', availableModules: [{id: 'jellyfin', name: 'Jellyfin', installed: true, enabled: true}],
  })})`, ctx);
  assert.match(serverMode, /class="field hidden" data-sch-modules/);
  assert.doesNotMatch(serverMode, /Exact alarm permission is off/, 'warnings only show once enabled');

  const fakeBox = (enabled, mode, stopTime, startTime, days, mods) => ({
    querySelector: sel => sel === 'input[name=enabled]' ? {checked: enabled}
      : sel === 'select[name=mode]' ? {value: mode}
      : sel === 'input[name=stopTime]' ? {value: stopTime}
      : sel === 'input[name=startTime]' ? {value: startTime} : null,
    querySelectorAll: sel => sel === 'input[name=schDay]:checked' ? days.map(v => ({value: String(v)}))
      : sel === 'input[name=schMod]:checked' ? mods.map(v => ({value: v})) : [],
  });
  ctx.__box = fakeBox(true, 'server', '07:00', '07:00', [1], []);
  assert.match(vm.runInContext('readScheduleForm(__box).error', ctx), /different/);
  ctx.__box = fakeBox(true, 'server', '23:00', '07:00', [], []);
  assert.match(vm.runInContext('readScheduleForm(__box).error', ctx), /one day/);
  ctx.__box = fakeBox(true, 'modules', '23:00', '07:00', [1], []);
  assert.match(vm.runInContext('readScheduleForm(__box).error', ctx), /one module/);
  ctx.__box = fakeBox(true, 'modules', '23:00', '07:00', [1, 5], ['jellyfin']);
  assert.deepEqual(JSON.parse(JSON.stringify(vm.runInContext('readScheduleForm(__box).body', ctx))), {
    enabled: true, mode: 'modules', stopTime: '23:00', startTime: '07:00', days: [1, 5], modules: ['jellyfin'],
  });
});

test('modCard displays Paused by schedule notice when pausedBySchedule is true', () => {
  const start = script.indexOf('// ---- Start order: card chip ----');
  const end = script.indexOf('// Typical memory and CPU use');
  const modSlice = script.slice(start, end);
  const ctx = vm.createContext({
    esc: s => String(s ?? ''), icon: n => `<svg data-i="${n}"></svg>`, badge: s => `<span>${s}</span>`,
    moduleAvatar: () => '', modResources: () => '', setupNoticeHtml: () => '', tailscaleInfo: () => '',
    videoGuideLink: () => '', localizeModuleNotice: () => null, modUpdateBtn: () => '',
    appUrl: p => `http://x:${p}`, moduleConnectionLocale: () => 'en',
    moduleConnectionCopy: {en: {}}, minecraftServerCopy: {en: {}}, localizedModules: {},
    APP_LOGIN_COPY: {en: {}}, GUIDES: {}, modules: {job: {running: false}, apps: []},
  });
  vm.runInContext(`${modSlice}\nthis.modCard = modCard;`, ctx);
  const paused = ctx.modCard({id: 'jellyfin', name: 'Jellyfin', description: '', kind: 'app', installed: true, enabled: true, pausedBySchedule: true, state: 'stopped'});
  assert.match(paused, /Paused by schedule/);
  const normal = ctx.modCard({id: 'jellyfin', name: 'Jellyfin', description: '', kind: 'app', installed: true, enabled: true, state: 'running'});
  assert.doesNotMatch(normal, /Paused by schedule/);
});

test('AndroidManifest declares SCHEDULE_EXACT_ALARM, non-exported ScheduleReceiver, and BootReceiver time actions', () => {
  const manifest = fs.readFileSync('app/src/main/AndroidManifest.xml', 'utf8');
  assert.match(manifest, /android\.permission\.SCHEDULE_EXACT_ALARM/);
  assert.match(manifest, /<receiver android:name="\.ScheduleReceiver" android:exported="false"\s*\/>/);
  assert.match(manifest, /android\.intent\.action\.TIME_SET/);
  assert.match(manifest, /android\.intent\.action\.TIMEZONE_CHANGED/);
  const perms = fs.readFileSync('docs/permissions.md', 'utf8');
  assert.match(perms, /SCHEDULE_EXACT_ALARM/);
});
