'use strict';
// The Settings → Diagnostics card and the Logs dialog button (dashboard.html). The endpoint itself is
// covered in dashboard-mock.test.cjs; the report's redaction and layout in DiagnosticsCoreTest.kt.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];
const section = script.slice(script.indexOf('// ---- Diagnostics ---'), script.indexOf('// ---- IPCam and settings ---'));

function load(language, fetchImpl) {
  const els = {}, copied = [], toasts = [], downloads = [], clicks = [];
  const element = () => ({textContent: '', lang: '', dir: ''});
  const ctx = vm.createContext({
    $: sel => els[sel] ||= element(), moduleConnectionLocale: () => language, apiBase: () => '/api/nodes/den/',
    fetch: fetchImpl, copyText: (text, what) => copied.push({text, what}), toast: (msg, bad) => toasts.push({msg, bad}),
    showLogin: () => toasts.push({login: true}),
    Blob: class { constructor(parts, opts) { this.parts = parts; this.type = opts.type; } },
    URL: {createObjectURL: blob => { downloads.push(blob); return 'blob:x'; }, revokeObjectURL() {}},
    document: {body: {append() {}}, createElement: () => ({click() { clicks.push(this.download); }, remove() {}})},
    setTimeout: () => 0,
  });
  vm.runInContext(section, ctx);
  return {ctx, els, copied, toasts, downloads, clicks};
}
const reply = (text, {status = 200, name = 'homedroid-diagnostics-20261210-120000.txt'} = {}) => async (url, opts) => ({
  status, ok: status < 400, statusText: 'Err', url, opts,
  headers: {get: h => h.toLowerCase() === 'content-disposition' ? `attachment; filename="${name}"` : null},
  text: async () => text, json: async () => ({error: 'nope'}),
});

test('the Settings page has a Diagnostics card after App updates with copy and download buttons', () => {
  const update = html.indexOf('id="updateBox"'), card = html.indexOf('id="diagBox"'), connections = html.indexOf('id="settingsConnections"');
  assert.ok(update > 0 && card > update && card < connections);
  assert.match(html, /<h2 id="diagTitle">Diagnostics<\/h2>/);
  assert.match(html, /Passwords, keys, tokens, public IP addresses, emails and device IDs are removed; check it before sharing\./);
  assert.match(html, /id="diagCopyBtn" data-act="diagCopy">Copy report</);
  assert.match(html, /id="diagDownloadBtn" data-act="diagDownload">Download</);
  // The Logs dialog gets the same copy action.
  const logs = html.slice(html.indexOf('<dialog aria-labelledby="logTitle"'), html.indexOf('<dialog aria-labelledby="previewTitle"'));
  assert.match(logs, /id="logDiagBtn" data-act="diagCopy">Copy diagnostics</);
  // Both go through the delegated action table, not inline handlers.
  const acts = script.slice(script.indexOf('const ACT = {'), script.indexOf('// ---- Appearance'));
  assert.match(acts, /diagCopy: \(\) => diagnosticsCopyReport\(\)/);
  assert.match(acts, /diagDownload: \(\) => diagnosticsDownload\(\)/);
  assert.doesNotMatch(html, /onclick="diagnostics/);
});

test('the Diagnostics copy exists in English, Portuguese, Arabic, Russian and Simplified Chinese with the same keys', () => {
  const {ctx} = load('en', reply(''));
  const copy = vm.runInContext('diagnosticsCopy', ctx);
  assert.deepEqual(Object.keys(copy).sort(), ['ar', 'en', 'pt-BR', 'ru', 'zh-CN']);
  const keys = Object.keys(copy.en).sort();
  for (const locale of ['pt-BR', 'ar', 'ru', 'zh-CN']) {
    assert.deepEqual(Object.keys(copy[locale]).sort(), keys, locale);
    for (const k of keys) assert.ok(copy[locale][k] && copy[locale][k] !== copy.en[k], `${locale}.${k}`);
  }
});

test('the card is drawn in the browser language, right to left for Arabic', () => {
  const pt = load('pt-BR', reply(''));
  assert.equal(pt.els['#diagTitle'].textContent, 'Diagnóstico');
  assert.equal(pt.els['#diagCopyBtn'].textContent, 'Copiar relatório');
  assert.equal(pt.els['#logDiagBtn'].textContent, 'Copiar diagnóstico');
  assert.equal(pt.els['#diagHint'].dir, 'ltr');
  const ar = load('ar', reply(''));
  assert.equal(ar.els['#diagTitle'].textContent, 'التشخيص');
  assert.equal(ar.els['#diagHint'].dir, 'rtl');
  assert.equal(ar.els['#diagHint'].lang, 'ar');
  const ru = load('ru', reply(''));
  assert.equal(ru.els['#diagTitle'].textContent, 'Диагностика');
  assert.equal(ru.els['#diagHint'].dir, 'ltr');
  assert.equal(ru.els['#diagHint'].lang, 'ru');
  const en = load('fr', reply(''));
  assert.equal(en.els['#diagDownloadBtn'].textContent, 'Download');
});

test('Copy report fetches the selected phone\'s report and copies it', async () => {
  const requests = [], d = load('en', async (url, opts) => { requests.push({url, opts}); return reply('REPORT TEXT\n')(url, opts); });
  await vm.runInContext('diagnosticsCopyReport()', d.ctx);
  assert.equal(requests[0].url, '/api/nodes/den/diagnostics');
  assert.equal(requests[0].opts.headers['X-Homedroid-Request'], '1');
  assert.deepEqual(d.copied, [{text: 'REPORT TEXT\n', what: 'Report copied'}]);
});

test('Download saves the report under the file name the phone sends', async () => {
  const d = load('pt-BR', reply('REPORT', {name: 'homedroid-diagnostics-20261210-130000.txt'}));
  await vm.runInContext('diagnosticsDownload()', d.ctx);
  assert.deepEqual(d.clicks, ['homedroid-diagnostics-20261210-130000.txt']);
  assert.equal(d.downloads[0].parts[0], 'REPORT');
  assert.match(d.downloads[0].type, /^text\/plain/);
  assert.deepEqual(d.toasts, [{msg: 'Relatório baixado', bad: undefined}]);
});

test('a failed report shows the error and a logged-out session goes back to the login', async () => {
  const bad = load('en', reply('', {status: 500}));
  await vm.runInContext('diagnosticsCopyReport()', bad.ctx);
  assert.deepEqual(bad.copied, []);
  assert.deepEqual(bad.toasts, [{msg: 'nope', bad: true}]);
  const out = load('en', reply('', {status: 401}));
  await vm.runInContext('diagnosticsDownload()', out.ctx);
  assert.deepEqual(out.downloads, []);
  assert.equal(out.toasts[0].login, true);
  assert.equal(out.toasts[1].msg, 'Log in first');
});
