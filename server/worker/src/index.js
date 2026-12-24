/**
 * The server of Taillight, a Cloudflare Worker (Free plan). The app was called Audio Router up to
 * version 0.6; the names inside (addresses, headers, link scheme) stayed as they were.
 *
 * Cloudflare does sign-in, contacts, messages, call and group-call setup; Firebase is used only
 * to send the pushes that wake a phone (FCM).
 *
 *   GET  /                       health check (no auth): {"ok","service","version","push","turn"}
 *   GET  /add/{code}             a small page for shared "add me" links; opens the app
 *   POST /v1/register            {"name","pushToken"?,"key"?} -> {"uid","secret","name","code"} (no auth)
 *   POST /v1/me                  {"name"?,"pushToken"?,"key"?,"status"?:"riding"|""} -> {"uid","name","code"}
 *   POST /v1/me/code             -> {"code"}: a new friend code; the old one stops working
 *   GET  /v1/people              -> {"people":[{"uid","name","seenAt","key","status","statusAt"}],"code"}
 *   POST /v1/contacts            {"code"} -> {"person","added"}: you and the code's owner become contacts
 *   POST /v1/contacts/remove     {"uid"} -> {"ok","removed"}: ends the contact both ways
 *   GET  /v1/ice                 -> {"iceServers":[...],"ttl"}
 *   POST /v1/messages            {"to","id","kind":"msg"|"rcpt","body","blob"?} -> {"seq","ts","pushed"}
 *   GET  /v1/inbox               -> {"messages":[{"seq","id","from","kind","body","blob","ts"}],"more"}
 *   POST /v1/inbox/ack           {"upTo"?,"ids"?:[ids],"blobs"?:[ids]} -> {"ok","more"}: deletes what the phone has saved
 *   POST /v1/blobs?to=<uid>      raw bytes (at most 1.5 MB, encrypted by the phone) -> {"id"}
 *   GET  /v1/blobs/{id}          -> the bytes; only files sent to you
 *   POST /v1/calls               {"callId","to","offer":{"sdp"}} -> {"callId","ring","reason"?}
 *   GET  /v1/calls/{id}          -> {"call":CallView}
 *   POST /v1/calls/{id}          {"type":"accept"|"decline"|"busy"|"cancel"|"missed"|"end"|
 *                                         "offer"|"answer"|"candidates", ...}
 *   GET  /v1/calls/{id}/ws       WebSocket (?after=<seq>): server sends {"t":"state","call"} and
 *                                {"t":"candidate","seq",...}; the phone sends "ping" right after
 *                                opening and every ~15 s, and gets "pong"
 *   POST /v1/rooms               {"roomId","kind":"call"|"ride","name"?,"invite":[uids]} -> {"room"}
 *   GET  /v1/rooms/{id}          -> {"room":RoomView}
 *   POST /v1/rooms/{id}          {"type":"invite","invite":[uids]} -> {"room"}
 *   GET  /v1/rooms/{id}/ws       WebSocket for a group call or ride (see room.js)
 *   POST /v1/live                {"liveId","to":[uids]} -> {"live":LiveView}: shares a ride with these contacts
 *   POST /v1/live/{id}           {"type":"add","to":[uids]} | {"type":"remove","uid"} | {"type":"end"}, the rider only
 *   GET  /v1/live/{id}/ws        ?from=<piece>, WebSocket for the rider and the followers (see live.js)
 *
 * Every /v1 request except register needs "Authorization: Bearer <uid>.<secret>". People can
 * only call, message and invite their contacts.
 *
 * Message bodies and files are encrypted end to end by the phones: the server stores them
 * until delivered and can't read them.
 *
 * Secrets: FIREBASE_SERVICE_ACCOUNT (the whole service-account JSON file), TURN_KEY_ID,
 * TURN_KEY_API_TOKEN. Optional vars for tests: FCM_BASE_URL, OAUTH_TOKEN_URL, TURN_BASE_URL.
 * Durable Objects: DIRECTORY (class Directory, one object), CALLS (class Call, one per call),
 * INBOX (class Inbox, one per person), ROOMS (class Room, one per group call or ride) and
 * LIVES (class Live, one per ride shared live).
 * Push tokens and secrets are never logged or sent back.
 */

