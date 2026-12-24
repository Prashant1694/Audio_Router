// Rides shared live: who may follow, what's relayed and kept, and that nothing is left afterwards.

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { call, link, liveModule, registerUser, util, withClock, world } from './helpers.js';

const { env, upstream } = await world();

const post = (auth, path, body) => call(env, 'POST', path, { auth, body });
const object = (liveId) => env.LIVES.instances.get(`live:${liveId}`);

async function open(user, liveId, query = '') {
  const res = await call(env, 'GET', `/v1/live/${liveId}/ws${query}`, { auth: user, headers: { Upgrade: 'websocket' } });
  if (res.status !== 101) return { status: res.status, body: res.body };
  return { status: 101, socket: object(liveId).ctx.sockets.at(-1) };
}

// What a socket got since the last look.
function news(socket) {
  return socket.sent.splice(0).map((m) => JSON.parse(m));
}

async function ride(...names) {
  const users = [];
  for (const name of names) users.push(await registerUser(env, name));
  link(env, ...users);
  const liveId = util.randomId(18);
  const [rider, ...others] = users;
  const res = await post(rider, '/v1/live', { liveId, to: others.map((u) => u.uid) });
  assert.equal(res.status, 200);
  return { liveId, rider, others, live: res.body.live, say: (socket, m) => object(liveId).webSocketMessage(socket, JSON.stringify(m)) };
}

test('live: only contacts can be added, and only they and the rider get in', async () => {
  const { liveId, rider, others: [mum], live } = await ride('Rider', 'Mum');
  const stranger = await registerUser(env, 'Stranger');
  assert.deepEqual(live.rider, { uid: rider.uid, name: 'Rider' });
  assert.deepEqual(live.followers, [{ uid: mum.uid, name: 'Mum', watching: false }]);
  assert.ok(Math.abs(live.startedAt - Date.now()) < 5000);

  // Someone who isn't a contact is left out, and can't connect or take the ride over.
  const added = await post(rider, `/v1/live/${liveId}`, { type: 'add', to: [stranger.uid, mum.uid] });
  assert.equal(added.body.live.followers.length, 1);
  assert.deepEqual((await open(stranger, liveId)).body, { error: 'not_invited' });
  assert.deepEqual((await post(stranger, '/v1/live', { liveId, to: [] })).body, { error: 'live_exists' });
  for (const type of ['add', 'remove', 'end']) {
    const res = await post(mum, `/v1/live/${liveId}`, { type, uid: mum.uid });
    assert.deepEqual([res.status, res.body], [403, { error: 'not_the_rider' }], type);
  }
  assert.equal((await call(env, 'GET', `/v1/live/${liveId}/ws`, { headers: { Upgrade: 'websocket' } })).status, 401);
  assert.equal((await call(env, 'GET', `/v1/live/${liveId}/ws`, { auth: mum })).status, 426);
  assert.equal((await open(mum, util.randomId(18))).status, 404);
});

test('live: bad input is refused', async () => {
  const { liveId, rider } = await ride('Rider');
  for (const body of [{}, { liveId: 'x' }, { liveId: 7 }, { liveId, to: 'all' }, { liveId, to: ['bad'] }, { liveId, to: Array(21).fill(rider.uid) }]) {
    assert.equal((await post(rider, '/v1/live', body)).status, 400, JSON.stringify(body).slice(0, 60));
  }
  for (const body of [{}, { type: 'stop' }, { type: 'remove' }, { type: 'remove', uid: 'x' }, { type: 'add', to: {} }]) {
    assert.equal((await post(rider, `/v1/live/${liveId}`, body)).status, 400, JSON.stringify(body));
  }
  assert.equal((await post(rider, '/v1/live/short', { type: 'end' })).status, 404);
});

test('live: positions are relayed, the line is kept for those who come later', async () => {
  const { liveId, rider, others: [mum, dad], say } = await ride('Rider', 'Mum', 'Dad');
  const r = (await open(rider, liveId)).socket;
  assert.deepEqual(news(r).map((m) => [m.t, m.next]), [['hi', 0]]);

  const m = (await open(mum, liveId)).socket;
  const hello = news(m);
  assert.deepEqual(hello.map((x) => x.t), ['hi', 'ready']);
  assert.equal(hello[0].online, true);
  assert.equal(hello[0].live.followers, undefined, 'followers are not told who else follows');
  // The rider hears that Mum is watching.
  assert.deepEqual(news(r).map((x) => [x.t, x.live.followers.map((f) => f.watching)]), [['live', [true, false]]]);

  await say(r, { t: 'pos', d: 'p1' });
  await say(r, { t: 'track', n: 0, d: 'line-0' });
  await say(r, { t: 'track', n: 0, d: 'line-0' }); // the "ok" got lost: confirmed again, not sent again
  await say(r, { t: 'track', n: 2, d: 'line-2' }); // one is missing in between
  await say(r, { t: 'track', n: 1, d: 'line-1' });
  await say(r, { t: 'pos', d: 'p2' });
  assert.deepEqual(news(m), [
    { t: 'pos', d: 'p1' },
    { t: 'track', n: 0, d: 'line-0' },
    { t: 'track', n: 1, d: 'line-1' },
    { t: 'pos', d: 'p2' },
  ]);
  assert.deepEqual(news(r), [{ t: 'ok', n: 0 }, { t: 'ok', n: 0 }, { t: 'next', n: 1 }, { t: 'ok', n: 1 }]);

  // Dad comes later and gets the whole line; Mum's phone reconnects and only asks for the rest.
  assert.deepEqual(news((await open(dad, liveId)).socket).slice(1), [
    { t: 'track', n: 0, d: 'line-0' },
    { t: 'track', n: 1, d: 'line-1' },
    { t: 'pos', d: 'p2' },
    { t: 'ready' },
  ]);
  const again = (await open(mum, liveId, '?from=1')).socket;
  assert.equal(m.closeCode, 4000);
  assert.deepEqual(news(again).slice(1).map((x) => x.n ?? x.t), [1, 'pos', 'ready']);

  // Followers can't say anything.
  await say(again, { t: 'pos', d: 'fake' });
  await say(again, { t: 'track', n: 2, d: 'fake' });
  await say(again, { t: 'end' });
  assert.deepEqual(news(again), []);
  assert.equal(object(liveId).nextPiece(), 2);
});

