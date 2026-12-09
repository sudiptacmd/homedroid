// Run with node --test tests/auto-update-dashboard.test.cjs (no dependencies).
// The optional module auto-update on the web dashboard: its copy, its interval choices and the
// settings form that saves them. See AutoUpdatesCore.INTERVALS.
'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];
const block = script.slice(
  script.indexOf('// ---- Auto-update of modules'),
  script.indexOf('// ---- End auto-update of modules'),
) + '\nthis.exports = {renderAutoUpdateSettings, autoUpdateIntervalLabel, autoUpdateText};';

function context(language) {
  const nodes = new Map();
  const element = key => {
    if (!nodes.has(key)) nodes.set(key, {textContent: '', innerHTML: '', value: ''});
    return nodes.get(key);
  };
  const ctx = vm.createContext({
    navigator: {language},
    settingsDirty: new Set(),
    esc: s => String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c])),
    $: element,
  });
  vm.runInContext(block, ctx);
  return {element, run: s => vm.runInContext(s, ctx)};
}

test('the dashboard block keeps every shipped interval, in minutes and whole hours', () => {
  const t = context('en');
  assert.equal(t.run("autoUpdateIntervalLabel(autoUpdateText().copy, 30)"), 'Every 30 minutes');
  assert.equal(t.run("autoUpdateIntervalLabel(autoUpdateText().copy, 60)"), 'Every 1 hour');
  assert.equal(t.run("autoUpdateIntervalLabel(autoUpdateText().copy, 360)"), 'Every 6 hours');
  assert.equal(t.run("autoUpdateIntervalLabel(autoUpdateText().copy, 1440)"), 'Every 24 hours');
});

test('the toggle, the interval choices and the last check follow GET /api/settings', () => {
  const t = context('en');
  t.run("renderAutoUpdateSettings({enabled: true, intervalMinutes: 180, intervals: [30, 60, 180, 360, 720, 1440], lastCheck: 0})");
  assert.equal(t.element('#autoUpdateTitle').textContent, 'Update modules on their own when nobody is using them');
  assert.match(t.element('#autoUpdateHelp').textContent, /restores the backup/);
  assert.equal(t.element('#settingsAutoUpdateInterval').value, '180');
  assert.match(t.element('#settingsAutoUpdateInterval').innerHTML, /<option value="60">Every 1 hour<\/option>/);
  assert.match(t.element('#settingsAutoUpdateInterval').innerHTML, /<option value="1440">Every 24 hours<\/option>/);
  // On but never checked yet, then off: both read differently from a real timestamp.
  assert.equal(t.element('#settingsAutoUpdateStatus').textContent, 'No automatic check has run yet.');
  t.run("renderAutoUpdateSettings({enabled: false, intervalMinutes: 60, intervals: [30, 60]})");
  assert.equal(t.element('#settingsAutoUpdateStatus').textContent, 'Off: modules only update when you ask.');
});

test('the phone shows the same setting in its own language and does not overwrite a pending edit', () => {
  const pt = context('pt-BR');
  assert.equal(pt.run("autoUpdateIntervalLabel(autoUpdateText().copy, 60)"), 'A cada 1 hora');
  assert.match(pt.element('#autoUpdateTitle').textContent || (pt.run('renderAutoUpdateSettings({enabled: true, intervalMinutes: 60})'), pt.element('#autoUpdateTitle').textContent), /Atualizar módulos/);
  const ar = context('ar');
  ar.run("renderAutoUpdateSettings({enabled: true, intervalMinutes: 60, intervals: [30, 60], lastCheck: 1700000000000})");
  assert.match(ar.element('#autoUpdateIntervalLabel').textContent, /^التحقق كل$/);
  assert.match(ar.element('#settingsAutoUpdateStatus').textContent, /^آخر تحقق: /);
  // A change the user already made survives a late settings response.
  const dirty = context('en');
  dirty.run("settingsDirty.add('settingsAutoUpdateInterval'); renderAutoUpdateSettings({enabled: true, intervalMinutes: 60, intervals: [30, 60]})");
  assert.equal(dirty.element('#settingsAutoUpdateInterval').innerHTML, '');
});

test('the settings form carries the toggle, the interval and their saved values', () => {
  assert.match(html, /<input id="settingsAutoUpdate" type="checkbox"/);
  assert.match(html, /<select id="settingsAutoUpdateInterval"/);
  assert.match(script, /autoUpdateEnabled: \$\('#settingsAutoUpdate'\)\.checked/);
  assert.match(script, /autoUpdateIntervalMinutes: Number\(\$\('#settingsAutoUpdateInterval'\)\.value\)/);
  assert.match(script, /renderAutoUpdateSettings\(data\.autoUpdate\)/);
});
