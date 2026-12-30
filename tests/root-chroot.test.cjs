'use strict';
// Root feature "chroot" (RootChroot.kt): its dashboard block, catalogue, mock endpoints and the phone/mock status contract.
// The phone's side (launch command, probe parsing, fallback counting, launcher script) is covered by RootChrootCoreTest.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const {createMockServer} = require('./dashboard-mock/server.cjs');
const {rootPage, STATUS, COPY} = require('./root-dashboard.test.cjs');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8').replace(/\r\n/g, '\n');
const start = html.indexOf('// ---- Root feature: chroot ----'), end = html.indexOf('// ---- End root feature: chroot ----');
const block = html.slice(start, end);
const LOCALES = ['en', 'pt-BR', 'ar', 'ru', 'de'];
const LANGS = {en: 'en-US', 'pt-BR': 'pt-BR', ar: 'ar-SA', ru: 'ru-RU', de: 'de-DE'};
const placeholders = text => [...String(text).matchAll(/\{(\w+)\}/g)].map(m => m[1]).sort().join(',');
const plain = x => JSON.parse(JSON.stringify(x));

function sameShape(en, other, where) {
  assert.deepEqual(Object.keys(other), Object.keys(en), where);
  for (const k of Object.keys(en)) {
    if (typeof en[k] === 'object') { sameShape(en[k], other[k], `${where}.${k}`); continue; }
    assert.ok(String(other[k]).trim().length > 0, `${where}.${k}`);
    assert.equal(placeholders(other[k]), placeholders(en[k]), `${where}.${k} placeholders`);
  }
}

const ON = (status = {}, over = {}) => STATUS({features: {...STATUS().features, chroot: {enabled: true, settings: {}, last: null, status: {
  active: true, ready: true, alpine: true, probe: {ok: true, failed: null, links: 'ok'}, modules: ['jellyfin', 'qbittorrent'], fallback: [], ...status}, ...over}}});

test('the block is in place and the catalogue has the same keys in every language', async () => {
  assert.ok(start > 0 && end > start);
  const p = rootPage('en');
  const ui = p.P.ROOT_UI.chroot;
  assert.deepEqual(Object.keys(ui.copy), LOCALES);
  for (const locale of LOCALES.slice(1)) sameShape(ui.copy.en, ui.copy[locale], locale);
  for (const code of ['setup_failed', 'workdir', 'exited']) assert.ok(ui.copy.en.reasons[code], code);
  for (const step of ['tools', 'rootfs', 'private', 'bind', 'chroot', 'links']) assert.ok(ui.copy.en.steps[step], step);
  assert.match(ui.copy.en.riskTitle, /Experimental/);
  assert.match(COPY.en.f.chroot.t, /experimental/i);
  for (const locale of LOCALES) assert.match(ui.copy[locale].risk, /uid 0|root/i, `${locale} says the modules run as root`);
});

test('the security warning is shown even while the feature is off, in every language', async () => {
  for (const locale of LOCALES) {
    const p = rootPage(LANGS[locale]);
    await p.P.renderRoot();
    const c = p.P.ROOT_UI.chroot.copy[locale], card = p.nodes['#rtFeatures'].innerHTML;
    const mine = card.slice(card.indexOf('data-root-feature="chroot"'));
    assert.ok(mine.includes(c.riskTitle), locale);
    assert.ok(mine.includes(c.scope), locale);
    assert.ok(!mine.includes(c.stActive) && !mine.includes(c.retry), 'no status while off');
  }
});

test('status: in use, the modules in chroot, and the probe note', async () => {
  for (const locale of LOCALES) {
    const p = rootPage(LANGS[locale], {status: ON()});
    await p.P.renderRoot();
    const c = p.P.ROOT_UI.chroot.copy[locale], card = p.nodes['#rtFeatures'].innerHTML;
    assert.ok(card.includes(c.stActive), locale);
    assert.ok(card.includes(`${c.running}: <bdi class="mono" dir="ltr" translate="no">jellyfin</bdi>, <bdi class="mono" dir="ltr" translate="no">qbittorrent</bdi>`), locale);
    assert.ok(card.includes(c.linksOk), locale);
    assert.ok(card.includes(c.owner), locale);
    assert.ok(!card.includes('data-act="rtChrootRetry"'));
  }
  const idle = rootPage('en', {status: ON({active: false, ready: false, probe: null, modules: []})});
  await idle.P.renderRoot();
  assert.ok(idle.nodes['#rtFeatures'].innerHTML.includes(idle.P.ROOT_UI.chroot.copy.en.stIdle));
  const waiting = rootPage('en', {status: ON({modules: []})});
  await waiting.P.renderRoot();
  assert.ok(waiting.nodes['#rtFeatures'].innerHTML.includes(waiting.P.ROOT_UI.chroot.copy.en.none));
});

