const Core = window.AnimeCore
const BASE_URL = 'https://api-prod.shinokai.online'
const ANILIST_URL = 'https://graphql.anilist.co'
const WVC_STORE = 'https://play.google.com/store/apps/details?id=com.instantbits.cast.webvideo'
const TOKEN_KEY = 'shinokai_access_token'

const TEXT = {
  pt: {
    tagline: 'Catálogo de anime · assista no celular, TV ou navegador', searchLabel: 'Buscar anime',
    searchPlaceholder: 'Digite o nome do anime', searchButton: 'Buscar', resultsHeading: 'Resultados',
    emptySearch: 'Faça uma busca para começar.', emptyEpisodes: 'Escolha um anime para carregar os episódios.',
    searching: 'Buscando catálogo…', searchFailed: 'Não foi possível buscar o catálogo.', noResults: 'Nenhum anime encontrado.',
    oneResult: '%1 resultado encontrado', manyResults: '%1 resultados encontrados',
    oneEpisode: '%1 episódio carregado', manyEpisodes: '%1 episódios carregados',
    episodeShort: 'Ep.', animeFallback: 'ANIME', episodesHeading: 'Episódios', loadingEpisodes: 'Localizando anime no Shinokai…',
    loadingEpisodeList: 'Carregando episódios…', noEpisodes: 'Não encontrei episódios desse anime no Shinokai.',
    providerFailed: 'Não foi possível consultar o catálogo de vídeo Shinokai.', selectAnime: 'Selecione um anime para ver os detalhes.',
    animeType: 'Tipo', airing: 'Em exibição', finished: 'Finalizado', upcoming: 'Em breve', cancelled: 'Cancelado', hiatus: 'Em hiato', score: 'Nota',
    formatTV: 'Série de TV', formatMovie: 'Filme', formatOVA: 'OVA', formatONA: 'ONA', formatSpecial: 'Especial', formatMusic: 'Música',
    seasonWinter: 'Inverno', seasonSpring: 'Primavera', seasonSummer: 'Verão', seasonFall: 'Outono',
    relationPrequel: 'Temporada anterior', relationParent: 'História principal', relationSequel: 'Próxima temporada',
    relationSideStory: 'História paralela', relationSpinOff: 'Spin-off', relationAlternative: 'Versão alternativa',
    relationSummary: 'Recapitulação', relationAdaptation: 'Adaptação', relationCompilation: 'Compilação',
    relationContains: 'Contém', relationCharacter: 'Mesmo universo', relationSource: 'Obra original', relationOther: 'Relacionado',
    episodes: 'episódios', year: 'Ano', duration: 'min/ep', synopsisHeading: 'Sinopse', synopsisMissing: 'Sinopse não informada.',
    studios: 'Estúdio', relatedHeading: 'Relacionados e coleção', showEpisodes: 'Ver episódios', trailer: 'Assistir trailer',
    play: 'Assistir', castButton: 'Transmitir com Web Video Caster', playerLoading: 'Carregando stream pelo proxy…',
    playerReady: 'Reprodução pronta.', noHls: 'Este navegador não oferece suporte a HLS.',
    playerFailed: 'Não foi possível reproduzir este vídeo.', sourceFailed: 'Não consegui obter o link do episódio.',
    proxyPublicOnly: 'O Worker aceita somente streams públicos HTTP ou HTTPS.', playing: '%1 · episódio %2',
    hlsLibraryMissing: 'A biblioteca HLS local não carregou.', sourceSearch: 'Shinokai não encontrou este título; tente o título original.',
    playerStarting: 'Preparando reprodução…', catalogUnavailable: 'AniList indisponível; exibindo resultados Shinokai, se houver.',
    translating: 'Traduzindo sinopse…', showOriginal: 'Tradução automática · ver original', showTranslation: 'Ver tradução',
    homeFeatured: 'EM DESTAQUE', homeMoreInfo: 'Mais informações', homeTop10: 'Top 10 em alta', homeSeason: 'Em exibição nesta temporada',
    homePopular: 'Populares de todos os tempos', homeTopRated: 'Mais bem avaliados', homeMovies: 'Filmes imperdíveis',
    homeAction: 'Ação e aventura', homeRomance: 'Romance e drama', homeFailed: 'Não foi possível carregar a página inicial.',
    homeLoading: 'Carregando destaques…', homeRelevance: '%1% de relevância', homeSlide: 'Destaque %1', homePrev: 'Anterior', homeNext: 'Próximo', homeHome: 'Início',
  },
  en: {
    tagline: 'Anime catalog · watch on phone, TV, or browser', searchLabel: 'Search anime',
    searchPlaceholder: 'Enter an anime title', searchButton: 'Search', resultsHeading: 'Results',
    emptySearch: 'Search to get started.', emptyEpisodes: 'Choose an anime to load episodes.',
    searching: 'Searching catalog…', searchFailed: 'Could not search the catalog.', noResults: 'No anime found.',
    oneResult: '%1 result found', manyResults: '%1 results found',
    oneEpisode: '%1 episode loaded', manyEpisodes: '%1 episodes loaded',
    episodeShort: 'Ep.', animeFallback: 'ANIME', episodesHeading: 'Episodes', loadingEpisodes: 'Finding title in Shinokai…',
    loadingEpisodeList: 'Loading episodes…', noEpisodes: 'No episodes for this anime were found in Shinokai.',
    providerFailed: 'Could not query the Shinokai video catalog.', selectAnime: 'Choose an anime to see its details.',
    animeType: 'Type', airing: 'Airing', finished: 'Finished', upcoming: 'Upcoming', cancelled: 'Cancelled', hiatus: 'On hiatus', score: 'Score',
    formatTV: 'TV series', formatMovie: 'Movie', formatOVA: 'OVA', formatONA: 'ONA', formatSpecial: 'Special', formatMusic: 'Music',
    seasonWinter: 'Winter', seasonSpring: 'Spring', seasonSummer: 'Summer', seasonFall: 'Fall',
    relationPrequel: 'Previous season', relationParent: 'Main story', relationSequel: 'Next season',
    relationSideStory: 'Side story', relationSpinOff: 'Spin-off', relationAlternative: 'Alternative version',
    relationSummary: 'Recap', relationAdaptation: 'Adaptation', relationCompilation: 'Compilation',
    relationContains: 'Contains', relationCharacter: 'Same universe', relationSource: 'Source work', relationOther: 'Related',
    episodes: 'episodes', year: 'Year', duration: 'min/ep', synopsisHeading: 'Synopsis', synopsisMissing: 'No synopsis available.',
    studios: 'Studio', relatedHeading: 'Related and collection', showEpisodes: 'Show episodes', trailer: 'Watch trailer',
    play: 'Play', castButton: 'Cast with Web Video Caster', playerLoading: 'Loading stream through proxy…',
    playerReady: 'Playback ready.', noHls: 'This browser does not support HLS.',
    playerFailed: 'Could not play this video.', sourceFailed: 'Could not get the episode link.',
    proxyPublicOnly: 'The Worker accepts public HTTP or HTTPS streams only.', playing: '%1 · episode %2',
    hlsLibraryMissing: 'The local HLS library did not load.', sourceSearch: 'Shinokai did not find this title; try its original title.',
    playerStarting: 'Preparing playback…', catalogUnavailable: 'AniList is unavailable; showing Shinokai results, if any.',
    translating: 'Translating synopsis…', showOriginal: 'Auto-translated · show original', showTranslation: 'Show translation',
    homeFeatured: 'FEATURED', homeMoreInfo: 'More info', homeTop10: 'Top 10 trending', homeSeason: 'Airing this season',
    homePopular: 'All-time popular', homeTopRated: 'Top rated', homeMovies: 'Must-watch movies',
    homeAction: 'Action & adventure', homeRomance: 'Romance & drama', homeFailed: 'Could not load the home page.',
    homeLoading: 'Loading highlights…', homeRelevance: '%1% match', homeSlide: 'Featured %1', homePrev: 'Previous', homeNext: 'Next', homeHome: 'Home',
  },
}

