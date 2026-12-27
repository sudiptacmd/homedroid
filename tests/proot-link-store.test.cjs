// Run with node --test tests/proot-link-store.test.cjs (no dependencies).
// Guards where proot keeps the contents of faked hard links for modules with a "linkStore".
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const read = p => fs.readFileSync(path.join(__dirname, '..', p), 'utf8');

test('a link store is a persistent folder of the module that nothing else binds', () => {
  const stores = JSON.parse(read('app/src/main/assets/apps.json'))
    .flatMap(a => (a.services || []).filter(s => s.linkStore).map(s => [a.id, s]));
  assert.ok(stores.some(([id]) => id === 't3code'));
  for (const [id, s] of stores) {
    assert.match(s.linkStore, /^@data\/[a-z-]+$/, id);
    assert.ok(!s.binds.some(([host]) => host === s.linkStore), `${id}: Homedroid binds it at its real path`);
  }
});

test('proot names stored files by inode, so equal names never replace each other', () => {
  const patch = read('native/patches/proot-l2s-dir-unique-names.patch');
  assert.match(patch, /^\+\+\+ b\/src\/extension\/link2symlink\/link2symlink\.c$/m);
  assert.match(patch, /^ \t\tif \(get_l2s_directory\(\)\) \{$/m, 'only with a link store');
  assert.match(patch, /^\+\t+snprintf\(unique_name, sizeof\(unique_name\), "%llx\.%\.200s",$/m);
  assert.match(patch, /^\+\t+\(unsigned long long\) statl\.st_ino, name\);$/m);
  assert.match(read('native/build-proot.sh'), /patches\/proot-\*\.patch/);
});

test('both ways into the container bind the store at its own path and tell proot about it', () => {
  for (const f of ['Services', 'T3Code']) {
    const kt = read(`app/src/main/java/dev/homedroid/${f}.kt`);
    assert.match(kt, /listOfNotNull\((?:linkStore|Apps\.linkStore\(dataDir, svc\))\?\.let \{ it\.path to it\.path \}\)/, f);
    assert.match(kt, /Apps\.linkStoreEnv\(/, f);
  }
});
