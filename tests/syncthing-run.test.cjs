'use strict';
// Verifies Syncthing's startup script in apps.json under realistic Android ifconfig output,
// DHCP address changes, idempotency, user-customized listen addresses and missing config.xml.
// Run with node --test tests/syncthing-run.test.cjs (no dependencies).
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {execFileSync} = require('node:child_process');

const apps = JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'app/src/main/assets/apps.json'), 'utf8'));
const syncthing = apps.find(a => a.id === 'syncthing');

function findSh() {
  if (process.platform !== 'win32') return 'sh';
  for (const p of ['C:\\Program Files\\Git\\bin\\sh.exe', 'C:\\Program Files\\Git\\usr\\bin\\sh.exe']) {
    if (fs.existsSync(p)) return p;
  }
  return null;
}

const SH = findSh();
const toPosix = p => (process.platform === 'win32' ? p.replace(/^([A-Za-z]):/, (_, d) => `/${d.toLowerCase()}`).replace(/\\/g, '/') : p);

function runScript(t, {configXml = null, pinIp = null, ifconfigOut = ''} = {}) {
  assert.ok(SH, 'POSIX sh is required to run tests/syncthing-run.test.cjs');
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'syncthing-run-'));
  t.after(() => fs.rmSync(tmp, {recursive: true, force: true}));

  const stateDir = path.join(tmp, 'var-lib-syncthing');
  const binDir = path.join(tmp, 'bin');
  const execLog = path.join(tmp, 'syncthing-argv.txt');
  fs.mkdirSync(stateDir, {recursive: true});
  fs.mkdirSync(binDir, {recursive: true});

  if (configXml !== null) fs.writeFileSync(path.join(stateDir, 'config.xml'), configXml);
  if (pinIp !== null) fs.writeFileSync(path.join(stateDir, '.homedroid-listen-ip'), `${pinIp}\n`);

  const fakeIfconfig = path.join(binDir, 'ifconfig');
  fs.writeFileSync(fakeIfconfig, `#!/bin/sh\ncat <<'EOF'\n${ifconfigOut}\nEOF\n`, {mode: 0o755});
  const fakeSyncthing = path.join(binDir, 'syncthing');
  fs.writeFileSync(fakeSyncthing, `#!/bin/sh\nprintf '%s\\n' "$@" > "${toPosix(execLog)}"\n`, {mode: 0o755});

  const rewritten = syncthing.run[2]
    .replaceAll('/var/lib/syncthing', toPosix(stateDir))
    .replace('/usr/bin/syncthing', toPosix(fakeSyncthing));

  const env = {...process.env, PATH: `${toPosix(binDir)}:${process.env.PATH || ''}`};
  const stdout = execFileSync(SH, ['-c', rewritten], {env, encoding: 'utf8'});
  return {
    stdout,
    config: fs.existsSync(path.join(stateDir, 'config.xml')) ? fs.readFileSync(path.join(stateDir, 'config.xml'), 'utf8') : null,
    pin: fs.existsSync(path.join(stateDir, '.homedroid-listen-ip')) ? fs.readFileSync(path.join(stateDir, '.homedroid-listen-ip'), 'utf8').trim() : null,
    argv: fs.existsSync(execLog) ? fs.readFileSync(execLog, 'utf8').trim().split('\n') : [],
  };
}

const DEFAULT_CFG = [
  '<configuration version="37">',
  '  <options>',
  '    <listenAddress>default</listenAddress>',
  '  </options>',
  '</configuration>',
  '',
].join('\n');

const IFCONFIG_MULTI = [
  'lo        Link encap:Local Loopback  ',
  '          inet addr:127.0.0.1  Mask:255.0.0.0',
  'dummy0    Link encap:Ethernet  HWaddr 00:00:00:00:00:00  ',
  '          inet addr:192.0.2.10  Mask:255.255.255.0',
  'tun0      Link encap:UNSPEC  ',
  '          inet addr:100.64.0.9  P-t-P:100.64.0.9  Mask:255.255.255.255',
  'wlan0     Link encap:Ethernet  HWaddr AA:BB:CC:DD:EE:FF  ',
  '          inet addr:192.168.18.240  Bcast:192.168.18.255  Mask:255.255.255.0',
].join('\n');

