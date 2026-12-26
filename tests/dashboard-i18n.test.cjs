'use strict';
// Guards for the dashboard copy catalogue (DASH_ROWS in dashboard.html): row shape, placeholder and
// markup parity across locales, language selection, RTL, and coverage of the static page copy.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];
const section = script.slice(script.indexOf('// ---- Dashboard copy'), script.indexOf('// ---- End dashboard copy'));

function load(language, saved) {
  const documentElement = {lang: 'en', dir: 'ltr'};
  const body = {nodeType: 1, matches: () => false, closest: () => null, getAttribute: () => null, childNodes: [], firstElementChild: null};
  const observed = [];
  class MutationObserver { constructor() {} observe(...a) { observed.push(a); } takeRecords() { return []; } }
  const ctx = vm.createContext({navigator: {language}, localStorage: {getItem: () => saved ?? null}, MutationObserver,
    document: {documentElement, body, title: 'Homedroid'}, Intl});
  const api = vm.runInContext(`${section}\n({DASH, DASH_ROWS, DASH_LOCALES, dashLocale, t, i18nTree})`, ctx);
  return {...api, documentElement, observed};
}
const base = load('en');
const ph = s => (String(s).match(/%\d/g) || []).sort().join(',');
const tags = s => (String(s).match(/<\/?[a-z0-9]+>/g) || []).sort().join(',');
const cells = cell => typeof cell === 'string' ? [cell] : Object.values(cell);

test('every catalogue row has one cell per locale, with the same placeholders and markup', () => {
  assert.deepEqual([...base.DASH_LOCALES], ['pt-BR', 'ar', 'ru', 'de', 'zh-CN']);
  assert.ok(base.DASH_ROWS.length > 800, 'the catalogue is populated');
  const seen = new Set();
  for (const row of base.DASH_ROWS) {
    assert.equal(row.length, 1 + base.DASH_LOCALES.length, row[0]);
    assert.ok(!seen.has(row[0]), `duplicate key ${row[0]}`); seen.add(row[0]);
    for (const cell of row.slice(1)) {
      assert.ok(cell && typeof cell !== 'number', `missing translation for ${row[0]}`);
      if (typeof cell === 'object') assert.ok(cell.other, `plural without other: ${row[0]}`);
      for (const v of cells(cell)) {
        assert.ok(String(v).trim(), `empty translation for ${row[0]}`);
        assert.equal(tags(v), tags(row[0]), `markup differs in ${row[0]}`);
        if (typeof cell === 'string') assert.equal(ph(v), ph(row[0]), `placeholders differ in ${row[0]}`);
      }
    }
  }
});

test('the dashboard language follows the saved choice or the browser, and unknown languages stay English', () => {
  const pick = (l, saved) => base.dashLocale(l, saved === undefined ? null : saved);
  assert.equal(pick('pt-BR'), 'pt-BR'); assert.equal(pick('pt-PT'), 'pt-BR');
  assert.equal(pick('ar-EG'), 'ar'); assert.equal(pick('ru-RU'), 'ru');
  assert.equal(pick('de-DE'), 'de'); assert.equal(pick('de-AT'), 'de'); assert.equal(pick('de_CH'), 'de');
  assert.equal(pick('en-US'), 'en'); assert.equal(pick('fr'), 'en');
  // No Spanish or Traditional Chinese catalogue yet: they fall back to English instead of a partial page.
  assert.equal(pick('es-MX'), 'en'); assert.equal(pick('zh-TW'), 'en');
  assert.equal(pick('zh-HK'), 'en'); assert.equal(pick('zh-MO'), 'en'); assert.equal(pick('zh-Hant'), 'en');
  assert.equal(pick('zh-CN'), 'zh-CN'); assert.equal(pick('zh-Hans'), 'zh-CN');
  assert.equal(pick('zh-Hans-CN'), 'zh-CN'); assert.equal(pick('zh'), 'zh-CN'); assert.equal(pick('zh-SG'), 'zh-CN');
  assert.equal(pick('en-US', 'ru'), 'ru'); assert.equal(pick('en-US', 'de'), 'de'); assert.equal(pick('en-US', 'zh-CN'), 'zh-CN');
});

test('t() translates, fills placeholders, falls back to English and picks plural forms', () => {
  assert.equal(load('en').t('Save'), 'Save');
  assert.equal(load('en').t('Delete %1?', 'x'), 'Delete x?');
  assert.equal(load('pt-BR').t('Save'), 'Salvar');
  assert.equal(load('pt-BR').t('Delete %1?', 'a.txt'), 'Excluir a.txt?');
  assert.equal(load('ru').t('Delete %1?', 'a.txt'), 'Удалить a.txt?');
  assert.equal(load('ar').t('Settings'), 'الإعدادات');
  assert.equal(load('de-DE').t('Save'), 'Speichern');
  assert.equal(load('de-DE').t('Delete %1?', 'a.txt'), 'a.txt löschen?');
  assert.equal(load('zh-CN').t('Settings'), '设置');
  assert.equal(load('zh-CN').t('Delete %1?', 'a.txt'), '删除 a.txt？');
  assert.equal(load('ru').t('A phrase nobody translated %1', 3), 'A phrase nobody translated 3');
  const ru = load('ru');
  // Arguments that are themselves phrases (units, states) are translated too.
  assert.equal(ru.DASH.lookup('backoff · 4 restarts', a => ru.DASH.lookup(a, null) ?? a), 'пауза · перезапусков: 4');
  assert.equal(ru.DASH.lookup('Services · 11 of 12 running · <span>some keep crashing</span>', null),
    'Службы · работает 11 из 12 · <span>некоторые постоянно падают</span>');
});

