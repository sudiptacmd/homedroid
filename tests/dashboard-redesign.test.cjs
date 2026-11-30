'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];
test('module update calls the selected-phone API and recovers its button after failure', async () => {
  const start = script.indexOf('  async updateMod(b)');
  const method = script.slice(start, script.indexOf('\n  retry:', start));
  const calls = [], button = {dataset: {id: 'jellyfin'}, disabled: false};
  const context = vm.createContext({button, findMod: id => ({id, name: 'Jellyfin'}),
    api: async (path, options) => { calls.push({path, options}); throw new Error('Busy'); },
    run: async promise => { try { await promise; } catch {} },
  });
  await vm.runInContext(`const ACT = {${method}}; ACT.updateMod(button)`, context);
  assert.equal(calls[0].path, 'modules/jellyfin/update'); assert.equal(calls[0].options.method, 'POST');
  assert.equal(button.disabled, false);
});
test('SSH command and setup guides use the selected phone port', async () => {
  const elements = new Map();
  const element = s => { if (!elements.has(s)) elements.set(s, {textContent: ''}); return elements.get(s); };
  const context = vm.createContext({$: element, api: async p => p === 'ssh/history' ? {phone: []} : [], term: {histKind: 'phone'},
    sshPort: () => 2222, hostFor: () => 'den.local', setHTML() {}, icon() {}, esc: String, ext: (url, label) => label});
  const start = script.indexOf('async function renderSsh()');
  vm.runInContext(script.slice(start, script.indexOf("$('#keyForm').onsubmit", start)), context);
  await vm.runInContext('renderSsh()', context); assert.equal(element('#sshCmd').textContent, 'ssh -p 2222 den.local');
  const guides = script.slice(script.indexOf('const GUIDES ='), script.indexOf('/** The address this dashboard'));
  vm.runInContext(guides, context);
  const tunnel = vm.runInContext('GUIDES.tunnel.steps.at(-1).html()', context); // ext is needed by this step
  assert.match(tunnel, /port 2222/);
});
test('module cards render all five update states and header Update all controls', () => {
  const start = script.indexOf('// ---- Modules');
  const end = script.indexOf('const findMod =', start);
  assert.ok(start > 0 && end > start);
  const modSlice = script.slice(start, end);
  const ctx = vm.createContext({
    esc: s => String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c])),
    icon: name => `<i-${name}/>`,
    badge: st => `<badge>${st}</badge>`,
    appUrl: p => `http://host:${p}`,
    GUIDES: {},
    tailscaleInfo: () => '',
    setHTML() {},
    renderJob() {},
    $: () => ({}),
    api: async () => ({}),
    node: null,
  });
  vm.runInContext(modSlice + '\nthis.exports = {modUpdateBtn, renderModAppsActsMarkup, modCard, setModules: m => { modules = m; }};', ctx);
  const {modUpdateBtn, renderModAppsActsMarkup, modCard, setModules} = ctx.exports;
  const app = (id, name, update) => ({id, name, description: 'desc', port: 8000, kind: 'app', installed: true, enabled: true, state: 'running', update});

  const outBtn = modUpdateBtn(app('jellyfin', 'Jellyfin', {status: 'outdated', installedVersion: '10.10.6', availableVersion: '10.10.7'}), false);
  assert.match(outBtn, /class="btn primary sm"/);
  assert.doesNotMatch(outBtn, / disabled/);
  assert.match(outBtn, /10\.10\.6 → 10\.10\.7/);

  const curBtn = modUpdateBtn(app('qbittorrent', 'qBittorrent', {status: 'current', installedVersion: '5.1.0'}), false);
  assert.match(curBtn, /Up to date/);
  assert.match(curBtn, / disabled>/);

  const chkBtn = modUpdateBtn(app('adguard', 'AdGuard', {status: 'checking'}), false);
  assert.match(chkBtn, /Checking…/);
  assert.match(chkBtn, / disabled>/);

  const errApp = app('homeassistant', 'Home Assistant', {status: 'error', error: '<timeout>'});
  const errBtn = modUpdateBtn(errApp, false);
  assert.match(errBtn, /class="btn warn sm"/);
  assert.doesNotMatch(errBtn, / disabled/);
  setModules({job: {running: false}, core: [], apps: [errApp]});
  const errCard = modCard(errApp);
  assert.match(errCard, /Couldn't check for updates: &lt;timeout&gt;/);

  const unkBtn = modUpdateBtn(app('immich', 'Immich', {status: 'unknown'}), false);
  assert.match(unkBtn, /class="btn sm"/);
  assert.doesNotMatch(unkBtn, / disabled/);

  const actsOut = renderModAppsActsMarkup({
    job: {running: false},
    updateChecking: false,
    apps: [
      app('jellyfin', 'Jellyfin', {status: 'outdated'}),
      app('qbittorrent', 'qBittorrent', {status: 'current'}),
      app('adguard', 'AdGuard', {status: 'outdated'}),
      errApp,
    ],
  });
  assert.match(actsOut, /Update all \(2\)/);
  assert.match(actsOut, /data-act="updateAllMods" >/);

  const actsCur = renderModAppsActsMarkup({
    job: {running: false},
    updateChecking: false,
    apps: [app('qbittorrent', 'qBittorrent', {status: 'current'})],
  });
  assert.match(actsCur, /All up to date/);
  assert.match(actsCur, /data-act="updateAllMods" disabled>/);
});
test('renderModules triggers ?check=1 once per selected phone and retries after failure', async () => {
  const start = script.indexOf('// ---- Modules');
  const end = script.indexOf('const findMod =', start);
  const modSlice = script.slice(start, end);
  const calls = [];
  let failNext = true;
  const ctx = vm.createContext({
    esc: String,
    icon: n => `<i-${n}/>`,
    badge: String,
    appUrl: p => `http://host:${p}`,
    GUIDES: {},
    tailscaleInfo: () => '',
    setHTML() {},
    renderJob() {},
    $: () => ({}),
    node: null,
    api: async path => {
      calls.push(path);
      if (failNext) { failNext = false; throw new Error('Offline'); }
      return {core: [], apps: [], job: {running: false}, updateChecking: false};
    },
  });
  vm.runInContext(modSlice + '\nthis.exports = {renderModules, setNodeVal: n => { node = n; }};', ctx);
  const {renderModules, setNodeVal} = ctx.exports;

  await assert.rejects(() => renderModules(), /Offline/);
  await renderModules();
  await renderModules();
  setNodeVal('phone-2');
  await renderModules();
  await renderModules();

  assert.deepEqual(calls, ['modules?check=1', 'modules?check=1', 'modules', 'modules?check=1', 'modules']);
});
test('checkModUpdates and updateAllMods call expected APIs, prompt cleanly and recover button state', async () => {
  const start = script.indexOf('  async checkModUpdates(b)');
  const end = script.indexOf('\n  toggleMod,', start);
  assert.ok(start > 0 && end > start);
  const methods = script.slice(start, end);

  const calls = [], toasts = [], prompts = [];
  const apps = [
    {id: 'jellyfin', name: 'Jellyfin', installed: true, update: {status: 'outdated'}},
    {id: 'qbittorrent', name: 'qBittorrent', installed: true, update: {status: 'current'}},
    {id: 'adguard', name: 'AdGuard Home', installed: true, update: {status: 'outdated'}},
    {id: 'homeassistant', name: 'Home Assistant', installed: true, update: {status: 'error'}},
  ];
  let refreshed = 0, askResult = null, failNext = false;
  const ctx = vm.createContext({
    modules: {core: [], job: {running: false}, apps},
    $: () => ({}),
    setHTML() {},
    modCard: () => '',
    renderModAppsActsMarkup: () => '',
    toast: (msg, bad) => toasts.push({msg, bad: !!bad}),
    refresh: () => { refreshed++; },
    ask: async opts => { prompts.push(opts); return askResult; },
    run: async promise => { try { await promise; return true; } catch (e) { toasts.push({msg: e.message, bad: true}); return false; } },
    api: async (path, options) => {
      calls.push({path, options});
      if (failNext) { failNext = false; throw new Error('Busy'); }
      return {core: [], apps, job: {running: false}, updateChecking: false};
    },
  });
  vm.runInContext(`const ACT = {${methods}}; this.ACT = ACT;`, ctx);

  const chkBtn = {disabled: false};
  await ctx.ACT.checkModUpdates(chkBtn);
  assert.equal(calls[0].path, 'modules/check-updates');
  assert.equal(calls[0].options.method, 'POST');
  assert.equal(chkBtn.disabled, false);
  assert.equal(refreshed, 1);
  assert.equal(toasts[0].msg, 'Checked for updates');

  failNext = true;
  await ctx.ACT.checkModUpdates(chkBtn);
  assert.equal(chkBtn.disabled, false);
  assert.equal(refreshed, 2);
  assert.equal(toasts[1].bad, true);

  // Cancelled confirmation makes no API call.
  const allBtn = {disabled: false};
  askResult = null;
  await ctx.ACT.updateAllMods(allBtn);
  assert.equal(calls.length, 2);
  assert.match(prompts[0].text, /Jellyfin, AdGuard Home/);
  assert.doesNotMatch(prompts[0].text, /qBittorrent|Home Assistant/);

  // Confirmed sends only eligible outdated IDs and recovers button even on API error.
  askResult = {checks: []};
  failNext = true;
  await ctx.ACT.updateAllMods(allBtn);
  assert.equal(calls[2].path, 'modules/update-all');
  assert.equal(calls[2].options.method, 'POST');
  assert.deepEqual(JSON.parse(JSON.stringify(calls[2].options.body)), {ids: ['jellyfin', 'adguard']});
  assert.equal(allBtn.disabled, false);
});
