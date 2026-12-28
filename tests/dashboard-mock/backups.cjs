'use strict';
// Mock of /api/backups (Backups.kt + BackupsCore.kt + RemoteBackupCore.kt): settings with the same validation,
// volumes, offsite WebDAV/SFTP configuration (secrets never echoed back), remote test/listing, encryption,
// Wi-Fi/charging constraints, a "Back up now" job, last results per module, and retention.
// A destination under a folder called "full" simulates a drive without room, one under "gone" an unplugged drive,
// /storage/ABCD-1234 one needing All files access; a WebDAV URL/SFTP host containing "fail" simulates upload/test failure.
const FOLDER = 'Homedroid backups', EXT = 'hdmove', ENC_EXT = 'hdmove.enc';
const VOLUMES = [
  {label: 'Phone storage', path: '/storage/emulated/0', removable: false, free: 98_311_221_248, needsAccess: false},
  {label: 'USB drive', path: '/storage/7A1B-22F0', removable: true, free: 12_884_901_888, needsAccess: false},
  {label: 'SD card', path: '/storage/ABCD-1234', removable: true, free: 31_000_000_000, needsAccess: true},
];
const MODULE_ID = /^[a-z0-9][a-z0-9-]{0,63}$/, TIME = /^([01]?\d|2[0-3]):([0-5]\d)$/;
const SFTP_HOST = /^[A-Za-z0-9][A-Za-z0-9._-]{0,252}$/, SFTP_USER = /^[A-Za-z0-9._][A-Za-z0-9._-]{0,63}$/;
const FINGERPRINT = /^SHA256:[A-Za-z0-9+/]{43}=?$/;
const DEMO_FP = 'SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU';

function defaultRemote() {
  return {
    kind: 'none', webdavUrl: '', webdavUser: '', webdavPath: '',
    sftpHost: '', sftpPort: 22, sftpUser: '', sftpPath: '', sftpAuthMode: 'password', sftpHostKeyFingerprint: '',
    encrypt: false, keepLocal: true, wifiOnly: false, chargingOnly: false,
  };
}
function initial() {
  return {
    settings: {enabled: false, modules: [], destination: '', keep: 7, library: false,
      schedule: {kind: 'daily', days: [1, 2, 3, 4, 5, 6, 7], time: '03:00'}, remote: defaultRemote()},
    secrets: {webdavPassword: '', sftpPassword: '', sftpPrivateKey: '', passphrase: ''},
    constraints: {onWifi: true, charging: true},
    lastSlot: 0, results: {}, restores: {}, files: {}, remoteFiles: {}, running: false,
  };
}
const stamp = d => d.toISOString().replace(/[-:]/g, '').replace(/\.\d+Z$/, 'Z');
const hasCtrl = s => /[\x00-\x1f\x7f]/.test(s);
const webdavOrigin = raw => {
  try { const u = new URL(raw); return `${u.protocol}//${u.hostname.toLowerCase()}:${u.port || (u.protocol === 'https:' ? 443 : 80)}`; } catch { return ''; }
};
const sftpId = r => r.sftpHost ? `${r.sftpHost.toLowerCase()}:${r.sftpPort}:${r.sftpUser}` : '';
const sftpServer = r => r.sftpHost ? `${r.sftpHost.toLowerCase()}:${r.sftpPort}` : '';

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

function validatePath(raw, label, fail) {
  const s = String(raw || '').trim();
  if (!s) return '';
  if (hasCtrl(s) || s.length > 512 || s.includes('\\') || s.startsWith('-')) fail(400, `${label} contains invalid characters`);
  const lead = s.startsWith('/'), parts = s.split('/').filter(Boolean);
  for (const part of parts) {
    if (part === '.' || part === '..') fail(400, `${label} cannot contain '.' or '..'`);
    if (part.startsWith('-')) fail(400, `${label} segment cannot start with '-'`);
  }
  return (lead && parts.length ? '/' : '') + parts.join('/');
}