const language = /^pt(?:-|$)/i.test(navigator.language || '') ? 'pt' : 'en'
const t = (key, ...args) => {
  let value = TEXT[language][key] || TEXT.en[key] || key
  args.forEach((arg, index) => { value = value.replace(`%${index + 1}`, String(arg)) })
  return value
}
const resultCount = count => t(count === 1 ? 'oneResult' : 'manyResults', count)
const episodeCount = count => t(count === 1 ? 'oneEpisode' : 'manyEpisodes', count)

document.documentElement.lang = language === 'pt' ? 'pt-BR' : 'en'
document.title = 'Homedroid Anime'
document.querySelectorAll('[data-i18n]').forEach(node => { node.textContent = t(node.dataset.i18n) })
document.querySelectorAll('[data-i18n-placeholder]').forEach(node => { node.placeholder = t(node.dataset.i18nPlaceholder) })

const $ = id => document.getElementById(id)
const status = value => { $('status').textContent = value || '' }
const emptyNode = message => {
  const node = document.createElement('div')
  node.className = 'empty'
  node.textContent = message
  return node
}

const MEDIA_FIELDS = `
  id idMal title { romaji english native }
  description(asHtml: false)
  format status season seasonYear episodes duration averageScore genres
  tags { name rank }
  studios(isMain: true) { nodes { name } }
  startDate { year }
  coverImage { extraLarge large medium }
  bannerImage
  trailer { id site }
  relations {
    edges {
      relationType(version: 2)
      node {
        id idMal type format status episodes
        title { romaji english native }
        coverImage { extraLarge large medium }
      }
    }
  }
`
const SEARCH_QUERY = `query ($search: String!) {
  Page(page: 1, perPage: 20) {
    media(type: ANIME, isAdult: false, search: $search, sort: SEARCH_MATCH) { ${MEDIA_FIELDS} }
  }
}`
const DETAIL_QUERY_MAL = `query ($idMal: Int!) {
  Media(idMal: $idMal, type: ANIME) { ${MEDIA_FIELDS} streamingEpisodes { title thumbnail url site } }
}`
const DETAIL_QUERY_ID = `query ($id: Int!) {
  Media(id: $id, type: ANIME) { ${MEDIA_FIELDS} streamingEpisodes { title thumbnail url site } }
}`

let accessToken = sessionStorage.getItem(TOKEN_KEY) || null
let selectedAnime = null
let providerAnime = null
let providerEpisodes = []
let activeHls = null
let currentProxiedUrl = ''
let selectionSequence = 0

