'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {execFileSync} = require('node:child_process');

const load = () => import('../tools/release-docs.mjs');

function fixture(t, version = '0.9.6.5-beta') {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'release-docs-'));
  t.after(() => fs.rmSync(root, {recursive: true, force: true}));
  const put = (rel, text) => { fs.mkdirSync(path.dirname(path.join(root, rel)), {recursive: true}); fs.writeFileSync(path.join(root, rel), text); };
  const n = version.replace(/-.*/, '');
  put('tools/marketing/check-site.mjs', `if(data.softwareVersion!=='${version}')fail(file,'old software version');\n`);
  put('tools/marketing/README.md', `Every download link points at the v${version} tag.\n`);
  put('README.md', [
    `[Download ${n} beta](https://github.com/x/y/releases/tag/v${version})`,
    `mock API data. Last updated: 1 December 2026.*`,
    '',
    '## What’s new',
    '',
    `**${n} beta** fixes things. **0.9.6.4 beta** did others.`,
    '',
    '## Download',
    '',
    `Homedroid is **${n} beta**.`,
    `[homedroid-${version}-arm64-v8a.apk](https://github.com/x/y/releases/download/v${version}/homedroid-${version}-arm64-v8a.apk)`,
    `[desktop](https://github.com/x/y/releases/download/v${version}/homedroid-desktop-v${version}-linux-x86_64.tar.gz)`,
    'Version 10.9.6.5 and 0.9.6.50 are other versions.',
    '',
  ].join('\n'));
  put('site/index.html', `<meta name="description" content="Free ${n} beta.">\n"softwareVersion": "${version}",\n<p class="fine">Last updated <time datetime="2026-12-01">1 December 2026</time> · ${version}</p>\n`);
  put('site/llms.txt', `Current documented release: ${version}. Last updated: 2026-12-01.\nNew in ${n}: things. New in 0.9.6.4: others.\n`);
  put('site/sitemap.xml', '<url><loc>https://h/</loc><lastmod>2026-12-01</lastmod></url>\n');
  put('site/img/logo.png', 'not text 0.9.6.5');
  put('CHANGELOG.md', `## ${n} beta\n`);
  put('docs/releases/v0.9.6.6-beta.md', '# notes\n');
  put('app/build.gradle.kts', `// (0.9.6.5 = 9065, 0.9.7 = 9070)\nversionCode = 9065\nversionName = "${version}"\n`);
  const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');
  return {root, read};
}

test('versions parse with or without the tag prefix and codes follow the times-ten rule', async () => {
  const {parseVersion, versionCode, newer} = await load();
  assert.deepEqual({...parseVersion('v0.9.6.6-beta')}, {name: '0.9.6.6-beta', number: '0.9.6.6', suffix: '-beta'});
  assert.equal(parseVersion('1.0.0').name, '1.0.0');
  assert.throws(() => parseVersion('latest'), /not a version/);
  assert.throws(() => parseVersion('v0.9.6.6-beta; rm -rf /'), /not a version/);
  assert.equal(versionCode('0.9.6.5'), 9065);
  assert.equal(versionCode('0.9.7'), 9070);
  assert.equal(versionCode('0.9.6.1'), 9061);
  assert.equal(newer('0.9.6.10', '0.9.6.9'), true);
  assert.equal(newer('0.9.7', '0.9.6.5'), true);
  assert.equal(newer('0.9.6.5', '0.9.6.5'), false);
});

test('links, labels and dates move to the new release; history stays', async t => {
  const {release} = await load();
  const f = fixture(t);
  const r = release(f.root, 'v0.9.6.6-beta', {date: '2026-12-05'});
  assert.equal(r.from, '0.9.6.5-beta'); assert.equal(r.to, '0.9.6.6-beta');
  const readme = f.read('README.md');
  assert.match(readme, /\[Download 0\.9\.6\.6 beta\]\(https:\/\/github\.com\/x\/y\/releases\/tag\/v0\.9\.6\.6-beta\)/);
  assert.match(readme, /releases\/download\/v0\.9\.6\.6-beta\/homedroid-0\.9\.6\.6-beta-arm64-v8a\.apk/);
  assert.match(readme, /homedroid-desktop-v0\.9\.6\.6-beta-linux-x86_64/);
  assert.match(readme, /Homedroid is \*\*0\.9\.6\.6 beta\*\*/);
  assert.match(readme, /Last updated: 5 December 2026\./);
  assert.match(readme, /\*\*0\.9\.6\.5 beta\*\* fixes things/, "What's new is hand-written history");
  assert.match(readme, /Version 10\.9\.6\.5 and 0\.9\.6\.50 are other versions/);
  const site = f.read('site/index.html');
  assert.match(site, /Free 0\.9\.6\.6 beta/);
  assert.match(site, /"softwareVersion": "0\.9\.6\.6-beta"/);
  assert.match(site, /<time datetime="2026-12-05">5 December 2026<\/time> · 0\.9\.6\.6-beta/);
  assert.equal(f.read('site/llms.txt'), 'Current documented release: 0.9.6.6-beta. Last updated: 2026-12-05.\nNew in 0.9.6.5: things. New in 0.9.6.4: others.\n');
  assert.match(f.read('site/sitemap.xml'), /<lastmod>2026-12-05<\/lastmod>/);
  assert.match(f.read('tools/marketing/check-site.mjs'), /softwareVersion!=='0\.9\.6\.6-beta'/);
  assert.match(f.read('tools/marketing/README.md'), /v0\.9\.6\.6-beta tag/);
  assert.equal(f.read('CHANGELOG.md'), '## 0.9.6.5 beta\n');
  assert.equal(f.read('site/img/logo.png'), 'not text 0.9.6.5');
  assert.match(f.read('app/build.gradle.kts'), /versionCode = 9065/, 'the app version changes only with --app');
  assert.ok(r.changed.includes('README.md') && !r.changed.includes('CHANGELOG.md'));
});

