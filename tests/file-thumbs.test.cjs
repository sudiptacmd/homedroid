'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

const html = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];

function makeClassList(initial = []) {
  const set = new Set(initial);
  return {
    add: (...c) => c.forEach(x => set.add(x)),
    remove: (...c) => c.forEach(x => set.delete(x)),
    contains: c => set.has(c),
    toggle(c, force) {
      const next = force === undefined ? !set.has(c) : Boolean(force);
      if (next) set.add(c); else set.delete(c);
      return next;
    },
  };
}

function makeFilesHarness(initialStored = {}, apiImpl = async () => ({})) {
  const storeMap = new Map(Object.entries(initialStored));
  const listeners = new Map();
  const makeEl = () => ({
    innerHTML: '',
    textContent: '',
    dataset: {},
    attrs: {},
    classList: makeClassList(),
    setAttribute(k, v) { this.attrs[k] = String(v); },
    getAttribute(k) { return this.attrs[k] ?? null; },
    addEventListener(type, fn, capture) {
      listeners.set(`${type}:${Boolean(capture)}`, fn);
    },
  });
  const elements = new Map();
  const el = sel => {
    if (!elements.has(sel)) elements.set(sel, makeEl());
    return elements.get(sel);
  };
  const toggleBtns = [
    Object.assign(makeEl(), {dataset: {filesView: 'list'}}),
    Object.assign(makeEl(), {dataset: {filesView: 'grid'}}),
  ];
  const sortHeaders = ['name', 'size', 'modified'].map(sort => Object.assign(makeEl(), {dataset: {sort}, textContent: sort}));
  const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c]));

  const filesSection = script.slice(script.indexOf('// ---- Files'), script.indexOf('// ---- Terminal & SSH'));
  const filesViewStart = script.indexOf('  filesView(b)');
  const filesViewLine = script.slice(filesViewStart, script.indexOf('\n', filesViewStart));

  const ctx = vm.createContext({
    stored: k => storeMap.get(k) || '',
    store: (k, v) => storeMap.set(k, v),
    apiBase: () => '/api/',
    api: apiImpl,
    toast: () => {},
    esc,
    icon: name => `<svg data-icon="${name}"></svg>`,
    bytes: n => `${n} B`,
    join: (a, b) => [a, b].filter(Boolean).join('/'),
    setHTML: (target, markup) => { target.innerHTML = markup; },
    $: el,
    $$: sel => sel === '[data-act="filesView"]' ? toggleBtns : sel === '.ftable th[data-sort]' ? sortHeaders : [],
    addEventListener: () => {},
    location: {hash: '#files'},
    cluster: null,
    node: null,
    tab: 'files',
    Intl,
    Math,
    Date,
    encodeURIComponent,
    setTimeout,
    clearTimeout,
  });
  vm.runInContext(`${filesSection}\nconst ACT_FILES = {${filesViewLine}};\nthis.exports = {files, canThumb, fThumbUrl, renderFiles, drawFiles, ACT_FILES};`, ctx);
  return {...ctx.exports, el, toggleBtns, listeners, storeMap};
}

