'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const catalog = JSON.parse(fs.readFileSync('app/src/main/assets/apps.json', 'utf8'));
const byId = Object.fromEntries(catalog.map(a => [a.id, a]));
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];

const valkeys = () => catalog.flatMap(a => (a.services || []).filter(s => /valkey|redis/.test(s.name))
  .map(s => ({app: a, svc: s, script: (s.run || []).join('\n')})));

test('every valkey/redis service in the catalog requires the generated password', () => {
  const found = valkeys();
  assert.ok(found.length >= 2);
  for (const {app, svc, script: sh} of found) {
    assert.equal(svc.env?.VALKEY_PASSWORD, '{{secret}}', `${app.id} valkey gets the app secret`);
    assert.match(sh, /requirepass %s/, `${app.id} writes requirepass to a config file`);
    assert.match(sh, /umask 077/);
    assert.doesNotMatch(sh, /--requirepass/, 'the password must not be on the command line');
    for (const line of sh.split('\n').filter(l => /exec valkey-server/.test(l))) {
      assert.match(line, /exec valkey-server \S+\.conf /, `${app.id}: every launch passes the config`);
      assert.match(line, /--bind 127\.0\.0\.1/);
    }
  }
});

test('every Alpine valkey service installs and loads the Lua module (Valkey 9 split it out)', () => {
  // Immich's job queue runs EVAL; Alpine 3.25's valkey 9 answers "Could not find scripting engine 'lua'"
  // unless valkey-lua is installed and loaded (#253).
  for (const {app, svc, script: sh} of valkeys().filter(v => !v.svc.image)) {
    assert.match(app.install, /\bapk add\b.*\bvalkey-lua\b/, `${app.id} installs valkey-lua`);
    const conf = sh.match(/requirepass %s\\n' "\$VALKEY_PASSWORD" > (\S+)/)[1];
    assert.ok(sh.includes(`printf 'loadmodule %s\\n' "$m" >> ${conf}`), `${app.id} ${svc.name} loads lua.so into its config`);
    assert.match(sh, /if \[ -f "\$m" \]/, `${app.id}: a rootfs without valkey-lua still starts`);
  }
});

test('Romm and Immich pass the Valkey password to their clients', () => {
  for (const svc of byId.romm.services.filter(s => s.name === 'api' || s.name === 'worker')) {
    assert.equal(svc.env.REDIS_PASSWORD, '{{secret}}', `romm ${svc.name}`);
  }
  assert.match(byId.romm.services.find(s => s.name === 'worker').run.join('\n'), /RQ_REDIS_URL="redis:\/\/:\$\{REDIS_PASSWORD\}@127\.0\.0\.1:6380/);
  assert.equal(byId.immich.services.find(s => s.name === 'server').env.REDIS_PASSWORD, '{{secret}}');
});

test('Immich Postgres refuses password-less loopback, for new and existing data folders', () => {
  const pg = byId.immich.services.find(s => s.name === 'postgres');
  assert.match(pg.env.POSTGRES_INITDB_ARGS, /--auth-host=scram-sha-256/);
  assert.notEqual(pg.env.POSTGRES_HOST_AUTH_METHOD, 'trust');
  const sh = pg.run.join('\n');
  assert.match(sh, /sed -E/);
  assert.match(sh, /scram-sha-256/);
  assert.match(sh, /exec \/usr\/local\/bin\/immich-docker-entrypoint\.sh "\$@"/, "the image's own entrypoint");
  // The image's default command, including Immich's tuned postgresql.conf (checked against the image config).
  assert.deepEqual(pg.run.slice(-4), ['sh', 'postgres', '-c', 'config_file=/etc/postgresql/postgresql.conf']);
  // The sed rule rewrites loopback trust lines only, and is idempotent.
  const rule = /sed -E '([^']+)'/.exec(sh)[1];
  const [, from, to] = /^s,(.*),(.*),$/.exec(rule);
  const re = new RegExp(from.replace(/\[\[:space:\]\]/g, '\\s').replace(/^\^/, '^'));
  const fix = l => l.replace(re, to.replace('\\1', '$1'));
  assert.equal(fix('host    all             all             127.0.0.1/32            trust'), 'host    all             all             127.0.0.1/32            md5');
  assert.equal(fix('host    all             all             ::1/128                 trust'), 'host    all             all             ::1/128                 md5');
  assert.equal(fix('local   all             all                                     trust'), 'local   all             all                                     trust');
  assert.equal(fix('host all all all scram-sha-256'), 'host all all all scram-sha-256');
});

