'use strict';
// Resource guard banner: the dashboard warns at the same shares ResourceGuardCore.kt enforces on the
// phone (90% used warns, 95% refuses new installs and updates), on the worst of RAM and storage, so
// the copy and the thresholds stay in sync across the two surfaces.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];

/** Runs noteGuard in a VM with stubs and returns the rendered banner markup (null when hidden). */
function render(ramFree, ramTotal, storageFree, storageTotal) {
  const start = script.indexOf('const GUARD_WARN_PCT');
  const end = script.indexOf('let guardTimer = null', start);
  assert.ok(start > 0 && end > start, 'resource guard banner section found in dashboard.html');
  const section = script.slice(start, end);
  const box = {classes: new Set(['notice', 'wrap', 'hidden']), html: null};
  box.classList = {
    add: c => box.classes.add(c),
    remove: c => box.classes.delete(c),
    toggle: (c, on) => on ? box.classes.add(c) : box.classes.delete(c),
    contains: c => box.classes.has(c),
  };
  const context = vm.createContext({
    $: sel => sel === '#guardBanner' ? box : null,
    setHTML: (el, markup) => { el.html = markup; },
    icon: () => '<svg></svg>',
    gb: mb => (mb / 1024).toFixed(1),
    t: (english, ...args) => english.replace(/%(\d)/g, (m, i) => args[i - 1] ?? m),
  });
  vm.runInContext(section, context);
  // Passed through context, not JSON: NaN and '' would otherwise arrive as null and hide the type bug.
  context.status = {ramFreeMb: ramFree, ramTotalMb: ramTotal, storageFreeMb: storageFree, storageTotalMb: storageTotal};
  vm.runInContext('noteGuard(status)', context);
  return box.classes.has('hidden') ? null : {html: box.html, bad: box.classes.has('bad')};
}

test('the banner stays hidden below 90% used on both resources and on unreadable readings', () => {
  assert.equal(render(93_760, 228_000, 93_760, 228_000), null); // 59% used on both, the mock phone
  assert.equal(render(null, null, null, null), null); // no status yet
  assert.equal(render(0, 0, 0, 0), null); // unreadable totals
  assert.equal(render(-1, 1000, -1, 1000), null); // negative free readings
  assert.equal(render(900, 1000, 950, 1000), null); // 10% and 5% used, both fine
});

test('an unusable reading is never treated as 0 MB free', () => {
  // `null >= 0` is true in JS, so a null free reading used to read as 100% full: the phone must never
  // be shown as critical because a field was missing, empty or not a number.
  assert.equal(render(null, 1000, 500, 1000), null); // null free RAM is not 100% used
  assert.equal(render(500, 1000, null, 1000), null); // null free storage is not 100% used
  assert.equal(render('', 1000, 500, 1000), null); // an empty string is not a number
  assert.equal(render(NaN, 1000, 500, 1000), null); // NaN is not a reading
  assert.equal(render(1200, 1000, 500, 1000), null); // more free than total clamps to 0% used, not -20%
});

test('the banner warns from 90% used and turns bad at 95% on the worst resource', () => {
  const warn = render(100, 1000, 500, 1000); // RAM 90% used is the worst; storage 50% is fine
  assert.ok(warn, 'warns at exactly 90%');
  assert.equal(warn.bad, false);
  assert.match(warn.html, /Memory is 90% full/);
  assert.match(warn.html, /Free up memory before the phone slows down or restarts/);

  const critical = render(50, 1000, 500, 1000); // RAM exactly 95% used, the worst
  assert.ok(critical, 'warns at exactly 95%');
  assert.equal(critical.bad, true);
  assert.match(critical.html, /The phone may restart/);
  assert.match(critical.html, /New installs and updates are paused until you free up memory/);

  const full = render(0, 1000, 500, 1000);
  assert.equal(full.bad, true);
  assert.match(full.html, /Memory is 100% full/);
});

test('the banner shows storage when storage is the worst resource', () => {
  const warn = render(500, 1000, 100, 1000); // RAM 50% used, storage 90% used is the worst
  assert.ok(warn);
  assert.equal(warn.bad, false);
  assert.match(warn.html, /Storage is 90% full/);
  assert.match(warn.html, /Free up space before the phone fills up/);

  const critical = render(500, 1000, 50, 1000); // storage exactly 95%, RAM fine
  assert.equal(critical.bad, true);
  assert.match(critical.html, /Storage is 95% full/);
  assert.match(critical.html, /New installs and updates are paused until you free up space/);
  assert.doesNotMatch(critical.html, /Memory/); // the memory copy must not leak into the storage banner
});

test('the banner picks the worse of RAM and storage when both warn', () => {
  // RAM 96% used beats storage 92%: the memory critical copy wins.
  const pick = render(40, 1000, 80, 1000);
  assert.equal(pick.bad, true);
  assert.match(pick.html, /Memory is 96% full/);
  // Storage 93% beats RAM 91%: the storage warn copy wins, and it is not bad.
  const pickStorage = render(90, 1000, 70, 1000);
  assert.equal(pickStorage.bad, false);
  assert.match(pickStorage.html, /Storage is 93% full/);
});

test('an unreadable resource never wins over a usable one', () => {
  // RAM unreadable, storage 92% used: the storage banner shows.
  const only = render(null, null, 80, 1000);
  assert.ok(only);
  assert.match(only.html, /Storage is 92% full/);
});
