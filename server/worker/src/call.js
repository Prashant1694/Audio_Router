// One Durable Object per call (idFromName(callId)). It holds the call record, the ICE
// candidates both phones sent, the callee's push token (private, never sent anywhere but
// FCM) and the phones' WebSockets (Hibernation API, tagged with the uid).
//
// Storage (synchronous KV, SQLite-backed):
//   call       the call record (see newCall)
//   pushToken  the callee's FCM token, for the cancel push
//   cands      [{ seq, from, candidate, sdpMid, sdpMLineIndex }], seq 1, 2, 3, ...
//
// One alarm at a time: ring timeout while ringing, the 24 h cap while accepted, and
// deleteAll 10 minutes after the call ends.

import { DurableObject } from 'cloudflare:workers';
import { cancelMessage, ringMessage, sendFcm } from './fcm.js';
import { describe, directoryStub, json, reply } from './util.js';

export const RING_TIMEOUT_MS = 60 * 1000;
export const MAX_CALL_MS = 24 * 60 * 60 * 1000;
export const CLEANUP_MS = 10 * 60 * 1000;
export const MAX_SDP = 16384;
export const MAX_CANDIDATES = 200;
export const MAX_BATCH = 20;
export const UID_HEADER = 'X-Audio-Router-Uid'; // set by the Worker after authentication

export const FINAL_STATES = new Set(['cancelled', 'declined', 'busy', 'missed', 'ended']);

// Who may send each action.
const PARTY = {
  accept: 'callee',
  decline: 'callee',
  busy: 'callee',
  cancel: 'caller',
  missed: 'either',
  end: 'either',
  offer: 'caller',
  answer: 'callee',
  candidates: 'either',
};

