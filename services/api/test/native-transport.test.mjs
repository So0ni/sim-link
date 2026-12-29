import test from "node:test";
import assert from "node:assert/strict";
import { generateKeyPairSync, verify } from "node:crypto";
import { apnsSender, fcmSender, nativeProviders } from "../src/modules/native-push/transport.mjs";

const apple = generateKeyPairSync("ec", { namedCurve: "prime256v1" });
const google = generateKeyPairSync("rsa", { modulusLength: 2048 });
const apns = {
  key: apple.privateKey,
  teamId: "ABCDEFGHIJ",
  keyId: "0123456789",
  topic: "test.example.client",
  environment: "development",
};
const account = {
  project_id: "test-example",
  client_email: "mock@example.test",
  private_key: google.privateKey.export({ type: "pkcs8", format: "pem" }),
  token_uri: "https://example.test/invalid",
};
const alert = { eventKey: "message:42", sessionId: "fictional-session" };
const dismiss = { ...alert, action: "dismiss" };

function decodeToken(value, key) {
  const [header, claims, signature] = value.split(".");
  assert.ok(
    verify(
      "sha256",
      Buffer.from(header + "." + claims),
      { key, dsaEncoding: "ieee-p1363" },
      Buffer.from(signature, "base64url"),
    ),
  );
  return [header, claims].map((part) => JSON.parse(Buffer.from(part, "base64url").toString()));
}

test("invalid key files disable only optional providers and do not log paths", () => {
  const warnings = [];
  assert.deepEqual(nativeProviders({}), {});
  assert.deepEqual(
    nativeProviders(
      {
        APNS_KEY_FILE: "/nonexistent/fictional-key",
        FCM_SERVICE_ACCOUNT_FILE: "/nonexistent/fictional-account",
      },
      (m) => warnings.push(m),
    ),
    {},
  );
  assert.equal(warnings.length, 2);
  assert.ok(!warnings.join(" ").includes("fictional"));
  assert.throws(() => apnsSender({ ...apns, environment: "https://example.test" }, assert.fail));
  assert.throws(() => fcmSender({ ...account, project_id: "other/path" }, assert.fail));
});

test("APNs uses the configured topic and ES256 credential with separate alert and silent push types", async () => {
  const sent = [];
  const send = apnsSender(apns, (host) => {
    assert.equal(host, "https://api.sandbox.push.apple.com");
    return {
      post: async (headers, payload) => {
        sent.push({ headers, payload });
        return { status: 200 };
      },
    };
  });
  const expiry = Date.now() + 60000,
    token = "ac".repeat(32);
  await send(token, alert, expiry);
  await send(token, dismiss, expiry);
  await send(token, { ...alert, eventKey: "call:42" }, expiry);
  await send(token, { ...alert, eventKey: "test:example" }, expiry);
  const { headers, payload } = sent[0];
  assert.equal(headers["apns-topic"], apns.topic);
  assert.equal(headers["apns-expiration"], String(Math.floor(expiry / 1000)));
  assert.equal(headers[":path"], "/3/device/" + token);
  const [header, claims] = decodeToken(headers.authorization.split(" ")[1], apple.publicKey);
  assert.deepEqual(header, { alg: "ES256", kid: apns.keyId });
  assert.equal(claims.iss, apns.teamId);
  assert.equal(headers["apns-priority"], "10");
  assert.equal(headers["apns-push-type"], "alert");
  assert.equal(payload.aps.category, "MESSAGE");
  assert.equal(payload.eventKey, alert.eventKey);
  assert.equal(sent[1].headers["apns-priority"], "5");
  assert.equal(sent[1].headers["apns-push-type"], "background");
  assert.equal(sent[1].headers["apns-collapse-id"], headers["apns-collapse-id"]);
  assert.deepEqual(sent[1].payload, { ...dismiss, aps: { "content-available": 1 } });
  assert.notEqual(sent[2].headers["apns-collapse-id"], headers["apns-collapse-id"]);
  assert.equal(sent[2].payload.aps.category, "CALL");
  assert.equal(sent[3].payload.aps.category, "TEST");
});

