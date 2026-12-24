// Run with node --test tests/qbittorrent-auth.test.cjs. Needs sh, awk, openssl 3+, base64, curl and jq.
// Runs the qBittorrent module's real install script (with its paths moved into a temporary folder) and
// its `torrent` helper: the Web UI must always ask for a login, including on this phone's loopback.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const {spawnSync, spawn} = require('node:child_process');

const app = JSON.parse(fs.readFileSync('app/src/main/assets/apps.json', 'utf8')).find(a => a.id === 'qbittorrent');
const install = app.install;
// sh on Windows (Git for Windows) takes C:/… paths; backslashes would be escapes in the script.
const posix = p => p.replaceAll('\\', '/');
const HELPER_START = "cat > /usr/local/bin/torrent <<'SH'\n";

function dirs() {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'qbt-auth-'));
  return {root, conf: path.join(root, 'qBittorrent/config/qBittorrent.conf'), cred: path.join(root, '.homedroid-webui')};
}

// Everything before the helper is written: the configuration and the login. `apk add` is skipped.
function setup(root) {
  const body = install.slice(install.indexOf('\n') + 1, install.indexOf(HELPER_START));
  return body.replaceAll('/var/lib/qbittorrent', posix(root)).replaceAll('/media/Downloads', posix(path.join(root, 'Downloads')));
}

function runSetup(root) {
  // On Windows on stdin, not as an argument: Git for Windows' sh would turn the script's \\ into \.
  // Elsewhere as an argument, so a command reading stdin can't swallow the rest of the script.
  const r = process.platform === 'win32'
    ? spawnSync('sh', ['-es'], {input: setup(root), encoding: 'utf8'})
    : spawnSync('sh', ['-ec', setup(root)], {encoding: 'utf8'});
  assert.equal(r.status, 0, r.stderr + r.stdout);
}

function prefs(conf) {
  const out = {};
  let section = '';
  for (const line of fs.readFileSync(conf, 'utf8').split('\n')) {
    const m = /^\[(.+)\]$/.exec(line);
    if (m) section = m[1];
    else if (line.includes('=')) out[`${section}/${line.slice(0, line.indexOf('='))}`] = line.slice(line.indexOf('=') + 1);
  }
  return out;
}

// qBittorrent's own check: PBKDF2-HMAC-SHA512, 100000 rounds, 64-byte key, 16-byte salt.
function accepts(stored, password) {
  const m = /^"@ByteArray\(([A-Za-z0-9+/=]+):([A-Za-z0-9+/=]+)\)"$/.exec(stored);
  assert.ok(m, `stored password has qBittorrent's format: ${stored}`);
  const salt = Buffer.from(m[1], 'base64');
  assert.equal(salt.length, 16);
  assert.equal(Buffer.from(m[2], 'base64').length, 64);
  const key = crypto.pbkdf2Sync(password, salt, 100000, 64, 'sha512');
  return key.equals(Buffer.from(m[2], 'base64'));
}

test('the install script never turns the login off, for anyone', () => {
  assert.doesNotMatch(install, /LocalHostAuth=false/i);
  assert.doesNotMatch(install, /AuthSubnetWhitelist/);
  assert.match(install, /setpref 'WebUI\\LocalHostAuth' true/);
  assert.match(install, /apk add --no-cache qbittorrent-nox curl jq openssl/, 'openssl makes the password hash; no Python or other dependency');
});

test('a fresh install requires a login and has a random password only root can read', () => {
  const {root, conf, cred} = dirs();
  runSetup(root);
  const p = prefs(conf);
  assert.equal(p['Preferences/WebUI\\LocalHostAuth'], 'true');
  assert.equal(p['Preferences/WebUI\\Username'], 'admin');
  assert.equal(p['Preferences/WebUI\\Port'], '8081', 'still reachable from the LAN, now with a login');
  assert.equal(p['LegalNotice/Accepted'], 'true');
  const pw = fs.readFileSync(cred, 'utf8');
  assert.match(pw, /^[A-Za-z0-9]{20}$/);
  // Windows has no Unix permission bits for the script's chmod to set; the phone (Linux) does.
  if (process.platform !== 'win32') assert.equal(fs.statSync(cred).mode & 0o777, 0o600);
  assert.ok(accepts(p['Preferences/WebUI\\Password_PBKDF2'], pw), 'the hash matches the stored password');
  assert.ok(!accepts(p['Preferences/WebUI\\Password_PBKDF2'], pw + 'x'));
  fs.rmSync(root, {recursive: true});
});

