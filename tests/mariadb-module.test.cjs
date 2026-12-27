'use strict';
// Standalone MariaDB catalog module: validate its rootless HomeDroid wiring and the
// Android-hostname workaround copied from the Romm database service.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {execFileSync} = require('node:child_process');

const catalog = JSON.parse(fs.readFileSync('app/src/main/assets/apps.json', 'utf8'));
const resources = JSON.parse(fs.readFileSync('app/src/main/assets/resources.json', 'utf8'));
const app = catalog.find(a => a.id === 'mariadb');
assert.ok(app, 'MariaDB is in the app catalog');
const service = app.services.find(s => s.name === 'server');
assert.ok(service, 'MariaDB has a server service');

test('MariaDB is a pinned 12.3 OCI module with persistent private storage', () => {
  assert.match(app.images.server, /^mariadb:12\.3\.\d+@sha256:[0-9a-f]{64}$/);
  assert.deepEqual(app.arches, ['arm64', 'amd64']);
  assert.equal(app.port, 3307);
  assert.equal(app.openable, false);
  assert.deepEqual(service.binds, [['@data/mysql', '/var/lib/mysql']]);
  assert.equal(app.update.kind, 'oci');
  assert.equal(resources.mariadb.cpu, 'low');
});

test('MariaDB keeps root local and exposes the application account', () => {
  assert.equal(service.env.MARIADB_ROOT_PASSWORD, '{{secret}}');
  assert.equal(service.env.MARIADB_PASSWORD, '{{secret}}');
  assert.equal(service.env.MARIADB_ROOT_HOST, 'localhost');
  assert.equal(service.env.MARIADB_USER, 'homedroid');
  assert.equal(service.env.MARIADB_USER_HOST, '%');
  assert.equal(service.env.MARIADB_DATABASE, 'homedroid');
  assert.equal(app.connection.username, 'homedroid');
  assert.equal(app.connection.passwordFile, '@data/.secret');
});

test('the entrypoint wrapper skips dropping root@localhost and forwards server arguments', () => {
  assert.deepEqual(service.run.slice(0, 2), ['/bin/sh', '-ec']);
  const script = service.run[2];
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'homedroid-mariadb-'));
  const entry = path.join(dir, 'entrypoint.sh');
  const copy = path.join(dir, 'copy.sh');
  const argsFile = copy + '.args';
  fs.writeFileSync(entry, "#!/bin/sh\ncat <<'SQL'\nEXECUTE IMMEDIATE CONCAT('DROP USER IF EXISTS root@\\'', @@hostname,'\\'');\nSQL\nprintf \"%s\\n\" \"$@\" > \"" + argsFile + "\"\n");
  const testScript = script
    .replaceAll('/usr/local/bin/docker-entrypoint.sh', entry)
    .replaceAll('/tmp/homedroid-mariadb-entrypoint.sh', copy);
  execFileSync('/bin/sh', ['-ec', testScript, 'sh', ...service.args], {encoding: 'utf8'});
  const copied = fs.readFileSync(copy, 'utf8');
  assert.match(copied, /IF\(@@hostname='localhost','',@@hostname\)/);
  assert.match(script, /MARIADB_USER_HOST/);
  assert.match(script, /192\.168\.\%/);
  assert.match(script, /homedroid'@'localhost'/);
  assert.match(script, /homedroid'@'127\.0\.0\.1'/);
  assert.deepEqual(fs.readFileSync(argsFile, 'utf8').trim().split('\n'), ['mariadbd', ...service.args]);
});

test('MariaDB binds only to localhost on a non-privileged TCP port', () => {
  assert.ok(service.args.includes('--port=3307'));
  assert.ok(service.args.includes('--bind-address=127.0.0.1'));
  assert.ok(service.args.includes('--innodb-use-native-aio=0'));
  assert.ok(!service.binds.some(([host]) => host === '@storage'));
});
