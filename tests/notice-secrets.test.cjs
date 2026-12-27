'use strict';
// Generated logins are shown on the module card from files, never printed to logs (logs are
// exported, shown in the dashboard and returned to MCP clients).
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const catalog = JSON.parse(fs.readFileSync(path.join(__dirname, '../app/src/main/assets/apps.json'), 'utf8'));
const withFields = catalog.filter(a => a.notice?.fields);

test('credential apps declare file-backed notice fields', () => {
  assert.deepEqual(withFields.map(a => a.id).sort(), ['adguard', 'aria2', 'flow-sync', 'qbittorrent', 'stalwart', 'syncthing']);
  for (const a of withFields) {
    assert.equal(a.notice.pattern, undefined, `${a.id}: no log pattern alongside fields`);
    for (const [n, f] of Object.entries(a.notice.fields)) {
      assert.match(f.file, /^(\/|@data\/)/, a.id);
      assert.ok(a.notice.text.includes(`{${n}}`), `${a.id}: text uses {${n}}`);
    }
    assert.doesNotMatch(a.notice.text, /\$1/, a.id);
  }
});

test('no app prints a password, login or secret to its log', () => {
  for (const a of catalog) {
    const scripts = [...(a.run || []), ...(a.services || []).flatMap(s => s.run || [])].join('\n') + '\n' + a.install;
    assert.doesNotMatch(scripts, /echo[^\n]*(login: |RPC secret|\.initial-password|\.homedroid-webui|admin-password)/i, a.id);
  }
});

test('the AdGuard password is read from its initial-password file', () => {
  const a = catalog.find(x => x.id === 'adguard');
  assert.equal(a.notice.fields.password.file, '/var/lib/adguardhome/.initial-password');
  assert.match(a.install, /\.initial-password/);
  assert.doesNotMatch(a.run.join('\n'), /initial-password/);
});

test('Flow Sync stores a one-time claim token in its persistent data folder', () => {
  const a = catalog.find(x => x.id === 'flow-sync');
  assert.equal(a.notice.fields.token.file, '@data/admin_token');
  assert.match(a.notice.text, /use once in Flow to claim/);
  assert.deepEqual(a.services[0].binds, [['@data', '/data']]);
  assert.match(a.services[0].run[1], /randomBytes\(32\)/);
  assert.match(a.services[0].run[1], /FLOW_SYNC_ADMIN_TOKEN/);
  assert.match(a.services[0].run[1], /require\('\/app\/node\.cjs'\)/);
});
