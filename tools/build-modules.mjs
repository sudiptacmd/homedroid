#!/usr/bin/env node
// Build-time generator for per-module manifests under modules/<id>/.
//
//   node tools/build-modules.mjs           # validate and merge modules/*/ into generated assets
//   node tools/build-modules.mjs --check   # verify committed generated assets are in sync (exit 1 on drift)
//   node tools/build-modules.mjs --root D  # operate on repository root D instead of this repo
//
// Managed outputs (merged deterministically without disturbing unmigrated modules):
//   - app/src/main/assets/apps.json
//   - app/src/main/assets/resources.json
//   - app/src/main/assets/module-icons/<id>.png          (for modules that ship icon.png)
//   - app/src/main/assets/module-icons/LICENSES.txt      (for modules with iconLicense.file)
//
// tests/dashboard-mock/ reads apps.json, resources.json, and module-icons/*.png directly,
// so there is no separate generated mock catalog file to keep in sync.
//
// Node built-ins only.
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';

const DEFAULT_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const MANIFEST_KEYS = new Set(['schemaVersion', 'catalogOrder', 'app', 'resources', 'iconLicense']);
const ICON_LICENSE_KEYS = new Set(['section', 'file', 'license', 'upstream']);
const RESOURCE_KEYS = new Set(['ram', 'cpu', 'note']);
const VALID_UPDATE_KINDS = new Set(['apk', 'oci', 'stamp', 'pypi', 'manual']);
const VALID_ARCHES = new Set(['arm64', 'arm', 'amd64']);
const VALID_CPU = new Set(['low', 'medium', 'high']);
const VALID_AUTH_SETUP_KINDS = new Set(['audiobookshelf']);
const ID_RE = /^[a-z0-9][a-z0-9-]*$/;
const APK_PKG_RE = /^[a-z0-9._+-]+$/;
const PYPI_PKG_RE = /^[a-zA-Z0-9._-]+$/;
const OCI_DIGEST_RE = /^[^@]+@sha256:[0-9a-f]{64}$/;
const PNG_MAGIC = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);

function isPlainObject(v) {
  return v !== null && typeof v === 'object' && !Array.isArray(v);
}

function isNonEmptyString(v) {
  return typeof v === 'string' && v.length > 0;
}

function isStringArray(v) {
  return Array.isArray(v) && v.every(item => typeof item === 'string');
}

function isStringRecord(v) {
  return isPlainObject(v) && Object.values(v).every(val => typeof val === 'string');
}

function isSafeGuestPath(p) {
  return isNonEmptyString(p) && p.startsWith('/') && !p.split('/').includes('..');
}

function deepEqual(a, b) {
  if (a === b) return true;
  if (typeof a !== typeof b || typeof a !== 'object' || a === null || b === null) return false;
  if (Array.isArray(a) || Array.isArray(b)) {
    if (!Array.isArray(a) || !Array.isArray(b) || a.length !== b.length) return false;
    return a.every((item, i) => deepEqual(item, b[i]));
  }
  const keysA = Object.keys(a);
  const keysB = Object.keys(b);
  if (keysA.length !== keysB.length) return false;
  return keysA.every(k => Object.prototype.hasOwnProperty.call(b, k) && deepEqual(a[k], b[k]));
}

function normalizeTextLf(text) {
  return text.replace(/\r\n/g, '\n');
}

function normalizeLicenseBody(text) {
  return normalizeTextLf(text).replace(/\n+$/, '');
}

// --- JSON span scanners (preserve raw slices of unmigrated and unchanged entries) ----------

function skipWs(text, i) {
  while (i < text.length && /\s/.test(text[i])) i++;
  return i;
}

function scanStringEnd(text, start) {
  let i = start + 1;
  while (i < text.length) {
    const ch = text[i];
    if (ch === '\\') i += 2;
    else if (ch === '"') return i + 1;
    else i++;
  }
  throw new Error(`Unterminated JSON string at offset ${start}`);
}

function scanValueEnd(text, start) {
  const ch = text[start];
  if (ch === '"') return scanStringEnd(text, start);
  if (ch === '{' || ch === '[') {
    const stack = [ch === '{' ? '}' : ']'];
    let i = start + 1;
    while (i < text.length && stack.length > 0) {
      const c = text[i];
      if (c === '"') i = scanStringEnd(text, i);
      else if (c === '{') { stack.push('}'); i++; }
      else if (c === '[') { stack.push(']'); i++; }
      else if (c === '}' || c === ']') {
        if (c !== stack.pop()) throw new Error(`Mismatched JSON bracket "${c}" at offset ${i}`);
        i++;
      } else i++;
    }
    if (stack.length > 0) throw new Error(`Unterminated JSON container at offset ${start}`);
    return i;
  }
  let i = start;
  while (i < text.length && !/[\s,\]\}]/.test(text[i])) i++;
  return i;
}

