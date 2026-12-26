'use strict';
// Root feature "disks": its dashboard block (copy, rendering, actions) and the mock endpoints.
// The phone's side (scan parsing, settings checks, mount commands) is covered by RootDisksCoreTest.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const {createMockServer} = require('./dashboard-mock/server.cjs');
const {rootPage, STATUS} = require('./root-dashboard.test.cjs');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8').replace(/\r\n/g, '\n');
const LOCALES = ['en', 'pt-BR', 'ar', 'ru', 'de', 'zh-CN'];
const plain = x => JSON.parse(JSON.stringify(x));
const placeholders = text => [...String(text).matchAll(/\{(\w+)\}/g)].map(m => m[1]).sort().join(',');

const start = html.indexOf('// ---- Root feature: disks ----'), end = html.indexOf('// ---- End root feature: disks ----');

const UUID1 = '1A2B-3C4D', UUID2 = '3f9c2a51-8d44-4a0b-9f1e-0c5d7a1b2e60';
const part = over => ({name: 'sdb1', device: '/dev/block/sdb1', size: 64023257088, type: 'vfat', label: 'Photos', uuid: UUID1, mountable: true, state: 'free', mounted: false,
  mountPoint: '', readOnly: false, note: '', noteDetail: '', owned: false, hint: '', ejected: false, ...over});
const disksStatus = (disks, {enabled = true, settings = {disks: []}, scanned = true} = {}) => STATUS({
  features: {...STATUS().features, disks: {enabled, settings, status: {scanned, time: 1700000000, ns: 'same', disks}, last: null}}});

test('the block is in place and every locale has the same keys and placeholders', () => {
  assert.ok(start > 0 && end > start);
  const p = rootPage('en');
  const copy = p.P.ROOT_UI.disks.copy;
  assert.deepEqual(Object.keys(copy), LOCALES);
  for (const locale of LOCALES.slice(1)) {
    assert.deepEqual(Object.keys(copy[locale]), Object.keys(copy.en), locale);
    for (const k of Object.keys(copy.en)) {
      assert.ok(copy[locale][k].trim().length > 0, `${locale}.${k}`);
      assert.equal(placeholders(copy[locale][k]), placeholders(copy.en[k]), `${locale}.${k}`);
    }
  }
});

test('a scanned list shows size, filesystem, label and uuid as data, in every language', async () => {
  for (const [language, locale] of [['en', 'en'], ['pt-BR', 'pt-BR'], ['ar', 'ar'], ['ru', 'ru']]) {
    const p = rootPage(language, {status: disksStatus([part({label: '<img onerror=x>'}), part({name: 'sdc1', uuid: UUID2, type: 'ext4', label: '', size: 2000396321280})])});
    await p.P.renderRoot();
    const out = p.nodes['#rtFeatures'].innerHTML, c = p.P.ROOT_UI.disks.copy[locale];
    assert.ok(out.includes('translate="no">&lt;img onerror=x&gt;</bdi>'), 'label escaped');
    assert.doesNotMatch(out, /<img/);
    assert.match(out, /64 GB · vfat · \/dev\/block\/sdb1|64[^<]*GB · vfat/);
    assert.ok(out.includes(c.unnamed), 'unlabelled disk');
    assert.ok(out.includes(UUID2) && out.includes(c.scan) && out.includes(c.stFree));
    assert.match(out, /data-act="rtDiskMount" data-uuid="1A2B-3C4D"/);
  }
});

test('state notes: Android-mounted disks have no switches; failures and the make-writable hint show', async () => {
  const p = rootPage('en', {status: disksStatus([
    part({state: 'android'}),
    part({name: 'sdc1', uuid: UUID2, type: 'ext4', state: 'ours', mounted: true, mountPoint: '/x', hint: 'own'}),
    part({name: 'sdd1', uuid: 'AAAA-BBBB', note: 'failed', noteDetail: 'mount: Invalid argument'}),
  ])});
  await p.P.renderRoot();
  const c = p.P.ROOT_UI.disks.copy.en, out = p.nodes['#rtFeatures'].innerHTML;
  const android = out.slice(out.indexOf('data-disk="1A2B-3C4D"'), out.indexOf(`data-disk="${UUID2}"`));
  assert.ok(android.includes(c.nAndroid) && android.includes(c.stAndroid));
  assert.doesNotMatch(android, /rtDiskMount|rtDiskEject/);
  const ours = out.slice(out.indexOf(`data-disk="${UUID2}"`), out.indexOf('data-disk="AAAA-BBBB"'));
  assert.ok(ours.includes(c.stOurs) && ours.includes(c.hOwn));
  assert.match(ours, /data-act="rtDiskEject"/); assert.match(ours, /data-act="rtDiskOwn"/);
  assert.ok(out.includes('translate="no">mount: Invalid argument</bdi>'));
});

