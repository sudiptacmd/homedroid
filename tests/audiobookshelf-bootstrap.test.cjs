'use strict';

const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const net = require('node:net');
const http = require('node:http');
const { spawn } = require('node:child_process');
const { DatabaseSync } = require('node:sqlite');

const REPO_ROOT = path.resolve(__dirname, '..');
const ASSETS_DIR = path.join(REPO_ROOT, 'app/src/main/assets');
const BOOTSTRAP_PATH = path.join(ASSETS_DIR, 'audiobookshelf-bootstrap.cjs');
const CATALOG = JSON.parse(fs.readFileSync(path.join(ASSETS_DIR, 'apps.json'), 'utf8'));
const ABS_APP = CATALOG.find((a) => a.id === 'audiobookshelf');

const FAKE_SERVER_CODE = `'use strict';
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const { DatabaseSync } = require('node:sqlite');

const logPath = process.env.FAKE_ABS_LOG;
const configPath = process.env.CONFIG_PATH;
const port = Number(process.env.PORT || 13378);
const host = process.env.HOST || undefined;
const failStart = process.env.FAKE_FAIL_START === '1';
const ignoreFirstSigint = process.env.FAKE_IGNORE_FIRST_SIGINT === '1';
const unixSock = host && host.startsWith('unix/') ? host.slice(5) : null;

function appendLog(entry) {
  fs.appendFileSync(logPath, JSON.stringify({ ...entry, pid: process.pid, at: Date.now() }) + '\\n');
}

fs.mkdirSync(configPath, { recursive: true });
const dbPath = path.join(configPath, 'absdatabase.sqlite');
const db = new DatabaseSync(dbPath);
db.exec("CREATE TABLE IF NOT EXISTS users (id TEXT PRIMARY KEY, type TEXT NOT NULL, username TEXT NOT NULL, pash TEXT NOT NULL)");

function hasRoot() {
  const row = db.prepare("SELECT 1 AS ok FROM users WHERE type = 'root' LIMIT 1").get();
  return Boolean(row);
}

appendLog({ event: 'start', host: host ?? null, port: unixSock ? null : port, hasRoot: hasRoot() });

if (failStart) {
  appendLog({ event: 'fail-start' });
  db.close();
  process.exit(23);
}

const server = http.createServer((req, res) => {
  if (req.method === 'GET' && req.url === '/status') {
    const body = JSON.stringify({
      app: 'audiobookshelf',
      serverVersion: '2.38.0',
      isInit: hasRoot(),
    });
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(body);
    return;
  }
  if (req.method === 'POST' && req.url === '/init') {
    if (hasRoot()) {
      res.writeHead(500);
      res.end('Already initialized');
      return;
    }
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      try {
        const parsed = JSON.parse(Buffer.concat(chunks).toString('utf8'));
        const newRoot = parsed.newRoot || {};
        const username = newRoot.username || 'root';
        const pash = newRoot.password ? 'hash:' + newRoot.password : '';
        db.prepare("INSERT INTO users (id, type, username, pash) VALUES (?, 'root', ?, ?)").run(
          'root-' + Date.now(),
          username,
          pash
        );
        res.writeHead(200, { 'Content-Type': 'text/plain' });
        res.end('OK');
      } catch (err) {
        res.writeHead(400);
        res.end(String(err));
      }
    });
    return;
  }
  res.writeHead(404);
  res.end('Not found');
});

let sigintCount = 0;
process.on('SIGINT', () => {
  sigintCount++;
  appendLog({ event: 'sigint', count: sigintCount });
  if (ignoreFirstSigint && sigintCount === 1) {
    return;
  }
  server.close(() => {
    if (unixSock) {
      try { fs.rmSync(unixSock, { force: true }); } catch {}
    }
    try { db.close(); } catch {}
    process.exit(0);
  });
  if (sigintCount >= 2) {
    if (unixSock) {
      try { fs.rmSync(unixSock, { force: true }); } catch {}
    }
    try { db.close(); } catch {}
    process.exit(0);
  }
});

if (unixSock) {
  server.listen(unixSock, () => {
    // Upstream Audiobookshelf chmods the socket 0666 inside its listen callback.
    try { fs.chmodSync(unixSock, 0o666); } catch {}
    appendLog({ event: 'listening', host, address: unixSock });
  });
} else {
  server.listen(port, host, () => {
    appendLog({ event: 'listening', host: host ?? null, address: server.address() });
  });
}
`;

