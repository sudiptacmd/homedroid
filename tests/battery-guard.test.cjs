'use strict';
// Battery guard page: its pure helpers and language catalogue, the page drawn and driven in node:vm,
// and the mock endpoints it uses. The phone's side is covered by BatteryGuardCoreTest and BatteryGuardPlugTest.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {createMockServer} = require('./dashboard-mock/server.cjs');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8').replace(/\r\n/g, '\n');
const a = html.indexOf('// ---- Battery guard helpers'), b = html.indexOf('// ---- End battery guard helpers');
const pageStart = html.indexOf('// ---- Battery guard ---'), pageEnd = html.indexOf("registerPage('battery', renderBattery, 5000);");
const names = src => [...src.matchAll(/^(?:async )?(?:function|const) (\w+)/gm)].map(m => m[1]).join(',');
const ctx = vm.createContext({});
vm.runInContext(html.slice(a, b) + `\nthis.api = {${names(html.slice(a, b))}};`, ctx);
const H = ctx.api, plain = x => JSON.parse(JSON.stringify(x));
const COPY = H.batteryGuardCopy, EN = COPY.en, LOCALES = ['en', 'pt-BR', 'ar', 'ru', 'de', 'zh-CN'];
const ON = 'http://192.168.1.50/relay/0?turn=on', OFF = 'http://192.168.1.50/relay/0?turn=off';
const SECRET = 'https://ha.example.org/api/webhook/abc-123-secret';
const placeholders = text => [...text.matchAll(/\{(\w+)\}/g)].map(m => m[1]).sort().join(',');

test('markers are present and the page is wired into the dashboard', () => {
  assert.ok(a > 0 && b > a && pageStart > b && pageEnd > pageStart); assert.ok(pageEnd < html.indexOf('// ---- IPCam and settings'));
  assert.match(html, /<a title="Battery guard" href="#battery" data-tab="battery">/);
  assert.match(html, /<section data-view="battery" class="hidden">/);
  for (const id of ['bgTitle', 'bgSub', 'bgHead', 'bgPlug', 'bgHow']) assert.ok(html.includes(`id="${id}"`), id);
  for (const act of ['bgToggle', 'bgTest', 'bgEdit', 'bgRemove']) { assert.ok(html.includes(`data-act="${act}"`) || html.includes(`'${act}'`), act); assert.match(html, new RegExp(`\\b${act}\\(`), act); }
  assert.ok(html.includes('<symbol id="i-battery"'));
});

test('the four catalogues have the same keys and placeholders, and Arabic keeps Western digits', () => {
  assert.deepEqual(Object.keys(COPY), LOCALES);
  const keys = Object.keys(EN);
  assert.ok(keys.length > 60);
  for (const locale of LOCALES.slice(1)) {
    assert.deepEqual(Object.keys(COPY[locale]), keys, locale);
    for (const k of keys) {
      assert.ok(COPY[locale][k].trim().length > 0, `${locale}.${k}`);
      assert.equal(placeholders(COPY[locale][k]), placeholders(EN[k]), `${locale}.${k} placeholders`);
    }
  }
  for (const k of keys) assert.doesNotMatch(COPY.ar[k], /[٠-٩۰-۹]/, `ar.${k}`);
  // Everything the page looks up exists: states, API error codes and request results.
  for (const s of Object.values(H.BG_STATES)) assert.ok(EN[s.label], s.label);
  for (const k of [...Object.values(H.BG_ERRORS), ...Object.values(H.BG_OUTCOMES)]) assert.ok(EN[k], k);
  // Every key is used by the page or the helpers, and the page has no key the catalogue lacks.
  const code = html.slice(a, pageEnd).replace(/const batteryGuardCopy = \{[\s\S]*?\n\};\n/, '');
  for (const k of keys) assert.ok(new RegExp(`\\b(?:c|copy|bgCopy)\\.${k}\\b|'${k}'`).test(code), `unused key ${k}`);
  for (const [, k] of code.matchAll(/\b(?:c|copy|bgCopy)\.(\w+)\b/g)) assert.ok(k in EN, `missing key ${k}`);
  // The module card is translated from the same three languages.
  const mod = html.match(/\n  battery: \{\n([\s\S]*?)\n  \},\n/)[1];
  for (const locale of LOCALES) assert.match(mod, new RegExp(`(?:'${locale}'|${locale}): \\{name: '[^']+', description: '[^']+', note: '[^']+', open: '[^']+', setUp: '[^']+'\\}`), locale);
});

