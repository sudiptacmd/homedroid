'use strict';
// The Minecraft (Paper) module card on the web dashboard: one-tap EULA and the server settings
// dialog. Slices the Modules section of dashboard.html, like tests/dashboard-redesign.test.cjs.
// Run with node --test tests/minecraft-dashboard.test.cjs (no dependencies).
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];

const SERVER = {eula: false, version: '26.3-273', memoryMb: 1024, players: 5, onlineMode: true, motd: null, memoryMin: 512, memoryMax: 2048};
const plain = x => JSON.parse(JSON.stringify(x));
const tick = () => new Promise(resolve => setImmediate(resolve));

/** The Modules section with the DOM, the API and the dialogs replaced by stubs. */
function setup({language = 'en', server = SERVER, saved = null, answer = null, failure = null, fields = null} = {}) {
  const start = script.indexOf('// ---- Modules');
  const end = script.indexOf('const findMod =', start);
  assert.ok(start > 0 && end > start, 'the Modules section markers are intact');
  const calls = [], toasts = [], asked = [], refreshes = [];
  const dialog = {open: false, returnValue: '', onclose: null, showModal() { this.open = true; }};
  const form = {innerHTML: '', replaceChildren() { this.innerHTML = ''; },
    elements: fields || {memoryMb: {value: '1024'}, players: {value: '5'}, motd: {value: ''}}};
  const online = {attrs: {'aria-checked': 'true'}, getAttribute(name) { return this.attrs[name]; },
    setAttribute(name, value) { this.attrs[name] = String(value); }};
  const onlineSwitch = () => { online.attrs['aria-checked'] = String(server.onlineMode); return online; };
  const ctx = vm.createContext({
    esc: s => String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c])),
    icon: name => `<i-${name}/>`, badge: state => `<badge>${state}</badge>`, appUrl: port => `http://host:${port}`,
    GUIDES: {}, tailscaleInfo: () => '', hostFor: () => 'phone.local', node: null, navigator: {language},
    setHTML() {}, renderJob() {}, refresh: () => refreshes.push(1), run: async promise => { await promise; },
    toast: (msg, bad) => toasts.push({msg, bad: !!bad}), ask: async options => { asked.push(options); return answer; },
    $: selector => selector === '#modal' ? dialog : selector === '#modalForm' ? form : onlineSwitch(),
    api: async (path, options) => {
      calls.push({path, options});
      if (options?.method === 'POST' && failure) throw Object.assign(new Error(failure), {status: 400});
      if (options?.method === 'POST') return saved || {...server, eula: true};
      return server;
    },
  });
  vm.runInContext(script.slice(start, end) + `\nthis.M = {modCard, minecraftJoinMarkup, minecraftSettingsMarkup,
    minecraftSettingsBody, minecraftSaveServer, minecraftEula, minecraftSettings, minecraftServerCopy,
    setModules: m => { modules = m; }};`, ctx);
  return {M: ctx.M, calls, toasts, asked, refreshes, dialog, form, online};
}

/** A Minecraft card as GET /api/modules returns it. */
const card = (server, extra = {}) => ({id: 'minecraft', name: 'Minecraft', description: 'Host a Minecraft server with Paper.',
  kind: 'app', installed: true, enabled: true, state: server?.eula ? 'running' : 'backoff', server, ...extra});

test('the card offers the EULA only until the server has accepted it', () => {
  const {M} = setup();
  M.setModules({job: {running: false}, core: [], apps: []});

  const pending = M.modCard(card(SERVER));
  assert.match(pending, /class="btn primary sm" lang="en" data-act="mcEula"/);
  assert.match(pending, /Review and accept EULA/);
  assert.match(pending, /data-act="mcSettings"/);
  assert.match(pending, /Server settings/);

  const accepted = M.modCard(card({...SERVER, eula: true}));
  assert.doesNotMatch(accepted, /data-act="mcEula"/);
  assert.doesNotMatch(accepted, /Review and accept EULA/);
  assert.match(accepted, /data-act="mcSettings"/);

  // A phone that predates the server info still gets the settings button, never a bare EULA claim.
  const bare = M.modCard(card(undefined));
  assert.doesNotMatch(bare, /data-act="mcEula"/);
  assert.match(bare, /data-act="mcSettings"/);

  // Other apps keep their own action row.
  const other = M.modCard({id: 'jellyfin', name: 'Jellyfin', description: 'Media', kind: 'app', installed: true,
    enabled: true, state: 'running', update: {status: 'current'}});
  assert.doesNotMatch(other, /data-act="mcEula"|data-act="mcSettings"/);
});