test('no catalog default sets ratelimit to 0', () => {
  for (const a of catalog) assert.doesNotMatch(JSON.stringify(a.install || ''), /ratelimit:\s*0\b/, a.id);
  assert.match(byId.adguard.install, /ratelimit: \d{2,3}\\?n|ratelimit: \d{2,3}\n/);
  // Only written for a new config.
  assert.match(byId.adguard.install, /if \[ ! -e \/var\/lib\/adguardhome\/AdGuardHome\.yaml \]/);
});

test('Vaultwarden starts with open sign-up off on new installs only, invitations on', () => {
  const sh = byId.vaultwarden.install;
  const first = sh.slice(sh.indexOf('if [ ! -e /var/lib/vaultwarden/.env ]'));
  assert.match(first, /SIGNUPS_ALLOWED=false/);
  assert.match(first, /INVITATIONS_ALLOWED=true/);
  assert.equal((sh.match(/SIGNUPS_ALLOWED/g) || []).length, 1);
  assert.equal(byId.vaultwarden.env.SIGNUPS_ALLOWED, undefined, 'the env block would override the user\'s .env choice');
  assert.match(byId.vaultwarden.notice.text, /invite/i);
});

test('first-visitor wizards declare a setup notice and nothing else does', () => {
  const flagged = catalog.filter(a => a.setupNotice).map(a => a.id).sort();
  assert.deepEqual(flagged, ['homeassistant', 'immich', 'jellyfin', 'romm', 'seerr', 'ytptube']);
  for (const a of catalog) assert.ok(a.setupNotice === undefined || a.setupNotice === true, a.id);
});

test('Home Assistant keeps the pypi driver and the musllinux index', () => {
  assert.equal(byId.homeassistant.update.kind, 'pypi');
  assert.match(byId.homeassistant.install, /wheels\.home-assistant\.io\/musllinux-index/);
});

test('setup notice copy: same placeholder and locales, dismiss posts to the module', () => {
  const start = script.indexOf('const setupNoticeCopy');
  const end = script.indexOf('function moduleConnectionLocale()');
  const ctx = vm.createContext({esc: s => String(s ?? ''), icon: n => `<i-${n}/>`});
  vm.runInContext(script.slice(start, end) + '\nthis.copy = setupNoticeCopy; this.html = setupNoticeHtml;', ctx);
  assert.deepEqual(Object.keys(ctx.copy).sort(), ['ar', 'en', 'pt-BR', 'ru']);
  for (const c of Object.values(ctx.copy)) { assert.match(c.text, /%1/); assert.ok(c.dismiss); }
  assert.equal(ctx.html({setupNotice: false, id: 'immich', name: 'Immich'}, 'en'), '');
  const en = ctx.html({setupNotice: true, id: 'immich', name: 'Immich'}, 'en');
  assert.match(en, /first person to open Immich becomes its administrator/);
  assert.match(en, /data-act="dismissSetupNotice" data-id="immich"/);
  assert.match(ctx.html({setupNotice: true, id: 'immich', name: 'Immich'}, 'ar'), /dir="rtl"/);
  assert.match(ctx.html({setupNotice: true, id: 'immich', name: 'Immich'}, 'fr'), /lang="en"/);

  const a = script.indexOf('  dismissSetupNotice:');
  const action = script.slice(a, script.indexOf('\n', a));
  const calls = [];
  const c2 = vm.createContext({api: async (p, o) => { calls.push([p, o.method]); return {}; }, run: async p => p});
  vm.runInContext(`const ACT = {${action}}; ACT.dismissSetupNotice({dataset: {id: 'romm'}})`, c2);
  assert.deepEqual(calls, [['modules/romm/dismiss-setup-notice', 'POST']]);
});

