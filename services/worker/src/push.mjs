import { Buffer } from "node:buffer";
import { createECDH, createPrivateKey } from "node:crypto";
import ece from "http_ece";
import { bearer } from "../../api/src/modules/push/jwt.mjs";
import { createPushService, validateSubscription } from "../../api/src/modules/push/service.mjs";
import { createNativePushService } from "../../api/src/modules/native-push/service.mjs";
import { providerSenders } from "../../api/src/modules/native-push/providers.mjs";

function vapid(url, { publicKey, privateKey, subject }) {
  const point = Buffer.from(publicKey, "base64url");
  const key = createPrivateKey({
    format: "jwk",
    key: {
      kty: "EC",
      crv: "P-256",
      x: point.subarray(1, 33).toString("base64url"),
      y: point.subarray(33).toString("base64url"),
      d: privateKey,
    },
  });
  const jwt = bearer(
    { typ: "JWT", alg: "ES256" },
    { aud: url.origin, sub: subject, exp: Math.floor(Date.now() / 1000) + 12 * 3600 },
    key,
  );
  return "vapid t=" + jwt + ", k=" + publicKey;
}

// Recheck the persisted endpoint before each delivery, including after database imports.
// http_ece is the RFC 8291 implementation used by the Node web-push transport.
function webSender(request) {
  return async (subscription, payload, options) => {
    const url = validateSubscription(subscription);
    const ephemeral = createECDH("prime256v1");
    ephemeral.generateKeys();
    const body = ece.encrypt(Buffer.from(payload), {
      version: "aes128gcm",
      privateKey: ephemeral,
      dh: subscription.keys.p256dh,
      authSecret: subscription.keys.auth,
    });
    const response = await request(url.href, {
      method: "POST",
      signal: AbortSignal.timeout(options.timeout),
      headers: {
        authorization: vapid(url, options.vapidDetails),
        "content-encoding": "aes128gcm",
        "content-type": "application/octet-stream",
        ttl: String(options.TTL),
        urgency: options.urgency,
      },
      body,
    });
    await response.body?.cancel();
    if (!response.ok)
      throw Object.assign(new Error("Push rejected"), { statusCode: response.status });
  };
}

function appleConnection(host, request) {
  return {
    async post({ ":path": path, ":method": method, ...headers }, payload) {
      const response = await request(host + path, {
        method,
        headers: { ...headers, "content-type": "application/json" },
        body: JSON.stringify(payload),
        signal: AbortSignal.timeout(10000),
      });
      const body = response.ok ? null : await response.json().catch(() => null);
      if (response.ok) await response.body?.cancel();
      return { status: response.status, reason: body?.reason };
    },
  };
}

export function workerSenders(env, { request = fetch, warn = console.warn } = {}) {
  // Workerd supports manual redirects across compatibility dates. Every 3xx is a
  // rejection, never a second request carrying the original body or credentials.
  const post = (url, options) => request(url, { ...options, redirect: "manual" });
  return {
    web: webSender(post),
    native: providerSenders(env, {
      apnsKey: env.APNS_PRIVATE_KEY && (() => env.APNS_PRIVATE_KEY),
      fcmAccount: env.FCM_SERVICE_ACCOUNT_JSON && (() => env.FCM_SERVICE_ACCOUNT_JSON),
      open: (host) => appleConnection(host, post),
      request: post,
      warn,
    }),
  };
}

export function createWorkerPush(db, now, origin, env, options) {
  const senders = workerSenders(env, options);
  const nativePush = createNativePushService(db, now, senders.native);
  const push = createPushService(db, now, origin, senders.web, nativePush);
  // A disabled provider may still have pending rows from an earlier deployment.
  // Wake for expiry only, otherwise an undeliverable job could loop immediately.
  const due = db.prepare(`SELECT MIN(at) AS wake FROM (
      SELECT MIN(next_at, expires_at) AS at FROM push_jobs WHERE state='pending'
      UNION ALL
      SELECT CASE WHEN (n.platform='apns' AND ?) OR (n.platform='fcm' AND ?)
             THEN MIN(j.next_at,j.expires_at) ELSE j.expires_at END
        FROM native_jobs j JOIN native_subscriptions n ON n.id=j.subscription_id
        WHERE j.state='pending'
    )`);
  const { apns, fcm } = nativePush.status();
  return { push, nativePush, nextAlarm: () => due.get(Number(apns), Number(fcm)).wake };
}
