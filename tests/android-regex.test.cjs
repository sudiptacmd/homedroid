'use strict';
// Android compiles java.util.regex patterns with ICU, which reads "[:" at the start of a character
// class as a POSIX-style property set ("[:Letter:]") and fails with "Incorrect Unicode property"
// when a later ":]" closes it. Desktop Java accepts the same pattern, so JVM tests pass while the
// app crashes on the phone (#235). Keep ":" out of the first position of a character class.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.join(__dirname, '..', 'app', 'src', 'main', 'java');
const files = [];
(function walk(dir) {
  for (const e of fs.readdirSync(dir, {withFileTypes: true})) {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) walk(p); else if (e.name.endsWith('.kt')) files.push(p);
  }
})(root);

test('no Kotlin regex starts a character class with ":" (crashes under Android ICU)', () => {
  const bad = [];
  for (const f of files) {
    fs.readFileSync(f, 'utf8').split('\n').forEach((line, i) => {
      if (!/Regex\(|toRegex\(|Pattern\.compile\(/.test(line)) return;
      // An unescaped "[" followed by ":" or "^:" opens a class whose first member is ":".
      if (/(^|[^\\])\[\^?:/.test(line.replace(/\[:[a-z]+:\]/g, ''))) bad.push(`${path.relative(root, f)}:${i + 1}`);
    });
  }
  assert.deepEqual(bad, []);
});
