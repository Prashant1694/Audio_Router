// Firebase Cloud Messaging (HTTP v1) with the service account in FIREBASE_SERVICE_ACCOUNT.
// The only Firebase feature the server uses: pushes that wake a phone (ring / cancel a call,
// a new message or receipt, a new contact, an invitation to a group call or ride).
//
// Optional vars for tests: FCM_BASE_URL (default https://fcm.googleapis.com) and
// OAUTH_TOKEN_URL (default https://oauth2.googleapis.com/token).

import { ENC, b64url, b64Decode, readJsonSafe, safeCode, sleep } from './util.js';

const DEFAULT_FCM_BASE = 'https://fcm.googleapis.com';
const DEFAULT_TOKEN_URL = 'https://oauth2.googleapis.com/token';
const SCOPE = 'https://www.googleapis.com/auth/firebase.messaging';
const RSA = { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' };
const PROJECT_ID_RE = /^[a-z][a-z0-9-]{3,62}$/;
const TIMEOUT_MS = 10_000;
const RETRY_DELAY_MS = 300;

// Per-isolate caches (plain values and CryptoKeys only).
let account = null; // { raw, value }
let signer = null; // { sa, key }: imported private key of the parsed account object
let oauth = null; // { sa, tokenUrl, token, expiresAt }

// The parsed service account, or null if FIREBASE_SERVICE_ACCOUNT is missing or unusable.
export function serviceAccount(env) {
  const raw = env.FIREBASE_SERVICE_ACCOUNT;
  if (typeof raw !== 'string' || raw.trim() === '') return null;
  if (account && account.raw === raw) return account.value;
  let value = null;
  try {
    value = JSON.parse(raw.replace(/^\uFEFF/, '')); // never log the parse error: it quotes the input
  } catch {
    value = null;
  }
  const usable =
    typeof value?.client_email === 'string' &&
    typeof value.private_key === 'string' &&
    value.private_key.includes('PRIVATE KEY') &&
    typeof value.project_id === 'string' &&
    PROJECT_ID_RE.test(value.project_id);
  account = { raw, value: usable ? value : null };
  return account.value;
}

// The data of a push must not use the names Google keeps for itself: 'from', 'message_type', or
// anything starting with 'google' or 'gcm'. FCM refuses the whole push for one.
// https://firebase.google.com/docs/cloud-messaging/customize-messages/set-message-type

export function ringMessage(call, token) {
  return pushMessage('ring', call, token, '30s');
}

export function cancelMessage(call, token) {
  return pushMessage('cancel', call, token, '60s');
}

// Largest message body sent inside the push itself (FCM allows 4 KB of data in total).
// Longer ones the phone fetches from its inbox.
export const MAX_PUSH_BODY = 2800;

// How long Google keeps a push for a phone that's switched off or offline: the most it allows
// (28 days), about as long as the message itself waits in the inbox.
const MESSAGE_TTL = '2419200s';

// A new message or receipt. The body is end-to-end encrypted; the phone decrypts it.
// Messages wake the phone (high priority, they show a notification); receipts don't need to.
export function messagePush(token, m) {
  const data = {
    type: m.kind === 'rcpt' ? 'rcpt' : 'msg',
    id: m.id,
    seq: String(m.seq),
    sender: m.from,
    fromName: m.fromName || '',
    ts: String(m.ts),
  };
  if (m.blob) data.blob = m.blob;
  if (typeof m.body === 'string' && m.body.length <= MAX_PUSH_BODY) data.body = m.body;
  else data.fetch = '1';
  return { token, data, android: { priority: m.kind === 'rcpt' ? 'NORMAL' : 'HIGH', ttl: MESSAGE_TTL } };
}

// Someone entered your friend code: you are now contacts.
export function contactPush(token, from) {
  return {
    token,
    data: { type: 'contact', sender: from.uid, fromName: from.name, sentAt: String(Date.now()) },
    android: { priority: 'NORMAL', ttl: '604800s' },
  };
}

// An invitation to a group call or ride.
export function roomPush(token, room, from) {
  return {
    token,
    data: {
      type: 'room',
      roomId: room.roomId,
      kind: room.kind,
      name: room.name || '',
      sender: from.uid,
      fromName: from.name,
      sentAt: String(Date.now()),
    },
    android: { priority: 'HIGH', ttl: room.kind === 'call' ? '60s' : '1800s' },
  };
}

// Sent with validate_only to check a token at sign-up; FCM never delivers it.
export function validationMessage(token) {
  return { token, data: { type: 'validate' }, android: { priority: 'HIGH', ttl: '30s' } };
}

function pushMessage(type, call, token, ttl) {
  return {
    token,
    data: {
      type,
      callId: call.callId,
      callerId: call.callerId,
      callerName: call.callerName,
      sentAt: String(Date.now()),
    },
    android: { priority: 'HIGH', ttl },
  };
}

/**
 * Sends (or with validateOnly, only validates) one FCM message.
 * Returns { ok: true } or { ok: false, kind, code } where kind is:
 *   'token'           the token is unregistered or invalid (code 'unregistered' / 'invalid_token')
 *   'sender_mismatch' the token belongs to another Firebase project
 *   'auth'            the server can't authenticate to FCM (code 'fcm_auth')
 *   'config'          no usable service account (code 'not_configured')
 *   'other'           anything else (code like 'fcm_503', 'fcm_429', 'fcm_network')
 * With retry, network errors, 5xx and 429 are retried once after ~300 ms.
 * A refused push only counts as a bad token if FCM also refuses the token on its own.
 */
export async function sendFcm(env, message, { validateOnly = false, retry = false } = {}) {
  const sa = serviceAccount(env);
  if (!sa) return { ok: false, kind: 'config', code: 'not_configured' };
  const base = String(env.FCM_BASE_URL || DEFAULT_FCM_BASE).replace(/\/+$/, '');
  const url = `${base}/v1/projects/${sa.project_id}/messages:send`;
  const body = JSON.stringify(validateOnly ? { validate_only: true, message } : { message });

  let result = await sendOnce(env, sa, url, body);
  if (!result.ok && retry && result.retryable) {
    await sleep(RETRY_DELAY_MS);
    result = await sendOnce(env, sa, url, body);
  }
  if (result.code === 'invalid_token' && !validateOnly) {
    // It could be the push that's wrong, not the token. Forgetting a good token would also
    // stop calls from ringing, so ask about the token alone first.
    const alone = JSON.stringify({ validate_only: true, message: validationMessage(message.token) });
    const check = await sendOnce(env, sa, url, alone);
    if (check.kind !== 'token') result = { ok: false, kind: 'other', code: 'fcm_400' };
  }
  const { retryable, ...clean } = result;
  return clean;
}

async function sendOnce(env, sa, url, body) {
  let accessToken;
  try {
    accessToken = await getAccessToken(env, sa);
  } catch (err) {
    return { ok: false, kind: 'auth', code: 'fcm_auth', retryable: Boolean(err?.retryable) };
  }
  let res;
  try {
    res = await fetch(url, {
      method: 'POST',
      headers: { Authorization: `Bearer ${accessToken}`, 'Content-Type': 'application/json' },
      body,
      signal: AbortSignal.timeout(TIMEOUT_MS),
    });
  } catch {
    return { ok: false, kind: 'other', code: 'fcm_network', retryable: true };
  }
  if (res.ok) {
    await res.body?.cancel();
    return { ok: true };
  }
  const result = classifyFcmError(res.status, (await readJsonSafe(res))?.error);
  if (res.status === 401) oauth = null; // a stale access token: get a fresh one on the retry
  return result;
}

// Maps an FCM v1 error response to a result. Exported for tests.
export function classifyFcmError(status, error) {
  const details = Array.isArray(error?.details) ? error.details : [];
  const codes = details.map((d) => d?.errorCode).filter(Boolean);
  const grpc = error?.status;

  // Only FCM's own JSON errors count against the token; a bare 404 (say, a wrong URL) must
  // never make the server forget push tokens.
  if (codes.includes('UNREGISTERED') || (grpc === 'NOT_FOUND' && codes.length === 0)) {
    return { ok: false, kind: 'token', code: 'unregistered' };
  }
  if (codes.includes('SENDER_ID_MISMATCH')) {
    return { ok: false, kind: 'sender_mismatch', code: 'sender_mismatch' };
  }
  if (codes.includes('INVALID_ARGUMENT') || grpc === 'INVALID_ARGUMENT') {
    // Most likely a bad token, unless FCM points at another field of the message (sendFcm
    // double-checks before anyone acts on it).
    const fields = details.flatMap((d) => (Array.isArray(d?.fieldViolations) ? d.fieldViolations : []));
    const otherField = fields.some((v) => typeof v?.field === 'string' && !/token|fid/i.test(v.field));
    if (!otherField) return { ok: false, kind: 'token', code: 'invalid_token' };
    return { ok: false, kind: 'other', code: 'fcm_400' };
  }
  if (status === 401 || status === 403) return { ok: false, kind: 'auth', code: 'fcm_auth', retryable: status === 401 };
  if (status === 429 || status >= 500) return { ok: false, kind: 'other', code: `fcm_${status}`, retryable: true };
  return { ok: false, kind: 'other', code: `fcm_${status}` };
}

// ---------------------------------------------------------------------------
// Service account -> Google OAuth access token (RS256 JWT bearer grant)
// https://developers.google.com/identity/protocols/oauth2/service-account#httprest

async function getAccessToken(env, sa) {
  const tokenUrl = String(env.OAUTH_TOKEN_URL || DEFAULT_TOKEN_URL);
  if (oauth && oauth.sa === sa && oauth.tokenUrl === tokenUrl && Date.now() < oauth.expiresAt) return oauth.token;

  const key = await signingKey(sa);
  const now = Math.floor(Date.now() / 1000);
  const header = sa.private_key_id ? { alg: 'RS256', typ: 'JWT', kid: sa.private_key_id } : { alg: 'RS256', typ: 'JWT' };
  const claims = { iss: sa.client_email, scope: SCOPE, aud: tokenUrl, iat: now, exp: now + 3600 };
  const unsigned = `${b64url(ENC.encode(JSON.stringify(header)))}.${b64url(ENC.encode(JSON.stringify(claims)))}`;
  const signature = b64url(await crypto.subtle.sign(RSA, key, ENC.encode(unsigned)));

  let res;
  try {
    res = await fetch(tokenUrl, {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: `grant_type=${encodeURIComponent('urn:ietf:params:oauth:grant-type:jwt-bearer')}&assertion=${unsigned}.${signature}`,
      signal: AbortSignal.timeout(TIMEOUT_MS),
    });
  } catch {
    throw Object.assign(new Error('oauth_unreachable'), { retryable: true });
  }
  const body = await readJsonSafe(res);
  if (!res.ok || typeof body?.access_token !== 'string') {
    console.warn(`FCM sign-in failed: oauth_${safeCode(body?.error) || res.status}`);
    throw Object.assign(new Error('oauth_failed'), { retryable: res.status === 429 || res.status >= 500 });
  }
  const lifetime = Number(body.expires_in) > 0 ? Number(body.expires_in) : 3600;
  // Reuse until about 5 minutes before it expires.
  oauth = { sa, tokenUrl, token: body.access_token, expiresAt: Date.now() + Math.max(lifetime - 300, 60) * 1000 };
  return oauth.token;
}

async function signingKey(sa) {
  if (signer && signer.sa === sa) return signer.key;
  const base64 = sa.private_key
    .replace(/\\n/g, '\n') // tolerate a key pasted with escaped newlines
    .replace(/-----(BEGIN|END) PRIVATE KEY-----/g, '')
    .replace(/\s+/g, '');
  let key;
  try {
    key = await crypto.subtle.importKey('pkcs8', b64Decode(base64), RSA, false, ['sign']);
  } catch {
    console.warn('FCM sign-in failed: the service account private_key could not be imported');
    throw Object.assign(new Error('bad_private_key'), { retryable: false });
  }
  signer = { sa, key };
  return key;
}
