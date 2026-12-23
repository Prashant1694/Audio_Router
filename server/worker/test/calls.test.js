import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  call,
  callModule,
  callObject,
  connect,
  newCallId,
  link,
  registerUser,
  sdp,
  world,
  withClock,
} from './helpers.js';

const { RING_TIMEOUT_MS, MAX_CALL_MS, CLEANUP_MS } = callModule;
const VIEW_KEYS = [
  'answer',
  'callId',
  'calleeId',
  'calleeName',
  'callerId',
  'callerName',
  'createdAt',
  'delivered',
  'endedBy',
  'offer',
  'ring',
  'state',
].sort();

const { env, upstream } = await world();
const alice = await registerUser(env, 'Alice', 'tok-alice');
const bob = await registerUser(env, 'Bob', 'tok-bob');
const carol = await registerUser(env, 'Carol', 'tok-carol');
const dave = await registerUser(env, 'Dave'); // no push token
link(env, alice, bob, carol, dave);
const directorySql = env.DIRECTORY.instances.get('directory').sql;

function startCall(from, to, callId = newCallId(), offerSdp = sdp('offer-1')) {
  return call(env, 'POST', '/v1/calls', { auth: from, body: { callId, to: to.uid, offer: { sdp: offerSdp } } }).then(
    (res) => ({ ...res, callId }),
  );
}

function act(user, callId, body) {
  return call(env, 'POST', `/v1/calls/${callId}`, { auth: user, body });
}

async function view(user, callId) {
  return call(env, 'GET', `/v1/calls/${callId}`, { auth: user });
}

function candidate(n, mid = '0') {
  return { candidate: `candidate:${n} 1 udp 2122260223 192.0.2.${n % 250} 5000${n % 10} typ host`, sdpMid: mid, sdpMLineIndex: 0 };
}

function noSecretsIn(text) {
  for (const secret of ['tok-alice', 'tok-bob', 'tok-carol', alice.secret, bob.secret]) {
    assert.ok(!text.includes(secret), `leaked ${secret.slice(0, 8)}...`);
  }
}

test('create: input checks', async () => {
  const good = { callId: newCallId(), to: bob.uid, offer: { sdp: sdp('x') } };
  for (const body of [
    { ...good, callId: undefined },
    { ...good, callId: 'short' },
    { ...good, callId: 'has spaces and more!' },
    { ...good, callId: 'x'.repeat(65) },
    { ...good, to: undefined },
    { ...good, to: 42 },
    { ...good, offer: undefined },
    { ...good, offer: 'v=0' },
    { ...good, offer: { sdp: '' } },
    { ...good, offer: { sdp: 'x'.repeat(16385) } },
  ]) {
    const res = await call(env, 'POST', '/v1/calls', { auth: alice, body });
    assert.equal(res.status, 400, JSON.stringify(body).slice(0, 80));
    assert.deepEqual(res.body, { error: 'bad_request' });
  }
  assert.deepEqual((await call(env, 'POST', '/v1/calls', { auth: alice, body: { ...good, to: alice.uid } })).body, {
    error: 'self_call',
  });
  for (const to of ['B'.repeat(22), 'not-a-uid']) {
    const res = await call(env, 'POST', '/v1/calls', { auth: alice, body: { ...good, to } });
    assert.equal(res.status, 404);
    assert.deepEqual(res.body, { error: 'unknown_user' });
  }
  // 16384 characters is fine.
  assert.equal((await startCall(alice, bob, newCallId(), 'x'.repeat(16384))).status, 200);
});

