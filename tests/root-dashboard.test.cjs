'use strict';
// Root features page: its catalogue and helpers, the page drawn and driven in node:vm, and the mock endpoints.
// The phone's side is covered by RootCoreTest / RootShellTest and each feature's *CoreTest.
// Feature blocks add their own tests in tests/root-<feature>.test.cjs and can reuse rootPage() from here.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {createMockServer} = require('./dashboard-mock/server.cjs');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8').replace(/\r\n/g, '\n');
const a = html.indexOf('// ---- Root helpers'), b = html.indexOf('// ---- End root helpers');
const pageStart = html.indexOf('// ---- Root ---'), pageEnd = html.indexOf("registerPage('root', renderRoot, 3000);");
const names = src => [...src.matchAll(/^(?:async )?(?:function|const) (\w+)/gm)].map(m => m[1]).join(',');
const ctx = vm.createContext({});
vm.runInContext(html.slice(a, b) + `\nthis.api = {${names(html.slice(a, b))}};`, ctx);
const H = ctx.api, plain = x => JSON.parse(JSON.stringify(x));
const COPY = H.rootCopy, EN = COPY.en, LOCALES = ['en', 'pt-BR', 'ar', 'ru', 'de', 'zh-CN'];
const FEATURES = ['keep-alive', 'ports', 'repeater-routing', 'disks', 'cpu', 'reboot', 'chroot'];
const placeholders = text => [...String(text).matchAll(/\{(\w+)\}/g)].map(m => m[1]).sort().join(',');

/** Same keys and placeholders in every locale, nested objects included. */
function sameShape(en, other, where) {
  assert.deepEqual(Object.keys(other), Object.keys(en), where);
  for (const k of Object.keys(en)) {
    if (typeof en[k] === 'object') { sameShape(en[k], other[k], `${where}.${k}`); continue; }
    assert.ok(String(other[k]).trim().length > 0, `${where}.${k}`);
    assert.equal(placeholders(other[k]), placeholders(en[k]), `${where}.${k} placeholders`);
  }
}

test('markers are present and the page is wired into the dashboard', () => {
  assert.ok(a > 0 && b > a && pageStart > b && pageEnd > pageStart);
  assert.ok(html.indexOf('// ---- End root ---') > pageEnd);
  assert.match(html, /<a title="Root" href="#root" data-tab="root">/);
  assert.match(html, /<section data-view="root" class="hidden">/);
  for (const id of ['rtTitle', 'rtSub', 'rtHead', 'rtFeatures']) assert.ok(html.includes(`id="${id}"`), id);
  for (const id of FEATURES) {
    const s = html.indexOf(`// ---- Root feature: ${id} ----`), e = html.indexOf(`// ---- End root feature: ${id} ----`);
    assert.ok(s > pageStart && e > s && e < pageEnd, `block for ${id}`);
  }
});

test('the four catalogues have the same keys and placeholders, and name every feature', () => {
  assert.deepEqual(Object.keys(COPY), LOCALES);
  for (const locale of LOCALES.slice(1)) sameShape(EN, COPY[locale], locale);
  assert.deepEqual(Object.keys(EN.f), FEATURES);
  for (const state of Object.values(H.ROOT_STATES)) { assert.ok(EN[state.label], state.label); assert.ok(EN[state.hint], state.hint); }
});

test('errors are shown in the page language; unknown codes keep the phone text', () => {
  for (const locale of LOCALES) for (const code of ['no_root', 'peer', 'timeout', 'unsupported', 'failed']) {
    const text = H.rtError({code, message: 'English from the phone', data: {error: 'detail'}}, COPY[locale]);
    assert.notEqual(text, 'English from the phone'); assert.doesNotMatch(text, /[{}]/, `${locale} ${code}`);
  }
  assert.equal(H.rtError({code: 'failed', message: 'x', data: {error: 'iptables: No chain'}}, EN), 'It failed: iptables: No chain');
  assert.equal(H.rtError({message: 'Log in first'}, COPY.ar), 'Log in first');
  assert.equal(H.rtLast(null, EN, () => '10:00'), '');
  assert.equal(H.rtLast({ok: true, time: 1}, EN, () => '10:00'), 'Applied at 10:00');
  assert.equal(H.rtLast({ok: false, code: 'timeout', detail: '', time: 1}, EN, () => '10:00'), 'Failed at 10:00: The command did not finish in time');
});

const STATUS = (over = {}) => ({state: 'granted', enabled: true, suFound: true, detail: '',
  features: Object.fromEntries(FEATURES.map(id => [id, {enabled: false, settings: {}, status: {}, last: null}])), ...over});