test('--app sets versionName and versionCode; running again changes nothing', async t => {
  const {release} = await load();
  const f = fixture(t);
  release(f.root, '0.9.6.6-beta', {date: '2026-12-05', app: true});
  assert.equal(f.read('app/build.gradle.kts'), '// (0.9.6.6 = 9066, 0.9.7 = 9070)\nversionCode = 9066\nversionName = "0.9.6.6-beta"\n');
  const again = release(f.root, '0.9.6.6-beta', {date: '2026-12-09', app: true});
  assert.deepEqual(again.changed, []);
  assert.match(f.read('site/llms.txt'), /Last updated: 2026-12-05/, 'dates only move with a new version');
});

test('the newest published release is picked by version, skipping drafts and odd tags', async () => {
  const {pickRelease} = await load();
  const r = (tag_name, published_at, draft = false) => ({tag_name, published_at, draft});
  assert.deepEqual({...pickRelease([
    r('v0.9.6.4-beta', '2026-11-30T07:49:00Z'),
    r('v0.9.6.10-beta', '2026-12-09T10:00:00Z'),
    r('v0.9.6.9-beta', '2026-12-10T10:00:00Z'),
    r('v0.9.7-beta', null, true),
    r('v0.9.8-beta', '2026-12-11T10:00:00Z', true),
    r('desktop-latest', '2026-12-12T10:00:00Z'),
  ])}, {tag: 'v0.9.6.10-beta', date: '2026-12-09'});
  assert.equal(pickRelease([]), null);
  assert.equal(pickRelease([r('v1.0.0', null, true)]), null);
});

test('--any moves the docs back to an older published release (the untagged version on main)', async t => {
  const {release} = await load();
  const f = fixture(t);
  assert.throws(() => release(f.root, 'v0.9.6.4-beta', {date: '2026-11-30'}), /older/);
  const r = release(f.root, 'v0.9.6.4-beta', {date: '2026-11-30', any: true});
  assert.equal(r.to, '0.9.6.4-beta');
  assert.match(f.read('README.md'), /releases\/download\/v0\.9\.6\.4-beta\/homedroid-0\.9\.6\.4-beta-arm64-v8a\.apk/);
  assert.match(f.read('site/index.html'), /<time datetime="2026-11-30">30 November 2026<\/time> · 0\.9\.6\.4-beta/);
  assert.match(f.read('tools/marketing/check-site.mjs'), /softwareVersion!=='0\.9\.6\.4-beta'/);
});

test('an older version or a bad date is refused without touching files', async t => {
  const {release} = await load();
  const f = fixture(t);
  const before = f.read('README.md');
  assert.throws(() => release(f.root, '0.9.6.4-beta', {date: '2026-12-05'}), /older than the documented 0\.9\.6\.5-beta/);
  assert.throws(() => release(f.root, '0.9.6.6-beta', {date: '5 Dec'}), /not a date/);
  assert.equal(f.read('README.md'), before);
});

test('the CLI fails with --check when the release notes are missing', t => {
  const f = fixture(t);
  fs.mkdirSync(path.join(f.root, 'tools'), {recursive: true});
  fs.copyFileSync('tools/release-docs.mjs', path.join(f.root, 'tools/release-docs.mjs'));
  const run = args => {
    try { return {code: 0, out: execFileSync(process.execPath, ['tools/release-docs.mjs', ...args], {cwd: f.root, encoding: 'utf8', stdio: 'pipe'})}; }
    catch (e) { return {code: e.status, out: e.stdout + e.stderr}; }
  };
  const missing = run(['0.9.6.7-beta', '--date', '2026-12-05', '--check']);
  assert.equal(missing.code, 1); assert.match(missing.out, /docs\/releases\/v0\.9\.6\.7-beta\.md is missing/);
  assert.match(f.read('README.md'), /Download 0\.9\.6\.5 beta/, 'a refused run changes nothing');
  assert.equal(run([]).code, 2);
  const list = path.join(f.root, 'releases.json');
  fs.writeFileSync(list, JSON.stringify([{tag_name: 'v0.9.6.4-beta', published_at: '2026-11-30T07:49:00Z', draft: false}]));
  const deployed = run(['--releases', list, '--any']);
  assert.equal(deployed.code, 0, deployed.out); assert.match(deployed.out, /0\.9\.6\.5-beta -> 0\.9\.6\.4-beta/);
  assert.match(f.read('site/llms.txt'), /Current documented release: 0\.9\.6\.4-beta\. Last updated: 2026-11-30\./);
  fs.writeFileSync(list, '[]');
  assert.match(run(['--releases', list, '--any']).out, /no published release/);
});
