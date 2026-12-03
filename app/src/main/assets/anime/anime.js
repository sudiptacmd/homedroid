const BASE_URL = 'https://api-prod.shinokai.online'
const AES_KEY_B64 = 'LClZ5k9139ypHE4c863iIrMALnupsPH+4TUF6zhA6nk='
const TOKEN_KEY = 'shinokai_access_token'
let accessToken = sessionStorage.getItem(TOKEN_KEY) || null

const $ = id => document.getElementById(id)
const status = text => { $('status').textContent = text || '' }
const b64 = value => Uint8Array.from(atob(value), c => c.charCodeAt(0))

async function decryptEnvelope(envelope) {
  if (!envelope?.iv || !envelope?.tag || !envelope?.payload) return envelope
  const key = await crypto.subtle.importKey('raw', b64(AES_KEY_B64), {name:'AES-GCM'}, false, ['decrypt'])
  const payload = b64(envelope.payload), tag = b64(envelope.tag)
  const combined = new Uint8Array(payload.length + tag.length)
  combined.set(payload); combined.set(tag, payload.length)
  const plain = await crypto.subtle.decrypt({name:'AES-GCM', iv:b64(envelope.iv)}, key, combined)
  return JSON.parse(new TextDecoder().decode(plain))
}

async function unwrap(value) {
  if (value?.iv && value?.tag && value?.payload) return decryptEnvelope(value)
  if (value?.data && typeof value.data === 'object' && !Array.isArray(value.data)) return value.data
  return value
}

function list(value) {
  if (Array.isArray(value)) return value
  for (const key of ['data','episodes','items','results','list']) if (Array.isArray(value?.[key])) return value[key]
  return []
}

async function login() {
  const response = await fetch(`${BASE_URL}/auth/anonymous`, {method:'POST', headers:{Accept:'application/json','Content-Type':'application/json'}})
  if (!response.ok) throw new Error(`Falha no login (${response.status})`)
  const data = await unwrap(await response.json())
  accessToken = data?.accessToken || data?.access_token || data?.token
  if (!accessToken) throw new Error('A API não devolveu um token')
  sessionStorage.setItem(TOKEN_KEY, accessToken)
}

async function api(path, retry = true) {
  if (!accessToken) await login()
  const response = await fetch(`${BASE_URL}${path}`, {headers:{Accept:'application/json','Content-Type':'application/json',Authorization:`Bearer ${accessToken}`}})
  if (response.status === 401 && retry) { accessToken = null; sessionStorage.removeItem(TOKEN_KEY); return api(path, false) }
  if (!response.ok) throw new Error(`API Shinokai (${response.status})`)
  return unwrap(await response.json())
}

async function searchAnime(name) {
  return list(await api(`/medias?q=${encodeURIComponent(name)}`))
}
async function episodes(id) {
  return list(await api(`/medias/${encodeURIComponent(id)}/episodes`))
}
async function play(id) {
  const data = await api(`/medias/${encodeURIComponent(id)}/episodes/${encodeURIComponent(id)}/play`)
  return data?.url || data?.videoUrl || data?.playUrl || (typeof data === 'string' ? data : '')
}

function animeId(item) { return item?.id || item?._id || item?.mediaId || item?.animeId }
function episodeId(item) { return item?.id || item?._id || item?.episodeId }
function title(item) { return item?.title || item?.name || item?.titleEnglish || item?.titleRomaji || 'Anime' }
function episodeTitle(item, index) { return item?.title || item?.name || `Episódio ${item?.number || item?.episodeNumber || index + 1}` }

$('searchForm').addEventListener('submit', async event => {
  event.preventDefault(); const input = $('search'); const button = event.submitter; button.disabled = true; status('Buscando…')
  try {
    const found = await searchAnime(input.value.trim()); const root = $('results'); root.replaceChildren()
    if (!found.length) { root.innerHTML = '<div class="empty">Nenhum anime encontrado.</div>'; status(''); return }
    found.slice(0,20).forEach(item => {
      const row = document.createElement('div'); row.className = 'anime card'
      const label = document.createElement('strong'); label.textContent = title(item)
      const select = document.createElement('button'); select.textContent = 'Episódios'; select.onclick = () => loadEpisodes(item)
      row.append(label, select); root.append(row)
    })
    status(`${found.length} resultado(s)`)
  } catch (error) { status(error.message || 'Erro ao buscar') } finally { button.disabled = false }
})

async function loadEpisodes(anime) {
  const root = $('episodes'); root.innerHTML = '<div class="empty">Carregando…</div>'; status(`Abrindo ${title(anime)}…`)
  try {
    const found = await episodes(animeId(anime)); root.replaceChildren()
    if (!found.length) { root.innerHTML = '<div class="empty">Nenhum episódio encontrado.</div>'; return }
    found.forEach((item, index) => {
      const row = document.createElement('div'); row.className = 'episode'
      const label = document.createElement('span'); label.textContent = episodeTitle(item, index)
      const watch = document.createElement('button'); watch.textContent = 'Assistir'; watch.onclick = () => playEpisode(item, animeId(anime))
      row.append(label, watch); root.append(row)
    })
    status(`${found.length} episódio(s)`)
  } catch (error) { root.innerHTML = `<div class="empty">${error.message || 'Erro ao carregar episódios'}</div>` }
}

async function playEpisode(item, mediaId) {
  status('Obtendo vídeo…')
  try {
    const id = episodeId(item); const data = await api(`/medias/${encodeURIComponent(mediaId)}/episodes/${encodeURIComponent(id)}/play`)
    const url = data?.url || data?.videoUrl || data?.playUrl || (typeof data === 'string' ? data : '')
    if (!url) throw new Error('Link do vídeo não encontrado')
    const player = $('player'); player.hidden = false; player.src = url; player.play().catch(() => {}); player.scrollIntoView({behavior:'smooth',block:'center'}); status('Reprodução pronta')
  } catch (error) { status(error.message || 'Erro ao obter vídeo') }
}
