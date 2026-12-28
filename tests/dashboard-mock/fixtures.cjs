// Fake phones for the dashboard mock server (see server.cjs). No dependencies.
//
// Each phone is a plain, mutable object. The view functions at the bottom build JSON in
// exactly the shapes the Kotlin handlers return (Dashboard.kt, Ai.kt, Routines.kt, ...), so
// the page behaves as it would against a real phone. To add data for a new page, add a field
// in createPhone() and a route in server.cjs that returns it.
'use strict';
const fs = require('node:fs');
const path = require('node:path');
const zlib = require('node:zlib');
const crypto = require('node:crypto');

const ASSETS = path.resolve(__dirname, '../../app/src/main/assets');
const VERSION = '0.9.4';
const now = () => Date.now();
const rand = (a, b) => a + Math.random() * (b - a);
const pick = a => a[Math.floor(Math.random() * a.length)];
const hex = n => crypto.randomBytes(Math.ceil(n / 2)).toString('hex').slice(0, n);
const clamp = (v, a, b) => Math.max(a, Math.min(b, v));
const round1 = v => Math.round(v * 10) / 10;
const stamp = () => new Date().toISOString().replace('T', ' ').slice(0, 19);

/** The real app catalog, so module cards match the shipped app. */
function catalog() {
  try { return JSON.parse(fs.readFileSync(path.join(ASSETS, 'apps.json'), 'utf8')); }
  catch (e) { return []; }
}
/**
 * Engram Cloud reuses the catalog's postgresql module when it is installed and on
 * (EngramCloudCore.postgresMode): it then has no PostgreSQL daemon of its own, and it stays there
 * once it moved even while the module is paused.
 */
function sharedPostgres(p) {
  const ec = p?.engramCloud || {};
  if (!ec.enabled) return false;
  if (ec.dedicated) return false;
  if (ec.sharedSticky) return true;
  const pg = (p?.apps || []).find(a => a.def.id === 'postgresql');
  return !!(pg && pg.installed && pg.enabled);
}
/**
 * Whether the shared module is actually there to serve Cloud. `Services.enabled` leaves the Cloud
 * daemon out while `postgresql` is paused or uninstalled, so only local `engram serve` is supervised.
 */
function sharedPostgresReady(p) {
  const pg = (p?.apps || []).find(a => a.def.id === 'postgresql');
  return !!(pg && pg.installed && pg.enabled);
}
const serviceNames = (a, p = null) => a.services?.length
  ? a.services.map(s => `${a.id}-${s.name}`)
  : a.id === 'gentle-shell'
    ? ['gentle-shell-ssh', 'gentle-shell-server']
    : a.id === 'gentle-engram' && p?.engramCloud?.enabled
      ? (sharedPostgres(p)
          ? (sharedPostgresReady(p) ? ['gentle-engram', 'gentle-engram-cloud'] : ['gentle-engram'])
          : ['gentle-engram', 'gentle-engram-postgres', 'gentle-engram-cloud'])
      : [a.id];

// The core modules from Dashboard.CORE, with their supervisor service names.
const CORE = [
  {id: 'ssh', name: 'SSH & SFTP', description: 'Shell and file transfer, public-key login only.', port: 8022, service: 'sshd'},
  {id: 'web', name: 'Web hosting', description: 'Caddy web server for ~/www and deployed sites.', port: 8080, service: 'caddy'},
  {id: 'tunnel', name: 'Cloudflare Tunnel', description: 'Publishes services on the internet, no port forwarding.', port: 0, service: 'cloudflared'},
  {id: 'tailscale', name: 'Tailscale', description: 'Private access from your own devices, anywhere. No VPN slot or root needed.', port: 0, service: 'tailscaled'},
];

// AiCore.CATALOG
const AI_CATALOG = [
  ['qwen2.5-0.5b', 'Qwen2.5 0.5B Instruct', 'qwen2.5-0.5b-instruct-q4_k_m.gguf', 491400032, 'Fastest; fine for short summaries'],
  ['qwen2.5-1.5b', 'Qwen2.5 1.5B Instruct', 'qwen2.5-1.5b-instruct-q4_k_m.gguf', 1117320736, 'Good balance for most phones'],
  ['qwen2.5-3b', 'Qwen2.5 3B Instruct', 'qwen2.5-3b-instruct-q4_k_m.gguf', 2104932768, 'Better answers; needs 6 GB of RAM or more'],
  ['llama3.2-1b', 'Llama 3.2 1B Instruct', 'Llama-3.2-1B-Instruct-Q4_K_M.gguf', 807694464, 'Small and quick'],
  ['llama3.2-3b', 'Llama 3.2 3B Instruct', 'Llama-3.2-3B-Instruct-Q4_K_M.gguf', 2019377696, 'Good writing; needs 6 GB of RAM or more'],
  ['gemma3-1b', 'Gemma 3 1B', 'gemma-3-1b-it-Q4_K_M.gguf', 806058240, 'Small, multilingual'],
  ['gemma4-e2b', 'Gemma 4 E2B', 'gemma-4-E2B_q4_0-it.gguf', 3349516256, 'Newest Gemma: smart for its speed, multilingual; runs like a 2B model'],
  ['gemma3-4b', 'Gemma 3 4B', 'gemma-3-4b-it-Q4_K_M.gguf', 2489757856, 'Best quality here; needs 8 GB of RAM'],
].map(([id, name, file, bytes, note]) => ({id, name, file, bytes, note, ramMb: Math.round(bytes / 1048576 * 1.25 + 300)}));
const aiAlias = file => file.replace(/\.gguf$/, '').toLowerCase();

// ---- Files: an in-memory tree per location ------------------------------------------------
const DAY = 86400000;
// Apps whose generated login is read from files (apps.json notice.fields): template + the synthetic value.
const LOGIN_NOTICES = {
  qbittorrent: {password: 'Xk3pQ9mZ2vB7nL4tR8cW', text: 'Web UI login: admin / {password} (also used by the torrent command, Radarr, Sonarr and Prowlarr; if you change it in Tools → Options → Web UI, update those too)'},
  adguard: {password: 'hd7Tq2Lw', text: 'Web UI login: admin / {password} · DNS on port 1053; open the setup guide to point your devices at it'},
  syncthing: {password: 'st9Km4Px', text: "Web UI login: admin / {password} · show this phone's device ID under Actions → Show ID to pair your other devices"},
};
const loginNotice = (id, masked) => LOGIN_NOTICES[id].text.replace('{password}', masked ? '\u2022\u2022\u2022\u2022\u2022\u2022' : LOGIN_NOTICES[id].password);
const f = (name, size, ageDays = 3) => ({name, dir: false, size, modified: now() - ageDays * DAY - Math.floor(rand(0, DAY))});
const d = (name, children = [], ageDays = 5) => ({name, dir: true, size: 0, modified: now() - ageDays * DAY, children});

function fileRoots(variant) {
  const media = d('', [
    d('Movies', [d('Big Buck Bunny (2008)', [f('Big Buck Bunny (2008).mkv', 1_442_118_656, 40), f('Big Buck Bunny (2008).srt', 48_210, 40), f('poster.jpg', 312_004, 40)], 40),
      d('Sintel (2010)', [f('Sintel (2010).mp4', 812_331_008, 31)], 31)], 40),
    d('Shows', [d('Nature Docs', [d('Season 1', [f('S01E01.mkv', 734_003_200, 20), f('S01E02.mkv', 701_212_672, 19), f('S01E03.mkv', 719_847_424, 18)], 20)], 20)], 20),
    d('Music', [d('Lo-fi Beats', [f('01 Morning.flac', 31_208_448, 60), f('02 Rain.flac', 28_011_520, 60), f('cover.png', 1_204_224, 60)], 60)], 60),
    d('Downloads', [f('ubuntu-24.04-desktop-amd64.iso', 6_114_656_256, 2), f('notes.txt', 1_204, 1)], 1),
  ], 1);
  const home = d('', [
    d('www', [f('index.html', 2_318, 9), f('style.css', 1_022, 9), d('img', [f('logo.svg', 4_096, 9)], 9)], 9),
    d('backups', [f('router-config-2026-10-01.tar.gz', 812_440, 54), f('homeassistant-snapshot.tar', 92_334_080, 12)], 12),
    f('.profile', 412, 120), f('todo.md', 640, 1), f('server.log', 88_310, 0),
  ], 1);
  const phone = d('', [
    d('DCIM', [d('Camera', [f('IMG_20261102_091233.jpg', 3_410_022, 22), f('IMG_20261102_091240.jpg', 3_201_877, 22), f('VID_20261103_180501.mp4', 88_220_311, 21)], 21)], 21),
    d('Download', [f('invoice-october.pdf', 182_211, 25), f('homedroid-0.9.3.apk', 18_440_312, 33)], 25),
    d('Documents', [f('lease.pdf', 2_404_112, 200), f('recipes.txt', 6_002, 90)], 90),
    d('Music', [], 300),
  ], 1);
  const models = d('', variant === 'self' ? [f('qwen2.5-1.5b-instruct-q4_k_m.gguf', 1117320736, 15)] : [], 15);
  const roots = [
    {id: 'media', label: 'Media library (Jellyfin, qBittorrent)', free: 98_311_221_248, total: 238_370_684_928, tree: media},
    {id: 'navidrome', label: 'Music library (Navidrome)', free: 98_311_221_248, total: 238_370_684_928, tree: d('', [])},
    {id: 'audiobookshelf', label: 'Audiobook library (Audiobookshelf)', free: 98_311_221_248, total: 238_370_684_928,
      tree: d('', [d('Audiobooks'), d('Podcasts')])},
    {id: 'home', label: 'Home (SSH, web hosting in www)', free: 98_311_221_248, total: 238_370_684_928, tree: home},
    {id: 'aimodels', label: 'AI models', free: 98_311_221_248, total: 238_370_684_928, tree: models},
    {id: 'phone', label: 'Phone storage', free: 98_311_221_248, total: 238_370_684_928, tree: phone},
  ];
  return variant === 'self' ? roots : roots.filter(root => root.id !== 'aimodels');
}

/** The node at [rel] in [root]'s tree, or null; with [parent], its folder and name instead. */
function walk(root, rel, parent = false) {
  const parts = String(rel || '').split('/').filter(Boolean);
  if (parts.some(p => p === '..' || p === '.')) return null;
  let node = root.tree;
  const last = parts.pop();
  for (const p of parts) {
    node = node.children?.find(c => c.dir && c.name === p);
    if (!node) return null;
  }
  if (parent) return last === undefined ? null : {dir: node, name: last};
  return last === undefined ? node : node.children?.find(c => c.name === last) || null;
}
const treeSize = n => n.dir ? n.children.reduce((s, c) => s + treeSize(c), 0) : n.size;

// ---- A phone -------------------------------------------------------------------------------
/**
 * variant 'self' is the phone serving the dashboard; 'member' a phone in its cluster.
 */
