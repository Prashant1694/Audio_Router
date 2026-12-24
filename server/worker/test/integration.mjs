// End-to-end run on your own computer: `wrangler dev` (the real workerd runtime with SQLite
// Durable Objects, alarms and hibernatable WebSockets) against a fake Google OAuth / FCM /
// Cloudflare TURN server. It never contacts Cloudflare or Google and needs no login.
// It waits for the real 60-second ring timeout, so it takes about 1.5 minutes.
//
//   npm run test:integration

import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { existsSync, mkdtempSync, rmSync } from 'node:fs';
import http from 'node:http';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { refusal } from './fcm-rules.js';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const PROJECT_ID = 'audio-router-it';
const RSA = { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' };

let checks = 0;
function check(label, fn) {
  try {
    fn();
    checks++;
  } catch (err) {
    err.message = `${label}: ${err.message}`;
    throw err;
  }
}

// ---------------------------------------------------------------------------
// Fake upstream: OAuth token endpoint, FCM v1, Cloudflare TURN

async function makeServiceAccount() {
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
    private_key_id: 'it-key-id',
    private_key: pem,
    client_email: `firebase-adminsdk-it@${PROJECT_ID}.iam.gserviceaccount.com`,
  });
  return { json, publicKey };
}

function startUpstream(publicKey) {
  const state = { oauth: [], fcm: [], turn: [], dead: new Set() };
  const server = http.createServer(async (req, res) => {
    let raw = '';
    for await (const chunk of req) raw += chunk;
    const send = (status, body) => {
      res.writeHead(status, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(body));
    };
    const fcmError = (status, grpc, errorCode) =>
      send(status, {
        error: {
          code: status,
          status: grpc,
          details: [{ '@type': 'type.googleapis.com/google.firebase.fcm.v1.FcmError', errorCode }],
        },
      });

    if (req.url === '/token') {
      const form = new URLSearchParams(raw);
      const [h, c, s] = (form.get('assertion') || '').split('.');
      const valid = await crypto.subtle
        .verify(RSA, publicKey, Buffer.from(s || '', 'base64url'), new TextEncoder().encode(`${h}.${c}`))
        .catch(() => false);
      state.oauth.push({ valid, claims: valid ? JSON.parse(Buffer.from(c, 'base64url')) : null });
      if (!valid) return send(400, { error: 'invalid_grant' });
      return send(200, { access_token: `ya29.it-${state.oauth.length}`, expires_in: 3599 });
    }
    if (req.url === `/v1/projects/${PROJECT_ID}/messages:send`) {
      const body = JSON.parse(raw);
      state.fcm.push({ authorization: req.headers.authorization, body });
      const token = body.message?.token;
      if (token === 'tok-invalid') return fcmError(400, 'INVALID_ARGUMENT', 'INVALID_ARGUMENT');
      if (refusal(body.message)) return fcmError(400, 'INVALID_ARGUMENT', 'INVALID_ARGUMENT');
      if (token === 'tok-mismatch') return fcmError(403, 'PERMISSION_DENIED', 'SENDER_ID_MISMATCH');
      if (token === 'tok-503') return fcmError(503, 'UNAVAILABLE', 'UNAVAILABLE');
      if (state.dead.has(token)) return fcmError(404, 'NOT_FOUND', 'UNREGISTERED');
      return send(200, { name: `projects/${PROJECT_ID}/messages/${state.fcm.length}` });
    }
    if (req.url === '/v1/turn/keys/it-turn-key/credentials/generate-ice-servers') {
      state.turn.push({ authorization: req.headers.authorization, body: JSON.parse(raw) });
      return send(201, {
        iceServers: [
          { urls: ['stun:stun.cloudflare.com:3478', 'stun:stun.cloudflare.com:53'] },
          {
            urls: ['turn:turn.cloudflare.com:3478?transport=udp', 'turns:turn.cloudflare.com:443?transport=tcp'],
            username: 'it-user',
            credential: 'it-credential',
          },
        ],
      });
    }
    send(404, { error: 'unknown upstream path' });
  });
  return new Promise((resolve) => server.listen(0, '127.0.0.1', () => resolve({ server, state })));
}