test('the Android catalogues carry the setup notice in every locale with the same placeholder', () => {
  for (const d of ['values', 'values-pt-rBR', 'values-ar', 'values-es', 'values-zh-rTW']) {
    const xml = fs.readFileSync(`app/src/main/res/${d}/strings.xml`, 'utf8');
    assert.match(xml, /name="apps_setup_notice">[^<]*%1\$s/, d);
    assert.match(xml, /name="apps_setup_notice_dismiss">[^<]+</, d);
  }
});

test('THIRD_PARTY lists llama.cpp and the n8n license note', () => {
  const t = fs.readFileSync('THIRD_PARTY.md', 'utf8');
  assert.match(t, /llama\.cpp[^\n]*MIT/);
  assert.match(t, /n8n is not open source[\s\S]*Sustainable\s+Use License/);
});

test('the Node-RED logo is attributed and its Apache-2.0 license is bundled', () => {
  assert.ok(fs.existsSync('app/src/main/assets/module-icons/node-red.png'));
  assert.match(fs.readFileSync('THIRD_PARTY.md', 'utf8'), /\| node-red\.png \|[^\n]*\| Apache-2\.0 \|/);
  assert.match(fs.readFileSync('app/src/main/assets/module-icons/LICENSES.txt', 'utf8'), /Home Assistant, Node-RED\n=+\n[\s\S]*?Apache License/);
  assert.match(fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8'), /'node-red', 'opencode'/);
});

test('Adminer uses a pinned OCI image on port 8085 and ships an original attributed glyph', () => {
  const adminer = byId.adminer;
  assert.ok(adminer, 'adminer catalog entry exists');
  assert.equal(adminer.port, 8085);
  assert.equal(adminer.update.kind, 'oci');
  assert.equal(adminer.setupNotice, undefined);
  assert.match(adminer.images.server, /^adminer:[^:\s]+-standalone$/);
  assert.doesNotMatch(adminer.images.server, /:latest$/);
  assert.deepEqual(adminer.services[0].run, [
    '/usr/local/bin/entrypoint.sh',
    '/usr/local/bin/docker-php-entrypoint',
    'php',
    '-S',
    '0.0.0.0:8085',
    '-t',
    '/var/www/html',
  ]);
  assert.ok(fs.existsSync('app/src/main/assets/module-icons/adminer.png'));
  assert.match(fs.readFileSync('THIRD_PARTY.md', 'utf8'), /adminer\.png.*original glyphs/i);
  assert.match(fs.readFileSync('THIRD_PARTY.md', 'utf8'), /Adminer container image \(Apache-2\.0 or GPL-2\.0/);
  assert.match(fs.readFileSync('app/src/main/assets/module-icons/LICENSES.txt', 'utf8'), /adminer\.png/);
  assert.match(fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8'), /'adminer'/);
});

test('MariaDB binds loopback on port 3307, protects its password file, and avoids localhost root drop', () => {
  const db = byId.mariadb;
  assert.ok(db, 'mariadb catalog entry exists');
  assert.equal(db.port, 3307);
  assert.equal(db.openable, false);
  assert.equal(db.update.kind, 'oci');
  assert.equal(db.images.db, 'mariadb:11.4.8');
  assert.equal(db.connection?.username, 'root');
  assert.equal(db.connection?.passwordFile, '@data/config/.homedroid-password');
  const svc = db.services[0];
  assert.equal(svc.env.MARIADB_ROOT_PASSWORD, '{{secret}}');
  assert.ok(svc.args.includes('--bind-address=127.0.0.1'));
  assert.ok(svc.args.includes('--port=3307'));
  assert.ok(svc.args.includes('--innodb-use-native-aio=0'));
  const sh = svc.run.join('\n');
  assert.match(sh, /umask 077/);
  assert.match(sh, /IF\(@@hostname='localhost','',@@hostname\)/);
  assert.doesNotMatch(sh, /echo.*MARIADB_ROOT_PASSWORD/);
  assert.ok(fs.existsSync('app/src/main/assets/module-icons/mariadb.png'));
  assert.match(fs.readFileSync('THIRD_PARTY.md', 'utf8'), /mariadb\.png.*original glyphs/i);
  assert.match(fs.readFileSync('app/src/main/assets/module-icons/LICENSES.txt', 'utf8'), /mariadb\.png/);
  assert.match(fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8'), /'mariadb'/);
});
