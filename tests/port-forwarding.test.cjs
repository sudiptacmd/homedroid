'use strict';
// The Port forwarding page: its pure helpers (mirroring PortForwardCore.kt), the mock endpoints, the nav entry and the viewer rules.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {createMockServer} = require('./dashboard-mock/server.cjs');
const V = require('./dashboard-mock/viewer.cjs');

const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const slice = (from, to) => { const a = html.indexOf(from), b = html.indexOf(to, a); assert.ok(a > 0 && b > a, from); return html.slice(a, b); };
const src = slice('// ---- Console helpers', '// ---- End console helpers') + '\n' + slice('// ---- Port forwarding', '// ---- End port forwarding helpers');
const ctx = vm.createContext({bytes: n => n + ' B', URL, location: {hash: ''}});
vm.runInContext(src + `\nthis.api = {pfHostProblem, pfBody, pfProblems, pfProto};`, ctx);
const H = ctx.api;

test('destinations: private ranges pass, public and loopback addresses are explained', () => {
  for (const h of ['192.168.2.2', '10.0.0.1', '172.16.5.5', '172.31.0.1', '169.254.1.1', '100.64.0.1', '100.127.255.254', 'fd12::1', 'fe80::1', 'nas.local', 'my-nas', '[fd12::1]', '::ffff:192.168.1.5']) assert.equal(H.pfHostProblem(h), '', h);
  for (const h of ['8.8.8.8', '172.32.0.1', '100.128.0.1', '100.63.0.1', '192.169.0.1', '2001:db8::1']) assert.match(H.pfHostProblem(h), /own network/, h);
  for (const h of ['127.0.0.1', '127.1.2.3', '::1', 'localhost', 'a.localhost', '::ffff:127.0.0.1']) assert.match(H.pfHostProblem(h), /Loopback/, h);
  assert.match(H.pfHostProblem(''), /Enter the address/);
  assert.match(H.pfHostProblem('a b'), /without spaces/);
  assert.match(H.pfHostProblem('fe80::1%wlan0'), /without spaces/);
  assert.match(H.pfHostProblem('999.1.1.1'), /valid IP/);
  assert.match(H.pfHostProblem('a..b'), /valid hostname/);
});

test('form values become the request body', () => {
  const b = H.pfBody({name: ' NAS ', listenPort: '12345', host: ' 192.168.2.2 ', port: '224', protocol: 'weird', bind: 'weird', enabled: undefined});
  assert.deepEqual(JSON.parse(JSON.stringify(b)), {name: 'NAS', listenPort: 12345, host: '192.168.2.2', port: 224, protocol: 'tcp', bind: 'all', enabled: true});
  assert.equal(H.pfBody({id: 'x', protocol: 'both', bind: 'localhost', enabled: false, listenPort: 1, port: 1, host: 'a'}).id, 'x');
  assert.equal(H.pfProto('both'), 'TCP + UDP'); assert.equal(H.pfProto('udp'), 'UDP');
});

test('field problems: ports, reserved ports and duplicates per protocol', () => {
  const ok = {listenPort: 12345, host: '192.168.2.2', port: 224, protocol: 'tcp'};
  assert.equal(H.pfProblems(ok).valid, true);
  assert.match(H.pfProblems({...ok, listenPort: 1023}).errors.listenPort, /1024/);
  assert.match(H.pfProblems({...ok, listenPort: 70000}).errors.listenPort, /65535/);
  assert.match(H.pfProblems({...ok, listenPort: 8096}, [], [8096]).errors.listenPort, /Homedroid/);
  assert.match(H.pfProblems({...ok, port: 0}).errors.port, /destination port/);
  assert.match(H.pfProblems({...ok, host: '8.8.8.8'}).errors.host, /own network/);
  const rules = [{id: 'a', listenPort: 12345, protocol: 'tcp'}];
  assert.match(H.pfProblems({...ok}, rules).errors.listenPort, /already listens/);
  assert.match(H.pfProblems({...ok, protocol: 'both'}, rules).errors.listenPort, /already listens/);
  assert.equal(H.pfProblems({...ok, protocol: 'udp'}, rules).valid, true, 'udp and tcp can share a port');
  assert.equal(H.pfProblems({...ok, id: 'a'}, rules).valid, true, 'a rule does not clash with itself');
});

