import test from "node:test";
import assert from "node:assert/strict";
import { createECDH, randomBytes } from "node:crypto";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createApp } from "../src/app.mjs";
import { initializeAdmin } from "../src/modules/auth/credentials.mjs";
import { createCallsService } from "../src/modules/calls/service.mjs";
import { createInboxService } from "../src/modules/inbox/service.mjs";
import { createPushService } from "../src/modules/push/service.mjs";
import { createNativePushService } from "../src/modules/native-push/service.mjs";
import { openStore } from "../src/platform/store.mjs";

const ios = { platform: "apns", token: "AB".repeat(32) };
const android = { platform: "fcm", token: "test:fictional-data-token" };
const origin = "https://sim.example.test";

async function apiFixture(t, nativeSenders) {
  const app = createApp({ origin, nativeSenders, pushSender: assert.fail });
  t.after(() => app.close());
  const password = "fictional-test-password";
  await initializeAdmin(app.store, password);
  async function login() {
    const res = await app.inject({
      method: "POST",
      url: "/api/v1/auth/login",
      headers: { origin },
      payload: { password },
    });
    return {
      origin,
      cookie: res.headers["set-cookie"].split(";")[0],
      "x-csrf-token": res.json().csrfToken,
    };
  }
  const request = (path, method, headers, payload) =>
    app.inject({ method, url: "/api/v1" + path, headers, payload });
  const register = (headers, payload) => request("/push/native/register", "POST", headers, payload);
  return { app, login, request, register };
}

test("native push is disabled by default and the private capability probe never exposes credentials", async (t) => {
  const { app, login, request, register } = await apiFixture(t);
  const headers = await login();
  assert.equal((await request("/push/native", "GET", {})).statusCode, 401);
  assert.deepEqual((await request("/push/native", "GET", headers)).json(), {
    apns: false,
    fcm: false,
  });
  assert.equal((await register(headers, ios)).statusCode, 503);
  assert.equal(app.store.prepare("SELECT COUNT(*) AS n FROM native_subscriptions").get().n, 0);
  assert.equal((await request("/messages", "GET", headers)).statusCode, 200);
});

test("native registration is session scoped, idempotent and cleans up rebinding, token rotation and logout", async (t) => {
  const { app, login, request, register } = await apiFixture(t, {
    apns: async () => {},
    fcm: async () => {},
  });
  const a = await login(),
    b = await login();
  assert.deepEqual((await request("/push/native", "GET", a)).json(), { apns: true, fcm: true });
  assert.equal((await register({ origin }, android)).statusCode, 401);
  assert.equal((await register({ ...a, origin: "https://other.test" }, ios)).statusCode, 403);
  assert.equal((await register({ origin, cookie: a.cookie }, ios)).statusCode, 403);
  for (const invalid of [
    { ...ios, token: ios.token + "2" },
    { ...ios, token: "ZZ".repeat(32) },
    { ...android, token: "https://example.test" },
    { ...ios, platform: "other" },
    { ...android, name: "forbidden" },
  ]) {
    assert.equal((await register(a, invalid)).statusCode, 400);
  }
  const sub = (await register(a, ios)).json();
  assert.deepEqual(Object.keys(sub), ["id"]);
  assert.deepEqual((await register(a, { ...ios, token: ios.token.toLowerCase() })).json(), sub);
  const path = "/push/native/" + sub.id;
  assert.equal((await request(path + "/test", "POST", b)).statusCode, 404);
  assert.equal((await request(path, "DELETE", b)).statusCode, 404);
  assert.equal((await request(path, "DELETE", { ...a, "x-csrf-token": "wrong" })).statusCode, 403);
  assert.deepEqual((await request(path + "/test", "POST", a)).json(), { ok: true });
  assert.match(app.store.prepare("SELECT event_key FROM native_jobs").get().event_key, /^test:/);
  const rebound = (await register(b, ios)).json();
  assert.notEqual(rebound.id, sub.id);
  assert.equal(app.store.prepare("SELECT COUNT(*) AS n FROM native_jobs").get().n, 0);
  assert.equal((await request(path + "/test", "POST", a)).statusCode, 404);
  const rotated = (await register(b, { ...ios, token: "ef".repeat(32) })).json();
  assert.notEqual(rebound.id, rotated.id);
  assert.equal((await request("/push/native/" + rebound.id + "/test", "POST", b)).statusCode, 404);
  assert.deepEqual((await request("/push/native/" + rotated.id, "DELETE", b)).json(), { ok: true });
  await register(b, android);
  assert.deepEqual((await request("/push", "GET", b)).json().subscriptions, []);
  await request("/auth/logout", "POST", b);
  assert.equal(app.store.prepare("SELECT COUNT(*) AS n FROM native_subscriptions").get().n, 0);
});

