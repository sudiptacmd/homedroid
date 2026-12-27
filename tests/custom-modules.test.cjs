// Run with node --test tests/custom-modules.test.cjs (no dependencies).
// Verifies the OpenMausBot and Gentle Shell catalog modules (including optional gentle-shell-server).
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const vm = require('node:vm');
const {spawnSync} = require('node:child_process');

const catalog = JSON.parse(fs.readFileSync('app/src/main/assets/apps.json', 'utf8'));
const resources = JSON.parse(fs.readFileSync('app/src/main/assets/resources.json', 'utf8'));
const dashboard = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');

function checkShSyntax(label, script) {
  const res = spawnSync('sh', ['-n'], {input: script, encoding: 'utf8'});
  assert.equal(res.status, 0, `${label} has invalid sh syntax: ${res.stderr}`);
}

test('openmausbot catalog module is configured for Alpine/proot supervision', () => {
  const app = catalog.find(a => a.id === 'openmausbot');
  assert.ok(app, 'openmausbot missing from apps.json');
  assert.equal(app.port, 8799);
  assert.equal(app.openable, false);
  assert.deepEqual(app.arches, ['arm64', 'amd64']);
  assert.deepEqual(app.update, {kind: 'npm', package: 'openmausbot'});
  assert.deepEqual(app.data, ['/root/.openmausbot']);
  assert.equal(app.env.IS_SANDBOX, '1');
  assert.equal(app.env.OMB_BROWSER_SCREEN, '1280x720');
  assert.match(app.install, /npm install -g --force openmausbot@latest/);
  assert.match(app.run.join(' '), /serve --no-pair/);
  // Optional Obscura browser: served on loopback CDP and handed to agent-browser.
  assert.match(app.run[2], /obscura serve --port 9222/);
  assert.match(app.run[2], /export AGENT_BROWSER_CDP=http:\/\/127\.0\.0\.1:9222/);
  assert.match(app.run[2], /if \[ -x \/usr\/local\/bin\/obscura \]/);
  // Obscura ships with the module: pinned release, checked against its SHA-256, installed atomically.
  assert.match(app.install, /^OBS_VER=0\.2\.9$/m);
  assert.match(app.install, /aarch64\) OBS_T=aarch64-linux; OBS_SUM=ef709abd0ebe8f1c777c8bf6b143420a9469a4982e3426f3eb626adcf029a527 ;;/);
  assert.match(app.install, /x86_64\)  OBS_T=x86_64-linux; OBS_SUM=c96b3997f6a9993b113d3f680d4c0799583dace51bc6329803b34d9ec9c71b25 ;;/);
  assert.match(app.install, /releases\/download\/v\$OBS_VER\/obscura-\$OBS_T\.tar\.gz/);
  assert.match(app.install, /sha256sum -c -/);
  assert.ok(app.install.indexOf('mv /opt/obscura.new /opt/obscura') > app.install.indexOf('sha256sum -c -'), 'Obscura is only swapped in after its checksum passes');
  // agent-browser musl binary ships with the module: pinned release, SHA-256 checked, installed atomically.
  assert.match(app.install, /^AB_VER=0\.45\.0$/m);
  assert.match(app.install, /aarch64\) AB_T=linux-musl-arm64; AB_SUM=d219949cf44801cc9146fd346849970d858458eec8f49bcfe53c475f7c392fb3 ;;/);
  assert.match(app.install, /x86_64\)  AB_T=linux-musl-x64;   AB_SUM=2f546d64dcf5faca94b8b98effa78233ffe25de1d7b78c8392ac444e6e9858b3 ;;/);
  assert.match(app.install, /vercel-labs\/agent-browser\/releases\/download\/v\$AB_VER\/agent-browser-\$AB_T/);
  assert.match(app.install, /AB_DIR="\/root\/\.openmausbot\/tools\/agent-browser\/\$AB_VER"/);
  const abSumIdx = app.install.indexOf('echo "$AB_SUM  $tmp/agent-browser" | sha256sum -c -');
  const abMvIdx = app.install.indexOf('mv "$AB_DIR/agent-browser.new" "$AB_DIR/agent-browser"');
  assert.ok(abSumIdx !== -1 && abMvIdx > abSumIdx, 'agent-browser is only swapped in after its checksum passes');
  assert.match(app.uninstall, /rm -rf \/opt\/obscura \/usr\/local\/bin\/obscura/);
  checkShSyntax('openmausbot.install', app.install);
  checkShSyntax('openmausbot.uninstall', app.uninstall);
  checkShSyntax('openmausbot.run', app.run[2]);
});

