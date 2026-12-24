// Contacts, riding status, messages, files and group rooms.

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { DatabaseSync } from 'node:sqlite';
import {
  BASE,
  call,
  directoryModule,
  inboxModule,
  inboxObject,
  joinRoom,
  link,
  registerUser,
  roomModule,
  roomObject,
  util,
  withClock,
  world,
  worker,
} from './helpers.js';

const { env, upstream } = await world();
const KEY = 'MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE' + 'A'.repeat(86); // shaped like a P-256 SPKI

function msgId() {
  return util.randomId(16);
}

async function send(from, to, extra = {}) {
  return call(env, 'POST', '/v1/messages', {
    auth: from,
    body: { to: to.uid, id: msgId(), kind: 'msg', body: 'ciphertext', ...extra },
  });
}

async function upload(from, to, bytes) {
  const res = await worker.default.fetch(
    new Request(`${BASE}/v1/blobs?to=${to.uid}`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${from.uid}.${from.secret}`, 'Content-Type': 'application/octet-stream' },
      body: bytes,
    }),
    env,
  );
  return { status: res.status, body: await res.json() };
}

// ---------------------------------------------------------------------------- contacts

test('friend codes: normalizeCode and randomCode', () => {
  for (let i = 0; i < 200; i++) assert.match(util.randomCode(), util.CODE_RE);
  assert.equal(util.normalizeCode('abcd-2345'), 'ABCD2345');
  assert.equal(util.normalizeCode(' ABCD 2345 '), 'ABCD2345');
  assert.equal(util.normalizeCode('https://x.workers.dev/add/ABCD2345'), 'ABCD2345');
  assert.equal(util.normalizeCode('https://x.workers.dev/add/abcd-2345?ref=1'), 'ABCD2345');
  for (const bad of ['ABCD234', 'ABCD23450', 'ABCD-23O5', 'ABCD1234', '', null, 7, 'x'.repeat(600)]) {
    assert.equal(util.normalizeCode(bad), null, String(bad).slice(0, 20));
  }
});

test('contacts: adding by code works both ways and tells the other phone', async () => {
  const asha = await registerUser(env, 'Asha', 'tok-asha');
  const ben = await registerUser(env, 'Ben', 'tok-ben');
  assert.deepEqual((await call(env, 'GET', '/v1/people', { auth: asha })).body.people, []);

  const pushesBefore = upstream.pushes('contact').length;
  const added = await call(env, 'POST', '/v1/contacts', { auth: asha, body: { code: `${ben.code.slice(0, 4)}-${ben.code.slice(4).toLowerCase()}` } });
  assert.equal(added.status, 200);
  assert.equal(added.body.added, true);
  assert.equal(added.body.person.uid, ben.uid);
  assert.equal(added.body.person.name, 'Ben');
  assert.ok(!added.text.includes('tok-ben'));

  const contactPushes = upstream.pushes('contact');
  assert.equal(contactPushes.length, pushesBefore + 1);
  assert.equal(contactPushes.at(-1).token, 'tok-ben');
  assert.deepEqual([contactPushes.at(-1).data.sender, contactPushes.at(-1).data.fromName], [asha.uid, 'Asha']);
  assert.equal(contactPushes.at(-1).android.priority, 'NORMAL');

  assert.deepEqual((await call(env, 'GET', '/v1/people', { auth: asha })).body.people.map((p) => p.name), ['Ben']);
  assert.deepEqual((await call(env, 'GET', '/v1/people', { auth: ben })).body.people.map((p) => p.name), ['Asha']);

  // Again: no second push.
  const again = await call(env, 'POST', '/v1/contacts', { auth: ben, body: { code: asha.code } });
  assert.equal(again.body.added, false);
  assert.equal(upstream.pushes('contact').length, pushesBefore + 1);

  // Remove ends it for both.
  const removed = await call(env, 'POST', '/v1/contacts/remove', { auth: ben, body: { uid: asha.uid } });
  assert.deepEqual(removed.body, { ok: true, removed: true });
  assert.deepEqual((await call(env, 'GET', '/v1/people', { auth: asha })).body.people, []);
  assert.deepEqual((await call(env, 'GET', '/v1/people', { auth: ben })).body.people, []);
});

test('contacts: bad, unknown and own codes; a new code replaces the old', async () => {
  const cy = await registerUser(env, 'Cy');
  const dee = await registerUser(env, 'Dee');
  assert.deepEqual((await call(env, 'POST', '/v1/contacts', { auth: cy, body: { code: 'nope' } })).body, { error: 'bad_code' });
  const unknown = await call(env, 'POST', '/v1/contacts', { auth: cy, body: { code: 'ZZZZZZZZ' } });
  assert.deepEqual([unknown.status, unknown.body], [404, { error: 'unknown_code' }]);
  assert.deepEqual((await call(env, 'POST', '/v1/contacts', { auth: cy, body: { code: cy.code } })).body, { error: 'own_code' });

  const renewed = await call(env, 'POST', '/v1/me/code', { auth: dee });
  assert.match(renewed.body.code, util.CODE_RE);
  assert.notEqual(renewed.body.code, dee.code);
  assert.equal((await call(env, 'POST', '/v1/contacts', { auth: cy, body: { code: dee.code } })).status, 404, 'old code is dead');
  assert.equal((await call(env, 'POST', '/v1/contacts', { auth: cy, body: { code: renewed.body.code } })).status, 200);
  assert.equal((await call(env, 'GET', '/v1/people', { auth: dee })).body.code, renewed.body.code);
  assert.deepEqual((await call(env, 'POST', '/v1/contacts/remove', { auth: cy, body: { uid: 'x' } })).body, { error: 'bad_request' });
});

test('calls and messages need a contact', async () => {
  const eli = await registerUser(env, 'Eli', 'tok-eli');
  const fox = await registerUser(env, 'Fox', 'tok-fox');
  const callRes = await call(env, 'POST', '/v1/calls', {
    auth: eli,
    body: { callId: util.randomId(18), to: fox.uid, offer: { sdp: 'v=0' } },
  });
  assert.deepEqual([callRes.status, callRes.body], [403, { error: 'not_contact' }]);
  const msg = await send(eli, fox);
  assert.deepEqual([msg.status, msg.body], [403, { error: 'not_contact' }]);
  assert.equal((await upload(eli, fox, new Uint8Array([1, 2, 3]))).status, 403);
});

test('public key and riding status show to contacts; old statuses fade', async () => {
  const gia = await registerUser(env, 'Gia');
  const hal = await registerUser(env, 'Hal');
  link(env, gia, hal);
  assert.deepEqual((await call(env, 'POST', '/v1/me', { auth: gia, body: { key: 'short' } })).body, { error: 'bad_key' });
  assert.deepEqual((await call(env, 'POST', '/v1/me', { auth: gia, body: { status: 'flying' } })).body, { error: 'bad_status' });
  assert.equal((await call(env, 'POST', '/v1/me', { auth: gia, body: { key: KEY, status: 'riding' } })).status, 200);

  let seen = (await call(env, 'GET', '/v1/people', { auth: hal })).body.people[0];
  assert.equal(seen.key, KEY);
  assert.equal(seen.status, 'riding');
  assert.equal(typeof seen.statusAt, 'number');

  seen = await withClock(directoryModule.STATUS_FRESH_MS + 1000, async () => (await call(env, 'GET', '/v1/people', { auth: hal })).body.people[0]);
  assert.deepEqual([seen.status, seen.statusAt], [null, null], 'a status from hours ago is not shown');

  await call(env, 'POST', '/v1/me', { auth: gia, body: { status: 'riding' } });
  await call(env, 'POST', '/v1/me', { auth: gia, body: { status: '' } });
  seen = (await call(env, 'GET', '/v1/people', { auth: hal })).body.people[0];
  assert.equal(seen.status, null);
  assert.equal(seen.key, KEY, 'the key stays');

  // Registering with a key.
  const res = await call(env, 'POST', '/v1/register', { body: { name: 'Ivy', key: KEY } });
  assert.equal(res.status, 200);
  link(env, res.body, hal);
  assert.equal((await call(env, 'GET', '/v1/people', { auth: hal })).body.people.find((p) => p.name === 'Ivy').key, KEY);
});

test('migration: users from before contacts all become contacts of each other, and get codes', async () => {
  // A Directory as the previous server version left it.
  const { env: fresh } = await world();
  const legacy = new DatabaseSync(':memory:');
  legacy.exec(`CREATE TABLE users (uid TEXT PRIMARY KEY, name TEXT NOT NULL, secret_hash TEXT NOT NULL, fcm_token TEXT,
    created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, seen_at INTEGER NOT NULL)`);
  const uids = ['A', 'B', 'C'].map((c) => c.repeat(22));
  for (const uid of uids) legacy.prepare('INSERT INTO users VALUES (?, ?, ?, NULL, 1, 1, 1)').run(uid, `user ${uid[0]}`, '0'.repeat(64));
  const stub = fresh.DIRECTORY.get('directory'); // creates the object: swap in the legacy data and rebuild it
  const object = fresh.DIRECTORY.instances.get('directory');
  object.ctx.storage.sql.db = legacy;
  const rebuilt = new directoryModule.Directory(object.ctx, fresh);
  fresh.DIRECTORY.instances.set('directory', rebuilt);
  void stub;

  const contacts = rebuilt.sql.exec('SELECT owner, contact FROM contacts').toArray();
  assert.equal(contacts.length, 6);
  for (const uid of uids) assert.match(rebuilt.sql.exec('SELECT code FROM users WHERE uid = ?', uid).one().code, util.CODE_RE);
  assert.deepEqual(rebuilt.people(uids[0]).people.map((p) => p.uid).sort(), [uids[1], uids[2]]);

  // Running the constructor again changes nothing.
  const again = new directoryModule.Directory(object.ctx, fresh);
  assert.equal(again.sql.exec('SELECT COUNT(*) AS n FROM contacts').one().n, 6);  upstream.install(); // world() took over fetch for its own fake upstream
});

// ---------------------------------------------------------------------------- messages

test('messages: stored for the recipient, pushed with the body, fetched, acknowledged', async () => {
  const jo = await registerUser(env, 'Jo', 'tok-jo');
  const kim = await registerUser(env, 'Kim', 'tok-kim');
  link(env, jo, kim);

  const id = msgId();
  const res = await send(jo, kim, { id, body: 'sealed-1' });
  assert.equal(res.status, 200);
  assert.equal(res.body.pushed, true);
  assert.equal(res.body.seq, 1);
  const pushed = upstream.pushes('msg').at(-1);
  assert.equal(pushed.token, 'tok-kim');
  assert.deepEqual(pushed.android, { priority: 'HIGH', ttl: '2419200s' }, 'Google keeps it for a phone that is off for weeks');
  assert.deepEqual(
    { ...pushed.data, ts: undefined },
    { type: 'msg', id, seq: '1', sender: jo.uid, fromName: 'Jo', ts: undefined, body: 'sealed-1' },
  );

  // A retry with the same id keeps one copy (and pushes again, in case the first push was lost).
  const retry = await send(jo, kim, { id, body: 'sealed-1' });
  assert.equal(retry.body.seq, 1);
  // A long body isn't put in the push: the phone fetches it.
  const long = await send(jo, kim, { body: 'x'.repeat(5000) });
  assert.equal(long.body.seq, 2);
  const longPush = upstream.pushes('msg').at(-1);
  assert.equal(longPush.data.fetch, '1');
  assert.equal(longPush.data.body, undefined);
  // A receipt goes back with normal priority.
  await send(kim, jo, { kind: 'rcpt', body: 'sealed-receipt' });
  assert.equal(upstream.pushes('rcpt').at(-1).android.priority, 'NORMAL');

  const inbox = await call(env, 'GET', '/v1/inbox', { auth: kim });
  assert.equal(inbox.status, 200);
  assert.equal(inbox.body.more, false);
  assert.deepEqual(
    inbox.body.messages.map((m) => [m.seq, m.from, m.kind, m.body.length]),
    [
      [1, jo.uid, 'msg', 8],
      [2, jo.uid, 'msg', 5000],
    ],
  );
  assert.equal((await call(env, 'GET', '/v1/inbox', { auth: jo })).body.messages.length, 1, "Jo has Kim's receipt");

  // By id (out-of-order pushes) and by upTo (a fetched list).
  const second = inbox.body.messages[1].id;
  // The answer says whether something else is still waiting (whose push may have got lost).
  assert.deepEqual((await call(env, 'POST', '/v1/inbox/ack', { auth: kim, body: { ids: [second] } })).body, { ok: true, more: true });
  assert.deepEqual((await call(env, 'GET', '/v1/inbox', { auth: kim })).body.messages.map((m) => m.seq), [1]);
  assert.equal((await call(env, 'POST', '/v1/inbox/ack', { auth: kim, body: { ids: ['bad id!'] } })).status, 400);
  assert.deepEqual((await call(env, 'POST', '/v1/inbox/ack', { auth: kim, body: { upTo: 1 } })).body, { ok: true, more: false });
  assert.deepEqual((await call(env, 'GET', '/v1/inbox', { auth: kim })).body.messages, []);
});

test('messages: input checks', async () => {
  const lu = await registerUser(env, 'Lu');
  const mo = await registerUser(env, 'Mo');
  link(env, lu, mo);
  const bad = [
    { to: 'nope' },
    { to: lu.uid },
    { id: 'short' },
    { kind: 'other' },
    { body: '' },
    { body: 'x'.repeat(inboxModule.MAX_BODY + 1) },
    { blob: 'not-a-blob-id' },
  ];
  for (const extra of bad) {
    const res = await send(lu, mo, extra);
    assert.equal(res.status, 400, JSON.stringify(extra).slice(0, 40));
  }
  assert.equal((await send(lu, mo, { blob: util.randomId(16) })).body.error, 'no_such_blob');
  // Without a push token the message waits in the inbox.
  const quiet = await send(lu, mo);
  assert.deepEqual([quiet.status, quiet.body.pushed], [200, false]);
  assert.equal((await call(env, 'POST', '/v1/inbox/ack', { auth: mo, body: { upTo: -1 } })).status, 400);
  assert.equal((await call(env, 'POST', '/v1/inbox/ack', { auth: mo, body: { blobs: ['x'] } })).status, 400);
});

test('messages: a full inbox refuses more; old ones expire', async () => {
  const nia = await registerUser(env, 'Nia');
  const oz = await registerUser(env, 'Oz');
  link(env, nia, oz);
  await send(nia, oz);
  const inbox = inboxObject(env, oz.uid);
  for (let i = 1; i < inboxModule.MAX_PENDING; i++) {
    inbox.sql.exec("INSERT INTO messages (id, sender, kind, body, created_at) VALUES (?, ?, 'msg', 'x', ?)", `fill-${i}-${'x'.repeat(16)}`, nia.uid, Date.now());
  }
  const full = await send(nia, oz);
  assert.deepEqual([full.status, full.body], [409, { error: 'inbox_full' }]);

  assert.ok(inbox.ctx.storage.alarm > Date.now(), 'expiry alarm is set');
  await withClock(inboxModule.KEEP_MS + 60_000, () => inbox.alarm());
  assert.equal(inbox.ctx.storage.deleted, 1, 'an emptied inbox deletes its storage');
});

// ---------------------------------------------------------------------------- files

test('files: upload for a contact, the recipient downloads it, acknowledging deletes it', async () => {
  const pia = await registerUser(env, 'Pia', 'tok-pia');
  const quin = await registerUser(env, 'Quin', 'tok-quin');
  const rex = await registerUser(env, 'Rex');
  link(env, pia, quin);
  link(env, pia, rex);

  const bytes = new Uint8Array(50_000).map((_, i) => i % 251);
  const up = await upload(pia, quin, bytes);
  assert.equal(up.status, 200);
  assert.match(up.body.id, util.BLOB_ID_RE);

  // The message points at the file.
  const msg = await send(pia, quin, { blob: up.body.id });
  assert.equal(msg.status, 200);
  assert.equal(upstream.pushes('msg').at(-1).data.blob, up.body.id);

  // Only the recipient can fetch it.
  assert.equal((await call(env, 'GET', `/v1/blobs/${up.body.id}`, { auth: rex })).status, 404);
  assert.equal((await call(env, 'GET', `/v1/blobs/${up.body.id}`, { auth: pia })).status, 404);
  const res = await worker.default.fetch(
    new Request(`${BASE}/v1/blobs/${up.body.id}`, { headers: { Authorization: `Bearer ${quin.uid}.${quin.secret}` } }),
    env,
  );
  assert.equal(res.status, 200);
  assert.equal(res.headers.get('Content-Type'), 'application/octet-stream');
  assert.deepEqual(new Uint8Array(await res.arrayBuffer()), bytes);

  // Rex can't attach Pia's file to his own message to Pia... (it lives in Quin's inbox anyway).
  await call(env, 'POST', '/v1/inbox/ack', { auth: quin, body: { upTo: msg.body.seq, blobs: [up.body.id] } });
  assert.equal((await call(env, 'GET', `/v1/blobs/${up.body.id}`, { auth: quin })).status, 404, 'deleted once saved');
});

test('files: size limits', async () => {
  const sam = await registerUser(env, 'Sam');
  const tia = await registerUser(env, 'Tia');
  link(env, sam, tia);
  assert.equal((await upload(sam, tia, new Uint8Array(0))).status, 400);
  const big = await upload(sam, tia, new Uint8Array(inboxModule.MAX_BLOB + 1));
  assert.deepEqual([big.status, big.body], [413, { error: 'too_large' }]);
  assert.equal((await upload(sam, sam, new Uint8Array(3))).status, 400);
  assert.equal((await upload(sam, tia, new Uint8Array(inboxModule.MAX_BLOB))).status, 200);
});

// ---------------------------------------------------------------------------- rooms

test('rooms: create invites contacts only, and rings them', async () => {
  const una = await registerUser(env, 'Una', 'tok-una');
  const vic = await registerUser(env, 'Vic', 'tok-vic');
  const wes = await registerUser(env, 'Wes', 'tok-wes');
  const xia = await registerUser(env, 'Xia', 'tok-xia'); // not Una's contact
  link(env, una, vic, wes);
  const roomId = util.randomId(18);

  const before = upstream.pushes('room').length;
  const res = await call(env, 'POST', '/v1/rooms', {
    auth: una,
    body: { roomId, kind: 'ride', name: 'Sunday ride', invite: [vic.uid, wes.uid, xia.uid] },
  });
  assert.equal(res.status, 200);
  assert.deepEqual(
    res.body.room.members.map((m) => [m.name, m.joined]),
    [
      ['Una', false],
      ['Vic', false],
      ['Wes', false],
    ],
  );
  assert.equal(res.body.room.kind, 'ride');
  assert.equal(res.body.room.name, 'Sunday ride');
  const invites = upstream.pushes('room').slice(before);
  assert.deepEqual(invites.map((m) => m.token).sort(), ['tok-vic', 'tok-wes']);
  assert.deepEqual([invites[0].data.roomId, invites[0].data.kind, invites[0].data.fromName], [roomId, 'ride', 'Una']);
  assert.equal(invites[0].android.priority, 'HIGH');

  // A retry doesn't ring again; Xia can't see the room; Vic can invite his own contacts later.
  await call(env, 'POST', '/v1/rooms', { auth: una, body: { roomId, kind: 'ride', invite: [vic.uid] } });
  assert.equal(upstream.pushes('room').length, before + 2);
  assert.equal((await call(env, 'GET', `/v1/rooms/${roomId}`, { auth: xia })).status, 403);
  link(env, vic, xia);
  const invited = await call(env, 'POST', `/v1/rooms/${roomId}`, { auth: vic, body: { type: 'invite', invite: [xia.uid] } });
  assert.equal(invited.body.room.members.length, 4);
  assert.equal(upstream.pushes('room').at(-1).token, 'tok-xia');

  // Someone else can't take over the room id.
  const clash = await call(env, 'POST', '/v1/rooms', { auth: vic, body: { roomId, kind: 'call', invite: [] } });
  assert.deepEqual([clash.status, clash.body], [409, { error: 'room_exists' }]);
  for (const body of [{ roomId: 'x', kind: 'ride' }, { roomId, kind: 'party' }, { roomId, kind: 'ride', invite: ['bad'] }]) {
    assert.equal((await call(env, 'POST', '/v1/rooms', { auth: una, body })).status, 400);
  }
});

test('rooms: join, relay signals, leave, close when empty', async () => {
  const yan = await registerUser(env, 'Yan');
  const zed = await registerUser(env, 'Zed');
  const amy = await registerUser(env, 'Amy');
  const out = await registerUser(env, 'Out');
  link(env, yan, zed, amy);
  const roomId = util.randomId(18);
  await call(env, 'POST', '/v1/rooms', { auth: yan, body: { roomId, kind: 'call', invite: [zed.uid, amy.uid] } });

  const a = await joinRoom(env, yan, roomId);
  assert.equal(a.status, 101);
  const welcome = a.socket.messages()[0];
  assert.equal(welcome.t, 'welcome');
  assert.equal(welcome.you, yan.uid);
  assert.deepEqual(welcome.peers, []);

  const b = await joinRoom(env, zed, roomId);
  assert.deepEqual(b.socket.messages()[0].peers, [yan.uid]);
  assert.deepEqual(a.socket.messages().at(-1), { t: 'joined', uid: zed.uid, name: 'Zed' });

  // Yan -> Zed offer relayed with the sender's uid; nobody else gets it.
  const room = roomObject(env, roomId);
  await room.webSocketMessage(a.socket, JSON.stringify({ t: 'signal', to: zed.uid, data: { type: 'offer', sdp: 'v=0' } }));
  assert.deepEqual(b.socket.messages().at(-1), { t: 'signal', from: yan.uid, data: { type: 'offer', sdp: 'v=0' } });
  await room.webSocketMessage(a.socket, 'not json');
  await room.webSocketMessage(a.socket, JSON.stringify({ t: 'signal', to: yan.uid, data: {} })); // to self: ignored
  assert.equal(a.socket.messages().filter((m) => m.t === 'signal').length, 0);

  assert.equal((await joinRoom(env, out, roomId)).status, 403);

  // Reconnecting replaces the old socket without a joined/left pair.
  const b2 = await joinRoom(env, zed, roomId);
  assert.equal(b.socket.closeCode, 4000);
  assert.ok(!a.socket.messages().some((m) => m.t === 'left'));
  assert.equal((await call(env, 'GET', `/v1/rooms/${roomId}`, { auth: amy })).body.room.members.filter((m) => m.joined).length, 2);

  // Leaving tells the others; the room closes once empty for a while.
  await room.webSocketMessage(b2.socket, JSON.stringify({ t: 'leave' }));
  assert.deepEqual(a.socket.messages().at(-1), { t: 'left', uid: zed.uid });
  a.socket.close(1000, 'bye');
  await room.webSocketClose(a.socket, 1000);
  assert.ok(room.ctx.storage.alarm <= Date.now() + roomModule.IDLE_MS + 5);
  await withClock(roomModule.IDLE_MS + 1000, () => room.alarm());
  assert.equal((await call(env, 'GET', `/v1/rooms/${roomId}`, { auth: yan })).status, 404);
});

test('rooms: at most MAX_JOINED people at once', async () => {
  const users = [];
  for (let i = 0; i < roomModule.MAX_JOINED + 1; i++) users.push(await registerUser(env, `R${i}`));
  link(env, ...users);
  const roomId = util.randomId(18);
  await call(env, 'POST', '/v1/rooms', { auth: users[0], body: { roomId, kind: 'ride', invite: users.slice(1).map((u) => u.uid) } });
  for (let i = 0; i < roomModule.MAX_JOINED; i++) assert.equal((await joinRoom(env, users[i], roomId)).status, 101);
  const full = await joinRoom(env, users.at(-1), roomId);
  assert.deepEqual([full.status, full.body], [409, { error: 'room_full' }]);
});

// ---------------------------------------------------------------------------- add page

test('GET /add/{code}: a page that opens the app', async () => {
  const res = await call(env, 'GET', '/add/abcd-2345');
  assert.equal(res.status, 200);
  assert.equal(res.res.headers.get('Content-Type'), 'text/html; charset=utf-8');
  assert.ok(res.text.includes('intent://add/ABCD2345#Intent;scheme=audiorouter;end'));
  assert.ok(res.text.includes('ABCD-2345'));
  assert.ok(res.text.includes('<h1>Add me on Taillight</h1>') && res.text.includes('<svg '));
  assert.ok(res.res.headers.get('Content-Security-Policy').includes("default-src 'none'"));
  const bad = await call(env, 'GET', '/add/%3Cscript%3E');
  assert.equal(bad.status, 404);
  assert.ok(!bad.text.includes('<script>'));
});
