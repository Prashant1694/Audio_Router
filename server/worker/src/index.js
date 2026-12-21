/**
 * Audio Router Worker (Cloudflare Workers Free plan).
 *
 * Cloudflare does sign-in, the people list and call setup; Firebase is used only to send
 * the ring / cancel pushes (FCM).
 *
 *   GET  /                       health check (no auth)
 *   POST /v1/register            {"name","pushToken"?} -> {"uid","secret","name"} (no auth)
 *   POST /v1/me                  {"name"?,"pushToken"?} -> {"uid","name"}
 *   GET  /v1/people              -> {"people":[{"uid","name","seenAt"}]}
 *   GET  /v1/ice                 -> {"iceServers":[...],"ttl"}
 *   POST /v1/calls               {"callId","to","offer":{"sdp"}} -> {"callId","ring","reason"?}
 *   GET  /v1/calls/{id}          -> {"call":CallView}
 *   POST /v1/calls/{id}          {"type":"accept"|"decline"|"busy"|"cancel"|"missed"|"end"|
 *                                         "offer"|"answer"|"candidates", ...}
 *   GET  /v1/calls/{id}/ws       WebSocket (?after=<seq>): server sends {"t":"state","call"} and
 *                                {"t":"candidate","seq",...}; the phone sends "ping" right after
 *                                opening and every ~15 s, and gets "pong"
 *
 * Every /v1 request except register needs "Authorization: Bearer <uid>.<secret>".
 *
 * Secrets: FIREBASE_SERVICE_ACCOUNT (the whole service-account JSON file), TURN_KEY_ID,
 * TURN_KEY_API_TOKEN. Optional vars for tests: FCM_BASE_URL, OAUTH_TOKEN_URL, TURN_BASE_URL.
 * Durable Objects: DIRECTORY (class Directory, one object) and CALLS (class Call, one per call).
 * Push tokens and secrets are never logged or sent back.
 */

import { Call, MAX_SDP, UID_HEADER } from './call.js';
import { Directory } from './directory.js';
import { sendFcm, serviceAccount, validationMessage } from './fcm.js';
import { iceServers, turnConfigured } from './turn.js';
import {
  CALL_ID_RE,
  CORS,
  HttpError,
  MAX_PUSH_TOKEN,
  SECRET_RE,
  UID_RE,
  callStub,
  cleanName,
  describe,
  directoryStub,
  fail,
  json,
  randomId,
  readBody,
  sha256Hex,
  timingSafeEqual,
} from './util.js';

export { Call, Directory };

const MAX_BODY = 128 * 1024; // characters; the largest body is a batch of 20 candidates
const AUTH_CACHE_MS = 10 * 60 * 1000;
const AUTH_CACHE_MAX = 1000;

// uid -> { hash, expiresAt }: successful sign-ins, so most requests skip the Directory.
const authCache = new Map();

const ROUTES = [
  { pattern: /^\/$/, methods: ['GET', 'HEAD'], handler: health },
  { pattern: /^\/v1\/register$/, methods: ['POST'], handler: register },
  { pattern: /^\/v1\/me$/, methods: ['POST'], handler: updateMe },
  { pattern: /^\/v1\/people$/, methods: ['GET'], handler: people },
  { pattern: /^\/v1\/ice$/, methods: ['GET'], handler: ice },
  { pattern: /^\/v1\/calls$/, methods: ['POST'], handler: createCall },
  { pattern: /^\/v1\/calls\/([^/]+)$/, methods: ['GET', 'POST'], handler: callRequest },
  { pattern: /^\/v1\/calls\/([^/]+)\/ws$/, methods: ['GET'], handler: callSocket },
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
  const body = { ok: true, service: 'audio-router', push: Boolean(serviceAccount(env)), turn: turnConfigured(env) };
  const response = json(200, body);
  return request.method === 'HEAD' ? new Response(null, { headers: response.headers }) : response;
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
// POST /v1/register and POST /v1/me

async function register(request, env) {
  const body = await readBody(request, MAX_BODY);
  const name = cleanName(body.name);
  if (!name) throw fail(400, 'bad_name');
  if (!serviceAccount(env)) throw notConfigured();
  const pushToken = await checkPushToken(env, body.pushToken);

  const directory = directoryStub(env);
  for (let attempt = 0; attempt < 3; attempt++) {
    const uid = randomId(16);
    const secret = randomId(32);
    const hash = await sha256Hex(secret);
    const result = await directory.register(uid, name, hash, pushToken);
    if (result?.ok) {
      remember(uid, hash);
      return json(200, { uid, secret, name });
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
  const result = await directoryStub(env).updateMe(uid, changes);
  if (!result) {
    authCache.delete(uid);
    throw unauthorized();
  }
  return json(200, { uid: result.uid, name: result.name });
}

function pushTokenGiven(value) {
  return value !== undefined && value !== null && value !== '';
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

// ---------------------------------------------------------------------------
// GET /v1/people and GET /v1/ice

async function people(request, env) {
  const uid = await authenticate(request, env);
  return json(200, { people: await directoryStub(env).people(uid) });
}

async function ice(request, env) {
  await authenticate(request, env);
  return json(200, await iceServers(env));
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
