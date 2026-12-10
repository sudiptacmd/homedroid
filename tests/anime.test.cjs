// Run with node --test tests/anime.test.cjs (Node built-ins only).
const { test } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const vm = require('node:vm')
const Core = require('../app/src/main/assets/anime/anime-core.js')

const animeDir = path.join(__dirname, '../app/src/main/assets/anime')
const appScript = fs.readFileSync(path.join(animeDir, 'anime.js'), 'utf8')
const page = fs.readFileSync(path.join(animeDir, 'index.html'), 'utf8')

test('AniList media maps poster, banner, synopsis, metadata, and related anime', () => {
  const mapped = Core.mapAniListMedia({
    id: 100,
    idMal: 200,
    title: { english: 'Example Show', romaji: 'Rei Show', native: '例' },
    description: 'A story<br>with &amp; details',
    format: 'TV',
    status: 'FINISHED',
    seasonYear: 2024,
    episodes: 12,
    duration: 24,
    averageScore: 87,
    genres: ['Action'],
    tags: [{ name: 'Adventure' }],
    studios: { nodes: [{ name: 'Studio Example' }] },
    coverImage: { extraLarge: 'https://img.example/cover.jpg' },
    bannerImage: 'https://img.example/banner.jpg',
    trailer: { site: 'youtube', id: 'abc123' },
    relations: { edges: [
      { relationType: 'SEQUEL', node: {
        id: 101, idMal: 201, type: 'ANIME', format: 'TV', episodes: 13,
        title: { english: 'Example Show 2' },
        coverImage: { large: 'https://img.example/next.jpg' },
      } },
      { relationType: 'ADAPTATION', node: {
        id: 102, type: 'MANGA', format: 'MANGA', title: { english: 'Manga version' },
      } },
      { relationType: 'PREQUEL', node: {
        id: 99, idMal: 199, type: 'ANIME', format: 'TV', episodes: 11,
        title: { english: 'Example Show 0' }, coverImage: { medium: 'https://img.example/previous.jpg' },
      } },
    ] },
    streamingEpisodes: [{ title: 'Episode 1', thumbnail: 'https://img.example/ep1.jpg' }],
  })

  assert.equal(mapped.title, 'Example Show')
  assert.equal(mapped.originalTitle, 'Rei Show')
  assert.equal(mapped.image, 'https://img.example/cover.jpg')
  assert.equal(mapped.banner, 'https://img.example/banner.jpg')
  assert.equal(mapped.synopsis, 'A story\nwith & details')
  assert.equal(mapped.score, 8.7)
  assert.deepEqual(mapped.genres, ['Action', 'Adventure'])
  assert.deepEqual(mapped.studios, ['Studio Example'])
  assert.equal(mapped.trailer, 'https://www.youtube.com/watch?v=abc123')
  assert.equal(mapped.related.length, 2, 'manga relations are not listed as anime entries')
  assert.equal(mapped.related[0].relation, 'PREQUEL', 'collection relations use Upanime ordering')
  assert.equal(mapped.related[1].relation, 'SEQUEL')
  assert.equal(mapped.related[1].title, 'Example Show 2')
  assert.equal(mapped.streamingEpisodes[0].thumbnail, 'https://img.example/ep1.jpg')
})

test('Shinokai records normalize into a stable provider shape', () => {
  const provider = Core.normalizeProviderAnime({
    _id: 'shinokai-1', title: 'Example Show', title_english: 'Example Show',
    poster: 'https://img.example/poster.jpg',
  })
  assert.equal(provider.id, 'shinokai-1')
  assert.equal(provider.title, 'Example Show')
  assert.deepEqual(provider.titles, ['Example Show'])
  assert.equal(provider.image, 'https://img.example/poster.jpg')
  assert.deepEqual(Core.extractList({ data: [{ id: 1 }] }), [{ id: 1 }])
  assert.equal(Core.normalizeTitle('Kōfuku no Kagaku'), 'kofuku no kagaku')
  assert.equal(Core.normalizeTitle('鋼の錬金術師'), '鋼の錬金術師')
})

test('episode and video helpers recognize HLS streams and common API shapes', () => {
  assert.equal(Core.episodeNumber({ title: 'Episode 007 — The Start' }), '7')
  assert.equal(Core.episodeNumber({ number: 12 }, 0), '12')
  assert.equal(Core.episodeTitle({ title: 'Episode 1' }), 'Episode 1')
  assert.equal(Core.videoUrl({ data: { url: 'https://cdn.example/playlist.m3u8' } }), 'https://cdn.example/playlist.m3u8')
  assert.equal(Core.isHlsUrl('https://cdn.example/playlist.m3u8?token=x'), true)
  assert.equal(Core.isHlsUrl('https://cdn.example/watch.m3u8#t=2'), true)
  assert.equal(Core.isHlsUrl('https://cdn.example/video.mp4'), false)
})

test('proxy URL encodes the upstream HLS URL without a device key', () => {
  const source = 'https://cdn.example/hls/playlist.m3u8?token=abc%2F123'
  const result = new URL(Core.buildProxyUrl(source))
  assert.equal(result.origin, Core.PROXY_BASE)
  assert.equal(result.pathname, '/proxy/playlist.m3u8')
  assert.equal(result.searchParams.has('key'), false)
  assert.equal(result.searchParams.get('url'), source)
})

