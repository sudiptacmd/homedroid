'use strict';
// Simplified Chinese dashboard layer: catalogue size, locale gate, exact/pattern/phrase
// translation, and that English copy stays the untouched source for other languages.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const html = fs.readFileSync(path.join(__dirname, '..', 'app/src/main/assets/dashboard.html'), 'utf8');
const layer = html.split('<script data-zhcn-i18n>')[1].split('</script>')[0];

function load(language) {
  const sandbox = {navigator: {language}, console};
  sandbox.globalThis = sandbox;
  vm.runInNewContext(layer, sandbox);
  return sandbox.__hdZhCn;
}

test('zh-CN layer exposes a full catalogue', () => {
  const api = load('zh-CN');
  assert.ok(api.dictSize > 1800, `dictSize ${api.dictSize}`);
  assert.ok(api.patternCount > 300, `patternCount ${api.patternCount}`);
});

test('locale gate: Simplified Chinese only, Traditional keeps English fallback', () => {
  const {isZhCn} = load('en');
  for (const tag of ['zh', 'zh-CN', 'zh-Hans', 'zh-Hans-CN', 'zh-SG', 'zh-MY']) assert.equal(isZhCn(tag), true, tag);
  for (const tag of ['zh-TW', 'zh-HK', 'zh-MO', 'zh-Hant', 'en', 'pt-BR', 'ar', '']) assert.equal(isZhCn(tag), false, tag);
});

test('exact, pattern and phrase translation', () => {
  const {translateText} = load('zh-CN');
  assert.equal(translateText('Settings'), '设置');
  assert.equal(translateText('  Log out  '), '  退出登录  ');
  assert.equal(translateText('Update all (3)'), '全部更新（3）');
  assert.equal(translateText('5 min ago'), '5 分钟前');
  assert.match(translateText('Enter the dashboard password shown in the Homedroid app on your phone.'), /密码/);
  // Unknown / user data passes through unchanged.
  assert.equal(translateText('my-holiday-photo.jpg'), 'my-holiday-photo.jpg');
  assert.equal(translateText('192.168.1.20:8096'), '192.168.1.20:8096');
});

test('layer does not replace the English source copy', () => {
  assert.match(html, /<span class="nav-label">Overview<\/span>/);
  assert.match(html, /Enter the dashboard password shown in the Homedroid app/);
});

test('residual copy from device screenshots is translated', () => {
  const {translateText} = load('zh-CN');
  assert.match(translateText('AI is off on this phone. Turn it on to chat and to open the API for your other apps.'), /AI 已关闭/);
  assert.equal(translateText('Turn on AI'), '开启 AI');
  assert.match(translateText('No models yet: download one or connect a service below'), /尚无模型/);
  assert.match(translateText("Pick a model and ask something. Answers stream in as they're written."), /选择一个模型/);
  assert.equal(translateText('Ask anything…'), '随便问点什么…');
  assert.match(translateText('Ask about your phone…'), /手机/);
  assert.match(translateText('The agent needs a model that can call tools. Set one up in '), /智能体/);
  assert.equal(translateText('Installed'), '已安装');
  assert.equal(translateText('Outdated'), '有更新');
  // Internal whitespace (wrapped markup) still matches the catalogue.
  assert.match(translateText('AI is off on this phone.\n  Turn it on to chat and to open the API for your other apps.'), /AI 已关闭/);
  // Module notices with interpolated secrets.
  assert.match(translateText("Web UI login: admin / s3cret · show this phone's device ID under Actions → Show ID to pair your other devices"), /设备 ID/);
});

test('layer handles attributes, options and language override', () => {
  assert.match(layer, /hd-lang/);
  assert.match(layer, /aria-placeholder/);
  assert.match(layer, /setAttribute\('value', node\.nodeValue\.trim\(\)\)/);
});

// Parity guards for the runtime translation layer. The layer matches rendered English
// literals, so an English copy edit would otherwise drop that string back to English
// silently. These tests fail instead: new or changed static copy needs a dictionary
// entry, and a dictionary entry whose English source has gone away needs updating.
const decode = s => s.replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>')
  .replace(/&quot;/g, '"').replace(/&nbsp;/g, ' ').replace(/\s+/g, ' ').trim();

