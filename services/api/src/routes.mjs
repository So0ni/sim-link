import { registerNativePushRoutes } from "./modules/native-push/routes.mjs";
import { registerCallsRoutes } from "./modules/calls/routes.mjs";
import { registerPushRoutes } from "./modules/push/routes.mjs";
import { registerAuthRoutes } from "./modules/auth/routes.mjs";
import { registerDeviceRoutes } from "./modules/devices/routes.mjs";
import { registerInboxRoutes } from "./modules/inbox/routes.mjs";
import { registerSimRoutes } from "./modules/sims/routes.mjs";
import { registerCommandRoutes } from "./modules/commands/routes.mjs";

export function registerApiRoutes(app, dependencies) {
  registerPushRoutes(app, dependencies);
  registerNativePushRoutes(app, dependencies);
  registerAuthRoutes(app, dependencies);
  registerDeviceRoutes(app, dependencies);
  registerInboxRoutes(app, dependencies);
  registerCallsRoutes(app, dependencies);
  registerSimRoutes(app, dependencies);
  registerCommandRoutes(app, dependencies);
}
