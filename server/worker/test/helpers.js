// Shared test helpers: a test service account, a fake Google/Cloudflare upstream behind
// globalThis.fetch, and an env with in-memory Durable Objects.

import './setup.js';
import { namespace } from './fakes.js';
import { refusal } from './fcm-rules.js';

// Loaded after setup.js so "cloudflare:workers" resolves to the stub.
export const worker = await import('../src/index.js');
export const util = await import('../src/util.js');
export const fcm = await import('../src/fcm.js');
export const turn = await import('../src/turn.js');
export const callModule = await import('../src/call.js');
export const directoryModule = await import('../src/directory.js');
export const inboxModule = await import('../src/inbox.js');
export const roomModule = await import('../src/room.js');
export const liveModule = await import('../src/live.js');

export const PROJECT_ID = 'audio-router-test';
export const BASE = 'https://audio-router.test';

const RSA = { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' };

// A throwaway RSA key in the shape of a Firebase service-account file.
export async function makeServiceAccount(email = `firebase-adminsdk-test@${PROJECT_ID}.iam.gserviceaccount.com`) {
  const { privateKey, publicKey } = await crypto.subtle.generateKey(
    { ...RSA, modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]) },
    true,
    ['sign', 'verify'],
  );
  const pkcs8 = Buffer.from(await crypto.subtle.exportKey('pkcs8', privateKey)).toString('base64');
  const pem = `-----BEGIN PRIVATE KEY-----\n${pkcs8.match(/.{1,64}/g).join('\n')}\n-----END PRIVATE KEY-----\n`;
  const json = JSON.stringify({
    type: 'service_account',
    project_id: PROJECT_ID,
    private_key_id: 'test-key-id',
    private_key: pem,
    client_email: email,
    client_id: '1234567890',
    token_uri: 'https://oauth2.googleapis.com/token',
  });
  return { json, publicKey };
}

function fcmError(status, grpc, errorCode, extraDetails = []) {
  return Response.json(
    {
      error: {
        code: status,
        message: `${grpc} for test`,
        status: grpc,
        details: [{ '@type': 'type.googleapis.com/google.firebase.fcm.v1.FcmError', errorCode }, ...extraDetails],
      },
    },
    { status },
  );
}

/**
 * Fake upstream for fetch(): Google OAuth, FCM v1 and Cloudflare TURN.
 * FCM answers by token:
 *   tok-unregistered -> 404 UNREGISTERED      tok-invalid  -> 400 INVALID_ARGUMENT (message.token)
 *   tok-mismatch     -> 403 SENDER_ID_MISMATCH tok-503      -> 503 every time
 *   tok-flaky        -> 503 once, then 200      tok-down     -> network error
 *   anything else    -> 200
 * Tokens listed in `dead` answer 404 UNREGISTERED. A push with something in it that Google
 * doesn't accept is refused without saying what is wrong: the hardest answer for the server to read.
 */
export class Upstream {
  constructor(publicKey) {
    this.publicKey = publicKey;
    this.oauth = [];
    this.fcm = [];
    this.turn = [];
    this.dead = new Set();
    this.flaky = new Map();
    this.oauthStatus = 200;
    this.turnStatus = 201;
    this.tokenCount = 0;
    this.expireAccessTokens = false;
    this.unexpected = [];
  }

  install() {
    globalThis.fetch = (input, init) => this.handle(new Request(input, init));
    return this;
  }

  async handle(request) {
    const url = new URL(request.url);
    if (url.href === 'https://oauth2.googleapis.com/token') return this.token(request);
    if (url.origin === 'https://fcm.googleapis.com') return this.send(request, url);
    if (url.origin === 'https://rtc.live.cloudflare.com') return this.ice(request, url);
    this.unexpected.push(request.url);
    throw new TypeError(`unexpected fetch to ${request.url}`);
  }

