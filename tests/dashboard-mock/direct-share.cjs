'use strict';

const {randomBytes, timingSafeEqual} = require('node:crypto');
const API = '/api/direct-share';
const LOBBY_ACTIONS = new Set(['enter', 'devices', 'connect', 'depart']);
const ACTIONS = new Set(['create', 'join', 'signal', 'poll', 'leave', ...LOBBY_ACTIONS]);
const ASSETS = {'/share': 'direct-share.html', '/share/': 'direct-share.html', '/share/app.js': 'direct-share.js'};
const NO_STORE = {'Cache-Control': 'no-store', 'Referrer-Policy': 'no-referrer'};
const PAGE_HEADERS = {...NO_STORE,
  'Content-Security-Policy': "default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; connect-src 'self'; img-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'",
  'X-Content-Type-Options': 'nosniff', 'X-Frame-Options': 'DENY'};

function browserAllowed(headers) {
  if (headers['sec-fetch-site'] === 'cross-site') return false;
  if (headers.origin) {
    const authority = /^https?:\/\/([^/?#@]+)$/.exec(headers.origin)?.[1];
    if (authority?.toLowerCase() !== headers.host?.toLowerCase()) return false;
  }
  return headers['x-homedroid-request'] === '1' || /^Bearer .{1,128}$/i.test(headers.authorization || '');
}

const secret = bytes => randomBytes(bytes).toString('hex');
const matches = (expected, token) => !!expected && timingSafeEqual(Buffer.from(expected, 'hex'), Buffer.from(token, 'hex'));
const fields = (obj, keys) => obj && typeof obj === 'object' && !Array.isArray(obj) &&
  Object.keys(obj).length === keys.length && keys.every(key => Object.hasOwn(obj, key));
const fail = (code, message) => { throw Object.assign(new Error(message), {code}); };
const unavailable = () => fail(404, 'Share room unavailable');
const invalid = () => fail(400, 'Invalid share request');
const conflict = () => fail(409, 'Share room state changed');
const ok = {ok: true};

function validSdp(sdp) {
  if (typeof sdp !== 'string' || sdp.length > 32 * 1024) return false;
  const lines = sdp.replace(/(?:\r?\n)+$/, '').split(/\r?\n/);
  if (lines[0] !== 'v=0' || !lines.every(line => /^[a-z]=[ -~]*$/.test(line))) return false;
  const media = lines.filter(line => line.startsWith('m='));
  return media.length === 1 && /^m=application [0-9]+ (?:UDP|TCP)\/DTLS\/SCTP webrtc-datachannel$/.test(media[0]) &&
    lines.some(line => /^a=fingerprint:sha-256 ([0-9a-f]{2}:){31}[0-9a-f]{2}$/i.test(line)) &&
    lines.filter(line => line.startsWith('a=candidate:')).every(line => {
      const candidate = line.split(' ', 8);
      return candidate[6] === 'typ' && candidate[7] === 'host';
    });
}

function createDirectShare() {
  const rooms = new Map(), visitors = new Map();
  const newId = entries => {
    let id;
    do { id = secret(16); } while (entries.has(id));
    return id;
  };
  function newRoom(now, invite) {
    if (rooms.size >= 32) fail(429, 'Too many share rooms');
    const room = newId(rooms);
    const entry = {host: secret(32), invite, until: now + 5 * 60_000, offer: null, answer: null, closed: false};
    rooms.set(room, entry);
    return {room, entry};
  }
  function close(id, now) {
    for (const visitor of visitors.values()) if (visitor.seat?.room === id) visitor.seat = null;
    const room = rooms.get(id);
    if (room && !room.closed) Object.assign(room, {closed: true, until: Math.min(room.until, now + 15_000), invite: null, offer: null, answer: null});
  }
  const idPattern = /^[0-9a-f]{32}$/;
  function lobby(action, body, scope, now) {
    if (!scope) fail(403, 'LAN required');
    if (action === 'enter') {
      if (!fields(body, ['kind']) || !['phone','tablet','computer','browser'].includes(body.kind)) invalid();
      if (visitors.size >= 48) fail(429, 'Too many devices');
      const device = newId(visitors), key = secret(32);
      visitors.set(device, {key, scope, kind: body.kind, until: now + 30_000, seat: null});
      return {device, key};
    }
    if (!fields(body, action === 'connect' ? ['device','key','peer'] : ['device','key']) ||
        !idPattern.test(body.device) || !/^[0-9a-f]{64}$/.test(body.key)) invalid();
    const visitor = visitors.get(body.device);
    if (!visitor || visitor.scope !== scope || !matches(visitor.key, body.key)) unavailable();
    visitor.until = now + 30_000;
    if (action === 'devices') {
      const peers = [...visitors].filter(([id, other]) => id !== body.device && other.scope === scope)
        .map(([id, other]) => ({id, kind: other.kind, busy: !!other.seat}));
      return {peers, connection: visitor.seat};
    }
    if (action === 'depart') {
      if (visitor.seat) close(visitor.seat.room, now);
      visitors.delete(body.device);
      return ok;
    }
    if (typeof body.peer !== 'string' || !idPattern.test(body.peer) || body.peer === body.device) invalid();
    if (visitor.seat) {
      if (visitor.seat.peer.id !== body.peer) conflict();
      return visitor.seat;
    }
    const other = visitors.get(body.peer);
    if (!other || other.scope !== scope) unavailable();
    if (other.seat) conflict();
    const {room, entry} = newRoom(now, null);
    entry.guest = secret(32);
    other.seat = {room, token: entry.guest, host: false, peer: {id: body.device, kind: visitor.kind}};
    return visitor.seat = {room, token: entry.host, host: true, peer: {id: body.peer, kind: other.kind}};
  }
  return (action, body, scope) => {
    const now = Date.now();
    for (const [id, room] of rooms) if (room.until <= now) rooms.delete(id);
    for (const [id, visitor] of visitors) if (visitor.until <= now) visitors.delete(id);
    if (LOBBY_ACTIONS.has(action)) return lobby(action, body, scope, now);
    if (action === 'create') {
      if (!fields(body, [])) invalid();
      const {room, entry} = newRoom(now, secret(32));
      return {room, token: entry.host, invite: entry.invite};
    }
    if (!fields(body, action === 'signal' ? ['room', 'token', 'description'] : ['room', 'token']) ||
      typeof body.room !== 'string' || !/^[0-9a-f]{32}$/.test(body.room) ||
      typeof body.token !== 'string' || !/^[0-9a-f]{64}$/.test(body.token)) invalid();
    const room = rooms.get(body.room);
    if (!room) {
      if (action === 'leave' && [...visitors.values()].some(v => v.seat?.room === body.room && matches(v.seat.token, body.token))) {
        close(body.room, now);
        return ok;
      }
      unavailable();
    }
    if (action === 'join') {
      if (!matches(room.invite, body.token)) unavailable();
      room.invite = null;
      room.guest = secret(32);
      return {token: room.guest};
    }
    const host = matches(room.host, body.token);
    if (!host && !matches(room.guest, body.token)) unavailable();
    if (action === 'poll') return {joined: !!room.guest, description: host ? room.answer : room.offer, closed: room.closed};
    if (action === 'leave') {
      close(body.room, now);
      return ok;
    }
    const description = body.description;
    if (!fields(description, ['type', 'sdp']) || !['offer', 'answer'].includes(description.type) || !validSdp(description.sdp)) invalid();
    const side = host ? 'offer' : 'answer';
    if (room.closed || description.type !== side || !host && !room.offer || room[side] && room[side].sdp !== description.sdp) conflict();
    room[side] = {type: description.type, sdp: description.sdp};
    return ok;
  };
}

module.exports = {API, ACTIONS, LOBBY_ACTIONS, ASSETS, NO_STORE, PAGE_HEADERS, browserAllowed, createDirectShare};