async function decryptEnvelope(envelope) {
  if (!envelope?.iv || !envelope?.tag || !envelope?.payload) return envelope
  const key = await crypto.subtle.importKey('raw', Uint8Array.from(atob('LClZ5k9139ypHE4c863iIrMALnupsPH+4TUF6zhA6nk='), c => c.charCodeAt(0)), { name: 'AES-GCM' }, false, ['decrypt'])
  const payload = Uint8Array.from(atob(envelope.payload), c => c.charCodeAt(0))
  const tag = Uint8Array.from(atob(envelope.tag), c => c.charCodeAt(0))
  const combined = new Uint8Array(payload.length + tag.length)
  combined.set(payload); combined.set(tag, payload.length)
  const plain = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: Uint8Array.from(atob(envelope.iv), c => c.charCodeAt(0)) }, key, combined)
  return JSON.parse(new TextDecoder().decode(plain))
}

async function unwrap(value) {
  if (value?.iv && value?.tag && value?.payload) return decryptEnvelope(value)
  if (value?.data && typeof value.data === 'object' && !Array.isArray(value.data)) return value.data
  return value
}

async function login() {
  const response = await fetch(`${BASE_URL}/auth/anonymous`, {
    method: 'POST',
    headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
  })
  if (!response.ok) throw new Error(`Shinokai HTTP ${response.status}`)
  const data = await unwrap(await response.json())
  accessToken = data?.accessToken || data?.access_token || data?.token
  if (!accessToken) throw new Error('Shinokai did not return a session token')
  sessionStorage.setItem(TOKEN_KEY, accessToken)
}

async function shinokaiApi(path, retry = true) {
  if (!accessToken) await login()
  const response = await fetch(`${BASE_URL}${path}`, {
    headers: { Accept: 'application/json', 'Content-Type': 'application/json', Authorization: `Bearer ${accessToken}` },
  })
  if (response.status === 401 && retry) {
    accessToken = null
    sessionStorage.removeItem(TOKEN_KEY)
    return shinokaiApi(path, false)
  }
  if (!response.ok) throw new Error(`Shinokai HTTP ${response.status}`)
  return unwrap(await response.json())
}

async function aniList(query, variables) {
  const response = await fetch(ANILIST_URL, {
    method: 'POST',
    headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
    body: JSON.stringify({ query, variables }),
  })
  if (!response.ok) throw new Error(`AniList HTTP ${response.status}`)
  const result = await response.json()
  if (result.errors?.length) throw new Error(result.errors.map(error => error.message).join('; '))
  return result.data
}

async function searchAniList(query) {
  const data = await aniList(SEARCH_QUERY, { search: query })
  return (data?.Page?.media || []).map(Core.mapAniListMedia).filter(Boolean)
}

async function searchShinokai(query) {
  const value = await shinokaiApi(`/medias?q=${encodeURIComponent(query)}`)
  return Core.extractList(value).map(Core.normalizeProviderAnime).filter(item => item?.id)
}

function providerForMeta(meta, candidates) {
  const names = Core.titleTerms(meta, $('search').value).map(Core.normalizeTitle).filter(Boolean)
  let best = null
  let bestScore = 0
  for (const candidate of candidates) {
    for (const name of names) {
      for (const candidateName of candidate.titles.map(Core.normalizeTitle).filter(Boolean)) {
        let score = 0
        if (name === candidateName) score = 1000 + name.length
        else if (Math.min(name.length, candidateName.length) >= 4 && (name.includes(candidateName) || candidateName.includes(name))) {
          score = 100 + Math.min(name.length, candidateName.length) / Math.max(name.length, candidateName.length)
        }
        if (score > bestScore) { best = candidate; bestScore = score }
      }
    }
  }
  return best
}

function providerOnlyMeta(provider) {
  return {
    id: null, idMal: null, title: provider.title, originalTitle: '', nativeTitle: '',
    image: provider.image, banner: provider.image, synopsis: '', type: '', status: '',
    episodes: null, duration: null, score: null, year: null, season: '', genres: [], studios: [],
    trailer: '', related: [], streamingEpisodes: [], provider,
  }
}

function renderResults(items) {
  const root = $('results')
  root.replaceChildren()
  if (!items.length) { root.append(emptyNode(t('noResults'))); return }
  for (const anime of items) {
    const card = document.createElement('button')
    card.type = 'button'
    card.className = `anime-card${selectedAnime?.id === anime.id && selectedAnime?.title === anime.title ? ' selected' : ''}`
    card.setAttribute('aria-label', anime.title)
    const posterFrame = document.createElement('span')
    posterFrame.className = 'card-poster'
    const fallback = document.createElement('span')
    fallback.className = 'no-image'
    fallback.textContent = t('animeFallback')
    const image = document.createElement('img')
    image.alt = ''
    image.loading = 'lazy'
    applyImageFallback(image, [anime.image, anime.banner])
    image.addEventListener('error', () => { if (image.hidden) fallback.hidden = false })
    posterFrame.append(fallback, image)
    if (anime.image || anime.banner) fallback.hidden = true
    const copy = document.createElement('span')
    copy.className = 'card-copy'
    const name = document.createElement('span')
    name.className = 'card-title'
    name.textContent = anime.title
    const meta = document.createElement('span')
    meta.className = 'card-meta'
    meta.textContent = [formatLabel(anime.type), anime.year, anime.score != null ? `${anime.score.toFixed(1)} ★` : ''].filter(Boolean).join(' · ')
    copy.append(name, meta)
    card.append(posterFrame, copy)
    card.addEventListener('click', () => selectAnime(anime))
    root.append(card)
  }
}