test('openmausbot run script idempotently seeds Obscura CDP config without clobbering user settings', () => {
  const app = catalog.find(a => a.id === 'openmausbot');
  const m = app.run[2].match(/node -e '([\s\S]*?)' \|\| true/);
  assert.ok(m, 'openmausbot.run must contain the idempotent node config seeder');
  const seeder = m[1];
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'omb-cfg-'));
  try {
    const cfgPath = path.join(dir, 'config.json');
    const runSeed = () => {
      const res = spawnSync(process.execPath, ['-e', seeder], {
        env: {...process.env, OMB_CONFIG: cfgPath},
        encoding: 'utf8',
      });
      assert.equal(res.status, 0, res.stderr);
    };

    // 1. Missing config.json -> creates attachCdpUrl + obscura-chrome profile.
    runSeed();
    const fresh = JSON.parse(fs.readFileSync(cfgPath, 'utf8'));
    assert.equal(fresh.browserEngine.attachCdpUrl, 'http://127.0.0.1:9222');
    assert.deepEqual(fresh.browserProfiles, [
      {id: 'obscura-chrome', name: 'Obscura Chrome', browser: 'chrome'},
    ]);

    // 2. Existing custom config -> preserves custom attachCdpUrl, other keys, and appends profile once.
    fs.writeFileSync(cfgPath, JSON.stringify({
      defaultModelSelection: 'openaiCompat/qwen3.6',
      browserEngine: {attachCdpUrl: 'http://127.0.0.1:9333', idleTimeoutMinutes: 5},
      browserProfiles: [{id: 'work', name: 'Work', browser: 'chrome'}],
    }, null, 2));
    runSeed();
    runSeed(); // second run must not duplicate obscura-chrome
    const merged = JSON.parse(fs.readFileSync(cfgPath, 'utf8'));
    assert.equal(merged.defaultModelSelection, 'openaiCompat/qwen3.6');
    assert.equal(merged.browserEngine.attachCdpUrl, 'http://127.0.0.1:9333');
    assert.equal(merged.browserEngine.idleTimeoutMinutes, 5);
    assert.deepEqual(merged.browserProfiles, [
      {id: 'work', name: 'Work', browser: 'chrome'},
      {id: 'obscura-chrome', name: 'Obscura Chrome', browser: 'chrome'},
    ]);

    // 3. Malformed config.json -> left untouched, exits cleanly.
    fs.writeFileSync(cfgPath, '{not-valid-json');
    runSeed();
    assert.equal(fs.readFileSync(cfgPath, 'utf8'), '{not-valid-json');
  } finally {
    fs.rmSync(dir, {recursive: true, force: true});
  }
});

test('gentle-engram catalog module installs standalone Engram memory server and Postgres for optional Cloud', () => {
  const app = catalog.find(a => a.id === 'gentle-engram');
  assert.ok(app, 'gentle-engram missing from apps.json');
  assert.equal(app.port, 7437);
  assert.equal(app.openable, false);
  assert.deepEqual(app.arches, ['arm64', 'amd64']);
  assert.deepEqual(app.update, {kind: 'manual'});
  assert.deepEqual(app.data, ['/root/.engram', '/var/lib/engram-cloud/postgres']);
  assert.equal(app.env.ENGRAM_HOST, '127.0.0.1');
  assert.equal(app.env.ENGRAM_PORT, '7437');
  assert.match(app.install, /postgresql su-exec/);
  assert.match(app.install, /Gentleman-Programming\/engram/);
  assert.match(app.install, /checksums\.txt/);
  assert.match(app.install, /sha256sum -c/);
  assert.match(app.install, /mv "\$TMP\/engram" \/usr\/local\/bin\/engram\.new/);
  assert.match(app.run.join(' '), /engram/);
  assert.match(app.run.join(' '), /serve/);
  checkShSyntax('gentle-engram.install', app.install);
  checkShSyntax('gentle-engram.uninstall', app.uninstall);
  checkShSyntax('gentle-engram.run', app.run[2]);
});

