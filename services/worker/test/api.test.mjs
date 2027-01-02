import { test } from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { runtime, origin, password } from "./runtime.mjs";
import { checkLiveContract } from "../../../scripts/contracts/check-live.mjs";
import { spec } from "../../../scripts/contracts/spec.mjs";
import { routes } from "../src/routes.mjs";

function setup(t, bindings = { ADMIN_PASSWORD: password }, options) {
  const mf = runtime(bindings, options);
  t.after(() => mf.dispose());
  return mf;
}

async function request(mf, path, method = "GET", headers = {}, payload) {
  const response = await mf.dispatchFetch(origin + path, {
    method,
    headers: payload === undefined ? headers : { "content-type": "application/json", ...headers },
    body: payload === undefined ? undefined : JSON.stringify(payload),
  });
  assert.equal(response.headers.get("cache-control"), "no-store");
  assert.equal(response.headers.get("x-content-type-options"), "nosniff");
  const data = await response.json();
  return {
    statusCode: response.status,
    headers: Object.fromEntries(response.headers),
    json: () => data,
  };
}

async function api(mf, path, method, headers, payload, status = 200) {
  const r = await request(mf, "/api/v1" + path, method, headers, payload);
  assert.equal(r.statusCode, status, path);
  return r.json();
}

async function login(mf) {
  const r = await request(mf, "/api/v1/auth/login", "POST", { origin }, { password });
  assert.equal(r.statusCode, 200);
  assert.match(
    r.headers["set-cookie"],
    /^__Host-simlink=.+; Path=\/; HttpOnly; SameSite=Lax; Max-Age=7776000; Secure$/,
  );
  return {
    cookie: r.headers["set-cookie"].split(";")[0],
    origin,
    "x-csrf-token": r.json().csrfToken,
  };
}

test("all v1 operations are registered and the shared live contract runs on workerd", async (t) => {
  const mf = setup(t);
  const operations = routes(null, {})
    .filter((r) => r.path.startsWith("/api/v1/"))
    .map((r) => r.method + " " + r.path.slice(7).replaceAll(":id", "{id}"));
  const expected = Object.entries(spec.paths).flatMap(([path, methods]) =>
    Object.keys(methods).map((m) => m.toUpperCase() + " " + path),
  );
  assert.deepEqual(operations.sort(), expected.sort());
  await checkLiveContract({
    origin,
    password,
    inject: ({ url, method, headers, payload }) => request(mf, url, method, headers, payload),
  });
});

test("host, origin, CSRF, validation and body limits fail closed on workerd", async (t) => {
  const mf = setup(t);
  const other = "https://other.example";
  assert.equal((await mf.dispatchFetch(other + "/healthz")).status, 403);
  assert.equal((await request(mf, "/_simlink/transfer", "POST")).statusCode, 404);
  assert.equal((await request(mf, "/api/missing", "GET", { accept: "text/html" })).statusCode, 404);
  await api(mf, "/messages", "GET", {}, undefined, 401);
  await api(mf, "/auth/login", "POST", { origin: other }, { password }, 403);
  await api(mf, "/auth/login", "POST", { origin }, { password, extra: 1 }, 400);
  await api(mf, "/auth/login", "POST", { origin, "content-type": "text/plain" }, { password }, 415);
  await api(mf, "/auth/login", "POST", { origin }, { password: "x".repeat(131072) }, 413);
  const web = await login(mf);
  await api(mf, "/pairings", "POST", { ...web, "x-csrf-token": "bad" }, undefined, 403);
  await api(mf, "/pairings", "POST", { ...web, origin: other }, undefined, 403);
  await api(mf, "/messages?after=0&after=1", "GET", web, undefined, 400);
  await api(
    mf,
    "/device/messages",
    "POST",
    { "x-simlink-import": "invalid" },
    { eventId: "test", sender: "example", body: "", subscriptionId: null, receivedAt: 0 },
    400,
  );
  await api(mf, "/auth/logout", "POST", web);
  await api(mf, "/auth/session", "GET", web, undefined, 401);
  await api(mf, "/auth/resume", "POST", web, undefined, 401);
  for (let i = 0; i < 5; i++)
    await api(
      mf,
      "/auth/login",
      "POST",
      { origin },
      { password: "incorrect-example" },
      i === 4 ? 429 : 401,
    );
  const blocked = await request(mf, "/api/v1/auth/login", "POST", { origin }, { password });
  assert.equal(blocked.statusCode, 429);
  assert.ok(Number(blocked.headers["retry-after"]) > 0);
});