test('updating an existing install turns the login back on and keeps every other setting', () => {
  const {root, conf, cred} = dirs();
  fs.mkdirSync(path.dirname(conf), {recursive: true});
  fs.writeFileSync(conf, [
    '[LegalNotice]', 'Accepted=true', '',
    '[BitTorrent]', 'Session\\DefaultSavePath=/media/Mine', 'Session\\Port=51413', '',
    '[Preferences]', 'Downloads\\SavePath=/media/Mine', 'WebUI\\Port=9000', 'WebUI\\LocalHostAuth=false',
    'WebUI\\Address=*', 'Advanced\\RecheckOnCompletion=true', '',
    '[RSS]', 'AutoDownloader\\EnableProcessing=true', '',
  ].join('\n'));
  runSetup(root);
  const p = prefs(conf);
  assert.equal(p['Preferences/WebUI\\LocalHostAuth'], 'true');
  assert.equal(p['Preferences/WebUI\\Port'], '9000');
  assert.equal(p['Preferences/Downloads\\SavePath'], '/media/Mine');
  assert.equal(p['Preferences/Advanced\\RecheckOnCompletion'], 'true');
  assert.equal(p['Preferences/WebUI\\Address'], '*');
  assert.equal(p['BitTorrent/Session\\DefaultSavePath'], '/media/Mine');
  assert.equal(p['RSS/AutoDownloader\\EnableProcessing'], 'true');
  assert.equal(fs.readFileSync(conf, 'utf8').match(/LocalHostAuth/g).length, 1);
  assert.ok(accepts(p['Preferences/WebUI\\Password_PBKDF2'], fs.readFileSync(cred, 'utf8')));
  fs.rmSync(root, {recursive: true});
});

test('a config with no Preferences section, or with it last, still gets the login', () => {
  for (const before of ['[LegalNotice]\nAccepted=true\n', '[LegalNotice]\nAccepted=true\n\n[Preferences]\nWebUI\\LocalHostAuth=false', '']) {
    const {root, conf} = dirs();
    fs.mkdirSync(path.dirname(conf), {recursive: true});
    fs.writeFileSync(conf, before);
    runSetup(root);
    const p = prefs(conf);
    assert.equal(p['Preferences/WebUI\\LocalHostAuth'], 'true', JSON.stringify(before));
    assert.ok(p['Preferences/WebUI\\Password_PBKDF2']);
    assert.equal((fs.readFileSync(conf, 'utf8').match(/^\[Preferences\]$/gm) || []).length, 1);
    fs.rmSync(root, {recursive: true});
  }
});

test('running the install again keeps the same password and does not touch the config', () => {
  const {root, conf, cred} = dirs();
  runSetup(root);
  const [c1, p1] = [fs.readFileSync(conf, 'utf8'), fs.readFileSync(cred, 'utf8')];
  runSetup(root);
  assert.equal(fs.readFileSync(conf, 'utf8'), c1);
  assert.equal(fs.readFileSync(cred, 'utf8'), p1);
  // A stored password with its hash gone gets the same password back, not a new one.
  fs.writeFileSync(conf, c1.split('\n').filter(l => !l.startsWith('WebUI\\Password_PBKDF2')).join('\n'));
  runSetup(root);
  assert.equal(fs.readFileSync(cred, 'utf8'), p1);
  assert.ok(accepts(prefs(conf)['Preferences/WebUI\\Password_PBKDF2'], p1));
  fs.rmSync(root, {recursive: true});
});