test('the card speaks Brazilian Portuguese and Arabic when the browser does', () => {
  const pt = setup({language: 'pt-BR'});
  pt.M.setModules({job: {running: false}, core: [], apps: []});
  const ptMarkup = pt.M.modCard(card(SERVER));
  assert.match(ptMarkup, /lang="pt-BR" data-act="mcEula">.*Rever e aceitar o EULA/);
  assert.match(ptMarkup, /lang="pt-BR" data-act="mcSettings">.*Configurações do servidor/);
  assert.doesNotMatch(ptMarkup, /Review and accept EULA|>Server settings</);

  const ar = setup({language: 'ar'});
  ar.M.setModules({job: {running: false}, core: [], apps: []});
  const arMarkup = ar.M.modCard(card(SERVER));
  assert.match(arMarkup, /lang="ar" data-act="mcEula">.*مراجعة وقبول EULA/);
  assert.match(arMarkup, /lang="ar" data-act="mcSettings">.*إعدادات الخادم/);
  assert.doesNotMatch(arMarkup, /Review and accept EULA|>Server settings</);
});

test('the settings dialog starts from what the server uses now', () => {
  const {M} = setup();
  const en = M.minecraftServerCopy.en;
  const markup = M.minecraftSettingsMarkup({...SERVER, motd: 'A12 <world>'}, en, 'en');

  // How to join: host, the fixed Java port and the Paper version the phone reports.
  assert.match(markup, /phone\.local/);
  assert.match(markup, /Port 25565/);
  assert.match(markup, /Java Edition 26\.3-273/);
  // Memory: 256 MB steps between memoryMin and memoryMax, the saved value selected.
  assert.deepEqual([...markup.matchAll(/<option value="(\d+)"( selected)?>/g)].map(m => [Number(m[1]), !!m[2]]),
    [[512, false], [768, false], [1024, true], [1280, false], [1536, false], [1792, false], [2048, false]]);
  assert.match(markup, /name="players" type="number" min="1" max="100" step="1" value="5" required/);
  assert.match(markup, /role="switch" aria-checked="true" aria-label="Online mode" data-mc-online/);
  assert.match(markup, /name="motd" maxlength="59" value="A12 &lt;world&gt;"/);
  assert.match(markup, /I have read|Only players signed in with a genuine Microsoft account/);
  assert.match(markup, /<button class="btn primary" value="ok">Save<\/button>/);

  // Online mode off, no name yet, and a heap set by hand outside the steps.
  const odd = M.minecraftSettingsMarkup({...SERVER, onlineMode: false, motd: null, memoryMb: 700, memoryMin: 512, memoryMax: 1024}, en, 'en');
  assert.match(odd, /role="switch" aria-checked="false"/);
  assert.match(odd, /<option value="700" selected>700 MB<\/option>/);
  assert.deepEqual([...odd.matchAll(/<option value="(\d+)"/g)].map(m => Number(m[1])), [512, 700, 768, 1024]);
  assert.match(odd, /name="motd" maxlength="59" value=""/);

  // Joining details stay honest when the phone has no version yet.
  assert.match(M.minecraftJoinMarkup({...SERVER, version: null}, en, 'en'), /Java Edition<\/span>/);
});

