import test from "node:test";
import assert from "node:assert/strict";
import {
  existsSync,
  mkdtempSync,
  readFileSync,
  readdirSync,
  rmSync,
  statSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import { createHash } from "node:crypto";
import { openStore } from "../src/platform/store.mjs";
import { initializeAdmin, verifyPassword } from "../src/modules/auth/credentials.mjs";
import { createAuthService } from "../src/modules/auth/service.mjs";
import { createDeviceService } from "../src/modules/devices/service.mjs";
import { hash } from "../src/platform/crypto.mjs";
import { transfer } from "../scripts/transfer.mjs";
import { describe, handleTransfer, transferPending } from "../../worker/src/transfer.mjs";

const origin = "https://migration.example.test";
const secret = "fictional-migration-only-never-deploy";
const password = "fictional admin password";
const webSession = "sample".padEnd(43, "a");
const deviceToken = "sample".padEnd(43, "b");

function fixture(t) {
  const dir = mkdtempSync(join(tmpdir(), "simlink-transfer-test-"));
  const db = openStore(":memory:");
  const source = join(dir, "source.sqlite");
  const output = join(dir, "pulled.sqlite");
  const env = { PUBLIC_ORIGIN: origin, TRANSFER_MODE: "import", TRANSFER_SECRET: secret };
  const send = (url, options) => handleTransfer(new Request(url, options), env, db);
  const options = { secret, send };
  const post = (data, token = secret) =>
    send(origin + "/_simlink/transfer", {
      method: "POST",
      headers: { "content-type": "application/json", authorization: "Bearer " + token },
      body: JSON.stringify(data),
    });
  t.after(() => {
    db.close();
    rmSync(dir, { recursive: true, force: true });
  });
  return { db, dir, source, output, env, send, post, options };
}

async function seed(file) {
  const db = openStore(file);
  try {
    await initializeAdmin(db, password);
    db.prepare(
      "INSERT INTO devices(id,name,token_hash,created_at) VALUES('dev','虚构网关',?,100)",
    ).run(hash(deviceToken));
    db.prepare("INSERT INTO sessions VALUES(?,'web',100000,10)").run(hash(webSession));
    db.exec(`
      UPDATE reading_clock SET version=81;
      INSERT INTO session_details VALUES('web','Test browser',0,10);
      INSERT INTO pairings VALUES('sample-hash',20000,'dev');
      INSERT INTO installations VALUES('install','dev','虚构网关');
      INSERT INTO sims VALUES('a','dev','key-a',1,0,'carrier','sample','', 'active',20);
      INSERT INTO sims VALUES('b','dev','key-b',2,1,'carrier','sample','', 'active',21);
      INSERT INTO sim_history VALUES('a','b');
      INSERT INTO commands VALUES('cmd','request','dev','a','key-a',1,0,'+12025550122',
        '虚构发件',100,9000,'claimed',0,'claim',123,NULL,NULL,NULL,0);
      INSERT INTO calls VALUES(25,'dev','test-call',NULL,'missed',200,0,NULL,201,NULL);
      DELETE FROM calls;
      INSERT INTO call_status VALUES('dev',1,1,333,0,334);
      INSERT INTO push_identity VALUES(1,'fictional-public','fictional-private');
      INSERT INTO push_subscriptions VALUES('sub','web','https://sample.example.test','demo','auth',1,0);
      INSERT INTO push_jobs(id,subscription_id,event_key,url,sender,created_at,expires_at,next_at) VALUES('job','sub','message:1','/','sample',1,2,3);
      INSERT INTO native_subscriptions VALUES('native','web','apns','mock-token',2);
      INSERT INTO native_jobs(subscription_id,event_key,created_at,expires_at,next_at) VALUES('native','message:1',1,2,3);
      INSERT INTO limits VALUES('fixture',3,9000);
      INSERT INTO login_failures VALUES('fictional',1,0,10000);
    `);
    const insert = db.prepare(
      "INSERT INTO messages(device_id,event_id,sender,body,received_at,synced_at,read_version) VALUES('dev',?,'Example',?,1,2,81)",
    );
    db.transaction(() => {
      for (let n = 1; n <= 140; n++)
        insert.run("m" + n, n < 32 ? "样例".repeat(6500) : "虚构短信 " + n);
      db.exec("DELETE FROM messages WHERE sequence IN (9,139,140)");
    })();
  } finally {
    db.close();
  }
}

// Compare all cells and implicit ordering without ever dumping a database row in assertion output.
function snapshot(db) {
  const meta = describe(db);
  const checksum = createHash("sha256").update(JSON.stringify(meta));
  for (const [name] of meta.schema) {
    for (const row of db.prepare(`SELECT rowid AS _id,* FROM "${name}" ORDER BY rowid`).iterate()) {
      checksum.update(JSON.stringify(row));
    }
  }
  return checksum.digest("hex");
}

test("v14 round trip preserves every table, identity, device token, web session and deleted high-water marks", async (t) => {
  const { source, output, env, db, options, send } = fixture(t);
  await seed(source);
  let pages = 0;
  const result = await transfer("push", source, origin, {
    secret,
    async send(url, init) {
      assert.equal(init.redirect, "error");
      assert.ok(Buffer.byteLength(init.body) < 1024 * 1024);
      if (JSON.parse(init.body).op === "write") pages++;
      return send(url, init);
    },
  });
  assert.equal(result.tables, 21);
  assert.ok(pages > 21);
  assert.equal(transferPending(db), false);
  const sourceDb = openStore(source);
  t.after(() => sourceDb.close());
  assert.equal(snapshot(db), snapshot(sourceDb));
  assert.equal(
    sourceDb
      .prepare(
        "SELECT COUNT(*) AS n FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'",
      )
      .get().n,
    result.tables,
  );
  await assert.rejects(transfer("push", source, origin, options));
  env.TRANSFER_MODE = "export";
  await transfer("pull", output, origin, options);
  assert.equal(statSync(output).mode & 0o777, 0o600);
  const restored = openStore(output);
  t.after(() => restored.close());
  assert.equal(snapshot(restored), snapshot(sourceDb));
  assert.ok(await verifyPassword(restored.prepare("SELECT * FROM admin").get(), password));
  assert.equal(createAuthService(restored, () => 1000).read(webSession).id, "web");
  assert.equal(
    createDeviceService(restored, () => 1000, origin).authenticate(deviceToken).id,
    "dev",
  );
  assert.equal(
    restored
      .prepare(
        "INSERT INTO calls(device_id,event_id,outcome,started_at,duration_seconds,synced_at) VALUES('dev','new','missed',5,0,6)",
      )
      .run().lastInsertRowid,
    26,
  );
  assert.equal(
    restored
      .prepare(
        "INSERT INTO messages(device_id,event_id,sender,body,received_at,synced_at) VALUES('dev','new','Sample','Example',5,6)",
      )
      .run().lastInsertRowid,
    141,
  );
});

test("interrupted import remains sealed, refuses wrong pages, and resumes only from identical source", async (t) => {
  const { source, output, env, db, send, options, post } = fixture(t);
  await seed(source);
  let lostPage;
  await assert.rejects(
    transfer("push", source, origin, {
      secret,
      async send(url, init) {
        const data = JSON.parse(init.body);
        const response = await send(url, init);
        if (data.op === "write" && !lostPage) {
          lostPage = data;
          throw new Error("simulated lost response");
        }
        return response;
      },
    }),
  );
  assert.equal(transferPending(db), true);
  assert.equal((await post(lostPage)).status, 409);
  assert.equal((await post({ op: "finish", digest: "0".repeat(64) })).status, 409);
  env.TRANSFER_MODE = "export";
  await assert.rejects(transfer("pull", output, origin, options));
  assert.equal(existsSync(output), false);
  env.TRANSFER_MODE = "import";
  const changed = openStore(source);
  changed.exec("UPDATE reading_clock SET version=82");
  await assert.rejects(transfer("push", source, origin, options));
  changed.exec("UPDATE reading_clock SET version=81");
  changed.close();
  await transfer("push", source, origin, options);
  assert.equal(transferPending(db), false);
});

test("strict maintenance mode, independent secret, direction, origin, size and no-clobber checks", async (t) => {
  const { source, output, env, db, post, options } = fixture(t);
  await seed(source);
  const request = { op: "manifest" };
  assert.equal((await post(request)).status, 409);
  env.TRANSFER_MODE = "export";
  assert.equal((await post(request, "other")).status, 404);
  env.TRANSFER_MODE = "";
  assert.equal((await post(request)).status, 404);
  env.TRANSFER_MODE = "export";
  env.TRANSFER_SECRET = "weak";
  assert.equal((await post(request, "weak")).status, 404);
  env.TRANSFER_SECRET = secret;
  env.PUBLIC_ORIGIN = "https://wrong.example.test";
  assert.equal((await post(request)).status, 404);
  env.PUBLIC_ORIGIN = origin;
  assert.equal((await post({ ...request, extra: "x".repeat(1024 * 1024) })).status, 409);
  assert.equal(
    (await post({ op: "read", index: "admin; DROP TABLE admin", after: 0 })).status,
    409,
  );
  assert.equal((await post(request)).headers.get("cache-control"), "no-store");
  env.TRANSFER_MODE = "import";
  env.ADMIN_PASSWORD = password;
  await assert.rejects(transfer("push", source, origin, options));
  assert.equal(transferPending(db), false);
  delete env.ADMIN_PASSWORD;
  db.exec("INSERT INTO devices(id,name,token_hash,created_at) VALUES('existing','Test','demo',1)");
  await assert.rejects(transfer("push", source, origin, options));
  assert.equal(db.prepare("SELECT COUNT(*) AS n FROM devices").get().n, 1);
  writeFileSync(output, "unchanged");
  env.TRANSFER_MODE = "export";
  await assert.rejects(transfer("pull", output, origin, options));
  assert.equal(readFileSync(output, "utf8"), "unchanged");
});

test("refuses unsafe URLs, old schemas and failed downloads without revealing arguments", async (t) => {
  const { source, output, dir, env, send, options } = fixture(t);
  let requests = 0;
  for (const url of [
    "http://remote.example.test",
    "https://user:secret@example.test",
    "https://example.test/other",
    "http://127.0.0.1:8787",
    origin + "?q=demo",
  ]) {
    await assert.rejects(
      transfer("pull", output, url, {
        ...options,
        send() {
          requests++;
        },
      }),
    );
  }
  assert.equal(requests, 0);
  const wrong = openStore(source);
  wrong.pragma("user_version = 13");
  await assert.rejects(transfer("push", source, origin, options));
  wrong.pragma("user_version = 14");
  wrong.close();
  await seed(source);
  await transfer("push", source, origin, options);
  env.TRANSFER_MODE = "export";
  await assert.rejects(
    transfer("pull", output, origin, {
      secret,
      async send(url, init) {
        if (JSON.parse(init.body).op === "read")
          return Response.json({ rows: [], checksum: "invalid" });
        return send(url, init);
      },
    }),
  );
  assert.ok(readdirSync(dir).every((name) => name.startsWith("source.sqlite")));
  const script = fileURLToPath(new URL("../scripts/transfer.mjs", import.meta.url));
  const cli = spawnSync(process.execPath, [script, "pull", output, origin + "?" + secret], {
    env: { TRANSFER_SECRET: secret },
    encoding: "utf8",
  });
  assert.equal(cli.status, 1);
  assert.ok(!cli.stderr.includes(secret) && !cli.stderr.includes(output) && !cli.stdout);
});
