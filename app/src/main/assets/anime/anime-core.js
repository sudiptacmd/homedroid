(function (root, factory) {
  const core = factory()
  if (typeof module === 'object' && module.exports) module.exports = core
  if (root) root.AnimeCore = core
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  const PROXY_BASE = 'https://stream-cdn.masterotaku487.workers.dev'
  const WVC_STORE = 'https://play.google.com/store/apps/details?id=com.instantbits.cast.webvideo'

  function cleanText(value) {
    return String(value || '')
      .replace(/<br\s*\/?\s*>/gi, '\n')
      .replace(/<[^>]*>/g, '')
      .replace(/&nbsp;/gi, ' ')
      .replace(/&amp;/gi, '&')
      .replace(/&quot;/gi, '"')
      .replace(/&#39;|&apos;/gi, "'")
      .replace(/&lt;/gi, '<')
      .replace(/&gt;/gi, '>')
      .trim()
  }

  function imageUrl(value) {
    const raw = String(value || '').trim()
    if (!raw) return ''
    try {
      const url = new URL(raw.startsWith('//') ? `https:${raw}` : raw, 'https://graphql.anilist.co/')
      return url.protocol === 'https:' || url.protocol === 'http:' ? url.href : ''
    } catch {
      return ''
    }
  }

  function unique(values) {
    return [...new Set(values.map(value => String(value || '').trim()).filter(Boolean))]
  }

  const RELATION_ORDER = {
    PREQUEL: 0, PARENT: 1, SEQUEL: 2, SIDE_STORY: 3, SPIN_OFF: 4,
    ALTERNATIVE: 5, SUMMARY: 6, ADAPTATION: 7, COMPILATION: 8,
    CONTAINS: 9, CHARACTER: 10, SOURCE: 11, OTHER: 12,
  }

  function mapAniListMedia(media) {
    if (!media) return null
    const title = media.title || {}
    const cover = imageUrl(media.coverImage?.extraLarge || media.coverImage?.large || media.coverImage?.medium)
    const banner = imageUrl(media.bannerImage) || cover
    const relations = (media.relations?.edges || [])
      .filter(edge => edge?.node?.type === 'ANIME')
      .map(edge => {
        const node = edge.node
        const nodeTitle = node.title || {}
        const nodeCover = imageUrl(node.coverImage?.extraLarge || node.coverImage?.large || node.coverImage?.medium)
        return {
          id: node.id,
          idMal: node.idMal,
          title: nodeTitle.english || nodeTitle.romaji || nodeTitle.native || 'Anime',
          originalTitle: nodeTitle.romaji || nodeTitle.native || '',
          image: nodeCover,
          type: node.format || node.type || '',
          episodes: node.episodes || null,
          relation: edge.relationType || 'RELATED',
        }
      })
      .sort((left, right) => (RELATION_ORDER[left.relation] ?? 99) - (RELATION_ORDER[right.relation] ?? 99))
    return {
      id: media.id,
      idMal: media.idMal || null,
      title: title.english || title.romaji || title.native || 'Anime',
      originalTitle: title.romaji || title.native || '',
      nativeTitle: title.native || '',
      image: cover,
      banner,
      synopsis: cleanText(media.description),
      type: media.format || '',
      status: media.status || '',
      episodes: media.episodes || null,
      duration: media.duration || null,
      score: Number.isFinite(media.averageScore) ? media.averageScore / 10 : null,
      year: media.seasonYear || media.startDate?.year || null,
      season: media.season || '',
      genres: unique([...(media.genres || []), ...(media.tags || []).slice(0, 6).map(tag => tag?.name)]),
      studios: (media.studios?.nodes || []).map(studio => studio?.name).filter(Boolean),
      trailer: media.trailer?.site === 'youtube' && media.trailer?.id
        ? `https://www.youtube.com/watch?v=${encodeURIComponent(media.trailer.id)}`
        : '',
      related: relations,
      streamingEpisodes: Array.isArray(media.streamingEpisodes) ? media.streamingEpisodes : [],
    }
  }

  function normalizeProviderAnime(item) {
    if (!item || typeof item !== 'object') return null
    return {
      id: item.id ?? item._id ?? item.mediaId ?? item.animeId ?? item.mal_id ?? item.malId ?? null,
      title: item.title || item.name || item.title_english || item.english_title || 'Anime',
      titles: unique([item.title, item.name, item.title_english, item.english_title, item.titleRomaji, item.title_japanese]),
      image: imageUrl(item.image || item.cover || item.poster || item.capa || item.thumbnail || item.thumb),
      raw: item,
    }
  }

  function extractList(value) {
    if (Array.isArray(value)) return value
    for (const key of ['data', 'episodes', 'items', 'results', 'list']) {
      if (Array.isArray(value?.[key])) return value[key]
    }
    return []
  }

  function titleTerms(media, fallback = '') {
    return unique([media?.title, media?.originalTitle, media?.nativeTitle, fallback])
  }

  function normalizeTitle(value) {
    return String(value || '').normalize('NFKD').replace(/\p{M}/gu, '')
      .toLowerCase().replace(/[^\p{L}\p{N}]+/gu, ' ').trim()
  }

  function mediaId(item) {
    return item?.id ?? item?._id ?? item?.mediaId ?? item?.animeId ?? item?.mal_id ?? item?.malId ?? null
  }

  function episodeId(item) {
    return item?.id ?? item?._id ?? item?.episodeId ?? item?.mal_id ?? null
  }

  function episodeNumber(item, index = 0) {
    const value = item?.number ?? item?.episodeNumber ?? item?.episode ?? item?.ep ?? item?.ordem
    if (value != null && String(value).trim()) return String(value).trim()
    const text = String(item?.title || item?.name || '')
    const match = text.match(/\b(?:episode|ep\.?|epis[oó]dio)\s*#?\s*0*(\d+)\b/i)
    return match ? match[1] : String(index + 1)
  }

  function episodeTitle(item, index = 0) {
    if (typeof item === 'string') return item.trim() || `Episódio ${index + 1}`
    return String(item?.title || item?.name || item?.titulo || `Episódio ${episodeNumber(item, index)}`).trim()
  }

  function videoUrl(value) {
    if (typeof value === 'string') return value.trim()
    return String(value?.url || value?.videoUrl || value?.playUrl || value?.streamUrl || value?.file || value?.data?.url || '').trim()
  }

  function isHlsUrl(value) {
    return /\.m3u8?(?:$|[?#])/i.test(String(value || ''))
  }

  function isPublicHostname(hostname) {
    const host = String(hostname || '').toLowerCase().replace(/^\[|\]$/g, '')
    if (!host || host === 'localhost' || host.endsWith('.localhost') || host.endsWith('.local') || host.endsWith('.internal')) return false
    if (host.includes(':')) return false
    const octets = host.split('.')
    if (octets.length === 4 && octets.every(part => /^\d{1,3}$/.test(part) && Number(part) <= 255)) {
      const [a, b] = octets.map(Number)
      if (a === 0 || a === 10 || a === 127 || a >= 224) return false
      if (a === 169 && b === 254) return false
      if (a === 172 && b >= 16 && b <= 31) return false
      if (a === 192 && b === 168) return false
      return true
    }
    return host.includes('.') && !host.endsWith('.')
  }

  function buildProxyUrl(source, base = PROXY_BASE) {
    const stream = new URL(String(source || ''))
    if (!['https:', 'http:'].includes(stream.protocol) || stream.username || stream.password || !isPublicHostname(stream.hostname)) {
      throw new Error('The Worker accepts public HTTP(S) stream URLs only.')
    }
    const basename = stream.pathname.split('/').filter(Boolean).pop() || 'index'
    const safeName = basename.replace(/[^a-zA-Z0-9._-]/g, '_').slice(-120) || 'index'
    const proxy = new URL(`/proxy/${safeName}`, base)
    proxy.searchParams.set('url', stream.href)
    return proxy.href
  }

  function buildWvcUrl(streamUrl, title = '', poster = '') {
    const stream = new URL(String(streamUrl || ''))
    if (stream.protocol !== 'https:') throw new Error('Web Video Caster requires an HTTPS stream URL.')
    const params = new URLSearchParams()
    params.set('url', stream.href)
    if (title) params.set('title', title)
    if (poster) params.set('poster', poster)
    return `wvc-x-callback://open?${params.toString()}`
  }

  function buildAndroidIntent(streamUrl, title = '', poster = '') {
    const stream = new URL(String(streamUrl || ''))
    if (stream.protocol !== 'https:') throw new Error('Web Video Caster requires an HTTPS stream URL.')
    const noScheme = stream.href.replace(/^https:\/\//i, '')
    const extras = [
      'scheme=https',
      'package=com.instantbits.cast.webvideo',
      'action=android.intent.action.VIEW',
      'type=video/*',
      title ? `S.title=${encodeURIComponent(title)}` : '',
      poster ? `S.poster=${encodeURIComponent(poster)}` : '',
      `S.browser_fallback_url=${encodeURIComponent(WVC_STORE)}`,
      'end',
    ].filter(Boolean).join(';')
    return `intent://${noScheme}#Intent;${extras}`
  }

  // Split text into pieces of at most `max` chars for translation APIs, preserving
  // trailing whitespace ("\n" ends a paragraph, " " continues one) so it can be re-joined.
  function chunkText(value, max = 450) {
    const text = String(value || '').trim()
    if (!text) return []
    const chunks = []
    const paragraphs = text.split(/\n+/)
    paragraphs.forEach((paragraph, index) => {
      const lastParagraph = index === paragraphs.length - 1
      const sentences = paragraph.trim().split(/(?<=[.!?…])\s+/).filter(Boolean)
      let current = ''
      const flush = suffix => { if (current) { chunks.push(current + suffix); current = '' } }
      for (const sentence of sentences) {
        let rest = sentence
        while (rest.length > max) {
          let cut = rest.lastIndexOf(' ', max)
          if (cut <= 0) cut = max
          flush(' ')
          chunks.push(rest.slice(0, cut).trim() + ' ')
          rest = rest.slice(cut).trim()
        }
        if (current && current.length + 1 + rest.length > max) flush(' ')
        current = current ? `${current} ${rest}` : rest
      }
      flush(lastParagraph ? '' : '\n')
      if (!lastParagraph && chunks.length && !/\s$/.test(chunks[chunks.length - 1])) chunks[chunks.length - 1] += '\n'
    })
    return chunks
  }

  return {
    PROXY_BASE,
    cleanText,
    imageUrl,
    mapAniListMedia,
    normalizeProviderAnime,
    extractList,
    titleTerms,
    normalizeTitle,
    mediaId,
    episodeId,
    episodeNumber,
    episodeTitle,
    videoUrl,
    isHlsUrl,
    isPublicHostname,
    buildProxyUrl,
    buildWvcUrl,
    buildAndroidIntent,
    chunkText,
  }
})
