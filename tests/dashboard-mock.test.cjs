'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const {createMockServer, CSP} = require('./dashboard-mock/server.cjs');
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
async function fixture(t) {
  const logs = [], server = createMockServer({log: s => logs.push(s), delayMs: 15, jobStepMs: 1});
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  t.after(() => { server.closeAllConnections(); server.close(); });
  const request = async (route, method = 'GET', body, auth = true) => {
    const res = await fetch(base + '/api/' + route, {method, headers: {...(auth ? {Authorization: 'Bearer demo'} : {}), ...(body === undefined ? {} : {'Content-Type': 'application/json'})}, body: body === undefined ? undefined : JSON.stringify(body)});
    return {status: res.status, data: await res.json(), headers: res.headers};
  };
  async function waitFor(route, ready) {
    const deadline = performance.now() + 5000;
    do {
      const {status, data} = await request(route);
      assert.equal(status, 200, route);
      if (ready(data)) return data;
      await sleep(15);
    } while (performance.now() < deadline);
    assert.fail(`${route} did not reach the expected state`);
  }
  return {base, server, request, logs, waitFor};
}
test('mock serves CSP dashboard/vendor assets, login cookies, and explicit unknown-route errors', async t => {
  const f = await fixture(t);
  const page = await fetch(f.base); assert.equal(page.status, 200); assert.equal(page.headers.get('content-security-policy'), CSP); assert.match(await page.text(), /How to add a page/);
  const font = await fetch(f.base + '/vendor/JetBrainsMono-Regular.woff2'); assert.equal(font.status, 200); assert.equal(font.headers.get('content-type'), 'font/woff2');
  assert.equal((await f.request('status', 'GET', undefined, false)).status, 401);
  assert.equal((await f.request('login', 'POST', {password: 'wrong'}, false)).status, 401);
  const login = await f.request('login', 'POST', {password: 'demo'}, false); assert.equal(login.status, 200);
  const cookie = login.headers.get('set-cookie').split(';')[0];
  assert.equal((await fetch(f.base + '/api/status', {headers: {Cookie: cookie}})).status, 200);
  assert.equal((await f.request('missing')).status, 404); assert.match(f.logs[0], /Unhandled GET \/api\/missing/);
  assert.equal((await fetch(f.base + '/vendor/%2e%2e%2fDashboard.kt')).status, 404);
});
test('mock direct share uses one-use invites and exchanges only browser descriptions', async t => {
  const f = await fixture(t);
  const request = async (action, body, headers = {}, route = `direct-share/${action}`) => {
    const res = await fetch(`${f.base}/api/${route}`, {method: 'POST',
      headers: {'Content-Type': 'application/json', 'X-Homedroid-Request': '1', ...headers}, body: JSON.stringify(body)});
    return {status: res.status, data: await res.json(), headers: res.headers};
  };
  const admin = {Authorization: 'Bearer demo'};
  assert.equal((await request('create', {})).status, 401);
  assert.equal((await request('create', {}, {...admin, Origin: 'https://example.org'})).status, 403);
  assert.equal((await request('create', {}, {...admin, 'Content-Type': 'text/plain'})).status, 400);
  assert.equal((await request('create', {}, admin, 'direct-share/create?token=not-accepted')).status, 400);
  assert.equal((await request('create', {file: 'x'.repeat(65_536)}, admin)).status, 400);
  const created = await request('create', {}, admin);
  assert.equal(created.status, 200);
  assert.equal(created.headers.get('cache-control'), 'no-store');
  assert.match(created.data.room, /^[a-f0-9]{32}$/);
  assert.match(created.data.token, /^[a-f0-9]{64}$/);
  const {room, invite} = created.data;
  const host = {room, token: created.data.token};
  const access = {room, token: invite};
  assert.deepEqual((await request('poll', host)).data, {joined: false, description: null, closed: false});
  assert.equal((await request('poll', access)).status, 404);
  assert.equal((await request('join', access, {'X-Homedroid-Request': ''})).status, 403);
  const joined = await request('join', access);
  assert.equal(joined.status, 200);
  assert.notEqual(joined.data.token, invite);
  const guest = {room, token: joined.data.token};
  assert.equal((await request('join', access)).status, 404);
  const sdp = ['v=0', 'm=application 9 UDP/DTLS/SCTP webrtc-datachannel',
    `a=fingerprint:sha-256 ${Array(32).fill('C4').join(':')}`, ''].join('\r\n');
  const offer = {type: 'offer', sdp}, answer = {type: 'answer', sdp};
  assert.equal((await request('signal', {...guest, description: answer})).status, 409);
  assert.equal((await request('signal', {...host, description: offer, file: 'file upload'})).status, 400);
  assert.equal((await request('signal', {...host, description: offer})).status, 200);
  assert.deepEqual((await request('poll', guest)).data.description, offer);
  assert.equal((await request('poll', host)).data.description, null);
  assert.equal((await request('signal', {...guest, description: answer})).status, 200);
  assert.deepEqual((await request('poll', host)).data.description, answer);
  assert.equal((await request('leave', guest)).status, 200);
  assert.deepEqual((await request('poll', host)).data, {joined: true, description: null, closed: true});
  const {members} = (await f.request('cluster')).data;
  assert.equal((await request('poll', host, admin, `nodes/${members[0].id}/direct-share/poll`)).status, 404);
});
test('mock guest devices only discover active browsers on the sharing origin', async t => {
  const f = await fixture(t);
  async function call(action, body, headers = {}) {
    const response = await fetch(f.base + '/api/direct-share/' + action, {
      method: 'POST', headers: {Origin: f.base, 'Content-Type': 'application/json', 'X-Homedroid-Request': '1', ...headers},
      body: JSON.stringify(body),
    });
    return {status: response.status, data: await response.json()};
  }
  assert.equal((await call('enter', {kind: 'computer'}, {Origin: 'http://alien.test'})).status, 403);
  const first = (await call('enter', {kind: 'computer'})).data;
  const second = (await call('enter', {kind: 'phone'})).data;
  const observed = await call('devices', first);
  assert.deepEqual(observed.data.peers, [{id: second.device, kind: 'phone', busy: false}]);
  const host = (await call('connect', {...first, peer: second.device})).data;
  const guest = (await call('devices', second)).data.connection;
  assert.equal(host.host, true);
  assert.equal(guest.host, false);
  assert.equal(guest.room, host.room);
  assert.notEqual(guest.token, host.token);
  assert.equal((await call('depart', first)).status, 200);
  assert.deepEqual((await call('devices', second)).data, {peers: [], connection: null});
});