test('secondary dashboard catalogues resolve German and Simplified Chinese browser locales', () => {
  const connection = script.slice(script.indexOf('function moduleConnectionLocale()'), script.indexOf('// The first apk update')) + '\nmoduleConnectionLocale()';
  const progress = script.slice(script.indexOf('function jobProgressLocale()'), script.indexOf('/** "12.4 MB"')) + '\njobProgressLocale()';
  assert.equal(vm.runInNewContext(connection, {navigator: {language: 'de-DE'}}), 'de');
  assert.equal(vm.runInNewContext(connection, {navigator: {language: 'de_AT'}}), 'de');
  assert.equal(vm.runInNewContext(progress, {navigator: {language: 'de-DE'}}), 'de');
  assert.equal(vm.runInNewContext(connection, {navigator: {language: 'zh-CN'}}), 'zh-CN');
  assert.equal(vm.runInNewContext(connection, {navigator: {language: 'zh-Hans'}}), 'zh-CN');
  assert.equal(vm.runInNewContext(connection, {navigator: {language: 'zh-TW'}}), 'en');
  assert.equal(vm.runInNewContext(progress, {navigator: {language: 'zh-CN'}}), 'zh-CN');
  assert.equal(vm.runInNewContext(progress, {navigator: {language: 'zh-TW'}}), 'zh-TW');
  assert.match(script, /directShareLabel = .*de: 'Direktfreigabe'/);
  assert.match(script, /directShareLabel = .*'zh-CN': '直接分享'/);
  for (const name of ['directLinkCopy', 'jobProgressCopy', 'APP_LOGIN_COPY', 'moduleConnectionCopy', 'setupNoticeCopy', 'ALPINE_MIGRATION_COPY', 'minecraftServerCopy', 'tailscaleServeCopy', 'moduleSearchCopy', 'batteryGuardCopy', 'rootCopy', 'irCopy', 'diagnosticsCopy', 'logStorageCopy', 'viewerCopy', 'passwordToggleCopy']) {
    const start = script.indexOf('const ' + name + ' = {');
    assert.notEqual(start, -1, name + ' is missing');
    const end = script.indexOf('\n};', start);
    assert.match(script.slice(start, end), /^\s*de\s*:/m, name + ' has no German catalogue');
    assert.match(script.slice(start, end), /^\s*'zh-CN'\s*:/m, name + ' has no Simplified Chinese catalogue');
  }
  const modulesStart = script.indexOf('const localizedModules = {');
  const modulesEnd = script.indexOf('\n};', modulesStart);
  assert.equal((script.slice(modulesStart, modulesEnd).match(/^\s{4}de\s*:/gm) || []).length, 15, 'all localized module cards have German copy');
  assert.equal((script.slice(modulesStart, modulesEnd).match(/^\s{4}'zh-CN'\s*:/gm) || []).length, 15, 'all localized module cards have Simplified Chinese copy');
  for (const token of ["ROOT_UI['keep-alive'] = {", 'ROOT_UI.ports = {', "ROOT_UI['repeater-routing'] = {", "ROOT_UI['disks'] = {", 'ROOT_UI.cpu = {', 'ROOT_UI.reboot = {', "ROOT_UI['chroot'] = {"]) {
    const start = script.indexOf(token), copy = script.indexOf('copy: {', start), body = script.indexOf('\n  body', copy);
    assert.match(script.slice(copy, body), /^\s{4}de\s*:/m, token + ' has no German copy');
    assert.match(script.slice(copy, body), /^\s{4}'zh-CN'\s*:/m, token + ' has no Simplified Chinese copy');
  }
});
test('Arabic switches to right to left; other locales stay left to right', () => {
  const ar = load('ar'), ru = load('ru'), de = load('de'), en = load('en');
  assert.equal(ar.documentElement.dir, 'rtl'); assert.equal(ar.documentElement.lang, 'ar');
  assert.equal(ru.documentElement.dir, 'ltr'); assert.equal(ru.documentElement.lang, 'ru');
  assert.equal(de.documentElement.dir, 'ltr'); assert.equal(de.documentElement.lang, 'de');
  assert.equal(en.documentElement.lang, 'en'); assert.equal(en.observed.length, 0);
  assert.equal(ar.observed.length, 1, 'the translator watches the page');
});

