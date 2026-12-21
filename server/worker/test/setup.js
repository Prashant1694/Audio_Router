// Lets the Worker sources run under plain Node for the unit tests:
//   - "cloudflare:workers" resolves to a small stub,
//   - WebSocketPair / WebSocketRequestResponsePair exist,
//   - Response accepts status 101 with a webSocket, as in workerd.
// Imported before the sources (helpers.js loads them with a dynamic import afterwards).

import { registerHooks } from 'node:module';
import { FakeSocket } from './fakes.js';

const STUB_URL = new URL('./cloudflare-workers-stub.js', import.meta.url).href;

registerHooks({
  resolve(specifier, context, nextResolve) {
    if (specifier === 'cloudflare:workers') return { url: STUB_URL, format: 'module', shortCircuit: true };
    return nextResolve(specifier, context);
  },
});

globalThis.WebSocketRequestResponsePair ??= class WebSocketRequestResponsePair {
  constructor(request, response) {
    this.request = request;
    this.response = response;
  }
};

globalThis.WebSocketPair ??= class WebSocketPair {
  constructor() {
    this[0] = new FakeSocket();
    this[1] = new FakeSocket();
  }
};

if (!globalThis.Response.isWorkerResponse) {
  const BaseResponse = globalThis.Response;
  // undici reads `status` while the base constructor runs, so keep the extras in a WeakMap
  // (private fields don't exist yet at that point).
  const upgrades = new WeakMap();
  globalThis.Response = class Response extends BaseResponse {
    static isWorkerResponse = true;
    constructor(body, init) {
      if (init?.status === 101) {
        super(null, { ...init, status: 200 });
        upgrades.set(this, init.webSocket ?? null);
      } else {
        super(body, init);
      }
    }
    get status() {
      return upgrades.has(this) ? 101 : super.status;
    }
    get ok() {
      return upgrades.has(this) ? false : super.ok;
    }
    get webSocket() {
      return upgrades.get(this) ?? null;
    }
  };
}
