'use strict';
// Verifies the Umami Analytics catalog module: pinned multi-arch OCI digests, non-conflicting
// HTTP and PostgreSQL ports, loopback scram-sha-256 hardening, secret isolation, fail-closed
// parameterized admin password bootstrap, and required surface parity.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {execFileSync, spawnSync} = require('node:child_process');

const catalog = JSON.parse(fs.readFileSync('app/src/main/assets/apps.json', 'utf8'));
const umami = catalog.find(a => a.id === 'umami');
const pg = umami?.services?.find(s => s.name === 'postgres');
const server = umami?.services?.find(s => s.name === 'server');

const DEFAULT_HASH = '$2b$10$BUli0c.muyCW1ErNJc3jL.vFRFtFJWrT8/GcR4A.sUdCznaXiqFXa';
const SYSTEM_USER_ID = '41e2b680-648e-4b09-bcd7-3e2b10c06264';

function extractNodeSnippets(sh) {
  const re = /\/usr\/local\/bin\/node --input-type=module -e '\n([\s\S]*?)\n'/g;
  return [...sh.matchAll(re)].map(m => m[1]);
}

function runPgWrapper({hbaContent = null, pathPrefix = null} = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'umami-pg-'));
  const pgdata = path.join(dir, 'pgdata');
  const sock = path.join(dir, 'sock');
  const runPg = path.join(dir, 'run-postgresql');
  const entry = path.join(dir, 'entrypoint.sh');
  const argsFile = path.join(dir, 'args.txt');
  const hbaPath = path.join(pgdata, 'pg_hba.conf');
  fs.mkdirSync(pgdata, {recursive: true});
  let hbaInoBefore = null;
  if (hbaContent !== null) {
    fs.writeFileSync(hbaPath, hbaContent);
    hbaInoBefore = fs.statSync(hbaPath).ino;
  }
  fs.writeFileSync(entry, `#!/bin/sh\nprintf '%s\\n' "$@" > "${argsFile}"\n`, {mode: 0o755});
  const script = pg.run[2]
    .replaceAll('/run/postgresql', runPg)
    .replaceAll('/run/umami-postgres', sock)
    .replaceAll('/usr/local/bin/docker-entrypoint.sh', entry)
    .replaceAll('chown postgres:postgres ', 'true ');
  const env = {...process.env, PGDATA: pgdata};
  if (pathPrefix !== null) env.PATH = `${pathPrefix}${path.delimiter}${process.env.PATH || ''}`;
  const res = spawnSync('/bin/sh', ['-ec', script, 'sh', 'postgres', ...pg.args], {
    env,
    encoding: 'utf8',
  });
  return {
    dir,
    pgdata,
    sock,
    hbaPath,
    hbaInoBefore,
    status: res.status,
    stdout: res.stdout || '',
    stderr: res.stderr || '',
    out: res.stdout || '',
    argsFile,
    args: fs.existsSync(argsFile) ? fs.readFileSync(argsFile, 'utf8').trim().split('\n') : null,
    cleanup: () => fs.rmSync(dir, {recursive: true, force: true}),
  };
}

function withStubSed(scriptBody, fn) {
  const binDir = fs.mkdtempSync(path.join(os.tmpdir(), 'umami-sed-'));
  try {
    fs.writeFileSync(path.join(binDir, 'sed'), `#!/bin/sh\n${scriptBody}\n`, {mode: 0o755});
    return fn(binDir);
  } finally {
    fs.rmSync(binDir, {recursive: true, force: true});
  }
}