/** Splits a top-level JSON array into raw element slices with parsed values. */
export function scanJsonArray(text) {
  let i = skipWs(text, 0);
  if (text[i] !== '[') throw new Error('apps.json must be a JSON array');
  i = skipWs(text, i + 1);
  const items = [];
  while (i < text.length && text[i] !== ']') {
    const start = i;
    const end = scanValueEnd(text, start);
    const raw = text.slice(start, end);
    const value = JSON.parse(raw);
    items.push({raw, value});
    i = skipWs(text, end);
    if (text[i] === ',') i = skipWs(text, i + 1);
    else if (text[i] !== ']') throw new Error(`Expected "," or "]" in apps.json at offset ${i}`);
  }
  if (text[i] !== ']') throw new Error('Unterminated JSON array in apps.json');
  return items;
}

/** Splits a top-level JSON object into raw property slices with parsed values. */
export function scanJsonObject(text) {
  let i = skipWs(text, 0);
  if (text[i] !== '{') throw new Error('resources.json must be a JSON object');
  i = skipWs(text, i + 1);
  const entries = [];
  while (i < text.length && text[i] !== '}') {
    if (text[i] !== '"') throw new Error(`Expected property name in resources.json at offset ${i}`);
    const keyStart = i;
    const keyEnd = scanStringEnd(text, keyStart);
    const key = JSON.parse(text.slice(keyStart, keyEnd));
    i = skipWs(text, keyEnd);
    if (text[i] !== ':') throw new Error(`Expected ":" after "${key}" in resources.json at offset ${i}`);
    const valStart = skipWs(text, i + 1);
    const valEnd = scanValueEnd(text, valStart);
    const value = JSON.parse(text.slice(valStart, valEnd));
    entries.push({key, value, raw: text.slice(keyStart, valEnd)});
    i = skipWs(text, valEnd);
    if (text[i] === ',') i = skipWs(text, i + 1);
    else if (text[i] !== '}') throw new Error(`Expected "," or "}" in resources.json at offset ${i}`);
  }
  if (text[i] !== '}') throw new Error('Unterminated JSON object in resources.json');
  return entries;
}

function formatAppEntry(app) {
  return JSON.stringify(app, null, 2).split('\n').map((line, i) => (i === 0 ? line : `  ${line}`)).join('\n');
}

function formatResourceEntry(id, resource) {
  const parts = [];
  const orderedKeys = ['ram', 'cpu', 'note', ...Object.keys(resource).filter(k => !RESOURCE_KEYS.has(k))];
  for (const k of orderedKeys) {
    if (Object.prototype.hasOwnProperty.call(resource, k)) {
      parts.push(`${JSON.stringify(k)}: ${JSON.stringify(resource[k])}`);
    }
  }
  return `${JSON.stringify(id)}: {${parts.join(', ')}}`;
}

// --- LICENSES.txt parser -------------------------------------------------------------------

/**
 * Splits LICENSES.txt into preamble + top-level underlined sections while preserving exact
 * separators so unrelated sections remain byte-for-byte unchanged.
 * A heading is a non-empty, unindented line preceded by a blank line (or BOF) and followed by
 * a line of 3+ `=` characters.
 */
export function parseLicenses(text) {
  const lines = normalizeTextLf(text).split('\n');
  const headerIndices = [];
  for (let i = 1; i < lines.length; i++) {
    if (!/^={3,}$/.test(lines[i])) continue;
    const prev = lines[i - 1];
    const prev2 = i > 1 ? lines[i - 2] : '';
    if (prev.length > 0 && !/^\s/.test(prev) && prev2 === '') {
      const prevHeader = headerIndices.length > 0 ? headerIndices[headerIndices.length - 1] : -1;
      if (prevHeader >= 0 && lines.slice(prevHeader + 2, i - 1).every(l => l === '')) continue;
      headerIndices.push(i - 1);
    }
  }
  if (headerIndices.length === 0) return {preamble: normalizeTextLf(text), sections: []};

  const preamble = headerIndices[0] === 0 ? '' : lines.slice(0, headerIndices[0]).join('\n') + '\n';
  const sections = [];
  for (let idx = 0; idx < headerIndices.length; idx++) {
    const start = headerIndices[idx];
    const end = idx + 1 < headerIndices.length ? headerIndices[idx + 1] : lines.length;
    const heading = lines[start];
    const underline = lines[start + 1];
    const rest = lines.slice(start + 2, end);

    let gapCount = 0;
    while (gapCount < rest.length && rest[gapCount] === '') gapCount++;
    let tailCount = 0;
    while (tailCount < rest.length - gapCount && rest[rest.length - 1 - tailCount] === '') tailCount++;

    const bodyLines = rest.slice(gapCount, rest.length - tailCount);
    const hasTrailingNewline = end < lines.length;
    const gapAfterUnderline = '\n'.repeat(gapCount + 1);
    const gapAfterSection = bodyLines.length === 0
      ? ''
      : '\n'.repeat(tailCount) + (hasTrailingNewline ? '\n' : '');
    sections.push({
      heading,
      underline,
      gapAfterUnderline,
      body: bodyLines.join('\n'),
      gapAfterSection,
    });
  }
  return {preamble, sections};
}