function validateRemote(o, fail) {
  if (!o) return defaultRemote();
  const kind = String(o.kind || 'none').trim().toLowerCase();
  if (!['none', 'webdav', 'sftp'].includes(kind)) fail(400, 'Choose local only, WebDAV, or SFTP');
  const authMode = String(o.sftpAuthMode || 'password').trim().toLowerCase();
  if (!['password', 'key'].includes(authMode)) fail(400, 'Choose password or SSH key authentication');
  let webdavUrl = String(o.webdavUrl || '').trim();
  if (webdavUrl) {
    if (hasCtrl(webdavUrl) || webdavUrl.length > 512) fail(400, 'Enter a valid WebDAV URL (http:// or https://)');
    let u; try { u = new URL(webdavUrl); } catch { fail(400, 'Enter a valid WebDAV URL (http:// or https://)'); }
    if (!['http:', 'https:'].includes(u.protocol)) fail(400, 'WebDAV URL must start with http:// or https://');
    if (u.username || u.password) fail(400, 'Put the WebDAV username and password in the fields below, not in the URL');
    if (u.search || u.hash) fail(400, 'WebDAV URL cannot contain a query string or fragment');
    let decodedPath = u.pathname;
    try { decodedPath = decodeURIComponent(u.pathname.replace(/\+/g, '%2B')); } catch { fail(400, 'WebDAV URL path contains invalid encoding'); }
    if (hasCtrl(decodedPath) || decodedPath.includes('\\')) fail(400, 'WebDAV URL path contains invalid characters');
    if (decodedPath.split('/').some(seg => seg === '..' || seg === '.')) fail(400, "WebDAV URL path cannot contain '..'");
    webdavUrl = `${u.protocol}//${u.host}${u.pathname.replace(/\/+$/, '')}`;
  } else if (kind === 'webdav') {
    fail(400, 'Enter a WebDAV URL');
  }
  const webdavUser = String(o.webdavUser || '').trim();
  if (webdavUser && (hasCtrl(webdavUser) || webdavUser.includes(':') || webdavUser.length > 256)) fail(400, 'WebDAV username contains invalid characters');
  const webdavPath = validatePath(o.webdavPath, 'WebDAV folder', fail);
  let sftpHost = String(o.sftpHost || '').trim().replace(/^\[|\]$/g, '');
  if (sftpHost) {
    const ipv6 = sftpHost.includes(':') && /^[0-9a-fA-F:]{2,45}$/.test(sftpHost);
    if (hasCtrl(sftpHost) || sftpHost.startsWith('-') || sftpHost.includes('..') || (!SFTP_HOST.test(sftpHost) && !ipv6)) {
      fail(400, 'Enter a valid SFTP host name or IP address');
    }
  } else if (kind === 'sftp') {
    fail(400, 'Enter an SFTP host name or IP address');
  }
  const rawPort = o.sftpPort === undefined || o.sftpPort === null || o.sftpPort === '' ? 22 : Number(o.sftpPort);
  if (!Number.isInteger(rawPort) || rawPort < 1 || rawPort > 65535) fail(400, 'SFTP port must be between 1 and 65535');
  const sftpUser = String(o.sftpUser || '').trim();
  if (sftpUser) {
    if (hasCtrl(sftpUser) || !SFTP_USER.test(sftpUser)) fail(400, 'Enter a valid SFTP username');
  } else if (kind === 'sftp') {
    fail(400, 'Enter an SFTP username');
  }
  const sftpPath = validatePath(o.sftpPath, 'SFTP folder', fail);
  const fp = String(o.sftpHostKeyFingerprint || '').trim();
  if (fp && (hasCtrl(fp) || !FINGERPRINT.test(fp))) fail(400, 'Host key fingerprint must look like SHA256:<base64>');
  const keepLocal = 'keepLocal' in o ? !!o.keepLocal : true;
  if (!keepLocal && kind === 'none') fail(400, 'Configure an offsite destination before turning off local copies');
  return {
    kind, webdavUrl, webdavUser, webdavPath,
    sftpHost, sftpPort: rawPort, sftpUser, sftpPath, sftpAuthMode: authMode, sftpHostKeyFingerprint: fp,
    encrypt: !!o.encrypt, keepLocal, wifiOnly: !!o.wifiOnly, chargingOnly: !!o.chargingOnly,
  };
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
  const remote = validateRemote(b.remote, fail);
  const enabled = !!b.enabled, destination = String(b.destination || '').trim();
  const needsLocalDest = remote.kind === 'none' || remote.keepLocal;
  if (enabled && !ids.length) fail(400, 'Pick at least one module to back up');
  if (enabled && !destination && needsLocalDest) fail(400, 'Pick where to keep the backups');
  if (destination) {
    const parts = destination.split('/');
    if (!destination.startsWith('/') || parts.includes('..') || !VOLUMES.some(v => destination === v.path || destination.startsWith(v.path + '/'))) fail(400, "That folder isn't on a drive Homedroid can see");
  }
  return {
    enabled, modules: ids, destination: destination.replace(/\/+$/, ''), keep, library: !!b.library,
    schedule: {kind: sc.kind || 'daily', days: sc.kind === 'weekly' ? [...days].sort() : [1, 2, 3, 4, 5, 6, 7], time: `${tm[1].padStart(2, '0')}:${tm[2]}`},
    remote,
  };
}

