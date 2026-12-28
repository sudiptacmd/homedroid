'use strict';
// Android compiles java.util.regex patterns with ICU, which reads "[:" at the start of a character
// class as a POSIX-style property set ("[:Letter:]") and fails with "Incorrect Unicode property"
// when a later ":]" closes it. Desktop Java accepts the same pattern, so JVM tests pass while the
// app crashes on the phone (#235). Keep ":" out of the first position of a character class.
// ICU also rejects a "}" that does not close a {n,m} quantifier, which Java reads as a literal (#431).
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

// Returns the "}" characters of a regex that neither close a {n,m} quantifier nor are escaped.
function strayBraces(re) {
  const bad = [];
  let inClass = false;
  for (let i = 0; i < re.length; i++) {
    const c = re[i];
    if (c === '\\') { i++; continue; }
    if (inClass) { if (c === ']') inClass = false; continue; }
    if (c === '[') { inClass = true; if (re[i + 1] === '^') i++; if (re[i + 1] === ']') i++; continue; }
    if (c === '{') {
      const q = /^\{\d+(,\d*)?\}/.exec(re.slice(i));
      if (q) i += q[0].length - 1;
      continue;
    }
    if (c === '}') bad.push(i);
  }
  return bad;
}

// The pattern of a Regex("...") or Pattern.compile("...") call, as the regex engine sees it.
function regexLiterals(line) {
  const out = [];
  const call = /(?:Regex|Pattern\.compile)\(\s*"((?:[^"\\]|\\.)*)"/g;
  let m;
  while ((m = call.exec(line)) !== null) {
    if (/\$(\{|[A-Za-z_])/.test(m[1])) continue; // Kotlin string templates are skipped
    out.push(m[1].replace(/\\(.)/g, '$1'));
  }
  return out;
}

test('strayBraces finds only a "}" that does not close a quantifier', () => {
  assert.deepEqual(strayBraces('\\{(\\d{1,9})}'), [11]);
  assert.deepEqual(strayBraces('\\{(\\d{1,9})\\}'), []);
  assert.deepEqual(strayBraces('[{}]x{2}'), []);
});

test('no Kotlin regex has a "}" that does not close a quantifier (crashes under Android ICU)', () => {
  const bad = [];
  for (const f of files) {
    fs.readFileSync(f, 'utf8').split('\n').forEach((line, i) => {
      for (const re of regexLiterals(line)) {
        if (strayBraces(re).length) bad.push(`${path.relative(root, f)}:${i + 1}`);
      }
    });
  }
  assert.deepEqual(bad, []);
});