test('live: what is too big or malformed is ignored', async () => {
  const { liveId, rider, others: [mum] , say } = await ride('Rider', 'Mum');
  const r = (await open(rider, liveId)).socket;
  const m = (await open(mum, liveId)).socket;
  news(m);
  news(r);
  await say(r, { t: 'pos', d: 'x'.repeat(liveModule.MAX_POS + 1) });
  await say(r, { t: 'pos' });
  await say(r, { t: 'track', n: 0, d: 'x'.repeat(liveModule.MAX_TRACK + 1) });
  await say(r, { t: 'track', n: -1, d: 'x' });
  await say(r, { t: 'track', n: 0.5, d: 'x' });
  await say(r, { t: 'track', n: 0 });
  await object(liveId).webSocketMessage(r, 'not json');
  await object(liveId).webSocketMessage(r, new ArrayBuffer(8));
  assert.deepEqual([news(m), news(r), object(liveId).nextPiece()], [[], [], 0]);
});

test('live: the rider drops out and comes back', async () => {
  const { liveId, rider, others: [mum], say } = await ride('Rider', 'Mum');
  const r = (await open(rider, liveId)).socket;
  const m = (await open(mum, liveId)).socket;
  await say(r, { t: 'track', n: 0, d: 'line-0' });
  news(m);
  r.closeCode = 1006;
  await object(liveId).webSocketClose(r, 1006);
  assert.deepEqual(news(m), [{ t: 'rider', online: false }]);
  const back = (await open(rider, liveId)).socket;
  assert.equal(news(back)[0].next, 1, 'the phone goes on with the piece the server lacks');
  assert.deepEqual(news(m), [{ t: 'rider', online: true }]);

  // Mum looks away: the rider's phone may send less often.
  m.closeCode = 1001;
  await object(liveId).webSocketClose(m, 1001);
  assert.deepEqual(news(back).map((x) => x.live.followers[0].watching), [false]);
});

test('live: removing someone, and ending, leaves nothing behind', async () => {
  const { liveId, rider, others: [mum, dad], say } = await ride('Rider', 'Mum', 'Dad');
  const r = (await open(rider, liveId)).socket;
  const m = (await open(mum, liveId)).socket;
  const d = (await open(dad, liveId)).socket;
  await say(r, { t: 'track', n: 0, d: 'line-0' });
  [r, m, d].forEach(news);

  const removed = await post(rider, `/v1/live/${liveId}`, { type: 'remove', uid: mum.uid });
  assert.deepEqual(removed.body.live.followers.map((f) => f.name), ['Dad']);
  assert.deepEqual([news(m), m.closeCode], [[{ t: 'ended' }], 1000]);
  assert.equal((await open(mum, liveId)).status, 403);

  const { ctx } = object(liveId);
  await say(r, { t: 'end' });
  assert.deepEqual([news(d), d.closeCode], [[{ t: 'ended' }], 1000]);
  assert.equal(ctx.storage.deleted, 1);
  assert.equal(ctx.storage.kv.get('live'), undefined);
  assert.equal(ctx.storage.alarm, null);
  assert.equal((await open(dad, liveId)).status, 404);
  assert.equal((await post(rider, `/v1/live/${liveId}`, { type: 'end' })).status, 404);
});

test('live: a ride whose phone went silent is closed by itself', async () => {
  const { liveId, rider, others: [mum], say } = await ride('Rider', 'Mum');
  const live = object(liveId);
  const r = (await open(rider, liveId)).socket;
  const { SILENCE_MS, MAX_LIVE_MS } = liveModule;

  // Two hours in, a piece of the line comes: the clock starts again from there.
  await withClock(2 * 60 * 60 * 1000, () => say(r, { t: 'track', n: 0, d: 'line-0' }));
  await withClock(SILENCE_MS + 1000, () => live.alarm());
  assert.equal(live.ctx.storage.deleted, 0);
  assert.ok(live.ctx.storage.alarm > Date.now() + SILENCE_MS + 60 * 60 * 1000);

  // The phone still answers pings (standing somewhere for hours): stays open, but a day at most.
  live.ctx.getWebSocketAutoResponseTimestamp = () => new Date(Date.now());
  await withClock(12 * 60 * 60 * 1000, () => live.alarm());
  assert.equal(live.ctx.storage.deleted, 0);
  await withClock(MAX_LIVE_MS + 1000, () => live.alarm());
  assert.equal(live.ctx.storage.deleted, 1);
  assert.equal((await open(mum, liveId)).status, 404);
});

test('live: sharing sends no push of its own (the invitation is an encrypted message)', () => {
  assert.equal(upstream.pushes('live').length, 0);
});
