const Core = window.MovieCore
const STORE = { bridge: 'myliso_bridge_url', email: 'myliso_email', token: 'myliso_bridge_token' }
const CATEGORY_QUERY = { trending: 'popular', new: '2025', action: 'ação', comedy: 'comédia', horror: 'terror' }
const $ = id => document.getElementById(id)
let bridge = localStorage.getItem(STORE.bridge) || 'http://127.0.0.1:8787'
let email = localStorage.getItem(STORE.email) || ''
let bridgeToken = localStorage.getItem(STORE.token) || ''
let selected = null
let activeHls = null
let currentUrl = ''
let currentSection = 'trending'
let loadingHome = false

const status = value => { $('status').textContent = value || '' }
const cleanBridge = value => String(value || '').trim().replace(/\/$/, '')
const empty = message => { const node = document.createElement('div'); node.className = 'empty'; node.textContent = message; return node }
const score = value => { const n = Number(value); return Number.isFinite(n) && n > 0 ? `${n.toFixed(1)} ★` : '' }
const applyImage = (img, value) => { const url = Core.image(value) || value; if (!url) { img.hidden = true; return }; img.src = url; img.onerror = () => { img.hidden = true } }

function accountUi() { $('accountLabel').textContent = email ? `Conta: ${email}` : ''; $('accountButton').textContent = email ? 'Trocar conta' : 'Entrar' }
function showLogin() { $('bridgeUrl').value = bridge; $('email').value = email; $('loginModal').hidden = false; $('email').focus() }
function hideLogin() { $('loginModal').hidden = true }

async function api(path, options = {}) {
  if (!bridgeToken) throw new Error('Faça o pareamento com a ponte local.')
  const response = await fetch(`${cleanBridge(bridge)}${path}`, { ...options, headers: { Accept: 'application/json', 'Content-Type': 'application/json', Authorization: `Bearer ${bridgeToken}`, ...(options.headers || {}) } })
  let data = {}
  try { data = await response.json() } catch {}
  if (!response.ok) { if (response.status === 401) { bridgeToken = ''; localStorage.removeItem(STORE.token) }; throw new Error(data.error || `Ponte HTTP ${response.status}`) }
  return data
}

async function signIn(value) {
  bridge = cleanBridge(value.bridge); email = value.email.trim()
  if (!bridgeToken && value.pin.trim()) {
    const pair = await fetch(`${bridge}/pair`, { method: 'POST', headers: {'Content-Type':'application/json'}, body: JSON.stringify({ pin: value.pin.trim() }) })
    const data = await pair.json().catch(() => ({}))
    if (!pair.ok) throw new Error(data.error || 'PIN de pareamento inválido.')
    bridgeToken = data.token
  }
  if (!bridgeToken) throw new Error('Informe o PIN exibido pela ponte local.')
  const login = await api('/api/login', { method: 'POST', body: JSON.stringify({ email }) })
  if (!login.ok) throw new Error(login.error || 'Não foi possível entrar.')
  localStorage.setItem(STORE.bridge, bridge); localStorage.setItem(STORE.email, email); localStorage.setItem(STORE.token, bridgeToken)
  accountUi(); hideLogin(); await loadHome()
}

function card(item, rank) {
  const movie = Core.normalize(item); const button = document.createElement('button'); button.type = 'button'; button.className = 'movie-card'; button.setAttribute('aria-label', movie.title)
  const frame = document.createElement('span'); frame.className = 'card-poster'; const img = document.createElement('img'); img.alt = ''; img.loading = 'lazy'; applyImage(img, movie); const fallback = document.createElement('span'); fallback.className = 'no-image'; fallback.textContent = rank ? String(rank) : 'FILME'; if (img.hidden) fallback.hidden = false; else fallback.hidden = true; frame.append(img, fallback)
  const copy = document.createElement('span'); copy.className = 'card-copy'; const name = document.createElement('span'); name.className = 'card-title'; name.textContent = movie.title; const meta = document.createElement('span'); meta.className = 'card-meta'; meta.textContent = [movie.year || movie.releaseYear, score(movie.score), movie.duration ? `${movie.duration} min` : ''].filter(Boolean).join(' · '); copy.append(name, meta); button.append(frame, copy); button.addEventListener('click', () => openMovie(movie)); return button
}
function renderGrid(root, items, message = 'Nenhum filme encontrado.') { root.replaceChildren(); const normalized = items.map(Core.normalize).filter(item => item?.id || item?.title); if (!normalized.length) root.append(empty(message)); else normalized.forEach((item, index) => root.append(card(item, index + 1))) }

async function search(query) { const data = await api(`/api/search`, { method:'POST', body: JSON.stringify({ q: query }) }); return Core.list(data).map(Core.normalize).filter(Boolean) }
function renderHomeHero(movie) {
  const hero = $('homeHero')
  if (!movie) { hero.hidden = true; return }
  hero.hidden = false
  hero.style.backgroundImage = movie.banner || movie.backdrop ? `url(${JSON.stringify(movie.banner || movie.backdrop)})` : ''
  $('homeHeroTitle').textContent = movie.title
  $('homeHeroSynopsis').textContent = movie.synopsis || movie.description || 'Filme em destaque no catálogo MyLiso.'
  $('homeHeroPlay').onclick = () => openMovie(movie)
  $('homeHeroInfo').onclick = () => openMovie(movie)
}

