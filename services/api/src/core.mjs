import { registerApiRoutes } from "./routes.mjs";
import metadata from "../package.json" with { type: "json" };
import { createCallsService } from "./modules/calls/service.mjs";
import { createLoginLimit } from "./modules/auth/login-limit.mjs";
import { createRateLimit } from "./platform/rate-limit.mjs";
import { createAuthService } from "./modules/auth/service.mjs";
import { createSessionPolicy } from "./modules/auth/http-policy.mjs";
import { createDeviceService } from "./modules/devices/service.mjs";
import { createInboxService } from "./modules/inbox/service.mjs";
import { createSimService } from "./modules/sims/service.mjs";
import { createCommandService } from "./modules/commands/service.mjs";
// The same handlers, transaction boundaries and discovery document run in both hosts.
export function createCore({ db, now, origin, push, nativePush }) {
  const auth = createAuthService(db, now);
  const rate = createRateLimit(db, now);
  const commands = createCommandService(db, now);
  return {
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
}

export function registerRoutes(app, db, dependencies) {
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
}
