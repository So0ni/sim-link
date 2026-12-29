import { createHash, createPrivateKey, sign } from "node:crypto";
import { readFileSync } from "node:fs";
import { connect } from "node:http2";

// Provider endpoints are fixed. Credentials and device tokens never select a host.
const appleHosts = {
  development: "https://api.sandbox.push.apple.com",
  production: "https://api.push.apple.com",
};
const googleAuth = "https://oauth2.googleapis.com/token";
const encode = (obj) => Buffer.from(JSON.stringify(obj)).toString("base64url");

function bearer(header, claims, key) {
  const input = encode(header) + "." + encode(claims);
  const signature = sign("sha256", Buffer.from(input), { key, dsaEncoding: "ieee-p1363" });
  return input + "." + signature.toString("base64url");
}

// Only classification leaves this module. A provider response may contain the device token.
function rejected(status, invalidToken = false) {
  throw Object.assign(new Error("Notification rejected"), {
    invalidToken,
    retryable: status === 408 || status === 429 || status >= 500,
  });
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

const alerts = {
  message: { category: "MESSAGE", body: "收到一条新短信" },
  call: { category: "CALL", body: "收到一通未接来电" },
  test: { category: "TEST", body: "测试通知已送达" },
};

export function apnsSender({ environment, teamId, keyId, topic, key }, open = appleConnection) {
  if (
    !Object.hasOwn(appleHosts, environment) ||
    !/^[A-Z0-9]{10}$/.test(teamId ?? "") ||
    !/^[A-Z0-9]{10}$/.test(keyId ?? "") ||
    !/^[A-Za-z0-9.-]{1,255}$/.test(topic ?? "") ||
    key.asymmetricKeyDetails?.namedCurve !== "prime256v1"
  )
    throw new Error("Invalid APNs configuration");
  const client = open(appleHosts[environment]);
  let jwt, issued;
  async function send(token, data, expiresAt) {
    const now = Math.floor(Date.now() / 1000);
    if (!jwt || now - issued >= 45 * 60 || now < issued) {
      issued = now;
      jwt = bearer({ alg: "ES256", kid: keyId }, { iss: teamId, iat: issued }, key);
    }
    const silent = data.action === "dismiss";
    const alert = alerts[data.eventKey.split(":")[0]];
    const aps = silent
      ? { "content-available": 1 }
      : {
          category: alert.category,
          alert: { title: "SIMLink", body: alert.body },
          sound: "default",
        };
    const { status, reason } = await client.post(
      {
        ":method": "POST",
        ":path": "/3/device/" + token,
        authorization: "bearer " + jwt,
        "apns-topic": topic,
        "apns-priority": silent ? "5" : "10",
        "apns-push-type": silent ? "background" : "alert",
        "apns-collapse-id": createHash("sha256")
          .update(data.sessionId + ":" + data.eventKey)
          .digest("hex"),
        "apns-expiration": String(Math.floor(expiresAt / 1000)),
      },
      { aps, ...data },
    );
    if (status === 200) return;
    if (reason === "ExpiredProviderToken") {
      jwt = undefined;
      throw new Error("APNs authorization expired");
    }
    rejected(
      status,
      status === 410 || reason === "BadDeviceToken" || reason === "DeviceTokenNotForTopic",
    );
  }
  send.close = client.close;
  return send;
}

export function fcmSender(account, request = fetch) {
  const key = createPrivateKey(account.private_key);
  if (
    key.asymmetricKeyType !== "rsa" ||
    !account.client_email ||
    !/^[a-z0-9-]{1,63}$/.test(account.project_id ?? "")
  )
    throw new Error("Invalid FCM configuration");
  const resource =
    "https://fcm.googleapis.com/v1/projects/" + account.project_id + "/messages:send";
  let access,
    expires = 0,
    pending;
  async function authorize() {
    const issued = Math.floor(Date.now() / 1000);
    const assertion = bearer(
      { alg: "RS256", typ: "JWT" },
      {
        iss: account.client_email,
        scope: "https://www.googleapis.com/auth/firebase.messaging",
        aud: googleAuth,
        iat: issued,
        exp: issued + 3600,
      },
      key,
    );
    const response = await request(googleAuth, {
      method: "POST",
      redirect: "error",
      signal: AbortSignal.timeout(5000),
      body: new URLSearchParams({
        grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
        assertion,
      }),
    });
    if (!response.ok) {
      await response.body?.cancel();
      rejected(response.status);
    }
    const result = await response.json();
    if (!result.access_token) throw new Error("Missing FCM authorization");
    access = result.access_token;
    expires = 1000 * (issued + Math.min(Number(result.expires_in) || 3600, 3600) - 60);
  }
  return async (token, data, expiresAt, active = () => true) => {
    if (!access || Date.now() >= expires) {
      pending ??= authorize().finally(() => {
        pending = undefined;
      });
      await pending;
    }
    const current = access;
    const ttl = Math.ceil((expiresAt - Date.now()) / 1000);
    if (ttl <= 0 || !active()) return false;
    const response = await request(resource, {
      method: "POST",
      redirect: "error",
      signal: AbortSignal.timeout(8000),
      headers: { authorization: "Bearer " + current, "content-type": "application/json" },
      body: JSON.stringify({
        message: {
          token,
          data,
          android: {
            priority: data.action === "dismiss" ? "NORMAL" : "HIGH",
            ttl: ttl + "s",
          },
        },
      }),
    });
    if (response.ok) {
      await response.body?.cancel();
      return;
    }
    if (response.status === 401) {
      await response.body?.cancel();
      if (current === access) expires = 0;
      throw new Error("FCM authorization expired");
    }
    const body = await response.json().catch(() => null);
    const invalid = body?.error?.details?.some((detail) => detail.errorCode === "UNREGISTERED");
    rejected(response.status, invalid);
  };
}

export function nativeProviders(env, warn = console.warn) {
  const senders = {};
  if (env.APNS_KEY_FILE) {
    try {
      senders.apns = apnsSender({
        teamId: env.APNS_TEAM_ID,
        keyId: env.APNS_KEY_ID,
        topic: env.APNS_TOPIC,
        environment: env.APNS_ENVIRONMENT,
        key: createPrivateKey(readFileSync(env.APNS_KEY_FILE)),
      });
    } catch {
      warn("APNs disabled. Check APNs settings and key file permissions.");
    }
  }
  if (env.FCM_SERVICE_ACCOUNT_FILE) {
    try {
      senders.fcm = fcmSender(JSON.parse(readFileSync(env.FCM_SERVICE_ACCOUNT_FILE, "utf8")));
    } catch {
      warn("FCM disabled. Check service account file and permissions.");
    }
  }
  return senders;
}
