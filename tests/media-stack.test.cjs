// Run with node --test tests/media-stack.test.cjs. Needs sh, curl and jq.
// Runs the real media-stack helper against fake Radarr, Sonarr, Prowlarr, qBittorrent, aria2 and Seerr
// servers on their usual loopback ports, with its files in a temporary folder.
const {test, before, after} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const {spawn, spawnSync} = require('node:child_process');

const SCRIPT = path.resolve('app/src/main/assets/media-stack.sh');
const WINDOWS = process.platform === 'win32';

// The tests that run the helper need sh and these commands (flock and sleep as on Alpine; a full
// Git for Windows has them, trimmed portable copies may not). Without them they are skipped, not
// failed: a missing flock would otherwise make every pass quietly do nothing.
const TOOLS = ['curl', 'jq', 'flock', 'sleep', 'sed'];
function missingTools() {
  const r = spawnSync('sh', ['-c', `for t in ${TOOLS.join(' ')}; do command -v "$t" >/dev/null || echo "$t"; done`], {encoding: 'utf8'});
  if (r.error || r.status !== 0) return 'sh';
  return r.stdout.split(/\s+/).filter(Boolean).join(', ');
}
const MISSING = missingTools();
// CI must run them: there a missing tool fails instead of skipping.
const SKIP = MISSING && !process.env.CI ? `needs ${MISSING} on PATH` : false;
/** A test that runs the real helper script. */
const integration = (name, fn) => test(name, {skip: SKIP}, fn);
const catalog = JSON.parse(fs.readFileSync('app/src/main/assets/apps.json', 'utf8'));
const script = fs.readFileSync(SCRIPT, 'utf8');

const KEYS = {radarr: 'r'.repeat(32), sonarr: 's'.repeat(32), prowlarr: 'p'.repeat(32), seerr: 'e'.repeat(32)};
const field = (name, value = '') => ({name, value});
// Shaped like the real schema endpoints: a list of providers with their default fields.
const SCHEMAS = {
  proxy: [
    {implementation: 'Http', name: '', tags: [], fields: [field('host'), field('port', 8080)]},
    {implementation: 'FlareSolverr', name: '', tags: [], fields: [field('host', 'http://localhost:8191/'), field('requestTimeout', 60)]},
  ],
  qbt: cat => [
    {implementation: 'Transmission', name: '', fields: [field('host', 'localhost'), field('port', 9091)]},
    {implementation: 'QBittorrent', name: '', enable: false, protocol: 'torrent', priority: 1, tags: [],
      fields: [field('host', 'localhost'), field('port', 8080), field('useSsl', false), field('urlBase'),
        field('username'), field('password'), field(cat, 'default'), field('initialState', 0)]},
    {implementation: 'Aria2', name: '', enable: false, protocol: 'torrent', priority: 1, tags: [],
      fields: [field('host', 'localhost'), field('port', 6800), field('rpcPath', '/rpc'), field('useSsl', false),
        field('secretToken'), field('directory')]},
  ],
  apps: [
    {implementation: 'Radarr', name: '', syncLevel: 'addOnly', tags: [], fields: [field('prowlarrUrl'), field('baseUrl'), field('apiKey'), field('syncCategories', [2000])]},
    {implementation: 'Sonarr', name: '', syncLevel: 'addOnly', tags: [], fields: [field('prowlarrUrl'), field('baseUrl'), field('apiKey'), field('syncCategories', [5000])]},
  ],
};

function arr(app, ver, category, store) {
  return (req, body, raw) => {
    if (req.url === '/login' && req.method === 'POST') {
      const form = new URLSearchParams(raw);
      store.logins = (store.logins || 0) + 1;
      const ok = form.get('username') === 'sonarr' && !!store.generatedPassword && form.get('password') === store.generatedPassword;
      return [302, '', {Location: ok ? '/' : '/login?returnUrl=&loginFailed=true'}];
    }
    if (req.headers['x-api-key'] !== KEYS[app]) return [401, {}];
    const p = req.url.replace(`/api/${ver}`, '');
    const list = p.split('?')[0];
    if (list === '/config/host/1') {
      if (req.method === 'PUT') {
        store.host = body;
        store.hostWrites = (store.hostWrites || 0) + 1;
        return [202, {}];
      }
      return [200, store.host || {}];
    }
    if (p === '/system/status') return [200, {version: '1'}];
    if (p === '/downloadclient/schema') return [200, SCHEMAS.qbt(category)];
    if (p === '/applications/schema') return [200, SCHEMAS.apps];
    if (p === '/indexerproxy/schema') return [200, SCHEMAS.proxy];
    if (list === '/tag') {
      store['/tag'] ??= [];
      if (req.method === 'GET') return [200, store['/tag']];
      const tag = {id: store['/tag'].length + 7, label: body.label};
      store['/tag'].push(tag);
      return [201, tag];
    }
    if (list === '/indexer' && req.method === 'GET') return [200, store.indexers ?? []];
    if (list === '/indexer/bulk' && req.method === 'PUT') {
      store.bulkCalls = (store.bulkCalls || 0) + 1;
      store.lastBulk = body;
      for (const i of store.indexers ?? []) if (body.ids.includes(i.id) && body.applyTags === 'add') i.tags = [...new Set([...(i.tags || []), ...body.tags])];
      return [202, []];
    }
    if (p === '/qualityprofile') return [200, [{id: 1, name: 'Any'}, {id: 4, name: 'HD-1080p'}]];
    if (['/downloadclient', '/rootfolder', '/applications', '/indexerproxy'].includes(list)) {
      store[list] ??= [];
      if (req.method === 'GET') return [200, store[list]];
      store[list].push({...body, id: store[list].length + 1, query: p.split('?')[1] || ''});
      return [201, body];
    }
    const m = /^\/downloadclient\/(\d+)$/.exec(list);
    if (m && req.method === 'PUT') {
      const i = (store['/downloadclient'] ?? []).findIndex(c => c.id === Number(m[1]));
      if (i < 0) return [404, {}];
      store['/downloadclient'][i] = {...body, query: p.split('?')[1] || ''};
      return [202, body];
    }
    return [404, {}];
  };
}

