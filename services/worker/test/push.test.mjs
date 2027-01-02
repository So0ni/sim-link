import assert from "node:assert/strict";
import { createECDH, createPublicKey, generateKeyPairSync, randomBytes, verify } from "node:crypto";
import test from "node:test";
import { setTimeout as sleep } from "node:timers/promises";
import ece from "http_ece";
import { openStore } from "../../api/src/platform/store.mjs";
import { createWorkerPush, workerSenders } from "../src/push.mjs";
import { runtime, origin, password } from "./runtime.mjs";

const endpoint = "https://updates.push.services.mozilla.com/wpush/v2/mock";
const apple = generateKeyPairSync("ec", { namedCurve: "prime256v1" });
const google = generateKeyPairSync("rsa", { modulusLength: 2048 });
const apns = { platform: "apns", token: "ab".repeat(32) };
const fcm = { platform: "fcm", token: "fictional-device-token" };
const env = {
  APNS_PRIVATE_KEY: apple.privateKey.export({ format: "pem", type: "pkcs8" }),
  APNS_TEAM_ID: "ABCDEFGHIJ",
  APNS_KEY_ID: "1234567890",
  APNS_TOPIC: "test.example.client",
  APNS_ENVIRONMENT: "development",
  FCM_SERVICE_ACCOUNT_JSON: JSON.stringify({
    project_id: "sim-test",
    client_email: "mock@example.test",
    token_uri: "https://other.example.test",
    private_key: google.privateKey.export({ format: "pem", type: "pkcs8" }),
  }),
};
function browser() {
  const receiver = createECDH("prime256v1");
  const keys = {
    p256dh: receiver.generateKeys().toString("base64url"),
    auth: randomBytes(16).toString("base64url"),
  };
  return {
    subscription: { endpoint, keys },
    decode: (body) =>
      JSON.parse(
        ece.decrypt(Buffer.from(body), { privateKey: receiver, authSecret: keys.auth }).toString(),
      ),
  };
}

function checkToken(jwt, key, alg) {
  const [header, body, signature] = jwt.split(".");
  assert.ok(
    verify(
      "sha256",
      Buffer.from(header + "." + body),
      { key, dsaEncoding: "ieee-p1363" },
      Buffer.from(signature, "base64url"),
    ),
  );
  assert.equal(JSON.parse(Buffer.from(header, "base64url")).alg, alg);
  return JSON.parse(Buffer.from(body, "base64url"));
}

function checkVapid(authorization, publicKey) {
  const [, jwt, encoded] = authorization.match(/^vapid t=([^,]+), k=(.+)$/);
  assert.equal(encoded, publicKey);
  const point = Buffer.from(encoded, "base64url");
  const key = createPublicKey({
    format: "jwk",
    key: {
      kty: "EC",
      crv: "P-256",
      x: point.subarray(1, 33).toString("base64url"),
      y: point.subarray(33).toString("base64url"),
    },
  });
  const claims = checkToken(jwt, key, "ES256");
  assert.equal(claims.aud, new URL(endpoint).origin);
  assert.equal(claims.sub, origin);
  assert.ok(claims.exp * 1000 > Date.now());
}

function fixture(t, request) {
  const db = openStore(":memory:");
  t.after(() => db.close());
  let clock = Date.now();
  const now = () => clock;
  const session = { id: "mock-session" };
  db.prepare("INSERT INTO sessions VALUES(?,?,?,?)").run(
    "mock",
    session.id,
    clock + 86400000,
    clock,
  );
  const { push, nativePush, nextAlarm } = createWorkerPush(db, now, origin, env, {
    request,
    warn: assert.fail,
  });
  const drain = () => Promise.all([push.drain(), nativePush.drain()]);
  return {
    db,
    now,
    session,
    push,
    nativePush,
    nextAlarm,
    drain,
    advance: (ms) => (clock += ms),
  };
}

