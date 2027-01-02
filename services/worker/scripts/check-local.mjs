// Test Wrangler's actual assets binding with a disposable local config and DB.
import { strict as assert } from "node:assert";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { copyFile, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:net";
import { join, resolve } from "node:path";
import { tmpdir } from "node:os";
import { randomUUID } from "node:crypto";
import { setTimeout as delay } from "node:timers/promises";

const listener = createServer().listen(0, "127.0.0.1");
await once(listener, "listening");
const port = listener.address().port;
const origin = "http://127.0.0.1:" + port;
listener.close();
await once(listener, "close");
const dir = await mkdtemp(join(tmpdir(), "simlink-wrangler-"));
let child;
try {
  const config = JSON.parse(await readFile("wrangler.jsonc", "utf8"));
  config.assets.directory = resolve(config.assets.directory);
  delete config.$schema;
  await copyFile(config.main, join(dir, "worker.mjs"));
  config.main = "worker.mjs";
  config.dev.port = port;
  await writeFile(join(dir, "wrangler.jsonc"), JSON.stringify(config));
  const password = randomUUID();
  await writeFile(
    join(dir, ".dev.vars"),
    "PUBLIC_ORIGIN=" + origin + "\nADMIN_PASSWORD=" + password + "\n",
    { mode: 0o600 },
  );
  child = spawn(
    process.execPath,
    [
      resolve("node_modules/wrangler/bin/wrangler.js"),
      "dev",
      "--local",
      "--inspector-port",
      "0",
      "--log-level",
      "error",
    ],
    {
      cwd: dir,
      env: { ...process.env, WRANGLER_SEND_METRICS: "false", WRANGLER_HIDE_BANNER: "true" },
      stdio: ["ignore", "inherit", "inherit"],
    },
  );
  const get = async (path, init = {}) =>
    fetch(origin + path, { redirect: "error", signal: AbortSignal.timeout(5000), ...init });
  let health;
  for (let i = 0; i < 120 && child.exitCode === null; i++) {
    try {
      health = await get("/healthz");
      break;
    } catch {
      await delay(250);
    }
  }
  assert.equal(health?.status, 200, "Local Worker failed to start");
  const html = await readFile(join(config.assets.directory, "index.html"), "utf8");
  for (const path of ["/", "/index.html", "/inbox"]) {
    const page = await get(path, { headers: { accept: "text/html" } });
    assert.equal(page.status, 200, path);
    assert.equal(await page.text(), html);
  }
  for (const path of [
    "/sw.js",
    "/manifest.webmanifest",
    "/icons/icon-192.png",
    ...Array.from(html.matchAll(/"([/]assets[/][^"]+)"/g), (m) => m[1]),
  ]) {
    const asset = await get(path);
    assert.equal(asset.status, 200, path);
    assert.deepEqual(
      Buffer.from(await asset.arrayBuffer()),
      await readFile(join(config.assets.directory, path)),
    );
  }
  for (const path of [
    "/assets/missing.js",
    "/api/v1/missing",
    "/_simlink/transfer",
    "/.well-known/invalid",
  ]) {
    assert.equal((await get(path, { headers: { accept: "text/html" } })).status, 404, path);
  }
  assert.equal((await get("/api/v1/messages")).status, 401);
  const login = await get("/api/v1/auth/login", {
    method: "POST",
    headers: { origin, "content-type": "application/json" },
    body: JSON.stringify({ password }),
  });
  assert.equal(login.status, 200);
  const cookie = login.headers.get("set-cookie").split(";")[0];
  const inbox = await get("/api/v1/messages", { headers: { cookie } });
  assert.equal(inbox.status, 200);
  assert.equal(inbox.headers.get("cache-control"), "no-store");
  assert.deepEqual((await inbox.json()).messages, []);
  console.log("Wrangler local verified PWA assets, API isolation, cookie login and inbox");
} finally {
  if (child && child.exitCode === null && !child.signalCode) {
    const closed = once(child, "close");
    child.kill("SIGTERM");
    await closed;
  }
  await rm(dir, { recursive: true, force: true });
}
