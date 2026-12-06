'use strict';
// The Minecraft (Paper) module card on the web dashboard: EULA gate, server settings, and live
// Paper version picker. Slices dashboard.html like tests/dashboard-redesign.test.cjs.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');

const html = fs.readFileSync(path.join(__dirname, '..', 'app', 'src', 'main', 'assets', 'dashboard.html'), 'utf8');
const askStart = html.indexOf('// ---- Dialogs and menus');
const askEnd = html.indexOf('\nlet menuEl = null', askStart);
const modStart = html.indexOf('// ---- Modules');
const modEnd = html.indexOf('const findMod =', modStart);
assert.ok(askStart > 0 && askEnd > askStart && modStart > 0 && modEnd > modStart, 'Dialogs and Modules sections must keep their markers');
const script = `${html.slice(askStart, askEnd)}\n${html.slice(modStart, modEnd)}`;

const MOD_MINECRAFT = {
  id: 'minecraft',
  name: 'Minecraft (Paper)',
  description: 'Host a Minecraft Java Edition server with Paper.',
  port: 25565,
  openable: false,
  size: '≈ 350 MB',
  kind: 'app',
  installed: true,
  enabled: true,
  state: 'running',
  restarts: 0,
  services: ['minecraft'],
  storageLabel: 'Minecraft',
  storageDir: null,
  resources: {ram: 'up to 1 GB heap + Java overhead', cpu: 'medium', note: 'World generation raises CPU use.'},
  server: {eula: false, version: '26.3-273', javaMajor: 25, hasWorld: false, memoryMb: 1024, players: 5, onlineMode: true, motd: null, memoryMin: 512, memoryMax: 2048},
};

const SERVER = {eula: true, version: '26.3-273', javaMajor: 25, hasWorld: false, memoryMb: 1024, players: 5, onlineMode: true, motd: null, memoryMin: 512, memoryMax: 2048};
const VERSIONS = {current: '26.3-273', currentVersion: '26.3', javaMajor: 25, hasWorld: false, versions: ['26.3', '1.21.4', '1.17.1']};