function runBootstrapSnippet(snippet, {initialHash = DEFAULT_HASH, verifyOk = true, existingPw = null, existingMarker = false} = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'umami-boot-'));
  const dataDir = path.join(dir, 'data');
  const adapterDir = path.join(dir, 'node_modules/@prisma/adapter-pg');
  const prismaDir = path.join(dir, 'generated/prisma');
  fs.mkdirSync(dataDir, {recursive: true});
  fs.mkdirSync(adapterDir, {recursive: true});
  fs.mkdirSync(prismaDir, {recursive: true});
  fs.writeFileSync(path.join(dir, 'package.json'), JSON.stringify({type: 'module'}));
  fs.writeFileSync(path.join(adapterDir, 'package.json'), JSON.stringify({name: '@prisma/adapter-pg', type: 'module', main: 'index.js'}));
  fs.writeFileSync(path.join(adapterDir, 'index.js'), 'export class PrismaPg { constructor(cfg, opts) { this.cfg = cfg; this.opts = opts; } }\n');

  const logFile = path.join(dir, 'sql-log.json');
  fs.writeFileSync(path.join(prismaDir, 'client.js'), `
import fs from 'node:fs';
const state = {
  hash: ${JSON.stringify(initialHash)},
  verifyOk: ${JSON.stringify(verifyOk)},
  queries: [],
  disconnected: false,
};
export class PrismaClient {
  constructor(opts) {
    this.opts = opts;
  }
  async $transaction(fn) {
    const tx = {
      async $queryRaw(strings, ...values) {
        const sql = strings.join('?');
        state.queries.push({kind: 'query', sql, values});
        if (sql.includes('FOR UPDATE')) {
          return [{user_id: ${JSON.stringify(SYSTEM_USER_ID)}, password: state.hash}];
        }
        if (sql.includes('AS ok')) {
          return [{ok: state.verifyOk}];
        }
        return [];
      },
      async $executeRaw(strings, ...values) {
        const sql = strings.join('?');
        state.queries.push({kind: 'exec', sql, values});
        if (sql.includes('UPDATE "user"')) {
          state.hash = 'hashed:' + values[0];
          return 1;
        }
        return 0;
      },
    };
    return fn(tx);
  }
  async $disconnect() {
    state.disconnected = true;
    fs.writeFileSync(${JSON.stringify(logFile)}, JSON.stringify(state));
  }
}
`);

  if (existingPw !== null) fs.writeFileSync(path.join(dataDir, '.homedroid-password'), existingPw + '\n', {mode: 0o600});
  if (existingMarker) fs.writeFileSync(path.join(dataDir, '.admin-password-initialized'), '1\n', {mode: 0o600});

  const rewritten = snippet
    .replaceAll('"/data/.homedroid-password"', JSON.stringify(path.join(dataDir, '.homedroid-password')))
    .replaceAll('"/data/.admin-password-initialized"', JSON.stringify(path.join(dataDir, '.admin-password-initialized')));

  const res = spawnSync(process.execPath, ['--input-type=module', '-e', rewritten], {
    cwd: dir,
    env: {...process.env, DATABASE_URL: 'postgresql://umami:testpass@127.0.0.1:5434/umami'},
    encoding: 'utf8',
  });
  const state = fs.existsSync(logFile) ? JSON.parse(fs.readFileSync(logFile, 'utf8')) : null;
  return {
    dir,
    dataDir,
    res,
    state,
    cleanup: () => fs.rmSync(dir, {recursive: true, force: true}),
  };
}

test('umami pins real multi-arch OCI digests and declares required metadata', () => {
  assert.ok(umami, 'umami catalog entry missing');
  assert.equal(umami.name, 'Umami Analytics');
  assert.equal(umami.port, 3001);
  assert.equal(umami.setupNotice, undefined);
  assert.deepEqual(umami.arches, ['arm64', 'amd64']);
  assert.equal(umami.update.kind, 'oci');
  assert.deepEqual(umami.connection, {username: 'admin', passwordFile: '@data/umami/.homedroid-password'});
  assert.match(umami.images.server, /^ghcr\.io\/umami-software\/umami:3\.5\.1@sha256:[0-9a-f]{64}$/);
  assert.match(umami.images.postgres, /^postgres:16-alpine@sha256:[0-9a-f]{64}$/);
  for (const ref of Object.values(umami.images)) {
    assert.ok(!ref.endsWith(':latest'));
  }
});