test('the settings dialog is translated, not hardcoded, and sets RTL in Arabic', () => {
  const ptSetup = setup({language: 'pt-BR'});
  const pt = ptSetup.M.minecraftServerCopy['pt-BR'];
  const ptMarkup = ptSetup.M.minecraftSettingsMarkup(SERVER, pt, 'pt-BR');
  assert.match(ptMarkup, /<div lang="pt-BR" dir="ltr">/);
  assert.match(ptMarkup, /Configurações do servidor de Minecraft/);
  assert.match(ptMarkup, /Máximo de jogadores/);
  assert.match(ptMarkup, /Modo online/);
  assert.match(ptMarkup, /Nome do servidor/);
  assert.match(ptMarkup, /<button class="btn primary" value="ok">Salvar<\/button>/);
  assert.doesNotMatch(ptMarkup, /Server settings|Maximum players|Online mode|Server name|Memory for the server/);

  const arSetup = setup({language: 'ar'});
  const ar = arSetup.M.minecraftServerCopy.ar;
  const arMarkup = arSetup.M.minecraftSettingsMarkup(SERVER, ar, 'ar');
  assert.match(arMarkup, /<div lang="ar" dir="rtl">/);
  assert.match(arMarkup, /إعدادات خادم Minecraft/);
  assert.match(arMarkup, /25565/);
  assert.match(arMarkup, /<button class="btn primary" value="ok">حفظ<\/button>/);
  assert.match(arMarkup, /<button class="btn" value="cancel" formnovalidate>إلغاء<\/button>/);
  assert.doesNotMatch(arMarkup, /Server settings|Maximum players|Online mode|Server name|Memory for the server/);
});

test('saving posts only the fields that changed', async () => {
  const {M, calls, toasts, refreshes, asked} = setup();
  const values = (memoryMb, players, onlineMode, motd) => ({memoryMb, players, onlineMode, motd});

  assert.deepEqual(plain(M.minecraftSettingsBody(SERVER, values('1024', '5', true, ''))), {});
  assert.deepEqual(plain(M.minecraftSettingsBody({...SERVER, motd: 'Home'}, values('1024', '5', true, ' Home '))), {});
  assert.deepEqual(plain(M.minecraftSettingsBody(SERVER, values('1536', '12', false, '  A12 world  '))),
    {memoryMb: 1536, players: 12, onlineMode: false, motd: 'A12 world'});

  // Unchanged form: nothing is sent, and the player is told so.
  await M.minecraftSaveServer(SERVER, values('1024', '5', true, ''));
  assert.equal(calls.length, 0);
  assert.equal(toasts.at(-1).msg, 'Nothing changed');

  await M.minecraftSaveServer(SERVER, values('1536', '5', true, ''));
  assert.equal(calls.length, 1);
  assert.equal(calls[0].path, 'modules/minecraft/server');
  assert.equal(calls[0].options.method, 'POST');
  assert.deepEqual(plain(calls[0].options.body), {memoryMb: 1536});
  assert.equal(toasts.at(-1).msg, 'Server settings saved');
  assert.equal(refreshes.length, 1);
  assert.equal(asked.length, 0, 'an idle server needs no restart');

  // The phone's validation message is shown like every other action error.
  const rejected = setup({failure: 'Memory must be between 512 and 2048 MB'});
  await rejected.M.minecraftSaveServer(SERVER, values('4096', '5', true, ''));
  assert.equal(rejected.toasts.at(-1).bad, true);
  assert.match(rejected.toasts.at(-1).msg, /Memory must be between 512 and 2048 MB/);
  assert.equal(rejected.asked.length, 0);
});

test('a restart response offers to restart the running server', async () => {
  const values = {memoryMb: '1536', players: '5', onlineMode: true, motd: ''};
  const restarting = setup({saved: {...SERVER, eula: true, memoryMb: 1536, restart: true}, answer: {checks: []}});
  await restarting.M.minecraftSaveServer(SERVER, values);
  assert.equal(restarting.asked.length, 1);
  assert.equal(restarting.asked[0].confirm, 'Restart now');
  assert.equal(restarting.asked[0].cancel, 'Cancel');
  assert.equal(restarting.asked[0].locale, 'en');
  assert.match(restarting.asked[0].text, /keeps the old memory/);
  assert.deepEqual(restarting.calls.map(call => [call.path, call.options.method]),
    [['modules/minecraft/server', 'POST'], ['services/minecraft/restart', 'POST']]);

  // Declining keeps the server as it is until the player restarts it later.
  const declined = setup({saved: {...SERVER, restart: true}});
  await declined.M.minecraftSaveServer(SERVER, values);
  assert.deepEqual(declined.calls.map(call => call.path), ['modules/minecraft/server']);
});