function createPhone({id, name, model, ips, variant = 'self', online = true, android = '15', ramTotalMb = 11_811}) {
  const apps = catalog();
  const self = variant === 'self';
  const p = {
    id, name, model, ips, variant, online, android, ramTotalMb,
    fingerprint: crypto.createHash('sha256').update(id).digest('hex'),
    bootAt: now() - (self ? 3 * DAY + 4.2 * 3600_000 : 11 * 3600_000),
    password: 'demo',
    sessions: new Set(),
    // The optional read-only login (ViewerAccessCore.kt); empty means none. Set so the badge can be tried in the mock.
    viewerPassword: self ? 'viewer-demo-1' : '', viewerSessions: new Set(),
    battery: self ? 82 : 64, charging: self,
    storageTotalMb: 228_000, storageFreeMb: self ? 93_760 : 140_200,
    metrics: {cpu: 6, cpuTemp: 41, batteryTemp: 33.5, rx: 42_000, tx: 9_000, cores: 8},
    autostart: true, memoryOnlyLogs: false, sshPort: 8022, appsDns: '',
    cameraEnabled: true, wolEnabled: self, solverEnabled: false,
    ir: {available: self, enabled: false, ranges: [{min: 30000, max: 60000}], sent: []},
    root: {enabled: false, granted: null, detail: '', features: Object.fromEntries(ROOT_FEATURE_IDS.map(id => [id, {enabled: false, settings: {}, last: null}]))},
    batteryGuard: {enabled: self, control: 'plug', stopped: false, low: 30, high: 85, method: 'GET', onUrl: self ? 'http://192.168.1.50/relay/0?turn=on' : '', offUrl: self ? 'http://192.168.1.50/relay/0?turn=off' : '', last: null},
    core: {ssh: true, web: true, tunnel: false, tailscale: self},
    tunnelToken: '',
    tailscale: {hostname: id === 'self' ? 'homedroid' : name.toLowerCase().replace(/[^a-z0-9]+/g, '-'), hasAuthKey: false, loginServer: '', exitNode: false,
      routes: '', tags: '', serve: 'tailnet', proxy: false,
      // One saved app route on the phone serving the dashboard, so the card and dialog show one.
      appRoutes: self ? {jellyfin: 'tailnet'} : {}},
    apps: apps.map(a => ({
      def: a,
      installed: self ? ['jellyfin', 'qbittorrent', 'adguard', 'homeassistant', 'minecraft'].includes(a.id) : a.id === 'adguard',
      enabled: true,
      panicStop: false,
      loginPending: Boolean(a.authSetup),
      notice: null,
      storageDir: a.storage?.label === 'Media library' && self ? '/storage/7A1B-22F0/Homedroid/Media' : null,
      update: !self ? (a.id === 'adguard' ? {status: 'current', installedVersion: '0.107.56-r0', availableVersion: '0.107.56-r0', error: null, checkedAt: Math.floor(now() / 1000) - 300} : null)
        : a.id === 'jellyfin' ? {status: 'outdated', installedVersion: '10.10.6-r0', availableVersion: '10.10.7-r0', error: null, checkedAt: Math.floor(now() / 1000) - 300}
        : a.id === 'qbittorrent' ? {status: 'current', installedVersion: '5.1.0-r0', availableVersion: '5.1.0-r0', error: null, checkedAt: Math.floor(now() / 1000) - 300}
        : a.id === 'adguard' ? {status: 'outdated', installedVersion: '0.107.55-r0', availableVersion: '0.107.56-r0', error: null, checkedAt: Math.floor(now() / 1000) - 300}
        : a.id === 'homeassistant' ? {status: 'error', installedVersion: '2026.10.4', availableVersion: null, error: 'PyPI request timed out', checkedAt: Math.floor(now() / 1000) - 300}
        : null,
    })),
    // The Paper server's settings and runtime version, matching MinecraftCore.
    minecraft: {eula: false, memoryMb: 1024, players: 5, onlineMode: true, motd: '', version: '26.3-273', javaMajor: 25, hasWorld: false,
      performanceProfile: 'balanced', viewDistance: 6, simulationDistance: 4, allowNether: true,
      networkCompressionThreshold: 256, gcProfile: 'default', entityDensity: 'default',
      resourcePack: '', resourcePackSha1: '', requireResourcePack: false, resourcePackPrompt: '',
      plugins: [{name: 'EssentialsX.jar', enabled: true, sizeBytes: 2048}, {name: 'WorldEdit.jar', enabled: false, sizeBytes: 1024}]},
    gentleShellServer: true,
    gentleShellPhoneAccess: false,
    engramCloud: {enabled: false, allowedProjects: 'test-sync', localAutosync: false, cloudToken: null, adminToken: null, enrolled: []},
    openmausbot: {pairedCount: 0, code: null, expiresAt: null, url: null, autoMinted: false},
    t3code: {linked: false, desired: false, revoked: false, relayUrl: null, linkMode: null, publishAgentActivity: false, publishAuthUrl: null, publishAuthCode: null, requestStatus: null, requestCode: null, requestFor: null, requestExpiresAt: null, pairToken: null, pairExpiresAt: null, pairUrl: null, agentToolsOn: false, agentToolsState: null, agentToolsError: null},
    updateChecking: false,
    alpineMigrationPending: self,
    // Per-service runtime state: {state, restarts, startingUntil}
    svc: {},
    logs: {},
    job: {title: null, running: false, error: null, log: [], progress: null},
    stacks: [],
    deploys: self ? [
      {id: 'my-blog', name: 'my-blog', repo: 'https://github.com/example/my-blog', branch: 'main', port: 3000, runtime: 'auto',
        build: 'npm run build', start: 'npm start', env: {NODE_ENV: '***'}, autoDeploy: true, replicated: true, token: 'hd_demo', webhookSecret: 'whsec_demo', pipeline: [{name: 'Install', run: 'npm ci'}, {name: 'Test', run: 'npm test'}, {name: 'Lint', run: 'npm run lint'}], commit: '9f3c2a1d4b5e6f708192a3b4c5d6e7f809102b3c', detected: 'node', error: null},
      {id: 'status-page', name: 'status-page', repo: 'https://github.com/example/status-page', branch: 'main', port: 3100, runtime: 'static',
        build: '', start: '', env: {}, autoDeploy: false, balanced: {port: 9000, policy: 'round_robin', healthUri: '/', interval: 10}, commit: 'a1b2c3d4e5f60718293a4b5c6d7e8f9012345678', detected: 'static', error: null},
      {id: 'docs-site', name: 'docs-site', source: 'upload', repo: '', branch: 'main', port: 3200, runtime: 'static', build: '', start: '', env: {}, autoDeploy: false, token: 'hd_demo2', commit: 'upload-3fa91c27d0b4', detected: 'static', error: null},
      {id: 'api-server', name: 'api-server', repo: 'https://***@github.com/example/api-server', branch: 'develop', port: 5000, runtime: 'python',
        build: 'pip install -r requirements.txt', start: 'python app.py', env: {DATABASE_URL: '***', SECRET_KEY: '***'}, autoDeploy: false,
        commit: null, detected: 'python', error: 'build failed'},
    ] : [],
    files: fileRoots(variant),
    transfers: [], nextTransfer: 1,
    ssh: {
      keys: self ? [
        {type: 'ssh-ed25519', fingerprint: 'SHA256:3v1q8Tz0ZJm7dXk2b5Wl0yQyM4cY8oKfN1rUeP6sHgA', name: 'laptop'},
        {type: 'ssh-rsa', fingerprint: 'SHA256:Qk8r0Lz2bN6vT1yM5xW3cJ7hF9dS4aP0eR2uI8oK6gY', name: 'work-desktop'},
      ] : [],
      sessions: self ? [
        {start: Math.floor(now() / 1000) - 600, end: 0, ip: '192.168.1.23', key: 'laptop', user: 'u0_a312', via: 'ssh', shells: 1, sftp: false, forwards: [], commands: ['htop', 'ls -la www']},
        {start: Math.floor(now() / 1000) - 7200, end: Math.floor(now() / 1000) - 5400, ip: '192.168.1.23', key: 'laptop', user: 'u0_a312', via: 'ssh', shells: 0, sftp: true, forwards: ['localhost:8096'], commands: []},
        {start: Math.floor(now() / 1000) - 86400, end: Math.floor(now() / 1000) - 86000, ip: '127.0.0.1', via: 'web', shells: 1, sftp: false, forwards: [], commands: ['df -h', 'top -n 1']},
        {start: Math.floor(now() / 1000) - 90000, end: Math.floor(now() / 1000) - 90000, ip: '203.0.113.77', user: 'root', failed: 'no matching key'},
      ] : [],
      history: {
        phone: self ? [[3600, 'htop'], [3700, 'ls -la www'], [86400, 'df -h'], [86500, 'top -n 1'], [90000, 'cat /proc/cpuinfo']]
          .map(([ago, command]) => ({time: Math.floor(now() / 1000) - ago, command})) : [],
        alpine: self ? ['apk update', 'apk add htop', 'python3 --version'].map(command => ({command})) : [],
      },
    },
    update: {state: 'idle', error: null, done: 0, total: 0, checkedAt: Math.floor(now() / 1000) - 1200,
      // Opt-in automatic updates, off by default. androidAsks mimics Android still prompting for a silent install.
      silentInstall: false, autoUpdate: false, androidAsks: false, modulesAuto: {enabled: false, start: '03:00', hours: 2, days: [1, 2, 3, 4, 5, 6, 7]},
      latest: {version: '0.9.5', published: '2026-11-20T10:12:00Z', apk: 'homedroid-0.9.5-arm64-v8a.apk', size: 18_912_331,
        notes: 'Faster file browser\nCluster: copy folders between phones\nAI: Gemma 4 E2B in the catalog\nFixes for Tailscale Funnel'}},
    version: VERSION,
    ai: {
      enabled: self, key: 'hd-' + hex(40), localSupported: true, localUnsupported: null, runtimeInstalled: self, runtimeOutdated: false, runtimeBytes: 17_301_504,
      device: 'auto', devices: self ? [{id: 'Vulkan0', name: 'Adreno (TM) 740'}] : [],
      benchmark: self ? {model: 'qwen2.5-1.5b-instruct-q4_k_m.gguf', bytes: 1117320736, at: now() - 6 * DAY,
        cpu: {pp: 61.4, tg: 11.8}, gpu: {pp: 142.9, tg: 17.3, device: 'Vulkan0', name: 'Adreno (TM) 740'}} : null,
      localModel: self ? 'qwen2.5-1.5b-instruct-q4_k_m.gguf' : null,
      files: self ? [{file: 'qwen2.5-1.5b-instruct-q4_k_m.gguf', bytes: 1117320736}] : [],
      contextSize: 4096, threads: 0, fallback: self ? 'openai/gpt-4o-mini' : '',
      modelsDir: '/data/user/0/dev.homedroid/files/ai/models',
      download: null, benchmarking: false,
      providers: self ? [{id: 'openai', type: 'openai', name: 'OpenAI', baseUrl: 'https://api.openai.com/v1', hasKey: true, models: ['gpt-4o-mini', 'gpt-4.1', 'o4-mini']},
        {id: 'ollama-desktop', type: 'compatible', name: 'Ollama desktop', baseUrl: 'http://192.168.1.23:11434/v1', hasKey: false, models: ['llama3.1:8b', 'qwen2.5-coder:14b']}] : [],
    },
    routines: self ? [
      {id: 'm8k2q1', name: 'Morning brief', enabled: true, schedule: {type: 'weekdays', time: '07:00', hours: 3},
        sources: [{type: 'weather', place: 'London, England, United Kingdom', lat: 51.50853, lon: -0.12574}, {type: 'rss', url: 'https://feeds.bbci.co.uk/news/world/rss.xml'}, {type: 'email'}, {type: 'phone'}],
        instruction: 'Give me my morning brief: the weather and what to wear, the five most important news stories in one line each, emails that need a reply today, and anything wrong with my phone server. Keep it under 200 words so it can be read aloud.',
        model: 'local/qwen2.5-1.5b-instruct-q4_k_m', cloudEmail: false, speak: 'self', ntfy: true, telegram: false, lastRun: now() - 26 * 3600_000, lastError: null},
      {id: 'm8k2q2', name: 'Inbox skim', enabled: false, schedule: {type: 'interval', time: '00:00', hours: 3}, sources: [{type: 'email'}],
        instruction: 'List the unread emails that need my attention, most important first, one line each.',
        model: 'openai/gpt-4o-mini', cloudEmail: true, speak: '', ntfy: false, telegram: true, lastRun: now() - 3 * DAY, lastError: 'IMAP login failed: authentication failed'},
    ] : [],
    routineRunning: null,
    routineSettings: {email: {host: 'imap.example.com', port: 993, user: 'me@example.com', hasPassword: true, hours: 12},
      ntfy: {server: 'https://ntfy.sh', topic: 'homedroid-demo', hasToken: false}, telegram: {chat: '', hasToken: false}},
    briefs: self ? [
      {id: String(now() - 26 * 3600_000), routine: 'm8k2q1', name: 'Morning brief', time: now() - 26 * 3600_000, seconds: 38, model: 'local/qwen2.5-1.5b-instruct-q4_k_m', where: 'local',
        text: '**Weather:** 9 °C and cloudy, light rain after 3 pm. Take a jacket and an umbrella.\n\n**News:**\n- Markets steady ahead of central bank meeting\n- New climate agreement signed by 40 countries\n- Rail strike called off\n\n**Email:** Your landlord asked about the boiler visit; reply today.\n\n**Phone:** All services running, battery 82%, 94 GB free.',
        delivery: {speak: 'sent', ntfy: 'sent'}},
      {id: String(now() - 3 * DAY), routine: 'm8k2q2', name: 'Inbox skim', time: now() - 3 * DAY, seconds: 4, error: 'IMAP login failed: authentication failed'},
    ] : [],
    wol: self ? [
      {id: 'a1b2c3d4e5f6', name: 'Gaming PC', mac: '3c:7c:3f:12:34:56', host: '192.168.1.40', broadcast: ''},
      {id: 'b2c3d4e5f6a1', name: 'NAS', mac: '00:11:32:aa:bb:cc', host: '192.168.1.10', broadcast: '192.168.1.255'},
      {id: 'c3d4e5f6a1b2', name: 'Office workstation', mac: 'd8:bb:c1:01:02:03', host: '', broadcast: ''},
    ] : [],
    network: {enabled: self, installing: false, jobs: {}, discovery: {running: false, devices: [], started: 0}, serverUntil: 0},
    camera: {
      cameras: [
        {id: '0', name: 'Back camera (0)', flash: true, rotation: 90, front: false},
        {id: '1', name: 'Front camera (1)', flash: false, rotation: 270, front: true},
      ],
      settings: {},
      quotaMb: 4096, armed: true, busy: false, recording: false, selected: null, torch: null, live: null,
      monitor: {id: null, recording: false}, error: null, frame: 0,
      mic: {running: false, recording: false, error: null, startedAt: 0},
      files: self ? [
        {name: `${now() - 2 * 3600_000}-${crypto.randomUUID()}.jpg`, bytes: 412_331},
        {name: `${now() - 20 * 3600_000}-${crypto.randomUUID()}.mp4`, bytes: 18_220_114},
        {name: `${now() - 30 * 3600_000}-${crypto.randomUUID()}.wav`, bytes: 1_920_044},
      ] : [{name: `${now() - 5 * 3600_000}-${crypto.randomUUID()}.jpg`, bytes: 388_101}],
    },
  };
  for (const c of p.camera.cameras) p.camera.settings[c.id] = {resolution: 480, fps: 5, rotation: 0, mode: 'motion', sensitivity: 10, quietSeconds: 10, clipSeconds: 60};
  // Something to look at in "keeps crashing" styles.
  if (self) p.svc.homeassistant = {state: 'backoff', restarts: 4};
  if (self) p.svc['deploy-my-blog'] = {state: 'running', restarts: 1};
  return p;
}