function serializeLicenses(parsed) {
  return parsed.preamble + parsed.sections
    .map(s => `${s.heading}\n${s.underline}${s.gapAfterUnderline}${s.body}${s.gapAfterSection}`)
    .join('');
}

// --- Manifest validation -------------------------------------------------------------------

function validateUpdate(app, err) {
  const u = app.update;
  if (!isPlainObject(u)) {
    err('app.update must be an object');
    return;
  }
  if (u.kind === 'oci-remote') {
    err('app.update.kind "oci-remote" is reserved for user containers');
    return;
  }
  if (!VALID_UPDATE_KINDS.has(u.kind)) {
    err(`app.update.kind must be one of ${[...VALID_UPDATE_KINDS].join(', ')}`);
    return;
  }
  if (u.kind === 'apk') {
    if (!Array.isArray(u.packages) || u.packages.length === 0) {
      err('app.update.packages must be a non-empty array for kind "apk"');
    } else {
      for (const pkg of u.packages) {
        if (typeof pkg !== 'string' || !APK_PKG_RE.test(pkg)) err(`invalid apk package name "${pkg}"`);
      }
      if (typeof app.install === 'string' && typeof u.packages[0] === 'string' && !app.install.includes(u.packages[0])) {
        err(`app.install must install primary apk package "${u.packages[0]}"`);
      }
    }
  } else if (u.kind === 'oci') {
    const entries = isPlainObject(app.images) ? Object.entries(app.images) : [];
    if (entries.length === 0) {
      err('app.images must be a non-empty object for kind "oci"');
    }
    for (const [key, ref] of entries) {
      if (typeof ref !== 'string') err(`app.images.${key} must be a string`);
      else {
        if (ref.endsWith(':latest')) err(`app.images.${key} must not use :latest (${ref})`);
        if (!OCI_DIGEST_RE.test(ref)) err(`app.images.${key} must be pinned by digest (${ref})`);
      }
    }
  } else if (u.kind === 'stamp') {
    if (!isSafeGuestPath(u.file)) err('app.update.file must be an absolute guest path without ".." for kind "stamp"');
    if (!isNonEmptyString(u.source) && !isNonEmptyString(u.target)) {
      err('app.update requires source or target for kind "stamp"');
    }
  } else if (u.kind === 'pypi') {
    if (typeof u.package !== 'string' || !PYPI_PKG_RE.test(u.package)) err('invalid app.update.package for kind "pypi"');
    if (!isSafeGuestPath(u.venv)) err('app.update.venv must be an absolute guest path without ".." for kind "pypi"');
    if (typeof app.install === 'string') {
      if (typeof u.venv === 'string' && !app.install.includes(u.venv)) err(`app.install must create venv "${u.venv}"`);
      if (typeof u.package === 'string' && !app.install.includes(u.package)) err(`app.install must install package "${u.package}"`);
    }
  }
}

