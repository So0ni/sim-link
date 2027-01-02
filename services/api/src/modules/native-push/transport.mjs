import { readFileSync } from "node:fs";
import { connect } from "node:http2";
import { apnsSender as createAppleSender, providerSenders } from "./providers.mjs";

export { fcmSender } from "./providers.mjs";

export function apnsSender(config, open = appleConnection) {
  return createAppleSender(config, open);
}

function appleConnection(host) {
  let connection;
  function current() {
    if (!connection || connection.closed || connection.destroyed) {
      const next = connect(host);
      next.on("error", () => next.destroy());
      next.setTimeout(60000, () => next.close());
      connection = next;
    }
    return connection;
  }
  return {
    close: () => connection?.destroy(),
    post(headers, payload) {
      return new Promise((resolve, reject) => {
        const request = current().request(headers, { signal: AbortSignal.timeout(10000) });
        let status,
          body = "";
        request.on("response", (response) => {
          status = response[":status"];
        });
        request.setEncoding("utf8");
        request.on("data", (chunk) => {
          body += chunk;
        });
        request.on("error", reject);
        request.on("close", () => reject(new Error("APNs connection closed")));
        request.on("end", () => {
          if (!status) return reject(new Error("APNs response missing"));
          let reason;
          try {
            reason = JSON.parse(body).reason;
          } catch {
            /* Success has no body. */
          }
          resolve({ status, reason });
        });
        request.end(JSON.stringify(payload));
      });
    },
  };
}

export function nativeProviders(env, warn = console.warn) {
  return providerSenders(env, {
    apnsKey: env.APNS_KEY_FILE && (() => readFileSync(env.APNS_KEY_FILE)),
    fcmAccount: env.FCM_SERVICE_ACCOUNT_FILE && (() => readFileSync(env.FCM_SERVICE_ACCOUNT_FILE)),
    open: appleConnection,
    warn,
  });
}
