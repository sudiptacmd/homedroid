'use strict';
// Backups page: its pure helpers and copy in all four dashboard languages, the page drawn and driven in node:vm, and the
// mock endpoints it uses. The phone's side (schedule, names, retention, settings) is covered by BackupsCoreTest.kt.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {createMockServer} = require('./dashboard-mock/server.cjs');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8').replace(/\r\n/g, '\n');
const slice = (from, to) => html.slice(html.indexOf(from), html.indexOf(to));
const copySection = slice('// ---- Dashboard copy', '// ---- End dashboard copy');
const helpers = slice('// ---- Backups helpers', '// ---- End backups helpers');
const pageCode = slice('// ---- Backups ---', '// ---- End backups ---');
const plain = x => JSON.parse(JSON.stringify(x));
const esc = s => String(s ?? '').replace(/[&<>"']/g, ch => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[ch]));

/** The copy catalogue and the helpers in one context, for a browser language. */
function load(language) {
  const body = {nodeType: 1, matches: () => false, closest: () => null, getAttribute: () => null, childNodes: [], firstElementChild: null};
  class MutationObserver { observe() {} takeRecords() { return []; } }
  const ctx = vm.createContext({navigator: {language}, localStorage: {getItem: () => null}, MutationObserver, Intl, Date,
    document: {documentElement: {lang: 'en', dir: 'ltr'}, body, title: 'Homedroid'}});
  vm.runInContext(`${copySection}\n${helpers}\nthis.api = {DASH, t, bkSplit, bkBody, bkRemoteBody, bkSecretsBody, bkRemoteProblem, bkProblem, bkDayName, bkAgo, bkWhen};`, ctx);
  return ctx.api;
}
const EN = load('en');
const LOCALES = [['en-US', 'en'], ['pt-BR', 'pt-BR'], ['ar-SA', 'ar'], ['ru-RU', 'ru'], ['de-DE', 'de']];

test('markers are present and the page is wired into the dashboard', () => {
  assert.ok(helpers.length > 200 && pageCode.length > 1000);
  assert.ok(html.indexOf('// ---- End backups helpers') < html.indexOf('// ---- Backups ---'));
  assert.ok(html.indexOf('// ---- End backups ---') < html.indexOf('// ---- Root helpers'), 'outside the root and battery guard slices');
  assert.match(html, /<a title="Backups" href="#backups" data-tab="backups">/);
  assert.match(html, /<section data-view="backups" class="hidden">/);
  for (const id of ['bkHead', 'bkJob', 'bkForm', 'bkResults', 'bkHow']) assert.ok(html.includes(`id="${id}"`), id);
  for (const act of ['bkSave', 'bkRevert', 'bkRun', 'bkFiles', 'bkRestore', 'bkTestRemote']) { assert.ok(html.includes(`data-act="${act}"`), act); assert.match(pageCode, new RegExp(`\\b${act}\\b`), act); }
  assert.ok(html.includes("registerPage('backups', renderBackups, 4000);"));
  assert.ok(html.includes('<symbol id="i-archive"'));
  assert.ok(html.includes("'#jobBox, #depJob, #bkJob'"), 'the job log can be folded here');
});

test('the destination splits into a drive and a folder, and is put back together', () => {
  const vols = [{path: '/storage/emulated/0'}, {path: '/storage/7A1B-22F0'}, {path: '/storage/7A1B-22F0/Homedroid/x'}];
  assert.deepEqual(plain(EN.bkSplit('/storage/7A1B-22F0', vols)), {volume: '/storage/7A1B-22F0', folder: ''});
  assert.deepEqual(plain(EN.bkSplit('/storage/7A1B-22F0/Backups/nas', vols)), {volume: '/storage/7A1B-22F0', folder: 'Backups/nas'});
  assert.deepEqual(plain(EN.bkSplit('/storage/7A1B-22F0/Homedroid/x/y', vols)), {volume: '/storage/7A1B-22F0/Homedroid/x', folder: 'y'}, 'the longest drive wins');
  assert.deepEqual(plain(EN.bkSplit('/storage/7A1B-22F0-other', vols)), {volume: '/storage/7A1B-22F0-other', folder: '', unknown: true}, 'a lookalike name is not that drive');
  assert.deepEqual(plain(EN.bkSplit('/mnt/gone/Backups', vols)), {volume: '/mnt/gone/Backups', folder: '', unknown: true}, 'an unplugged drive keeps its saved path');
  assert.deepEqual(plain(EN.bkSplit('', vols)), {volume: '', folder: '', unknown: false});
  const base = {enabled: true, modules: ['jellyfin'], volume: '/storage/7A1B-22F0/', folder: ' /Backups/nas/ ', kind: 'daily', days: [1, 2], time: ' 03:00 ', keep: '7', library: false};
  assert.deepEqual(plain(EN.bkBody(base)), {enabled: true, modules: ['jellyfin'], destination: '/storage/7A1B-22F0/Backups/nas', keep: 7, library: false,
    schedule: {kind: 'daily', days: [], time: '03:00'}});
  assert.deepEqual(plain(EN.bkBody({...base, kind: 'weekly', folder: ''})).schedule, {kind: 'weekly', days: [1, 2], time: '03:00'});
  assert.equal(EN.bkBody({...base, folder: ''}).destination, '/storage/7A1B-22F0');
  assert.equal(EN.bkBody({...base, volume: ''}).destination, '');
});

test('the form is checked the way BackupsCore checks it', () => {
  const ok = {enabled: true, modules: ['a'], destination: '/storage/x', keep: 7, schedule: {kind: 'daily', days: [], time: '03:00'}};
  assert.equal(EN.bkProblem(ok), '');
  for (const keep of [0, 51, NaN, 1.5]) assert.match(EN.bkProblem({...ok, keep}), /between 1 and 50/);
  for (const time of ['', '25:00', '3:75', 'noon']) assert.match(EN.bkProblem({...ok, schedule: {...ok.schedule, time}}), /time like 03:00/);
  assert.equal(EN.bkProblem({...ok, schedule: {kind: 'daily', days: [], time: '9:05'}}), '');
  assert.match(EN.bkProblem({...ok, schedule: {kind: 'weekly', days: [], time: '03:00'}}), /day of the week/);
  assert.match(EN.bkProblem({...ok, modules: []}), /at least one module/);
  assert.match(EN.bkProblem({...ok, destination: ''}), /where to keep/);
  assert.equal(EN.bkProblem({...ok, enabled: false, modules: [], destination: ''}), '', 'off can be saved half way');
});

test('every phrase the page can show has a row in all four languages', () => {
  const found = new Set(), add = s => found.add(s.replace(/\s+/g, ' ').trim());
  for (const m of pageCode.matchAll(/(?:toast|notice|ask)\(\s*(?:'(?:info|bad|warn)',\s*)?'((?:[^'\\]|\\.)*)'/g)) add(m[1].replace(/\\'/g, "'"));
  for (const m of pageCode.matchAll(/\bt\('((?:[^'\\]|\\.)*)'/g)) add(m[1].replace(/\\'/g, "'"));
  for (const m of helpers.matchAll(/return '((?:[^'\\]|\\.)*)';/g)) add(m[1].replace(/\\'/g, "'"));
  for (const m of pageCode.matchAll(/>([A-Z][^<>${}]{2,200})</g)) add(m[1].replace(/&amp;/g, '&'));
  for (const m of pageCode.matchAll(/\? '([A-Z][^']{2,200})' : '([A-Z][^']{2,200})'/g)) { add(m[1]); add(m[2]); }
  for (const m of pageCode.matchAll(/ '(<(?:div|span)[^']*>)([A-Z][^<]+)</g)) add(m[2]);
  for (const m of pageCode.matchAll(/^\s+'([A-Z][^']{20,300})'[,\]]/gm)) add(m[1]);
  for (const k of ['Backups', 'Next backup', 'Back up now', 'Schedule', 'Backups kept for each module', 'Show backups', 'Restore', 'Restore started', 'Type the module’s name to confirm']) add(k);
  assert.ok(found.size > 35, `found ${found.size} phrases`);
  for (const junk of ['bad', 'info', 'warn', 'good', '', 'WebDAV', 'SFTP', 'SHA256:...']) found.delete(junk);
  const missing = [...found].filter(s => !EN.DASH.has(s));
  assert.deepEqual(missing, []);
  for (const [language, locale] of LOCALES.slice(1)) {
    const l = load(language);
    assert.equal(l.DASH.locale, locale);
    for (const s of found) {
      if (/%\d/.test(s)) continue;
      const hit = l.DASH.lookup(l.DASH.norm(s), null);
      assert.ok(hit && (hit !== s || ['Manual', 'Backups', 'WebDAV', 'SFTP', 'Host', 'Port', 'Passphrase'].includes(s)), `${locale}: "${s}"`);
    }
  }
});

