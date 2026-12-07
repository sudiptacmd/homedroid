'use strict';

const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const { spawn } = require('node:child_process');

const STATE_FILE = '.homedroid-auth-state';
const PROMOTE_FILE = '.homedroid-promote-now';
const SETUP_DIR = '.setup';
const SETUP_SOCKET = 's.sock';
const DB_FILE = 'absdatabase.sqlite';
const STATE_PENDING = 'pending';
const STATE_CONFIGURED = 'configured';

function writeFileAtomic(filePath, content) {
  fs.mkdirSync(path.dirname(filePath), { recursive: true });
  const tmp = `${filePath}.tmp.${process.pid}.${Date.now()}`;
  fs.writeFileSync(tmp, content, 'utf8');
  fs.renameSync(tmp, filePath);
}

function resolveSetupSocket(configDir) {
  return path.join(path.resolve(configDir), SETUP_DIR, SETUP_SOCKET);
}

function prepareSetupSocket(configDir) {
  const sockPath = resolveSetupSocket(configDir);
  const setupDir = path.dirname(sockPath);
  try {
    const stat = fs.lstatSync(setupDir);
    if (stat.isSymbolicLink() || !stat.isDirectory()) {
      fs.rmSync(setupDir, { recursive: true, force: true });
    }
  } catch {}
  fs.mkdirSync(setupDir, { recursive: true, mode: 0o700 });
  fs.chmodSync(setupDir, 0o700);
  fs.rmSync(sockPath, { force: true });
  return sockPath;
}

function cleanupSetupSocket(configDir) {
  const setupDir = path.dirname(resolveSetupSocket(configDir));
  try {
    fs.rmSync(setupDir, { recursive: true, force: true });
  } catch {}
}

async function hasRootUserWithNodeSqlite(dbPath) {
  const { DatabaseSync } = require('node:sqlite');
  const db = new DatabaseSync(dbPath, { readOnly: true });
  try {
    try {
      db.exec('PRAGMA busy_timeout = 3000');
    } catch {}
    const row = db.prepare("SELECT 1 AS ok FROM users WHERE type = 'root' LIMIT 1").get();
    return Boolean(row);
  } finally {
    try {
      db.close();
    } catch {}
  }
}

function hasRootUserWithSqlite3(dbPath) {
  const sqlite3 = require(path.join(process.cwd(), 'node_modules/sqlite3'));
  return new Promise((resolve) => {
    let settled = false;
    const done = (result) => {
      if (!settled) {
        settled = true;
        resolve(result);
      }
    };
    const db = new sqlite3.Database(dbPath, sqlite3.OPEN_READONLY, (openErr) => {
      if (openErr) {
        done(false);
        return;
      }
      db.exec('PRAGMA busy_timeout = 3000', () => {
        db.get("SELECT 1 AS ok FROM users WHERE type = 'root' LIMIT 1", (queryErr, row) => {
          const ok = !queryErr && Boolean(row);
          db.close(() => done(ok));
        });
      });
    });
  });
}

async function hasRootUser(dbPath) {
  if (!fs.existsSync(dbPath)) return false;
  try {
    return await hasRootUserWithNodeSqlite(dbPath);
  } catch (err) {
    if (err && (err.code === 'ERR_UNKNOWN_BUILTIN_MODULE' || err.code === 'MODULE_NOT_FOUND')) {
      try {
        return await hasRootUserWithSqlite3(dbPath);
      } catch {
        return false;
      }
    }
    return false;
  }
}

function fetchStatus(target, timeoutMs = 2000) {
  return new Promise((resolve) => {
    let settled = false;
    const finish = (value) => {
      if (!settled) {
        settled = true;
        resolve(value);
      }
    };
    const transport =
      typeof target === 'string'
        ? { socketPath: target }
        : target && typeof target === 'object' && target.socketPath
          ? { socketPath: target.socketPath }
          : {
              host: (target && target.host) || '127.0.0.1',
              port: Number(target && typeof target === 'object' ? target.port : target),
            };
    const req = http.request(
      {
        ...transport,
        path: '/status',
        method: 'GET',
        headers: {
          Host: 'localhost',
          Connection: 'close',
          Accept: 'application/json',
        },
      },
      (res) => {
        const chunks = [];
        res.on('data', (chunk) => chunks.push(chunk));
        res.on('end', () => {
          if (res.statusCode !== 200) {
            finish(null);
            return;
          }
          try {
            const data = JSON.parse(Buffer.concat(chunks).toString('utf8'));
            finish(data && typeof data === 'object' ? data : null);
          } catch {
            finish(null);
          }
        });
        res.on('error', () => finish(null));
      }
    );
    req.setTimeout(timeoutMs, () => {
      req.destroy();
      finish(null);
    });
    req.on('error', () => finish(null));
    req.end();
  });
}