function pushes(state, type, callId) {
  return state.fcm
    .filter((e) => !e.body.validate_only)
    .map((e) => e.body.message)
    .filter((m) => m.data?.type === type && (callId === undefined || m.data.callId === callId));
}

function freePort() {
  return new Promise((resolve) => {
    const s = net.createServer();
    s.listen(0, '127.0.0.1', () => {
      const { port } = s.address();
      s.close(() => resolve(port));
    });
  });
}

// ---------------------------------------------------------------------------
// Clients

let BASE = '';

async function api(method, pathname, { user, body, headers = {} } = {}) {
  const init = { method, headers: { 'User-Agent': 'AudioRouter-IntegrationTest/1.0', ...headers } };
  if (user) init.headers.Authorization = `Bearer ${user.uid}.${user.secret}`;
  if (body !== undefined) {
    init.headers['Content-Type'] = 'application/json';
    init.body = JSON.stringify(body);
  }
  const res = await fetch(`${BASE}${pathname}`, init);
  const text = await res.text();
  return { status: res.status, body: text ? JSON.parse(text) : null, text };
}

// A raw upgrade request, to see the status the Worker answers before upgrading.
function upgrade(pathname, headers = {}) {
  const url = new URL(BASE);
  return new Promise((resolve, reject) => {
    const req = http.request({
      host: url.hostname,
      port: url.port,
      path: pathname,
      headers: {
        Connection: 'Upgrade',
        Upgrade: 'websocket',
        'Sec-WebSocket-Version': '13',
        'Sec-WebSocket-Key': randomBytes(16).toString('base64'),
        ...headers,
      },
    });
    req.on('response', (res) => {
      let text = '';
      res.on('data', (c) => (text += c));
      res.on('end', () => resolve({ status: res.statusCode, body: text ? JSON.parse(text) : null }));
    });
    req.on('upgrade', (res, socket) => {
      socket.destroy();
      resolve({ status: 101 });
    });
    req.on('error', reject);
    req.end();
  });
}

function openSocket(user, callId, after, kind = 'calls') {
  const query = after === undefined ? '' : `?after=${after}`;
  const url = `${BASE.replace(/^http/, 'ws')}/v1/${kind}/${callId}/ws${query}`;
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(url, { headers: { Authorization: `Bearer ${user.uid}.${user.secret}` } });
    const conn = { ws, messages: [], raw: [], closed: null };
    ws.addEventListener('message', (e) => {
      try {
        conn.messages.push(JSON.parse(e.data));
      } catch {
        conn.raw.push(String(e.data)); // "pong"
      }
    });
    ws.addEventListener('close', (e) => (conn.closed = { code: e.code, reason: e.reason }));
    ws.addEventListener('open', () => {
      // Like the app: "ping" as soon as the socket opens, then every ~15 s. (In local
      // workerd a socket that never sent anything doesn't finish a server-side close.)
      ws.send('ping');
      resolve(conn);
    });
    ws.addEventListener('error', () => reject(new Error(`WebSocket to ${callId} failed`)));
  });
}

async function waitFor(label, predicate, timeoutMs = 5000) {
  const until = Date.now() + timeoutMs;
  while (Date.now() < until) {
    if (await predicate()) {
      checks++;
      return;
    }
    await new Promise((r) => setTimeout(r, 25));
  }
  throw new Error(`timed out waiting for: ${label}`);
}

const sdp = (label) => `v=0\r\no=- ${label} 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n`;
const cand = (n) => ({ candidate: `candidate:${n} 1 udp 2122260223 192.0.2.${n} 5000${n} typ host`, sdpMid: '0', sdpMLineIndex: 0 });
const newCallId = () => randomBytes(18).toString('base64url');