function applyImageFallback(image, candidates) {
  const queue = [...new Set(candidates.map(Core.imageUrl).filter(Boolean))]
  image.hidden = queue.length === 0
  if (!queue.length) return
  image.onerror = () => {
    const next = queue.shift()
    if (next) image.src = next
    else { image.hidden = true; image.onerror = null }
  }
  image.src = queue.shift()
}

function statusLabel(value) {
  return ({
    RELEASING: t('airing'), FINISHED: t('finished'), NOT_YET_RELEASED: t('upcoming'),
    CANCELLED: t('cancelled'), HIATUS: t('hiatus'),
  })[value] || value || ''
}

function formatLabel(value) {
  const labels = {
    TV: 'formatTV', TV_SHORT: 'formatTV', MOVIE: 'formatMovie', OVA: 'formatOVA',
    ONA: 'formatONA', SPECIAL: 'formatSpecial', MUSIC: 'formatMusic',
  }
  return labels[value] ? t(labels[value]) : value || ''
}

function seasonLabel(value) {
  const labels = { WINTER: 'seasonWinter', SPRING: 'seasonSpring', SUMMER: 'seasonSummer', FALL: 'seasonFall' }
  return labels[value] ? t(labels[value]) : value || ''
}

function relationLabel(value) {
  const labels = {
    PREQUEL: 'relationPrequel', PARENT: 'relationParent', SEQUEL: 'relationSequel', RELATED: 'relationOther',
    SIDE_STORY: 'relationSideStory', SPIN_OFF: 'relationSpinOff', ALTERNATIVE: 'relationAlternative',
    SUMMARY: 'relationSummary', ADAPTATION: 'relationAdaptation', COMPILATION: 'relationCompilation',
    CONTAINS: 'relationContains', CHARACTER: 'relationCharacter', SOURCE: 'relationSource', OTHER: 'relationOther',
  }
  return labels[value] ? t(labels[value]) : value || ''
}

// ---- Tradução automática das sinopses (PT-BR) ----
const translationCache = new Map()
let synopsisToken = 0
let synopsisView = null

async function translateChunk(text, target) {
  try {
    const response = await fetch(`https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=${target}&dt=t&q=${encodeURIComponent(text)}`)
    if (response.ok) {
      const data = await response.json()
      const out = (data?.[0] || []).map(part => part?.[0] || '').join('')
      if (out) return out
    }
  } catch { /* usa o provedor de reserva */ }
  const response = await fetch(`https://api.mymemory.translated.net/get?q=${encodeURIComponent(text)}&langpair=en|${target}`)
  if (!response.ok) throw new Error(`Translate HTTP ${response.status}`)
  const data = await response.json()
  const out = data?.responseData?.translatedText
  if (!out || data.responseStatus !== 200) throw new Error('Translate failed')
  return out
}

async function translateText(text, target = 'pt') {
  const key = `${target}:${text}`
  if (translationCache.has(key)) return translationCache.get(key)
  const task = (async () => {
    let result = ''
    for (const chunk of Core.chunkText(text)) {
      const trailing = chunk.match(/\s*$/)[0]
      result += (await translateChunk(chunk.trim(), target)).trim() + trailing
    }
    return result.trim()
  })()
  translationCache.set(key, task)
  task.catch(() => translationCache.delete(key))
  return task
}

function setSynopsis(anime) {
  const original = anime.synopsis || ''
  const token = ++synopsisToken
  const node = $('synopsis')
  const button = $('translateToggle')
  node.textContent = original || t('synopsisMissing')
  button.hidden = true
  synopsisView = null
  if (!original || language !== 'pt') return
  button.hidden = false
  button.disabled = true
  button.textContent = t('translating')
  translateText(original, 'pt').then(translated => {
    if (token !== synopsisToken) return
    synopsisView = { original, translated, showing: 'translated' }
    node.textContent = translated
    button.disabled = false
    button.textContent = t('showOriginal')
  }).catch(error => {
    console.error('[Anime] translation failed:', error)
    if (token === synopsisToken) button.hidden = true
  })
}

$('translateToggle').addEventListener('click', () => {
  if (!synopsisView) return
  const showOriginal = synopsisView.showing === 'translated'
  synopsisView.showing = showOriginal ? 'original' : 'translated'
  $('synopsis').textContent = showOriginal ? synopsisView.original : synopsisView.translated
  $('translateToggle').textContent = t(showOriginal ? 'showTranslation' : 'showOriginal')
})