// ---- Simulated background work ----------------------------------------------------------------
/** Runs a fake job (the Modules/Deployments log card); returns an error message if one runs already. */
function startJob(p, title, lines, {stepMs = 450, fail = null, onDone} = {}) {
  if (p.job.running) return 'another install is running';
  p.job = {title, running: true, error: null, log: [], progress: null};
  const job = p.job;
  let i = 0;
  const t = setInterval(() => {
    if (i < lines.length) { job.log.push(lines[i]); job.progress = jobProgress(title, lines[i++]); return; }
    clearInterval(t);
    job.running = false;
    job.progress = null;
    if (fail) { job.error = fail; job.log.push('error: ' + fail); }
    else onDone?.();
  }, stepMs);
  return null;
}
/**
 * What GET /api/job's `progress` would say while [line] is the newest output: the percentage lines of a download are
 * bytes of a 31.0 MB image (the phone reports real byte counts); any other step has none (the page shows an
 * indeterminate bar). Shape: JobProgressCore.Progress.toJson.
 */
const MOCK_DOWNLOAD_BYTES = 32505856;
function jobProgress(title, line) {
  const m = /^\s*(\d+)% /.exec(line);
  if (!m) return null;
  const pct = Number(m[1]), name = String(title).replace(/^(Installing|Updating|Removing|Clearing|Moving)\s+/, '');
  return {phase: 'download', subject: name, unit: 'bytes', done: Math.floor(MOCK_DOWNLOAD_BYTES * pct / 100), total: MOCK_DOWNLOAD_BYTES, percent: pct};
}
const installLines = title => { const name = String(title).replace(/^(Installing|Updating|Removing|Clearing|Moving)\s+/, ''); return [`==> ${/^Removing/.test(title) ? 'Removing' : 'Installing'} ${name}`, 'Alpine: up to date', 'fetch https://dl-cdn.alpinelinux.org/alpine/v3.21/main/aarch64/APKINDEX.tar.gz',
  `Downloading ${name}…`, '  12% ━━━━━━━━━━━━━━━━━━', '  47% ━━━━━━━━━━━━━━━━━━', '  83% ━━━━━━━━━━━━━━━━━━', ' 100% ━━━━━━━━━━━━━━━━━━',
  'Unpacking', 'Writing configuration', `Starting ${name}`, 'Done']; };

/** Service [name] is mid-halt and still visible until [stoppingUntil] expires. */
function isStopping(p, name) {
  const s = p.svc[name];
  return !!(s && s.stoppingUntil > now());
}

/** A service just (re)started: "starting" for a couple of seconds, then running. */
function bump(p, name, restart = false, startMs = 2500) {
  const s = p.svc[name] ||= {state: 'running', restarts: 0};
  s.stoppingUntil = 0;
  s.state = 'running'; s.startingUntil = now() + startMs;
  if (restart) s.restarts++;
}

/** A service was asked to stop: "stopping" while its process finishes exiting. */
function halt(p, name, ms = 1200) {
  const s = p.svc[name] ||= {state: 'running', restarts: 0};
  s.startingUntil = 0;
  s.stoppingUntil = now() + ms;
}

// ---- Views: the JSON shapes of the Kotlin handlers ---------------------------------------------
function sampleMetrics(p) {
  const m = p.metrics;
  m.cpu = clamp(m.cpu + rand(-3, 3.2) + (p.job.running ? 4 : 0), 0.3, p.job.running ? 85 : 45);
  m.cpuTemp = clamp(m.cpuTemp + rand(-0.6, 0.6) + (m.cpu - 15) * 0.02, 34, 58);
  m.batteryTemp = clamp(m.batteryTemp + rand(-0.15, 0.15), 29, 40);
  m.rx = Math.round(clamp(m.rx * rand(0.6, 1.5) + rand(-4000, 4000), 300, 4_500_000));
  m.tx = Math.round(clamp(m.tx * rand(0.6, 1.5) + rand(-1500, 1500), 120, 1_200_000));
  if (Math.random() < 0.04) m.rx = Math.round(rand(800_000, 3_500_000)); // occasional burst
  const thermal = m.cpuTemp > 55 ? 'hot' : m.cpuTemp > 49 ? 'warm' : 'normal';
  return {cpu: round1(m.cpu), cores: m.cores, rxBps: m.rx, txBps: m.tx, cpuTemp: round1(m.cpuTemp), thermal};
}

function status(p) {
  const metrics = sampleMetrics(p);
  if (Math.random() < 0.05) p.battery = clamp(p.battery + (p.charging ? 1 : -1), 5, 100);
  return {
    model: p.model, android: p.android, battery: p.battery, batteryTemp: round1(p.metrics.batteryTemp), charging: p.charging,
    hot: metrics.thermal === 'hot', ramFreeMb: Math.round(p.ramTotalMb * rand(0.36, 0.4)), ramTotalMb: p.ramTotalMb,
    storageFreeMb: p.storageFreeMb, storageTotalMb: p.storageTotalMb, ips: p.ips, uptime: Math.floor((now() - p.bootAt) / 1000),
    running: true, version: p.version, metrics, node: {id: p.id, name: p.name},
  };
}

/** Supervisor daemons that would run with the current configuration. */
function serviceList(p) {
  const names = [];
  for (const c of CORE) if (p.core[c.id]) names.push(c.service);
  for (const a of p.apps) if (a.installed && a.enabled) names.push(...serviceNames(a.def, p));
  for (const dep of p.deploys) if (dep.commit) names.push('deploy-' + dep.id);
  if (p.ai.enabled && p.ai.localModel && p.ai.runtimeInstalled && !p.ai.benchmarking) names.push('ai-llama');
  return names;
}
function daemon(p, name) {
  const s = p.svc[name];
  if (s && s.stoppingUntil > now()) return {name, state: 'stopping', restarts: s.restarts};
  if (!serviceList(p).includes(name)) return null;
  const d = p.svc[name] ||= {state: 'running', restarts: 0};
  return {name, state: d.startingUntil > now() ? 'starting' : d.state, restarts: d.restarts};
}
const services = p => {
  const active = serviceList(p);
  const stopping = Object.keys(p.svc).filter(n => !active.includes(n) && isStopping(p, n));
  return [...active, ...stopping].map(n => daemon(p, n)).filter(Boolean);
};

const PAPER_VERSIONS = ['26.3', '26.2', '26.1.2', '1.21.11', '1.21.8', '1.21.4', '1.20.6', '1.20.4', '1.19.4', '1.18.2', '1.17.1'];

function paperJavaForVersion(v) {
  const parts = String(v).split('.').map(Number);
  if (parts[0] >= 26) return 25;
  if (parts[0] === 1 && (parts[1] > 20 || (parts[1] === 20 && (parts[2] || 0) >= 5))) return 21;
  return 17;
}

/** The optimization values each preset writes (MinecraftCore.presetValues). */
const MINECRAFT_PRESETS = {
  'low-ram': {viewDistance: 4, simulationDistance: 3, allowNether: false, networkCompressionThreshold: 512, gcProfile: 'low-ram-g1gc', entityDensity: 'reduced'},
  balanced: {viewDistance: 6, simulationDistance: 4, allowNether: true, networkCompressionThreshold: 256, gcProfile: 'default', entityDensity: 'default'},
};

/** Mirrors MinecraftCore.estimateLoad: the same numbers the dashboard meter uses. */
function minecraftLoad(m, lowRamPhone = true) {
  const memoryMb = m.memoryMb, viewDistance = m.viewDistance, simulationDistance = m.simulationDistance;
  const score = (viewDistance <= 3 ? 0 : viewDistance <= 5 ? 1 : viewDistance <= 7 ? 2 : 3)
    + (simulationDistance <= 3 ? 0 : simulationDistance <= 5 ? 1 : 2)
    + (m.entityDensity === 'minimal' ? 0 : m.entityDensity === 'reduced' ? 1 : 2)
    + (m.allowNether ? 1 : 0) + (m.players <= 5 ? 0 : m.players <= 12 ? 1 : 2)
    + (m.networkCompressionThreshold === -1 ? 1 : 0);
  const tips = [];
  if (lowRamPhone) {
    if (memoryMb > 1280) tips.push('memory');
    if (m.allowNether) tips.push('nether');
    if (viewDistance > 5) tips.push('viewDistance');
  }
  return {estimatedMb: memoryMb + 256, cpuTier: score >= 7 ? 'high' : score >= 4 ? 'medium' : 'low', tips};
}

/** The Paper server's settings, the plain MinecraftCore.State.toJson shape used by the modules poll. */
function minecraftState(p) {
  const m = p.minecraft;
  return {eula: m.eula, version: m.version, javaMajor: m.javaMajor, hasWorld: !!m.hasWorld,
    memoryMb: m.memoryMb, players: m.players, onlineMode: m.onlineMode,
    motd: m.motd || null, memoryMin: 512, memoryMax: 2048,
    performanceProfile: m.performanceProfile, viewDistance: m.viewDistance, simulationDistance: m.simulationDistance,
    allowNether: m.allowNether, networkCompressionThreshold: m.networkCompressionThreshold,
    gcProfile: m.gcProfile, entityDensity: m.entityDensity,
    resourcePack: m.resourcePack || null, resourcePackSha1: m.resourcePackSha1 || null,
    requireResourcePack: !!m.requireResourcePack, resourcePackPrompt: m.resourcePackPrompt || null};
}

/** GET /api/modules/minecraft/server: the state plus the load estimate and the plugins. */
function minecraftServer(p) {
  return {...minecraftState(p), lowRamPhone: true, load: minecraftLoad(p.minecraft, true),
    plugins: (p.minecraft.plugins || []).map(pl => ({...pl}))};
}