test('Files view renders lazy thumbnails for allowlisted raster/video only and excludes SVG/unknown/XSS', () => {
  const h = makeFilesHarness();
  assert.equal(h.canThumb('photo.JPG'), true);
  assert.equal(h.canThumb('clip.mp4'), true);
  assert.equal(h.canThumb('frame.avif'), true);
  assert.equal(h.canThumb('logo.svg'), false);
  assert.equal(h.canThumb('logo.SVGZ'), false);
  assert.equal(h.canThumb('script.ts'), false);
  assert.equal(h.canThumb('.jpg'), false);
  assert.equal(h.canThumb('evil.jpg.html'), false);
  assert.equal(h.canThumb('notes.txt'), false);

  h.files.root = 'media';
  h.files.path = 'Sub';
  h.files.entries = [
    {name: 'Photos', dir: true, size: 0, modified: 100},
    {name: 'pic"><img src=x onerror=alert(1)>.jpg', dir: false, size: 42, modified: 200},
    {name: 'logo.svg', dir: false, size: 12, modified: 201},
    {name: 'clip.webm', dir: false, size: 99, modified: 202},
    {name: 'notes.txt', dir: false, size: 5, modified: 203},
  ];

  // Default is list view.
  h.drawFiles();
  assert.equal(h.el('#fBox .ftable').classList.contains('hidden'), false);
  assert.equal(h.el('#fGrid').classList.contains('hidden'), true);
  assert.equal(h.toggleBtns[0].getAttribute('aria-pressed'), 'true');
  assert.equal(h.toggleBtns[1].getAttribute('aria-pressed'), 'false');

  const rowsHtml = h.el('#fRows').innerHTML;
  assert.equal((rowsHtml.match(/class="fthumb"/g) || []).length, 2, 'only raster image and video get thumbnails');
  assert.match(rowsHtml, /loading="lazy"/);
  assert.match(rowsHtml, /\/api\/files\/media\/thumb\?path=/);
  assert.doesNotMatch(rowsHtml, /thumb\?path=[^"]*logo\.svg/);
  assert.doesNotMatch(rowsHtml, /thumb\?path=[^"]*notes\.txt/);
  assert.doesNotMatch(rowsHtml, /<img src=x onerror=/, 'filename must be HTML-escaped');
  assert.match(rowsHtml, /pic&quot;&gt;&lt;img src=x onerror=alert\(1\)&gt;\.jpg/);
  assert.match(rowsHtml, /translate="no"/);
  assert.equal(h.el('#fGrid').innerHTML, '');

  // Switch to grid view and confirm preference persists.
  h.ACT_FILES.filesView({dataset: {filesView: 'grid'}});
  assert.equal(h.storeMap.get('filesView'), 'grid');
  assert.equal(h.el('#fBox .ftable').classList.contains('hidden'), true);
  assert.equal(h.el('#fGrid').classList.contains('hidden'), false);
  assert.equal(h.toggleBtns[0].getAttribute('aria-pressed'), 'false');
  assert.equal(h.toggleBtns[1].getAttribute('aria-pressed'), 'true');
  assert.equal(h.el('#fRows').innerHTML, '');

  const gridHtml = h.el('#fGrid').innerHTML;
  assert.equal((gridHtml.match(/class="fthumb"/g) || []).length, 2);
  assert.match(gridHtml, /Up one folder/);
  assert.match(gridHtml, /class="fcard-media image"/);
  assert.match(gridHtml, /class="fcard-media video"/);
  assert.doesNotMatch(gridHtml, /<img src=x onerror=/, 'grid filename must be HTML-escaped');
  assert.match(gridHtml, /pic&quot;&gt;&lt;img src=x onerror=alert\(1\)&gt;\.jpg/);
  const stripped = gridHtml.replaceAll('pic&quot;&gt;&lt;img src=x onerror=alert(1)&gt;.jpg', 'safe.jpg');
  assert.doesNotMatch(stripped, /\bonerror\s*=/i, 'no inline error handler attribute should be rendered');
});

test('Files thumbnail error listener removes broken img elements without inline handlers', () => {
  const h = makeFilesHarness();
  const onError = h.listeners.get('error:true');
  assert.equal(typeof onError, 'function', 'capture-phase error listener must be registered on #fBox');

  let removed = false;
  onError({target: {tagName: 'IMG', classList: makeClassList(['fthumb']), remove() { removed = true; }}});
  assert.equal(removed, true);

  let otherRemoved = false;
  onError({target: {tagName: 'IMG', classList: makeClassList(['other']), remove() { otherRemoved = true; }}});
  assert.equal(otherRemoved, false);
});

test('Files view preserves saved grid preference on load and translates toggle labels in all 5 locales', () => {
  const h = makeFilesHarness({filesView: 'grid'});
  assert.equal(h.files.view, 'grid');
  assert.match(html, /data-act="filesView" data-files-view="list"/);
  assert.match(html, /data-act="filesView" data-files-view="grid"/);
  assert.doesNotMatch(html, /data-act="filesView"[^>]*\bdata-view=/, 'must not collide with page router [data-view]');
  assert.match(html, /class="file-grid hidden" id="fGrid"/, 'must not collide with form-grid .fgrid');
  assert.match(html, /\['View', 'Visualização', 'العرض', 'Вид', 'Ansicht'\]/);
  assert.match(html, /\['List view', 'Visualização em lista', 'عرض القائمة', 'Вид списком', 'Listenansicht'\]/);
  assert.match(html, /\['Grid view', 'Visualização em grade', 'عرض الشبكة', 'Вид сеткой', 'Rasteransicht'\]/);
});

test('Files thumbnail URLs change when volume1 switches backing roots with identical file metadata', async () => {
  const sameEntry = {name: 'photo.jpg', dir: false, size: 1024, modified: 1700000000000};
  const extractThumbSrc = markup => {
    const m = /<img class="fthumb"[^>]*\ssrc="([^"]+)"/.exec(markup);
    assert.ok(m, `expected thumbnail img in: ${markup}`);
    return m[1];
  };

  let state = {
    roots: [{id: 'volume1', label: 'SD card', rootToken: '0123456789abcdef', free: 1000, total: 2000}],
    listing: {root: 'volume1', label: 'SD card', rootToken: '0123456789abcdef', free: 1000, entries: [sameEntry]},
  };
  const h = makeFilesHarness({filesRoot: 'volume1'}, async path => path === 'files' ? state.roots : state.listing);

  // Backing root A in list and grid views.
  await h.renderFiles();
  assert.equal(h.files.rootToken, '0123456789abcdef');
  const urlA = h.fThumbUrl('photo.jpg', sameEntry);
  assert.equal(urlA, '/api/files/volume1/thumb?path=photo.jpg&v=0123456789abcdef-1024-1700000000000');
  const listSrcA = extractThumbSrc(h.el('#fRows').innerHTML);
  h.ACT_FILES.filesView({dataset: {filesView: 'grid'}});
  const gridSrcA = extractThumbSrc(h.el('#fGrid').innerHTML);

  // Switch volume1 to backing root B with identical filename, size, and modified time.
  state = {
    roots: [{id: 'volume1', label: 'SD card', rootToken: 'fedcba9876543210', free: 1000, total: 2000}],
    listing: {root: 'volume1', label: 'SD card', rootToken: 'fedcba9876543210', free: 1000, entries: [sameEntry]},
  };
  h.ACT_FILES.filesView({dataset: {filesView: 'list'}});
  await h.renderFiles();
  assert.equal(h.files.rootToken, 'fedcba9876543210');
  const urlB = h.fThumbUrl('photo.jpg', sameEntry);
  assert.equal(urlB, '/api/files/volume1/thumb?path=photo.jpg&v=fedcba9876543210-1024-1700000000000');
  const listSrcB = extractThumbSrc(h.el('#fRows').innerHTML);
  h.ACT_FILES.filesView({dataset: {filesView: 'grid'}});
  const gridSrcB = extractThumbSrc(h.el('#fGrid').innerHTML);

  assert.notEqual(urlA, urlB);
  assert.notEqual(listSrcA, listSrcB);
  assert.notEqual(gridSrcA, gridSrcB);

  // Fallback to root list token when listing omits rootToken.
  state = {
    roots: [{id: 'volume1', label: 'SD card', rootToken: 'aaaaaaaaaaaaaaaa', free: 1000, total: 2000}],
    listing: {root: 'volume1', label: 'SD card', free: 1000, entries: [sameEntry]},
  };
  await h.renderFiles();
  assert.equal(h.files.rootToken, 'aaaaaaaaaaaaaaaa');
  assert.equal(h.fThumbUrl('photo.jpg', sameEntry), '/api/files/volume1/thumb?path=photo.jpg&v=aaaaaaaaaaaaaaaa-1024-1700000000000');

  // Graceful degradation when talking to an older peer without rootToken (no stale token retained).
  state = {
    roots: [{id: 'volume1', label: 'SD card', free: 1000, total: 2000}],
    listing: {root: 'volume1', label: 'SD card', free: 1000, entries: [sameEntry]},
  };
  await h.renderFiles();
  assert.equal(h.files.rootToken, '');
  assert.equal(h.fThumbUrl('photo.jpg', sameEntry), '/api/files/volume1/thumb?path=photo.jpg&v=1024-1700000000000');

  // Clearing to no roots resets rootToken.
  h.files.rootToken = 'bbbbbbbbbbbbbbbb';
  state = {roots: [], listing: null};
  await h.renderFiles();
  assert.equal(h.files.rootToken, '');
});
