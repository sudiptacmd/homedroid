'use strict';
// The NetBird module card and settings dialog on the web dashboard, sliced out of dashboard.html
// and run in node:vm like tests/minecraft-dashboard.test.cjs.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');

const html = fs.readFileSync(path.join(__dirname, '..', 'app', 'src', 'main', 'assets', 'dashboard.html'), 'utf8');
const start = html.indexOf('// ---- NetBird ----');
const end = html.indexOf('\n}\n', html.indexOf('async function nbSettings()', start)) + 3;
assert.ok(start > 0 && end > start, 'the NetBird section must keep its marker and nbSettings');
const script = html.slice(start, end);

const NETBIRD = {hostname: 'homedroid', hasSetupKey: false, managementUrl: '', proxy: false, proxyPort: 1056,
  status: {state: 'Running', ip: '100.90.12.34', fqdn: 'homedroid.netbird.cloud', peers: 4, peersConnected: 2}};

function setup({locale = 'en', netbird = NETBIRD} = {}) {
  const field = () => ({value: '', checked: false, focus() {}});
  const elements = {hostname: field(), setupKey: field(), managementUrl: field(), proxy: field()};
  const form = {innerHTML: '', elements};
  const dlg = {returnValue: '', onclose: null, showModal() { this.open = true; }};
  const posted = [];
  const ctx = vm.createContext({
    moduleConnectionLocale: () => locale,
    esc: s => String(s).replace(/[&<>"']/g, c => `&#${c.charCodeAt(0)};`),
    icon: name => `<i-${name}/>`,
    findMod: () => ({id: 'netbird', netbird}),
    $: sel => (sel === '#modal' ? dlg : form),
    api: (route, opts) => { posted.push({route, opts}); return Promise.resolve({}); },
    run: (promise, label) => { posted.push({label}); return promise; },
  });
  vm.runInContext(script + '\nthis.M = {netbirdCopy, netbirdInfo, netbirdDialog, nbSettings};', ctx);
  return {M: ctx.M, form, dlg, posted};
}

test('the card shows the state, address, DNS name and peers', () => {
  const {M} = setup();
  const card = M.netbirdInfo(NETBIRD);
  assert.match(card, /Connected/);
  assert.match(card, /100\.90\.12\.34/);
  assert.match(card, /title="NetBird DNS name">homedroid\.netbird\.cloud/);
  assert.match(card, /Peers connected: 2 of 4/);
  const failing = M.netbirdInfo({status: {state: 'Error', error: 'login: setup key is invalid'}});
  assert.match(failing, /Not connected/);
  assert.match(failing, /setup key is invalid/);
  assert.doesNotMatch(failing, /100\.90/);
});

test('the card and the dialog follow the browser language, right to left in Arabic', async () => {
  const {M, form, dlg} = setup({locale: 'ar'});
  const card = M.netbirdInfo(NETBIRD);
  assert.match(card, /lang="ar" dir="rtl"/);
  assert.match(card, /الأقران المتصلون: 2 من 4/);
  const done = M.netbirdDialog(true);
  assert.match(form.innerHTML, /تشغيل NetBird/);
  assert.match(form.innerHTML, /dir="rtl"/);
  // Names, keys and addresses stay left to right inside the Arabic form.
  assert.equal((form.innerHTML.match(/<input[^>]*dir="ltr"/g) || []).length, 3);
  dlg.onclose();
  assert.equal(await done, null);
  const pt = setup({locale: 'pt-BR'});
  pt.M.netbirdDialog(false);
  assert.match(pt.form.innerHTML, /Configurações do NetBird/);
  assert.match(pt.form.innerHTML, /lang="pt-BR" dir="ltr"/);
});

test('the dialog explains which ports peers reach and requires a key only until one is saved', async () => {
  const {M, form, dlg} = setup();
  let done = M.netbirdDialog(true);
  assert.match(form.innerHTML, /Every other port stays closed/);
  assert.match(form.innerHTML, /access policies decide/);
  assert.match(form.innerHTML, /name="setupKey"[^>]*required/);
  assert.match(form.innerHTML, /Local proxy on port 1056/);
  form.elements.hostname.value = ' phone '; form.elements.setupKey.value = ' KEY '; form.elements.proxy.checked = true;
  dlg.returnValue = 'ok'; dlg.onclose();
  assert.deepEqual({...await done}, {hostname: 'phone', setupKey: 'KEY', managementUrl: '', proxy: true});

  const saved = setup({netbird: {...NETBIRD, hasSetupKey: true}});
  done = saved.M.netbirdDialog(false);
  assert.doesNotMatch(saved.form.innerHTML, /name="setupKey"[^>]*required/);
  assert.match(saved.form.innerHTML, /Saved; leave empty to keep it/);
  saved.dlg.onclose();
  assert.equal(await done, null);
});

test('saving posts the dialog to /api/netbird with a translated progress label', async () => {
  const {M, form, dlg, posted} = setup({locale: 'pt-BR'});
  const saving = M.nbSettings();
  form.elements.hostname.value = 'phone';
  dlg.returnValue = 'ok'; dlg.onclose();
  await saving;
  assert.equal(posted[0].route, 'netbird');
  assert.equal(posted[0].opts.method, 'POST');
  assert.equal(posted[0].opts.body.hostname, 'phone');
  assert.equal(posted[1].label, 'Aplicando as configurações do NetBird');
});

test('every locale has the same NetBird keys, translated, with Western digits in Arabic', () => {
  const {M} = setup();
  const en = M.netbirdCopy.en;
  for (const locale of ['pt-BR', 'ar']) {
    const copy = M.netbirdCopy[locale];
    assert.deepEqual(Object.keys(copy).sort(), Object.keys(en).sort(), `${locale} keys`);
    for (const [key, value] of Object.entries(copy)) {
      assert.ok(value.trim(), `${locale}.${key} is empty`);
      assert.notEqual(value, en[key], `${locale}.${key} is still English`);
      assert.equal((value.match(/%\d/g) || []).join(), (en[key].match(/%\d/g) || []).join(), `${locale}.${key} placeholders`);
      if (locale === 'ar') assert.doesNotMatch(value, /[٠-٩]/, `ar.${key} uses Arabic-Indic digits`);
    }
  }
});