test('page titles, navigation and section blurbs in the static markup all have rows', () => {
  const body = html.slice(html.indexOf('<body'), html.search(/<script>\r?\n/));
  const texts = new Set();
  for (const m of body.matchAll(/<(?:h1|h2|a|button|b)\b[^>]*>([^<>]{3,80})</g)) texts.add(m[1].replace(/&amp;/g, '&').trim());
  for (const m of body.matchAll(/class="sub"[^>]*>([^<>]{10,300})</g)) texts.add(m[1].replace(/&amp;/g, '&').replace(/\s+/g, ' ').trim());
  const missing = [...texts].filter(s => /[A-Za-z]{3}/.test(s) && !base.DASH.has(s));
  // Technical names and placeholders that stay as they are.
  const keep = new Set(['Homedroid', 'MCP', 'Tailscale', 'IPCam', 'Direct Share', 'Wake on LAN', 'Alpine', 'Shell', 'Ping', 'Whois', 'CPU', 'GPU', 'Hex']);
  const real = missing.filter(s => !keep.has(s) && !/^[\w.:/@-]+$/.test(s));
  assert.ok(real.length < 40, `static copy without a row (${real.length}): ${real.slice(0, 25).join(' | ')}`);
});

// A tiny DOM: just what i18nTree needs for plain text and attribute translation.
function fake(tag, attrs = {}, kids = []) {
  const el = {nodeType: 1, tagName: tag.toUpperCase(), attrs: {...attrs}, childNodes: kids, parentNode: null,
    getAttribute: n => (n in el.attrs ? el.attrs[n] : null), setAttribute: (n, v) => { el.attrs[n] = v; },
    get firstElementChild() { return el.childNodes.find(c => c.nodeType === 1) || null; }};
  const skip = x => x.attrs.translate === 'no' || 'data-no-i18n' in x.attrs || ['SCRIPT', 'STYLE', 'PRE', 'CODE', 'TEXTAREA', 'SVG'].includes(x.tagName);
  el.matches = () => skip(el);
  el.closest = () => { for (let x = el; x; x = x.parentNode) if (skip(x)) return x; return null; };
  kids.forEach(k => { k.parentNode = el; });
  return el;
}
const text = data => ({nodeType: 3, data, parentNode: null});

test('user data inside translate="no" stays as typed, while the same word in the chrome is translated', () => {
  const pt = load('pt-BR');
  assert.equal(pt.t('Documents'), 'Documentos');
  const row = text('Documents'), label = text('Documents');
  const files = fake('div', {}, [fake('a', {translate: 'no', title: 'Documents'}, [row]), fake('span', {}, [text('Home')])]);
  const nav = fake('a', {'aria-label': 'Documents'}, [label]);
  pt.i18nTree(files); pt.i18nTree(nav);
  assert.equal(row.data, 'Documents', 'a folder called Documents is not translated');
  assert.equal(files.childNodes[0].attrs.title, 'Documents');
  assert.equal(label.data, 'Documentos', 'the navigation label is');
  assert.equal(nav.attrs['aria-label'], 'Documentos');
  // A node added deep inside a data container is skipped through its ancestors, not only its own element.
  const inner = text('Documents'), deep = fake('i', {}, [inner]);
  fake('div', {translate: 'no'}, [deep]);
  pt.i18nTree(deep); assert.equal(inner.data, 'Documents');
});

test('the render templates for user data carry translate="no"', () => {
  const has = needle => assert.ok(script.includes(needle), needle);
  has('data-path="${esc(p)}" translate="no">${esc(e.name)}</a>'); // files list, folders
  has('download title="Download ${esc(e.name)}" translate="no">${esc(e.name)}</a>'); // files list, files
  assert.ok(html.includes('id="fCrumbs" translate="no"')); // breadcrumbs
  has('<option translate="no" value="${esc(m.id)}">${esc(nodeLabel'); // phone selector
  has('translate="no">${esc(localized?.name || x.name)}</div>'); // module card name
  has('translate="no">${esc(d.name)}</div>'); // deployment card
  has('translate="no">${esc(x.name)}</a>'); // deployment list
  has('title="${esc(d.host)}" translate="no">${esc(d.host)}</div>'); // domain list
  assert.ok((script.match(/translate="no"/g) || []).length >= 60);
});

test('database grids, query results, table names and login notices are never translated', () => {
  const html = require('node:fs').readFileSync(require('node:path').join(__dirname, '..', 'app', 'src', 'main', 'assets', 'dashboard.html'), 'utf8');
  assert.match(html, /id="dbxGrid" translate="no"/);
  assert.match(html, /id="dbxResult" style="margin-top:16px" translate="no"/);
  assert.match(html, /<option value="\$\{esc\(t\.name\)\}" translate="no"/);
  assert.match(html, /translate="no">\$\{esc\(notice\)\}<\/p>/);
});