test('every state has a badge and a sentence in every language', () => {
  const base = {low: 30, high: 80, battery: {level: 55, charging: true}};
  for (const locale of LOCALES) for (const state of ['off', 'needs_setup', 'charging', 'holding', 'waiting']) {
    assert.ok(COPY[locale][H.BG_STATES[state].label], state);
    const text = H.bgSummary({...base, state}, COPY[locale]);
    assert.ok(text.length > 10, state); assert.doesNotMatch(text, /[{}]/, `${locale} ${state}`);
  }
  assert.match(H.bgSummary({...base, state: 'charging'}, EN), /at 55%.*off at 80%/);
  assert.match(H.bgSummary({...base, state: 'holding', battery: {level: 42, charging: false}}, EN), /at 42%.*on at 30%/);
  assert.match(H.bgSummary({...base, state: 'waiting', battery: {level: 81, charging: true}}, EN), /switch off/);
  assert.match(H.bgSummary({...base, state: 'waiting', battery: {level: 29, charging: false}}, EN), /switch on/);
  assert.match(H.bgSummary({...base, state: 'off'}, EN), /^Off\..*55% and charging/);
  assert.match(H.bgSummary({...base, state: 'something new'}, EN), /^Off\./);
  assert.match(H.bgSummary({...base, state: 'charging'}, COPY['pt-BR']), /Carregando, em 55%/);
  assert.match(H.bgSummary({...base, state: 'charging'}, COPY.ar), /55%.*80%/);
});

test('the form is checked the way BatteryGuardCore checks it', () => {
  assert.deepEqual(plain(H.bgBody({low: '30', high: '80', method: 'GET', onUrl: ` ${ON} `, offUrl: OFF}, EN)), {low: 30, high: 80, method: 'GET', onUrl: ON, offUrl: OFF});
  // An address left empty is not sent, so the phone keeps the one it has (the page never receives it).
  assert.deepEqual(plain(H.bgBody({low: '30', high: '80', method: 'POST', onUrl: '', offUrl: '  '}, EN)), {low: 30, high: 80, method: 'POST'});
  assert.deepEqual(plain(H.bgBody({low: '30', high: '80', onUrl: '', offUrl: OFF}, EN)), {low: 30, high: 80, method: 'GET', offUrl: OFF});
  assert.equal(H.bgBody({low: '30', high: '80', method: 'DELETE'}, EN).method, 'GET');
  assert.throws(() => H.bgBody({low: '4', high: '80'}, EN), /5% and 90%/); assert.throws(() => H.bgBody({low: '', high: '80'}, EN), /5% and 90%/);
  assert.throws(() => H.bgBody({low: '30.5', high: '80'}, EN), /5% and 90%/); assert.throws(() => H.bgBody({low: '30', high: '101'}, EN), /20% and 100%/);
  assert.throws(() => H.bgBody({low: '75', high: '80'}, EN), /at least 10%/);
  assert.throws(() => H.bgBody({low: '30', high: '80', onUrl: '192.168.1.50/on'}, EN), /“on” address.*turn=on/);
  assert.throws(() => H.bgBody({low: '30', high: '80', onUrl: ON, offUrl: 'ftp://plug/off'}, EN), /“off” address.*turn=off/);
  assert.throws(() => H.bgBody({low: '75', high: '80'}, COPY['pt-BR']), /pelo menos 10%/);
  assert.throws(() => H.bgBody({low: '4', high: '80'}, COPY.ar), /5% و90%/);
  for (const ok of [ON, 'https://ha.example.org:8123/api/webhook/abc', 'HTTP://plug.lan/cm?cmnd=Power%20On', 'http://[fe80::1]/on']) assert.equal(H.bgUrlOk(ok), true, ok);
  for (const bad of ['', 'plug.lan/on', 'ftp://plug.lan', 'javascript:alert(1)', 'http://', 'http:///on', 'http://plug.lan/a b', 'http://' + 'a'.repeat(2000), null]) assert.equal(H.bgUrlOk(bad), false, String(bad));
});