function reservePort() {
  return new Promise((resolve, reject) => {
    const srv = net.createServer();
    srv.unref();
    srv.on('error', reject);
    srv.listen(0, '127.0.0.1', () => {
      const { port } = srv.address();
      srv.close((err) => (err ? reject(err) : resolve(port)));
    });
  });
}

function httpRequest({ host = '127.0.0.1', port, socketPath = null, method = 'GET', reqPath = '/status', body = null }) {
  return new Promise((resolve, reject) => {
    const payload = body == null ? null : Buffer.from(JSON.stringify(body), 'utf8');
    const transport = socketPath ? { socketPath } : { host, port };
    const req = http.request(
      {
        ...transport,
        method,
        path: reqPath,
        headers: {
          Host: 'localhost',
          Connection: 'close',
          Accept: 'application/json',
          ...(payload
            ? {
                'Content-Type': 'application/json',
                'Content-Length': payload.length,
              }
            : {}),
        },
      },
      (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => {
          resolve({
            status: res.statusCode,
            text: Buffer.concat(chunks).toString('utf8'),
          });
        });
      }
    );
    req.on('error', reject);
    if (payload) req.write(payload);
    req.end();
  });
}

async function assertTcpRefused(port) {
  await assert.rejects(
    () => httpRequest({ port, reqPath: '/status' }),
    (err) => err && err.code === 'ECONNREFUSED',
    `TCP 127.0.0.1:${port} must stay closed during first-run setup`
  );
}

function readJsonLines(filePath) {
  if (!fs.existsSync(filePath)) return [];
  return fs
    .readFileSync(filePath, 'utf8')
    .split('\n')
    .filter(Boolean)
    .map((line) => JSON.parse(line));
}

async function waitFor(predicate, timeoutMs = 8000, label = 'condition') {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const value = await predicate();
    if (value) return value;
    await new Promise((r) => setTimeout(r, 30));
  }
  throw new Error(`Timed out waiting for ${label}`);
}

