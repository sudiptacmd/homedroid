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
  assert.match(html, /\.notice \{[^}]*align-items: center/);
});
