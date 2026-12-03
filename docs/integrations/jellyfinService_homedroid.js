// jellyfinService_homedroid.js
// Adaptador para o WatchPage.jsx usando o Jellyfin executado pelo Homedroid.
//
// O Homedroid instala o Jellyfin na porta 8096 por padrão. Configure antes de
// chamar as funções, por exemplo:
//
// configurarJellyfin({
//   url: 'http://192.168.1.50:8096',
//   username: 'seu-usuario',
//   password: 'sua-senha'
// })
//
// Ou use um token do Jellyfin:
// configurarJellyfin({ url: 'http://192.168.1.50:8096', apiKey: 'TOKEN' })

const DEFAULT_URL = 'http://127.0.0.1:8096'
const TOKEN_KEY = 'homedroid_jellyfin_access_token'
const CONFIG_KEY = 'homedroid_jellyfin_config'

const config = {
  url: DEFAULT_URL,
  username: '',
  password: '',
  apiKey: '',
  userId: ''
}

function carregarConfiguracao() {
  try {
    const saved = JSON.parse(sessionStorage.getItem(CONFIG_KEY) || '{}')
    Object.assign(config, saved)
  } catch (_) {
    // sessionStorage pode não existir em SSR ou em alguns WebViews.
  }
}

carregarConfiguracao()

let accessToken = (() => {
  try { return sessionStorage.getItem(TOKEN_KEY) || config.apiKey || null } catch { return config.apiKey || null }
})()

/**
 * Configura a conexão com o Jellyfin do Homedroid.
 * A configuração fica apenas na sessão atual do navegador.
 */
export function configurarJellyfin(opcoes = {}) {
  if (opcoes.url) config.url = String(opcoes.url).replace(/\/+$/, '')
  if (opcoes.username !== undefined) config.username = String(opcoes.username)
  if (opcoes.password !== undefined) config.password = String(opcoes.password)
  if (opcoes.userId !== undefined) config.userId = String(opcoes.userId)
  if (opcoes.apiKey !== undefined) {
    config.apiKey = String(opcoes.apiKey)
    accessToken = config.apiKey || accessToken
  }

  try {
    sessionStorage.setItem(CONFIG_KEY, JSON.stringify({
      url: config.url,
      username: config.username,
      // Não persiste a senha.
      password: '',
      apiKey: config.apiKey,
      userId: config.userId
    }))
  } catch (_) {}
}

function jellyfinHeaders(token = accessToken) {
  const headers = {
    Accept: 'application/json',
    'Content-Type': 'application/json',
    'X-Emby-Authorization': [
      'MediaBrowser Client="WatchPage"',
      'Device="Browser"',
      'DeviceId="watchpage-homedroid"',
      'Version="1.0.0"',
      token ? `Token="${token}"` : ''
    ].filter(Boolean).join(', ')
  }

  return headers
}

function endpoint(path) {
  return `${config.url.replace(/\/+$/, '')}${path}`
}

async function lerResposta(res) {
  const text = await res.text()
  let data = null
  try { data = text ? JSON.parse(text) : null } catch (_) { data = text }

  if (!res.ok) {
    const detail = data?.Message || data?.message || data?.error || res.statusText
    throw new Error(`Jellyfin ${res.status}: ${detail}`)
  }

  return data
}

async function login() {
  if (config.apiKey) {
    accessToken = config.apiKey
    return accessToken
  }

  if (!config.username || !config.password) {
    throw new Error(
      'Configure o Jellyfin com configurarJellyfin({ url, username, password }) ou informe apiKey.'
    )
  }

  const res = await fetch(endpoint('/Users/AuthenticateByName'), {
    method: 'POST',
    headers: jellyfinHeaders(null),
    body: JSON.stringify({
      Username: config.username,
      Pw: config.password
    })
  })

  const data = await lerResposta(res)
  accessToken = data?.AccessToken
  config.userId = data?.User?.Id || data?.UserId || config.userId
  if (!accessToken) throw new Error('O Jellyfin não devolveu um token de acesso.')

  try { sessionStorage.setItem(TOKEN_KEY, accessToken) } catch (_) {}
  return accessToken
}