  async token(request) {
    const form = new URLSearchParams(await request.text());
    const [header, claims, signature] = form.get('assertion').split('.');
    const valid = await crypto.subtle.verify(
      RSA,
      this.publicKey,
      Buffer.from(signature, 'base64url'),
      new TextEncoder().encode(`${header}.${claims}`),
    );
    const entry = {
      grantType: form.get('grant_type'),
      header: JSON.parse(Buffer.from(header, 'base64url').toString()),
      claims: JSON.parse(Buffer.from(claims, 'base64url').toString()),
      valid,
    };
    this.oauth.push(entry);
    if (!valid) return Response.json({ error: 'invalid_grant' }, { status: 400 });
    if (this.oauthStatus !== 200) return Response.json({ error: 'invalid_grant' }, { status: this.oauthStatus });
    this.tokenCount++;
    return Response.json({ access_token: `ya29.test-${this.tokenCount}`, expires_in: 3599, token_type: 'Bearer' });
  }

  async send(request, url) {
    const body = await request.json();
    const entry = { url: url.href, authorization: request.headers.get('Authorization'), body };
    this.fcm.push(entry);
    const token = body.message?.token;
    if (this.expireAccessTokens && entry.authorization === 'Bearer ya29.test-1') {
      return Response.json({ error: { code: 401, status: 'UNAUTHENTICATED' } }, { status: 401 });
    }
    if (token === 'tok-down') throw new TypeError('fetch failed');
    if (token === 'tok-unregistered' || this.dead.has(token)) return fcmError(404, 'NOT_FOUND', 'UNREGISTERED');
    if (token === 'tok-invalid') {
      return fcmError(400, 'INVALID_ARGUMENT', 'INVALID_ARGUMENT', [
        {
          '@type': 'type.googleapis.com/google.rpc.BadRequest',
          fieldViolations: [{ field: 'message.token', description: 'Invalid registration token' }],
        },
      ]);
    }
    if (refusal(body.message)) {
      entry.refused = true;
      return fcmError(400, 'INVALID_ARGUMENT', 'INVALID_ARGUMENT');
    }
    if (token === 'tok-mismatch') return fcmError(403, 'PERMISSION_DENIED', 'SENDER_ID_MISMATCH');
    if (token === 'tok-503') return fcmError(503, 'UNAVAILABLE', 'UNAVAILABLE');
    if (token === 'tok-flaky') {
      const seen = this.flaky.get(token) || 0;
      this.flaky.set(token, seen + 1);
      if (seen === 0) return fcmError(503, 'UNAVAILABLE', 'UNAVAILABLE');
    }
    return Response.json({ name: `projects/${PROJECT_ID}/messages/${this.fcm.length}` });
  }

  async ice(request, url) {
    this.turn.push({ url: url.href, authorization: request.headers.get('Authorization'), body: await request.json() });
    if (this.turnStatus !== 201) return Response.json({ error: 'nope' }, { status: this.turnStatus });
    return Response.json(
      {
        iceServers: [
          { urls: ['stun:stun.cloudflare.com:3478', 'stun:stun.cloudflare.com:53'] },
          {
            urls: [
              'turn:turn.cloudflare.com:3478?transport=udp',
              'turn:turn.cloudflare.com:53?transport=udp',
              'turn:turn.cloudflare.com:3478?transport=tcp',
              'turns:turn.cloudflare.com:5349?transport=tcp',
              'turns:turn.cloudflare.com:443?transport=tcp',
            ],
            username: 'turn-user',
            credential: 'turn-credential',
          },
        ],
      },
      { status: 201 },
    );
  }

  // FCM messages sent (not validate_only, not refused for their data), optionally of one data.type.
  pushes(type) {
    return this.fcm
      .filter((e) => !e.body.validate_only && !e.refused)
      .map((e) => e.body.message)
      .filter((m) => type === undefined || m.data?.type === type);
  }
}

export function makeEnv(vars = {}) {
  const env = { ...vars };
  env.DIRECTORY = namespace(directoryModule.Directory, env);
  env.CALLS = namespace(callModule.Call, env);
  env.INBOX = namespace(inboxModule.Inbox, env);
  env.ROOMS = namespace(roomModule.Room, env);
  env.LIVES = namespace(liveModule.Live, env);
  return env;
}

