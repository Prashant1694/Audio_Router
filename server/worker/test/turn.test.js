import assert from 'node:assert/strict';
import { test } from 'node:test';
import { Upstream, turn } from './helpers.js';

const { iceServers, turnConfigured } = turn;
const upstream = new Upstream(null).install();
const env = { TURN_KEY_ID: 'key-id', TURN_KEY_API_TOKEN: 'api-token' };

test('without TURN secrets: STUN only for an hour, no upstream call', async () => {
  assert.equal(turnConfigured({}), false);
  assert.equal(turnConfigured({ TURN_KEY_ID: 'x' }), false);
  assert.deepEqual(await iceServers({}), { iceServers: [{ urls: ['stun:stun.cloudflare.com:3478'] }], ttl: 3600 });
  assert.equal(upstream.turn.length, 0);
});

test('with TURN: asks Cloudflare for 12 h credentials and drops port 53', async () => {
  assert.equal(turnConfigured(env), true);
  const result = await iceServers(env);
  assert.equal(result.ttl, 43200);
  const request = upstream.turn.at(-1);
  assert.equal(request.url, 'https://rtc.live.cloudflare.com/v1/turn/keys/key-id/credentials/generate-ice-servers');
  assert.equal(request.authorization, 'Bearer api-token');
  assert.deepEqual(request.body, { ttl: 43200 });
  const urls = result.iceServers.flatMap((s) => s.urls);
  assert.ok(urls.includes('stun:stun.cloudflare.com:3478'));
  assert.ok(urls.includes('turns:turn.cloudflare.com:443?transport=tcp'));
  assert.ok(!urls.some((u) => /:53(\?|$)/.test(u)));
  const relay = result.iceServers.find((s) => s.credential);
  assert.equal(relay.username, 'turn-user');
  assert.equal(relay.credential, 'turn-credential');
});

test('TURN failure falls back to STUN with a short ttl', async () => {
  upstream.turnStatus = 500;
  assert.deepEqual(await iceServers(env), { iceServers: [{ urls: ['stun:stun.cloudflare.com:3478'] }], ttl: 300 });
  upstream.turnStatus = 201;
});

test('TURN_BASE_URL overrides the host', async () => {
  const saved = globalThis.fetch;
  let seen = null;
  globalThis.fetch = async (input) => {
    seen = String(input);
    return Response.json({ iceServers: [{ urls: ['turn:t:3478'], username: 'u', credential: 'c' }] }, { status: 201 });
  };
  try {
    const result = await iceServers({ ...env, TURN_BASE_URL: 'http://127.0.0.1:9' });
    assert.equal(seen, 'http://127.0.0.1:9/v1/turn/keys/key-id/credentials/generate-ice-servers');
    assert.equal(result.iceServers[0].urls[0], 'stun:stun.cloudflare.com:3478'); // STUN added in front
  } finally {
    globalThis.fetch = saved;
  }
});