function minecraftVersions(p) {
  const m = p.minecraft;
  const currentVersion = m.version ? String(m.version).split('-')[0] : null;
  return {current: m.version || null, currentVersion, javaMajor: m.javaMajor, hasWorld: !!m.hasWorld, versions: PAPER_VERSIONS};
}

function openmausbotJson(p) {
  const omb = p.openmausbot || {pairedCount: 0, code: null, expiresAt: null, url: null};
  const t = now();
  const active = omb.code && omb.expiresAt && omb.expiresAt > t;
  return {
    pairedCount: omb.pairedCount,
    needsPair: omb.pairedCount === 0,
    ...(active ? {code: omb.code, expiresAt: omb.expiresAt, remainingSec: Math.floor((omb.expiresAt - t) / 1000), ...(omb.url ? {url: omb.url} : {})} : {}),
  };
}

function engramCloudJson(p) {
  const ec = p.engramCloud || {enabled: false, allowedProjects: 'test-sync', localAutosync: false};
  const enabled = !!ec.enabled;
  const tailscaleOn = enabled && (p.tailscale.appRoutes || {})['gentle-engram-cloud'] === 'tailnet';
  const tsDns = tailscaleOn && p.core.tailscale && !p.tailscale.loggedOut ? `${p.tailscale.hostname}.tail1234.ts.net` : null;
  const shared = sharedPostgres(p);
  const sharedInstalled = (p?.apps || []).some(a => a.def.id === 'postgresql' && a.installed);
  const pg = daemon(p, shared ? 'postgresql-server' : 'gentle-engram-postgres');
  const cl = daemon(p, 'gentle-engram-cloud');
  return {
    enabled,
    tailscaleOn,
    ...(tsDns ? {tailscaleUrl: `https://${tsDns}:18080`, dashboardUrl: `https://${tsDns}:18080/dashboard`} : {}),
    localUrl: 'http://127.0.0.1:18080',
    allowedProjects: ec.allowedProjects || 'test-sync',
    localAutosync: enabled && !!ec.localAutosync,
    // Paused and uninstalled are different answers: pausing keeps the data, uninstalling removed the
    // server it lived in (EngramCloud.status distinguishes them the same way).
    postgresState: shared && !sharedInstalled ? 'uninstalled' : pg ? pg.state : 'stopped',
    cloudState: cl ? cl.state : 'stopped',
    port: 18080,
    hasCredentials: Boolean(ec.cloudToken && ec.adminToken),
    sharedPostgres: shared,
  };
}

function engramCloudCredentials(p) {
  const ec = p.engramCloud = {enabled: false, allowedProjects: 'test-sync', localAutosync: false, enrolled: [], ...(p.engramCloud || {})};
  if (!ec.cloudToken) ec.cloudToken = hex(32);
  if (!ec.adminToken) ec.adminToken = hex(32);
  const tailscaleOn = (p.tailscale.appRoutes || {})['gentle-engram-cloud'] === 'tailnet';
  const tsDns = tailscaleOn && p.core.tailscale && !p.tailscale.loggedOut ? `${p.tailscale.hostname}.tail1234.ts.net` : null;
  const tsUrl = tsDns ? `https://${tsDns}:18080` : null;
  const serverUrl = tsUrl || 'http://127.0.0.1:18080';
  const allowedProjects = ec.allowedProjects || 'test-sync';
  const sampleProject = allowedProjects === '*' ? 'test-sync' : (allowedProjects.split(',')[0] || 'test-sync');
  return {
    serverUrl,
    dashboardUrl: `${serverUrl}/dashboard`,
    localUrl: 'http://127.0.0.1:18080',
    ...(tsUrl ? {tailscaleUrl: tsUrl} : {}),
    cloudToken: ec.cloudToken,
    adminToken: ec.adminToken,
    allowedProjects,
    sampleProject,
    cliSetup: `engram cloud config --server '${serverUrl}'\nexport ENGRAM_CLOUD_TOKEN='${ec.cloudToken}'\nengram cloud enroll '${sampleProject}'`,
    mcpEnvSnippet: JSON.stringify({ENGRAM_CLOUD_SERVER: serverUrl, ENGRAM_CLOUD_TOKEN: ec.cloudToken, ENGRAM_CLOUD_AUTOSYNC: '1'}, null, 2),
  };
}

function t3codeJson(p) {
  const t3 = p.t3code || {linked: false, desired: false, revoked: false};
  const t = now();
  const activePair = t3.pairToken && t3.pairExpiresAt && t3.pairExpiresAt > t;
  const tailscaleOn = (p.tailscale.appRoutes || {}).t3code === 'tailnet';
  const tsDns = tailscaleOn && p.core.tailscale && !p.tailscale.loggedOut ? `${p.tailscale.hostname}.tail1234.ts.net` : null;
  return {
    linked: !!t3.linked,
    desired: !!t3.desired,
    revoked: !!t3.revoked,
    publishAgentActivity: !!t3.publishAgentActivity,
    tailscaleOn,
    pushOn: !!t3.publishAuthUrl || !!t3.linked && t3.linkMode === 'publish_only' && !!t3.publishAgentActivity,
    connectOn: !!t3.linked && t3.linkMode !== 'publish_only' || ['pending', 'approved'].includes(t3.requestStatus),
    agentToolsOn: !!t3.agentToolsOn,
    ...(t3.agentToolsState ? {agentToolsState: t3.agentToolsState} : {}),
    ...(t3.agentToolsError ? {agentToolsError: t3.agentToolsError} : {}),
    ...(t3.linkMode ? {linkMode: t3.linkMode} : {}),
    ...(tsDns ? {tailscaleUrl: `https://${tsDns}:3773`} : {}),
    ...(t3.relayUrl ? {relayUrl: t3.relayUrl} : {}),
    ...(t3.publishAuthUrl ? {publishAuthUrl: t3.publishAuthUrl} : {}),
    ...(t3.publishAuthCode ? {publishAuthCode: t3.publishAuthCode} : {}),
    ...(t3.requestStatus ? {requestStatus: t3.requestStatus} : {}),
    ...(t3.requestCode ? {requestCode: t3.requestCode} : {}),
    ...(t3.requestFor ? {requestFor: t3.requestFor} : {}),
    ...(t3.requestExpiresAt ? {requestExpiresAt: t3.requestExpiresAt} : {}),
    ...(activePair ? {pairToken: t3.pairToken, pairExpiresAt: t3.pairExpiresAt, pairRemainingSec: Math.floor((t3.pairExpiresAt - t) / 1000), ...(t3.pairUrl ? {pairUrl: t3.pairUrl} : {})} : {}),
  };
}
function tailscaleJson(p) {
  const t = p.tailscale;
  return {enabled: p.core.tailscale, hostname: t.hostname, loginServer: t.loginServer || '', hasAuthKey: t.hasAuthKey, exitNode: t.exitNode, routes: t.routes, tags: t.tags,
    serve: t.serve, appRoutes: {...(t.appRoutes || {})}, proxy: t.proxy, proxyPort: 1055,
    status: !p.core.tailscale ? {state: 'Stopped'} : t.loggedOut
      ? {error: null, ...(t.vpnConflict ? {vpnConflict: {address: '100.90.80.70', key: 'conflictLoggedOut'}} : {}), state: 'NeedsLogin', authUrl: 'https://login.tailscale.com/a/1a2b3c4d5e6f', ips: [], dnsName: '', tailnet: '', peers: 0, peersOnline: 0, version: '1.90.4'}
      : {error: null, state: 'Running', authUrl: '', ips: ['100.101.102.103', 'fd7a:115c:a1e0::6a01:6667'], dnsName: `${t.hostname}.tail1234.ts.net.`.replace(/\.$/, ''),
        ...(t.vpnConflict ? {vpnConflict: {address: '100.90.80.70', key: 'conflictLoggedIn'}} : {}),
        tailnet: 'you@example.com', peers: 5, peersOnline: 3, version: '1.90.4', ...(t.serve !== 'off' ? {serveUrl: `https://${t.hostname}.tail1234.ts.net`} : {}),
        ...tailscaleServeRoutes(p)}};
}

/** Public Funnel listen ports the tailnet allows, in the order Homedroid prefers them. */
const FUNNEL_PORTS = [8443, 10000];

/**
 * The Serve/Funnel routes TailscaleServeCore would apply for this phone: every saved app route
 * on an installed app, a tailnet route on the app's own port, a Funnel route on 8443 or 10000.
 * Funnel ports are handed out by app id, so an unchanged set keeps its addresses.
 */
function tailscaleServeRoutes(p) {
  const saved = p.tailscale.appRoutes || {};
  const geCloud = p.engramCloud?.enabled && p.apps.some(a => a.installed && a.def.id === 'gentle-engram') && saved['gentle-engram-cloud'] === 'tailnet';
  const wanted = [
    ...p.apps.filter(a => a.installed && a.def.port > 0 && ['tailnet', 'funnel'].includes(saved[a.def.id]))
      .map(a => ({app: a.def.id, mode: saved[a.def.id], port: a.def.port})),
    ...(geCloud ? [{app: 'gentle-engram-cloud', mode: 'tailnet', port: 18080}] : []),
  ].sort((x, y) => x.app.localeCompare(y.app));
  const taken = new Set([443, ...wanted.filter(r => r.mode === 'tailnet').map(r => r.port)]);
  const routes = wanted.map(r => {
    if (r.mode !== 'funnel') return {...r, listen: r.port};
    const listen = FUNNEL_PORTS.find(port => !taken.has(port));
    if (listen) taken.add(listen);
    return {...r, listen: listen || r.port};
  });
  return {routes, serveWarnings: tailscaleRouteConflicts(p.tailscale, routes)};
}

/** Warnings for listen ports two routes share, as TailscaleServeCore.conflicts phrases them. */
function tailscaleRouteConflicts(t, routes) {
  const byListen = new Map();
  for (const r of routes) byListen.set(r.listen, [...(byListen.get(r.listen) || []), r.app]);
  return [...byListen.keys()].sort((a, b) => a - b)
    .filter(port => byListen.get(port).length > 1)
    .map(port => `${byListen.get(port).join(', ')} both use port ${port}`);
}

/**
 * The saved routes a settings save would produce from {appId: mode}: unknown apps and "off" are
 * dropped, and every public route takes the first free Funnel port. Returns {routes, error}.
 */
function saveAppRoutes(p, body) {
  const known = new Map(p.apps.filter(a => a.installed && a.def.port > 0).map(a => [a.def.id, a.def]));
  const geCloudOn = p.engramCloud?.enabled && known.has('gentle-engram');
  if (geCloudOn && body && body['gentle-engram-cloud'] === 'funnel') {
    return {routes: null, error: 'Engram Cloud can only be published inside your tailnet'};
  }
  const next = {};
  for (const [app, mode] of Object.entries(body || {})) {
    if (app === 'gentle-engram-cloud' && geCloudOn && mode === 'tailnet') next[app] = 'tailnet';
    else if (['tailnet', 'funnel'].includes(mode) && known.has(app)) next[app] = mode;
  }
  if (geCloudOn && !(body && Object.prototype.hasOwnProperty.call(body, 'gentle-engram-cloud')) && (p.tailscale.appRoutes || {})['gentle-engram-cloud'] === 'tailnet') {
    next['gentle-engram-cloud'] = 'tailnet';
  }
  if (Object.values(next).filter(mode => mode === 'funnel').length > FUNNEL_PORTS.length) {
    return {routes: null, error: 'Only two public app routes fit (ports 8443 and 10000)'};
  }
  return {routes: next, error: null};
}