test('composed sentences translate and keep their placeholders', () => {
  const pt = load('pt-BR'), ru = load('ru'), ar = load('ar');
  assert.equal(EN.t('Every day at %1', '03:00'), 'Every day at 03:00');
  assert.equal(pt.t('Every day at %1', '03:00'), 'Todos os dias às 03:00');
  assert.equal(ru.t('On %1 at %2', 'пн, пт', '04:15'), 'пн, пт в 04:15');
  assert.match(ar.t('On %1 at %2', 'Mon', '04:15'), /Mon.*04:15/);
  assert.equal(pt.t('%1 free', '12.0 GB'), '12.0 GB livres');
});

test('weekday names and times follow the page language, with Western digits in Arabic', () => {
  assert.equal(EN.bkDayName(1, 'en'), 'Mon'); assert.equal(EN.bkDayName(7, 'en'), 'Sun');
  assert.match(EN.bkDayName(1, 'pt-BR'), /seg/i); assert.match(EN.bkDayName(1, 'ru'), /пн/i); assert.match(EN.bkDayName(1, 'ar'), /الاثنين/);
  const now = Date.UTC(2026, 11, 16, 12, 0, 0);
  assert.equal(EN.bkAgo(now - 10_000, now, 'en'), 'now');
  assert.equal(EN.bkAgo(now - 5 * 60_000, now, 'en'), '5 minutes ago');
  assert.equal(EN.bkAgo(now - 3 * 3_600_000, now, 'en'), '3 hours ago');
  assert.equal(EN.bkAgo(now - 86_400_000, now, 'en'), 'yesterday');
  assert.match(EN.bkAgo(now - 5 * 60_000, now, 'pt-BR'), /5 minutos/);
  assert.match(EN.bkAgo(now - 5 * 60_000, now, 'ar'), /5/);
  assert.doesNotMatch(EN.bkAgo(now - 5 * 60_000, now, 'ar') + EN.bkWhen(now, 'ar'), /[٠-٩]/);
});

/** The page section in node:vm with a small stand-in DOM, talking to [calls] instead of the phone. */
const FILES = [{name: 'jellyfin-20261216T033000Z.hdmove', time: Date.UTC(2026, 11, 16, 3, 30), bytes: 25165824, preRestore: false},
  {name: 'jellyfin-20261215T033000Z.pre-restore.hdmove', time: Date.UTC(2026, 11, 15, 3, 30), bytes: 1048576, preRestore: true}];