test('gentle-shell catalog module installs gentle-shell, requires gentle-engram, and runs optional gentle-shell-server', () => {
  const app = catalog.find(a => a.id === 'gentle-shell');
  assert.ok(app, 'gentle-shell missing from apps.json');
  assert.equal(app.port, 2222);
  assert.equal(app.openable, false);
  assert.deepEqual(app.arches, ['arm64', 'amd64']);
  assert.deepEqual(app.update, {kind: 'npm', package: 'gentle-pi', extraPackages: ['@earendil-works/pi-coding-agent']});
  assert.deepEqual(app.requires, ['gentle-engram']);
  assert.deepEqual(app.after, ['gentle-engram']);
  assert.deepEqual(app.data, ['/root/.gentle-shell']);
  assert.deepEqual(app.run, []);
  assert.equal(app.env.IS_SANDBOX, '1');
  assert.equal(app.env.ENGRAM_PORT, '7437');
  assert.match(app.install, /npm install -g --force gentle-pi@latest @earendil-works\/pi-coding-agent@latest/);
  assert.match(app.install, /openssh-server openssh-client/);
  assert.match(app.install, /mkdir -p \/root\/\.ssh && chmod 700 \/root\/\.ssh/);
  assert.match(app.install, /ssh-keygen -t ed25519 -N "" -f \/root\/\.ssh\/id_ed25519 -C "homedroid-gentle-shell"/);
  assert.match(app.install, /AuthorizedKeysFile \/etc\/ssh\/authorized_keys_homedroid \/etc\/ssh\/authorized_keys_root \.ssh\/authorized_keys/);
  assert.match(app.install, /AllowTcpForwarding yes/);
  assert.doesNotMatch(app.install, /GSSAPIAuthentication/);
  assert.match(app.install, /SetEnv PATH=\/root\/\.local\/bin:\/usr\/local\/sbin:\/usr\/local\/bin:\/usr\/sbin:\/usr\/bin:\/sbin:\/bin HOME=\/root SHELL=\/bin\/bash GENTLE_SHELL_TAILSCALE=\/tmp\/homedroid-tailscale/);
  assert.doesNotMatch(app.install, /Gentleman-Programming\/engram/);
  assert.doesNotMatch(app.uninstall, /\/usr\/local\/bin\/engram/);
  assert.match(app.install, /Gentleman-Programming\/gentle-shell-gpui/);
  assert.match(app.install, /SHA256SUMS/);
  assert.match(app.install, /sha256sum -c/);
  assert.match(app.install, /mv "\$GSS_BIN" \/usr\/local\/bin\/gentle-shell-server\.new/);
  checkShSyntax('gentle-shell.install', app.install);
  checkShSyntax('gentle-shell.uninstall', app.uninstall);
});

test('openmausbot, gentle-engram and gentle-shell have resource estimates, glyphs and settings hook', () => {
  for (const id of ['openmausbot', 'gentle-engram', 'gentle-shell']) {
    assert.ok(resources[id], `${id} missing from resources.json`);
    assert.match(dashboard, new RegExp(`\\['${id}',\\s*'[a-z]+'\\]`));
  }
  assert.match(dashboard, /data-act="gsSettings"/);
  assert.match(dashboard, /modules\/gentle-shell\/server/);
  assert.match(dashboard, /data-act="engramSettings"/);
  assert.match(dashboard, /data-act="engramCredentials"/);
  assert.match(dashboard, /modules\/gentle-engram\/cloud/);
});