import { Call, MAX_SDP, UID_HEADER } from './call.js';
import { Directory, STATUSES } from './directory.js';
import { contactPush, messagePush, roomPush, sendFcm, serviceAccount, validationMessage } from './fcm.js';
import { Inbox, KINDS as MESSAGE_KINDS, MAX_BLOB, MAX_BODY as MAX_MESSAGE_BODY } from './inbox.js';
import { Live, MAX_FOLLOWERS, UID_HEADER as LIVE_UID_HEADER } from './live.js';
import { Room, KINDS as ROOM_KINDS, MAX_MEMBERS, UID_HEADER as ROOM_UID_HEADER } from './room.js';
import { ICON } from './icon.js';
import { iceServers, turnConfigured } from './turn.js';
import {
  BLOB_ID_RE,
  CALL_ID_RE,
  CORS,
  HttpError,
  KEY_RE,
  MAX_PUSH_TOKEN,
  SERVER_VERSION,
  LIVE_ID_RE,
  MSG_ID_RE,
  ROOM_ID_RE,
  SECRET_RE,
  UID_RE,
  callStub,
  cleanName,
  describe,
  directoryStub,
  fail,
  inboxStub,
  json,
  liveStub,
  normalizeCode,
  randomId,
  readBody,
  roomStub,
  sha256Hex,
  timingSafeEqual,
} from './util.js';

// Only handlers and Durable Object classes may be exported from this module (workerd refuses
// anything else at startup), so constants live in the other modules.
export { Call, Directory, Inbox, Live, Room };

const APP_NAME = 'Taillight'; // as people see it, on the page behind an invitation link
const MAX_BODY = 128 * 1024; // characters; the largest body is a batch of 20 candidates
const AUTH_CACHE_MS = 10 * 60 * 1000;
const AUTH_CACHE_MAX = 1000;

// uid -> { hash, expiresAt }: successful sign-ins, so most requests skip the Directory.
const authCache = new Map();

const ROUTES = [
  { pattern: /^\/$/, methods: ['GET', 'HEAD'], handler: health },
  { pattern: /^\/add\/([^/]+)$/, methods: ['GET'], handler: addPage },
  { pattern: /^\/v1\/register$/, methods: ['POST'], handler: register },
  { pattern: /^\/v1\/me$/, methods: ['POST'], handler: updateMe },
  { pattern: /^\/v1\/me\/code$/, methods: ['POST'], handler: newCode },
  { pattern: /^\/v1\/people$/, methods: ['GET'], handler: people },
  { pattern: /^\/v1\/contacts$/, methods: ['POST'], handler: addContact },
  { pattern: /^\/v1\/contacts\/remove$/, methods: ['POST'], handler: removeContact },
  { pattern: /^\/v1\/ice$/, methods: ['GET'], handler: ice },
  { pattern: /^\/v1\/messages$/, methods: ['POST'], handler: sendMessage },
  { pattern: /^\/v1\/inbox$/, methods: ['GET'], handler: inboxList },
  { pattern: /^\/v1\/inbox\/ack$/, methods: ['POST'], handler: inboxAck },
  { pattern: /^\/v1\/blobs$/, methods: ['POST'], handler: putBlob },
  { pattern: /^\/v1\/blobs\/([^/]+)$/, methods: ['GET'], handler: getBlob },
  { pattern: /^\/v1\/calls$/, methods: ['POST'], handler: createCall },
  { pattern: /^\/v1\/calls\/([^/]+)$/, methods: ['GET', 'POST'], handler: callRequest },
  { pattern: /^\/v1\/calls\/([^/]+)\/ws$/, methods: ['GET'], handler: callSocket },
  { pattern: /^\/v1\/rooms$/, methods: ['POST'], handler: createRoom },
  { pattern: /^\/v1\/rooms\/([^/]+)$/, methods: ['GET', 'POST'], handler: roomRequest },
  { pattern: /^\/v1\/rooms\/([^/]+)\/ws$/, methods: ['GET'], handler: roomSocket },
  { pattern: /^\/v1\/live$/, methods: ['POST'], handler: createLive },
  { pattern: /^\/v1\/live\/([^/]+)$/, methods: ['POST'], handler: changeLive },
  { pattern: /^\/v1\/live\/([^/]+)\/ws$/, methods: ['GET'], handler: liveSocket },
];

