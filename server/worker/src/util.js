// Small helpers shared by the Worker and the Durable Objects.

export const ENC = new TextEncoder();

// 3: contacts, messages, files, rooms and status. 4: pushes for them that Google accepts.
// 5: rides shared live.
// The app reads it from GET / and asks for a redeploy when the server is older than it needs.
export const SERVER_VERSION = 5;

export const UID_RE = /^[A-Za-z0-9_-]{22}$/; // base64url of 16 random bytes
export const SECRET_RE = /^[A-Za-z0-9_-]{43}$/; // base64url of 32 random bytes
export const CALL_ID_RE = /^[A-Za-z0-9_-]{16,64}$/;
export const ROOM_ID_RE = CALL_ID_RE;
export const LIVE_ID_RE = CALL_ID_RE;
export const MSG_ID_RE = /^[A-Za-z0-9_-]{16,32}$/; // chosen by the sending phone
export const BLOB_ID_RE = UID_RE; // chosen by the server
// A phone's public key for end-to-end encrypted messages: base64url of an X.509
// SubjectPublicKeyInfo (P-256 is 91 bytes = 122 characters). The server only passes it on.
export const KEY_RE = /^[A-Za-z0-9_-]{60,256}$/;
export const MAX_NAME = 40; // code points
export const MAX_PUSH_TOKEN = 4096;

// Friend codes ("add me" codes): 8 characters without look-alikes (no 0/O, 1/I/L).
export const CODE_ALPHABET = '23456789ABCDEFGHJKMNPQRSTUVWXYZ';
export const CODE_LENGTH = 8;
export const CODE_RE = /^[2-9A-HJKMNP-Z]{8}$/;

export const CORS = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
  'Access-Control-Allow-Headers': 'Authorization, Content-Type',
  'Access-Control-Max-Age': '86400',
};

export function json(status, body, headers) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      ...CORS,
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': 'no-store',
      ...headers,
    },
  });
}

// Thrown inside handlers; turned into a JSON error response.
export class HttpError extends Error {
  constructor(status, body, headers) {
    super(body.error);
    this.status = status;
    this.body = body;
    this.headers = headers;
  }
}

export function fail(status, error, extra) {
  return new HttpError(status, { error, ...extra });
}

// Durable Object RPC methods answer { status, body } so the Worker can relay them.
export function reply(status, body) {
  return { status, body };
}

// Reads a JSON object body. An empty body counts as {}. Too large or not an object: 400.
export async function readBody(request, maxBytes) {
  if (Number(request.headers.get('Content-Length') || 0) > maxBytes) throw fail(400, 'bad_request');
  const text = await request.text();
  if (text.length > maxBytes) throw fail(400, 'bad_request');
  if (text.trim() === '') return {};
  let value;
  try {
    value = JSON.parse(text);
  } catch {
    throw fail(400, 'bad_request');
  }
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw fail(400, 'bad_request');
  return value;
}

// Display name: trimmed, 1-40 code points, no control characters. Returns null if invalid.
export function cleanName(value) {
  if (typeof value !== 'string') return null;
  const name = value.trim();
  const length = [...name].length;
  if (length < 1 || length > MAX_NAME || /\p{Cc}/u.test(name)) return null;
  return name;
}

export function randomId(bytes) {
  return b64url(crypto.getRandomValues(new Uint8Array(bytes)));
}

// A random friend code. Bytes >= 248 are skipped so every symbol is equally likely.
export function randomCode() {
  let code = '';
  while (code.length < CODE_LENGTH) {
    for (const byte of crypto.getRandomValues(new Uint8Array(16))) {
      if (byte >= 248 || code.length >= CODE_LENGTH) continue;
      code += CODE_ALPHABET[byte % CODE_ALPHABET.length];
    }
  }
  return code;
}

// A code as typed or shared ("abcd-2345", "ABCD 2345", or a link ending in /add/ABCD2345).
// Answers the 8-character code, or null if it can't be one.
export function normalizeCode(value) {
  if (typeof value !== 'string' || value.length > 512) return null;
  let text = value.trim();
  const link = /\/add\/([A-Za-z0-9 -]+)\/?(?:[?#].*)?$/.exec(text);
  if (link) text = link[1];
  const code = text.toUpperCase().replace(/[\s-]+/g, '');
  return CODE_RE.test(code) ? code : null;
}

export async function sha256Hex(text) {
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', ENC.encode(text)));
  let hex = '';
  for (const byte of digest) hex += byte.toString(16).padStart(2, '0');
  return hex;
}

// Compares two strings without an early exit (both are fixed-length hashes here).
export function timingSafeEqual(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string' || a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

export function b64url(buffer) {
  const bytes = buffer instanceof Uint8Array ? buffer : new Uint8Array(buffer);
  let binary = '';
  for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function b64Decode(base64) {
  const binary = atob(base64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
  return bytes;
}

export async function readJsonSafe(response) {
  try {
    return await response.json();
  } catch {
    return null;
  }
}

// Only short code-like strings from upstream errors end up in logs or responses.
export function safeCode(value) {
  return typeof value === 'string' && /^[A-Za-z0-9_.-]{1,64}$/.test(value) ? value : '';
}

export function describe(err) {
  return `${err?.name || 'Error'}: ${String(err?.message || '').slice(0, 200)}`;
}

export function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

export function directoryStub(env) {
  return env.DIRECTORY.get(env.DIRECTORY.idFromName('directory'));
}

export function callStub(env, callId) {
  return env.CALLS.get(env.CALLS.idFromName(callId));
}

// Each person's inbox: messages and files waiting for their phone.
export function inboxStub(env, uid) {
  return env.INBOX.get(env.INBOX.idFromName(`inbox:${uid}`));
}

export function roomStub(env, roomId) {
  return env.ROOMS.get(env.ROOMS.idFromName(`room:${roomId}`));
}

export function liveStub(env, liveId) {
  return env.LIVES.get(env.LIVES.idFromName(`live:${liveId}`));
}
