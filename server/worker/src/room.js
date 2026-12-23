// One Durable Object per group call or group ride (idFromName("room:" + roomId)).
// It knows who was invited and who is in, and relays the phones' WebRTC setup messages to
// each other over WebSockets (Hibernation API, tagged with the uid). The audio goes directly
// between the phones (a mesh: everyone connects to everyone), or through the TURN relay.
//
// Storage (synchronous KV): room = { roomId, kind, name, createdBy, createdAt, members: [{ uid, name }] }
// One alarm: closes the room once it has been empty for IDLE_MS, and after MAX_ROOM_MS at most.
//
// WebSocket messages, phone -> server:
//   "ping"                              answered "pong" without waking the object
//   {"t":"signal","to":uid,"data":{}}   relayed to that member as {"t":"signal","from":uid,"data":{}}
//   {"t":"leave"}                       leave the room
// server -> phone:
//   {"t":"welcome","you":uid,"room":RoomView,"peers":[uid, ...]}   right after joining
//   {"t":"joined","uid","name"}  {"t":"left","uid"}  {"t":"room","room":RoomView}  {"t":"ended"}

import { DurableObject } from 'cloudflare:workers';
import { json, reply } from './util.js';

export const KINDS = new Set(['call', 'ride']);
export const MAX_MEMBERS = 10; // invited, the creator included
export const MAX_JOINED = 6; // in the room at once: everyone sends their voice to everyone
export const IDLE_MS = 5 * 60 * 1000;
export const MAX_ROOM_MS = 24 * 60 * 60 * 1000;
export const MAX_SIGNAL = 16384; // characters per relayed message
export const UID_HEADER = 'X-Audio-Router-Uid';