test('create: rings the callee with a high-priority data message', async () => {
  const before = upstream.pushes('ring').length;
  const res = await startCall(alice, bob);
  assert.equal(res.status, 200);
  assert.deepEqual(res.body, { callId: res.callId, ring: 'sent' });
  const rings = upstream.pushes('ring');
  assert.equal(rings.length, before + 1);
  const ring = rings.at(-1);
  assert.equal(ring.token, 'tok-bob');
  assert.deepEqual(ring.android, { priority: 'HIGH', ttl: '30s' });
  assert.equal(ring.data.callId, res.callId);
  assert.equal(ring.data.callerId, alice.uid);
  assert.equal(ring.data.callerName, 'Alice');
  assert.match(ring.data.sentAt, /^\d{13}$/);

  const seen = await view(bob, res.callId);
  assert.equal(seen.status, 200);
  const v = seen.body.call;
  assert.deepEqual(Object.keys(v).sort(), VIEW_KEYS);
  assert.deepEqual(
    { ...v, createdAt: 0 },
    {
      callId: res.callId,
      callerId: alice.uid,
      calleeId: bob.uid,
      callerName: 'Alice',
      calleeName: 'Bob',
      state: 'ringing',
      delivered: false,
      offer: { sdp: sdp('offer-1'), rev: 1 },
      answer: null,
      endedBy: null,
      createdAt: 0,
      ring: 'sent',
    },
  );
  assert.equal(callObject(env, res.callId).ctx.storage.alarm, v.createdAt + RING_TIMEOUT_MS);
  noSecretsIn(seen.text + JSON.stringify(res.body));

  assert.deepEqual((await view(carol, res.callId)).body, { error: 'not_a_party' });
  assert.equal((await view(carol, res.callId)).status, 403);
  assert.deepEqual((await view(alice, newCallId())).body, { error: 'no_such_call' });
  assert.equal((await view(alice, 'bad id')).status, 404);
});

test('create: a retry gets the stored result without a second ring; other pairs get 409', async () => {
  const first = await startCall(alice, bob);
  const rings = upstream.pushes('ring').length;
  const again = await startCall(alice, bob, first.callId);
  assert.equal(again.status, 200);
  assert.deepEqual(again.body, first.body);
  assert.equal(upstream.pushes('ring').length, rings);

  for (const [from, to] of [
    [carol, bob],
    [alice, carol],
    [bob, alice],
  ]) {
    const res = await startCall(from, to, first.callId);
    assert.equal(res.status, 409);
    assert.deepEqual(res.body, { error: 'call_exists' });
  }
});

test('create: a retry that arrives during the ring waits for it', async () => {
  const saved = globalThis.fetch;
  globalThis.fetch = async (input, init) => {
    await new Promise((r) => setTimeout(r, 50));
    return saved(input, init);
  };
  try {
    const callId = newCallId();
    const rings = upstream.pushes('ring').length;
    const [a, b] = await Promise.all([startCall(alice, bob, callId), startCall(alice, bob, callId)]);
    assert.deepEqual(a.body, { callId, ring: 'sent' });
    assert.deepEqual(b.body, { callId, ring: 'sent' });
    assert.equal(upstream.pushes('ring').length, rings + 1);
  } finally {
    globalThis.fetch = saved;
  }
});

test('create: no push token -> unreachable, cancelled by the server, no FCM call', async () => {
  const fcmCalls = upstream.fcm.length;
  const res = await startCall(alice, dave);
  assert.deepEqual(res.body, { callId: res.callId, ring: 'unreachable' });
  assert.equal(upstream.fcm.length, fcmCalls);
  const v = (await view(alice, res.callId)).body.call;
  assert.equal(v.state, 'cancelled');
  assert.equal(v.endedBy, 'server');
  assert.equal(v.ring, 'unreachable');
});

test('create: UNREGISTERED -> unreachable and the token is cleared', async () => {
  const erin = await registerUser(env, 'Erin', 'tok-erin');
  link(env, alice, erin);
  upstream.dead.add('tok-erin');
  const res = await startCall(alice, erin);
  assert.deepEqual(res.body, { callId: res.callId, ring: 'unreachable' });
  assert.equal(directorySql.exec('SELECT fcm_token FROM users WHERE uid = ?', erin.uid).one().fcm_token, null);
  const obj = callObject(env, res.callId);
  await obj.ctx.drain();
  assert.equal(obj.ctx.storage.kv.get('pushToken'), undefined);
  assert.equal((await view(alice, res.callId)).body.call.state, 'cancelled');
  assert.equal(upstream.pushes('cancel').filter((m) => m.token === 'tok-erin').length, 0, 'no cancel push');

  const fcmCalls = upstream.fcm.length;
  assert.equal((await startCall(alice, erin)).body.ring, 'unreachable');
  assert.equal(upstream.fcm.length, fcmCalls, 'no FCM call for a cleared token');
});