function modules(p) {
  const core = CORE.map(c => {
    const d = daemon(p, c.service);
    const o = {id: c.id, name: c.name, description: c.description, port: c.id === 'ssh' ? p.sshPort : c.port, kind: 'core', installed: true, enabled: p.core[c.id]};
    if (c.id === 'tailscale') o.tailscale = tailscaleJson(p);
    return d ? {...o, state: d.state, restarts: d.restarts} : {...o, state: 'stopped'};
  });
  core.push({id: 'camera', name: 'IPCam', description: 'Remote photos, video, flash, microphone and speaker announcements. Enable access in the phone app.',
    port: 0, kind: 'core', installed: true, enabled: p.cameraEnabled, state: p.cameraEnabled ? 'ready' : 'needs phone setup'});
  core.push({id: 'ai', name: 'AI', description: 'Chat and an OpenAI-compatible API for your other apps, with models on this phone or cloud services you connect.',
    port: 8090, kind: 'core', installed: true, enabled: p.ai.enabled, state: p.ai.enabled ? 'running' : 'stopped'});
  core.push({id: 'wol', name: 'Wake on LAN', description: 'Wake computers at home from anywhere: the phone sends the magic packet on your network.',
    port: 0, kind: 'core', installed: true, enabled: p.wolEnabled, state: p.wolEnabled ? 'ready' : 'stopped'});
  core.push({id: 'ir', name: 'IR blaster', description: "Send infrared codes from this phone's own emitter, for example from Home Assistant automations. Only on phones with an IR emitter.",
    port: 0, kind: 'core', installed: true, enabled: p.ir.enabled && p.ir.available, available: p.ir.available,
    state: !p.ir.available ? 'no IR emitter' : p.ir.enabled ? 'ready' : 'stopped'});
  core.push({id: 'battery', name: 'Battery guard', description: 'For a phone that stays plugged in: switches a smart plug so the battery stays between two levels instead of sitting at 100%.',
    port: 0, kind: 'core', installed: true, enabled: p.batteryGuard.enabled, state: p.batteryGuard.enabled ? 'ready' : 'stopped'});
  core.push({id: 'solver', name: 'Cloudflare solver', description: "Passes Cloudflare's browser checks for Prowlarr with this phone's own WebView, so indexers behind them work. A FlareSolverr stand-in that only this phone can reach; Prowlarr and its indexers are connected to it for you.",
    port: 0, kind: 'core', installed: true, enabled: p.solverEnabled, state: p.solverEnabled ? 'running' : 'stopped'});
  core.push({id: 'network', name: 'Network tools', description: 'Phone network, device discovery, DNS, TCP scans and speed tests.',
    port: 0, kind: 'core', installed: true, enabled: p.network.enabled, state: p.network.installing ? 'installing' : p.network.enabled ? 'ready' : 'stopped'});
  const apps = p.apps.map(a => {
    const def = a.def;
    const shared = def.storage?.shared ? p.apps.filter(x => x !== a && x.installed && x.def.storage?.shared === def.storage.shared).map(x => x.def.name) : [];
    const o = {id: def.id, name: def.name, description: def.description, port: def.port, openable: def.openable !== false, size: def.size || '', kind: 'app',
      installed: a.installed, enabled: a.enabled, panicStop: !!a.panicStop, hasConnection: a.installed && !!def.connection, storageLabel: def.storage?.label ?? null, storageDir: a.storageDir, sharedWith: shared,
      custom: !!def.custom};
    if (def.custom) o.image = def.images?.server || '';
    o.setupNotice = a.installed && !!def.setupNotice && !a.setupNoticeDismissed;
    o.startAfterCatalog = def.after || [];
    o.startAfterUser = a.startAfter || [];
    if (a.installed) o.update = a.update || {status: 'unknown', installedVersion: null, availableVersion: null, error: null, checkedAt: Math.floor(now() / 1000)};
    if (a.installed && a.enabled && def.authSetup && a.loginPending) {
      o.loginSetup = {pending: true, localOnly: true};
      o.notice = a.notice || 'First-run setup required — port 13378 stays closed until you set up the admin login in Homedroid.';
    } else if (a.installed && a.enabled && a.notice) {
      o.notice = a.notice;
    }
    // Generated logins are masked in polled status (like Dashboard.modules()); GET /api/modules/<id>/notice has the real text.
    if (a.installed && a.enabled && LOGIN_NOTICES[def.id]) { o.notice = loginNotice(def.id, true); o.hasLoginNotice = true; }
    if (a.installed && a.enabled && def.id === 'vaultwarden') o.notice = 'HTTPS required (Cloudflare Tunnel or Tailscale). See Web dashboard → Modules → Vaultwarden → Setup guide; admin token: /var/lib/vaultwarden/.admin-token. New installs have sign-up off: open /admin and invite your own email to create the first account';
    if (a.installed && def.id === 'minecraft') {
      o.server = minecraftState(p);
      if (a.enabled && !p.minecraft.eula) o.notice = 'The Minecraft EULA has to be accepted before the server can start. Accept it from this card, or set eula=true in the Minecraft folder under Files.';
    }
    if (a.installed && def.id === 'gentle-shell') {
      const tsDns = p.core.tailscale && !p.tailscale.loggedOut
        ? `${p.tailscale.hostname}.tail1234.ts.net`
        : null;
      o.gentleShellServer = !!p.gentleShellServer;
      o.gentleShellPhoneAccess = !!p.gentleShellPhoneAccess;
      o.gentleShellServerRunning = !!(a.enabled && p.gentleShellServer);
      o.gentleShellSshTarget = tsDns ? `ssh://root@${tsDns}:2222` : null;
      o.gentleShellPhoneUrl = p.gentleShellPhoneAccess && tsDns ? `https://${tsDns}:8443` : null;
      o.gentleShellHasKeys = Boolean(p.ssh && Array.isArray(p.ssh.keys) && p.ssh.keys.length > 0);
      o.gentleShellPublicKey = 'ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMockKey homedroid-gentle-shell';
    }
    if (a.installed && def.id === 'gentle-engram') {
      o.engramCloud = engramCloudJson(p);
    }
    if (a.installed && def.gate) o.gate = {enabled: !a.gateOff, ungated: false};
    o.services = serviceNames(def, p);
    if (a.installed && a.enabled && def.id === 'minecraft' && !p.minecraft.eula) {
      // The run script exits on the EULA gate, so the supervisor reports a crash loop.
      return {...o, state: 'backoff', restarts: 3};
    }
    const ds = o.services.map(n => daemon(p, n));
    if (ds.every(x => !x)) return {...o, state: 'stopped'};
    if (ds.some(x => !x || x.state === 'stopping')) {
      return {...o, state: 'stopping', restarts: ds.filter(Boolean).reduce((s, x) => s + x.restarts, 0)};
    }
    const order = ['running', 'starting', 'backoff'];
    const worst = ds.reduce((w, x) => order.indexOf(x.state) > order.indexOf(w.state) ? x : w);
    const out = {...o, state: worst.state, restarts: ds.reduce((s, x) => s + x.restarts, 0)};
    if (a.installed && a.enabled && def.id === 'openmausbot' && out.state === 'running') {
      out.openmausbot = openmausbotJson(p);
    }
    if (a.installed && a.enabled && def.id === 't3code' && out.state === 'running') {
      out.t3code = t3codeJson(p);
    }
    return out;
  });
  // Typical memory and CPU use, as Dashboard.kt adds it from assets/resources.json.
  const res = JSON.parse(fs.readFileSync(path.join(ASSETS, 'resources.json'), 'utf8'));
  for (const m of [...core, ...apps]) if (res[m.id]) m.resources = res[m.id];
  return {core, apps, job: job(p), updateChecking: !!p.updateChecking, alpineMigration: alpineMigration(p)};
}
/** As AlpineBranchCore.bigJumps: the big package jumps worth naming, for installed modules only. */
function alpineJumps(ids) {
  const out = [];
  if (ids.includes('jellyfin')) out.push('jellyfin');
  if (ids.includes('adguard')) out.push('adguard');
  if (ids.includes('jellyfin') || ids.includes('homeassistant')) out.push('ffmpeg');
  return out;
}
/** As Dashboard.alpineMigrationJson: a phone whose Alpine is still on 3.24 until its first apk update. */
function alpineMigration(p) {
  const pending = !!p.alpineMigrationPending;
  const installed = p.apps.filter(a => a.installed);
  return {pending, from: pending ? '3.24' : null, to: '3.25',
    apkApps: pending ? installed.filter(a => a.def.update?.kind === 'apk').map(a => a.def.id) : [],
    jumps: pending ? alpineJumps(installed.map(a => a.def.id)) : []};
}
const ALPINE_REFUSED = 'This update moves Alpine Linux to 3.25 and upgrades every installed Alpine package (Jellyfin, AdGuard Home and ffmpeg can jump major versions). Back up first, then confirm the update.';
const job = p => ({title: p.job.title, running: p.job.running, error: p.job.error, progress: p.job.running ? p.job.progress ?? null : null, log: p.job.log.slice(-200)});

/** The diagnostics report as DiagnosticsCore.format lays it out; synthetic, and redacted the way the phone's report is. */
function diagnostics(p, stamp = new Date()) {
  const iso = stamp.toISOString().replace(/\.\d+Z$/, 'Z'), mb = n => `${Math.round(n)} MB`;
  const up = Math.floor((now() - p.bootAt) / 1000), d = Math.floor(up / 86400), h = Math.floor(up % 86400 / 3600), m = Math.floor(up % 3600 / 60);
  const lines = [
    'Homedroid diagnostics', `Generated: ${iso}`, 'Passwords, keys, tokens, public IP addresses, emails and device IDs are removed from the logs. Read the report before you share it.', '',
    '== App ==', `Version: ${p.version} (11000)`, '',
    '== Device ==', `Model: ${p.model}`, `Android: ${p.android} (SDK 34)`, 'ABI: arm64-v8a, armeabi-v7a, armeabi',
    `RAM: ${mb(p.ramTotalMb * 0.38)} free of ${mb(p.ramTotalMb)}`, `Storage: ${mb(p.storageFreeMb)} free of ${mb(p.storageTotalMb)}`,
    `Battery: ${p.battery}%, ${p.charging ? 'charging' : 'not charging'}, ${Number(p.metrics.batteryTemp).toFixed(1)} C`, '',
    '== Server ==', 'Running: yes', `Uptime: ${d ? `${d}d ` : ''}${d || h ? `${h}h ` : ''}${m}m`, `Logs: ${p.memoryOnlyLogs ? 'memory only' : 'saved to storage'}`, '',
    '== Modules ==',
  ];
  const installed = p.apps.filter(a => a.installed);
  if (!installed.length) lines.push('(none installed)');
  for (const a of installed) {
    const dm = daemon(p, serviceNames(a.def)[0]);
    lines.push(`${a.def.id}: ${dm ? dm.state : 'stopped'}${a.update ? `, update: ${a.update.status}` : ''}`);
  }
  lines.push('', '== Job ==', `Title: ${p.job.title || '(none)'}`, `Running: ${p.job.running ? 'yes' : 'no'}`, `Error: ${p.job.error || '(none)'}`, 'Log:');
  const jobLog = p.job.log.slice(-100);
  (jobLog.length ? jobLog : ['(no output)']).forEach(l => lines.push('  ' + l));
  lines.push('', '== Services ==');
  const names = serviceList(p);
  if (!names.length) lines.push('(none running)');
  for (const n of names) {
    const dm = daemon(p, n);
    lines.push(`-- ${n}: ${dm.state}, ${dm.restarts} restarts --`);
    (logs(p, n)?.lines.slice(-60) || ['(no output)']).forEach(l => lines.push('  ' + l));
  }
  lines.push('', '== Cloudflare solver log ==', '  (no output)');
  return lines.join('\n') + '\n';
}

function deployJson(p, x, withState = true) {
  const dmn = daemon(p, 'deploy-' + x.id);
  const o = {id: x.id, name: x.name, repo: (x.repo || '').replace(/:\/\/[^@/]+@/, '://***@'), branch: x.branch, port: x.port, runtime: x.runtime, build: x.build,
    start: x.start, env: Object.fromEntries(Object.keys(x.env).map(k => [k, '***'])), autoDeploy: x.autoDeploy,
    source: x.source || 'git', replicated: !!x.replicated, replica: !!x.replica, balanced: x.balanced || null, pipeline: x.pipeline || [],
    hasToken: !!x.token, hasWebhookSecret: !!x.webhookSecret,
    hooks: {deploy: `/hooks/deploy/${x.id}`, artifact: `/hooks/deploy/${x.id}/artifact`, github: `/hooks/github/${x.id}`},
    state: dmn?.state || 'stopped', restarts: dmn?.restarts || 0};
  return withState ? {...o, commit: x.commit, detected: x.detected, error: x.error} : o;
}
const deploys = p => p.deploys.map(x => deployJson(p, x));

