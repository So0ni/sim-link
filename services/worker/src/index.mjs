import { DurableObject } from "cloudflare:workers";
import { createCore } from "../../api/src/core.mjs";
import { initializeAdmin } from "../../api/src/modules/auth/credentials.mjs";
import { fail } from "../../api/src/platform/errors.mjs";
import { openDurableStore } from "./storage.mjs";
import { createHandler, errorResponse, privateHeaders } from "./http.mjs";
import { createWorkerPush } from "./push.mjs";
import { handleTransfer, transferPending } from "./transfer.mjs";

const jobRetentionMs = 7 * 86400000;
const transferPath = "/_simlink/transfer";
function validOrigin(url, env) {
  return (
    url.origin === env.PUBLIC_ORIGIN &&
    (url.protocol === "https:" ||
      (url.protocol === "http:" && ["127.0.0.1", "localhost", "[::1]"].includes(url.hostname)))
  );
}

// One object per single-administrator deployment. Neither request headers nor
// user-provided path components can select a different database.
export class SimLinkStore extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.db = openDurableStore(ctx.storage);
    if (env.TRANSFER_MODE || transferPending(this.db)) return;
    ctx.blockConcurrencyWhile(async () => {
      const db = this.db;
      // Bootstrap is one-shot. Removing/changing the secret never resets or
      // replaces an existing local or imported administrator.
      if (!db.prepare("SELECT 1 FROM admin").get()) {
        if (
          !env.ADMIN_PASSWORD ||
          env.ADMIN_PASSWORD.length < 12 ||
          env.ADMIN_PASSWORD.length > 1024
        )
          return;
        await initializeAdmin(db, env.ADMIN_PASSWORD);
      }
      const now = Date.now;
      const origin = env.PUBLIC_ORIGIN;
      this.delivery = createWorkerPush(db, now, origin, env);
      this.core = createCore({ db, now, origin, ...this.delivery });
      this.handle = createHandler(db, this.core);
      this.core.commands.expire();
      await this.schedule();
    });
  }

  // Keep exactly one persistent wake-up for the earliest pending job. Reading
  // an idle inbox never polls providers or starts a recurring timer.
  async schedule() {
    const storage = this.ctx.storage;
    const existing = await storage.getAlarm();
    const command = this.db
      .prepare("SELECT min(expires_at) AS due FROM commands WHERE state='pending'")
      .get().due;
    // Preserve the seven-day retention window even if no future SMS arrives.
    const cleanup = this.db
      .prepare(
        `SELECT min(due) AS due FROM (
      SELECT min(created_at) + ? AS due FROM push_jobs WHERE state != 'pending'
      UNION ALL SELECT min(created_at) + ? FROM native_jobs
      UNION ALL SELECT min(expires_at) FROM sessions WHERE id IN
        (SELECT session_id FROM push_subscriptions UNION SELECT session_id FROM native_subscriptions)
    )`,
      )
      .get(jobRetentionMs + 1, jobRetentionMs + 1).due;
    const deadlines = [command, cleanup, this.delivery.nextAlarm()].filter(Number.isFinite);
    if (!deadlines.length) {
      if (existing !== null) await storage.deleteAlarm();
      return;
    }
    const next = Math.max(Date.now() + 500, Math.min(...deadlines));
    if (existing === null || existing > next) await storage.setAlarm(next);
  }

  async fetch(request) {
    try {
      const url = new URL(request.url);
      if (!validOrigin(url, this.env)) fail(403, "origin_rejected");
      if (url.pathname === transferPath) return await handleTransfer(request, this.env, this.db);
      if (!this.handle) fail(503, "service_unavailable");
      const response = await this.handle(request);
      if (!["GET", "HEAD"].includes(request.method)) await this.schedule();
      return response;
    } catch (error) {
      return errorResponse(error);
    }
  }

  async alarm() {
    if (!this.core) return;
    this.core.commands.expire();
    try {
      await Promise.all([this.delivery.push.drain(), this.delivery.nativePush.drain()]);
    } finally {
      await this.schedule();
    }
  }
}

export default {
  async fetch(request, env) {
    try {
      const url = new URL(request.url);
      if (!env.PUBLIC_ORIGIN) fail(503, "service_unavailable");
      if (!validOrigin(url, env)) fail(403, "origin_rejected");
      const path = url.pathname;
      if (/^\/(api|healthz|\.well-known|_simlink)(\/|$)/.test(path)) {
        if (path === transferPath && !env.TRANSFER_MODE) fail(404, "not_found");
        return await env.SIMLINK.getByName("primary").fetch(request);
      }
      if (!["GET", "HEAD"].includes(request.method)) fail(404, "not_found");
      const index = () => env.ASSETS.fetch(new Request(new URL("/index.html", url), request));
      let asset = await (path === "/" ? index() : env.ASSETS.fetch(request));
      if (
        asset.status === 404 &&
        !path.includes(".") &&
        !path.startsWith("/assets/") &&
        request.headers.get("accept")?.includes("text/html")
      ) {
        asset = await index();
      }
      const response = new Response(asset.body, asset);
      for (const [key, value] of Object.entries(privateHeaders)) response.headers.set(key, value);
      return response;
    } catch (error) {
      return errorResponse(error);
    }
  },
};