test("no public setup and no traffic while maintenance is enabled", async (t) => {
  for (const bindings of [{}, { TRANSFER_MODE: "import", TRANSFER_SECRET: randomUUID() }]) {
    await t.test("closed", async (t) => {
      const mf = setup(t, bindings);
      assert.equal((await request(mf, "/healthz")).statusCode, 503);
      assert.equal((await request(mf, "/_simlink/transfer", "POST")).statusCode, 404);
      await api(mf, "/auth/login", "POST", { origin }, { password }, 503);
    });
  }
});

test("durable pairing, event and send idempotency survive concurrency and object restart", async (t) => {
  const dir = await mkdtemp(join(tmpdir(), "simlink-test-"));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const opts = { resourcePersistencePath: dir };
  let mf = runtime({ ADMIN_PASSWORD: password }, opts);
  let web, device, serverId, sms, command, claimId;
  try {
    web = await login(mf);
    const invite = await api(mf, "/pairings", "POST", web);
    const attempts = await Promise.all(
      [1, 2].map(() =>
        request(
          mf,
          "/api/v1/device/pair",
          "POST",
          {},
          {
            pairingToken: invite.pairingToken,
            name: "Fictional",
            apiVersion: 1,
            installationId: randomUUID(),
          },
        ),
      ),
    );
    assert.deepEqual(attempts.map((a) => a.statusCode).sort(), [200, 400]);
    const phone = attempts.find((a) => a.statusCode === 200).json();
    serverId = phone.serverId;
    device = { authorization: "Bearer " + phone.deviceToken };
    const key = randomUUID();
    await api(mf, "/device/sims", "POST", device, {
      status: "available",
      sims: [{ key, subscriptionId: 1, slotIndex: 0, carrier: "Example" }],
    });
    const sim = (await api(mf, "/sims", "GET", web)).sims[0];
    await api(mf, "/sims/" + sim.id, "PATCH", web, { name: "Work", phoneNumber: "" });
    await api(mf, "/device/send-capability", "POST", device, { enabled: true });
    sms = {
      eventId: "shared",
      body: "Fixture",
      sender: "Example",
      subscriptionId: 1,
      simKey: key,
      receivedAt: Date.now(),
    };
    const acks = await Promise.all(
      Array.from({ length: 8 }, (_, i) =>
        api(
          mf,
          "/device/messages",
          "POST",
          i % 2 ? device : { ...device, "x-simlink-import": "manual" },
          sms,
        ),
      ),
    );
    assert.equal(acks.filter((a) => !a.duplicate).length, 1);
    assert.ok(acks.every((a) => a.sequence === 1));
    await api(mf, "/device/messages", "POST", device, { ...sms, body: "changed" }, 409);
    const input = {
      requestId: randomUUID(),
      simId: sim.id,
      body: "Fixture",
      recipient: "+12025550108",
    };
    const commands = await Promise.all([1, 2].map(() => api(mf, "/commands", "POST", web, input)));
    command = commands[0];
    assert.equal(commands[1].id, command.id);
    await api(mf, "/commands", "POST", web, { ...input, body: "changed" }, 409);
    const claims = await Promise.all(
      [1, 2].map(() =>
        api(mf, "/device/commands/claim", "POST", device, { requestId: randomUUID() }),
      ),
    );
    assert.equal(claims.filter((c) => c.command !== null).length, 1);
    claimId = claims.find((c) => c.command).command.claimRequestId;
    await api(mf, "/commands/" + command.id + "/cancel", "POST", web, undefined, 409);
  } finally {
    await mf.dispose();
  }
  mf = setup(t, {}, opts);
  assert.equal((await request(mf, "/.well-known/sim-gateway")).json().serverId, serverId);
  assert.equal((await api(mf, "/sims", "GET", web)).sims[0].name, "Work");
  assert.equal((await api(mf, "/device/messages", "POST", device, sms)).duplicate, true);
  assert.equal(
    (await api(mf, "/device/commands/claim", "POST", device, { requestId: claimId })).command.id,
    command.id,
  );
  const result = { claimRequestId: claimId, parts: [-1], rejection: null, interrupted: false };
  await api(mf, "/device/commands/" + command.id + "/result", "POST", device, result);
  assert.equal((await api(mf, "/commands", "GET", web)).commands[0].state, "sent");
  await login(mf);
});