async function mock(t) {
  const server = createMockServer({log() {}, delayMs: 5, jobStepMs: 1, stopMs: 80});
  await new Promise(r => server.listen(0, '127.0.0.1', r)); t.after(() => { server.closeAllConnections(); server.close(); });
  const base = `http://127.0.0.1:${server.address().port}`;
  const call = async (route, method = 'GET', body, headers = {Authorization: 'Bearer demo'}) => {
    const res = await fetch(base + '/api/' + route, {method, headers: {...headers, ...(body === undefined ? {} : {'Content-Type': 'application/json'})}, body: body === undefined ? undefined : JSON.stringify(body)});
    return {status: res.status, data: await res.json().catch(() => null), headers: res.headers};
  };
  call.base = base;
  return call;
}

test('mock: list, create, edit, toggle and delete rules', async t => {
  const r = await mock(t), list = (await r('port-forwards')).data;
  assert.equal(list.max, 32); assert.ok(list.reserved.includes(8800));
  assert.deepEqual(list.rules.map(x => x.state), ['listening', 'error', 'off']);
  assert.match(list.rules[1].error, /already in use/);
  const body = {name: 'Printer', listenPort: 15000, host: '192.168.2.9', port: 9100, protocol: 'tcp', bind: 'all', enabled: true};
  const added = (await r('port-forwards', 'POST', body)).data.rules.find(x => x.name === 'Printer');
  assert.ok(added.id); assert.equal(added.state, 'listening');
  assert.equal((await r('port-forwards', 'POST', {...body, id: added.id, enabled: false})).data.rules.find(x => x.id === added.id).state, 'off');
  assert.equal((await r('port-forwards', 'POST', {...body, id: 'missing'})).status, 404);
  assert.equal((await r('port-forwards/' + added.id, 'DELETE')).data.rules.some(x => x.id === added.id), false);
  assert.equal((await r('port-forwards/' + added.id, 'DELETE')).status, 404);
});

test('mock: validation mirrors the phone', async t => {
  const r = await mock(t), body = {listenPort: 15000, host: '192.168.2.9', port: 9100, protocol: 'tcp'};
  for (const bad of [{listenPort: 80}, {listenPort: 8800}, {listenPort: 8096}, {port: 0}, {host: '127.0.0.1'}, {host: 'localhost'}, {host: '8.8.8.8'}, {host: ''}, {protocol: 'sctp'}, {bind: 'wlan0'}, {listenPort: 12345}, {listenPort: 12345, protocol: 'both'}]) {
    assert.equal((await r('port-forwards', 'POST', {...body, ...bad})).status, 400, JSON.stringify(bad));
  }
  assert.equal((await r('port-forwards', 'POST', {...body, listenPort: 12345, protocol: 'udp'})).status, 200, 'udp may share a tcp port');
  let port = 16000;
  for (const host of ['10.1.1.1', '100.100.1.1', 'fd00::5', 'nas.lan']) assert.equal((await r('port-forwards', 'POST', {...body, listenPort: port++, host})).status, 200, host);
});

test('mock: at most 32 rules', async t => {
  const r = await mock(t);
  let n = (await r('port-forwards')).data.rules.length, port = 20000;
  while (n < 32) { assert.equal((await r('port-forwards', 'POST', {listenPort: port++, host: '10.0.0.5', port: 80})).status, 200); n++; }
  assert.equal((await r('port-forwards', 'POST', {listenPort: port, host: '10.0.0.5', port: 80})).status, 400);
});

