import test from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { readFileSync } from "node:fs";
import Ajv2020 from "ajv/dist/2020.js";
import { spec } from "./spec.mjs";
import { createApp } from "../../services/api/src/app.mjs";
import { initializeAdmin } from "../../services/api/src/modules/auth/credentials.mjs";

test("release versions match the API contract", () => {
  for (const file of ["package.json", "apps/web/package.json", "services/api/package.json"]) {
    const pkg = JSON.parse(readFileSync(new URL("../../" + file, import.meta.url)));
    assert.equal(pkg.version, spec.info.version);
  }
  for (const [module, appId] of [
    ["gateways/android", "dev.simlink.gateway"],
    ["apps/android", "dev.simlink.client"],
  ]) {
    const gradle = readFileSync(
      new URL("../../" + module + "/app/build.gradle.kts", import.meta.url),
      "utf8",
    );
    assert.equal(gradle.match(/versionName\s*=\s*"([^"]+)"/)?.[1], spec.info.version);
    assert.equal(gradle.match(/applicationId\s*=\s*"([^"]+)"/)?.[1], appId);
  }
  const project = readFileSync(new URL("../../apps/ios/project.yml", import.meta.url), "utf8");
  assert.equal(project.match(/MARKETING_VERSION:\s*"([^"]+)"/)?.[1], spec.info.version);
});

test("live v1 responses match generated models through pairing, sync and a send", async (t) => {
  const origin = "https://test.example";
  const app = createApp({ origin, pushSender: async () => {} });
  t.after(() => app.close());
  const ajv = new Ajv2020({ strict: false });
  const password = "fictional-test-password";
  await initializeAdmin(app.store, password);
  async function request(route, method, headers, payload, id) {
    const url = "/api/v1" + route.replace("{id}", id);
    const response = await app.inject({ method, url, headers, payload });
    assert.equal(response.statusCode, 200, route);
    const data = response.json();
    const schema =
      spec.paths[route][method.toLowerCase()].responses[200].content?.["application/json"].schema;
    if (schema) {
      const validate = ajv.compile({ components: spec.components, ...schema });
      assert.ok(validate(data), route + " " + ajv.errorsText(validate.errors));
    }
    return { data, headers: response.headers };
  }
  const login = await request("/auth/login", "POST", { origin }, { password });
  const web = {
    origin,
    cookie: login.headers["set-cookie"].split(";")[0],
    "x-csrf-token": login.data.csrfToken,
  };
  assert.deepEqual((await request("/push/native", "GET", web)).data, { apns: false, fcm: false });
  await request("/auth/session", "GET", web);
  await request("/auth/resume", "POST", web);
  await request("/auth/sessions", "GET", web);
  const { data: invite } = await request("/pairings", "POST", web);
  const { data: phone } = await request(
    "/device/pair",
    "POST",
    {},
    { pairingToken: invite.pairingToken, name: "Fictional", apiVersion: 1 },
  );
  const device = { authorization: "Bearer " + phone.deviceToken };
  await request("/devices", "GET", web);
  await request("/devices/recoverable", "GET", web);
  await request("/calls/status", "GET", web);
  const key = randomUUID();
  await request("/device/sims", "POST", device, {
    status: "available",
    sims: [{ key, subscriptionId: 1, slotIndex: 0, carrier: "Fictional" }],
  });
  const {
    data: { sims },
  } = await request("/sims", "GET", web);
  assert.equal(sims.length, 1);
  const sms = {
    eventId: "text",
    sender: "Example",
    body: "Fictional",
    receivedAt: Date.now(),
    subscriptionId: null,
  };
  const ack = await request("/device/messages", "POST", device, sms);
  const header = spec.paths["/device/messages"].post.parameters.find((p) => p.in === "header");
  assert.equal(header.name, "X-SIMLink-Import");
  assert.equal(header.required, false);
  assert.deepEqual(header.schema.enum, ["manual"]);
  const replay = await request(
    "/device/messages",
    "POST",
    { ...device, [header.name]: "manual" },
    sms,
  );
  assert.deepEqual(replay.data, { ...ack.data, duplicate: true });
  assert.equal((await request("/messages", "GET", web)).data.messages.length, 1);
  await request("/messages/reading", "PATCH", web, {
    messages: [{ sequence: 1, readVersion: 0 }],
    isRead: true,
  });
  await request("/messages/reading", "GET", web);
  await request("/messages/summary", "GET", web);
  await request("/device/calls", "POST", device, {
    eventId: "call",
    number: null,
    outcome: "missed",
    startedAt: Date.now(),
    durationSeconds: 0,
    simKey: null,
  });
  const {
    data: { calls },
  } = await request("/calls", "GET", web);
  await request("/calls/{id}", "GET", web, undefined, calls[0].sequence);
  await request("/calls/{id}/view", "POST", web, undefined, calls[0].sequence);
  await request("/push/notifications/status", "POST", web, { tags: ["message:1"] });
  await request("/device/send-capability", "POST", device, { enabled: true });
  const requestId = randomUUID(),
    claimRequestId = randomUUID();
  const { data: command } = await request("/commands", "POST", web, {
    requestId,
    simId: sims[0].id,
    recipient: "+12025550108",
    body: "Example",
    waitOffline: false,
  });
  await request("/commands/request/{id}", "GET", web, undefined, requestId);
  const claim = await request("/device/commands/claim", "POST", device, {
    requestId: claimRequestId,
  });
  assert.equal(claim.data.command.id, command.id);
  await request(
    "/device/commands/{id}/result",
    "POST",
    device,
    { claimRequestId, parts: [-1, null], rejection: null, interrupted: false },
    command.id,
  );
  assert.equal((await request("/commands", "GET", web)).data.commands[0].state, "unknown");
});

test("native client decoding fixtures match API v1 response schemas", () => {
  const payload = JSON.parse(
    readFileSync(new URL("../../packages/contracts/fixtures/mobile.json", import.meta.url)),
  );
  const ajv = new Ajv2020({ strict: false });
  for (const name of ["messages", "commands", "sims", "calls", "devices"]) {
    const reply = spec.paths["/" + name].get.responses[200].content["application/json"].schema;
    const validate = ajv.compile({ components: spec.components, ...reply.properties[name] });
    assert.ok(payload[name].length);
    assert.ok(validate(payload[name]), name + " " + ajv.errorsText(validate.errors));
  }
});