test('errors and request results are shown in the page language', () => {
  for (const locale of LOCALES) {
    const c = COPY[locale];
    for (const code of Object.keys(H.BG_ERRORS)) { const text = H.bgError({code, message: 'English from the phone'}, c); assert.notEqual(text, 'English from the phone', code); assert.doesNotMatch(text, /[{}]/, `${locale} ${code}`); }
    for (const code of Object.keys(H.BG_OUTCOMES)) assert.doesNotMatch(H.bgOutcome({code, status: 302}, c), /[{}]/, `${locale} ${code}`);
  }
  assert.equal(H.bgError({code: 'gap', message: 'x'}, EN), 'Leave at least 10% between the two levels, so the plug isn’t switched every few minutes.');
  assert.match(H.bgError({code: 'off_url', message: 'x'}, EN), /turn=off$/); assert.match(H.bgError({code: 'on_url', message: 'x'}, EN), /turn=on$/);
  assert.equal(H.bgError({code: 'redirect', message: 'x', data: {last: {status: 302}}}, EN), 'The plug answered with a redirect (HTTP 302), which is not followed. Enter the final address.');
  assert.equal(H.bgError({code: 'unreachable', message: 'x', data: {}}, COPY['pt-BR']), 'Não foi possível alcançar a tomada.');
  assert.equal(H.bgError({message: 'Log in first'}, COPY.ar), 'Log in first', 'an error without a known code keeps its own text');
  assert.equal(H.bgOutcome({code: 'answered', status: 200}, EN), 'The plug answered HTTP 200.');
  assert.equal(H.bgOutcome({code: 'something new', status: 0}, EN), EN.outUnreachable);
});

