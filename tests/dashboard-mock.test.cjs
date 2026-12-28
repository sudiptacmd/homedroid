'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const {createMockServer, CSP} = require('./dashboard-mock/server.cjs');
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
async function fixture(t) {
  const logs = [], server = createMockServer({log: s => logs.push(s), delayMs: 15, jobStepMs: 1, stopMs: 80, startMs: 15});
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
      await sleep(5);
    } while (performance.now() < deadline);
    assert.fail(`${route} did not reach the expected state`);
  }
  // Raw-body uploads: the plugin route streams the .jar, so it never sees JSON.
  const upload = async (route, bytes, auth = true) => {
    const res = await fetch(`${base}/api/${route}`, {method: 'POST', headers: {...(auth ? {Authorization: 'Bearer demo'} : {}), 'Content-Type': 'application/octet-stream'}, body: bytes});
    return {status: res.status, data: await res.json()};
  };
  return {base, server, request, upload, logs, waitFor};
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
test('mock serves the dashboard on direct-link paths, but never on /mcp', async t => {
  const f = await fixture(t);
  for (const tab of ['overview', 'ai', 'files', 'request-logs']) {
    for (const route of [`/${tab}`, `/${tab}/`]) {
      const page = await fetch(f.base + route);
      assert.equal(page.status, 200, route);
      assert.equal(page.headers.get('content-type'), 'text/html; charset=utf-8', route);
      assert.match(await page.text(), /How to add a page/, route);
    }
  }
  // Reserved and unknown paths keep their old answers.
  assert.equal((await fetch(f.base + '/mcp')).status, 404);
  assert.equal((await fetch(f.base + '/mcp/')).status, 404);
  assert.equal((await fetch(f.base + '/nope')).status, 404);
  assert.equal((await fetch(f.base + '/ai//')).status, 404);
  assert.equal((await fetch(f.base + '/AI')).status, 404);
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
  for (const route of ['status', 'overview', 'settings', 'modules', 'deploys', 'services', 'job', 'files', 'files/media', 'files/transfers', 'ssh/keys', 'ssh/sessions', 'ssh/history', 'ai', 'ai/routines', 'ai/briefs', 'network', 'network/enabled', 'camera', 'camera/audio', 'cluster', 'wol', 'battery-guard', 'backups', 'update', 'tailscale']) {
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
test('mock validates and persists the memory-only logs setting (off by default)', async t => {
  const f = await fixture(t);
  assert.equal((await f.request('settings')).data.memoryOnlyLogs, false);
  for (const memoryOnlyLogs of ['true', 1, null]) assert.equal((await f.request('settings', 'POST', {memoryOnlyLogs})).status, 400);
  assert.equal((await f.request('settings')).data.memoryOnlyLogs, false);
  assert.equal((await f.request('settings', 'POST', {memoryOnlyLogs: true})).status, 200);
  assert.equal((await f.request('settings')).data.memoryOnlyLogs, true);
  assert.equal((await f.request('settings', 'POST', {autostart: false})).status, 200);
  assert.equal((await f.request('settings')).data.memoryOnlyLogs, true, 'other saves leave it alone');
  assert.deepEqual((await f.request('domains/logs')).data.entries, [], 'Caddy discards the access log');
  await f.request('settings', 'POST', {memoryOnlyLogs: false});
  assert.equal((await f.request('settings')).data.memoryOnlyLogs, false);
  assert.ok((await f.request('domains/logs')).data.entries.length > 0);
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
  const detail = (await f.request('modules/minecraft/server')).data;
  assert.equal(detail.lowRamPhone, true);
  assert.deepEqual(detail.load, {estimatedMb: 1280, cpuTier: 'medium', tips: ['nether', 'viewDistance']});
  assert.deepEqual(detail.plugins, [{name: 'EssentialsX.jar', enabled: true, sizeBytes: 2048}, {name: 'WorldEdit.jar', enabled: false, sizeBytes: 1024}]);
  assert.equal(detail.performanceProfile, 'balanced');
  assert.equal(detail.viewDistance, 6);
  assert.equal(detail.resourcePack, null);
  // The 5s poll keeps the plain State shape: no plugins, no load, no lowRamPhone.
  assert.equal(mc.server.viewDistance, 6);
  assert.equal(mc.server.plugins, undefined);
  assert.equal(mc.server.load, undefined);
  assert.equal(mc.server.lowRamPhone, undefined);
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
  // The optimization knobs, the resource pack and the profile follow MinecraftCore.parsePatch/apply.
  for (const [patch, message] of [
    [{performanceProfile: 'x'}, 'The performance profile must be low-ram, balanced or custom'],
    [{viewDistance: 11}, 'View distance must be between 2 and 10'],
    [{viewDistance: 5.5}, 'View distance must be between 2 and 10'],
    [{simulationDistance: 9}, 'Simulation distance must be between 2 and 8'],
    [{allowNether: 'yes'}, 'allowNether must be true or false'],
    [{networkCompressionThreshold: 5}, 'Network compression must be -1 or between 64 and 1024'],
    [{networkCompressionThreshold: 2048}, 'Network compression must be -1 or between 64 and 1024'],
    [{gcProfile: 'x'}, 'The GC profile must be default or low-ram-g1gc'],
    [{entityDensity: 'x'}, 'Entity density must be minimal, reduced or default'],
    [{requireResourcePack: 'yes'}, 'requireResourcePack must be true or false'],
    [{resourcePack: 'ftp://x'}, 'The resource pack link must start with http:// or https:// and be 512 characters or fewer'],
    [{resourcePackSha1: 'zz'}, 'The resource pack SHA-1 must be 40 lowercase hex characters'],
    [{resourcePackPrompt: 'x'.repeat(121)}, 'The resource pack prompt must be 120 characters or fewer'],
  ]) {
    const refused = await f.request('modules/minecraft/server', 'POST', patch);
    assert.equal(refused.status, 400, JSON.stringify(patch));
    assert.equal(refused.data.error, message, JSON.stringify(patch));
  }
  // A preset fills every knob it owns, and the polled modules carry the new values.
  const preset = await f.request('modules/minecraft/server', 'POST', {performanceProfile: 'low-ram'});
  assert.equal(preset.status, 200);
  assert.equal(preset.data.performanceProfile, 'low-ram');
  assert.equal(preset.data.viewDistance, 4);
  assert.equal(preset.data.simulationDistance, 3);
  assert.equal(preset.data.allowNether, false);
  assert.equal(preset.data.networkCompressionThreshold, 512);
  assert.equal(preset.data.gcProfile, 'low-ram-g1gc');
  assert.equal(preset.data.entityDensity, 'reduced');
  assert.equal(preset.data.restart, true);
  // 1536 MB heap plus the low-RAM knobs: 1792 MB, a low CPU tier and only the memory tip.
  assert.deepEqual(preset.data.load, {estimatedMb: 1792, cpuTier: 'low', tips: ['memory']});
  mc = (await f.request('modules')).data.apps.find(a => a.id === 'minecraft');
  assert.equal(mc.server.performanceProfile, 'low-ram');
  assert.equal(mc.server.viewDistance, 4);
  // A single knob recomputes the profile from the resulting values.
  const tuned = await f.request('modules/minecraft/server', 'POST', {viewDistance: 6});
  assert.equal(tuned.data.performanceProfile, 'custom');
  const rebalanced = await f.request('modules/minecraft/server', 'POST', {viewDistance: 6, simulationDistance: 4, allowNether: true, networkCompressionThreshold: 256, gcProfile: 'default', entityDensity: 'default'});
  assert.equal(rebalanced.data.performanceProfile, 'balanced');
  // Plugins toggle through their own route and the whole list comes back updated.
  const enabledPlugin = await f.request('modules/minecraft/plugin', 'POST', {name: 'WorldEdit.jar', enabled: true});
  assert.equal(enabledPlugin.status, 200);
  assert.deepEqual(enabledPlugin.data.plugin, {name: 'WorldEdit.jar', enabled: true, sizeBytes: 1024});
  assert.deepEqual(enabledPlugin.data.plugins.map(pl => [pl.name, pl.enabled]), [['EssentialsX.jar', true], ['WorldEdit.jar', true]]);
  const disabledPlugin = await f.request('modules/minecraft/plugin', 'POST', {name: 'WorldEdit.jar.disabled', enabled: false});
  assert.equal(disabledPlugin.data.plugin.enabled, false);
  for (const [body, message] of [
    [{name: 'WorldEdit.jar', enabled: 'yes'}, 'enabled must be true or false'],
    [{name: 42, enabled: true}, 'name must be text'],
    [{name: 'Nope.jar', enabled: true}, 'Plugin not found: Nope.jar'],
    [{name: '../evil.jar', enabled: true}, 'Plugin name must be a .jar file name'],
    [{name: 'notes.txt', enabled: true}, 'Plugin name must be a .jar file name'],
  ]) {
    const refused = await f.request('modules/minecraft/plugin', 'POST', body);
    assert.equal(refused.status, 400, JSON.stringify(body));
    assert.equal(refused.data.error, message, JSON.stringify(body));
  }
  // The resource pack round-trips, and clearing the link clears the checksum and the prompt too.
  const packed = await f.request('modules/minecraft/server', 'POST', {resourcePack: 'https://packs.example/pack.zip', resourcePackSha1: 'A'.repeat(40), requireResourcePack: true, resourcePackPrompt: 'Install\nthe pack'});
  assert.equal(packed.status, 200);
  assert.equal(packed.data.resourcePack, 'https://packs.example/pack.zip');
  assert.equal(packed.data.resourcePackSha1, 'a'.repeat(40));
  assert.equal(packed.data.requireResourcePack, true);
  assert.equal(packed.data.resourcePackPrompt, 'Install the pack');
  const cleared = await f.request('modules/minecraft/server', 'POST', {resourcePack: ''});
  assert.equal(cleared.data.resourcePack, null);
  assert.equal(cleared.data.resourcePackSha1, null);
  assert.equal(cleared.data.resourcePackPrompt, null);
  assert.equal(cleared.data.requireResourcePack, true);
  // Without the module there is nothing to configure; removal finishes as a job.
  await f.request('modules/minecraft/remove', 'POST', {deleteData: true});
  await f.waitFor('modules', d => !d.apps.find(a => a.id === 'minecraft')?.installed);
  assert.equal((await f.request('modules/minecraft/server')).status, 404);
  assert.equal((await f.request('modules/minecraft/versions')).status, 404);
  assert.equal((await f.request('modules/minecraft/version', 'POST', {version: '26.3'})).status, 404);
});

test('plugin toggles report a needed restart only for a real change on a running server', async t => {
  const f = await fixture(t);
  const route = 'modules/minecraft/plugin';
  // WorldEdit starts disabled, so enabling it on a running server needs a restart.
  const enabled = await f.request(route, 'POST', {name: 'WorldEdit.jar', enabled: true});
  assert.equal(enabled.status, 200);
  assert.equal(enabled.data.restart, true);
  // Posting the state it already has changes nothing, and nothing has to restart.
  const same = await f.request(route, 'POST', {name: 'WorldEdit.jar', enabled: true});
  assert.equal(same.data.restart, false);
  const disabled = await f.request(route, 'POST', {name: 'WorldEdit.jar', enabled: false});
  assert.equal(disabled.data.restart, true);
  // With the module off there is no daemon to restart, so the flag stays false.
  assert.equal((await f.request('modules/minecraft/disable', 'POST')).status, 200);
  const stopped = await f.request(route, 'POST', {name: 'WorldEdit.jar', enabled: true});
  assert.equal(stopped.status, 200);
  assert.equal(stopped.data.restart, false);
});

test('plugin uploads and removals round-trip through the mock like the real routes', async t => {
  const f = await fixture(t);
  const jar = Buffer.concat([Buffer.from([0x50, 0x4b, 0x03, 0x04]), Buffer.from('plugin payload')]);
  // The upload arrives as raw bytes and lands enabled with the size it really has.
  const uploaded = await f.upload('modules/minecraft/plugin/upload?name=Uploaded.jar', jar);
  assert.equal(uploaded.status, 200);
  assert.deepEqual(uploaded.data.plugin, {name: 'Uploaded.jar', enabled: true, sizeBytes: jar.length});
  assert.deepEqual(uploaded.data.plugins.map(pl => [pl.name, pl.enabled]),
    [['EssentialsX.jar', true], ['WorldEdit.jar', false], ['Uploaded.jar', true]]);
  assert.equal(uploaded.data.restart, true, 'a running server needs a restart for a new jar');
  // Re-uploading the same name replaces the entry instead of duplicating it.
  const replaced = await f.upload('modules/minecraft/plugin/upload?name=Uploaded.jar', jar);
  assert.equal(replaced.status, 200);
  assert.equal(replaced.data.plugins.filter(pl => pl.name === 'Uploaded.jar').length, 1);
  // Traversal, text files and non-ZIP bytes are refused the way MinecraftCore.savePlugin refuses them.
  for (const [route, bytes, message] of [
    ['modules/minecraft/plugin/upload?name=../evil.jar', jar, 'Plugin name must be a .jar file name'],
    ['modules/minecraft/plugin/upload?name=notes.txt', jar, 'Plugin name must be a .jar file name'],
    ['modules/minecraft/plugin/upload', jar, 'Plugin name must be a .jar file name'],
    ['modules/minecraft/plugin/upload?name=Fake.jar', Buffer.from('not a jar'), "That file isn't a plugin .jar"],
    ['modules/minecraft/plugin/upload?name=Empty.jar', Buffer.alloc(0), "That file isn't a plugin .jar"],
  ]) {
    const refused = await f.upload(route, bytes);
    assert.equal(refused.status, 400, route);
    assert.equal(refused.data.error, message, route);
  }
  // Uploading without a session is refused before any of that runs.
  assert.equal((await f.upload('modules/minecraft/plugin/upload?name=Anon.jar', jar, false)).status, 401);
  // The server payload and the plugins list agree on what survived.
  const listed = (await f.request('modules/minecraft/server')).data;
  assert.deepEqual(listed.plugins.map(pl => pl.name), ['EssentialsX.jar', 'WorldEdit.jar', 'Uploaded.jar']);
  // Removing one answers with the deleted row and the remaining list.
  const removed = await f.request('modules/minecraft/plugin/delete', 'POST', {name: 'Uploaded.jar'});
  assert.equal(removed.status, 200);
  assert.deepEqual(removed.data.deleted, {name: 'Uploaded.jar', enabled: true, sizeBytes: jar.length});
  assert.deepEqual(removed.data.plugins.map(pl => pl.name), ['EssentialsX.jar', 'WorldEdit.jar']);
  assert.equal(removed.data.restart, true);
  // A disabled jar is found by its plain name and never asks for a restart.
  const disabled = await f.request('modules/minecraft/plugin/delete', 'POST', {name: 'WorldEdit.jar'});
  assert.equal(disabled.status, 200);
  assert.equal(disabled.data.deleted.enabled, false);
  assert.equal(disabled.data.restart, false);
  assert.deepEqual(disabled.data.plugins.map(pl => pl.name), ['EssentialsX.jar']);
  for (const [body, message] of [
    [{name: 'Missing.jar'}, 'Plugin not found: Missing.jar'],
    [{name: '../evil.jar'}, 'Plugin name must be a .jar file name'],
    [{name: 'notes.txt'}, 'Plugin name must be a .jar file name'],
    [{name: ''}, 'name must be text'],
    [{name: 42}, 'name must be text'],
  ]) {
    const refused = await f.request('modules/minecraft/plugin/delete', 'POST', body);
    assert.equal(refused.status, 400, JSON.stringify(body));
    assert.equal(refused.data.error, message, JSON.stringify(body));
  }
  // Without the module both routes answer 404, like the Dashboard.kt routes do.
  await f.request('modules/minecraft/remove', 'POST', {deleteData: true});
  await f.waitFor('modules', d => !d.apps.find(a => a.id === 'minecraft')?.installed);
  assert.equal((await f.upload('modules/minecraft/plugin/upload?name=Uploaded.jar', jar)).status, 404);
  assert.equal((await f.request('modules/minecraft/plugin/delete', 'POST', {name: 'Uploaded.jar'})).status, 404);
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

test('PostgreSQL keeps its generated password out of polled status and shares it with Engram Cloud', async t => {
  const f = await fixture(t);
  const route = 'modules/postgresql/connection';
  assert.equal((await f.request(route, 'GET', undefined, false)).status, 401);
  assert.equal((await f.request(route)).status, 404);
  assert.equal((await f.request('modules/postgresql/install', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  const db = (await f.request('modules')).data.apps.find(a => a.id === 'postgresql');
  assert.equal(db.hasConnection, true);
  assert.equal(db.openable, false);
  assert.equal(db.password, undefined);
  assert.deepEqual(db.services, ['postgresql-server']);
  const connection = await f.request(route);
  assert.equal(connection.status, 200);
  assert.equal(connection.headers.get('cache-control'), 'no-store');
  assert.deepEqual(connection.data, {port: 5432, username: 'postgres', password: 'mock-default-password'});

  // With the module installed and on, Engram Cloud runs no PostgreSQL daemon of its own.
  assert.equal((await f.request('modules/gentle-engram/install', 'POST')).status, 200);
  await f.waitFor('modules', d => d.apps.find(a => a.id === 'gentle-engram')?.state === 'running');
  const on = await f.request('modules/gentle-engram/cloud', 'POST', {enabled: true});
  assert.equal(on.status, 200);
  assert.equal(on.data.sharedPostgres, true);
  const engram = (await f.request('modules')).data.apps.find(a => a.id === 'gentle-engram');
  assert.deepEqual(engram.services, ['gentle-engram', 'gentle-engram-cloud']);

  // Pausing the shared module keeps Cloud on it (sticky), drops the Cloud daemon from supervision and
  // leaves the local engram serve on :7437 running instead of a card stuck on "stopped".
  assert.equal((await f.request('modules/postgresql/disable', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  const paused = (await f.request('modules')).data.apps.find(a => a.id === 'gentle-engram');
  assert.equal(paused.engramCloud.sharedPostgres, true, 'the shared database stays recorded while paused');
  assert.deepEqual(paused.services, ['gentle-engram']);
  assert.equal(paused.state, 'running');
  const cloud = await f.waitFor('modules', d => d.apps.find(a => a.id === 'gentle-engram')?.engramCloud.cloudState === 'stopped');
  assert.equal(cloud.apps.find(a => a.id === 'gentle-engram').engramCloud.postgresState, 'stopped');
  assert.equal(cloud.apps.find(a => a.id === 'postgresql').state, 'stopped');

  // Uninstalling it is a different answer: the server the Cloud database lived in is gone.
  assert.equal((await f.request('modules/postgresql/remove', 'POST', {})).status, 200);
  await f.waitFor('job', data => !data.running);
  const removed = await f.waitFor('modules', d => d.apps.find(a => a.id === 'gentle-engram')?.engramCloud.postgresState === 'uninstalled');
  const ge = removed.apps.find(a => a.id === 'gentle-engram');
  assert.equal(ge.engramCloud.sharedPostgres, true);
  assert.deepEqual(ge.services, ['gentle-engram']);
  assert.equal(ge.state, 'running');
});

test('generated module logins are masked in polled status and read on demand', async t => {
  const f = await fixture(t);
  const route = 'modules/adguard/notice';
  assert.equal((await f.request(route, 'GET', undefined, false)).status, 401);
  const polled = (await f.request('modules')).data.apps.find(a => a.id === 'adguard');
  assert.equal(polled.hasLoginNotice, true);
  assert.doesNotMatch(polled.notice, /hd7Tq2Lw/);
  assert.match(polled.notice, /\u2022{6}/);
  const overview = (await f.request('overview')).data.modules.apps.find(a => a.id === 'adguard');
  assert.doesNotMatch(JSON.stringify(overview), /hd7Tq2Lw/);
  const notice = await f.request(route);
  assert.equal(notice.status, 200);
  assert.equal(notice.headers.get('cache-control'), 'no-store');
  assert.match(notice.data.notice, /admin \/ hd7Tq2Lw/);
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

test('node-red keeps its connection credentials out of polled status and serves them with no-store', async t => {
  const f = await fixture(t);
  const route = 'modules/node-red/connection';
  assert.equal((await f.request(route, 'GET', undefined, false)).status, 401);
  assert.equal((await f.request(route)).status, 404);
  assert.equal((await f.request('modules/node-red/install', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  const mod = (await f.request('modules')).data.apps.find(a => a.id === 'node-red');
  assert.equal(mod.hasConnection, true);
  assert.equal(mod.openable, true);
  assert.equal(mod.password, undefined);
  const connection = await f.request(route);
  assert.equal(connection.status, 200);
  assert.equal(connection.headers.get('cache-control'), 'no-store');
  assert.deepEqual(connection.data, {port: 1880, username: 'admin', password: 'mock-default-password'});
});

test('fireshare keeps its connection credentials out of polled status and serves them with no-store', async t => {
  const f = await fixture(t);
  const route = 'modules/fireshare/connection';
  assert.equal((await f.request(route, 'GET', undefined, false)).status, 401);
  assert.equal((await f.request(route)).status, 404);
  assert.equal((await f.request('modules/fireshare/install', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  const mod = (await f.request('modules')).data.apps.find(a => a.id === 'fireshare');
  assert.equal(mod.hasConnection, true);
  assert.equal(mod.openable, true);
  assert.equal(mod.password, undefined);
  assert.equal(mod.storageLabel, 'Video library');
  const connection = await f.request(route);
  assert.equal(connection.status, 200);
  assert.equal(connection.headers.get('cache-control'), 'no-store');
  assert.deepEqual(connection.data, {port: 8010, username: 'admin', password: 'mock-default-password'});
});

test('romm runs as one card over five supervised processes', async t => {
  const f = await fixture(t);
  const before = (await f.request('modules')).data.apps.find(a => a.id === 'romm');
  assert.equal(before.installed, false);
  assert.equal(before.port, 8095);
  assert.equal(before.storageLabel, 'Game library');
  assert.equal((await f.request('modules/romm/connection')).status, 404);
  assert.equal((await f.request('modules/romm/install', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  await f.waitFor('modules', data => data.apps.find(a => a.id === 'romm')?.state === 'running');
  const mod = (await f.request('modules')).data.apps.find(a => a.id === 'romm');
  assert.deepEqual(mod.services, ['romm-db', 'romm-valkey', 'romm-api', 'romm-worker', 'romm-web']);
  assert.equal(mod.state, 'running');
  assert.equal(mod.hasConnection, false);
  assert.equal(mod.resources.ram, '450–800 MB');
});

test('opentubex-sync installs as one closed card without a web page or connection details', async t => {
  const f = await fixture(t);
  const before = (await f.request('modules')).data.apps.find(a => a.id === 'opentubex-sync');
  assert.equal(before.installed, false);
  assert.equal(before.port, 8180);
  assert.equal(before.openable, false);
  assert.equal((await f.request('modules/opentubex-sync/install', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  await f.waitFor('modules', data => data.apps.find(a => a.id === 'opentubex-sync')?.state === 'running');
  const mod = (await f.request('modules')).data.apps.find(a => a.id === 'opentubex-sync');
  assert.deepEqual(mod.services, ['opentubex-sync-server']);
  assert.equal(mod.hasConnection, false);
  assert.equal(mod.resources.ram, '20–40 MB');
});
test('ytptube installs as one card with a first-run notice and the downloads folder', async t => {
  const f = await fixture(t);
  const before = (await f.request('modules')).data.apps.find(a => a.id === 'ytptube');
  assert.equal(before.installed, false);
  assert.equal(before.port, 8480);
  assert.equal(before.openable, true);
  assert.equal((await f.request('modules/ytptube/install', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  await f.waitFor('modules', data => data.apps.find(a => a.id === 'ytptube')?.state === 'running');
  const mod = (await f.request('modules')).data.apps.find(a => a.id === 'ytptube');
  assert.deepEqual(mod.services, ['ytptube-server']);
  assert.equal(mod.setupNotice, true);
  assert.equal(mod.hasConnection, false);
  assert.equal(mod.resources.cpu, 'medium');
});

test('opencode installs as a closed card with a generated login and no Open button', async t => {
  const f = await fixture(t);
  const before = (await f.request('modules')).data.apps.find(a => a.id === 'opencode');
  assert.equal(before.installed, false);
  assert.equal(before.port, 4096);
  assert.equal(before.openable, false);
  assert.equal((await f.request('modules/opencode/install', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  await f.waitFor('modules', data => data.apps.find(a => a.id === 'opencode')?.state === 'running');
  const mod = (await f.request('modules')).data.apps.find(a => a.id === 'opencode');
  assert.equal(mod.hasConnection, true);
  assert.match(mod.description, /runs commands/);
});

test('brightbean runs as one card over three supervised processes and protects connection credentials', async t => {
  const f = await fixture(t);
  const route = 'modules/brightbean/connection';
  assert.equal((await f.request(route, 'GET', undefined, false)).status, 401);
  assert.equal((await f.request(route)).status, 404);
  assert.equal((await f.request('modules/brightbean/install', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  await f.waitFor('modules', data => data.apps.find(a => a.id === 'brightbean')?.state === 'running');
  const mod = (await f.request('modules')).data.apps.find(a => a.id === 'brightbean');
  assert.deepEqual(mod.services, ['brightbean-db', 'brightbean-server', 'brightbean-worker']);
  assert.equal(mod.state, 'running');
  assert.equal(mod.port, 8020);
  assert.equal(mod.hasConnection, true);
  assert.equal(mod.openable, true);
  assert.equal(mod.password, undefined);
  assert.equal(mod.storageLabel, 'Media library');
  const connection = await f.request(route);
  assert.equal(connection.status, 200);
  assert.equal(connection.headers.get('cache-control'), 'no-store');
  assert.deepEqual(connection.data, {port: 8020, username: 'admin@homedroid.local', password: 'mock-default-password'});
});
test('MongoDB installs as a closed card that serves its root login only on demand', async t => {
  const f = await fixture(t);
  const route = 'modules/mongodb/connection';
  const before = (await f.request('modules')).data.apps.find(a => a.id === 'mongodb');
  assert.equal(before.installed, false);
  assert.equal(before.port, 27017);
  assert.equal(before.openable, false);
  assert.equal((await f.request(route, 'GET', undefined, false)).status, 401);
  assert.equal((await f.request(route)).status, 404);
  assert.equal((await f.request('modules/mongodb/install', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  await f.waitFor('modules', data => data.apps.find(a => a.id === 'mongodb')?.state === 'running');
  const mod = (await f.request('modules')).data.apps.find(a => a.id === 'mongodb');
  assert.equal(mod.state, 'running');
  assert.equal(mod.openable, false);
  assert.equal(mod.hasConnection, true);
  assert.doesNotMatch(JSON.stringify((await f.request('modules')).data), /mock-default-password/);
  const connection = await f.request(route);
  assert.equal(connection.status, 200);
  assert.equal(connection.headers.get('cache-control'), 'no-store');
  assert.deepEqual(connection.data, {port: 27017, username: 'root', password: 'mock-default-password'});
});

test('mock serves a redacted plain-text diagnostics report as a download, for this phone and others', async t => {
  const {base, request} = await fixture(t);
  const get = async (route, auth = true) => fetch(`${base}/api/${route}`, {headers: auth ? {Authorization: 'Bearer demo'} : {}});
  assert.equal((await get('diagnostics', false)).status, 401);
  const res = await get('diagnostics');
  assert.equal(res.status, 200);
  assert.match(res.headers.get('content-type'), /^text\/plain; charset=utf-8/);
  assert.match(res.headers.get('content-disposition'), /^attachment; filename="homedroid-diagnostics-\d{8}-\d{6}\.txt"$/);
  assert.equal(res.headers.get('cache-control'), 'no-store');
  const text = await res.text();
  for (const heading of ['== App ==', '== Device ==', '== Server ==', '== Modules ==', '== Job ==', '== Services ==', '== Cloudflare solver log ==']) assert.ok(text.includes(heading), heading);
  assert.match(text, /^Homedroid diagnostics\nGenerated: \d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z\n/);
  assert.match(text, /-- sshd: running, 0 restarts --\n {2}\S/);
  assert.doesNotMatch(text, /Bearer demo|password=|rpc-secret/i);
  assert.match(text, /\nUptime: [^\n]+\nLogs: saved to storage\n/);
  await request('settings', 'POST', {memoryOnlyLogs: true});
  assert.match(await (await get('diagnostics')).text(), /\nLogs: memory only\n/);
  const {data: phones} = await request('cluster');
  const other = await get(`nodes/${phones.members[0].id}/diagnostics`);
  assert.equal(other.status, 200);
  assert.match(await other.text(), /^Homedroid diagnostics/);
});

test('module update shares the install progress job and rejects overlapping work', async t => {
  const f = await fixture(t);
  assert.equal((await f.request('modules/jellyfin/update', 'POST', {confirmAlpineMigration: true})).status, 200);
  const started = (await f.request('job')).data; assert.equal(started.running, true); assert.match(started.title, /Updating Jellyfin/);
  assert.equal((await f.request('modules/jellyfin/update', 'POST')).status, 409);
  const finished = await f.waitFor('job', data => !data.running);
  assert.ok(finished.log.includes('Done'));
  assert.ok(f.server.state.self.apps.find(a => a.def.id === 'jellyfin').updatedAt);
  assert.equal(f.server.state.self.apps.find(a => a.def.id === 'jellyfin').update.status, 'current');
  assert.equal((await f.request('modules/immich/update', 'POST')).status, 409);
});
test('the first apk update that moves Alpine is refused until confirmed, and the flag clears once it ran', async t => {
  const f = await fixture(t);
  const before = (await f.request('modules')).data.alpineMigration;
  assert.equal(before.pending, true);
  assert.equal(before.from, '3.24'); assert.equal(before.to, '3.25');
  assert.ok(before.apkApps.includes('adguard') && before.apkApps.includes('jellyfin'));
  assert.ok(!before.apkApps.includes('homeassistant'));
  assert.deepEqual(before.jumps, ['jellyfin', 'adguard', 'ffmpeg']);
  // Without the flag nothing starts, single or batch.
  const single = await f.request('modules/adguard/update', 'POST');
  assert.equal(single.status, 409); assert.match(single.data.error, /moves Alpine Linux to 3\.25/);
  assert.equal((await f.request('modules/update-all', 'POST', {})).status, 409);
  assert.equal((await f.request('modules/adguard/update', 'POST', {confirmAlpineMigration: false})).status, 409);
  assert.equal((await f.request('job')).data.running, false);
  assert.equal(f.server.state.self.alpineMigrationPending, true);
  // Confirmed: it runs, and the next status says nothing is pending.
  assert.equal((await f.request('modules/adguard/update', 'POST', {confirmAlpineMigration: true})).status, 200);
  const after = await f.waitFor('modules', data => !data.job.running);
  assert.equal(after.alpineMigration.pending, false);
  assert.deepEqual(after.alpineMigration.jumps, []);
  assert.equal((await f.request('modules/jellyfin/update', 'POST')).status, 200);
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

  const batch = await f.request('modules/update-all', 'POST', {confirmAlpineMigration: true});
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

test('Navidrome exposes its own music library and first-admin warning after install', async t => {
  const f = await fixture(t);
  assert.equal((await f.request('files/navidrome')).status, 404);
  assert.equal((await f.request('modules/navidrome/install', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  const app = (await f.request('modules')).data.apps.find(a => a.id === 'navidrome');
  assert.equal(app.port, 4533);
  assert.equal(app.setupNotice, true);
  assert.equal(app.storageLabel, 'Music library');
  assert.deepEqual(app.sharedWith, []);
  assert.deepEqual(app.services, ['navidrome-server']);
  assert.equal((await f.request('files/navidrome')).status, 200);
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
  await f.waitFor('job', data => !data.running);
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
  await f.waitFor('job', data => !data.running);
  const cleared = await find();
  assert.deepEqual(cleared.loginSetup, {pending: true, localOnly: true});
});

test('mock marks aria2 as not openable before and after install', async t => {
  const f = await fixture(t);
  const before = (await f.request('modules')).data.apps.find(a => a.id === 'aria2');
  assert.ok(before);
  assert.equal(before.installed, false);
  assert.equal(before.port, 6800);
  assert.equal(before.openable, false);
  assert.equal((await f.request('modules/aria2/install', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  const after = (await f.request('modules')).data.apps.find(a => a.id === 'aria2');
  assert.equal(after.installed, true);
  assert.equal(after.openable, false);
  assert.ok(['starting', 'running'].includes(after.state));
});

test('API tokens: made and revoked from a browser session, shown once, scoped, and never able to make more', async t => {
  const f = await fixture(t);
  const login = await f.request('login', 'POST', {password: 'demo'}, false);
  const cookie = login.headers.get('set-cookie').split(';')[0];
  const call = async (route, {method = 'GET', body, auth = {Cookie: cookie}} = {}) => {
    const res = await fetch(f.base + '/api/' + route, {method, headers: {...auth, 'X-Homedroid-Request': '1', ...(body ? {'Content-Type': 'application/json'} : {})}, body: body && JSON.stringify(body)});
    return {status: res.status, data: await res.json()};
  };
  assert.deepEqual((await call('tokens')).data.tokens, []);
  assert.equal((await call('tokens', {method: 'POST', body: {name: '', scope: 'read'}})).status, 400);
  assert.equal((await call('tokens', {method: 'POST', body: {name: 'x', scope: 'root'}})).status, 400);
  assert.equal((await call('tokens', {method: 'POST', body: {name: 'x', scope: 'read'}})).status, 400, 'no lifetime is not "never"');
  assert.equal((await call('tokens')).data.passwordUsed, 0);
  const old = await fetch(f.base + '/api/status', {headers: {Authorization: 'Bearer demo'}});
  assert.equal(old.status, 200, 'the password as a Bearer token still works');
  assert.equal(old.headers.get('deprecation'), 'true');
  assert.ok((await call('tokens')).data.passwordUsed > 0, 'and the dashboard says so');

  const made = await call('tokens', {method: 'POST', body: {name: 'grafana', scope: 'read', days: 30}});
  assert.equal(made.status, 200);
  assert.match(made.data.token, /^hdt_[A-Za-z0-9_-]{43}$/);
  const [listed] = made.data.tokens;
  assert.equal(listed.name, 'grafana'); assert.equal(listed.scope, 'read'); assert.ok(listed.expires > listed.created);
  assert.ok(!JSON.stringify((await call('tokens')).data).includes(made.data.token), 'never listed again');

  const read = {Authorization: 'Bearer ' + made.data.token};
  assert.equal((await call('status', {auth: read})).status, 200, 'a read token reads');
  assert.equal((await call('services/jellyfin/restart', {method: 'POST', auth: read})).status, 403, 'but changes nothing');
  assert.equal((await call('tokens', {auth: read})).status, 403);
  const admin = await call('tokens', {method: 'POST', body: {name: 'deploy bot', scope: 'admin', days: 0}});
  assert.equal(admin.data.tokens.find(x => x.name === 'deploy bot').expires, 0, 'never expires');
  const adminAuth = {Authorization: 'Bearer ' + admin.data.token};
  assert.equal((await call('tokens', {method: 'POST', body: {name: 'more', scope: 'admin'}, auth: adminAuth})).status, 403, "a token can't make tokens");
  assert.ok((await call('tokens')).data.tokens.find(x => x.name === 'grafana').lastUsed > 0, 'last use is shown');

  const left = await call(`tokens/${listed.id}`, {method: 'DELETE'});
  assert.deepEqual(left.data.tokens.map(x => x.name), ['deploy bot']);
  assert.equal((await call('status', {auth: read})).status, 401, 'a revoked token stops working');
  assert.equal((await call('tokens/nope', {method: 'DELETE'})).status, 404);
});

test('the dashboard shows API tokens in Settings: made once, copied, revoked', () => {
  const html = require('node:fs').readFileSync('app/src/main/assets/dashboard.html', 'utf8');
  assert.match(html, /<h2>API tokens<\/h2>[\s\S]*id="apiTokenForm"/);
  assert.match(html, /<option value="read">Read only<\/option><option value="admin">/);
  assert.match(html, /api\('tokens', \{local: true\}\)/, 'always this phone: tokens are managed where you are logged in');
  assert.match(html, /copyLine\(r\.token, 'Token copied'\)/, 'the new token is offered once to copy');
  assert.match(html, /async revokeApiToken\(b\) \{[\s\S]*?danger: true[\s\S]*?method: 'DELETE'/, 'revoking asks first');
  assert.match(html, /function renderSettings\(\) \{\r?\n  renderUpdate\(\);\r?\n  renderApiTokens\(\);/);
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

test('Tailscale login server: empty by default, saved normalized, bad values rejected', async t => {
  const f = await fixture(t);
  assert.equal((await f.request('tailscale')).data.loginServer, '');
  const ok = await f.request('tailscale', 'POST', {hostname: 'homedroid', loginServer: ' HTTPS://HS.Example.com:8443/ '});
  assert.equal(ok.status, 200);
  assert.equal((await f.request('tailscale')).data.loginServer, 'https://hs.example.com:8443');
  for (const bad of ['http://hs.example.com', 'hs.example.com', 'https://u:p@hs.example.com', 'https://hs.example.com/?a=1', 'https://hs.example.com/#x', 'https://', 'https://hs.example.com:99999', 'https://' + 'a'.repeat(260) + '.com']) {
    const r = await f.request('tailscale', 'POST', {loginServer: bad});
    assert.equal(r.status, 400, bad);
  }
  assert.equal((await f.request('tailscale')).data.loginServer, 'https://hs.example.com:8443', 'a rejected value changes nothing');
  assert.equal((await f.request('tailscale', 'POST', {hostname: 'homedroid', loginServer: ''})).status, 200);
  assert.equal((await f.request('tailscale')).data.loginServer, '');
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

test('mock surfaces transient stopping state while a disabled service exits without disturbing siblings', async t => {
  const f = await fixture(t);
  const res = await f.request('modules/jellyfin/disable', 'POST');
  assert.equal(res.status, 200);

  const midMods = (await f.request('modules')).data;
  const jfMid = midMods.apps.find(a => a.id === 'jellyfin');
  assert.equal(jfMid.enabled, false);
  assert.equal(jfMid.state, 'stopping');

  const midSvcs = (await f.request('services')).data;
  assert.equal(midSvcs.find(s => s.name === 'jellyfin')?.state, 'stopping');
  assert.equal(midSvcs.find(s => s.name === 'sshd')?.state, 'running');

  const stoppedMods = await f.waitFor('modules', d => d.apps.find(a => a.id === 'jellyfin')?.state === 'stopped');
  assert.equal(stoppedMods.apps.find(a => a.id === 'jellyfin')?.enabled, false);
  const stoppedSvcs = (await f.request('services')).data;
  assert.equal(stoppedSvcs.find(s => s.name === 'jellyfin'), undefined);

  assert.equal((await f.request('modules/jellyfin/enable', 'POST')).status, 200);
  const reEnabled = (await f.request('modules')).data.apps.find(a => a.id === 'jellyfin');
  assert.equal(reEnabled.enabled, true);
  assert.ok(['starting', 'running'].includes(reEnabled.state));
});

test('mock keeps mail and repeater startup states observable with scaled delays', async t => {
  const f = await fixture(t);
  const readyMail = await f.request('mail/_mock', 'POST', {phase: 'ready'});
  assert.equal(readyMail.data.phase, 'ready');
  const setup = await f.request('mail/setup', 'POST', readyMail.data.setup);
  assert.equal(setup.data.phase, 'starting');
  assert.equal((await f.waitFor('mail', data => data.phase === 'ready')).state, 'running');

  const starting = await f.request('repeater', 'POST', {enabled: true});
  assert.equal(starting.data.state, 'starting');
  assert.equal((await f.waitFor('repeater', data => data.state === 'running')).enabled, true);
});

test('the Tailscale mock reports another VPN app holding a tailnet address, logged out or in', () => {
  const F = require('./dashboard-mock/fixtures.cjs');
  const phone = (loggedOut, vpnConflict) => ({core: {tailscale: true}, tailscale: {hostname: 'homedroid', serve: 'off', appRoutes: {}, loggedOut, vpnConflict}, apps: []});
  assert.deepEqual(F.tailscaleJson(phone(true, true)).status.vpnConflict, {address: '100.90.80.70', key: 'conflictLoggedOut'});
  assert.deepEqual(F.tailscaleJson(phone(false, true)).status.vpnConflict, {address: '100.90.80.70', key: 'conflictLoggedIn'});
  assert.equal(F.tailscaleJson(phone(false, false)).status.vpnConflict, undefined);
});

test('start order: modules list shows catalog and user "start after"; saving validates ids, self, installs and cycles', async t => {
  const f = await fixture(t);
  const app = async id => (await f.request('modules')).data.apps.find(a => a.id === id);
  const ha = await app('homeassistant');
  assert.deepEqual(ha.startAfterCatalog, ['mosquitto']);
  assert.deepEqual(ha.startAfterUser, []);
  assert.equal((await f.request('modules/homeassistant/start-after', 'POST', {after: ['jellyfin', 'jellyfin']})).status, 200);
  assert.deepEqual((await app('homeassistant')).startAfterUser, ['jellyfin']);
  const bad = (id, body) => f.request(`modules/${id}/start-after`, 'POST', body);
  assert.equal((await bad('homeassistant', {after: ['homeassistant']})).status, 400);
  assert.equal((await bad('homeassistant', {after: ['nope']})).status, 400);
  assert.equal((await bad('homeassistant', {})).status, 400);
  assert.equal((await bad('mosquitto', {after: []})).status, 409); // not installed on this phone
  // Jellyfin cannot now start after Home Assistant: it would wait for the module that waits for it.
  const cycle = await bad('jellyfin', {after: ['homeassistant']});
  assert.equal(cycle.status, 400);
  assert.match(JSON.stringify(cycle.data), /already starts after/);
  assert.equal((await bad('homeassistant', {after: []})).status, 200);
  assert.deepEqual((await app('homeassistant')).startAfterUser, []);
});

test('mock supports openmausbot pairing code generation and status exposure', async t => {
  const f = await fixture(t);
  const find = async () => (await f.request('modules')).data.apps.find(a => a.id === 'openmausbot');
  assert.equal((await f.request('modules/openmausbot/pair', 'POST', {})).status, 409);
  assert.equal((await f.request('modules/openmausbot/install', 'POST')).status, 200);
  await f.waitFor('job', data => !data.running);
  const installed = await f.waitFor('modules', d => d.apps.find(a => a.id === 'openmausbot')?.state === 'running');
  const before = installed.apps.find(a => a.id === 'openmausbot');
  assert.equal(before.openmausbot.pairedCount, 0);
  assert.equal(before.openmausbot.needsPair, true);
  assert.equal(before.openmausbot.code, undefined);

  const pair = await f.request('modules/openmausbot/pair', 'POST', {});
  assert.equal(pair.status, 200);
  assert.match(pair.data.code, /^[A-Z0-9]{4}-[A-Z0-9]{4}$/);
  assert.ok(pair.data.expiresAt > Date.now());
  assert.ok(pair.data.remainingSec > 0);
  assert.match(pair.data.url, /\/pair#code=/);

  const after = await find();
  assert.equal(after.openmausbot.code, pair.data.code);
});

test('installing gentle-shell auto-installs gentle-engram; removing gentle-shell leaves it', async t => {
  const f = await fixture(t);
  const mod = async id => (await f.request('modules')).data.apps.find(a => a.id === id);
  assert.equal((await mod('gentle-engram')).installed, false);
  assert.equal((await mod('gentle-shell')).installed, false);
  assert.equal((await f.request('modules/gentle-shell/install', 'POST')).status, 200);
  await f.waitFor('job', d => !d.running);
  assert.equal((await mod('gentle-shell')).installed, true);
  assert.equal((await mod('gentle-engram')).installed, true);
  assert.equal((await f.request('modules/gentle-shell/remove', 'POST', {deleteData: true})).status, 200);
  await f.waitFor('job', d => !d.running);
  assert.equal((await mod('gentle-shell')).installed, false);
  assert.equal((await mod('gentle-engram')).installed, true);
});

test('T3 Code: each switch turns one way in on or off, and pairing needs Tailscale', async t => {
  const f = await fixture(t);
  const post = (path, body) => f.request('modules/t3code/' + path, 'POST', body);
  assert.equal((await post('tailscale', {enabled: true})).status, 409, 'not installed');
  assert.equal((await f.request('modules/t3code/install', 'POST')).status, 200);
  await f.waitFor('job', d => !d.running);
  await f.waitFor('modules', d => d.apps.find(a => a.id === 't3code')?.state === 'running');
  const state = async () => (await f.request('modules')).data.apps.find(a => a.id === 't3code').t3code;
  const flags = s => [s.tailscaleOn, s.pushOn, s.connectOn, s.agentToolsOn];
  assert.deepEqual(flags(await state()), [false, false, false, false], 'everything is off after installing');
  assert.equal((await state()).tailscaleUrl, undefined);
  assert.equal((await post('pair', {})).status, 409);
  for (const name of ['tailscale', 'push', 'connect', 'agent-tools']) assert.equal((await post(name, {enabled: 'yes'})).status, 400, name);

  const on = await post('tailscale', {enabled: true});
  assert.equal(on.status, 200); assert.match(on.data.tailscaleUrl, /^https:\/\/.*:3773$/);
  assert.equal((await f.request('tailscale')).data.proxy, true, 'enabling T3 Code Tailscale turns on the local tailnet proxy');
  const pair = await post('pair', {});
  assert.match(pair.data.pairToken, /^[A-Z0-9]{12}$/); assert.match(pair.data.pairUrl, /:3773\/pair#token=/);

  const push = await post('push', {enabled: true});
  assert.match(push.data.publishAuthUrl, /^https:\/\//); assert.equal(push.data.pushOn, true);
  assert.equal((await post('push', {enabled: false})).data.publishAuthUrl, undefined);

  for (const bad of ['', 'bad-email', '--help@example.com', 'a@b.com;id', 'a@b.com\nfoo', 'a@.example.com', 'a@foo..bar.com', `${'a'.repeat(244)}@example.com`]) {
    assert.equal((await post('connect', {enabled: true, email: bad})).status, 400, bad);
  }
  const link = await post('connect', {enabled: true, email: 'dev@example.com'});
  assert.match(link.data.requestCode, /^[A-Z0-9]{4}-[A-Z0-9]{4}$/);
  assert.deepEqual(flags(await state()), [true, false, true, false]);
  assert.equal((await post('push', {enabled: true})).status, 502);
  const toolsOn = await post('agent-tools', {enabled: true});
  assert.equal(toolsOn.status, 200);
  assert.equal(toolsOn.data.agentToolsOn, true);
  assert.equal(toolsOn.data.agentToolsState, 'ready');
  assert.deepEqual(flags(await state()), [true, false, true, true]);
  const toolsOff = await post('agent-tools', {enabled: false});
  assert.equal(toolsOff.status, 200);
  assert.equal(toolsOff.data.agentToolsOn, false);
  assert.equal(toolsOff.data.agentToolsState, undefined);
  assert.deepEqual(flags((await post('connect', {enabled: false})).data), [true, false, false, false]);
  assert.deepEqual(flags((await post('tailscale', {enabled: false})).data), [false, false, false, false]);
});

test('the Homedroid login of a gated module can be turned off and on; others have none', async t => {
  const f = await fixture(t);
  const find = async id => (await f.request('modules')).data.apps.find(a => a.id === id);
  await f.request('modules/syncthing/install', 'POST');
  while ((await f.request('job')).data.running) await new Promise(r => setTimeout(r, 20));
  assert.deepEqual((await find('syncthing')).gate, {enabled: true, ungated: false});
  assert.equal((await f.request('modules/syncthing/gate-off', 'POST')).status, 200);
  assert.equal((await find('syncthing')).gate.enabled, false);
  assert.equal((await f.request('modules/syncthing/gate-on', 'POST')).status, 200);
  assert.equal((await find('syncthing')).gate.enabled, true);
  assert.equal((await f.request('modules/jellyfin/gate-off', 'POST')).status, 404);
  assert.equal((await f.request('modules/stalwart/gate-off', 'POST')).status, 404, 'the mail server keeps its own login only');
});

test('Gentle Engram Cloud: settings, Tailscale route, on-demand credentials, rotation, enroll, and viewer redaction', async t => {
  const f = await fixture(t);
  const mod = async () => (await f.request('modules')).data.apps.find(a => a.id === 'gentle-engram');
  assert.equal((await f.request('modules/gentle-engram/cloud', 'POST', {enabled: true})).status, 404, 'not installed');

  assert.equal((await f.request('modules/gentle-engram/install', 'POST')).status, 200);
  await f.waitFor('job', d => !d.running);
  await f.waitFor('modules', d => d.apps.find(a => a.id === 'gentle-engram')?.state === 'running');

  const initial = await mod();
  assert.deepEqual(initial.services, ['gentle-engram']);
  assert.equal(initial.engramCloud.enabled, false);
  assert.equal(initial.engramCloud.cloudToken, undefined);
  assert.equal((await f.request('modules/gentle-engram/cloud/credentials')).status, 409);

  // Reject unsafe project names and phone autosync without Tailscale HTTPS
  assert.equal((await f.request('modules/gentle-engram/cloud', 'POST', {enabled: true, allowedProjects: 'bad;rm'})).status, 400);
  assert.equal((await f.request('modules/gentle-engram/cloud', 'POST', {enabled: true, allowedProjects: '*,a'})).status, 400);
  assert.equal((await f.request('modules/gentle-engram/cloud', 'POST', {enabled: true, tailscaleOn: false, localAutosync: true})).status, 400);

  // Enable Engram Cloud with Tailscale and custom project list
  const on = await f.request('modules/gentle-engram/cloud', 'POST', {
    enabled: true,
    tailscaleOn: true,
    allowedProjects: 'test-sync, homedroid',
    localAutosync: false,
  });
  assert.equal(on.status, 200);
  assert.equal(on.data.enabled, true);
  assert.equal(on.data.tailscaleOn, true);
  assert.equal(on.data.allowedProjects, 'test-sync,homedroid');
  assert.match(on.data.tailscaleUrl, /^https:\/\/.*:18080$/);
  assert.match(on.data.dashboardUrl, /^https:\/\/.*:18080\/dashboard$/);
  assert.equal(on.data.cloudToken, undefined, 'polled status never includes tokens');

  const afterOn = await mod();
  assert.deepEqual(afterOn.services, ['gentle-engram', 'gentle-engram-postgres', 'gentle-engram-cloud']);
  assert.equal(afterOn.engramCloud.cloudToken, undefined);

  // On-demand credentials
  const creds = await f.request('modules/gentle-engram/cloud/credentials');
  assert.equal(creds.status, 200);
  assert.equal(creds.headers.get('cache-control'), 'no-store');
  assert.equal(creds.data.serverUrl, on.data.tailscaleUrl);
  assert.equal(creds.data.sampleProject, 'test-sync');
  assert.ok(creds.data.cloudToken.length >= 32);
  assert.ok(creds.data.adminToken.length >= 32);
  assert.match(creds.data.cliSetup, /engram cloud enroll 'test-sync'/);

  // Rotate sync token keeps admin token unless rotateAdmin=true
  const rot = await f.request('modules/gentle-engram/cloud/rotate', 'POST', {rotateAdmin: false});
  assert.equal(rot.status, 200);
  assert.notEqual(rot.data.cloudToken, creds.data.cloudToken);
  assert.equal(rot.data.adminToken, creds.data.adminToken);

  // Local project enroll validates input
  assert.equal((await f.request('modules/gentle-engram/cloud/enroll', 'POST', {project: '*'})).status, 400);
  const enrolled = await f.request('modules/gentle-engram/cloud/enroll', 'POST', {project: 'test-sync'});
  assert.equal(enrolled.status, 200);
  assert.equal(enrolled.data.project, 'test-sync');

  // Tailscale settings can also inspect/toggle Engram Cloud (tailnet only; funnel is refused)
  const tsBefore = (await f.request('tailscale')).data;
  assert.equal(tsBefore.appRoutes['gentle-engram-cloud'], 'tailnet');
  assert.ok(tsBefore.status.routes.some(r => r.app === 'gentle-engram-cloud' && r.listen === 18080));
  assert.equal((await f.request('tailscale', 'POST', {appRoutes: {'gentle-engram-cloud': 'funnel'}})).status, 400);
  assert.equal((await f.request('tailscale', 'POST', {appRoutes: {'gentle-engram-cloud': 'off'}})).status, 200);
  assert.equal((await mod()).engramCloud.tailscaleOn, false);
  assert.equal((await f.request('tailscale', 'POST', {appRoutes: {'gentle-engram-cloud': 'tailnet'}})).status, 200);
  assert.equal((await mod()).engramCloud.tailscaleOn, true);

  // Turn off Engram Cloud removes Tailscale route and restores single service list
  const off = await f.request('modules/gentle-engram/cloud', 'POST', {enabled: false});
  assert.equal(off.status, 200);
  assert.equal(off.data.enabled, false);
  assert.equal(off.data.tailscaleOn, false);
  assert.deepEqual((await mod()).services, ['gentle-engram']);
});

test('the panic stop flag is marked per module and comes back in the module list', async t => {
  const f = await fixture(t);
  const find = async id => (await f.request('modules')).data.apps.find(a => a.id === id);
  assert.equal((await find('jellyfin')).panicStop, false); // off by default
  assert.equal((await f.request('modules/jellyfin/panic-stop', 'POST', {on: true})).status, 200);
  assert.equal((await find('jellyfin')).panicStop, true); // marked
  assert.equal((await f.request('modules/jellyfin/panic-stop', 'POST', {on: false})).status, 200);
  assert.equal((await find('jellyfin')).panicStop, false); // unmarked
  assert.equal((await f.request('modules/nope/panic-stop', 'POST', {on: true})).status, 404); // unknown module
});