function stopChild(child, stopTimeoutMs = 2500) {
  if (!child || child.exitCode !== null || child.signalCode !== null) {
    return Promise.resolve();
  }
  const waitMs = Math.max(50, Number(stopTimeoutMs) || 2500);
  return new Promise((resolve) => {
    let secondSigintTimer = null;
    let killTimer = null;
    let settled = false;

    const cleanup = () => {
      if (secondSigintTimer) clearTimeout(secondSigintTimer);
      if (killTimer) clearTimeout(killTimer);
      child.removeListener('exit', onExit);
    };

    const onExit = () => {
      if (settled) return;
      settled = true;
      cleanup();
      resolve();
    };

    child.once('exit', onExit);

    try {
      child.kill('SIGINT');
    } catch {
      onExit();
      return;
    }

    secondSigintTimer = setTimeout(() => {
      if (settled || child.exitCode !== null || child.signalCode !== null) return;
      try {
        child.kill('SIGINT');
      } catch {}
      killTimer = setTimeout(() => {
        if (settled || child.exitCode !== null || child.signalCode !== null) return;
        try {
          child.kill('SIGKILL');
        } catch {}
      }, waitMs);
    }, waitMs);
  });
}

async function runCheck({ configDir }) {
  const dbPath = path.join(configDir, DB_FILE);
  const statePath = path.join(configDir, STATE_FILE);
  const promotePath = path.join(configDir, PROMOTE_FILE);

  if (await hasRootUser(dbPath)) {
    writeFileAtomic(statePath, `${STATE_CONFIGURED}\n`);
    fs.rmSync(promotePath, { force: true });
    cleanupSetupSocket(configDir);
    return 0;
  }
  writeFileAtomic(statePath, `${STATE_PENDING}\n`);
  return 10;
}

