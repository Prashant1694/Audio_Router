// One Durable Object per ride someone shares live (idFromName("live:" + liveId)).
// The rider's phone sends where it is; the people the rider chose get it at once. Everything is
// sealed by the rider's phone with a key that only reaches those people inside an end-to-end
// encrypted message, so this object relays and keeps bytes it can't read.
//
// Storage: live = { liveId, rider: { uid, name }, startedAt, followers: [{ uid, name }] } (KV) and
// the line ridden so far in sealed pieces (SQL), for people who start following later. All of
// it is deleted when the ride ends, or once the rider's phone has been silent for SILENCE_MS.
//
// WebSocket messages (Hibernation API), phone -> server:
//   "ping"                    answered "pong" without waking the object
//   rider: {"t":"pos","d":sealed}          the newest positions: relayed, not kept
//          {"t":"track","n":0..,"d":sealed} a finished piece of the line: kept and relayed
//          {"t":"end"}                     the ride is over
// server -> rider:
//   {"t":"hi","next":n,"live":LiveView}    n: the first piece the server doesn't have yet
//   {"t":"ok","n":n}                       that piece is kept
//   {"t":"live","live":LiveView}           someone started or stopped watching, or was added
//   {"t":"ended"}
// server -> follower:
//   {"t":"hi","live":LiveView,"online":bool}, then every kept piece from ?from= on as "track", the
//   latest "pos", {"t":"ready"}, then "pos" and "track" as they come
//   {"t":"rider","online":bool}  {"t":"ended"}

import { DurableObject } from 'cloudflare:workers';
import { json, reply } from './util.js';

export const MAX_FOLLOWERS = 20;
export const MAX_POS = 4_000; // characters
export const MAX_TRACK = 16_000;
export const MAX_PIECES = 3_000;
export const SILENCE_MS = 3 * 60 * 60 * 1000;
export const MAX_LIVE_MS = 24 * 60 * 60 * 1000;
export const UID_HEADER = 'X-Audio-Router-Uid';
const PING_FRESH_MS = 10 * 60 * 1000;
const RIDER = 'rider'; // the tag of the rider's own connection