test("Invalid native devices are revoked while provider failures keep valid subscriptions", async (t) => {
  const requests = [];
  const f = fixture(t, async (url, options) => {
    requests.push({ url, options });
    if (url === "https://oauth2.googleapis.com/token")
      return Response.json({ access_token: "sample", expires_in: 3600 });
    if (url.startsWith("https://api.sandbox.push.apple.com/"))
      return Response.json({ reason: "BadDeviceToken" }, { status: 400 });
    return Response.json({ error: { code: "NOT_FOUND" } }, { status: 404 });
  });
  for (const sub of [apns, fcm]) {
    const { id } = f.nativePush.register(f.session, sub);
    f.nativePush.test(f.session, id);
  }
  assert.equal(f.nextAlarm(), f.now());
  await f.drain();
  assert.equal(f.nextAlarm(), null);
  assert.equal(requests.length, 3);
  for (const { options } of requests) {
    assert.equal(options.method, "POST");
    assert.equal(options.redirect, "manual");
    assert.ok(options.signal instanceof AbortSignal);
  }
  assert.deepEqual(f.db.prepare("SELECT platform FROM native_subscriptions").all(), [
    { platform: "fcm" },
  ]);
  assert.equal(f.db.prepare("SELECT state FROM native_jobs").get().state, "failed");
});

test("Workers recheck imported endpoints, reject redirects and never follow a push URL to another service", async (t) => {
  const sent = [];
  const f = fixture(t, async (url, opts) => {
    sent.push([url, opts.redirect]);
    return Response.redirect("https://forbidden.example.test/", 307);
  });
  const { subscription } = browser();
  const { id } = f.push.subscribe(f.session, subscription);
  const schedule = async () => {
    f.push.test(f.session, id);
    await f.drain();
    return f.push.status(f.session).subscriptions[0].lastDelivery;
  };
  assert.equal((await schedule()).result, "http_307");
  for (const bad of [
    "https://example.test",
    "https://fcm.googleapis.com:444/x",
    "https://user@web.push.apple.com",
    "https://web.push.apple.com.example.test",
    "http://fcm.googleapis.com",
  ]) {
    f.db.prepare("UPDATE push_subscriptions SET endpoint=? WHERE id=?").run(bad, id);
    assert.equal((await schedule()).result, "http_400");
  }
  assert.deepEqual(sent, [[endpoint, "manual"]]);
  assert.equal(f.nextAlarm(), null);
});

test("Worker alarms honor web and native backoff, expiry and disabled channels, with no idle polling", async (t) => {
  const f = fixture(t, async (url) => new Response(null, { status: url === endpoint ? 503 : 429 }));
  const web = f.push.subscribe(f.session, browser().subscription);
  const native = f.nativePush.register(f.session, apns);
  f.push.test(f.session, web.id);
  f.nativePush.test(f.session, native.id);
  await f.drain();
  assert.equal(f.nextAlarm(), f.now() + 30000);
  f.advance(30000);
  await f.drain();
  assert.equal(f.nextAlarm(), f.now() + 30000);
  f.push.remove(f.session, web.id);
  f.advance(30000);
  await f.drain();
  assert.equal(f.nextAlarm(), f.now() + 120000);
  const disabled = createWorkerPush(f.db, f.now, origin, {}, { request: assert.fail });
  assert.equal(disabled.nextAlarm(), f.now() + 3600000 - 60000);
  f.advance(3600000);
  await disabled.nativePush.drain();
  assert.equal(disabled.nextAlarm(), null);
  assert.equal(f.db.prepare("SELECT state FROM native_jobs").get().state, "expired");
});

test("Malformed Worker secrets independently disable optional providers without exposing them", () => {
  const warnings = [];
  const senders = workerSenders(
    { ...env, FCM_SERVICE_ACCOUNT_JSON: "mock-invalid-secret" },
    { request: assert.fail, warn: (s) => warnings.push(s) },
  );
  assert.deepEqual(Object.keys(senders.native), ["apns"]);
  assert.equal(warnings.length, 1);
  assert.ok(!warnings[0].includes("mock-invalid-secret"));
});