export class Room extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.kv = ctx.storage.kv;
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair('ping', 'pong'));
  }

  // RPC for POST /v1/rooms. The Worker has checked the input and looked up the invitees.
  // Answers { status, body: { room }, invited: [uids newly invited] }.
  async create({ roomId, kind, name, creator, invitees }) {
    const existing = this.kv.get('room');
    if (existing) {
      if (existing.createdBy !== creator.uid) return { ...reply(409, { error: 'room_exists' }), invited: [] };
      return this.addMembers(existing, creator.uid, invitees); // a retry, maybe with more people
    }
    const room = {
      roomId,
      kind,
      name: name || null,
      createdBy: creator.uid,
      createdAt: Date.now(),
      members: [{ uid: creator.uid, name: creator.name }],
    };
    this.kv.put('room', room);
    await this.ctx.storage.setAlarm(room.createdAt + IDLE_MS);
    return this.addMembers(room, creator.uid, invitees);
  }

  // RPC for POST /v1/rooms/{id} {"type":"invite"}: any member may invite their contacts.
  async invite(uid, invitees) {
    const room = this.kv.get('room');
    if (!room) return { ...reply(404, { error: 'no_such_room' }), invited: [] };
    if (!isMember(room, uid)) return { ...reply(403, { error: 'not_a_member' }), invited: [] };
    return this.addMembers(room, uid, invitees);
  }

  addMembers(room, uid, invitees) {
    const invited = [];
    for (const person of invitees) {
      if (isMember(room, person.uid)) continue;
      if (room.members.length >= MAX_MEMBERS) break;
      room.members.push({ uid: person.uid, name: person.name });
      invited.push(person.uid);
    }
    this.kv.put('room', room);
    if (invited.length > 0) this.broadcast(JSON.stringify({ t: 'room', room: this.view(room) }));
    return { ...reply(200, { room: this.view(room) }), invited };
  }

  // RPC for GET /v1/rooms/{id}.
  get(uid) {
    const room = this.kv.get('room');
    if (!room) return reply(404, { error: 'no_such_room' });
    if (!isMember(room, uid)) return reply(403, { error: 'not_a_member' });
    return reply(200, { room: this.view(room) });
  }

  // GET /v1/rooms/{id}/ws, forwarded by the Worker with the member's uid in UID_HEADER.
  async fetch(request) {
    const uid = request.headers.get(UID_HEADER) || '';
    const room = this.kv.get('room');
    if (!room) return json(404, { error: 'no_such_room' });
    if (!isMember(room, uid)) return json(403, { error: 'not_a_member' });
    if ((request.headers.get('Upgrade') || '').toLowerCase() !== 'websocket') {
      return json(426, { error: 'upgrade_required' });
    }
    const others = this.joined().filter((u) => u !== uid);
    if (others.length >= MAX_JOINED) return json(409, { error: 'room_full' });

    // The same phone reconnecting (e.g. after a network switch): the new socket replaces the old.
    const rejoin = this.ctx.getWebSockets(uid).length > 0;
    for (const old of this.ctx.getWebSockets(uid)) close(old, 4000, 'replaced');

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server, [uid]);
    send(server, JSON.stringify({ t: 'welcome', you: uid, room: this.view(room), peers: others }));
    if (!rejoin) {
      const name = room.members.find((m) => m.uid === uid)?.name ?? '';
      this.broadcast(JSON.stringify({ t: 'joined', uid, name }), uid);
    }
    await this.ctx.storage.setAlarm(room.createdAt + MAX_ROOM_MS);
    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws, message) {
    if (typeof message !== 'string' || message.length > MAX_SIGNAL) return;
    const from = ws.tags?.[0] ?? this.ctx.getTags?.(ws)?.[0];
    if (!from) return;
    let value;
    try {
      value = JSON.parse(message);
    } catch {
      return;
    }
    if (value?.t === 'signal' && typeof value.to === 'string' && value.to !== from && value.data && typeof value.data === 'object') {
      const out = JSON.stringify({ t: 'signal', from, data: value.data });
      for (const target of this.ctx.getWebSockets(value.to)) send(target, out);
    } else if (value?.t === 'leave') {
      close(ws, 1000, 'left');
      await this.onGone(ws, from);
    }
  }

  async webSocketClose(ws, code) {
    if (code >= 1000 && code < 5000 && ![1004, 1005, 1006, 1015].includes(code)) close(ws, code, 'bye');
    await this.onGone(ws, ws.tags?.[0] ?? this.ctx.getTags?.(ws)?.[0]);
  }

  async webSocketError(ws) {
    await this.onGone(ws, ws.tags?.[0] ?? this.ctx.getTags?.(ws)?.[0]);
  }

  // A socket closed: tell the others if that member has no other connection left.
  async onGone(ws, uid) {
    if (!uid) return;
    const still = this.ctx.getWebSockets(uid).some((other) => other !== ws);
    if (!still) this.broadcast(JSON.stringify({ t: 'left', uid }), uid);
    const anyone = this.ctx.getWebSockets().some((other) => other !== ws);
    const room = this.kv.get('room');
    if (!anyone && room) await this.ctx.storage.setAlarm(Math.min(Date.now() + IDLE_MS, room.createdAt + MAX_ROOM_MS));
  }

  async alarm() {
    const room = this.kv.get('room');
    if (!room) {
      await this.ctx.storage.deleteAll();
      return;
    }
    const now = Date.now();
    const expired = now >= room.createdAt + MAX_ROOM_MS;
    if (!expired && this.ctx.getWebSockets().length > 0) {
      await this.ctx.storage.setAlarm(room.createdAt + MAX_ROOM_MS);
      return;
    }
    this.broadcast(JSON.stringify({ t: 'ended' }));
    for (const ws of this.ctx.getWebSockets()) close(ws, 1000, 'room closed');
    await this.ctx.storage.deleteAll();
  }

  // uids with an open connection.
  joined() {
    const uids = new Set();
    for (const ws of this.ctx.getWebSockets()) {
      const uid = ws.tags?.[0] ?? this.ctx.getTags?.(ws)?.[0];
      if (uid) uids.add(uid);
    }
    return [...uids];
  }

  view(room) {
    const joined = new Set(this.joined());
    return {
      roomId: room.roomId,
      kind: room.kind,
      name: room.name,
      createdBy: room.createdBy,
      createdAt: room.createdAt,
      members: room.members.map((m) => ({ uid: m.uid, name: m.name, joined: joined.has(m.uid) })),
    };
  }

  broadcast(message, exceptUid) {
    for (const ws of this.ctx.getWebSockets()) {
      const uid = ws.tags?.[0] ?? this.ctx.getTags?.(ws)?.[0];
      if (uid !== exceptUid) send(ws, message);
    }
  }
}

function isMember(room, uid) {
  return room.members.some((m) => m.uid === uid);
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