function renderAnimeDetails(anime) {
  $('detail').hidden = false
  $('detailTitle').textContent = anime.title || t('animeFallback')
  $('altTitle').textContent = anime.originalTitle && anime.originalTitle !== anime.title ? anime.originalTitle : ''
  $('hero').style.backgroundImage = anime.banner ? `url(${JSON.stringify(anime.banner)})` : ''
  const poster = $('poster')
  poster.alt = anime.title || ''
  poster.hidden = !(anime.image || anime.banner)
  applyImageFallback(poster, [anime.image, anime.banner])

  const badges = $('badges')
  badges.replaceChildren()
  for (const label of [formatLabel(anime.type), statusLabel(anime.status)]) {
    if (!label) continue
    const badge = document.createElement('span')
    badge.className = 'badge'
    badge.textContent = label
    badges.append(badge)
  }
  if (anime.score != null) {
    const score = document.createElement('span')
    score.className = 'badge score'
    score.textContent = `★ ${anime.score.toFixed(1)}/10`
    badges.append(score)
  }

  const stats = $('stats')
  stats.replaceChildren()
  const statValues = [
    [anime.episodes, t('episodes')],
    [anime.year, anime.season ? `${seasonLabel(anime.season)} · ${t('year')}` : t('year')],
    [anime.duration, t('duration')],
  ]
  for (const [value, label] of statValues) {
    if (!value) continue
    const item = document.createElement('span')
    item.className = 'stat'
    const strong = document.createElement('strong')
    strong.textContent = String(value)
    const small = document.createElement('small')
    small.textContent = label
    item.append(strong, small)
    stats.append(item)
  }
  const genres = $('genres')
  genres.replaceChildren()
  for (const value of [...(anime.genres || []), ...(anime.studios || []).map(name => `${t('studios')}: ${name}`)]) {
    const chip = document.createElement('span')
    chip.className = 'genre'
    chip.textContent = value
    genres.append(chip)
  }
  setSynopsis(anime)
  renderRelated(anime.related || [])
  const actions = $('detailActions')
  const episodeButton = $('showEpisodes')
  actions.replaceChildren(episodeButton)
  if (anime.trailer) {
    const trailer = document.createElement('a')
    trailer.className = 'trailer-link'
    trailer.href = anime.trailer
    trailer.target = '_blank'
    trailer.rel = 'noopener noreferrer'
    trailer.textContent = t('trailer')
    actions.append(trailer)
  }
}

function renderRelated(related) {
  const panel = $('relatedPanel')
  const root = $('related')
  root.replaceChildren()
  if (!related.length) { panel.hidden = true; return }
  panel.hidden = false
  related.slice(0, 12).forEach(item => {
    const card = document.createElement('button')
    card.type = 'button'
    card.className = 'related-card'
    const image = document.createElement('img')
    image.alt = ''
    image.loading = 'lazy'
    applyImageFallback(image, [item.image])
    const copy = document.createElement('span')
    const name = document.createElement('span')
    name.className = 'related-title'
    name.textContent = item.title
    const meta = document.createElement('span')
    meta.className = 'related-meta'
    meta.textContent = [relationLabel(item.relation), formatLabel(item.type), item.episodes ? `${item.episodes} ${t('episodes')}` : ''].filter(Boolean).join(' · ')
    copy.append(name, meta)
    card.append(image, copy)
    card.addEventListener('click', () => selectAnime({
      id: item.id, idMal: item.idMal, title: item.title, originalTitle: item.originalTitle,
      image: item.image, banner: item.image, synopsis: '', type: item.type, status: '',
      episodes: item.episodes, duration: null, score: null, year: null, season: '',
      genres: [], studios: [], trailer: '', related: [], streamingEpisodes: [],
    }))
    root.append(card)
  })
}

async function findProviderAnime(anime) {
  const terms = Core.titleTerms(anime, $('search').value)
  for (const term of terms) {
    const candidates = await searchShinokai(term)
    if (!candidates.length) continue
    const found = providerForMeta(anime, candidates)
    if (found) return found
    if (candidates.length === 1) return candidates[0]
  }
  throw new Error(t('sourceSearch'))
}

async function loadAniListDetails(anime) {
  const query = anime.idMal ? DETAIL_QUERY_MAL : DETAIL_QUERY_ID
  const variables = anime.idMal ? { idMal: Number(anime.idMal) } : { id: Number(anime.id) }
  const data = await aniList(query, variables)
  return Core.mapAniListMedia(data?.Media)
}

async function selectAnime(anime) {
  const sequence = ++selectionSequence
  showHome(false)
  selectedAnime = anime
  providerAnime = anime.provider || null
  providerEpisodes = []
  currentProxiedUrl = ''
  stopPlayer()
  $('castButton').disabled = true
  $('playerPanel').hidden = true
  $('playerError').hidden = true
  $('episodes').replaceChildren(emptyNode(t('loadingEpisodes')))
  $('episodesHeading').textContent = t('episodesHeading')
  renderAnimeDetails(anime)
  status(t('loadingEpisodes'))
  $('detail').scrollIntoView({ behavior: 'smooth', block: 'start' })

  const detailsTask = anime.id || anime.idMal ? loadAniListDetails(anime).catch(() => null) : Promise.resolve(null)
  const providerTask = anime.provider ? Promise.resolve(anime.provider) : findProviderAnime(anime)
  const [detailsResult, providerResult] = await Promise.allSettled([detailsTask, providerTask])
  if (sequence !== selectionSequence) return

  if (detailsResult.status === 'fulfilled' && detailsResult.value) {
    selectedAnime = { ...anime, ...detailsResult.value, provider: anime.provider || null }
    renderAnimeDetails(selectedAnime)
  }
  if (providerResult.status !== 'fulfilled' || !providerResult.value?.id) {
    providerAnime = null
    $('episodes').replaceChildren(emptyNode(t('noEpisodes')))
    if (providerResult.reason) console.error('[Anime] Shinokai lookup failed:', providerResult.reason)
    status(t('noEpisodes'))
    return
  }

  providerAnime = providerResult.value
  status(t('loadingEpisodeList'))
  try {
    const found = Core.extractList(await shinokaiApi(`/medias/${encodeURIComponent(providerAnime.id)}/episodes`))
    if (sequence !== selectionSequence) return
    providerEpisodes = found
    renderEpisodes()
    status(found.length ? episodeCount(found.length) : t('noEpisodes'))
  } catch (error) {
    if (sequence !== selectionSequence) return
    console.error('[Anime] episode list failed:', error)
    $('episodes').replaceChildren(emptyNode(t('providerFailed')))
    status(t('providerFailed'))
  }
}