test('create: other FCM failures -> failed with a reason, after one retry', async () => {
  const fay = await registerUser(env, 'Fay', 'tok-503'); // FCM was down at sign-up: token kept
  link(env, alice, fay);
  const before = upstream.fcm.length;
  const res = await startCall(alice, fay);
  assert.deepEqual(res.body, { callId: res.callId, ring: 'failed', reason: 'fcm_503' });
  assert.equal(upstream.fcm.length - before, 2);
  const v = (await view(alice, res.callId)).body.call;
  assert.deepEqual([v.state, v.endedBy, v.ring], ['cancelled', 'server', 'failed']);
  await callObject(env, res.callId).ctx.drain();
  assert.equal(upstream.pushes('cancel').filter((m) => m.token === 'tok-503').length, 0, 'no cancel push');

  const gus = await registerUser(env, 'Gus', 'tok-gus');
  link(env, alice, gus);
  directorySql.exec('UPDATE users SET fcm_token = ? WHERE uid = ?', 'tok-mismatch', gus.uid);
  assert.deepEqual((await startCall(alice, gus)).body.reason, 'sender_mismatch');

  const flaky = await registerUser(env, 'Flo', 'tok-ok-flo');
  link(env, alice, flaky);
  directorySql.exec('UPDATE users SET fcm_token = ? WHERE uid = ?', 'tok-flaky', flaky.uid);
  assert.equal((await startCall(alice, flaky)).body.ring, 'sent', 'a 503 then 200 is a sent ring');
});

test('create: a ring interrupted by a restart is reported as failed on retry', async () => {
  const res = await startCall(alice, bob);
  const obj = callObject(env, res.callId);
  const stored = obj.ctx.storage.kv.get('call');
  obj.ctx.storage.kv.put('call', { ...stored, ring: null }); // as if the object died mid-ring
  const retry = await startCall(alice, bob, res.callId);
  assert.deepEqual(retry.body, { callId: res.callId, ring: 'failed', reason: 'interrupted' });
  assert.equal((await view(alice, res.callId)).body.call.state, 'cancelled');
});

test('ws: 426, 401, 403 and 404 before any upgrade', async () => {
  const { callId } = await startCall(alice, bob);
  const plain = await call(env, 'GET', `/v1/calls/${callId}/ws`, { auth: alice });
  assert.equal(plain.status, 426);
  assert.deepEqual(plain.body, { error: 'upgrade_required' });
  const upgrade = { Upgrade: 'websocket', Connection: 'Upgrade' };
  assert.equal((await call(env, 'GET', `/v1/calls/${callId}/ws`, { headers: upgrade })).status, 401);
  assert.deepEqual(await connect(env, carol, callId), { status: 403, body: { error: 'not_a_party' } });
  assert.deepEqual(await connect(env, alice, newCallId()), { status: 404, body: { error: 'no_such_call' } });
  assert.equal(callObject(env, callId).ctx.sockets.length, 0);
  // A spoofed uid header is replaced by the authenticated one.
  const spoofed = await call(env, 'GET', `/v1/calls/${callId}/ws`, {
    auth: carol,
    headers: { ...upgrade, 'X-Audio-Router-Uid': alice.uid },
  });
  assert.equal(spoofed.status, 403);
});