test("manual SMS imports stay unread without web or native alerts, including on replay", async (t) => {
  const { app, login, request, register } = await apiFixture(t, {
    apns: assert.fail,
    fcm: assert.fail,
  });
  const web = await login();
  const subscription = {
    endpoint: "https://fcm.googleapis.com/fcm/send/fictional",
    keys: {
      p256dh: createECDH("prime256v1").generateKeys().toString("base64url"),
      auth: randomBytes(16).toString("base64url"),
    },
  };
  assert.equal((await request("/push/subscriptions", "POST", web, subscription)).statusCode, 200);
  assert.equal((await register(web, ios)).statusCode, 200);
  assert.equal((await register(web, android)).statusCode, 200);
  const { pairingToken } = (await request("/pairings", "POST", web)).json();
  const phone = await request(
    "/device/pair",
    "POST",
    {},
    { pairingToken, name: "Test", apiVersion: 1 },
  );
  const device = { authorization: "Bearer " + phone.json().deviceToken };
  const manual = { ...device, "X-SIMLink-Import": "manual" };
  const sms = {
    eventId: "import",
    sender: "Test",
    body: "Fictional",
    receivedAt: Date.now(),
    subscriptionId: null,
  };
  const upload = (headers, payload = sms) => request("/device/messages", "POST", headers, payload);
  assert.equal((await upload({ "X-SIMLink-Import": "manual" })).statusCode, 401);
  assert.equal((await upload({ ...device, "X-SIMLink-Import": "unknown" })).statusCode, 400);
  const first = await upload(manual);
  assert.equal(first.statusCode, 200);
  const ack = first.json();
  assert.equal(ack.duplicate, false);
  assert.equal((await request("/messages/summary", "GET", web)).json().unreadCount, 1);
  const read = await request("/messages/reading", "PATCH", web, {
    isRead: true,
    messages: [{ sequence: ack.sequence, readVersion: 0 }],
  });
  assert.equal(read.statusCode, 200);
  for (const headers of [manual, device]) {
    assert.deepEqual((await upload(headers)).json(), { ...ack, duplicate: true });
  }
  assert.equal((await upload(manual, { ...sms, body: "Changed" })).statusCode, 409);
  assert.equal((await request("/messages/summary", "GET", web)).json().unreadCount, 0);

  const normal = { ...sms, eventId: "normal" };
  const live = (await upload(device, normal)).json();
  assert.deepEqual((await upload(manual, normal)).json(), { ...live, duplicate: true });
  assert.equal(
    (await upload(device, { ...sms, eventId: "old", receivedAt: sms.receivedAt - 3600001 }))
      .statusCode,
    200,
  );
  const event = { event_key: "message:" + live.sequence };
  assert.deepEqual(app.store.prepare("SELECT event_key FROM push_jobs").all(), [event]);
  assert.deepEqual(app.store.prepare("SELECT event_key FROM native_jobs").all(), [event, event]);
  assert.equal((await request("/messages", "GET", web)).json().messages.length, 3);
});

function fixture(t) {
  const db = openStore(":memory:");
  t.after(() => db.close());
  let stamp = 100000000;
  const now = () => stamp;
  const session = { id: "owner" };
  db.prepare("INSERT INTO sessions VALUES(?,?,?,?)").run(
    "fictional",
    session.id,
    stamp + 86400000,
    stamp,
  );
  const sent = [];
  let deliver = async (_, data) => sent.push(data);
  const send = (...args) => deliver(...args);
  const native = createNativePushService(db, now, { apns: send, fcm: send });
  const push = createPushService(db, now, origin, assert.fail, native);
  const calls = createCallsService(db, now, push.enqueueCall, native.dismiss);
  const inbox = createInboxService(db, now, push.enqueueMessage, native.dismiss);
  const message = (eventId, age = 0) =>
    inbox.receive(
      { id: "gateway" },
      {
        eventId,
        receivedAt: now() - age,
        sender: "Fictional sender",
        body: "Fictional SMS",
        subscriptionId: 1,
      },
    );
  const call = (eventId, outcome = "missed", age = 0) =>
    calls.receive(
      { id: "gateway" },
      {
        eventId,
        startedAt: now() - age,
        number: "+12025550108",
        simKey: null,
        outcome,
        durationSeconds: 0,
      },
    );
  const mark = (sequence, readVersion = 0, isRead = true) =>
    inbox.updateReading({ messages: [{ sequence, readVersion }], isRead });
  return {
    db,
    session,
    sent,
    native,
    push,
    calls,
    message,
    call,
    mark,
    advance: (n) => {
      stamp += n;
    },
    setSender: (fn) => {
      deliver = fn;
    },
  };
}