/** Validates a single module manifest and optional icon metadata. Returns an array of error strings. */
export function validateManifest({dirName, manifest, hasIcon = false, iconBytes = null, iconLicensePath = null, iconLicenseText = null}) {
  const errors = [];
  const err = msg => errors.push(`${dirName}: ${msg}`);

  if (!ID_RE.test(dirName)) err('directory name must match /^[a-z0-9][a-z0-9-]*$/');
  if (dirName.startsWith('custom-')) err('ids starting with "custom-" are reserved for user containers');

  if (!isPlainObject(manifest)) {
    err('manifest.json must be a JSON object');
    return errors;
  }
  for (const key of Object.keys(manifest)) {
    if (!MANIFEST_KEYS.has(key)) err(`unknown top-level manifest field "${key}"`);
  }
  if (manifest.schemaVersion !== 1) err('schemaVersion must be 1');
  if (manifest.catalogOrder !== undefined && (!Number.isInteger(manifest.catalogOrder) || manifest.catalogOrder < 0)) {
    err('catalogOrder must be a non-negative integer');
  }

  const app = manifest.app;
  if (!isPlainObject(app)) {
    err('app must be an object');
  } else {
    if (!isNonEmptyString(app.id)) err('app.id must be a non-empty string');
    else if (app.id !== dirName) err(`app.id "${app.id}" must match directory name "${dirName}"`);
    if (typeof app.id === 'string' && app.id.startsWith('custom-')) err('app.id must not start with "custom-"');
    if (!isNonEmptyString(app.name)) err('app.name must be a non-empty string');
    if (!isNonEmptyString(app.description)) err('app.description must be a non-empty string');
    if (!Number.isInteger(app.port) || app.port < 1 || app.port > 65535) err('app.port must be an integer between 1 and 65535');
    if (!isNonEmptyString(app.install)) err('app.install must be a non-empty string');
    if (!isStringArray(app.run)) err('app.run must be an array of strings');

    if (app.size !== undefined && typeof app.size !== 'string') err('app.size must be a string');
    if (app.uninstall !== undefined && typeof app.uninstall !== 'string') err('app.uninstall must be a string');
    if (app.data !== undefined && !isStringArray(app.data)) err('app.data must be an array of strings');
    if (app.env !== undefined && !isStringRecord(app.env)) err('app.env must be an object of string values');
    if (app.images !== undefined && !isStringRecord(app.images)) err('app.images must be an object of string values');
    if (app.openable !== undefined && typeof app.openable !== 'boolean') err('app.openable must be a boolean');
    if (app.setupNotice !== undefined && typeof app.setupNotice !== 'boolean') err('app.setupNotice must be a boolean');

    if (app.arches !== undefined) {
      if (!isStringArray(app.arches) || app.arches.length === 0) err('app.arches must be a non-empty array of strings');
      else {
        for (const a of app.arches) {
          if (!VALID_ARCHES.has(a)) err(`app.arches contains unsupported arch "${a}"`);
        }
      }
    }
    if (app.after !== undefined) {
      if (!isStringArray(app.after) || app.after.length === 0) err('app.after must be a non-empty array of strings');
      else {
        if (new Set(app.after).size !== app.after.length) err('app.after must not repeat ids');
        if (app.after.includes(app.id)) err('app.after must not include its own id');
      }
    }
    if (app.storage !== undefined) {
      if (!isPlainObject(app.storage) || !isSafeGuestPath(app.storage.path)) {
        err('app.storage must be an object with an absolute path without ".."');
      } else {
        if (app.storage.label !== undefined && typeof app.storage.label !== 'string') err('app.storage.label must be a string');
        if (app.storage.shared !== undefined && typeof app.storage.shared !== 'string') err('app.storage.shared must be a string');
      }
    }
    if (app.notice !== undefined) {
      if (!isPlainObject(app.notice) || !isNonEmptyString(app.notice.text)) {
        err('app.notice must be an object with non-empty text');
      } else {
        if (app.notice.pattern !== undefined && typeof app.notice.pattern !== 'string') err('app.notice.pattern must be a string');
        if (app.notice.fields !== undefined) {
          if (!isPlainObject(app.notice.fields)) err('app.notice.fields must be an object');
          else {
            for (const [k, f] of Object.entries(app.notice.fields)) {
              if (!isPlainObject(f) || !isNonEmptyString(f.file)) err(`app.notice.fields.${k} must have a non-empty file`);
              if (isPlainObject(f) && f.pattern !== undefined && typeof f.pattern !== 'string') {
                err(`app.notice.fields.${k}.pattern must be a string`);
              }
            }
          }
        }
      }
    }
    if (app.connection !== undefined) {
      if (!isPlainObject(app.connection) || !isNonEmptyString(app.connection.username) || !isNonEmptyString(app.connection.passwordFile)) {
        err('app.connection must be an object with non-empty username and passwordFile');
      }
    }
    if (app.authSetup !== undefined) {
      if (!isPlainObject(app.authSetup) || !VALID_AUTH_SETUP_KINDS.has(app.authSetup.kind)) {
        err(`app.authSetup.kind must be one of ${[...VALID_AUTH_SETUP_KINDS].join(', ')}`);
      } else if (app.authSetup.kind === 'audiobookshelf' && !isNonEmptyString(app.authSetup.dataDir)) {
        err('app.authSetup.dataDir must be a non-empty string for audiobookshelf');
      }
    }
    if (app.gate !== undefined) {
      const g = app.gate;
      if (!isPlainObject(g)) err('app.gate must be an object');
      else {
        if (!Number.isInteger(g.internalPort) || g.internalPort < 1024 || g.internalPort > 65535 || g.internalPort === app.port) {
          err('app.gate.internalPort must be a different integer between 1024 and 65535');
        }
        if (!isNonEmptyString(g.auth)) err('app.gate.auth must be a non-empty string');
        if (!isSafeGuestPath(g.authFile)) err('app.gate.authFile must be an absolute path without ".."');
        if (g.rewriteHost !== undefined && typeof g.rewriteHost !== 'boolean') err('app.gate.rewriteHost must be a boolean');
      }
    }
    if (app.services !== undefined) {
      if (!Array.isArray(app.services)) err('app.services must be an array');
      else {
        for (const [i, svc] of app.services.entries()) {
          if (!isPlainObject(svc) || !isNonEmptyString(svc.name)) err(`app.services[${i}].name must be a non-empty string`);
          else {
            if (svc.image !== undefined && typeof svc.image !== 'string') err(`app.services[${i}].image must be a string`);
            if (svc.run !== undefined && !isStringArray(svc.run)) err(`app.services[${i}].run must be an array of strings`);
            if (svc.args !== undefined && !isStringArray(svc.args)) err(`app.services[${i}].args must be an array of strings`);
            if (svc.env !== undefined && !isStringRecord(svc.env)) err(`app.services[${i}].env must be an object of string values`);
            if (svc.sysvipc !== undefined && typeof svc.sysvipc !== 'boolean') err(`app.services[${i}].sysvipc must be a boolean`);
            if (svc.binds !== undefined) {
              if (!Array.isArray(svc.binds) || !svc.binds.every(b => Array.isArray(b) && b.length === 2 && isStringArray(b))) {
                err(`app.services[${i}].binds must be an array of [src, dest] string pairs`);
              }
            }
          }
        }
      }
    }
    validateUpdate(app, err);
  }

  if (manifest.resources !== undefined) {
    const r = manifest.resources;
    if (!isPlainObject(r)) err('resources must be an object');
    else {
      if (!isNonEmptyString(r.ram) || !/\d/.test(r.ram)) err('resources.ram must be a non-empty string containing a digit');
      if (!VALID_CPU.has(r.cpu)) err('resources.cpu must be "low", "medium", or "high"');
      if (!isNonEmptyString(r.note) || !r.note.endsWith('.')) err('resources.note must be a non-empty string ending with "."');
    }
  }

  if (hasIcon) {
    if (iconBytes && (iconBytes.length < PNG_MAGIC.length || !iconBytes.subarray(0, PNG_MAGIC.length).equals(PNG_MAGIC))) {
      err('icon.png is not a valid PNG file');
    }
    if (!isPlainObject(manifest.iconLicense)) {
      err('iconLicense is required when icon.png is present');
    } else {
      const lic = manifest.iconLicense;
      for (const key of Object.keys(lic)) {
        if (!ICON_LICENSE_KEYS.has(key)) err(`unknown iconLicense field "${key}"`);
      }
      if (!isNonEmptyString(lic.section)) err('iconLicense.section must be a non-empty string');
      if (lic.license !== undefined && !isNonEmptyString(lic.license)) err('iconLicense.license must be a non-empty string');
      if (lic.upstream !== undefined && !isNonEmptyString(lic.upstream)) err('iconLicense.upstream must be a non-empty string');
      if (lic.file !== undefined) {
        if (!isNonEmptyString(lic.file) || path.isAbsolute(lic.file) || lic.file.split(/[\\/]/).includes('..')) {
          err('iconLicense.file must be a relative path inside the module directory');
        } else if (iconLicensePath === null || iconLicenseText === null) {
          err(`iconLicense.file "${lic.file}" does not exist`);
        } else if (!normalizeLicenseBody(iconLicenseText).trim()) {
          err(`iconLicense.file "${lic.file}" is empty`);
        }
      }
    }
  } else if (manifest.iconLicense !== undefined) {
    err('iconLicense must not be set when icon.png is absent');
  }

  return errors;
}