test('proxy rejects non-HTTP streams, credentials, and private hosts', () => {
  assert.throws(() => Core.buildProxyUrl('file:///etc/passwd'), /public HTTP\(S\)/)
  assert.throws(() => Core.buildProxyUrl('https://user:pass@cdn.example/video.m3u8'), /public HTTP\(S\)/)
  assert.throws(() => Core.buildProxyUrl('https://localhost/video.m3u8'), /public HTTP\(S\)/)
  assert.throws(() => Core.buildProxyUrl('https://127.0.0.1/video.m3u8'), /public HTTP\(S\)/)
  assert.throws(() => Core.buildProxyUrl('https://192.168.1.2/video.m3u8'), /public HTTP\(S\)/)
  assert.equal(Core.buildProxyUrl('http://cdn.example/video.m3u8').startsWith('https://stream-cdn.masterotaku487.workers.dev/'), true)
})

test('Web Video Caster URLs keep the proxied stream and pass title/poster metadata', () => {
  const proxied = 'https://stream-cdn.masterotaku487.workers.dev/proxy/list.m3u8?url=https%3A%2F%2Fcdn.example%2Fa.m3u8'
  const callback = new URL(Core.buildWvcUrl(proxied, 'Example · Ep. 1', 'https://img.example/poster.jpg'))
  assert.equal(callback.protocol, 'wvc-x-callback:')
  assert.equal(callback.searchParams.get('url'), proxied)
  assert.equal(callback.searchParams.get('title'), 'Example · Ep. 1')
  assert.equal(callback.searchParams.get('poster'), 'https://img.example/poster.jpg')

  const intent = Core.buildAndroidIntent(proxied, 'Example · Ep. 1', 'https://img.example/poster.jpg')
  assert.ok(intent.startsWith('intent://stream-cdn.masterotaku487.workers.dev/'))
  assert.match(intent, /scheme=https;package=com\.instantbits\.cast\.webvideo;/)
  assert.match(intent, /S\.title=Example%20%C2%B7%20Ep\.%201/)
  assert.match(intent, /S\.poster=https%3A%2F%2Fimg\.example%2Fposter\.jpg/)
  assert.match(intent, /S\.browser_fallback_url=/)
})

test('Anime bundle loads local HLS.js and uses the unauthenticated Worker contract', () => {
  assert.match(page, /vendor\/hls\.min\.js/)
  assert.ok(fs.existsSync(path.join(animeDir, 'vendor/HLSJS-LICENSE.txt')))
  assert.doesNotMatch(page, /proxyKey|type="password"/)
  assert.doesNotMatch(appScript, /PROXY_KEY_STORAGE|localStorage\.setItem\([^)]*key/i)
  assert.match(appScript, /Core\.buildProxyUrl\(directUrl\)/)
  assert.match(appScript, /Core\.buildAndroidIntent\(currentProxiedUrl/)
  assert.doesNotMatch(appScript, /(?:const|let)\s+(?:WORKER|PROXY)_(?:SECRET|KEY)\s*=\s*['"][^'"]+['"]/)
})

test('Anime PT-BR and English interface catalogs have matching keys and placeholders', () => {
  const start = appScript.indexOf('const TEXT = ') + 'const TEXT = '.length
  const marker = appScript.indexOf('\n}\n\nconst language', start)
  assert.ok(start >= 'const TEXT = '.length && marker > start, 'translation catalog must exist')
  const catalogs = vm.runInNewContext(`(${appScript.slice(start, marker + 2)})`)
  assert.deepEqual(Object.keys(catalogs.pt).sort(), Object.keys(catalogs.en).sort())
  for (const key of Object.keys(catalogs.en)) {
    const placeholders = value => [...value.matchAll(/%\d+/g)].map(match => match[0]).sort()
    assert.deepEqual(placeholders(catalogs.pt[key]), placeholders(catalogs.en[key]), `${key} placeholders differ by locale`)
  }
})

test('chunkText splits long synopses on sentence boundaries and preserves paragraph breaks', () => {
  assert.deepEqual(Core.chunkText(''), [])
  assert.deepEqual(Core.chunkText('Hello world.'), ['Hello world.'])
  const long = Array.from({ length: 30 }, (_, i) => `Sentence number ${i} is here.`).join(' ')
  const chunks = Core.chunkText(long, 100)
  assert.ok(chunks.length > 1)
  assert.ok(chunks.every(chunk => chunk.trim().length <= 100))
  assert.equal(chunks.join('').replace(/\s+/g, ' ').trim(), long)
  const paragraphs = Core.chunkText('First one.\n\nSecond one.', 100)
  assert.equal(paragraphs.join(''), 'First one.\nSecond one.')
  const word = 'x'.repeat(250)
  assert.ok(Core.chunkText(word, 100).every(chunk => chunk.trim().length <= 100))
})

test('Anime page translates synopses to Portuguese with a show-original toggle', () => {
  assert.match(appScript, /translateText\(original, 'pt'\)/)
  assert.match(page, /id="translateToggle"/)
})