function validatePassphrase(pw, fail) {
  if (!pw || !pw.trim() || pw.length < 8) fail(400, 'Passphrase must be at least 8 characters');
  if (pw.length > 512) fail(400, 'Passphrase must be at most 512 characters');
  if (pw.includes('\0')) fail(400, 'Passphrase cannot contain NUL characters');
}

function constraintReason(remote, constraints) {
  if (remote.wifiOnly && !constraints.onWifi) return 'Waiting for Wi-Fi';
  if (remote.chargingOnly && !constraints.charging) return 'Waiting for charger';
  return null;
}

function json(p, st) {
  const s = st.settings, destErr = destinationError(s.destination);
  const c = st.constraints || {onWifi: true, charging: true};
  return {
    settings: s,
    secrets: {
      webdavPassword: !!st.secrets.webdavPassword,
      sftpPassword: !!st.secrets.sftpPassword,
      sftpPrivateKey: !!st.secrets.sftpPrivateKey,
      passphrase: !!st.secrets.passphrase,
    },
    constraints: {onWifi: !!c.onWifi, charging: !!c.charging, wifiOnly: s.remote.wifiOnly, chargingOnly: s.remote.chargingOnly, waitingFor: constraintReason(s.remote, c)},
    names: Object.fromEntries(p.apps.map(a => [a.def.id, a.def.name])),
    modules: p.apps.filter(a => a.installed).map(a => ({id: a.def.id, name: a.def.name, library: !!a.def.storage})),
    volumes: VOLUMES,
    results: st.results,
    restores: st.restores,
    nextRun: s.enabled && s.modules.length ? nextSlot(s.schedule) : null,
    destinationError: destErr,
    running: st.running || !!p.job.running,
    folder: FOLDER,
    ext: EXT,
    encExt: ENC_EXT,
    minKeep: 1,
    maxKeep: 50,
  };
}
function destinationError(dest) {
  if (!dest) return null;
  if (/\/gone(\/|$)/.test(dest)) return "The backup destination isn't available: is the drive connected?";
  const vol = VOLUMES.find(v => dest === v.path || dest.startsWith(v.path + '/'));
  return vol && vol.needsAccess ? `Homedroid needs All files access to write to ${vol.label}; allow it in the phone's settings` : null;
}

function isBackupName(name, id) {
  return new RegExp(`^${id}-\\d{8}T\\d{6}Z(?:\\.pre-restore)?\\.hdmove(?:\\.enc)?$`).test(name);
}