let root, servers = [], seerrDown = false, aria2Calls = 0;
const ARIA2_SECRET = 'a'.repeat(32);
const QBT_PASSWORD = 'Zk3 p&Q+9%mx';
const qbtLogins = [];
const stores = {radarr: {}, sonarr: {}, prowlarr: {}, seerr: {radarr: [], sonarr: []}};

function serve(port, handler) {
  return new Promise((resolve, reject) => {
    const s = http.createServer((req, res) => {
      let data = '';
      req.on('data', c => data += c);
      req.on('end', () => {
        let json = null;
        try { json = data ? JSON.parse(data) : null; } catch {}
        const [status, out, headers] = handler(req, json, data);
        res.writeHead(status, {'Content-Type': typeof out === 'string' ? 'text/plain' : 'application/json', ...(headers || {})});
        res.end(typeof out === 'string' ? out : JSON.stringify(out));
      });
    });
    s.on('error', reject);
    s.listen(port, '127.0.0.1', () => { servers.push(s); resolve(); });
  });
}

// Every step of the helper starts a process; on Windows (MSYS) that costs 100-300 ms each, so
// time limits for a run that must finish its work are stretched there.
const SLOW = WINDOWS ? 4 : 1;

// Runs still going (seerr-link keeps running on purpose), stopped when the file ends.
const live = new Set();

function run(args, ms = 20000 * SLOW) {
  return new Promise(resolve => {
    // MSYS (Git for Windows) rewrites arguments like /media/Movies into C:/Program Files/Git/… when
    // the script hands them to native programs such as jq.exe. Only /media is excluded: /dev/null
    // must still become NUL for the native curl.exe. Ignored everywhere but MSYS.
    const env = {...process.env, MEDIA_STACK_ROOT: root, MSYS2_ARG_CONV_EXCL: '/media'};
    // Its own process group, so a kill also stops the helper's background loops and sleeps.
    // On Linux and macOS that is `detached` and a negative PID. On Windows MSYS already puts the
    // script in its own group, but under an MSYS PID, which the script prints first; Windows' own
    // taskkill /T misses MSYS children, and a leftover `sleep 3600` held the output open for an hour.
    const child = WINDOWS
      ? spawn('sh', ['-c', 'echo "@@pid $$" >&2; exec sh "$0" "$@"', SCRIPT, ...args], {env})
      : spawn('sh', [SCRIPT, ...args], {env, detached: true});
    let out = '', msysPid = null, done = false;
    child.stdout.on('data', d => out += d);
    child.stderr.on('data', d => {
      out += d;
      if (!msysPid) out = out.replace(/^@@pid (\d+)\r?\n/m, (_, pid) => { msysPid = pid; return ''; });
    });
    const kill = () => {
      if (!WINDOWS) { try { process.kill(-child.pid, 'SIGKILL'); } catch { child.kill('SIGKILL'); } return; }
      if (msysPid) spawnSync('sh', ['-c', `kill -9 -- -${msysPid} 2>/dev/null`]);
      spawnSync('taskkill', ['/pid', String(child.pid), '/T', '/F']);
    };
    const finish = code => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      live.delete(kill);
      resolve({code, out});
    };
    live.add(kill);
    const timer = setTimeout(kill, ms);
    child.on('close', finish);
    // Something the script left behind may still hold its output open; don't wait on that.
    child.on('exit', code => setTimeout(() => {
      if (done) return;
      kill();
      child.stdout.destroy();
      child.stderr.destroy();
      finish(code);
    }, 1000).unref());
  });
}

function install(app, title) {
  fs.mkdirSync(path.join(root, 'opt', title), {recursive: true});
  fs.writeFileSync(path.join(root, 'opt', title, title), '#!/bin/sh\n', {mode: 0o755});
  fs.writeFileSync(path.join(root, 'opt', title, `${title}.dll`), '');
  fs.mkdirSync(path.join(root, 'var/lib', app), {recursive: true});
  fs.writeFileSync(path.join(root, 'var/lib', app, 'config.xml'), `<Config>\n  <Port>1</Port>\n  <ApiKey>${KEYS[app]}</ApiKey>\n</Config>\n`);
}

