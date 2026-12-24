import assert from 'node:assert/strict';
import { test } from 'node:test';
import { call, directoryModule, link, registerUser, util, world, withClock } from './helpers.js';

const { env, upstream } = await world();

test('GET / reports push and TURN configuration without auth', async () => {
  const res = await call(env, 'GET', '/');
  assert.equal(res.status, 200);
  assert.deepEqual(res.body, { ok: true, service: 'audio-router', version: 5, push: true, turn: true });
  assert.equal(res.res.headers.get('Content-Type'), 'application/json; charset=utf-8');

  const { env: bare } = await world({ withPush: false, withTurn: false });
  assert.deepEqual((await call(bare, 'GET', '/')).body, { ok: true, service: 'audio-router', version: 5, push: false, turn: false });
  const broken = { ...bare, FIREBASE_SERVICE_ACCOUNT: '{"not":"a key"}' };
  assert.equal((await call(broken, 'GET', '/')).body.push, false);
  upstream.install();
});

test('routing: 404, 405, OPTIONS', async () => {
  assert.deepEqual((await call(env, 'GET', '/nope')).body, { error: 'not_found' });
  assert.deepEqual((await call(env, 'GET', '/v1/push')).body, { error: 'not_found' }); // the old endpoint is gone
  const wrong = await call(env, 'GET', '/v1/register');
  assert.equal(wrong.status, 405);
  assert.deepEqual(wrong.body, { error: 'method_not_allowed' });
  const options = await call(env, 'OPTIONS', '/v1/people');
  assert.equal(options.status, 204);
  assert.equal(options.res.headers.get('Access-Control-Allow-Headers'), 'Authorization, Content-Type');
});

test('register: name rules', async () => {
  for (const name of [undefined, '', '   ', 'x'.repeat(41), 'bad\nname', 7, null]) {
    const res = await call(env, 'POST', '/v1/register', { body: { name } });
    assert.equal(res.status, 400, JSON.stringify(name));
    assert.deepEqual(res.body, { error: 'bad_name' });
  }
  assert.deepEqual((await call(env, 'POST', '/v1/register', { body: 'not json' })).body, { error: 'bad_request' });
});

test('register: needs the service account', async () => {
  const { env: bare } = await world({ withPush: false });
  const res = await call(bare, 'POST', '/v1/register', { body: { name: 'Asha' } });
  assert.equal(res.status, 500);
  assert.deepEqual(res.body, { error: 'server_not_configured', missing: ['FIREBASE_SERVICE_ACCOUNT'] });
  upstream.install();
});

test('register: answers uid, secret and the trimmed name', async () => {
  const res = await call(env, 'POST', '/v1/register', { body: { name: '  Asha  ' } });
  assert.equal(res.status, 200);
  assert.deepEqual(Object.keys(res.body).sort(), ['code', 'name', 'secret', 'uid']);
  assert.match(res.body.code, util.CODE_RE);
  assert.match(res.body.uid, util.UID_RE);
  assert.match(res.body.secret, util.SECRET_RE);
  assert.equal(res.body.name, 'Asha');
  // Only SHA-256(secret) is stored.
  const rows = env.DIRECTORY.instances.get('directory').sql.exec('SELECT * FROM users WHERE uid = ?', res.body.uid).toArray();
  assert.equal(rows[0].secret_hash, await util.sha256Hex(res.body.secret));
  assert.ok(!JSON.stringify(rows).includes(res.body.secret));
  assert.equal(rows[0].fcm_token, null);
});