export default {
  async fetch(request, env) {
    try {
      return await route(request, env);
    } catch (err) {
      if (err instanceof HttpError) {
        if (err.status >= 500) console.error(`${err.status} ${err.body.error}`);
        return json(err.status, err.body, err.headers);
      }
      console.error(`internal error: ${describe(err)}`);
      return json(500, { error: 'internal' });
    }
  },
};

async function route(request, env) {
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/+$/, '') || '/';
  for (const { pattern, methods, handler } of ROUTES) {
    const match = pattern.exec(path);
    if (!match) continue;
    const allow = [...methods, 'OPTIONS'].join(', ');
    if (request.method === 'OPTIONS') {
      return new Response(null, { status: 204, headers: { ...CORS, Allow: allow } });
    }
    if (!methods.includes(request.method)) {
      return json(405, { error: 'method_not_allowed' }, { Allow: allow });
    }
    return handler(request, env, match[1] === undefined ? undefined : decodePart(match[1]), url);
  }
  return json(404, { error: 'not_found' });
}

function decodePart(part) {
  try {
    return decodeURIComponent(part);
  } catch {
    return '';
  }
}

// ---------------------------------------------------------------------------
// GET /

function health(request, env) {
  const body = {
    ok: true,
    service: 'audio-router',
    version: SERVER_VERSION,
    push: Boolean(serviceAccount(env)),
    turn: turnConfigured(env),
  };
  const response = json(200, body);
  return request.method === 'HEAD' ? new Response(null, { headers: response.headers }) : response;
}

// ---------------------------------------------------------------------------
// GET /add/{code}: what a shared "add me" link shows in a browser. The button opens the app
// (Android Chrome understands intent:// links); without the app it explains what to do.

function addPage(request, env, code) {
  const clean = normalizeCode(code);
  const shown = clean ? `${clean.slice(0, 4)}-${clean.slice(4)}` : null;
  const body = clean
    ? `<h1>Add me on ${APP_NAME}</h1>
       <p>Friend code</p><p class="code">${shown}</p>
       <p><a class="button" href="intent://add/${clean}#Intent;scheme=audiorouter;end">Open in ${APP_NAME}</a></p>
       <p class="small">If the button does nothing: open the app, tap <b>Add people</b> and type the code.
       (Before its new name the app was called Audio Router.)</p>
       <p class="small">No app yet? Ask the person who sent this link for it.</p>`
    : `<h1>${APP_NAME}</h1><p>This link isn't a valid friend code.</p>`;
  const html = `<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><meta name="robots" content="noindex">
<title>Add me on ${APP_NAME}</title><style>
:root{color-scheme:light dark}
body{font-family:system-ui,sans-serif;margin:0;padding:40px 20px;text-align:center;background:#f5f3fc;color:#1d1a33}
h1{font-size:24px;margin:20px 0 28px}p{margin:0}.code{font-size:34px;font-weight:700;letter-spacing:3px;margin:4px 0 28px}
.button{display:inline-block;background:#4a2c9a;color:#fff;padding:15px 30px;border-radius:28px;text-decoration:none;font-weight:600}
.small{font-size:14px;line-height:1.5;color:#5c5872;max-width:400px;margin:22px auto 0}
@media(prefers-color-scheme:dark){body{background:#14112a;color:#f1eeff}.small{color:#b3adcf}.button{background:#6a45c9}}</style></head>
<body>${ICON}${body}</body></html>`;
  return new Response(html, {
    status: clean ? 200 : 404,
    headers: {
      'Content-Type': 'text/html; charset=utf-8',
      'Cache-Control': 'no-store',
      'Content-Security-Policy': "default-src 'none'; style-src 'unsafe-inline'",
      'X-Content-Type-Options': 'nosniff',
      'Referrer-Policy': 'no-referrer',
    },
  });
}