/** The page section in node:vm with a small stand-in DOM, talking to [calls] instead of the phone. */
function page(language, {state, fail} = {}) {
  const el = () => ({innerHTML: '', textContent: '', title: '', lang: '', dir: ''});
  const nodes = {'section[data-view="battery"]': el(), 'a[data-tab="battery"]': el(), '.nav-label': el(), '#bgTitle': el(), '#bgSub': el(), '#bgHead': el(), '#bgPlug': el(), '#bgHow': el()};
  const calls = [], toasts = [], asks = [], dialogs = [];
  const status = {enabled: true, state: 'charging', battery: {level: 55, charging: true, tempC: 31}, low: 30, high: 80, method: 'GET',
    onUrl: 'http://192.168.1.50/…', offUrl: 'http://192.168.1.50/…', last: null, ...state};
  const box = vm.createContext({
    navigator: {language}, Intl, Date, FormData: class { constructor(form) { this.form = form; } *[Symbol.iterator]() { yield* Object.entries(this.form.values); } },
    $: sel => nodes[sel] || assert.fail(`no element ${sel}`),
    esc: s => String(s ?? '').replace(/[&<>"']/g, ch => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[ch])),
    icon: n => `<svg data-icon="${n}"></svg>`, setHTML: (node, h) => { node.innerHTML = h; },
    notice: (kind, text, extra = "") => `<div class="notice ${kind}">${text}${extra}</div>`,
    switchBtn: (act, on, label) => `<button role="switch" aria-checked="${!!on}" aria-label="${label}" data-act="${act}"></button>`,
    mailBullets: items => `<ul>${items.map(i => `<li>${i}</li>`).join('')}</ul>`,
    isOn: btn => btn.on, setSwitch: (btn, on) => { btn.on = on; }, toast: (m, bad = false) => toasts.push([m, bad]), refresh: () => calls.push(['refresh']),
    ask: async o => { asks.push(o); return o.answer ?? box.answer; }, formDialog: o => { dialogs.push(o); },
    registerPage() {}, ACT: {}, INP: {},
    api: async (path, o = {}) => {
      calls.push([path, o.method || 'GET', o.body]);
      if (fail && o.method === 'POST') throw Object.assign(new Error('English from the phone'), fail);
      return {...status, ...(o.body && path === 'battery-guard' ? o.body : {})};
    },
  });
  box.answer = true;
  vm.runInContext(`${html.slice(a, b)}\nconst moduleConnectionLocale = () => /^pt(?:-|$)/i.test(navigator.language) ? 'pt-BR' : /^ar(?:-|$)/i.test(navigator.language) ? 'ar' : /^ru(?:-|$)/i.test(navigator.language) ? 'ru' : /^de(?:-|$)/i.test(navigator.language) ? 'de' : /^zh-(?:hant|tw|hk|mo)/i.test(navigator.language) ? 'en' : /^zh(?:-|$)/i.test(navigator.language) ? 'zh-CN' : 'en';\n${html.slice(pageStart, pageEnd)}\nthis.P = {renderBattery, drawBattery, bg};`, box);
  return {box, nodes, calls, toasts, asks, dialogs, P: box.P, ACT: box.ACT};
}

test('the page is drawn in the browser language, right to left in Arabic', async () => {
  for (const [language, locale] of [['en-US', 'en'], ['pt-PT', 'pt-BR'], ['ar-SA', 'ar'], ['ru-RU', 'ru'], ['de-DE', 'de'], ['fr-FR', 'en']]) {
    const p = page(language, {state: {last: {action: 'off', time: 1_800_000_000, ok: false, code: 'redirect', status: 302}}}), c = COPY[locale];
    assert.equal(p.nodes['section[data-view="battery"]'].lang, locale); assert.equal(p.nodes['section[data-view="battery"]'].dir, locale === 'ar' ? 'rtl' : 'ltr');
    assert.equal(p.nodes['.nav-label'].textContent, c.nav); assert.equal(p.nodes['#bgTitle'].textContent, c.title); assert.equal(p.nodes['#bgSub'].textContent, c.sub);
    await p.P.renderBattery();
    const all = p.nodes['#bgHead'].innerHTML + p.nodes['#bgPlug'].innerHTML + p.nodes['#bgHow'].innerHTML;
    for (const k of ['stCharging', 'plugTitle', 'addrOn', 'addrOff', 'addrHidden', 'change', 'remove', 'howTitle', 'how5']) assert.ok(all.includes(p.box.esc(c[k])), `${locale} ${k}`);
    assert.ok(all.includes(p.box.esc(H.bgOutcome({code: 'redirect', status: 302}, c))), `${locale} last result`);
    assert.doesNotMatch(all, /[{}]|undefined/, locale); assert.doesNotMatch(all, /[٠-٩]/, `${locale} digits`);
    assert.match(all, /<bdi class="mono" dir="ltr"( translate="no")?>http:\/\/192\.168\.1\.50\/…<\/bdi>/);
    if (locale !== 'en') for (const english of ['Keep the battery', 'The smart plug', 'How it works', 'Last request', 'Not set', 'Change']) assert.ok(!all.includes(english), `${locale} still shows "${english}"`);
  }
});

test('a plug that is not set up offers Set up and no tests', async () => {
  const p = page('en', {state: {state: 'needs_setup', onUrl: '', offUrl: ''}});
  await p.P.renderBattery();
  const plug = p.nodes['#bgPlug'].innerHTML;
  assert.ok(plug.includes('Set up')); assert.equal((plug.match(/Not set/g) || []).length, 2); assert.equal((plug.match(/data-act="bgTest"[^>]*disabled/g) || []).length, 2);
  assert.ok(!plug.includes('bgRemove')); assert.ok(!plug.includes(EN.addrHidden));
});

test('the page never shows or sends back a saved address', async () => {
  const p = page('en');
  await p.P.renderBattery(); p.ACT.bgEdit();
  const dlg = p.dialogs[0];
  assert.equal(dlg.title, EN.dlgTitle); assert.equal(dlg.confirm, EN.save); assert.equal(dlg.cancel, EN.cancel); assert.equal(dlg.locale, 'en');
  assert.equal((dlg.body.match(/name="(?:onUrl|offUrl)" value=""/g) || []).length, 2, 'address fields start empty');
  assert.equal((dlg.body.match(/Leave empty to keep the saved address/g) || []).length, 2);
  await dlg.submit({values: {onUrl: '', offUrl: '', method: 'POST', low: '35', high: '75'}});
  assert.deepEqual(plain(p.calls.at(-2)), ['battery-guard', 'POST', {low: 35, high: 75, method: 'POST'}]);
  assert.deepEqual(p.toasts.at(-1), [EN.toastSaved, false]);
  await dlg.submit({values: {onUrl: SECRET, offUrl: '', method: 'POST', low: '35', high: '75'}});
  assert.deepEqual(plain(p.calls.at(-2)[2]), {low: 35, high: 75, method: 'POST', onUrl: SECRET});
  await assert.rejects(dlg.submit({values: {onUrl: 'plug/on', offUrl: '', low: '35', high: '75'}}), /“on” address/);
});

test('actions: the switch, the tests and removing the addresses', async () => {
  const p = page('pt-BR'), c = COPY['pt-BR'];
  await p.P.renderBattery();
  const sw = {on: true}; p.ACT.bgToggle(sw); await new Promise(r => setImmediate(r));
  assert.equal(sw.on, false); assert.deepEqual(plain(p.calls.find(x => x[1] === 'POST')), ['battery-guard', 'POST', {enabled: false}]); assert.deepEqual(p.toasts.at(-1), [c.toastOff, false]);

  await p.ACT.bgTest({dataset: {v: 'on'}});
  assert.equal(p.asks.length, 0, '"on" is not confirmed'); assert.deepEqual(plain(p.calls.at(-2)), ['battery-guard/test', 'POST', {action: 'on'}]); assert.deepEqual(p.toasts.at(-1), [c.toastTestOn, false]);
  p.box.answer = null; const before = p.calls.length;
  await p.ACT.bgTest({dataset: {v: 'off'}});
  assert.equal(p.calls.length, before, 'a declined "off" sends nothing');
  assert.deepEqual([p.asks[0].title, p.asks[0].confirm, p.asks[0].cancel, p.asks[0].locale], [c.askOffTitle, c.askOffConfirm, c.cancel, 'pt-BR']);
  p.box.answer = true; await p.ACT.bgTest({dataset: {v: 'off'}});
  assert.deepEqual(plain(p.calls.at(-2)), ['battery-guard/test', 'POST', {action: 'off'}]); assert.deepEqual(p.toasts.at(-1), [c.toastTestOff, false]);

  await p.ACT.bgRemove(); await new Promise(r => setImmediate(r));
  assert.equal(p.asks.at(-1).danger, true); assert.deepEqual(plain(p.calls.findLast(x => x[1] === 'POST')), ['battery-guard', 'POST', {enabled: false, onUrl: '', offUrl: ''}]);
  assert.deepEqual(p.toasts.at(-1), [c.toastRemoved, false]);
});

test('a failure from the phone is shown in the page language', async () => {
  const p = page('ar', {fail: {status: 502, code: 'timeout', data: {last: {status: 0}}}});
  await p.P.renderBattery(); await p.ACT.bgTest({dataset: {v: 'on'}});
  assert.deepEqual(p.toasts.at(-1), [COPY.ar.outTimeout, true]);
  const q = page('pt-BR', {fail: {status: 400, code: 'gap'}});
  await q.P.renderBattery(); q.ACT.bgEdit();
  await assert.rejects(q.dialogs[0].submit({values: {onUrl: '', offUrl: '', low: '30', high: '80'}}), /pelo menos 10%/);
});

async function mock(t) {
  const server = createMockServer({log() {}, delayMs: 5, jobStepMs: 1});
  await new Promise(r => server.listen(0, '127.0.0.1', r)); t.after(() => { server.closeAllConnections(); server.close(); });
  const base = `http://127.0.0.1:${server.address().port}`;
  return async (route, method = 'GET', body) => {
    const res = await fetch(base + '/api/' + route, {method, headers: {Authorization: 'Bearer demo', ...(body === undefined ? {} : {'Content-Type': 'application/json'})}, body: body === undefined ? undefined : JSON.stringify(body)});
    return {status: res.status, text: await res.clone().text(), data: await res.json().catch(() => null)};
  };
}

test('mock battery guard: status, settings and their checks', async t => {
  const r = await mock(t), s = (await r('battery-guard')).data;
  assert.equal(s.enabled, true); assert.ok(H.BG_STATES[s.state], s.state); assert.equal(typeof s.battery.level, 'number'); assert.equal(typeof s.battery.charging, 'boolean');
  assert.deepEqual([s.low, s.high, s.method, s.onUrl, s.offUrl], [30, 85, 'GET', 'http://192.168.1.50/…', 'http://192.168.1.50/…']); assert.equal(s.last, null);
  assert.ok(H.bgSummary(s, EN).length > 10);
  const set = (await r('battery-guard', 'POST', {low: 40, high: 75, method: 'post', onUrl: null})).data;
  assert.deepEqual([set.low, set.high, set.method, set.onUrl], [40, 75, 'POST', s.onUrl]);
  for (const [body, code, re] of [[{low: 4}, 'low_range', /5% and 90%/], [{high: 101}, 'high_range', /20% and 100%/], [{low: 70}, 'gap', /at least 10%/], [{method: 'DELETE'}, 'method', /GET or POST/],
    [{onUrl: 'plug/on'}, 'on_url', /"on" address/], [{offUrl: 'ftp://x/off'}, 'off_url', /"off" address/]]) {
    const bad = await r('battery-guard', 'POST', body); assert.equal(bad.status, 400, JSON.stringify(body)); assert.match(bad.data.error, re); assert.equal(bad.data.code, code);
    assert.ok(H.BG_ERRORS[bad.data.code], `the page translates ${code}`);
  }
  assert.equal((await r('battery-guard')).data.low, 40, 'a rejected form changes nothing');
  const cleared = (await r('battery-guard', 'POST', {offUrl: ''})).data; assert.equal(cleared.state, 'needs_setup'); assert.equal(cleared.offUrl, '');
  const unset = await r('battery-guard/test', 'POST', {action: 'off'}); assert.equal(unset.status, 409); assert.equal(unset.data.code, 'no_off_url');
  assert.equal((await r('battery-guard/nope')).status, 404);
});

test('mock battery guard: a saved address never comes back, in a status or in an error', async t => {
  const r = await mock(t);
  const saved = await r('battery-guard', 'POST', {onUrl: SECRET, offUrl: 'http://admin:hunter2@plug.invalid/cm?password=hunter2&cmnd=Power%20Off'});
  assert.deepEqual([saved.data.onUrl, saved.data.offUrl], ['https://ha.example.org/…', 'http://plug.invalid/…']);
  const lost = await r('battery-guard/test', 'POST', {action: 'off'});
  assert.equal(lost.status, 502); assert.equal(lost.data.code, 'unreachable');
  for (const res of [saved, lost, await r('battery-guard'), await r('modules'), await r('overview'), await r('status')])
    for (const part of ['abc-123-secret', 'hunter2', 'api/webhook', 'Power%20Off']) assert.ok(!res.text.includes(part), `${part} leaked`);
});

test('mock battery guard: the switch, the module card and the test buttons', async t => {
  const r = await mock(t);
  const mod = async () => (await r('modules')).data.core.find(m => m.id === 'battery');
  assert.deepEqual([(await mod()).enabled, (await mod()).state, (await mod()).kind], [true, 'ready', 'core']);
  assert.equal((await r('battery-guard', 'POST', {enabled: false})).data.state, 'off'); assert.equal((await mod()).enabled, false);
  assert.equal((await r('modules/battery/enable', 'POST', {})).status, 200); assert.equal((await r('battery-guard')).data.enabled, true);
  assert.equal((await r('modules/battery/restart', 'POST', {})).status, 400);

  const wrong = await r('battery-guard/test', 'POST', {action: 'toggle'}); assert.equal(wrong.status, 400); assert.equal(wrong.data.code, 'action');
  const off = await r('battery-guard/test', 'POST', {action: 'off'});
  assert.equal(off.status, 200); assert.deepEqual(plain(off.data.last), {action: 'off', time: off.data.last.time, ok: true, code: 'answered', status: 200}); assert.equal(off.data.battery.charging, false);
  const on = await r('battery-guard/test', 'POST', {action: 'on'}); assert.deepEqual([on.data.last.action, on.data.battery.charging], ['on', true]);
  for (const [url, code, status] of [['http://plug.invalid/on', 'unreachable', 0], ['http://192.168.1.50/redirect', 'redirect', 302], ['http://192.168.1.50/denied', 'refused', 401]]) {
    await r('battery-guard', 'POST', {onUrl: url});
    const lost = await r('battery-guard/test', 'POST', {action: 'on'});
    assert.equal(lost.status, 502); assert.equal(lost.data.code, code); assert.ok(H.BG_OUTCOMES[code]);
    assert.deepEqual([lost.data.last.ok, lost.data.last.code, lost.data.last.status], [false, code, status]);
    assert.equal(lost.data.battery.charging, true, 'a request that failed switched nothing');
  }
});

// ---- root control ----

test('root control: every state has a sentence in every language, and the direction follows the level', () => {
  const base = {control: 'root', low: 30, high: 80, battery: {level: 55, charging: true}};
  for (const locale of LOCALES) for (const state of ['off', 'needs_root', 'no_control_file', 'charging', 'holding', 'waiting']) {
    assert.ok(COPY[locale][H.BG_STATES[state].label], state);
    const text = H.bgSummary({...base, state}, COPY[locale]);
    assert.ok(text.length > 10, state); assert.doesNotMatch(text, /[{}]/, `${locale} ${state}`);
  }
  assert.match(H.bgSummary({...base, state: 'charging'}, EN), /at 55%\. Charging is stopped at 80%/);
  assert.match(H.bgSummary({...base, state: 'holding'}, EN), /paused, at 55%\. It resumes at 30%/);
  assert.match(H.bgSummary({...base, state: 'waiting', battery: {level: 81, charging: true}}, EN), /stopping charging/);
  assert.match(H.bgSummary({...base, state: 'waiting', battery: {level: 29, charging: true}}, EN), /resuming charging/);
  assert.match(H.bgSummary({...base, state: 'needs_root'}, EN), /needs root access/);
  assert.match(H.bgSummary({...base, state: 'no_control_file'}, EN), /smart plug instead/);
  // The plug's wording is untouched.
  assert.match(H.bgSummary({...base, control: 'plug', state: 'charging'}, EN), /plug is switched off at 80%/);
});

test('root control: the form drops the plug addresses and sends the control', () => {
  assert.deepEqual(plain(H.bgBody({control: 'root', low: '30', high: '80', method: 'GET', onUrl: ON, offUrl: 'not a url'}, EN)), {low: 30, high: 80, method: 'GET', control: 'root'});
  assert.deepEqual(plain(H.bgBody({control: 'plug', low: '30', high: '80', method: 'GET', onUrl: ON}, EN)), {low: 30, high: 80, method: 'GET', control: 'plug', onUrl: ON});
  assert.equal(H.bgBody({control: 'bogus', low: '30', high: '80'}, EN).control, 'plug');
  assert.throws(() => H.bgBody({control: 'root', low: '75', high: '80'}, EN), /at least 10%/);
});

test('root control: the page shows the control file, a notice linking to Root, and no plug tests', async () => {
  for (const locale of LOCALES) {
    const language = {en: 'en-US', 'pt-BR': 'pt-BR', ar: 'ar', ru: 'ru', de: 'de-DE', 'zh-CN': 'zh-CN'}[locale], c = COPY[locale];
    const p = page(language, {state: {control: 'root', state: 'needs_root', rootReady: false, controlFile: null, onUrl: '', offUrl: '', last: {action: 'off', time: 1_800_000_000, ok: false, code: 'write_failed', status: 0}}});
    await p.P.renderBattery();
    const head = p.nodes['#bgHead'].innerHTML, card = p.nodes['#bgPlug'].innerHTML;
    assert.ok(head.includes(p.box.esc(c.stNeedsRoot)), `${locale} badge`); assert.ok(head.includes(p.box.esc(c.sumNeedsRoot)), `${locale} sentence`);
    assert.match(head, /<a href="#root">/); assert.ok(head.includes(p.box.esc(c.rootNoticeLink)), `${locale} link`);
    assert.ok(head.includes(p.box.esc(c.lastStop.split('{')[0])), `${locale} last write`); assert.ok(head.includes(p.box.esc(c.outWriteFailed)), `${locale} write result`);
    assert.ok(card.includes(p.box.esc(c.rootTitle)), `${locale} card`); assert.ok(card.includes(p.box.esc(c.ctlFileUnknown)), `${locale} unknown file`);
    assert.ok(!card.includes('bgTest') && !card.includes('bgRemove'), 'no plug buttons'); assert.doesNotMatch(head + card, /[{}]|undefined/, locale);
    assert.ok(p.nodes['#bgHow'].innerHTML.includes(p.box.esc(c.how6)), `${locale} how6`);
  }
  const ready = page('en', {state: {control: 'root', state: 'charging', rootReady: true, controlFile: '/sys/class/power_supply/battery/batt_slate_mode', onUrl: '', offUrl: ''}});
  await ready.P.renderBattery();
  assert.doesNotMatch(ready.nodes['#bgHead'].innerHTML, /href="#root"/);
  assert.match(ready.nodes['#bgPlug'].innerHTML, /<bdi class="mono" dir="ltr" translate="no">\/sys\/class\/power_supply\/battery\/batt_slate_mode<\/bdi>/);
  assert.ok(ready.nodes['#bgHead'].innerHTML.includes('Charging is stopped at 80%'));
  const none = page('en', {state: {control: 'root', state: 'no_control_file', rootReady: true, controlFile: ''}});
  await none.P.renderBattery(); assert.ok(none.nodes['#bgPlug'].innerHTML.includes(EN.ctlFileNone));
});

test('root control: the dialog offers the control and hides the plug fields for root', async () => {
  const p = page('pt-BR', {state: {control: 'plug'}}), c = COPY['pt-BR'];
  await p.P.renderBattery(); p.ACT.bgEdit();
  const body = p.dialogs[0].body;
  assert.match(body, /<select name="control" data-input="bgControl">/);
  assert.ok(body.includes(p.box.esc(c.ctlPlug)) && body.includes(p.box.esc(c.ctlRoot)) && body.includes(p.box.esc(c.fControl)));
  assert.match(body, /<option value="plug" selected>/); assert.doesNotMatch(body, /id="bgAddr"[^>]*display:none/);
  await p.dialogs[0].submit({values: {control: 'root', onUrl: ON, offUrl: '', method: 'GET', low: '30', high: '80'}});
  assert.deepEqual(plain(p.calls.at(-2)), ['battery-guard', 'POST', {low: 30, high: 80, method: 'GET', control: 'root'}]);
  const r = page('en', {state: {control: 'root'}}); await r.P.renderBattery(); r.ACT.bgEdit();
  assert.match(r.dialogs[0].body, /<option value="root" selected>/); assert.match(r.dialogs[0].body, /id="bgAddr" class="stack" style="display:none"/);
  // Changing the select shows or hides the plug fields.
  const hidden = {style: {display: ''}};
  const q = page('en'); q.box.$ = sel => sel === '#bgAddr' ? hidden : assert.fail(sel);
  vm.runInContext("INP.bgControl({value: 'root'})", q.box); assert.equal(hidden.style.display, 'none');
  vm.runInContext("INP.bgControl({value: 'plug'})", q.box); assert.equal(hidden.style.display, '');
});

test('mock battery guard: root control needs root features, then reports the control file', async t => {
  const r = await mock(t);
  const s0 = (await r('battery-guard')).data;
  assert.deepEqual([s0.control, s0.rootReady, s0.controlFile], ['plug', false, null]);
  const bad = await r('battery-guard', 'POST', {control: 'magic'}); assert.equal(bad.status, 400); assert.equal(bad.data.code, 'control');
  const noRoot = await r('battery-guard', 'POST', {control: 'root'}); assert.equal(noRoot.status, 400); assert.equal(noRoot.data.code, 'no_root');
  for (const code of ['control', 'no_root']) assert.ok(H.BG_ERRORS[code], code);
  assert.equal((await r('battery-guard')).data.control, 'plug', 'a rejected form changes nothing');
  assert.equal((await r('root', 'POST', {enabled: true})).status, 200);
  const set = (await r('battery-guard', 'POST', {control: 'root'})).data;
  assert.deepEqual([set.control, set.rootReady, set.controlFile], ['root', true, '/sys/class/power_supply/battery/batt_slate_mode']);
  assert.ok(H.BG_STATES[set.state], set.state); assert.ok(H.bgSummary(set, EN).length > 10);
  const test = await r('battery-guard/test', 'POST', {action: 'off'}); assert.equal(test.status, 409); assert.equal(test.data.code, 'control');
  // Root going away only changes the status; the setting stays and can be edited.
  await r('root', 'POST', {enabled: false});
  const lost = (await r('battery-guard')).data; assert.deepEqual([lost.control, lost.rootReady, lost.state], ['root', false, 'needs_root']);
  assert.equal((await r('battery-guard', 'POST', {low: 35})).status, 200);
  assert.equal((await r('battery-guard', 'POST', {control: 'plug'})).data.control, 'plug');
});