before(async () => {
  root = fs.mkdtempSync(path.join(os.tmpdir(), 'media-stack-'));
  for (const bin of ['qbittorrent-nox', 'jellyfin']) {
    fs.mkdirSync(path.join(root, 'usr/bin'), {recursive: true});
    fs.writeFileSync(path.join(root, 'usr/bin', bin), '#!/bin/sh\n', {mode: 0o755});
  }
  install('radarr', 'Radarr');
  install('sonarr', 'Sonarr');
  install('prowlarr', 'Prowlarr');
  await serve(7878, arr('radarr', 'v3', 'movieCategory', stores.radarr));
  await serve(8989, arr('sonarr', 'v3', 'tvCategory', stores.sonarr));
  await serve(9696, arr('prowlarr', 'v1', 'category', stores.prowlarr));
  // qBittorrent's Web UI: everything, this phone included, must log in first.
  fs.mkdirSync(path.join(root, 'var/lib/qbittorrent'), {recursive: true});
  fs.writeFileSync(path.join(root, 'var/lib/qbittorrent/.homedroid-webui'), QBT_PASSWORD);
  await serve(8081, (req, body, raw) => {
    if (req.url !== '/api/v2/auth/login' || req.method !== 'POST') return [403, 'Forbidden'];
    const form = new URLSearchParams(raw);
    qbtLogins.push(Object.fromEntries(form));
    return [200, form.get('username') === 'admin' && form.get('password') === QBT_PASSWORD ? 'Ok.' : 'Fails.'];
  });
  // aria2's JSON-RPC: answers only with the secret from its config file.
  await serve(6800, (req, body) => {
    aria2Calls++;
    if (req.url !== '/jsonrpc' || body?.method !== 'aria2.getVersion') return [404, {}];
    if (body.params?.[0] !== `token:${ARIA2_SECRET}`) return [400, {error: {code: 1, message: 'Unauthorized'}}];
    return [200, {id: body.id, jsonrpc: '2.0', result: {version: '1.37.0'}}];
  });
  await serve(5055, (req, body) => {
    if (req.url === '/api/v1/settings/public') return [200, {initialized: true}];
    if (seerrDown) return [500, {message: 'database is locked'}];
    if (req.headers['x-api-key'] !== KEYS.seerr) return [403, {}];
    const kind = req.url.replace('/api/v1/settings/', '');
    if (!(kind in stores.seerr)) return [404, {}];
    if (req.method === 'GET') return [200, stores.seerr[kind]];
    stores.seerr[kind].push(body);
    return [200, body];
  });
});

after(() => {
  for (const kill of live) kill();
  for (const s of servers) s.close();
  fs.rmSync(root, {recursive: true, force: true});
});

const fieldOf = (item, name) => item.fields.find(f => f.name === name)?.value;

integration('link connects Radarr and Sonarr to qBittorrent and their library folders', async () => {
  const {code, out} = await run(['link']);
  assert.equal(code, 0, out);
  for (const [app, cat, value, folder] of [['radarr', 'movieCategory', 'radarr', '/media/Movies'], ['sonarr', 'tvCategory', 'tv-sonarr', '/media/Shows']]) {
    const [client] = stores[app]['/downloadclient'];
    assert.equal(client.implementation, 'QBittorrent');
    assert.equal(client.name, 'qBittorrent');
    assert.equal(client.enable, true);
    assert.equal(client.query, 'forceSave=true');
    assert.equal(fieldOf(client, 'host'), '127.0.0.1');
    assert.equal(fieldOf(client, 'port'), 8081);
    assert.equal(fieldOf(client, 'username'), 'admin', 'qBittorrent no longer lets this phone in without a login');
    assert.equal(fieldOf(client, 'password'), QBT_PASSWORD);
    assert.equal(fieldOf(client, cat), value);
    assert.equal(fieldOf(client, 'initialState'), 0, 'fields the helper does not set keep their defaults');
    assert.deepEqual(stores[app]['/rootfolder'].map(r => r.path), [folder]);
    assert.ok(fs.existsSync(path.join(root, folder)), `${folder} is created`);
  }
});

integration('link gives Prowlarr both apps with their API keys and full sync', async () => {
  const apps = stores.prowlarr['/applications'];
  assert.deepEqual(apps.map(a => a.name), ['Radarr', 'Sonarr']);
  for (const [a, port, app] of [[apps[0], 7878, 'radarr'], [apps[1], 8989, 'sonarr']]) {
    assert.equal(a.syncLevel, 'fullSync');
    assert.equal(fieldOf(a, 'prowlarrUrl'), 'http://127.0.0.1:9696');
    assert.equal(fieldOf(a, 'baseUrl'), `http://127.0.0.1:${port}`);
    assert.equal(fieldOf(a, 'apiKey'), KEYS[app]);
  }
  assert.equal(fieldOf(stores.prowlarr['/downloadclient'][0], 'category'), 'prowlarr');
});

integration('link adds Movies and Shows libraries to Jellyfin', () => {
  for (const [name, type] of [['Movies', 'movies'], ['Shows', 'tvshows']]) {
    const dir = path.join(root, 'var/lib/jellyfin/root/default', name);
    assert.equal(fs.readFileSync(path.join(dir, `${name}.mblink`), 'utf8'), `/media/${name}`);
    assert.ok(fs.existsSync(path.join(dir, `${type}.collection`)));
    assert.match(fs.readFileSync(path.join(dir, 'options.xml'), 'utf8'), new RegExp(`<Path>/media/${name}</Path>`));
  }
});