// --- Loading & merging ---------------------------------------------------------------------

/** Loads and validates every manifest directory under <root>/modules/. */
export function loadManifests(root = DEFAULT_ROOT) {
  const modulesDir = path.join(root, 'modules');
  if (!fs.existsSync(modulesDir)) return [];

  const entries = fs.readdirSync(modulesDir, {withFileTypes: true})
    .filter(d => d.isDirectory())
    .sort((a, b) => a.name.localeCompare(b.name));

  const errors = [];
  const manifests = [];
  const seenIds = new Map();
  const seenOrders = new Map();

  for (const dirent of entries) {
    const dirName = dirent.name;
    const modDir = path.join(modulesDir, dirName);
    const manifestFile = path.join(modDir, 'manifest.json');
    if (!fs.existsSync(manifestFile)) {
      errors.push(`${dirName}: missing manifest.json`);
      continue;
    }

    let manifest;
    try {
      manifest = JSON.parse(fs.readFileSync(manifestFile, 'utf8'));
    } catch (e) {
      errors.push(`${dirName}: invalid JSON in manifest.json (${e.message})`);
      continue;
    }

    const iconFile = path.join(modDir, 'icon.png');
    const hasIcon = fs.existsSync(iconFile);
    const iconBytes = hasIcon ? fs.readFileSync(iconFile) : null;

    let iconLicensePath = null;
    let iconLicenseText = null;
    const licFile = isPlainObject(manifest?.iconLicense) ? manifest.iconLicense.file : undefined;
    if (isNonEmptyString(licFile) && !path.isAbsolute(licFile) && !licFile.split(/[\\/]/).includes('..')) {
      const candidate = path.resolve(modDir, licFile);
      const rel = path.relative(modDir, candidate);
      if (!rel.startsWith('..') && !path.isAbsolute(rel) && fs.existsSync(candidate) && fs.statSync(candidate).isFile()) {
        iconLicensePath = candidate;
        iconLicenseText = fs.readFileSync(candidate, 'utf8');
      }
    }

    const modErrors = validateManifest({dirName, manifest, hasIcon, iconBytes, iconLicensePath, iconLicenseText});
    errors.push(...modErrors);

    const parsedId = isPlainObject(manifest?.app) && isNonEmptyString(manifest.app.id) ? manifest.app.id : null;
    if (parsedId !== null) {
      if (seenIds.has(parsedId)) {
        errors.push(`duplicate module id "${parsedId}" (found in "${seenIds.get(parsedId)}" and "${dirName}")`);
        continue;
      }
      seenIds.set(parsedId, dirName);
    }

    if (modErrors.length > 0) continue;

    const id = manifest.app.id;

    if (manifest.catalogOrder !== undefined) {
      if (seenOrders.has(manifest.catalogOrder)) {
        errors.push(`duplicate catalogOrder ${manifest.catalogOrder} for "${seenOrders.get(manifest.catalogOrder)}" and "${id}"`);
        continue;
      }
      seenOrders.set(manifest.catalogOrder, id);
    }

    manifests.push({
      id,
      dir: modDir,
      manifest,
      catalogOrder: manifest.catalogOrder,
      app: manifest.app,
      resources: manifest.resources,
      iconBytes,
      iconLicense: manifest.iconLicense ?? null,
      iconLicenseBody: iconLicenseText !== null ? normalizeLicenseBody(iconLicenseText) : null,
    });
  }

  if (errors.length > 0) {
    throw new Error(`Module manifest validation failed:\n${errors.map(e => `  - ${e}`).join('\n')}`);
  }
  return manifests;
}