export class Call extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.kv = ctx.storage.kv;
    this.ringing = null; // the ring push in flight, so a retried create can wait for it
    // Answered by the runtime without waking the object.
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair('ping', 'pong'));
  }

  // RPC for POST /v1/calls. The Worker has checked the input and looked up both users.
  async create({ callId, callerId, calleeId, sdp, callerName, calleeName, calleeToken }) {
    const existing = this.kv.get('call');
    if (existing) {
      if (existing.callerId !== callerId || existing.calleeId !== calleeId) {
        return reply(409, { error: 'call_exists' });
      }
      // A retry: answer with the stored ring result and never ring again.
      if (existing.ring === null) {
        if (this.ringing) await this.ringing;
        else await this.recordRing('failed', 'interrupted'); // this object restarted mid-ring
      }
      return reply(200, ringResult(this.kv.get('call') ?? existing));
    }

    const call = {
      callId,
      callerId,
      calleeId,
      callerName,
      calleeName,
      state: 'ringing',
      delivered: false,
      offer: { sdp, rev: 1 },
      answer: null,
      endedBy: null,
      createdAt: Date.now(),
      acceptedAt: null,
      endedAt: null,
      ring: null,
      ringReason: null,
    };
    this.kv.put('call', call);
    if (calleeToken) this.kv.put('pushToken', calleeToken);
    // Set this.ringing before anything awaits, so a retry that arrives meanwhile waits.
    const ringing = this.ring(call, calleeToken);
    this.ringing = ringing;
    try {
      await ringing;
    } finally {
      if (this.ringing === ringing) this.ringing = null;
    }
    return reply(200, ringResult(this.kv.get('call') ?? call));
  }

  async ring(call, token) {
    await this.ctx.storage.setAlarm(call.createdAt + RING_TIMEOUT_MS);
    if (!token) return this.recordRing('unreachable', null);
    const result = await sendFcm(this.env, ringMessage(call, token), { retry: true });
    if (result.ok) return this.recordRing('sent', null);
    if (result.kind === 'token') {
      // FCM says the token is dead: forget it here and in the Directory.
      if (this.kv.get('pushToken') === token) this.kv.delete('pushToken');
      try {
        await directoryStub(this.env).clearPushToken(call.calleeId, token);
      } catch (err) {
        console.warn(`could not clear a dead push token: ${describe(err)}`);
      }
      return this.recordRing('unreachable', null);
    }
    const reason = result.kind === 'sender_mismatch' ? 'sender_mismatch' : result.code;
    console.warn(`ring push failed: ${reason}`);
    return this.recordRing('failed', reason);
  }

  // Stores the ring result. If the callee can't be rung, the call is cancelled by the server.
  async recordRing(ring, reason) {
    const call = this.kv.get('call');
    if (!call) return;
    call.ring = ring;
    call.ringReason = reason;
    if (ring !== 'sent' && call.state === 'ringing') {
      await this.finish(call, 'cancelled', 'server', false);
    } else {
      this.kv.put('call', call);
      if (!FINAL_STATES.has(call.state)) this.broadcast(call); // the view now carries the ring result
    }
  }

  // RPC for GET /v1/calls/{id}.
  view(uid) {
    const call = this.kv.get('call');
    if (!call) return reply(404, { error: 'no_such_call' });
    if (!roleOf(call, uid)) return reply(403, { error: 'not_a_party' });
    return reply(200, { call: callView(call) });
  }

  // RPC for POST /v1/calls/{id}.
  async action(uid, input) {
    const call = this.kv.get('call');
    if (!call) return reply(404, { error: 'no_such_call' });
    const role = roleOf(call, uid);
    if (!role) return reply(403, { error: 'not_a_party' });
    const type = input?.type;
    const allowed = typeof type === 'string' && Object.hasOwn(PARTY, type) ? PARTY[type] : null;
    if (!allowed) return reply(400, { error: 'bad_request' });
    if (allowed !== 'either' && allowed !== role) return reply(403, { error: 'wrong_party' });

    switch (type) {
      case 'accept': {
        const answer = sdpField(input.answer ?? input);
        if (!answer) return reply(400, { error: 'bad_request' });
        if (call.state === 'accepted' && sameSdp(call.answer, answer)) return unchanged(call); // a retry
        if (call.state !== 'ringing') return reply(409, { error: 'not_ringing', state: call.state });
        if (answer.rev !== call.offer.rev) return reply(409, { error: 'stale_rev' });
        call.state = 'accepted';
        call.answer = answer;
        call.acceptedAt = Date.now();
        this.kv.put('call', call);
        await this.ctx.storage.setAlarm(call.acceptedAt + MAX_CALL_MS);
        this.broadcast(call);
        return changed(call);
      }
      case 'decline':
      case 'busy':
        if (call.state !== 'ringing') return unchanged(call);
        await this.finish(call, type === 'decline' ? 'declined' : 'busy', uid, false);
        return changed(call);
      case 'cancel':
        if (call.state !== 'ringing') return unchanged(call);
        await this.finish(call, 'cancelled', uid, true);
        return changed(call);
      case 'missed':
        if (call.state !== 'ringing') return unchanged(call);
        await this.finish(call, 'missed', uid, role === 'caller');
        return changed(call);
      case 'end':
        if (call.state === 'ringing') {
          if (role === 'caller') await this.finish(call, 'cancelled', uid, true);
          else await this.finish(call, 'declined', uid, false);
          return changed(call);
        }
        if (call.state === 'accepted') {
          await this.finish(call, 'ended', uid, false);
          return changed(call);
        }
        return unchanged(call);
      case 'offer': {
        // A new offer from the caller, for an ICE restart.
        const offer = sdpField(input.offer ?? input);
        if (!offer) return reply(400, { error: 'bad_request' });
        if (call.state !== 'accepted') return reply(409, { error: 'not_accepted', state: call.state });
        if (sameSdp(call.offer, offer)) return unchanged(call); // a retry
        if (offer.rev <= call.offer.rev) return reply(409, { error: 'stale_rev' });
        call.offer = offer;
        this.kv.put('call', call);
        this.broadcast(call);
        return changed(call);
      }
      case 'answer': {
        const answer = sdpField(input.answer ?? input);
        if (!answer) return reply(400, { error: 'bad_request' });
        if (call.state !== 'accepted') return reply(409, { error: 'not_accepted', state: call.state });
        if (answer.rev !== call.offer.rev) return reply(409, { error: 'stale_rev' });
        if (sameSdp(call.answer, answer)) return unchanged(call); // a retry
        call.answer = answer;
        this.kv.put('call', call);
        this.broadcast(call);
        return changed(call);
      }
      case 'candidates':
        return this.addCandidates(call, uid, role, input.list);
    }
    return reply(400, { error: 'bad_request' });
  }

  addCandidates(call, uid, role, list) {
    if (!Array.isArray(list) || list.length === 0 || list.length > MAX_BATCH) {
      return reply(400, { error: 'bad_request' });
    }
    const incoming = [];
    for (const item of list) {
      const candidate = candidateField(item);
      if (!candidate) return reply(400, { error: 'bad_request' });
      incoming.push(candidate);
    }
    if (FINAL_STATES.has(call.state)) return unchanged(call);

    const stored = this.kv.get('cands') ?? [];
    const sent = new Set(stored.filter((c) => c.from === uid).map((c) => c.candidate));
    const added = [];
    for (const c of incoming) {
      if (stored.length >= MAX_CANDIDATES) break;
      if (sent.has(c.candidate)) continue;
      sent.add(c.candidate);
      const entry = { seq: stored.length + 1, from: uid, ...c };
      stored.push(entry);
      added.push(entry);
    }
    if (added.length === 0) return unchanged(call);
    this.kv.put('cands', stored);

    const other = role === 'caller' ? call.calleeId : call.callerId;
    const messages = added.map(candidateMessage);
    for (const ws of this.ctx.getWebSockets(other)) {
      for (const message of messages) send(ws, message);
    }
    return changed(call);
  }

  // GET /v1/calls/{id}/ws, forwarded by the Worker with the caller's uid in UID_HEADER.
  async fetch(request) {
    const uid = request.headers.get(UID_HEADER) || '';
    const call = this.kv.get('call');
    if (!call) return json(404, { error: 'no_such_call' });
    if (!roleOf(call, uid)) return json(403, { error: 'not_a_party' });
    if ((request.headers.get('Upgrade') || '').toLowerCase() !== 'websocket') {
      return json(426, { error: 'upgrade_required' });
    }
    const after = afterParam(new URL(request.url).searchParams.get('after'));

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server, [uid]);

    if (FINAL_STATES.has(call.state)) {
      send(server, stateMessage(call));
      server.close(1000, 'call over');
      return new Response(null, { status: 101, webSocket: client });
    }

    // The callee's phone is online: the caller can show "ringing" instead of "calling".
    const deliveredNow = uid === call.calleeId && call.state === 'ringing' && !call.delivered;
    if (deliveredNow) {
      call.delivered = true;
      this.kv.put('call', call);
    }
    send(server, stateMessage(call));
    for (const c of this.kv.get('cands') ?? []) {
      if (c.from !== uid && c.seq > after) send(server, candidateMessage(c));
    }
    if (deliveredNow) this.broadcast(call, server);
    return new Response(null, { status: 101, webSocket: client });
  }

  webSocketMessage() {
    // The phones only send "ping", which the auto-response answers. Anything else is ignored.
  }

  webSocketClose(ws, code) {
    // The runtime completes the close handshake on current compatibility dates; this is
    // only needed (and otherwise ignored) on older ones.
    if (code >= 1000 && code < 5000 && ![1004, 1005, 1006, 1015].includes(code)) {
      try {
        ws.close(code, 'bye');
      } catch {
        // already closed
      }
    }
  }

  webSocketError() {}

  async alarm() {
    const call = this.kv.get('call');
    if (!call) {
      await this.ctx.storage.deleteAll();
      return;
    }
    const now = Date.now();
    let due;
    if (FINAL_STATES.has(call.state)) due = (call.endedAt ?? now) + CLEANUP_MS;
    else if (call.state === 'ringing') due = call.createdAt + RING_TIMEOUT_MS;
    else due = (call.acceptedAt ?? now) + MAX_CALL_MS;

    if (now < due) {
      await this.ctx.storage.setAlarm(due); // woke up early: sleep again
      return;
    }
    if (FINAL_STATES.has(call.state)) {
      for (const ws of this.ctx.getWebSockets()) close(ws);
      await this.ctx.storage.deleteAll(); // also removes the alarm
    } else if (call.state === 'ringing') {
      await this.finish(call, 'missed', 'server', true, true);
    } else {
      await this.finish(call, 'ended', 'server', false);
    }
  }

  // Moves the call to a final state: persist, broadcast, close the sockets, schedule cleanup,
  // and send the callee a cancel push if asked to.
  async finish(call, state, endedBy, cancelPush, waitForPush = false) {
    call.state = state;
    call.endedBy = endedBy;
    call.endedAt = Date.now();
    this.kv.put('call', call);
    await this.ctx.storage.setAlarm(call.endedAt + CLEANUP_MS);
    this.broadcast(call);
    for (const ws of this.ctx.getWebSockets()) close(ws);
    if (cancelPush) {
      const pushed = this.sendCancel(call);
      if (waitForPush) await pushed;
      else this.ctx.waitUntil(pushed);
    }
  }

  async sendCancel(call) {
    const token = this.kv.get('pushToken');
    if (!token) return;
    try {
      const result = await sendFcm(this.env, cancelMessage(call, token), { retry: true });
      if (!result.ok) console.warn(`cancel push failed: ${result.code}`);
    } catch (err) {
      console.warn(`cancel push failed: ${describe(err)}`);
    }
  }

  broadcast(call, except) {
    const message = stateMessage(call);
    for (const ws of this.ctx.getWebSockets()) {
      if (ws !== except) send(ws, message);
    }
  }
}