function streamingThumb(number) {
  const episodes = selectedAnime?.streamingEpisodes || []
  const target = String(number)
  const exact = episodes.find((item, index) => Core.episodeNumber({ title: item.title }, index) === target)
  return exact?.thumbnail || ''
}

function renderEpisodes() {
  const root = $('episodes')
  root.replaceChildren()
  if (!providerEpisodes.length) { root.append(emptyNode(t('noEpisodes'))); return }
  $('episodesHeading').textContent = `${t('episodesHeading')} (${providerEpisodes.length})`
  providerEpisodes.forEach((episode, index) => {
    const number = Core.episodeNumber(episode, index)
    const row = document.createElement('div')
    row.className = 'episode'
    const image = document.createElement('img')
    image.className = 'episode-thumb'
    image.alt = ''
    image.loading = 'lazy'
    applyImageFallback(image, [episode?.thumbnail, streamingThumb(number), selectedAnime?.image, selectedAnime?.banner])
    const info = document.createElement('div')
    const title = document.createElement('div')
    title.className = 'episode-title'
    title.textContent = `${t('episodeShort')} ${number} — ${Core.episodeTitle(episode, index)}`
    const meta = document.createElement('div')
    meta.className = 'episode-meta'
    meta.textContent = selectedAnime?.duration ? `${selectedAnime.duration} ${t('duration')}` : ''
    info.append(title, meta)
    const play = document.createElement('button')
    play.type = 'button'
    play.textContent = t('play')
    play.addEventListener('click', () => playEpisode(episode, index))
    row.append(image, info, play)
    root.append(row)
  })
}

async function playEpisode(episode, index) {
  if (!providerAnime?.id) { status(t('sourceFailed')); return }
  const number = Core.episodeNumber(episode, index)
  const id = Core.episodeId(episode) ?? number
  const label = t('playing', selectedAnime?.title || providerAnime.title, number)
  status(t('playerStarting'))
  $('castButton').disabled = true
  $('playerPanel').hidden = false
  $('playerError').hidden = true
  $('playingTitle').textContent = label
  try {
    const response = await shinokaiApi(`/medias/${encodeURIComponent(providerAnime.id)}/episodes/${encodeURIComponent(id)}/play`)
    const directUrl = Core.videoUrl(response)
    if (!directUrl) throw new Error(t('sourceFailed'))
    try { currentProxiedUrl = Core.buildProxyUrl(directUrl) } catch (error) {
      console.error('[Anime] invalid proxy source:', error)
      throw new Error(t('proxyPublicOnly'))
    }
    await startPlayer(currentProxiedUrl)
    $('playerPanel').scrollIntoView({ behavior: 'smooth', block: 'center' })
  } catch (error) {
    console.error('[Anime] playback request failed:', error)
    showPlayerError(error.message === t('proxyPublicOnly') ? error.message : t('sourceFailed'))
  }
}

function stopPlayer() {
  if (activeHls) { activeHls.destroy(); activeHls = null }
  const video = $('player')
  if (video) {
    video.pause()
    video.removeAttribute('src')
    video.load()
    video.hidden = true
  }
}

function showPlayerError(message) {
  const video = $('player')
  video.hidden = true
  $('playerError').textContent = message
  $('playerError').hidden = false
  status(message)
}

async function startPlayer(url) {
  stopPlayer()
  const video = $('player')
  const errorBox = $('playerError')
  errorBox.hidden = true
  video.hidden = false
  $('castButton').disabled = false
  status(t('playerLoading'))

  if (Core.isHlsUrl(url)) {
    const Hls = window.Hls
    if (Hls?.isSupported?.()) {
      activeHls = new Hls({ enableWorker: true, maxBufferLength: 30 })
      activeHls.on(Hls.Events.MANIFEST_PARSED, () => {
        status(t('playerReady'))
        video.play().catch(() => {})
      })
      activeHls.on(Hls.Events.ERROR, (_event, data) => {
        if (!data?.fatal) return
        const code = data.response?.code
        const message = code === 401 ? t('proxyUnauthorized') : `${t('playerFailed')}${code ? ` (HTTP ${code})` : ''}`
        showPlayerError(message)
        if (activeHls) { activeHls.destroy(); activeHls = null }
      })
      activeHls.loadSource(url)
      activeHls.attachMedia(video)
      return
    }
    if (video.canPlayType('application/vnd.apple.mpegurl')) {
      video.src = url
      video.addEventListener('loadedmetadata', () => { status(t('playerReady')); video.play().catch(() => {}) }, { once: true })
      return
    }
    showPlayerError(window.Hls ? t('noHls') : t('hlsLibraryMissing'))
    return
  }

  video.src = url
  video.addEventListener('loadedmetadata', () => status(t('playerReady')), { once: true })
  video.play().catch(() => {})
}

function castCurrentStream() {
  if (!currentProxiedUrl) return
  const title = $('playingTitle').textContent || selectedAnime?.title || t('animeFallback')
  const poster = selectedAnime?.image || selectedAnime?.banner || ''
  const android = /android/i.test(navigator.userAgent)
  const href = android
    ? Core.buildAndroidIntent(currentProxiedUrl, title, poster)
    : Core.buildWvcUrl(currentProxiedUrl, title, poster)
  const link = document.createElement('a')
  link.href = href
  link.style.display = 'none'
  document.body.append(link)
  link.click()
  setTimeout(() => link.remove(), 100)
  if (android) setTimeout(() => {
    if (!document.hidden) window.open(WVC_STORE, '_blank')
  }, 1800)
}

