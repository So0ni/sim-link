// Shared by the offline CLI and the SQLite Durable Object. The wire format contains
// only typed cells. No SQL or identifiers from a request are ever executed.
import { createHash, randomUUID, timingSafeEqual } from "node:crypto";

const tables = [
  "server_identity",
  "reading_clock",
  "admin",
  "sessions",
  "session_details",
  "pairings",
  "devices",
  "installations",
  "sims",
  "sim_history",
  "messages",
  "commands",
  "calls",
  "call_status",
  "push_identity",
  "push_subscriptions",
  "push_jobs",
  "native_subscriptions",
  "native_jobs",
  "limits",
  "login_failures",
];
const counters = ["messages", "calls"];
const maxRows = 64;
const pageBytes = 768 * 1024;
const bodyBytes = 1024 * 1024;
const encode = new TextEncoder();
const hash = (text) => createHash("sha256").update(text).digest("hex");
const json = JSON.stringify;
const validNumber = (x) => Number.isSafeInteger(x) && x >= 0;
const validDigest = (x) => typeof x === "string" && /^[a-f0-9]{64}$/.test(x);
const requireValid = (ok) => {
  if (!ok) throw new Error("Invalid transfer");
};

function columns(db, name) {
  requireValid(tables.includes(name));
  return db
    .prepare(`PRAGMA table_info("${name}")`)
    .all()
    .map((col) => col.name);
}

function sequence(db, name) {
  return db.prepare("SELECT seq FROM sqlite_sequence WHERE name=?").get(name)?.seq ?? 0;
}

export function describe(db) {
  const schema = tables.map((name) => [name, columns(db, name)]);
  const counts = tables.map((name) => db.prepare(`SELECT COUNT(*) AS n FROM "${name}"`).get().n);
  const sequences = counters.map((name) => sequence(db, name));
  const serverId = db.prepare("SELECT id FROM server_identity WHERE singleton=1").get()?.id;
  requireValid(counts.every(validNumber) && sequences.every(validNumber));
  return { version: 14, schema, counts, sequences, serverId };
}

function checkManifest(meta, target) {
  requireValid(meta.version === 14 && json(meta.schema) === json(target.schema));
  requireValid(Array.isArray(meta.counts) && meta.counts.length === tables.length);
  requireValid(Array.isArray(meta.sequences) && meta.sequences.length === counters.length);
  requireValid(meta.counts.every(validNumber) && meta.sequences.every(validNumber));
  requireValid(meta.counts[0] === 1 && meta.counts[1] === 1 && meta.counts[2] === 1);
  requireValid(typeof meta.serverId === "string" && meta.serverId.length > 0);
}

export function initialCursor(meta) {
  checkManifest(meta, meta);
  return { index: 0, after: 0, consumed: 0, digest: hash(json(meta)) };
}

// Keyset pagination preserves both explicit primary keys and implicit rowid tie breaks.
export function readPage(db, index, after, limit = maxRows) {
  requireValid(validNumber(index) && index < tables.length && validNumber(after));
  const name = tables[index];
  const fields = columns(db, name);
  const result = db
    .prepare(`SELECT rowid AS _row_id, * FROM "${name}" WHERE rowid>? ORDER BY rowid LIMIT ?`)
    .all(after, limit);
  const rows = [];
  let bytes = 0;
  for (const record of result) {
    const row = [record._row_id, ...fields.map((key) => record[key])];
    bytes += encode.encode(json(row)).length + 1;
    if (bytes > pageBytes) break;
    rows.push(row);
  }
  requireValid(rows.length);
  return rows;
}

// The chain covers table order, page boundaries, rowids, values, counts and high-water marks.
export function advance(meta, cursor, rows) {
  let { index, after, consumed, digest } = cursor;
  requireValid(
    index < tables.length && Array.isArray(rows) && rows.length && rows.length <= maxRows,
  );
  requireValid(rows.length + consumed <= meta.counts[index]);
  for (const row of rows) {
    requireValid(Array.isArray(row) && row.length === meta.schema[index][1].length + 1);
    requireValid(validNumber(row[0]) && row[0] > after);
    requireValid(row.every((v) => v === null || typeof v === "string" || Number.isSafeInteger(v)));
    after = row[0];
  }
  digest = hash(digest + json([index, rows]));
  consumed += rows.length;
  if (consumed === meta.counts[index]) {
    do {
      index++;
    } while (index < tables.length && !meta.counts[index]);
    after = consumed = 0;
  }
  return { index, after, consumed, digest };
}

export function transferPending(db) {
  return !!db
    .prepare("SELECT name FROM sqlite_master WHERE type='table' AND name='_sl_transfer'")
    .get();
}

function pending(db) {
  const state = db.prepare("SELECT state FROM _sl_transfer WHERE id=1").get();
  return JSON.parse(state.state);
}

export function beginImport(db, meta, expected) {
  return db.transaction(() => {
    requireValid(expected === null || validDigest(expected));
    if (transferPending(db)) {
      const state = pending(db);
      requireValid(expected && state.expected === expected && json(meta) === json(state.meta));
      return state.cursor;
    }
    const target = describe(db);
    checkManifest(meta, target);
    requireValid(target.counts.slice(2).every((n) => n === 0));
    requireValid(target.sequences.every((n) => n === 0));
    requireValid(!db.prepare("SELECT 1 FROM reading_clock WHERE version<>0").get());
    const cursor = initialCursor(meta);
    // Marker creation and removal of bootstrap identities commit together. A
    // pending marker must continue blocking normal traffic across deployments.
    db.exec("CREATE TABLE _sl_transfer (id INTEGER PRIMARY KEY CHECK(id=1), state TEXT NOT NULL)");
    db.prepare("INSERT INTO _sl_transfer VALUES(1,?)").run(json({ meta, expected, cursor }));
    db.exec("DELETE FROM server_identity");
    db.exec("DELETE FROM reading_clock");
    return cursor;
  })();
}