async function apiJellyfin(path, options = {}, repetir = true) {
  if (!accessToken) await login()

  const res = await fetch(endpoint(path), {
    ...options,
    headers: {
      ...jellyfinHeaders(),
      ...(options.headers || {})
    }
  })

  if (res.status === 401 && repetir && !config.apiKey) {
    accessToken = null
    try { sessionStorage.removeItem(TOKEN_KEY) } catch (_) {}
    await login()
    return apiJellyfin(path, options, false)
  }

  return lerResposta(res)
}

function query(params) {
  return new URLSearchParams(
    Object.entries(params).filter(([, value]) => value !== undefined && value !== null && value !== '')
  ).toString()
}

function extrairLista(dados) {
  if (Array.isArray(dados)) return dados
  if (Array.isArray(dados?.Items)) return dados.Items
  if (Array.isArray(dados?.items)) return dados.items
  return []
}

function normalizarItem(item) {
  if (!item || typeof item !== 'object') return item
  return {
    ...item,
    // Facilita a compatibilidade com o WatchPage, que usa propriedades minúsculas.
    id: item.Id || item.id,
    title: item.Name || item.title,
    name: item.Name || item.name,
    number: item.IndexNumber ?? item.number,
    season: item.ParentIndexNumber ?? item.season
  }
}

function obterId(itemOuId) {
  if (typeof itemOuId === 'object') return itemOuId?.Id || itemOuId?.id
  return itemOuId
}

/** Busca uma série/anime na biblioteca Shows do Jellyfin. */
export async function buscarAnimePorNome(nome) {
  const params = query({
    SearchTerm: nome,
    IncludeItemTypes: 'Series',
    Recursive: 'true',
    Limit: 20,
    Fields: 'Overview,PrimaryImageAspectRatio,ProviderIds,Genres'
  })

  const data = await apiJellyfin(`/Items?${params}`)
  const lista = extrairLista(data)
  if (!lista.length) throw new Error('Anime não encontrado na biblioteca do Jellyfin.')
  return normalizarItem(lista[0])
}

/** Carrega episódios da série, usando paginação nativa do Jellyfin. */
export async function carregarEpisodiosPaginados(animeId, page = 1, limit = 30) {
  const seriesId = obterId(animeId)
  if (!seriesId) throw new Error('ID da série não informado.')

  const params = query({
    UserId: config.userId,
    Fields: 'Overview,MediaSources,PrimaryImageAspectRatio,ProviderIds',
    EnableImages: 'true',
    IsMissing: 'false',
    StartIndex: Math.max(0, (page - 1) * limit),
    Limit: limit,
    SortBy: 'ParentIndexNumber,IndexNumber',
    SortOrder: 'Ascending'
  })

  const data = await apiJellyfin(`/Shows/${encodeURIComponent(seriesId)}/Episodes?${params}`)
  const episodios = extrairLista(data).map(normalizarItem)
  const total = Number(data?.TotalRecordCount ?? data?.totalRecordCount ?? 0)

  return {
    episodios,
    temMais: total > 0
      ? page * limit < total
      : episodios.length === limit
  }
}

/**
 * Retorna uma URL que pode ser usada diretamente no elemento <video>.
 * O token é enviado na query porque o elemento de vídeo normalmente não
 * permite configurar o header X-Emby-Authorization.
 */
export async function obterLinkPlay(animeId, epId) {
  const episodeId = obterId(epId) || epId
  if (!episodeId) throw new Error('ID do episódio não informado.')
  if (!accessToken) await login()

  const params = query({
    static: 'true',
    api_key: accessToken
  })

  return endpoint(`/Videos/${encodeURIComponent(episodeId)}/stream?${params}`)
}

export default {
  configurarJellyfin,
  buscarAnimePorNome,
  carregarEpisodiosPaginados,
  obterLinkPlay
}
