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
  // unless valkey-lua is installed and loaded (#253). Older Alpine branches like 3.24 lack valkey-lua (#314),
  // so skip the separate package only for versions with built-in Lua.
  const fs = require('node:fs');
  const os = require('node:os');
  const path = require('node:path');
  const {spawnSync} = require('node:child_process');
  const runInstall = (cmd, available, {version = '9.0.0', failPkg = ''} = {}) => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'hd-apk-'));
    const log = path.join(dir, 'apk.log');
    fs.writeFileSync(path.join(dir, 'valkey-server'), `#!/bin/sh
echo "Valkey server v=${version} bits=64"
`, {mode: 0o755});
    fs.writeFileSync(path.join(dir, 'apk'), `#!/bin/sh
echo "apk $*" >> "${log}"
avail="${available.join(' ')}"
if [ "$1" = "add" ]; then
  for arg in "$@"; do
    case "$arg" in add|--*|\\-*) continue ;; esac
    if [ -n "${failPkg}" ] && [ "$arg" = "${failPkg}" ]; then exit 1; fi
    case " $avail " in *" $arg "*) ;; *) echo "ERROR: $arg (no such package)" >&2; exit 1 ;; esac
  done
  exit 0
fi
exit 2
`, {mode: 0o755});
    try {
      const res = spawnSync('sh', ['-ec', cmd], {
        env: {...process.env, PATH: `${dir}:${process.env.PATH}`},
        encoding: 'utf8',
      });
      const calls = fs.existsSync(log) ? fs.readFileSync(log, 'utf8').trim().split('\n') : [];
      return {status: res.status, calls, stderr: res.stderr};
    } finally {
      fs.rmSync(dir, {recursive: true, force: true});
    }
  };
  for (const {app, svc, script: sh} of valkeys().filter(v => !v.svc.image)) {
    assert.match(app.install, /\bapk add\b.*\bvalkey-lua\b/, `${app.id} installs valkey-lua`);
    const baseFail = runInstall(app.install, []);
    assert.notEqual(baseFail.status, 0);
    assert.deepEqual(baseFail.calls, ['apk add --no-cache valkey']);
    const oldAlpine = runInstall(app.install, ['valkey'], {version: '8.1.0'});
    assert.equal(oldAlpine.status, 0, oldAlpine.stderr);
    assert.deepEqual(oldAlpine.calls, ['apk add --no-cache valkey']);
    for (const version of ['9.0.0', '10.0.0', 'unknown']) {
      const missing = runInstall(app.install, ['valkey'], {version});
      assert.notEqual(missing.status, 0, `${app.id} must not silently omit Lua on ${version}`);
    }
    const newAlpine = runInstall(app.install, ['valkey', 'valkey-lua']);
    assert.equal(newAlpine.status, 0, `${app.id} succeeds when valkey-lua is present (${newAlpine.stderr})`);
    assert.deepEqual(newAlpine.calls, [
      'apk add --no-cache valkey',
      'apk add --no-cache valkey-lua',
    ], `${app.id} installs valkey-lua when present`);
    const installFail = runInstall(app.install, ['valkey', 'valkey-lua'], {failPkg: 'valkey-lua'});
    assert.notEqual(installFail.status, 0, `${app.id} surfaces real apk add valkey-lua failures`);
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

test('the postgresql module never trusts a connection and never uses peer or psql variables', () => {
  const pg = byId.postgresql.services.find(s => s.name === 'server');
  const sh = pg.run.join('\n');
  assert.equal(pg.env.POSTGRES_PASSWORD, '{{secret}}');
  assert.match(sh, /--auth-local=scram-sha-256/);

  // The permanent pg_hba.conf Homedroid writes: passwords everywhere, and no `peer` line, because
  // SO_PEERCRED under unrooted proot answers with this phone's Android app UID, never `postgres`.
  const hba = sh.slice(sh.indexOf('cat > "$PGDATA/pg_hba.conf"')).split('\nHBA')[0];
  assert.ok(hba.length > 100, 'the script writes its own pg_hba.conf');
  assert.doesNotMatch(hba, /^host(ssl|nossl)?.*\btrust\b/m, 'no host line may trust');
  assert.doesNotMatch(hba, /^local.*\bpeer\b/m, 'no local line may use peer');
  assert.match(hba, /^local\s+all\s+all\s+scram-sha-256$/m);
  assert.match(hba, /^host\s+all\s+all\s+0\.0\.0\.0\/0\s+scram-sha-256$/m);
  assert.match(hba, /^host\s+all\s+all\s+::1\/128\s+scram-sha-256$/m);

  // The bootstrap server gets its own throwaway HBA that trusts only the private 0700 socket, so the
  // real file above keeps asking for a password even while the bootstrap runs.
  assert.match(sh, /hba=\$\(mktemp \/tmp\/homedroid-pghba\.XXXXXX\)/);
  assert.match(sh, /printf 'local all postgres trust\\n' > "\$hba"/);
  assert.match(sh, /-c hba_file=\$hba/);
  assert.match(sh, /\[ -z "\$hba" \] \|\| rm -f "\$hba"/, 'cleanup() deletes the temporary HBA');
  assert.match(sh, /\n  rm -f "\$hba"\n  hba=\n/, 'the temporary HBA is deleted right after the bootstrap server stops');

  // The password never reaches psql's argv: it is single-quote-escaped into a 0600 file.
  assert.match(sh, /sqlf=\$\(mktemp \/tmp\/homedroid-pgsql\.XXXXXX\)/);
  assert.match(sh, /\[ -z "\$sqlf" \] \|\| rm -f "\$sqlf"/, 'cleanup() deletes the temporary SQL file');
  assert.ok(sh.includes(`pw_sql=$(printf '%s' "$POSTGRES_PASSWORD" | sed "s/'/''/g")`), 'the password is single-quote-escaped for SQL');
  assert.match(sh, /psql -h "\$SOCK" -U postgres -d postgres -v ON_ERROR_STOP=1 -f "\$sqlf"/);
  assert.doesNotMatch(sh, /-v pw=/);

  // Hardening an older data folder covers host, hostssl and hostnossl trust lines, including indented rules.
  const grepMatch = /grep -Eq '([^']+)' "\$PGDATA\/pg_hba\.conf"/.exec(sh);
  assert.ok(grepMatch, 'the hardening check uses grep -Eq on pg_hba.conf');
  assert.equal(grepMatch[1], '^[[:space:]]*host(ssl|nossl)?[[:space:]].*[[:space:]]trust([[:space:]]|$)');
  const grepRe = new RegExp(grepMatch[1].replace(/\[\[:space:\]\]/g, '\\s'), 'm');
  const rule = /sed -E 's\/(.*)\/(.*)\/'/.exec(sh);
  assert.ok(rule, 'the hardening rewrite is a sed -E substitution');
  const [, from, to] = rule;
  const re = new RegExp(from.replace(/\[\[:space:\]\]/g, '\\s').replace(/\\([0-9])/g, '$$$1'), 'm');
  const replace = to.replace(/\\([0-9])/g, '$$$1');
  const fix = line => line.replace(re, replace);
  for (const indent of ['', '  ', '\t']) {
    for (const host of ['host', 'hostssl', 'hostnossl']) {
      const legacy = `${indent}${host}    all             all             0.0.0.0/0               trust`;
      const hardened = `${indent}${host}    all             all             0.0.0.0/0               scram-sha-256`;
      assert.ok(grepRe.test(legacy), `${JSON.stringify(indent)}${host} trust matches grep`);
      assert.equal(fix(legacy), hardened, `${JSON.stringify(indent)}${host} trust is rewritten preserving indentation`);
      assert.ok(grepRe.test(`${legacy} # old`), `${JSON.stringify(indent)}${host} trust with trailing comment matches grep`);
      assert.equal(fix(`${legacy} # old`), `${hardened} # old`, `${JSON.stringify(indent)}${host} trailing comment is preserved`);
      assert.ok(!grepRe.test(hardened), `${JSON.stringify(indent)}${host} already-protected line does not match grep`);
      assert.equal(fix(hardened), hardened, `${JSON.stringify(indent)}${host} scram lines are left alone`);
    }
  }
  // Commented lines, a word that only starts with "trust", and local rules are untouched.
  for (const untouched of [
    '  # host all all 0.0.0.0/0 trust',
    'host all all all trusting',
    '  host all all all trusting',
    'local   all             all                                     peer',
  ]) {
    assert.ok(!grepRe.test(untouched), `grep ignores: ${untouched}`);
    assert.equal(fix(untouched), untouched, `sed leaves untouched: ${untouched}`);
  }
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
  assert.deepEqual(flagged, ['holyarrs', 'homeassistant', 'immich', 'jellyfin', 'navidrome', 'romm', 'seerr', 'ytptube']);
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
  assert.deepEqual(Object.keys(ctx.copy).sort(), ['ar', 'de', 'en', 'pt-BR', 'ru']);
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

test('Home Assistant runs OpenBLAS on one thread (issue 356)', () => {
  // OpenBLAS worker threads kept spinning after numeric work, and Android killed the process.
  assert.equal(byId.homeassistant.env.OPENBLAS_NUM_THREADS, '1');
});