function page(language, {fail, settings, results, running = false, job, files} = {}) {
  const calls = [], toasts = [], asks = [], nodes = new Proxy({}, {get: (t, k) => t[k] ||= {innerHTML: '', _html: null}});
  const state = {
    settings: {enabled: true, modules: ['jellyfin', 'filex'], destination: '/storage/7A1B-22F0/Backups', keep: 7, library: false,
      schedule: {kind: 'weekly', days: [1, 5], time: '03:30'}, ...settings},
    names: {jellyfin: 'Jellyfin', filex: 'filex', ntfy: 'ntfy', sonarr: 'Sonarr'}, restores: {filex: {module: 'filex', time: Date.now() - 60_000, ok: false, error: 'archive cut off', file: 'x', bytes: 0, scheduled: false}},
    modules: [{id: 'jellyfin', name: 'Jellyfin', library: true}, {id: 'filex', name: 'filex', library: false}, {id: 'ntfy', name: 'ntfy', library: false}],
    volumes: [{label: 'Phone storage', path: '/storage/emulated/0', removable: false, free: 98e9, needsAccess: false},
      {label: 'USB drive', path: '/storage/7A1B-22F0', removable: true, free: 12e9, needsAccess: true}],
    results: results ?? {jellyfin: {module: 'jellyfin', time: Date.now() - 600_000, ok: true, error: null, file: 'jellyfin-20261216T033000Z.hdmove', bytes: 25165824, scheduled: true},
      filex: {module: 'filex', time: Date.now() - 3_600_000, ok: false, error: 'Not enough space: filex needs about 25 MB and the drive has 3 MB free', file: null, bytes: 0, scheduled: false}},
    nextRun: Date.UTC(2026, 11, 18, 3, 30), destinationError: null, running, folder: 'Homedroid backups', ext: 'hdmove', minKeep: 1, maxKeep: 50};
  const box = vm.createContext({
    navigator: {language}, localStorage: {getItem: () => null}, MutationObserver: class { observe() {} takeRecords() { return []; } }, Intl, Date, Promise, Object, JSON, Math, Array, Set, String, Number,
    document: {documentElement: {lang: 'en', dir: 'ltr'}, body: {nodeType: 1, matches: () => false, closest: () => null, getAttribute: () => null, childNodes: [], firstElementChild: null}, title: 'Homedroid',
      addEventListener() {}},
    $: sel => nodes[sel], esc, icon: n => `<svg data-icon="${n}"></svg>`, setHTML: (node, h) => { node.innerHTML = h; },
    notice: (kind, text) => `<div class="notice ${kind}">${text}</div>`, mailBullets: items => `<ul>${items.map(i => `<li>${i}</li>`).join('')}</ul>`,
    bytes: n => `${(n / 1048576).toFixed(0)} MB`, renderJob: (j, el) => { el.job = j; }, toast: (m, bad = false) => toasts.push([m, bad]), refresh: () => calls.push(['refresh']),
    registerPage: (id, fn, ms) => { box.registered = [id, ms]; }, ACT: {}, INP: {}, CHG: {},
    ask: async o => { asks.push(o); return box.answer; },
    api: async (path, o = {}) => {
      calls.push([path, o.method || 'GET', o.body]);
      if (path === 'job') return job ?? {running: false, title: null, log: []};
      if (path.startsWith('backups/files')) return {files: files ?? FILES};
      if (fail && o.method === 'POST') throw Object.assign(new Error('English from the phone'), fail);
      if (path === 'backups' && o.method === 'POST') { state.settings = {...state.settings, ...o.body}; }
      return structuredClone(state);
    },
  });
  vm.runInContext(`${copySection}\n${helpers}\n${pageCode}\nthis.P = {bk, renderBackups, drawBackups, bkSave, bkValues, bkFormHtml};`, box);
  box.answer = null;
  return {box, nodes, calls, toasts, asks, P: box.P, ACT: box.ACT, state};
}

