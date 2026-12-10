'use strict';
// Romm's MariaDB first start on Android: the image's entrypoint drops root@<hostname>, and
// Android's hostname is localhost. These run the catalog's wrapper script for real, with its
// paths pointed at a temporary folder and a stand-in entrypoint.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {execFileSync} = require('node:child_process');

const catalog = JSON.parse(fs.readFileSync('app/src/main/assets/apps.json', 'utf8'));
const db = catalog.find(a => a.id === 'romm').services.find(s => s.name === 'db');

// The statement as the mariadb:11.4 entrypoint writes it.
const UPSTREAM = "\t\tEXECUTE IMMEDIATE CONCAT('DROP USER IF EXISTS root@\\'', @@hostname,'\\'');\n";

function run({datadir}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'romm-db-'));
  const data = datadir(path.join(dir, 'data'));
  const entry = path.join(dir, 'entrypoint.sh');
  fs.writeFileSync(entry, '#!/bin/sh\n# entrypoint\n' + UPSTREAM.replace(/^/, '#') + 'printf "%s\\n" "$@" > "$0.args"\n');
  const copy = path.join(dir, 'copy.sh');
  const script = db.run[2]
    .replaceAll('/var/lib/mysql', data)
    .replaceAll('/usr/local/bin/docker-entrypoint.sh', entry)
    .replaceAll('/tmp/homedroid-mariadb-entrypoint.sh', copy);
  const out = execFileSync('/bin/sh', ['-ec', script, 'sh', ...db.args],
    {env: {...process.env, MARIADB_DATABASE: 'romm'}, encoding: 'utf8'});
  return {dir, data, copy, out};
}

test('the Romm db service wraps the image entrypoint and keeps its arguments', () => {
  assert.deepEqual(db.run.slice(0, 2), ['/bin/sh', '-ec']);
  assert.equal(db.run[3], 'sh');
  assert.equal(db.image, 'db');
  const {copy} = run({datadir: d => d});
  assert.deepEqual(fs.readFileSync(copy + '.args', 'utf8').trim().split('\n'), ['mariadbd', ...db.args]);
});

test('the copied entrypoint skips dropping root@localhost and still drops other hostnames', () => {
  const {copy} = run({datadir: d => d});
  const line = fs.readFileSync(copy, 'utf8').split('\n').find(l => l.includes('DROP USER IF EXISTS root@'));
  assert.ok(line.includes("IF(@@hostname='localhost','',@@hostname)"), line);
  assert.equal((line.match(/@@hostname/g) || []).length, 2);
});

test('a data folder from a failed first start is cleared; a working one is left alone', () => {
  const failed = run({datadir: d => { fs.mkdirSync(path.join(d, 'mysql'), {recursive: true}); fs.writeFileSync(path.join(d, 'ibdata1'), 'x'); return d; }});
  assert.deepEqual(fs.readdirSync(failed.data), []);
  assert.match(failed.out, /failed first start/);

  const ok = run({datadir: d => { for (const sub of ['mysql', 'romm']) fs.mkdirSync(path.join(d, sub), {recursive: true}); return d; }});
  assert.deepEqual(fs.readdirSync(ok.data).sort(), ['mysql', 'romm']);
  assert.doesNotMatch(ok.out, /failed first start/);

  const fresh = run({datadir: d => { fs.mkdirSync(d); return d; }});
  assert.deepEqual(fs.readdirSync(fresh.data), []);
});
