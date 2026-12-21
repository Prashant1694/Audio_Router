import assert from 'node:assert/strict';
import { test } from 'node:test';
import { PROJECT_ID, Upstream, fcm, makeServiceAccount } from './helpers.js';

const { serviceAccount, sendFcm, classifyFcmError, ringMessage, cancelMessage, validationMessage } = fcm;

const sa = await makeServiceAccount();
const upstream = new Upstream(sa.publicKey).install();
const env = { FIREBASE_SERVICE_ACCOUNT: sa.json };
const call = { callId: 'call-id-0123456789', callerId: 'A'.repeat(22), callerName: 'Asha' };

test('serviceAccount parses the JSON and reads project_id from it', () => {
  assert.equal(serviceAccount(env).project_id, PROJECT_ID);
  assert.equal(serviceAccount({ FIREBASE_SERVICE_ACCOUNT: `\uFEFF${sa.json}` }).project_id, PROJECT_ID);
  for (const raw of [undefined, '', '   ', 'not json', '{}', JSON.stringify({ client_email: 'x', private_key: 'y' })]) {
    assert.equal(serviceAccount({ FIREBASE_SERVICE_ACCOUNT: raw }), null, String(raw));
  }
  const badProject = JSON.stringify({ ...JSON.parse(sa.json), project_id: '../evil' });
  assert.equal(serviceAccount({ FIREBASE_SERVICE_ACCOUNT: badProject }), null);
});

test('ring, cancel and validation messages have the agreed shape', () => {
  const ring = ringMessage(call, 'tok-1');
  assert.equal(ring.token, 'tok-1');
  assert.deepEqual(Object.keys(ring.data).sort(), ['callId', 'callerId', 'callerName', 'sentAt', 'type']);
  assert.equal(ring.data.type, 'ring');
  assert.match(ring.data.sentAt, /^\d{13}$/);
  assert.deepEqual(ring.android, { priority: 'HIGH', ttl: '30s' });
  const cancel = cancelMessage(call, 'tok-1');
  assert.equal(cancel.data.type, 'cancel');
  assert.deepEqual(cancel.android, { priority: 'HIGH', ttl: '60s' });
  for (const value of Object.values(ring.data)) assert.equal(typeof value, 'string'); // FCM data must be strings
  assert.equal(validationMessage('tok-1').token, 'tok-1');
});

test('sendFcm signs in with the service account and sends to the project', async () => {
  const result = await sendFcm(env, ringMessage(call, 'tok-ok'));
  assert.deepEqual(result, { ok: true });
  assert.equal(upstream.oauth.length, 1);
  const { header, claims, valid, grantType } = upstream.oauth[0];
  assert.equal(valid, true);
  assert.equal(grantType, 'urn:ietf:params:oauth:grant-type:jwt-bearer');
  assert.deepEqual(header, { alg: 'RS256', typ: 'JWT', kid: 'test-key-id' });
  assert.equal(claims.iss, JSON.parse(sa.json).client_email);
  assert.equal(claims.aud, 'https://oauth2.googleapis.com/token');
  assert.equal(claims.scope, 'https://www.googleapis.com/auth/firebase.messaging');
  assert.equal(claims.exp - claims.iat, 3600);
  const sent = upstream.fcm.at(-1);
  assert.equal(sent.url, `https://fcm.googleapis.com/v1/projects/${PROJECT_ID}/messages:send`);
  assert.equal(sent.authorization, 'Bearer ya29.test-1');
  assert.equal(sent.body.validate_only, undefined);

  // The access token is reused.
  await sendFcm(env, ringMessage(call, 'tok-ok'));
  assert.equal(upstream.oauth.length, 1);
});

test('validate_only is sent when asked', async () => {
  assert.deepEqual(await sendFcm(env, validationMessage('tok-ok'), { validateOnly: true }), { ok: true });
  assert.equal(upstream.fcm.at(-1).body.validate_only, true);
});