test('a viewer sees nothing of port forwarding, in the mock as on the phone', async t => {
  for (const m of ['GET', 'POST', 'DELETE']) assert.equal(V.allowed(m, '/api/port-forwards', new URLSearchParams()), false, m);
  assert.equal(V.READ_ONLY_GET.has('port-forwards'), false);
  const r = await mock(t);
  const viewer = await r('login', 'POST', {password: 'viewer-demo-1'}, {});
  const cookie = viewer.headers.get('set-cookie')?.split(';')[0];
  assert.equal(viewer.data.role, 'viewer');
  assert.equal((await r('port-forwards', 'GET', undefined, {Cookie: cookie})).status, 403);
  assert.equal((await r('port-forwards', 'POST', {listenPort: 15000, host: '10.0.0.5', port: 80}, {Cookie: cookie})).status, 403);
});

test('the page is in the Network group, routed and directly linkable', async t => {
  assert.match(html, /<a title="Port forwarding" href="#port-forwarding" data-tab="port-forwarding">/);
  assert.match(html, /<section data-view="port-forwarding" class="hidden">/);
  assert.match(html, /registerPage\('port-forwarding', renderPortForwarding/);
  const nav = html.slice(html.indexOf('data-group="network"'), html.indexOf('data-group="devices"'));
  assert.ok(nav.includes('data-tab="port-forwarding"'));
  const r = await mock(t);
  const page = await fetch(r.base + '/port-forwarding'); assert.equal(page.status, 200);
  assert.match(fs.readFileSync('app/src/main/java/dev/homedroid/DirectLinksCore.kt', 'utf8'), /"port-forwarding"/);
});

test('the phone refuses cluster peers and viewers by construction', () => {
  const dash = fs.readFileSync('app/src/main/java/dev/homedroid/Dashboard.kt', 'utf8');
  assert.match(dash, /"port-forwards" -> portForwards\.handle\(r, seg\.drop\(1\), peer != null\)/);
  const pf = fs.readFileSync('app/src/main/java/dev/homedroid/PortForwards.kt', 'utf8');
  assert.match(pf, /if \(fromPeer\) return Response\.error\(403/);
});

test('cards: each state renders its badge, count and error, with user data kept out of translation', () => {
  const c = vm.createContext({esc: s => String(s ?? '').replace(/[&<>"']/g, ch => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[ch])),
    icon: n => `<i ${n}></i>`, switchBtn: (act, on, label, extra = '') => `<button class="switch" aria-checked="${!!on}" aria-label="${c.esc(label)}" ${extra}></button>`,
    t: (s, ...a) => s.replace(/%(\d)/g, (_, i) => a[i - 1])});
  vm.runInContext(src + slice('function pfCard(r) {', 'function pfForm(e) {') + '\nthis.pfCard = pfCard;', c);
  const base = {id: 'a1', name: '<NAS>', listenPort: 12345, host: '192.168.2.2', port: 224, protocol: 'both', bind: 'localhost', enabled: true, connections: 3, error: null};
  const listening = c.pfCard({...base, state: 'listening'});
  assert.match(listening, /badge running">Listening/); assert.match(listening, /Active connections: 3/); assert.match(listening, /TCP \+ UDP/); assert.match(listening, /This phone only/);
  assert.match(listening, /:12345 → 192\.168\.2\.2:224/); assert.match(listening, /&lt;NAS&gt;/); assert.doesNotMatch(listening, /<NAS>/);
  assert.match(listening, /class="title ellipsis"[^>]*translate="no"/); assert.match(listening, /<div class="mono" translate="no">/);
  const bad = c.pfCard({...base, state: 'error', error: 'Port 12345 is already in use'});
  assert.match(bad, /badge failed">Error/); assert.match(bad, /<span translate="no">Port 12345 is already in use<\/span>/); assert.doesNotMatch(bad, /Active connections/);
  const off = c.pfCard({...base, enabled: false, state: 'off', connections: 0});
  assert.match(off, /badge plain">Off/); assert.match(off, /aria-checked="false"/); assert.match(off, /Turn on &lt;NAS&gt;|Turn on <NAS>/);
  assert.match(c.pfCard({...base, state: 'starting'}), /badge starting">Starting/);
  assert.match(c.pfCard({...base, host: 'fd12::1', state: 'listening'}), /\[fd12::1\]:224/);
});
