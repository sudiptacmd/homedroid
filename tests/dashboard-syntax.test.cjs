// Every inline <script> in dashboard.html must parse as one whole program. Other suites slice single
// sections into node:vm, so a top-level name declared twice in two sections (2.0.0's duplicate `rt`,
// #278) passed them all while the browser refused the entire script and showed a blank dashboard.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {join} = require('node:path');
const vm = require('node:vm');

const html = readFileSync(join(__dirname, '../app/src/main/assets/dashboard.html'), 'utf8');
const scripts = [...html.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script>/gi)]
  .filter(([, attrs]) => !/\bsrc=|type=["']?(?!module|text\/javascript)[^"'\s>]+/i.test(attrs))
  .map(([, , body]) => body);

test('dashboard has inline scripts to check', () => assert.ok(scripts.length > 0));

test('every inline dashboard script parses as a complete program', () => {
  for (const [i, body] of scripts.entries()) {
    assert.doesNotThrow(() => new vm.Script(body, {filename: `dashboard-script-${i}.js`}));
  }
});

test('no top-level const/let/class name is declared twice across the inline scripts', () => {
  // Classic scripts share one global lexical scope, so a clash between two <script> tags also breaks the page.
  const seen = new Map(), dupes = [];
  for (const body of scripts) {
    for (const m of body.matchAll(/^(?:const|let|class)\s+([A-Za-z_$][\w$]*)/gm)) {
      if (seen.has(m[1])) dupes.push(m[1]); else seen.set(m[1], true);
    }
  }
  assert.deepEqual(dupes, []);
});
