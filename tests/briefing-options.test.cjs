'use strict';
// Briefing options (#222): the routine form, the mock API that mirrors BriefingOptions in RoutinesCore.kt,
// and the dashboard copy for the new settings.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {createMockServer} = require('./dashboard-mock/server.cjs');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];
const section = script.slice(script.indexOf('// ---- Briefing options'), script.indexOf('// ---- End briefing options'));

function load(defaults) {
  const ctx = vm.createContext({esc: s => String(s).replace(/[&<>"]/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;'}[c])), rt: {defaults}});
  return vm.runInContext(`${section}\n({briefingOptionsHtml, readBriefingOptions})`, ctx);
}
const field = value => ({value: String(value ?? ''), checked: value === true});

test('the form shows saved options, falls back to the built-in values and reads them back', () => {
  const ui = load({maxArticles: 12, maxChars: 400, systemPrompt: 'Default <final>', intermediatePrompt: 'Default sum'});
  const legacy = ui.briefingOptionsHtml({});
  assert.match(legacy, /name="maxArticles"[^>]*value="12"/);
  assert.match(legacy, /name="maxChars"[^>]*value="400"/);
  assert.match(legacy, /name="timeoutSec"[^>]*placeholder="Automatic"[^>]*value=""/);
  assert.match(legacy, /placeholder="Default &lt;final&gt;"/);
  assert.doesNotMatch(legacy, /name="skipIntermediate" checked/);
  const saved = ui.briefingOptionsHtml({options: {maxArticles: 5, maxChars: 2000, skipIntermediate: true, systemPrompt: 'Be "brief"', intermediatePrompt: '', timeoutSec: 90}});
  assert.match(saved, /name="maxArticles"[^>]*value="5"/);
  assert.match(saved, /name="timeoutSec"[^>]*value="90"/);
  assert.match(saved, /name="skipIntermediate" checked/);
  assert.match(saved, />Be &quot;brief&quot;<\/textarea>/);
  assert.deepEqual(JSON.parse(JSON.stringify(ui.readBriefingOptions({maxArticles: field(5), maxChars: field(2000), skipIntermediate: field(true),
    systemPrompt: field('x'), intermediatePrompt: field(''), timeoutSec: field('')}))),
  {maxArticles: 5, maxChars: 2000, skipIntermediate: true, systemPrompt: 'x', intermediatePrompt: '', timeoutSec: 0});
});

test('every briefing option label has a translation in each dashboard language', () => {
  const rows = vm.runInContext(`${script.slice(script.indexOf('// ---- Dashboard copy'), script.indexOf('// ---- End dashboard copy'))}\nDASH_ROWS`,
    vm.createContext({navigator: {language: 'en'}, localStorage: {getItem: () => null}, MutationObserver: class { observe() {} }, document: {documentElement: {}, body: {}}, Intl}));
  const keys = new Set(rows.map(r => r[0]));
  for (const k of ['Briefing options', 'Articles per feed', 'Characters per article', 'Processing timeout (seconds)', 'Automatic', 'Skip intermediate summaries',
    'Prompt for the final step', 'Prompt for the intermediate summaries', 'How much the model reads follows its context size automatically.']) assert.ok(keys.has(k), k);
});

test('the mock stores, validates and defaults briefing options like the phone does', async t => {
  const server = createMockServer({log: () => {}, delayMs: 1, jobStepMs: 1, stopMs: 10});
  await new Promise(r => server.listen(0, '127.0.0.1', r));
  t.after(() => { server.closeAllConnections(); server.close(); });
  const base = `http://127.0.0.1:${server.address().port}/api/`;
  const call = async (route, body) => {
    const res = await fetch(base + route, {method: body ? 'POST' : 'GET', headers: {Authorization: 'Bearer demo', 'Content-Type': 'application/json'}, body: body && JSON.stringify(body)});
    return {status: res.status, data: await res.json()};
  };
  const list = (await call('ai/routines')).data;
  assert.deepEqual(list.routines[0].options, {maxArticles: 12, maxChars: 400, skipIntermediate: false, systemPrompt: '', intermediatePrompt: '', timeoutSec: 0});
  assert.equal(list.defaults.maxPrompt, 4000); assert.ok(list.defaults.systemPrompt);
  const r = list.routines[0];
  const save = options => call('ai/routines', {...r, options});
  for (const [options, message] of [[{maxArticles: 0}, /1 to 50/], [{maxArticles: 51}, /1 to 50/], [{maxChars: 199}, /200 to 20000/], [{maxChars: 20001}, /200 to 20000/],
    [{timeoutSec: 29}, /30 seconds/], [{timeoutSec: 1801}, /30 seconds/], [{systemPrompt: 'a'.repeat(4001)}, /4000/], [{intermediatePrompt: 'a'.repeat(4001)}, /4000/]]) {
    const res = await save(options); assert.equal(res.status, 400, JSON.stringify(options).slice(0, 60)); assert.match(res.data.error, message);
  }
  const ok = await save({maxArticles: 50, maxChars: 20000, timeoutSec: 1800, skipIntermediate: true, systemPrompt: '  Be brief  '});
  assert.equal(ok.status, 200);
  const saved = (await call('ai/routines')).data.routines.find(x => x.id === r.id).options;
  assert.deepEqual(saved, {maxArticles: 50, maxChars: 20000, skipIntermediate: true, systemPrompt: 'Be brief', intermediatePrompt: '', timeoutSec: 1800});
  // Saving without options (an older client) keeps the earlier behaviour.
  assert.equal((await call('ai/routines', {...r, options: undefined})).status, 200);
  assert.equal((await call('ai/routines')).data.routines.find(x => x.id === r.id).options.maxArticles, 12);
});