$('searchForm').addEventListener('submit', async event => {
  event.preventDefault()
  const query = $('search').value.trim()
  if (!query) return
  const button = event.submitter || $('searchForm').querySelector('button[type="submit"]')
  showHome(false)
  $('resultsPanel').hidden = false
  $('detail').hidden = true
  button.disabled = true
  status(t('searching'))
  $('results').replaceChildren(emptyNode(t('searching')))
  try {
    const [aniResult, providerResult] = await Promise.allSettled([searchAniList(query), searchShinokai(query)])
    const aniItems = aniResult.status === 'fulfilled' ? aniResult.value : []
    const providers = providerResult.status === 'fulfilled' ? providerResult.value : []
    const items = aniItems.map(item => ({ ...item, provider: providerForMeta(item, providers) }))
    const used = new Set(items.filter(item => item.provider).map(item => String(item.provider.id)))
    for (const provider of providers) {
      if (used.has(String(provider.id))) continue
      if (items.some(item => Core.normalizeTitle(item.title) === Core.normalizeTitle(provider.title))) continue
      items.push(providerOnlyMeta(provider))
    }
    if (!items.length && aniResult.status === 'rejected' && providerResult.status === 'rejected') throw aniResult.reason
    renderResults(items)
    if (aniResult.status === 'rejected' && providers.length) status(t('catalogUnavailable'))
    else status(items.length ? resultCount(items.length) : t('noResults'))
  } catch (error) {
    console.error('[Anime] catalog search failed:', error)
    $('results').replaceChildren(emptyNode(t('searchFailed')))
    status(t('searchFailed'))
  } finally {
    button.disabled = false
  }
})

$('showEpisodes').addEventListener('click', () => $('episodesHeading').scrollIntoView({ behavior: 'smooth', block: 'start' }))
$('castButton').addEventListener('click', castCurrentStream)
$('castButton').disabled = true
$('player').addEventListener('error', () => {
  if (!$('player').hidden && !Core.isHlsUrl(currentProxiedUrl)) showPlayerError(t('playerFailed'))
})
window.addEventListener('pagehide', stopPlayer)

// ---- Home (estilo streaming) ----
const HOME_FIELDS = `
  id idMal title { romaji english native } description(asHtml: false)
  format status episodes duration averageScore seasonYear startDate { year } genres
  coverImage { extraLarge large medium } bannerImage trailer { id site }
`
const homeBlock = (alias, args) => `${alias}: Page(page: 1, perPage: 20) { media(type: ANIME, isAdult: false, ${args}) { ${HOME_FIELDS} } }`
const HOME_QUERY = `query ($season: MediaSeason, $seasonYear: Int) {
  ${homeBlock('trending', 'sort: TRENDING_DESC')}
  ${homeBlock('season', 'season: $season, seasonYear: $seasonYear, sort: POPULARITY_DESC')}
  ${homeBlock('popular', 'sort: POPULARITY_DESC')}
  ${homeBlock('top', 'sort: SCORE_DESC')}
  ${homeBlock('movies', 'format: MOVIE, sort: POPULARITY_DESC')}
  ${homeBlock('action', 'genre: "Action", sort: POPULARITY_DESC')}
  ${homeBlock('romance', 'genre: "Romance", sort: POPULARITY_DESC')}
}`
const HOME_ROWS = [
  { key: 'trending', title: 'homeTop10', ranked: true },
  { key: 'season', title: 'homeSeason' },
  { key: 'popular', title: 'homePopular' },
  { key: 'top', title: 'homeTopRated' },
  { key: 'movies', title: 'homeMovies' },
  { key: 'action', title: 'homeAction' },
  { key: 'romance', title: 'homeRomance' },
]
const HERO_INTERVAL_MS = 8000
let heroItems = []
let heroIndex = 0
let heroTimer = null
let homeLoaded = false

function currentSeason(date = new Date()) {
  const month = date.getMonth()
  return { season: ['WINTER', 'SPRING', 'SUMMER', 'FALL'][Math.floor(month / 3)], seasonYear: date.getFullYear() }
}

function showHome(visible) {
  $('home').hidden = !visible
  if (visible) {
    $('resultsPanel').hidden = true
    $('detail').hidden = true
    stopPlayer()
    $('playerPanel').hidden = true
    status('')
    $('search').value = ''
    startHeroTimer()
    window.scrollTo({ top: 0, behavior: 'smooth' })
  } else {
    clearInterval(heroTimer)
  }
}

function buildPoster(anime) {
  const posterFrame = document.createElement('span')
  posterFrame.className = 'card-poster'
  const fallback = document.createElement('span')
  fallback.className = 'no-image'
  fallback.textContent = t('animeFallback')
  const image = document.createElement('img')
  image.alt = ''
  image.loading = 'lazy'
  applyImageFallback(image, [anime.image, anime.banner])
  image.addEventListener('error', () => { if (image.hidden) fallback.hidden = false })
  fallback.hidden = Boolean(anime.image || anime.banner)
  posterFrame.append(fallback, image)
  return posterFrame
}