test('umami HTTP and PostgreSQL ports do not conflict with any other catalog app', () => {
  const samePort = catalog.filter(a => a.port === umami.port).map(a => a.id);
  assert.deepEqual(samePort, ['umami']);
  assert.equal(catalog.find(a => a.id === 'adguard').port, 3000);

  const pgPorts = [];
  for (const a of catalog) {
    for (const s of a.services || []) {
      const joined = [...(s.run || []), ...(s.args || []), ...Object.values(s.env || {})].join(' ');
      if (/postgres/i.test(s.name) || s.env?.POSTGRES_DB || s.env?.POSTGRES_PASSWORD) {
        const m = /\bport=(\d{4,5})\b/.exec(joined) || /^PGPORT=(\d+)$/m.exec(joined);
        if (m) pgPorts.push({app: a.id, svc: s.name, port: Number(m[1])});
        else if (a.id === 'immich' && s.name === 'postgres') pgPorts.push({app: a.id, svc: s.name, port: 5432});
      }
    }
  }
  const umamiPgPorts = pgPorts.filter(p => p.app === 'umami');
  assert.deepEqual(umamiPgPorts.map(p => p.port), [5434]);
  const others = new Set(pgPorts.filter(p => p.app !== 'umami').map(p => p.port));
  assert.ok(!others.has(5434), `5434 conflicts with ${[...others].join(', ')}`);
});