test('a password the user set in the Web UI is kept, with the login still required', () => {
  const {root, conf, cred} = dirs();
  fs.mkdirSync(path.dirname(conf), {recursive: true});
  const mine = '"@ByteArray(c2FsdHNhbHRzYWx0c2FsdA==:aGFzaA==)"';
  fs.writeFileSync(conf, `[Preferences]\nWebUI\\LocalHostAuth=false\nWebUI\\Password_PBKDF2=${mine}\nWebUI\\Username=me\n`);
  runSetup(root);
  const p = prefs(conf);
  assert.equal(p['Preferences/WebUI\\LocalHostAuth'], 'true');
  assert.equal(p['Preferences/WebUI\\Password_PBKDF2'], mine);
  assert.equal(p['Preferences/WebUI\\Username'], 'me');
  assert.ok(!fs.existsSync(cred), 'no password is invented for an account the user owns');
  fs.rmSync(root, {recursive: true});
});

test('the module card reads the login from the credential file, never from the log', () => {
  assert.deepEqual(app.run.slice(0, 2), ['/bin/sh', '-c']);
  const cmd = app.run[2];
  assert.match(cmd, /exec \/usr\/bin\/qbittorrent-nox --profile=\/var\/lib\/qbittorrent --confirm-legal-notice$/);
  assert.doesNotMatch(cmd, /echo|cat /);
  assert.equal(app.notice.pattern, undefined);
  assert.equal(app.notice.fields.password.file, '/var/lib/qbittorrent/.homedroid-webui');
  assert.match(app.notice.text, /\{password\}/);
});

test('the torrent helper logs in with the stored password before it lists or adds', async () => {
  const {root, cred} = dirs();
  const helper = install.slice(install.indexOf(HELPER_START) + HELPER_START.length);
  const script = helper.slice(0, helper.indexOf('\nSH\n')).replaceAll('/var/lib/qbittorrent', posix(root));
  assert.match(script, /auth\/login/);
  fs.writeFileSync(cred, 'p&ss w+rd');
  const seen = [];
  const server = http.createServer((req, res) => {
    let body = '';
    req.on('data', c => body += c);
    req.on('end', () => {
      seen.push({url: req.url, cookie: req.headers.cookie, body});
      if (req.url === '/api/v2/auth/login') {
        const ok = new URLSearchParams(body).get('password') === 'p&ss w+rd' && new URLSearchParams(body).get('username') === 'admin';
        res.writeHead(200, ok ? {'Set-Cookie': 'SID=abc; path=/'} : {});
        return res.end(ok ? 'Ok.' : 'Fails.');
      }
      if (req.headers.cookie !== 'SID=abc') { res.writeHead(403); return res.end('Forbidden'); }
      res.writeHead(200, {'Content-Type': 'application/json'});
      res.end(req.url.startsWith('/api/v2/torrents/info') ? '[{"progress":0.5,"state":"downloading","name":"x"}]' : 'Ok.');
    });
  });
  await new Promise(r => server.listen(0, '127.0.0.1', r));
  const file = path.join(root, 'torrent');
  fs.writeFileSync(file, script.replace('127.0.0.1:8081', `127.0.0.1:${server.address().port}`));
  const sh = args => new Promise(resolve => {
    const c = spawn('sh', [file, ...args]);
    let out = '';
    c.stdout.on('data', d => out += d);
    c.stderr.on('data', d => out += d);
    c.on('close', code => resolve({code, out}));
  });
  const list = await sh(['list']);
  assert.equal(list.code, 0, list.out);
  assert.match(list.out, /50%\tdownloading\tx/);
  const add = await sh(['magnet:?xt=urn:btih:abc']);
  assert.equal(add.code, 0, add.out);
  assert.match(add.out, /Added: magnet/);
  assert.deepEqual(seen.filter(s => s.url === '/api/v2/auth/login').length, 2, 'one login per run');
  assert.ok(seen.filter(s => s.url !== '/api/v2/auth/login').every(s => s.cookie === 'SID=abc'));
  // Wrong or missing password: a clear message, and nothing is added.
  fs.writeFileSync(cred, 'wrong');
  seen.length = 0;
  const bad = await sh(['magnet:?xt=urn:btih:def']);
  assert.notEqual(bad.code, 0);
  assert.match(bad.out, /did not accept/);
  assert.deepEqual(seen.map(s => s.url), ['/api/v2/auth/login']);
  fs.rmSync(cred);
  const none = await sh(['list']);
  assert.notEqual(none.code, 0);
  assert.match(none.out, /No Web UI password/);
  server.close();
  fs.rmSync(root, {recursive: true});
});
