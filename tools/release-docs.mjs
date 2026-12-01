#!/usr/bin/env node
// Points the README and the website at a new Homedroid release.
//
//   node tools/release-docs.mjs 0.9.6.6-beta            # links, version labels and dates
//   node tools/release-docs.mjs 0.9.6.6-beta --app      # also versionName/versionCode in app/build.gradle.kts
//   node tools/release-docs.mjs v0.9.6.6-beta --date 2026-12-05 --check
//
// The version the docs currently show is read from tools/marketing/check-site.mjs (the version
// the site checker expects), and every mention of it is moved to the new one: download and tag
// links, APK and Desktop asset names, the release-notes link, labels such as "0.9.6.5 beta", and
// the "Last updated" dates. Hand-written history stays as it is: CHANGELOG.md, docs/releases/,
// the README's "What's new" section and "New in <old>:" sentences in site/llms.txt. Those, and
// the release notes for the new version, are still written by hand.
//
// With --check, the website is validated afterwards (tools/marketing/check-site.mjs): a missing
// docs/releases/v<new>.md fails there. Used by .github/workflows/release-docs.yml.
// Node built-ins only. Exits 0 with "already at <version>" when there is nothing to do.
import fs from 'node:fs';
import path from 'node:path';
import {execFileSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';

const MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];

/** "v0.9.6.6-beta" or "0.9.6.6-beta" -> {name: "0.9.6.6-beta", number: "0.9.6.6", suffix: "-beta"}. */
export function parseVersion(raw) {
  const m = /^v?(\d+(?:\.\d+){1,3})(-[a-z][a-z0-9.]*)?$/.exec(String(raw).trim());
  if (!m) throw new Error(`not a version: ${raw} (expected something like 0.9.6.6-beta)`);
  return {name: m[1] + (m[2] || ''), number: m[1], suffix: m[2] || ''};
}

/** Version code: the first three parts times 10 plus the fourth (0.9.6.5 = 9065, 0.9.7 = 9070). */
export function versionCode(number) {
  const [a, b, c = 0, d = 0] = number.split('.').map(Number);
  return ((a * 1000 + b * 100 + c) * 10) + d;
}

/** Whether version number [a] is newer than [b]. */
export function newer(a, b) {
  const x = a.split('.').map(Number), y = b.split('.').map(Number);
  for (let i = 0; i < Math.max(x.length, y.length); i++) {
    const d = (x[i] || 0) - (y[i] || 0);
    if (d) return d > 0;
  }
  return false;
}

const escape = s => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/** Every standalone mention of version number [from] (not 0.9.6.50 or 10.9.6.5). */
const mentions = from => new RegExp(`(?<![\\d.])${escape(from)}(?![\\d])`, 'g');