test('status: which modules fell back and why, with a retry button', async () => {
  const fallback = [{name: 'sonarr', code: 'exited', exit: 127}, {name: 'radarr', code: 'setup_failed', exit: 111}, {name: 'x<b>', code: 'workdir', exit: 112}];
  for (const locale of LOCALES) {
    const p = rootPage(LANGS[locale], {status: ON({fallback})});
    await p.P.renderRoot();
    const c = p.P.ROOT_UI.chroot.copy[locale], card = p.nodes['#rtFeatures'].innerHTML;
    assert.ok(card.includes(c.fellBack), locale);
    assert.ok(card.includes(`<bdi class="mono" dir="ltr" translate="no">sonarr</bdi>: ${c.reasons.exited.replace('{exit}', '127')}`), locale);
    assert.ok(card.includes(`translate="no">radarr</bdi>: ${c.reasons.setup_failed}`), locale);
    assert.ok(card.includes(c.reasons.workdir), locale);
    assert.ok(card.includes('x&lt;b&gt;') && !card.includes('x<b>'), 'names are escaped');
    assert.ok(card.includes('data-act="rtChrootRetry"') && card.includes(c.retry), locale);
  }
  const p = rootPage('pt-BR', {status: ON({fallback})});
  await p.P.renderRoot();
  await p.ACT.rtChrootRetry();
  assert.deepEqual(plain(p.calls.at(-1)), ['root/chroot/retry', 'POST', {}]);
  assert.deepEqual(p.toasts.at(-1), [p.P.ROOT_UI.chroot.copy['pt-BR'].retried, false]);
});