test('openmausbotPairCopy has parity across all 6 dashboard locales and openmausbotInfo renders all states', () => {
  const start = dashboard.indexOf('const openmausbotPairCopy = {');
  const end = dashboard.indexOf('function tailscaleInfo(t) {', start);
  assert.ok(start !== -1 && end > start, 'openmausbotPairCopy/openmausbotInfo block missing');
  const snippet = dashboard.slice(start, end);
  let activeLocale = 'en';
  const ctx = vm.createContext({
    moduleConnectionLocale: () => activeLocale,
    icon: name => `<svg data-icon="${name}"></svg>`,
    esc: s => String(s ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;'),
    appUrl: port => `http://phone.local:${port}`,
  });
  vm.runInContext(`${snippet}\nthis.copy = openmausbotPairCopy; this.render = openmausbotInfo;`, ctx);

  const locales = ['en', 'pt-BR', 'es', 'ar', 'ru', 'zh-TW'];
  assert.deepEqual(Object.keys(ctx.copy).sort(), [...locales].sort());
  const expectedKeys = Object.keys(ctx.copy.en).sort();
  for (const loc of locales) {
    assert.deepEqual(Object.keys(ctx.copy[loc]).sort(), expectedKeys, `locale ${loc} key mismatch`);
    for (const k of expectedKeys) assert.ok(ctx.copy[loc][k].trim().length > 0, `empty ${loc}.${k}`);
  }

  // Active pairing code with explicit URL
  const withCode = ctx.render({
    pairedCount: 0,
    needsPair: true,
    code: 'ABCD-1234',
    url: 'https://phone.ts.net:8799/pair#code=ABCD-1234',
    remainingSec: 125,
  });
  assert.match(withCode, /class="pair-code">ABCD-1234</);
  assert.match(withCode, /data-act="copy" data-text="ABCD-1234"/);
  assert.match(withCode, /href="https:\/\/phone\.ts\.net:8799\/pair#code=ABCD-1234"/);
  assert.match(withCode, /data-act="ombPair"/);
  assert.match(withCode, /2:05/);
  // Copy, Open and New code sit in their own wrapping row so they never overflow a narrow module card.
  assert.match(withCode, /^<div class="notice info wrap"/);
  assert.match(withCode, /<div class="notice-actions"><button[^>]*data-act="copy"[\s\S]*<a class="btn primary sm"[\s\S]*data-act="ombPair"[^>]*>[^<]*<\/button><\/div><\/div>$/);
  assert.match(dashboard, /\.notice-actions \{[^}]*flex-basis: 100%[^}]*flex-wrap: wrap/);

  // Active pairing code without URL falls back to appUrl(8799)
  const fallback = ctx.render({pairedCount: 1, needsPair: false, code: 'WXYZ-5678', remainingSec: 60});
  assert.match(fallback, /href="http:\/\/phone\.local:8799\/pair#code=WXYZ-5678"/);

  // First-time prompt without code yet
  activeLocale = 'es';
  const needsPair = ctx.render({pairedCount: 0, needsPair: true});
  assert.match(needsPair, /Empareja tu primer dispositivo/);
  assert.match(needsPair, /data-act="ombPair"/);

  // Already paired and no active code renders nothing
  assert.equal(ctx.render({pairedCount: 2, needsPair: false}), '');
  assert.equal(ctx.render(null), '');
});