/** Merges migrated manifests into apps.json text, preserving unmigrated and unchanged raw slices. */
export function mergeAppsJson(existingText, manifests) {
  const existingItems = scanJsonArray(existingText);
  const existingById = new Map();
  for (const item of existingItems) {
    const id = item.value?.id;
    if (!isNonEmptyString(id)) throw new Error('apps.json contains an entry without a string id');
    if (existingById.has(id)) throw new Error(`apps.json contains duplicate id "${id}"`);
    existingById.set(id, item);
  }

  const byId = new Map(manifests.map(m => [m.id, m]));
  const result = [];
  const driftedIds = [];

  // Keep unmigrated entries and migrated entries without an explicit catalogOrder in their original order.
  for (const item of existingItems) {
    const id = item.value.id;
    const mod = byId.get(id);
    if (!mod) {
      result.push({id, raw: item.raw});
      continue;
    }
    if (mod.catalogOrder !== undefined) continue;
    if (deepEqual(item.value, mod.app)) {
      result.push({id, raw: item.raw});
    } else {
      result.push({id, raw: formatAppEntry(mod.app)});
      driftedIds.push(id);
    }
  }

  // Insert migrated entries with catalogOrder deterministically at their target slot.
  const ordered = manifests.filter(m => m.catalogOrder !== undefined)
    .sort((a, b) => a.catalogOrder - b.catalogOrder || a.id.localeCompare(b.id));
  for (const mod of ordered) {
    const existing = existingById.get(mod.id);
    const same = existing && deepEqual(existing.value, mod.app);
    const raw = same ? existing.raw : formatAppEntry(mod.app);
    if (!same) driftedIds.push(mod.id);
    result.splice(Math.min(mod.catalogOrder, result.length), 0, {id: mod.id, raw});
  }

  // Append brand-new migrated entries without catalogOrder sorted by id.
  const appended = manifests.filter(m => m.catalogOrder === undefined && !existingById.has(m.id))
    .sort((a, b) => a.id.localeCompare(b.id));
  for (const mod of appended) {
    result.push({id: mod.id, raw: formatAppEntry(mod.app)});
    driftedIds.push(mod.id);
  }

  // Check if order changed for any migrated module.
  const existingIds = existingItems.map(i => i.value.id);
  const nextIds = result.map(i => i.id);
  if (existingIds.length !== nextIds.length || existingIds.some((id, idx) => id !== nextIds[idx])) {
    for (const id of byId.keys()) {
      const prevIdx = existingIds.indexOf(id);
      const nextIdx = nextIds.indexOf(id);
      if (prevIdx !== nextIdx && !driftedIds.includes(id)) driftedIds.push(id);
    }
  }

  const output = result.length === 0 ? '[]\n' : `[\n  ${result.map(r => r.raw).join(',\n  ')}\n]\n`;
  return {content: output, changed: output !== existingText, driftedIds};
}