// ---------------------------------------------------------------------------
// Sign-in: "Authorization: Bearer <uid>.<secret>"

async function authenticate(request, env) {
  const match = /^Bearer +(\S+) *$/i.exec(request.headers.get('Authorization') || '');
  if (!match) throw unauthorized();
  const dot = match[1].indexOf('.');
  if (dot < 0) throw unauthorized();
  const uid = match[1].slice(0, dot);
  const secret = match[1].slice(dot + 1);
  if (!UID_RE.test(uid) || !SECRET_RE.test(secret)) throw unauthorized();

  const hash = await sha256Hex(secret);
  const cached = authCache.get(uid);
  if (cached && cached.expiresAt > Date.now() && timingSafeEqual(cached.hash, hash)) return uid;
  const user = await directoryStub(env).authenticate(uid, hash);
  if (!user) throw unauthorized(); // a wrong secret doesn't evict the real one from the cache
  remember(uid, hash);
  return uid;
}

function remember(uid, hash) {
  if (authCache.size >= AUTH_CACHE_MAX) {
    const now = Date.now();
    for (const [key, entry] of authCache) if (entry.expiresAt <= now) authCache.delete(key);
    if (authCache.size >= AUTH_CACHE_MAX) authCache.clear();
  }
  authCache.set(uid, { hash, expiresAt: Date.now() + AUTH_CACHE_MS });
}

function unauthorized() {
  return new HttpError(401, { error: 'unauthorized' }, { 'WWW-Authenticate': 'Bearer' });
}

function notConfigured() {
  return fail(500, 'server_not_configured', { missing: ['FIREBASE_SERVICE_ACCOUNT'] });
}

// ---------------------------------------------------------------------------
// POST /v1/register, POST /v1/me and POST /v1/me/code

async function register(request, env) {
  const body = await readBody(request, MAX_BODY);
  const name = cleanName(body.name);
  if (!name) throw fail(400, 'bad_name');
  const key = checkKey(body.key);
  if (!serviceAccount(env)) throw notConfigured();
  const pushToken = await checkPushToken(env, body.pushToken);

  const directory = directoryStub(env);
  for (let attempt = 0; attempt < 3; attempt++) {
    const uid = randomId(16);
    const secret = randomId(32);
    const hash = await sha256Hex(secret);
    const result = await directory.register(uid, name, hash, pushToken, key);
    if (result?.ok) {
      remember(uid, hash);
      return json(200, { uid, secret, name, code: result.code });
    }
    if (result?.error === 'directory_full') throw fail(403, 'directory_full');
    // 'uid_taken' (16 random bytes colliding): try another uid
  }
  throw new Error('no free uid after 3 tries');
}

async function updateMe(request, env) {
  const uid = await authenticate(request, env);
  const body = await readBody(request, MAX_BODY);
  const changes = {};
  if (body.name !== undefined && body.name !== null) {
    const name = cleanName(body.name);
    if (!name) throw fail(400, 'bad_name');
    changes.name = name;
  }
  if (pushTokenGiven(body.pushToken)) {
    if (!serviceAccount(env)) throw notConfigured();
    changes.pushToken = await checkPushToken(env, body.pushToken);
  }
  const key = checkKey(body.key);
  if (key) changes.pubkey = key;
  if (body.status !== undefined && body.status !== null) {
    if (typeof body.status !== 'string' || (body.status !== '' && !STATUSES.has(body.status))) {
      throw fail(400, 'bad_status');
    }
    changes.status = body.status;
  }
  const result = await directoryStub(env).updateMe(uid, changes);
  if (!result) {
    authCache.delete(uid);
    throw unauthorized();
  }
  return json(200, { uid: result.uid, name: result.name, code: result.code });
}