test('gentleShellCardCopy has parity across all 6 dashboard locales and gentleShellInfo renders all states', () => {
  const start = dashboard.indexOf('const gentleShellCardCopy = {');
  const end = dashboard.indexOf('const openmausbotPairCopy = {', start);
  assert.ok(start !== -1 && end > start, 'gentleShellCardCopy/gentleShellInfo block missing');
  const snippet = dashboard.slice(start, end);
  let activeLocale = 'en';
  const ctx = vm.createContext({
    moduleConnectionLocale: () => activeLocale,
    icon: name => `<svg data-icon="${name}"></svg>`,
    esc: s => String(s ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;'),
  });
  vm.runInContext(`${snippet}\nthis.copy = gentleShellCardCopy; this.render = gentleShellInfo;`, ctx);

  const locales = ['en', 'pt-BR', 'es', 'ar', 'ru', 'zh-TW'];
  assert.deepEqual(Object.keys(ctx.copy).sort(), [...locales].sort());
  const expectedKeys = Object.keys(ctx.copy.en).sort();
  for (const loc of locales) {
    assert.deepEqual(Object.keys(ctx.copy[loc]).sort(), expectedKeys, `locale ${loc} key mismatch`);
    for (const k of expectedKeys) assert.ok(ctx.copy[loc][k].trim().length > 0, `empty ${loc}.${k}`);
  }

  // Disabled server renders nothing
  assert.equal(ctx.render({gentleShellServer: false, gentleShellSshTarget: 'ssh://root@phone.ts.net:2222'}), '');
  assert.equal(ctx.render(null), '');

  // Ready with SSH target, keys present, phone access enabled, and host public key
  const mockPubKey = 'ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMockKey homedroid-gentle-shell';
  const full = ctx.render({
    gentleShellServer: true,
    gentleShellSshTarget: 'ssh://root@phone.tail1234.ts.net:2222',
    gentleShellHasKeys: true,
    gentleShellPhoneAccess: true,
    gentleShellPhoneUrl: 'https://phone.tail1234.ts.net:8443',
    gentleShellPublicKey: mockPubKey,
  });
  assert.match(full, /ssh:\/\/root@phone\.tail1234\.ts\.net:2222/);
  assert.match(full, /data-act="copy" data-text="ssh:\/\/root@phone\.tail1234\.ts\.net:2222"/);
  assert.doesNotMatch(full, /data-icon="alert"/);
  assert.match(full, /href="https:\/\/phone\.tail1234\.ts\.net:8443"/);
  assert.match(full, /data-act="copy" data-text="ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMockKey homedroid-gentle-shell"/);
  assert.match(full, /Copy public key/);

  // Missing authorized keys warning in Spanish, without host public key
  activeLocale = 'es';
  const noKeys = ctx.render({
    gentleShellServer: true,
    gentleShellSshTarget: 'ssh://root@phone.tail1234.ts.net:2222',
    gentleShellHasKeys: false,
    gentleShellPhoneAccess: false,
    gentleShellPhoneUrl: null,
  });
  assert.match(noKeys, /Conectar desde Gentle Desktop:/);
  assert.match(noKeys, /data-icon="alert"/);
  assert.match(noKeys, /Claves autorizadas/);
  assert.doesNotMatch(noKeys, /8443/);
  assert.doesNotMatch(noKeys, /Copiar clave pública/);

  // Hooked into modCard
  assert.match(dashboard, /x\.id === 'gentle-shell' && x\.installed && x\.enabled \? gentleShellInfo\(x\) : ''/);
});

test('t3code catalog module is configured as a Debian OCI service with verified binary and T3 Connect support', () => {
  const app = catalog.find(a => a.id === 't3code');
  assert.ok(app, 't3code missing from apps.json');
  assert.equal(app.port, 3773);
  assert.equal(app.openable, false);
  assert.deepEqual(app.arches, ['arm64', 'amd64']);
  assert.deepEqual(app.update, {kind: 'manual'});
  assert.ok(app.images && app.images.server, 't3code must declare a pinned Debian OCI image');
  assert.match(app.images.server, /^buildpack-deps:bookworm-scm@sha256:[0-9a-f]{64}$/);
  assert.deepEqual(app.storage, {path: '/srv/projects', label: 'Projects'});
  assert.equal(app.services.length, 1);
  const svc = app.services[0];
  assert.equal(svc.name, 'server');
  assert.equal(svc.image, 'server');
  assert.deepEqual(svc.binds, [
    ['@data/home', '/root'],
    ['@image/root', '/mnt/image-root'],
    ['@data/t3', '/root/.t3'],
    ['@data/runtime', '/opt/t3code'],
    ['@storage', '/srv/projects'],
  ]);
  assert.equal(svc.linkStore, '@data/links', 'T3 Code deletes the folder it hard-links checkpoint objects from');
  assert.equal(svc.env.T3CODE_HOME, '/root/.t3');
  assert.equal(svc.env.T3CODE_HOST, '127.0.0.1');
  assert.equal(svc.env.T3CODE_PORT, '3773');
  assert.equal(svc.env.IS_SANDBOX, '1');
  assert.equal(svc.env.T3CODE_SERVER_BROWSER_SANDBOX, '0', "Chrome's sandbox cannot start as root, so T3 Code's browser would not either");

  const script = svc.run[2];
  assert.match(script, /^T3_VER=0\.1\.18$/m);
  assert.match(script, /aarch64\|arm64\) T3_ARCH=arm64; T3_SUM=2ca70437fa3e5ab01db0c9f97a8d4a8e9cd5f774815522816536f1ba6ed09bb5$/m);
  assert.match(script, /x86_64\|amd64\)  T3_ARCH=x64;   T3_SUM=f0e117ca1fd9319a6161db432f99db7f51ef26d59e1efdb5dd3001eab97f75b2$/m);
  assert.match(script, /sha256sum -c -/);
  assert.ok(
    script.indexOf('printf \'%s\' "$T3_VER" > /opt/t3code/.version') > script.indexOf('sha256sum -c -'),
    't3code writes .version only after checksum verification and atomic unpack',
  );
  assert.match(script, /exec \/opt\/t3code\/t3 serve --host 127\.0\.0\.1 --port 3773 --base-dir \/root\/\.t3 --no-browser \/srv\/projects/);
  checkShSyntax('t3code.server.run', script);
  // Agents, their logins, Node.js and gh live in the module's data; the first version's are moved, never overwritten.
  assert.match(script, /if \[ -e "\/root\/\$n" \] \|\| \[ -L "\/root\/\$n" \]; then continue; fi\n\s+mv "\$f" "\/root\/\$n"/);
  for (const sum of ['445cbe20f8dd106dabd470c81bcb0f7758684dac81dc2b68dffcb8af6de927b5', '1866b4e5a0116e006cdffd40c32980429760613406df18fa5e8900efd0a662cd',
    '46bb1b078dc84ce817b6a14dc1eeb3e1d7c7e6c16f61a84b73ed8a2f4466df02', '09e70fd99387e52be0194131aafbac111d3404970ccc0a936f77654bba5f691e']) assert.ok(script.includes(sum), sum);
  assert.match(script, /export T3CODE_HOST_ID/);
  assert.equal(svc.env.NPM_CONFIG_PREFIX, '/root/.local');

  assert.ok(resources.t3code, 't3code missing from resources.json');
  assert.ok(resources.t3code.ram && resources.t3code.cpu && resources.t3code.note);
  assert.match(dashboard, /\['t3code',\s*'terminal'\]/);
});