test('the EULA dialog needs the tick and posts only acceptEula', async () => {
  const unticked = setup({answer: {checks: [false]}});
  await unticked.M.minecraftEula();
  assert.equal(unticked.calls.length, 0);
  assert.equal(unticked.toasts.at(-1).bad, true);
  assert.match(unticked.toasts.at(-1).msg, /Tick the box to accept the Minecraft EULA/);

  const cancelled = setup({answer: null});
  await cancelled.M.minecraftEula();
  assert.equal(cancelled.calls.length, 0);
  assert.equal(cancelled.toasts.length, 0);

  const accepted = setup({answer: {checks: [true]}});
  await accepted.M.minecraftEula();
  assert.equal(accepted.asked.length, 1);
  assert.equal(accepted.asked[0].title, 'Accept the Minecraft EULA');
  assert.equal(accepted.asked[0].cancel, 'Cancel');
  assert.equal(accepted.asked[0].locale, 'en');
  assert.equal(accepted.asked[0].checks[0].label, 'I have read and agree to the Minecraft EULA');
  assert.match(accepted.asked[0].html, /https:\/\/aka\.ms\/MinecraftEULA/);
  assert.deepEqual(accepted.calls.map(call => [call.path, call.options.method, plain(call.options.body)]),
    [['modules/minecraft/server', 'POST', {acceptEula: true}]]);
  assert.equal(accepted.toasts.at(-1).msg, 'EULA accepted: the server starts on its own');
  assert.equal(accepted.refreshes.length, 1);
  // The supervisor starts the server itself: no restart endpoint from here.
  assert.doesNotMatch(accepted.calls.map(call => call.path).join(' '), /restart/);

  const broken = setup({answer: {checks: [true]}, failure: 'Minecraft is not installed'});
  await broken.M.minecraftEula();
  assert.equal(broken.toasts.at(-1).bad, true);
  assert.match(broken.toasts.at(-1).msg, /Minecraft is not installed/);
});

test('the settings dialog sends the form it closed with', async () => {
  const {M, calls, dialog, form, online} = setup({
    fields: {memoryMb: {value: '1536'}, players: {value: '12'}, motd: {value: ' A12 world '}},
  });
  const pending = M.minecraftSettings();
  await tick();
  assert.equal(dialog.open, true);
  assert.match(form.innerHTML, /Minecraft server settings/);

  online.onclick();
  assert.equal(online.getAttribute('aria-checked'), 'false');
  dialog.returnValue = 'ok';
  dialog.onclose();
  await pending;

  assert.deepEqual(calls.map(call => call.path), ['modules/minecraft/server', 'modules/minecraft/server']);
  assert.deepEqual(plain(calls[1].options.body), {memoryMb: 1536, players: 12, onlineMode: false, motd: 'A12 world'});
  assert.equal(form.innerHTML, '', 'the dialog markup is cleared for the next one');

  // Cancelling sends nothing.
  const cancelled = setup();
  const closed = cancelled.M.minecraftSettings();
  await tick();
  cancelled.dialog.onclose();
  await closed;
  assert.deepEqual(cancelled.calls.map(call => call.options?.method), [undefined], 'only the settings were read');
});

test('all three catalogues carry the same Minecraft server keys without Arabic-Indic digits', () => {
  const {M} = setup();
  const en = M.minecraftServerCopy.en, pt = M.minecraftServerCopy['pt-BR'], ar = M.minecraftServerCopy.ar;
  assert.deepEqual(Object.keys(pt).sort(), Object.keys(en).sort());
  assert.deepEqual(Object.keys(ar).sort(), Object.keys(en).sort());
  for (const [key, value] of Object.entries(en)) assert.ok(value && value.trim(), `en.${key} is empty`);
  const untranslated = new Set(['edition']);
  for (const [locale, copy] of [['pt-BR', pt], ['ar', ar]]) {
    for (const [key, value] of Object.entries(copy)) {
      assert.ok(value && value.trim(), `${locale}.${key} is empty`);
      if (!untranslated.has(key)) assert.notEqual(value, en[key], `${locale}.${key} is still English`);
      if (locale === 'ar') assert.doesNotMatch(value, /[\u0660-\u0669]/, `ar.${key} uses Arabic-Indic digits`);
    }
  }
});

test('the card buttons are wired to their actions', () => {
  for (const [act, fn] of [['mcEula', 'minecraftEula'], ['mcSettings', 'minecraftSettings']]) {
    const start = script.indexOf(`  ${act}: () =>`);
    assert.ok(start > 0, `${act} is registered in ACT`);
    assert.match(script.slice(start, start + 60), new RegExp(`^  ${act}: \\(\\) => ${fn}\\(\\)`));
  }
});