const settings = p => ({autostart: p.autostart, memoryOnlyLogs: p.memoryOnlyLogs, cameraEnabled: p.cameraEnabled, wolEnabled: p.wolEnabled, irEnabled: p.ir.enabled && p.ir.available, dashboardPort: 8800, sshPort: p.sshPort, appsDns: p.appsDns, webPort: 8080, viewerPasswordSet: Boolean(p.viewerPassword)});

const LOG_LINES = {
  sshd: () => pick(['Accepted publickey for u0_a312 from 192.168.1.23', 'session opened', 'sftp subsystem started', 'Connection closed by 192.168.1.23']),
  caddy: () => `{"level":"info","ts":${(now() / 1000).toFixed(3)},"logger":"http.log.access","msg":"handled request","request":{"method":"GET","uri":"${pick(['/', '/style.css', '/img/logo.svg'])}"},"status":200}`,
  tailscaled: () => pick(['magicsock: endpoints changed', 'wgengine: Reconfig: configuring router', 'netmap: peers=5', 'health(warnable=network-status): ok']),
  jellyfin: () => `[${stamp()}] [INF] ${pick(['Playback started: Sintel (2010)', 'Library scan finished in 00:00:04', 'Transcoding with h264_mediacodec'])}`,
  qbittorrent: () => `(N) ${stamp()} - ${pick(['Torrent finished: ubuntu-24.04-desktop-amd64.iso', 'Successfully listening on IP: 0.0.0.0, port: 6881', 'UPnP/NAT-PMP support: ON'])}`,
  homeassistant: () => pick(['ERROR (MainThread) [homeassistant.setup] Setup failed for bluetooth: Unable to set up dependencies', 'Traceback (most recent call last):', 'exit status 1; restarting in 30 s']),
  adguard: () => `${stamp()} [info] ${pick(['dnsproxy: starting', 'blocked doubleclick.net for 192.168.1.23', 'filter list updated: 142,331 rules'])}`,
  syncthing: () => `${stamp()} INF ${pick(['GUI and API listening (address="[::]:8384")', 'TCP listener starting (address="[::]:22000")', 'Completed initial scan of sendreceive folder "Notes"'])}`,
  vaultwarden: () => `[${stamp()}][vaultwarden::api::core][INFO] ${pick(['Rocket has launched from http://127.0.0.1:8000', 'POST /identity/connect/token => 200 OK', 'GET /api/sync => 200 OK'])}`,
  'ai-llama': () => pick(['srv  update_slots: all slots are idle', 'slot launch_slot_: id 0 | task 41 | processing task', 'prompt eval time = 812.11 ms / 211 tokens', 'eval time = 4120.07 ms / 72 tokens (17.47 tokens per second)']),
};
function logs(p, name) {
  if (!serviceList(p).includes(name)) return null;
  const l = p.logs[name] ||= {lines: [], at: now() - 60_000};
  const gen = LOG_LINES[name] || (() => name.startsWith('deploy-') ? pick(['GET / 200 3ms', 'GET /api/health 200 1ms', 'listening on :' + (p.deploys.find(x => 'deploy-' + x.id === name)?.port || 3000)]) : `${name}: ${pick(['ok', 'heartbeat', 'listening'])}`);
  if (!l.lines.length) for (let i = 0; i < 25; i++) l.lines.push(gen());
  while (l.at < now() - 3000) { l.at += rand(2000, 6000); l.lines.push(gen()); }
  l.lines = l.lines.slice(-200);
  return {name, lines: l.lines};
}

function aiModels(p) {
  const out = [];
  if (p.ai.localModel && p.ai.files.some(x => x.file === p.ai.localModel)) {
    const a = aiAlias(p.ai.localModel);
    out.push({id: 'local/' + a, name: a, local: true, label: 'On this phone'});
  }
  for (const pr of p.ai.providers) for (const m of pr.models) out.push({id: `${pr.id}/${m}`, name: m, local: false, label: pr.name});
  return out;
}
function aiJson(p) {
  const a = p.ai, ram = p.ramTotalMb, free = 98_311_221_248;
  const localState = !a.localModel ? 'none' : a.benchmarking ? 'benchmarking' : !a.enabled || !a.runtimeInstalled ? 'stopped'
    : a.loadingUntil > now() ? 'loading' : 'ready';
  const speed = a.benchmark ? Math.max(a.benchmark.cpu?.tg || 0, a.benchmark.gpu?.tg || 0) : null;
  let recommended = null;
  const cat = AI_CATALOG.map(m => {
    const fit = m.bytes > free ? 'no-space' : m.ramMb < ram * 0.55 ? 'fits' : m.ramMb < ram * 0.75 ? 'tight' : 'too-big';
    const wps = speed ? round1(speed * 1117320736 / m.bytes * 0.75) : null;
    return {id: m.id, name: m.name, bytes: m.bytes, ramMb: m.ramMb, note: m.note, file: m.file, downloaded: a.files.some(x => x.file === m.file),
      fit, recommended: false, reason: fit === 'fits' ? (wps ? `about ${wps.toFixed(1)} words/s on this phone` : 'fits in memory') : fit === 'tight' ? 'leaves little memory for other apps' : 'needs more memory than this phone has',
      wordsPerSecond: wps};
  });
  recommended = cat.filter(c => c.fit === 'fits' && (c.wordsPerSecond ?? 10) >= 8).sort((x, y) => y.bytes - x.bytes)[0];
  if (recommended) { recommended.recommended = true; recommended.reason = 'The best model this phone runs comfortably and quickly enough'; }
  return {
    enabled: a.enabled, running: a.enabled, port: 8090, key: a.key, ips: p.ips, ramTotalMb: ram, cores: p.metrics.cores,
    localSupported: a.localSupported, localUnsupported: a.localUnsupported, runtimeInstalled: a.runtimeInstalled, runtimeOutdated: a.runtimeOutdated, runtimeBytes: a.runtimeBytes,
    runtimeAbi: 'arm64-v8a', device: a.device, devices: a.runtimeInstalled ? a.devices : [], benchmark: a.benchmark,
    localModel: a.localModel, localState, localError: localState === 'loading' ? 'Loading model' : null,
    contextSize: a.contextSize, threads: a.threads, effectiveThreads: a.threads || 4, fallback: a.fallback,
    modelsDir: a.modelsDir, modelsFree: free,
    modelsDirs: [{path: null, label: 'Inside the app'}, {path: '/storage/7A1B-22F0/Android/data/dev.homedroid/files/models', label: 'SD card'}],
    files: a.files, catalog: cat, download: a.download, providers: a.providers, models: aiModels(p),
  };
}

// Mirrors BriefingOptions in RoutinesCore.kt: a routine without options behaves as before.
const BRIEFING_DEFAULTS = {maxArticles: 12, maxChars: 400, skipIntermediate: false, systemPrompt: '', intermediatePrompt: '', timeoutSec: 0};
const BRIEFING_DEFAULTS_INFO = {maxArticles: 12, maxChars: 400, maxPrompt: 4000,
  systemPrompt: 'You write short personal briefings from the material given. Use only that material and say when something is missing. Write plain text: short paragraphs or bullet points, no tables.',
  intermediatePrompt: 'You condense source material for a personal briefing. Keep names, numbers and dates. Use only what is given.'};
/** Validates briefing options like BriefingOptions.from; returns {options} or {error}. */
function briefingOptions(o) {
  if (o == null) return {options: {...BRIEFING_DEFAULTS}};
  const int = (k, msg, ok) => { if (o[k] == null || o[k] === '') return BRIEFING_DEFAULTS[k]; const v = typeof o[k] === 'number' ? o[k] : Number(String(o[k]).trim()); if (!Number.isInteger(v) || !ok(v)) throw new Error(msg); return v; };
  const prompt = (k, label) => { const v = String(o[k] ?? '').trim(); if (v.length > 4000) throw new Error(`${label} can be up to 4000 characters`); if (/[\u0000-\u0008\u000b\u000c\u000e-\u001f]/.test(v)) throw new Error(`${label} has invalid characters`); return v; };
  try {
    return {options: {maxArticles: int('maxArticles', 'Use 1 to 50 articles per feed', v => v >= 1 && v <= 50), maxChars: int('maxChars', 'Use 200 to 20000 characters per article', v => v >= 200 && v <= 20000),
      skipIntermediate: o.skipIntermediate === true, systemPrompt: prompt('systemPrompt', 'The prompt'), intermediatePrompt: prompt('intermediatePrompt', 'The summary prompt'),
      timeoutSec: int('timeoutSec', 'Use a timeout of 30 seconds to 30 minutes', v => v === 0 || (v >= 30 && v <= 1800))}};
  } catch (e) { return {error: e.message}; }
}
function routinesJson(p) {
  return {routines: p.routines.map(r => ({...r, options: {...BRIEFING_DEFAULTS, ...(r.options || {})}, nextRun: nextRun(r.schedule), running: p.routineRunning === r.id})),
    settings: p.routineSettings, defaults: BRIEFING_DEFAULTS_INFO};
}
function nextRun(s) {
  if (s.type === 'interval') return now() + (s.hours || 3) * 3600_000 - (now() % ((s.hours || 3) * 3600_000));
  const [h, m] = String(s.time || '08:00').split(':').map(Number);
  const t = new Date(); t.setHours(h, m, 0, 0);
  if (t.getTime() <= now()) t.setDate(t.getDate() + 1);
  if (s.type === 'weekdays') while ([0, 6].includes(t.getDay())) t.setDate(t.getDate() + 1);
  return t.getTime();
}

// ---- Root features (Root.kt) ----
/** Same ids and order as RootFeatures.all. */
const ROOT_FEATURE_IDS = ['keep-alive', 'ports', 'repeater-routing', 'disks', 'cpu', 'reboot', 'chroot'];
/**
 * Per-feature mock behaviour, filled in by each feature's block below: {settings(posted, current) -> next (throw
 * {code: 400, slug, message} to reject), status(p, feature) -> object, apply(p, feature) -> outcome (optional, default ok),
 * action(p, feature, name, body) -> outcome or null}.
 */
const ROOT_MOCK = {};
// ---- Root mock: keep-alive ----
ROOT_MOCK['keep-alive'] = {
  settings: (posted, current) => current,
  status: () => ({applied: true, time: Math.floor(Date.now() / 1000), package: 'dev.homedroid', sdk: 35, phantom: true}),
};
// ---- End root mock: keep-alive ----

// ---- Root mock: ports ----
// Same rules as RootPortsCore: booleans http/https/dns, https has no listener on the phone yet, port 53 needs AdGuard Home.
ROOT_MOCK.ports = {
  settings(posted, current) {
    const bad = message => { throw Object.assign(new Error(message), {code: 400, slug: 'invalid'}); };
    for (const [k, v] of Object.entries(posted)) {
      if (!['http', 'https', 'dns'].includes(k)) bad(`Unknown setting "${k}"`);
      if (typeof v !== 'boolean') bad(`"${k}" must be true or false`);
    }
    return {http: current.http ?? true, https: current.https ?? false, dns: current.dns ?? false, ...posted};
  },
  status(p, f) {
    const s = {http: f.settings.http ?? true, https: f.settings.https ?? false, dns: f.settings.dns ?? false};
    const adguard = p.apps?.find?.(a => a.def?.id === 'adguard')?.installed ?? false;
    const mappings = [], skipped = [];
    if (s.http) mappings.push({proto: 'tcp', from: 80, to: 8080});
    if (s.https) skipped.push({key: 'https', reason: 'no_https'});
    if (s.dns) { if (adguard) mappings.push({proto: 'udp', from: 53, to: 1053}, {proto: 'tcp', from: 53, to: 1053}); else skipped.push({key: 'dns', reason: 'dns_off'}); }
    return {mappings: f.enabled ? mappings : [], skipped: f.enabled ? skipped : [], applied: f.enabled && mappings.length > 0, https: false};
  },
};
// ---- End root mock: ports ----

