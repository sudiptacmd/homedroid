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
  const context = vm.createContext({button, findMod: id => ({id, name: 'Jellyfin'}), alpineMigrationConfirm: async () => ({}),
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
test('the Mosquitto card localizes connection details and reads them on demand', async () => {
  const start = script.indexOf('// ---- Modules');
  const end = script.indexOf('const findMod =', start);
  const requests = [], errors = [], form = {innerHTML: '', replaceChildren() { this.innerHTML = ''; }};
  const dialog = {showModal() { this.open = true; }};
  const ctx = vm.createContext({
    esc: s => String(s ?? '').replaceAll('<', '&lt;'), icon: () => '', badge: () => '', GUIDES: {},
    hostFor: () => 'remote-phone.local', toast: message => errors.push(message), navigator: {language: 'pt-BR'},
    api: async path => { requests.push(path); return {port: 18830, username: 'homedroid', password: '<secret>'}; },
    $: selector => selector === '#modal' ? dialog : form,
  });
  vm.runInContext(script.slice(start, end), ctx);
  const card = vm.runInContext(`modules = {job: {running: false}}; modCard({id: 'mosquitto', name: 'Eclipse Mosquitto',
    kind: 'app', installed: true, enabled: true, port: 18830, openable: false, hasConnection: true})`, ctx);
  assert.match(card, /Broker MQTT.*automação residencial/);
  assert.match(card, /Dados de conexão/);
  assert.doesNotMatch(card, />Open</);
  assert.deepEqual(requests, []);
  const action = script.slice(script.indexOf('  modConnection: b =>'), script.indexOf('  async updateMod(b)'));
  await vm.runInContext(`const testActions = {${action}}; testActions.modConnection({dataset: {id: 'mosquitto'}})`, ctx);
  assert.deepEqual(requests, ['modules/mosquitto/connection']);
  assert.equal(dialog.open, true);
  assert.match(form.innerHTML, /remote-phone\.local/);
  assert.match(form.innerHTML, /Senha padrão/);
  assert.match(form.innerHTML, /&lt;secret>/);
  assert.deepEqual(errors, []);
  dialog.onclose();
  assert.equal(form.innerHTML, '');
});
test('a masked login notice gets a button that reads the real text on demand', async () => {
  const start = script.indexOf('// ---- Modules');
  const end = script.indexOf('const findMod =', start);
  const requests = [], errors = [], form = {innerHTML: '', replaceChildren() { this.innerHTML = ''; }};
  const dialog = {showModal() { this.open = true; }};
  const ctx = vm.createContext({
    esc: s => String(s ?? '').replaceAll('<', '&lt;'), icon: () => '', badge: () => '', GUIDES: {},
    hostFor: () => 'remote-phone.local', toast: message => errors.push(message), navigator: {language: 'en'},
    api: async path => { requests.push(path); return {notice: 'Web UI login: admin / s3cret-pw'}; },
    $: selector => selector === '#modal' ? dialog : form,
  });
  vm.runInContext(script.slice(start, end), ctx);
  const card = vm.runInContext(`modules = {job: {running: false}}; modCard({id: 'adguard', name: 'AdGuard Home',
    kind: 'app', installed: true, enabled: true, port: 3000, notice: 'Web UI login: admin / \u2022\u2022\u2022\u2022\u2022\u2022', hasLoginNotice: true})`, ctx);
  assert.match(card, /data-act="modNotice" data-id="adguard"/);
  assert.doesNotMatch(card, /s3cret-pw/);
  assert.deepEqual(requests, []);
  const action = script.slice(script.indexOf('  modNotice: b =>'), script.indexOf('  dismissSetupNotice:'));
  await vm.runInContext(`const testActions = {${action}}; testActions.modNotice({dataset: {id: 'adguard'}})`, ctx);
  assert.deepEqual(requests, ['modules/adguard/notice']);
  assert.equal(dialog.open, true);
  assert.match(form.innerHTML, /admin \/ s3cret-pw/);
  assert.deepEqual(errors, []);
});
test('the in-app panel (localhost) links modules on 127.0.0.1 so cookies stay out of them', () => {
  const start = script.indexOf('function hostFor()');
  const src = script.slice(start, script.indexOf('\n', script.indexOf('const appUrl', start)));
  const url = (hostname) => vm.runInContext(`${src}; appUrl(8123)`, vm.createContext({node: null, cluster: null, location: {hostname, protocol: 'http:'}}));
  assert.equal(url('localhost'), 'http://127.0.0.1:8123');
  assert.equal(url('192.168.1.5'), 'http://192.168.1.5:8123');
  assert.equal(url('phone.tailnet.ts.net'), 'http://phone.tailnet.ts.net:8123');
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
test('the module catalog uses bundled app logos and meaningful fallback glyphs', () => {
  const start = script.indexOf('// ---- Modules');
  const end = script.indexOf('const findMod =', start);
  const context = vm.createContext({icon: name => `<i-${name}/>`});
  vm.runInContext(script.slice(start, end) + '\nthis.exports = {moduleAvatar, MODULE_LOGOS};', context);
  const {moduleAvatar, MODULE_LOGOS} = context.exports;
  const logoDir = 'app/src/main/assets/module-icons';
  const apps = JSON.parse(fs.readFileSync('app/src/main/assets/apps.json', 'utf8'));
  for (const {id} of apps) assert.match(moduleAvatar(id), /<img |<i-[a-z]+\/>/);
  const bundled = fs.readdirSync(logoDir).filter(name => name.endsWith('.png')).sort();
  assert.deepEqual(bundled, [...MODULE_LOGOS].map(id => `${id}.png`).sort());
  assert.match(moduleAvatar('jellyfin'), /src="\/module-icons\/jellyfin\.png" alt=""/);
  assert.match(moduleAvatar('aria2'), /<i-download\/>/);
  assert.match(moduleAvatar('ssh'), /<i-terminal\/>/);
  assert.match(moduleAvatar('"/untrusted'), /<i-modules\/>/);
});
test('renderModules triggers ?check=1 once per selected phone and retries after failure', async () => {
  const start = script.indexOf('// ---- Modules');
  const end = script.indexOf('const findMod =', start);
  const modSlice = script.slice(start, end);
  const calls = [];
  const elements = new Map();
  function element(id) {
    if (!elements.has(id)) elements.set(id, {value: '', classList: {toggle(_, hidden) { this.hidden = hidden; }}});
    return elements.get(id);
  }
  let failNext = true;
  const ctx = vm.createContext({
    esc: String,
    icon: n => `<i-${n}/>`,
    badge: String,
    appUrl: p => `http://host:${p}`,
    GUIDES: {},
    tailscaleInfo: () => '',
    setHTML(el, html) { el.html = html; },
    renderJob() {},
    $: element,
    node: null,
    api: async path => {
      calls.push(path);
      if (failNext) { failNext = false; throw new Error('Offline'); }
      return {core: [{name: "Zulu", id: "z"}, {name: "alpha", id: "a"}], apps: [{name: "Beta", id: "app-z"}], job: {running: false}, updateChecking: false};
    },
  });
  vm.runInContext(modSlice + '\nmodCard = x => x.name + "|"; this.exports = {drawModuleList, renderModules, setNodeVal: n => { node = n; }};', ctx);
  const {renderModules, setNodeVal} = ctx.exports;

  await assert.rejects(() => renderModules(), /Offline/);
  await renderModules();
  await renderModules();
  assert.equal(element('#modCore').html, 'alpha|Zulu|');
  assert.equal(element('#modApps').html, 'Beta|');
  element('#modSearch').value = ' Z ';
  ctx.exports.drawModuleList();
  assert.equal(element('#modCore').html, 'Zulu|');
  assert.equal(element('#modApps').html, 'Beta|');
  element('#modSearch').value = 'missing';
  setNodeVal('phone-2');
  await renderModules();
  await renderModules();

  assert.equal(element('#modCoreHeading').classList.hidden, true);
  assert.equal(element('#modAppsHeading').classList.hidden, true);
  assert.equal(element('#modNoMatches').classList.hidden, false);
  element('#modSearch').value = '';
  ctx.exports.drawModuleList();
  assert.equal(element('#modCore').html, 'alpha|Zulu|');
  assert.deepEqual(calls, ['modules?check=1', 'modules?check=1', 'modules', 'modules?check=1', 'modules']);
});
test('the module card shows the panic restart toggle with its on/off state', () => {
  const start = script.indexOf('// ---- Modules');
  const end = script.indexOf('const findMod =', start);
  const ctx = vm.createContext({
    esc: s => String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c])),
    icon: () => '', badge: () => '', GUIDES: {}, appUrl: p => `http://h:${p}`,
    tailscaleInfo: () => '', setHTML() {}, renderJob() {}, $: () => ({}), api: async () => ({}), node: null,
  });
  vm.runInContext(script.slice(start, end) + '\nthis.exports = {modCard};', ctx);
  const card = panic => vm.runInContext(`modules = {job: {running: false}}; modCard({id: 't3code', name: 'T3 Code', description: 'desc', port: 8090, kind: 'app', installed: true, enabled: true, panicStop: ${panic}})`, ctx);
  const off = card(false);
  assert.match(off, /data-act="panicStopMod" data-id="t3code"/);
  assert.match(off, /Panic restart: off/);
  assert.doesNotMatch(off, /Panic stop/); // the copy says restart: the module comes back up right away
  const on = card(true);
  assert.match(on, /data-act="panicStopMod" data-id="t3code"/);
  assert.match(on, /Panic restart: on/);
  // The tooltip is the catalogue key, not loose copy: the card text must match its DASH_ROWS row exactly.
  const title = 'Restart this module when RAM turns critically full so the phone does not restart; it comes back up right away.';
  assert.ok(off.includes(`title="${title}"`), 'the card carries the catalogue tooltip');
  const rows = script.slice(script.indexOf('const DASH_ROWS = ['), script.indexOf('// ---- rows end'));
  assert.ok(rows.includes(`['${title}',`), 'the tooltip is a DASH_ROWS key so every locale translates it');
});

test('panicStopMod marks a module for the RAM panic restart through the phone', async () => {
  const start = script.indexOf('  async panicStopMod(b)');
  const end = script.indexOf('\n  modGate:', start);
  assert.ok(start > 0 && end > start);
  const methods = script.slice(start, end);
  const load = api => {
    const calls = [], toasts = [];
    const ctx = vm.createContext({
      findMod: id => ({id, name: 'T3 Code', panicStop: false}),
      toast: (msg, bad) => toasts.push({msg, bad: !!bad}),
      t: (english, ...args) => english.replace(/%(\d)/g, (m, i) => args[i - 1] ?? m),
      refresh: () => {},
      run: async (promise, done) => { try { await promise; if (done) toasts.push({msg: done, bad: false}); return true; } catch (e) { toasts.push({msg: e.message, bad: true}); return false; } },
      api: async (path, options) => { calls.push({path, options}); return api(path, options, calls); },
    });
    vm.runInContext(`const ACT = {${methods}}; this.ACT = ACT;`, ctx);
    return {ctx, calls, toasts};
  };

  const ok = load(async () => ({}));
  const b = {disabled: false, dataset: {id: 't3code'}};
  await ok.ctx.ACT.panicStopMod(b);
  assert.equal(ok.calls.length, 1);
  assert.equal(ok.calls[0].path, 'modules/t3code/panic-stop');
  assert.equal(ok.calls[0].options.method, 'POST');
  assert.equal(ok.calls[0].options.body.on, true); // panicStop was false, so it gets marked
  assert.equal(ok.toasts[0].msg, 'Marking T3 Code for panic restart');
  assert.equal(b.disabled, false); // the awaited action leaves the button usable again

  // A failed phone call must not leave the button dead either.
  const bad = load(async () => { throw new Error('Offline'); });
  const b2 = {disabled: false, dataset: {id: 't3code'}};
  await bad.ctx.ACT.panicStopMod(b2);
  assert.deepEqual(bad.toasts, [{msg: 'Offline', bad: true}]);
  assert.equal(b2.disabled, false);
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
    {id: 'homeassistant', name: 'Home Assistant', kind: 'app', installed: true, update: {status: 'error'}},
  ];
  let refreshed = 0, askResult = null, failNext = false;
  const ctx = vm.createContext({
    modules: {core: [], job: {running: false}, apps},
    $: () => ({}),
    setHTML() {},
    drawModuleList() {},
    toast: (msg, bad) => toasts.push({msg, bad: !!bad}),
    refresh: () => { refreshed++; },
    ask: async opts => { prompts.push(opts); return askResult; },
    alpineMigrationConfirm: async () => ({}),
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
test('deleting a library takes a typed word on top of the checkbox, for remove and clear', async () => {
  const start = script.indexOf('function libraryCheck(x)');
  const slice = script.slice(start, script.indexOf('async function toggleMod', start));
  assert.ok(start > 0);
  const media = {id: 'jellyfin', name: 'Jellyfin', storageLabel: 'Media library', storageDir: '/storage/emulated/0/Homedroid/Media', sharedWith: ['qBittorrent', 'Radarr']};
  const setup = answers => {
    const asked = [], calls = [], toasts = [];
    const ctx = vm.createContext({
      ask: async o => { asked.push(o); return answers.shift(); },
      api: (path, options) => { calls.push({path, body: options.body}); return Promise.resolve(); },
      run: async () => {}, toast: (m, bad) => toasts.push({m, bad}),
    });
    vm.runInContext(slice + '\nthis.exports = {removeMod, clearMod};', ctx);
    return {...ctx.exports, asked, calls, toasts};
  };

  // Library ticked, word typed: the second dialog names the folder and the other apps, and the word is sent.
  let s = setup([{checks: [false, true], value: ''}, {checks: [], value: 'DELETE'}]);
  await s.removeMod(media);
  assert.equal(s.asked.length, 2);
  assert.match(s.asked[1].text, /\/storage\/emulated\/0\/Homedroid\/Media/);
  assert.match(s.asked[1].text, /qBittorrent and Radarr use it too/);
  assert.equal(s.asked[1].input.placeholder, 'delete');
  assert.deepEqual(JSON.parse(JSON.stringify(s.calls)), [{path: 'modules/jellyfin/remove', body: {deleteData: true, deleteLibrary: true, confirmLibrary: 'DELETE'}}]);

  // Wrong word or cancel: nothing is sent.
  s = setup([{checks: [true, true], value: ''}, {checks: [], value: 'yes'}]);
  await s.removeMod(media);
  assert.equal(s.calls.length, 0); assert.equal(s.toasts[0].bad, true); assert.match(s.toasts[0].m, /Nothing was deleted/);
  s = setup([{checks: [true], value: ''}, null]);
  await s.clearMod(media);
  assert.equal(s.calls.length, 0);

  // Clear with the library and the word.
  s = setup([{checks: [true], value: ''}, {checks: [], value: 'delete'}]);
  await s.clearMod(media);
  assert.deepEqual(JSON.parse(JSON.stringify(s.calls)), [{path: 'modules/jellyfin/clear', body: {deleteLibrary: true, confirmLibrary: 'delete'}}]);

  // Without the library ticked there is no second step.
  s = setup([{checks: [true, false], value: ''}]);
  await s.removeMod(media);
  assert.equal(s.asked.length, 1);
  assert.deepEqual(JSON.parse(JSON.stringify(s.calls)), [{path: 'modules/jellyfin/remove', body: {deleteData: true, deleteLibrary: false}}]);
  s = setup([{checks: [false], value: ''}]);
  await s.clearMod(media);
  assert.deepEqual(JSON.parse(JSON.stringify(s.calls)), [{path: 'modules/jellyfin/clear', body: {deleteLibrary: false}}]);
});
test('Vaultwarden setup guide renders all steps and module card shows Setup guide button', () => {
  const guidesSlice = script.slice(script.indexOf('const GUIDES ='), script.indexOf('/** The address this dashboard'));
  const guideCtx = vm.createContext({
    lanIp: () => '192.168.1.20',
    tsDns: () => 'homedroid.tail1234.ts.net',
    sshPort: () => 8022,
    esc: s => String(s ?? ''),
    ext: (url, label) => `<a href="${url}">${label}</a>`,
  });
  vm.runInContext(guidesSlice + '\nthis.GUIDES = GUIDES;', guideCtx);
  const vwGuide = guideCtx.GUIDES.vaultwarden;
  assert.ok(vwGuide && vwGuide.steps.length === 6);
  const combined = vwGuide.steps.map(s => `${s.title}\n${s.html()}`).join('\n');
  assert.match(combined, /HTTPS/);
  assert.match(combined, /Cloudflare Tunnel/);
  assert.match(combined, /Cloudflare Access/);
  assert.match(combined, /Allow new signups/);
  // Routes now live in Settings and are re-applied by Homedroid: the manual Serve command and
  // its "re-run after a restart" workaround are gone (issue #120).
  assert.doesNotMatch(combined, /tailscale serve --bg/);
  assert.doesNotMatch(combined, /After a restart, re-run/);
  assert.match(combined, /App HTTPS addresses/);
  assert.match(combined, /<b>Tailnet<\/b> \(or <b>Public<\/b>/);
  assert.match(combined, /re-applies it after every restart, update and settings change/);
  assert.match(combined, /caddy reverse-proxy --from https:\/\/127\.0\.0\.1:8443 --to http:\/\/127\.0\.0\.1:8000 --internal-certs --disable-redirects/);
  assert.match(combined, /ssh -L 8443:127\.0\.0\.1:8443/);
  assert.match(combined, /ws:\/\//);
  assert.match(combined, /cat \/var\/lib\/vaultwarden\/\.admin-token/);
  assert.match(combined, /homedroid\.tail1234\.ts\.net:8000/);
  assert.match(combined, /\/admin/);
  assert.match(combined, /Self-hosted/);

  const modSlice = script.slice(script.indexOf('// ---- Modules'), script.indexOf('const findMod ='));
  const modCtx = vm.createContext({
    esc: s => String(s ?? ''),
    icon: name => `<i-${name}/>`,
    badge: st => `<badge>${st}</badge>`,
    appUrl: p => `http://host:${p}`,
    GUIDES: guideCtx.GUIDES,
    tailscaleInfo: () => '',
    setHTML() {},
    renderJob() {},
    $: () => ({}),
    api: async () => ({}),
    node: null,
  });
  vm.runInContext(modSlice + '\nthis.exports = {modCard, setModules: m => { modules = m; }};', modCtx);
  const vwApp = {id: 'vaultwarden', name: 'Vaultwarden', description: 'desc', port: 8000, openable: false, kind: 'app', installed: true, enabled: true, state: 'running', update: {status: 'current'}};
  const jfApp = {id: 'jellyfin', name: 'Jellyfin', description: 'desc', port: 8096, openable: true, kind: 'app', installed: true, enabled: true, state: 'running', update: {status: 'current'}};
  modCtx.exports.setModules({job: {running: false}, core: [], apps: [vwApp, jfApp]});
  const card = modCtx.exports.modCard(vwApp);
  assert.match(card, /data-act="guide" data-id="vaultwarden"/);
  assert.match(card, /Setup guide/);
  assert.doesNotMatch(card, />.*Open</);
  assert.match(modCtx.exports.modCard(jfApp), />.*Open</);
});
test('pending loginSetup shows Set up login, hides Open on both LAN and loopback, localizes copy, and submits setup-login', async () => {
  const modSlice = script.slice(script.indexOf('// ---- Modules'), script.indexOf('const findMod ='));
  const servicesSlice = script.slice(script.indexOf('function paintServices('), script.indexOf('function metricOf('));
  let hostBase = 'http://192.168.1.50';
  const makeCtx = (lang = 'en-US') => {
    const htmlCalls = new Map();
    const ctx = vm.createContext({
      esc: s => String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c])),
      icon: name => `<i-${name}/>`,
      badge: st => `<badge>${st}</badge>`,
      appUrl: p => `${hostBase}:${p}`,
      GUIDES: {},
      tailscaleInfo: () => '',
      setHTML(el, markup) { htmlCalls.set(el, markup); },
      renderJob() {},
      $: selector => selector,
      api: async () => ({}),
      node: null,
      navigator: {language: lang},
    });
    vm.runInContext(
      modSlice + '\n' + servicesSlice + '\nthis.exports = {modCard, paintServices, setModules: m => { modules = m; }};',
      ctx,
    );
    ctx.exports.htmlCalls = htmlCalls;
    return ctx;
  };
  const ctx = makeCtx('en-US');
  const absPending = {
    id: 'audiobookshelf', name: 'Audiobookshelf', description: 'desc', port: 13378, openable: true,
    kind: 'app', installed: true, enabled: true, state: 'running', services: ['audiobookshelf-server'],
    notice: 'First-run setup required — port 13378 stays closed until you set up the admin login in Homedroid.',
    resources: {ram: '115–125 MB', cpu: 'low', note: 'Direct playback uses little CPU.'},
    loginSetup: {pending: true, localOnly: true}, update: {status: 'current'},
  };
  ctx.exports.setModules({job: {running: false}, core: [], apps: [absPending]});

  // Remote LAN URL: Set up login shown, Open hidden in both Modules and Overview Services
  const remoteCard = ctx.exports.modCard(absPending);
  assert.match(remoteCard, /data-act="setupAppLogin" data-id="audiobookshelf"/);
  assert.match(remoteCard, /Set up login/);
  assert.doesNotMatch(remoteCard, /target="_blank"[^>]*>.*Open<\/a>/);
  ctx.exports.paintServices('#ov', {
    modules: {core: [], apps: [absPending]},
    deploys: [],
    services: [{name: 'audiobookshelf-server', state: 'running', restarts: 0}],
  });
  assert.doesNotMatch(ctx.exports.htmlCalls.get('#ovServices'), /192\.168\.1\.50:13378/);

  // Local loopback URL: Open STILL hidden because TCP port stays closed on 127.0.0.1 too
  hostBase = 'http://127.0.0.1';
  const localCard = ctx.exports.modCard(absPending);
  assert.match(localCard, /data-act="setupAppLogin" data-id="audiobookshelf"/);
  assert.doesNotMatch(localCard, /http:\/\/127\.0\.0\.1:13378/);
  assert.doesNotMatch(localCard, /target="_blank"[^>]*>.*Open<\/a>/);
  ctx.exports.paintServices('#ov', {
    modules: {core: [], apps: [absPending]},
    deploys: [],
    services: [{name: 'audiobookshelf-server', state: 'running', restarts: 0}],
  });
  assert.doesNotMatch(ctx.exports.htmlCalls.get('#ovServices'), /127\.0\.0\.1:13378/);

  // Configured (no loginSetup): Open restored on LAN and Overview Services, Set up login hidden
  hostBase = 'http://192.168.1.50';
  const absConfigured = {...absPending, loginSetup: null};
  ctx.exports.setModules({job: {running: false}, core: [], apps: [absConfigured]});
  const lanCard = ctx.exports.modCard(absConfigured);
  assert.doesNotMatch(lanCard, /data-act="setupAppLogin"/);
  assert.match(lanCard, /http:\/\/192\.168\.1\.50:13378/);
  assert.match(lanCard, /Open<\/a>/);
  ctx.exports.paintServices('#ov', {
    modules: {core: [], apps: [absConfigured]},
    deploys: [],
    services: [{name: 'audiobookshelf-server', state: 'running', restarts: 0}],
  });
  assert.match(ctx.exports.htmlCalls.get('#ovServices'), /http:\/\/192\.168\.1\.50:13378/);

  // PT-BR card & appLoginDialog copy + cleanup
  const ptCtx = makeCtx('pt-BR');
  ptCtx.exports.setModules({job: {running: false}, core: [], apps: [absPending]});
  const ptCard = ptCtx.exports.modCard(absPending);
  assert.match(ptCard, /Ouça audiolivros e podcasts/);
  assert.match(ptCard, /A reprodução direta usa pouca CPU/);
  assert.match(ptCard, /a porta 13378 fica fechada/);
  assert.match(ptCard, /Configurar login/);

  const dlgSlice = script.slice(script.indexOf('function appLoginDialog(x)'), script.indexOf('async function setupAppLogin(b)'));
  const form = {
    innerHTML: '',
    elements: {
      username: {value: '  admin  ', focus() { this.focused = true; }},
      password: {value: 'correct-horse'},
      confirmPassword: {value: 'correct-horse'},
    },
    replaceChildren() { this.innerHTML = ''; },
  };
  const dialog = {returnValue: '', showModal() { this.open = true; }};
  const dlgCtx = vm.createContext({
    esc: s => String(s ?? ''),
    navigator: {language: 'pt-BR'},
    $: selector => selector === '#modal' ? dialog : form,
  });
  vm.runInContext(modSlice + '\n' + dlgSlice + '\nthis.appLoginDialog = appLoginDialog;', dlgCtx);
  const dlgPromise = dlgCtx.appLoginDialog(absPending);
  assert.equal(dialog.open, true);
  assert.match(form.innerHTML, /Configurar login do Audiobookshelf/);
  assert.match(form.innerHTML, /A porta 13378 fica fechada/);
  assert.match(form.innerHTML, /Usuário/);
  assert.match(form.innerHTML, /Confirmar senha/);
  assert.match(form.innerHTML, /Criar login/);
  dialog.returnValue = 'ok';
  dialog.onclose();
  assert.deepEqual(JSON.parse(JSON.stringify(await dlgPromise)), {
    username: 'admin',
    password: 'correct-horse',
    confirmPassword: 'correct-horse',
  });
  assert.equal(form.innerHTML, '', 'modal DOM must be cleared after dialog closes');

  // Action handler setupAppLogin validates, pins target node, posts to setup-login, and distinguishes readiness
  const fnStart = script.indexOf('async function setupAppLogin(b)');
  const fnEnd = script.indexOf('// ---- Tailscale', fnStart);
  const setupSlice = script.slice(fnStart, fnEnd);
  const calls = [], toasts = [];
  let dialogAnswer = null, failApi = false, refreshed = 0, apiReply = {ok: true, configured: true, exposedToLan: true, ready: true};
  const actCtx = vm.createContext({
    esc: s => String(s ?? ''),
    icon: name => `<i-${name}/>`,
    badge: st => `<badge>${st}</badge>`,
    appUrl: p => `http://host:${p}`,
    GUIDES: {},
    tailscaleInfo: () => '',
    setHTML() {},
    renderJob() {},
    $: () => ({}),
    navigator: {language: 'en-US'},
    node: 'peer-1',
    findMod: id => id === 'audiobookshelf' ? absPending : null,
    toast: (msg, bad) => toasts.push({msg, bad: !!bad}),
    refresh: () => { refreshed++; },
    api: async (path, options) => {
      calls.push({path, options});
      if (failApi) throw new Error('Setup failed');
      return apiReply;
    },
  });
  vm.runInContext(
    modSlice + '\n' + setupSlice + '\nthis.setupAppLogin = setupAppLogin;',
    actCtx,
  );
  actCtx.appLoginDialog = async () => {
    // Simulate cluster polling switching selected phone back to local while modal is open.
    actCtx.node = null;
    return dialogAnswer;
  };

  const btn = {dataset: {id: 'audiobookshelf'}, disabled: false};
  dialogAnswer = {username: 'admin', password: 'pw1', confirmPassword: 'pw2'};
  await actCtx.setupAppLogin(btn);
  assert.equal(calls.length, 0);
  assert.equal(toasts[0].bad, true);

  actCtx.node = 'peer-1';
  dialogAnswer = {username: 'admin', password: 'correct-horse', confirmPassword: 'correct-horse'};
  await actCtx.setupAppLogin(btn);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].path, 'modules/audiobookshelf/setup-login');
  assert.equal(calls[0].options.method, 'POST');
  assert.equal(calls[0].options.at, 'peer-1', 'must submit to the peer that opened the dialog');
  assert.deepEqual(JSON.parse(JSON.stringify(calls[0].options.body)), dialogAnswer);
  assert.equal(btn.disabled, false);
  assert.equal(refreshed, 1);
  assert.equal(toasts[1].bad, false);
  assert.match(toasts[1].msg, /opening on your network/);

  // When LAN readiness is not confirmed yet, toast does not claim network opening
  apiReply = {ok: true, configured: false, exposedToLan: false, ready: false};
  await actCtx.setupAppLogin(btn);
  assert.equal(calls[1].options.at, null);
  assert.equal(toasts[2].bad, false);
  assert.match(toasts[2].msg, /waiting for network restart/);

  failApi = true;
  await actCtx.setupAppLogin(btn);
  assert.equal(btn.disabled, false);
  assert.equal(refreshed, 3);
  assert.equal(toasts[3].bad, true);
});
test('Tailscale settings list every installed app and save each app route', async () => {
  const start = script.indexOf('// ---- Tailscale');
  const end = script.indexOf('// ---- Setup guides', start);
  const elements = {
    hostname: {value: '', oninput: null, focus() { this.focused = true; }}, authKey: {value: ''}, loginServer: {value: ''}, clearAuthKey: {checked: false},
    serve: {value: 'tailnet'}, exitNode: {checked: false}, routes: {value: ''}, tags: {value: ''}, proxy: {checked: false},
    route_vaultwarden: {value: 'tailnet'}, route_jellyfin: {value: 'off'}, route_filex: {value: 'funnel'},
  };
  const form = {innerHTML: '', elements, textContent: ''};
  const dialog = {returnValue: '', showModal() { this.open = true; }};
  const apps = [
    {id: 'vaultwarden', name: 'Vaultwarden', installed: true, port: 8000},
    {id: 'jellyfin', name: 'Jellyfin', installed: true, port: 8096},
    {id: 'filex', name: 'Filex', installed: true, port: 8080},
    {id: 'immich', name: 'Immich', installed: false, port: 2283},
    {id: 'camera', name: 'IPCam', installed: true, port: 0},
  ];
  const tailscale = {hostname: 'homedroid', loginServer: 'https://hs.example.com', hasAuthKey: false, exitNode: false, routes: '', tags: '', serve: 'tailnet',
    proxy: false, proxyPort: 1055, appRoutes: {vaultwarden: 'tailnet', filex: 'funnel'}};
  const ctx = vm.createContext({
    esc: s => String(s ?? ''), icon: name => `<i-${name}/>`, navigator: {language: 'en-US'},
    moduleConnectionLocale: () => 'en',
    findMod: id => id === 'tailscale' ? {id, tailscale} : null,
    modules: {core: [], apps},
    $: selector => selector === '#modal' ? dialog : form,
  });
  vm.runInContext(script.slice(start, end) + '\nthis.tailscaleDialog = tailscaleDialog;', ctx);
  const body = ctx.tailscaleDialog(false);
  // One row per installed app that has a port, with the saved mode preselected.
  assert.match(form.innerHTML, /App HTTPS addresses/);
  assert.match(form.innerHTML, /<select name="route_vaultwarden"><option value="off">Off<\/option><option value="tailnet" selected>Tailnet<\/option>/);
  assert.match(form.innerHTML, /<select name="route_filex"><option value="off">Off<\/option><option value="tailnet">Tailnet<\/option><option value="funnel" selected>Public \(Funnel\)<\/option>/);
  assert.match(form.innerHTML, /<select name="route_jellyfin"><option value="off" selected>Off<\/option>/);
  assert.doesNotMatch(form.innerHTML, /route_immich/, 'a route needs an installed app');
  assert.doesNotMatch(form.innerHTML, /route_camera/, 'a route needs an app with a port');
  assert.match(form.innerHTML, /Homedroid restores these routes after every restart and update/);
  // The optional login server (Headscale) is shown with its re-login warning and its saved value.
  assert.match(form.innerHTML, /<input name="loginServer" type="url" maxlength="255"/);
  assert.match(form.innerHTML, /Login server \(optional\)/);
  assert.match(form.innerHTML, /signs this phone out of the old server, so you need to log in again/);
  assert.equal(elements.loginServer.value, 'https://hs.example.com');
  elements.loginServer.value = '  https://hs2.example.com ';
  dialog.returnValue = 'ok';
  dialog.onclose();
  // "off" is sent too, so switching a route off is saved like switching one on.
  const sent = await body;
  assert.deepEqual(JSON.parse(JSON.stringify(sent.appRoutes)), {vaultwarden: 'tailnet', jellyfin: 'off', filex: 'funnel'});
  assert.equal(sent.loginServer, 'https://hs2.example.com', 'the login server is sent trimmed');
});

test('the Tailscale card links each app route and warns about port conflicts', () => {
  const start = script.indexOf('// ---- Tailscale');
  const end = script.indexOf('// ---- Setup guides', start);
  const ctx = vm.createContext({
    esc: s => String(s ?? ''), icon: name => `<i-${name}/>`, navigator: {language: 'en-US'},
    moduleConnectionLocale: () => 'en',
    findMod: id => ({id, name: {vaultwarden: 'Vaultwarden', filex: 'Filex'}[id] || id}),
  });
  vm.runInContext(script.slice(start, end) + '\nthis.tailscaleInfo = tailscaleInfo;', ctx);
  const card = ctx.tailscaleInfo({serve: 'tailnet', status: {state: 'Running', dnsName: 'homedroid.tail1234.ts.net',
    ips: ['100.101.102.103'], peers: 1, peersOnline: 1, serveUrl: 'https://homedroid.tail1234.ts.net',
    routes: [{app: 'vaultwarden', mode: 'tailnet', port: 8000, listen: 8000}, {app: 'filex', mode: 'funnel', port: 8080, listen: 8443}],
    serveWarnings: ['filex, immich both use port 8443']}});
  assert.match(card, /href="https:\/\/homedroid\.tail1234\.ts\.net:8000"/);
  assert.match(card, /Vaultwarden Tailnet/);
  assert.match(card, /href="https:\/\/homedroid\.tail1234\.ts\.net:8443"/);
  assert.match(card, /Filex Public/);
  assert.match(card, /Two routes share one address: filex, immich both use port 8443/);
  const quiet = ctx.tailscaleInfo({serve: 'tailnet', status: {state: 'Running', dnsName: 'homedroid.tail1234.ts.net',
    ips: [], peers: 0, peersOnline: 0, routes: [], serveWarnings: []}});
  assert.doesNotMatch(quiet, /Two routes share one address/);
});

test('the app route copy is translated for every dashboard locale', () => {
  const start = script.indexOf('const tailscaleServeCopy =');
  const end = script.indexOf('function tailscaleInfo', start);
  const ctx = vm.createContext({});
  vm.runInContext(script.slice(start, end) + '\nthis.copy = tailscaleServeCopy;', ctx);
  const en = ctx.copy.en;
  for (const locale of ['pt-BR', 'ar', 'ru', 'de']) {
    assert.deepEqual(Object.keys(ctx.copy[locale]).sort(), Object.keys(en).sort(), `${locale} keys must match English`);
    for (const [key, value] of Object.entries(ctx.copy[locale])) {
      assert.ok(value.trim().length > 0, `${locale}.${key} is empty`);
      assert.equal(value.includes('%1'), en[key].includes('%1'), `${locale}.${key} must keep the placeholder`);
    }
    // Product wording stays, everything the user reads is translated.
    for (const key of ['appRoutes', 'appRoutesHint', 'optOff', 'optFunnel', 'conflict', 'loginServer', 'loginServerHint']) {
      assert.notEqual(ctx.copy[locale][key], en[key], `${locale}.${key} is still English`);
    }
  }
});

test('turning an app Public asks first, in the dashboard language, and the hint warns about it', async () => {
  const start = script.indexOf('// ---- Tailscale');
  const end = script.indexOf('// ---- Setup guides', start);
  const asked = [];
  let language = 'en';
  const tailscale = {appRoutes: {jellyfin: 'funnel', filex: 'tailnet'}};
  const ctx = vm.createContext({
    esc: s => String(s ?? ''), icon: name => `<i-${name}/>`,
    moduleConnectionLocale: () => language,
    findMod: id => id === 'tailscale' ? {id, tailscale} : {id, name: {filex: 'Filex', immich: 'Immich'}[id]},
    ask: async options => { asked.push(options); return {}; },
  });
  vm.runInContext(script.slice(start, end) + '\nthis.confirm = confirmPublicRoutes; this.copy = tailscaleServeCopy;', ctx);
  for (const locale of ['en', 'pt-BR', 'ar', 'ru', 'de']) assert.match(ctx.copy[locale].appRoutesHint, locale === 'en' ? /anyone on the internet/ : /\S/, locale);
  assert.match(ctx.copy.en.appRoutesHint, /Only choose it for apps with their own login/);
  // Already Public (jellyfin), switched off, or only Tailnet: no prompt.
  assert.equal(await ctx.confirm({appRoutes: {jellyfin: 'funnel', filex: 'tailnet', immich: 'off'}}), true);
  assert.equal(asked.length, 0);
  assert.equal(await ctx.confirm({appRoutes: {jellyfin: 'funnel', filex: 'funnel', immich: 'funnel'}}), true);
  assert.equal(asked.length, 1);
  assert.match(asked[0].text, /Filex, Immich/);
  assert.equal(asked[0].danger, true);
  language = 'pt-BR';
  await ctx.confirm({appRoutes: {filex: 'funnel'}});
  assert.equal(asked[1].confirm, 'Tornar público');
  assert.equal(asked[1].locale, 'pt-BR');
  vm.runInContext('ask = async () => null', ctx);
  assert.equal(await ctx.confirm({appRoutes: {filex: 'funnel'}}), false, 'cancelling must stop the save');
});


// Direct links: /ai, /files, … open one menu alone, and a long-press copies the link.
const soloStart = script.indexOf('const SOLO_TABS'), soloEnd = script.indexOf('async function refresh()', soloStart);
assert.ok(soloStart > 0 && soloEnd > soloStart, 'the routing section markers must stay');
const soloSlice = script.slice(soloStart, soloEnd);
// The nav's own data-tab values in page order; comments inside the nav list a spare slot.
const NAV_TABS = [...html.slice(html.indexOf('<nav class="nav"'), html.indexOf('</nav>'))
  .replace(/<!--[^]*?-->/g, '').matchAll(/data-tab="([a-z-]+)"/g)].map(m => m[1]);
function soloContext({pathname = '/', hash = '', hidden = [], language = 'en'} = {}) {
  const links = NAV_TABS.map(id => ({dataset: {tab: id}, getAttribute: () => '#' + id,
    classList: {contains: name => name === 'hidden' && hidden.includes(id)},
    setAttribute(name, value) { this[name] = value; }, removeAttribute(name) { delete this[name]; }}));
  const views = NAV_TABS.map(id => {
    const view = {dataset: {view: id}};
    view.classList = {toggle: (name, on) => { view.hidden = on; }};
    return view;
  });
  const menus = [], copied = [], opened = [], prevented = [], listeners = {}, docEl = {dataset: {}};
  let refreshes = 0;
  const context = {
    document: {documentElement: docEl, title: '', addEventListener: (name, fn) => { listeners[name] = fn; }},
    location: {pathname, hash, origin: 'http://phone.local:8800'},
    addEventListener: (name, fn) => { listeners[name] = fn; },
    $$: selector => selector === '.nav a[data-tab]' || selector === '[data-tab]' ? links : selector === '[data-view]' ? views : [],
    $: () => ({textContent: '', scrollIntoView() {}, classList: {add() {}, remove() {}}}),
    setSidebar() {}, stopListening() {}, closeLive() {}, stopWall() {}, closeMenu() {}, markDock() {},
    dashTitle: () => 'Pixel 6', refresh() { refreshes++; },
    settingsLoaded: false, settingsDirty: new Map(), files: {root: '/', path: ''},
    openMenu: (anchor, items) => menus.push({anchor, items}),
    copyText: (text, what) => copied.push({text, what}),
    window: {open: (...args) => opened.push(args)},
    moduleConnectionLocale: () => language,
  };
  vm.runInContext(`${soloSlice}\nthis.solo = {soloTab, route, tabForPath, tab: () => tab};`, vm.createContext(context));
  return {...context.solo, hide: id => hidden.push(id), dataset: docEl.dataset, menus, copied, opened, prevented, views, location: context.location,
    refreshes: () => refreshes, link: id => links.find(a => a.dataset.tab === id),
    contextmenu(e) { listeners.contextmenu(e); },
  };
}
test('a direct-link path opens that menu alone and pins it against hash changes', () => {
  const t = soloContext({pathname: '/ai', hash: '#files'});
  assert.equal(t.dataset.solo, 'ai');
  assert.equal(t.soloTab, 'ai');
  t.route();
  assert.equal(t.tab(), 'ai', 'the hash must not win over the pinned menu');
  assert.equal(t.refreshes(), 1);
  assert.equal(t.views.find(v => v.dataset.view === 'ai').hidden, false);
  assert.equal(t.views.find(v => v.dataset.view === 'files').hidden, true);
  t.location.hash = '#settings';
  t.route();
  assert.equal(t.tab(), 'ai', 'hash changes must not leave the pinned menu');
});
test('only real menu paths go solo: /mcp, the root page and unknown paths keep hash routing', () => {
  const root = soloContext({pathname: '/'});
  assert.equal(root.dataset.solo, undefined);
  assert.equal(root.soloTab, null);
  root.location.hash = '#files';
  root.route();
  assert.equal(root.tab(), 'files');
  for (const pathname of ['/mcp', '/mcp/', '/index.html', '/nope', '/ai//', '/api/status']) {
    const t = soloContext({pathname});
    assert.equal(t.dataset.solo, undefined, pathname);
    t.location.hash = '#deploys';
    t.route();
    assert.equal(t.tab(), 'deploys', pathname);
  }
  const slash = soloContext({pathname: '/files/'});
  assert.equal(slash.dataset.solo, 'files', 'one trailing slash is tolerated');
  assert.deepEqual(NAV_TABS.filter(id => soloContext({pathname: `/${id}`}).soloTab !== id), ['mcp']);
});
test('right-click or long-press on a menu item copies its direct link', () => {
  const t = soloContext({pathname: '/'});
  const press = link => t.contextmenu({target: {closest: () => link}, preventDefault: () => t.prevented.push(true)});
  press(t.link('ai'));
  assert.equal(t.prevented.length, 1);
  assert.equal(t.menus.length, 1);
  assert.deepEqual([...t.menus[0].items].map(i => i.label), ['Open in new tab', 'Copy direct link']);
  t.menus[0].items[1].run();
  assert.deepEqual([...t.copied], [{text: 'http://phone.local:8800/ai', what: 'Direct link copied'}]);
  t.menus[0].items[0].run();
  assert.deepEqual([...t.opened[0]], ['http://phone.local:8800/ai', '_blank', 'noopener,noreferrer']);
  // /mcp is the MCP endpoint, not a dashboard page: no browser menu there.
  press(t.link('mcp'));
  assert.equal(t.prevented.length, 1);
  assert.equal(t.menus.length, 1);
});

test('a hidden menu drops direct-link mode so the dashboard is not left empty', () => {
  const t = soloContext({pathname: '/wol', hidden: ['wol']});
  assert.equal(t.dataset.solo, 'wol');
  t.route(); // first route: the module switches are not loaded yet
  assert.equal(t.dataset.solo, 'wol');
  t.location.hash = '#modules';
  t.route();
  assert.equal(t.dataset.solo, undefined);
  assert.equal(t.tab(), 'modules', 'the redirect hash now wins');
  const shown = soloContext({pathname: '/camera'});
  shown.route(); shown.route();
  assert.equal(shown.dataset.solo, 'camera');
});
test('direct-link paths tolerate percent-encoding', () => {
  assert.equal(soloContext({pathname: '/%61i'}).soloTab, 'ai');
  assert.equal(soloContext({pathname: '/files%2Fx'}).soloTab, null);
  assert.equal(soloContext({pathname: '/%E0%A4%A'}).soloTab, null, 'a malformed escape must not throw');
});
test('direct-link copy has the same keys in English, Portuguese, Arabic and Russian, and the menu uses it', () => {
  const catalogue = vm.runInContext(`${soloSlice.slice(soloSlice.indexOf('const directLinkCopy'), soloSlice.indexOf('const directLinkText'))}\ndirectLinkCopy`, vm.createContext({}));
  const keys = Object.keys(catalogue.en).sort();
  assert.deepEqual(Object.keys(catalogue).sort(), ['ar', 'de', 'en', 'pt-BR', 'ru']);
  for (const lang of ['pt-BR', 'ar', 'ru', 'de']) assert.deepEqual(Object.keys(catalogue[lang]).sort(), keys, lang);
  const t = soloContext({pathname: '/', language: 'pt-BR'});
  t.contextmenu({target: {closest: () => t.link('ai')}, preventDefault() {}});
  assert.deepEqual([...t.menus[0].items].map(i => i.label), ['Abrir em nova guia', 'Copiar link direto']);
  t.menus[0].items[1].run();
  assert.equal(t.copied[0].what, 'Link direto copiado');
});

test('the dashboard nav, its direct links and DirectLinksCore.kt list the same menus', () => {
  const core = fs.readFileSync('app/src/main/java/dev/homedroid/DirectLinksCore.kt', 'utf8');
  const from = core.indexOf('val TABS = setOf('), to = core.indexOf(')', from);
  const tabs = [...core.slice(from, to).matchAll(/"([a-z-]+)"/g)].map(m => m[1]);
  assert.deepEqual([...tabs].sort(), NAV_TABS.filter(id => id !== 'mcp').sort());
});

test('aria2 omits the Open button in Modules and Overview Services while keeping Port 6800', () => {
  const modSlice = script.slice(script.indexOf('// ---- Modules'), script.indexOf('const findMod ='));
  const svcSlice = script.slice(script.indexOf('function paintServices('), script.indexOf('function metricOf('));
  const rendered = {};
  const ctx = vm.createContext({
    esc: s => String(s ?? ''),
    icon: name => `<i-${name}/>`,
    badge: st => `<badge>${st}</badge>`,
    appUrl: p => `http://host:${p}`,
    GUIDES: {},
    tailscaleInfo: () => '',
    setHTML: (el, markup) => { rendered[el] = markup; },
    renderJob() {},
    $: sel => sel,
    api: async () => ({}),
    node: null,
  });
  vm.runInContext(
    `${modSlice}\n${svcSlice}\nthis.exports = {modCard, paintServices, setModules: m => { modules = m; }};`,
    ctx,
  );
  const aria2App = {
    id: 'aria2', name: 'aria2', description: 'Lightweight torrent client', port: 6800, openable: false,
    kind: 'app', installed: true, enabled: true, state: 'running', update: {status: 'current'},
  };
  const jfApp = {
    id: 'jellyfin', name: 'Jellyfin', description: 'desc', port: 8096, openable: true,
    kind: 'app', installed: true, enabled: true, state: 'running', update: {status: 'current'},
  };
  ctx.exports.setModules({job: {running: false}, core: [], apps: [aria2App, jfApp]});
  const card = ctx.exports.modCard(aria2App);
  assert.match(card, /Port 6800/);
  assert.doesNotMatch(card, />.*Open</);
  assert.doesNotMatch(card, /http:\/\/host:6800/);

  ctx.exports.paintServices('#overview', {
    modules: {core: [], apps: [aria2App, jfApp]},
    deploys: [],
    services: [
      {name: 'aria2', state: 'running', restarts: 0},
      {name: 'jellyfin', state: 'running', restarts: 0},
    ],
  });
  const svcHtml = rendered['#ovServices'];
  assert.match(svcHtml, /data-act="logs" data-svc="aria2"/);
  assert.match(svcHtml, /data-act="restartSvc" data-svc="aria2"/);
  assert.doesNotMatch(svcHtml, /title="Open :6800"/);
  assert.doesNotMatch(svcHtml, /http:\/\/host:6800/);
  assert.match(svcHtml, /title="Open :8096"/);
});

test('stopping module state renders warning badge styling and hides Open and Setup login', () => {
  assert.match(html, /\.badge\.stopping\b/);
  assert.match(html, /\.badge\.stopping::before\b/);
  assert.match(html, /\.dot\.stopping\b/);

  const badgeSlice = script.slice(script.indexOf('function badge('), script.indexOf('// ---- Overview'));
  const modSlice = script.slice(script.indexOf('// ---- Modules'), script.indexOf('const findMod ='));
  const ctx = vm.createContext({
    esc: s => String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c])),
    icon: name => `<i-${name}/>`,
    appUrl: p => `http://host:${p}`,
    GUIDES: {},
    tailscaleInfo: () => '',
    setHTML() {},
    renderJob() {},
    $: () => ({}),
    api: async () => ({}),
    node: null,
  });
  vm.runInContext(`${badgeSlice}\n${modSlice}\nthis.exports = {badge, modCard, setModules: m => { modules = m; }};`, ctx);

  for (const enabled of [true, false]) {
    const app = {
      id: 'audiobookshelf',
      name: 'Audiobookshelf',
      description: 'Audiobook and podcast server',
      port: 13378,
      openable: true,
      kind: 'app',
      installed: true,
      enabled,
      state: 'stopping',
      restarts: 0,
      loginSetup: {pending: true, localOnly: true},
      update: {status: 'current'},
    };
    ctx.exports.setModules({job: {running: false}, core: [], apps: [app]});
    const card = ctx.exports.modCard(app);
    assert.match(card, /<span class="badge stopping">stopping<\/span>/);
    assert.doesNotMatch(card, />off<\/span>/);
    assert.doesNotMatch(card, /Open<\/a>/);
    assert.doesNotMatch(card, /data-act="setupAppLogin"/);
  }
});
test('the AI page says why models cannot run on this phone', async () => {
  const start = script.indexOf('async function renderAi()');
  const fn = script.slice(start, script.indexOf('function renderAiCloud(s)', start));
  const toggle = {toggle() {}}, field = () => ({value: '', closest: () => ({classList: toggle})});
  const notice = async localUnsupported => {
    const html = {};
    const s = {enabled: true, models: [], files: [], localSupported: false, localUnsupported, runtimeInstalled: false, devices: [],
      benchmark: null, effectiveThreads: 4, cores: 4, modelsDirs: [], localState: 'stopped', download: null};
    const ctx = vm.createContext({
      $: sel => ({sel, dataset: {}, classList: toggle, elements: new Proxy({}, {get: field})}),
      setHTML: (e, v) => { html[e.sel] = v; return true; },
      api: async p => p === 'ai' ? s : {}, aiLoad() {}, aiState: {}, renderRoutines() {}, aiWhere() {}, stored() {},
      bytes: String, esc: String, icon: () => '', renderAiCloud() {},
    });
    vm.runInContext(fn, ctx);
    await vm.runInContext('renderAi()', ctx);
    return html['#aiLocalStatus'];
  };
  assert.match(await notice('android'), /need Android 10 or newer/);
  assert.match(await notice('cpu'), /can't run on this phone's CPU/);
});

