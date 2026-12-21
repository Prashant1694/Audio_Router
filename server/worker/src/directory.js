// The Directory: one Durable Object (idFromName("directory")) holding every user in SQLite.
// The Worker reaches it over RPC. Each method runs without awaiting, so it is atomic.

import { DurableObject } from 'cloudflare:workers';
import { timingSafeEqual } from './util.js';

export const MAX_USERS = 500;
const SEEN_EVERY_MS = 5 * 60 * 1000; // refresh seen_at on sign-in at most this often

const byName = new Intl.Collator('en', { sensitivity: 'accent' }); // case-insensitive

export class Directory extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec(`CREATE TABLE IF NOT EXISTS users (
      uid TEXT PRIMARY KEY,
      name TEXT NOT NULL,
      secret_hash TEXT NOT NULL,
      fcm_token TEXT,
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL,
      seen_at INTEGER NOT NULL
    )`);
  }

  // Adds a user. Answers { ok: true } or { error: 'directory_full' | 'uid_taken' }.
  register(uid, name, secretHash, pushToken) {
    const count = this.sql.exec('SELECT COUNT(*) AS n FROM users').one().n;
    if (count >= MAX_USERS) return { error: 'directory_full' };
    if (this.sql.exec('SELECT uid FROM users WHERE uid = ?', uid).toArray().length > 0) {
      return { error: 'uid_taken' };
    }
    const now = Date.now();
    this.sql.exec(
      'INSERT INTO users (uid, name, secret_hash, fcm_token, created_at, updated_at, seen_at) VALUES (?, ?, ?, ?, ?, ?, ?)',
      uid,
      name,
      secretHash,
      pushToken || null,
      now,
      now,
      now,
    );
    return { ok: true };
  }

  // Checks SHA-256(secret) against the stored hash. Answers { uid, name } or null.
  authenticate(uid, secretHash) {
    const row = this.sql.exec('SELECT name, secret_hash, seen_at FROM users WHERE uid = ?', uid).toArray()[0];
    // Compare against a dummy when the user is unknown, so both paths take the same time.
    const valid = timingSafeEqual(row ? row.secret_hash : '0'.repeat(64), secretHash) && Boolean(row);
    if (!valid) return null;
    const now = Date.now();
    if (now - row.seen_at >= SEEN_EVERY_MS) {
      this.sql.exec('UPDATE users SET seen_at = ? WHERE uid = ?', now, uid);
    }
    return { uid, name: row.name };
  }

  // Changes the given fields ({ name?, pushToken? }) and always refreshes seen_at.
  // Answers { uid, name } or null if the user doesn't exist.
  updateMe(uid, changes) {
    const row = this.sql.exec('SELECT name FROM users WHERE uid = ?', uid).toArray()[0];
    if (!row) return null;
    const now = Date.now();
    const name = typeof changes?.name === 'string' ? changes.name : row.name;
    if (typeof changes?.pushToken === 'string') {
      this.sql.exec(
        'UPDATE users SET name = ?, fcm_token = ?, updated_at = ?, seen_at = ? WHERE uid = ?',
        name,
        changes.pushToken,
        now,
        now,
        uid,
      );
    } else if (name !== row.name) {
      this.sql.exec('UPDATE users SET name = ?, updated_at = ?, seen_at = ? WHERE uid = ?', name, now, now, uid);
    } else {
      this.sql.exec('UPDATE users SET seen_at = ? WHERE uid = ?', now, uid);
    }
    return { uid, name };
  }

  // Everyone except the caller, sorted by name (case-insensitive). No tokens, no hashes.
  people(exceptUid) {
    const rows = this.sql.exec('SELECT uid, name, seen_at FROM users WHERE uid != ?', exceptUid).toArray();
    const people = rows.map((r) => ({ uid: r.uid, name: r.name, seenAt: r.seen_at }));
    people.sort((a, b) => byName.compare(a.name, b.name) || compare(a.name, b.name) || compare(a.uid, b.uid));
    return people;
  }

  // What the Call object needs to start a call: both names and the callee's push token.
  // Answers null if either user doesn't exist.
  callParties(callerId, calleeId) {
    const rows = this.sql
      .exec('SELECT uid, name, fcm_token FROM users WHERE uid IN (?, ?)', callerId, calleeId)
      .toArray();
    const caller = rows.find((r) => r.uid === callerId);
    const callee = rows.find((r) => r.uid === calleeId);
    if (!caller || !callee) return null;
    return { callerName: caller.name, calleeName: callee.name, calleeToken: callee.fcm_token || null };
  }

  // Forgets a push token FCM rejected, unless the user has sent a newer one since.
  clearPushToken(uid, token) {
    this.sql.exec(
      'UPDATE users SET fcm_token = NULL, updated_at = ? WHERE uid = ? AND fcm_token = ?',
      Date.now(),
      uid,
      token,
    );
  }
}

function compare(a, b) {
  return a < b ? -1 : a > b ? 1 : 0;
}
