// Regression checks for the catalogued JDownloader 2 container and its protected local web bridge.
'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');

const catalog = JSON.parse(fs.readFileSync('app/src/main/assets/apps.json', 'utf8'));
const resources = JSON.parse(fs.readFileSync('app/src/main/assets/resources.json', 'utf8'));
const app = catalog.find(a => a.id === 'jdownloader2');
const appsActivity = fs.readFileSync('app/src/main/java/dev/homedroid/AppsActivity.kt', 'utf8');
const services = fs.readFileSync('app/src/main/java/dev/homedroid/Services.kt', 'utf8');
const storage = fs.readFileSync('app/src/main/java/dev/homedroid/Storage.kt', 'utf8');

test('JDownloader 2 is a pinned multi-architecture OCI module', () => {
  assert.ok(app, 'module is in the built-in catalog');
  assert.deepEqual(app.arches, ['arm64', 'amd64']);
  assert.equal(app.update.kind, 'oci');
  assert.match(app.images.server, /^jlesage\/jdownloader-2:v26\.12\.2@sha256:[0-9a-f]{64}$/);
  assert.equal(app.port, 5800);
  assert.equal(app.storage.path, '/downloads');
  assert.equal(app.storage.label, 'Downloads');
});

test('configuration and downloads persist in separate mounts', () => {
  const server = app.services.find(s => s.name === 'server');
  assert.deepEqual(server.binds, [['@data/config', '/config'], ['@storage', '/output']]);
  assert.equal(server.env.JDOWNLOADER_MAX_MEM, '512M');
  assert.equal(server.env.WEB_LOCALHOST_ONLY, '1');
  assert.equal(server.env.WEB_LISTENING_PORT, '15800');
  assert.equal(server.env.VNC_LOCALHOST_ONLY, '1');
  assert.equal(server.env.VNC_LISTENING_PORT, undefined);
  for (const key of ['WEB_TERMINAL', 'WEB_FILE_MANAGER', 'WEB_AUDIO', 'WEB_MICROPHONE', 'WEB_NOTIFICATION']) {
    assert.equal(server.env[key], '0', key + ' stays disabled');
  }
});

test('the local web bridge binds only to Homedroid gate loopback and dashboard sessions', () => {
  assert.deepEqual(app.gate, {internalPort: 15800, auth: 'dashboard'});
  const proxy = app.services.find(s => s.name === 'web-proxy');
  assert.deepEqual(proxy.run, [
    '/usr/bin/socat',
    'TCP4-LISTEN:15800,bind=127.0.0.2,reuseaddr,fork',
    'TCP4:127.0.0.1:15800'
  ]);
  assert.equal(app.install, 'apk add --no-cache socat');
  assert.equal(app.uninstall, 'apk del socat');
});

test('resource estimates and documentation include JDownloader 2', () => {
  assert.deepEqual(resources.jdownloader2, {
    ram: '300–600 MB',
    cpu: 'medium',
    note: 'Estimated; the Java heap is capped at 512 MB. Link checks, transfers and archive extraction can briefly raise CPU use.'
  });
  assert.match(fs.readFileSync('README.md', 'utf8'), /JDownloader 2/);
  assert.match(fs.readFileSync('README.md', 'utf8'), /300–600 MB/);
  assert.match(fs.readFileSync('site/index.html', 'utf8'), /JDownloader 2/);
  assert.match(fs.readFileSync('site/index.html', 'utf8'), /300–600 MB/);
});

test('Downloads can be assigned to removable and root-mounted external volumes', () => {
  assert.ok(app.storage, 'the module exposes Homedroid storage selection');
  assert.equal(app.storage.path, '/downloads');
  assert.equal(app.storage.label, 'Downloads');
  const server = app.services.find(s => s.name === 'server');
  assert.ok(server.binds.some(([host, guest]) => host === '@storage' && guest === '/output'),
    'the chosen host folder is mounted at JDownloader\'s output directory');

  assert.match(appsActivity, /if \(app\.storagePath != null\)[\s\S]*?chooseStorage\(app\)/,
    'installed modules with storage expose a location picker');
  assert.match(appsActivity, /private fun chooseStorage\(app: AppDef\)[\s\S]*?Storage\.volumes\(this\)[\s\S]*?Storage\.folderOn\(volume, app\)[\s\S]*?cfg\.setStorageDir\(app, dir\?\.path\)/,
    'the picker persists the selected folder on the selected volume');
  assert.match(storage, /return system \+ RootDisks\.volumes\(ctx\)/,
    'volumes mounted by Root > Disks are included in the picker');
  assert.match(services, /host == "@storage" -> storageDir/,
    'the selected external path becomes the container bind source');
  assert.match(services, /waitFor\(storageDir\.takeIf \{ usesStorage \}, command\)/,
    'JDownloader waits for its selected drive and does not silently download to internal storage if it disappears');
});