// ---- Root mock: repeater-routing ----
// The mock has no real Wi-Fi group (the repeater page's mock lives apart), so the feature routes through wlan0 as soon as it is on.
// Mock-only: POST /api/root/repeater-routing/_mock {state: waiting|routing|no_upstream} shows the other states.
ROOT_MOCK['repeater-routing'] = {
  status(p, f) {
    if (!f.enabled) return {state: 'waiting'};
    const state = f.mockState || 'routing';
    return state === 'routing' ? {state, group: 'p2p-wlan0-0', address: '192.168.49.1', upstream: 'wlan0', dns: '192.168.1.1', allowLan: false} : {state};
  },
  action(p, f, name, body) {
    if (name !== '_mock') return null;
    if (!['waiting', 'routing', 'no_upstream'].includes(body.state)) throw Object.assign(new Error('Unknown state'), {code: 400, slug: 'invalid'});
    f.mockState = body.state;
    return {ok: true, code: 'ok', detail: ''};
  },
};
// ---- End root mock: repeater-routing ----

// ---- Root mock: disks ----
// Two fake USB partitions; "mounted" follows the saved settings the way RootDisks.apply would.
const DISKS_FAKE = [
  {name: 'sdb1', device: '/dev/block/sdb1', size: 64023257088, type: 'vfat', label: 'Photos', uuid: '1A2B-3C4D'},
  {name: 'sdc1', device: '/dev/block/sdc1', size: 2000396321280, type: 'ext4', label: 'Media Vault', uuid: '3f9c2a51-8d44-4a0b-9f1e-0c5d7a1b2e60'},
];
const disksState = f => f.disksMock || (f.disksMock = {scanned: 0, ejected: new Set(), owned: new Set()});
ROOT_MOCK['disks'] = {
  settings(posted, current) {
    if (!Array.isArray(posted.disks)) throw Object.assign(new Error('"disks" must be a list'), {code: 400, slug: 'invalid'});
    if (posted.disks.length > 16) throw Object.assign(new Error('At most 16 disks'), {code: 400, slug: 'too_many'});
    const seen = new Set();
    for (const d of posted.disks) {
      if (!d || typeof d.uuid !== 'string' || !/^[A-Za-z0-9][A-Za-z0-9-]{2,39}$/.test(d.uuid)) throw Object.assign(new Error('Not a valid disk UUID'), {code: 400, slug: 'invalid_uuid'});
      if (seen.has(d.uuid.toLowerCase())) throw Object.assign(new Error('Disk listed twice: ' + d.uuid), {code: 400, slug: 'duplicate'});
      seen.add(d.uuid.toLowerCase());
    }
    return {disks: posted.disks.map(d => ({uuid: d.uuid, mount: !!d.mount, writable: !!d.writable}))};
  },
  status(p, f) {
    const s = disksState(f);
    if (!s.scanned) return {scanned: false, time: 0, ns: 'unknown', disks: []};
    const cfg = id => (f.settings.disks || []).find(d => d.uuid.toLowerCase() === id.toLowerCase());
    const disks = DISKS_FAKE.map(d => {
      const c = cfg(d.uuid);
      if (!c?.mount) s.ejected.delete(d.uuid); // like RootDisks.settings: saving the settings lifts an eject
      const mounted = f.enabled && !!c?.mount && !s.ejected.has(d.uuid), ro = mounted && !c.writable;
      const owned = s.owned.has(d.uuid) || d.type === 'vfat';
      return {...d, mountable: true, state: mounted ? 'ours' : 'free', mounted, mountPoint: mounted ? `/data/user/0/dev.homedroid/files/disks/${d.uuid}` : '',
        readOnly: ro, note: '', noteDetail: '', owned, hint: mounted && !ro && !owned ? 'own' : '', ejected: s.ejected.has(d.uuid)};
    });
    return {scanned: true, time: s.scanned, ns: 'nsenter', disks};
  },
  action(p, f, name, body) {
    const s = disksState(f), now = Math.floor(Date.now() / 1000);
    if (name === 'scan') { s.scanned = now; return {ok: true, code: 'ok'}; }
    if (name !== 'eject' && name !== 'own') return null;
    const d = DISKS_FAKE.find(x => x.uuid.toLowerCase() === String(body.uuid || '').toLowerCase());
    const c = d && (f.settings.disks || []).find(x => x.uuid.toLowerCase() === d.uuid.toLowerCase());
    if (!d || !f.enabled || !c?.mount || s.ejected.has(d.uuid)) return {ok: false, code: 'not_ours', detail: "That disk isn't mounted by Homedroid"};
    if (name === 'eject') { s.ejected.add(d.uuid); return {ok: true, code: 'ok'}; }
    if (!c.writable) return {ok: false, code: 'read_only', detail: 'The disk is mounted read-only'};
    s.owned.add(d.uuid); return {ok: true, code: 'ok'};
  },
};
// ---- End root mock: disks ----

// ---- Root mock: cpu ----
const CPU_GOVERNORS = ['schedutil', 'performance', 'powersave'];
ROOT_MOCK.cpu = {
  settings(posted, current) {
    const g = 'governor' in posted ? String(posted.governor).trim() : String(current.governor || '');
    if (g && !/^[a-z0-9_]{1,32}$/.test(g)) throw Object.assign(new Error('A governor name is lower case letters, digits and _'), {code: 400, slug: 'invalid_governor'});
    return {governor: g};
  },
  status: (p, f) => f.scanned ? {governors: CPU_GOVERNORS, policies: ['policy0', 'policy4'].map(name => ({name, current: f.enabled && f.settings.governor || 'schedutil', available: CPU_GOVERNORS})),
    scanned: f.scanned, applied: f.enabled ? f.settings.governor || '' : ''} : {governors: [], policies: [], scanned: 0, applied: ''},
  /** Only "scan" exists; it caches the governors, as RootCpu does. */
  action(p, f, name) { if (name !== 'scan') return null; f.scanned = Math.floor(now() / 1000); return {ok: true, code: 'ok'}; },
};
// ---- End root mock: cpu ----

// ---- Root mock: reboot ----
ROOT_MOCK.reboot = {
  settings(posted, current) {
    const bad = (slug, msg) => { throw Object.assign(new Error(msg), {code: 400, slug}); };
    const next = {time: '04:00', days: [0, 1, 2, 3, 4, 5, 6], minUptimeHours: 12, ...current};
    if ('time' in posted) { if (typeof posted.time !== 'string' || !/^([01][0-9]|2[0-3]):[0-5][0-9]$/.test(posted.time.trim())) bad('invalid_time', 'The time is HH:MM, 00:00 to 23:59'); next.time = posted.time.trim(); }
    if ('days' in posted) {
      if (!Array.isArray(posted.days) || !posted.days.length || !posted.days.every(d => Number.isInteger(d) && d >= 0 && d <= 6)) bad('invalid_days', 'Choose at least one day, 0 (Sunday) to 6 (Saturday)');
      next.days = [...new Set(posted.days)].sort((a, b) => a - b);
    }
    if ('minUptimeHours' in posted) { if (!Number.isInteger(posted.minUptimeHours) || posted.minUptimeHours < 1 || posted.minUptimeHours > 720) bad('invalid_uptime', 'minUptimeHours is a whole number of hours from 1 to 720'); next.minUptimeHours = posted.minUptimeHours; }
    return {time: next.time, days: next.days, minUptimeHours: next.minUptimeHours};
  },
  /** Like RootRebootCore.nextRun, in the mock's local time zone. */
  status(p, f) {
    const s = {time: '04:00', days: [0, 1, 2, 3, 4, 5, 6], minUptimeHours: 12, ...f.settings}, [h, m] = s.time.split(':').map(Number);
    let next = null;
    for (let i = 0; i <= 8 && next === null; i++) {
      const d = new Date(now()); d.setDate(d.getDate() + i); d.setHours(h, m, 0, 0);
      if (s.days.includes(d.getDay()) && d.getTime() > now()) next = Math.floor(d.getTime() / 1000);
    }
    return {...s, nextRun: next, running: f.enabled, autostart: p.autostart};
  },
};
// ---- End root mock: reboot ----

// ---- Root mock: chroot ----
// Like RootChroot.status: a daemon runs in the chroot when the feature is on, unless it fell back to proot. The mock's
// "sonarr" has fallen back (it exited right away three times) until the page asks to retry; a module that needs
// System V IPC is never listed because it stays on proot.
ROOT_MOCK['chroot'] = {
  status(p, f) {
    const on = f.enabled && p.root.enabled && p.root.granted;
    const fallback = on && !f.retried ? [{name: 'sonarr', code: 'exited', exit: 127}] : [];
    return {
      active: !!on, ready: !!on, alpine: true,
      probe: on ? {ok: true, failed: null, links: 'ok'} : null,
      modules: on ? ['jellyfin', 'qbittorrent', ...(f.retried ? ['sonarr'] : [])] : [],
      fallback,
    };
  },
  action(p, f, name) {
    if (name !== 'retry') return null;
    f.retried = true;
    return {ok: true, code: 'ok'};
  },
};
// ---- End root mock: chroot ----

/** GET /api/root, worked out as Root.json and RootCore.state do. The mock's root manager grants at once. */
function rootJson(p) {
  const r = p.root, state = !r.enabled ? 'off' : r.granted === null ? 'pending' : r.granted ? 'granted' : 'denied';
  const features = {};
  for (const id of ROOT_FEATURE_IDS) {
    const f = r.features[id];
    features[id] = {enabled: f.enabled, settings: f.settings, status: ROOT_MOCK[id]?.status?.(p, f) || {}, last: f.last};
  }
  return {state, enabled: r.enabled, suFound: true, detail: r.detail, features};
}
// ---- End root features ----

/** GET /api/battery-guard, with the state worked out as BatteryGuardCore.state does. */
function batteryGuardJson(p) {
  const g = p.batteryGuard, level = p.battery, charging = p.charging, root = g.control === 'root';
  const ready = !!(p.root.enabled && p.root.granted), controlFile = root && ready ? '/sys/class/power_supply/battery/batt_slate_mode' : null;
  let state;
  if (root) {
    // BatteryGuardCore.rootState: charging allowed unless the guard stopped it; a stop is due at the upper level, a resume at the lower.
    const due = level >= g.high ? !g.stopped : level <= g.low ? g.stopped : false;
    state = !g.enabled ? 'off' : !ready ? 'needs_root' : due ? 'waiting' : g.stopped ? 'holding' : 'charging';
  } else {
    const configured = !!(g.onUrl && g.offUrl), due = charging ? level >= g.high : level <= g.low;
    state = !g.enabled ? 'off' : !configured ? 'needs_setup' : due ? 'waiting' : charging ? 'charging' : 'holding';
  }
  return {enabled: g.enabled, state, control: g.control, rootReady: ready, controlFile, battery: {level, charging, tempC: p.metrics.batteryTemp}, low: g.low, high: g.high, method: g.method, onUrl: maskUrl(g.onUrl), offUrl: maskUrl(g.offUrl), last: g.last};
}
/** BatteryGuardCore.mask: scheme, host and port; anything after them becomes "…". */
function maskUrl(url) {
  if (!url) return '';
  let u; try { u = new URL(url); } catch { return '…'; }
  const rest = (u.pathname && u.pathname !== '/') || u.search || u.hash || u.username || u.password;
  return u.protocol + '//' + u.host + (rest ? '/…' : '');
}
function wolJson(p) {
  return {devices: p.wol.map(x => ({...x, ...(x.host ? {online: x.host.endsWith('.40') ? Math.random() < 0.9 : x.host.endsWith('.10')} : {})})),
    broadcasts: ['192.168.1.255']};
}

function networkJson(p) {
  const n = p.network;
  return {
    enabled: n.enabled,
    interfaces: [{name: 'lo', addresses: ['::1/128', '127.0.0.1/8']}, {name: 'wlan0', addresses: [`fe80::a8b3:${p.id.length}ff:fe21:9c4d/64`, ...p.ips.map(ip => ip + '/24')]},
      {name: 'rmnet_data2', addresses: ['10.140.22.9/30']}],
    ssid: p.variant === 'self' ? 'Home WiFi 5G' : 'Home WiFi', gateway: ['192.168.1.1'], dns: ['192.168.1.1', '1.1.1.1'],
    metrics: sampleMetrics(p),
    discovery: {running: n.discovery.running, devices: n.discovery.devices.map(x => ({ip: x.ip, name: x.name, sources: x.sources, ports: x.ports, lastSeen: x.lastSeen, found: x.lastSeen >= n.discovery.started}))},
    jobs: Object.values(n.jobs).sort((a, b) => a.kind.localeCompare(b.kind)).map(j => ({kind: j.kind, running: j.running, cancelled: j.cancelled,
      output: j.output, result: j.result ?? null, error: j.error, tcpFallback: j.tcpFallback})),
  };
}