test('fresh default config pins wlan0 LAN IP and sets alwaysLocalNet', t => {
  const res = runScript(t, {configXml: DEFAULT_CFG, ifconfigOut: IFCONFIG_MULTI});
  assert.match(res.config, /<listenAddress>tcp:\/\/192\.168\.18\.240:22000<\/listenAddress>/);
  assert.match(res.config, /<listenAddress>quic:\/\/192\.168\.18\.240:22000<\/listenAddress>/);
  assert.match(res.config, /<listenAddress>dynamic\+https:\/\/relays\.syncthing\.net\/endpoint<\/listenAddress>/);
  assert.doesNotMatch(res.config, /<listenAddress>default<\/listenAddress>/);
  assert.match(res.config, /<alwaysLocalNet>0\.0\.0\.0\/0<\/alwaysLocalNet><alwaysLocalNet>::\/0<\/alwaysLocalNet>/);
  assert.equal(res.pin, '192.168.18.240');
  assert.equal(res.argv[0], 'serve');
});

test('DHCP IP change refreshes Homedroid-pinned listen addresses without duplicating alwaysLocalNet', t => {
  const stale = [
    '<configuration version="37">',
    '  <options><alwaysLocalNet>0.0.0.0/0</alwaysLocalNet><alwaysLocalNet>::/0</alwaysLocalNet>',
    '    <listenAddress>tcp://10.1.2.3:22000</listenAddress>',
    '    <listenAddress>quic://10.1.2.3:22000</listenAddress>',
    '    <listenAddress>dynamic+https://relays.syncthing.net/endpoint</listenAddress>',
    '  </options>',
    '</configuration>',
    '',
  ].join('\n');
  const res = runScript(t, {configXml: stale, pinIp: '10.1.2.3', ifconfigOut: IFCONFIG_MULTI});
  assert.match(res.config, /<listenAddress>tcp:\/\/192\.168\.18\.240:22000<\/listenAddress>/);
  assert.match(res.config, /<listenAddress>quic:\/\/192\.168\.18\.240:22000<\/listenAddress>/);
  assert.doesNotMatch(res.config, /10\.1\.2\.3/);
  assert.equal(res.config.match(/<alwaysLocalNet>0\.0\.0\.0\/0<\/alwaysLocalNet>/g).length, 1);
  assert.equal(res.pin, '192.168.18.240');
});

test('re-running with unchanged LAN IP is byte-identical', t => {
  const first = runScript(t, {configXml: DEFAULT_CFG, ifconfigOut: IFCONFIG_MULTI});
  const second = runScript(t, {configXml: first.config, pinIp: first.pin, ifconfigOut: IFCONFIG_MULTI});
  assert.equal(second.config, first.config);
  assert.equal(second.pin, first.pin);
});

test('user-customized listen addresses stay untouched', t => {
  const customTailscaleIp = [
    '<configuration version="37">',
    '  <options><alwaysLocalNet>0.0.0.0/0</alwaysLocalNet><alwaysLocalNet>::/0</alwaysLocalNet>',
    '    <listenAddress>tcp://100.64.0.5:22000</listenAddress>',
    '    <listenAddress>quic://100.64.0.5:22000</listenAddress>',
    '  </options>',
    '</configuration>',
    '',
  ].join('\n');
  const r1 = runScript(t, {configXml: customTailscaleIp, pinIp: '192.168.1.50', ifconfigOut: IFCONFIG_MULTI});
  assert.equal(r1.config, customTailscaleIp);

  const customPortNoPin = [
    '<configuration version="37">',
    '  <options><alwaysLocalNet>0.0.0.0/0</alwaysLocalNet><alwaysLocalNet>::/0</alwaysLocalNet>',
    '    <listenAddress>tcp://0.0.0.0:22001</listenAddress>',
    '  </options>',
    '</configuration>',
    '',
  ].join('\n');
  const r2 = runScript(t, {configXml: customPortNoPin, ifconfigOut: IFCONFIG_MULTI});
  assert.equal(r2.config, customPortNoPin);
});

test('falls back to RFC1918 private IPv4 when wlan/eth/en is absent', t => {
  const ifconfigPrivateOnly = [
    'lo        Link encap:Local Loopback  ',
    '          inet addr:127.0.0.1  Mask:255.0.0.0',
    'rmnet0    Link encap:UNSPEC  ',
    '          inet addr:10.44.12.8  Mask:255.255.255.0',
  ].join('\n');
  const res = runScript(t, {configXml: DEFAULT_CFG, ifconfigOut: ifconfigPrivateOnly});
  assert.match(res.config, /<listenAddress>tcp:\/\/10\.44\.12\.8:22000<\/listenAddress>/);
});

test('missing config.xml does not fail and still starts Syncthing', t => {
  const res = runScript(t, {configXml: null, ifconfigOut: IFCONFIG_MULTI});
  assert.equal(res.config, null);
  assert.equal(res.argv[0], 'serve');
});
