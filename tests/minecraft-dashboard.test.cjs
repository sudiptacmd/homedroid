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
  server: {eula: false, version: '26.3-273', javaMajor: 25, hasWorld: false, memoryMb: 1024, players: 5, onlineMode: true, motd: null, memoryMin: 512, memoryMax: 2048,
    performanceProfile: 'balanced', viewDistance: 6, simulationDistance: 4, allowNether: true, networkCompressionThreshold: 256,
    gcProfile: 'default', entityDensity: 'default', resourcePack: null, resourcePackSha1: null, requireResourcePack: false, resourcePackPrompt: null,
    lowRamPhone: true, load: {estimatedMb: 1280, cpuTier: 'medium', tips: ['nether', 'viewDistance']},
    plugins: [{name: 'EssentialsX.jar', enabled: true, sizeBytes: 2048}, {name: 'WorldEdit.jar', enabled: false, sizeBytes: 1024}]},
};

const SERVER = {eula: true, version: '26.3-273', javaMajor: 25, hasWorld: false, memoryMb: 1024, players: 5, onlineMode: true, motd: null, memoryMin: 512, memoryMax: 2048,
  performanceProfile: 'balanced', viewDistance: 6, simulationDistance: 4, allowNether: true, networkCompressionThreshold: 256,
  gcProfile: 'default', entityDensity: 'default', resourcePack: null, resourcePackSha1: null, requireResourcePack: false, resourcePackPrompt: null,
  lowRamPhone: true, load: {estimatedMb: 1280, cpuTier: 'medium', tips: ['nether', 'viewDistance']},
  plugins: [{name: 'EssentialsX.jar', enabled: true, sizeBytes: 2048}, {name: 'WorldEdit.jar', enabled: false, sizeBytes: 1024}]};
const HEX40 = 'a'.repeat(40);
const VERSIONS = {current: '26.3-273', currentVersion: '26.3', javaMajor: 25, hasWorld: false, versions: ['26.3', '1.21.4', '1.17.1']};