// What the phones see of a call. Never the push token.
export function callView(call) {
  return {
    callId: call.callId,
    callerId: call.callerId,
    calleeId: call.calleeId,
    callerName: call.callerName,
    calleeName: call.calleeName,
    state: call.state,
    delivered: call.delivered,
    offer: call.offer ? { sdp: call.offer.sdp, rev: call.offer.rev } : null,
    answer: call.answer ? { sdp: call.answer.sdp, rev: call.answer.rev } : null,
    endedBy: call.endedBy,
    createdAt: call.createdAt,
    ring: call.ring,
  };
}

function ringResult(call) {
  const body = { callId: call.callId, ring: call.ring };
  if (call.ring === 'failed' && call.ringReason) body.reason = call.ringReason;
  return body;
}

function roleOf(call, uid) {
  if (uid === call.callerId) return 'caller';
  if (uid === call.calleeId) return 'callee';
  return null;
}

function changed(call) {
  return reply(200, { ok: true, changed: true, state: call.state });
}

function unchanged(call) {
  return reply(200, { ok: true, changed: false, state: call.state });
}

// { sdp, rev } with a non-empty sdp of at most MAX_SDP characters and a whole rev >= 1.
function sdpField(value) {
  if (!value || typeof value !== 'object') return null;
  const { sdp, rev } = value;
  if (typeof sdp !== 'string' || sdp.length === 0 || sdp.length > MAX_SDP) return null;
  if (!Number.isSafeInteger(rev) || rev < 1) return null;
  return { sdp, rev };
}

