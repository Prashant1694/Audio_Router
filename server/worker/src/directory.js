// The Directory: one Durable Object (idFromName("directory")) holding every user in SQLite.
// The Worker reaches it over RPC. Each method runs without awaiting, so it is atomic.
//
// People only see, call and message their contacts. Two people become contacts when one of
// them enters (or scans) the other's friend code; it works both ways at once.

import { DurableObject } from 'cloudflare:workers';
import { randomCode, timingSafeEqual } from './util.js';

export const MAX_USERS = 500;
export const MAX_CONTACTS = 500;
const SEEN_EVERY_MS = 5 * 60 * 1000; // refresh seen_at on sign-in at most this often
export const STATUS_FRESH_MS = 8 * 60 * 60 * 1000; // "riding" older than this is shown as nothing
export const STATUSES = new Set(['riding']);
// When contacts were introduced, everyone already signed up became contacts of each other,
// so existing groups kept working. Only for small servers (rows written are capped per day).
const MIGRATE_ALL_CONTACTS_MAX = 60;
const SCHEMA = 2;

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
    this.sql.exec('CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)');
    ctx.storage.transactionSync(() => this.migrate());
  }

  migrate() {
    const row = this.sql.exec("SELECT value FROM meta WHERE key = 'schema'").toArray()[0];
    const version = row ? Number(row.value) : 1;
    if (version >= SCHEMA) return;
    const columns = new Set(this.sql.exec('PRAGMA table_info(users)').toArray().map((c) => c.name));
    for (const [name, type] of [
      ['code', 'TEXT'],
      ['pubkey', 'TEXT'],
      ['status', 'TEXT'],
      ['status_at', 'INTEGER'],
    ]) {
      if (!columns.has(name)) this.sql.exec(`ALTER TABLE users ADD COLUMN ${name} ${type}`);
    }
    this.sql.exec('CREATE UNIQUE INDEX IF NOT EXISTS users_code ON users(code)');
    this.sql.exec(`CREATE TABLE IF NOT EXISTS contacts (
      owner TEXT NOT NULL,
      contact TEXT NOT NULL,
      added_at INTEGER NOT NULL,
      PRIMARY KEY (owner, contact)
    ) WITHOUT ROWID`);

    const users = this.sql.exec('SELECT uid FROM users WHERE code IS NULL').toArray();
    for (const { uid } of users) this.sql.exec('UPDATE users SET code = ? WHERE uid = ?', this.freeCode(), uid);
    const count = this.sql.exec('SELECT COUNT(*) AS n FROM users').one().n;
    if (count > 1 && count <= MIGRATE_ALL_CONTACTS_MAX) {
      this.sql.exec(
        'INSERT OR IGNORE INTO contacts (owner, contact, added_at) SELECT a.uid, b.uid, ? FROM users a, users b WHERE a.uid != b.uid',
        Date.now(),
      );
    }
    this.sql.exec("INSERT OR REPLACE INTO meta (key, value) VALUES ('schema', ?)", String(SCHEMA));
  }

  // Adds a user. Answers { ok: true, code } or { error: 'directory_full' | 'uid_taken' }.
  register(uid, name, secretHash, pushToken, pubkey) {
    const count = this.sql.exec('SELECT COUNT(*) AS n FROM users').one().n;
    if (count >= MAX_USERS) return { error: 'directory_full' };
    if (this.sql.exec('SELECT uid FROM users WHERE uid = ?', uid).toArray().length > 0) {
      return { error: 'uid_taken' };
    }
    const now = Date.now();
    const code = this.freeCode();
    this.sql.exec(
      `INSERT INTO users (uid, name, secret_hash, fcm_token, created_at, updated_at, seen_at, code, pubkey)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      uid,
      name,
      secretHash,
      pushToken || null,
      now,
      now,
      now,
      code,
      pubkey || null,
    );
    return { ok: true, code };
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

  // Changes the given fields ({ name?, pushToken?, pubkey?, status? }; status '' clears it) and
  // always refreshes seen_at. Answers { uid, name, code } or null if the user doesn't exist.
  updateMe(uid, changes) {
    const row = this.sql.exec('SELECT name, fcm_token, pubkey, status, status_at, code FROM users WHERE uid = ?', uid).toArray()[0];
    if (!row) return null;
    const now = Date.now();
    const next = {
      name: typeof changes?.name === 'string' ? changes.name : row.name,
      token: typeof changes?.pushToken === 'string' ? changes.pushToken : row.fcm_token,
      pubkey: typeof changes?.pubkey === 'string' ? changes.pubkey : row.pubkey,
      status: row.status,
      statusAt: row.status_at,
    };
    if (typeof changes?.status === 'string') {
      next.status = changes.status || null;
      next.statusAt = changes.status ? now : null;
    }
    const changed =
      next.name !== row.name ||
      next.token !== row.fcm_token ||
      next.pubkey !== row.pubkey ||
      next.status !== row.status ||
      next.statusAt !== row.status_at;
    if (changed) {
      this.sql.exec(
        'UPDATE users SET name = ?, fcm_token = ?, pubkey = ?, status = ?, status_at = ?, updated_at = ?, seen_at = ? WHERE uid = ?',
        next.name,
        next.token,
        next.pubkey,
        next.status,
        next.statusAt,
        now,
        now,
        uid,
      );
    } else {
      this.sql.exec('UPDATE users SET seen_at = ? WHERE uid = ?', now, uid);
    }
    return { uid, name: next.name, code: row.code };
  }

  // A new friend code; the old one stops working. Answers { code } or null.
  newCode(uid) {
    if (this.sql.exec('SELECT uid FROM users WHERE uid = ?', uid).toArray().length === 0) return null;
    const code = this.freeCode();
    this.sql.exec('UPDATE users SET code = ?, updated_at = ? WHERE uid = ?', code, Date.now(), uid);
    return { code };
  }

  // Your contacts, sorted by name (case-insensitive), and your own friend code. No tokens, no hashes.
  people(uid) {
    const me = this.sql.exec('SELECT code FROM users WHERE uid = ?', uid).toArray()[0];
    const rows = this.sql
      .exec(
        `SELECT u.uid, u.name, u.seen_at, u.pubkey, u.status, u.status_at
         FROM contacts c JOIN users u ON u.uid = c.contact WHERE c.owner = ?`,
        uid,
      )
      .toArray();
    const people = rows.map(personView);
    people.sort((a, b) => byName.compare(a.name, b.name) || compare(a.name, b.name) || compare(a.uid, b.uid));
    return { people, code: me?.code ?? null };
  }

  // Makes uid and the owner of code contacts of each other.
  // Answers { person, added, me: { name }, token } or { error: 'unknown_code' | 'self' | 'too_many' }.
  // token: the other person's push token, to tell them (never sent to the phone).
  addContact(uid, code) {
    const me = this.sql.exec('SELECT uid, name FROM users WHERE uid = ?', uid).toArray()[0];
    if (!me) return { error: 'unknown_user' };
    const other = this.sql
      .exec('SELECT uid, name, seen_at, pubkey, status, status_at, fcm_token FROM users WHERE code = ?', code)
      .toArray()[0];
    if (!other) return { error: 'unknown_code' };
    if (other.uid === uid) return { error: 'self' };
    const already = this.isContact(uid, other.uid);
    if (!already) {
      const mine = this.sql.exec('SELECT COUNT(*) AS n FROM contacts WHERE owner = ?', uid).one().n;
      const theirs = this.sql.exec('SELECT COUNT(*) AS n FROM contacts WHERE owner = ?', other.uid).one().n;
      if (mine >= MAX_CONTACTS || theirs >= MAX_CONTACTS) return { error: 'too_many' };
      const now = Date.now();
      this.sql.exec('INSERT OR IGNORE INTO contacts (owner, contact, added_at) VALUES (?, ?, ?)', uid, other.uid, now);
      this.sql.exec('INSERT OR IGNORE INTO contacts (owner, contact, added_at) VALUES (?, ?, ?)', other.uid, uid, now);
    }
    return { person: personView(other), added: !already, me: { uid, name: me.name }, token: other.fcm_token || null };
  }

  // Ends the contact both ways. Answers { ok: true, removed }.
  removeContact(uid, other) {
    const removed = this.isContact(uid, other);
    this.sql.exec('DELETE FROM contacts WHERE (owner = ? AND contact = ?) OR (owner = ? AND contact = ?)', uid, other, other, uid);
    return { ok: true, removed };
  }

  isContact(a, b) {
    return this.sql.exec('SELECT 1 AS x FROM contacts WHERE owner = ? AND contact = ?', a, b).toArray().length > 0;
  }

  // What the Call object needs to start a call: both names and the callee's push token.
  // Answers null if either user doesn't exist, { error: 'not_contact' } if they aren't contacts.
  callParties(callerId, calleeId) {
    const rows = this.sql
      .exec('SELECT uid, name, fcm_token FROM users WHERE uid IN (?, ?)', callerId, calleeId)
      .toArray();
    const caller = rows.find((r) => r.uid === callerId);
    const callee = rows.find((r) => r.uid === calleeId);
    if (!caller || !callee) return null;
    if (!this.isContact(callerId, calleeId)) return { error: 'not_contact' };
    return { callerName: caller.name, calleeName: callee.name, calleeToken: callee.fcm_token || null };
  }

  // Who a message from sender to recipient goes to. Answers { senderName, token } (token may be
  // null), null if the recipient doesn't exist, or { error: 'not_contact' }.
  messageTarget(senderId, recipientId) {
    const rows = this.sql
      .exec('SELECT uid, name, fcm_token FROM users WHERE uid IN (?, ?)', senderId, recipientId)
      .toArray();
    const sender = rows.find((r) => r.uid === senderId);
    const recipient = rows.find((r) => r.uid === recipientId);
    if (!sender || !recipient) return null;
    if (!this.isContact(senderId, recipientId)) return { error: 'not_contact' };
    return { senderName: sender.name, token: recipient.fcm_token || null };
  }

  // For group calls and rides: your name, and the given uids that are your contacts, with
  // their names and push tokens. Others are left out.
  roomTargets(uid, uids) {
    const me = this.sql.exec('SELECT name FROM users WHERE uid = ?', uid).toArray()[0];
    if (!me) return null;
    const targets = [];
    for (const other of new Set(uids)) {
      if (other === uid || !this.isContact(uid, other)) continue;
      const row = this.sql.exec('SELECT uid, name, fcm_token FROM users WHERE uid = ?', other).toArray()[0];
      if (row) targets.push({ uid: row.uid, name: row.name, token: row.fcm_token || null });
    }
    return { me: { uid, name: me.name }, targets };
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

  freeCode() {
    for (let attempt = 0; attempt < 20; attempt++) {
      const code = randomCode();
      if (this.sql.exec('SELECT uid FROM users WHERE code = ?', code).toArray().length === 0) return code;
    }
    throw new Error('no free friend code');
  }
}

// What a phone sees of one of its contacts.
function personView(row) {
  const fresh = row.status && row.status_at && Date.now() - row.status_at < STATUS_FRESH_MS;
  return {
    uid: row.uid,
    name: row.name,
    seenAt: row.seen_at,
    key: row.pubkey || null,
    status: fresh ? row.status : null,
    statusAt: fresh ? row.status_at : null,
  };
}

function compare(a, b) {
  return a < b ? -1 : a > b ? 1 : 0;
}