test("APNs distinguishes invalid device tokens from provider failures and transient throttling", async () => {
  let result;
  const send = apnsSender({ ...apns, environment: "production" }, (host) => {
    assert.equal(host, "https://api.push.apple.com");
    return { post: async () => result };
  });
  for (const [status, reason, invalid, retryable] of [
    [410, "Unregistered", true, false],
    [400, "BadDeviceToken", true, false],
    [403, "InvalidProviderToken", false, false],
    [429, "TooManyRequests", false, true],
    [503, "Unavailable", false, true],
  ]) {
    result = { status, reason };
    await assert.rejects(
      () => send("a".repeat(64), alert, Date.now() + 60000),
      (err) => err.invalidToken === invalid && err.retryable === retryable,
    );
  }
});

test("FCM obtains one cached OAuth token, uses data-only delivery and refreshes on a 401", async () => {
  const messages = [];
  let logins = 0,
    unauthorized = false;
  const send = fcmSender(account, async (url, options) => {
    assert.equal(options.redirect, "error");
    assert.ok(options.signal instanceof AbortSignal);
    if (url === "https://oauth2.googleapis.com/token") {
      logins++;
      const [header, claims] = decodeToken(options.body.get("assertion"), google.publicKey);
      assert.equal(header.alg, "RS256");
      assert.equal(claims.aud, url);
      assert.equal(claims.iss, account.client_email);
      assert.equal(claims.exp - claims.iat, 3600);
      assert.equal(claims.scope, "https://www.googleapis.com/auth/firebase.messaging");
      return Response.json({ access_token: "fictional-" + logins, expires_in: 3600 });
    }
    assert.equal(url, "https://fcm.googleapis.com/v1/projects/test-example/messages:send");
    assert.equal(options.headers.authorization, "Bearer fictional-" + logins);
    messages.push(JSON.parse(options.body).message);
    return Response.json({}, { status: unauthorized ? 401 : 200 });
  });
  const ttl = Date.now() + 120000;
  await Promise.all([send("mock", alert, ttl), send("mock", dismiss, ttl)]);
  assert.equal(logins, 1);
  assert.equal(messages[0].android.priority, "HIGH");
  assert.match(messages[0].android.ttl, /^\d+s$/);
  assert.deepEqual(messages[0].data, alert);
  assert.deepEqual(messages[1].data, dismiss);
  assert.equal(messages[1].android.priority, "NORMAL");
  assert.ok(!messages.some((message) => message.notification));
  unauthorized = true;
  await assert.rejects(send("mock", alert, ttl));
  unauthorized = false;
  await send("mock", alert, ttl);
  assert.equal(logins, 2);
});

test("FCM revokes unregistered tokens only, without treating a missing project as a dead device", async () => {
  let code = "NOT_FOUND";
  const send = fcmSender(account, async (url) =>
    url.startsWith("https://oauth2.")
      ? Response.json({ access_token: "mock", expires_in: 3600 })
      : Response.json({ error: { details: [{ errorCode: code }] } }, { status: 404 }),
  );
  await assert.rejects(send("mock", alert, Date.now() + 60000), (err) => !err.invalidToken);
  code = "UNREGISTERED";
  await assert.rejects(send("mock", alert, Date.now() + 60000), (err) => err.invalidToken);
});

test("FCM skips a revoked delivery after an in-flight OAuth refresh", async () => {
  const pending = Promise.withResolvers();
  let active = true;
  const send = fcmSender(account, async (url) => {
    assert.equal(url, "https://oauth2.googleapis.com/token");
    return pending.promise;
  });
  const delivery = send("mock", alert, Date.now() + 60000, () => active);
  active = false;
  pending.resolve(Response.json({ access_token: "mock", expires_in: 3600 }));
  assert.equal(await delivery, false);
});