test('register: push token checked with FCM validate_only', async () => {
  const before = upstream.fcm.length;
  const ok = await call(env, 'POST', '/v1/register', { body: { name: 'Bo', pushToken: 'tok-bo' } });
  assert.equal(ok.status, 200);
  const check = upstream.fcm[before];
  assert.equal(check.body.validate_only, true);
  assert.equal(check.body.message.token, 'tok-bo');
  assert.equal(upstream.pushes().length, 0, 'nothing was delivered');

  for (const [token, status, error] of [
    ['tok-invalid', 400, 'invalid_push_token'],
    ['tok-unregistered', 400, 'invalid_push_token'],
    ['tok-mismatch', 502, 'push_sender_mismatch'],
    ['x'.repeat(4097), 400, 'invalid_push_token'],
    ['has space', 400, 'invalid_push_token'],
  ]) {
    const res = await call(env, 'POST', '/v1/register', { body: { name: 'Bad', pushToken: token } });
    assert.equal(res.status, status, token.slice(0, 20));
    assert.deepEqual(res.body, { error });
  }
  assert.deepEqual((await call(env, 'POST', '/v1/register', { body: { name: 'Bad', pushToken: 5 } })).body, {
    error: 'bad_request',
  });

  // FCM trouble other than the token: registered anyway, token kept.
  for (const token of ['tok-503', 'tok-down']) {
    const res = await call(env, 'POST', '/v1/register', { body: { name: 'Kept', pushToken: token } });
    assert.equal(res.status, 200, token);
    const row = env.DIRECTORY.instances.get('directory').sql.exec('SELECT fcm_token FROM users WHERE uid = ?', res.body.uid).one();
    assert.equal(row.fcm_token, token);
  }
  // null or "" means no token.
  const none = await call(env, 'POST', '/v1/register', { body: { name: 'NoToken', pushToken: null } });
  assert.equal(none.status, 200);
});

test('auth: Bearer <uid>.<secret>, 401 otherwise', async () => {
  const user = await registerUser(env, 'Cy');
  assert.equal((await call(env, 'GET', '/v1/people', { auth: user })).status, 200);
  const bad = [
    {},
    { Authorization: 'Bearer' },
    { Authorization: `Basic ${user.uid}.${user.secret}` },
    { Authorization: `Bearer ${user.uid}${user.secret}` },
    { Authorization: `Bearer ${user.uid}.${user.secret.slice(1)}x` },
    { Authorization: `Bearer ${'A'.repeat(22)}.${user.secret}` },
    { Authorization: `Bearer ${user.uid}.${user.secret}.extra` },
  ];
  for (const headers of bad) {
    const res = await call(env, 'GET', '/v1/people', { headers });
    assert.equal(res.status, 401, JSON.stringify(headers));
    assert.deepEqual(res.body, { error: 'unauthorized' });
  }
  for (const [method, path] of [
    ['POST', '/v1/me'],
    ['GET', '/v1/ice'],
    ['POST', '/v1/calls'],
    ['GET', '/v1/calls/abcdefghijklmnop'],
    ['POST', '/v1/calls/abcdefghijklmnop'],
  ]) {
    assert.equal((await call(env, method, path, { body: method === 'POST' ? {} : undefined })).status, 401, path);
  }
  // Case-insensitive scheme, and the cached sign-in still checks the secret.
  assert.equal((await call(env, 'GET', '/v1/people', { headers: { Authorization: `bearer ${user.uid}.${user.secret}` } })).status, 200);
  const forged = { uid: user.uid, secret: util.randomId(32) };
  assert.equal((await call(env, 'GET', '/v1/people', { auth: forged })).status, 401);
});

test('POST /v1/me updates name and push token, always seen_at', async () => {
  const user = await registerUser(env, 'Dee');
  const sql = env.DIRECTORY.instances.get('directory').sql;
  const seenBefore = sql.exec('SELECT seen_at FROM users WHERE uid = ?', user.uid).one().seen_at;
  await new Promise((r) => setTimeout(r, 5));

  const res = await call(env, 'POST', '/v1/me', { auth: user, body: {} });
  assert.deepEqual(res.body, { uid: user.uid, name: 'Dee', code: user.code });
  assert.ok(sql.exec('SELECT seen_at FROM users WHERE uid = ?', user.uid).one().seen_at > seenBefore);

  const renamed = await call(env, 'POST', '/v1/me', { auth: user, body: { name: ' Deepa ', pushToken: 'tok-deepa' } });
  assert.deepEqual(renamed.body, { uid: user.uid, name: 'Deepa', code: user.code });
  const row = sql.exec('SELECT name, fcm_token FROM users WHERE uid = ?', user.uid).one();
  assert.deepEqual(row, { name: 'Deepa', fcm_token: 'tok-deepa' });
  assert.equal(upstream.fcm.at(-1).body.validate_only, true);

  assert.deepEqual((await call(env, 'POST', '/v1/me', { auth: user, body: { name: '' } })).body, { error: 'bad_name' });
  assert.deepEqual((await call(env, 'POST', '/v1/me', { auth: user, body: { pushToken: 'tok-invalid' } })).body, {
    error: 'invalid_push_token',
  });
  // null fields are left alone.
  assert.deepEqual((await call(env, 'POST', '/v1/me', { auth: user, body: { name: null, pushToken: null } })).body, {
    uid: user.uid,
    name: 'Deepa',
    code: user.code,
  });
  assert.equal(sql.exec('SELECT fcm_token FROM users WHERE uid = ?', user.uid).one().fcm_token, 'tok-deepa');
});