function homeCard(anime, rank) {
  const card = document.createElement('button')
  card.type = 'button'
  card.className = `home-card${rank ? ' ranked' : ''}`
  card.setAttribute('aria-label', rank ? `${rank}. ${anime.title}` : anime.title)
  if (rank) {
    const number = document.createElement('span')
    number.className = 'rank'
    number.setAttribute('aria-hidden', 'true')
    number.textContent = String(rank)
    card.append(number, buildPoster(anime))
  } else {
    const copy = document.createElement('span')
    copy.className = 'card-copy'
    const name = document.createElement('span')
    name.className = 'card-title'
    name.textContent = anime.title
    const meta = document.createElement('span')
    meta.className = 'card-meta'
    meta.textContent = [anime.year, anime.score != null ? `${anime.score.toFixed(1)} ★` : ''].filter(Boolean).join(' · ')
    copy.append(name, meta)
    card.append(buildPoster(anime), copy)
  }
  card.addEventListener('click', () => selectAnime(anime))
  return card
}

function homeRow(titleKey, items, ranked) {
  const section = document.createElement('section')
  section.className = 'home-row'
  const heading = document.createElement('h2')
  heading.textContent = t(titleKey)
  const rail = document.createElement('div')
  rail.className = 'home-rail'
  const track = document.createElement('div')
  track.className = 'home-track'
  items.slice(0, ranked ? 10 : 20).forEach((anime, index) => track.append(homeCard(anime, ranked ? index + 1 : 0)))
  const makeButton = (direction, label, glyph) => {
    const button = document.createElement('button')
    button.type = 'button'
    button.className = `rail-btn ${direction}`
    button.setAttribute('aria-label', label)
    button.textContent = glyph
    button.addEventListener('click', () => track.scrollBy({ left: (direction === 'next' ? 1 : -1) * track.clientWidth * 0.85, behavior: 'smooth' }))
    return button
  }
  rail.append(makeButton('prev', t('homePrev'), '‹'), track, makeButton('next', t('homeNext'), '›'))
  section.append(heading, rail)
  return section
}

function renderHero() {
  const anime = heroItems[heroIndex]
  const hero = $('homeHero')
  if (!anime) { hero.hidden = true; return }
  hero.hidden = false
  hero.style.backgroundImage = `url(${JSON.stringify(anime.banner || anime.image)})`
  $('homeHeroTitle').textContent = anime.title
  $('homeHeroSynopsis').textContent = anime.synopsis || t('synopsisMissing')
  if (anime.synopsis && language === 'pt') {
    translateText(anime.synopsis, 'pt').then(translated => {
      if (heroItems[heroIndex] === anime) $('homeHeroSynopsis').textContent = translated
    }).catch(() => {})
  }
  const meta = $('homeHeroMeta')
  meta.replaceChildren()
  const bits = []
  if (anime.score != null) bits.push(['match', t('homeRelevance', Math.round(anime.score * 10))])
  if (anime.year) bits.push(['', String(anime.year)])
  if (anime.type) bits.push(['tag', formatLabel(anime.type)])
  if (anime.episodes) bits.push(['', `${anime.episodes} ${t('episodes')}`])
  for (const [cls, text] of bits) {
    const node = document.createElement('span')
    if (cls) node.className = cls
    node.textContent = text
    meta.append(node)
  }
  const dots = $('homeDots')
  dots.replaceChildren()
  heroItems.forEach((_item, index) => {
    const dot = document.createElement('button')
    dot.type = 'button'
    dot.setAttribute('aria-label', t('homeSlide', index + 1))
    dot.setAttribute('aria-current', String(index === heroIndex))
    dot.addEventListener('click', () => { heroIndex = index; renderHero(); startHeroTimer() })
    dots.append(dot)
  })
}

function startHeroTimer() {
  clearInterval(heroTimer)
  if (heroItems.length < 2 || window.matchMedia('(prefers-reduced-motion: reduce)').matches) return
  heroTimer = setInterval(() => {
    if (document.hidden || $('home').hidden) return
    heroIndex = (heroIndex + 1) % heroItems.length
    renderHero()
  }, HERO_INTERVAL_MS)
}

async function loadHome() {
  const rows = $('homeRows')
  rows.replaceChildren(emptyNode(t('homeLoading')))
  try {
    const data = await aniList(HOME_QUERY, currentSeason())
    const mapped = {}
    for (const { key } of HOME_ROWS) mapped[key] = (data?.[key]?.media || []).map(Core.mapAniListMedia).filter(Boolean)
    heroItems = (data?.trending?.media || [])
      .filter(media => media?.bannerImage && media?.description)
      .slice(0, 5).map(Core.mapAniListMedia).filter(Boolean)
    rows.replaceChildren()
    for (const { key, title, ranked } of HOME_ROWS) if (mapped[key].length) rows.append(homeRow(title, mapped[key], ranked))
    heroIndex = 0
    renderHero()
    startHeroTimer()
    homeLoaded = true
    if (!rows.children.length) rows.append(emptyNode(t('homeFailed')))
  } catch (error) {
    console.error('[Anime] home failed:', error)
    rows.replaceChildren(emptyNode(t('homeFailed')))
  }
}

$('homeHeroPlay').addEventListener('click', () => {
  const anime = heroItems[heroIndex]
  if (!anime) return
  selectAnime(anime).then(() => $('episodesHeading').scrollIntoView({ behavior: 'smooth', block: 'start' }))
})
$('homeHeroInfo').addEventListener('click', () => { if (heroItems[heroIndex]) selectAnime(heroItems[heroIndex]) })
$('homeLink').addEventListener('click', () => showHome(true))
$('homeLink').addEventListener('keydown', event => { if (event.key === 'Enter' || event.key === ' ') { event.preventDefault(); showHome(true) } })
loadHome()
