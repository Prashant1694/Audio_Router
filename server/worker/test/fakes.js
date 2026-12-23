// In-memory stand-ins for the Durable Object runtime, enough to run the Worker and both
// Durable Object classes under plain Node (node:sqlite backs ctx.storage.sql).

import { DatabaseSync } from 'node:sqlite';

export class FakeSocket {
  constructor() {
    this.sent = [];
    this.tags = [];
    this.closeCode = null;
    this.closeReason = null;
  }
  send(message) {
    if (this.closeCode !== null) throw new TypeError('WebSocket is closed');
    this.sent.push(message);
  }
  close(code, reason) {
    if (this.closeCode === null) {
      this.closeCode = code ?? 1005;
      this.closeReason = reason ?? '';
    }
  }
  messages() {
    return this.sent.map((m) => JSON.parse(m));
  }
}

class FakeSql {
  constructor() {
    this.db = new DatabaseSync(':memory:');
  }
  exec(query, ...values) {
    // Durable Objects bind BLOBs as ArrayBuffer; node:sqlite wants a typed array.
    const bindings = values.map((v) => (v instanceof ArrayBuffer ? new Uint8Array(v) : v));
    const statement = this.db.prepare(query);
    let rows = [];
    if (statement.columns().length > 0) rows = statement.all(...bindings).map((row) => ({ ...row }));
    else statement.run(...bindings);
    return {
      toArray: () => rows,
      one: () => {
        if (rows.length !== 1) throw new Error(`Expected exactly one result from SQL query, got ${rows.length}`);
        return rows[0];
      },
      [Symbol.iterator]: () => rows[Symbol.iterator](),
    };
  }
}

class FakeKV {
  constructor() {
    this.map = new Map();
  }
  get(key) {
    return this.map.has(key) ? structuredClone(this.map.get(key)) : undefined;
  }
  put(key, value) {
    this.map.set(key, structuredClone(value));
  }
  delete(key) {
    return this.map.delete(key);
  }
  *list() {
    for (const key of [...this.map.keys()].sort()) yield [key, this.get(key)];
  }
}

class FakeStorage {
  constructor() {
    this.kv = new FakeKV();
    this.sqlStore = null;
    this.alarm = null;
    this.deleted = 0;
  }
  get sql() {
    this.sqlStore ??= new FakeSql();
    return this.sqlStore;
  }
  async setAlarm(time) {
    this.alarm = Number(time);
  }
  async getAlarm() {
    return this.alarm;
  }
  async deleteAlarm() {
    this.alarm = null;
  }
  transactionSync(fn) {
    return fn();
  }
  async deleteAll() {
    this.kv.map.clear(); // in place: the objects keep a reference to ctx.storage.kv
    if (this.sqlStore) this.sqlStore.db = new DatabaseSync(':memory:');
    this.alarm = null; // compatibility dates from 2026-02-24 delete the alarm too
    this.deleted++;
  }
}

export class FakeCtx {
  constructor() {
    this.storage = new FakeStorage();
    this.sockets = [];
    this.autoResponse = null;
    this.waits = [];
  }
  acceptWebSocket(ws, tags = []) {
    ws.tags = tags;
    this.sockets.push(ws);
  }
  getWebSockets(tag) {
    return this.sockets.filter((ws) => ws.closeCode === null && (tag === undefined || ws.tags.includes(tag)));
  }
  setWebSocketAutoResponse(pair) {
    this.autoResponse = pair;
  }
  waitUntil(promise) {
    this.waits.push(Promise.resolve(promise));
  }
  async drain() {
    while (this.waits.length > 0) await this.waits.shift();
  }
}

// A Durable Object namespace. get() answers an RPC-like stub: arguments and results are
// structured-cloned and every method returns a promise, as over real RPC.
export function namespace(Class, env) {
  const instances = new Map();
  return {
    instances,
    idFromName(name) {
      return String(name);
    },
    get(id) {
      let instance = instances.get(id);
      if (!instance) {
        instance = new Class(new FakeCtx(), env);
        instances.set(id, instance);
      }
      return rpcStub(instance);
    },
  };
}

function rpcStub(instance) {
  return new Proxy(
    {},
    {
      get(_, prop) {
        if (prop === 'then') return undefined;
        if (prop === 'fetch') return async (request) => instance.fetch(request);
        const method = instance[prop];
        if (typeof method !== 'function') return undefined;
        return async (...args) => structuredClone(await method.apply(instance, structuredClone(args)));
      },
    },
  );
}
