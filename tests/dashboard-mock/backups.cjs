'use strict';
// Mock of /api/backups (Backups.kt + BackupsCore.kt): settings with the same validation, the phone's volumes, a "Back up now"
// job, last results per module and retention. A destination under a folder called "full" simulates a drive without room, one
// under "gone" a drive that was unplugged; the real phone reports both as a failed result.
const FOLDER = 'Homedroid backups', EXT = 'hdmove';
const VOLUMES = [
  {label: 'Phone storage', path: '/storage/emulated/0', removable: false, free: 98_311_221_248, needsAccess: false},
  {label: 'USB drive', path: '/storage/7A1B-22F0', removable: true, free: 12_884_901_888, needsAccess: false},
  {label: 'SD card', path: '/storage/ABCD-1234', removable: true, free: 31_000_000_000, needsAccess: true},
];
const MODULE_ID = /^[a-z0-9][a-z0-9-]{0,63}$/, TIME = /^([01]?\d|2[0-3]):([0-5]\d)$/;

function initial() {
  return {settings: {enabled: false, modules: [], destination: '', keep: 7, library: false, schedule: {kind: 'daily', days: [1, 2, 3, 4, 5, 6, 7], time: '03:00'}},
    lastSlot: 0, results: {}, restores: {}, files: {}, running: false};
}
const stamp = d => d.toISOString().replace(/[-:]/g, '').replace(/\.\d+Z$/, 'Z');

/** The first scheduled time after [from] (epoch ms), on the server's clock, like Schedule.next. */
function nextSlot(sc, from = Date.now()) {
  const [h, m] = sc.time.split(':').map(Number), days = sc.kind === 'weekly' ? sc.days : [1, 2, 3, 4, 5, 6, 7];
  for (let i = 0; i <= 8; i++) {
    const d = new Date(from); d.setDate(d.getDate() + i); d.setHours(h, m, 0, 0);
    const iso = d.getDay() === 0 ? 7 : d.getDay();
    if (days.includes(iso) && d.getTime() > from) return d.getTime();
  }
  return null;
}

function validate(b, known, fail) {
  const ids = [...new Set(Array.isArray(b.modules) ? b.modules.map(String) : [])];
  const bad = ids.find(id => !MODULE_ID.test(id) || !known.has(id));
  if (bad) fail(400, `There is no module called ${bad}`);
  const keep = 'keep' in b ? b.keep : 7;
  if (!Number.isInteger(keep) || keep < 1 || keep > 50) fail(400, 'Keep between 1 and 50 backups of each module');
  const sc = b.schedule || fail(400, 'Choose when to back up');
  if (!['daily', 'weekly'].includes(sc.kind || 'daily')) fail(400, 'Choose daily or weekly');
  const days = Array.isArray(sc.days) ? sc.days : [];
  if (days.some(d => !Number.isInteger(d) || d < 1 || d > 7)) fail(400, 'Pick days of the week');
  if (sc.kind === 'weekly' && !days.length) fail(400, 'Pick at least one day of the week');
  const tm = TIME.exec(String(sc.time ?? '03:00').trim());
  if (!tm) fail(400, 'Enter a time like 03:00');
  const enabled = !!b.enabled, destination = String(b.destination || '').trim();
  if (enabled && !ids.length) fail(400, 'Pick at least one module to back up');
  if (enabled && !destination) fail(400, 'Pick where to keep the backups');
  if (destination) {
    const parts = destination.split('/');
    if (!destination.startsWith('/') || parts.includes('..') || !VOLUMES.some(v => destination === v.path || destination.startsWith(v.path + '/'))) fail(400, "That folder isn't on a drive Homedroid can see");
  }
  return {enabled, modules: ids, destination: destination.replace(/\/+$/, ''), keep, library: !!b.library,
    schedule: {kind: sc.kind || 'daily', days: sc.kind === 'weekly' ? [...days].sort() : [1, 2, 3, 4, 5, 6, 7], time: `${tm[1].padStart(2, '0')}:${tm[2]}`}};
}

function json(p, st) {
  const s = st.settings, destErr = destinationError(s.destination);
  return {settings: s, names: Object.fromEntries(p.apps.map(a => [a.def.id, a.def.name])), modules: p.apps.filter(a => a.installed).map(a => ({id: a.def.id, name: a.def.name, library: !!a.def.storage})),
    volumes: VOLUMES, results: st.results, restores: st.restores, nextRun: s.enabled && s.modules.length ? nextSlot(s.schedule) : null, destinationError: destErr,
    running: st.running || !!p.job.running, folder: FOLDER, ext: EXT, minKeep: 1, maxKeep: 50};
}
function destinationError(dest) {
  if (!dest) return null;
  if (/\/gone(\/|$)/.test(dest)) return "The backup destination isn't available: is the drive connected?";
  const vol = VOLUMES.find(v => dest === v.path || dest.startsWith(v.path + '/'));
  return vol && vol.needsAccess ? `Homedroid needs All files access to write to ${vol.label}; allow it in the phone's settings` : null;
}