test('FCM errors are classified', async () => {
  assert.deepEqual(await sendFcm(env, ringMessage(call, 'tok-unregistered')), { ok: false, kind: 'token', code: 'unregistered' });
  assert.deepEqual(await sendFcm(env, ringMessage(call, 'tok-invalid')), { ok: false, kind: 'token', code: 'invalid_token' });
  assert.deepEqual(await sendFcm(env, ringMessage(call, 'tok-mismatch')), {
    ok: false,
    kind: 'sender_mismatch',
    code: 'sender_mismatch',
  });
  assert.deepEqual(await sendFcm(env, ringMessage(call, 'tok-503')), { ok: false, kind: 'other', code: 'fcm_503' });
  assert.deepEqual(await sendFcm(env, ringMessage(call, 'tok-down')), { ok: false, kind: 'other', code: 'fcm_network' });
  assert.deepEqual(await sendFcm({}, ringMessage(call, 'tok-ok')), { ok: false, kind: 'config', code: 'not_configured' });

  assert.equal(classifyFcmError(404, { status: 'NOT_FOUND' }).kind, 'token');
  // Without FCM's JSON error (a wrong URL, a proxy page) nothing is blamed on the token.
  assert.deepEqual(classifyFcmError(404, undefined), { ok: false, kind: 'other', code: 'fcm_404' });
  assert.deepEqual(classifyFcmError(400, undefined), { ok: false, kind: 'other', code: 'fcm_400' });
  assert.equal(classifyFcmError(401, { status: 'UNAUTHENTICATED' }).code, 'fcm_auth');
  assert.equal(classifyFcmError(403, { status: 'PERMISSION_DENIED', details: [{ errorCode: 'THIRD_PARTY_AUTH_ERROR' }] }).code, 'fcm_auth');
  assert.equal(classifyFcmError(429, { status: 'RESOURCE_EXHAUSTED', details: [{ errorCode: 'QUOTA_EXCEEDED' }] }).code, 'fcm_429');
  assert.equal(classifyFcmError(500, { status: 'INTERNAL' }).code, 'fcm_500');
  // A bad argument in some other field is not the token's fault.
  const other = classifyFcmError(400, {
    status: 'INVALID_ARGUMENT',
    details: [{ fieldViolations: [{ field: 'message.android.ttl' }] }],
  });
  assert.deepEqual({ kind: other.kind, code: other.code }, { kind: 'other', code: 'fcm_400' });
});

test('retry: once after ~300 ms on 5xx / network errors, never on token errors', async () => {
  let before = upstream.fcm.length;
  const started = Date.now();
  assert.deepEqual(await sendFcm(env, ringMessage(call, 'tok-flaky'), { retry: true }), { ok: true });
  assert.equal(upstream.fcm.length - before, 2);
  assert.ok(Date.now() - started >= 250);

  before = upstream.fcm.length;
  assert.equal((await sendFcm(env, ringMessage(call, 'tok-503'), { retry: true })).code, 'fcm_503');
  assert.equal(upstream.fcm.length - before, 2);

  before = upstream.fcm.length;
  assert.equal((await sendFcm(env, ringMessage(call, 'tok-unregistered'), { retry: true })).kind, 'token');
  assert.equal(upstream.fcm.length - before, 1);

  before = upstream.fcm.length;
  await sendFcm(env, ringMessage(call, 'tok-503'));
  assert.equal(upstream.fcm.length - before, 1, 'no retry unless asked');
});

test('a 401 from FCM drops the cached access token and the retry signs in again', async () => {
  upstream.expireAccessTokens = true; // "ya29.test-1" is now rejected
  const oauthBefore = upstream.oauth.length;
  assert.deepEqual(await sendFcm(env, ringMessage(call, 'tok-ok'), { retry: true }), { ok: true });
  assert.equal(upstream.oauth.length, oauthBefore + 1);
  assert.equal(upstream.fcm.at(-1).authorization, 'Bearer ya29.test-2');
  upstream.expireAccessTokens = false;
});

test('a failed sign-in is fcm_auth; FCM_BASE_URL and OAUTH_TOKEN_URL override the hosts', async () => {
  const other = await makeServiceAccount('other@audio-router-test.iam.gserviceaccount.com');
  upstream.publicKey = other.publicKey;
  upstream.oauthStatus = 400;
  const otherEnv = { FIREBASE_SERVICE_ACCOUNT: other.json };
  assert.deepEqual(await sendFcm(otherEnv, ringMessage(call, 'tok-ok')), { ok: false, kind: 'auth', code: 'fcm_auth' });
  upstream.oauthStatus = 200;

  const seen = [];
  const saved = globalThis.fetch;
  globalThis.fetch = async (input, init) => {
    const request = new Request(input, init);
    seen.push(request.url);
    if (request.url === 'http://127.0.0.1:9/token') return Response.json({ access_token: 'local', expires_in: 3600 });
    return Response.json({ name: 'x' });
  };
  try {
    const local = { ...otherEnv, FCM_BASE_URL: 'http://127.0.0.1:9/', OAUTH_TOKEN_URL: 'http://127.0.0.1:9/token' };
    assert.deepEqual(await sendFcm(local, ringMessage(call, 'tok-ok')), { ok: true });
  } finally {
    globalThis.fetch = saved;
    upstream.publicKey = sa.publicKey;
  }
  assert.deepEqual(seen, ['http://127.0.0.1:9/token', `http://127.0.0.1:9/v1/projects/${PROJECT_ID}/messages:send`]);
});