async function register(name, pushToken) {
  const res = await api('POST', '/v1/register', { body: pushToken ? { name, pushToken } : { name } });
  assert.equal(res.status, 200, `register ${name}: ${res.text}`);
  return res.body;
}

function startCall(from, to, callId = newCallId()) {
  return api('POST', '/v1/calls', { user: from, body: { callId, to: to.uid, offer: { sdp: sdp('offer-1') } } }).then(
    (res) => ({ ...res, callId }),
  );
}

const act = (user, callId, body) => api('POST', `/v1/calls/${callId}`, { user, body });
const view = (user, callId) => api('GET', `/v1/calls/${callId}`, { user });

// ---------------------------------------------------------------------------

async function scenarios(upstream, upstreamUrl) {
  const health = await api('GET', '/');
  check('health', () => assert.deepEqual(health.body, { ok: true, service: 'audio-router', version: 5, push: true, turn: true }));

  // Sign-up
  const badName = await api('POST', '/v1/register', { body: { name: ' ' } });
  check('bad name', () => assert.deepEqual([badName.status, badName.body], [400, { error: 'bad_name' }]));
  const badToken = await api('POST', '/v1/register', { body: { name: 'X', pushToken: 'tok-invalid' } });
  check('invalid push token', () =>
    assert.deepEqual([badToken.status, badToken.body], [400, { error: 'invalid_push_token' }]),
  );
  const mismatch = await api('POST', '/v1/register', { body: { name: 'X', pushToken: 'tok-mismatch' } });
  check('sender mismatch', () => assert.deepEqual([mismatch.status, mismatch.body], [502, { error: 'push_sender_mismatch' }]));

  const alice = await register('Alice', 'tok-alice');
  const bob = await register('Bob', 'tok-bob');
  const carol = await register('Carol', 'tok-carol');
  const dave = await register('dave');
  const erin = await register('Erin', 'tok-erin');
  const fay = await register('Fay', 'tok-503'); // FCM "down" at sign-up: kept anyway
  check('validate_only used at sign-up', () => {
    assert.ok(upstream.fcm.filter((e) => e.body.validate_only).length >= 6);
    assert.equal(pushes(upstream, 'ring').length, 0);
    assert.ok(upstream.oauth.every((o) => o.valid));
    assert.equal(upstream.oauth[0].claims.aud, `${upstreamUrl}/token`);
    assert.equal(upstream.oauth[0].claims.scope, 'https://www.googleapis.com/auth/firebase.messaging');
  });

  // Contacts: Alice enters everyone's friend code.
  for (const other of [bob, carol, dave, erin, fay]) {
    const added = await api('POST', '/v1/contacts', { user: alice, body: { code: other.code } });
    check(`add ${other.name}`, () => assert.deepEqual([added.status, added.body.added, added.body.person.uid], [200, true, other.uid]));
  }
  await waitFor('contact push to Bob', () => pushes(upstream, 'contact').some((m) => m.token === 'tok-bob'));
  const bobsPeople = await api('GET', '/v1/people', { user: bob });
  check('contacts both ways', () => {
    assert.deepEqual(bobsPeople.body.people.map((p) => p.name), ['Alice']);
    assert.equal(bobsPeople.body.code, bob.code);
  });

  // Auth
  const noAuth = await api('GET', '/v1/people');
  const wrongSecret = await api('GET', '/v1/people', { user: { uid: alice.uid, secret: bob.secret } });
  check('401', () => {
    assert.deepEqual([noAuth.status, noAuth.body], [401, { error: 'unauthorized' }]);
    assert.deepEqual([wrongSecret.status, wrongSecret.body], [401, { error: 'unauthorized' }]);
  });

  const people = await api('GET', '/v1/people', { user: alice });
  check('people', () => {
    assert.deepEqual(
      people.body.people.map((p) => p.name),
      ['Bob', 'Carol', 'dave', 'Erin', 'Fay'],
    );
    assert.ok(!people.text.includes('tok-'));
  });
  const renamed = await api('POST', '/v1/me', { user: bob, body: { name: 'Bobby' } });
  check('me', () => assert.deepEqual(renamed.body, { uid: bob.uid, name: 'Bobby', code: bob.code }));
  await api('POST', '/v1/me', { user: bob, body: { name: 'Bob' } });

  const ice = await api('GET', '/v1/ice', { user: alice });
  check('ice', () => {
    assert.equal(ice.body.ttl, 43200);
    assert.ok(ice.body.iceServers.some((s) => s.credential === 'it-credential'));
    assert.ok(!ice.body.iceServers.flatMap((s) => s.urls).some((u) => /:53(\?|$)/.test(u)));
    assert.equal(upstream.turn[0].authorization, 'Bearer it-turn-token');
  });

  // A call nobody answers, for the 60 s ring timeout (checked at the end).
  const timeout = await startCall(alice, carol);
  check('timeout call rings', () => assert.deepEqual(timeout.body, { callId: timeout.callId, ring: 'sent' }));
  const timeoutStarted = Date.now();
  const timeoutSocket = await openSocket(alice, timeout.callId);

  // ---- The main call
  const main = await startCall(alice, bob);
  check('create', () => assert.deepEqual(main.body, { callId: main.callId, ring: 'sent' }));
  const ring = pushes(upstream, 'ring', main.callId)[0];
  check('ring push', () => {
    assert.equal(ring.token, 'tok-bob');
    assert.deepEqual(ring.android, { priority: 'HIGH', ttl: '30s' });
    assert.equal(ring.data.callerId, alice.uid);
    assert.equal(ring.data.callerName, 'Alice');
    assert.match(ring.data.sentAt, /^\d{13}$/);
  });
  const retry = await startCall(alice, bob, main.callId);
  check('idempotent retry', () => {
    assert.deepEqual(retry.body, main.body);
    assert.equal(pushes(upstream, 'ring', main.callId).length, 1);
  });
  await api('POST', '/v1/contacts', { user: carol, body: { code: bob.code } }); // so the contact check passes
  const exists = await startCall(carol, bob, main.callId);
  check('call_exists', () => assert.deepEqual([exists.status, exists.body], [409, { error: 'call_exists' }]));

  // WebSocket checks before the upgrade
  const plain = await api('GET', `/v1/calls/${main.callId}/ws`, { user: alice });
  check('426', () => assert.deepEqual([plain.status, plain.body], [426, { error: 'upgrade_required' }]));
  const noAuthWs = await upgrade(`/v1/calls/${main.callId}/ws`);
  check('401 ws', () => assert.deepEqual(noAuthWs, { status: 401, body: { error: 'unauthorized' } }));
  const notParty = await upgrade(`/v1/calls/${main.callId}/ws`, { Authorization: `Bearer ${carol.uid}.${carol.secret}` });
  check('403 ws', () => assert.deepEqual(notParty, { status: 403, body: { error: 'not_a_party' } }));
  const missing = await upgrade(`/v1/calls/${newCallId()}/ws`, { Authorization: `Bearer ${alice.uid}.${alice.secret}` });
  check('404 ws', () => assert.deepEqual(missing, { status: 404, body: { error: 'no_such_call' } }));

  const a1 = await openSocket(alice, main.callId);
  await waitFor('caller state', () => a1.messages.length >= 1);
  check('caller first state', () => {
    assert.equal(a1.messages[0].t, 'state');
    assert.equal(a1.messages[0].call.state, 'ringing');
    assert.equal(a1.messages[0].call.delivered, false);
  });
  // The "ping" sent on open is answered by the runtime's auto-response.
  await waitFor('pong', () => a1.raw.includes('pong'));

  const c1 = await act(alice, main.callId, { type: 'candidates', list: [cand(1), cand(2), cand(1)] });
  check('caller candidates', () => assert.deepEqual(c1.body, { ok: true, changed: true, state: 'ringing' }));

  const b1 = await openSocket(bob, main.callId);
  await waitFor('callee replay', () => b1.messages.length >= 3);
  await waitFor('delivered broadcast', () => a1.messages.some((m) => m.t === 'state' && m.call.delivered));
  check('callee replay and delivered', () => {
    assert.deepEqual(
      b1.messages.map((m) => [m.t, m.seq]),
      [
        ['state', undefined],
        ['candidate', 1],
        ['candidate', 2],
      ],
    );
    assert.equal(b1.messages[0].call.delivered, true);
    assert.deepEqual(b1.messages[1], { t: 'candidate', seq: 1, ...cand(1) });
  });

  await act(bob, main.callId, { type: 'candidates', list: [cand(3)] });
  await waitFor('candidate relay', () => a1.messages.some((m) => m.t === 'candidate' && m.seq === 3));
  check('relay to the other party only', () => assert.equal(b1.messages.filter((m) => m.t === 'candidate').length, 2));

  const wrong = await act(alice, main.callId, { type: 'accept', answer: { sdp: sdp('a'), rev: 1 } });
  check('wrong_party', () => assert.deepEqual([wrong.status, wrong.body], [403, { error: 'wrong_party' }]));
  const carolView = await view(carol, main.callId);
  const bobCancel = await act(bob, main.callId, { type: 'cancel' });
  check('not_a_party / wrong_party', () => {
    assert.deepEqual([carolView.status, carolView.body], [403, { error: 'not_a_party' }]);
    assert.deepEqual([bobCancel.status, bobCancel.body], [403, { error: 'wrong_party' }]);
  });

  const stale = await act(bob, main.callId, { type: 'accept', answer: { sdp: sdp('answer-1'), rev: 2 } });
  check('stale_rev', () => assert.deepEqual([stale.status, stale.body], [409, { error: 'stale_rev' }]));
  const accepted = await act(bob, main.callId, { type: 'accept', answer: { sdp: sdp('answer-1'), rev: 1 } });
  check('accept', () => assert.deepEqual(accepted.body, { ok: true, changed: true, state: 'accepted' }));
  await waitFor('accepted broadcast', () =>
    [a1, b1].every((s) => s.messages.some((m) => m.t === 'state' && m.call.state === 'accepted')),
  );

  const offer2 = await act(alice, main.callId, { type: 'offer', sdp: sdp('offer-2'), rev: 2 });
  check('ice restart offer', () => assert.equal(offer2.body.changed, true));
  await waitFor('offer broadcast', () => b1.messages.some((m) => m.t === 'state' && m.call.offer?.rev === 2));
  const answer2 = await act(bob, main.callId, { type: 'answer', sdp: sdp('answer-2'), rev: 2 });
  check('ice restart answer', () => assert.equal(answer2.body.changed, true));
  await waitFor('answer broadcast', () => a1.messages.some((m) => m.t === 'state' && m.call.answer?.rev === 2));

  const b2 = await openSocket(bob, main.callId, 1);
  await waitFor('replay after=1', () => b2.messages.length >= 2);
  check('?after replay', () =>
    assert.deepEqual(
      b2.messages.map((m) => [m.t, m.seq]),
      [
        ['state', undefined],
        ['candidate', 2],
      ],
    ),
  );

  const ended = await act(alice, main.callId, { type: 'end' });
  check('end', () => assert.deepEqual(ended.body, { ok: true, changed: true, state: 'ended' }));
  await waitFor('sockets closed', () => [a1, b1, b2].every((s) => s.closed));
  check('final broadcast and close 1000', () => {
    for (const s of [a1, b1, b2]) {
      assert.equal(s.messages.at(-1).call.state, 'ended');
      assert.equal(s.messages.at(-1).call.endedBy, alice.uid);
      assert.equal(s.closed.code, 1000);
    }
  });
  const afterEnd = await view(bob, main.callId);
  check('view after end', () => assert.equal(afterEnd.body.call.state, 'ended'));
  const late = await openSocket(bob, main.callId);
  await waitFor('late socket closed', () => late.closed);
  check('connect after final', () => {
    assert.deepEqual(
      late.messages.map((m) => [m.t, m.call?.state]),
      [['state', 'ended']],
    );
    assert.equal(late.closed.code, 1000);
  });

  // ---- Cancel by the caller: cancel push to the callee
  const cancelled = await startCall(alice, bob);
  const cancel = await act(alice, cancelled.callId, { type: 'cancel' });
  check('cancel', () => assert.deepEqual(cancel.body, { ok: true, changed: true, state: 'cancelled' }));
  await waitFor('cancel push', () => pushes(upstream, 'cancel', cancelled.callId).length === 1);
  check('cancel push', () => {
    const push = pushes(upstream, 'cancel', cancelled.callId)[0];
    assert.equal(push.token, 'tok-bob');
    assert.deepEqual(push.android, { priority: 'HIGH', ttl: '60s' });
  });

  // ---- Callee can't be rung
  const noToken = await startCall(alice, dave);
  check('unreachable (no token)', () => assert.deepEqual(noToken.body, { callId: noToken.callId, ring: 'unreachable' }));
  const noTokenView = (await view(alice, noToken.callId)).body.call;
  check('cancelled by server', () => assert.deepEqual([noTokenView.state, noTokenView.endedBy], ['cancelled', 'server']));

  upstream.dead.add('tok-erin');
  const dead = await startCall(alice, erin);
  check('unreachable (UNREGISTERED)', () => assert.equal(dead.body.ring, 'unreachable'));
  const fcmBefore = upstream.fcm.length;
  const deadAgain = await startCall(alice, erin);
  check('token cleared', () => {
    assert.equal(deadAgain.body.ring, 'unreachable');
    assert.equal(upstream.fcm.length, fcmBefore);
  });

  const failedBefore = upstream.fcm.length;
  const failed = await startCall(alice, fay);
  check('failed with reason after one retry', () => {
    assert.deepEqual(failed.body, { callId: failed.callId, ring: 'failed', reason: 'fcm_503' });
    assert.equal(upstream.fcm.length - failedBefore, 2);
  });

  // ---- Ring timeout alarm (real 60 s)
  const waitMs = Math.max(0, timeoutStarted + 60_000 - Date.now());
  console.log(`waiting ${Math.ceil(waitMs / 1000)} s for the ring timeout alarm...`);
  await waitFor(
    'ring timeout',
    async () => (await view(alice, timeout.callId)).body.call.state === 'missed',
    waitMs + 20_000,
  );
  const missed = (await view(alice, timeout.callId)).body.call;
  check('missed by server', () => assert.deepEqual([missed.state, missed.endedBy], ['missed', 'server']));
  await waitFor('timeout cancel push', () => pushes(upstream, 'cancel', timeout.callId).length === 1);
  await waitFor('timeout socket closed', () => timeoutSocket.closed);
  check('timeout broadcast', () => {
    assert.equal(pushes(upstream, 'cancel', timeout.callId)[0].token, 'tok-carol');
    assert.equal(timeoutSocket.messages.at(-1).call.state, 'missed');
    assert.equal(timeoutSocket.closed.code, 1000);
  });

  // ---- Messages and files (encrypted by the phones; opaque here)
  const msgId = randomBytes(16).toString('base64url');
  const sent = await api('POST', '/v1/messages', { user: alice, body: { to: bob.uid, id: msgId, kind: 'msg', body: 'sealed' } });
  check('message stored and pushed', () => assert.deepEqual([sent.status, sent.body.seq, sent.body.pushed], [200, 1, true]));
  await waitFor('message push', () => pushes(upstream, 'msg').some((m) => m.data.id === msgId));
  const fileBytes = randomBytes(40_000);
  const uploaded = await fetch(`${BASE}/v1/blobs?to=${bob.uid}`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${alice.uid}.${alice.secret}`, 'Content-Type': 'application/octet-stream' },
    body: fileBytes,
  }).then((r) => r.json());
  const withFile = await api('POST', '/v1/messages', {
    user: alice,
    body: { to: bob.uid, id: randomBytes(16).toString('base64url'), kind: 'msg', body: 'sealed-2', blob: uploaded.id },
  });
  const inbox = await api('GET', '/v1/inbox', { user: bob });
  const downloaded = Buffer.from(
    await fetch(`${BASE}/v1/blobs/${uploaded.id}`, { headers: { Authorization: `Bearer ${bob.uid}.${bob.secret}` } }).then((r) =>
      r.arrayBuffer(),
    ),
  );
  check('inbox and file', () => {
    assert.deepEqual(inbox.body.messages.map((m) => [m.seq, m.body, m.blob]), [
      [1, 'sealed', null],
      [2, 'sealed-2', uploaded.id],
    ]);
    assert.ok(downloaded.equals(fileBytes));
  });
  await api('POST', '/v1/inbox/ack', { user: bob, body: { upTo: withFile.body.seq, blobs: [uploaded.id] } });
  const emptied = await api('GET', '/v1/inbox', { user: bob });
  const gone = await fetch(`${BASE}/v1/blobs/${uploaded.id}`, { headers: { Authorization: `Bearer ${bob.uid}.${bob.secret}` } });
  check('ack deletes', () => assert.deepEqual([emptied.body.messages.length, gone.status], [0, 404]));

  // ---- A group ride: invite, join, relay
  const roomId = newCallId();
  const created = await api('POST', '/v1/rooms', { user: alice, body: { roomId, kind: 'ride', invite: [bob.uid, carol.uid] } });
  check('room created', () => assert.deepEqual(created.body.room.members.map((m) => m.name), ['Alice', 'Bob', 'Carol']));
  await waitFor('room invites', () => pushes(upstream, 'room').filter((m) => m.data.roomId === roomId).length === 2);
  const ra = await openSocket(alice, roomId, undefined, 'rooms');
  await waitFor('room welcome', () => ra.messages.some((m) => m.t === 'welcome'));
  const rb = await openSocket(bob, roomId, undefined, 'rooms');
  await waitFor('joined event', () => ra.messages.some((m) => m.t === 'joined' && m.uid === bob.uid));
  rb.ws.send(JSON.stringify({ t: 'signal', to: alice.uid, data: { type: 'offer', sdp: 'v=0' } }));
  await waitFor('relayed signal', () => ra.messages.some((m) => m.t === 'signal' && m.from === bob.uid));
  rb.ws.send(JSON.stringify({ t: 'leave' }));
  await waitFor('left event', () => ra.messages.some((m) => m.t === 'left' && m.uid === bob.uid));
  ra.ws.close(1000, 'bye');

  // Nothing secret ever left the server.
  // A ride shared live
  const liveId = newCallId();
  const shared = await api('POST', '/v1/live', { user: alice, body: { liveId, to: [bob.uid, carol.uid] } });
  check('live created', () => assert.deepEqual(shared.body.live.followers.map((f) => [f.name, f.watching]), [['Bob', false], ['Carol', false]]));
  const rider = await openSocket(alice, liveId, undefined, 'live');
  await waitFor('live rider hello', () => rider.messages.some((m) => m.t === 'hi' && m.next === 0));
  rider.ws.send(JSON.stringify({ t: 'track', n: 0, d: 'line-0' }));
  await waitFor('live piece kept', () => rider.messages.some((m) => m.t === 'ok' && m.n === 0));
  const viewer = await openSocket(bob, liveId, undefined, 'live');
  await waitFor('live follower gets the line', () => viewer.messages.some((m) => m.t === 'ready'));
  check('live backlog', () => assert.deepEqual(viewer.messages.map((m) => m.t), ['hi', 'track', 'ready']));
  await waitFor('live rider sees who watches', () => rider.messages.some((m) => m.t === 'live' && m.live.followers[0].watching));
  rider.ws.send(JSON.stringify({ t: 'pos', d: 'here' }));
  await waitFor('live position', () => viewer.messages.some((m) => m.t === 'pos' && m.d === 'here'));
  const outsider = await upgrade(`/v1/live/${newCallId()}/ws`, { Authorization: `Bearer ${bob.uid}.${bob.secret}` });
  check('live 404', () => assert.deepEqual(outsider, { status: 404, body: { error: 'no_such_live' } }));
  rider.ws.send(JSON.stringify({ t: 'end' }));
  await waitFor('live ended for all', () => viewer.closed?.code === 1000 && rider.closed?.code === 1000);
  check('live ended message', () => assert.equal(viewer.messages.at(-1).t, 'ended'));
  const after = await upgrade(`/v1/live/${liveId}/ws`, { Authorization: `Bearer ${bob.uid}.${bob.secret}` });
  check('live gone afterwards', () => assert.equal(after.status, 404));

  check('no tokens or secrets in replies', () => {
    for (const s of [a1, b1, b2, late, timeoutSocket]) {
      const text = JSON.stringify(s.messages);
      for (const secret of ['tok-', alice.secret, bob.secret]) assert.ok(!text.includes(secret));
    }
  });
}

// ---------------------------------------------------------------------------

async function main() {
  const temp = mkdtempSync(path.join(os.tmpdir(), 'audio-router-it-'));
  const hadWranglerDir = existsSync(path.join(ROOT, '.wrangler'));
  const { json, publicKey } = await makeServiceAccount();
  const { server, state } = await startUpstream(publicKey);
  const upstreamUrl = `http://127.0.0.1:${server.address().port}`;
  const port = await freePort();
  const inspectorPort = await freePort();
  BASE = `http://127.0.0.1:${port}`;

  const args = [
    path.join(ROOT, 'node_modules', 'wrangler', 'bin', 'wrangler.js'),
    'dev',
    '--ip',
    '127.0.0.1',
    '--port',
    String(port),
    '--inspector-port',
    String(inspectorPort),
    '--persist-to',
    path.join(temp, 'state'),
    '--show-interactive-dev-session=false',
    '--var',
    `FIREBASE_SERVICE_ACCOUNT:${json}`,
    '--var',
    'TURN_KEY_ID:it-turn-key',
    '--var',
    'TURN_KEY_API_TOKEN:it-turn-token',
    '--var',
    `FCM_BASE_URL:${upstreamUrl}`,
    '--var',
    `OAUTH_TOKEN_URL:${upstreamUrl}/token`,
    '--var',
    `TURN_BASE_URL:${upstreamUrl}`,
  ];
  const child = spawn(process.execPath, args, {
    cwd: ROOT,
    env: { ...process.env, WRANGLER_SEND_METRICS: 'false', XDG_CONFIG_HOME: path.join(temp, 'config') },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  let log = '';
  child.stdout.on('data', (d) => (log += d));
  child.stderr.on('data', (d) => (log += d));

  let failed = false;
  try {
    await waitFor(
      'wrangler dev to start',
      async () => {
        if (child.exitCode !== null) throw new Error(`wrangler dev exited:\n${log}`);
        try {
          return (await fetch(`${BASE}/`)).ok;
        } catch {
          return false;
        }
      },
      90_000,
    );
    await scenarios(state, upstreamUrl);
    console.log(`integration: all ${checks} checks passed`);
  } catch (err) {
    failed = true;
    console.error(err);
    console.error(`--- wrangler dev output (last 4000 chars) ---\n${log.slice(-4000)}`);
  } finally {
    if (process.platform === 'win32') {
      try {
        execFileSync('taskkill', ['/pid', String(child.pid), '/T', '/F'], { stdio: 'ignore' });
      } catch {
        // already gone
      }
    } else {
      child.kill('SIGTERM');
    }
    server.close();
    await new Promise((r) => setTimeout(r, 1000)); // let workerd release its files
    rmSync(temp, { recursive: true, force: true });
    if (!hadWranglerDir) rmSync(path.join(ROOT, '.wrangler'), { recursive: true, force: true });
  }
  process.exit(failed ? 1 : 0);
}

main();