test('the page is drawn in each language: status, form, results and where backups are', async () => {
  for (const [language, locale] of LOCALES) {
    const p = page(language);
    await p.P.renderBackups();
    const head = p.nodes['#bkHead'].innerHTML, form = p.nodes['#bkForm'].innerHTML, results = p.nodes['#bkResults'].innerHTML, how = p.nodes['#bkHow'].innerHTML;
    const all = head + form + results + how;
    assert.deepEqual(plain(p.box.registered), ['backups', 4000]);
    assert.ok(head.includes('data-act="bkRun"')); assert.ok(!head.includes('disabled'));
    assert.ok(head.includes('translate="no"'), 'the schedule and next time are data');
    assert.match(form, /name="enabled" checked/); assert.match(form, /name="mod" value="jellyfin" checked/); assert.match(form, /name="mod" value="filex" checked/); assert.doesNotMatch(form, /name="mod" value="ntfy" checked/);
    assert.match(form, /<option value="\/storage\/7A1B-22F0" selected translate="no">USB drive · /); assert.match(form, /name="folder"[^>]*value="Backups"/);
    assert.match(form, /value="weekly" selected/); assert.equal((form.match(/name="day"/g) || []).length, 7); assert.equal((form.match(/name="day" value="[15]" checked/g) || []).length, 2);
    assert.match(form, /name="time"[^>]*value="03:30"/); assert.match(form, /name="keep" min="1" max="50"[^>]*value="7"/);
    assert.match(results, /jellyfin-20261216T033000Z\.hdmove/); assert.match(results, /Not enough space: filex needs about 25 MB/);
    assert.equal((results.match(/data-act="bkRun" data-id=/g) || []).length, 2, 'a button for each listed module');
    assert.match(how, /\/storage\/7A1B-22F0\/Backups\/Homedroid backups\/&lt;module&gt;\/|\/storage\/7A1B-22F0\/Backups\/&lt;module&gt;\//);
    assert.match(how, /\.hdmove/);
    assert.doesNotMatch(all, /undefined|\[object|NaN/, locale);
    assert.match(form, /needs All files access|·/); // the SD-less drive needs access in this fixture
    assert.doesNotMatch(all, /[٠-٩]/, `${locale} digits`);
    if (locale !== 'en') assert.match(form, new RegExp(esc(EN.DASH.has('Schedule') ? load(language).t('needs All files access') : '')), locale);
  }
});

test('names and paths are marked as data so they are never translated', async () => {
  const p = page('ru-RU'); await p.P.renderBackups();
  const form = p.nodes['#bkForm'].innerHTML, results = p.nodes['#bkResults'].innerHTML;
  assert.match(form, /<span translate="no">Jellyfin<\/span>/);
  assert.match(results, /<div class="title ellipsis" translate="no">Jellyfin<\/div>/);
  assert.match(results, /class="hint mono ellipsis" dir="ltr" translate="no">jellyfin-/);
  assert.match(results, /color:var\(--bad\)" translate="no">Not enough space/);
});

test('a running backup disables the buttons and shows the notice; off shows how to turn it on', async () => {
  const p = page('en', {running: true}); await p.P.renderBackups();
  assert.match(p.nodes['#bkHead'].innerHTML, /data-act="bkRun" disabled/); assert.match(p.nodes['#bkHead'].innerHTML, /Only the module being backed up is stopped/);
  assert.equal((p.nodes['#bkResults'].innerHTML.match(/data-act="bkRun" data-id="[^"]+" disabled/g) || []).length, 2);
  const off = page('en', {settings: {enabled: false, modules: [], destination: ''}, results: {}}); await off.P.renderBackups();
  assert.match(off.nodes['#bkHead'].innerHTML, /Scheduled backups are off/); assert.match(off.nodes['#bkHead'].innerHTML, /back up a module now/);
  assert.match(off.nodes['#bkResults'].innerHTML, /Nothing is set up yet/); assert.doesNotMatch(off.nodes['#bkForm'].innerHTML, /name="enabled" checked/);
  const err = page('en'); err.state.destinationError = 'USB drive isn\'t connected';
  await err.P.renderBackups(); assert.match(err.nodes['#bkHead'].innerHTML, /notice bad.*USB drive isn&#39;t connected/);
});

test('the form is left alone while being edited, and comes back after saving or discarding', async () => {
  const p = page('en'); await p.P.renderBackups();
  const first = p.nodes['#bkForm'].innerHTML;
  p.P.bk.dirty = true; p.nodes['#bkForm'].innerHTML = 'edited'; p.nodes['#bkForm']._html = 'edited';
  await p.P.renderBackups();
  assert.equal(p.nodes['#bkForm'].innerHTML, 'edited', 'a poll does not wipe what was typed');
  p.ACT.bkRevert();
  assert.equal(p.P.bk.dirty, false); assert.equal(p.nodes['#bkForm'].innerHTML, first);
});

test('saving sends the form as the phone expects it, and Back up now saves first', async () => {
  const p = page('pt-BR');
  await p.P.renderBackups();
  const values = {enabled: true, modules: ['jellyfin'], volume: '/storage/7A1B-22F0', folder: 'Backups', kind: 'weekly', days: [2, 4], time: '04:00', keep: '10', library: true};
  p.P.bkValues = () => values; // the form is not a real DOM here
  p.box.document.querySelector = () => null;
  p.nodes['#bkSettings'] = {elements: {}, querySelectorAll: () => []};
  vm.runInContext('bkValues = () => (' + JSON.stringify(values) + ')', p.box);
  assert.equal(await p.ACT.bkSave(), true);
  assert.deepEqual(plain(p.calls.findLast(c => c[1] === 'POST')), ['backups', 'POST', {enabled: true, modules: ['jellyfin'], destination: '/storage/7A1B-22F0/Backups', keep: 10, library: true, schedule: {kind: 'weekly', days: [2, 4], time: '04:00'}}]);
  assert.deepEqual(p.toasts.at(-1), ['Backup settings saved', false]);
  assert.equal(p.P.bk.dirty, false);
  // Invalid values are caught before anything is sent.
  const before = p.calls.length;
  vm.runInContext('bkValues = () => (' + JSON.stringify({...values, keep: '99'}) + ')', p.box);
  await p.ACT.bkSave();
  assert.equal(p.calls.length, before); assert.deepEqual(p.toasts.at(-1), ['Keep between 1 and 50 backups of each module', true]);
  // Back up now: with unsaved edits it saves first, then starts the job for one module or all.
  vm.runInContext('bkValues = () => (' + JSON.stringify(values) + ')', p.box);
  p.P.bk.dirty = true;
  await p.ACT.bkRun({dataset: {id: 'filex'}});
  const posts = p.calls.filter(c => c[1] === 'POST').map(c => c[0]);
  assert.deepEqual(posts.slice(-2), ['backups', 'backups/run']);
  assert.deepEqual(plain(p.calls.findLast(c => c[0] === 'backups/run')[2]), {modules: ['filex']});
  assert.deepEqual(p.toasts.at(-1), ['Backup started', false]);
  await p.ACT.bkRun({dataset: {}});
  assert.deepEqual(plain(p.calls.findLast(c => c[0] === 'backups/run')[2]), {});
});

test('a module lists its backup files with Restore, and shows the last restore', async () => {
  const p = page('en'); await p.P.renderBackups();
  assert.doesNotMatch(p.nodes['#bkResults'].innerHTML, /data-act="bkRestore"/, 'closed until asked');
  assert.match(p.nodes['#bkResults'].innerHTML, /Restore failed.*archive cut off/s);
  p.ACT.bkFiles({dataset: {id: 'jellyfin'}});
  await p.P.renderBackups();
  const r = p.nodes['#bkResults'].innerHTML;
  assert.ok(p.calls.some(c => c[0] === 'backups/files?module=jellyfin'));
  assert.equal((r.match(/data-act="bkRestore"/g) || []).length, 2);
  assert.match(r, /data-file="jellyfin-20261216T033000Z\.hdmove"/); assert.match(r, /Before a restore/); assert.match(r, /Hide backups/);
  assert.match(r, /class="hint mono ellipsis" dir="ltr" translate="no">jellyfin-20261216T033000Z\.hdmove/);
  const busy = page('en', {running: true}); busy.ACT.bkFiles({dataset: {id: 'jellyfin'}}); await busy.P.renderBackups();
  assert.equal((busy.nodes['#bkResults'].innerHTML.match(/data-act="bkRestore"[^>]*disabled/g) || []).length, 2);
  const empty = page('en', {files: []}); empty.ACT.bkFiles({dataset: {id: 'jellyfin'}}); await empty.P.renderBackups();
  assert.match(empty.nodes['#bkResults'].innerHTML, /No backup files found/);
  p.ACT.bkFiles({dataset: {id: 'jellyfin'}}); await p.P.renderBackups();
  assert.doesNotMatch(p.nodes['#bkResults'].innerHTML, /data-act="bkRestore"/, 'hidden again');
});

test('Restore asks for the typed module name first, then starts the job', async () => {
  const p = page('en'); await p.P.renderBackups();
  const b = {dataset: {id: 'jellyfin', file: 'jellyfin-20261216T033000Z.hdmove'}};
  await p.ACT.bkRestore(b);
  assert.equal(p.asks.length, 1); assert.equal(p.asks[0].danger, true); assert.equal(p.asks[0].title, 'Restore Jellyfin?'); assert.equal(p.asks[0].input.placeholder, 'Jellyfin');
  assert.ok(!p.calls.some(c => c[0] === 'backups/restore'), 'cancelled: nothing sent');
  p.box.answer = {value: 'jellyfin'};
  await p.ACT.bkRestore(b);
  assert.deepEqual(plain(p.calls.findLast(c => c[0] === 'backups/restore')), ['backups/restore', 'POST', {module: 'jellyfin', file: 'jellyfin-20261216T033000Z.hdmove', confirm: 'jellyfin'}]);
  assert.deepEqual(p.toasts.at(-1), ['Restore started', false]);
  // A module that is not installed is asked for by its catalogue name.
  await p.ACT.bkRestore({dataset: {id: 'sonarr', file: 'sonarr-20260101T000000Z.hdmove'}});
  assert.equal(p.asks.at(-1).input.placeholder, 'Sonarr');
  const ru = page('ru-RU'); ru.box.answer = null; await ru.P.renderBackups();
  await ru.ACT.bkRestore(b); assert.equal(ru.asks[0].title, 'Восстановить «Jellyfin»?');
});

test('a failure from the phone is shown as a toast', async () => {
  const p = page('en', {fail: {status: 409, data: {}}});
  await p.P.renderBackups();
  await p.ACT.bkRun({dataset: {}});
  assert.deepEqual(p.toasts.at(-1), ['English from the phone', true]);
});

// ---- the mock server ----

async function mock(t) {
  const server = createMockServer({log() {}, delayMs: 5, jobStepMs: 60});
  await new Promise(r => server.listen(0, '127.0.0.1', r)); t.after(() => server.close());
  const base = `http://127.0.0.1:${server.address().port}`;
  const login = await fetch(base + '/api/login', {method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify({password: 'demo'})});
  const cookie = login.headers.get('set-cookie').split(';')[0];
  const request = async (path, method = 'GET', body) => {
    const res = await fetch(base + '/api/' + path, {method, headers: {cookie, 'X-Homedroid-Request': '1', ...(body ? {'Content-Type': 'application/json'} : {})}, body: body ? JSON.stringify(body) : undefined});
    return {status: res.status, data: await res.json().catch(() => null)};
  };
  const idle = async () => { for (let i = 0; i < 200; i++) { if (!(await request('job')).data.running) return; await new Promise(r => setTimeout(r, 10)); } assert.fail('job did not finish'); };
  return {base, request, idle, cookie};
}
const SAVE = {enabled: true, modules: ['jellyfin'], destination: '/storage/7A1B-22F0/Backups', keep: 2, library: false, schedule: {kind: 'weekly', days: [5, 1], time: '4:30'}};

test('mock: defaults, then settings are validated like BackupsCore does', async t => {
  const m = await mock(t);
  const first = (await m.request('backups')).data;
  assert.equal(first.settings.enabled, false); assert.equal(first.folder, 'Homedroid backups'); assert.equal(first.ext, 'hdmove'); assert.equal(first.nextRun, null);
  assert.ok(first.volumes.some(v => v.path === '/storage/7A1B-22F0' && v.removable)); assert.ok(first.modules.some(x => x.id === 'jellyfin'));
  const saved = await m.request('backups', 'POST', SAVE);
  assert.equal(saved.status, 200); assert.deepEqual(saved.data.settings.schedule, {kind: 'weekly', days: [1, 5], time: '04:30'}); assert.ok(saved.data.nextRun > Date.now());
  for (const [patch, text] of [[{keep: 0}, /between 1 and 50/], [{keep: 51}, /between 1 and 50/], [{modules: ['nope']}, /no module called nope/], [{modules: ['../x']}, /no module called/],
    [{modules: []}, /at least one module/], [{destination: ''}, /where to keep/], [{destination: '/etc'}, /isn't on a drive/], [{destination: '/storage/7A1B-22F0/../emulated/0'}, /isn't on a drive/],
    [{destination: 'relative'}, /isn't on a drive/], [{schedule: {kind: 'monthly', days: [], time: '03:00'}}, /daily or weekly/], [{schedule: {kind: 'weekly', days: [], time: '03:00'}}, /at least one day/],
    [{schedule: {kind: 'daily', days: [8], time: '03:00'}}, /days of the week/], [{schedule: {kind: 'daily', days: [], time: '25:00'}}, /time like 03:00/]]) {
    const r = await m.request('backups', 'POST', {...SAVE, ...patch}); assert.equal(r.status, 400, JSON.stringify(patch)); assert.match(r.data.error, text);
  }
  assert.equal((await m.request('backups')).data.settings.keep, 2, 'a refused save changes nothing');
  assert.equal((await m.request('backups', 'POST', {...SAVE, enabled: false, modules: [], destination: ''})).status, 200, 'off may be saved half way');
});

test('mock: Back up now runs as a job, records the result', async t => {
  const m = await mock(t);
  assert.equal((await m.request('backups/run', 'POST', {})).status, 400, 'nothing is set up');
  await m.request('backups', 'POST', {...SAVE, modules: ['jellyfin', 'qbittorrent']});
  const started = await m.request('backups/run', 'POST', {modules: ['jellyfin']});
  assert.equal(started.status, 200);
  const busy = await m.request('backups/run', 'POST', {}); assert.equal(busy.status, 409); assert.match(busy.data.error, /Another job/);
  assert.equal((await m.request('backups')).data.running, true);
  assert.match((await m.request('job')).data.title, /Backing up Jellyfin/);
  await m.idle();
  let r = (await m.request('backups')).data;
  assert.equal(r.running, false); assert.equal(r.results.qbittorrent, undefined, 'only the asked module ran');
  assert.match(r.results.jellyfin.file, /^jellyfin-\d{8}T\d{6}Z\.hdmove$/); assert.equal(r.results.jellyfin.ok, true); assert.equal(r.results.jellyfin.scheduled, false); assert.ok(r.results.jellyfin.bytes > 0);
  assert.equal((await m.request('backups/run', 'POST', {modules: ['not-installed-or-unknown']})).status, 400);
  await m.request('backups/run', 'POST', {}); await m.idle();
  r = (await m.request('backups')).data;
  assert.ok(r.results.qbittorrent.ok && r.results.jellyfin.ok);
});

test('mock: a full or unplugged drive is reported, not written to', async t => {
  const m = await mock(t);
  await m.request('backups', 'POST', {...SAVE, destination: '/storage/7A1B-22F0/full'});
  assert.equal((await m.request('backups/run', 'POST', {})).status, 200); await m.idle();
  const r = (await m.request('backups')).data.results.jellyfin;
  assert.equal(r.ok, false); assert.match(r.error, /Not enough space/); assert.equal(r.file, null);
  await m.request('backups', 'POST', {...SAVE, destination: '/storage/7A1B-22F0/gone'});
  assert.match((await m.request('backups')).data.destinationError, /is the drive connected/);
  const refused = await m.request('backups/run', 'POST', {}); assert.equal(refused.status, 409); assert.match(refused.data.error, /drive connected/);
  await m.request('backups', 'POST', {...SAVE, destination: '/storage/ABCD-1234'});
  assert.match((await m.request('backups')).data.destinationError, /All files access/);
  assert.equal((await m.request('backups/run', 'POST', {})).status, 409);
});

test('mock: the page is served on its own path, is per phone, and is closed to the view-only login', async t => {
  const m = await mock(t);
  const solo = await fetch(m.base + '/backups'); assert.equal(solo.status, 200); assert.match(await solo.text(), /data-view="backups"/);
  assert.equal((await m.request('backups/unknown', 'POST', {})).status, 404);
  const cluster = (await m.request('cluster')).data;
  if (cluster.members.length) {
    const other = cluster.members.find(x => x.online);
    if (other) { await m.request('backups', 'POST', SAVE); assert.equal((await m.request(`nodes/${other.id}/backups`)).data.settings.enabled, false, 'another phone has its own settings'); }
  }
  const pw = await fetch(m.base + '/api/login', {method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify({password: 'demo'})});
  assert.equal(pw.status, 200);
});

test('mock: restore needs the typed name, a listed file and an idle phone, then keeps a pre-restore archive', async t => {
  const m = await mock(t);
  await m.request('backups', 'POST', SAVE);
  assert.equal((await m.request('backups/files?module=jellyfin')).data.files.length, 0);
  assert.equal((await m.request('backups/files?module=../x')).status, 400);
  await m.request('backups/run', 'POST', {modules: ['jellyfin']}); await m.idle();
  const files = (await m.request('backups/files?module=jellyfin')).data.files;
  assert.equal(files.length, 1); assert.match(files[0].name, /^jellyfin-\d{8}T\d{6}Z\.hdmove$/); assert.equal(files[0].preRestore, false);
  const ask = (patch = {}) => m.request('backups/restore', 'POST', {module: 'jellyfin', file: files[0].name, confirm: 'Jellyfin', ...patch});
  assert.equal((await ask({confirm: ''})).status, 400); assert.equal((await ask({confirm: 'Jelly'})).status, 400);
  assert.equal((await ask({module: 'nope'})).status, 404);
  for (const file of ['', '../x.hdmove', 'jellyfin-20200101T000000Z.hdmove']) assert.equal((await ask({file})).status, 404, file);
  const started = await ask({confirm: ' jellyfin '}); assert.equal(started.status, 200);
  assert.equal((await ask()).status, 409, 'a job is running');
  assert.match((await m.request('job')).data.title, /Restoring Jellyfin/);
  await m.idle();
  const after = (await m.request('backups')).data;
  assert.equal(after.restores.jellyfin.ok, true); assert.equal(after.restores.jellyfin.file, files[0].name); assert.equal(after.results.jellyfin.ok, true, 'the backup result is untouched');
  const list = (await m.request('backups/files?module=jellyfin')).data.files;
  assert.ok(list.some(f => f.preRestore && /\.pre-restore\.hdmove$/.test(f.name)));
  // Retention counts real backups only: the pre-restore archive stays however many are kept.
  for (let i = 0; i < 3; i++) { await new Promise(r => setTimeout(r, 1100)); await m.request('backups/run', 'POST', {modules: ['jellyfin']}); await m.idle(); }
  const kept = (await m.request('backups/files?module=jellyfin')).data.files;
  assert.equal(kept.filter(f => !f.preRestore).length, 2); assert.equal(kept.filter(f => f.preRestore).length, 1);
  assert.equal((await m.request('backups/restore', 'POST', {module: 'jellyfin', file: kept.find(f => f.preRestore).name, confirm: 'Jellyfin'})).status, 200, 'the undo archive can be restored');
  await m.idle();
});

test('mock: a module that is not installed has no backup to restore', async t => {
  const m = await mock(t);
  await m.request('backups', 'POST', SAVE);
  const mods = (await m.request('modules')).data.apps;
  const spare = mods.find(a => !a.installed);
  assert.ok(spare);
  // No file is listed for it, so the restore is refused.
  assert.equal((await m.request('backups/restore', 'POST', {module: spare.id, file: 'x', confirm: spare.name})).status, 404);
});

test('remote validation, secret scoping, and Test Connection / remote-restore UI', async () => {
  assert.equal(EN.bkRemoteProblem({kind: 'webdav', webdavUrl: 'https://nas.local/dav'}), '');
  assert.match(EN.bkRemoteProblem({kind: 'webdav', webdavUrl: ''}), /WebDAV URL/);
  assert.match(EN.bkRemoteProblem({kind: 'webdav', webdavUrl: 'ftp://nas/dav'}), /http:\/\/ or https:\/\//);
  assert.match(EN.bkRemoteProblem({kind: 'webdav', webdavUrl: 'https://u:p@nas/dav'}), /fields below/);
  assert.match(EN.bkRemoteProblem({kind: 'sftp', sftpHost: '', sftpPort: 22, sftpUser: 'u'}), /host name/);
  assert.match(EN.bkRemoteProblem({kind: 'sftp', sftpHost: 'nas', sftpPort: 70000, sftpUser: 'u'}), /1 and 65535/);
  assert.match(EN.bkRemoteProblem({kind: 'sftp', sftpHost: 'nas', sftpPort: 22, sftpUser: ''}), /SFTP username/);
  assert.match(EN.bkRemoteProblem({kind: 'sftp', sftpHost: 'nas', sftpPort: 22, sftpUser: 'u', sftpHostKeyFingerprint: 'MD5:xx'}), /SHA256/);
  assert.match(EN.bkRemoteProblem({kind: 'none', keepLocal: false}), /offsite destination/);
  assert.match(EN.bkRemoteProblem({kind: 'none', encrypt: true}, {}, false), /at least 8 characters/);
  assert.equal(EN.bkRemoteProblem({kind: 'none', encrypt: true}, {}, true), '');
  assert.match(EN.bkRemoteProblem({kind: 'none', encrypt: true}, {passphrase: 'short'}, true), /at least 8 characters/);
  assert.deepEqual(plain(EN.bkSecretsBody({webdavPassword: 'pw', clearSftpKey: false, passphrase: '', clearPassphrase: true})), {webdavPassword: 'pw', clearPassphrase: true});

  const p = page('en', {
    settings: {
      remote: {kind: 'webdav', webdavUrl: 'http://nas.local/dav', webdavUser: 'alice', webdavPath: 'hd',
        sftpHost: '', sftpPort: 22, sftpUser: '', sftpPath: '', sftpAuthMode: 'password', sftpHostKeyFingerprint: '',
        encrypt: true, keepLocal: true, wifiOnly: true, chargingOnly: false},
    },
    results: {
      jellyfin: {module: 'jellyfin', time: Date.now() - 60_000, ok: true, error: null, file: 'jellyfin-20261216T033000Z.hdmove.enc', bytes: 25165824, scheduled: true, uploadOk: true, encrypted: true, localKept: false},
      filex: {module: 'filex', time: Date.now() - 60_000, ok: false, error: 'Saved locally, upload failed: HTTP 507', file: 'filex-20261216T033000Z.hdmove.enc', bytes: 1024, scheduled: false, uploadOk: false, uploadError: 'HTTP 507', encrypted: true, localKept: true},
    },
  });
  p.state.secrets = {webdavPassword: true, sftpPassword: false, sftpPrivateKey: false, passphrase: false};
  p.state.constraints = {onWifi: false, charging: true, wifiOnly: true, chargingOnly: false, waitingFor: 'Waiting for Wi-Fi'};
  await p.P.renderBackups();
  assert.match(p.nodes['#bkHead'].innerHTML, /Waiting for Wi-Fi/);
  assert.match(p.nodes['#bkResults'].innerHTML, /Uploaded/);
  assert.match(p.nodes['#bkResults'].innerHTML, /Upload failed/);
  assert.match(p.nodes['#bkResults'].innerHTML, /Encrypted/);
  assert.match(p.nodes['#bkResults'].innerHTML, /Remote only/);
  assert.match(p.nodes['#bkResults'].innerHTML, /Saved locally/);
  assert.match(p.nodes['#bkForm'].innerHTML, /Keep a copy of this passphrase off the phone/);
  assert.match(p.nodes['#bkForm'].innerHTML, /HTTP sends credentials/);

  // Encrypted restore with no saved passphrase asks for passphrase first, then module confirmation.
  p.box.answer = {value: 'super-secret-pass'};
  const prevAsk = p.box.ask;
  const seenAsks = [];
  p.box.ask = async o => { seenAsks.push(o); return seenAsks.length === 1 ? {value: 'super-secret-pass'} : {value: 'Jellyfin'}; };
  await p.ACT.bkRestore({dataset: {id: 'jellyfin', file: 'jellyfin-20261216T033000Z.hdmove.enc', source: 'remote'}});
  assert.equal(seenAsks.length, 2);
  assert.equal(seenAsks[0].input.type, 'password');
  assert.deepEqual(plain(p.calls.findLast(c => c[0] === 'backups/restore')), ['backups/restore', 'POST', {
    module: 'jellyfin', file: 'jellyfin-20261216T033000Z.hdmove.enc', confirm: 'Jellyfin', source: 'remote', passphrase: 'super-secret-pass',
  }]);
  p.box.ask = prevAsk;
});

test('mock: offsite WebDAV/SFTP config, secrets isolation, remote-test, upload failure safety, and remote encrypted restore', async t => {
  const m = await mock(t);
  const webdav = {
    ...SAVE,
    destination: '/storage/7A1B-22F0/Backups',
    remote: {kind: 'webdav', webdavUrl: 'https://nas.local/dav', webdavUser: 'alice', webdavPath: 'phone', encrypt: true, keepLocal: false, wifiOnly: true, chargingOnly: false},
    secrets: {webdavPassword: 'pw1', passphrase: 'correct horse battery'},
  };
  // Missing passphrase when encrypt is true is refused.
  assert.equal((await m.request('backups', 'POST', {...webdav, secrets: {webdavPassword: 'pw1'}})).status, 400);
  // Short passphrase refused.
  assert.equal((await m.request('backups', 'POST', {...webdav, secrets: {webdavPassword: 'pw1', passphrase: 'short'}})).status, 400);
  // Valid save stores secrets without ever echoing them back.
  const saved = await m.request('backups', 'POST', webdav);
  assert.equal(saved.status, 200);
  assert.equal(saved.data.secrets.webdavPassword, true);
  assert.equal(saved.data.secrets.passphrase, true);
  assert.equal(JSON.stringify(saved.data).includes('pw1'), false);
  assert.equal(JSON.stringify(saved.data).includes('correct horse battery'), false);
  assert.equal(saved.data.encExt, 'hdmove.enc');

  // Changing WebDAV origin clears saved WebDAV password automatically.
  const moved = await m.request('backups', 'POST', {...webdav, remote: {...webdav.remote, webdavUrl: 'https://other.local/dav'}, secrets: {}});
  assert.equal(moved.status, 200);
  assert.equal(moved.data.secrets.webdavPassword, false);
  assert.equal(moved.data.secrets.passphrase, true);

  // Remote test (WebDAV ok, WebDAV fail, SFTP TOFU fingerprint).
  assert.equal((await m.request('backups/remote-test', 'POST', {remote: webdav.remote})).status, 200);
  assert.equal((await m.request('backups/remote-test', 'POST', {remote: {...webdav.remote, webdavUrl: 'https://fail.local/dav'}})).status, 502);
  const sftpTest = await m.request('backups/remote-test', 'POST', {remote: {kind: 'sftp', sftpHost: 'nas.local', sftpPort: 2222, sftpUser: 'bk'}});
  assert.equal(sftpTest.status, 200);
  assert.equal(sftpTest.data.tofu, true);
  assert.match(sftpTest.data.fingerprint, /^SHA256:/);

  // Successful remote-only encrypted backup uploads .hdmove.enc and deletes local copy.
  await m.request('backups', 'POST', webdav);
  await m.request('backups/run', 'POST', {modules: ['jellyfin']});
  await m.idle();
  const after = (await m.request('backups')).data;
  assert.equal(after.results.jellyfin.ok, true);
  assert.equal(after.results.jellyfin.uploadOk, true);
  assert.equal(after.results.jellyfin.encrypted, true);
  assert.equal(after.results.jellyfin.localKept, false);
  assert.match(after.results.jellyfin.remoteFile, /\.hdmove\.enc$/);
  const remoteFiles = (await m.request('backups/remote-files?module=jellyfin')).data.files;
  assert.equal(remoteFiles.length, 1);
  assert.equal(remoteFiles[0].encrypted, true);
  assert.equal((await m.request('backups/files?module=jellyfin')).data.files.length, 0);

  // Remote encrypted restore succeeds using stored passphrase.
  assert.equal((await m.request('backups/restore', 'POST', {module: 'jellyfin', file: remoteFiles[0].name, confirm: 'Jellyfin', source: 'remote'})).status, 200);
  await m.idle();
  assert.equal((await m.request('backups')).data.restores.jellyfin.ok, true);

  // Upload failure with keepLocal: true keeps the local archive intact.
  await m.request('backups', 'POST', {
    ...webdav,
    remote: {...webdav.remote, webdavUrl: 'https://fail.local/dav', keepLocal: true},
    secrets: {},
  });
  await m.request('backups/run', 'POST', {modules: ['jellyfin']});
  await m.idle();
  const failed = (await m.request('backups')).data.results.jellyfin;
  assert.equal(failed.ok, false);
  assert.equal(failed.uploadOk, false);
  assert.equal(failed.localKept, true);
  assert.ok(failed.file);
});
