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
  assert.equal(after(conf('0.0.0.0:3000', false)), conf('127.0.0.2:13000', false));
  // With encryption on, DNS-over-HTTPS shares the web address: it must stay reachable.
  assert.equal(after(conf('0.0.0.0:3000', true)), conf('0.0.0.0:3000', true));
  assert.equal(after(conf('127.0.0.2:13000', true)), conf('0.0.0.0:3000', true));
  // No configuration: the setup wizard stays behind the login.
  fs.unlinkSync(file);
  const flag = spawnSync('sh', ['-c', script + 'printf %s "$flag"'], {encoding: 'utf8'}).stdout;
  assert.equal(flag, '--web-addr 127.0.0.2:13000');
  const flagFor = (yaml) => { fs.writeFileSync(file, yaml); return spawnSync('sh', ['-c', script + 'printf %s "$flag"'], {encoding: 'utf8'}).stdout; };
  assert.equal(flagFor(''), '--web-addr 127.0.0.2:13000');
  assert.equal(flagFor('http:\n  session_ttl: 720h\n'), '--web-addr 127.0.0.2:13000');
  assert.equal(flagFor('http:\n  address: 127.0.0.2:13000\n'), '');
  for (const own of ['0.0.0.0:3001', '192.168.1.5:3000', '127.0.0.1:3000']) assert.equal(after(conf(own, false)), conf(own, false));
});

test('Syncthing moves its default web address, not a chosen one or an HTTPS one', {skip: !has('sed')}, t => {
  const file = path.join(tmp(t), 'config.xml');
  const script = run('syncthing').match(/gui=\$\([\s\S]*\nfi\n/)[0] + 'printf %s "$flag"';
  const flag = (address, tls) => {
    fs.writeFileSync(file, `<configuration>\n    <gui enabled="true" tls="${tls}">\n        <address>${address}</address>\n    </gui>\n</configuration>\n`);
    return spawnSync('sh', ['-c', script], {env: {...process.env, cfg: file}, encoding: 'utf8'}).stdout;
  };
  for (const a of ['0.0.0.0:8384', '127.0.0.2:18384']) assert.equal(flag(a, false), '--gui-address=127.0.0.2:18384');
  assert.equal(flag('0.0.0.0:8384', true), '');
  // HTTPS turned on after the move: back on every address, not stuck on loopback.
  assert.equal(flag('127.0.0.2:18384', true), '');
  assert.match(fs.readFileSync(file, 'utf8'), /<address>0\.0\.0\.0:8384<\/address>/);
  fs.unlinkSync(file);
  assert.equal(spawnSync('sh', ['-c', script], {env: {...process.env, cfg: file}, encoding: 'utf8'}).stdout, '--gui-address=127.0.0.2:18384');
  for (const own of ['127.0.0.1:8384', '0.0.0.0:9000', '192.168.1.5:8384']) assert.equal(flag(own, false), '');
});

test('A lost Syncthing configuration stays behind the gate on later starts too', {skip: !has('sed')}, t => {
  const dir = tmp(t);
  const file = path.join(dir, 'config.xml');
  // Stands in for `syncthing generate`, which writes its default address.
  fs.writeFileSync(path.join(dir, 'syncthing'), '#!/bin/sh\nfor a; do case $a in --home=*) h=${a#--home=};; esac; done\n' +
    'printf \'<configuration>\\n<gui tls="false">\\n<address>127.0.0.1:8384</address>\\n</gui>\\n</configuration>\\n\' > "$h/config.xml"\n', {mode: 0o755});
  const make = run('syncthing').match(/if \[ ! -e "\$cfg" \]; then[\s\S]*?\nfi\n/)[0];
  const script = make + run('syncthing').match(/gui=\$\([\s\S]*\nfi\n/)[0] + 'printf %s "$flag"';
  const start = () => spawnSync('sh', ['-c', script], {env: {PATH: `${dir}:${process.env.PATH}`, cfg: file}, encoding: 'utf8'}).stdout;
  for (let i = 0; i < 2; i++) assert.equal(start(), '--gui-address=127.0.0.2:18384');
  assert.match(fs.readFileSync(file, 'utf8'), /<address>127\.0\.0\.2:18384<\/address>/);
});
