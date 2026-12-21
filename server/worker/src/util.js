// Small helpers shared by the Worker and the Durable Objects.

export const ENC = new TextEncoder();

export const UID_RE = /^[A-Za-z0-9_-]{22}$/; // base64url of 16 random bytes
export const SECRET_RE = /^[A-Za-z0-9_-]{43}$/; // base64url of 32 random bytes
export const CALL_ID_RE = /^[A-Za-z0-9_-]{16,64}$/;
export const MAX_NAME = 40; // code points
export const MAX_PUSH_TOKEN = 4096;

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