test("workerd alarm delivers three channels and reconciles a read without external network access", async (t) => {
  const sent = [];
  const mf = runtime(
    { ADMIN_PASSWORD: password, ...env },
    {
      async outboundService(request) {
        if (request.url === "https://oauth2.googleapis.com/token") {
          const params = new URLSearchParams(await request.text());
          checkToken(params.get("assertion"), google.publicKey, "RS256");
          return Response.json({ access_token: "mock-access", expires_in: 3600 });
        }
        sent.push({
          url: request.url,
          headers: request.headers,
          body: Buffer.from(await request.arrayBuffer()),
        });
        return new Response(null, { status: 200 });
      },
    },
  );
  t.after(() => mf.dispose());
  let headers = { origin };
  async function api(path, method = "GET", data, auth = headers) {
    const response = await mf.dispatchFetch(origin + "/api/v1" + path, {
      method,
      headers: { ...auth, ...(data ? { "content-type": "application/json" } : {}) },
      body: data && JSON.stringify(data),
    });
    assert.equal(response.status, 200, method + " " + path + " returned " + response.status);
    const result = await response.json();
    if (path === "/auth/login") {
      headers = {
        origin,
        cookie: response.headers.get("set-cookie").split(";")[0],
        "x-csrf-token": result.csrfToken,
      };
    }
    return result;
  }
  const wait = async (count) => {
    for (let i = 0; i < 100 && sent.length < count; i++) await sleep(60);
    assert.equal(sent.length, count);
  };
  await api("/auth/login", "POST", { password });
  const { id: sessionId } = await api("/auth/session");
  const { publicKey } = await api("/push");
  const { subscription, decode } = browser();
  await api("/push/subscriptions", "POST", subscription);
  assert.deepEqual(await api("/push/native"), { apns: true, fcm: true });
  for (const item of [apns, fcm]) await api("/push/native/register", "POST", item);
  const { pairingToken } = await api("/pairings", "POST");
  const { deviceToken } = await api(
    "/device/pair",
    "POST",
    { pairingToken, name: "Fictional gateway", apiVersion: 1 },
    {},
  );
  const { sequence } = await api(
    "/device/messages",
    "POST",
    {
      eventId: "test-event",
      body: "local only",
      sender: "Test",
      subscriptionId: 1,
      receivedAt: Date.now(),
    },
    { authorization: "Bearer " + deviceToken },
  );
  await wait(3);
  const web = sent.find((m) => m.url === endpoint);
  checkVapid(web.headers.get("authorization"), publicKey);
  assert.equal(web.headers.get("content-encoding"), "aes128gcm");
  assert.equal(web.headers.get("urgency"), "high");
  assert.ok(Number(web.headers.get("ttl")) > 0);
  const payload = decode(web.body);
  assert.ok(!JSON.stringify(payload).includes("local only"));
  const eventKey = "message:" + sequence;
  assert.equal(payload.tag, eventKey);
  assert.equal(payload.sessionId, sessionId);
  assert.equal(payload.preview, undefined);
  const ios = sent.find((m) => m.url.startsWith("https://api.sandbox.push.apple.com/"));
  checkToken(ios.headers.get("authorization").split(" ")[1], apple.publicKey, "ES256");
  assert.equal(ios.headers.get("apns-push-type"), "alert");
  assert.equal(ios.headers.get("apns-topic"), env.APNS_TOPIC);
  assert.equal(JSON.parse(ios.body).aps.category, "MESSAGE");
  assert.ok(!ios.body.includes("local only"));
  const android = sent.find((m) => m.url.startsWith("https://fcm.googleapis.com/"));
  const { message } = JSON.parse(android.body);
  assert.equal(message.android.priority, "HIGH");
  assert.equal(message.notification, undefined);
  assert.deepEqual(message.data, { sessionId, eventKey });
  const status = () => api("/push/notifications/status", "POST", { tags: [eventKey] });
  assert.deepEqual(await status(), { dismiss: [] });
  await api("/messages/reading", "PATCH", {
    messages: [{ sequence, readVersion: 0 }],
    isRead: true,
  });
  assert.deepEqual(await status(), { dismiss: [eventKey] });
  await wait(5);
  const silent = sent.slice(3).map((m) => JSON.parse(m.body));
  assert.deepEqual(
    silent.find((m) => m.aps),
    { aps: { "content-available": 1 }, eventKey, sessionId, action: "dismiss" },
  );
  assert.deepEqual(silent.find((m) => m.message).message.data, {
    eventKey,
    sessionId,
    action: "dismiss",
  });
  assert.equal((await api("/push")).subscriptions[0].lastDelivery.state, "accepted");
});