test('controls stay disabled while the feature is off; no scan yet and an empty scan have their own text', async () => {
  const off = rootPage('en', {status: disksStatus([part()], {enabled: false})});
  await off.P.renderRoot();
  assert.match(off.nodes['#rtFeatures'].innerHTML, /data-act="rtDiskMount" data-uuid="1A2B-3C4D" disabled/);
  const c = off.P.ROOT_UI.disks.copy.en;
  assert.ok(off.nodes['#rtFeatures'].innerHTML.includes(c.needOn));
  const never = rootPage('en', {status: disksStatus([], {scanned: false})});
  await never.P.renderRoot();
  assert.ok(never.nodes['#rtFeatures'].innerHTML.includes(c.neverScanned));
  const none = rootPage('en', {status: disksStatus([])});
  await none.P.renderRoot();
  assert.ok(none.nodes['#rtFeatures'].innerHTML.includes(c.none));
});

test('configured disks that are unplugged can be forgotten', async () => {
  const settings = {disks: [{uuid: 'DEAD-BEEF', mount: true, writable: false}, {uuid: UUID1, mount: true, writable: true}]};
  const p = rootPage('en', {status: disksStatus([part()], {settings})});
  await p.P.renderRoot();
  const out = p.nodes['#rtFeatures'].innerHTML;
  assert.ok(out.includes('translate="no">DEAD-BEEF</bdi>') && out.includes(p.P.ROOT_UI.disks.copy.en.absent));
  await p.ACT.rtDiskForget({dataset: {uuid: 'DEAD-BEEF'}});
  assert.deepEqual(plain(p.calls.at(-1)), ['root/disks', 'POST', {settings: {disks: [{uuid: UUID1, mount: true, writable: true}]}}]);
});

test('switches post the whole list, keeping the other disks', async () => {
  const settings = {disks: [{uuid: UUID2, mount: true, writable: true}]};
  const p = rootPage('en', {status: disksStatus([part(), part({name: 'sdc1', uuid: UUID2, type: 'ext4'})], {settings})});
  await p.P.renderRoot();
  await p.ACT.rtDiskMount({on: false, dataset: {uuid: UUID1}});
  assert.deepEqual(plain(p.calls.at(-1)), ['root/disks', 'POST', {settings: {disks: [{uuid: UUID2, mount: true, writable: true}, {uuid: UUID1, mount: true, writable: false}]}}]);
  await p.ACT.rtDiskWrite({on: true, dataset: {uuid: UUID2}});
  assert.deepEqual(plain(p.calls.at(-1)), ['root/disks', 'POST', {settings: {disks: [{uuid: UUID2, mount: true, writable: false}]}}]);
  await p.ACT.rtDiskScan();
  assert.deepEqual(plain(p.calls.at(-1)), ['root/disks/scan', 'POST', {}]);
  assert.deepEqual(p.toasts.at(-1), [p.P.ROOT_UI.disks.copy.en.toastScanned, false]);
});