test('umami postgres wrapper tightens trust rules and preserves loopback hardening', () => {
  assert.equal(pg.sysvipc, true);
  assert.equal(pg.env.POSTGRES_USER, 'umami');
  assert.equal(pg.env.POSTGRES_DB, 'umami');
  assert.equal(pg.env.POSTGRES_PASSWORD, '{{secret}}');
  assert.equal(pg.env.POSTGRES_INITDB_ARGS, '--auth-host=scram-sha-256');
  assert.equal(pg.env.POSTGRES_HOST_AUTH_METHOD, 'scram-sha-256');
  assert.equal(pg.env.PGPORT, '5434');
  assert.ok(pg.args.includes('listen_addresses=127.0.0.1'));
  assert.ok(pg.args.includes('port=5434'));
  assert.ok(pg.args.includes('dynamic_shared_memory_type=mmap'));
  assert.ok(pg.args.includes('unix_socket_directories=/run/umami-postgres,/run/postgresql'));
  assert.deepEqual(pg.binds, [['@data/postgres', '/var/lib/postgresql/data']]);

  const shCheck = spawnSync('/bin/sh', ['-n'], {input: pg.run[2], encoding: 'utf8'});
  assert.equal(shCheck.status, 0, shCheck.stderr);

  const legacy = runPgWrapper({
    hbaContent: '# comment trust\nhost all all 127.0.0.1/32 trust\nhost all all ::1/128 trust\nhost all all all trust\nlocal all all peer\n',
  });
  try {
    assert.equal(legacy.status, 0, legacy.stderr);
    assert.match(legacy.out, /now requires scram-sha-256/);
    assert.equal(fs.existsSync(path.join(legacy.pgdata, 'pg_hba.conf.homedroid')), false);
    const hbaStat = fs.statSync(legacy.hbaPath);
    assert.notEqual(hbaStat.ino, legacy.hbaInoBefore, 'pg_hba.conf must be replaced atomically via rename');
    assert.equal(hbaStat.mode & 0o777, 0o600);
    const hba = fs.readFileSync(legacy.hbaPath, 'utf8');
    assert.match(hba, /^# comment trust$/m);
    assert.match(hba, /^host all all 127\.0\.0\.1\/32 scram-sha-256$/m);
    assert.match(hba, /^host all all ::1\/128 scram-sha-256$/m);
    assert.match(hba, /^host all all all scram-sha-256$/m);
    assert.match(hba, /^local all all peer$/m);
    assert.doesNotMatch(hba, /^host\s+.*\btrust\b/m);
    assert.equal(fs.statSync(legacy.sock).mode & 0o777, 0o700);
    assert.deepEqual(legacy.args, ['postgres', ...pg.args]);
  } finally {
    legacy.cleanup();
  }

  const fresh = runPgWrapper({hbaContent: null});
  try {
    assert.equal(fresh.status, 0, fresh.stderr);
    assert.doesNotMatch(fresh.out, /now requires scram-sha-256/);
    assert.deepEqual(fresh.args, ['postgres', ...pg.args]);
  } finally {
    fresh.cleanup();
  }
});

test('umami postgres wrapper aborts cleanly when pg_hba.conf rewrite fails or produces invalid output', () => {
  const originalHba = '# comment trust\nhost all all 127.0.0.1/32 trust\nhost all all ::1/128 trust\nhost all all all trust\nlocal all all peer\n';

  withStubSed('echo "partial rewrite"\nexit 1', binDir => {
    const failed = runPgWrapper({hbaContent: originalHba, pathPrefix: binDir});
    try {
      assert.notEqual(failed.status, 0);
      assert.equal(fs.existsSync(failed.argsFile), false, 'docker-entrypoint.sh must not run after sed failure');
      assert.doesNotMatch(failed.out + failed.stderr, /requires scram-sha-256/);
      assert.match(failed.stderr, /failed to rewrite pg_hba\.conf/);
      assert.equal(fs.existsSync(path.join(failed.pgdata, 'pg_hba.conf.homedroid')), false);
      assert.deepEqual(fs.readFileSync(failed.hbaPath), Buffer.from(originalHba));
    } finally {
      failed.cleanup();
    }
  });

  const silentBadCases = [
    {name: 'empty output', sedBody: 'exit 0'},
    {name: 'trust rule left intact', sedBody: 'for last; do :; done\nexec cat "$last"'},
    {name: 'missing scram rule', sedBody: "printf '# comment\\nlocal all all peer\\n'"},
  ];
  for (const {name, sedBody} of silentBadCases) {
    withStubSed(sedBody, binDir => {
      const bad = runPgWrapper({hbaContent: originalHba, pathPrefix: binDir});
      try {
        assert.notEqual(bad.status, 0, `${name} must abort`);
        assert.equal(fs.existsSync(bad.argsFile), false, `${name}: docker-entrypoint.sh must not run`);
        assert.doesNotMatch(bad.out + bad.stderr, /requires scram-sha-256/, `${name}: must not log success`);
        assert.match(bad.stderr, /failed validation/, `${name}: expected validation failure message`);
        assert.equal(fs.existsSync(path.join(bad.pgdata, 'pg_hba.conf.homedroid')), false, `${name}: temp file left behind`);
        assert.deepEqual(fs.readFileSync(bad.hbaPath), Buffer.from(originalHba), `${name}: original pg_hba.conf changed`);
      } finally {
        bad.cleanup();
      }
    });
  }
});

test('umami server disables telemetry/updates, isolates APP_SECRET, and passes syntax checks', () => {
  assert.equal(server.env.POSTGRES_PASSWORD, '{{secret}}');
  assert.equal(server.env.HOSTNAME, '0.0.0.0');
  assert.equal(server.env.PORT, '3001');
  assert.equal(server.env.DISABLE_TELEMETRY, '1');
  assert.equal(server.env.DISABLE_UPDATES, '1');
  assert.equal(server.env.NEXT_TELEMETRY_DISABLED, '1');
  assert.equal(server.env.APP_SECRET, undefined, 'APP_SECRET must be generated independently from {{secret}}');
  assert.deepEqual(server.binds, [['@data/umami', '/data']]);

  const sh = server.run[2];
  const shCheck = spawnSync('/bin/sh', ['-n'], {input: sh, encoding: 'utf8'});
  assert.equal(shCheck.status, 0, shCheck.stderr);
  assert.match(sh, /^umask 077$/m);
  assert.match(sh, /DATABASE_URL="postgresql:\/\/umami:\$\{POSTGRES_PASSWORD\}@127\.0\.0\.1:5434\/umami"/);
  assert.doesNotMatch(sh, /echo[^\n]*\$(?:\{?(?:APP_SECRET|POSTGRES_PASSWORD|TWO_FACTOR|DATABASE_URL|pw)\b)/i);
  assert.doesNotMatch(sh, /console\.(?:log|error|warn)[^\n]*\b(?:APP_SECRET|POSTGRES_PASSWORD|TWO_FACTOR|DATABASE_URL|pw)\b/);

  const snippets = extractNodeSnippets(sh);
  assert.equal(snippets.length, 4, 'expected APP_SECRET, 2FA key, PG wait, and password bootstrap snippets');
  for (const code of snippets) {
    const check = spawnSync(process.execPath, ['--input-type=module', '--check'], {input: code, encoding: 'utf8'});
    assert.equal(check.status, 0, check.stderr);
  }
});

test('umami secret generation produces independent 64-hex mode 0600 files', () => {
  const [appSecretJs, twoFactorJs] = extractNodeSnippets(server.run[2]);
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'umami-sec-'));
  try {
    const appSecretFile = path.join(dir, '.app-secret');
    const twoFactorFile = path.join(dir, '.two-factor-key');
    execFileSync(process.execPath, ['--input-type=module', '-e', appSecretJs.replaceAll('/data/.app-secret', appSecretFile)]);
    execFileSync(process.execPath, ['--input-type=module', '-e', twoFactorJs.replaceAll('/data/.two-factor-key', twoFactorFile)]);
    const s1 = fs.readFileSync(appSecretFile, 'utf8').trim();
    const s2 = fs.readFileSync(twoFactorFile, 'utf8').trim();
    assert.match(s1, /^[0-9a-f]{64}$/);
    assert.match(s2, /^[0-9a-f]{64}$/);
    assert.notEqual(s1, s2);
    assert.equal(fs.statSync(appSecretFile).mode & 0o777, 0o600);
    assert.equal(fs.statSync(twoFactorFile).mode & 0o777, 0o600);
  } finally {
    fs.rmSync(dir, {recursive: true, force: true});
  }
});

