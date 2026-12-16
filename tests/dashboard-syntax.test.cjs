const {test} = require('node:test');
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {join} = require('node:path');
const vm = require('node:vm');

test('all inline dashboard scripts parse as complete JavaScript', () => {
  const html = readFileSync(join(__dirname, '../app/src/main/assets/dashboard.html'), 'utf8');
  const scripts = [...html.matchAll(/<script\b[^>]*>([\s\S]*?)<\/script>/gi)];
  assert.ok(scripts.length > 0);
  for (const [index, script] of scripts.entries()) {
    assert.doesNotThrow(() => new vm.Script(script[1], {filename: `dashboard-script-${index}.js`}));
  }
});