async function newCode(request, env) {
  const uid = await authenticate(request, env);
  const result = await directoryStub(env).newCode(uid);
  if (!result) throw unauthorized();
  return json(200, { code: result.code });
}

function pushTokenGiven(value) {
  return value !== undefined && value !== null && value !== '';
}

// A public key for end-to-end encryption, or null if none was given.
function checkKey(value) {
  if (value === undefined || value === null || value === '') return null;
  if (typeof value !== 'string' || !KEY_RE.test(value)) throw fail(400, 'bad_key');
  return value;
}

// Checks a push token with FCM (validate_only). Answers the token to store, or null if none
// was given. Only a token FCM rejects is refused; if FCM can't be asked, the token is kept.
async function checkPushToken(env, value) {
  if (!pushTokenGiven(value)) return null;
  if (typeof value !== 'string') throw fail(400, 'bad_request');
  const token = value.trim();
  if (!token || token.length > MAX_PUSH_TOKEN || /[\s\p{Cc}]/u.test(token)) throw fail(400, 'invalid_push_token');

  const result = await sendFcm(env, validationMessage(token), { validateOnly: true });
  if (result.ok) return token;
  if (result.kind === 'token') throw fail(400, 'invalid_push_token');
  if (result.kind === 'sender_mismatch') throw fail(502, 'push_sender_mismatch');
  if (result.kind === 'config') throw notConfigured();
  console.warn(`push token not checked (${result.code}); keeping it`);
  return token;
}

// Sends one push. Answers true if FCM took it. A token FCM says is dead is forgotten.
async function push(env, uid, token, message) {
  if (!token) return false;
  try {
    const result = await sendFcm(env, message, { retry: true });
    if (result.ok) return true;
    if (result.kind === 'token') await directoryStub(env).clearPushToken(uid, token);
    else console.warn(`${message.data?.type} push failed: ${result.code}`);
  } catch (err) {
    console.warn(`push failed: ${describe(err)}`);
  }
  return false;
}

// ---------------------------------------------------------------------------
// Contacts: GET /v1/people, POST /v1/contacts, POST /v1/contacts/remove

async function people(request, env) {
  const uid = await authenticate(request, env);
  return json(200, await directoryStub(env).people(uid));
}

async function addContact(request, env) {
  const uid = await authenticate(request, env);
  const body = await readBody(request, MAX_BODY);
  const code = normalizeCode(body.code);
  if (!code) throw fail(400, 'bad_code');
  const result = await directoryStub(env).addContact(uid, code);
  if (result.error === 'unknown_code') throw fail(404, 'unknown_code');
  if (result.error === 'self') throw fail(400, 'own_code');
  if (result.error === 'too_many') throw fail(403, 'too_many_contacts');
  if (result.error) throw unauthorized();
  if (result.added) await push(env, result.person.uid, result.token, contactPush(result.token, result.me));
  return json(200, { person: result.person, added: result.added });
}

async function removeContact(request, env) {
  const uid = await authenticate(request, env);
  const body = await readBody(request, MAX_BODY);
  if (typeof body.uid !== 'string' || !UID_RE.test(body.uid)) throw fail(400, 'bad_request');
  return json(200, await directoryStub(env).removeContact(uid, body.uid));
}

// ---------------------------------------------------------------------------
// GET /v1/ice

async function ice(request, env) {
  await authenticate(request, env);
  return json(200, await iceServers(env));
}

// ---------------------------------------------------------------------------
// Messages: POST /v1/messages, GET /v1/inbox, POST /v1/inbox/ack