test('eject asks, ejects, then saves mount=false; make writable asks with a danger dialog', async () => {
  const settings = {disks: [{uuid: UUID1, mount: true, writable: true}]};
  const p = rootPage('en', {status: disksStatus([part({state: 'ours', mounted: true, hint: 'own'})], {settings})});
  await p.P.renderRoot();
  p.box.answer = false;
  await p.ACT.rtDiskEject({dataset: {uuid: UUID1}});
  assert.equal(p.asks.length, 1); assert.equal(p.calls.filter(c => c[1] === 'POST').length, 0, 'cancelled');
  p.box.answer = true;
  await p.ACT.rtDiskEject({dataset: {uuid: UUID1}});
  const posts = p.calls.filter(c => c[1] === 'POST').map(c => [c[0], plain(c[2])]);
  assert.deepEqual(posts, [['root/disks/eject', {uuid: UUID1}], ['root/disks', {settings: {disks: [{uuid: UUID1, mount: false, writable: true}]}}]]);
  assert.equal(p.asks.at(-1).danger, undefined);
  await p.ACT.rtDiskOwn({dataset: {uuid: UUID1}});
  assert.equal(p.asks.at(-1).danger, true);
  assert.deepEqual(plain(p.calls.at(-1)), ['root/disks/own', 'POST', {uuid: UUID1}]);
  p.box.answer = false;
  const before = p.calls.length;
  await p.ACT.rtDiskOwn({dataset: {uuid: UUID1}});
  assert.equal(p.calls.length, before, 'declined: nothing posted');
});

async function mock(t) {
  const server = createMockServer({log() {}, delayMs: 5, jobStepMs: 1});
  await new Promise(r => server.listen(0, '127.0.0.1', r)); t.after(() => { server.closeAllConnections(); server.close(); });
  const base = `http://127.0.0.1:${server.address().port}`;
  return async (route, method = 'GET', body) => {
    const res = await fetch(base + '/api/' + route, {method, headers: {Authorization: 'Bearer demo', ...(body === undefined ? {} : {'Content-Type': 'application/json'})}, body: body === undefined ? undefined : JSON.stringify(body)});
    return {status: res.status, data: await res.json().catch(() => null)};
  };
}

test('mock: scan lists two USB partitions; mount, eject and make-writable follow the settings', async t => {
  const r = await mock(t);
  await r('root', 'POST', {enabled: true});
  assert.equal((await r('root/disks/scan', 'POST', {})).status, 200);
  const scanned = (await r('root')).data.features.disks.status;
  assert.equal(scanned.scanned, true); assert.equal(scanned.disks.length, 2);
  assert.deepEqual(scanned.disks.map(d => d.type), ['vfat', 'ext4']);
  assert.ok(scanned.disks.every(d => d.state === 'free' && d.mountable));
  const bad = await r('root/disks', 'POST', {settings: {disks: [{uuid: '../x', mount: true}]}});
  assert.equal(bad.status, 400); assert.equal(bad.data.code, 'invalid_uuid');
  assert.equal((await r('root/disks', 'POST', {settings: {disks: [{uuid: UUID1}, {uuid: UUID1.toLowerCase()}]}})).data.code, 'duplicate');
  assert.equal((await r('root/disks', 'POST', {settings: {disks: Array.from({length: 17}, (_, i) => ({uuid: `disk-${i}-uuid`}))}})).data.code, 'too_many');
  const on = (await r('root/disks', 'POST', {enabled: true, settings: {disks: [{uuid: UUID1, mount: true, writable: true}, {uuid: UUID2, mount: true, writable: true}]}})).data;
  const [vfat, ext4] = on.features.disks.status.disks;
  assert.equal(vfat.state, 'ours'); assert.equal(vfat.hint, ''); assert.equal(ext4.state, 'ours'); assert.equal(ext4.hint, 'own');
  assert.equal((await r('root/disks/own', 'POST', {uuid: UUID2})).status, 200);
  assert.equal((await r('root')).data.features.disks.status.disks[1].hint, '');
  assert.equal((await r('root/disks/eject', 'POST', {uuid: UUID2})).status, 200);
  assert.equal((await r('root')).data.features.disks.status.disks[1].state, 'free');
  const again = await r('root/disks/eject', 'POST', {uuid: UUID2});
  assert.equal(again.status, 502); assert.equal(again.data.features.disks.last.code, 'not_ours');
  assert.equal((await r('root/disks/nope', 'POST', {})).status, 404);
  // Saving mount=false (what the dashboard does after an eject), then mount=true mounts it again.
  await r('root/disks', 'POST', {settings: {disks: [{uuid: UUID1, mount: true, writable: true}, {uuid: UUID2, mount: false, writable: true}]}});
  const back = (await r('root/disks', 'POST', {settings: {disks: [{uuid: UUID1, mount: true, writable: true}, {uuid: UUID2, mount: true, writable: true}]}})).data;
  assert.equal(back.features.disks.status.disks[1].state, 'ours');
});