/** Handles /api/backups[/run]; [job] starts a job like the other mock actions and returns the ok body. */
function handle(p, method, s, b, {fail, job, query = new URLSearchParams()}) {
  const st = p.backups ||= initial(), known = new Set(p.apps.map(a => a.def.id));
  if (method === 'GET' && s.length === 1) return json(p, st);
  if (method === 'POST' && s.length === 1) {
    st.settings = validate(b, known, fail); st.lastSlot = Date.now();
    return json(p, st);
  }
  if (method === 'GET' && s[1] === 'files' && s.length === 2) {
    const id = query.get('module') || '';
    if (!MODULE_ID.test(id)) fail(400, 'Pick a module');
    const err = st.settings.destination && destinationError(st.settings.destination);
    if (err) fail(409, err);
    return {files: [...(st.files[id] || [])].sort((a, b) => b.name.localeCompare(a.name))};
  }
  if (method === 'POST' && s[1] === 'restore' && s.length === 2) {
    const a = p.apps.find(x => x.def.id === b.module) || fail(404, `There is no module called ${b.module}`);
    if (String(b.confirm || '').trim().toLowerCase() !== a.def.name.trim().toLowerCase()) fail(400, "Type the module's name to confirm");
    if (!st.settings.destination) fail(400, 'Pick where the backups are kept first');
    if (p.job.running) fail(409, 'Another job is running; wait for it to finish');
    const err = destinationError(st.settings.destination);
    if (err) fail(409, err);
    const list = st.files[a.def.id] ||= [], entry = list.find(f => f.name === b.file);
    if (!entry) fail(404, "That backup isn't in the backup folder");
    const wasInstalled = a.installed, now = Date.now();
    return job(p, `Restoring ${a.def.name}`, () => {
      if (wasInstalled) list.push({name: `${a.def.id}-${stamp(new Date(now))}.pre-restore.${EXT}`, time: now, bytes: 25_165_824, preRestore: true});
      a.installed = a.enabled = true;
      st.restores[a.def.id] = {module: a.def.id, time: Date.now(), ok: true, error: null, file: entry.name, bytes: entry.bytes, scheduled: false};
    }, [...(wasInstalled ? [`Keeping the current state as ${a.def.id}-${stamp(new Date(now))}.pre-restore.${EXT}`] : [`Installing ${a.def.name} first`]), `Restoring ${entry.name} (24 MB)`, `${a.def.name} restored`]);
  }
  if (method === 'POST' && s[1] === 'run' && s.length === 2) {
    const cfg = st.settings, installed = new Set(p.apps.filter(a => a.installed).map(a => a.def.id));
    const ids = [...new Set(Array.isArray(b.modules) ? b.modules.map(String) : cfg.modules)].filter(id => installed.has(id));
    if (!cfg.destination) fail(400, 'Pick where to keep the backups first');
    if (!ids.length) fail(400, 'Pick at least one installed module to back up');
    if (p.job.running) fail(409, 'Another job is running; wait for it to finish');
    const err = destinationError(cfg.destination);
    if (err) fail(409, err);
    const dir = `${cfg.destination}/${FOLDER}`, names = Object.fromEntries(p.apps.map(a => [a.def.id, a.def.name]));
    const lines = [`── Backing up ${ids.length === 1 ? names[ids[0]] : ids.length + ' modules'}`];
    for (const id of ids) lines.push(`${names[id]}: 24 MB of settings and data to ${dir}/${id}`, `Wrote ${id}-${stamp(new Date())}.${EXT} (24 MB)`);
    return job(p, ids.length === 1 ? `Backing up ${names[ids[0]]}` : `Backing up ${ids.length} modules`, () => {
      const now = Date.now(), full = /\/full(\/|$)/.test(cfg.destination);
      for (const id of ids) {
        if (full) { st.results[id] = {module: id, time: now, ok: false, error: `Not enough space: ${names[id]} needs about 25 MB and the drive has 3 MB free`, file: null, bytes: 0, scheduled: false}; continue; }
        const file = `${id}-${stamp(new Date(now))}.${EXT}`, list = st.files[id] ||= [];
        list.push({name: file, time: now, bytes: 25_165_824, preRestore: false});
        // Retention counts only real backups; pre-restore archives stay.
        const own = list.filter(f => !f.preRestore).sort((a, b) => a.name.localeCompare(b.name));
        for (const old of own.slice(0, Math.max(0, own.length - cfg.keep))) list.splice(list.indexOf(old), 1);
        st.results[id] = {module: id, time: now, ok: true, error: null, file, bytes: 25_165_824, scheduled: false};
      }
    }, lines.slice(1));
  }
  fail(404, 'no such endpoint');
}
module.exports = {handle, VOLUMES};
