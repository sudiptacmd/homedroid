'use strict';
// Root features "ports" (standard ports) and "repeater-routing" (repeater without a proxy): the dashboard blocks and the mock.
// The phone's side (rules, scripts, parsing of ip rule/route) is covered by RootPortsCoreTest and RootRepeaterRoutingCoreTest.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {createMockServer} = require('./dashboard-mock/server.cjs');
const {rootPage, STATUS, COPY} = require('./root-dashboard.test.cjs');

const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8').replace(/\r\n/g, '\n');
const LOCALES = ['en', 'pt-BR', 'ar', 'ru', 'de'];
const IDS = ['ports', 'repeater-routing'];
const placeholders = text => [...String(text).matchAll(/\{(\w+)\}/g)].map(m => m[1]).sort().join(',');
const plain = x => JSON.parse(JSON.stringify(x));

/** The page with the status of the two features set by [over] (feature id -> {enabled, settings, status}). */
function withFeatures(over) {
  const s = STATUS();
  for (const [id, v] of Object.entries(over)) s.features[id] = {enabled: false, settings: {}, status: {}, last: null, ...v};
  return s;
}
async function draw(language, over) {
  const p = rootPage(language, {status: withFeatures(over)});
  await p.P.renderRoot();
  return p;
}
const card = (p, id) => {
  const h = p.nodes['#rtFeatures'].innerHTML, at = h.indexOf(`data-root-feature="${id}"`);
  return h.slice(at, h.indexOf('data-root-feature=', at + 10) > 0 ? h.indexOf('data-root-feature=', at + 10) : undefined);
};

test('the blocks are present and their catalogues match in every locale', async () => {
  for (const id of IDS) {
    const a = html.indexOf(`// ---- Root feature: ${id} ----`), b = html.indexOf(`// ---- End root feature: ${id} ----`);
    assert.ok(a > 0 && b > a, id);
    const p = rootPage('en'), ui = p.P.ROOT_UI[id];
    assert.ok(ui && typeof ui.body === 'function', id);
    assert.deepEqual(Object.keys(ui.copy), LOCALES, id);
    const en = ui.copy.en;
    for (const loc of LOCALES.slice(1)) {
      assert.deepEqual(Object.keys(ui.copy[loc]), Object.keys(en), `${id} ${loc} keys`);
      for (const k of Object.keys(en)) {
        assert.ok(ui.copy[loc][k].trim().length > 0, `${id} ${loc}.${k}`);
        assert.equal(placeholders(ui.copy[loc][k]), placeholders(en[k]), `${id} ${loc}.${k} placeholders`);
      }
    }
  }
});

test('ports: the three checkboxes follow the saved settings and the active mappings are listed', async () => {
  const status = {mappings: [{proto: 'tcp', from: 80, to: 8080}, {proto: 'udp', from: 53, to: 1053}], skipped: [{key: 'https', reason: 'no_https'}], applied: true, https: false};
  const p = await draw('en', {ports: {enabled: true, settings: {http: true, https: false, dns: true}, status}});
  const h = card(p, 'ports');
  assert.match(h, /data-port="http" checked/); assert.match(h, /data-port="dns" checked/);
  assert.doesNotMatch(h, /data-port="https" checked/); assert.match(h, /data-port="https"[^>]*disabled/);
  assert.ok(h.includes('Port 80 goes to 8080 (tcp)')); assert.ok(h.includes('Port 53 goes to 1053 (udp)'));
  assert.ok(h.includes('Port 443 isn’t mapped: Homedroid has no HTTPS listener.'));
  assert.ok(h.includes('translate="no"'));
  // Defaults when nothing is saved: web on, DNS off.
  const d = await draw('en', {ports: {}});
  assert.match(card(d, 'ports'), /data-port="http" checked/); assert.match(card(d, 'ports'), /data-port="https" checked/); assert.doesNotMatch(card(d, 'ports'), /data-port="dns" checked/);
  assert.ok(!card(d, 'ports').includes('Active now'), 'nothing is mapped while the feature is off');
});

test('ports: Save posts the three checkboxes as settings', async () => {
  const p = await draw('pt-BR', {ports: {enabled: false, settings: {}}});
  const boxes = {http: {checked: true}, https: {checked: false}, dns: {checked: true}};
  const cardEl = {querySelector: sel => boxes[/data-port="(\w+)"/.exec(sel)[1]]};
  await p.ACT.rtPortsSave({closest: sel => { assert.match(sel, /ports/); return cardEl; }});
  assert.deepEqual(plain(p.calls.at(-1)), ['root/ports', 'POST', {settings: {http: true, https: false, dns: true}}]);
  assert.deepEqual(p.toasts.at(-1), [COPY['pt-BR'].toastSaved, false]);
});

test('ports: a rejected form shows the phone text in the page language', async () => {
  const p = rootPage('en', {status: withFeatures({ports: {}}), fail: {code: 'invalid', data: {}}});
  await p.P.renderRoot();
  await p.ACT.rtPortsSave({closest: () => ({querySelector: () => ({checked: true})})});
  assert.deepEqual(p.toasts.at(-1), ['English from the phone', true]);
});