function delay(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function runBootstrap({
  configDir,
  serverEntry,
  pollMs = 300,
  promoteDelayMs = 200,
  stopTimeoutMs = 2500,
}) {
  const dbPath = path.join(configDir, DB_FILE);
  const statePath = path.join(configDir, STATE_FILE);
  const promotePath = path.join(configDir, PROMOTE_FILE);
  const pollInterval = Math.max(25, Number(pollMs) || 300);
  const graceMs = Math.max(0, Number(promoteDelayMs) || 0);
  const stopWaitMs = Math.max(50, Number(stopTimeoutMs) || 2500);

  const sockPath = prepareSetupSocket(configDir);
  writeFileAtomic(statePath, `${STATE_PENDING}\n`);
  fs.rmSync(promotePath, { force: true });
  console.log('Homedroid audiobookshelf: First-run setup required — port 13378 stays closed until you set up the admin login in Homedroid.');

  // Upstream Audiobookshelf binds only a Unix domain socket when HOST starts with "unix/",
  // leaving TCP PORT closed so direct/proxied/tunnelled loopback routes cannot reach /init.
  const child = spawn(process.execPath, [serverEntry], {
    stdio: 'inherit',
    env: {
      ...process.env,
      HOST: `unix/${sockPath}`,
    },
  });

  return new Promise((resolve) => {
    let settled = false;
    let shuttingDown = false;
    let promoting = false;
    let signalExitCode = 143;
    let pollTimer = null;
    let pollInFlight = false;

    const clearPoll = () => {
      if (pollTimer) {
        clearTimeout(pollTimer);
        pollTimer = null;
      }
    };

    const finish = (code) => {
      if (settled) return;
      settled = true;
      clearPoll();
      process.removeListener('SIGINT', onSigint);
      process.removeListener('SIGTERM', onSigterm);
      resolve(code);
    };

    const handleSignal = async (code) => {
      if (shuttingDown) return;
      shuttingDown = true;
      signalExitCode = code;
      clearPoll();
      try { fs.rmSync(sockPath, { force: true }); } catch {}
      await stopChild(child, Math.min(stopWaitMs, 1000));
      cleanupSetupSocket(configDir);
      finish(signalExitCode);
    };

    const onSigint = () => {
      void handleSignal(130);
    };
    const onSigterm = () => {
      void handleSignal(143);
    };

    process.on('SIGINT', onSigint);
    process.on('SIGTERM', onSigterm);

    child.on('error', () => {
      if (!promoting && !shuttingDown) {
        cleanupSetupSocket(configDir);
        finish(1);
      }
    });

    child.on('exit', (code) => {
      if (!promoting && !shuttingDown) {
        cleanupSetupSocket(configDir);
        finish(code && code !== 0 ? code : 1);
      }
    });

    const schedulePoll = () => {
      if (settled || shuttingDown || promoting) return;
      pollTimer = setTimeout(() => {
        void pollOnce();
      }, pollInterval);
    };

    const pollOnce = async () => {
      if (settled || shuttingDown || promoting || pollInFlight) return;
      pollInFlight = true;
      try {
        const status = await fetchStatus(sockPath);
        if (settled || shuttingDown || promoting) return;
        if (status && status.isInit === true && (await hasRootUser(dbPath))) {
          promoting = true;
          clearPoll();

          const deadline = Date.now() + graceMs;
          while (!shuttingDown && !fs.existsSync(promotePath) && Date.now() < deadline) {
            await delay(Math.min(100, Math.max(10, deadline - Date.now())));
          }
          if (shuttingDown) return;

          await stopChild(child, stopWaitMs);
          if (shuttingDown) return;

          cleanupSetupSocket(configDir);

          if (!(await hasRootUser(dbPath))) {
            finish(1);
            return;
          }

          writeFileAtomic(statePath, `${STATE_CONFIGURED}\n`);
          fs.rmSync(promotePath, { force: true });
          console.log('Homedroid audiobookshelf: Admin account created; Audiobookshelf is now reachable on your network.');
          finish(0);
          return;
        }
      } finally {
        pollInFlight = false;
        schedulePoll();
      }
    };

    schedulePoll();
  });
}

async function main() {
  const mode = process.argv[2];
  const configDir = process.env.CONFIG_PATH || '/config';
  const serverEntry = process.env.ABS_SERVER_ENTRY || 'dist-server/index.js';
  const pollMs = process.env.ABS_BOOTSTRAP_POLL_MS ? Number(process.env.ABS_BOOTSTRAP_POLL_MS) : 300;
  const promoteDelayMs = process.env.ABS_BOOTSTRAP_PROMOTE_DELAY_MS
    ? Number(process.env.ABS_BOOTSTRAP_PROMOTE_DELAY_MS)
    : 200;
  const stopTimeoutMs = process.env.ABS_BOOTSTRAP_STOP_TIMEOUT_MS
    ? Number(process.env.ABS_BOOTSTRAP_STOP_TIMEOUT_MS)
    : 2500;

  if (mode === 'check') {
    process.exit(await runCheck({ configDir }));
  }
  if (mode === 'bootstrap') {
    process.exit(
      await runBootstrap({
        configDir,
        serverEntry,
        pollMs,
        promoteDelayMs,
        stopTimeoutMs,
      })
    );
  }
  console.error(`Usage: ${path.basename(process.argv[1] || 'audiobookshelf-bootstrap.cjs')} <check|bootstrap>`);
  process.exit(2);
}

if (require.main === module) {
  main().catch((err) => {
    console.error(err && err.stack ? err.stack : String(err));
    process.exit(1);
  });
}

module.exports = {
  STATE_FILE,
  PROMOTE_FILE,
  SETUP_DIR,
  SETUP_SOCKET,
  DB_FILE,
  STATE_PENDING,
  STATE_CONFIGURED,
  writeFileAtomic,
  resolveSetupSocket,
  prepareSetupSocket,
  cleanupSetupSocket,
  hasRootUser,
  fetchStatus,
  stopChild,
  runCheck,
  runBootstrap,
};
