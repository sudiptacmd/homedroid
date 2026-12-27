'use strict';
// The read-only "viewer" login as the phone enforces it: mirrors ViewerAccessCore.kt (tests/viewer-access.test.cjs
// keeps the endpoint list in step with it). Deny by default: only these GETs, plus signing out.
const READ_ONLY_GET = new Set(['status', 'overview', 'modules', 'job', 'services', 'deploys', 'settings', 'update', 'session']);
const WORK_QUERY = {modules: 'check', update: 'refresh'};

/** `pathname` is the full request path, `searchParams` its URLSearchParams. */
function allowed(method, pathname, searchParams) {
  if (!pathname.startsWith('/api/')) return false;
  const seg = pathname.slice(5).split('/');
  if (method === 'POST' && seg.length === 1 && seg[0] === 'logout') return true;
  if (method !== 'GET' || seg.length !== 1 || !READ_ONLY_GET.has(seg[0])) return false;
  if (WORK_QUERY[seg[0]] && searchParams.has(WORK_QUERY[seg[0]])) return false;
  return true;
}

const SECRET_KEY = /(pass(word|phrase)?|secret|token|api_?key|auth_?key|private_?key|credential)/i;
const HARMLESS_KEYS = new Set(['hasConnection', 'hasAuthKey']);
const DEPLOY_SECRETS = ['env', 'repo', 'build', 'start', 'hooks', 'hasToken', 'hasWebhookSecret', 'error', 'pipeline', 'balanced'];
function scrub(node) {
  if (Array.isArray(node)) node.forEach(scrub);
  else if (node && typeof node === 'object') {
    for (const k of Object.keys(node)) { if (!HARMLESS_KEYS.has(k) && SECRET_KEY.test(k)) delete node[k]; else scrub(node[k]); }
  }
}
function redactModules(m) {
  if (m.job) m.job.log = [];
  for (const list of [m.core, m.apps]) for (const x of list || []) for (const k of ['notice', 'setupNotice', 'loginSetup', 'tailscale', 't3code', 'openmausbot', 'engramCloud']) delete x[k];
}
/** What a viewer receives for an allowed GET: a copy of `data` with secrets removed. */
function redact(action, data) {
  const copy = JSON.parse(JSON.stringify(data));
  if (action === 'overview') { copy.status.role = 'viewer'; redactModules(copy.modules); for (const d of copy.deploys) for (const k of DEPLOY_SECRETS) delete d[k]; }
  else if (action === 'status') copy.role = 'viewer';
  else if (action === 'modules') redactModules(copy);
  else if (action === 'deploys') for (const d of copy) for (const k of DEPLOY_SECRETS) delete d[k];
  else if (action === 'job') copy.log = [];
  else if (action === 'settings') delete copy.viewerPasswordSet;
  scrub(copy);
  return copy;
}
module.exports = {allowed, redact, READ_ONLY_GET};
