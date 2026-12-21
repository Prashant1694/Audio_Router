import assert from 'node:assert/strict';
import { test } from 'node:test';
import { util } from './helpers.js';

const { cleanName, randomId, sha256Hex, timingSafeEqual, readBody, UID_RE, SECRET_RE, CALL_ID_RE } = util;

test('cleanName trims and accepts 1-40 code points', () => {
  assert.equal(cleanName('  Asha  '), 'Asha');
  assert.equal(cleanName('a'), 'a');
  assert.equal(cleanName('x'.repeat(40)), 'x'.repeat(40));
  assert.equal(cleanName('\u{1F600}'.repeat(40)), '\u{1F600}'.repeat(40)); // 40 code points, 80 UTF-16 units
  assert.equal(cleanName('Zoë Ångström'), 'Zoë Ångström');
});

test('cleanName rejects empty, too long, control characters and non-strings', () => {
  for (const bad of ['', '   ', 'x'.repeat(41), '\u{1F600}'.repeat(41), 'a\nb', 'a\u0000b', 'tab\there', 'del\u007F', null, 42, {}, []]) {
    assert.equal(cleanName(bad), null, JSON.stringify(bad));
  }
});

test('randomId gives base64url uids (22) and secrets (43)', () => {
  const uid = randomId(16);
  const secret = randomId(32);
  assert.match(uid, UID_RE);
  assert.match(secret, SECRET_RE);
  assert.notEqual(randomId(16), uid);
  assert.match('abcdefghijklmnop', CALL_ID_RE);
  assert.doesNotMatch('short', CALL_ID_RE);
  assert.doesNotMatch('x'.repeat(65), CALL_ID_RE);
  assert.doesNotMatch('has spaces in it!!', CALL_ID_RE);
});

test('sha256Hex and timingSafeEqual', async () => {
  assert.equal(await sha256Hex('abc'), 'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad');
  assert.equal(timingSafeEqual('abcd', 'abcd'), true);
  assert.equal(timingSafeEqual('abcd', 'abce'), false);
  assert.equal(timingSafeEqual('abcd', 'abc'), false);
  assert.equal(timingSafeEqual(undefined, 'abc'), false);
});

test('readBody: empty is {}, bad JSON / non-objects / too large are 400 bad_request', async () => {
  const req = (body, headers) => new Request('https://x.test/', { method: 'POST', body, headers });
  assert.deepEqual(await readBody(req(''), 100), {});
  assert.deepEqual(await readBody(req('{"a":1}'), 100), { a: 1 });
  for (const bad of ['{', '[]', '"s"', 'null', '42']) {
    await assert.rejects(readBody(req(bad), 100), (err) => err.status === 400 && err.body.error === 'bad_request');
  }
  await assert.rejects(readBody(req(JSON.stringify({ a: 'x'.repeat(200) })), 100), (err) => err.status === 400);
});