async function sendMessage(request, env) {
  const uid = await authenticate(request, env);
  const input = await readBody(request, MAX_BODY);
  const { to, id, kind } = input;
  if (typeof to !== 'string' || !UID_RE.test(to)) throw fail(400, 'bad_request');
  if (to === uid) throw fail(400, 'self_message');
  if (typeof id !== 'string' || !MSG_ID_RE.test(id)) throw fail(400, 'bad_request');
  if (typeof kind !== 'string' || !MESSAGE_KINDS.has(kind)) throw fail(400, 'bad_request');
  const body = input.body;
  if (typeof body !== 'string' || body.length === 0 || body.length > MAX_MESSAGE_BODY) throw fail(400, 'bad_request');
  const blob = input.blob ?? null;
  if (blob !== null && (typeof blob !== 'string' || !BLOB_ID_RE.test(blob))) throw fail(400, 'bad_request');

  const target = await directoryStub(env).messageTarget(uid, to);
  if (!target) throw fail(404, 'unknown_user');
  if (target.error) throw fail(403, target.error);
  const stored = await inboxStub(env, to).deliver({ id, sender: uid, kind, body, blob });
  if (stored.error) throw fail(409, stored.error);
  // Pushed again for a repeated id too: the first push may be what failed. The phone keeps one copy.
  const pushed = await push(
    env,
    to,
    target.token,
    messagePush(target.token, { id, seq: stored.seq, ts: stored.ts, from: uid, fromName: target.senderName, kind, body, blob }),
  );
  return json(200, { seq: stored.seq, ts: stored.ts, pushed });
}

async function inboxList(request, env) {
  const uid = await authenticate(request, env);
  return json(200, await inboxStub(env, uid).list());
}

async function inboxAck(request, env) {
  const uid = await authenticate(request, env);
  const body = await readBody(request, MAX_BODY);
  const upTo = body.upTo ?? 0;
  if (!Number.isSafeInteger(upTo) || upTo < 0) throw fail(400, 'bad_request');
  const blobs = body.blobs ?? [];
  if (!Array.isArray(blobs) || blobs.length > 100 || blobs.some((b) => typeof b !== 'string' || !BLOB_ID_RE.test(b))) {
    throw fail(400, 'bad_request');
  }
  const ids = body.ids ?? [];
  if (!Array.isArray(ids) || ids.length > 100 || ids.some((i) => typeof i !== 'string' || !MSG_ID_RE.test(i))) {
    throw fail(400, 'bad_request');
  }
  const { more } = await inboxStub(env, uid).ack(upTo, blobs, ids);
  return json(200, { ok: true, more });
}

// ---------------------------------------------------------------------------
// Files (voice notes, photos), encrypted by the phone: POST /v1/blobs?to=, GET /v1/blobs/{id}

async function putBlob(request, env, _unused, url) {
  const uid = await authenticate(request, env);
  const to = url.searchParams.get('to') || '';
  if (!UID_RE.test(to) || to === uid) throw fail(400, 'bad_request');
  if (Number(request.headers.get('Content-Length') || 0) > MAX_BLOB) throw fail(413, 'too_large');
  const target = await directoryStub(env).messageTarget(uid, to);
  if (!target) throw fail(404, 'unknown_user');
  if (target.error) throw fail(403, target.error);
  const data = await request.arrayBuffer();
  if (data.byteLength === 0) throw fail(400, 'bad_request');
  if (data.byteLength > MAX_BLOB) throw fail(413, 'too_large');
  const id = randomId(16);
  const result = await inboxStub(env, to).putBlob({ id, sender: uid, data });
  if (result.error === 'inbox_full') throw fail(409, 'inbox_full');
  if (result.error) throw fail(400, result.error);
  return json(200, { id });
}

async function getBlob(request, env, id) {
  const uid = await authenticate(request, env);
  if (!BLOB_ID_RE.test(id)) throw fail(404, 'no_such_blob');
  const blob = await inboxStub(env, uid).getBlob(id);
  if (!blob) throw fail(404, 'no_such_blob');
  return new Response(blob.data, {
    headers: { ...CORS, 'Content-Type': 'application/octet-stream', 'Cache-Control': 'no-store' },
  });
}

// ---------------------------------------------------------------------------
// Calls

