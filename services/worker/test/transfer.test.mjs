import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createApp } from "../../api/src/app.mjs";
import { initializeAdmin } from "../../api/src/modules/auth/credentials.mjs";
import { transfer } from "../../api/scripts/transfer.mjs";
import { runtime, origin, password } from "./runtime.mjs";

test("real Durable Object SQLite resumes a sealed import and round-trips Docker sessions and paired devices", async (t) => {
  const dir = mkdtempSync(join(tmpdir(), "simlink-worker-transfer-"));
  const source = join(dir, "source.sqlite");
  const output = join(dir, "download.sqlite");
  const secret = "migration-test-only-not-for-real-deployments";
  let mf;
  t.after(async () => {
    await mf?.dispose();
    rmSync(dir, { recursive: true, force: true });
  });
  async function restart(mode) {
    await mf?.dispose();
    mf = runtime(mode ? { TRANSFER_MODE: mode, TRANSFER_SECRET: secret } : {}, {
      resourcePersistencePath: join(dir, "storage"),
    });
  }
  const send = async (url, init) => {
    const response = await mf.dispatchFetch(url, init);
    if (response.status !== 200)
      throw new Error(
        "Worker transfer failed on " + JSON.parse(init.body).op + " (" + response.status + ")",
      );
    return response;
  };
  const options = { secret, send };
  const sourceApi = createApp({ origin, database: source });
  let cookie, device, publicKey;
  try {
    await initializeAdmin(sourceApi.store, password);
    const login = await sourceApi.inject({
      method: "POST",
      url: "/api/v1/auth/login",
      headers: { origin },
      payload: { password },
    });
    cookie = login.headers["set-cookie"].split(";")[0];
    const invite = await sourceApi.inject({
      method: "POST",
      url: "/api/v1/pairings",
      headers: { origin, cookie, "x-csrf-token": login.json().csrfToken },
    });
    const pair = await sourceApi.inject({
      method: "POST",
      url: "/api/v1/device/pair",
      payload: { pairingToken: invite.json().pairingToken, name: "Fixture", apiVersion: 1 },
    });
    assert.equal(pair.statusCode, 200);
    device = pair.json();
    publicKey = sourceApi.store.prepare("SELECT public_key FROM push_identity").get().public_key;
    const insert = sourceApi.store.prepare(
      "INSERT INTO messages(device_id,event_id,sender,body,received_at,synced_at) VALUES(?,?,'example','虚构样例',1,2)",
    );
    for (let i = 1; i <= 132; i++) insert.run(device.deviceId, "sample-" + i);
    sourceApi.store.exec("DELETE FROM messages WHERE sequence>=130");
    sourceApi.store.exec(
      "INSERT INTO calls VALUES(120,'dev','fictional',NULL,'missed',100,0,NULL,120,NULL)",
    );
    sourceApi.store.exec("DELETE FROM calls");
  } finally {
    await sourceApi.close();
  }

  await restart("import");
  assert.equal((await mf.dispatchFetch(origin + "/healthz")).status, 503);
  let interrupted = false;
  await assert.rejects(
    transfer("push", source, origin, {
      secret,
      async send(url, init) {
        const result = await send(url, init);
        if (JSON.parse(init.body).op === "write") {
          interrupted = true;
          await result.arrayBuffer();
          throw new Error("lost response");
        }
        return result;
      },
    }),
  );
  assert.equal(interrupted, true);
  await restart();
  assert.equal((await mf.dispatchFetch(origin + "/healthz")).status, 503);
  await restart("import");
  await transfer("push", source, origin, options);
  await assert.rejects(transfer("push", source, origin, options));
  await restart();
  assert.equal(
    (await mf.dispatchFetch(origin + "/_simlink/transfer", { method: "POST" })).status,
    404,
  );
  const session = await mf.dispatchFetch(origin + "/api/v1/auth/session", { headers: { cookie } });
  assert.equal(session.status, 200);
  const payload = {
    eventId: "after-migration",
    sender: "Example",
    body: "Synthetic",
    subscriptionId: 1,
    receivedAt: 1000,
  };
  const authorization = "Bearer " + device.deviceToken;
  const sms = await mf.dispatchFetch(origin + "/api/v1/device/messages", {
    method: "POST",
    headers: { "content-type": "application/json", authorization },
    body: JSON.stringify(payload),
  });
  assert.equal(sms.status, 200);
  assert.equal((await sms.json()).sequence, 133);

  await restart("export");
  await transfer("pull", output, origin, options);
  const app = createApp({ origin, database: output });
  try {
    assert.equal(
      (await app.inject({ url: "/api/v1/auth/session", headers: { cookie } })).statusCode,
      200,
    );
    const replay = await app.inject({
      method: "POST",
      url: "/api/v1/device/messages",
      headers: { authorization },
      payload,
    });
    assert.equal(replay.json().duplicate, true);
    assert.equal(replay.json().sequence, 133);
    assert.equal(app.store.prepare("SELECT COUNT(*) AS n FROM messages").get().n, 130);
    assert.equal(app.store.prepare("SELECT id FROM server_identity").get().id, device.serverId);
    assert.ok(
      app.store.prepare("SELECT public_key FROM push_identity").get().public_key === publicKey,
    );
    assert.equal(
      app.store.prepare("SELECT seq FROM sqlite_sequence WHERE name='calls'").get().seq,
      120,
    );
  } finally {
    await app.close();
  }
});
