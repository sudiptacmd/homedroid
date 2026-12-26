'use strict';
// IR blaster: the page's pure helpers and language catalogue, the page drawn and driven in node:vm, the module card,
// and the mock endpoints it uses. The phone's side is covered by IrCoreTest; the emitter itself needs a phone with one.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {createMockServer} = require('./dashboard-mock/server.cjs');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8').replace(/\r\n/g, '\n');
const a = html.indexOf('// ---- IR blaster helpers'), b = html.indexOf('// ---- End IR blaster helpers');
const pageStart = html.indexOf('// ---- IR blaster ---'), pageEnd = html.indexOf("registerPage('ir', renderIr, 0);");
const names = src => [...src.matchAll(/^(?:async )?(?:function|const) (\w+)/gm)].map(m => m[1]).join(',');
const ctx = vm.createContext({});
vm.runInContext(html.slice(a, b) + `\nthis.api = {${names(html.slice(a, b))}};`, ctx);
const H = ctx.api, plain = x => JSON.parse(JSON.stringify(x));
const COPY = H.irCopy, EN = COPY.en, LOCALES = ['en', 'pt-BR', 'ar', 'ru', 'de', 'zh-CN'];
const placeholders = text => [...text.matchAll(/\{(\w+)\}/g)].map(m => m[1]).sort().join(',');
const PRONTO = '0000 006D 0002 0000 0010 0008 0010 0020';

test('markers are present and the page is wired into the dashboard', () => {
  assert.ok(a > 0 && b > a && pageStart > b && pageEnd > pageStart);
  assert.ok(pageEnd < html.indexOf('// ---- Diagnostics'));
  assert.match(html, /<a title="IR blaster" href="#ir" data-tab="ir" data-ir-nav class="hidden">/);
  assert.match(html, /<section data-view="ir" class="hidden">/);
  for (const id of ['irTitle', 'irSub', 'irHead', 'irSend', 'irHa']) assert.ok(html.includes(`id="${id}"`), id);
  for (const act of ['irToggle', 'irSend', 'irCopyHa']) assert.match(html, new RegExp(`\\b${act}\\(`), act);
  assert.ok(html.includes('<symbol id="i-ir"'));
  assert.match(html, /\$\$\('\[data-ir-nav\]'\)\.forEach\(a => a\.classList\.toggle\('hidden', !settings\.irEnabled\)\)/);
});

test('every locale has the same keys and placeholders, and the module card copy too', () => {
  assert.deepEqual(Object.keys(COPY), LOCALES);
  const keys = Object.keys(EN);
  for (const locale of LOCALES.slice(1)) {
    assert.deepEqual(Object.keys(COPY[locale]), keys, locale);
    for (const k of keys) {
      assert.ok(COPY[locale][k].trim().length > 0, `${locale}.${k}`);
      assert.equal(placeholders(COPY[locale][k]), placeholders(EN[k]), `${locale}.${k} placeholders`);
    }
  }
  const m = html.slice(html.indexOf('  ir: {\n    en:'), html.indexOf('  battery: {\n    en:'));
  for (const locale of ['en', 'pt-BR', 'ar', 'ru', 'de', 'zh-CN']) assert.ok(m.includes(locale === 'en' ? '    en: {name: ' : `    ${/-/.test(locale) ? `'${locale}'` : locale}: {name: `), locale);
  for (const key of ['name', 'description', 'note', 'open', 'noEmitter']) assert.equal((m.match(new RegExp(`${key}: `, 'g')) || []).length, 6, key);
});

test('the pattern and the request body are parsed strictly', () => {
  assert.deepEqual(plain(H.irParsePattern('9000 4500, 560\n560')), [9000, 4500, 560, 560]);
  for (const bad of ['', '  ', '9000 abc', '9000 -5', '9000 1.5', '1234567890']) assert.equal(H.irParsePattern(bad), null, bad);
  assert.deepEqual(plain(H.irBuildBody({pronto: ` ${PRONTO} `, frequency: '38000', pattern: '1 2'})), {body: {pronto: PRONTO}});
  assert.deepEqual(plain(H.irBuildBody({pronto: '', frequency: '38000', pattern: '9000 4500'})), {body: {frequency: 38000, pattern: [9000, 4500]}});
  assert.deepEqual(plain(H.irBuildBody({pronto: '', frequency: '', pattern: ''})), {error: 'errNothing'});
  assert.deepEqual(plain(H.irBuildBody({pronto: '', frequency: '38k', pattern: '1'})), {error: 'errFreq'});
  assert.deepEqual(plain(H.irBuildBody({pronto: '', frequency: '38000', pattern: 'x'})), {error: 'errPattern'});
  for (const l of LOCALES) for (const k of ['errNothing', 'errFreq', 'errPattern']) assert.ok(COPY[l][k]);
});

test('the Home Assistant snippet never holds a real password', () => {
  const yaml = H.irHaYaml('http://phone.local:8800');
  assert.ok(yaml.includes('url: "http://phone.local:8800/api/ir/transmit"'));
  assert.ok(yaml.includes('Authorization: "Bearer YOUR_API_TOKEN"'));
  assert.equal((yaml.match(/rest_command|homedroid_ir_/g) || []).length, 3);
  assert.ok(!/demo/.test(yaml));
});

