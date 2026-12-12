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