async function setupEnv(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'abs-bootstrap-'));
  const configDir = path.join(dir, 'config');
  const setupDir = path.join(configDir, '.setup');
  const sockPath = path.join(setupDir, 's.sock');
  const mediaDir = path.join(dir, 'media');
  const fakeServer = path.join(dir, 'fake-abs-server.cjs');
  const logFile = path.join(dir, 'fake-abs.log');
  fs.mkdirSync(configDir, { recursive: true });
  fs.mkdirSync(mediaDir, { recursive: true });
  fs.writeFileSync(fakeServer, FAKE_SERVER_CODE, 'utf8');

  const children = [];
  t.after(async () => {
    for (const child of children) {
      if (child.exitCode === null && child.signalCode === null) {
        try {
          process.kill(-child.pid, 'SIGKILL');
        } catch {
          try {
            child.kill('SIGKILL');
          } catch {}
        }
        await new Promise((r) => child.once('exit', r));
      }
    }
    fs.rmSync(dir, { recursive: true, force: true });
  });

  const port = await reservePort();
  const runSpec = ABS_APP.services[0].run;
  const noticeRe = new RegExp(ABS_APP.notice.pattern, 'm');

  function launchCatalogCommand(extraEnv = {}) {
    const child = spawn(runSpec[0], runSpec.slice(1), {
      cwd: dir,
      detached: true,
      env: {
        ...process.env,
        HOST: '0.0.0.0', // intentionally pre-set to verify script enforces unix socket first and unsets HOST for LAN
        PORT: String(port),
        CONFIG_PATH: configDir,
        MEDIA_PATH: mediaDir,
        HOMEDROID_HELPERS: ASSETS_DIR,
        ABS_SERVER_ENTRY: fakeServer,
        FAKE_ABS_LOG: logFile,
        ABS_BOOTSTRAP_POLL_MS: '40',
        ABS_BOOTSTRAP_PROMOTE_DELAY_MS: '120',
        ABS_BOOTSTRAP_STOP_TIMEOUT_MS: '300',
        ...extraEnv,
      },
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    children.push(child);
    let output = '';
    child.stdout.on('data', (d) => {
      output += d.toString();
    });
    child.stderr.on('data', (d) => {
      output += d.toString();
    });
    return {
      child,
      getOutput: () => output,
      stop: async () => {
        if (child.exitCode !== null || child.signalCode !== null) return;
        try {
          process.kill(-child.pid, 'SIGINT');
        } catch {
          child.kill('SIGINT');
        }
        await Promise.race([
          new Promise((r) => child.once('exit', r)),
          new Promise((r) => setTimeout(r, 2000)),
        ]);
      },
    };
  }

  return { dir, configDir, setupDir, sockPath, mediaDir, logFile, port, noticeRe, launchCatalogCommand };
}

test('fresh setup binds private Unix socket with closed TCP port, promotes to LAN after /init, and keeps notice format', async (t) => {
  const ctx = await setupEnv(t);
  // Pre-seed a stale socket file and permissive dir mode to verify cleanup + 0700 confinement.
  fs.mkdirSync(ctx.setupDir, { recursive: true, mode: 0o755 });
  fs.writeFileSync(ctx.sockPath, 'stale');

  const proc = ctx.launchCatalogCommand();

  const firstListening = await waitFor(
    () => readJsonLines(ctx.logFile).filter((e) => e.event === 'listening')[0],
    8000,
    'private socket listening'
  );
  const firstStart = readJsonLines(ctx.logFile).find((e) => e.event === 'start');
  assert.equal(firstStart.host, `unix/${ctx.sockPath}`);
  assert.equal(firstStart.port, null);
  assert.equal(firstListening.address, ctx.sockPath);
  assert.equal(fs.statSync(ctx.setupDir).mode & 0o777, 0o700, '.setup directory must stay 0700');
  assert.equal(fs.readFileSync(path.join(ctx.configDir, '.homedroid-auth-state'), 'utf8').trim(), 'pending');
  assert.match(proc.getOutput(), ctx.noticeRe);
  assert.match(proc.getOutput(), /First-run setup required — port 13378 stays closed/);

  await assertTcpRefused(ctx.port);

  const beforeInit = await httpRequest({ socketPath: ctx.sockPath, reqPath: '/status' });
  assert.equal(beforeInit.status, 200);
  assert.equal(JSON.parse(beforeInit.text).isInit, false);

  const initReply = await httpRequest({
    socketPath: ctx.sockPath,
    method: 'POST',
    reqPath: '/init',
    body: { newRoot: { username: 'librarian', password: 'correct-horse-battery' } },
  });
  assert.equal(initReply.status, 200);

  const secondListening = await waitFor(
    () => readJsonLines(ctx.logFile).filter((e) => e.event === 'listening')[1],
    8000,
    'LAN listening after init'
  );
  const starts = readJsonLines(ctx.logFile).filter((e) => e.event === 'start');
  assert.equal(starts.length, 2);
  assert.equal(starts[1].host, null, 'HOST must be unset for normal LAN bind after init');
  assert.notEqual(secondListening.address.address, '127.0.0.1');
  assert.equal(secondListening.address.port, ctx.port);
  assert.equal(fs.existsSync(ctx.setupDir), false, '.setup directory and socket must be removed after promotion');
  assert.equal(fs.readFileSync(path.join(ctx.configDir, '.homedroid-auth-state'), 'utf8').trim(), 'configured');
  assert.match(proc.getOutput(), /Admin account created; Audiobookshelf is now reachable on your network\./);

  const afterInit = await httpRequest({ port: ctx.port, reqPath: '/status' });
  assert.equal(afterInit.status, 200);
  assert.equal(JSON.parse(afterInit.text).isInit, true);

  const duplicateInit = await httpRequest({
    port: ctx.port,
    method: 'POST',
    reqPath: '/init',
    body: { newRoot: { username: 'attacker', password: 'override-password' } },
  });
  assert.equal(duplicateInit.status, 500);

  assert.ok(fs.existsSync(path.join(ctx.mediaDir, 'Audiobooks')));
  assert.ok(fs.existsSync(path.join(ctx.mediaDir, 'Podcasts')));
  await proc.stop();
});

test('normal LAN access starts directly without setup socket when root admin already exists', async (t) => {
  const ctx = await setupEnv(t);
  const dbPath = path.join(ctx.configDir, 'absdatabase.sqlite');
  const db = new DatabaseSync(dbPath);
  db.exec("CREATE TABLE users (id TEXT PRIMARY KEY, type TEXT NOT NULL, username TEXT NOT NULL, pash TEXT NOT NULL)");
  db.prepare("INSERT INTO users (id, type, username, pash) VALUES ('root-1', 'root', 'admin', 'hashed')").run();
  db.close();
  // Verify check mode cleans up any leftover setup socket directory from an earlier crash.
  fs.mkdirSync(ctx.setupDir, { recursive: true, mode: 0o700 });
  fs.writeFileSync(ctx.sockPath, 'leftover');

  const proc = ctx.launchCatalogCommand();
  const listening = await waitFor(
    () => readJsonLines(ctx.logFile).find((e) => e.event === 'listening'),
    8000,
    'direct LAN listening'
  );
  const starts = readJsonLines(ctx.logFile).filter((e) => e.event === 'start');
  assert.equal(starts.length, 1);
  assert.equal(starts[0].host, null);
  assert.equal(starts[0].hasRoot, true);
  assert.notEqual(listening.address.address, '127.0.0.1');
  assert.equal(fs.existsSync(ctx.setupDir), false);
  assert.equal(fs.readFileSync(path.join(ctx.configDir, '.homedroid-auth-state'), 'utf8').trim(), 'configured');
  assert.doesNotMatch(proc.getOutput(), /First-run setup required/);

  const statusReply = await httpRequest({ port: ctx.port, reqPath: '/status' });
  assert.equal(statusReply.status, 200);
  assert.equal(JSON.parse(statusReply.text).isInit, true);

  const initReply = await httpRequest({
    port: ctx.port,
    method: 'POST',
    reqPath: '/init',
    body: { newRoot: { username: 'attacker', password: 'override-password' } },
  });
  assert.equal(initReply.status, 500);

  await proc.stop();
});

test('bootstrap fails closed for non-root users, child crash, and SIGTERM before init', async (t) => {
  // 1. Database with only non-root user must report pending (exit 10)
  {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'abs-nonroot-'));
    t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
    const db = new DatabaseSync(path.join(dir, 'absdatabase.sqlite'));
    db.exec("CREATE TABLE users (id TEXT PRIMARY KEY, type TEXT NOT NULL, username TEXT NOT NULL, pash TEXT NOT NULL)");
    db.prepare("INSERT INTO users (id, type, username, pash) VALUES ('user-1', 'user', 'guest', 'hashed')").run();
    db.close();

    const bootstrap = require(BOOTSTRAP_PATH);
    const code = await bootstrap.runCheck({ configDir: dir });
    assert.equal(code, 10);
    assert.equal(fs.readFileSync(path.join(dir, '.homedroid-auth-state'), 'utf8').trim(), 'pending');
  }

  // 2. Child exiting before init aborts without ever launching a LAN listener and cleans setup socket
  {
    const ctx = await setupEnv(t);
    const proc = ctx.launchCatalogCommand({ FAKE_FAIL_START: '1' });
    const exitCode = await new Promise((resolve) => proc.child.once('exit', (code) => resolve(code)));
    assert.notEqual(exitCode, 0);
    const starts = readJsonLines(ctx.logFile).filter((e) => e.event === 'start');
    assert.equal(starts.length, 1);
    assert.equal(starts[0].host, `unix/${ctx.sockPath}`);
    assert.equal(fs.existsSync(ctx.setupDir), false);
    assert.equal(fs.readFileSync(path.join(ctx.configDir, '.homedroid-auth-state'), 'utf8').trim(), 'pending');
  }

  // 3. SIGTERM during bootstrap stops the socket child, cleans .setup, and never promotes to LAN
  {
    const ctx = await setupEnv(t);
    const proc = ctx.launchCatalogCommand();
    await waitFor(
      () => readJsonLines(ctx.logFile).find((e) => e.event === 'listening'),
      8000,
      'socket listening before SIGTERM'
    );
    await assertTcpRefused(ctx.port);
    const exited = new Promise((resolve) => proc.child.once('exit', (code, signal) => resolve({ code, signal })));
    try {
      process.kill(-proc.child.pid, 'SIGTERM');
    } catch {
      proc.child.kill('SIGTERM');
    }
    const outcome = await exited;
    assert.ok(outcome.signal === 'SIGTERM' || outcome.code !== 0);
    await waitFor(() => !fs.existsSync(ctx.setupDir), 2000, 'setup directory cleanup after SIGTERM');
    const starts = readJsonLines(ctx.logFile).filter((e) => e.event === 'start');
    assert.equal(starts.length, 1);
    assert.equal(starts[0].host, `unix/${ctx.sockPath}`);
    assert.equal(fs.readFileSync(path.join(ctx.configDir, '.homedroid-auth-state'), 'utf8').trim(), 'pending');
  }
});