test('repeater-routing: shows waiting, routing and no-network states and says the proxy can be dropped', async () => {
  const waiting = await draw('en', {'repeater-routing': {enabled: true, status: {state: 'waiting'}}});
  assert.ok(card(waiting, 'repeater-routing').includes('Waiting for the repeater'));
  const routing = await draw('en', {'repeater-routing': {enabled: true, status: {state: 'routing', group: 'p2p-wlan0-0', address: '192.168.49.1', upstream: 'wlan0', dns: '192.168.1.1', allowLan: false}}});
  const h = card(routing, 'repeater-routing');
  assert.ok(h.includes('<bdi dir="ltr" translate="no">p2p-wlan0-0</bdi> → <bdi dir="ltr" translate="no">wlan0</bdi>'));
  assert.ok(h.includes('192.168.1.1')); assert.ok(h.includes('drop the proxy settings')); assert.ok(h.includes('home network'));
  const none = await draw('en', {'repeater-routing': {enabled: true, status: {state: 'no_upstream'}}});
  assert.match(card(none, 'repeater-routing'), /class="notice warn"/);
  const off = await draw('en', {'repeater-routing': {enabled: false, status: {state: 'waiting'}}});
  assert.ok(!card(off, 'repeater-routing').includes('Waiting for the repeater'));
  const lan = await draw('en', {'repeater-routing': {enabled: true, status: {state: 'routing', group: 'p2p0', upstream: 'rmnet1', dns: null, allowLan: true}}});
  assert.ok(!card(lan, 'repeater-routing').includes('stay out of reach'));
});

test('repeater-routing: interface names from the phone are escaped', async () => {
  const p = await draw('en', {'repeater-routing': {enabled: true, status: {state: 'routing', group: '<img src=x>', upstream: 'wlan0', dns: null, allowLan: false}}});
  assert.ok(!card(p, 'repeater-routing').includes('<img'));
});

test('both blocks render in every locale (right to left in Arabic) without raw placeholders', async () => {
  const over = {ports: {enabled: true, settings: {}, status: {mappings: [{proto: 'tcp', from: 80, to: 8080}], skipped: [{key: 'dns', reason: 'dns_off'}], applied: true, https: true}},
    'repeater-routing': {enabled: true, status: {state: 'routing', group: 'p2p0', upstream: 'wlan0', dns: '10.0.0.1', allowLan: false}}};
  for (const language of ['en-US', 'pt-BR', 'ar-SA', 'ru-RU']) {
    const p = await draw(language, over);
    for (const id of IDS) assert.doesNotMatch(card(p, id), /\{(from|to|proto|group|upstream|dns)\}/, `${language} ${id}`);
    assert.equal(p.nodes['section[data-view="root"]'].dir, language.startsWith('ar') ? 'rtl' : 'ltr');
  }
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

test('mock ports: settings are validated and the status follows them', async t => {
  const r = await mock(t);
  await r('root', 'POST', {enabled: true});
  for (const bad of [{dns: 'yes'}, {port: 80}, {http: 1}]) {
    const res = await r('root/ports', 'POST', {settings: bad});
    assert.equal(res.status, 400, JSON.stringify(bad)); assert.equal(res.data.code, 'invalid');
  }
  const off = (await r('root')).data.features.ports;
  assert.deepEqual(off.status.mappings, []);
  const on = (await r('root/ports', 'POST', {enabled: true, settings: {dns: true, https: true}})).data.features.ports;
  assert.deepEqual(on.settings, {http: true, https: true, dns: true});
  assert.deepEqual(on.status.mappings.map(m => `${m.proto}:${m.from}>${m.to}`), ['tcp:80>8080', 'tcp:443>8843', 'udp:53>1053', 'tcp:53>1053']);
  assert.deepEqual(on.status.skipped, []);
  assert.equal(on.status.https, true);
  const none = (await r('root/ports', 'POST', {settings: {http: false, dns: false, https: false}})).data.features.ports;
  assert.deepEqual(none.status.mappings, []); assert.equal(none.status.applied, false);
});

test('mock repeater-routing: waiting until on, then routing; the mock-only action shows other states', async t => {
  const r = await mock(t);
  await r('root', 'POST', {enabled: true});
  assert.equal((await r('root')).data.features['repeater-routing'].status.state, 'waiting');
  const on = (await r('root/repeater-routing', 'POST', {enabled: true})).data.features['repeater-routing'];
  assert.equal(on.status.state, 'routing'); assert.equal(on.status.upstream, 'wlan0'); assert.equal(on.status.group, 'p2p-wlan0-0');
  const none = await r('root/repeater-routing/_mock', 'POST', {state: 'no_upstream'});
  assert.equal(none.data.features['repeater-routing'].status.state, 'no_upstream');
  assert.equal((await r('root/repeater-routing/_mock', 'POST', {state: 'bogus'})).status, 400);
  assert.equal((await r('root/repeater-routing/other', 'POST', {})).status, 404);
  const off = (await r('root/repeater-routing', 'POST', {enabled: false})).data.features['repeater-routing'];
  assert.equal(off.status.state, 'waiting');
});