async function createCall(request, env) {
  const uid = await authenticate(request, env);
  const body = await readBody(request, MAX_BODY);
  const { callId, to } = body;
  const sdp = body.offer && typeof body.offer === 'object' ? body.offer.sdp : undefined;
  if (typeof callId !== 'string' || !CALL_ID_RE.test(callId)) throw fail(400, 'bad_request');
  if (typeof to !== 'string' || to === '') throw fail(400, 'bad_request');
  if (typeof sdp !== 'string' || sdp.length === 0 || sdp.length > MAX_SDP) throw fail(400, 'bad_request');
  if (to === uid) throw fail(400, 'self_call');
  if (!UID_RE.test(to)) throw fail(404, 'unknown_user');

  const parties = await directoryStub(env).callParties(uid, to);
  if (!parties) throw fail(404, 'unknown_user');
  if (parties.error) throw fail(403, parties.error);
  const result = await callStub(env, callId).create({ callId, callerId: uid, calleeId: to, sdp, ...parties });
  return json(result.status, result.body);
}

// GET /v1/calls/{id} and POST /v1/calls/{id}
async function callRequest(request, env, callId) {
  const uid = await authenticate(request, env);
  if (!CALL_ID_RE.test(callId)) throw fail(404, 'no_such_call');
  const stub = callStub(env, callId);
  const result =
    request.method === 'GET' ? await stub.view(uid) : await stub.action(uid, await readBody(request, MAX_BODY));
  return json(result.status, result.body);
}

// GET /v1/calls/{id}/ws?after=<seq>
async function callSocket(request, env, callId, url) {
  if ((request.headers.get('Upgrade') || '').toLowerCase() !== 'websocket') throw fail(426, 'upgrade_required');
  const uid = await authenticate(request, env);
  if (!CALL_ID_RE.test(callId)) throw fail(404, 'no_such_call');
  const headers = new Headers(request.headers);
  headers.delete('Authorization');
  headers.set(UID_HEADER, uid); // the Call object trusts only this, set after authentication
  return callStub(env, callId).fetch(new Request(url.toString(), { method: 'GET', headers }));
}

// ---------------------------------------------------------------------------
// Group calls and rides

async function createRoom(request, env) {
  const uid = await authenticate(request, env);
  const body = await readBody(request, MAX_BODY);
  const { roomId, kind } = body;
  if (typeof roomId !== 'string' || !ROOM_ID_RE.test(roomId)) throw fail(400, 'bad_request');
  if (typeof kind !== 'string' || !ROOM_KINDS.has(kind)) throw fail(400, 'bad_request');
  let name = null;
  if (body.name !== undefined && body.name !== null && body.name !== '') {
    name = cleanName(body.name);
    if (!name) throw fail(400, 'bad_name');
  }
  const invite = inviteList(body.invite);
  const lookup = await directoryStub(env).roomTargets(uid, invite);
  if (!lookup) throw unauthorized();
  const result = await roomStub(env, roomId).create({
    roomId,
    kind,
    name,
    creator: lookup.me,
    invitees: lookup.targets.map(({ uid: u, name: n }) => ({ uid: u, name: n })),
  });
  await sendInvites(env, result, lookup);
  return json(result.status, result.body);
}

// GET /v1/rooms/{id} and POST /v1/rooms/{id} {"type":"invite","invite":[uids]}
async function roomRequest(request, env, roomId) {
  const uid = await authenticate(request, env);
  if (!ROOM_ID_RE.test(roomId)) throw fail(404, 'no_such_room');
  const stub = roomStub(env, roomId);
  if (request.method === 'GET') {
    const result = await stub.get(uid);
    return json(result.status, result.body);
  }
  const body = await readBody(request, MAX_BODY);
  if (body.type !== 'invite') throw fail(400, 'bad_request');
  const lookup = await directoryStub(env).roomTargets(uid, inviteList(body.invite));
  if (!lookup) throw unauthorized();
  const result = await stub.invite(
    uid,
    lookup.targets.map(({ uid: u, name: n }) => ({ uid: u, name: n })),
  );
  await sendInvites(env, result, lookup);
  return json(result.status, result.body);
}