test('GET /v1/people: my contacts, sorted case-insensitively, no secrets or tokens', async () => {
  const { env: fresh } = await world();
  const me = await registerUser(fresh, 'me');
  const names = ['bravo', 'Alpha', 'charlie', 'alpha', 'Échelle'];
  const users = [];
  for (const name of names) users.push(await registerUser(fresh, name, `tok-${users.length}`));
  const stranger = await registerUser(fresh, 'stranger');
  link(fresh, me, ...users);
  const res = await call(fresh, 'GET', '/v1/people', { auth: me });
  assert.equal(res.body.code, me.code);
  assert.ok(!res.body.people.some((p) => p.uid === stranger.uid), 'only contacts are listed');
  assert.equal(res.status, 200);
  assert.deepEqual(
    res.body.people.map((p) => p.name),
    ['Alpha', 'alpha', 'bravo', 'charlie', 'Échelle'],
  );
  for (const person of res.body.people) {
    assert.deepEqual(Object.keys(person).sort(), ['key', 'name', 'seenAt', 'status', 'statusAt', 'uid']);
    assert.equal(typeof person.seenAt, 'number');
  }
  assert.ok(!res.body.people.some((p) => p.uid === me.uid));
  assert.ok(!res.text.includes('tok-') && !res.text.includes(users[0].secret));
  upstream.install();
});

test('sign-in refreshes seen_at at most every 5 minutes', async () => {
  const { env: fresh } = await world();
  const user = await registerUser(fresh, 'Eve');
  const directory = fresh.DIRECTORY.instances.get('directory');
  const seen = () => directory.sql.exec('SELECT seen_at FROM users WHERE uid = ?', user.uid).one().seen_at;
  const first = seen();
  const hash = await util.sha256Hex(user.secret);
  directory.authenticate(user.uid, hash);
  assert.equal(seen(), first);
  await withClock(6 * 60 * 1000, () => directory.authenticate(user.uid, hash));
  assert.ok(seen() > first);
  assert.equal(directory.authenticate(user.uid, '0'.repeat(64)), null);
  upstream.install();
});

test('the Directory holds at most 500 users', async () => {
  const { env: fresh } = await world();
  const directory = fresh.DIRECTORY;
  const stub = directory.get(directory.idFromName('directory'));
  for (let i = 0; i < directoryModule.MAX_USERS - 1; i++) {
    assert.equal((await stub.register(util.randomId(16), `user ${i}`, '0'.repeat(64), null)).ok, true);
  }
  assert.equal((await call(fresh, 'POST', '/v1/register', { body: { name: 'Number 500' } })).status, 200);
  const full = await call(fresh, 'POST', '/v1/register', { body: { name: 'Number 501' } });
  assert.equal(full.status, 403);
  assert.deepEqual(full.body, { error: 'directory_full' });
  upstream.install();
});

test('GET /v1/ice', async () => {
  const user = await registerUser(env, 'Ice');
  const res = await call(env, 'GET', '/v1/ice', { auth: user });
  assert.equal(res.status, 200);
  assert.equal(res.body.ttl, 43200);
  assert.ok(res.body.iceServers.some((s) => s.credential === 'turn-credential'));

  const { env: noTurn } = await world({ withTurn: false });
  const other = await registerUser(noTurn, 'NoTurn');
  assert.deepEqual((await call(noTurn, 'GET', '/v1/ice', { auth: other })).body, {
    iceServers: [{ urls: ['stun:stun.cloudflare.com:3478'] }],
    ttl: 3600,
  });
  upstream.install();
});