test('state badges follow the status', () => {
  assert.equal(H.irState({available: false, enabled: false}).label, 'stNone');
  assert.equal(H.irState({available: true, enabled: false}).label, 'stOff');
  assert.equal(H.irState({available: true, enabled: true}).label, 'stReady');
  assert.equal(H.irRangesText({frequencies: [{min: 30000, max: 33000}, {min: 38000, max: 38000}]}), '30000–33000 Hz, 38000 Hz');
});

/** The page section in node:vm with a small stand-in DOM, talking to [calls] instead of the phone. */
function page(language, status = {}) {
  const el = () => ({innerHTML: '', textContent: '', title: '', lang: '', dir: '', value: ''});
  const nodes = {'section[data-view="ir"]': el(), 'a[data-tab="ir"]': el(), '.nav-label': el(), '#irTitle': el(), '#irSub': el(), '#irHead': el(), '#irSend': el(), '#irHa': el()};
  const calls = [], toasts = [], copied = [];
  const s = {available: true, enabled: true, frequencies: [{min: 30000, max: 60000}], limits: {maxPattern: 1024, maxValueUs: 1000000, maxTotalUs: 2000000}, ...status};
  const box = vm.createContext({
    navigator: {language}, location: {origin: 'http://phone.local:8800'},
    $: sel => nodes[sel] ?? null,
    esc: v => String(v ?? '').replace(/[&<>"']/g, ch => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[ch])),
    icon: n => `<svg data-icon="${n}"></svg>`, setHTML: (node, h) => { node.innerHTML = h; },
    switchBtn: (act, on, label, extra = '') => `<button role="switch" aria-checked="${!!on}" aria-label="${label}" data-act="${act}" ${extra}></button>`,
    isOn: btn => btn.on, setSwitch: (btn, on) => { btn.on = on; }, toast: (m, bad = false) => toasts.push([m, bad]), refresh: () => calls.push(['refresh']),
    copyText: (text, what) => copied.push([text, what]), registerPage() {}, ACT: {},
    api: async (path, o = {}) => { calls.push([path, o.method || 'GET', o.body]); return path === 'ir' ? s : path === 'ir/transmit' ? {ok: true, values: o.body.pattern ? o.body.pattern.length : 4} : {ok: true}; },
  });
  vm.runInContext(`${html.slice(a, b)}\nconst moduleConnectionLocale = () => /^pt(?:-|$)/i.test(navigator.language) ? 'pt-BR' : /^ar(?:-|$)/i.test(navigator.language) ? 'ar' : /^ru(?:-|$)/i.test(navigator.language) ? 'ru' : /^de(?:-|$)/i.test(navigator.language) ? 'de' : /^zh-(?:hant|tw|hk|mo)/i.test(navigator.language) ? 'en' : /^zh(?:-|$)/i.test(navigator.language) ? 'zh-CN' : 'en';\n${html.slice(pageStart, pageEnd)}\nthis.P = {renderIr};`, box);
  return {box, nodes, calls, toasts, copied, P: box.P, ACT: box.ACT};
}

test('the page is drawn in the browser language, right to left in Arabic', async () => {
  for (const [language, locale] of [['en-US', 'en'], ['pt-BR', 'pt-BR'], ['ar-EG', 'ar'], ['ru-RU', 'ru'], ['de', 'de'], ['fr', 'en']]) {
    const p = page(language), c = COPY[locale];
    assert.equal(p.nodes['section[data-view="ir"]'].lang, locale);
    assert.equal(p.nodes['section[data-view="ir"]'].dir, locale === 'ar' ? 'rtl' : 'ltr');
    assert.equal(p.nodes['#irTitle'].textContent, c.title);
    await p.P.renderIr();
    assert.ok(p.nodes['#irHead'].innerHTML.includes(c.stReady), locale);
    assert.ok(p.nodes['#irSend'].innerHTML.includes(c.sendTitle), locale);
    assert.ok(p.nodes['#irHa'].innerHTML.includes('YOUR_API_TOKEN'), locale);
  }
});

test('a phone without an emitter says so and offers no way to send', async () => {
  const p = page('en', {available: false, enabled: false});
  await p.P.renderIr();
  assert.ok(p.nodes['#irHead'].innerHTML.includes(EN.sumNone));
  assert.ok(p.nodes['#irHead'].innerHTML.includes('disabled'));
  assert.equal(p.nodes['#irSend'].innerHTML, '');
  const off = page('en', {enabled: false});
  await off.P.renderIr();
  assert.ok(off.nodes['#irHead'].innerHTML.includes(EN.sumOff));
  assert.equal(off.nodes['#irSend'].innerHTML, '');
});

test('sending a test code posts a Pronto code or a raw pattern, and reports problems without calling the phone', async () => {
  const p = page('en');
  await p.P.renderIr();
  p.nodes['#irProntoText'] = {value: ''}; p.nodes['#irFreq'] = {value: '38000'}; p.nodes['#irPattern'] = {value: '9000 4500 560'};
  await p.ACT.irSend();
  assert.deepEqual(plain(p.calls.at(-1)), ['ir/transmit', 'POST', {frequency: 38000, pattern: [9000, 4500, 560]}]);
  assert.deepEqual(plain(p.toasts.at(-1)), ['Signal sent (3 values)', false]);
  p.nodes['#irProntoText'].value = PRONTO;
  await p.ACT.irSend();
  assert.deepEqual(plain(p.calls.at(-1)), ['ir/transmit', 'POST', {pronto: PRONTO}]);
  const before = p.calls.length;
  p.nodes['#irProntoText'].value = ''; p.nodes['#irPattern'].value = 'oops';
  await p.ACT.irSend();
  assert.equal(p.calls.length, before);
  assert.deepEqual(plain(p.toasts.at(-1)), [EN.errPattern, true]);
  p.ACT.irCopyHa();
  assert.equal(p.copied[0][1], EN.copied); assert.ok(p.copied[0][0].includes('http://phone.local:8800/api/ir/transmit'));
});

test('the switch calls the module endpoint', async () => {
  const p = page('en', {enabled: false});
  await p.P.renderIr();
  const b = {on: false};
  await p.ACT.irToggle(b);
  assert.deepEqual(plain(p.calls.find(c => c[0].startsWith('modules/'))), ['modules/ir/enable', 'POST', null]);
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

test('mock: off by default, then on, with a module card that carries the emitter flag', async t => {
  const r = await mock(t);
  const mod = async () => (await r('modules')).data.core.find(m => m.id === 'ir');
  assert.deepEqual([(await mod()).enabled, (await mod()).available, (await mod()).state, (await mod()).kind], [false, true, 'stopped', 'core']);
  assert.equal((await r('ir')).data.enabled, false);
  assert.equal((await r('settings')).data.irEnabled, false);
  assert.equal((await r('modules/ir/enable', 'POST', {})).status, 200);
  assert.deepEqual([(await mod()).enabled, (await mod()).state], [true, 'ready']);
  assert.equal((await r('settings')).data.irEnabled, true);
  assert.equal((await r('modules/ir/restart', 'POST', {})).status, 400);
  const st = (await r('ir')).data;
  assert.deepEqual(plain(st.frequencies), [{min: 30000, max: 60000}]);
  assert.equal(st.limits.maxPattern, 1024);
});

test('mock transmit: strict validation, 409 while off, 401 without a token', async t => {
  const r = await mock(t);
  const send = body => r('ir/transmit', 'POST', body);
  assert.equal((await send({frequency: 38000, pattern: [9000, 4500]})).status, 409, 'off by default');
  await r('modules/ir/enable', 'POST', {});
  const ok = await send({frequency: 38000, pattern: [9000, 4500, 560]});
  assert.deepEqual(plain(ok.data), {ok: true, frequency: 38000, values: 3, durationUs: 14060});
  assert.equal((await send({pronto: PRONTO})).data.frequency, 38029);
  const bad = [
    {}, {frequency: 38000}, {pattern: [1]}, {frequency: 20000, pattern: [100]}, {frequency: 70000, pattern: [100]}, {frequency: '38000', pattern: [100]},
    {frequency: 38000, pattern: []}, {frequency: 38000, pattern: [0]}, {frequency: 38000, pattern: [1_000_001]}, {frequency: 38000, pattern: [100, 'x']},
    {frequency: 38000, pattern: new Array(1025).fill(10)}, {frequency: 38000, pattern: [1_000_000, 1_000_000, 1]},
    {pronto: '0000 006D'}, {pronto: '0100 006D 0001 0000 0010 0010'}, {pronto: 12}, {pronto: PRONTO, frequency: 38000, pattern: [1]},
  ];
  for (const body of bad) assert.equal((await send(body)).status, 400, JSON.stringify(body).slice(0, 80));
  assert.equal((await send({frequency: 38000, pattern: new Array(1024).fill(10)})).status, 200);
  assert.equal((await r('ir/nope', 'POST', {})).status, 404);
  const anon = await fetch(`${(await mockBase(t))}/api/ir`);
  assert.equal(anon.status, 401);
});

async function mockBase(t) {
  const server = createMockServer({log() {}, delayMs: 5, jobStepMs: 1});
  await new Promise(r => server.listen(0, '127.0.0.1', r)); t.after(() => { server.closeAllConnections(); server.close(); });
  return `http://127.0.0.1:${server.address().port}`;
}

test('mock: a phone without an emitter cannot be switched on', async t => {
  const r = await mock(t);
  const cluster = (await r('cluster')).data, other = (cluster.members || []).find(m => !m.here);
  if (!other) return; // the demo cluster has no second phone in this build
  const at = path => `nodes/${encodeURIComponent(other.id)}/${path}`;
  const st = await r(at('ir'));
  assert.equal(st.data.available, false);
  assert.equal((await r(at('modules/ir/enable'), 'POST', {})).status, 409);
});