test('full call: create, ws, candidates, accept, ICE restart, end', async () => {
  const { callId } = await startCall(alice, bob);
  const obj = callObject(env, callId);

  // Caller connects first.
  const a1 = await connect(env, alice, callId);
  assert.equal(a1.status, 101);
  assert.deepEqual(a1.socket.tags, [alice.uid]);
  assert.equal(obj.ctx.autoResponse.request, 'ping');
  assert.equal(obj.ctx.autoResponse.response, 'pong');
  let msgs = a1.socket.messages();
  assert.equal(msgs.length, 1);
  assert.equal(msgs[0].t, 'state');
  assert.deepEqual(Object.keys(msgs[0].call).sort(), VIEW_KEYS);
  assert.equal(msgs[0].call.delivered, false);

  // Caller trickles candidates while ringing; the duplicate is dropped.
  let res = await act(alice, callId, { type: 'candidates', list: [candidate(1), candidate(2), candidate(1)] });
  assert.deepEqual(res.body, { ok: true, changed: true, state: 'ringing' });
  res = await act(alice, callId, { type: 'candidates', list: [candidate(2)] });
  assert.deepEqual(res.body, { ok: true, changed: false, state: 'ringing' });
  assert.equal(a1.socket.sent.length, 1, 'own candidates are not echoed');

  // Callee connects: state (delivered) and the caller's candidates; the caller hears "delivered".
  const b1 = await connect(env, bob, callId);
  msgs = b1.socket.messages();
  assert.deepEqual(
    msgs.map((m) => m.t),
    ['state', 'candidate', 'candidate'],
  );
  assert.equal(msgs[0].call.delivered, true);
  assert.deepEqual(msgs[1], { t: 'candidate', seq: 1, ...candidate(1) });
  assert.deepEqual(msgs[2], { t: 'candidate', seq: 2, ...candidate(2) });
  msgs = a1.socket.messages();
  assert.equal(msgs.length, 2);
  assert.equal(msgs[1].call.delivered, true);

  // Callee candidates go to the caller only.
  res = await act(bob, callId, { type: 'candidates', list: [candidate(3, '1')] });
  assert.equal(res.body.changed, true);
  assert.deepEqual(a1.socket.messages().at(-1), { t: 'candidate', seq: 3, ...candidate(3, '1') });
  assert.equal(b1.socket.sent.length, 3);

  // Wrong parties.
  for (const [user, body] of [
    [alice, { type: 'accept', answer: { sdp: sdp('a'), rev: 1 } }],
    [alice, { type: 'decline' }],
    [alice, { type: 'busy' }],
    [alice, { type: 'answer', sdp: sdp('a'), rev: 1 }],
    [bob, { type: 'cancel' }],
    [bob, { type: 'offer', sdp: sdp('o'), rev: 2 }],
  ]) {
    const r = await act(user, callId, body);
    assert.equal(r.status, 403, body.type);
    assert.deepEqual(r.body, { error: 'wrong_party' });
  }
  assert.deepEqual((await act(carol, callId, { type: 'end' })).body, { error: 'not_a_party' });

  // Accept.
  assert.deepEqual((await act(bob, callId, { type: 'accept', answer: { sdp: sdp('answer-1'), rev: 2 } })).body, {
    error: 'stale_rev',
  });
  assert.equal((await act(bob, callId, { type: 'accept', answer: { rev: 1 } })).status, 400);
  assert.equal((await act(bob, callId, { type: 'accept' })).status, 400);
  res = await act(bob, callId, { type: 'accept', answer: { sdp: sdp('answer-1'), rev: 1 } });
  assert.deepEqual(res.body, { ok: true, changed: true, state: 'accepted' });
  for (const socket of [a1.socket, b1.socket]) {
    const last = socket.messages().at(-1);
    assert.equal(last.t, 'state');
    assert.equal(last.call.state, 'accepted');
    assert.deepEqual(last.call.answer, { sdp: sdp('answer-1'), rev: 1 });
  }
  const acceptedAt = obj.ctx.storage.kv.get('call').acceptedAt;
  assert.equal(obj.ctx.storage.alarm, acceptedAt + MAX_CALL_MS);
  assert.deepEqual((await act(bob, callId, { type: 'accept', answer: { sdp: sdp('answer-1'), rev: 1 } })).body, {
    ok: true,
    changed: false,
    state: 'accepted',
  });
  res = await act(bob, callId, { type: 'accept', answer: { sdp: sdp('other'), rev: 1 } });
  assert.equal(res.status, 409);
  assert.deepEqual(res.body, { error: 'not_ringing', state: 'accepted' });
  for (const type of ['decline', 'busy']) {
    assert.deepEqual((await act(bob, callId, { type })).body, { ok: true, changed: false, state: 'accepted' });
  }
  assert.deepEqual((await act(alice, callId, { type: 'cancel' })).body, { ok: true, changed: false, state: 'accepted' });
  assert.deepEqual((await act(alice, callId, { type: 'missed' })).body, { ok: true, changed: false, state: 'accepted' });

  // ICE restart: new offer from the caller, answer from the callee.
  assert.deepEqual((await act(alice, callId, { type: 'offer', sdp: sdp('offer-1'), rev: 1 })).body.changed, false);
  assert.deepEqual((await act(alice, callId, { type: 'offer', sdp: sdp('offer-x'), rev: 1 })).body, { error: 'stale_rev' });
  res = await act(alice, callId, { type: 'offer', sdp: sdp('offer-2'), rev: 2 });
  assert.deepEqual(res.body, { ok: true, changed: true, state: 'accepted' });
  assert.deepEqual(b1.socket.messages().at(-1).call.offer, { sdp: sdp('offer-2'), rev: 2 });
  assert.deepEqual((await act(alice, callId, { type: 'offer', sdp: sdp('offer-2'), rev: 2 })).body.changed, false);
  assert.deepEqual((await act(bob, callId, { type: 'answer', sdp: sdp('answer-x'), rev: 1 })).body, { error: 'stale_rev' });
  res = await act(bob, callId, { type: 'answer', sdp: sdp('answer-2'), rev: 2 });
  assert.deepEqual(res.body, { ok: true, changed: true, state: 'accepted' });
  assert.deepEqual(a1.socket.messages().at(-1).call.answer, { sdp: sdp('answer-2'), rev: 2 });
  assert.equal((await act(bob, callId, { type: 'answer', sdp: sdp('answer-2'), rev: 2 })).body.changed, false);

  // A reconnect with ?after= gets only what it missed from the other party.
  const b2 = await connect(env, bob, callId, 1);
  msgs = b2.socket.messages();
  assert.deepEqual(
    msgs.map((m) => [m.t, m.seq]),
    [
      ['state', undefined],
      ['candidate', 2],
    ],
  );
  assert.equal(msgs[0].call.state, 'accepted');
  const a2 = await connect(env, alice, callId, 3);
  assert.deepEqual(
    a2.socket.messages().map((m) => m.t),
    ['state'],
  );

  // End.
  const cancelsBefore = upstream.pushes('cancel').length;
  res = await act(alice, callId, { type: 'end' });
  assert.deepEqual(res.body, { ok: true, changed: true, state: 'ended' });
  for (const socket of [a1.socket, b1.socket, b2.socket, a2.socket]) {
    const last = socket.messages().at(-1);
    assert.equal(last.call.state, 'ended');
    assert.equal(last.call.endedBy, alice.uid);
    assert.equal(socket.closeCode, 1000);
  }
  await obj.ctx.drain();
  assert.equal(upstream.pushes('cancel').length, cancelsBefore, 'no cancel push after an accepted call');
  const endedAt = obj.ctx.storage.kv.get('call').endedAt;
  assert.equal(obj.ctx.storage.alarm, endedAt + CLEANUP_MS);

  // After the end.
  assert.equal((await view(bob, callId)).body.call.state, 'ended');
  assert.deepEqual((await act(bob, callId, { type: 'end' })).body, { ok: true, changed: false, state: 'ended' });
  assert.deepEqual((await act(bob, callId, { type: 'candidates', list: [candidate(9)] })).body, {
    ok: true,
    changed: false,
    state: 'ended',
  });
  assert.deepEqual((await act(alice, callId, { type: 'offer', sdp: sdp('offer-3'), rev: 3 })).body, {
    error: 'not_accepted',
    state: 'ended',
  });
  const late = await connect(env, bob, callId);
  assert.deepEqual(
    late.socket.messages().map((m) => [m.t, m.call?.state]),
    [['state', 'ended']],
  );
  assert.equal(late.socket.closeCode, 1000);

  for (const socket of [a1.socket, b1.socket, b2.socket, a2.socket, late.socket]) noSecretsIn(socket.sent.join('\n'));
});

