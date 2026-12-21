// Stand-in for the "cloudflare:workers" module when the sources run under plain Node.
export class DurableObject {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.env = env;
  }
}
