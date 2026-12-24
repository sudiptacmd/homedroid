// The start commands that move apps behind Homedroid's login, run against configurations as users
// have them: the defaults move, anything the user chose is left alone.
'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {spawnSync} = require('node:child_process');

const catalog = JSON.parse(fs.readFileSync(path.join(__dirname, '../app/src/main/assets/apps.json'), 'utf8'));
const run = id => catalog.find(a => a.id === id).run[2];
const has = cmd => process.platform !== 'win32' && spawnSync(cmd, ['--version']).status === 0;
const tmp = t => { const d = fs.mkdtempSync(path.join(os.tmpdir(), 'gate-')); t.after(() => fs.rmSync(d, {recursive: true, force: true})); return d; };

test('AdGuard Home moves its default web address, and nothing else', {skip: !has('sed')}, t => {
  const file = path.join(tmp(t), 'AdGuardHome.yaml');
  const script = run('adguard').replace(/^exec \/usr\/bin\/adguardhome.*$/m, '').replace('/var/lib/adguardhome/AdGuardHome.yaml', file);
  const after = text => { fs.writeFileSync(file, text); assert.equal(spawnSync('sh', ['-c', script]).status, 0); return fs.readFileSync(file, 'utf8'); };
  const conf = (address, tls) => `http:\n  address: ${address}\ndns:\n  port: 1053\ntls:\n  enabled: ${tls}\nfilters:\n  - enabled: true\n`;
  assert.equal(after(conf('0.0.0.0:3000', false)), conf('127.0.0.1:13000', false));
  // With encryption on, DNS-over-HTTPS shares the web address: it must stay reachable.
  assert.equal(after(conf('0.0.0.0:3000', true)), conf('0.0.0.0:3000', true));
  assert.equal(after(conf('127.0.0.1:13000', true)), conf('0.0.0.0:3000', true));
  for (const own of ['0.0.0.0:3001', '192.168.1.5:3000', '127.0.0.1:3000']) assert.equal(after(conf(own, false)), conf(own, false));
});

test('Syncthing moves its default web address, not a chosen one or an HTTPS one', {skip: !has('sed')}, t => {
  const file = path.join(tmp(t), 'config.xml');
  const script = run('syncthing').match(/gui=\$\([\s\S]*?\nfi\n/)[0] + 'printf %s "$flag"';
  const flag = (address, tls) => {
    fs.writeFileSync(file, `<configuration>\n    <gui enabled="true" tls="${tls}">\n        <address>${address}</address>\n    </gui>\n</configuration>\n`);
    return spawnSync('sh', ['-c', script], {env: {...process.env, cfg: file}, encoding: 'utf8'}).stdout;
  };
  for (const a of ['0.0.0.0:8384', '127.0.0.1:18384']) assert.equal(flag(a, false), '--gui-address=127.0.0.1:18384');
  assert.equal(flag('0.0.0.0:8384', true), '');
  for (const own of ['127.0.0.1:8384', '0.0.0.0:9000', '192.168.1.5:8384']) assert.equal(flag(own, false), '');
});

test('Home Assistant moves only default HTTP settings, in every layout it keeps them', {skip: !has('python3')}, t => {
  const python = run('homeassistant').match(/<<'PY'\n([\s\S]*?)\nPY\n/)[1];
  const start = ({yaml, store}) => {
    const d = tmp(t);
    fs.mkdirSync(path.join(d, '.storage'));
    if (yaml !== undefined) fs.writeFileSync(path.join(d, 'configuration.yaml'), yaml);
    if (store) fs.writeFileSync(path.join(d, '.storage/http'), JSON.stringify({data: store}));
    const script = path.join(d, 'gate.py');
    fs.writeFileSync(script, python.replace('d = "/var/lib/homeassistant"', `d = ${JSON.stringify(d)}`));
    const r = spawnSync('python3', ['-I', script], {encoding: 'utf8'});
    assert.equal(r.status, 0, r.stderr);
    return {yaml: yaml === undefined ? undefined : fs.readFileSync(path.join(d, 'configuration.yaml'), 'utf8'),
      data: store ? JSON.parse(fs.readFileSync(path.join(d, '.storage/http'), 'utf8')).data : undefined};
  };
  const moved = /server_host: 127\.0\.0\.1\n  server_port: 18123\n  use_x_forwarded_for: true/;
  assert.match(start({yaml: 'default_config:\n'}).yaml, moved);
  // Older versions keep a flat copy in storage and still read the YAML.
  assert.match(start({yaml: 'default_config:\n', store: {server_port: 8123}}).yaml, moved);
  const own = 'default_config:\nhttp:\n  ssl_certificate: /ssl/x.pem\n';
  assert.equal(start({yaml: own}).yaml, own);
  const stored = start({yaml: '', store: {stable: {server_port: 8123, server_host: ['0.0.0.0', '::'], trusted_proxies: ['192.168.1.20']}}}).data.stable;
  assert.deepEqual(stored.server_host, ['127.0.0.1']);
  assert.equal(stored.server_port, 18123);
  assert.deepEqual(stored.trusted_proxies, ['192.168.1.20', '127.0.0.1']);
  for (const chosen of [{server_port: 8123, ssl_certificate: '/ssl/x.pem'}, {server_port: 8124}, {server_port: 8123, server_host: ['192.168.1.5']}])
    assert.deepEqual(start({yaml: '', store: {stable: chosen}}).data.stable, chosen);
});