/** GET /api/ir (IrCore.status). */
function irJson(p) {
  return {available: p.ir.available, enabled: p.ir.enabled && p.ir.available, frequencies: p.ir.ranges,
    limits: {maxPattern: 1024, maxValueUs: 1_000_000, maxTotalUs: 2_000_000}};
}
/** The request checks of IrCore.parseRequest for {frequency, pattern}; Pronto is accepted when it is four-digit hex words with a matching length. */
function irParse(b, ranges) {
  let frequency, pattern;
  const err = error => ({error});
  if (b.pronto !== undefined && (b.frequency !== undefined || b.pattern !== undefined)) return err('Send either a Pronto code or a frequency and pattern, not both');
  if (b.pronto !== undefined) {
    if (typeof b.pronto !== 'string') return err('pronto must be a string');
    const w = b.pronto.trim().split(/\s+/).filter(Boolean);
    if (w.length < 6 || !w.every(x => /^[0-9a-fA-F]{4}$/.test(x))) return err('Pronto words are four hex digits, like 006D');
    const v = w.map(x => parseInt(x, 16));
    if (v[0] !== 0 || v[1] === 0 || w.length !== 4 + 2 * (v[2] + v[3]) || v[2] + v[3] === 0) return err("The Pronto code's header doesn't match");
    const period = v[1] * 0.241246;
    frequency = Math.round(1e6 / period);
    pattern = v.slice(4, 4 + 2 * (v[2] || v[3])).map(x => Math.max(1, Math.round(x * period)));
  } else {
    ({frequency, pattern} = b);
    if (!Number.isInteger(frequency)) return err('The frequency must be a whole number of hertz');
    if (!Array.isArray(pattern) || !pattern.every(Number.isInteger)) return err('The pattern must be a list of microsecond durations');
  }
  if (!ranges.some(r => frequency >= r.min && frequency <= r.max)) return err("The frequency must be within the emitter's range");
  if (!pattern.length || pattern.length > 1024) return err('The pattern needs 1 to 1024 values');
  if (pattern.some(x => x < 1 || x > 1_000_000)) return err('Each pattern value must be 1–1000000 microseconds');
  if (pattern.reduce((a, c) => a + c, 0) > 2_000_000) return err('The whole signal can last at most 2 seconds');
  return {frequency, pattern};
}
function cameraJson(p) {
  const c = p.camera;
  return {armed: c.armed, busy: c.busy, recording: c.recording, selected: c.live ? null : c.selected, torch: c.torch, live: c.live,
    monitor: {id: c.monitor.id, recording: c.monitor.recording, width: c.monitor.id ? 640 : 0, height: c.monitor.id ? 480 : 0, fpsMin: c.monitor.id ? 5 : 0, fpsMax: c.monitor.id ? 30 : 0},
    error: c.error, microphone: {running: c.mic.running, recording: c.mic.recording, error: c.mic.error}};
}
function cameraState(p) {
  const c = p.camera;
  return {...cameraJson(p), cameras: c.cameras.map(x => ({...x, settings: c.settings[x.id]})),
    storage: {quotaMb: c.quotaMb, usedBytes: c.files.reduce((s, x) => s + x.bytes, 0)},
    files: [...c.files].sort((a, b) => b.name.localeCompare(a.name)).slice(0, 100)};
}

function updateJson(p) {
  const u = p.update;
  return {version: p.version, versionCode: 94, latest: u.latest, available: !!u.latest && u.latest.version !== p.version && newer(u.latest.version, p.version),
    checkError: null, checkedAt: u.checkedAt, state: u.state, error: u.error, done: u.done, total: u.total, allowed: u.allowed !== false, silent: false,
    silentSupported: true, silentInstall: u.silentInstall, autoUpdate: u.autoUpdate, modulesAuto: u.modulesAuto,
    confirmReason: u.state === 'confirm' ? (u.silentInstall ? 'silent-declined' : 'manual') : null};
}
const newer = (a, b) => { const x = a.split('.').map(Number), y = b.split('.').map(Number); for (let i = 0; i < 3; i++) if ((x[i] || 0) !== (y[i] || 0)) return (x[i] || 0) > (y[i] || 0); return false; };

// ---- Media: a moving test pattern (PNG) and a tone (WAV), made without dependencies -------------
const CRC = new Int32Array(256).map((_, n) => { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; return c; });
function crc32(buf) { let c = -1; for (const b of buf) c = CRC[(c ^ b) & 0xff] ^ (c >>> 8); return (c ^ -1) >>> 0; }
function chunk(type, data) {
  const len = Buffer.alloc(4); len.writeUInt32BE(data.length);
  const td = Buffer.concat([Buffer.from(type, 'ascii'), data]);
  const crc = Buffer.alloc(4); crc.writeUInt32BE(crc32(td));
  return Buffer.concat([len, td, crc]);
}
// 5x7 digits for the frame counter
const DIGITS = ['01110100011001110101110011000101110', '00100011000010000100001000010001110', '01110100010000100010001000100011111', '11111000100010000010000011000101110',
  '00010001100101010010111110001000010', '11111100001111000001000011000101110', '00110010001000011110100011000101110', '11111000010001000100010000100001000',
  '01110100011000101110100011000101110', '01110100011000101111000010001001100'];
/** A 320x240 PNG test card; [seq] moves the bar and is printed in the corner, [hue] tints it per camera. */
function frame(seq, hue = 0, w = 320, h = 240) {
  const raw = Buffer.alloc((w * 3 + 1) * h);
  const bar = (seq * 7) % w;
  const text = String(seq);
  for (let y = 0; y < h; y++) {
    const row = y * (w * 3 + 1);
    raw[row] = 0;
    for (let x = 0; x < w; x++) {
      let r = 30 + Math.round(90 * x / w), g = 40 + Math.round(80 * y / h), b = 90 + hue;
      if (Math.abs(x - bar) < 6) { r = 240; g = 240; b = 240; }
      if ((x % 40 === 0) || (y % 40 === 0)) { r += 25; g += 25; b += 25; }
      // frame number at (10,10), 3x scale
      const tx = Math.floor((x - 10) / 3), ty = Math.floor((y - 10) / 3);
      if (ty >= 0 && ty < 7 && tx >= 0 && tx < text.length * 6) {
        const di = Math.floor(tx / 6), cx = tx % 6;
        if (cx < 5 && DIGITS[+text[di]][ty * 5 + cx] === '1') { r = 255; g = 220; b = 60; }
      }
      const o = row + 1 + x * 3;
      raw[o] = Math.min(255, r); raw[o + 1] = Math.min(255, g); raw[o + 2] = Math.min(255, b);
    }
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(w, 0); ihdr.writeUInt32BE(h, 4); ihdr[8] = 8; ihdr[9] = 2; ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0;
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', ihdr), chunk('IDAT', zlib.deflateSync(raw, {level: 1})), chunk('IEND', Buffer.alloc(0))]);
}
/** 16-bit mono PCM: a quiet two-tone chime, [offset] samples in. */
function pcm(samples, offset = 0, rate = 16000) {
  const b = Buffer.alloc(samples * 2);
  for (let i = 0; i < samples; i++) {
    const t = (offset + i) / rate, f0 = Math.floor(t) % 2 ? 660 : 440;
    b.writeInt16LE(Math.round(Math.sin(2 * Math.PI * f0 * t) * 2500 * (1 - (t % 1) * 0.8)), i * 2);
  }
  return b;
}
function wav(seconds = 2, rate = 16000) {
  const data = pcm(seconds * rate, 0, rate), h = Buffer.alloc(44);
  h.write('RIFF', 0); h.writeUInt32LE(36 + data.length, 4); h.write('WAVEfmt ', 8); h.writeUInt32LE(16, 16); h.writeUInt16LE(1, 20); h.writeUInt16LE(1, 22);
  h.writeUInt32LE(rate, 24); h.writeUInt32LE(rate * 2, 28); h.writeUInt16LE(2, 32); h.writeUInt16LE(16, 34); h.write('data', 36); h.writeUInt32LE(data.length, 40);
  return Buffer.concat([h, data]);
}

/** The phones: this one plus a cluster of two others (one online, one offline). */
function createCluster() {
  const self = createPhone({id: 'p7c1e0a2b9d4', name: 'Pixel 8 Pro', model: 'Google Pixel 8 Pro', ips: ['192.168.1.5'], variant: 'self'});
  const den = createPhone({id: 'q3f8d2c6e1a7', name: 'Den phone', model: 'Samsung SM-G991B', ips: ['192.168.1.31'], variant: 'member', android: '14', ramTotalMb: 7_680});
  const garage = createPhone({id: 'r9b4a7e3c2f5', name: 'Garage cam', model: 'Xiaomi Redmi Note 10', ips: ['192.168.1.44'], variant: 'member', online: false, android: '13', ramTotalMb: 3_840});
  den.version = VERSION;
  garage.version = '0.9.3';
  return {
    self, members: [den, garage],
    outgoing: null, discovering: false, discovered: [],
    pending: [],
  };
}

// ---- MacroPads look fixtures --------------------------------------------------------------------------------------
/** Uploaded-asset ids the starter deck refers to, and a tiny wallpaper (a PNG test card) the mock serves for them. */
const MACRO_ASSET_IDS = {wallpaper: 'a-0ba11e7500000001'};
function macroAssets() {
  return new Map([[MACRO_ASSET_IDS.wallpaper, {id: MACRO_ASSET_IDS.wallpaper, kind: 'image', name: 'wallpaper.png', mime: 'image/png', data: frame(0, 70, 640, 360)}]]);
}
/** Looks on the starter deck: a gradient deck look, and a streaming profile with a blurred, dimmed picture and glowing keys. */
function macroLooks() {
  return {
    deck: {theme: 'studio', bg: {type: 'gradient', colors: ['#1B2230', '#0E121A'], angle: 180}, font: {family: 'system', weight: 500}, key: {radius: 20, gap: 6, border: 1, gradient: true, shadow: 30}, icon: {size: 30}},
    streaming: {bg: {type: 'image', image: MACRO_ASSET_IDS.wallpaper, blur: 6, dim: 35}, font: {family: 'mono', weight: 700, upper: true, scale: 90}, key: {radius: 30, gap: 10, border: 2, borderColor: '#FFFFFF', glow: 40, gradient: false}, icon: {size: 34, tint: '#FFFFFF'}},
  };
}

module.exports = {
  MACRO_ASSET_IDS, macroAssets, macroLooks,
  LOGIN_NOTICES, loginNotice, ASSETS, VERSION, CORE, AI_CATALOG, now, rand, pick, hex, clamp,
  createPhone, createCluster, startJob, installLines, jobProgress, MOCK_DOWNLOAD_BYTES, bump, halt, isStopping, walk, treeSize,
  status, ALPINE_REFUSED, alpineMigration, services, serviceList, daemon, modules, job, diagnostics, deploys, deployJson, settings, logs, tailscaleJson, openmausbotJson, engramCloudJson, engramCloudCredentials, t3codeJson,
  minecraftServer, minecraftState, minecraftLoad, minecraftVersions, MINECRAFT_PRESETS, PAPER_VERSIONS, paperJavaForVersion,
  tailscaleServeRoutes, tailscaleRouteConflicts, saveAppRoutes, FUNNEL_PORTS,
  aiJson, aiModels, aiAlias, routinesJson, briefingOptions, nextRun, wolJson, batteryGuardJson, rootJson, ROOT_MOCK, ROOT_FEATURE_IDS, maskUrl, networkJson, cameraJson, cameraState, irJson, irParse, updateJson,
  frame, pcm, wav, crc32, serviceNames, sharedPostgres, sharedPostgresReady,
};