/** Merges migrated resource entries into resources.json text, preserving unmigrated raw slices. */
export function mergeResourcesJson(existingText, manifests) {
  const existingEntries = scanJsonObject(existingText);
  const existingKeys = new Set();
  for (const entry of existingEntries) {
    if (existingKeys.has(entry.key)) throw new Error(`resources.json contains duplicate key "${entry.key}"`);
    existingKeys.add(entry.key);
  }
  const byId = new Map(manifests.filter(m => m.resources !== undefined).map(m => [m.id, m]));
  const seen = new Set();
  const lines = [];
  const driftedIds = [];

  for (const entry of existingEntries) {
    const mod = byId.get(entry.key);
    if (!mod) {
      lines.push(`  ${entry.raw}`);
      continue;
    }
    seen.add(entry.key);
    if (deepEqual(entry.value, mod.resources)) {
      lines.push(`  ${entry.raw}`);
    } else {
      lines.push(`  ${formatResourceEntry(mod.id, mod.resources)}`);
      driftedIds.push(mod.id);
    }
  }

  const added = [...byId.values()]
    .filter(m => !seen.has(m.id))
    .sort((a, b) => (a.catalogOrder ?? Number.MAX_SAFE_INTEGER) - (b.catalogOrder ?? Number.MAX_SAFE_INTEGER) || a.id.localeCompare(b.id));
  for (const mod of added) {
    lines.push(`  ${formatResourceEntry(mod.id, mod.resources)}`);
    driftedIds.push(mod.id);
  }

  const output = lines.length === 0 ? '{}\n' : `{\n${lines.join(',\n')}\n}\n`;
  return {content: output, changed: output !== existingText, driftedIds};
}

/** Validates and merges iconLicense sections into LICENSES.txt without disturbing other sections. */
export function mergeLicensesText(existingText, manifests) {
  const normalizedExisting = normalizeTextLf(existingText);
  const parsed = parseLicenses(normalizedExisting);
  const sectionByHeading = new Map(parsed.sections.map(s => [s.heading, s]));
  const desiredBySection = new Map();
  const driftedIds = [];
  const errors = [];

  for (const mod of manifests) {
    if (!mod.iconLicense) continue;
    const {section} = mod.iconLicense;
    if (mod.iconLicenseBody !== null) {
      const prev = desiredBySection.get(section);
      if (prev && prev.body !== mod.iconLicenseBody) {
        errors.push(`conflicting iconLicense.file contents for section "${section}" (${prev.id} vs ${mod.id})`);
        continue;
      }
      desiredBySection.set(section, {id: mod.id, body: mod.iconLicenseBody, ids: [...(prev?.ids ?? []), mod.id]});
    } else if (!sectionByHeading.has(section)) {
      errors.push(`${mod.id}: iconLicense.section "${section}" not found in LICENSES.txt; provide iconLicense.file`);
    }
  }

  if (errors.length > 0) {
    throw new Error(`Icon license validation failed:\n${errors.map(e => `  - ${e}`).join('\n')}`);
  }

  for (const [heading, desired] of desiredBySection.entries()) {
    const existing = sectionByHeading.get(heading);
    if (existing) {
      if (existing.body !== desired.body) {
        if (existing.body === '' && existing.gapAfterSection === '') {
          const isLast = parsed.sections[parsed.sections.length - 1] === existing;
          existing.gapAfterSection = isLast ? '\n' : '\n\n';
        }
        existing.body = desired.body;
        driftedIds.push(...desired.ids);
      }
    } else {
      if (parsed.sections.length > 0) {
        const last = parsed.sections[parsed.sections.length - 1];
        last.gapAfterSection = '\n\n';
      } else if (parsed.preamble && !parsed.preamble.endsWith('\n\n')) {
        parsed.preamble = parsed.preamble.replace(/\n*$/, '\n\n');
      }
      parsed.sections.push({
        heading,
        underline: '='.repeat(Math.min(Math.max(heading.length, 3), 67)),
        gapAfterUnderline: '\n\n',
        body: desired.body,
        gapAfterSection: '\n',
      });
      driftedIds.push(...desired.ids);
    }
  }

  const output = serializeLicenses(parsed);
  return {content: output, changed: output !== normalizedExisting, driftedIds: [...new Set(driftedIds)]};
}

