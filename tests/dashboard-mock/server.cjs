#!/usr/bin/env node
'use strict';
// Local, dependency-free simulation. It never executes commands, contacts providers,
// sends packets or writes uploaded files to disk. See README.md for API coverage.
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const net = require('node:net');
const zlib = require('node:zlib');
const F = require('./fixtures.cjs');
const X = require('./extras.cjs');
const S = require('./direct-share.cjs');
const V = require('./viewer.cjs');
const B = require('./backups.cjs');
const CSP = "default-src 'self'; img-src 'self' blob:; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'";
const MIME = {'.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.woff2': 'font/woff2', '.png': 'image/png', '.wav': 'audio/wav', '.webm': 'video/webm'};
// Direct links: a dashboard menu is also served on its own path (mirrors DirectLinksCore.kt).
// "mcp" is left out because /mcp belongs to MCP clients, not to a dashboard page.
const TAB_PATHS = ['overview', 'modules', 'deploys', 'mail', 'files', 'databases', 'documents', 'network', 'wol', 'ir',
  'domains', 'request-logs', 'ddns', 'firewall', 'port-forwarding', 'repeater', 'camera', 'cameras', 'cluster', 'desktop', 'battery', 'backups', 'ai', 'ssh', 'stacks', 'settings'];
const isTabPath = pathname => TAB_PATHS.includes(pathname.replace(/\/$/, '').slice(1));
const fail = (code, message) => { throw Object.assign(new Error(message), {code}); };
const need = (value, message = 'Not found') => value || fail(404, message);
const ok = {ok: true};
function send(res, data, code = 200, headers = {}) {
  const binary = Buffer.isBuffer(data);
  const body = binary ? data : Buffer.from(JSON.stringify(data));
  res.writeHead(code, {'Content-Type': binary ? 'application/octet-stream' : 'application/json; charset=utf-8', 'Cache-Control': 'no-store', 'Content-Length': body.length, ...headers});
  res.end(body);
}
async function readBody(req) {
  const parts = []; let bytes = 0;
  for await (const part of req) { bytes += part.length; if (bytes > 32 * 1024 * 1024) fail(413, 'Mock uploads are limited to 32 MB'); parts.push(part); }
  const raw = Buffer.concat(parts);
  if (!(req.headers['content-type'] || '').toLowerCase().includes('application/json')) return {raw, body: {}};
  try { return {raw, body: raw.length ? JSON.parse(raw) : {}}; } catch { fail(400, 'Invalid JSON'); }
}
function zip(entries) {
  // Stored ZIP entries: enough to exercise a folder download without an archiver.
  const local = [], central = []; let offset = 0;
  for (const [name, data] of entries) {
    const n = Buffer.from(name), crc = F.crc32(data), h = Buffer.alloc(30), c = Buffer.alloc(46);
    h.writeUInt32LE(0x04034b50); h.writeUInt16LE(20, 4); h.writeUInt32LE(crc, 14); h.writeUInt32LE(data.length, 18); h.writeUInt32LE(data.length, 22); h.writeUInt16LE(n.length, 26);
    c.writeUInt32LE(0x02014b50); c.writeUInt16LE(20, 4); c.writeUInt16LE(20, 6); c.writeUInt32LE(crc, 16); c.writeUInt32LE(data.length, 20); c.writeUInt32LE(data.length, 24); c.writeUInt16LE(n.length, 28); c.writeUInt32LE(offset, 42);
    local.push(h, n, data); central.push(c, n); offset += h.length + n.length + data.length;
  }
  const directory = Buffer.concat(central), end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50); end.writeUInt16LE(entries.length, 8); end.writeUInt16LE(entries.length, 10); end.writeUInt32LE(directory.length, 12); end.writeUInt32LE(offset, 16);
  return Buffer.concat([...local, directory, end]);
}
function download(req, res, url, name, data, type) {
  const headers = {'Content-Type': type, 'Accept-Ranges': 'bytes', 'Content-Disposition': `${url.searchParams.has('inline') ? 'inline' : 'attachment'}; filename*=UTF-8''${encodeURIComponent(name)}`};
  const range = /^bytes=(\d*)-(\d*)$/.exec(req.headers.range || '');
  if (range) {
    const start = range[1] ? +range[1] : Math.max(0, data.length - +range[2]);
    const end = range[1] && range[2] ? Math.min(+range[2], data.length - 1) : data.length - 1;
    if (start > end || start >= data.length) return send(res, Buffer.alloc(0), 416, {'Content-Range': `bytes */${data.length}`});
    return send(res, data.subarray(start, end + 1), 206, {...headers, 'Content-Range': `bytes ${start}-${end}/${data.length}`});
  }
  send(res, data, 200, headers);
}
const ASSETS_CACHE = new Map();
function createMockServer({log = console.warn, jobStepMs = 350, delayMs = 800, stopMs = 1200, startMs = 2500} = {}) {
  const cluster = F.createCluster(), timers = new Set(), extras = X.createExtras();
  const directShare = S.createDirectShare();
  const bump = (p, name, restart = false) => F.bump(p, name, restart, startMs);
  const later = (fn, ms = delayMs) => { const t = setTimeout(() => { timers.delete(t); fn(); }, ms); timers.add(t); return t; };
  const phones = () => [cluster.self, ...cluster.members];
  const phoneById = id => need(phones().find(p => p.id === id), 'No such phone');
  const session = req => /(?:^|;\s*)homedroid_session=([^;]+)/.exec(req.headers.cookie || '')?.[1];
  // API tokens, kept like the phone does (Settings → API tokens); the mock keeps the secret to compare.
  const apiTokens = () => (cluster.self.apiTokens ??= []);
  const tokenOf = req => {
    const v = req.headers.authorization || '';
    return v.startsWith('Bearer hdt_') ? apiTokens().find(t => v === 'Bearer ' + t.secret && !(t.expires && t.expires <= Date.now())) : null;
  };
  // "Bearer <password>" still works, deprecated, as on the phone.
  const authorized = req => cluster.self.sessions.has(session(req)) || req.headers.authorization === 'Bearer ' + cluster.self.password || !!tokenOf(req);
  const cookie = token => `homedroid_session=${token}; Path=/; HttpOnly; SameSite=Strict${token ? '' : '; Max-Age=0'}`;
  const newSession = (res, role = 'admin') => { const token = F.hex(40); (role === 'viewer' ? cluster.self.viewerSessions : cluster.self.sessions).add(token); send(res, {ok: true, role}, 200, {'Set-Cookie': cookie(token)}); };
  const isViewer = req => cluster.self.viewerSessions.has(session(req)) && !cluster.self.sessions.has(session(req));
  const job = (p, title, done, lines = F.installLines(title)) => {
    const error = F.startJob(p, title, lines, {stepMs: jobStepMs, onDone: done});
    if (error) fail(409, error); return ok;
  };
  function clusterJson() {
    const p = cluster.self;
    return {self: {id: p.id, name: p.name, model: p.model, version: p.version, fingerprint: p.fingerprint.slice(0, 16), ips: p.ips},
      members: cluster.members.map(m => ({id: m.id, name: m.name, model: m.model, address: m.ips[0], port: 8801, online: m.online, status: m.online ? F.status(m) : null, error: m.online ? null : 'Phone is offline or unreachable'})),
      pending: cluster.pending, outgoing: cluster.outgoing, discovering: cluster.discovering, discovered: cluster.discovered};
  }
  function saveSettings(p, b, req, res) {
    if (b.password && b.currentPassword !== p.password) fail(403, 'Wrong current password');
    if (b.password && (b.password.length < 12 || b.password.length > 128 || /[\x00-\x1f\x7f]/.test(b.password))) fail(400, 'Use 12–128 characters without control characters');
    if (b.password && b.password === p.viewerPassword) fail(400, 'The dashboard password must differ from the viewer password');
    if ('autostart' in b && typeof b.autostart !== 'boolean') fail(400, 'Invalid startup preference');
    if ('memoryOnlyLogs' in b && typeof b.memoryOnlyLogs !== 'boolean') fail(400, 'Invalid log storage preference');
    if ('sshPort' in b) {
      if (!Number.isInteger(b.sshPort) || b.sshPort < 1024 || b.sshPort > 65535 || [8800, 8801, 8080].includes(b.sshPort)) fail(400, "Choose a port between 1024 and 65535 that Homedroid doesn't use");
      if (p.apps.some(a => a.installed && a.enabled && a.def.port === b.sshPort)) fail(409, `Another app on the phone is already using port ${b.sshPort}`);
    }
    if ('appsDns' in b) {
      const ips = String(b.appsDns).trim().split(/[,\s]+/).filter(Boolean);
      if (ips.length > 3 || ips.some(ip => !net.isIP(ip))) fail(400, 'Enter up to three IP addresses, like 1.1.1.1, 9.9.9.9');
      p.appsDns = ips.join(', ');
    }
    for (const k of ['autostart', 'memoryOnlyLogs', 'sshPort']) if (k in b) p[k] = b[k];
    if (b.password) {
      p.password = b.password;
      if (p === cluster.self) { p.sessions.clear(); newSession(res); return; }
    }
    send(res, ok);
  }
  /** Persists {appId: mode} as Tailscale.kt validates it: known apps only, 8443/10000 for Funnel. */
  function saveTailscaleAppRoutes(p, appRoutes) {
    const {routes, error} = F.saveAppRoutes(p, appRoutes);
    if (error) fail(400, error);
    p.tailscale.appRoutes = routes;
  }
  /** TailscaleLoginCore.normalize: '' for Tailscale's own server, else a clean https URL with a host; null when rejected. */
  function normalizeLoginServer(raw) {
    const s = String(raw ?? '').trim();
    if (!s) return '';
    if (s.length > 255 || /[\u0000-\u0020\u007f-\uffff\\?#@]/.test(s)) return null;
    const m = /^https:\/\/((?:[a-z0-9-]+\.)*[a-z0-9-]+|\[[0-9a-f:]+\])(?::([0-9]{1,5}))?((?:\/[^/]*)*)$/i.exec(s);
    if (!m || (m[2] && (Number(m[2]) < 1 || Number(m[2]) > 65535))) return null;
    return `https://${m[1].toLowerCase()}${m[2] ? ':' + m[2] : ''}${m[3].replace(/\/+$/, '')}`;
  }
  function moduleAction(p, id, action, b) {
    if (action === 'move') {
      const source = phoneById(b.from), from = need(source.apps.find(a => a.def.id === id && a.installed)), to = need(p.apps.find(a => a.def.id === id));
      return job(p, `Moving ${to.def.name}`, () => { to.installed = to.enabled = true; from.enabled = false; if (b.removeSource) from.installed = false; });
    }
    const core = F.CORE.find(c => c.id === id);
    if (core || ['ai', 'camera', 'wol', 'ir', 'battery', 'solver', 'network'].includes(id)) {
      if (!['enable', 'disable'].includes(action)) fail(400, 'Built-in modules can only be enabled or disabled');
      const on = action === 'enable';
      if (core) {
        const wasOn = p.core[id];
        p.core[id] = on;
        if (wasOn && !on) F.halt(p, core.service, stopMs);
        else if (!wasOn && on) bump(p, core.service);
        if (id === 'tailscale') { const {appRoutes, ...safe} = b; Object.assign(p.tailscale, safe); if (appRoutes) saveTailscaleAppRoutes(p, appRoutes); }
        if (id === 'tunnel' && b.token) p.tunnelToken = b.token;
      }
      else if (id === 'camera') p.cameraEnabled = on;
      else if (id === 'wol') p.wolEnabled = on;
      else if (id === 'ir') { if (on && !p.ir.available) fail(409, 'This phone has no IR emitter'); p.ir.enabled = on; }
      else if (id === 'battery') p.batteryGuard.enabled = on;
      else if (id === 'solver') p.solverEnabled = on;
      else p[id].enabled = on;
      return ok;
    }
    const a = need(p.apps.find(x => x.def.id === id), 'No such module');
    // Engram Cloud's daemon exists only while the shared `postgresql` module can serve it, so
    // pausing or removing that module stops it the way Services.enabled would.
    const dropSharedCloud = () => {
      if (id !== 'postgresql' || !p.engramCloud?.enabled) return;
      if (p.engramCloud.sharedSticky || F.sharedPostgres(p)) F.halt(p, 'gentle-engram-cloud', stopMs);
    };
    if (action === 'gate-on' || action === 'gate-off') {
      if (!a.def.gate) fail(404, 'This module has no Homedroid login');
      a.gateOff = action === 'gate-off';
      return ok;
    }
    if (action === 'disable') {
      if (a.installed && a.enabled) F.serviceNames(a.def).forEach(n => F.halt(p, n, stopMs));
      a.enabled = false;
      dropSharedCloud();
      return ok;
    }
    if (action === 'enable') {
      if (a.installed && !a.enabled) F.serviceNames(a.def).forEach(n => bump(p, n));
      a.enabled = true;
      return ok;
    }
    if (action === 'panic-stop') {
      // Marks the module the RAM panic restart may relaunch when memory turns critically full; just a flag, nothing restarts here.
      a.panicStop = b.on === true;
      return ok;
    }
    if (action === 'start-after') {
      // Mirrors StartOrderCore.check: known modules only, not itself, no cycle with the catalog's and the others' lists.
      if (!a.installed) fail(409, `${a.def.name} isn't installed`);
      if (!Array.isArray(b.after)) fail(400, 'Choose the modules to start after');
      const wanted = [...new Set(b.after.map(x => String(x).trim()).filter(Boolean))];
      const edges = new Map(p.apps.map(x => [x.def.id, new Set([...(x.def.after || []), ...(x.def.id === id ? wanted : x.startAfter || [])])]));
      for (const dep of wanted) {
        if (dep === id) fail(400, `${a.def.name} can't start after itself`);
        if (!edges.has(dep)) fail(400, `No module ${dep}`);
      }
      for (const dep of wanted) {
        const seen = new Set(), todo = [dep];
        while (todo.length) for (const n of edges.get(todo.pop()) || []) if (!seen.has(n)) { seen.add(n); todo.push(n); }
        if (seen.has(id)) fail(400, `${p.apps.find(x => x.def.id === dep).def.name} already starts after ${a.def.name}, directly or through other modules`);
      }
      a.startAfter = wanted;
      return ok;
    }
    if (action === 'dismiss-setup-notice') {
      if (!a.installed) fail(409, `${a.def.name} isn't installed`);
      a.setupNoticeDismissed = true;
      return ok;
    }
    if (action === 'setup-login') {
      if (!a.def.authSetup) fail(400, `${a.def.name} does not support dashboard login setup`);
      if (!a.installed) fail(409, `${a.def.name} isn't installed`);
      if (!a.enabled) fail(409, `Turn ${a.def.name} on first`);
      if (p.job.running) fail(409, 'another install is running');
      if (!a.loginPending) fail(409, `${a.def.name} login is already configured`);
      const rawUsername = b.username == null ? '' : String(b.username);
      if (/[\u0000-\u001f\u007f]/.test(rawUsername)) fail(400, 'Username contains invalid control characters');
      const username = rawUsername.trim();
      const password = b.password == null ? '' : String(b.password);
      const confirm = b.confirmPassword == null ? null : String(b.confirmPassword);
      if (!username) fail(400, 'Enter a username');
      if (username.length > 64) fail(400, 'Username must be 64 characters or fewer');
      if (!password) fail(400, 'Enter a password');
      if (password.length < 8) fail(400, 'Use a password of at least 8 characters');
      if (password.length > 128) fail(400, 'Password must be 128 characters or fewer');
      if (/[\u0000-\u001f\u007f]/.test(password)) fail(400, 'Password contains invalid control characters');
      if (confirm !== null && password !== confirm) fail(400, 'Passwords do not match');
      a.loginPending = false;
      a.notice = `Admin account created; ${a.def.name} is now reachable on your network.`;
      F.serviceNames(a.def).forEach(n => bump(p, n));
      return {ok: true, configured: true, exposedToLan: true, ready: true};
    }
    if (!['install', 'update', 'remove', 'clear'].includes(action)) fail(404, 'Unknown module action');
    if (['update', 'clear'].includes(action) && !a.installed) fail(409, `${a.def.name} isn't installed`);
    // As LibraryDeleteCore: deleting a library takes the typed word too.
    if (['remove', 'clear'].includes(action) && b.deleteLibrary && String(b.confirmLibrary ?? '').trim().toLowerCase() !== 'delete') {
      fail(400, 'Type "delete" to confirm deleting everything in the library');
    }
    // As Dashboard.alpineMigrationRefusal: the first apk update moves Alpine and needs an explicit yes.
    if (action === 'update' && p.alpineMigrationPending && a.def.update?.kind === 'apk' && b.confirmAlpineMigration !== true) fail(409, F.ALPINE_REFUSED);
    const verb = {install: 'Installing', update: 'Updating', remove: 'Removing', clear: 'Clearing'}[action];
    return job(p, `${verb} ${a.def.name}`, () => {
      if (action === 'update' && a.def.update?.kind === 'apk') p.alpineMigrationPending = false;
      a.installed = action !== 'remove'; if (action === 'install') a.enabled = true;
      if (action === 'remove') dropSharedCloud();
      if (action === 'install' && Array.isArray(a.def.requires)) {
        for (const depId of a.def.requires) {
          const dep = p.apps.find(x => x.def.id === depId);
          if (dep && !dep.installed) {
            dep.installed = true;
            dep.enabled = true;
            dep.update = {status: 'current', installedVersion: 'latest', availableVersion: 'latest', error: null, checkedAt: Math.floor(Date.now() / 1000)};
            F.serviceNames(dep.def).forEach(n => bump(p, n));
          }
        }
      }
      if (action === 'install' || action === 'clear' || (action === 'remove' && b.deleteData)) {
        a.loginPending = Boolean(a.def.authSetup);
        a.notice = null;
        a.setupNoticeDismissed = false;
        if (a.def.id === 'openmausbot') {
          p.openmausbot = {pairedCount: 0, code: null, expiresAt: null, url: null, autoMinted: false};
        }
        if (a.def.id === 't3code') {
          p.t3code = {linked: false, desired: false, revoked: false, relayUrl: null, linkMode: null, publishAgentActivity: false, publishAuthUrl: null, publishAuthCode: null, requestStatus: null, requestCode: null, requestFor: null, requestExpiresAt: null, pairToken: null, pairExpiresAt: null, pairUrl: null, agentToolsOn: false, agentToolsState: null, agentToolsError: null};
        }
      }
      if (action === 'update') {
        a.updatedAt = Date.now();
        const ver = a.update?.availableVersion || a.update?.installedVersion || 'latest';
        a.update = {status: 'current', installedVersion: ver, availableVersion: ver, error: null, checkedAt: Math.floor(Date.now() / 1000)};
      } else if (action === 'install') {
        a.update = {status: 'current', installedVersion: 'latest', availableVersion: 'latest', error: null, checkedAt: Math.floor(Date.now() / 1000)};
      } else if (action === 'remove') {
        a.update = null;
        // No saved Serve/Funnel route may linger for a removed app.
        if (p.tailscale.appRoutes) delete p.tailscale.appRoutes[id];
      }
      F.serviceNames(a.def).forEach(n => bump(p, n));
    });
  }
  function parent(root, rel, create = false) {
    const parts = rel.split('/').filter(Boolean), name = parts.pop(); let dir = root.tree;
    if (!name || [...parts, name].some(x => x === '.' || x === '..')) fail(403, 'Invalid path');
    for (const part of parts) {
      let next = dir.children.find(x => x.name === part);
      if (!next && create) { next = {name: part, dir: true, size: 0, modified: Date.now(), children: []}; dir.children.push(next); }
      if (!next?.dir) fail(404, 'Parent folder not found'); dir = next;
    }
    return {dir, name};
  }
  function fileData(file) {
    if (file.data) return Buffer.from(file.data);
    if (/\.(jpg|png)$/i.test(file.name)) return F.frame(8);
    if (/\.wav$/i.test(file.name)) return F.wav();
    if (/\.(mp4|webm)$/i.test(file.name)) return fs.readFileSync(path.join(__dirname, 'sample.webm'));
    return Buffer.from(`# ${file.name}\nHomedroid mock file. Uploads preserve their actual contents in memory.\n`);
  }
  function fileType(name) { return /\.(jpg|png)$/i.test(name) ? 'image/png' : /\.(mp4|webm)$/i.test(name) ? 'video/webm' : /\.wav$/i.test(name) ? 'audio/wav' : 'text/plain; charset=utf-8'; }
  const visibleFileRoots = p => p.files.filter(root => p.apps.find(a => a.def.id === root.id)?.installed ?? true);
  function filesRoute(p, s, method, b, raw, req, res, url) {
    const roots = visibleFileRoots(p);
    if (!s.length && method === 'GET') return send(res, roots.map(({tree, ...r}) => r));
    if (s[0] === 'transfers' && method === 'GET') return send(res, p.transfers);
    const root = need(roots.find(x => x.id === s[0]), 'No such location'), rel = url.searchParams.get('path') || '';
    if (rel.split('/').some(x => x === '..' || x === '.')) fail(403, 'Outside this location');
    const f = F.walk(root, rel), action = s[1];
    if (method === 'GET' && !action) {
      if (!f?.dir) fail(404, 'No such folder');
      return send(res, {root: root.id, label: root.label, free: root.free, entries: f.children.map(({children, data, ...e}) => e)});
    }
    if (method === 'GET' && action === 'download') {
      need(f, 'No such file');
      if (f.dir) {
        const entries = []; const visit = (n, prefix) => n.dir ? n.children.forEach(c => visit(c, prefix + n.name + '/')) : entries.push([prefix + n.name, fileData(n)]);
        visit(f, ''); if (!entries.length) entries.push([f.name + '/', Buffer.alloc(0)]);
        return download(req, res, url, (f.name || root.id) + '.zip', zip(entries), 'application/zip');
      }
      return download(req, res, url, f.name, fileData(f), fileType(f.name));
    }
    if (method === 'PUT' && !action) {
      if (f && !url.searchParams.has('overwrite')) fail(409, 'File already exists');
      if (f?.dir) fail(409, 'A folder has this name');
      const {dir, name} = parent(root, rel, true);
      dir.children = dir.children.filter(x => x.name !== name);
      dir.children.push({name, dir: false, size: raw.length, modified: Date.now(), data: raw});
      return send(res, ok, 201);
    }
    if (method === 'POST' && action === 'mkdir') {
      if (f) fail(409, 'Already exists');
      const {dir, name} = parent(root, rel, true); dir.children.push({name, dir: true, size: 0, modified: Date.now(), children: []}); return send(res, ok);
    }
    if (method === 'POST' && action === 'move') {
      need(f); if (F.walk(root, b.to)) fail(409, 'Destination already exists');
      if (b.to.startsWith(rel + '/')) fail(400, 'Cannot move a folder inside itself');
      const dest = parent(root, b.to, true), src = parent(root, rel); src.dir.children = src.dir.children.filter(x => x !== f); f.name = dest.name; dest.dir.children.push(f); return send(res, ok);
    }
    if (method === 'DELETE' && !action) { need(f); const src = parent(root, rel); src.dir.children = src.dir.children.filter(x => x !== f); return send(res, ok); }
    if (method === 'POST' && action === 'fetch') {
      const from = phoneById(b.from), sourceRoot = need(visibleFileRoots(from).find(r => r.id === b.root)), source = need(F.walk(sourceRoot, b.path));
      if (f) fail(409, 'Destination already exists');
      const dest = parent(root, rel, true), transfer = {id: String(p.nextTransfer++), name: dest.name, state: 'running', done: 0, total: F.treeSize(source), move: !!b.move, error: null};
      p.transfers.push(transfer);
      later(() => { const copy = structuredClone(source); copy.name = dest.name; dest.dir.children.push(copy); transfer.state = 'done'; transfer.done = transfer.total;
        if (b.move) { const src = parent(sourceRoot, b.path); src.dir.children = src.dir.children.filter(x => x !== source); } });
      return send(res, transfer);
    }
    return false;
  }
  function addCapture(p, ext) { const name = `${Date.now()}-${crypto.randomUUID()}.${ext}`; p.camera.files.unshift({name, bytes: ext === 'jpg' ? 412331 : ext === 'wav' ? 64044 : 18220114}); return name; }
  async function cameraRoute(p, s, method, b, req, res, url) {
    if (!p.cameraEnabled) fail(409, 'Enable the IPCam module first');
    const c = p.camera, action = s.join('/');
    if (method === 'GET' && !action) return send(res, F.cameraState(p));
    if (method === 'GET' && s[0] === 'files') { const f = need(c.files.find(x => x.name === s[1]), 'No such capture'); return download(req, res, url, f.name, fileData(f), fileType(f.name)); }
    if (method === 'GET' && action === 'audio') {
      const sequence = Math.floor((Date.now() - c.mic.startedAt) / 100), after = +(url.searchParams.get('after') || sequence);
      return send(res, {running: c.mic.running, rate: 16000, sequence, chunks: c.mic.running ? Array.from({length: Math.min(4, Math.max(0, sequence - after))}, (_, i) => ({sequence: sequence - i, pcm: F.pcm(1600, (sequence - i) * 1600).toString('base64')})).reverse() : []});
    }
    if (method === 'GET' && action === 'live/frame') {
      await new Promise(resolve => later(resolve, Math.round(delayMs * 180 / 800)));
      if (!c.live && !c.monitor.id) return send(res, Buffer.alloc(0), 204);
      return send(res, F.frame(++c.frame, p.variant === 'self' ? 0 : 40), 200, {'Content-Type': 'image/png', 'X-Frame': String(c.frame)});
    }
    if (method !== 'POST') return false;
    if (!['photo', 'record', 'stop', 'torch', 'live/start', 'live/stop', 'microphone/start', 'microphone/stop', 'announce', 'settings', 'storage', 'monitor/start', 'monitor/stop'].includes(action)) return false;
    if (['photo', 'record', 'torch', 'live/start', 'monitor/start', 'settings'].includes(action)) need(c.cameras.find(x => x.id === b.id), 'Unknown camera');
    if (!c.armed && !['settings', 'storage'].includes(action)) fail(409, 'Enable IPCam access in the phone app');
    switch (action) {
      case 'photo': if (c.busy || c.recording || c.monitor.id) fail(409, 'Camera is busy'); c.busy = true; later(() => { c.busy = false; addCapture(p, 'jpg'); }); break;
      case 'record': if (c.busy || c.recording || c.monitor.id) fail(409, 'Camera is busy'); c.recording = true; c.selected = b.id; break;
      case 'stop': if (c.recording) addCapture(p, 'mp4'); c.recording = c.busy = false; c.selected = null; break;
      case 'torch': c.torch = b.enabled ? b.id : null; break;
      case 'live/start': c.live = b.id; break;
      case 'live/stop': c.live = null; break;
      case 'monitor/start': c.monitor.id = c.live = b.id; break;
      case 'monitor/stop': c.monitor.id = null; c.monitor.recording = false; break;
      case 'microphone/start': Object.assign(c.mic, {running: true, recording: !!b.record, startedAt: Date.now()}); break;
      case 'microphone/stop': if (c.mic.recording) addCapture(p, 'wav'); c.mic.running = c.mic.recording = false; break;
      case 'announce': if (!b.text?.trim() || b.text.length > 500) fail(400, 'Enter a message of up to 500 characters'); break;
      case 'settings': { const {id, ...settings} = b; Object.assign(c.settings[id], settings); return send(res, {saved: true}); }
      case 'storage': if (!Number.isInteger(b.quotaMb) || b.quotaMb < 128 || b.quotaMb > 102400) fail(400, 'Storage must be between 128 and 102400 MB'); c.quotaMb = b.quotaMb; return send(res, {saved: true});
    }
    send(res, F.cameraJson(p));
  }
  function aiRoute(p, s, method, b, req, res) {
    const a = p.ai, action = s.join('/');
    if (method === 'GET' && !action) return send(res, F.aiJson(p));
    if (method === 'GET' && action === 'routines') return send(res, F.routinesJson(p));
    if (method === 'GET' && action === 'briefs') return send(res, p.briefs);
    if (method === 'DELETE' && s[0] === 'briefs') { p.briefs = s[1] ? p.briefs.filter(x => x.id !== s[1]) : []; return send(res, ok); }
    if (method === 'DELETE' && s.length === 2) {
      if (s[0] === 'routines') p.routines = p.routines.filter(x => x.id !== s[1]);
      else if (s[0] === 'providers') { a.providers = a.providers.filter(x => x.id !== s[1]); if (a.fallback.startsWith(s[1] + '/')) a.fallback = ''; }
      else if (s[0] === 'files') { a.files = a.files.filter(x => x.file !== s[1]); if (a.localModel === s[1]) a.localModel = null; }
      else return false;
      return send(res, ok);
    }
    if (method !== 'POST') return false;
    if (action === 'chat') {
      if (!a.enabled) fail(409, 'Turn on AI first');
      const model = need(F.aiModels(p).find(x => x.id === b.model), 'No such model');
      res.writeHead(200, {'Content-Type': 'text/event-stream', 'Cache-Control': 'no-store', 'X-Homedroid-Where': model.local ? 'local' : 'cloud', 'X-Homedroid-Model': model.name, 'X-Homedroid-Note': 'Simulated response for visual testing'});
      const words = 'This is a simulated reply from your Homedroid demo. **Your server is online.** You can manage services in Modules, browse Files, or check the Cluster for other phones. No message was sent to a cloud service.'.split(' ');
      let i = 0;
      const tick = () => { if (res.destroyed) return; if (i === words.length) return res.end('data: [DONE]\n\n'); res.write('data: ' + JSON.stringify({choices: [{delta: {content: words[i++] + ' '}}]}) + '\n\n'); later(tick, Math.round(delayMs * 35 / 800)); }; tick(); return;
    }
    if (action === 'settings') {
      if (b.localModel && !a.files.some(x => x.file === b.localModel)) fail(400, 'Download that model first');
      if ('contextSize' in b && (b.contextSize < 512 || b.contextSize > 32768)) fail(400, 'Context must be 512–32768 tokens');
      for (const k of ['localModel', 'contextSize', 'threads', 'device', 'modelsDir', 'fallback']) if (k in b) a[k] = b[k];
      a.loadingUntil = Date.now() + delayMs; return send(res, ok);
    }
    if (action === 'key') { a.key = 'hd-' + F.hex(40); return send(res, ok); }
    if (action === 'providers') {
      if (!['openai', 'gemini', 'compatible'].includes(b.type)) fail(400, 'Pick a service type');
      if (b.type !== 'compatible' && !b.apiKey) fail(400, 'Paste an API key');
      const provider = {id: b.id || F.hex(8), type: b.type, name: b.name || (b.type === 'gemini' ? 'Google Gemini' : 'OpenAI'), baseUrl: b.baseUrl || 'https://api.openai.com/v1', hasKey: !!b.apiKey, models: ['demo-model']};
      a.providers = a.providers.filter(x => x.id !== provider.id).concat(provider); return send(res, provider);
    }
    if (s[0] === 'providers' && s[2] === 'refresh') return send(res, need(a.providers.find(x => x.id === s[1])));
    if (action === 'download') {
      if (a.download?.state === 'running') fail(409, 'Another model is downloading');
      const entry = F.AI_CATALOG.find(x => x.id === b.id);
      const file = entry?.file || String(b.url || '').split('/').pop().split('?')[0];
      if (!entry && (!String(b.url).startsWith('https://') || !/^[\w.-]+\.gguf$/.test(file))) fail(400, 'Paste an https:// link to a .gguf file');
      if (a.files.some(x => x.file === file)) fail(409, 'Model already downloaded');
      const d = a.download = {name: entry?.name || file, file, state: 'running', done: 0, total: entry?.bytes || 100000000, error: null};
      const tick = () => { if (d.state !== 'running') return; d.done = Math.min(d.total, d.done + Math.ceil(d.total / 5)); if (d.done === d.total) { d.state = 'done'; a.files.push({file, bytes: d.total}); } else later(tick); }; later(tick);
      return send(res, d);
    }
    if (action === 'download/cancel') { if (a.download) a.download.state = 'cancelled'; return send(res, ok); }
    if (action === 'runtime/install' || action === 'runtime/upload') return send(res, job(p, 'Installing llama.cpp', () => { a.runtimeInstalled = true; a.runtimeOutdated = false; }));
    if (action === 'benchmark') {
      const result = job(p, 'Benchmarking AI', () => { a.benchmarking = false; a.benchmark = {model: a.localModel, bytes: 1117320736, at: Date.now(), cpu: {pp: 61, tg: 12}, gpu: {pp: 142, tg: 17, name: 'Demo GPU', device: 'Vulkan0'}}; });
      a.benchmarking = true; return send(res, result);
    }
    if (action === 'speak') { p.lastSpoken = b.text; return send(res, ok); }
    if (action === 'routines') {
      if (!b.name?.trim()) fail(400, 'Enter a name');
      const checked = F.briefingOptions(b.options); if (checked.error) fail(400, checked.error);
      const routine = {...b, options: checked.options, id: b.id || F.hex(8)};
      p.routines = p.routines.filter(x => x.id !== routine.id).concat(routine); return send(res, routine);
    }
    if (action === 'routines/place') { if (!b.name?.trim()) fail(400, 'Enter a place'); return send(res, {place: b.name + ' (demo result)', lat: 51.50853, lon: -0.12574}); }
    if (action === 'routines/settings') {
      for (const k of ['email', 'ntfy', 'telegram']) if (b[k]) {
        const {password, token, ...safe} = b[k]; Object.assign(p.routineSettings[k], safe);
        if (password) p.routineSettings[k].hasPassword = true;
        if (token) p.routineSettings[k].hasToken = true;
      }
      return send(res, ok);
    }
    if (s[0] === 'routines' && s[2] === 'run') {
      const r = need(p.routines.find(x => x.id === s[1])); if (p.routineRunning) fail(409, 'A routine is running');
      p.routineRunning = r.id;
      later(() => { p.routineRunning = null; r.lastRun = Date.now(); r.lastError = null; p.briefs.unshift({id: F.hex(8), routine: r.id, name: r.name, time: Date.now(), seconds: 2, model: r.model, where: 'local', text: '**Demo brief:** Your phone is online. Check Modules for services that need attention.', delivery: {}}); });
      return send(res, ok);
    }
    return false;
  }
  function networkRoute(p, s, method, b, res) {
    const n = p.network, action = s.join('/');
    if (method === 'GET' && action === 'enabled') return send(res, {enabled: n.enabled});
    if (method === 'GET' && !action) {
      if (n.serverUntil < Date.now() && n.jobs.server) n.jobs.server.running = false;
      return send(res, F.networkJson(p));
    }
    if (!n.enabled) fail(409, 'Turn on Network tools in Modules first');
    if (method !== 'POST') return false;
    if (action === 'discover') {
      n.discovery.running = true; n.discovery.started = Date.now();
      later(() => { if (!n.discovery.running) return; n.discovery.running = false; n.discovery.devices = [
        {ip: '192.168.1.1', name: 'Home router', sources: ['ssdp', 'tcp'], ports: [80, 443], lastSeen: Date.now()},
        {ip: '192.168.1.10', name: 'Living room NAS', sources: ['mdns', 'tcp'], ports: [22, 443, 5000], lastSeen: Date.now()},
        {ip: '192.168.1.40', name: 'Gaming PC', sources: ['tcp'], ports: [3389], lastSeen: Date.now() - 86400000}]; }); return send(res, ok);
    }
    if (action === 'discover/cancel') { n.discovery.running = false; return send(res, ok); }
    if (action === 'server') { n.serverUntil = Date.now() + 15000; n.jobs.server = {kind: 'server', running: !!b.enabled, cancelled: false, output: b.enabled ? 'Server listening on 5201\nWaiting for a demo client…' : 'Server stopped', error: null}; return send(res, ok); }
    if (s[0] === 'cancel') { const j = need(n.jobs[s[1]]); j.running = false; j.cancelled = true; return send(res, ok); }
    if (s[0] === 'run' && ['ping', 'tcp', 'traceroute', 'dns', 'scan', 'http', 'whois', 'iperf', 'speed'].includes(s[1])) {
      const kind = s[1]; if (n.jobs[kind]?.running) fail(409, 'Tool is already running');
      if (kind !== 'speed' && !String(b.host || b.url || '').trim()) fail(400, 'Enter a host or URL');
      const j = n.jobs[kind] = {kind, running: true, cancelled: false, output: `Starting ${kind} (simulated)\n`, error: null, tcpFallback: false, result: null};
      later(() => {
        if (j.cancelled) return; j.running = false;
        const outputs = {ping: '4 packets transmitted, 4 received, 0% packet loss\nrtt min/avg/max = 1.2/2.1/3.4 ms', tcp: 'Connected to port ' + (b.port || 443) + ' in 2.4 ms', traceroute: '1 192.168.1.1  1.4 ms\n2 10.10.0.1  5.2 ms\n3 destination  12.1 ms', dns: 'example.com. 300 IN A 93.184.215.14', scan: '22/tcp open ssh\n80/tcp open http\n443/tcp open https', http: 'HTTP/2 200\nserver: demo\ncontent-type: text/html', whois: 'Domain Name: EXAMPLE.COM\nRegistry: IANA (simulated)', iperf: '[SUM] sender 412 Mbits/sec\n[SUM] receiver 398 Mbits/sec', speed: 'Download 92.4 Mbps; upload 24.8 Mbps; connection latency 12 ms'};
        j.output += outputs[kind];
        if (kind === 'http') j.result = {Status: 200, DNS: .004, Connect: .012, TLS: .024, FirstByte: .055, Total: .082, certExpiry: '2027-05-01'};
        if (kind === 'iperf') j.result = {sentMbps: 412, receivedMbps: 398};
        if (kind === 'ping' && b.host === 'denied') { j.error = 'Operation not permitted'; j.tcpFallback = true; j.output = 'This phone does not allow ping from apps.'; }
      }); return send(res, ok);
    }
    return false;
  }
  async function route(req, res) {
    const url = new URL(req.url, 'http://localhost'), method = req.method;
    const shareAsset = S.ASSETS[url.pathname];
    if (shareAsset && method === 'GET') {
      const body = fs.readFileSync(path.join(F.ASSETS, shareAsset));
      return send(res, body, 200, {...S.PAGE_HEADERS, 'Content-Type': MIME[path.extname(shareAsset)]});
    }
    if (url.pathname === S.API || url.pathname.startsWith(`${S.API}/`)) {
      const action = url.pathname.slice(S.API.length + 1);
      if (method !== 'POST' || !S.ACTIONS.has(action)) fail(404, 'No such share endpoint');
      if (!S.browserAllowed(req.headers)) fail(403, 'Use the share page from its own address');
      const length = +req.headers['content-length'];
      if (url.search || !(length >= 2 && length <= 64 * 1024) || req.headers['content-type']?.split(';')[0].trim().toLowerCase() !== 'application/json') {
        fail(400, 'Expected a small JSON share request');
      }
      if (action === 'create' && !authorized(req)) fail(401, 'Log in first');
      const {body} = await readBody(req);
      const scope = S.LOBBY_ACTIONS.has(action) && !req.headers['cf-connecting-ip'] ? req.headers.origin : null;
      return send(res, directShare(action, body, scope), 200, S.NO_STORE);
    }
    if (!url.pathname.startsWith('/api/')) {
      if (method !== 'GET') fail(404, 'Not found');
      const rel = ['/', '/index.html', '/dashboard.html'].includes(url.pathname) || isTabPath(url.pathname) ? 'dashboard.html' : decodeURIComponent(url.pathname.slice(1));
      const moduleIcon = /^module-icons\/[a-z0-9-]+\.png$/.test(rel);
      if (rel !== 'dashboard.html' && rel !== 'favicon.svg' && !moduleIcon && !/^(vendor|guides)\/[\w.-]+$/.test(rel)) fail(404, 'Not found');
      const filename = path.join(F.ASSETS, rel); if (!fs.existsSync(filename)) fail(404, 'Not found');
      const stat = fs.statSync(filename), key = stat.mtimeMs + ':' + stat.size;
      let entry = ASSETS_CACHE.get(filename);
      if (!entry || entry.key !== key) { const raw = fs.readFileSync(filename); entry = {key, raw, gzip: zlib.gzipSync(raw)}; ASSETS_CACHE.set(filename, entry); }
      const etag = '"' + key + '"', headers = {'Content-Type': MIME[path.extname(filename)] || 'application/octet-stream', 'Content-Security-Policy': CSP, 'X-Frame-Options': 'DENY', 'Referrer-Policy': 'no-referrer', ETag: etag, 'Cache-Control': 'no-cache', Vary: 'Accept-Encoding'};
      if (req.headers['if-none-match'] === etag) return send(res, Buffer.alloc(0), 304, headers);
      const gzip = /gzip/.test(req.headers['accept-encoding'] || ''); if (gzip) headers['Content-Encoding'] = 'gzip';
      return send(res, gzip ? entry.gzip : entry.raw, 200, headers);
    }
    const {body: b, raw} = await readBody(req);
    if (url.pathname === '/api/login' && method === 'POST') {
      const viewer = cluster.self.viewerPassword && b.password === cluster.self.viewerPassword;
      if (b.password !== cluster.self.password && !viewer) fail(401, 'Wrong password');
      return newSession(res, b.password === cluster.self.password ? 'admin' : 'viewer');
    }
    // A read API token answers like a viewer login (mirrors Dashboard: same endpoints, same redactions).
    const readToken = !cluster.self.sessions.has(session(req)) && tokenOf(req);
    if (isViewer(req) || readToken?.scope === 'read') {
      // A viewer session: read-only GETs with secrets removed, everything else 403 (mirrors Dashboard.viewerRoute).
      if (readToken && (/^\/api\/tokens(\/|$)/.test(url.pathname) || method !== 'GET' || !V.allowed(method, url.pathname, url.searchParams))) fail(403, 'This API token can only read the overview, status and settings, like a viewer login');
      if (readToken) readToken.lastUsed = Date.now();
      if (!V.allowed(method, url.pathname, url.searchParams)) fail(403, 'This login is view-only');
      if (method === 'POST') { cluster.self.viewerSessions.delete(session(req)); return send(res, ok, 200, {'Set-Cookie': cookie('')}); }
      const view = url.pathname.slice(5);
      if (view === 'session') return send(res, {role: 'viewer'});
      const p = cluster.self, views = {status: F.status, overview: p => ({status: F.status(p), modules: F.modules(p), deploys: F.deploys(p), services: F.services(p)}), settings: F.settings, modules: F.modules, job: F.job, services: F.services, deploys: F.deploys, update: F.updateJson};
      return send(res, V.redact(view, views[view](p)));
    }
    if (!authorized(req)) fail(401, 'Log in first');
    if (!cluster.self.sessions.has(session(req)) && req.headers.authorization === 'Bearer ' + cluster.self.password) {
      cluster.self.passwordBearerUsed = Date.now();
      res.setHeader('Deprecation', 'true');
    }
    const token = !cluster.self.sessions.has(session(req)) && tokenOf(req);
    if (token) {
      // As on the phone: tokens never manage tokens, and read tokens only read (never a terminal).
      if (/^\/api\/tokens(\/|$)/.test(url.pathname)) fail(403, "API tokens can't manage API tokens; use the dashboard");
      token.lastUsed = Date.now();
    }
    let s = url.pathname.slice(5).split('/').filter(Boolean).map(decodeURIComponent), p = cluster.self;
    if (s[0] === 'nodes') { p = phoneById(s[1]); if (!p.online) fail(502, `${p.name} is offline or unreachable`); s = s.slice(2); }
    const action = s.join('/');
    if (method === 'POST' && action === 'logout') { cluster.self.sessions.delete(session(req)); return send(res, ok, 200, {'Set-Cookie': cookie('')}); }
    if (s[0] === 'tokens') {
      // Like Dashboard.tokensRoute: only a logged-in browser on this phone, never another phone.
      if (p !== cluster.self || !cluster.self.sessions.has(session(req))) fail(403, 'Manage API tokens from the dashboard on this phone');
      const now = Date.now();
      const list = () => ({tokens: [...apiTokens()].sort((a, c) => c.created - a.created)
        .map(({secret, ...t}) => ({...t, expired: t.expires > 0 && t.expires <= now})), passwordUsed: cluster.self.passwordBearerUsed || 0});
      if (method === 'GET' && s.length === 1) return send(res, list());
      if (method === 'POST' && s.length === 1) {
        const name = String(b.name || '').trim(), days = typeof b.days === 'number' ? b.days : -1;
        if (!name || name.length > 40) fail(400, 'Name the token, in up to 40 characters, like "backup script"');
        if (!['read', 'admin'].includes(b.scope)) fail(400, 'Choose what the token may do: read or admin');
        if (!Number.isInteger(days) || days < 0 || days > 3650) fail(400, 'Choose when the token expires: in 1 to 3650 days, or never');
        if (apiTokens().filter(t => !(t.expires && t.expires <= now)).length >= 20) fail(400, 'You have 20 tokens; revoke one you no longer use first');
        const t = {id: F.hex(12), name, scope: b.scope, created: now, expires: days ? now + days * 86400000 : 0, lastUsed: 0,
          secret: 'hdt_' + crypto.randomBytes(32).toString('base64url')};
        apiTokens().push(t);
        return send(res, {...list(), token: t.secret, id: t.id}); // the only time the token is sent
      }
      if (method === 'DELETE' && s.length === 2) {
        const i = apiTokens().findIndex(t => t.id === s[1]);
        if (i < 0) fail(404, 'No such API token');
        apiTokens().splice(i, 1);
        return send(res, list());
      }
      fail(404, 'No such API tokens endpoint');
    }
    if (action === 'ui/prefs') {
      // Dashboard customization, as the phone stores it. MOCK_NO_PREFS=1 behaves like an older phone without the endpoint.
      if (process.env.MOCK_NO_PREFS) fail(404, 'Not found');
      if (method === 'GET') return send(res, cluster.uiPrefs || {});
      if (req.headers['x-homedroid-request'] !== '1') fail(403, 'Missing X-Homedroid-Request header');
      if (method === 'PUT') {
        if (!b || typeof b !== 'object' || Array.isArray(b)) fail(400, 'Preferences must be a JSON object');
        if (raw.length > 256 * 1024) fail(413, 'Preferences are limited to 256 KB');
        cluster.uiPrefs = {...b, updated: Date.now()};
        return send(res, cluster.uiPrefs);
      }
      if (method === 'DELETE') { cluster.uiPrefs = null; return send(res, {}); }
      return unknown(req, res);
    }
    if (s[0] === 'cluster') {
      if (method === 'GET' && s.length === 1) return send(res, clusterJson());
      if (method === 'POST') {
        if (action === 'cluster/name') { if (!b.name?.trim()) fail(400, 'Enter a name'); cluster.self.name = b.name.trim(); }
        else if (action === 'cluster/discover') { cluster.discovering = true; later(() => { cluster.discovering = false; cluster.discovered = [{id: 'new-phone', name: 'Kitchen phone', address: '192.168.1.52', port: 8801, member: cluster.members.some(m => m.id === 'new-phone')}]; }); }
        else if (action === 'cluster/pair') {
          if (!b.address?.trim()) fail(400, 'Enter the other phone’s address');
          const outgoing = cluster.outgoing = {name: 'Kitchen phone', state: 'waiting', code: '4829163057'};
          later(() => { if (cluster.outgoing !== outgoing) return; outgoing.state = 'approved'; if (!cluster.members.some(m => m.id === 'new-phone')) cluster.members.push(F.createPhone({id: 'new-phone', name: 'Kitchen phone', model: 'Google Pixel 6', ips: ['192.168.1.52'], variant: 'member'})); }, delayMs * 3);
        } else if (action === 'cluster/pair/cancel') cluster.outgoing = null;
        else if (action === 'cluster/leave') cluster.members = [];
        else if (s[1] === 'members' && s[3] === 'remove') { phoneById(s[2]); cluster.members = cluster.members.filter(m => m.id !== s[2]); }
        else if (s[1] === 'requests' && ['approve', 'reject'].includes(s[3])) { const r = need(cluster.pending.find(x => x.id === s[2])); if (s[3] === 'approve') cluster.members.push(F.createPhone({id: r.id, name: r.name, model: r.model, ips: [r.address], variant: 'member'})); cluster.pending = cluster.pending.filter(x => x !== r); }
        else return unknown(req, res);
        return send(res, ok);
      }
    }
    if (method === 'GET' && action === 'diagnostics') {
      const t = new Date(), pad = n => String(n).padStart(2, '0');
      const name = `homedroid-diagnostics-${t.getUTCFullYear()}${pad(t.getUTCMonth() + 1)}${pad(t.getUTCDate())}-${pad(t.getUTCHours())}${pad(t.getUTCMinutes())}${pad(t.getUTCSeconds())}.txt`;
      const body = Buffer.from(F.diagnostics(p, t));
      res.writeHead(200, {'Content-Type': 'text/plain; charset=utf-8', 'Content-Disposition': `attachment; filename="${name}"`, 'Cache-Control': 'no-store', 'Content-Length': body.length});
      return res.end(body);
    }
    if (method === 'GET') {
      const views = {status: F.status, overview: p => ({status: F.status(p), modules: F.modules(p), deploys: F.deploys(p), services: F.services(p)}), settings: F.settings, modules: F.modules, job: F.job, services: F.services, deploys: F.deploys, update: F.updateJson, tailscale: F.tailscaleJson};
      if (views[action]) { if (action === 'update' && url.searchParams.has('refresh')) p.update.checkedAt = Math.floor(Date.now() / 1000); return send(res, views[action](p)); }
    }
    if (method === 'GET' && action === 'session') return send(res, {role: 'admin'});
    if (method === 'POST' && action === 'settings/viewer-password') {
      if (b.currentPassword !== p.password) fail(403, 'Incorrect password');
      if (b.clear) p.viewerPassword = '';
      else {
        const pw = String(b.password ?? '');
        if (pw.length < 12 || pw.length > 128 || /[\x00-\x1f\x7f]/.test(pw)) fail(400, 'Use 12–128 characters without control characters');
        if (pw === p.password) fail(400, 'The viewer password must differ from the admin password');
        p.viewerPassword = pw;
      }
      p.viewerSessions.clear();
      return send(res, ok);
    }
    if (method === 'POST' && action === 'settings') return saveSettings(p, b, req, res);
    if (method === 'POST' && action === 'modules/check-updates') {
      if (p.job.running) fail(409, 'another install is running');
      if (!p.updateChecking) {
        p.updateChecking = true;
        later(() => {
          p.updateChecking = false;
          const t = Math.floor(Date.now() / 1000);
          for (const a of p.apps) if (a.installed && a.update) {
            if (a.update.status === 'error') a.update = {status: 'outdated', installedVersion: a.update.installedVersion || '2026.10.4', availableVersion: '2026.11.2', error: null, checkedAt: t};
            else a.update.checkedAt = t;
          }
        }, delayMs);
      }
      return send(res, F.modules(p));
    }
    if (method === 'POST' && action === 'modules/update-all') {
      if (p.job.running) fail(409, 'another install is running');
      const requested = Array.isArray(b.ids) && b.ids.length ? new Set(b.ids) : null;
      const targets = p.apps.filter(a => a.installed && a.update?.status === 'outdated' && (!requested || requested.has(a.def.id)));
      if (!targets.length) fail(409, 'No apps have updates available');
      if (p.alpineMigrationPending && targets.some(a => a.def.update?.kind === 'apk') && b.confirmAlpineMigration !== true) fail(409, F.ALPINE_REFUSED);
      const lines = targets.flatMap((a, i) => [`── Updating (${i + 1}/${targets.length}): ${a.def.name}`, ...F.installLines(a.def.name)]);
      job(p, `Updating ${targets.length} app${targets.length === 1 ? '' : 's'}`, () => {
        const t = Math.floor(Date.now() / 1000);
        if (targets.some(a => a.def.update?.kind === 'apk')) p.alpineMigrationPending = false;
        for (const a of targets) {
          a.updatedAt = Date.now();
          const ver = a.update?.availableVersion || a.update?.installedVersion || 'latest';
          a.update = {status: 'current', installedVersion: ver, availableVersion: ver, error: null, checkedAt: t};
          F.serviceNames(a.def).forEach(n => bump(p, n));
        }
      }, lines);
      return send(res, {ok: true, ids: targets.map(a => a.def.id)});
    }
    if (s[0] === 'modules' && s[1] === 'openmausbot' && s[2] === 'pair' && method === 'POST') {
      const a = p.apps.find(x => x.def.id === 'openmausbot');
      if (!a || !a.installed) fail(409, "OpenMausBot isn't installed");
      if (!a.enabled) fail(409, 'Turn OpenMausBot on first');
      const d = F.daemon(p, F.serviceNames(a.def)[0]);
      if (!d || d.state !== 'running') fail(409, "OpenMausBot isn't running");
      const code = `${Math.random().toString(36).slice(2, 6).toUpperCase()}-${Math.random().toString(36).slice(2, 6).toUpperCase()}`;
      const dns = p.core.tailscale ? `${p.tailscale.hostname}.tail1234.ts.net` : '';
      p.openmausbot = {
        pairedCount: p.openmausbot?.pairedCount ?? 0,
        code,
        expiresAt: F.now() + 10 * 60_000,
        url: dns ? `https://${dns}:8799/pair#code=${encodeURIComponent(code)}` : null,
        autoMinted: false,
      };
      return send(res, F.openmausbotJson(p));
    }
    if (s[0] === 'modules' && s[1] === 't3code' && method === 'POST') {
      const a = p.apps.find(x => x.def.id === 't3code');
      const requireRunning = () => {
        if (!a || !a.installed) fail(409, "T3 Code isn't installed");
        if (!a.enabled) fail(409, 'Turn T3 Code on first');
        const d = F.daemon(p, F.serviceNames(a.def)[0]);
        if (!d || d.state !== 'running') fail(409, "T3 Code isn't running");
      };
      // One switch per setting, matching Dashboard.t3CodeSwitch.
      if (['tailscale', 'push', 'connect', 'agent-tools'].includes(s[2]) && s.length === 3) {
        requireRunning();
        if (typeof b.enabled !== 'boolean') fail(400, 'enabled must be true or false');
        const now = F.t3codeJson(p), t3 = p.t3code = {...(p.t3code || {})};
        const none = {linked: false, desired: false, linkMode: null, relayUrl: null, publishAgentActivity: false, publishAuthUrl: null, publishAuthCode: null,
          requestStatus: null, requestCode: null, requestFor: null, requestExpiresAt: null};
        const code = () => `${Math.random().toString(36).slice(2, 6).toUpperCase().padEnd(4, 'X')}-${Math.random().toString(36).slice(2, 6).toUpperCase().padEnd(4, 'X')}`;
        if (s[2] === 'tailscale') {
          if (b.enabled && !p.core.tailscale) fail(409, 'Turn on Tailscale first');
          const routes = {...(p.tailscale.appRoutes || {})};
          if (b.enabled) routes.t3code = 'tailnet'; else delete routes.t3code;
          p.tailscale.appRoutes = routes;
          if (b.enabled) p.tailscale.proxy = true;
        } else if (s[2] === 'agent-tools') {
          t3.agentToolsOn = b.enabled;
          t3.agentToolsState = b.enabled ? 'ready' : null;
          t3.agentToolsError = null;
        } else if (s[2] === 'push') {
          if (b.enabled && now.connectOn) fail(502, 'T3 Connect already sends notifications');
          if (t3.linked) { if (t3.linkMode === 'publish_only') t3.publishAgentActivity = b.enabled; }
          else { const c = code(); Object.assign(t3, b.enabled ? {publishAuthUrl: `https://accounts.t3.codes/device?user_code=${c}`, publishAuthCode: c} : {publishAuthUrl: null, publishAuthCode: null}); }
        } else if (!b.enabled) {
          if (now.connectOn) Object.assign(t3, none);
        } else {
          const email = String(b.email || '').trim();
          const [local, domain = ''] = email.split('@');
          if (!email || email.length > 254 || email.startsWith('-') || !/^[A-Za-z0-9._%+\-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/.test(email) ||
            domain.startsWith('.') || domain.endsWith('.') || domain.includes('..')) fail(400, 'Enter a valid T3 Connect email address');
          if (!now.connectOn) Object.assign(t3, none, {requestStatus: 'pending', requestCode: code(), requestFor: `${local[0]}***@${domain}`, requestExpiresAt: new Date(F.now() + 7 * 86_400_000).toISOString()});
        }
        return send(res, F.t3codeJson(p));
      }
      if (s[2] === 'pair' && s.length === 3) {
        requireRunning();
        if (!p.core.tailscale || !F.t3codeJson(p).tailscaleOn) fail(409, "Turn on Tailscale in T3 Code's settings first");
        const token = (Math.random().toString(36).slice(2) + Math.random().toString(36).slice(2)).slice(0, 12).toUpperCase();
        const dns = p.core.tailscale ? `${p.tailscale.hostname}.tail1234.ts.net` : '';
        p.t3code = {
          ...(p.t3code || {}),
          pairToken: token,
          pairExpiresAt: F.now() + 5 * 60_000,
          pairUrl: dns ? `https://${dns}:3773/pair#token=${encodeURIComponent(token)}` : null,
        };
        return send(res, F.t3codeJson(p));
      }
    }
    // Optional gentle-shell-server + phone access toggles under gentle-shell settings, matching Dashboard.kt.
    if (s[0] === 'modules' && s[1] === 'gentle-shell' && s[2] === 'server' && method === 'POST') {
      need(p.apps.find(a => a.def.id === 'gentle-shell' && a.installed), 'Gentle Shell is not installed');
      if (typeof b.serverEnabled !== 'boolean') fail(400, 'serverEnabled must be true or false');
      if (b.phoneAccess !== undefined && typeof b.phoneAccess !== 'boolean') fail(400, 'phoneAccess must be true or false');
      p.gentleShellServer = b.serverEnabled;
      if (b.phoneAccess !== undefined) p.gentleShellPhoneAccess = b.phoneAccess;
      return send(res, {ok: true, serverEnabled: p.gentleShellServer, phoneAccess: !!p.gentleShellPhoneAccess});
    }
    // Optional Engram Cloud hosting settings, credentials, rotation, and local enroll, matching Dashboard.kt.
    if (s[0] === 'modules' && s[1] === 'gentle-engram' && s[2] === 'cloud') {
      const a = need(p.apps.find(x => x.def.id === 'gentle-engram' && x.installed), 'Gentle Engram is not installed');
      const projectRe = /^[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}$/;
      const normProjects = raw => {
        const t = String(raw ?? '').trim();
        if (!t || t.length > 2048) return null;
        if (t === '*') return '*';
        const parts = [...new Set(t.split(/[,\s]+/).map(x => x.trim()).filter(Boolean))];
        if (!parts.length || (parts.includes('*') && parts.length > 1)) return null;
        if (parts.some(x => x !== '*' && !projectRe.test(x))) return null;
        return parts.join(',');
      };
      if (s.length === 3 && method === 'POST') {
        const cur = F.engramCloudJson(p);
        const enabled = b.enabled !== undefined ? (typeof b.enabled === 'boolean' ? b.enabled : fail(400, 'enabled must be true or false')) : cur.enabled;
        const tailscaleOn = b.tailscaleOn !== undefined ? (typeof b.tailscaleOn === 'boolean' ? b.tailscaleOn : fail(400, 'tailscaleOn must be true or false')) : cur.tailscaleOn;
        const localAutosync = b.localAutosync !== undefined ? (typeof b.localAutosync === 'boolean' ? b.localAutosync : fail(400, 'localAutosync must be true or false')) : cur.localAutosync;
        let allowedProjects = cur.allowedProjects;
        if (b.allowedProjects !== undefined) {
          if (typeof b.allowedProjects !== 'string') fail(400, 'allowedProjects must be a string');
          allowedProjects = normProjects(b.allowedProjects);
          if (!allowedProjects) fail(400, 'Enter * or comma-separated project names');
        }
        const nextTs = enabled && tailscaleOn;
        if (enabled && localAutosync && !nextTs) fail(400, 'Turn on Tailscale private access for Engram Cloud first (Engram requires HTTPS for bearer tokens)');
        if (nextTs && !p.core.tailscale) fail(409, 'Turn on Tailscale first');
        const routes = {...(p.tailscale.appRoutes || {})};
        if (nextTs) routes['gentle-engram-cloud'] = 'tailnet';
        else delete routes['gentle-engram-cloud'];
        p.tailscale.appRoutes = routes;
        if (enabled && localAutosync) p.tailscale.proxy = true;
        p.engramCloud = {
          ...(p.engramCloud || {}),
          enabled,
          allowedProjects,
          localAutosync: enabled && nextTs && localAutosync,
          cloudToken: enabled ? (p.engramCloud?.cloudToken || F.hex(32)) : p.engramCloud?.cloudToken || null,
          adminToken: enabled ? (p.engramCloud?.adminToken || F.hex(32)) : p.engramCloud?.adminToken || null,
          enrolled: p.engramCloud?.enrolled || [],
        };
        const shared = enabled && F.sharedPostgres(p);
        if (shared) p.engramCloud.sharedSticky = true;
        // The Cloud daemon only exists while the shared module can serve it (Services.enabled).
        const ready = !shared || F.sharedPostgresReady(p);
        if (enabled && a.enabled) {
          if (!shared) bump(p, 'gentle-engram-postgres', false);
          if (ready) bump(p, 'gentle-engram-cloud', false);
        } else { delete p.svc['gentle-engram-postgres']; delete p.svc['gentle-engram-cloud']; }
        return send(res, F.engramCloudJson(p), 200, {'Cache-Control': 'no-store'});
      }
      if (s.length === 4 && s[3] === 'credentials' && method === 'GET') {
        if (!p.engramCloud?.enabled) fail(409, 'Enable Engram Cloud in settings first');
        return send(res, F.engramCloudCredentials(p), 200, {'Cache-Control': 'no-store'});
      }
      if (s.length === 4 && s[3] === 'rotate' && method === 'POST') {
        if (!p.engramCloud?.enabled) fail(409, 'Enable Engram Cloud in settings first');
        p.engramCloud.cloudToken = F.hex(32);
        if (b.rotateAdmin) p.engramCloud.adminToken = F.hex(32);
        return send(res, F.engramCloudCredentials(p), 200, {'Cache-Control': 'no-store'});
      }
      if (s.length === 4 && s[3] === 'enroll' && method === 'POST') {
        if (!p.engramCloud?.enabled) fail(409, 'Enable Engram Cloud in settings first');
        if (!a.enabled) fail(409, 'Turn Gentle Engram on first');
        const proj = String(b.project || '').trim();
        if (!proj || proj === '*' || !projectRe.test(proj)) fail(400, 'Enter a valid project name');
        p.engramCloud.enrolled = [...new Set([...(p.engramCloud.enrolled || []), proj])];
        return send(res, {ok: true, project: proj}, 200, {'Cache-Control': 'no-store'});
      }
    }
    // OCI Compose stacks API, matching Dashboard.kt.
    if (s[0] === 'stacks' && s.length === 1 && method === 'GET') {
      return send(res, {stacks: p.stacks || [], job: F.job(p)});
    }
    if (s[0] === 'stacks' && s.length === 1 && method === 'POST') {
      const name = String(b.name || '').trim();
      const yaml = String(b.yaml || '');
      if (!name) fail(400, 'Stack name is required');
      if (!/^\s*services:\s*$/m.test(yaml)) fail(400, "Missing top-level 'services:' section");
      const id = name.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '') || 'stack';
      const stack = {id, name, yaml, enabled: true, createdAt: Math.floor(F.now() / 1000),
        services: [{name: 'app', image: 'nginx:1.27-alpine', daemon: `stack-${id}-app`, state: 'running', restarts: 0, ports: []}]};
      p.stacks = [...(p.stacks || []).filter(x => x.id !== id), stack];
      return send(res, {ok: true, stack});
    }
    if (s[0] === 'stacks' && s.length === 2 && method === 'PUT') {
      const st = (p.stacks || []).find(x => x.id === s[1]);
      if (!st) fail(404, `Unknown stack ${s[1]}`);
      st.yaml = String(b.yaml || st.yaml);
      return send(res, {ok: true, stack: st});
    }
    if (s[0] === 'stacks' && s.length === 3 && s[2] === 'toggle' && method === 'POST') {
      const st = (p.stacks || []).find(x => x.id === s[1]);
      if (!st) fail(404, `Unknown stack ${s[1]}`);
      if (typeof b.enabled !== 'boolean') fail(400, 'enabled must be true or false');
      st.enabled = b.enabled;
      st.services.forEach(sv => { sv.state = b.enabled ? 'running' : 'stopped'; });
      return send(res, {ok: true, enabled: st.enabled});
    }
    if (s[0] === 'stacks' && s.length === 3 && s[2] === 'pull' && method === 'POST') {
      const st = (p.stacks || []).find(x => x.id === s[1]);
      if (!st) fail(404, `Unknown stack ${s[1]}`);
      return send(res, {ok: true});
    }
    if (s[0] === 'stacks' && s.length === 2 && method === 'DELETE') {
      const prev = (p.stacks || []).length;
      p.stacks = (p.stacks || []).filter(x => x.id !== s[1]);
      if (p.stacks.length === prev) fail(404, `Unknown stack ${s[1]}`);
      return send(res, {ok: true});
    }
    // Custom OCI containers: CRUD + docker run / compose import (mirrors CustomAppsCore + Dashboard.customModulesRoute).
    if (s[0] === 'modules' && s[1] === 'custom') {
      const customList = () => p.apps.filter(a => a.def.custom);
      const slugify = v => String(v || '').trim().toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 40).replace(/-+$/, '');
      const reserved = new Set(['ssh', 'web', 'tunnel', 'tailscale', 'camera', 'ai', 'wol', 'ir', 'battery', 'solver', 'repeater', 'network', 'custom', 'check-updates', 'update-all', 'minecraft', ...p.apps.filter(a => !a.def.custom).map(a => a.def.id)]);
      const splitArgs = raw => Array.isArray(raw) ? raw.map(String).filter(Boolean) : String(raw || '').trim().split(/\s+/).filter(Boolean);
      const normalize = (body, existingId = null) => {
        const name = String(body.name || '').trim();
        if (!name || name.length > 60) fail(400, 'Enter a name (1–60 characters without control characters)');
        const slug = slugify(String(body.id || '').trim() || name).replace(/^custom-/, '').slice(0, 33).replace(/-+$/, '')
          || slugify(String(body.image || '').split('@')[0].split('/').pop().split(':')[0]);
        const id = existingId || (slug ? `custom-${slug}` : '');
        if (!/^[a-z0-9][a-z0-9-]{1,39}$/.test(id)) fail(400, 'Module ID must be 2–40 lowercase letters, numbers or hyphens');
        if (reserved.has(id)) fail(400, `The ID "${id}" is reserved by a built-in module; choose another name or ID`);
        const image = String(body.image || '').trim();
        if (!image || /\s/.test(image) || image.includes('..')) fail(400, 'Enter a valid container image, like traefik/whoami:v1.10.3 or ghcr.io/org/app:tag');
        const port = Number(body.port || 0);
        if (!Number.isInteger(port) || (port !== 0 && (port < 1024 || port > 65535 || port === 8080 || port === 8800 || port === 8801))) fail(400, 'Choose port 0 (none) or a port between 1024 and 65535 not reserved by Homedroid');
        return {
          id, name, image, description: String(body.description || '').trim(), port, openable: port > 0 && body.openable !== false,
          env: body.env && typeof body.env === 'object' ? body.env : {},
          volumes: Array.isArray(body.volumes) ? body.volumes : [],
          storageGuestPath: body.storageGuestPath ? String(body.storageGuestPath).trim() : null,
          storageLabel: body.storageGuestPath ? (body.storageLabel || `${name} data`) : null,
          entrypoint: splitArgs(body.entrypoint), args: splitArgs(body.args),
          workdir: body.workdir ? String(body.workdir).trim() : null,
          sysvipc: !!body.sysvipc, registryUser: String(body.registryUser || '').trim(),
          hasRegistryPassword: !!body.hasRegistryPassword,
        };
      };
      const toAppDef = cfg => ({
        id: cfg.id, name: cfg.name, description: cfg.description,
        port: cfg.port, openable: cfg.openable, size: '', custom: true, images: {server: cfg.image},
        services: [{name: 'server', image: 'server'}], update: {kind: 'oci-remote'},
        storage: cfg.storageGuestPath ? {path: cfg.storageGuestPath, label: cfg.storageLabel} : null,
      });
      if (s.length === 2 && method === 'GET') {
        return send(res, {apps: customList().map(a => ({...a.customConfig}))});
      }
      if (s.length === 3 && s[2] === 'import' && method === 'POST') {
        const text = String(b.text || '').trim();
        if (!text) fail(400, 'Paste a docker run command or docker-compose.yml snippet');
        const warnings = [];
        let name = '', image = '', port = 0, env = {}, volumes = [], args = [];
        if (/^(?:docker|podman)\s+/.test(text)) {
          const toks = text.replace(/\\\r?\n/g, ' ').split(/\s+/).filter(Boolean);
          let i = toks[1] === 'container' ? 3 : 2;
          while (i < toks.length) {
            const t = toks[i++];
            if (image) { args.push(t); continue; }
            if (t === '--name') name = toks[i++] || '';
            else if (t === '-p' || t === '--publish') { const pNum = Number(String(toks[i++] || '').split(':')[0]); if (pNum >= 1024 && pNum <= 65535) port = pNum; else if (pNum > 0) warnings.push({text: 'Port %1 cannot be used: choose 1024 to 65535 and set the app to listen there', args: [String(pNum)]}); }
            else if (t === '--privileged') warnings.push({text: '%1 is not supported and was skipped. The image runs with Homedroid’s own access', args: [t]});
            else if (t === '-e' || t === '--env') { const kv = toks[i++] || ''; const eq = kv.indexOf('='); if (eq > 0) env[kv.slice(0, eq)] = kv.slice(eq + 1); }
            else if (t === '-v' || t === '--volume') { const parts = String(toks[i++] || '').split(':'); if (parts.length >= 2) volumes.push({name: slugify(parts[0]) || 'data', guestPath: parts[1]}); }
            else if (!t.startsWith('-')) image = t;
          }
        } else {
          const img = /^\s*image:\s*['"]?([^\s'"#]+)/m.exec(text)?.[1] || '';
          image = img;
          name = /^\s*container_name:\s*['"]?([^\s'"#]+)/m.exec(text)?.[1] || '';
          const pm = /^\s*-\s*['"]?(\d+):/m.exec(text)?.[1];
          if (pm && Number(pm) >= 1024) port = Number(pm);
        }
        if (!image) fail(400, 'No container image found');
        if (!name) name = image.split('/').pop().split(':')[0].replace(/^./, c => c.toUpperCase());
        return send(res, {config: {id: `custom-${slugify(name)}`, name, image, port, openable: port > 0, env, volumes, entrypoint: [], args, workdir: null, sysvipc: false, registryUser: '', hasRegistryPassword: false}, warnings});
      }
      if (s.length === 2 && method === 'POST') {
        const cfg = normalize(b);
        if (p.apps.some(a => a.def.id === cfg.id)) fail(400, `A custom container with ID "${cfg.id}" already exists`);
        cfg.hasRegistryPassword = !!b.registryPassword;
        const entry = {def: toAppDef(cfg), customConfig: cfg, installed: false, enabled: true, storageDir: null, update: {status: 'current', installedVersion: cfg.image.split(':').pop(), availableVersion: cfg.image.split(':').pop(), error: null, checkedAt: Math.floor(Date.now() / 1000)}};
        p.apps.push(entry);
        const installNow = !!b.install;
        if (installNow) {
          job(p, `Installing ${cfg.name}`, () => { entry.installed = entry.enabled = true; F.serviceNames(entry.def).forEach(n => bump(p, n)); });
        }
        return send(res, {ok: true, app: cfg, installing: installNow});
      }
      if (s.length === 3 && method === 'GET') {
        const entry = need(p.apps.find(a => a.def.custom && a.def.id === s[2]), `No custom container ${s[2]}`);
        return send(res, {...entry.customConfig});
      }
      if (s.length === 3 && method === 'PUT') {
        const entry = need(p.apps.find(a => a.def.custom && a.def.id === s[2]), `No custom container ${s[2]}`);
        const prev = entry.customConfig;
        const next = normalize(b, s[2]);
        const registry = image => { const first = image.split('@')[0].split('/')[0]; return image.includes('/') && /[.:]|^localhost$/.test(first) ? first.toLowerCase() : 'docker.io'; };
        next.hasRegistryPassword = b.registryPassword ? true : !b.clearRegistryPassword && prev.hasRegistryPassword && registry(prev.image) === registry(next.image);
        entry.customConfig = next;
        entry.def = toAppDef(next);
        const imageChanged = prev.image !== next.image;
        let updating = false;
        if (entry.installed && imageChanged && b.updateNow && !p.job.running) {
          updating = true;
          job(p, `Updating ${next.name}`, () => { F.serviceNames(entry.def).forEach(n => bump(p, n)); });
        }
        return send(res, {ok: true, app: next, imageChanged, updating});
      }
      if (s.length === 3 && method === 'DELETE') {
        const idx = p.apps.findIndex(a => a.def.custom && a.def.id === s[2]);
        if (idx < 0) fail(404, `No custom container ${s[2]}`);
        if (p.apps[idx].installed) fail(409, `Remove ${p.apps[idx].def.name} first before deleting its definition`);
        p.apps.splice(idx, 1);
        return send(res, ok);
      }
      fail(404, 'No such custom container endpoint');
    }
    // The Paper server's settings and version picker, matching Dashboard.kt.
    if (s[0] === 'modules' && s[1] === 'minecraft' && s[2] === 'server' && (method === 'GET' || method === 'POST')) {
      need(p.apps.find(a => a.def.id === 'minecraft' && a.installed), 'Minecraft is not installed');
      if (method === 'GET') return send(res, F.minecraftServer(p));
      const m = p.minecraft;
      if (b.acceptEula != null && typeof b.acceptEula !== 'boolean') fail(400, 'acceptEula must be true or false');
      if (b.onlineMode != null && typeof b.onlineMode !== 'boolean') fail(400, 'onlineMode must be true or false');
      if (b.memoryMb != null && !Number.isInteger(b.memoryMb)) fail(400, 'memoryMb must be a whole number');
      if (b.players != null && !Number.isInteger(b.players)) fail(400, 'players must be a whole number');
      if (b.motd !== undefined && b.motd !== null && typeof b.motd !== 'string') fail(400, 'Server name must be text');
      if (b.memoryMb != null && (b.memoryMb < 512 || b.memoryMb > 2048)) fail(400, 'Memory must be between 512 and 2048 MB');
      if (b.players != null && (b.players < 1 || b.players > 100)) fail(400, 'Players must be between 1 and 100');
      let cleanMotd;
      if (b.motd !== undefined) {
        cleanMotd = b.motd === null ? '' : String(b.motd).trim().replace(/[\r\n]+/g, ' ');
        if (cleanMotd.length > 59) fail(400, 'The server name must be 59 characters or fewer');
      }
      if (b.acceptEula === true) m.eula = true;
      if (b.memoryMb != null) m.memoryMb = b.memoryMb;
      if (b.players != null) m.players = b.players;
      if (b.onlineMode != null) m.onlineMode = b.onlineMode;
      if (cleanMotd !== undefined) m.motd = cleanMotd;
      // The optimization knobs, the resource pack and the profile, as MinecraftCore.parsePatch/apply.
      const whole = (v, min, max) => Number.isInteger(v) && v >= min && v <= max;
      if (b.performanceProfile != null && !['low-ram', 'balanced', 'custom'].includes(b.performanceProfile)) fail(400, 'The performance profile must be low-ram, balanced or custom');
      if (b.viewDistance != null && !whole(b.viewDistance, 2, 10)) fail(400, 'View distance must be between 2 and 10');
      if (b.simulationDistance != null && !whole(b.simulationDistance, 2, 8)) fail(400, 'Simulation distance must be between 2 and 8');
      if (b.allowNether != null && typeof b.allowNether !== 'boolean') fail(400, 'allowNether must be true or false');
      if (b.networkCompressionThreshold != null && !(b.networkCompressionThreshold === -1 || whole(b.networkCompressionThreshold, 64, 1024))) fail(400, 'Network compression must be -1 or between 64 and 1024');
      if (b.gcProfile != null && !['default', 'low-ram-g1gc'].includes(b.gcProfile)) fail(400, 'The GC profile must be default or low-ram-g1gc');
      if (b.entityDensity != null && !['minimal', 'reduced', 'default'].includes(b.entityDensity)) fail(400, 'Entity density must be minimal, reduced or default');
      if (b.requireResourcePack != null && typeof b.requireResourcePack !== 'boolean') fail(400, 'requireResourcePack must be true or false');
      let cleanPack, cleanSha1, cleanPrompt;
      if (b.resourcePack !== undefined) {
        cleanPack = b.resourcePack === null ? '' : String(b.resourcePack).trim();
        if (cleanPack && (!/^https?:\/\//.test(cleanPack) || cleanPack.length > 512 || /[\x00-\x1f\x7f]/.test(cleanPack))) fail(400, 'The resource pack link must start with http:// or https:// and be 512 characters or fewer');
      }
      if (b.resourcePackSha1 !== undefined) {
        cleanSha1 = b.resourcePackSha1 === null ? '' : String(b.resourcePackSha1).trim().toLowerCase();
        if (cleanSha1 && !/^[0-9a-f]{40}$/.test(cleanSha1)) fail(400, 'The resource pack SHA-1 must be 40 lowercase hex characters');
      }
      if (b.resourcePackPrompt !== undefined) {
        cleanPrompt = b.resourcePackPrompt === null ? '' : String(b.resourcePackPrompt).replace(/[\r\n]+/g, ' ').trim();
        if (cleanPrompt.length > 120) fail(400, 'The resource pack prompt must be 120 characters or fewer');
      }
      const knobs = ['viewDistance', 'simulationDistance', 'allowNether', 'networkCompressionThreshold', 'gcProfile', 'entityDensity'];
      if (b.performanceProfile != null) m.performanceProfile = b.performanceProfile;
      for (const k of knobs) if (b[k] != null) m[k] = b[k];
      // A preset fills every optimization field this call did not spell out (contract E step 2).
      const preset = F.MINECRAFT_PRESETS[m.performanceProfile];
      if (preset && b.performanceProfile != null) for (const k of knobs) if (b[k] == null) m[k] = preset[k];
      // Individual posts recompute the stored profile by matching the resulting values (step 6).
      if (b.performanceProfile == null && knobs.some(k => b[k] != null)) {
        const match = Object.entries(F.MINECRAFT_PRESETS).find(([, v]) => knobs.every(k => m[k] === v[k]));
        m.performanceProfile = match ? match[0] : 'custom';
      }
      // Clearing the pack also clears its checksum and prompt, like removing the lines from server.properties.
      if (b.resourcePack !== undefined) {
        m.resourcePack = cleanPack;
        if (!cleanPack) { m.resourcePackSha1 = ''; m.resourcePackPrompt = ''; }
      }
      if (b.resourcePackSha1 !== undefined) m.resourcePackSha1 = cleanSha1;
      if (b.resourcePackPrompt !== undefined) m.resourcePackPrompt = cleanPrompt;
      if (b.requireResourcePack != null) m.requireResourcePack = b.requireResourcePack;
      const hasSettingsChange = b.memoryMb != null || b.players != null || b.onlineMode != null || b.motd !== undefined
        || b.performanceProfile != null || knobs.some(k => b[k] != null)
        || b.resourcePack !== undefined || b.resourcePackSha1 !== undefined || b.resourcePackPrompt !== undefined || b.requireResourcePack != null;
      const d = F.daemon(p, 'minecraft');
      return send(res, {...F.minecraftServer(p), restart: !!(hasSettingsChange && d && d.state === 'running')});
    }
    // Plugins in the Minecraft folder: .jar files are enabled, .jar.disabled files are not.
    if (s[0] === 'modules' && s[1] === 'minecraft' && s[2] === 'plugin' && s.length === 3 && method === 'POST') {
      need(p.apps.find(a => a.def.id === 'minecraft' && a.installed), 'Minecraft is not installed');
      if (typeof b.name !== 'string') fail(400, 'name must be text');
      if (typeof b.enabled !== 'boolean') fail(400, 'enabled must be true or false');
      const name = b.name.trim().replace(/\.disabled$/, '');
      if (!/^[A-Za-z0-9][A-Za-z0-9._-]*\.jar$/.test(name)) fail(400, 'Plugin name must be a .jar file name');
      const plugins = p.minecraft.plugins ||= [];
      const found = plugins.find(pl => pl.name === name);
      if (!found) fail(400, `Plugin not found: ${name}`);
      const changed = found.enabled !== b.enabled;
      found.enabled = b.enabled;
      // Plugins load on the next start, so only a real change on a running server needs a restart.
      const d = F.daemon(p, 'minecraft');
      return send(res, {plugin: {...found}, plugins: plugins.map(pl => ({...pl})), restart: !!(changed && d && d.state === 'running')});
    }
    // A .jar upload arrives as raw bytes; the form names it in the query string.
    if (s[0] === 'modules' && s[1] === 'minecraft' && s[2] === 'plugin' && s[3] === 'upload' && method === 'POST') {
      need(p.apps.find(a => a.def.id === 'minecraft' && a.installed), 'Minecraft is not installed');
      const name = (url.searchParams.get('name') || '').trim();
      if (!/^[A-Za-z0-9][A-Za-z0-9._-]*\.jar$/.test(name)) fail(400, 'Plugin name must be a .jar file name');
      if (raw.length > 64 * 1024 * 1024) fail(400, 'Plugins must be 64 MB or smaller');
      // Every jar is a ZIP, so a real upload starts with "PK\u0003\u0004".
      if (raw.length < 4 || raw.subarray(0, 4).toString('latin1') !== 'PK\u0003\u0004') fail(400, "That file isn't a plugin .jar");
      const plugins = p.minecraft.plugins ||= [];
      const entry = {name, enabled: true, sizeBytes: raw.length};
      const at = plugins.findIndex(pl => pl.name === name);
      if (at >= 0) plugins[at] = entry; else plugins.push(entry);
      const d = F.daemon(p, 'minecraft');
      return send(res, {plugin: {...entry}, plugins: plugins.map(pl => ({...pl})), restart: !!(d && d.state === 'running')});
    }
    // Removing a .jar: the name is validated like MinecraftCore.deletePlugin validates it.
    if (s[0] === 'modules' && s[1] === 'minecraft' && s[2] === 'plugin' && s[3] === 'delete' && method === 'POST') {
      need(p.apps.find(a => a.def.id === 'minecraft' && a.installed), 'Minecraft is not installed');
      if (typeof b.name !== 'string' || !b.name.trim()) fail(400, 'name must be text');
      const jar = b.name.trim().replace(/\.disabled$/, '');
      if (/[\\/]/.test(jar) || jar.includes('..') || !/^[A-Za-z0-9][A-Za-z0-9._-]*\.jar$/.test(jar)) fail(400, 'Plugin name must be a .jar file name');
      const plugins = p.minecraft.plugins ||= [];
      const at = plugins.findIndex(pl => pl.name === jar);
      if (at < 0) fail(400, `Plugin not found: ${jar}`);
      const [deleted] = plugins.splice(at, 1);
      const d = F.daemon(p, 'minecraft');
      return send(res, {deleted: {...deleted}, plugins: plugins.map(pl => ({...pl})), restart: !!(deleted.enabled && d && d.state === 'running')});
    }
    if (s[0] === 'modules' && s[1] === 'minecraft' && s[2] === 'versions' && method === 'GET') {
      need(p.apps.find(a => a.def.id === 'minecraft' && a.installed), 'Minecraft is not installed');
      if (p.paperOffline) fail(502, 'Could not reach PaperMC');
      return send(res, F.minecraftVersions(p));
    }
    if (s[0] === 'modules' && s[1] === 'minecraft' && s[2] === 'version' && method === 'POST') {
      need(p.apps.find(a => a.def.id === 'minecraft' && a.installed), 'Minecraft is not installed');
      if (p.job && p.job.running) fail(409, 'Another job is already running');
      if (typeof b.version !== 'string') fail(400, 'version must be text');
      const v = b.version.trim();
      const parts = v.split('.').map(Number);
      const supported = /^\d+\.\d+(?:\.\d+)?$/.test(v) && (parts[0] > 1 || (parts[0] === 1 && (parts[1] > 17 || (parts[1] === 17 && (parts[2] || 0) >= 1))));
      if (!supported) fail(400, 'Choose a supported Paper release version (1.17.1 or newer)');
      const j = F.paperJavaForVersion(v);
      const stamp = `${v}-100`;
      job(p, `Switching Minecraft to Paper ${v}`, () => {
        p.minecraft.version = stamp;
        p.minecraft.javaMajor = j;
        if (p.svc.minecraft) p.svc.minecraft = {state: 'running', restarts: 0};
      }, [
        `── Resolving Paper ${v}`,
        `Resolved Paper ${stamp} (Java ${j})`,
        `── Installing Java ${j} and Paper ${stamp}`,
        `OK: openjdk${j}-jre-headless`,
        `paper.jar: OK`,
      ]);
      return send(res, {ok: true, version: v, job: true});
    }
    if (method === 'GET' && s[0] === 'modules' && s.length === 3 && s[2] === 'connection') {
      const a = need(p.apps.find(a => a.def.id === s[1] && a.installed && a.def.connection), 'No module connection details');
      return send(res, {port: a.def.port, username: a.def.connection.username, password: 'mock-default-password'});
    }
    if (method === 'GET' && s[0] === 'modules' && s.length === 3 && s[2] === 'notice') {
      const a = need(p.apps.find(a => a.def.id === s[1] && a.installed && a.enabled && F.LOGIN_NOTICES[a.def.id]), 'No login details for this module');
      return send(res, {notice: F.loginNotice(a.def.id, false)}, 200, {'Cache-Control': 'no-store'});
    }
    if (method === 'POST' && s[0] === 'modules' && s.length === 3) return send(res, moduleAction(p, s[1], s[2], b));
    if (s[0] === 'services' && s.length === 3 && s[1] === 'solver' && s[2] === 'logs' && method === 'GET') {
      return send(res, {name: 'solver', lines: p.solverEnabled ? ['04:12:01 Listening on 127.0.0.1:8191', '04:12:09 GET example.org (up to 60s)', '04:12:09   page: challenge', '04:12:13   page: clear', '04:12:13   page ready, 2 cookies (cf_clearance included)', '04:12:13 example.org: answered in 4120 ms'] : []});
    }
    if (s[0] === 'services' && s.length === 3) {
      if (method === 'GET' && s[2] === 'logs') return send(res, need(F.logs(p, s[1]), 'Service is not running'));
      if (method === 'POST' && s[2] === 'restart') { need(F.daemon(p, s[1]), 'Service is not running'); bump(p, s[1], true); return send(res, ok); }
    }
    // Console pages: databases, documents, domains, logs, DDNS, firewall, MCP, deployment settings and hooks, MacroPads, desktop.
    if (['db', 'docs', 'domains', 'ddns', 'firewall', 'port-forwards', 'mcp', 'macropads', 'desktop', 'mail', 'repeater'].includes(s[0]) || (s[0] === 'deploys' && s.length >= 3 && ['settings', 'token', 'upload', 'pipeline', 'runs'].includes(s[2]))) {
      const handled = await X.route(extras, p, s, method, b, raw, url, res, send, {later, stepMs: jobStepMs, delayMs});
      if (handled !== false) return;
    }
    if (s[0] === 'deploys') {
      if (method === 'POST' && s.length === 1) {
        const upload = b.source === 'upload';
        if (!b.name?.trim() || (!upload && !b.repo) || !(b.port >= 1024 && b.port <= 65535)) fail(400, upload ? 'Enter a name and port' : 'Enter a name, repository URL and port');
        if (p.deploys.some(x => x.port === b.port || x.balanced?.port === b.port)) fail(400, `port ${b.port} is already used`);
        if (p.job.running) fail(409, 'Another job is running');
        const d = {...b, id: b.name.toLowerCase().replace(/[^\w-]/g, '-'), repo: upload ? '' : b.repo, source: b.source || 'git', branch: b.branch || 'main', env: b.env || {}, commit: null, detected: b.runtime === 'auto' ? 'node' : b.runtime, error: null,
          token: 'hd_' + F.hex(40), webhookSecret: upload ? '' : 'whsec_' + F.hex(40), balanced: b.balanced || null, pipeline: b.pipeline || []};
        if (p.deploys.some(x => x.id === d.id)) fail(400, `a deployment called ${d.id} already exists`); p.deploys.push(d);
        const created = {...F.deployJson(p, d), token: d.token, webhookSecret: d.webhookSecret};
        if (!upload) job(p, `Deploying ${d.name}`, () => { d.commit = F.hex(40); });
        return send(res, created);
      }
      if (method === 'POST' && s[2] === 'move') {
        const from = phoneById(b.from), d = need(from.deploys.find(x => x.id === s[1]));
        return send(res, job(p, `Moving ${d.name}`, () => { p.deploys.push(structuredClone(d)); if (b.removeSource) from.deploys = from.deploys.filter(x => x !== d); }));
      }
      if (method === 'POST' && s[2] === 'redeploy') { const d = need(p.deploys.find(x => x.id === s[1])); return send(res, job(p, `Deploying ${d.name}`, () => { d.commit = F.hex(40); d.error = null; bump(p, 'deploy-' + d.id); })); }
      if (method === 'DELETE' && s.length === 2) { need(p.deploys.find(x => x.id === s[1])); p.deploys = p.deploys.filter(x => x.id !== s[1]); return send(res, ok); }
    }
    if (s[0] === 'ssh' && s.length === 2 && ['keys', 'sessions', 'history'].includes(s[1])) {
      const key = s[1];
      if (method === 'GET') return send(res, p.ssh[key]);
      if (method === 'DELETE') { p.ssh[key] = key === 'keys' ? p.ssh.keys.filter(k => k.fingerprint !== url.searchParams.get('fingerprint')) : key === 'history' ? {phone: [], alpine: []} : []; return send(res, ok); }
      if (method === 'POST' && key === 'keys') {
        if (!/^ssh-(ed25519|rsa)\s+\S+/.test(b.key || '')) fail(400, 'Paste an SSH public key');
        const entry = {type: b.key.split(' ')[0], name: b.name || '', fingerprint: 'SHA256:' + crypto.createHash('sha256').update(b.key).digest('base64')}; p.ssh.keys.push(entry); return send(res, {fingerprint: entry.fingerprint, name: entry.name}, 201);
      }
    }
    if (s[0] === 'tailscale' && method === 'POST') {
      if (s.length === 1) {
        if ('loginServer' in b) { const server = normalizeLoginServer(b.loginServer); if (server === null) fail(400, 'Use an https:// address with a host for the login server, like https://headscale.example.com (no username, query or #)'); b.loginServer = server; }
        const {authKey, clearAuthKey, appRoutes, ...safe} = b; Object.assign(p.tailscale, safe); if (authKey) p.tailscale.hasAuthKey = true; if (clearAuthKey) p.tailscale.hasAuthKey = false; if (appRoutes) saveTailscaleAppRoutes(p, appRoutes);
      }
      else if (s[1] === 'login') p.tailscale.loggedOut = false;
      else if (s[1] === 'logout') p.tailscale.loggedOut = true;
      else return unknown(req, res); return send(res, ok);
    }
    if (s[0] === 'root') {
      // Same codes as Root.kt. The mock's root manager grants at once.
      const r = p.root, bad = (status, slug, error) => { throw Object.assign(new Error(error), {code: status, slug}); };
      const now = () => Math.floor(Date.now() / 1000);
      if (method === 'GET' && s.length === 1) return send(res, F.rootJson(p));
      if (method !== 'POST') return unknown(req, res);
      if (s.length === 1) {
        if (!('enabled' in b)) bad(400, 'invalid', 'Send "enabled"');
        r.enabled = !!b.enabled; r.granted = r.enabled ? true : null;
        if (!r.enabled) for (const f of Object.values(r.features)) if (f.enabled) f.last = {ok: true, code: 'ok', detail: '', time: now()};
        return send(res, F.rootJson(p));
      }
      const f = r.features[s[1]], hooks = F.ROOT_MOCK[s[1]] || {};
      if (!f) bad(404, 'no_feature', 'No such root feature');
      if (s.length === 2) {
        if (b.settings) f.settings = hooks.settings ? hooks.settings(b.settings, f.settings) : f.settings;
        const on = 'enabled' in b ? !!b.enabled : f.enabled;
        if (on && !(r.enabled && r.granted)) bad(409, 'no_root', 'Turn on root features and grant root access first');
        const was = f.enabled; f.enabled = on;
        const o = on ? (hooks.apply ? hooks.apply(p, f) : null) || {ok: true, code: 'ok'} : {ok: true, code: 'ok'};
        if (on || was) f.last = {ok: o.ok, code: o.code, detail: o.detail || '', time: now()};
        // Like Root.kt: a phone that can't do it at all keeps the switch off.
        if (on && o.code === 'unsupported') f.enabled = false;
        if (!o.ok) return send(res, {...F.rootJson(p), error: o.detail || o.code, code: o.code}, 502);
        return send(res, F.rootJson(p));
      }
      if (s.length === 3) {
        if (!(r.enabled && r.granted)) bad(409, 'no_root', 'Turn on root features and grant root access first');
        const o = hooks.action ? hooks.action(p, f, s[2], b) : null;
        if (!o) bad(404, 'not_found', 'No such action');
        f.last = {ok: o.ok, code: o.code, detail: o.detail || '', time: now()};
        return send(res, F.rootJson(p), o.ok ? 200 : 502);
      }
      return unknown(req, res);
    }
    if (s[0] === 'backups') return send(res, B.handle(p, method, s, b, {fail, job, query: url.searchParams}));
    if (s[0] === 'battery-guard') {
      // Errors carry the same codes as BatteryGuard.kt, so the page can show them in its own language.
      const g = p.batteryGuard, urlOk = u => u.length <= 2000 && /^https?:\/\/[^\s\/?#]+\S*$/i.test(u);
      const bad = (status, slug, error) => { throw Object.assign(new Error(error), {code: status, slug}); };
      if (method === 'GET' && s.length === 1) return send(res, F.batteryGuardJson(p));
      if (method === 'POST' && s.length === 1) {
        const low = 'low' in b ? b.low : g.low, high = 'high' in b ? b.high : g.high, m = 'method' in b ? String(b.method).toUpperCase() : g.method;
        if (!Number.isInteger(low) || low < 5 || low > 90) bad(400, 'low_range', 'Start charging between 5% and 90%');
        if (!Number.isInteger(high) || high < 20 || high > 100) bad(400, 'high_range', 'Stop charging between 20% and 100%');
        if (high - low < 10) bad(400, 'gap', 'Leave at least 10% between the two levels, so the plug isn\'t switched every few minutes');
        if (!['GET', 'POST'].includes(m)) bad(400, 'method', 'The request method must be GET or POST');
        const control = 'control' in b ? b.control : g.control;
        if (!['plug', 'root'].includes(control)) bad(400, 'control', 'Choose "plug" or "root" as the charging control');
        if (control === 'root' && g.control !== 'root' && !(p.root.enabled && p.root.granted)) bad(400, 'no_root', 'Turn on root features and grant root access first');
        const urls = {};
        for (const [k, what] of [['onUrl', 'on'], ['offUrl', 'off']]) {
          urls[k] = k in b && b[k] !== null ? String(b[k]).trim() : g[k];
          if (urls[k] && !urlOk(urls[k])) bad(400, what + '_url', `The "${what}" address should be a web address, like http://192.168.1.50/relay/0?turn=${what}`);
        }
        Object.assign(g, {low, high, method: m, control, ...urls, last: null}); if (control !== 'root' || ('enabled' in b && !b.enabled)) g.stopped = false; if ('enabled' in b) g.enabled = !!b.enabled;
        return send(res, F.batteryGuardJson(p));
      }
      if (method === 'POST' && s[1] === 'test' && s.length === 2) {
        if (!['on', 'off'].includes(b.action)) bad(400, 'action', 'Test "on" or "off"');
        if (g.control === 'root') bad(409, 'control', 'The charging control is root, not a smart plug');
        const url = b.action === 'on' ? g.onUrl : g.offUrl;
        if (!url) bad(409, `no_${b.action}_url`, `Save the "${b.action}" address first`);
        // The demo plug answers. Stand-ins for the failures: a host on .invalid can't be reached, and a path
        // with /redirect or /denied answers 302 or 401. No result ever quotes the address.
        const outcome = /\.invalid([:\/]|$)/i.test(url) ? {ok: false, code: 'unreachable', status: 0, text: 'Couldn\'t reach the plug'}
          : /\/redirect/.test(url) ? {ok: false, code: 'redirect', status: 302, text: 'The plug answered with a redirect (HTTP 302), which is not followed'}
          : /\/denied/.test(url) ? {ok: false, code: 'refused', status: 401, text: 'The plug answered HTTP 401, so it did not switch'}
          : {ok: true, code: 'answered', status: 200};
        g.last = {action: b.action, time: Math.floor(Date.now() / 1000), ok: outcome.ok, code: outcome.code, status: outcome.status};
        if (outcome.ok) p.charging = b.action === 'on';
        return outcome.ok ? send(res, F.batteryGuardJson(p)) : send(res, {...F.batteryGuardJson(p), error: outcome.text, code: outcome.code}, 502);
      }
      bad(404, 'not_found', 'No such battery guard endpoint');
    }
    if (s[0] === 'ir') {
      // Mirrors IrBlaster.kt / IrCore.kt: status is always served, transmitting needs the module on and an emitter.
      if (method === 'GET' && s.length === 1) return send(res, F.irJson(p));
      if (method === 'POST' && s[1] === 'transmit' && s.length === 2) {
        if (!p.ir.enabled) fail(409, 'Turn on the IR blaster in Modules first');
        if (!p.ir.available) fail(409, 'This phone has no IR emitter');
        const signal = F.irParse(b, p.ir.ranges);
        if (signal.error) fail(400, signal.error);
        p.ir.sent.push({frequency: signal.frequency, values: signal.pattern.length, time: Date.now()});
        return send(res, {ok: true, frequency: signal.frequency, values: signal.pattern.length, durationUs: signal.pattern.reduce((a, c) => a + c, 0)});
      }
      fail(404, 'No such endpoint');
    }
    if (s[0] === 'wol') {
      if (!p.wolEnabled) fail(409, 'Enable Wake on LAN first');
      if (method === 'GET' && s.length === 1) return send(res, F.wolJson(p));
      if (method === 'POST' && s[1] === 'devices') {
        if (!b.name?.trim() || !/^([\da-f]{2}[:-]){5}[\da-f]{2}$/i.test(b.mac || '')) fail(400, 'Enter a name and a valid MAC address');
        const d = {...b, id: b.id || F.hex(12)}; p.wol = p.wol.filter(x => x.id !== d.id).concat(d); return send(res, d);
      }
      if (method === 'DELETE' && s[1] === 'devices' && s.length === 3) { p.wol = p.wol.filter(x => x.id !== s[2]); return send(res, ok); }
      if (method === 'POST' && s[1] === 'wake') { if (b.id) need(p.wol.find(x => x.id === b.id)); return send(res, {sent: ['192.168.1.255']}); }
    }
    if (s[0] === 'update' && method === 'POST' && s[1] === 'settings') {
      // Mirrors Dashboard.saveUpdateSettings and AutoUpdateCore.apply: validate everything, then apply.
      for (const k of ['silentInstall', 'autoUpdate']) if (k in b && typeof b[k] !== 'boolean') fail(400, 'Invalid update preference');
      const m = {...p.update.modulesAuto};
      if ('modules' in b) {
        const w = b.modules; if (!w || typeof w !== 'object' || Array.isArray(w)) fail(400, 'Invalid automatic module update settings');
        if ('enabled' in w) { if (typeof w.enabled !== 'boolean') fail(400, 'Invalid automatic update preference'); m.enabled = w.enabled; }
        if ('start' in w) { if (typeof w.start !== 'string' || !/^([01]?\d|2[0-3]):[0-5]\d$/.test(w.start.trim())) fail(400, 'Enter the start time as HH:MM, like 03:00'); m.start = w.start.trim().padStart(5, '0'); }
        if ('hours' in w) { if (!Number.isInteger(w.hours) || w.hours < 1 || w.hours > 6) fail(400, 'Choose a window of 1 to 6 hours'); m.hours = w.hours; }
        if ('days' in w) { if (!Array.isArray(w.days) || !w.days.length || !w.days.every(d => Number.isInteger(d) && d >= 1 && d <= 7)) fail(400, 'Choose at least one day'); m.days = [...new Set(w.days)].sort(); }
      }
      const silent = 'silentInstall' in b ? b.silentInstall : p.update.silentInstall, auto = 'autoUpdate' in b ? b.autoUpdate : p.update.autoUpdate;
      Object.assign(p.update, {silentInstall: silent, autoUpdate: auto && silent, modulesAuto: m});
      return send(res, ok);
    }
    if (s[0] === 'update' && s[1] === 'allow-installs' && method === 'POST') {
      // The phone shows its own disclosure and opens Android's "Install unknown apps" page; the mock records the ask.
      p.update.allowAsks = (p.update.allowAsks || 0) + 1;
      return send(res, ok);
    }
    if (s[0] === 'update' && method === 'POST' && ['install', 'upload'].includes(s[1])) {
      if (['downloading', 'installing'].includes(p.update.state)) fail(409, 'An update is already running');
      p.update.state = 'downloading'; p.update.done = 0; p.update.total = p.update.latest.size;
      later(() => {
        p.update.done = p.update.total;
        // Android only skips its prompt for the installer of record; androidAsks simulates it asking anyway.
        if (p.update.silentInstall && p.update.androidAsks) { p.update.state = 'confirm'; return; }
        p.update.state = 'installing'; later(() => { p.version = p.update.latest.version; p.update.state = 'idle'; });
      }); return send(res, ok);
    }
    if (s[0] === 'files' && filesRoute(p, s.slice(1), method, b, raw, req, res, url) !== false) return;
    if (s[0] === 'camera' && await cameraRoute(p, s.slice(1), method, b, req, res, url) !== false) return;
    if (s[0] === 'ai' && aiRoute(p, s.slice(1), method, b, req, res) !== false) return;
    if (s[0] === 'network' && networkRoute(p, s.slice(1), method, b, res) !== false) return;
    if (action === 'terminal' && method === 'GET') return send(res, {error: 'WebSocket upgrade required'}, 426);
    unknown(req, res);
  }
  function unknown(req, res) { log(`[dashboard-mock] Unhandled ${req.method} ${req.url}`); send(res, {error: 'No such mock endpoint'}, 404); }
  const server = http.createServer((req, res) => route(req, res).catch(e => {
    if (!e.code || typeof e.code !== 'number') log(e.stack);
    if (!res.headersSent) send(res, {error: e.message || 'Mock server error', ...(e.slug ? {code: e.slug} : {})}, typeof e.code === 'number' ? e.code : 500,
      req.url.startsWith(S.API) ? S.NO_STORE : undefined);
    else res.end();
  }));
  // Minimal RFC 6455 terminal simulation. No PTY or host shell is ever opened.
  server.on('upgrade', (req, socket, head) => {
    const url = new URL(req.url, 'http://localhost');
    const match = /^\/api\/(?:nodes\/([^/]+)\/)?terminal$/.exec(url.pathname);
    let p = match?.[1] ? phones().find(x => x.id === decodeURIComponent(match[1])) : cluster.self;
    if (!match || !authorized(req) || !p?.online || !p.core.ssh) { socket.end('HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n'); return; }
    const accept = crypto.createHash('sha1').update(req.headers['sec-websocket-key'] + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest('base64');
    socket.write('HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ' + accept + '\r\n\r\n');
    const frame = (data, op = 2) => { data = Buffer.from(data); const h = Buffer.alloc(data.length < 126 ? 2 : 4); h[0] = 0x80 | op; h[1] = data.length < 126 ? data.length : 126; if (h.length === 4) h.writeUInt16BE(data.length, 2); if (!socket.destroyed) socket.write(Buffer.concat([h, data])); };
    frame('\x1b[36mHomedroid demo terminal\x1b[0m\r\nSimulated shell; try help, whoami, uptime or ls.\r\n$ ');
    let buffer = head, line = '';
    const parse = () => {
      while (buffer.length >= 2) {
        const opcode = buffer[0] & 15, masked = buffer[1] & 128; let size = buffer[1] & 127, offset = 2;
        if (size === 127) { socket.destroy(); return; }
        if (size === 126) { if (buffer.length < 4) return; size = buffer.readUInt16BE(2); offset = 4; }
        if (!masked) { socket.destroy(); return; }
        if (buffer.length < offset + 4 + size) return;
        const mask = buffer.subarray(offset, offset + 4), data = Buffer.from(buffer.subarray(offset + 4, offset + 4 + size)); buffer = buffer.subarray(offset + 4 + size);
        for (let i = 0; i < size; i++) data[i] ^= mask[i % 4];
        if (opcode === 8) { frame(data, 8); socket.end(); return; }
        if (opcode === 9) { frame(data, 10); continue; }
        if (opcode !== 2) continue; // Text messages are terminal resize JSON.
        for (const ch of data.toString()) {
          if (ch === '\r' || ch === '\n') {
            frame('\r\n'); const cmd = line.trim(); line = '';
            if (cmd === 'exit') { frame(Buffer.from([3, 232]), 8); socket.end(); return; }
            if (cmd === 'clear') frame('\x1b[2J\x1b[H');
            else if (cmd) { const out = {help: 'help  whoami  uptime  ls  clear  exit', whoami: 'u0_a312', uptime: 'up ' + Math.floor((Date.now() - p.bootAt) / 3600000) + ' hours', ls: 'www  backups  todo.md  server.log'}[cmd] || 'Demo only: no command was executed.'; frame(out + '\r\n'); p.ssh.history.phone.unshift({time: Math.floor(Date.now() / 1000), command: cmd}); }
            frame('$ ');
          } else if (ch === '\x7f') { if (line) { line = line.slice(0, -1); frame('\b \b'); } }
          else if (ch >= ' ') { line += ch; frame(ch); }
        }
      }
    };
    socket.on('data', data => { buffer = Buffer.concat([buffer, data]); parse(); }); socket.on('error', () => {}); if (head.length) parse();
  });
  server.on('close', () => { for (const timer of timers) clearTimeout(timer); });
  server.state = cluster;
  return server;
}
module.exports = {createMockServer, CSP};
if (require.main === module) {
  const port = Number(process.env.PORT || 8787), host = process.env.HOST || '127.0.0.1';
  const server = createMockServer();
  server.listen(port, host, () => console.log(`Homedroid mock: http://${host}:${server.address().port} — password: demo`));
  for (const sig of ['SIGINT', 'SIGTERM']) process.on(sig, () => { server.close(); server.closeAllConnections(); });
}