function setup(overrides = {}) {
  const calls = [];
  const toasts = [];
  const refreshes = [];
  const onlineAttrs = {'aria-checked': String(overrides.onlineChecked ?? true)};
  const online = {
    getAttribute: k => onlineAttrs[k],
    setAttribute: (k, v) => { onlineAttrs[k] = String(v); },
    onclick: null,
  };
  const versionSel = {
    value: overrides.selectedVersion ?? '26.3',
    disabled: true,
    innerHTML: '',
    isConnected: true,
  };
  const switchBtn = {disabled: true, onclick: null};
  const versionHint = {textContent: '', isConnected: true};
  const fields = {
    memoryMb: {value: '1024'},
    players: {value: '5'},
    motd: {value: ''},
    ...overrides.fields,
  };
  const form = {
    innerHTML: '',
    elements: fields,
    replaceChildren() { form.innerHTML = ''; },
  };
  const dialog = {
    open: false,
    returnValue: '',
    onclose: null,
    showModal() { dialog.open = true; },
    close(rv) { dialog.open = false; if (rv !== undefined) dialog.returnValue = rv; dialog.onclose?.(); },
  };
  let htmlLang = overrides.locale || 'en';
  const ctx = {
    location: {hostname: overrides.host || '192.168.1.42'},
    document: {documentElement: {lang: htmlLang}},
    navigator: {language: htmlLang},
    modules: {job: {running: !!overrides.busy}},
    nav: {current: overrides.navCurrent ?? ''},
    GUIDES: {},
    setHTML() {}, renderJob() {}, tailscaleInfo: () => '', node: null,
    $: sel => {
      if (sel === '#modal') return dialog;
      if (sel === '#modalForm') return form;
      if (sel === '[data-mc-online]') return online;
      if (sel === '[data-mc-version]') return versionSel;
      if (sel === '[data-mc-switch]') return switchBtn;
      if (sel === '[data-mc-version-hint]') return versionHint;
      return null;
    },
    esc: s => String(s ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;'),
    icon: name => `[${name}]`,
    badge: st => `<span>${st}</span>`,
    appUrl: port => `http://192.168.1.42:${port}`,
    moduleAvatar: id => `<span>${id}</span>`,
    modUpdateBtn: () => '<button data-act="updateMod">Update</button>',
    videoGuideLink: () => '',
    hostFor: () => overrides.host || '192.168.1.42',
    nodeFor: () => null,
    nodeQuery: () => '',
    activeLocale: () => htmlLang,
    toast: (msg, bad = false) => toasts.push({msg, bad}),
    refresh: () => refreshes.push(true),
    run: (p, label) => ({p, label}),
    api: async (p, options = {}) => {
      calls.push({path: p, options});
      if (p === 'modules/minecraft/versions') {
        if (overrides.versionsError) throw new Error(overrides.versionsError);
        return overrides.versionsPayload || VERSIONS;
      }
      if (overrides.failure) throw new Error(overrides.failure);
      if (p === 'modules/minecraft/server' && options?.method === 'POST') return overrides.saved || {...SERVER, restart: false};
      if (p === 'modules/minecraft/version' && options?.method === 'POST') return {ok: true, version: options.body.version, job: true};
      return overrides.server || SERVER;
    },
  };
  vm.createContext(ctx);
  vm.runInContext(
    `${script}\nmodules = {job: {running: ${!!overrides.busy}}};\nthis.__M = { ask, modCard, minecraftServerCopy, minecraftJoinMarkup, minecraftSettingsMarkup, minecraftSettingsBody, minecraftSaveServer, minecraftSwitchVersion, minecraftEula, minecraftSettings, minecraftIsDowngrade };`,
    ctx,
  );
  if (overrides.answer !== undefined) {
    const asked = [];
    ctx.ask = async opts => { asked.push(opts); return overrides.answer; };
    return {M: ctx.__M, asked, calls, toasts, refreshes, dialog, form, online, versionSel, switchBtn, versionHint};
  }
  return {M: ctx.__M, calls, toasts, refreshes, dialog, form, online, versionSel, switchBtn, versionHint};
}

const plain = raw => JSON.parse(JSON.stringify(raw));
const tick = () => new Promise(resolve => setTimeout(resolve, 0));

test('modCard shows Paper+Java chip, EULA button only when needed, and Server settings', () => {
  const {M} = setup();
  const gated = M.modCard(MOD_MINECRAFT);
  assert.match(gated, /Paper 26\.3-273 · Java 25/);
  assert.match(gated, /data-act="mcEula"/);
  assert.match(gated, /data-act="mcSettings"/);
  assert.doesNotMatch(gated, /updateMod/);

  const accepted = M.modCard({...MOD_MINECRAFT, server: {...MOD_MINECRAFT.server, eula: true}});
  assert.doesNotMatch(accepted, /data-act="mcEula"/);
  assert.match(accepted, /data-act="mcSettings"/);

  const busy = M.modCard({...MOD_MINECRAFT, server: {...MOD_MINECRAFT.server, eula: true}});
  const busySetup = setup({busy: true});
  assert.match(busySetup.M.modCard(MOD_MINECRAFT), /data-act="mcSettings" disabled/);
  assert.ok(busy);
});

test('localized settings markup renders RTL Arabic without Arabic-Indic numerals', () => {
  const {M} = setup({locale: 'ar'});
  const markup = M.minecraftSettingsMarkup(SERVER, M.minecraftServerCopy.ar, 'ar');
  assert.match(markup, /dir="rtl"/);
  assert.match(markup, /Java Edition 26\.3-273 · Java 25/);
  assert.match(markup, /data-mc-version/);
  assert.match(markup, /data-mc-switch/);
  assert.doesNotMatch(markup, /[\u0660-\u0669]/);
});

test('save posts only deltas and prompts to restart only when needed', async () => {
  const unchanged = setup();
  assert.equal(await unchanged.M.minecraftSaveServer(SERVER, {memoryMb: '1024', players: '5', onlineMode: true, motd: ''}), null);
  assert.equal(unchanged.calls.length, 0);
  assert.equal(unchanged.toasts.at(-1).msg, 'Nothing changed');

  const values = {memoryMb: '1536', players: '12', onlineMode: false, motd: '  LAN world  '};
  assert.deepEqual(plain(unchanged.M.minecraftSettingsBody(SERVER, values)), {
    memoryMb: 1536, players: 12, onlineMode: false, motd: 'LAN world',
  });

  const restarting = setup({saved: {...SERVER, restart: true}, answer: {checks: []}});
  await restarting.M.minecraftSaveServer(SERVER, values);
  assert.equal(restarting.asked.length, 1);
  assert.equal(restarting.asked[0].confirm, 'Restart now');
  assert.equal(restarting.asked[0].locale, 'en');
  assert.deepEqual(restarting.calls.map(c => [c.path, c.options.method]), [['modules/minecraft/server', 'POST'], ['services/minecraft/restart', 'POST']]);

  const declined = setup({saved: {...SERVER, restart: true}, answer: null});
  await declined.M.minecraftSaveServer(SERVER, values);
  assert.deepEqual(declined.calls.map(c => c.path), ['modules/minecraft/server']);
});

test('EULA dialog enforces checkbox and posts only acceptEula', async () => {
  const unticked = setup({answer: {checks: [false]}});
  await unticked.M.minecraftEula();
  assert.equal(unticked.calls.length, 0);
  assert.equal(unticked.toasts.at(-1).bad, true);

  const accepted = setup({answer: {checks: [true]}});
  await accepted.M.minecraftEula();
  assert.equal(accepted.asked[0].locale, 'en');
  assert.match(accepted.asked[0].html, /https:\/\/aka\.ms\/MinecraftEULA/);
  assert.deepEqual(accepted.calls.map(c => [c.path, c.options.method, plain(c.options.body)]),
    [['modules/minecraft/server', 'POST', {acceptEula: true}]]);
  assert.equal(accepted.toasts.at(-1).msg, 'EULA accepted: the server starts on its own');
});

test('settings modal populates Paper versions asynchronously and still saves offline', async () => {
  const {M, calls, dialog, form, online, versionSel, switchBtn, versionHint} = setup({
    fields: {memoryMb: {value: '1536'}, players: {value: '12'}, motd: {value: ' A12 world '}},
  });
  const pending = M.minecraftSettings();
  await tick();
  assert.equal(dialog.open, true);
  assert.equal(versionSel.disabled, false);
  assert.equal(switchBtn.disabled, false);
  assert.match(versionSel.innerHTML, /value="1\.21\.4"/);
  assert.match(versionHint.textContent, /1\.17\.1\+/);

  online.onclick();
  dialog.returnValue = 'ok';
  dialog.onclose();
  await pending;
  assert.equal(calls[0].path, 'modules/minecraft/server');
  assert.equal(calls[1].path, 'modules/minecraft/versions');
  assert.deepEqual(plain(calls[2].options.body), {memoryMb: 1536, players: 12, onlineMode: false, motd: 'A12 world'});
  assert.equal(form.innerHTML, '');

  // Offline: versions endpoint fails, hint updates, user can still save settings cleanly.
  const offline = setup({
    versionsError: '502 Bad Gateway',
    fields: {memoryMb: {value: '1280'}, players: {value: '5'}, motd: {value: ''}},
  });
  const pendingOffline = offline.M.minecraftSettings();
  await tick();
  assert.equal(offline.versionSel.disabled, true);
  assert.equal(offline.switchBtn.disabled, true);
  assert.match(offline.versionHint.textContent, /Offline/);
  offline.dialog.returnValue = 'ok';
  offline.dialog.onclose();
  await pendingOffline;
  assert.deepEqual(plain(offline.calls[2].options.body), {memoryMb: 1280});
});

test('version switcher handles fresh switch, world upgrade, and dangerous downgrade confirmations', async () => {
  // Clicking Switch version inside modal closes cleanly without saving settings.
  const fresh = setup({selectedVersion: '1.21.4'});
  const pending = fresh.M.minecraftSettings();
  await tick();
  fresh.switchBtn.onclick();
  await pending;
  assert.deepEqual(fresh.calls.map(c => c.path), ['modules/minecraft/server', 'modules/minecraft/versions', 'modules/minecraft/version']);
  assert.deepEqual(plain(fresh.calls[2].options.body), {version: '1.21.4'});

  // When a world exists, upgrading prompts non-destructive confirm; downgrading sets danger: true.
  const upgrade = setup({answer: {checks: []}});
  await upgrade.M.minecraftSwitchVersion({...SERVER, version: '1.20.4-100', hasWorld: true}, '1.21.4');
  assert.equal(upgrade.asked.length, 1);
  assert.equal(upgrade.asked[0].danger, false);
  assert.equal(upgrade.calls[0].path, 'modules/minecraft/version');

  const downgradeCancelled = setup({answer: null});
  await downgradeCancelled.M.minecraftSwitchVersion({...SERVER, hasWorld: true}, '1.20.4');
  assert.equal(downgradeCancelled.asked.length, 1);
  assert.equal(downgradeCancelled.asked[0].danger, true);
  assert.match(downgradeCancelled.asked[0].text, /26\.3/);
  assert.match(downgradeCancelled.asked[0].text, /1\.20\.4/);
  assert.equal(downgradeCancelled.calls.length, 0);
});

test('all three locales carry matching Minecraft keys with Western digits only in Arabic', () => {
  const {M} = setup();
  const en = M.minecraftServerCopy.en, pt = M.minecraftServerCopy['pt-BR'], ar = M.minecraftServerCopy.ar;
  assert.deepEqual(Object.keys(pt).sort(), Object.keys(en).sort());
  assert.deepEqual(Object.keys(ar).sort(), Object.keys(en).sort());
  const untranslated = new Set(['edition']);
  for (const [locale, copy] of [['pt-BR', pt], ['ar', ar]]) {
    for (const [key, value] of Object.entries(copy)) {
      assert.ok(value && value.trim(), `${locale}.${key} is empty`);
      if (!untranslated.has(key)) assert.notEqual(value, en[key], `${locale}.${key} is still English`);
      if (locale === 'ar') assert.doesNotMatch(value, /[\u0660-\u0669]/, `ar.${key} uses Arabic-Indic digits`);
    }
  }
});

test('card buttons are wired in ACT', () => {
  const actBlock = html.slice(html.indexOf('const ACT = {'));
  for (const [act, fn] of [['mcEula', 'minecraftEula'], ['mcSettings', 'minecraftSettings']]) {
    const idx = actBlock.indexOf(`  ${act}: () =>`);
    assert.ok(idx > 0, `${act} registered in ACT`);
    assert.match(actBlock.slice(idx, idx + 60), new RegExp(`^  ${act}: \\(\\) => ${fn}\\(\\)`));
  }
});