test("only recent new SMS and missed calls produce private alerts, with exact cross-device dismissals", async (t) => {
  const f = fixture(t);
  f.native.register(f.session, ios);
  f.message("example");
  f.message("example");
  f.message("old", 3600001);
  f.call("missed");
  f.call("missed");
  f.call("answered", "incoming");
  f.call("old", "missed", 3600001);
  assert.equal(f.sent.length, 0);
  await Promise.all([f.native.drain(), f.native.drain()]);
  assert.deepEqual(f.sent, [
    { sessionId: "owner", eventKey: "message:1" },
    { sessionId: "owner", eventKey: "call:1" },
  ]);
  const tags = ["call:1", "message:1", "message:2", "call:2"];
  assert.deepEqual(f.push.notificationStatus(f.session, tags).dismiss, []);
  assert.deepEqual(f.mark(1, 99).conflicts, [1]);
  await f.native.drain();
  assert.equal(f.sent.length, 2);
  f.mark(1);
  f.calls.view("1");
  f.calls.view("1");
  assert.deepEqual(f.push.notificationStatus(f.session, tags).dismiss, ["call:1", "message:1"]);
  assert.deepEqual(f.push.notificationStatus({ id: "unrelated" }, tags).dismiss, []);
  await f.native.drain();
  assert.deepEqual(f.sent.slice(2), [
    { sessionId: "owner", eventKey: "message:1", action: "dismiss" },
    { sessionId: "owner", eventKey: "call:1", action: "dismiss" },
  ]);
});

test("a read before dispatch suppresses stale alerts, and a newer unread suppresses pending dismissals", async (t) => {
  const f = fixture(t);
  f.native.register(f.session, android);
  f.message("read");
  f.call("viewed");
  f.mark(1);
  f.calls.view("1");
  await f.native.drain();
  assert.equal(f.sent.length, 0);
  f.message("again");
  await f.native.drain();
  const version = f.mark(2).states[0].readVersion;
  const unread = f.mark(2, version, false).states[0].readVersion;
  await f.native.drain();
  assert.equal(f.sent.length, 1);
  f.mark(2, unread, true);
  await f.native.drain();
  assert.deepEqual(f.sent.at(-1), { sessionId: "owner", eventKey: "message:2", action: "dismiss" });
});

test("an alert acknowledgement arriving after a read preserves the queued dismissal", async (t) => {
  const f = fixture(t);
  f.native.register(f.session, android);
  f.message("pending");
  const latch = Promise.withResolvers();
  f.setSender(async (_, data) => {
    f.sent.push(data);
    await latch.promise;
  });
  const drain = f.native.drain();
  assert.equal(f.sent.length, 1);
  f.mark(1);
  latch.resolve();
  await drain;
  await f.native.drain();
  assert.equal(f.sent.length, 2);
  assert.equal(f.sent[1].action, "dismiss");
});

test("retry deadlines, expiration, invalid tokens and stale sessions bound delivery", async (t) => {
  const f = fixture(t);
  const { id } = f.native.register(f.session, android);
  let attempts = 0;
  f.setSender(async () => {
    attempts++;
    throw new Error("Offline");
  });
  f.native.test(f.session, id);
  await f.native.drain();
  await f.native.drain();
  assert.equal(attempts, 1);
  f.advance(60000);
  await f.native.drain();
  assert.equal(attempts, 2);
  f.advance(3600000);
  await f.native.drain();
  assert.equal(attempts, 2);
  f.setSender(async () => {
    throw Object.assign(new Error(), { invalidToken: true });
  });
  f.native.test(f.session, id);
  await f.native.drain();
  assert.equal(f.db.prepare("SELECT COUNT(*) AS n FROM native_subscriptions").get().n, 0);
  const restored = f.native.register(f.session, ios);
  f.native.test(f.session, restored.id);
  f.advance(86400000);
  await f.native.drain();
  assert.equal(f.db.prepare("SELECT COUNT(*) AS n FROM native_jobs").get().n, 0);
});

