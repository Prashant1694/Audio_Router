// One Durable Object per person (idFromName("inbox:" + uid)): messages and files waiting for
// that person's phone. Store and forward only: the phone fetches what's here, saves it, and
// acknowledges it, which deletes it. Nothing is kept once delivered.
//
// The server can't read any of it: the phones encrypt message bodies and files end to end
// (the body is an opaque string here, the file opaque bytes).
//
// SQLite tables:
//   messages  seq (1, 2, 3, ...), id (chosen by the sender, unique), sender, kind, body, blob, created_at
//   blobs     id, sender, data, size, created_at
// One alarm: expiry of anything not collected within KEEP_MS.

import { DurableObject } from 'cloudflare:workers';

export const KINDS = new Set(['msg', 'rcpt']);
export const MAX_BODY = 8000; // characters
export const MAX_PENDING = 2000;
export const MAX_LIST = 100;
export const MAX_BLOB = 1_500_000; // bytes (SQLite rows can hold up to 2 MB)
export const MAX_BLOB_TOTAL = 64 * 1024 * 1024;
export const KEEP_MS = 30 * 24 * 60 * 60 * 1000;

export class Inbox extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec(`CREATE TABLE IF NOT EXISTS messages (
      seq INTEGER PRIMARY KEY AUTOINCREMENT,
      id TEXT NOT NULL UNIQUE,
      sender TEXT NOT NULL,
      kind TEXT NOT NULL,
      body TEXT NOT NULL,
      blob TEXT,
      created_at INTEGER NOT NULL
    )`);
    this.sql.exec(`CREATE TABLE IF NOT EXISTS blobs (
      id TEXT PRIMARY KEY,
      sender TEXT NOT NULL,
      data BLOB NOT NULL,
      size INTEGER NOT NULL,
      created_at INTEGER NOT NULL
    )`);
  }

  // Stores a message. A repeat of the same id (a retried send) is answered with the first copy.
  // Answers { seq, ts, duplicate } or { error: 'inbox_full' | 'no_such_blob' | 'id_taken' }.
  async deliver({ id, sender, kind, body, blob }) {
    const existing = this.sql.exec('SELECT seq, sender, created_at FROM messages WHERE id = ?', id).toArray()[0];
    if (existing) {
      if (existing.sender !== sender) return { error: 'id_taken' };
      return { seq: existing.seq, ts: existing.created_at, duplicate: true };
    }
    const pending = this.sql.exec('SELECT COUNT(*) AS n FROM messages').one().n;
    if (pending >= MAX_PENDING) return { error: 'inbox_full' };
    if (blob) {
      const file = this.sql.exec('SELECT sender FROM blobs WHERE id = ?', blob).toArray()[0];
      if (!file || file.sender !== sender) return { error: 'no_such_blob' };
    }
    const now = Date.now();
    this.sql.exec(
      'INSERT INTO messages (id, sender, kind, body, blob, created_at) VALUES (?, ?, ?, ?, ?, ?)',
      id,
      sender,
      kind,
      body,
      blob || null,
      now,
    );
    const seq = this.sql.exec('SELECT seq FROM messages WHERE id = ?', id).one().seq;
    await this.ensureAlarm();
    return { seq, ts: now, duplicate: false };
  }

  // The oldest waiting messages. Answers { messages: [...], more }.
  list(limit = MAX_LIST) {
    const n = Math.min(Math.max(1, Number(limit) || MAX_LIST), MAX_LIST);
    const rows = this.sql
      .exec('SELECT seq, id, sender, kind, body, blob, created_at FROM messages ORDER BY seq LIMIT ?', n + 1)
      .toArray();
    const more = rows.length > n;
    return { messages: rows.slice(0, n).map(messageView), more };
  }

  // The phone saved everything up to seq upTo, the messages with the given ids, and the given
  // files: delete them. (Pushes can arrive out of order, so a phone acknowledging what came by
  // push names the ids; upTo is for what it fetched with list(), which is always contiguous.)
  // more: other messages are still waiting here, e.g. because their push got lost.
  ack(upTo, blobs, ids) {
    let messages = 0;
    if (Number.isSafeInteger(upTo) && upTo > 0) {
      messages = this.sql.exec('SELECT COUNT(*) AS n FROM messages WHERE seq <= ?', upTo).one().n;
      this.sql.exec('DELETE FROM messages WHERE seq <= ?', upTo);
    }
    for (const id of Array.isArray(ids) ? ids.slice(0, MAX_LIST) : []) {
      if (typeof id !== 'string') continue;
      messages += this.sql.exec('SELECT COUNT(*) AS n FROM messages WHERE id = ?', id).one().n;
      this.sql.exec('DELETE FROM messages WHERE id = ?', id);
    }
    let files = 0;
    for (const id of Array.isArray(blobs) ? blobs.slice(0, MAX_LIST) : []) {
      if (typeof id !== 'string') continue;
      files += this.sql.exec('SELECT COUNT(*) AS n FROM blobs WHERE id = ?', id).one().n;
      this.sql.exec('DELETE FROM blobs WHERE id = ?', id);
    }
    const more = this.sql.exec('SELECT id FROM messages LIMIT 1').toArray().length > 0;
    return { ok: true, deleted: messages, deletedFiles: files, more };
  }

  // Stores an encrypted file for this inbox's owner. Answers { ok: true } or { error }.
  async putBlob({ id, sender, data }) {
    const bytes = data instanceof ArrayBuffer ? data : data?.buffer;
    const size = bytes?.byteLength ?? 0;
    if (size === 0 || size > MAX_BLOB) return { error: 'bad_size' };
    const total = this.sql.exec('SELECT COALESCE(SUM(size), 0) AS n FROM blobs').one().n;
    if (total + size > MAX_BLOB_TOTAL) return { error: 'inbox_full' };
    this.sql.exec(
      'INSERT INTO blobs (id, sender, data, size, created_at) VALUES (?, ?, ?, ?, ?)',
      id,
      sender,
      bytes,
      size,
      Date.now(),
    );
    await this.ensureAlarm();
    return { ok: true };
  }

  // Answers { data, size, sender } or null.
  getBlob(id) {
    const row = this.sql.exec('SELECT data, size, sender FROM blobs WHERE id = ?', id).toArray()[0];
    if (!row) return null;
    return { data: toArrayBuffer(row.data), size: row.size, sender: row.sender };
  }

  async alarm() {
    const cutoff = Date.now() - KEEP_MS;
    this.sql.exec('DELETE FROM messages WHERE created_at <= ?', cutoff);
    this.sql.exec('DELETE FROM blobs WHERE created_at <= ?', cutoff);
    const left =
      this.sql.exec('SELECT COUNT(*) AS n FROM messages').one().n + this.sql.exec('SELECT COUNT(*) AS n FROM blobs').one().n;
    if (left === 0) {
      await this.ctx.storage.deleteAll(); // an empty inbox costs nothing until it's used again
      return;
    }
    await this.scheduleExpiry();
  }

  async ensureAlarm() {
    if ((await this.ctx.storage.getAlarm()) == null) await this.scheduleExpiry();
  }

  // Wakes up when the oldest message or file expires.
  async scheduleExpiry() {
    const oldest = Math.min(
      this.sql.exec('SELECT COALESCE(MIN(created_at), 0) AS t FROM messages').one().t || Infinity,
      this.sql.exec('SELECT COALESCE(MIN(created_at), 0) AS t FROM blobs').one().t || Infinity,
    );
    const due = Number.isFinite(oldest) ? oldest + KEEP_MS : Date.now() + KEEP_MS;
    await this.ctx.storage.setAlarm(Math.max(due, Date.now() + 60_000));
  }
}

function messageView(row) {
  return {
    seq: row.seq,
    id: row.id,
    from: row.sender,
    kind: row.kind,
    body: row.body,
    blob: row.blob || null,
    ts: row.created_at,
  };
}

function toArrayBuffer(value) {
  if (value instanceof ArrayBuffer) return value;
  if (ArrayBuffer.isView(value)) return value.buffer.slice(value.byteOffset, value.byteOffset + value.byteLength);
  return new ArrayBuffer(0);
}
