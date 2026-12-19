'use strict';
// The install/update progress bar in the web dashboard (section "Job progress" of dashboard.html), the
// mock phone's simulation of it, and parity of the dashboard and phone copy.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];
const section = script.slice(script.indexOf('// ---- Job progress'), script.indexOf('// ---- End job progress'));

function render(language, job) {
  const ctx = vm.createContext({esc: s => String(s ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/"/g, '&quot;'), navigator: {language}});
  vm.runInContext(section, ctx);
  return vm.runInContext(`jobProgressHtml(${JSON.stringify(job)})`, ctx);
}
const MB = 1 << 20;
const running = progress => ({title: 'Installing AdGuard Home', running: true, error: null, log: [], progress});

test('section exists once, with its markers, and the job panel draws it only while running', () => {
  assert.equal((script.match(/\/\/ ---- Job progress/g) || []).length, 1);
  assert.ok(script.includes('// ---- End job progress'));
  assert.match(script, /\$\{job\.running \? jobProgressHtml\(job\) : ''\}/);
});

test('known byte total: label, "12.4 MB / 31.0 MB" and a determinate bar', () => {
  const out = render('en-US', running({phase: 'download', subject: 'AdGuard Home', unit: 'bytes', done: Math.round(12.4 * MB), total: 31 * MB, percent: 40}));
  assert.match(out, /Downloading AdGuard Home/);
  assert.match(out, /12\.4 MB \/ 31\.0 MB/);
  assert.match(out, new RegExp(`<progress max="${31 * MB}" value="${Math.round(12.4 * MB)}"`));
  assert.match(out, /aria-label="Downloading AdGuard Home"/);
  assert.match(out, /aria-valuetext="Downloading AdGuard Home · 12\.4 MB \/ 31\.0 MB"/);
  assert.match(out, /lang="en" dir="ltr"/);
});

test('unknown total: bytes so far and an indeterminate bar (no value attribute)', () => {
  const out = render('en', running({phase: 'download', subject: 'Alpine Linux', unit: 'bytes', done: 5 * MB, total: null, percent: null}));
  assert.match(out, /Downloading Alpine Linux/);
  assert.match(out, /5\.0 MB</);
  assert.doesNotMatch(out, / \/ /);
  assert.match(out, /<progress max="100" aria-label/);
  assert.doesNotMatch(out, /<progress[^>]* value=/);
});

test('ratio only (apk): percentage, no megabytes', () => {
  let out = render('en', running({phase: 'packages-install', subject: 'Jellyfin', unit: 'ratio', done: 3, total: 4, percent: 75}));
  assert.match(out, /Installing packages/);
  assert.match(out, /75%/);
  assert.doesNotMatch(out, /MB/);
  assert.match(out, /<progress max="100" value="75"/);
  out = render('en', running({phase: 'packages-download', subject: null, unit: 'ratio', done: 1, total: 3, percent: 33}));
  assert.match(out, /Downloading packages/);
  assert.match(out, /33%/);
});

test('no reading: indeterminate bar with the generic label; subject-less download label', () => {
  let out = render('en', running(null));
  assert.match(out, /Working…/);
  assert.doesNotMatch(out, /<progress[^>]* value=/);
  out = render('en', running({phase: 'download', subject: null, unit: 'bytes', done: 0, total: 100, percent: 0}));
  assert.match(out, />Downloading</);
});

test('sizes pick one unit for the pair and clamp bad input', () => {
  let out = render('en', running({phase: 'download', subject: 'X', unit: 'bytes', done: 300 * MB, total: 3 * 1024 * MB, percent: 0}));
  assert.match(out, /0\.3 GB \/ 3\.0 GB/);
  out = render('en', running({phase: 'download', subject: 'X', unit: 'bytes', done: 900, total: 2048, percent: 43}));
  assert.match(out, /1 KB \/ 2 KB/);
  out = render('en', running({phase: 'copy', subject: 'Jellyfin', unit: 'bytes', done: 99 * MB, total: 10 * MB, percent: 100}));
  assert.match(out, /Copying Jellyfin/);
  assert.match(out, /value="10485760"/, 'done is clamped to total');
  out = render('en', running({phase: 'download', subject: 'X', unit: 'bytes', done: -5, total: 0}));
  assert.match(out, /0 B/);
});

test('Arabic is right-to-left with the numbers kept left-to-right', () => {
  const out = render('ar-EG', running({phase: 'download', subject: 'AdGuard Home', unit: 'bytes', done: 4 * MB, total: 8 * MB, percent: 50}));
  assert.match(out, /lang="ar" dir="rtl"/);
  assert.match(out, /جارٍ تنزيل AdGuard Home/);
  assert.match(out, /<span class="muted" dir="ltr">[^<]*MB[^<]*<\/span>/);
  assert.match(out, /aria-valuetext="جارٍ تنزيل AdGuard Home · /);
  assert.match(out, new RegExp(`value="${4 * MB}"`));
});

test('every dashboard language has every progress string; es and zh-TW are picked from the browser language', () => {
  const ctx = vm.createContext({esc: s => s, navigator: {language: 'en'}});
  vm.runInContext(section, ctx);
  const copy = vm.runInContext('jobProgressCopy', ctx), keys = Object.keys(copy.en).sort();
  assert.deepEqual(Object.keys(copy).sort(), ['ar', 'en', 'es', 'pt-BR', 'ru', 'zh-CN', 'zh-TW']);
  for (const [lang, c] of Object.entries(copy)) {
    assert.deepEqual(Object.keys(c).sort(), keys, lang);
    for (const k of keys) assert.equal((c[k].match(/%\d/g) || []).join(), (copy.en[k].match(/%\d/g) || []).join(), `${lang}.${k} placeholders`);
  }
  const pick = language => { ctx.navigator = {language}; return vm.runInContext('jobProgressLocale()', ctx); };
  assert.equal(pick('es-MX'), 'es');
  assert.equal(pick('zh-TW'), 'zh-TW');
  assert.equal(pick('zh-Hant-HK'), 'zh-TW');
  assert.equal(pick('zh-CN'), 'zh-CN');
  assert.equal(pick('zh-Hans'), 'zh-CN');
  assert.equal(pick('pt-PT'), 'pt-BR');
  assert.equal(pick('ru'), 'ru');
  assert.equal(pick('fr'), 'en');
});

test('Spanish and Traditional Chinese render', () => {
  assert.match(render('es', running({phase: 'download', subject: 'Caddy', unit: 'bytes', done: MB, total: 2 * MB})), /Descargando Caddy/);
  assert.match(render('zh-TW', running({phase: 'packages-install', unit: 'ratio', done: 1, total: 2})), /正在安裝套件/);
});

test('Simplified Chinese progress strings render', () => {
  assert.match(render('zh-CN', running({phase: 'packages-install', unit: 'ratio', done: 1, total: 2})), /正在安装软件包/);
});

// ---- the mock phone ----------------------------------------------------------------------------

test('mock phone reports download progress during an install and clears it when the job ends', async t => {
  const {createMockServer} = require('./dashboard-mock/server.cjs');
  const server = createMockServer({log() {}, delayMs: 5, jobStepMs: 20, stopMs: 50});
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => { server.closeAllConnections(); server.close(); });
  const base = `http://127.0.0.1:${server.address().port}/api/`;
  const get = async route => (await fetch(base + route, {headers: {Authorization: 'Bearer demo'}})).json();
  const mods = await get('modules');
  const target = mods.apps.find(a => !a.installed && !a.id.startsWith('minecraft')) || mods.apps[0];
  const res = await fetch(base + `modules/${target.id}/install`, {method: 'POST', headers: {Authorization: 'Bearer demo'}});
  assert.equal(res.status, 200);
  const samples = [];
  const deadline = Date.now() + 8000;
  for (;;) {
    const job = await get('job');
    if (job.progress) samples.push(job.progress);
    if (!job.running) { assert.equal(job.progress, null, 'cleared when the job finishes'); break; }
    assert.ok(Date.now() < deadline, 'job finished');
    await new Promise(resolve => setTimeout(resolve, 5));
  }
  assert.ok(samples.length >= 1, 'saw at least one reading');
  for (const p of samples) {
    assert.equal(p.phase, 'download');
    assert.equal(p.unit, 'bytes');
    assert.ok(p.total > 0 && p.done >= 0 && p.done <= p.total);
    assert.ok(Math.abs(p.percent - 100 * p.done / p.total) < 1);
    assert.equal(typeof p.subject, 'string');
  }
  for (let i = 1; i < samples.length; i++) assert.ok(samples[i].done >= samples[i - 1].done, 'monotonic');
  // The same shape is in /api/modules and /api/overview, which the dashboard polls.
  const idle = await get('modules');
  assert.equal(idle.job.progress, null);
});

test('mock jobProgress is non-null only on percentage lines', () => {
  const F = require('./dashboard-mock/fixtures.cjs');
  assert.equal(F.jobProgress('Installing Caddy', 'Unpacking'), null);
  const p = F.jobProgress('Installing Caddy', '  47% ━━━━');
  assert.equal(p.subject, 'Caddy');
  assert.equal(p.done, Math.floor(F.MOCK_DOWNLOAD_BYTES * 0.47));
  assert.equal(F.jobProgress('Updating Caddy', ' 100% ━━').done, F.MOCK_DOWNLOAD_BYTES);
});