/** Runs validation + generation (or drift checking when check=true) against [root]. */
export function buildModules({root = DEFAULT_ROOT, check = false} = {}) {
  const manifests = loadManifests(root);
  const assetsDir = path.join(root, 'app/src/main/assets');
  const appsFile = path.join(assetsDir, 'apps.json');
  const resourcesFile = path.join(assetsDir, 'resources.json');
  const iconsDir = path.join(assetsDir, 'module-icons');
  const licensesFile = path.join(iconsDir, 'LICENSES.txt');

  const drifts = [];
  const written = [];

  const appsExisting = fs.readFileSync(appsFile, 'utf8');
  const appsMerged = mergeAppsJson(appsExisting, manifests);
  if (appsMerged.changed) {
    if (check) drifts.push({file: 'app/src/main/assets/apps.json', ids: appsMerged.driftedIds});
    else { fs.writeFileSync(appsFile, appsMerged.content, 'utf8'); written.push('app/src/main/assets/apps.json'); }
  }

  const resExisting = fs.readFileSync(resourcesFile, 'utf8');
  const resMerged = mergeResourcesJson(resExisting, manifests);
  if (resMerged.changed) {
    if (check) drifts.push({file: 'app/src/main/assets/resources.json', ids: resMerged.driftedIds});
    else { fs.writeFileSync(resourcesFile, resMerged.content, 'utf8'); written.push('app/src/main/assets/resources.json'); }
  }

  for (const mod of manifests) {
    const dest = path.join(iconsDir, `${mod.id}.png`);
    const rel = `app/src/main/assets/module-icons/${mod.id}.png`;
    if (mod.iconBytes) {
      const same = fs.existsSync(dest) && fs.readFileSync(dest).equals(mod.iconBytes);
      if (!same) {
        if (check) drifts.push({file: rel, ids: [mod.id]});
        else {
          fs.mkdirSync(iconsDir, {recursive: true});
          fs.writeFileSync(dest, mod.iconBytes);
          written.push(rel);
        }
      }
    } else if (fs.existsSync(dest)) {
      if (check) drifts.push({file: rel, ids: [mod.id], reason: 'stale icon (modules/' + mod.id + '/icon.png is absent)'});
      else {
        fs.unlinkSync(dest);
        written.push(rel);
      }
    }
  }

  if (manifests.some(m => m.iconLicense)) {
    const licExisting = fs.existsSync(licensesFile) ? fs.readFileSync(licensesFile, 'utf8') : '';
    const licMerged = mergeLicensesText(licExisting, manifests);
    if (licMerged.changed) {
      if (check) drifts.push({file: 'app/src/main/assets/module-icons/LICENSES.txt', ids: licMerged.driftedIds});
      else {
        fs.mkdirSync(iconsDir, {recursive: true});
        fs.writeFileSync(licensesFile, licMerged.content, 'utf8');
        written.push('app/src/main/assets/module-icons/LICENSES.txt');
      }
    }
  }

  return {manifests: manifests.map(m => m.id), drifts, written};
}

function parseArgs(argv) {
  const opts = {check: false, root: DEFAULT_ROOT};
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === '--check') opts.check = true;
    else if (a === '--root') {
      const val = argv[++i];
      if (!val) throw new Error('--root requires a directory path');
      opts.root = path.resolve(val);
    } else if (a === '-h' || a === '--help') {
      opts.help = true;
    } else {
      throw new Error(`unknown option "${a}"`);
    }
  }
  return opts;
}

function main() {
  const opts = parseArgs(process.argv.slice(2));
  if (opts.help) {
    console.log(fs.readFileSync(fileURLToPath(import.meta.url), 'utf8').split('\n').slice(1, 16).map(l => l.replace(/^\/\/ ?/, '')).join('\n'));
    return;
  }
  const result = buildModules(opts);
  if (opts.check) {
    if (result.drifts.length > 0) {
      console.error('Generated module assets are out of sync with modules/*/:');
      for (const d of result.drifts) {
        const detail = d.reason ?? `modules: ${d.ids.join(', ')}`;
        console.error(`  - ${d.file} (${detail})`);
      }
      console.error('Run: node tools/build-modules.mjs');
      process.exitCode = 1;
      return;
    }
    console.log(`Module manifests OK (${result.manifests.length} checked: ${result.manifests.join(', ')})`);
    return;
  }
  if (result.written.length === 0) {
    console.log(`Module assets already up to date (${result.manifests.length} manifests: ${result.manifests.join(', ')})`);
  } else {
    console.log(`Updated ${result.written.length} file(s): ${result.written.join(', ')}`);
  }
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try { main(); } catch (e) { console.error(e.message); process.exitCode = 1; }
}