test('mock serves bundled module logo PNGs on the dashboard origin', async t => {
  const f = await fixture(t);
  const response = await fetch(f.base + '/module-icons/jellyfin.png');
  assert.equal(response.status, 200);
  assert.equal(response.headers.get('content-type'), 'image/png');
  assert.equal(Buffer.from(await response.arrayBuffer()).subarray(0, 8).toString('hex'), '89504e470d0a1a0a');
  assert.equal((await fetch(f.base + '/module-icons/missing.png')).status, 404);
  assert.equal((await fetch(f.base + '/module-icons/%2e%2e%2fapps.json')).status, 404);
});
test('mock reads every dashboard page with Kotlin-shaped fixtures and independent phones', async t => {
  const f = await fixture(t);
  for (const route of ['status', 'overview', 'settings', 'modules', 'deploys', 'services', 'job', 'files', 'files/media', 'files/transfers', 'ssh/keys', 'ssh/sessions', 'ssh/history', 'ai', 'ai/routines', 'ai/briefs', 'network', 'network/enabled', 'camera', 'camera/audio', 'cluster', 'wol', 'battery-guard', 'update', 'tailscale']) {
    const r = await f.request(route); assert.equal(r.status, 200, route); assert.ok(r.data, route);
  }
  const overview = (await f.request('overview')).data;
  assert.ok(overview.status.metrics.rxBps >= 0); assert.equal(typeof overview.status.metrics.cpu, 'number');
  assert.ok(overview.modules.apps.some(a => a.installed));
  const {members} = (await f.request('cluster')).data;
  const remote = `nodes/${members[0].id}/`;
  assert.equal((await f.request(remote + 'settings', 'POST', {sshPort: 2223})).status, 200);
  assert.equal((await f.request(remote + 'settings')).data.sshPort, 2223);
  assert.equal((await f.request('settings')).data.sshPort, 8022);
  assert.equal((await f.request(`nodes/${members[1].id}/status`)).status, 502);
});
test('mock validates and persists SSH/DNS settings, including server errors and password sessions', async t => {
  const f = await fixture(t);
  for (const sshPort of [22, 8800, 8080, 8801, 70000, 2222.5]) assert.equal((await f.request('settings', 'POST', {sshPort})).status, 400);
  assert.equal((await f.request('settings', 'POST', {appsDns: 'not-an-ip'})).status, 400);
  assert.equal((await f.request('settings', 'POST', {sshPort: 2222, appsDns: '1.1.1.1, 9.9.9.9'})).status, 200);
  const settings = (await f.request('settings')).data; assert.equal(settings.sshPort, 2222); assert.equal(settings.appsDns, '1.1.1.1, 9.9.9.9');
  assert.equal((await f.request('modules')).data.core.find(x => x.id === 'ssh').port, 2222);
  await f.request('settings', 'POST', {appsDns: ''}); assert.equal((await f.request('settings')).data.appsDns, '');
  assert.equal((await f.request('settings', 'POST', {password: 'new-demo-password', currentPassword: 'wrong'})).status, 403);
  const changed = await f.request('settings', 'POST', {password: 'new-demo-password', currentPassword: 'demo'}); assert.equal(changed.status, 200); assert.ok(changed.headers.get('set-cookie'));
  assert.equal((await f.request('status')).status, 401);
});