test('cancel by the caller sends the callee a cancel push', async () => {
  const { callId } = await startCall(alice, bob);
  const b = await connect(env, bob, callId);
  const res = await act(alice, callId, { type: 'cancel' });
  assert.deepEqual(res.body, { ok: true, changed: true, state: 'cancelled' });
  assert.equal(b.socket.closeCode, 1000);
  await callObject(env, callId).ctx.drain();
  const cancel = upstream.pushes('cancel').at(-1);
  assert.equal(cancel.token, 'tok-bob');
  assert.deepEqual(cancel.android, { priority: 'HIGH', ttl: '60s' });
  assert.deepEqual(Object.keys(cancel.data).sort(), ['callId', 'callerId', 'callerName', 'sentAt', 'type']);
  assert.equal(cancel.data.callId, callId);
  assert.equal(cancel.data.callerId, alice.uid);
  assert.equal(cancel.data.callerName, 'Alice');
  assert.deepEqual((await act(bob, callId, { type: 'decline' })).body, { ok: true, changed: false, state: 'cancelled' });
  assert.equal((await view(alice, callId)).body.call.endedBy, alice.uid);
});

test('decline, busy, missed and end while ringing', async () => {
  const cases = [
    [bob, { type: 'decline' }, 'declined', false],
    [bob, { type: 'busy' }, 'busy', false],
    [bob, { type: 'missed' }, 'missed', false],
    [alice, { type: 'missed' }, 'missed', true],
    [alice, { type: 'end' }, 'cancelled', true],
    [bob, { type: 'end' }, 'declined', false],
  ];
  for (const [user, body, state, pushed] of cases) {
    const { callId } = await startCall(alice, bob);
    const before = upstream.pushes('cancel').filter((m) => m.data.callId === callId).length;
    const res = await act(user, callId, body);
    assert.deepEqual(res.body, { ok: true, changed: true, state }, `${body.type} by ${user.name}`);
    await callObject(env, callId).ctx.drain();
    const after = upstream.pushes('cancel').filter((m) => m.data.callId === callId).length;
    assert.equal(after - before, pushed ? 1 : 0, `${body.type} by ${user.name} cancel push`);
    const v = (await view(alice, callId)).body.call;
    assert.equal(v.state, state);
    assert.equal(v.endedBy, user.uid);
  }
});

