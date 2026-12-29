import { createNativePushService } from "./modules/native-push/service.mjs";
import { registerApiRoutes } from "./routes.mjs";
import metadata from "../package.json" with { type: "json" };
import { createCallsService } from "./modules/calls/service.mjs";
import { trustedProxies } from "./platform/trusted-proxies.mjs";
import { createLoginLimit } from "./modules/auth/login-limit.mjs";
import { createPushService } from "./modules/push/service.mjs";
import Fastify from "fastify";
import { resolve, join } from "node:path";
import { accessSync } from "node:fs";
import { openStore } from "./platform/store.mjs";
import { configureHttp } from "./platform/http.mjs";
import { createRateLimit } from "./platform/rate-limit.mjs";
import { createAuthService } from "./modules/auth/service.mjs";
import { createSessionPolicy } from "./modules/auth/http-policy.mjs";
import { createDeviceService } from "./modules/devices/service.mjs";
import { createInboxService } from "./modules/inbox/service.mjs";

import { createSimService } from "./modules/sims/service.mjs";

import { createCommandService } from "./modules/commands/service.mjs";

// Composition root: lifecycle and wiring only. Business modules do not import this file.
export function createApp({
  database = ":memory:",
  origin = "https://localhost",
  insecureLocal = false,
  insecureHttp = false,
  webRoot,
  trustedProxyAddresses = "",
  now = Date.now,
  pushSender,
  nativeSenders,
} = {}) {
  const url = new URL(origin);
  if (url.origin !== origin || url.username || url.password)
    throw new Error("PUBLIC_ORIGIN must be an origin without a trailing slash");
  if (
    url.protocol !== "https:" &&
    !(
      url.protocol === "http:" &&
      (insecureHttp ||
        (insecureLocal && ["localhost", "127.0.0.1", "[::1]"].includes(url.hostname)))
    )
  ) {
    throw new Error("HTTPS is required unless HTTP development is explicitly enabled");
  }
  const staticRoot = webRoot ? resolve(webRoot) : null;
  if (staticRoot) accessSync(join(staticRoot, "index.html"));
  const proxyTrust = trustedProxies(trustedProxyAddresses);
  const db = openStore(database);
  const app = Fastify({
    logger: false,
    bodyLimit: 128 * 1024,
    trustProxy: proxyTrust,
    ajv: { customOptions: { coerceTypes: false, removeAdditional: false } },
  });
  app.decorate("store", db);

  configureHttp(app, staticRoot);
  const auth = createAuthService(db, now);
  const nativePush = createNativePushService(db, now, nativeSenders);
  const push = createPushService(db, now, origin, pushSender, nativePush);
  const rate = createRateLimit(db, now);
  const commands = createCommandService(db, now);
  const dependencies = {
    loginLimit: createLoginLimit(db, now, rate),
    push,
    nativePush,
    auth,
    sessions: createSessionPolicy(auth, origin),
    rate,
    devices: createDeviceService(db, now, origin, commands.deviceRevoked),
    calls: createCallsService(db, now, push.enqueueCall, nativePush.dismiss),
    inbox: createInboxService(db, now, push.enqueueMessage, nativePush.dismiss),
    sims: createSimService(db, now, commands.inventoryChanged),
    commands,
  };
  let expiryTimer, pushTimer;
  app.addHook("onReady", async () => {
    dependencies.commands.expire();
    expiryTimer = setInterval(() => dependencies.commands.expire(), 30000);
    expiryTimer.unref();
    pushTimer = setInterval(() => {
      void push.drain().catch(() => app.log.error("Push queue processing failed"));
      void nativePush.drain().catch(() => app.log.error("Native push queue processing failed"));
    }, 5000);
    pushTimer.unref();
  });
  app.addHook("onClose", async () => {
    clearInterval(expiryTimer);
    clearInterval(pushTimer);
    await Promise.all([push.stop(), nativePush.stop()]);
    db.close();
  });
  registerApiRoutes(app, dependencies);
  app.get("/healthz", async () => {
    db.prepare("SELECT 1").get();
    return { status: "ok" };
  });
  app.get("/.well-known/sim-gateway", async () => ({
    name: "SIMLink",
    apiVersion: 1,
    serverVersion: metadata.version,
    serverId: dependencies.devices.serverId,
    capabilities: [
      "sms.receive",
      "device.heartbeat",
      "device.unpair",
      "sim.inventory",
      "sim.number.v1",
      "sim.history.v1",
      "device.identity",
      "sms.send.v1",
      "calls.receive.v1",
      "push.notifications.status.v1",
      "push.native.v1",
    ],
  }));
  return app;
}
