// GET /v1/ice: STUN + TURN servers for WebRTC from Cloudflare Realtime TURN.
// https://developers.cloudflare.com/realtime/turn/generate-credentials/
//
// Secrets: TURN_KEY_ID and TURN_KEY_API_TOKEN. Optional var for tests: TURN_BASE_URL
// (default https://rtc.live.cloudflare.com). Without TURN the app still gets a STUN server,
// which works on most home Wi-Fi but not on every mobile network.

import { describe, readJsonSafe } from './util.js';

const DEFAULT_TURN_BASE = 'https://rtc.live.cloudflare.com';
const STUN_URL = 'stun:stun.cloudflare.com:3478';
const TURN_TTL = 12 * 60 * 60; // seconds the TURN credentials (and the ICE list) stay valid
const STUN_ONLY_TTL = 60 * 60; // TURN not configured: let the app ask again in an hour
const TURN_FAILED_TTL = 5 * 60; // TURN failed this time: let the app retry soon
const TIMEOUT_MS = 10_000;

let turnCookie = null; // { keyId, value }: optional key-lookup cookie from Cloudflare

export function turnConfigured(env) {
  return Boolean(String(env.TURN_KEY_ID || '').trim() && String(env.TURN_KEY_API_TOKEN || '').trim());
}

// Answers { iceServers, ttl } and never throws: if TURN fails, STUN only with a short ttl.
export async function iceServers(env) {
  const stun = { urls: [STUN_URL] };
  if (!turnConfigured(env)) return { iceServers: [stun], ttl: STUN_ONLY_TTL };
  try {
    const servers = await turnServers(env);
    const hasStun = servers.some((s) => s.urls.includes(STUN_URL));
    return { iceServers: hasStun ? servers : [stun, ...servers], ttl: TURN_TTL };
  } catch (err) {
    console.warn(`TURN unavailable, sending STUN only: ${err?.code || describe(err)}`);
    return { iceServers: [stun], ttl: TURN_FAILED_TTL };
  }
}

// POST .../credentials/generate-ice-servers answers
// 201 {"iceServers":[{"urls":[stun...]},{"urls":[turn...],"username","credential"}]}.
async function turnServers(env) {
  const keyId = String(env.TURN_KEY_ID).trim();
  const apiToken = String(env.TURN_KEY_API_TOKEN).trim();
  const base = String(env.TURN_BASE_URL || DEFAULT_TURN_BASE).replace(/\/+$/, '');
  const headers = { Authorization: `Bearer ${apiToken}`, 'Content-Type': 'application/json' };
  if (turnCookie && turnCookie.keyId === keyId) headers.Cookie = turnCookie.value; // optional speed-up

  let res;
  try {
    res = await fetch(`${base}/v1/turn/keys/${encodeURIComponent(keyId)}/credentials/generate-ice-servers`, {
      method: 'POST',
      headers,
      body: JSON.stringify({ ttl: TURN_TTL }),
      signal: AbortSignal.timeout(TIMEOUT_MS),
    });
  } catch {
    throw turnError('turn_unreachable');
  }
  const setCookie = res.headers.get('Set-Cookie');
  if (setCookie) turnCookie = { keyId, value: setCookie.split(';')[0] };
  const body = await readJsonSafe(res);
  if (!res.ok) throw turnError(`turn_${res.status}`);

  // The older credentials/generate endpoint returned one object instead of an array.
  const list = Array.isArray(body?.iceServers) ? body.iceServers : body?.iceServers ? [body.iceServers] : [];
  const servers = [];
  for (const entry of list) {
    const urls = (Array.isArray(entry?.urls) ? entry.urls : [entry?.urls]).filter(
      (u) => typeof u === 'string' && !/:53(\?|$)/.test(u), // port 53 is blocked by browsers and many networks
    );
    if (urls.length === 0) continue;
    const server = { urls };
    if (typeof entry.username === 'string') server.username = entry.username;
    if (typeof entry.credential === 'string') server.credential = entry.credential;
    servers.push(server);
  }
  if (!servers.some((s) => s.credential && s.urls.some((u) => /^turns?:/.test(u)))) {
    throw turnError('turn_bad_response');
  }
  return servers;
}

function turnError(code) {
  return Object.assign(new Error(code), { code });
}