test('status: a failed probe says which step, and a missing Alpine is explained', async () => {
  for (const locale of LOCALES) {
    for (const step of ['tools', 'rootfs', 'private', 'bind', 'chroot', 'links']) {
      const p = rootPage(LANGS[locale], {status: ON({active: false, ready: false, modules: [], probe: {ok: false, failed: step, links: step === 'links' ? 'broken' : 'unchecked'}})});
      await p.P.renderRoot();
      const c = p.P.ROOT_UI.chroot.copy[locale], card = p.nodes['#rtFeatures'].innerHTML;
      assert.ok(card.includes(c.probeFail.replace('{step}', c.steps[step])), `${locale} ${step}`);
      assert.ok(!card.includes(c.linksOk));
    }
  }
  const p = rootPage('en', {status: ON({active: false, ready: false, alpine: false, probe: null, modules: []})});
  await p.P.renderRoot();
  assert.ok(p.nodes['#rtFeatures'].innerHTML.includes(p.P.ROOT_UI.chroot.copy.en.noAlpine));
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

test('mock: off reports nothing running; on lists the modules and the fallback; retry clears it', async t => {
  const r = await mock(t);
  const off = (await r('root')).data.features.chroot;
  assert.equal(off.enabled, false);
  assert.deepEqual(off.status, {choices:off.status.choices, active: false, ready: false, alpine: true, oci: false, probe: null, modules: [], fallback: []});
  assert.equal((await r('root/chroot', 'POST', {enabled: true})).status, 409, 'needs root first');
  await r('root', 'POST', {enabled: true});
  await r('root/chroot', 'POST', {settings:{selected:['jellyfin','qbittorrent','sonarr','n8n']}});
  const on = (await r('root/chroot', 'POST', {enabled: true})).data.features.chroot;
  assert.equal(on.enabled, true); assert.equal(on.last.ok, true);
  assert.equal(on.status.active, true);
  assert.deepEqual(on.status.probe, {ok: true, failed: null, links: 'ok'});
  assert.deepEqual(on.status.modules, ['jellyfin', 'qbittorrent']);
  assert.deepEqual(on.status.fallback, [{name: 'sonarr', code: 'exited', exit: 127}]);
  const retried = await r('root/chroot/retry', 'POST', {});
  assert.equal(retried.status, 200);
  assert.deepEqual(retried.data.features.chroot.status.fallback, []);
  assert.ok(retried.data.features.chroot.status.modules.includes('sonarr'));
  assert.equal((await r('root/chroot/nope', 'POST', {})).status, 404);
  const back = (await r('root/chroot', 'POST', {enabled: false})).data.features.chroot;
  assert.equal(back.status.active, false); assert.deepEqual(back.status.modules, []);
});

test('the mock status has the same fields as RootChroot.status on the phone', () => {
  const kt = fs.readFileSync('app/src/main/java/dev/homedroid/RootChroot.kt', 'utf8');
  const status = kt.slice(kt.indexOf('override fun status'), kt.indexOf('/** POST /api/root/chroot/retry'));
  const phone = [...status.matchAll(/\.put\("(\w+)"/g)].map(m => m[1]);
  const {ROOT_MOCK} = require('./dashboard-mock/fixtures.cjs');
  const ours = ROOT_MOCK.chroot.status({root: {enabled: true, granted: true}}, {enabled: true});
  for (const key of ['active', 'ready', 'alpine', 'oci', 'choices', 'probe', 'modules', 'fallback']) {
    assert.ok(phone.includes(key), `phone sends ${key}`);
    assert.ok(key in ours, `mock sends ${key}`);
  }
  for (const key of ['ok', 'failed', 'links']) assert.ok(phone.includes(key) && key in ours.probe, `probe.${key}`);
  for (const key of ['name', 'code', 'exit']) assert.ok(phone.includes(key), `fallback.${key}`);
  const core = fs.readFileSync('app/src/main/java/dev/homedroid/RootChrootCore.kt', 'utf8');
  for (const code of ['setup_failed', 'workdir', 'exited']) assert.ok(core.includes(`"${code}"`), `core knows ${code}`);
});

test('the OCI opt-in renders in every language and posts only its own setting', async () => {
  for (const locale of LOCALES) {
    const p = rootPage(LANGS[locale], {status: ON({oci: false})});
    await p.P.renderRoot();
    const c = p.P.ROOT_UI.chroot.copy[locale], card = p.nodes['#rtFeatures'].innerHTML;
    assert.ok(card.includes(c.ociLabel), `${locale} label`);
    assert.ok(card.includes(c.ociHint), `${locale} hint`);
    assert.ok(/<input type="checkbox" data-change="rtChrootOci" >/.test(card), `${locale} unchecked by default`);
    const on = rootPage(LANGS[locale], {status: ON({oci: true})});
    await on.P.renderRoot();
    assert.ok(/<input type="checkbox" data-change="rtChrootOci" checked>/.test(on.nodes['#rtFeatures'].innerHTML), `${locale} checked`);
    // The switch only shows while the feature is on.
    const off = rootPage(LANGS[locale], {status: STATUS()});
    await off.P.renderRoot();
    assert.ok(!off.nodes['#rtFeatures'].innerHTML.includes('data-change="rtChrootOci"'), `${locale} hidden while off`);
  }
  const p = rootPage('pt-BR', {status: ON({oci: false})});
  await p.P.renderRoot();
  await p.CHG.rtChrootOci({checked: true});
  assert.deepEqual(plain(p.calls.at(-1)), ['root/chroot', 'POST', {settings: {oci: true}}]);
  assert.deepEqual(p.toasts.at(-1), [p.P.ROOT_UI.chroot.copy['pt-BR'].ociSaved, false]);
  await p.CHG.rtChrootOci({checked: false});
  assert.deepEqual(plain(p.calls.at(-1)), ['root/chroot', 'POST', {settings: {oci: false}}]);
});

test('mock: the OCI setting is saved and a pulled image joins the chroot', async t => {
  const r = await mock(t);
  await r('root', 'POST', {enabled: true});
  await r('root/chroot', 'POST', {settings:{selected:['jellyfin','qbittorrent','sonarr','n8n']}});
  const on = (await r('root/chroot', 'POST', {enabled: true})).data.features.chroot;
  assert.equal(on.status.oci, false);
  assert.ok(!on.status.modules.includes('n8n-server'), 'images stay on proot by default');
  const bad = await r('root/chroot', 'POST', {settings: {oci: 'yes'}});
  assert.equal(bad.status, 400);
  assert.equal(bad.data.code, 'invalid');
  const saved = (await r('root/chroot', 'POST', {settings: {oci: true}})).data.features.chroot;
  assert.equal(saved.settings.oci, true);
  assert.equal(saved.status.oci, true);
  assert.ok(saved.status.modules.includes('n8n-server'));
  const cleared = (await r('root/chroot', 'POST', {settings: {oci: false}})).data.features.chroot;
  assert.equal(cleared.settings.oci, false);
  assert.equal(cleared.status.oci, false);
  assert.ok(!cleared.status.modules.includes('n8n-server'));
});

test('the launcher asset is shipped and Alpine routes only module daemons through it', () => {
  assert.ok(fs.existsSync('app/src/main/assets/chroot-launcher.sh'));
  const launcher = fs.readFileSync('app/src/main/assets/chroot-launcher.sh', 'utf8');
  // toybox on Android treats a non-directory bind source as a loop image, so device nodes are made with mknod.
  assert.match(launcher, /for t in unshare chroot mount mknod stat readlink; do/);
  assert.ok(!launcher.includes('mount -o bind /dev/null'), 'no device node is bind mounted');
  assert.match(launcher, /mknod -m 666 "\$PD\/null" c 1 3/);
  assert.match(launcher, /^make_node\(\) \{/m, 'the device node helper is there');
  const services = fs.readFileSync('app/src/main/java/dev/homedroid/Services.kt', 'utf8');
  assert.equal([...services.matchAll(/alpine\.daemonCommand\(/g)].length, 2, 'the app and service paths');
  assert.ok(!/alpine\.command\(/.test(services), 'no module daemon is built without the chroot decision');
  const deploys = fs.readFileSync('app/src/main/java/dev/homedroid/Deploys.kt', 'utf8');
  assert.ok(!deploys.includes('daemonCommand'), 'deployments stay on proot');
  for (const f of ['Terminal.kt', 'NetworkTools.kt', 'SshAdmin.kt']) {
    assert.ok(!fs.readFileSync(`app/src/main/java/dev/homedroid/${f}`, 'utf8').includes('daemonCommand'), `${f} stays on proot`);
  }
});

test('only explicitly selected modules enter chroot, even after enabling OCI', async t => {
  const r = await mock(t);
  await r('root', 'POST', {enabled:true});
  const save = async settings => (await r('root/chroot','POST',{settings})).data.features.chroot;
  const on = (await r('root/chroot','POST',{enabled:true})).data.features.chroot;
  assert.deepEqual(on.status.modules, []);
  assert.deepEqual((await save({selected:['mosquitto']})).status.modules, ['mosquitto']);
  assert.deepEqual((await save({oci:true})).status.modules, ['mosquitto']);
  assert.deepEqual((await save({selected:['n8n']})).status.modules, ['n8n-server']);
  assert.deepEqual((await save({selected:[]})).status.modules, []);
  for (const selected of [null, 'all', ['*'], [3], ['custom-test']])
    assert.equal((await r('root/chroot','POST',{settings:{selected}})).status,400);
});

test('selection can be prepared while off and the checkbox posts exact module IDs', async () => {
  const choices = [{id:'mosquitto',name:'MQTT <test>'},{id:'n8n',name:'n8n',image:true}];
  for (const locale of LOCALES) {
    const p = rootPage(LANGS[locale], {status:ON({choices}, {enabled:false,settings:{selected:['mosquitto']}})});
    await p.P.renderRoot();
    const card = p.nodes['#rtFeatures'].innerHTML;
    assert.match(card, /data-module="mosquitto" checked/);
    assert.ok(card.includes('MQTT &lt;test&gt;'));
    assert.match(card, /data-module="n8n" [^>]*disabled/);
    await p.CHG.rtChrootModule({dataset:{module:'mosquitto'},checked:false});
    assert.deepEqual(plain(p.calls.at(-1)), ['root/chroot','POST',{settings:{selected:[]}}]);
  }
});

test('a tick that was not saved is taken back, and only one change is sent at a time', async () => {
  const status = ON({choices: [{id: 'mosquitto', name: 'Mosquitto'}]}, {settings: {selected: ['mosquitto']}});
  const p = rootPage('en', {status, fail: {status: 502, data: {error: 'x', code: 'failed'}}});
  await p.P.renderRoot();
  const off = {dataset: {module: 'mosquitto'}, checked: false}, image = {checked: true};
  await p.CHG.rtChrootModule(off);
  assert.equal(off.checked, true, 'the module still runs as root');
  await p.CHG.rtChrootOci(image);
  assert.equal(image.checked, false);
  const ok = rootPage('en', {status});
  await ok.P.renderRoot();
  const a = {dataset: {module: 'mosquitto'}, checked: false}, b = {checked: true}, posts = () => ok.calls.filter(c => c[1] === 'POST').length;
  await Promise.all([ok.CHG.rtChrootModule(a), ok.CHG.rtChrootOci(b)]);
  assert.equal(posts(), 1);
  assert.equal(b.checked, false, 'the second one is refused visibly');
});