function sameSdp(a, b) {
  return Boolean(a && b && a.rev === b.rev && a.sdp === b.sdp);
}

function candidateField(value) {
  if (!value || typeof value !== 'object') return null;
  const { candidate, sdpMid, sdpMLineIndex } = value;
  if (typeof candidate !== 'string' || candidate.length > 4096) return null;
  if (typeof sdpMid !== 'string' || sdpMid.length > 64) return null;
  if (!Number.isSafeInteger(sdpMLineIndex) || sdpMLineIndex < 0) return null;
  return { candidate, sdpMid, sdpMLineIndex };
}

function afterParam(value) {
  const n = Number(value);
  return value && Number.isSafeInteger(n) && n > 0 ? n : 0;
}

function stateMessage(call) {
  return JSON.stringify({ t: 'state', call: callView(call) });
}

function candidateMessage(c) {
  return JSON.stringify({
    t: 'candidate',
    seq: c.seq,
    candidate: c.candidate,
    sdpMid: c.sdpMid,
    sdpMLineIndex: c.sdpMLineIndex,
  });
}

function send(ws, message) {
  try {
    ws.send(message);
  } catch {
    // closing or gone; the phone catches up with ?after= when it reconnects
  }
}

function close(ws) {
  try {
    ws.close(1000, 'call over');
  } catch {
    // already closed
  }
}