/** The text of [file] with [from] moved to [to] and dates set to [date] (YYYY-MM-DD). */
export function rewrite(file, text, from, to, date) {
  const [y, mo, d] = date.split('-').map(Number), human = `${d} ${MONTHS[mo - 1]} ${y}`;
  const base = path.basename(file);
  const keep = [];
  // Protect hand-written history so the global replace below can't touch it.
  const hold = re => { text = text.replace(re, m => `\u0000${keep.push(m) - 1}\u0000`); };
  if (base === 'README.md') hold(/^## What’s new\n[\s\S]*?(?=^## )/m);
  if (base === 'llms.txt' || base === 'llms-full.txt') hold(new RegExp(`New in ${escape(from)}:`, 'g'));
  text = text.replace(mentions(from), to);
  text = text
    .replace(/<time datetime="\d{4}-\d{2}-\d{2}">[^<]*<\/time>/g, `<time datetime="${date}">${human}</time>`)
    .replace(/<lastmod>\d{4}-\d{2}-\d{2}<\/lastmod>/g, `<lastmod>${date}</lastmod>`)
    .replace(/(Last updated: )\d{4}-\d{2}-\d{2}/g, `$1${date}`)
    .replace(/(Last updated: )\d{1,2} [A-Z][a-z]+ \d{4}/g, `$1${human}`);
  return text.replace(/\u0000(\d+)\u0000/g, (_, i) => keep[i]);
}

/** app/build.gradle.kts with versionName and versionCode set for [v]. */
export function rewriteGradle(text, v) {
  const code = versionCode(v.number);
  return text
    .replace(/versionName = "[^"]*"/, `versionName = "${v.name}"`)
    .replace(/versionCode = \d+/, `versionCode = ${code}`)
    .replace(/\((\d+(?:\.\d+)+) = (\d+), /, `(${v.number} = ${code}, `);
}

/** Files that mention the documented release, relative to [root]. */
export function targets(root) {
  const walk = dir => fs.readdirSync(dir, {withFileTypes: true})
    .flatMap(e => e.isDirectory() ? walk(path.join(dir, e.name)) : [path.join(dir, e.name)]);
  const site = fs.existsSync(path.join(root, 'site')) ? walk(path.join(root, 'site')).filter(f => /\.(html|txt|xml)$/.test(f)) : [];
  return [path.join(root, 'README.md'), path.join(root, 'tools/marketing/README.md'), path.join(root, 'tools/marketing/check-site.mjs'), ...site]
    .filter(f => fs.existsSync(f));
}

/** The release the docs show now, from the site checker's expected softwareVersion. */
export function documented(root) {
  const s = fs.readFileSync(path.join(root, 'tools/marketing/check-site.mjs'), 'utf8');
  const m = /softwareVersion!=='([^']+)'/.exec(s);
  if (!m) throw new Error('tools/marketing/check-site.mjs has no softwareVersion check to read the current version from');
  return parseVersion(m[1]);
}

/** Moves the docs under [root] to [to]; returns the files it changed (relative paths). */
export function release(root, to, {date, app = false} = {}) {
  const v = parseVersion(to), from = documented(root);
  date ||= new Date().toISOString().slice(0, 10);
  if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) throw new Error(`not a date: ${date}`);
  if (from.number !== v.number && !newer(v.number, from.number)) throw new Error(`${v.name} is older than the documented ${from.name}`);
  const changed = [];
  const write = (file, next) => {
    if (next === fs.readFileSync(file, 'utf8')) return;
    fs.writeFileSync(file, next);
    changed.push(path.relative(root, file));
  };
  if (from.number !== v.number) {
    for (const file of targets(root)) write(file, rewrite(file, fs.readFileSync(file, 'utf8'), from.number, v.number, date));
  }
  if (app) {
    const gradle = path.join(root, 'app/build.gradle.kts');
    write(gradle, rewriteGradle(fs.readFileSync(gradle, 'utf8'), v));
  }
  return {from: from.name, to: v.name, changed};
}

if (process.argv[1] && fileURLToPath(import.meta.url) === path.resolve(process.argv[1])) {
  const args = process.argv.slice(2), flag = name => { const i = args.indexOf(name); return i < 0 ? null : args.splice(i, 2)[1] ?? ''; };
  const app = args.includes('--app'), check = args.includes('--check');
  const date = flag('--date');
  const [version] = args.filter(a => !a.startsWith('--'));
  if (!version) {
    console.error('usage: node tools/release-docs.mjs <version> [--app] [--date YYYY-MM-DD] [--check]');
    process.exit(2);
  }
  const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
  try {
    const r = release(root, version, {date: date || undefined, app});
    console.log(r.changed.length ? `${r.from} -> ${r.to}: ${r.changed.length} files\n  ${r.changed.join('\n  ')}` : `already at ${r.to}`);
    const notes = path.relative(root, path.join(root, `docs/releases/v${r.to}.md`));
    if (!fs.existsSync(path.join(root, notes))) {
      // The site links to the notes on GitHub, which the site checker can't see.
      if (check) throw new Error(`${notes} is missing: write the release notes first, the README and website link to them`);
      console.warn(`warning: ${notes} doesn't exist yet; the release-notes links point at it`);
    }
    if (check) execFileSync(process.execPath, ['tools/marketing/check-site.mjs'], {cwd: root, stdio: 'inherit'});
  } catch (e) {
    console.error(`release-docs: ${e.message}`);
    process.exit(1);
  }
}
