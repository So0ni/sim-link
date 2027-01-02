import { createNativePushService } from "./modules/native-push/service.mjs";
import { trustedProxies } from "./platform/trusted-proxies.mjs";
import { createPushService } from "./modules/push/service.mjs";
import Fastify from "fastify";
import { resolve, join } from "node:path";
import { accessSync } from "node:fs";
import { openStore } from "./platform/store.mjs";
import { configureHttp } from "./platform/http.mjs";
import { sendNotification } from "./modules/push/transport.mjs";
import { createCore, registerRoutes } from "./core.mjs";

// Composition root: lifecycle and wiring only. Business modules do not import this file.
export function createApp({
  database = ":memory:",
  origin = "https://localhost",
  insecureLocal = false,
  insecureHttp = false,
  webRoot,
  trustedProxyAddresses = "",
  now = Date.now,
  pushSender = sendNotification,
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
  const nativePush = createNativePushService(db, now, nativeSenders);
  const push = createPushService(db, now, origin, pushSender, nativePush);
  const dependencies = createCore({ db, now, origin, push, nativePush });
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
  registerRoutes(app, db, dependencies);
  return app;
}