test("v13 to v14 adds only native state, with independent durable web and native queues", async (t) => {
  const dir = mkdtempSync(join(tmpdir(), "simlink-native-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const path = join(dir, "db"),
    now = () => 10000,
    session = { id: "owner" };
  let db = openStore(path);
  const web = createPushService(db, now, origin, assert.fail);
  const identity = web.status(session).publicKey;
  db.exec(`DROP TABLE native_jobs; DROP TABLE native_subscriptions; PRAGMA user_version=13;
    INSERT INTO sessions VALUES('test','owner',9999999,0);
    INSERT INTO push_subscriptions(id,session_id,endpoint,p256dh,auth,created_at)
      VALUES('web','owner','fictional','example','test',1);
    INSERT INTO push_jobs (id,subscription_id,event_key,url,sender,created_at,expires_at,next_at)
      VALUES('job','web','test:1','/#/settings','Fictional',100,999999,100);
    INSERT INTO messages(device_id,event_id,sender,body,received_at,synced_at,is_read,read_version)
      VALUES('mock','example','Fictional','Test',10,10,1,1);`);
  db.close();
  db = openStore(path);
  assert.equal(db.pragma("user_version", { simple: true }), 14);
  const native = createNativePushService(db, now, { apns: assert.fail });
  const { id } = native.register(session, ios);
  native.test(session, id);
  db.close();
  db = openStore(path);
  t.after(() => db.close());
  assert.equal(createPushService(db, now, origin, assert.fail).status(session).publicKey, identity);
  const sent = [];
  await createNativePushService(db, now, { apns: async (_, data) => sent.push(data) }).drain();
  assert.match(sent[0].eventKey, /^test:/);
  assert.equal(db.prepare("SELECT state FROM push_jobs").get().state, "pending");
  assert.deepEqual(db.prepare("SELECT is_read,read_version FROM messages").get(), {
    is_read: 1,
    read_version: 1,
  });
  assert.deepEqual(db.pragma("foreign_key_check"), []);
});

test("the v1 inbound and reading routes feed the native queue without exposing device tokens", async (t) => {
  const sent = [];
  const { app, login, request, register } = await apiFixture(t, {
    apns: async (_, data) => sent.push(data),
  });
  const owner = await login(),
    reader = await login();
  const { id } = (await request("/auth/session", "GET", owner)).json();
  await register(owner, ios);
  const invite = (await request("/pairings", "POST", reader)).json();
  const { deviceToken } = (
    await request(
      "/device/pair",
      "POST",
      {},
      { pairingToken: invite.pairingToken, name: "Example", apiVersion: 1 },
    )
  ).json();
  const phone = { authorization: "Bearer " + deviceToken };
  const upload = await request("/device/messages", "POST", phone, {
    eventId: "sample",
    sender: "Fictional",
    body: "Fictional SMS",
    subscriptionId: null,
    receivedAt: Date.now(),
  });
  assert.equal(upload.statusCode, 200);
  assert.equal(app.store.prepare("SELECT COUNT(*) AS n FROM native_jobs").get().n, 1);
  const queue = createNativePushService(app.store, Date.now, {
    apns: async (_, data) => sent.push(data),
  });
  await queue.drain();
  assert.deepEqual(sent, [{ eventKey: "message:1", sessionId: id }]);
  const result = await request("/messages/reading", "PATCH", reader, {
    isRead: true,
    messages: [{ sequence: 1, readVersion: 0 }],
  });
  assert.equal(result.statusCode, 200);
  await queue.drain();
  assert.deepEqual(sent.at(-1), { eventKey: "message:1", sessionId: id, action: "dismiss" });
  const status = (headers) =>
    request("/push/notifications/status", "POST", headers, { tags: ["message:1"] });
  assert.deepEqual((await status(owner)).json(), { dismiss: ["message:1"] });
  assert.deepEqual((await status(reader)).json(), { dismiss: [] });
});
