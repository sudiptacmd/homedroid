// Localization guards: the English catalogue is the key set; Brazilian Portuguese must
// translate every key without changing placeholders. Migrated screens must not carry
// hardcoded UI text. See docs/i18n.md.
"use strict";
const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");

const root = path.join(__dirname, "..");
const EN = path.join(root, "app/src/main/res/values/strings.xml");
const PT = path.join(root, "app/src/main/res/values-pt-rBR/strings.xml");

function read(file) {
  return fs.readFileSync(file, "utf8");
}

/** name -> raw XML body, for <string> and each <plurals> item. */
function catalog(xml) {
  const strings = new Map();
  const plurals = new Map();
  for (const m of xml.matchAll(/<string name="([^"]+)"(?:\s[^>]*)?>([\s\S]*?)<\/string>/g)) {
    strings.set(m[1], m[2]);
  }
  for (const m of xml.matchAll(/<plurals name="([^"]+)">([\s\S]*?)<\/plurals>/g)) {
    const items = new Map();
    for (const i of m[2].matchAll(/<item quantity="([^"]+)">([\s\S]*?)<\/item>/g)) items.set(i[1], i[2]);
    plurals.set(m[1], items);
  }
  return { strings, plurals };
}

/** Positional and printf placeholders, in order; %% is a literal percent sign. */
function placeholders(body) {
  return [...body.replace(/%%/g, "").matchAll(/%(\d+\$)?[-+ 0-9.]*[a-zA-Z]/g)].map((m) => m[1] || "?");
}

test("Portuguese translates every English string", () => {
  const en = catalog(read(EN)).strings;
  const pt = catalog(read(PT)).strings;
  const missing = [...en.keys()].filter((k) => !pt.has(k));
  const extra = [...pt.keys()].filter((k) => !en.has(k));
  assert.deepEqual(missing, [], `missing pt-BR strings: ${missing.join(", ")}`);
  assert.deepEqual(extra, [], `unknown pt-BR strings: ${extra.join(", ")}`);
  for (const [key, body] of pt) {
    assert.ok(body.trim().length > 0, `${key} is empty`);
    assert.deepEqual(placeholders(body), placeholders(en.get(key)), `${key} changed its placeholders`);
  }
});

test("Portuguese plurals match the English quantities", () => {
  const en = catalog(read(EN)).plurals;
  const pt = catalog(read(PT)).plurals;
  assert.deepEqual([...pt.keys()].sort(), [...en.keys()].sort());
  for (const [key, items] of en) {
    assert.deepEqual([...pt.get(key).keys()].sort(), [...items.keys()].sort(), `${key} quantities differ`);
    for (const [quantity, body] of items) {
      assert.deepEqual(placeholders(pt.get(key).get(quantity)), placeholders(body), `${key}.${quantity} placeholders differ`);
    }
  }
});

test("language preference only offers shipped catalogues", () => {
  const core = read(path.join(root, "app/src/main/java/dev/homedroid/LocaleCore.kt"));
  const config = read(path.join(root, "app/src/main/java/dev/homedroid/Config.kt"));
  assert.match(core, /val offered = listOf\(SYSTEM, ENGLISH, PORTUGUESE_BRAZIL\)/);
  assert.match(core, /const val DEFAULT = PORTUGUESE_BRAZIL/);
  assert.match(config, /prefs\.getString\("language", LocaleCore\.DEFAULT\)/);
  assert.ok(fs.existsSync(PT), "values-pt-rBR/strings.xml is missing");
});

test("migrated screens carry no hardcoded UI text", () => {
  const migrated = fs.readFileSync(path.join(root, "tests/i18n-migrated.txt"), "utf8")
    .split("\n").map((line) => line.trim()).filter((line) => line && !line.startsWith("#"));
  const hardcoded = [
    /\bdesign\.text\(\s*"[^"]/,
    /\bdesign\.button\(\s*"[^"]/,
    /\bdesign\.banner\([^,]+,[^,]+,\s*"[^"]/,
    /\bdesign\.listRow\([^,]+,\s*"[^"]/,
    /\bdesign\.switchRow\([^,]+,\s*"[^"]/,
    /\bdesign\.group\([^,]+,\s*"[^"]/,
    /\bdesign\.header\(\s*"[^"]/,
    /\bdesign\.state\([^,]+,\s*"[^"]/,
    /\bdesign\.actionTile\([^,]+,\s*"[^"]/,
    /\bdesign\.gaugeTile\([^,]+,\s*"[^"]/,
    /\bdesign\.snackbar\(\s*"[^"]/,
    /\bdesign\.sheet\(\s*"[^"]/,
    /\bdesign\.confirm\(\s*"[^"]/,
    /\bdesign\.choose\(\s*"[A-Za-z]/,
    /\bdesign\.page\(\s*"[A-Za-z]/,
    /\bdesign\.pill\(\s*"[A-Za-z]/,
    /\bdesign\.segmented\(\s*listOf\(\s*"[A-Za-z]/,
    /\bdesign\.field\([^,]+,\s*"[A-Za-z]/,
    /\bsetText\(\s*"[A-Za-z]/,
    /\bsetTitle\(\s*"[A-Za-z]/,
    /\bcontentDescription\s*=\s*"[A-Za-z]/,
  ];
  for (const file of migrated) {
    const source = read(path.join(root, file));
    for (const pattern of hardcoded) {
      const hit = source.match(pattern);
      assert.equal(hit, null, `${file} still has hardcoded UI text: ${hit && hit[0]}`);
    }
  }
});

test("website locale routes expose a scalable language selector", () => {
  const pages = [
    ["site/index.html", 'lang="en"', 'href="/pt-br/"'],
    ["site/faq/index.html", 'lang="en"', 'href="/pt-br/faq/"'],
    ["site/pt-br/index.html", 'lang="pt-BR"', 'href="/"'],
    ["site/pt-br/faq/index.html", 'lang="pt-BR"', 'href="/faq/"'],
  ];
  for (const [file, language, alternate] of pages) {
    const html = read(path.join(root, file));
    assert.ok(html.includes(`<html ${language}`), `${file} has wrong document language`);
    assert.match(html, /class="nav-language"/, `${file} has no language selector`);
    assert.ok(html.includes(alternate), `${file} does not link to its alternate locale`);
  }
  const englishFaq = read(path.join(root, "site/faq/index.html"));
  const portugueseFaq = read(path.join(root, "site/pt-br/faq/index.html"));
  assert.doesNotMatch(englishFaq, /Is Homedroid available in Portuguese/i);
  assert.doesNotMatch(portugueseFaq, /O Homedroid está disponível em português/i);
});