// A ready test world: env with secrets, fake upstream installed.
export async function world({ withPush = true, withTurn = true } = {}) {
  const { json, publicKey } = await makeServiceAccount();
  const upstream = new Upstream(publicKey).install();
  const vars = {};
  if (withPush) vars.FIREBASE_SERVICE_ACCOUNT = json;
  if (withTurn) Object.assign(vars, { TURN_KEY_ID: 'turn-key-id', TURN_KEY_API_TOKEN: 'turn-api-token' });
  const env = makeEnv(vars);
  return { env, upstream, serviceAccountJson: json };
}

export async function call(env, method, path, { body, auth, headers = {} } = {}) {
  const init = { method, headers: { ...headers } };
  if (auth) init.headers.Authorization = `Bearer ${auth.uid}.${auth.secret}`;
  if (body !== undefined) {
    init.body = typeof body === 'string' ? body : JSON.stringify(body);
    init.headers['Content-Type'] = 'application/json';
  }
  const res = await worker.default.fetch(new Request(`${BASE}${path}`, init), env);
  const text = res.status === 101 || res.status === 204 ? '' : await res.text();
  let json = null;
  try {
    json = text ? JSON.parse(text) : null;
  } catch {
    json = null;
  }
  return { status: res.status, body: json, text, res };
}

export async function registerUser(env, name, pushToken) {
  const body = pushToken === undefined ? { name } : { name, pushToken };
  const res = await call(env, 'POST', '/v1/register', { body });
  if (res.status !== 200) throw new Error(`register ${name} failed: ${res.status} ${res.text}`);
  return res.body;
}

// Makes every pair of users contacts, straight in the Directory (no pushes, unlike befriend).
export function link(env, ...users) {
  const directory = env.DIRECTORY.instances.get('directory') ?? (env.DIRECTORY.get(env.DIRECTORY.idFromName('directory')), env.DIRECTORY.instances.get('directory'));
  for (const a of users) {
    for (const b of users) {
      if (a.uid !== b.uid) {
        directory.sql.exec('INSERT OR IGNORE INTO contacts (owner, contact, added_at) VALUES (?, ?, ?)', a.uid, b.uid, Date.now());
      }
    }
  }
}

// Makes a and b contacts of each other (b's friend code, entered by a).
export async function befriend(env, a, b) {
  const res = await call(env, 'POST', '/v1/contacts', { auth: a, body: { code: b.code } });
  if (res.status !== 200) throw new Error(`befriend failed: ${res.status} ${res.text}`);
  return res.body;
}

// Opens a group room's WebSocket through the Worker and answers the server-side socket.
export async function joinRoom(env, user, roomId) {
  const res = await call(env, 'GET', `/v1/rooms/${roomId}/ws`, {
    auth: user,
    headers: { Upgrade: 'websocket', Connection: 'Upgrade' },
  });
  if (res.status !== 101) return { status: res.status, body: res.body };
  const sockets = env.ROOMS.instances.get(`room:${roomId}`).ctx.sockets;
  return { status: 101, socket: sockets[sockets.length - 1] };
}

export function inboxObject(env, uid) {
  return env.INBOX.instances.get(`inbox:${uid}`);
}

export function roomObject(env, roomId) {
  return env.ROOMS.instances.get(`room:${roomId}`);
}

// Opens the call WebSocket through the Worker and answers the server-side socket.
export async function connect(env, user, callId, after) {
  const query = after === undefined ? '' : `?after=${after}`;
  const res = await call(env, 'GET', `/v1/calls/${callId}/ws${query}`, {
    auth: user,
    headers: { Upgrade: 'websocket', Connection: 'Upgrade' },
  });
  if (res.status !== 101) return { status: res.status, body: res.body };
  const sockets = env.CALLS.instances.get(callId).ctx.sockets;
  return { status: 101, socket: sockets[sockets.length - 1] };
}

export function callObject(env, callId) {
  return env.CALLS.instances.get(callId);
}

export function sdp(label) {
  return `v=0\r\no=- ${label} 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n`;
}

export function newCallId() {
  return util.randomId(18); // 24 characters
}

export async function withClock(offsetMs, fn) {
  const realNow = Date.now;
  Date.now = () => realNow() + offsetMs;
  try {
    return await fn();
  } finally {
    Date.now = realNow;
  }
}