test('the Paper server settings and version picker follow the Minecraft module', async t => {
  const f = await fixture(t);
  // While the EULA is unaccepted the run script exits, so the card shows the crash loop.
  let mc = (await f.request('modules')).data.apps.find(a => a.id === 'minecraft');
  assert.equal(mc.state, 'backoff');
  assert.equal(mc.server.eula, false);
  assert.equal(mc.server.javaMajor, 25);
  assert.equal(mc.server.hasWorld, false);
  assert.ok(mc.notice.includes('EULA'));
  assert.equal((await f.request('modules/minecraft/server')).data.memoryMb, 1024);
  const versions = await f.request('modules/minecraft/versions');
  assert.equal(versions.status, 200);
  assert.equal(versions.data.currentVersion, '26.3');
  assert.equal(versions.data.javaMajor, 25);
  assert.ok(versions.data.versions.includes('1.21.4'));
  assert.ok(versions.data.versions.includes('1.17.1'));
  // Out-of-range and wrong-typed values are refused, like MinecraftCore.parsePatch/apply.
  assert.equal((await f.request('modules/minecraft/server', 'POST', {memoryMb: 4096})).status, 400);
  assert.equal((await f.request('modules/minecraft/server', 'POST', {memoryMb: '1024'})).status, 400);
  assert.equal((await f.request('modules/minecraft/server', 'POST', {players: 0})).status, 400);
  assert.equal((await f.request('modules/minecraft/server', 'POST', {players: 5.5})).status, 400);
  assert.equal((await f.request('modules/minecraft/server', 'POST', {acceptEula: 'yes'})).status, 400);
  assert.equal((await f.request('modules/minecraft/server', 'POST', {motd: 'x'.repeat(60)})).status, 400);
  assert.equal((await f.request('modules/minecraft/version', 'POST', {version: '1.16.5'})).status, 400);
  assert.equal((await f.request('modules/minecraft/version', 'POST', {version: '26.3-rc-3'})).status, 400);
  // Accepting only the EULA does not ask for a restart; the supervisor starts the server on its own.
  const accepted = await f.request('modules/minecraft/server', 'POST', {acceptEula: true});
  assert.equal(accepted.status, 200);
  assert.equal(accepted.data.eula, true);
  assert.equal(accepted.data.restart, false);
  // Saving settings while running reports a needed restart.
  const saved = await f.request('modules/minecraft/server', 'POST', {memoryMb: 1536, players: 12, onlineMode: false, motd: '  A12 world  '});
  assert.equal(saved.status, 200);
  assert.equal(saved.data.eula, true);
  assert.equal(saved.data.memoryMb, 1536);
  assert.equal(saved.data.players, 12);
  assert.equal(saved.data.onlineMode, false);
  assert.equal(saved.data.motd, 'A12 world');
  assert.equal(saved.data.restart, true);
  mc = (await f.request('modules')).data.apps.find(a => a.id === 'minecraft');
  assert.equal(mc.state, 'running');
  assert.equal(mc.server.eula, true);
  assert.equal(mc.notice, undefined);
  // Switching Paper versions runs as a job and updates version + javaMajor without dropping settings.
  const sw = await f.request('modules/minecraft/version', 'POST', {version: '1.21.4'});
  assert.equal(sw.status, 200);
  assert.equal(sw.data.job, true);
  await f.waitFor('job', j => !j.running);
  mc = (await f.request('modules')).data.apps.find(a => a.id === 'minecraft');
  assert.equal(mc.server.version, '1.21.4-100');
  assert.equal(mc.server.javaMajor, 21);
  assert.equal(mc.server.memoryMb, 1536);
  // Without the module there is nothing to configure; removal finishes as a job.
  await f.request('modules/minecraft/remove', 'POST', {deleteData: true});
  await f.waitFor('modules', d => !d.apps.find(a => a.id === 'minecraft')?.installed);
  assert.equal((await f.request('modules/minecraft/server')).status, 404);
  assert.equal((await f.request('modules/minecraft/versions')).status, 404);
  assert.equal((await f.request('modules/minecraft/version', 'POST', {version: '26.3'})).status, 404);
});