test('parity: every static English string in the dashboard has a zh-CN translation', () => {
  const {translateText} = load('zh-CN');
  const statik = html.replace(/<script[\s\S]*?<\/script>/g, '').replace(/<style[\s\S]*?<\/style>/g, '')
    .replace(/<!--[\s\S]*?-->/g, '');
  const texts = new Set();
  for (const m of statik.matchAll(/>([^<]+)</g)) { const t = decode(m[1]); if (t) texts.add(t); }
  for (const m of statik.matchAll(/(?:title|placeholder|aria-label|alt|label)="([^"]+)"/g)) {
    const t = decode(m[1]); if (t) texts.add(t);
  }
  // Product names, code samples and placeholder values stay as they are.
  const keep = new Set(['Homedroid', 'IPCam', 'AI', 'MCP', '⌘ K / Ctrl K', 'Ctrl K', 'ethtool -s <interface> wol g',
    'ipconfig /all', 'ip link', 'POST /api/wol/wake', '{"id": "…"}', '{"mac": "…"}', 'ntfy', 'Telegram',
    'CPU', 'GPU', 'OpenAI', 'Google Gemini', 'Alpine Linux', 'alpine', 'Alpine', 'cat ~/.ssh/id_ed25519.pub',
    'ssh-keygen -t ed25519', '2xx', '3xx', '4xx', '5xx', 'MacroPads', 'imap.gmail.com', 'homedroid-7f3k2q',
    '123456:ABC…', 'http://192.168.1.10:11434/v1', 'sk-…', 'Shell', 'ssh-ed25519 AAAA… you@laptop']);
  const missing = [...texts].filter(t => /[A-Za-z]{2,}/.test(t) && !keep.has(t) && translateText(t) === t);
  assert.deepEqual(missing, [], `static English copy with no zh-CN translation: ${missing.join(' | ')}`);
});

test('parity: every dictionary entry still matches an English source string', () => {
  const dict = JSON.parse(layer.match(/const DICT = (\{.*?\});\n/s)[1]);
  let corpus = html.replace(/<script data-zhcn-i18n>[\s\S]*?<\/script>/, '');
  const walk = dir => {
    for (const e of fs.readdirSync(dir, {withFileTypes: true})) {
      const p = path.join(dir, e.name);
      if (e.isDirectory()) walk(p);
      else if (/\.(kt|json|xml|js)$/.test(e.name)) corpus += '\n' + fs.readFileSync(p, 'utf8');
    }
  };
  walk(path.join(__dirname, '..', 'app/src/main'));
  const norm = s => decode(s.replace(/\\"/g, '"').replace(/\\'/g, "'").replace(/\\n/g, ' '));
  const source = norm(corpus);
  // Copy assembled at render time (a name or state interpolated into a template) never
  // appears as one literal in the source; those entries are keyed by rendered text.
  const composed = [
    /^(Also delete everything in the|Also copy the|Delete the) .+\??$/,
    /^.+ location$/,
    /^.+: inside the app$/,
    /^Can be large; it's copied over the network\. Without it, the app starts with an empty .+ there\.$/,
    /^(audiobook|photo|game|video|media) library$/,
    /^synced folders$/,
    /^Layout: .+$/,
    /^(Declined|Unhealthy|Stopping)$/,
    /^(Authorization|Secret): <redacted>$/,
    /^(fits in memory|leaves little memory for other apps|needs more memory than this phone has)$/,
    /^Media library \(Jellyfin, qBittorrent\)$/,
    /^Too many password attempts\. Try again in 30 seconds\.$/,
    /^No such database$/,
  ];
  const stale = Object.keys(dict).filter(k => !source.includes(norm(k)) && !composed.some(re => re.test(k)));
  assert.deepEqual(stale, [], `dictionary entries with no English source left: ${stale.join(' | ')}`);
});

test('unknown words that collide with Object.prototype pass through unchanged', () => {
  const {translateText} = load('zh-CN');
  assert.equal(translateText('constructor'), 'constructor');
  assert.equal(translateText('the constructor pattern here'), 'the constructor pattern here');
});
