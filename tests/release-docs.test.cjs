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

test('the download total includes published APKs and Desktop packages across releases', async () => {
  const {releaseDownloads} = await load();
  const android = {name: 'homedroid-0.9.8-beta-arm64-v8a.apk', download_count: 12};
  const desktop = {name: 'homedroid-desktop-v0.9.8-beta-linux-x86_64.tar.gz', download_count: 3};
  const runtime = {name: 'llama-runtime-x86_64.tar.gz', download_count: 10};
  const published_at = '2026-12-04T14:57:50Z';
  assert.equal(releaseDownloads([
    {published_at, prerelease: true, assets: [android, desktop, runtime]},
    {published_at, assets: [{...android, download_count: 4}]},
    {published_at, draft: true, assets: [android]},
    {assets: [android]},
  ]), 19);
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


// A release as GitHub's API returns it, with every file the README and the website link to.
const complete = async (tag, published_at = '2026-12-01T10:00:00Z', draft = false) => {
  const {expectedAssets} = await load();
  return {tag_name: tag, published_at, draft, assets: expectedAssets(tag).map(name => ({name}))};
};

test('--app sets versionName and versionCode and leaves every download link alone', async t => {
  const {release} = await load();
  const f = fixture(t);
  const readme = f.read('README.md'), site = f.read('site/index.html'), checker = f.read('tools/marketing/check-site.mjs');
  const r = release(f.root, '0.9.6.6-beta', {date: '2026-12-05', app: true});
  assert.deepEqual(r.changed, ['app/build.gradle.kts']);
  assert.equal(f.read('app/build.gradle.kts'), '// (0.9.6.6 = 9066, 0.9.7 = 9070)\nversionCode = 9066\nversionName = "0.9.6.6-beta"\n');
  assert.equal(f.read('README.md'), readme, 'the README still points at the released version');
  assert.equal(f.read('site/index.html'), site);
  assert.equal(f.read('tools/marketing/check-site.mjs'), checker);
  assert.deepEqual(release(f.root, '0.9.6.6-beta', {app: true}).changed, [], 'running again changes nothing');
});

test('a release is complete only with the four APKs, SHA256SUMS and the four desktop archives', async () => {
  const {expectedAssets, missingAssets} = await load();
  assert.deepEqual(expectedAssets('v0.9.6.6-beta'), [
    'homedroid-0.9.6.6-beta-arm64-v8a.apk', 'homedroid-0.9.6.6-beta-armeabi-v7a.apk',
    'homedroid-0.9.6.6-beta-x86_64.apk', 'homedroid-0.9.6.6-beta-universal.apk', 'SHA256SUMS',
    'homedroid-desktop-v0.9.6.6-beta-linux-x86_64.tar.gz', 'homedroid-desktop-v0.9.6.6-beta-linux-aarch64.tar.gz',
    'homedroid-desktop-v0.9.6.6-beta-macos-universal.tar.gz', 'homedroid-desktop-v0.9.6.6-beta-windows-x86_64.zip',
  ]);
  const r = await complete('v0.9.6.6-beta');
  assert.deepEqual(missingAssets(r), []);
  r.assets = r.assets.filter(a => !/windows|armeabi/.test(a.name));
  assert.deepEqual(missingAssets(r), ['homedroid-0.9.6.6-beta-armeabi-v7a.apk', 'homedroid-desktop-v0.9.6.6-beta-windows-x86_64.zip']);
  assert.equal(missingAssets({tag_name: 'v0.9.6.6-beta'}).length, 9, 'no assets at all');
  assert.equal(missingAssets({tag_name: 'v0.9.6.6-beta', assets: (await complete('v0.9.6.5-beta')).assets}).length, 8, "another version's files don't count (SHA256SUMS has the same name in every release)");
});

test('the README and the website link to exactly the files a complete release must have', async () => {
  const {documented, expectedAssets} = await load();
  const root = path.resolve(__dirname, '..');
  const names = expectedAssets(documented(root).name);
  for (const file of ['README.md', 'site/index.html']) {
    const text = fs.readFileSync(path.join(root, file), 'utf8');
    const linked = [...text.matchAll(/releases\/download\/v[^/]+\/([^)"'\s<]+)/g)].map(m => m[1]).filter(n => !/\.mp4$/.test(n));
    for (const n of linked) assert.ok(names.includes(n), `${file} links ${n}, which release-docs doesn't wait for`);
    for (const n of names) assert.ok(linked.includes(n), `${file} doesn't link ${n}`);
  }
});

test('the Portuguese routes offer the APKs tracked by release automation', async () => {
  const {documented, expectedAssets, rewrite} = await load();
  const root = path.resolve(__dirname, '..');
  const version = documented(root);
  const homepage = fs.readFileSync(path.join(root, 'site/pt-br/index.html'), 'utf8');
  const faq = fs.readFileSync(path.join(root, 'site/pt-br/faq/index.html'), 'utf8');
  assert.match(homepage, /id="baixar"/);
  assert.match(faq, /href="\/pt-br\/#baixar"/);
  assert.doesNotMatch(homepage + faq, /releases\/latest/);
  const apkLinks = text => [...text.matchAll(/releases\/download\/(v[^/]+)\/([^"\s<]+\.apk)/g)]
    .map(([, tag, apk]) => `${tag}/${apk}`).sort();
  const expectedLinks = name => expectedAssets(name).filter(asset => asset.endsWith('.apk'))
    .map(asset => `v${name}/${asset}`).sort();
  assert.deepEqual(apkLinks(homepage), expectedLinks(version.name));
  const rewritten = rewrite('site/pt-br/index.html', homepage, version.number, '1.2.3', '2026-12-02');
  assert.deepEqual(apkLinks(rewritten), expectedLinks('1.2.3'));
});

test('the Russian routes offer the APKs tracked by release automation', async () => {
  const {documented, expectedAssets, rewrite} = await load();
  const root = path.resolve(__dirname, '..');
  const version = documented(root);
  const homepage = fs.readFileSync(path.join(root, 'site/ru/index.html'), 'utf8');
  const faq = fs.readFileSync(path.join(root, 'site/ru/faq/index.html'), 'utf8');
  assert.match(homepage, /id="skachat"/);
  assert.match(faq, /href="\/ru\/#skachat"/);
  assert.doesNotMatch(homepage + faq, /releases\/latest/);
  const apkLinks = text => [...text.matchAll(/releases\/download\/(v[^/]+)\/([^"\s<]+\.apk)/g)]
    .map(([, tag, apk]) => `${tag}/${apk}`).sort();
  const expectedLinks = name => expectedAssets(name).filter(asset => asset.endsWith('.apk'))
    .map(asset => `v${name}/${asset}`).sort();
  assert.deepEqual(apkLinks(homepage), expectedLinks(version.name));
  const rewritten = rewrite('site/ru/index.html', homepage, version.number, '1.2.3', '2026-12-02');
  assert.deepEqual(apkLinks(rewritten), expectedLinks('1.2.3'));
});

test('the newest complete release is picked by version, skipping drafts, odd tags and unfinished uploads', async () => {
  const {pickRelease} = await load();
  const unfinished = await complete('v0.9.6.11-beta', '2026-12-13T10:00:00Z');
  unfinished.assets.pop();
  assert.deepEqual({...pickRelease([
    await complete('v0.9.6.4-beta', '2026-11-30T07:49:00Z'),
    await complete('v0.9.6.10-beta', '2026-12-09T10:00:00Z'),
    await complete('v0.9.6.9-beta', '2026-12-10T10:00:00Z'),
    unfinished,
    await complete('v0.9.7-beta', null, true),
    await complete('v0.9.8-beta', '2026-12-11T10:00:00Z', true),
    {tag_name: 'desktop-latest', published_at: '2026-12-12T10:00:00Z', draft: false, assets: []},
  ])}, {tag: 'v0.9.6.10-beta', date: '2026-12-09'});
  assert.equal(pickRelease([]), null);
  assert.equal(pickRelease([await complete('v1.0.0', null, true)]), null);
  assert.equal(pickRelease([unfinished]), null, 'a release still being uploaded is not picked');
  assert.equal(pickRelease([{tag_name: 'v0.9.6.6-beta', published_at: '2026-12-01T00:00:00Z', draft: false}]), null, 'no assets key');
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

// The CLI in a fixture, with a stand-in for the gh CLI that prints [fakeRelease] or fails like GitHub's 404.
function cli(t, fakeRelease) {
  const f = fixture(t);
  fs.mkdirSync(path.join(f.root, 'tools'), {recursive: true});
  fs.copyFileSync('tools/release-docs.mjs', path.join(f.root, 'tools/release-docs.mjs'));
  const bin = path.join(f.root, 'bin');
  fs.mkdirSync(bin);
  fs.writeFileSync(path.join(f.root, 'release.json'), JSON.stringify(fakeRelease));
  fs.writeFileSync(path.join(bin, 'gh'), fakeRelease
    ? `#!/bin/sh\necho "$@" >> "${f.root}/gh.log"\ncat "${f.root}/release.json"\n`
    : '#!/bin/sh\necho "gh: Not Found (HTTP 404)" >&2\nexit 1\n', {mode: 0o755});
  const run = args => {
    const env = {...process.env, PATH: `${bin}${path.delimiter}${process.env.PATH}`, GITHUB_REPOSITORY: 'x/y'};
    try { return {code: 0, out: execFileSync(process.execPath, ['tools/release-docs.mjs', ...args], {cwd: f.root, encoding: 'utf8', stdio: 'pipe', env})}; }
    catch (e) { return {code: e.status, out: `${e.stdout}${e.stderr}`}; }
  };
  return {...f, run};
}

test('the CLI fails with --check when the release notes are missing', async t => {
  const f = cli(t, null);
  const missing = f.run(['0.9.6.7-beta', '--date', '2026-12-05', '--check', '--no-verify']);
  assert.equal(missing.code, 1); assert.match(missing.out, /docs\/releases\/v0\.9\.6\.7-beta\.md is missing/);
  assert.match(f.read('README.md'), /Download 0\.9\.6\.5 beta/, 'a refused run changes nothing');
  assert.equal(f.run([]).code, 2);
  const list = path.join(f.root, 'releases.json');
  fs.writeFileSync(list, JSON.stringify([await complete('v0.9.6.4-beta', '2026-11-30T07:49:00Z')]));
  const deployed = f.run(['--releases', list, '--any']);
  assert.equal(deployed.code, 0, deployed.out); assert.match(deployed.out, /0\.9\.6\.5-beta -> 0\.9\.6\.4-beta/);
  assert.match(f.read('site/llms.txt'), /Current documented release: 0\.9\.6\.4-beta\. Last updated: 2026-11-30\./);
  fs.writeFileSync(list, JSON.stringify([{...await complete('v0.9.6.6-beta'), assets: []}]));
  assert.match(f.run(['--releases', list, '--any']).out, /no published release with all its files/);
});

test('the CLI --app bumps only the app version, with no GitHub lookup', t => {
  const f = cli(t, null);
  const out = f.run(['0.9.6.6-beta', '--app']);
  assert.equal(out.code, 0, out.out); assert.match(out.out, /app\/build\.gradle\.kts/);
  assert.match(f.read('app/build.gradle.kts'), /versionName = "0\.9\.6\.6-beta"/);
  assert.match(f.read('README.md'), /Download 0\.9\.6\.5 beta/);
  assert.match(f.read('tools/marketing/check-site.mjs'), /softwareVersion!=='0\.9\.6\.5-beta'/);
});

// The gh stand-in is a shell script on PATH; Windows can only run gh.exe there.
test('the docs bump refuses, with exit code 3 and no changes, until GitHub has every file', {skip: process.platform === 'win32' && 'the fake gh CLI is a shell script, which Windows cannot run'}, async t => {
  const noRelease = cli(t, null);
  const r1 = noRelease.run(['0.9.6.6-beta']);
  assert.equal(r1.code, 3); assert.match(r1.out, /v0\.9\.6\.6-beta isn't complete yet/);
  assert.match(noRelease.read('README.md'), /Download 0\.9\.6\.5 beta/);

  const partial = await complete('v0.9.6.6-beta');
  partial.assets = partial.assets.filter(a => !a.name.endsWith('.zip'));
  const f2 = cli(t, partial);
  const r2 = f2.run(['v0.9.6.6-beta']);
  assert.equal(r2.code, 3); assert.match(r2.out, /homedroid-desktop-v0\.9\.6\.6-beta-windows-x86_64\.zip/);
  assert.match(f2.read('README.md'), /Download 0\.9\.6\.5 beta/);
  assert.match(f2.read('tools/marketing/check-site.mjs'), /softwareVersion!=='0\.9\.6\.5-beta'/);
  assert.match(fs.readFileSync(path.join(f2.root, 'gh.log'), 'utf8'), /api repos\/x\/y\/releases\/tags\/v0\.9\.6\.6-beta/);

  assert.equal(cli(t, {...await complete('v0.9.6.6-beta'), draft: true}).run(['0.9.6.6-beta']).code, 3);

  const f3 = cli(t, await complete('v0.9.6.6-beta', '2026-12-07T08:00:00Z'));
  const r3 = cli(t, await complete('v0.9.6.7-beta')).run(['0.9.6.7-beta', '--check']);
  assert.equal(r3.code, 1, 'complete, but the release notes are still missing'); assert.match(r3.out, /v0\.9\.6\.7-beta\.md is missing/);
  const r4 = f3.run(['0.9.6.6-beta']);
  assert.equal(r4.code, 0, r4.out);
  assert.match(f3.read('README.md'), /Download 0\.9\.6\.6 beta/);
  assert.match(f3.read('site/llms.txt'), /Last updated: 2026-12-07\./, 'the date is the release date');
});