/** Handles /api/backups[/run|/files|/remote-files|/remote-test|/restore]; [job] starts a job like the other mock actions. */
function handle(p, method, s, b, {fail, job, query = new URLSearchParams()}) {
  const st = p.backups ||= initial(), known = new Set(p.apps.map(a => a.def.id));
  if (method === 'GET' && s.length === 1) return json(p, st);
  if (method === 'POST' && s.length === 1) {
    const next = validate(b, known, fail);
    const sec = b.secrets || {};
    const newPass = typeof sec.passphrase === 'string' && sec.passphrase.length ? sec.passphrase : null;
    if (newPass) validatePassphrase(newPass, fail);
    if (next.remote.encrypt) {
      const effective = sec.clearPassphrase ? newPass : (newPass || st.secrets.passphrase);
      if (!effective) fail(400, 'Enter an encryption passphrase (at least 8 characters)');
      validatePassphrase(effective, fail);
    }
    const prev = st.settings.remote;
    if (sftpServer(next.remote) !== sftpServer(prev) && next.remote.sftpHostKeyFingerprint === prev.sftpHostKeyFingerprint) {
      next.remote.sftpHostKeyFingerprint = '';
    }
    const davChanged = webdavOrigin(next.remote.webdavUrl) !== webdavOrigin(prev.webdavUrl) || next.remote.webdavUser !== prev.webdavUser;
    const sftpChanged = sftpId(next.remote) !== sftpId(prev);
    if (sec.clearWebdavPassword || (davChanged && !sec.webdavPassword)) st.secrets.webdavPassword = '';
    else if (sec.webdavPassword) st.secrets.webdavPassword = String(sec.webdavPassword);
    if (sec.clearSftpPassword || (sftpChanged && !sec.sftpPassword)) st.secrets.sftpPassword = '';
    else if (sec.sftpPassword) st.secrets.sftpPassword = String(sec.sftpPassword);
    if (sec.clearSftpPrivateKey || (sftpChanged && !sec.sftpPrivateKey)) st.secrets.sftpPrivateKey = '';
    else if (sec.sftpPrivateKey) st.secrets.sftpPrivateKey = String(sec.sftpPrivateKey);
    if (sec.clearPassphrase) st.secrets.passphrase = '';
    else if (newPass) st.secrets.passphrase = newPass;

    st.settings = next; st.lastSlot = Date.now();
    return json(p, st);
  }
  if (method === 'POST' && s[1] === 'remote-test' && s.length === 2) {
    const remote = b.remote ? validateRemote(b.remote, fail) : st.settings.remote;
    if (remote.kind === 'none') fail(400, 'Choose WebDAV or SFTP first');
    if (remote.kind === 'webdav') {
      if (remote.webdavUrl.includes('fail')) fail(502, 'WebDAV authentication failed (HTTP 401)');
      return {ok: true, message: remote.webdavPath ? 'Connected (remote folder will be created on first backup)' : 'Connected to WebDAV server', fingerprint: null, tofu: false};
    }
    if (remote.sftpHost.includes('fail')) fail(502, 'SFTP failed: Permission denied');
    const tofu = !remote.sftpHostKeyFingerprint;
    return {ok: true, message: tofu ? 'Connected — verify and save host key fingerprint' : 'Connected to SFTP server', fingerprint: remote.sftpHostKeyFingerprint || DEMO_FP, tofu};
  }
  if (method === 'GET' && s[1] === 'files' && s.length === 2) {
    const id = query.get('module') || '';
    if (!MODULE_ID.test(id)) fail(400, 'Pick a module');
    if (!st.settings.destination) return {files: []};
    const err = destinationError(st.settings.destination);
    if (err) fail(409, err);
    return {files: [...(st.files[id] || [])].sort((a, b) => b.name.localeCompare(a.name))};
  }
  if (method === 'GET' && s[1] === 'remote-files' && s.length === 2) {
    const id = query.get('module') || '';
    if (!MODULE_ID.test(id)) fail(400, 'Pick a module');
    if (st.settings.remote.kind === 'none') return {files: []};
    return {files: [...(st.remoteFiles[id] || [])].sort((a, b) => b.name.localeCompare(a.name))};
  }
  if (method === 'POST' && s[1] === 'restore' && s.length === 2) {
    const source = b.source || 'local';
    if (!['local', 'remote'].includes(source)) fail(400, 'Invalid backup source');
    const a = p.apps.find(x => x.def.id === b.module) || fail(404, `There is no module called ${b.module}`);
    if (String(b.confirm || '').trim().toLowerCase() !== a.def.name.trim().toLowerCase()) fail(400, "Type the module's name to confirm");
    if (p.job.running) fail(409, 'Another job is running; wait for it to finish');
    let entry;
    if (source === 'remote') {
      if (st.settings.remote.kind === 'none') fail(400, 'No offsite destination is configured');
      if (!isBackupName(String(b.file || ''), a.def.id)) fail(404, `That backup isn't valid for ${a.def.name}`);
      entry = (st.remoteFiles[a.def.id] || []).find(f => f.name === b.file);
      if (!entry) fail(404, "That backup isn't on the remote server");
    } else {
      if (!st.settings.destination) fail(400, 'Pick where the backups are kept first');
      const err = destinationError(st.settings.destination);
      if (err) fail(409, err);
      entry = (st.files[a.def.id] || []).find(f => f.name === b.file);
      if (!entry) fail(404, "That backup isn't in the backup folder");
    }
    const encrypted = String(entry.name).endsWith('.enc');
    if (encrypted) {
      const pw = b.passphrase || st.secrets.passphrase;
      if (!pw) fail(400, 'Enter the decryption passphrase for this backup');
    }
    const wasInstalled = a.installed, now = Date.now(), list = st.files[a.def.id] ||= [];
    const preExt = st.settings.remote.encrypt ? ENC_EXT : EXT;
    return job(p, `Restoring ${a.def.name}`, () => {
      if (wasInstalled && st.settings.destination) {
        list.push({name: `${a.def.id}-${stamp(new Date(now))}.pre-restore.${preExt}`, time: now, bytes: 25_165_824, preRestore: true, encrypted: st.settings.remote.encrypt});
      }
      a.installed = a.enabled = true;
      st.restores[a.def.id] = {module: a.def.id, time: Date.now(), ok: true, error: null, file: entry.name, bytes: entry.bytes, scheduled: false, encrypted};
    }, [
      ...(source === 'remote' ? [`Downloading ${entry.name} from ${st.settings.remote.kind === 'sftp' ? 'SFTP' : 'WebDAV'}…`] : []),
      ...(encrypted ? [`Decrypting ${entry.name}…`] : []),
      ...(wasInstalled && st.settings.destination ? [`Keeping the current state as ${a.def.id}-${stamp(new Date(now))}.pre-restore.${preExt}`] : [`Installing ${a.def.name} first`]),
      `Restoring ${entry.name} (24 MB)`,
      `${a.def.name} restored`,
    ]);
  }
  if (method === 'POST' && s[1] === 'run' && s.length === 2) {
    const cfg = st.settings, installed = new Set(p.apps.filter(a => a.installed).map(a => a.def.id));
    const ids = [...new Set(Array.isArray(b.modules) ? b.modules.map(String) : cfg.modules)].filter(id => installed.has(id));
    const hasRemoteOnly = cfg.remote.kind !== 'none' && !cfg.remote.keepLocal;
    if (!cfg.destination && !hasRemoteOnly) fail(400, 'Pick where to keep the backups first');
    if (!ids.length) fail(400, 'Pick at least one installed module to back up');
    if (p.job.running) fail(409, 'Another job is running; wait for it to finish');
    if (cfg.destination) {
      const err = destinationError(cfg.destination);
      if (err) fail(409, err);
    }
    const useRemote = cfg.remote.kind !== 'none', enc = cfg.remote.encrypt, ext = enc ? ENC_EXT : EXT;
    const dir = cfg.destination ? `${cfg.destination}/${FOLDER}` : 'temporary staging';
    const names = Object.fromEntries(p.apps.map(a => [a.def.id, a.def.name]));
    const lines = [`── Backing up ${ids.length === 1 ? names[ids[0]] : ids.length + ' modules'}`];
    for (const id of ids) lines.push(`${names[id]}: 24 MB of settings and data${enc ? ' (encrypted)' : ''} to ${dir}/${id}`, `Wrote ${id}-${stamp(new Date())}.${ext} (24 MB)`);
    return job(p, ids.length === 1 ? `Backing up ${names[ids[0]]}` : `Backing up ${ids.length} modules`, () => {
      const now = Date.now(), full = /\/full(\/|$)/.test(cfg.destination);
      const uploadFail = (cfg.remote.kind === 'webdav' && cfg.remote.webdavUrl.includes('fail')) || (cfg.remote.kind === 'sftp' && cfg.remote.sftpHost.includes('fail'));
      for (const id of ids) {
        if (full && cfg.destination) {
          st.results[id] = {module: id, time: now, ok: false, error: `Not enough space: ${names[id]} needs about 25 MB and the drive has 3 MB free`, file: null, bytes: 0, scheduled: false, uploadOk: null, uploadError: null, remoteFile: null, encrypted: enc, localKept: true};
          continue;
        }
        const file = `${id}-${stamp(new Date(now))}.${ext}`, list = st.files[id] ||= [], rlist = st.remoteFiles[id] ||= [];
        const prune = arr => {
          const own = arr.filter(f => !f.preRestore).sort((a, b) => a.name.localeCompare(b.name));
          for (const old of own.slice(0, Math.max(0, own.length - cfg.keep))) arr.splice(arr.indexOf(old), 1);
        };
        if (!useRemote) {
          list.push({name: file, time: now, bytes: 25_165_824, preRestore: false, encrypted: enc});
          prune(list);
          st.results[id] = {module: id, time: now, ok: true, error: null, file, bytes: 25_165_824, scheduled: false, uploadOk: null, uploadError: null, remoteFile: null, encrypted: enc, localKept: true};
          continue;
        }
        if (uploadFail) {
          if (cfg.destination) {
            list.push({name: file, time: now, bytes: 25_165_824, preRestore: false, encrypted: enc});
            prune(list);
            st.results[id] = {module: id, time: now, ok: false, error: 'Saved locally, upload failed: Authentication failed', file, bytes: 25_165_824, scheduled: false, uploadOk: false, uploadError: 'Authentication failed', remoteFile: null, encrypted: enc, localKept: true};
          } else {
            st.results[id] = {module: id, time: now, ok: false, error: 'Upload failed: Authentication failed', file: null, bytes: 0, scheduled: false, uploadOk: false, uploadError: 'Authentication failed', remoteFile: null, encrypted: enc, localKept: false};
          }
          continue;
        }
        rlist.push({name: file, time: now, bytes: 25_165_824, preRestore: false, encrypted: enc, remote: true});
        prune(rlist);
        const keepLocal = !!cfg.remote.keepLocal && !!cfg.destination;
        if (keepLocal) {
          list.push({name: file, time: now, bytes: 25_165_824, preRestore: false, encrypted: enc});
          prune(list);
        }
        if (cfg.remote.kind === 'sftp' && !cfg.remote.sftpHostKeyFingerprint) cfg.remote.sftpHostKeyFingerprint = DEMO_FP;
        st.results[id] = {module: id, time: now, ok: true, error: null, file: keepLocal ? file : null, bytes: 25_165_824, scheduled: false, uploadOk: true, uploadError: null, remoteFile: file, encrypted: enc, localKept: keepLocal};
      }
    }, lines.slice(1));
  }
  fail(404, 'no such endpoint');
}
module.exports = {handle, VOLUMES};