test('the Tailscale card warns when another VPN app holds a tailnet address, in every dashboard language', () => {
  const start = script.indexOf('// ---- Tailscale');
  const end = script.indexOf('// ---- Setup guides', start);
  const make = locale => {
    const ctx = vm.createContext({
      esc: s => String(s ?? ''), icon: name => `<i-${name}/>`, navigator: {language: locale},
      moduleConnectionLocale: () => locale, findMod: id => ({id, name: id}),
    });
    vm.runInContext(script.slice(start, end) + '\nthis.tailscaleInfo = tailscaleInfo;', ctx);
    return ctx.tailscaleInfo;
  };
  const out = make('en')({status: {state: 'NeedsLogin', authUrl: '', vpnConflict: {address: '100.90.80.70', key: 'conflictLoggedOut'}}});
  assert.match(out, /Another VPN app on this phone \(probably the Tailscale app\) is using tailnet address 100\.90\.80\.70/);
  assert.match(out, /sign in to Homedroid's Tailscale module/);
  const loggedIn = make('en')({status: {state: 'Running', ips: ['100.101.102.103'], peers: 0, peersOnline: 0, vpnConflict: {address: '100.90.80.70', key: 'conflictLoggedIn'}}});
  assert.match(loggedIn, /only reachable at Homedroid's own Tailscale address/);
  assert.doesNotMatch(make('en')({status: {state: 'Running', ips: [], peers: 0, peersOnline: 0}}), /Another VPN app/);
  for (const [locale, word] of [['pt-BR', 'Outro app de VPN'], ['ar', 'تطبيق VPN آخر'], ['ru', 'Другое VPN-приложение']]) {
    const html = make(locale)({status: {state: 'Running', ips: [], peers: 0, peersOnline: 0, vpnConflict: {address: '100.90.80.70', key: 'conflictLoggedIn'}}});
    assert.ok(html.includes(word) && html.includes('100.90.80.70'), locale);
  }
});

test('the first apk update that moves Alpine asks first, names the big jumps and sends the confirm flag only once agreed', async () => {
  const slice = script.slice(script.indexOf('const ALPINE_MIGRATION_COPY ='), script.indexOf('function appLoginText()'));
  const methods = script.slice(script.indexOf('  async updateMod(b)'), script.indexOf('\n  retry:'))
    + script.slice(script.indexOf('  async updateAllMods(b)'), script.indexOf('\n  toggleMod,'));
  const setup = (language, migration, answers) => {
    const calls = [], prompts = [];
    const apps = [
      {id: 'adguard', name: 'AdGuard Home', installed: true, update: {status: 'outdated'}},
      {id: 'mosquitto', name: 'Mosquitto', installed: true, update: {status: 'outdated'}},
    ];
    const ctx = vm.createContext({
      navigator: {language}, esc: s => String(s).replaceAll('<', '&lt;'), modules: {core: [], job: {running: false}, apps, alpineMigration: migration},
      moduleConnectionLocale: () => /^pt/i.test(language) ? 'pt-BR' : /^ar/i.test(language) ? 'ar' : /^ru/i.test(language) ? 'ru' : /^de/i.test(language) ? 'de' : 'en',
      findMod: id => apps.find(a => a.id === id),
      ask: async o => { prompts.push(o); return answers.shift(); },
      api: async (path, options) => { calls.push({path, body: options.body && JSON.parse(JSON.stringify(options.body))}); },
      run: async p => { await p; },
    });
    vm.runInContext(slice + `\nconst ACT = {${methods}}; this.ACT = ACT;`, ctx);
    return {ctx, calls, prompts};
  };
  const pending = {pending: true, from: '3.24', to: '3.25', apkApps: ['adguard'], jumps: ['jellyfin', 'adguard', 'ffmpeg']};

  // Cancel changes nothing: no request at all.
  let t = setup('en-US', pending, [null]);
  await t.ctx.ACT.updateMod({dataset: {id: 'adguard'}, disabled: false});
  assert.equal(t.calls.length, 0);
  assert.match(t.prompts[0].title, /Alpine Linux to 3\.25/);
  assert.match(t.prompts[0].text, /upgrades every installed Alpine package/);
  assert.match(t.prompts[0].html, /Jellyfin 10\.11 → 12\.3 migrates its database and cannot be rolled back/);
  assert.match(t.prompts[0].html, /AdGuard Home 0\.107 → 1\.0/);
  assert.match(t.prompts[0].html, /ffmpeg gets a major update/);
  assert.match(t.prompts[0].html, /Back up first/);

  // Agreeing sends the flag.
  t = setup('en-US', pending, [{checks: []}]);
  await t.ctx.ACT.updateMod({dataset: {id: 'adguard'}, disabled: false});
  assert.deepEqual(t.calls, [{path: 'modules/adguard/update', body: {confirmAlpineMigration: true}}]);

  // An app that does not use the apk upgrade is not asked about it.
  t = setup('en-US', pending, []);
  await t.ctx.ACT.updateMod({dataset: {id: 'mosquitto'}, disabled: false});
  assert.equal(t.prompts.length, 0); assert.equal(t.calls[0].body, undefined);

  // Nothing pending: no question, no flag.
  t = setup('en-US', {pending: false, to: '3.25', apkApps: [], jumps: []}, []);
  await t.ctx.ACT.updateMod({dataset: {id: 'adguard'}, disabled: false});
  assert.equal(t.prompts.length, 0); assert.equal(t.calls[0].body, undefined);

  // Update all: the usual question, then the migration one; cancelling the second sends nothing.
  t = setup('en-US', pending, [{checks: []}, null]);
  await t.ctx.ACT.updateAllMods({disabled: false});
  assert.equal(t.prompts.length, 2); assert.equal(t.calls.length, 0);
  t = setup('en-US', pending, [{checks: []}, {checks: []}]);
  await t.ctx.ACT.updateAllMods({disabled: false});
  assert.deepEqual(t.calls, [{path: 'modules/update-all', body: {ids: ['adguard', 'mosquitto'], confirmAlpineMigration: true}}]);

  // Only modules that are installed are named.
  t = setup('en-US', {...pending, jumps: ['adguard']}, [null]);
  await t.ctx.ACT.updateMod({dataset: {id: 'adguard'}, disabled: false});
  assert.doesNotMatch(t.prompts[0].html, /Jellyfin 10/);

  // Every locale of the module copy tables carries the whole dialog; Arabic is right to left.
  const copy = vm.runInContext('ALPINE_MIGRATION_COPY', t.ctx);
  assert.deepEqual(Object.keys(copy).sort(), ['ar', 'de', 'en', 'pt-BR', 'ru']);
  for (const [loc, c] of Object.entries(copy)) {
    assert.deepEqual(Object.keys(c).sort(), Object.keys(copy.en).sort(), loc);
    assert.deepEqual(Object.keys(c.jump).sort(), ['adguard', 'ffmpeg', 'jellyfin'], loc);
    assert.match(c.title('3.25'), /3\.25/, loc); assert.match(c.confirm('3.25'), /3\.25/, loc);
  }
  for (const [lang, loc] of [['pt-BR', 'pt-BR'], ['ar', 'ar'], ['ru-RU', 'ru']]) {
    t = setup(lang, pending, [null]);
    await t.ctx.ACT.updateMod({dataset: {id: 'adguard'}, disabled: false});
    assert.equal(t.prompts[0].locale, loc); assert.notEqual(t.prompts[0].title, copy.en.title('3.25'));
  }
});
test('start order: the card names what a module waits for, and the dialog saves only the user choices', async () => {
  const start = script.indexOf('// ---- Modules'), end = script.indexOf('const findMod =', start);
  const sStart = script.indexOf('// ---- Start order ---'), sEnd = script.indexOf('// ---- End start order ---', sStart);
  assert.ok(sStart > 0 && sEnd > sStart && end > start);
  const calls = [], toasts = [], boxes = [];
  const form = {innerHTML: '', replaceChildren() { this.innerHTML = ''; }, querySelectorAll: () => boxes.filter(b => b.checked)};
  const dialog = {showModal() { this.open = true; }};
  const apps = [
    {id: 'homeassistant', name: 'Home Assistant', kind: 'app', installed: true, startAfterCatalog: ['mosquitto'], startAfterUser: ['jellyfin']},
    {id: 'mosquitto', name: 'Mosquitto', installed: false, startAfterCatalog: [], startAfterUser: []},
    {id: 'jellyfin', name: 'Jellyfin', installed: true, startAfterCatalog: [], startAfterUser: []},
    {id: 'adguard', name: 'AdGuard', installed: true, startAfterCatalog: [], startAfterUser: ['homeassistant']},
  ];
  const ctx = vm.createContext({
    esc: s => String(s ?? '').replaceAll('<', '&lt;'), icon: () => '', badge: () => '', GUIDES: {}, navigator: {language: 'en'},
    toast: m => toasts.push(m), $: s => s === '#modal' ? dialog : form,
    api: async (path, options) => { calls.push({path, options}); return {}; },
    run: async (p, done) => { await p; toasts.push(done); },
    findMod: id => apps.find(a => a.id === id),
  });
  vm.runInContext(script.slice(start, end), ctx);
  vm.runInContext(script.slice(sStart, sEnd), ctx);
  vm.runInContext(`modules = {job: {running: false}, core: [], apps: ${JSON.stringify(apps)}}`, ctx);
  const card = vm.runInContext(`modCard(modules.apps[0])`, ctx);
  assert.match(card, /Starts after: <span class="ellipsis" translate="no">Mosquitto, Jellyfin<\/span>/);
  assert.match(card, /data-act="startOrder" data-id="homeassistant"/);
  assert.doesNotMatch(vm.runInContext(`modCard(modules.apps[2])`, ctx), /Starts after:/);
  // Rows: the catalog's choice is fixed, a module that already waits for this one is blocked, an uninstalled one is marked.
  const rows = JSON.parse(vm.runInContext(`JSON.stringify(startOrderRows(modules.apps[0], modules.apps))`, ctx));
  assert.deepEqual(rows.map(r => [r.id, r.fixed, r.blocked, r.on]), [['mosquitto', true, false, true], ['jellyfin', false, false, true], ['adguard', false, true, false]]);
  const pending = vm.runInContext(`startOrderEdit('homeassistant')`, ctx);
  assert.match(form.innerHTML, /Set by Homedroid/);
  assert.match(form.innerHTML, /Already starts after this module/);
  assert.match(form.innerHTML, /name="after" value="adguard" disabled/);
  boxes.push({value: 'mosquitto', checked: true}, {value: 'jellyfin', checked: true});
  dialog.returnValue = 'ok'; dialog.onclose();
  await pending;
  assert.equal(calls[0].path, 'modules/homeassistant/start-after');
  assert.deepEqual(JSON.parse(JSON.stringify(calls[0].options.body)), {after: ['jellyfin']}); // Mosquitto is the catalog's, not saved
  assert.deepEqual(toasts, ['Start order saved']);
  // Cancelling sends nothing.
  const cancelled = vm.runInContext(`startOrderEdit('homeassistant')`, ctx);
  dialog.returnValue = 'cancel'; dialog.onclose();
  await cancelled;
  assert.equal(calls.length, 1);
});
test('the inspector poll reads only status and services, and paints what the overview would', async () => {
  const slice = script.slice(script.indexOf('// ---- Split layout: the live inspector ----'), script.indexOf('// ---- Clocks:'));
  const status = {battery: 80, batteryTemp: 31, charging: true, ramFreeMb: 1000, ramTotalMb: 4000, storageFreeMb: 5000, storageTotalMb: 20000, metrics: {cpu: 12, cpuTemp: null}};
  const services = [{name: 'caddy', state: 'running'}, {name: '<x>', state: 'stopped'}];
  const calls = [], painted = {};
  let poll, failing = false;
  const context = vm.createContext({
    prefs: {layout: {shell: 'split'}, units: {temp: 'c'}}, authed: true, document: {hidden: false}, tab: 'modules', innerWidth: 1400,
    setInterval: fn => { poll = fn; }, $: id => id, setHTML: (id, markup) => { painted[id] = markup; }, level: () => '', formatTemp: t => `${t}°`, esc: v => String(v).replace(/</g, '&lt;'),
    api: async path => { calls.push(path); if (failing) throw new Error('offline'); return {status, services}[path]; },
  });
  vm.runInContext(slice, context);
  const flush = () => new Promise(resolve => setImmediate(resolve));
  poll(); await flush();
  assert.deepEqual(calls, ['status', 'services']);
  const polled = {...painted};
  assert.match(polled['#inspServices'], /&lt;x>/);
  context.overview = {status, services, modules: {}, deploys: []};
  vm.runInContext('paintInspector(overview)', context); // the Overview page's path
  assert.deepEqual(painted, polled);
  // A failed request leaves the last painting in place.
  failing = true; poll(); await flush();
  assert.deepEqual(painted, polled);
  // The Overview page feeds the inspector itself.
  calls.length = 0; context.tab = 'overview'; poll(); await flush();
  assert.deepEqual(calls, []);
});