integration('adding Jellyfin libraries waits for a pass that is already running', async () => {
  const lock = path.join(root, 'var/lib/.media-stack.lock');
  const holder = spawn('sh', ['-c', 'exec 9>"$1"; flock 9 && echo held && read _', 'sh', lock]);
  await new Promise(resolve => holder.stdout.once('data', resolve));
  let done = false;
  const pass = run(['libraries']).then(r => { done = true; return r; });
  await new Promise(resolve => setTimeout(resolve, 500));
  const early = done;
  holder.stdin.end('\n');
  assert.equal((await pass).code, 0);
  assert.equal(early, false, 'libraries ran while another pass held the lock');
});

integration('running link again changes nothing, and removed connections stay removed', async () => {
  stores.radarr['/rootfolder'].length = 0; // the user deleted Radarr's root folder
  stores.prowlarr['/applications'].pop(); // and Sonarr in Prowlarr
  const before = JSON.stringify([stores.radarr, stores.sonarr, stores.prowlarr]);
  fs.rmSync(path.join(root, 'var/lib/jellyfin/root/default/Shows'), {recursive: true});
  const {code} = await run(['link']);
  assert.equal(code, 0);
  assert.equal(JSON.stringify([stores.radarr, stores.sonarr, stores.prowlarr]), before);
  assert.ok(!fs.existsSync(path.join(root, 'var/lib/jellyfin/root/default/Shows')), 'a library removed in Jellyfin is not recreated');
});

integration('passes started at the same moment add each connection once', async () => {
  for (const app of ['radarr', 'sonarr', 'prowlarr']) {
    for (const k of Object.keys(stores[app])) stores[app][k].length = 0;
    for (const f of fs.readdirSync(path.join(root, 'var/lib', app))) if (f.startsWith('.homedroid-linked-')) fs.rmSync(path.join(root, 'var/lib', app, f));
  }
  const runs = await Promise.all([run(['link']), run(['link']), run(['link'])]);
  for (const r of runs) assert.equal(r.code, 0, r.out);
  assert.equal(stores.radarr['/downloadclient'].length, 1);
  assert.equal(stores.sonarr['/rootfolder'].length, 1);
  assert.equal(stores.prowlarr['/applications'].length, 2);
});

integration('aria2 is left alone until it is installed, then added beside qBittorrent', async () => {
  aria2Calls = 0;
  await run(['link']);
  assert.equal(aria2Calls, 0, 'no aria2c binary, no RPC call');
  for (const app of ['radarr', 'sonarr', 'prowlarr']) {
    assert.deepEqual(stores[app]['/downloadclient'].map(c => c.name), ['qBittorrent']);
  }

  fs.writeFileSync(path.join(root, 'usr/bin/aria2c'), '#!/bin/sh\n', {mode: 0o755});
  fs.mkdirSync(path.join(root, 'var/lib/aria2'), {recursive: true});
  fs.writeFileSync(path.join(root, 'var/lib/aria2/aria2.conf'), `dir=/media/Downloads\nrpc-secret=${ARIA2_SECRET}\n`);
  const {code, out} = await run(['link']);
  assert.equal(code, 0, out);
  for (const app of ['radarr', 'sonarr', 'prowlarr']) {
    const clients = stores[app]['/downloadclient'];
    assert.deepEqual(clients.map(c => c.name), ['qBittorrent', 'aria2'], app);
    const aria2 = clients[1];
    assert.equal(aria2.implementation, 'Aria2');
    assert.equal(aria2.enable, true);
    assert.equal(aria2.query, 'forceSave=true');
    assert.equal(fieldOf(aria2, 'host'), '127.0.0.1');
    assert.equal(fieldOf(aria2, 'port'), 6800);
    assert.equal(fieldOf(aria2, 'rpcPath'), '/rpc');
    assert.equal(fieldOf(aria2, 'secretToken'), ARIA2_SECRET);
    assert.ok(fs.existsSync(path.join(root, 'var/lib', app, '.homedroid-linked-aria2')));
  }

  const before = JSON.stringify([stores.radarr, stores.sonarr, stores.prowlarr]);
  await run(['link']);
  assert.equal(JSON.stringify([stores.radarr, stores.sonarr, stores.prowlarr]), before, 'added once');
});