test('umami admin bootstrap hashes via parameterized pgcrypto, preserves changed passwords, and fails closed', () => {
  const bootstrapJs = extractNodeSnippets(server.run[2])[3];

  const first = runBootstrapSnippet(bootstrapJs);
  try {
    assert.equal(first.res.status, 0, first.res.stderr);
    const pwPath = path.join(first.dataDir, '.homedroid-password');
    const markerPath = path.join(first.dataDir, '.admin-password-initialized');
    const pw = fs.readFileSync(pwPath, 'utf8').trim();
    assert.match(pw, /^[0-9a-f]{32}$/);
    assert.notEqual(pw, 'umami');
    assert.notEqual(pw, 'admin');
    assert.equal(fs.statSync(pwPath).mode & 0o777, 0o600);
    assert.equal(fs.readFileSync(markerPath, 'utf8').trim(), '1');
    assert.equal(first.state.disconnected, true);
    assert.equal(first.state.hash, 'hashed:' + pw);
    const updateQuery = first.state.queries.find(q => q.kind === 'exec');
    assert.ok(updateQuery, 'expected parameterized UPDATE query');
    assert.ok(!updateQuery.sql.includes(pw), 'password must never be interpolated into SQL text');
    assert.equal(updateQuery.values[0], pw);
    assert.equal(updateQuery.values[1], SYSTEM_USER_ID);
    assert.equal(updateQuery.values[2], DEFAULT_HASH);
  } finally {
    first.cleanup();
  }

  const changed = runBootstrapSnippet(bootstrapJs, {initialHash: '$2b$10$userChangedHashValueHere'});
  try {
    assert.equal(changed.res.status, 0, changed.res.stderr);
    assert.equal(changed.state.hash, '$2b$10$userChangedHashValueHere');
    assert.equal(changed.state.queries.filter(q => q.kind === 'exec').length, 0);
    assert.ok(fs.existsSync(path.join(changed.dataDir, '.admin-password-initialized')));
  } finally {
    changed.cleanup();
  }

  const badVerify = runBootstrapSnippet(bootstrapJs, {verifyOk: false});
  try {
    assert.notEqual(badVerify.res.status, 0);
    assert.match(badVerify.res.stderr, /verification failed/);
    assert.equal(fs.existsSync(path.join(badVerify.dataDir, '.admin-password-initialized')), false);
    assert.equal(badVerify.state.disconnected, true);
  } finally {
    badVerify.cleanup();
  }
});