export class Live extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.kv = ctx.storage.kv;
    this.sql = ctx.storage.sql;
    this.lastPos = null;
    this.heardAt = 0;
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair('ping', 'pong'));
  }

  // RPC for POST /v1/live. The Worker has checked the input and looked the people up.
  async create({ liveId, rider, followers }) {
    const existing = this.kv.get('live');
    if (existing) {
      if (existing.rider.uid !== rider.uid) return reply(409, { error: 'live_exists' });
      return this.add(existing, followers); // a retry, maybe with more people
    }
    const live = { liveId, rider, startedAt: Date.now(), followers: [] };
    this.sql.exec('CREATE TABLE IF NOT EXISTS pieces (n INTEGER PRIMARY KEY, d TEXT NOT NULL, at INTEGER NOT NULL)');
    this.kv.put('live', live);
    await this.ctx.storage.setAlarm(live.startedAt + SILENCE_MS);
    return this.add(live, followers);
  }

  // RPC for POST /v1/live/{id}: {"type":"add"}, {"type":"remove","uid"} or {"type":"end"}, the rider only.
  async change(uid, { type, followers, other }) {
    const live = this.kv.get('live');
    if (!live) return reply(404, { error: 'no_such_live' });
    if (live.rider.uid !== uid) return reply(403, { error: 'not_the_rider' });
    if (type === 'add') return this.add(live, followers);
    if (type === 'remove') {
      live.followers = live.followers.filter((f) => f.uid !== other);
      this.kv.put('live', live);
      for (const ws of this.ctx.getWebSockets(follower(other))) {
        send(ws, JSON.stringify({ t: 'ended' }));
        close(ws, 1000, 'removed');
      }
      this.tellRider(live);
      return reply(200, { live: this.view(live, true) });
    }
    await this.finish();
    return reply(200, { ended: true });
  }

  add(live, people) {
    let added = false;
    for (const person of people) {
      if (person.uid === live.rider.uid || isFollower(live, person.uid)) continue;
      if (live.followers.length >= MAX_FOLLOWERS) break;
      live.followers.push({ uid: person.uid, name: person.name });
      added = true;
    }
    if (added) {
      this.kv.put('live', live);
      this.tellRider(live);
    }
    return reply(200, { live: this.view(live, true) });
  }

  // GET /v1/live/{id}/ws, forwarded by the Worker with the person's uid in UID_HEADER.
  async fetch(request) {
    const uid = request.headers.get(UID_HEADER) || '';
    const live = this.kv.get('live');
    if (!live) return json(404, { error: 'no_such_live' });
    const isRider = live.rider.uid === uid;
    if (!isRider && !isFollower(live, uid)) return json(403, { error: 'not_invited' });
    if ((request.headers.get('Upgrade') || '').toLowerCase() !== 'websocket') {
      return json(426, { error: 'upgrade_required' });
    }
    const tag = isRider ? RIDER : follower(uid);
    // The same phone reconnecting: the new connection replaces the old one.
    for (const old of this.ctx.getWebSockets(tag)) close(old, 4000, 'replaced');

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server, [tag]);
    if (isRider) {
      send(server, JSON.stringify({ t: 'hi', next: this.nextPiece(), live: this.view(live, true) }));
      this.toFollowers(JSON.stringify({ t: 'rider', online: true }));
    } else {
      this.welcome(server, live, Number(new URL(request.url).searchParams.get('from')) || 0);
      this.tellRider(live);
    }
    return new Response(null, { status: 101, webSocket: client });
  }

  welcome(ws, live, from) {
    send(ws, JSON.stringify({ t: 'hi', live: this.view(live, false), online: this.riderSockets().length > 0 }));
    for (const { n, d } of this.sql.exec('SELECT n, d FROM pieces WHERE n >= ? ORDER BY n', Math.max(0, Math.floor(from)))) {
      send(ws, JSON.stringify({ t: 'track', n, d }));
    }
    if (this.lastPos) send(ws, JSON.stringify({ t: 'pos', d: this.lastPos }));
    send(ws, JSON.stringify({ t: 'ready' }));
  }

  async webSocketMessage(ws, message) {
    if (this.tag(ws) !== RIDER || typeof message !== 'string' || message.length > MAX_TRACK + 100) return;
    let value;
    try {
      value = JSON.parse(message);
    } catch {
      return;
    }
    this.heardAt = Date.now();
    if (value?.t === 'pos') {
      if (typeof value.d !== 'string' || value.d.length === 0 || value.d.length > MAX_POS) return;
      this.lastPos = value.d;
      this.toFollowers(JSON.stringify({ t: 'pos', d: value.d }));
    } else if (value?.t === 'track') {
      this.keep(ws, value);
    } else if (value?.t === 'end') {
      await this.finish();
    }
  }

  // Pieces come in order. One that's already here (the phone missed the "ok") is only confirmed.
  keep(ws, { n, d }) {
    if (!Number.isSafeInteger(n) || n < 0 || n >= MAX_PIECES) return;
    if (typeof d !== 'string' || d.length === 0 || d.length > MAX_TRACK || !this.kv.get('live')) return;
    const next = this.nextPiece();
    if (n > next) {
      send(ws, JSON.stringify({ t: 'next', n: next })); // something is missing in between: from there, please
      return;
    }
    if (n === next) {
      this.sql.exec('INSERT INTO pieces (n, d, at) VALUES (?, ?, ?)', n, d, Date.now());
      this.toFollowers(JSON.stringify({ t: 'track', n, d }));
    }
    send(ws, JSON.stringify({ t: 'ok', n }));
  }

  nextPiece() {
    return (this.sql.exec('SELECT MAX(n) AS n FROM pieces').one().n ?? -1) + 1;
  }

  async webSocketClose(ws, code) {
    if (code >= 1000 && code < 5000 && ![1004, 1005, 1006, 1015].includes(code)) close(ws, code, 'bye');
    this.onGone(ws);
  }

  async webSocketError(ws) {
    this.onGone(ws);
  }

  onGone(ws) {
    const live = this.kv.get('live');
    if (!live) return;
    if (this.tag(ws) === RIDER) {
      if (this.riderSockets().every((other) => other === ws)) {
        this.toFollowers(JSON.stringify({ t: 'rider', online: false }));
      }
    } else {
      this.tellRider(live, ws);
    }
  }

  // Nothing from the rider's phone for a long time (it broke, or never came back), or a day is over.
  async alarm() {
    const live = this.kv.get('live');
    if (!live) {
      await this.ctx.storage.deleteAll();
      return;
    }
    const now = Date.now();
    const lastPiece = this.sql.exec('SELECT MAX(at) AS at FROM pieces').one().at ?? 0;
    const lastPing = Math.max(
      0,
      ...this.riderSockets().map((ws) => this.ctx.getWebSocketAutoResponseTimestamp?.(ws)?.getTime() ?? 0),
    );
    const heard = now - lastPing < PING_FRESH_MS ? now : Math.max(live.startedAt, lastPiece, this.heardAt);
    const until = Math.min(heard + SILENCE_MS, live.startedAt + MAX_LIVE_MS);
    if (now < until) await this.ctx.storage.setAlarm(until);
    else await this.finish();
  }

  // The ride is over: tells everyone and forgets it all.
  async finish() {
    const message = JSON.stringify({ t: 'ended' });
    for (const ws of this.ctx.getWebSockets()) {
      send(ws, message);
      close(ws, 1000, 'ended');
    }
    this.lastPos = null;
    await this.ctx.storage.deleteAll();
  }

  // What the rider or a follower sees. Followers aren't told who else follows.
  view(live, forRider, leaving) {
    const view = { liveId: live.liveId, rider: live.rider, startedAt: live.startedAt };
    if (!forRider) return view;
    return {
      ...view,
      followers: live.followers.map((f) => ({
        ...f,
        watching: this.ctx.getWebSockets(follower(f.uid)).some((ws) => ws !== leaving),
      })),
    };
  }

  tellRider(live, leaving) {
    const message = JSON.stringify({ t: 'live', live: this.view(live, true, leaving) });
    for (const ws of this.riderSockets()) send(ws, message);
  }

  toFollowers(message) {
    for (const ws of this.ctx.getWebSockets()) if (this.tag(ws) !== RIDER) send(ws, message);
  }

  riderSockets() {
    return this.ctx.getWebSockets(RIDER);
  }

  tag(ws) {
    return ws.tags?.[0] ?? this.ctx.getTags?.(ws)?.[0];
  }
}

function follower(uid) {
  return `f:${uid}`;
}

function isFollower(live, uid) {
  return live.followers.some((f) => f.uid === uid);
}

function send(ws, message) {
  try {
    ws.send(message);
  } catch {
    // closing or gone
  }
}

function close(ws, code, reason) {
  try {
    ws.close(code, reason);
  } catch {
    // already closed
  }
}
