const test = require('node:test')
const assert = require('node:assert/strict')
const Core = require('../app/src/main/assets/filmes/movie-core.js')
const fs = require('node:fs')
const path = require('node:path')
const dir = path.join(__dirname, '../app/src/main/assets/filmes')

test('normaliza resultados de filmes e preserva poster, título e id', () => {
  const movie = Core.normalize({ mediaId: 'm1', name: 'Filme autorizado', posterUrl: 'https://img.example/poster.jpg', rating: 8.4 })
  assert.deepEqual(movie, { mediaId: 'm1', name: 'Filme autorizado', posterUrl: 'https://img.example/poster.jpg', rating: 8.4, id: 'm1', title: 'Filme autorizado', image: 'https://img.example/poster.jpg', score: 8.4 })
})

test('extrai listas de respostas comuns do bridge', () => {
  assert.equal(Core.list({ data: { items: [{ id: '1' }] } })[0].id, '1')
  assert.equal(Core.list([{ id: '2' }])[0].id, '2')
})

test('extrai episódios e recursos de metadados', () => {
  const resources = Core.resources({ seasons: [{ episodes: [{ title: 'Filme', resource: [{ id: 'r1' }] }] }] })
  assert.equal(resources.length, 1)
  assert.equal(resources[0].resource[0].id, 'r1')
})

test('extrai fonte HLS ou MP4 do bridge', () => {
  assert.equal(Core.stream({ source: 'http://127.0.0.1:8787/play/a/index.m3u8' }), 'http://127.0.0.1:8787/play/a/index.m3u8')
  assert.equal(Core.stream({ data: { sourceMp4: 'https://cdn.example/movie.mp4' } }), 'https://cdn.example/movie.mp4')
})

test('bundle de filmes possui login persistente, home, player e retorno por histórico', () => {
  const html = fs.readFileSync(path.join(dir, 'index.html'), 'utf8')
  const js = fs.readFileSync(path.join(dir, 'movie.js'), 'utf8')
  assert.match(html, /Homedroid Filmes/)
  assert.match(html, /Em alta/)
  assert.match(html, /Lançamentos/)
  assert.match(js, /localStorage\.setItem\(STORE\.email/)
  assert.match(js, /history\.pushState\(\{ page:\s*'player'\s*\}/)
  assert.match(js, /history\.back\(\)/)
})
