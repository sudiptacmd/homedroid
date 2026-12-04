'use strict';

const {randomBytes, timingSafeEqual} = require('node:crypto');
const API = '/api/direct-share';
const ACTIONS = new Set(['create', 'join', 'signal', 'poll', 'leave']);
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
  const rooms = new Map();
  return (action, body) => {
    const now = Date.now();
    for (const [id, room] of rooms) if (room.until <= now) rooms.delete(id);
    if (action === 'create') {
      if (!fields(body, [])) invalid();
      if (rooms.size >= 32) fail(429, 'Too many share rooms');
      let room;
      do { room = secret(16); } while (rooms.has(room));
      const token = secret(32), invite = secret(32);
      rooms.set(room, {host: token, invite, until: now + 5 * 60_000, offer: null, answer: null, closed: false});
      return {room, token, invite};
    }
    if (!fields(body, action === 'signal' ? ['room', 'token', 'description'] : ['room', 'token']) ||
      typeof body.room !== 'string' || !/^[0-9a-f]{32}$/.test(body.room) ||
      typeof body.token !== 'string' || !/^[0-9a-f]{64}$/.test(body.token)) invalid();
    const room = rooms.get(body.room);
    if (!room) unavailable();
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
      if (!room.closed) Object.assign(room, {closed: true, until: Math.min(room.until, now + 15_000), invite: null, offer: null, answer: null});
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

module.exports = {API, ACTIONS, ASSETS, NO_STORE, PAGE_HEADERS, browserAllowed, createDirectShare};