test('umami is wired across icon, licenses, resources, dashboard, Android locales, README, and site', () => {
  const icon = fs.readFileSync('app/src/main/assets/module-icons/umami.png');
  assert.deepEqual([...icon.subarray(0, 8)], [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
  assert.match(fs.readFileSync('app/src/main/assets/module-icons/LICENSES.txt', 'utf8'), /Umami Analytics\n=+\n[\s\S]*MIT License/);
  assert.match(fs.readFileSync('THIRD_PARTY.md', 'utf8'), /\| umami\.png \|[^\n]*\| MIT \|/);
  assert.match(fs.readFileSync('THIRD_PARTY.md', 'utf8'), /Umami Analytics and PostgreSQL container images/);

  const res = JSON.parse(fs.readFileSync('app/src/main/assets/resources.json', 'utf8'));
  assert.equal(res.umami.ram, '250–500 MB');
  assert.equal(res.umami.cpu, 'medium');
  assert.match(res.umami.note, /pending device benchmark/);

  const dash = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
  assert.match(dash, /'tailscale', 'umami', 'vaultwarden'/);
  const blockStart = dash.indexOf('  umami: {');
  const blockEnd = dash.indexOf('  holyarrs: {', blockStart);
  assert.ok(blockStart > 0 && blockEnd > blockStart);
  const block = dash.slice(blockStart, blockEnd);
  for (const loc of ['en:', "'pt-BR':", 'ar:', 'ru:', 'de:']) {
    assert.ok(block.includes(loc), `dashboard localizedModules.umami missing ${loc}`);
  }

  const appsKt = fs.readFileSync('app/src/main/java/dev/homedroid/AppsActivity.kt', 'utf8');
  assert.match(appsKt, /"umami" -> getString\(R\.string\.apps_umami_description\)/);
  assert.match(appsKt, /"umami" -> getString\(R\.string\.apps_umami_resource_note\)/);

  const locales = ['values', 'values-pt-rBR', 'values-ar', 'values-zh-rTW', 'values-zh-rCN', 'values-es', 'values-ru', 'values-uk', 'values-ko', 'values-de'];
  for (const loc of locales) {
    const xml = fs.readFileSync(`app/src/main/res/${loc}/strings.xml`, 'utf8');
    assert.match(xml, /name="apps_umami_description">[^<]+</, loc);
    assert.match(xml, /name="apps_umami_resource_note">[^<]+</, loc);
  }

  for (const file of ['README.md', 'README.de.md', 'site/index.html', 'site/faq/index.html', 'site/pt-br/index.html', 'site/pt-br/faq/index.html', 'site/ru/index.html', 'site/ru/faq/index.html', 'site/llms-full.txt']) {
    assert.match(fs.readFileSync(file, 'utf8'), /Umami Analytics/, file);
  }
});