/** The page section in node:vm with a small stand-in DOM. [respond] answers api() calls. */
function rootPage(language, {status = STATUS(), fail, respond} = {}) {
  const el = () => ({innerHTML: '', textContent: '', title: '', lang: '', dir: ''});
  const nodes = {'section[data-view="root"]': el(), 'a[data-tab="root"]': el(), '.nav-label': el(), '#rtTitle': el(), '#rtSub': el(), '#rtHead': el(), '#rtFeatures': el()};
  const calls = [], toasts = [], asks = [], dialogs = [];
  const box = vm.createContext({
    navigator: {language}, Intl, Date, FormData: class { constructor(form) { this.form = form; } *[Symbol.iterator]() { yield* Object.entries(this.form.values); } },
    $: sel => nodes[sel] || assert.fail(`no element ${sel}`),
    esc: s => String(s ?? '').replace(/[&<>"']/g, ch => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[ch])),
    icon: n => `<svg data-icon="${n}"></svg>`, setHTML: (node, h) => { node.innerHTML = h; },
    notice: (kind, text) => `<div class="notice ${kind}">${text}</div>`,
    switchBtn: (act, on, label, extra = '') => `<button role="switch" aria-checked="${!!on}" aria-label="${label}" data-act="${act}" ${extra}></button>`,
    isOn: btn => btn.on, setSwitch: (btn, on) => { btn.on = on; }, toast: (m, bad = false) => toasts.push([m, bad]), refresh() {},
    ask: async o => { asks.push(o); return box.answer; }, formDialog: o => { dialogs.push(o); },
    moduleConnectionLocale: () => /^pt(?:-|$)/i.test(language) ? 'pt-BR' : /^ar(?:-|$)/i.test(language) ? 'ar' : /^ru(?:-|$)/i.test(language) ? 'ru' : /^de(?:-|$)/i.test(language) ? 'de' : /^zh-(?:hant|tw|hk|mo)/i.test(language) ? 'en' : /^zh(?:-|$)/i.test(language) ? 'zh-CN' : 'en',
    registerPage() {}, ACT: {},
    api: async (path, o = {}) => {
      calls.push([path, o.method || 'GET', o.body]);
      if (fail && o.method === 'POST') throw Object.assign(new Error('English from the phone'), fail);
      return respond ? respond(path, o, status) : status;
    },
  });
  box.answer = true;
  vm.runInContext(`${html.slice(a, b)}\n${html.slice(pageStart, pageEnd)}\nthis.P = {renderRoot, drawRoot, rtRoot, rtPost, ROOT_UI};`, box);
  return {box, nodes, calls, toasts, asks, dialogs, P: box.P, ACT: box.ACT};
}

test('the page is drawn in the browser language, right to left in Arabic', async () => {
  for (const [language, locale] of [['en-US', 'en'], ['pt-PT', 'pt-BR'], ['ar-SA', 'ar'], ['ru-RU', 'ru'], ['de-DE', 'de'], ['zh-CN', 'zh-CN'], ['zh-TW', 'en'], ['fr-FR', 'en']]) {
    const p = rootPage(language), c = COPY[locale];
    await p.P.renderRoot();
    assert.equal(p.nodes['section[data-view="root"]'].dir, locale === 'ar' ? 'rtl' : 'ltr');
    assert.equal(p.nodes['#rtTitle'].textContent, c.title);
    assert.ok(p.nodes['#rtHead'].innerHTML.includes(c.stGranted));
    for (const id of FEATURES) assert.ok(p.nodes['#rtFeatures'].innerHTML.includes(`data-root-feature="${id}"`), id);
  }
});

test('feature switches are disabled until root is granted, and the denial detail is shown as data', async () => {
  const off = rootPage('en', {status: STATUS({state: 'off', enabled: false})});
  await off.P.renderRoot();
  assert.match(off.nodes['#rtFeatures'].innerHTML, /data-act="rtFeature" data-id="ports" disabled/);
  assert.ok(off.nodes['#rtFeatures'].innerHTML.includes(EN.needRoot));
  const denied = rootPage('en', {status: STATUS({state: 'denied', detail: '<b>no</b>'})});
  await denied.P.renderRoot();
  assert.ok(denied.nodes['#rtHead'].innerHTML.includes('translate="no">&lt;b&gt;no&lt;/b&gt;'));
});

test('the switches post to the API; turning root off asks first', async () => {
  const p = rootPage('en');
  await p.P.renderRoot();
  await p.ACT.rtFeature({on: false, dataset: {id: 'ports'}});
  assert.deepEqual(plain(p.calls.at(-1)), ['root/ports', 'POST', {enabled: true}]);
  assert.deepEqual(p.toasts.at(-1), [EN.toastFeatureOn, false]);
  p.box.answer = false;
  await p.ACT.rtToggle({on: true});
  assert.equal(p.asks.length, 1); assert.equal(p.asks[0].danger, true);
  assert.equal(p.calls.filter(c => c[0] === 'root' && c[1] === 'POST').length, 0, 'cancelled');
  p.box.answer = true;
  await p.ACT.rtToggle({on: true});
  assert.deepEqual(plain(p.calls.at(-1)), ['root', 'POST', {enabled: false}]);
  await p.ACT.rtToggle({on: false});
  assert.deepEqual(plain(p.calls.at(-1)), ['root', 'POST', {enabled: true}]);
  assert.equal(p.asks.length, 2, 'turning on is not confirmed');
});

test('a failed post toasts the error in the page language', async () => {
  const p = rootPage('pt-BR', {fail: {code: 'no_root'}});
  await p.P.renderRoot();
  await p.ACT.rtFeature({on: false, dataset: {id: 'disks'}});
  assert.deepEqual(p.toasts.at(-1), [COPY['pt-BR'].errNoRoot, true]);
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

test('mock root: grant, feature switches and their checks', async t => {
  const r = await mock(t);
  const s = (await r('root')).data;
  assert.equal(s.state, 'off'); assert.deepEqual(Object.keys(s.features), FEATURES);
  const refused = await r('root/ports', 'POST', {enabled: true});
  assert.equal(refused.status, 409); assert.equal(refused.data.code, 'no_root');
  assert.equal((await r('root', 'POST', {})).status, 400);
  assert.equal((await r('root', 'POST', {enabled: true})).data.state, 'granted');
  const on = (await r('root/ports', 'POST', {enabled: true})).data;
  assert.equal(on.features.ports.enabled, true); assert.equal(on.features.ports.last.ok, true);
  assert.equal((await r('root/nope', 'POST', {enabled: true})).status, 404);
  assert.equal((await r('root/ports/nope', 'POST', {})).status, 404);
  assert.equal((await r('root', 'POST', {enabled: false})).data.state, 'off');
});

module.exports = {rootPage, STATUS, FEATURES, COPY};