test('bad actions: unknown type, bad fields, bad candidates', async () => {
  const { callId } = await startCall(alice, bob);
  for (const body of [{}, { type: 'dance' }, { type: 'toString' }, { type: 42 }]) {
    const res = await act(alice, callId, body);
    assert.equal(res.status, 400, JSON.stringify(body));
    assert.deepEqual(res.body, { error: 'bad_request' });
  }
  const tooMany = Array.from({ length: 21 }, (_, i) => candidate(i));
  for (const list of [
    undefined,
    'x',
    [],
    tooMany,
    [{ ...candidate(1), candidate: 'x'.repeat(4097) }],
    [{ ...candidate(1), sdpMid: 'x'.repeat(65) }],
    [{ ...candidate(1), sdpMid: null }],
    [{ ...candidate(1), sdpMLineIndex: -1 }],
    [{ ...candidate(1), sdpMLineIndex: 0.5 }],
    [{ candidate: 'c', sdpMid: '0' }],
    [null],
  ]) {
    const res = await act(alice, callId, { type: 'candidates', list });
    assert.equal(res.status, 400, JSON.stringify(list)?.slice(0, 60));
  }
  // An empty candidate string (end of candidates) is allowed.
  assert.equal((await act(alice, callId, { type: 'candidates', list: [{ candidate: '', sdpMid: '0', sdpMLineIndex: 0 }] })).body.changed, true);
  assert.deepEqual((await act(bob, callId, { type: 'answer', sdp: sdp('a'), rev: 1 })).body, {
    error: 'not_accepted',
    state: 'ringing',
  });
  assert.deepEqual((await act(alice, callId, { type: 'offer', sdp: sdp('o'), rev: 2 })).body, {
    error: 'not_accepted',
    state: 'ringing',
  });
});