test('dashboard promote-now marker bypasses grace delay and second SIGINT recovers hung shutdown', async (t) => {
  const ctx = await setupEnv(t);
  const proc = ctx.launchCatalogCommand({
    ABS_BOOTSTRAP_POLL_MS: '40',
    ABS_BOOTSTRAP_PROMOTE_DELAY_MS: '10000',
    ABS_BOOTSTRAP_STOP_TIMEOUT_MS: '150',
    FAKE_IGNORE_FIRST_SIGINT: '1',
  });

  await waitFor(
    () => readJsonLines(ctx.logFile).find((e) => e.event === 'listening'),
    8000,
    'initial socket listening'
  );
  await assertTcpRefused(ctx.port);

  const startedAt = Date.now();
  const initReply = await httpRequest({
    socketPath: ctx.sockPath,
    method: 'POST',
    reqPath: '/init',
    body: { newRoot: { username: 'admin', password: 'correct-horse-battery' } },
  });
  assert.equal(initReply.status, 200);
  fs.writeFileSync(path.join(ctx.configDir, '.homedroid-promote-now'), '1\n');

  const secondListening = await waitFor(
    () => readJsonLines(ctx.logFile).filter((e) => e.event === 'listening')[1],
    4000,
    'fast LAN promotion'
  );
  const elapsedMs = Date.now() - startedAt;
  assert.ok(elapsedMs < 3500, `expected immediate promotion well below 10s grace delay, took ${elapsedMs}ms`);
  assert.notEqual(secondListening.address.address, '127.0.0.1');
  assert.equal(secondListening.address.port, ctx.port);
  const sigints = readJsonLines(ctx.logFile).filter((e) => e.event === 'sigint');
  assert.ok(sigints.length >= 2, 'expected second SIGINT fallback after ignored first SIGINT');
  assert.equal(fs.existsSync(ctx.setupDir), false);
  assert.equal(fs.readFileSync(path.join(ctx.configDir, '.homedroid-auth-state'), 'utf8').trim(), 'configured');
  assert.equal(fs.existsSync(path.join(ctx.configDir, '.homedroid-promote-now')), false);

  await proc.stop();
});