async function loadHome() {
  if (loadingHome) return; loadingHome = true; $('home').replaceChildren(empty('Carregando catálogo…')); status('Carregando filmes…')
  try {
    const sections = await Promise.all(Object.entries(CATEGORY_QUERY).map(async ([key, query]) => [key, await search(query).catch(() => [])]))
    const trending = sections.find(([key]) => key === 'trending')?.[1] || []
    renderHomeHero(trending[0])
    $('home').replaceChildren(); for (const [key, items] of sections) { const panel = document.createElement('section'); panel.className = 'panel home-row'; const head = document.createElement('div'); head.className = 'section-head'; const h = document.createElement('h2'); h.textContent = ({trending:'Top 10 em alta',new:'Lançamentos',action:'Ação',comedy:'Comédia',horror:'Terror'})[key]; const more = document.createElement('button'); more.type='button'; more.textContent='Ver todos →'; more.addEventListener('click', () => runSearch(CATEGORY_QUERY[key])); head.append(h, more); const grid = document.createElement('div'); grid.className='results'; renderGrid(grid, items); panel.append(head, grid); $('home').append(panel) }
    status('');
  } catch (error) { $('home').replaceChildren(empty(error.message)); $('homeHero').hidden = true; status('Não foi possível carregar a home.') } finally { loadingHome = false }
}
async function runSearch(query) { $('home').hidden = true; $('detail').hidden = true; $('searchPanel').hidden = false; $('results').replaceChildren(empty('Buscando…')); status('Buscando filmes…'); try { renderGrid($('results'), await search(query)); status('') } catch (error) { $('results').replaceChildren(empty(error.message)); status('Busca indisponível.') } }
function setPage(page) { $('home').hidden = page !== 'home'; $('searchPanel').hidden = page !== 'search'; $('detail').hidden = page !== 'detail' }

async function openMovie(movie, replace = false) {
  selected = movie; stopPlayer(); $('playerPanel').hidden = true; setPage('detail'); if (!replace) history.pushState({ page:'detail' }, '', '#filme');
  $('detailTitle').textContent = movie.title; $('altTitle').textContent = movie.originalTitle && movie.originalTitle !== movie.title ? movie.originalTitle : ''; $('hero').style.backgroundImage = movie.banner || movie.backdrop ? `url(${JSON.stringify(movie.banner || movie.backdrop)})` : ''; applyImage($('poster'), movie); $('synopsis').textContent = movie.synopsis || movie.description || 'Sinopse não informada.'
  $('badges').replaceChildren(); [movie.type || 'Filme', score(movie.score)].filter(Boolean).forEach(value => { const node=document.createElement('span'); node.className='badge'; node.textContent=value; $('badges').append(node) }); $('stats').replaceChildren(); [['year','Ano'],['duration','min']].forEach(([key,label]) => { if (movie[key]) { const node=document.createElement('span'); node.className='stat'; node.innerHTML = `<strong>${String(movie[key])}</strong><small>${label}</small>`; $('stats').append(node) } }); $('genres').replaceChildren(); (movie.genres || movie.genre || []).toString().split(',').map(v=>v.trim()).filter(Boolean).forEach(value => { const node=document.createElement('span'); node.className='genre'; node.textContent=value; $('genres').append(node) }); updateFavorite()
  $('episodes').replaceChildren(empty('Carregando opções de reprodução…')); status('Carregando filme…')
  try { const metadata = await api('/api/metadata', { method:'POST', body: JSON.stringify({ mediaId: movie.id, title: movie.title }) }); renderSources(Core.resources(metadata), movie); status('') } catch (error) { renderSources(movie.episodes || movie.resources || [], movie); status(error.message) }
}
function renderSources(items, movie) { const list = Array.isArray(items) ? items : []; $('episodes').replaceChildren(); if (!list.length) { $('episodes').append(empty('Nenhuma opção de reprodução encontrada.')); return } list.forEach((entry,index) => { const resources = Array.isArray(entry?.resource) ? entry.resource : Array.isArray(entry?.resources) ? entry.resources : [entry]; resources.filter(Boolean).forEach((resource,rIndex) => { const row=document.createElement('div'); row.className='episode'; const img=document.createElement('img'); img.className='episode-thumb'; img.alt=''; applyImage(img, movie); const info=document.createElement('div'); const title=document.createElement('div'); title.className='episode-title'; title.textContent = entry?.title || entry?.name || `Filme · opção ${index + 1}`; const meta=document.createElement('div'); meta.className='episode-meta'; meta.textContent = [resource.quality,resource.language,resource.audioOption].filter(Boolean).join(' · ') || 'Reprodução disponível'; info.append(title,meta); const play=document.createElement('button'); play.type='button'; play.textContent='Assistir'; play.addEventListener('click', () => playMovie(resource, title.textContent, index, rIndex)); row.append(img,info,play); $('episodes').append(row) }) }) }
async function playMovie(resource, label, episodeIndex, resourceIndex) { history.pushState({ page:'player' }, '', '#player'); $('playerPanel').hidden=false; $('playingTitle').textContent=label; $('player').hidden=true; $('playerError').hidden=true; status('Preparando reprodução…'); try { const body={resourceId:resource.id || resource.resourceId, episodeIndex, resourceIndex}; const data=await api('/api/stream',{method:'POST',body:JSON.stringify(body)}); currentUrl=Core.stream(data); if (!currentUrl) throw new Error('A ponte não retornou um stream.'); await startPlayer(currentUrl); $('playerPanel').scrollIntoView({behavior:'smooth',block:'center'}) } catch(error) { showPlayerError(error.message) } }
function stopPlayer(){ if(activeHls){activeHls.destroy();activeHls=null} const video=$('player'); video.pause(); video.removeAttribute('src'); video.load(); video.hidden=true; currentUrl='' }
function showPlayerError(message){ $('playerError').textContent=message; $('playerError').hidden=false; $('player').hidden=true; status(message) }
async function startPlayer(url){ stopPlayer(); const video=$('player'); video.hidden=false; if (/\.m3u8(?:\?|$)/i.test(url)) { if (window.Hls?.isSupported?.()) { activeHls=new Hls({enableWorker:true,maxBufferLength:30}); activeHls.on(Hls.Events.MANIFEST_PARSED,()=>video.play().catch(()=>{})); activeHls.on(Hls.Events.ERROR,(_e,data)=>{if(data?.fatal)showPlayerError('Não foi possível reproduzir este filme.')}); activeHls.loadSource(url); activeHls.attachMedia(video); return } if(video.canPlayType('application/vnd.apple.mpegurl')){video.src=url; video.addEventListener('loadedmetadata',()=>video.play().catch(()=>{}),{once:true});return} throw new Error('Este navegador não oferece suporte a HLS.') } video.src=url; video.play().catch(()=>{}) }
function closePlayerBack(){ if(history.state?.page==='player') history.back(); else { stopPlayer(); $('playerPanel').hidden=true } }
function updateFavorite(){ const fav=JSON.parse(localStorage.getItem('myliso_favorites')||'[]'); $('favoriteButton').textContent=fav.some(item=>item.id===selected?.id)?'Remover dos favoritos':'Adicionar aos favoritos' }
function toggleFavorite(){ const fav=JSON.parse(localStorage.getItem('myliso_favorites')||'[]'); const next=fav.some(item=>item.id===selected?.id)?fav.filter(item=>item.id!==selected.id):[...fav,selected]; localStorage.setItem('myliso_favorites',JSON.stringify(next)); updateFavorite() }