test('candidates: at most 200 per call, one seq counter for both parties', async () => {
  const { callId } = await startCall(alice, bob);
  for (let batch = 0; batch < 10; batch++) {
    const list = Array.from({ length: 20 }, (_, i) => candidate(batch * 20 + i));
    const user = batch % 2 === 0 ? alice : bob;
    assert.equal((await act(user, callId, { type: 'candidates', list })).body.changed, true);
  }
  const stored = callObject(env, callId).ctx.storage.kv.get('cands');
  assert.equal(stored.length, 200);
  assert.deepEqual(
    stored.map((c) => c.seq),
    Array.from({ length: 200 }, (_, i) => i + 1),
  );
  assert.deepEqual((await act(alice, callId, { type: 'candidates', list: [candidate(999)] })).body, {
    ok: true,
    changed: false,
    state: 'ringing',
  });
  // Same candidate string from the other party is not a duplicate.
  const { callId: second } = await startCall(alice, bob);
  await act(alice, second, { type: 'candidates', list: [candidate(1)] });
  assert.equal((await act(bob, second, { type: 'candidates', list: [candidate(1)] })).body.changed, true);
});

test('alarm: ring timeout -> missed by the server with a cancel push, then cleanup', async () => {
  const { callId } = await startCall(alice, bob);
  const obj = callObject(env, callId);
  const a = await connect(env, alice, callId);

  await obj.alarm(); // early: just re-arms
  const createdAt = obj.ctx.storage.kv.get('call').createdAt;
  assert.equal(obj.ctx.storage.alarm, createdAt + RING_TIMEOUT_MS);
  assert.equal((await view(alice, callId)).body.call.state, 'ringing');

  const before = upstream.pushes('cancel').filter((m) => m.data.callId === callId).length;
  await withClock(RING_TIMEOUT_MS + 1, () => obj.alarm());
  const v = (await view(alice, callId)).body.call;
  assert.deepEqual([v.state, v.endedBy], ['missed', 'server']);
  assert.equal(upstream.pushes('cancel').filter((m) => m.data.callId === callId).length, before + 1);
  assert.equal(a.socket.messages().at(-1).call.state, 'missed');
  assert.equal(a.socket.closeCode, 1000);
  const endedAt = obj.ctx.storage.kv.get('call').endedAt;
  assert.equal(obj.ctx.storage.alarm, endedAt + CLEANUP_MS);

  await withClock(RING_TIMEOUT_MS + CLEANUP_MS - 5000, () => obj.alarm()); // early again
  assert.equal((await view(alice, callId)).status, 200);
  await withClock(RING_TIMEOUT_MS + CLEANUP_MS + 1000, () => obj.alarm());
  assert.equal(obj.ctx.storage.deleted, 1);
  assert.equal(obj.ctx.storage.alarm, null);
  assert.deepEqual([...obj.ctx.storage.kv.list()], []);
  const gone = await view(alice, callId);
  assert.equal(gone.status, 404);
  assert.deepEqual(gone.body, { error: 'no_such_call' });
  assert.equal((await connect(env, alice, callId)).status, 404);
  assert.equal((await act(bob, callId, { type: 'decline' })).status, 404);
});

test('alarm: accepted calls end after 24 hours', async () => {
  const { callId } = await startCall(alice, bob);
  await act(bob, callId, { type: 'accept', answer: { sdp: sdp('a'), rev: 1 } });
  const obj = callObject(env, callId);
  await withClock(MAX_CALL_MS + 1000, () => obj.alarm());
  const v = (await view(alice, callId)).body.call;
  assert.deepEqual([v.state, v.endedBy], ['ended', 'server']);
});

test('the cancel push uses the token stored with the call, never shown to anyone', async () => {
  const { callId } = await startCall(alice, carol);
  const obj = callObject(env, callId);
  assert.equal(obj.ctx.storage.kv.get('pushToken'), 'tok-carol');
  // Carol changes her token later; the call still has the one it rang.
  await call(env, 'POST', '/v1/me', { auth: carol, body: { pushToken: 'tok-carol-2' } });
  await act(alice, callId, { type: 'cancel' });
  await obj.ctx.drain();
  assert.equal(upstream.pushes('cancel').at(-1).token, 'tok-carol');
  const all = JSON.stringify((await view(carol, callId)).body);
  assert.ok(!all.includes('tok-carol'));
});