test('Mosquitto keeps its connection credentials out of polled status', async t => {
  const f = await fixture(t);
  const route = 'modules/mosquitto/connection';
  assert.equal((await f.request(route, 'GET', undefined, false)).status, 401);
  assert.equal((await f.request(route)).status, 404);
  assert.equal((await f.request('modules/mosquitto/install', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  const broker = (await f.request('modules')).data.apps.find(a => a.id === 'mosquitto');
  assert.equal(broker.hasConnection, true);
  assert.equal(broker.openable, false);
  assert.equal(broker.password, undefined);
  const connection = await f.request(route);
  assert.equal(connection.status, 200);
  assert.equal(connection.headers.get('cache-control'), 'no-store');
  assert.deepEqual(connection.data, {port: 18830, username: 'homedroid', password: 'mock-default-password'});
});

test('n8n keeps its connection credentials out of polled status and serves them with no-store', async t => {
  const f = await fixture(t);
  const route = 'modules/n8n/connection';
  assert.equal((await f.request(route, 'GET', undefined, false)).status, 401);
  assert.equal((await f.request(route)).status, 404);
  assert.equal((await f.request('modules/n8n/install', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  const mod = (await f.request('modules')).data.apps.find(a => a.id === 'n8n');
  assert.equal(mod.hasConnection, true);
  assert.equal(mod.openable, true);
  assert.equal(mod.password, undefined);
  const connection = await f.request(route);
  assert.equal(connection.status, 200);
  assert.equal(connection.headers.get('cache-control'), 'no-store');
  assert.deepEqual(connection.data, {port: 5678, username: 'admin@homedroid.local', password: 'mock-default-password'});
});
test('module update shares the install progress job and rejects overlapping work', async t => {
  const f = await fixture(t);
  assert.equal((await f.request('modules/jellyfin/update', 'POST')).status, 200);
  const started = (await f.request('job')).data; assert.equal(started.running, true); assert.match(started.title, /Updating Jellyfin/);
  assert.equal((await f.request('modules/jellyfin/update', 'POST')).status, 409);
  const finished = await f.waitFor('job', data => !data.running);
  assert.ok(finished.log.includes('Done'));
  assert.ok(f.server.state.self.apps.find(a => a.def.id === 'jellyfin').updatedAt);
  assert.equal(f.server.state.self.apps.find(a => a.def.id === 'jellyfin').update.status, 'current');
  assert.equal((await f.request('modules/immich/update', 'POST')).status, 409);
});
test('module check-updates and update-all update only eligible outdated apps sequentially', async t => {
  const f = await fixture(t);
  const before = (await f.request('modules')).data;
  const byId = id => before.apps.find(a => a.id === id);
  assert.equal(byId('jellyfin').update.status, 'outdated');
  assert.equal(byId('qbittorrent').update.status, 'current');
  assert.equal(byId('adguard').update.status, 'outdated');
  assert.equal(byId('homeassistant').update.status, 'error');
  assert.equal(before.updateChecking, false);

  const batch = await f.request('modules/update-all', 'POST', {});
  assert.equal(batch.status, 200);
  assert.deepEqual(batch.data.ids, ['jellyfin', 'adguard']);
  assert.equal((await f.request('modules/update-all', 'POST', {})).status, 409);
  assert.equal((await f.request('modules/check-updates', 'POST')).status, 409);
  const after = await f.waitFor('modules', data => !data.job.running);
  assert.ok(after.job.log.some(l => l.includes('Updating (1/2): Jellyfin')));
  assert.ok(after.job.log.some(l => l.includes('Updating (2/2): AdGuard Home')));
  assert.equal(after.apps.find(a => a.id === 'jellyfin').update.status, 'current');
  assert.equal(after.apps.find(a => a.id === 'adguard').update.status, 'current');
  assert.equal(after.apps.find(a => a.id === 'homeassistant').update.status, 'error');
  assert.equal((await f.request('modules/update-all', 'POST', {})).status, 409);

  const check = await f.request('modules/check-updates', 'POST');
  assert.equal(check.status, 200);
  assert.equal(check.data.updateChecking, true);
  const rechecked = await f.waitFor('modules', data => !data.updateChecking);
  assert.equal(rechecked.apps.find(a => a.id === 'homeassistant').update.status, 'outdated');
});
test('mock file upload, collision, move, cross-phone transfer, download and delete mutate memory', async t => {
  const f = await fixture(t), headers = {Authorization: 'Bearer demo'};
  await f.request('files/home/mkdir?path=demo', 'POST');
  const put = () => fetch(f.base + '/api/files/home?path=demo/readme.txt', {method: 'PUT', headers, body: 'hello from upload'});
  assert.equal((await put()).status, 201); assert.equal((await put()).status, 409);
  const dl = await fetch(f.base + '/api/files/home/download?path=demo/readme.txt', {headers}); assert.equal(await dl.text(), 'hello from upload');
  await f.request('files/home/move?path=demo/readme.txt', 'POST', {to: 'demo/renamed.txt'});
  const peer = f.server.state.members[0];
  const copy = await f.request(`nodes/${peer.id}/files/home/fetch?path=copy.txt`, 'POST', {from: f.server.state.self.id, root: 'home', path: 'demo/renamed.txt', move: false}); assert.equal(copy.status, 200);
  await sleep(30); assert.equal((await f.request(`nodes/${peer.id}/files/transfers`)).data[0].state, 'done');
  const zip = await fetch(f.base + '/api/files/home/download?path=demo', {headers}); assert.equal(zip.headers.get('content-type'), 'application/zip'); assert.equal(Buffer.from(await zip.arrayBuffer()).readUInt32LE(), 0x04034b50);
  assert.equal((await f.request('files/home?path=demo/renamed.txt', 'DELETE')).status, 200);
  assert.equal((await f.request('files/home?path=demo')).data.entries.length, 0);
});
test('mock camera provides decodable media, state transitions, audio chunks and saved preferences', async t => {
  const f = await fixture(t);
  await f.request('camera/settings', 'POST', {id: '0', rotation: 180, fps: 10});
  assert.equal((await f.request('camera')).data.cameras[0].settings.rotation, 180);
  await f.request('camera/live/start', 'POST', {id: '0'});
  const frame = await fetch(f.base + '/api/camera/live/frame', {headers: {Authorization: 'Bearer demo'}});
  assert.equal(frame.status, 200); assert.equal(frame.headers.get('x-frame'), '1'); assert.equal(Buffer.from(await frame.arrayBuffer()).subarray(1, 4).toString(), 'PNG');
  await f.request('camera/photo', 'POST', {id: '0'}); await sleep(30);
  const c = (await f.request('camera')).data; assert.equal(c.files.length, 4);
  await f.request('camera/microphone/start', 'POST', {record: true});
  assert.equal((await f.request('camera/audio')).data.running, true);
  await f.request('camera/microphone/stop', 'POST'); assert.equal((await f.request('camera')).data.files.length, 5);
});
test('mock network jobs, AI streaming/downloads/routines and deployments complete', async t => {
  const f = await fixture(t);
  const {waitFor} = f;
  assert.equal((await f.request('network/run/http', 'POST', {url: 'https://example.com'})).status, 200);
  const http = await waitFor('network', data => data.jobs[0]?.result);
  assert.equal(http.jobs[0].result.Status, 200);
  assert.equal((await f.request('network/run/ping', 'POST', {host: 'denied'})).status, 200);
  const ping = await waitFor('network', data => data.jobs.some(j => j.kind === 'ping' && !j.running));
  assert.equal(ping.jobs.find(j => j.kind === 'ping').tcpFallback, true);
  const ai = (await f.request('ai')).data;
  const chat = await fetch(f.base + '/api/ai/chat', {method: 'POST', headers: {Authorization: 'Bearer demo', 'Content-Type': 'application/json'}, body: JSON.stringify({model: ai.models[0].id, messages: [{role: 'user', content: 'Hello'}]})});
  assert.equal(chat.headers.get('content-type'), 'text/event-stream'); assert.match(await chat.text(), /data: \[DONE\]/);
  assert.equal((await f.request('ai/download', 'POST', {id: 'qwen2.5-0.5b'})).status, 200);
  await waitFor('ai', data => data.download.state === 'done');
  const id = (await f.request('ai/routines')).data.routines[0].id;
  const previousBrief = (await f.request('ai/briefs')).data[0]?.id;
  assert.equal((await f.request(`ai/routines/${id}/run`, 'POST')).status, 200);
  const briefs = await waitFor('ai/briefs', data => data[0] && data[0].id !== previousBrief);
  assert.match(briefs[0].text, /Demo brief/);
  assert.equal((await f.request('deploys', 'POST', {name: 'test', repo: 'https://example.com/test', port: 3300, runtime: 'node', env: {}})).status, 200);
  await waitFor('deploys', data => data.find(d => d.id === 'test')?.commit);
});
test('mock refuses to delete a library without the typed confirmation word', async t => {
  const f = await fixture(t);
  for (const [action, body] of [['remove', {deleteData: true, deleteLibrary: true}], ['clear', {deleteLibrary: true}],
    ['remove', {deleteLibrary: true, confirmLibrary: 'yes'}], ['clear', {deleteLibrary: true, confirmLibrary: ''}]]) {
    const r = await f.request(`modules/jellyfin/${action}`, 'POST', body);
    assert.equal(r.status, 400, `${action} ${JSON.stringify(body)}`); assert.match(r.data.error, /Type "delete"/);
  }
  assert.equal((await f.request('job')).data.running, false);
  assert.equal((await f.request('modules/jellyfin/clear', 'POST', {deleteLibrary: true, confirmLibrary: ' Delete '})).status, 200);
});
test('mock includes Vaultwarden and supports installing, running, notice and logs', async t => {
  const f = await fixture(t);
  const before = (await f.request('modules')).data.apps.find(a => a.id === 'vaultwarden');
  assert.ok(before);
  assert.equal(before.installed, false);
  assert.equal(before.port, 8000);
  assert.equal(before.openable, false);
  assert.ok(before.resources?.ram);
  assert.equal((await f.request('modules/vaultwarden/install', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  const after = (await f.request('modules')).data.apps.find(a => a.id === 'vaultwarden');
  assert.equal(after.installed, true);
  assert.ok(['starting', 'running'].includes(after.state));
  assert.match(after.notice, /HTTPS required/);
  assert.match(after.notice, /\/var\/lib\/vaultwarden\/\.admin-token/);
  assert.doesNotMatch(after.notice, /VwDemoToken/);
  const logs = await f.request('services/vaultwarden/logs');
  assert.equal(logs.status, 200);
  assert.ok(logs.data.lines.some(l => l.includes('vaultwarden')));
});

test('Audiobookshelf protects first-run setup until login is created via setup-login and resets on clear', async t => {
  const f = await fixture(t);
  const find = async () => (await f.request('modules')).data.apps.find(a => a.id === 'audiobookshelf');
  const before = await find();
  assert.equal(before.installed, false);
  assert.equal(before.port, 13378);
  assert.equal(before.openable, true);
  assert.equal(before.storageLabel, 'Audiobook library');
  assert.deepEqual(before.sharedWith, []);
  assert.deepEqual(before.services, ['audiobookshelf-server']);
  assert.equal((await f.request('files/audiobookshelf')).status, 404);
  assert.equal((await f.request('modules/audiobookshelf/install', 'POST')).status, 200);
  await sleep(40);
  const pending = await find();
  assert.equal(pending.installed, true);
  assert.equal((await f.request('files/audiobookshelf')).status, 200);
  assert.ok(['starting', 'running'].includes(pending.state));
  assert.deepEqual(pending.loginSetup, {pending: true, localOnly: true});
  assert.match(pending.notice, /port 13378 stays closed/);

  // Unauthenticated request to setup-login must be rejected
  const unauth = await fetch(`${f.base}/api/modules/audiobookshelf/setup-login`, {
    method: 'POST',
    headers: {'Content-Type': 'application/json', Origin: f.base},
    body: JSON.stringify({username: 'admin', password: 'correct-horse', confirmPassword: 'correct-horse'}),
  });
  assert.equal(unauth.status, 401);

  // Invalid credentials rejected cleanly with 400
  assert.equal(
    (await f.request('modules/audiobookshelf/setup-login', 'POST', {username: '', password: 'correct-horse', confirmPassword: 'correct-horse'})).status,
    400,
  );
  assert.equal(
    (await f.request('modules/audiobookshelf/setup-login', 'POST', {username: 'admin', password: 'short', confirmPassword: 'short'})).status,
    400,
  );

  // Valid authenticated setup completes handoff and exposes app on network
  const ok = await f.request('modules/audiobookshelf/setup-login', 'POST', {
    username: 'admin',
    password: 'correct-horse',
    confirmPassword: 'correct-horse',
  });
  assert.equal(ok.status, 200);
  assert.equal(ok.data.ok, true);
  assert.equal(ok.data.configured, true);
  assert.equal(ok.data.exposedToLan, true);
  assert.equal(ok.data.ready, true);
  const configured = await find();
  assert.equal(configured.loginSetup, undefined);
  assert.match(configured.notice, /reachable on your network/);

  // Duplicate setup rejected with 409
  const dup = await f.request('modules/audiobookshelf/setup-login', 'POST', {
    username: 'other',
    password: 'correct-horse',
    confirmPassword: 'correct-horse',
  });
  assert.equal(dup.status, 409);

  // Clearing data resets Audiobookshelf back to pending local-only setup
  assert.equal((await f.request('modules/audiobookshelf/clear', 'POST', {deleteLibrary: false})).status, 200);
  await sleep(40);
  const cleared = await find();
  assert.deepEqual(cleared.loginSetup, {pending: true, localOnly: true});
});

test('the Cloudflare solver module can be turned on and off like the other built-in modules', async t => {
  const f = await fixture(t);
  const find = async () => (await f.request('modules')).data.core.find(m => m.id === 'solver');
  const before = await find();
  assert.ok(before, 'the module is listed');
  assert.equal(before.kind, 'core');
  assert.equal(before.port, 0, 'nothing to open: it only listens on the phone');
  assert.equal(before.enabled, false);
  assert.equal(before.state, 'stopped');
  assert.equal((await f.request('modules/solver/enable', 'POST', {})).status, 200);
  const on = await find();
  assert.equal(on.enabled, true);
  assert.equal(on.state, 'running');
  assert.equal((await f.request('modules/solver/disable', 'POST', {})).status, 200);
  assert.equal((await find()).state, 'stopped');
  assert.equal((await f.request('modules/solver/install', 'POST', {})).status, 400, 'a built-in module can only be turned on or off');
});

test('the Cloudflare solver has its own log for the Logs button', async t => {
  const f = await fixture(t);
  assert.deepEqual((await f.request('services/solver/logs')).data.lines, [], 'nothing while it is off');
  await f.request('modules/solver/enable', 'POST', {});
  const lines = (await f.request('services/solver/logs')).data.lines;
  assert.ok(lines.some(l => /Listening on 127\.0\.0\.1:8191/.test(l)));
  assert.ok(lines.some(l => /answered in \d+ ms/.test(l)));
});

test('Tailscale app routes are saved per phone, validated, and dropped when an app is removed', async t => {
  const f = await fixture(t);
  // The phone starts with one saved route, so the card and dialog have something to show.
  const before = (await f.request('tailscale')).data;
  assert.deepEqual(before.appRoutes, {jellyfin: 'tailnet'});
  assert.deepEqual(before.status.routes, [{app: 'jellyfin', mode: 'tailnet', port: 8096, listen: 8096}]);
  assert.deepEqual(before.status.serveWarnings, []);

  // A save sends every listed app: unknown ids and "off" are dropped, Public takes 8443 then 10000.
  const saved = await f.request('tailscale', 'POST', {hostname: 'homedroid', serve: 'tailnet',
    appRoutes: {jellyfin: 'funnel', qbittorrent: 'tailnet', adguard: 'off', nosuchapp: 'tailnet'}});
  assert.equal(saved.status, 200);
  const after = (await f.request('tailscale')).data;
  assert.deepEqual(after.appRoutes, {jellyfin: 'funnel', qbittorrent: 'tailnet'});
  assert.deepEqual(after.status.routes, [
    {app: 'jellyfin', mode: 'funnel', port: 8096, listen: 8443},
    {app: 'qbittorrent', mode: 'tailnet', port: 8081, listen: 8081},
  ]);

  // Only two public app routes fit on 8443 and 10000.
  const tooMany = await f.request('tailscale', 'POST', {appRoutes: {jellyfin: 'funnel', qbittorrent: 'funnel', adguard: 'funnel'}});
  assert.equal(tooMany.status, 400);
  assert.match(tooMany.data.error, /Only two public app routes fit \(ports 8443 and 10000\)/);

  // Removing the app takes its route with it, so nothing lingers for an app that is gone.
  await f.request('modules/qbittorrent/remove', 'POST', {});
  const modules = await f.waitFor('modules', d => d.apps.every(a => a.id !== 'qbittorrent' || !a.installed));
  assert.ok(modules.apps.some(a => a.id === 'qbittorrent' && !a.installed));
  assert.deepEqual((await f.request('tailscale')).data.appRoutes, {jellyfin: 'funnel'});

  // An app that is not installed cannot be pre-saved as public (or tailnet).
  const uninstalled = await f.request('tailscale', 'POST', {appRoutes: {immich: 'funnel', qbittorrent: 'funnel', jellyfin: 'tailnet'}});
  assert.equal(uninstalled.status, 200);
  assert.deepEqual((await f.request('tailscale')).data.appRoutes, {jellyfin: 'tailnet'});
});