function t3Context(extra = {}) {
  const start = dashboard.indexOf('const t3codeCardCopy = {'), end = dashboard.indexOf('function tailscaleInfo(t) {', start);
  assert.ok(start !== -1 && end > start, 't3codeCardCopy/t3codeInfo block missing');
  const ctx = vm.createContext({
    locale: 'en',
    icon: name => `<svg data-icon="${name}"></svg>`,
    esc: v => String(v ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;'),
    ...extra,
  });
  vm.runInContext('moduleConnectionLocale = () => locale;' + dashboard.slice(start, end) + ';this.copy = t3codeCardCopy; this.render = t3codeInfo;', ctx);
  return ctx;
}

test('t3codeCardCopy has parity across the dashboard locales', () => {
  const {copy} = t3Context();
  assert.deepEqual(Object.keys(copy).sort(), ['ar', 'de', 'en', 'es', 'pt-BR', 'ru', 'zh-TW']);
  const keys = Object.keys(copy.en).sort();
  for (const [loc, words] of Object.entries(copy)) {
    assert.deepEqual(Object.keys(words).sort(), keys, loc);
    for (const k of keys) assert.ok(words[k].trim() && (words[k].includes('%1') === copy.en[k].includes('%1')), `${loc}.${k}`);
  }
});

test('the T3 Code card shows only the ways in that are turned on', () => {
  const {render, copy} = t3Context();
  assert.equal(render(null), '');

  const off = render({linked: false});
  assert.ok(off.includes(copy.en.choose));
  assert.match(off, /data-act="t3Settings"/);
  assert.doesNotMatch(off, /data-act="t3Pair"/);

  const on = render({tailscaleOn: true, tailscaleUrl: 'https://phone.ts.net:3773'});
  assert.match(on, /data-text="https:\/\/phone\.ts\.net:3773"/);
  assert.match(on, /data-act="t3Pair"/);
  assert.doesNotMatch(on, /t3Settings/);
  assert.ok(render({tailscaleOn: true}).includes('isn’t connected to your tailnet yet'), 'no address yet');

  const paired = render({tailscaleOn: true, tailscaleUrl: 'https://phone.ts.net:3773', pairToken: '6Y4TA4LRDCX2',
    pairUrl: 'https://phone.ts.net:3773/pair#token=6Y4TA4LRDCX2', pairRemainingSec: 185});
  assert.match(paired, /class="pair-code">6Y4TA4LRDCX2</);
  assert.match(paired, /href="https:\/\/phone\.ts\.net:3773\/pair#token=6Y4TA4LRDCX2"/);
  assert.match(paired, /3:05/);
  assert.doesNotMatch(render({pairToken: '6Y4TA4LRDCX2', pairUrl: 'https://x/pair'}), /6Y4TA4LRDCX2/, 'a code is useless once Tailscale is off');

  const signIn = render({tailscaleOn: true, pushOn: true, publishAuthUrl: 'https://accounts.t3.codes/device?user_code=ABCD-1234', publishAuthCode: 'ABCD-1234'});
  assert.match(signIn, /href="https:\/\/accounts\.t3\.codes\/device\?user_code=ABCD-1234"/);
  assert.match(signIn, /class="pair-code">ABCD-1234</);

  const pending = render({connectOn: true, requestStatus: 'pending', requestCode: 'WXYZ-9876', requestFor: 'd***@example.com'});
  assert.match(pending, /d\*\*\*@example\.com/);
  assert.match(pending, /class="pair-code">WXYZ-9876</);
  assert.doesNotMatch(pending, /data-act="t3Pair"|t3Settings/);
  assert.ok(render({connectOn: true, linked: true, linkMode: 'managed'}).includes(copy.en.linked));
  assert.ok(render({tailscaleOn: true, tailscaleUrl: 'https://phone.ts.net:3773', agentToolsOn: true, agentToolsState: 'installing'}).includes(copy.en.toolsInstalling));
  assert.ok(render({tailscaleOn: true, tailscaleUrl: 'https://phone.ts.net:3773', agentToolsOn: true, agentToolsState: 'error', agentToolsError: 'no network'}).includes('no network'));
  assert.doesNotMatch(render({tailscaleOn: true, tailscaleUrl: 'https://phone.ts.net:3773', agentToolsOn: true, agentToolsState: 'ready'}), /Installing agent tools|Could not install agent tools/);
  assert.match(dashboard, /x\.id === 't3code' && x\.installed && x\.enabled && x\.state === 'running' \? t3codeInfo\(x\.t3code\) : ''/);
});

/** Opens T3 Code's settings with [state], flips [clicks], types [address], closes with [result] and returns what was posted. */
async function t3Settings(state, clicks, {address = '', result = 'ok', fail} = {}) {
  const el = attrs => ({attrs, style: {}, classes: new Set(), disabled: false, value: '',
    getAttribute(k) { return this.attrs[k]; }, setAttribute(k, v) { this.attrs[k] = v; },
    classList: {toggle(c, on) { this.hidden = on; }}});
  const nodes = {}, posts = [], toasts = [];
  const mod = {id: 't3code', t3code: state};
  let close;
  const dlg = {returnValue: '', showModal() {}, addEventListener: (_, fn) => { close = fn; }};
  const form = {set innerHTML(html) {
    for (const [, on, key] of html.matchAll(/aria-checked="(true|false)"[^>]*data-t3="(\w+)"/g)) nodes[`[data-t3="${key}"]`] = el({'aria-checked': on});
    nodes['[data-t3-row="push"]'] = el({}); nodes['[data-t3-email]'] = el({}); nodes['#t3Email'] = el({});
  }};
  const start = dashboard.indexOf('async function t3CodeSettings() {'), end = dashboard.indexOf('async function minecraftSettings() {', start);
  const ctx = t3Context({node: null, findMod: () => mod, drawModuleList() {}, toast: (m, bad) => toasts.push([m, !!bad]),
    $: q => q === '#modal' ? dlg : q === '#modalForm' ? form : nodes[q],
    api: async (path, o) => { posts.push([path.replace('modules/t3code/', ''), JSON.parse(JSON.stringify(o.body))]); if (fail === path.split('/').pop()) throw Error('Log in to Tailscale first'); return {}; }});
  vm.runInContext(dashboard.slice(start, end) + ';this.open = t3CodeSettings;', ctx);
  const done = ctx.open();
  for (const key of clicks) if (!nodes[`[data-t3="${key}"]`].disabled) nodes[`[data-t3="${key}"]`].onclick();
  nodes['#t3Email'].value = address;
  dlg.returnValue = result; close(); await done;
  return {posts, toasts, nodes, pushDisabled: nodes['[data-t3="push"]'].disabled, emailHidden: nodes['[data-t3-email]'].classList.hidden};
}

test('T3 Code settings post only what changed, and push needs Tailscale', async () => {
  let r = await t3Settings({}, []);
  assert.deepEqual(r.posts, []); assert.equal(r.pushDisabled, true); assert.equal(r.emailHidden, true);
  r = await t3Settings({}, ['push']);
  assert.deepEqual(r.posts, [], 'push alone cannot be turned on');
  r = await t3Settings({}, ['tailscale']);
  assert.deepEqual(r.posts, [['tailscale', {enabled: true}]]);
  r = await t3Settings({}, ['tailscale', 'push']);
  assert.deepEqual(r.posts, [['tailscale', {enabled: true}], ['push', {enabled: true}]]);
  r = await t3Settings({tailscaleOn: true, pushOn: true}, ['tailscale']);
  assert.deepEqual(r.posts, [['tailscale', {enabled: false}], ['push', {enabled: false}]], 'turning Tailscale off takes push with it');
  r = await t3Settings({tailscaleOn: true}, ['tailscale'], {result: 'cancel'});
  assert.deepEqual(r.posts, []);
  r = await t3Settings({}, ['agentTools']);
  assert.deepEqual(r.posts, [['agent-tools', {enabled: true}]]);
  r = await t3Settings({agentToolsOn: true}, ['agentTools']);
  assert.deepEqual(r.posts, [['agent-tools', {enabled: false}]]);
});

test('T3 Connect asks for an email, replaces push and can be left', async () => {
  let r = await t3Settings({}, ['connect']);
  assert.equal(r.emailHidden, false); assert.deepEqual(r.posts, []); assert.equal(r.toasts[0][1], true);
  r = await t3Settings({tailscaleOn: true, pushOn: true}, ['connect'], {address: ' dev@example.com '});
  assert.deepEqual(r.posts, [['connect', {enabled: true, email: 'dev@example.com'}]]); assert.equal(r.pushDisabled, true);
  r = await t3Settings({tailscaleOn: true, connectOn: true}, ['connect', 'push']);
  assert.deepEqual(r.posts, [['connect', {enabled: false}], ['push', {enabled: true}]], 'off before on');
  r = await t3Settings({}, ['tailscale', 'push'], {fail: 'tailscale'});
  assert.deepEqual(r.posts.map(x => x[0]), ['tailscale'], 'stops at the first failure');
  assert.deepEqual(r.toasts, [['Log in to Tailscale first', true]]);
});

test('engramCloudCardCopy has parity across all 7 locales and engramCloudInfo renders all states', () => {
  const start = dashboard.indexOf('const engramCloudCardCopy = {');
  const end = dashboard.indexOf('function tailscaleInfo(t) {', start);
  assert.ok(start !== -1 && end > start, 'engramCloudCardCopy/engramCloudInfo block missing');
  const snippet = dashboard.slice(start, end);
  let activeLocale = 'en';
  const ctx = vm.createContext({
    moduleConnectionLocale: () => activeLocale,
    icon: name => `<svg data-icon="${name}"></svg>`,
    esc: s => String(s ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;'),
  });
  vm.runInContext(`${snippet}\nthis.copy = engramCloudCardCopy; this.render = engramCloudInfo;`, ctx);

  const locales = ['en', 'pt-BR', 'es', 'ar', 'ru', 'zh-TW', 'de'];
  assert.deepEqual(Object.keys(ctx.copy).sort(), [...locales].sort());
  const expectedKeys = Object.keys(ctx.copy.en).sort();
  for (const loc of locales) {
    assert.deepEqual(Object.keys(ctx.copy[loc]).sort(), expectedKeys, `locale ${loc} key mismatch`);
    for (const k of expectedKeys) assert.ok(ctx.copy[loc][k].trim().length > 0, `empty ${loc}.${k}`);
  }

  assert.equal(ctx.render(null), '');
  assert.equal(ctx.render({enabled: false}), '');

  const running = ctx.render({
    enabled: true,
    tailscaleOn: true,
    tailscaleUrl: 'https://homedroid.tail1234.ts.net:18080',
    dashboardUrl: 'https://homedroid.tail1234.ts.net:18080/dashboard',
    allowedProjects: 'test-sync,homedroid',
    localAutosync: true,
    postgresState: 'running',
    cloudState: 'running',
  });
  assert.match(running, /Engram Cloud running/);
  assert.match(running, /https:\/\/homedroid\.tail1234\.ts\.net:18080/);
  assert.match(running, /href="https:\/\/homedroid\.tail1234\.ts\.net:18080\/dashboard"/);
  assert.match(running, /<code translate="no">test-sync,homedroid<\/code>/);
  assert.match(running, /data-act="engramCredentials"/);

  activeLocale = 'es';
  const localOnly = ctx.render({
    enabled: true,
    tailscaleOn: false,
    allowedProjects: 'test-sync',
    localAutosync: false,
    postgresState: 'starting',
    cloudState: 'starting',
  });
  assert.match(localOnly, /Iniciando Engram Cloud/);
  assert.match(localOnly, /Solo local en el puerto 18080/);
  assert.match(localOnly, /Conectar dispositivo/);
});
