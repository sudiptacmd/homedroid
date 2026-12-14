'use strict';
// The dashboard's show-password buttons: real, keyboard-operable <button>s (TV remote / D-pad).
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];
const start = script.indexOf('// ---- Password toggle ---');
const section = script.slice(start);

function el(tag) {
  const e = {tag, dataset: {}, attrs: {}, children: [], type: tag === 'input' ? 'password' : '', focused: 0, selection: null,
    setAttribute(k, v) { this.attrs[k] = v; }, hasAttribute(k) { return k in this.attrs; },
    replaceWith(w) { this.replaced = w; }, append(...c) { this.children.push(...c); },
    closest() { return this.label || null; }, focus() { this.focused++; },
    setSelectionRange(a, b) { this.selection = [a, b]; }, selectionEnd: 3};
  return e;
}
function load(language, ids = ['#password']) {
  const inputs = Object.fromEntries(ids.map(id => [id, el('input')]));
  const ctx = vm.createContext({$: s => inputs[s], icon: n => `<svg #i-${n}>`, moduleConnectionLocale: () => language,
    document: {createElement: el}});
  vm.runInContext(section, ctx);
  return {ctx, inputs};
}

test('the section is the last one, after the status bootstrap, so other tests never slice it', () => {
  assert.ok(start > script.indexOf("api('status', {local: true}).then(showApp)"));
});

test('login and Settings password fields each get a toggle', () => {
  assert.match(section, /\['#password', '#currentPassword', '#newPassword', '#confirmPassword'\]/);
});

test('the toggle is a type=button with aria-label and aria-pressed, and toggles the field', () => {
  const {ctx, inputs} = load('en', []);
  inputs['#password'] = el('input');
  inputs['#password'].label = {textContent: ' Password '};
  const button = vm.runInContext("addPasswordToggle($('#password'))", ctx);
  assert.equal(button.tag, 'button');
  assert.equal(button.type, 'button');
  assert.equal(button.attrs['aria-label'], 'Show password');
  assert.equal(button.attrs['aria-pressed'], 'false');
  assert.equal(inputs['#password'].attrs['aria-label'], 'Password');
  assert.deepEqual(inputs['#password'].replaced.children, [inputs['#password'], button]);
  button.onclick();
  assert.equal(inputs['#password'].type, 'text');
  assert.equal(button.attrs['aria-pressed'], 'true');
  assert.match(button.innerHTML, /eyeoff/);
  assert.deepEqual(inputs['#password'].selection, [3, 3]);
  assert.equal(inputs['#password'].focused, 1);
  button.onclick();
  assert.equal(inputs['#password'].type, 'password');
  assert.equal(button.attrs['aria-pressed'], 'false');
});

test('it is added once per field and localized', () => {
  const {ctx} = load('pt-BR');
  assert.equal(vm.runInContext("addPasswordToggle($('#password'))", ctx), null, 'already added at load');
  assert.equal(vm.runInContext("passwordToggleCopy['pt-BR']", ctx), 'Mostrar senha');
  assert.equal(vm.runInContext("passwordToggleCopy.ru", ctx), 'Показать пароль');
  assert.equal(vm.runInContext("passwordToggleCopy['zh-CN']", ctx), '显示密码');
  const ar = load('ar', []);
  const input = el('input');
  const b = vm.runInContext('addPasswordToggle', ar.ctx)(input);
  assert.equal(b.dir, 'rtl');
  assert.equal(load('fr').ctx && vm.runInContext("passwordToggleCopy.en", load('fr').ctx), 'Show password');
});

test('the CSS gives the button a visible focus ring and the login form no submit side effects', () => {
  assert.match(html, /\.pw-toggle:focus-visible \{[^}]*outline: 3px solid var\(--accent\)/);
  assert.match(section, /button\.type = 'button'/);
});
