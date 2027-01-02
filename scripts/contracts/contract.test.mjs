import test from "node:test";
import assert from "node:assert/strict";
import { checkLiveContract } from "./check-live.mjs";
import { readFileSync } from "node:fs";
import Ajv2020 from "ajv/dist/2020.js";
import { spec } from "./spec.mjs";
import { createApp } from "../../services/api/src/app.mjs";
import { initializeAdmin } from "../../services/api/src/modules/auth/credentials.mjs";

test("release versions match the API contract", () => {
  for (const file of [
    "package.json",
    "apps/web/package.json",
    "services/api/package.json",
    "services/worker/package.json",
  ]) {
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
  const password = "fictional-test-password";
  await initializeAdmin(app.store, password);
  await checkLiveContract({ inject: (request) => app.inject(request), origin, password });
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