export function writePage(db, previous, rows, expectedPage = null) {
  return db.transaction(() => {
    const state = pending(db);
    const { cursor, meta } = state;
    requireValid(previous === cursor.digest);
    const next = advance(meta, cursor, rows);
    requireValid(expectedPage === null || next.digest === expectedPage);
    const name = tables[cursor.index];
    const fields = columns(db, name);
    const keys = ["rowid", ...fields].map((key) => '"' + key.replaceAll('"', '""') + '"');
    const insert = db.prepare(
      `INSERT INTO "${name}"(${keys.join(",")}) VALUES(${keys.map(() => "?").join(",")})`,
    );
    for (const row of rows) insert.run(...row);
    // Re-read before checkpointing to detect implicit type conversion or truncation.
    requireValid(json(readPage(db, cursor.index, cursor.after, rows.length)) === json(rows));
    state.cursor = next;
    db.prepare("UPDATE _sl_transfer SET state=? WHERE id=1").run(json(state));
    return next;
  })();
}

function restoreSequences(db, sequences) {
  // sqlite_sequence is read-only on some hosts. Advance it through AUTOINCREMENT,
  // including when the highest row was deleted or the entire table was emptied.
  for (const [index, name] of counters.entries()) {
    const wanted = sequences[index];
    const current = sequence(db, name);
    requireValid(current <= wanted);
    if (current === wanted) continue;
    const insert =
      name === "messages"
        ? "INSERT INTO messages(sequence,device_id,event_id,sender,body,received_at,synced_at) VALUES(?,?,?,'','',0,0)"
        : "INSERT INTO calls(sequence,device_id,event_id,outcome,started_at,duration_seconds,synced_at) VALUES(?,?,?,'',0,0,0)";
    db.prepare(insert).run(wanted, randomUUID(), randomUUID());
    db.prepare(`DELETE FROM "${name}" WHERE sequence=?`).run(wanted);
  }
}

export function finishImport(db, digest) {
  return db.transaction(() => {
    const { meta, expected, cursor } = pending(db);
    requireValid(cursor.index === tables.length && cursor.digest === digest);
    requireValid(expected === null || expected === digest);
    restoreSequences(db, meta.sequences);
    requireValid(json(describe(db)) === json(meta));
    requireValid(!db.prepare("PRAGMA foreign_key_check").get());
    db.exec("DROP TABLE _sl_transfer");
    return { digest };
  })();
}

export function validSecret(secret) {
  return typeof secret === "string" && /^[!-~]{32,256}$/.test(secret);
}

export async function readJson(message) {
  requireValid(Number(message.headers.get("content-length") || 0) <= bodyBytes);
  requireValid(message.headers.get("content-type")?.split(";")[0].trim() === "application/json");
  const reader = message.body.getReader();
  let bytes = 0,
    text = "";
  const decoder = new TextDecoder("utf-8", { fatal: true });
  try {
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      bytes += value.byteLength;
      requireValid(bytes <= bodyBytes);
      text += decoder.decode(value, { stream: true });
    }
    return JSON.parse(text + decoder.decode());
  } finally {
    reader.releaseLock();
  }
}

const reply = (data, status = 200) =>
  Response.json(data, {
    status,
    headers: { "cache-control": "no-store", "x-content-type-options": "nosniff" },
  });

export async function handleTransfer(request, env, db) {
  const url = new URL(request.url);
  const mode = env.TRANSFER_MODE;
  const secret = env.TRANSFER_SECRET;
  const authorization = request.headers.get("authorization") ?? "";
  if (
    request.method !== "POST" ||
    url.pathname !== "/_simlink/transfer" ||
    url.search ||
    env.PUBLIC_ORIGIN !== url.origin ||
    (url.protocol !== "https:" &&
      !(
        env.TRANSFER_ALLOW_LOCAL === "1" &&
        url.protocol === "http:" &&
        ["127.0.0.1", "[::1]"].includes(url.hostname)
      )) ||
    !["import", "export"].includes(mode) ||
    !validSecret(secret) ||
    secret === env.ADMIN_PASSWORD ||
    !timingSafeEqual(encode.encode(hash(authorization)), encode.encode(hash("Bearer " + secret)))
  ) {
    return reply({ error: "unavailable" }, 404);
  }
  try {
    const data = await readJson(request);
    if (mode === "export" && !transferPending(db)) {
      if (data.op === "manifest") return reply(describe(db));
      if (data.op === "read") {
        const rows = readPage(db, data.index, data.after);
        return reply({ rows, checksum: hash(json(rows)) });
      }
    }
    if (mode === "import" && !env.ADMIN_PASSWORD) {
      if (data.op === "begin" && validDigest(data.expected)) {
        return reply(beginImport(db, data.meta, data.expected));
      }
      if (data.op === "write" && validDigest(data.next))
        return reply(writePage(db, data.previous, data.rows, data.next));
      if (data.op === "finish") return reply(finishImport(db, data.digest));
    }
    return reply({ error: "unavailable" }, 409);
  } catch {
    // Never return request contents, provider errors, SQL or row data.
    return reply({ error: "transfer_rejected" }, 409);
  }
}