function setup(overrides = {}) {
  const calls = [], toasts = [], refreshes = [], fetches = [], logins = [];
  // Toggling and uploading rewrite server.plugins in place, so every setup gets its own copy.
  const server = overrides.server || {...SERVER, plugins: SERVER.plugins.map(pl => ({...pl}))};
  const makeButton = attrs => ({
    getAttribute: k => attrs[k],
    setAttribute: (k, v) => { attrs[k] = String(v); },
    textContent: '',
    onclick: null,
    attrs,
  });
  const switchStub = value => makeButton({'aria-checked': String(value)});
  const online = makeButton({'aria-checked': String(overrides.onlineChecked ?? true)});
  const nether = switchStub(server.allowNether ?? true);
  const gc = switchStub((server.gcProfile || 'default') === 'low-ram-g1gc');
  const packRequire = switchStub(!!server.requireResourcePack);
  const versionSel = {
    value: overrides.selectedVersion ?? '26.3',
    disabled: true,
    innerHTML: '',
    isConnected: true,
  };
  const switchBtn = {disabled: true, onclick: null};
  const versionHint = {textContent: '', isConnected: true};
  const fields = {
    memoryMb: {value: String(server.memoryMb)},
    players: {value: String(server.players)},
    motd: {value: server.motd || ''},
    viewDistance: {value: String(server.viewDistance ?? 6)},
    simulationDistance: {value: String(server.simulationDistance ?? 4)},
    networkCompressionThreshold: {value: String(server.networkCompressionThreshold ?? 256)},
    entityDensity: {value: server.entityDensity || 'default'},
    resourcePack: {value: server.resourcePack || ''},
    resourcePackSha1: {value: server.resourcePackSha1 || ''},
    resourcePackPrompt: {value: server.resourcePackPrompt || ''},
    ...overrides.fields,
  };
  // The presets are pills now; the hidden input of the same name carries the value to save.
  const profile = {value: server.performanceProfile || 'balanced'};
  const profileHint = {textContent: ''};
  const pills = ['low-ram', 'balanced', 'custom']
    .map(value => makeButton({'data-mc-preset': value, 'aria-pressed': String((server.performanceProfile || 'balanced') === value)}));
  const presetsBox = {querySelectorAll: () => pills};
  const packClear = makeButton({});
  const packBadge = {
    innerHTML: '',
    querySelector: sel => (sel === '[data-mc-pack-clear]' && packBadge.innerHTML.includes('data-mc-pack-clear') ? packClear : null),
  };
  const ramMeter = {className: 'meter ok'}, ramBar = {style: {width: ''}}, ramLabel = {textContent: ''};
  const cpuMeter = {className: 'meter ok'}, cpuBar = {style: {width: ''}}, cpuLabel = {textContent: ''};
  const tipsBox = {innerHTML: ''}, viewValue = {textContent: ''}, simValue = {textContent: ''};
  const addBtn = {disabled: false, onclick: null}, addLabel = {textContent: ''};
  const jarFile = {files: null, value: '', clicks: 0, click() { jarFile.clicks++; }, onchange: null};
  // Every render builds fresh rows, exactly like the DOM does, so the wired buttons stay findable.
  let pluginStubs = [];
  const pluginsBox = {
    _html: '',
    get innerHTML() { return pluginsBox._html; },
    set innerHTML(html) { pluginsBox._html = html; pluginsBox.build(); },
    build() {
      pluginStubs = (server.plugins || []).map(plugin => ({
        toggle: makeButton({'data-plugin': plugin.name, 'data-enabled': String(!!plugin.enabled)}),
        remove: makeButton({'data-plugin-remove': plugin.name}),
      }));
    },
    querySelectorAll(sel) {
      const rows = pluginStubs;
      return sel === '[data-plugin-remove]' ? rows.map(row => row.remove) : rows.map(row => row.toggle);
    },
    get buttons() { return pluginStubs.map(row => row.toggle); },
    get removers() { return pluginStubs.map(row => row.remove); },
  };
  const focusable = () => ({focused: 0, selected: false, focus() { this.focused++; }, select() { this.selected = true; }});
  const form = {
    innerHTML: '',
    elements: fields,
    replaceChildren() { form.innerHTML = ''; },
    querySelector: () => focusable(),
  };
  const dialog = {
    open: false,
    returnValue: '',
    onclose: null,
    showModal() { dialog.open = true; },
    close(rv) { dialog.open = false; if (rv !== undefined) dialog.returnValue = rv; dialog.onclose?.(); },
  };
  // ask() builds a transient <dialog> when #modal is already open, so keep every one it creates.
  const madeDialogs = [];
  const makeDialog = (tagName = 'dialog') => {
    const el = {
      tagName,
      attrs: {},
      open: false,
      returnValue: '',
      onclose: null,
      removed: false,
      firstElementChild: null,
      setAttribute(k, v) { el.attrs[k] = String(v); },
      getAttribute: k => el.attrs[k] ?? null,
      showModal() { el.open = true; },
      close(rv) { el.open = false; if (rv !== undefined) el.returnValue = rv; el.onclose?.(); },
      remove() { el.removed = true; },
      get innerHTML() { return el._html ?? ''; },
      set innerHTML(value) {
        el._html = value;
        // The nested markup is wrapped in <form method="dialog">, so the fields sit on its child.
        const elements = {value: focusable()};
        for (const [, i] of String(value).matchAll(/name="c(\d+)"/g)) elements['c' + i] = {checked: false};
        el.firstElementChild = {tagName: 'form', elements, querySelector: () => focusable()};
      },
    };
    madeDialogs.push(el);
    return el;
  };
  const body = {appended: [], append(el) { body.appended.push(el); }};
  let htmlLang = overrides.locale || 'en';
  const documentMock = {
    documentElement: {lang: htmlLang},
    body,
    createElement: tag => makeDialog(tag),
  };
  const bySelector = {
    '[data-mc-online]': online,
    '[data-mc-version]': versionSel,
    '[data-mc-switch]': switchBtn,
    '[data-mc-version-hint]': versionHint,
    '[data-mc-nether]': nether,
    '[data-mc-gc]': gc,
    '[data-mc-pack-require]': packRequire,
    '[data-mc-profile]': profile,
    '[data-mc-profile-hint]': profileHint,
    '[data-mc-presets]': presetsBox,
    '[data-mc-load-ram-meter]': ramMeter,
    '[data-mc-load-ram-bar]': ramBar,
    '[data-mc-load-ram-label]': ramLabel,
    '[data-mc-load-cpu-meter]': cpuMeter,
    '[data-mc-load-cpu-bar]': cpuBar,
    '[data-mc-load-cpu-label]': cpuLabel,
    '[data-mc-load-tips]': tipsBox,
    '[data-mc-view-value]': viewValue,
    '[data-mc-sim-value]': simValue,
    '[data-mc-plugins]': pluginsBox,
    '[data-mc-pack-badge]': packBadge,
    '[data-mc-plugin-add]': addBtn,
    '[data-mc-plugin-add-label]': addLabel,
    '[data-mc-plugin-file]': jarFile,
  };
  const uploaded = overrides.uploadPayload || {
    plugin: {name: 'New.jar', enabled: true, sizeBytes: 8},
    plugins: [...(server.plugins || []), {name: 'New.jar', enabled: true, sizeBytes: 8}],
    restart: !!overrides.uploadRestart,
  };
  const ctx = {
    location: {hostname: overrides.host || '192.168.1.42'},
    document: documentMock,
    navigator: {language: htmlLang},
    modules: {job: {running: !!overrides.busy}},
    nav: {current: overrides.navCurrent ?? ''},
    GUIDES: {},
    setHTML() {}, renderJob() {}, tailscaleInfo: () => '', node: null,
    $: (sel, root) => {
      if (sel === '#modal') return dialog;
      if (sel === '#modalForm') return form;
      if (sel === '[data-mc-pack-clear]') return packBadge.querySelector(sel);
      return bySelector[sel] ?? null;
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
    apiBase: () => '/api/',
    showLogin: () => logins.push(true),
    toast: (msg, bad = false) => toasts.push({msg, bad}),
    refresh: () => refreshes.push(true),
    run: (p, label) => ({p, label}),
    fetch: async (target, options = {}) => {
      fetches.push({target, options});
      if (overrides.fetchError) throw new Error(overrides.fetchError);
      const status = overrides.fetchStatus ?? 200;
      return {ok: status === 200, status, statusText: status === 200 ? 'OK' : 'Bad Request', json: async () => uploaded};
    },
    api: async (p, options = {}) => {
      calls.push({path: p, options});
      if (p === 'modules/minecraft/versions') {
        if (overrides.versionsError) throw new Error(overrides.versionsError);
        return overrides.versionsPayload || VERSIONS;
      }
      if (overrides.failure) throw new Error(overrides.failure);
      if (p === 'modules/minecraft/plugin' && options?.method === 'POST') {
        if (overrides.pluginFailure) throw new Error(overrides.pluginFailure);
        const plugins = (server.plugins || []).map(pl => (pl.name === options.body.name ? {...pl, enabled: options.body.enabled} : pl));
        return {plugin: plugins.find(pl => pl.name === options.body.name) || null, plugins, restart: !!overrides.pluginRestart};
      }
      if (p === 'modules/minecraft/plugin/delete' && options?.method === 'POST') {
        if (overrides.deleteFailure) throw new Error(overrides.deleteFailure);
        const removed = (server.plugins || []).find(pl => pl.name === options.body.name) || null;
        const plugins = (server.plugins || []).filter(pl => pl.name !== options.body.name);
        return {deleted: removed, plugins, restart: !!overrides.pluginRestart};
      }
      if (p === 'modules/minecraft/server' && options?.method === 'POST') return overrides.saved || {...SERVER, restart: false};
      if (p === 'modules/minecraft/version' && options?.method === 'POST') return {ok: true, version: options.body.version, job: true};
      return server;
    },
  };
  vm.createContext(ctx);
  vm.runInContext(
    `${script}\nmodules = {job: {running: ${!!overrides.busy}}};\nthis.__M = { ask, modCard, minecraftServerCopy, minecraftJoinMarkup, minecraftSettingsMarkup, minecraftSettingsBody, minecraftSaveServer, minecraftSwitchVersion, minecraftEula, minecraftSettings, minecraftIsDowngrade, minecraftLoadEstimate, minecraftPluginRow, minecraftTogglePlugin, minecraftSection, minecraftPackName, minecraftRenderPlugins, minecraftUploadPlugin, minecraftRemovePlugin, minecraftClearPack, minecraftRestartPrompt, MINECRAFT_PRESETS };`,
    ctx,
  );
  const parts = {calls, toasts, refreshes, fetches, logins, dialog, form, fields, online, nether, gc, packRequire, profile,
    profileHint, pills, presetsBox, packBadge, packClear, ramMeter, ramBar, ramLabel, cpuMeter, cpuBar, cpuLabel, tipsBox,
    viewValue, simValue, pluginsBox, addBtn, addLabel, jarFile, versionSel, switchBtn, versionHint, madeDialogs, body};
  if (overrides.answer !== undefined) {
    const asked = [];
    ctx.ask = async opts => { asked.push(opts); return overrides.answer; };
    return {M: ctx.__M, asked, ...parts};
  }
  return {M: ctx.__M, ...parts};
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

test('settings markup renders the presets, the load meter, the knobs, the pack fields and the plugins', () => {
  const {M} = setup();
  const markup = M.minecraftSettingsMarkup(SERVER, M.minecraftServerCopy.en, 'en');
  assert.match(markup, /class="seg" data-mc-presets role="group"/);
  assert.match(markup, /<input type="hidden" name="performanceProfile" data-mc-profile value="balanced">/);
  for (const value of ['low-ram', 'balanced', 'custom']) assert.match(markup, new RegExp(`<button type="button" data-mc-preset="${value}" aria-pressed="`));
  assert.match(markup, /data-mc-preset="balanced" aria-pressed="true"/);
  assert.match(markup, /name="viewDistance" min="2" max="10" step="1"/);
  assert.match(markup, /name="simulationDistance" min="2" max="8" step="1"/);
  assert.match(markup, /name="networkCompressionThreshold"/);
  assert.match(markup, /option value="-1"/);
  assert.match(markup, /name="entityDensity"/);
  for (const attr of ['data-mc-nether', 'data-mc-gc', 'data-mc-pack-require', 'data-mc-load-ram-bar', 'data-mc-load-cpu-bar',
    'data-mc-load-ram-label', 'data-mc-load-cpu-label', 'data-mc-load-tips', 'data-mc-view-value', 'data-mc-sim-value', 'data-mc-plugins']) {
    assert.match(markup, new RegExp(attr));
  }
  for (const name of ['resourcePack', 'resourcePackSha1', 'resourcePackPrompt']) assert.match(markup, new RegExp(`name="${name}"`));
  assert.match(markup, /name="resourcePack" maxlength="512"/);
  assert.match(markup, /name="resourcePackSha1" maxlength="40"/);
  assert.match(markup, /name="resourcePackPrompt" maxlength="120"/);
  // One row per plugin, with its size in KB and the action for the state it is in.
  assert.match(markup, /data-plugin="EssentialsX.jar" data-enabled="true">Disable/);
  assert.match(markup, /data-plugin="WorldEdit.jar" data-enabled="false">Enable/);
  assert.match(markup, /2 KB/);
  assert.match(markup, /1 KB/);
  assert.match(markup, /Bukkit/);
  assert.match(markup, /next time the server starts/);

  // Without a plugins list the section explains itself instead of rendering rows.
  for (const plugins of [[], undefined]) {
    const empty = M.minecraftSettingsMarkup({...SERVER, plugins}, M.minecraftServerCopy.en, 'en');
    assert.doesNotMatch(empty, /data-plugin=/);
    assert.match(empty, /No plugins yet/);
    assert.match(empty, /Bukkit/);
  }

  // A compression value already stored outside the usual list stays selectable.
  const custom = M.minecraftSettingsMarkup({...SERVER, networkCompressionThreshold: 99}, M.minecraftServerCopy.en, 'en');
  assert.match(custom, /<option value="99" selected>/);
});

test('picking a preset fills every knob and saves the preset as deltas', async () => {
  const {M, calls, dialog, fields, nether, gc, profile, pills} = setup();
  const pending = M.minecraftSettings();
  await tick();
  pills[0].onclick();
  assert.equal(fields.viewDistance.value, '4');
  assert.equal(fields.simulationDistance.value, '3');
  assert.equal(fields.networkCompressionThreshold.value, '512');
  assert.equal(fields.entityDensity.value, 'reduced');
  assert.equal(nether.getAttribute('aria-checked'), 'false');
  assert.equal(gc.getAttribute('aria-checked'), 'true');
  dialog.returnValue = 'ok';
  dialog.onclose();
  await pending;
  assert.deepEqual(plain(calls.at(-1).options.body), {
    performanceProfile: 'low-ram', viewDistance: 4, simulationDistance: 3, allowNether: false,
    networkCompressionThreshold: 512, gcProfile: 'low-ram-g1gc', entityDensity: 'reduced',
  });
});

test('editing a knob flips the preset to custom and moves the live meter', async () => {
  const {M, dialog, fields, profile, profileHint, ramBar, ramLabel, cpuBar, cpuLabel, tipsBox, viewValue} = setup();
  const pending = M.minecraftSettings();
  await tick();
  // Balanced defaults on a low-RAM phone: 1280 MB of a 2560 MB budget, a medium CPU tier and both tips.
  assert.equal(ramBar.style.width, '50%');
  assert.equal(ramLabel.textContent, '≈ 1280 MB');
  assert.equal(cpuBar.style.width, '66%');
  assert.equal(cpuLabel.textContent, 'Medium');
  assert.match(tipsBox.innerHTML, /Turn off the Nether/);
  assert.match(tipsBox.innerHTML, /Lower the view distance to 5 or less/);
  assert.doesNotMatch(tipsBox.innerHTML, /Lower the memory/);
  assert.equal(viewValue.textContent, '6 of 10 chunks');
  assert.match(profileHint.textContent, /Keeps the full Nether/);

  // A hand-edited slider is no longer a preset, and the meter follows it at once.
  fields.viewDistance.value = '10';
  fields.viewDistance.oninput();
  assert.equal(profile.value, 'custom');
  assert.equal(viewValue.textContent, '10 of 10 chunks');
  assert.equal(cpuBar.style.width, '100%');
  assert.equal(cpuLabel.textContent, 'High');
  assert.match(profileHint.textContent, /Your own mix/);

  // Memory is not part of a preset, so it only moves the meter, and the memory tip appears.
  fields.memoryMb.value = '2048';
  fields.memoryMb.oninput();
  assert.equal(ramBar.style.width, '90%');
  assert.equal(ramLabel.textContent, '≈ 2304 MB');
  assert.match(tipsBox.innerHTML, /Lower the memory/);
  assert.equal(profile.value, 'custom');
  dialog.returnValue = 'cancel';
  dialog.onclose();
  await pending;
});

test('minecraftSettingsBody posts presets, single knobs and the resource pack as deltas', () => {
  const {M} = setup();
  const base = {memoryMb: '1024', players: '5', onlineMode: true, motd: '', performanceProfile: 'balanced',
    viewDistance: '6', simulationDistance: '4', allowNether: true, networkCompressionThreshold: '256',
    gcProfile: 'default', entityDensity: 'default', resourcePack: '', resourcePackSha1: '', requireResourcePack: false, resourcePackPrompt: ''};
  assert.deepEqual(plain(M.minecraftSettingsBody(SERVER, base)), {});
  // A preset writes all six knobs; it never touches memory, players, the name or the pack.
  assert.deepEqual(plain(M.minecraftSettingsBody(SERVER, {...base, performanceProfile: 'low-ram', viewDistance: '4', simulationDistance: '3', allowNether: false, networkCompressionThreshold: '512', gcProfile: 'low-ram-g1gc', entityDensity: 'reduced'})), {
    performanceProfile: 'low-ram', viewDistance: 4, simulationDistance: 3, allowNether: false,
    networkCompressionThreshold: 512, gcProfile: 'low-ram-g1gc', entityDensity: 'reduced'});
  // One knob at a time; 'custom' alone is never posted.
  assert.deepEqual(plain(M.minecraftSettingsBody(SERVER, {...base, viewDistance: '8'})), {viewDistance: 8});
  assert.deepEqual(plain(M.minecraftSettingsBody(SERVER, {...base, entityDensity: 'minimal'})), {entityDensity: 'minimal'});
  assert.deepEqual(plain(M.minecraftSettingsBody(SERVER, {...base, performanceProfile: 'custom'})), {});
  // Clearing a pack that is set posts empty strings; an empty link on a server without one posts nothing.
  const packed = {...SERVER, resourcePack: 'https://packs.example/a.zip', resourcePackSha1: HEX40, requireResourcePack: true, resourcePackPrompt: 'Install it'};
  assert.deepEqual(plain(M.minecraftSettingsBody(packed, base)), {resourcePack: '', resourcePackSha1: '', requireResourcePack: false, resourcePackPrompt: ''});
  // Setting a pack trims the link, lowercases the checksum and flattens the prompt to one line.
  assert.deepEqual(plain(M.minecraftSettingsBody(SERVER, {...base, resourcePack: ' https://packs.example/a.zip ', resourcePackSha1: ` ${'A'.repeat(40)} `, requireResourcePack: true, resourcePackPrompt: ' Install\nthe pack '})), {
    resourcePack: 'https://packs.example/a.zip', resourcePackSha1: HEX40, requireResourcePack: true, resourcePackPrompt: 'Install the pack'});
});

test('minecraftLoadEstimate mirrors the core formula and the low-RAM tips', () => {
  const {M} = setup();
  const balanced = {memoryMb: 1024, players: 5, viewDistance: 6, simulationDistance: 4, allowNether: true, networkCompressionThreshold: 256, gcProfile: 'default', entityDensity: 'default'};
  assert.deepEqual(plain(M.minecraftLoadEstimate(balanced, false)), {estimatedMb: 1280, cpuTier: 'medium', tips: []});
  assert.deepEqual(plain(M.minecraftLoadEstimate(balanced, true)), {estimatedMb: 1280, cpuTier: 'medium', tips: ['nether', 'viewDistance']});
  const lowRam = {memoryMb: 1024, players: 5, viewDistance: 4, simulationDistance: 3, allowNether: false, networkCompressionThreshold: 512, gcProfile: 'low-ram-g1gc', entityDensity: 'reduced'};
  assert.deepEqual(plain(M.minecraftLoadEstimate(lowRam, true)), {estimatedMb: 1280, cpuTier: 'low', tips: []});
  const heavy = {memoryMb: 2048, players: 20, viewDistance: 10, simulationDistance: 8, allowNether: true, networkCompressionThreshold: -1, gcProfile: 'low-ram-g1gc', entityDensity: 'default'};
  assert.deepEqual(plain(M.minecraftLoadEstimate(heavy, true)), {estimatedMb: 2304, cpuTier: 'high', tips: ['memory', 'nether', 'viewDistance']});
  // The presets keep the exact contract values.
  assert.deepEqual(plain(M.MINECRAFT_PRESETS['low-ram']), {viewDistance: 4, simulationDistance: 3, allowNether: false, networkCompressionThreshold: 512, gcProfile: 'low-ram-g1gc', entityDensity: 'reduced'});
  assert.deepEqual(plain(M.MINECRAFT_PRESETS.balanced), {viewDistance: 6, simulationDistance: 4, allowNether: true, networkCompressionThreshold: 256, gcProfile: 'default', entityDensity: 'default'});
});

test('plugin rows post the opposite state, update in place and report failures', async () => {
  const {M, calls, toasts, pluginsBox, dialog} = setup();
  const pending = M.minecraftSettings();
  await tick();
  const button = pluginsBox.buttons.find(b => b.getAttribute('data-plugin') === 'WorldEdit.jar');
  await button.onclick();
  assert.deepEqual(plain(calls.at(-1).options.body), {name: 'WorldEdit.jar', enabled: true});
  assert.equal(button.getAttribute('data-enabled'), 'true');
  assert.equal(button.textContent, 'Disable');
  assert.equal(toasts.length, 0);
  await button.onclick();
  assert.deepEqual(plain(calls.at(-1).options.body), {name: 'WorldEdit.jar', enabled: false});
  assert.equal(button.textContent, 'Enable');
  assert.equal(button.getAttribute('data-enabled'), 'false');

  // A refused toggle keeps the row as it was and explains itself.
  const failing = setup({pluginFailure: '500 Internal Server Error'});
  const pendingFailing = failing.M.minecraftSettings();
  await tick();
  const failingButton = failing.pluginsBox.buttons.find(b => b.getAttribute('data-plugin') === 'WorldEdit.jar');
  await failingButton.onclick();
  assert.equal(failing.toasts.at(-1).msg, "Couldn't change the plugin state");
  assert.equal(failing.toasts.at(-1).bad, true);
  assert.equal(failingButton.getAttribute('data-enabled'), 'false');
  failing.dialog.returnValue = 'cancel';
  failing.dialog.onclose();
  await pendingFailing;

  // A server that could not list its plugins refuses to toggle anything.
  const orphan = {getAttribute: () => 'Nope.jar', setAttribute() {}, textContent: ''};
  assert.equal(await M.minecraftTogglePlugin({...SERVER, plugins: undefined}, orphan, M.minecraftServerCopy.en), null);
  assert.equal(toasts.at(-1).msg, 'Plugins are not available right now. Reopen these settings to try again.');
  assert.equal(toasts.at(-1).bad, true);
  dialog.returnValue = 'cancel';
  dialog.onclose();
  await pending;
});

test('a plugin toggle on a running server offers the same restart prompt as saving settings', async () => {
  const {M, calls, toasts, pluginsBox, asked, dialog} = setup({pluginRestart: true, answer: {checks: []}});
  const pending = M.minecraftSettings();
  await tick();
  const button = pluginsBox.buttons.find(b => b.getAttribute('data-plugin') === 'WorldEdit.jar');
  await button.onclick();
  assert.deepEqual(plain(calls.slice(-2).map(c => [c.path, c.options.method])),
    [['modules/minecraft/plugin', 'POST'], ['services/minecraft/restart', 'POST']]);
  assert.equal(asked.length, 1);
  assert.equal(asked[0].confirm, 'Restart now');
  assert.equal(asked[0].locale, 'en');
  assert.match(asked[0].title, /Restart the server now\?/);
  assert.match(asked[0].text, /until it restarts/);
  // The row shows the new state, and nothing is toasted: the prompt says it all.
  assert.equal(button.getAttribute('data-enabled'), 'true');
  assert.equal(button.textContent, 'Disable');
  assert.equal(toasts.length, 0);
  dialog.returnValue = 'cancel';
  dialog.onclose();
  await pending;
});

test('a plugin toggle that needs no restart stays silent and swaps the row in place', async () => {
  for (const pluginRestart of [false, undefined]) {
    const {M, calls, toasts, pluginsBox, asked, dialog} = setup({pluginRestart, answer: {checks: []}});
    const pending = M.minecraftSettings();
    await tick();
    const button = pluginsBox.buttons.find(b => b.getAttribute('data-plugin') === 'WorldEdit.jar');
    await button.onclick();
    assert.equal(calls.at(-1).path, 'modules/minecraft/plugin');
    assert.ok(calls.every(c => c.path !== 'services/minecraft/restart'));
    assert.equal(asked.length, 0);
    assert.equal(toasts.length, 0);
    assert.equal(button.getAttribute('data-enabled'), 'true');
    assert.equal(button.textContent, 'Disable');
    dialog.returnValue = 'cancel';
    dialog.onclose();
    await pending;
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

test('the dialog leads with the simple controls and hides the advanced blocks in one closed dropdown', () => {
  const {M} = setup();
  const markup = M.minecraftSettingsMarkup(SERVER, M.minecraftServerCopy.en, 'en');
  const at = needle => {
    const index = markup.indexOf(needle);
    assert.ok(index > 0, `${needle} is missing`);
    return index;
  };
  // Everything a first run decides renders above the dropdown that holds the knobs.
  const detailsAt = at('<details class="mc-advanced" data-mc-advanced>');
  for (const needle of ['data-mc-version-box', 'name="memoryMb"', 'name="players"', 'data-mc-online', 'name="motd"']) {
    assert.ok(at(needle) < detailsAt, `${needle} renders above the Advanced dropdown`);
  }
  // And they read in the order a phone needs them: release, heap, players, online gate, name.
  assert.ok(at('data-mc-version-box') < at('name="memoryMb"'));
  assert.ok(at('name="memoryMb"') < at('name="players"'));
  assert.ok(at('name="players"') < at('data-mc-online'));
  assert.ok(at('data-mc-online') < at('name="motd"'));
  assert.ok(at('name="motd"') < detailsAt);
  // Collapsed by default: the details tag carries no open attribute.
  assert.equal(markup.slice(detailsAt, markup.indexOf('>', detailsAt) + 1), '<details class="mc-advanced" data-mc-advanced>');
  const advanced = markup.slice(detailsAt, markup.indexOf('</details>'));
  assert.deepEqual([...advanced.matchAll(/data-mc-section="([^"]+)"/g)].map(m => m[1]), ['performance', 'pack', 'plugins']);
  assert.doesNotMatch(markup, /data-mc-section="basics"/);
  // Each heading opens the block that holds its controls.
  assert.ok(at('data-mc-section="performance"') < at('data-mc-presets'));
  assert.ok(at('data-mc-presets') < at('data-mc-view-value'));
  assert.ok(at('data-mc-section="pack"') < at('name="resourcePack"'));
  assert.ok(at('data-mc-section="plugins"') < at('data-mc-plugin-add'));
  // The summary names the dropdown and carries the chevron its CSS rotates.
  assert.match(advanced, /class="mc-advanced-title">Advanced</);
  assert.match(advanced, /<span class="hint">Optimization, texture pack and \.jar plugins<\/span>/);
  assert.match(advanced, /class="mc-advanced-chev" aria-hidden="true">\[chev-right\]<\/span>/);
  assert.match(advanced, /Performance &amp; Optimization/);
  assert.match(advanced, /Texture \/ Resource Pack \(\.zip link\)/);
  assert.match(advanced, /Plugins \(\.jar\) &amp; Datapacks/);
  // The three blocks are still cards.
  assert.match(html, /\.mc-section \{ display: flex; flex-direction: column/);
});

test('the preset bar stays on one row and the Advanced dropdown styles itself', () => {
  const {M} = setup();
  const markup = M.minecraftSettingsMarkup(SERVER, M.minecraftServerCopy.en, 'en');
  // The pills never wrap, and each takes an equal third with an ellipsis instead of a second line.
  assert.match(html, /\.seg\[data-mc-presets\] \{ display: flex; flex-wrap: nowrap; width: 100%; \}/);
  assert.match(html, /\.seg\[data-mc-presets\] button \{ flex: 1 1 0; min-width: 0; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; padding: 6px 8px; \}/);
  // A 390 px phone still fits the three presets on one line.
  assert.match(html, /@media \(max-width: 520px\) \{\s*\.seg\[data-mc-presets\] button \{ font-size: calc\(12px \* var\(--fs\)\); padding: 6px 4px; \}/);
  // The native details is dressed like the other accordions: no marker, a rotating chevron.
  assert.match(html, /\.mc-advanced > summary \{ display: flex;/);
  assert.match(html, /\.mc-advanced > summary::-webkit-details-marker \{ display: none; \}/);
  assert.match(html, /\.mc-advanced-head \{ display: flex;/);
  assert.match(html, /\.mc-advanced\[open\] > summary \.mc-advanced-chev \{ transform: rotate\(90deg\); \}/);
  assert.match(html, /\.mc-advanced-body \{ display: flex;/);
  // The markup uses the symbol this file ships, not an invented one.
  assert.match(html, /<symbol id="i-chev-right"/);
  assert.match(markup, /\[chev-right\]/);
  assert.doesNotMatch(markup, /chevronRight/);
});

test('the short preset label and the Advanced copy are translated in every locale', () => {
  const {M} = setup();
  const en = M.minecraftServerCopy.en;
  for (const key of ['profileLowRam', 'advancedTitle', 'advancedHint']) {
    assert.ok(en[key], `en.${key} is missing`);
    for (const locale of ['pt-BR', 'ar', 'zh-CN']) {
      assert.ok(M.minecraftServerCopy[locale][key], `${locale}.${key} is missing`);
      assert.notEqual(M.minecraftServerCopy[locale][key], en[key], `${locale}.${key} is still English`);
    }
  }
  // Short enough never to wrap inside a third of the bar, and Western digits only.
  for (const locale of ['en', 'pt-BR', 'ar', 'zh-CN']) {
    const label = M.minecraftServerCopy[locale].profileLowRam;
    assert.ok(label.length <= 16, `${locale}.profileLowRam is too long for one line`);
    assert.doesNotMatch(label, /[\u0660-\u0669]/, `${locale}.profileLowRam uses Arabic-Indic digits`);
  }
  // The phone guidance moved into the hint, with Western digits in Arabic too.
  for (const locale of ['en', 'pt-BR', 'ar', 'zh-CN']) {
    const hint = M.minecraftServerCopy[locale].profileLowRamHint;
    assert.match(hint, /3-4 GB/, `${locale}.profileLowRamHint lost the phone size`);
    assert.match(hint, /A12/, `${locale}.profileLowRamHint lost the phone model`);
    assert.doesNotMatch(hint, /[\u0660-\u0669]/, `${locale}.profileLowRamHint uses Arabic-Indic digits`);
  }
  assert.match(en.profileLowRamHint, /phone/);
  assert.match(M.minecraftServerCopy['pt-BR'].profileLowRamHint, /celular/);
  assert.equal(en.advancedTitle, 'Advanced');
  assert.equal(en.advancedHint, 'Optimization, texture pack and .jar plugins');
});

test('the texture pack section shows an active badge and a one-click removal', async () => {
  const {M} = setup();
  const packed = {...SERVER, resourcePack: 'https://cdn.example.com/packs/pack.zip', resourcePackSha1: HEX40,
    requireResourcePack: true, resourcePackPrompt: 'Install it'};
  const active = M.minecraftSettingsMarkup(packed, M.minecraftServerCopy.en, 'en');
  assert.match(active, /data-mc-pack-chip/);
  assert.match(active, /data-mc-pack-name>Active pack: pack\.zip</);
  assert.match(active, /data-mc-pack-clear>Remove texture pack<\/button>/);
  assert.doesNotMatch(active, /data-mc-pack-empty/);

  const empty = M.minecraftSettingsMarkup(SERVER, M.minecraftServerCopy.en, 'en');
  assert.match(empty, /data-mc-pack-empty/);
  assert.match(empty, /No texture pack yet/);
  assert.doesNotMatch(empty, /data-mc-pack-chip/);

  // The web helper and MinecraftCore.resourcePackName agree on what a link points at.
  assert.equal(M.minecraftPackName('https://cdn.example.com/packs/pack.zip'), 'pack.zip');
  assert.equal(M.minecraftPackName('http://example.com/My Pack.zip'), 'My Pack.zip');
  assert.equal(M.minecraftPackName('https://cdn.example.com/pack.zip?v=2#top'), 'pack.zip');
  assert.equal(M.minecraftPackName('https://cdn.example.com'), 'cdn.example.com');
  assert.equal(M.minecraftPackName(''), '');
  assert.equal(M.minecraftPackName(null), '');
});

test('the active pack badge follows the link field and its removal button is wired', async () => {
  const {M, packBadge, packClear, fields, dialog} = setup();
  const pending = M.minecraftSettings();
  await tick();
  assert.match(packBadge.innerHTML, /data-mc-pack-empty/);
  fields.resourcePack.value = 'https://cdn.example.com/packs/pack.zip';
  fields.resourcePack.oninput();
  assert.match(packBadge.innerHTML, /data-mc-pack-name>Active pack: pack\.zip</);
  assert.equal(typeof packClear.onclick, 'function');
  dialog.returnValue = 'cancel';
  dialog.onclose();
  await pending;
});

test('removing the texture pack clears the link, checksum, prompt and requirement in one tap', async () => {
  const packed = {...SERVER, resourcePack: 'https://cdn.example.com/pack.zip', resourcePackSha1: HEX40,
    requireResourcePack: true, resourcePackPrompt: 'Install it'};
  const {M, calls, toasts, refreshes, fields, packRequire} = setup({server: packed});
  fields.resourcePack.value = packed.resourcePack;
  fields.resourcePackSha1.value = packed.resourcePackSha1;
  fields.resourcePackPrompt.value = packed.resourcePackPrompt;
  packRequire.setAttribute('aria-checked', 'true');
  let repainted = 0;
  const saved = await M.minecraftClearPack(packed, {elements: fields}, M.minecraftServerCopy.en, () => { repainted++; });
  assert.equal(repainted, 1, 'the badge is repainted at once');
  assert.deepEqual(plain(calls.map(c => [c.path, c.options.method])), [['modules/minecraft/server', 'POST']]);
  assert.deepEqual(plain(calls[0].options.body), {
    resourcePack: '', resourcePackSha1: '', resourcePackPrompt: '', requireResourcePack: false,
  });
  assert.equal(fields.resourcePack.value, '');
  assert.equal(fields.resourcePackSha1.value, '');
  assert.equal(fields.resourcePackPrompt.value, '');
  assert.equal(packRequire.getAttribute('aria-checked'), 'false');
  assert.equal(toasts.at(-1).msg, 'Texture pack removed');
  assert.equal(refreshes.length, 1);
  assert.equal(saved.restart, false);

  // A refused clear explains itself and leaves the form as the user left it.
  const failing = setup({failure: '500 Internal Server Error'});
  const refused = await failing.M.minecraftClearPack(SERVER, {elements: failing.fields}, failing.M.minecraftServerCopy.en, () => {});
  assert.equal(refused, null);
  assert.equal(failing.toasts.at(-1).msg, '500 Internal Server Error');
  assert.equal(failing.toasts.at(-1).bad, true);
});

test('the plugin section wires the hidden .jar picker, the upload fetch and the remove actions', () => {
  const {M} = setup();
  const markup = M.minecraftSettingsMarkup(SERVER, M.minecraftServerCopy.en, 'en');
  assert.match(markup, /data-mc-plugin-add>/);
  assert.match(markup, /data-mc-plugin-add-label>Add plugin \(\.jar\)</);
  assert.match(markup, /<input type="file" accept="\.jar,application\/java-archive,application\/octet-stream" data-mc-plugin-file hidden>/);
  assert.match(markup, /data-plugin="EssentialsX.jar" data-enabled="true">Disable/);
  assert.match(markup, /data-plugin-remove="EssentialsX.jar"/);
  assert.match(markup, /data-plugin-remove="WorldEdit.jar"/);
  const row = M.minecraftPluginRow({name: 'EssentialsX.jar', enabled: true, sizeBytes: 2048}, M.minecraftServerCopy.en);
  assert.match(row, /2 KB/);
  assert.match(row, /data-plugin-remove="EssentialsX\.jar"[^>]*>Remove</);
});

test('adding a plugin uploads the raw .jar with the session headers and refreshes the list', async () => {
  const {M, addBtn, addLabel, jarFile, fetches, toasts, pluginsBox, dialog} = setup();
  const pending = M.minecraftSettings();
  await tick();
  assert.deepEqual(pluginsBox.removers.map(b => b.getAttribute('data-plugin-remove')), ['EssentialsX.jar', 'WorldEdit.jar']);
  addBtn.onclick();
  assert.equal(jarFile.clicks, 1, 'the button opens the hidden picker');
  const file = {name: 'New Plugin.jar', size: 8, type: 'application/java-archive'};
  jarFile.files = [file];
  const uploading = jarFile.onchange();
  assert.equal(addBtn.disabled, true, 'the button shows a loading state at once');
  assert.equal(addLabel.textContent, 'Uploading New Plugin.jar…');
  await uploading;
  assert.equal(fetches.length, 1);
  assert.equal(fetches[0].target, '/api/modules/minecraft/plugin/upload?name=New%20Plugin.jar');
  assert.equal(fetches[0].options.method, 'POST');
  assert.equal(fetches[0].options.body, file);
  assert.equal(fetches[0].options.credentials, 'same-origin');
  assert.deepEqual(plain(fetches[0].options.headers), {'X-Homedroid-Request': '1', 'Content-Type': 'application/octet-stream'});
  assert.equal(toasts.at(-1).msg, 'Plugin added');
  assert.equal(toasts.at(-1).bad, false);
  assert.deepEqual(pluginsBox.removers.map(b => b.getAttribute('data-plugin-remove')), ['EssentialsX.jar', 'WorldEdit.jar', 'New.jar']);
  assert.equal(addBtn.disabled, false);
  assert.equal(addLabel.textContent, 'Add plugin (.jar)');
  assert.equal(jarFile.value, '');
  dialog.returnValue = 'cancel';
  dialog.onclose();
  await pending;
});

test('a running server offers the same restart prompt after an upload or a removal', async () => {
  const uploaded = setup({uploadRestart: true, answer: {checks: []}});
  assert.equal(uploaded.asked.length, 0);
  await uploaded.M.minecraftUploadPlugin({plugins: []}, {name: 'New.jar'}, uploaded.M.minecraftServerCopy.en, null);
  assert.equal(uploaded.asked.length, 1);
  assert.match(uploaded.asked[0].title, /Restart the server now\?/);
  assert.deepEqual(uploaded.calls.map(c => [c.path, c.options.method]), [['services/minecraft/restart', 'POST']]);

  const removed = setup({pluginRestart: true, answer: {checks: []}});
  const pending = removed.M.minecraftSettings();
  await tick();
  const button = removed.pluginsBox.removers.find(b => b.getAttribute('data-plugin-remove') === 'WorldEdit.jar');
  await button.onclick();
  // One question for the removal itself, one for the restart a running server needs afterwards.
  assert.deepEqual(removed.asked.map(a => a.title.slice(0, 18)), ['Remove plugin?', 'Restart the server']);
  assert.equal(removed.asked[1].confirm, 'Restart now');
  assert.deepEqual(removed.calls.slice(-2).map(c => [c.path, c.options.method]),
    [['modules/minecraft/plugin/delete', 'POST'], ['services/minecraft/restart', 'POST']]);
  removed.dialog.returnValue = 'cancel';
  removed.dialog.onclose();
  await pending;
});

test('the upload refuses non-jars, HTTP errors and expired sessions', async () => {
  const notJar = setup();
  assert.equal(await notJar.M.minecraftUploadPlugin({plugins: []}, {name: 'notes.txt'}, notJar.M.minecraftServerCopy.en, null), null);
  assert.equal(notJar.fetches.length, 0, 'nothing is sent for a file that is not a .jar');
  assert.equal(notJar.toasts.at(-1).msg, 'Choose a .jar file');
  assert.equal(notJar.toasts.at(-1).bad, true);

  const tooBig = setup({fetchStatus: 400, uploadPayload: {error: 'Plugins must be 64 MB or smaller'}});
  assert.equal(await tooBig.M.minecraftUploadPlugin({plugins: []}, {name: 'Huge.jar'}, tooBig.M.minecraftServerCopy.en, null), null);
  assert.equal(tooBig.toasts.at(-1).msg, 'Plugins must be 64 MB or smaller');
  assert.equal(tooBig.toasts.at(-1).bad, true);

  const offline = setup({fetchError: 'Failed to fetch'});
  assert.equal(await offline.M.minecraftUploadPlugin({plugins: []}, {name: 'New.jar'}, offline.M.minecraftServerCopy.en, null), null);
  assert.equal(offline.toasts.at(-1).msg, 'Failed to fetch');

  const expired = setup({fetchStatus: 401});
  assert.equal(await expired.M.minecraftUploadPlugin({plugins: []}, {name: 'New.jar'}, expired.M.minecraftServerCopy.en, null), null);
  assert.equal(expired.logins.length, 1, 'an expired session asks for the password again');
  assert.equal(expired.toasts.at(-1).msg, "Couldn't add the plugin");
});

test('removing a plugin confirms first, deletes it and redraws the list in place', async () => {
  const {M, calls, toasts, pluginsBox, asked, dialog} = setup({answer: {checks: []}});
  const pending = M.minecraftSettings();
  await tick();
  const remove = pluginsBox.removers.find(b => b.getAttribute('data-plugin-remove') === 'WorldEdit.jar');
  await remove.onclick();
  assert.equal(asked.length, 1);
  assert.match(asked[0].title, /Remove plugin\?/);
  assert.match(asked[0].text, /WorldEdit\.jar is deleted from the plugins folder/);
  assert.equal(asked[0].confirm, 'Remove');
  assert.equal(asked[0].danger, true);
  assert.equal(asked[0].locale, 'en');
  const del = calls.find(c => c.path === 'modules/minecraft/plugin/delete');
  assert.deepEqual(plain(del.options.body), {name: 'WorldEdit.jar'});
  assert.equal(toasts.at(-1).msg, 'Plugin removed');
  assert.deepEqual(pluginsBox.removers.map(b => b.getAttribute('data-plugin-remove')), ['EssentialsX.jar']);
  dialog.returnValue = 'cancel';
  dialog.onclose();
  await pending;

  // Declining the confirmation deletes nothing; a refused delete keeps the row.
  const declined = setup({answer: null});
  const pendingDeclined = declined.M.minecraftSettings();
  await tick();
  await declined.pluginsBox.removers[0].onclick();
  assert.equal(declined.calls.filter(c => c.path === 'modules/minecraft/plugin/delete').length, 0);
  assert.deepEqual(declined.pluginsBox.removers.map(b => b.getAttribute('data-plugin-remove')), ['EssentialsX.jar', 'WorldEdit.jar']);
  declined.dialog.returnValue = 'cancel';
  declined.dialog.onclose();
  await pendingDeclined;

  const failing = setup({answer: {checks: []}, deleteFailure: '409 Plugin is locked'});
  const pendingFailing = failing.M.minecraftSettings();
  await tick();
  await failing.pluginsBox.removers[0].onclick();
  assert.equal(failing.toasts.at(-1).msg, '409 Plugin is locked');
  assert.equal(failing.toasts.at(-1).bad, true);
  assert.deepEqual(failing.pluginsBox.removers.map(b => b.getAttribute('data-plugin-remove')), ['EssentialsX.jar', 'WorldEdit.jar']);
  failing.dialog.returnValue = 'cancel';
  failing.dialog.onclose();
  await pendingFailing;
});

test('the new plugin and pack copy exists in every locale and stays translated', () => {
  const {M} = setup();
  const en = M.minecraftServerCopy.en;
  for (const key of ['perfSection', 'advancedTitle', 'advancedHint', 'packSection', 'packActive', 'packNone', 'packRemove', 'packRemoved',
    'packRemoveFailed', 'pluginsSection', 'pluginAdd', 'pluginAddHint', 'pluginUploading', 'pluginUploaded',
    'pluginUploadFailed', 'pluginJarOnly', 'pluginRemove', 'pluginRemoveTitle', 'pluginRemoveText', 'pluginRemoved',
    'pluginRemoveFailed']) {
    assert.ok(en[key], `en.${key} is missing`);
  }
  for (const locale of ['pt-BR', 'ar', 'zh-CN']) {
    for (const key of ['perfSection', 'advancedTitle', 'advancedHint', 'packSection', 'packActive', 'packNone', 'packRemove',
      'pluginAdd', 'pluginAddHint', 'pluginUploading', 'pluginUploaded', 'pluginRemove', 'pluginRemoveTitle',
      'pluginRemoveText', 'pluginRemoved']) {
      assert.notEqual(M.minecraftServerCopy[locale][key], en[key], `${locale}.${key} is still English`);
    }
  }
});

test('ask opens its own transient dialog when #modal is already open and leaves the sheet intact', async () => {
  const {M, dialog, form, madeDialogs, body} = setup();
  dialog.open = true;
  form.innerHTML = 'settings sheet';
  const sheetOnclose = () => {};
  dialog.onclose = sheetOnclose;

  const cancelled = M.ask({title: 'Restart the server now?', text: 'Players drop for a moment.'});
  assert.equal(madeDialogs.length, 1, 'a nested dialog is created');
  const nested = madeDialogs[0];
  assert.equal(nested.getAttribute('data-ask-nested'), '');
  assert.equal(nested.open, true, 'the nested dialog was shown');
  assert.ok(body.appended.includes(nested), 'it is appended to the body so it lands in the top layer');
  assert.match(nested.innerHTML, /^<form method="dialog">/);
  assert.match(nested.innerHTML, /Restart the server now\?/);
  assert.doesNotMatch(nested.innerHTML, /id="modalTitle"/, 'a nested question drops the duplicate title id');
  // The open sheet keeps its own content, its own handler and its open state.
  assert.equal(form.innerHTML, 'settings sheet');
  assert.equal(dialog.onclose, sheetOnclose);
  assert.equal(dialog.open, true);
  nested.close('cancel');
  assert.equal(await cancelled, null);
  assert.equal(nested.removed, true, 'the nested dialog leaves the DOM once it closes');

  const confirmed = M.ask({title: 'Restart the server now?'});
  const second = madeDialogs[1];
  assert.equal(second.getAttribute('data-ask-nested'), '');
  second.close('ok');
  assert.deepEqual(plain(await confirmed), {checks: [], value: ''});
  assert.equal(second.removed, true);
  assert.equal(dialog.open, true, '#modal never closes behind the question');
});

test('ask reuses #modal whenever it is closed', async () => {
  const {M, dialog, form, madeDialogs} = setup();
  assert.equal(dialog.open, false);
  const pending = M.ask({title: 'Remove plugin?', text: 'WorldEdit.jar is deleted from the plugins folder.'});
  assert.equal(madeDialogs.length, 0, 'no transient dialog when the shared modal is free');
  assert.match(form.innerHTML, /Remove plugin\?/);
  assert.match(form.innerHTML, /WorldEdit\.jar is deleted/);
  assert.match(form.innerHTML, /id="modalTitle"/, 'the shared modal keeps its title id');
  assert.equal(dialog.open, true, 'the shared modal was shown');
  dialog.close('ok');
  assert.deepEqual(plain(await pending), {checks: [], value: ''});
  assert.equal(dialog.open, false);
});

test('plugin and pack actions prompt for a restart in a nested dialog without wiping the sheet', async () => {
  // An upload: one nested restart prompt, and the settings form underneath it is untouched.
  const uploaded = setup({uploadRestart: true});
  uploaded.dialog.open = true;
  uploaded.form.innerHTML = 'settings sheet';
  const uploading = uploaded.M.minecraftUploadPlugin({plugins: []}, {name: 'New.jar'}, uploaded.M.minecraftServerCopy.en, null);
  await tick();
  assert.equal(uploaded.madeDialogs.length, 1);
  assert.equal(uploaded.madeDialogs[0].getAttribute('data-ask-nested'), '');
  assert.match(uploaded.madeDialogs[0].innerHTML, /Restart the server now\?/);
  assert.equal(uploaded.form.innerHTML, 'settings sheet', 'the sheet the user is editing survives');
  uploaded.madeDialogs[0].close('ok');
  await uploading;
  assert.deepEqual(plain(uploaded.calls.map(c => [c.path, c.options.method])), [['services/minecraft/restart', 'POST']]);
  assert.equal(uploaded.form.innerHTML, 'settings sheet');

  // A removal asks twice: the confirmation first, then the restart the running server needs.
  const removed = setup({pluginRestart: true});
  removed.dialog.open = true;
  removed.form.innerHTML = 'settings sheet';
  const localServer = {...SERVER, plugins: SERVER.plugins.map(pl => ({...pl}))};
  removed.M.minecraftRenderPlugins(localServer, removed.pluginsBox, removed.M.minecraftServerCopy.en);
  const worldEdit = removed.pluginsBox.removers.find(b => b.getAttribute('data-plugin-remove') === 'WorldEdit.jar');
  const removing = worldEdit.onclick();
  await tick();
  assert.equal(removed.madeDialogs.length, 1, 'the confirmation comes first');
  assert.match(removed.madeDialogs[0].innerHTML, /Remove plugin\?/);
  removed.madeDialogs[0].close('ok');
  await tick();
  assert.equal(removed.madeDialogs.length, 2, 'then the restart prompt');
  assert.equal(removed.madeDialogs[1].getAttribute('data-ask-nested'), '');
  assert.match(removed.madeDialogs[1].innerHTML, /Restart the server now\?/);
  removed.madeDialogs[1].close('ok');
  await removing;
  assert.deepEqual(plain(removed.calls.map(c => [c.path, c.options.method])),
    [['modules/minecraft/plugin/delete', 'POST'], ['services/minecraft/restart', 'POST']]);
  assert.equal(removed.form.innerHTML, 'settings sheet', 'the confirmation and the prompt both leave it alone');

  // Clearing the pack saves first, then asks for the same restart.
  const cleared = setup({saved: {...SERVER, restart: true}});
  cleared.dialog.open = true;
  cleared.form.innerHTML = 'settings sheet';
  const clearing = cleared.M.minecraftClearPack({...SERVER}, {elements: cleared.fields}, cleared.M.minecraftServerCopy.en, () => {});
  await tick();
  assert.equal(cleared.madeDialogs.length, 1);
  assert.equal(cleared.madeDialogs[0].getAttribute('data-ask-nested'), '');
  assert.match(cleared.madeDialogs[0].innerHTML, /Restart the server now\?/);
  cleared.madeDialogs[0].close('ok');
  await clearing;
  assert.deepEqual(plain(cleared.calls.map(c => [c.path, c.options.method])),
    [['modules/minecraft/server', 'POST'], ['services/minecraft/restart', 'POST']]);
  assert.equal(cleared.form.innerHTML, 'settings sheet');
});