test('the aria2 module is set up like the other torrent client', () => {
  const app = catalog.find(a => a.id === 'aria2');
  assert.equal(app.port, 6800);
  assert.equal(app.openable, false, 'aria2 has no web UI of its own');
  assert.equal(app.storage.shared, 'Media', 'aria2 shares the media library with Jellyfin');
  assert.deepEqual(app.run, ['/usr/local/bin/homedroid-aria2']);
  assert.match(app.install, /^dir=\/media\/Downloads$/m);
  assert.match(app.install, /^rpc-listen-port=6800$/m);
  assert.match(app.install, /^rpc-secret=\$secret$/m);
  assert.doesNotMatch(app.install, /echo "RPC secret/, 'the secret is never logged');
  const f = app.notice.fields.secret;
  assert.equal(f.file, '/var/lib/aria2/aria2.conf');
  assert.equal(new RegExp(f.pattern, 'm').exec('dir=/x\nrpc-secret=0123abcd\n')[1], '0123abcd', 'the notice reads the secret from the config');
  // Jellyfin's Downloads library appears with either torrent client, whichever is installed last.
  for (const id of ['jellyfin', 'qbittorrent', 'aria2']) {
    assert.match(catalog.find(a => a.id === id).install, /\{ \[ -x \/usr\/bin\/qbittorrent-nox \] \|\| \[ -x \/usr\/bin\/aria2c \]; \}/, id);
  }
});

integration('the Cloudflare solver is added to Prowlarr only once it answers', async () => {
  const none = await run(['link']);
  assert.equal(none.code, 0, none.out);
  assert.equal(stores.prowlarr['/indexerproxy']?.length ?? 0, 0, 'not answering: nothing to connect');
  assert.ok(!fs.existsSync(path.join(root, 'var/lib/prowlarr/.homedroid-linked-flaresolverr')), 'and not recorded as done');

  await serve(8191, req => req.url === '/health' ? [200, {status: 'ok'}] : [404, {}]);
  const {code, out} = await run(['link']);
  assert.equal(code, 0, out);
  const [proxy] = stores.prowlarr['/indexerproxy'];
  assert.equal(proxy.implementation, 'FlareSolverr');
  assert.equal(proxy.name, 'FlareSolverr');
  assert.equal(fieldOf(proxy, 'host'), 'http://127.0.0.1:8191/');
  assert.equal(fieldOf(proxy, 'requestTimeout'), 60, 'fields the helper does not set keep their defaults');
  assert.equal(proxy.query, 'forceSave=true');
  const [tag] = stores.prowlarr['/tag'];
  assert.equal(tag.label, 'flaresolverr');
  assert.deepEqual(proxy.tags, [tag.id], 'only indexers with the same tag go through it');
});

integration('a removed FlareSolverr proxy stays removed, and an existing flaresolverr tag is reused', async () => {
  stores.prowlarr['/indexerproxy'].length = 0;
  await run(['link']);
  assert.equal(stores.prowlarr['/indexerproxy'].length, 0);

  fs.rmSync(path.join(root, 'var/lib/prowlarr/.homedroid-linked-flaresolverr'));
  await run(['link']);
  assert.equal(stores.prowlarr['/indexerproxy'].length, 1);
  assert.equal(stores.prowlarr['/tag'].length, 1, 'the tag is not created twice');
  assert.deepEqual(stores.prowlarr['/indexerproxy'][0].tags, [stores.prowlarr['/tag'][0].id]);
});

integration('every indexer gets the flaresolverr tag once, keeping its other tags, and a removed tag stays removed', async () => {
  const p = stores.prowlarr, tag = p['/tag'][0].id;
  p.indexers = [{id: 1, name: 'A', tags: []}, {id: 2, name: 'B', tags: [5]}, {id: 3, name: 'C'}];
  p.bulkCalls = 0;
  const {code, out} = await run(['link']);
  assert.equal(code, 0, out);
  assert.equal(p.bulkCalls, 1, 'one call for all of them');
  assert.deepEqual({ids: p.lastBulk.ids, tags: p.lastBulk.tags, applyTags: p.lastBulk.applyTags}, {ids: [1, 2, 3], tags: [tag], applyTags: 'add'});
  assert.deepEqual(p.indexers.map(i => i.tags), [[tag], [5, tag], [tag]], 'tags the indexer already had are kept');

  await run(['link']);
  assert.equal(p.bulkCalls, 1, 'nothing more to do on the next pass');

  p.indexers[0].tags = []; // the user takes the tag off indexer 1 ...
  p.indexers.push({id: 4, name: 'D', tags: []}); // ... and adds a new indexer
  await run(['link']);
  assert.equal(p.bulkCalls, 2);
  assert.deepEqual(p.lastBulk.ids, [4], 'only the new indexer is tagged');
  assert.deepEqual(p.indexers[0].tags, [], 'a tag the user removed is not put back');
  assert.match(fs.readFileSync(path.join(root, 'var/lib/prowlarr/.homedroid-tagged-indexers'), 'utf8'), /^1\n2\n3\n4\n$/);
});

integration('the quick tag pass tags a new indexer on its own, and Prowlarr runs it every few seconds', async () => {
  const p = stores.prowlarr;
  const calls = p.bulkCalls;
  p.indexers.push({id: 9, name: 'New', tags: []});
  const {code, out} = await run(['tag']);
  assert.equal(code, 0, out);
  assert.equal(p.bulkCalls, calls + 1);
  assert.deepEqual(p.lastBulk.ids, [9]);
  assert.deepEqual(p.indexers.at(-1).tags, [p['/tag'][0].id]);
  assert.equal(p['/applications']?.length ?? 0, 2, 'the quick pass changes nothing else');
  assert.match(script, /if \[ "\$app" = prowlarr \]; then \( wait_up "\$app" && while :; do tag_pass; sleep 15; done \) & fi/, 'Prowlarr starts the quick pass');
  p.indexers.length = 0;
});

integration('indexers are not tagged when the proxy is gone', async () => {
  const p = stores.prowlarr;
  const calls = p.bulkCalls;
  p['/indexerproxy'].length = 0; // the user deleted the proxy
  p.indexers.push({id: 5, name: 'E', tags: []});
  await run(['link']);
  assert.equal(p.bulkCalls, calls);
  assert.deepEqual(p.indexers.at(-1).tags, []);
  p['/indexerproxy'].push({name: 'FlareSolverr'}); // put it back for the tests that follow
  p.indexers.length = 0;
});

integration('a Seerr error is not taken for "already connected"', async () => {
  fs.mkdirSync(path.join(root, 'var/lib/seerr'), {recursive: true});
  fs.writeFileSync(path.join(root, 'var/lib/seerr/settings.json'), JSON.stringify({main: {apiKey: KEYS.seerr}}));
  seerrDown = true;
  await run(['seerr-link'], 1500);
  seerrDown = false;
  assert.ok(!fs.existsSync(path.join(root, 'var/lib/seerr/.homedroid-linked-radarr')));
  assert.equal(stores.seerr.radarr.length, 0);
});

integration('Seerr gets Radarr and Sonarr with the HD-1080p profile once set up', async () => {
  fs.mkdirSync(path.join(root, 'var/lib/seerr'), {recursive: true});
  fs.writeFileSync(path.join(root, 'var/lib/seerr/settings.json'), JSON.stringify({main: {apiKey: KEYS.seerr}}));
  // seerr-link keeps running after it is done; stop it once both are added.
  const done = run(['seerr-link'], 5000 * SLOW);
  for (let i = 0; i < 100 * SLOW && stores.seerr.sonarr.length === 0; i++) await new Promise(r => setTimeout(r, 100));
  const [radarr] = stores.seerr.radarr, [sonarr] = stores.seerr.sonarr;
  assert.equal(radarr.hostname, '127.0.0.1');
  assert.equal(radarr.port, 7878);
  assert.equal(radarr.apiKey, KEYS.radarr);
  assert.equal(radarr.activeProfileId, 4);
  assert.equal(radarr.activeProfileName, 'HD-1080p');
  assert.equal(radarr.activeDirectory, '/media/Movies');
  assert.equal(sonarr.port, 8989);
  assert.equal(sonarr.activeDirectory, '/media/Shows');
  assert.equal(sonarr.isDefault, true);
  assert.ok(fs.existsSync(path.join(root, 'var/lib/seerr/.homedroid-linked-radarr')));
  await done;
});

integration('keys lists every API key', async () => {
  const {out} = await run(['keys']);
  for (const k of Object.values(KEYS)) assert.match(out, new RegExp(k));
});

test('every CPU an app is offered on has a pinned build', () => {
  const builds = [...script.matchAll(/^ {2}(\w+)\/(\w+)\)\s+v=[\d.]+; echo "(\S+) ([0-9a-f]{64})"/gm)];
  const arch = {arm64: 'aarch64', arm: 'armv7', amd64: 'x86_64'};
  for (const id of ['prowlarr', 'radarr', 'sonarr']) {
    const app = catalog.find(a => a.id === id);
    const arches = app.arches?.length ? app.arches : Object.keys(arch);
    for (const a of arches) assert.ok(builds.some(b => b[1] === id && b[2] === arch[a]), `${id} on ${a}`);
    assert.deepEqual(app.run, ['/usr/local/lib/homedroid/media-stack', 'run', id]);
    assert.equal(app.storage.shared, 'Media', `${id} shares the media library with Jellyfin and qBittorrent`);
  }
  for (const b of builds) assert.match(b[3], /^https:\/\/github\.com\/(Prowlarr|Radarr|Sonarr)\//);
});

test('app ports are unique and match the helper', () => {
  const ports = catalog.map(a => a.port);
  assert.equal(new Set(ports).size, ports.length);
  for (const [id, port] of [['prowlarr', 9696], ['radarr', 7878], ['sonarr', 8989], ['seerr', 5055], ['aria2', 6800]]) {
    assert.equal(catalog.find(a => a.id === id).port, port);
  }
});

test('the Cloudflare solver is an in-app module on the port the helper connects Prowlarr to', () => {
  assert.ok(!catalog.some(a => a.id === 'flaresolverr'), 'no second browser is installed in Alpine');
  assert.ok(script.includes('FLARE=http://127.0.0.1:8191'));
  const solverCore = fs.readFileSync('app/src/main/java/dev/homedroid/SolverCore.kt', 'utf8');
  assert.match(solverCore, /const val PORT = 8191/);
  const solver = fs.readFileSync('app/src/main/java/dev/homedroid/Solver.kt', 'utf8');
  assert.match(solver, /bindAddress = NetworkCore\.LOOPBACK_V4\)/, 'it listens on IPv4 loopback only, where Prowlarr connects (#136)');
  assert.match(solver, /cf-connecting-ip/, 'tunnel traffic is refused');
  const dashboard = fs.readFileSync('app/src/main/java/dev/homedroid/Dashboard.kt', 'utf8');
  assert.match(dashboard, /put\("id", "solver"\)/);
  assert.match(dashboard, /if \(name == "solver"\) return Response\.json/, 'the Logs button has something to show');
  assert.match(solver, /note\("\$\{job\.method\} \$\{hostOf\(job\.url\)\}/, 'every request is logged, not only errors');
  assert.ok(!catalog.some(a => a.port === 8191), 'no app uses the solver port');
});

test('first login repairs an empty Forms account and preserves existing accounts and settings', async () => {
  const config = {id: 1, username: '', authenticationMethod: 'forms', authenticationRequired: 'enabled', instanceName: 'My Radarr'};
  stores.radarr.host = config;
  const first = await run(['initial-login', 'radarr']);
  assert.equal(first.code, 0, first.out);
  const passwordFile = path.join(root, 'var/lib/radarr/.homedroid-password');
  const password = fs.readFileSync(passwordFile, 'utf8').trim();
  assert.match(password, /^[0-9a-f]{32}$/);
  assert.equal(fs.statSync(passwordFile).mode & 0o777, 0o600);
  assert.equal(first.out.includes(password), false);
  assert.deepEqual(stores.radarr.host, {...config, username: 'homedroid', password, passwordConfirmation: password});
  assert.equal((await run(['initial-login', 'radarr'])).code, 0);
  assert.equal(stores.radarr.hostWrites, 1);
  stores.radarr.host = {...config, username: 'existing-user'};
  assert.equal((await run(['initial-login', 'radarr'])).code, 0);
  assert.equal(stores.radarr.hostWrites, 1);
  assert.equal(stores.radarr.host.username, 'existing-user');
});

test('first login also repairs the untouched account Sonarr 5 creates for itself', async () => {
  const config = {id: 1, username: 'sonarr', authenticationMethod: 'forms', authenticationRequired: 'enabled', instanceName: 'My Sonarr'};
  stores.sonarr.host = config;
  stores.sonarr.hostWrites = 0;
  const generated = 'abcdefghijklmnopqrst';
  stores.sonarr.generatedPassword = generated;
  const logFile = path.join(root, 'var/lib/sonarr/logs/sonarr.txt');
  fs.mkdirSync(path.dirname(logFile), {recursive: true});
  fs.writeFileSync(logFile, `2026-12-22 10:00:00.000|Warn|Auth|Authentication is enabled and no user existed, created 'sonarr' with the password: ${generated}\n2026-12-22 10:00:00.001|Warn|Auth|Change this password from Settings: General once you have signed in.\n`);
  const passwordFile = path.join(root, 'var/lib/sonarr/.homedroid-password');
  fs.rmSync(passwordFile, {force: true});
  stores.sonarr.logins = 0;
  const first = await run(['initial-login', 'sonarr']);
  assert.equal(first.code, 0, first.out);
  const password = fs.readFileSync(passwordFile, 'utf8').trim();
  assert.match(password, /^[0-9a-f]{32}$/);
  assert.equal(fs.statSync(passwordFile).mode & 0o777, 0o600);
  assert.equal(first.out.includes(password), false);
  assert.deepEqual(stores.sonarr.host, {...config, username: 'homedroid', password, passwordConfirmation: password});
  assert.equal(stores.sonarr.logins, 1, 'the logged generated password signed in');
  assert.equal((await run(['initial-login', 'sonarr'])).code, 0);
  assert.equal(stores.sonarr.hostWrites, 1, 'the repaired account is not written again');
  assert.equal(stores.sonarr.logins, 1, 'the repaired account is not checked again');
  // Only Sonarr creates that default account; Radarr and Prowlarr never take one over.
  const radarr = stores.radarr.host;
  stores.radarr.host = {...config};
  stores.radarr.hostWrites = 0;
  assert.equal((await run(['initial-login', 'radarr'])).code, 0);
  assert.equal(stores.radarr.hostWrites, 0);
  assert.equal(stores.radarr.host.username, 'sonarr');
  stores.radarr.host = radarr;
});

test('first login finds the generated Sonarr password in a rotated log', async () => {
  const logs = path.join(root, 'var/lib/sonarr/logs');
  const passwordFile = path.join(root, 'var/lib/sonarr/.homedroid-password');
  stores.sonarr.host = {id: 1, username: 'sonarr', authenticationMethod: 'forms', authenticationRequired: 'enabled'};
  stores.sonarr.generatedPassword = 'ABCDEFGHJKmnpqrs2345';
  fs.rmSync(passwordFile, {force: true});
  fs.rmSync(logs, {recursive: true, force: true});
  fs.mkdirSync(logs, {recursive: true});
  fs.writeFileSync(path.join(logs, 'sonarr.txt'), '2026-12-23 10:00:00.0|Info|Bootstrap|Starting Sonarr\n');
  fs.writeFileSync(path.join(logs, 'sonarr.1.txt'), `2026-12-22 10:00:00.0|Warn|Auth|Authentication is enabled and no user existed, created 'sonarr' with the password: ${stores.sonarr.generatedPassword}\n`);
  const result = await run(['initial-login', 'sonarr']);
  assert.equal(result.code, 0, result.out);
  assert.equal(result.out.includes(stores.sonarr.generatedPassword), false);
  assert.equal(stores.sonarr.host.username, 'homedroid');
  fs.rmSync(logs, {recursive: true, force: true});
});

test('first login leaves an existing Sonarr account named sonarr alone', async () => {
  const config = {id: 1, username: 'sonarr', authenticationMethod: 'forms', authenticationRequired: 'enabled', instanceName: 'My Sonarr'};
  const passwordFile = path.join(root, 'var/lib/sonarr/.homedroid-password');
  const logFile = path.join(root, 'var/lib/sonarr/logs/sonarr.txt');
  const marker = path.join(root, 'var/lib/sonarr/.homedroid-generated-login-rejected');
  stores.sonarr.host = config;
  stores.sonarr.hostWrites = 0;
  stores.sonarr.generatedPassword = 'abcdefghijklmnopqrst';
  fs.rmSync(passwordFile, {force: true});
  fs.rmSync(logFile, {force: true});
  fs.rmSync(marker, {force: true});
  stores.sonarr.logins = 0;
  // No proof of a fresh InitialUserService account: the user's own account is untouched.
  assert.equal((await run(['initial-login', 'sonarr'])).code, 0);
  assert.equal(stores.sonarr.hostWrites, 0);
  assert.equal(stores.sonarr.host.username, 'sonarr');
  assert.equal(stores.sonarr.logins, 0, 'no login is attempted without InitialUserService proof');
  assert.equal(fs.existsSync(passwordFile), false);
  // A stale log entry no longer matches the account's password: still untouched, and the
  // rejected login is never repeated (Sonarr locks the browser out after 5 failed attempts).
  fs.mkdirSync(path.dirname(logFile), {recursive: true});
  fs.writeFileSync(logFile, `2026-12-22 10:00:00.000|Warn|Auth|Authentication is enabled and no user existed, created 'sonarr' with the password: ${'z'.repeat(20)}\n`);
  stores.sonarr.generatedPassword = 'changed-password';
  assert.equal((await run(['initial-login', 'sonarr'])).code, 0);
  assert.equal(stores.sonarr.hostWrites, 0);
  assert.equal(stores.sonarr.host.username, 'sonarr');
  assert.equal(stores.sonarr.logins, 1);
  assert.equal(fs.existsSync(marker), true);
  assert.equal((await run(['initial-login', 'sonarr'])).code, 0);
  assert.equal(stores.sonarr.logins, 1, 'the rejected login is not attempted again');
  assert.equal(fs.existsSync(passwordFile), false);
  fs.rmSync(logFile, {force: true});
  fs.rmSync(marker, {force: true});
});

test('an existing qBittorrent connection made without a login gets the login, once', async () => {
  // Installs from before qBittorrent required a login have the connection with an empty username.
  for (const app of ['radarr', 'sonarr', 'prowlarr']) {
    const [client] = stores[app]['/downloadclient'];
    for (const f of client.fields) if (f.name === 'username' || f.name === 'password') f.value = '';
  }
  const {code, out} = await run(['link']);
  assert.equal(code, 0, out);
  for (const app of ['radarr', 'sonarr', 'prowlarr']) {
    const client = stores[app]['/downloadclient'].find(c => c.name === 'qBittorrent');
    assert.equal(fieldOf(client, 'username'), 'admin', app);
    assert.equal(fieldOf(client, 'password'), QBT_PASSWORD, app);
    assert.equal(client.query, 'forceSave=true');
    assert.equal(stores[app]['/downloadclient'].filter(c => c.name === 'qBittorrent').length, 1, 'updated in place, not added again');
  }
  // A connection the user has set up with their own username is not touched.
  const [client] = stores.radarr['/downloadclient'];
  client.fields.find(f => f.name === 'username').value = 'mine';
  client.fields.find(f => f.name === 'password').value = 'theirs';
  await run(['link']);
  assert.equal(fieldOf(stores.radarr['/downloadclient'][0], 'username'), 'mine');
  assert.equal(fieldOf(stores.radarr['/downloadclient'][0], 'password'), 'theirs');
});

test('the helper only ever logs in with the stored qBittorrent password, and never when there is none', async () => {
  assert.ok(qbtLogins.length > 0);
  for (const l of qbtLogins) assert.deepEqual(l, {username: 'admin', password: QBT_PASSWORD}, 'no failed attempts that count toward a ban');
  const file = path.join(root, 'var/lib/qbittorrent/.homedroid-webui');
  fs.rmSync(file);
  for (const app of ['radarr', 'sonarr', 'prowlarr']) {
    stores[app]['/downloadclient'].length = 0;
    fs.rmSync(path.join(root, 'var/lib', app, '.homedroid-linked-qbittorrent'));
  }
  const seen = qbtLogins.length;
  await run(['link']);
  assert.equal(qbtLogins.length, seen, 'no password file, no login attempt');
  for (const app of ['radarr', 'sonarr', 'prowlarr']) assert.equal(stores[app]['/downloadclient'].length, 0, 'qBittorrent is not connected without its login');
  fs.writeFileSync(file, QBT_PASSWORD);
});

test('media-stack never relies on qBittorrent skipping the login', () => {
  assert.doesNotMatch(script, /api\/v2\/app\/version/);
  assert.doesNotMatch(script, /\\"username\\":\\"\\"/);
});