// GET /v1/rooms/{id}/ws
async function roomSocket(request, env, roomId, url) {
  if ((request.headers.get('Upgrade') || '').toLowerCase() !== 'websocket') throw fail(426, 'upgrade_required');
  const uid = await authenticate(request, env);
  if (!ROOM_ID_RE.test(roomId)) throw fail(404, 'no_such_room');
  const headers = new Headers(request.headers);
  headers.delete('Authorization');
  headers.set(ROOM_UID_HEADER, uid); // the Room object trusts only this, set after authentication
  return roomStub(env, roomId).fetch(new Request(url.toString(), { method: 'GET', headers }));
}

// ---------------------------------------------------------------------------
// Rides shared live: POST /v1/live, POST /v1/live/{id}, GET /v1/live/{id}/ws

async function createLive(request, env) {
  const uid = await authenticate(request, env);
  const body = await readBody(request, MAX_BODY);
  if (typeof body.liveId !== 'string' || !LIVE_ID_RE.test(body.liveId)) throw fail(400, 'bad_request');
  const lookup = await directoryStub(env).roomTargets(uid, inviteList(body.to, MAX_FOLLOWERS));
  if (!lookup) throw unauthorized();
  const result = await liveStub(env, body.liveId).create({
    liveId: body.liveId,
    rider: lookup.me,
    followers: lookup.targets.map(({ uid: u, name }) => ({ uid: u, name })),
  });
  return json(result.status, result.body);
}

// {"type":"add","to":[uids]}, {"type":"remove","uid"} or {"type":"end"}
async function changeLive(request, env, liveId) {
  const uid = await authenticate(request, env);
  if (!LIVE_ID_RE.test(liveId)) throw fail(404, 'no_such_live');
  const { type, to, uid: other } = await readBody(request, MAX_BODY);
  const change = { type };
  if (type === 'add') {
    const lookup = await directoryStub(env).roomTargets(uid, inviteList(to, MAX_FOLLOWERS));
    if (!lookup) throw unauthorized();
    change.followers = lookup.targets.map(({ uid: u, name }) => ({ uid: u, name }));
  } else if (type === 'remove') {
    if (typeof other !== 'string' || !UID_RE.test(other)) throw fail(400, 'bad_request');
    change.other = other;
  } else if (type !== 'end') {
    throw fail(400, 'bad_request');
  }
  const result = await liveStub(env, liveId).change(uid, change);
  return json(result.status, result.body);
}

// GET /v1/live/{id}/ws?from=<first piece wanted>
async function liveSocket(request, env, liveId, url) {
  if ((request.headers.get('Upgrade') || '').toLowerCase() !== 'websocket') throw fail(426, 'upgrade_required');
  const uid = await authenticate(request, env);
  if (!LIVE_ID_RE.test(liveId)) throw fail(404, 'no_such_live');
  const headers = new Headers(request.headers);
  headers.delete('Authorization');
  headers.set(LIVE_UID_HEADER, uid); // the Live object trusts only this, set after authentication
  return liveStub(env, liveId).fetch(new Request(url.toString(), { method: 'GET', headers }));
}

function inviteList(value, max = MAX_MEMBERS) {
  if (value === undefined || value === null) return [];
  if (!Array.isArray(value) || value.length > max || value.some((u) => typeof u !== 'string' || !UID_RE.test(u))) {
    throw fail(400, 'bad_request');
  }
  return value;
}

// Rings (group call) or notifies (ride) the people a room has just invited.
async function sendInvites(env, result, lookup) {
  const room = result.body?.room;
  if (!room || !result.invited?.length) return;
  const byUid = new Map(lookup.targets.map((t) => [t.uid, t]));
  await Promise.all(
    result.invited.map((uid) => {
      const target = byUid.get(uid);
      return target?.token ? push(env, uid, target.token, roomPush(target.token, room, lookup.me)) : null;
    }),
  );
}