$('accountButton').addEventListener('click',showLogin); $('cancelLogin').addEventListener('click',hideLogin); $('loginForm').addEventListener('submit',async event=>{event.preventDefault(); const button=event.submitter; button.disabled=true; try{await signIn({bridge:$('bridgeUrl').value,pin:$('pairPin').value,email:$('email').value})}catch(error){status(error.message)}finally{button.disabled=false}}); $('searchForm').addEventListener('submit',event=>{event.preventDefault(); const query=$('search').value.trim(); if(query) { history.pushState({page:'search'},'', '#busca'); runSearch(query) }}); $('backHome').addEventListener('click',()=>{history.pushState({page:'home'},'', '#home');setPage('home');loadHome()}); $('favoriteButton').addEventListener('click',toggleFavorite); $('closePlayer').addEventListener('click',closePlayerBack); $('nav').addEventListener('click',event=>{const button=event.target.closest('button');if(!button)return;document.querySelectorAll('#nav button').forEach(node=>node.classList.toggle('active',node===button));const section=button.dataset.section;currentSection=section;if(section==='favorites'){setPage('search');renderGrid($('results'),JSON.parse(localStorage.getItem('myliso_favorites')||'[]'),'Nenhum favorito salvo.');return}history.pushState({page:'home'},'',`#${section}`);runSearch(CATEGORY_QUERY[section]||'popular')});
$('homeNav').addEventListener('click',event=>{const button=event.target.closest('button');if(!button)return;document.querySelectorAll('#homeNav button').forEach(node=>node.classList.toggle('active',node===button));const section=button.dataset.section;history.pushState({page:'home'},'',`#${section}`);runSearch(CATEGORY_QUERY[section]||'popular')}); window.addEventListener('popstate',event=>{if(event.state?.page==='player'){return} if($('playerPanel').hidden===false){stopPlayer();$('playerPanel').hidden=true} if(event.state?.page==='detail'&&selected){setPage('detail')}else{setPage('home');loadHome()}}); window.addEventListener('pagehide',stopPlayer)
accountUi(); setPage('home'); if(email && bridgeToken){ signIn({bridge,pin:'',email}).catch(()=>showLogin()) } else showLogin()
