'use strict';
// Every other dashboard test slices a section out of dashboard.html and runs it on its own, so a
// clash between sections (two top-level `const`s with the same name, from features merged in
// separately) only shows up in the browser, where it stops the whole dashboard from loading:
// "Identifier 'rt' has already been declared" in 2.0.0. Compiling each inline script as a whole
// catches that without running it.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const html = fs.readFileSync(path.join(__dirname, '..', 'app', 'src', 'main', 'assets', 'dashboard.html'), 'utf8');

function inlineScripts(source) {
  const out = [];
  const re = /<script\b([^>]*)>([\s\S]*?)<\/script>/gi;
  for (let m; (m = re.exec(source));) {
    const attrs = m[1];
    if (/\bsrc\s*=/.test(attrs)) continue;
    const type = /\btype\s*=\s*["']?([^"'\s>]+)/i.exec(attrs)?.[1];
    if (type && !/^(text|application)\/javascript$|^module$/i.test(type)) continue;
    out.push({line: source.slice(0, m.index).split('\n').length, code: m[2]});
  }
  return out;
}

test('dashboard.html has inline scripts to check', () => {
  assert.ok(inlineScripts(html).length >= 2);
});

test('each inline dashboard script compiles as a whole (no duplicate top-level declarations)', () => {
  for (const {line, code} of inlineScripts(html)) {
    assert.doesNotThrow(() => new vm.Script(code, {filename: `dashboard.html:<script> at line ${line}`}),
      `the <script> starting at line ${line} must compile`);
  }
});

test('the whole-script check catches a duplicate top-level const', () => {
  assert.throws(() => new vm.Script('const rt = {};\nfunction f() {}\nconst rt = {s: null};'), /already been declared/);
});
