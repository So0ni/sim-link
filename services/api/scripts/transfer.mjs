import { createHash } from "node:crypto";
import { chmodSync, linkSync, lstatSync, mkdtempSync, rmSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { pathToFileURL } from "node:url";
import Database from "better-sqlite3";
import { openStore } from "../src/platform/store.mjs";
import {
  advance,
  beginImport,
  describe,
  finishImport,
  initialCursor,
  readJson,
  readPage,
  transferPending,
  validSecret,
  writePage,
} from "../../worker/src/transfer.mjs";

const check = (ok) => {
  if (!ok) throw new Error("Transfer rejected");
};

function client(origin, secret, send, local) {
  const url = new URL(origin);
  const loopback =
    local && url.protocol === "http:" && ["127.0.0.1", "[::1]"].includes(url.hostname);
  check(validSecret(secret) && (url.protocol === "https:" || loopback));
  check(origin === url.origin || origin === url.origin + "/");
  check(process.env.NODE_TLS_REJECT_UNAUTHORIZED !== "0");
  return async (op, params = {}) => {
    const response = await send(url.origin + "/_simlink/transfer", {
      method: "POST",
      redirect: "error",
      signal: AbortSignal.timeout(60_000),
      headers: { "content-type": "application/json", authorization: "Bearer " + secret },
      body: JSON.stringify({ op, ...params }),
    });
    check(response.status === 200 && !response.redirected);
    return readJson(response);
  };
}

function checkLocal(db) {
  check(db.pragma("user_version", { simple: true }) === 14 && !transferPending(db));
  check(db.pragma("integrity_check", { simple: true }) === "ok");
  check(!db.prepare("PRAGMA foreign_key_check").get());
}

async function push(path, remote) {
  const db = new Database(path, { readonly: true, fileMustExist: true });
  try {
    // A single pinned SQLite snapshot covers preflight, hashing and streaming.
    db.pragma("trusted_schema = OFF");
    db.exec("BEGIN");
    checkLocal(db);
    const meta = describe(db);
    let cursor = initialCursor(meta);
    while (cursor.index < meta.schema.length) {
      cursor = advance(meta, cursor, readPage(db, cursor.index, cursor.after));
    }
    const expected = cursor.digest;
    const resume = await remote("begin", { meta, expected });
    // Only resume an identical snapshot. Validate the checkpoint against a local replay.
    cursor = initialCursor(meta);
    while (cursor.digest !== resume.digest) {
      cursor = advance(meta, cursor, readPage(db, cursor.index, cursor.after));
    }
    while (cursor.index < meta.schema.length) {
      const rows = readPage(db, cursor.index, cursor.after);
      const previous = cursor.digest;
      cursor = advance(meta, cursor, rows);
      const saved = await remote("write", { previous, rows, next: cursor.digest });
      check(cursor.digest === saved.digest);
    }
    check(cursor.digest === expected);
    check((await remote("finish", { digest: expected })).digest === expected);
    return meta;
  } finally {
    db.close();
  }
}

function requireUnused(path) {
  for (const suffix of ["", "-wal", "-shm", "-journal"]) {
    check(!lstatSync(path + suffix, { throwIfNoEntry: false }));
  }
}

async function pull(path, remote) {
  requireUnused(path);
  const meta = await remote("manifest");
  const temp = mkdtempSync(join(dirname(path), ".simlink-transfer-"));
  const file = join(temp, "data.sqlite");
  try {
    const db = openStore(file);
    try {
      let cursor = beginImport(db, meta, null);
      while (cursor.index < meta.schema.length) {
        const { rows, checksum } = await remote("read", {
          index: cursor.index,
          after: cursor.after,
        });
        check(createHash("sha256").update(JSON.stringify(rows)).digest("hex") === checksum);
        cursor = writePage(db, cursor.digest, rows);
      }
      check(JSON.stringify(await remote("manifest")) === JSON.stringify(meta));
      finishImport(db, cursor.digest);
      checkLocal(db);
      db.pragma("wal_checkpoint(TRUNCATE)");
      check(db.pragma("journal_mode = DELETE", { simple: true }) === "delete");
    } finally {
      db.close();
    }
    // A private sibling directory allows atomic, no-clobber publication.
    chmodSync(file, 0o600);
    requireUnused(path);
    linkSync(file, path);
    return meta;
  } finally {
    rmSync(temp, { recursive: true, force: true });
  }
}

export async function transfer(direction, file, origin, { secret, send = fetch, local = false }) {
  check(typeof file === "string" && file.length > 0);
  check(direction === "push" || direction === "pull");
  const remote = client(origin, secret, send, local);
  const meta = await (direction === "push" ? push : pull)(resolve(file), remote);
  return { tables: meta.schema.length, rows: meta.counts.reduce((a, b) => a + b, 0) };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    check(process.argv.length === 5);
    const result = await transfer(...process.argv.slice(2), {
      secret: process.env.TRANSFER_SECRET,
      local: process.env.TRANSFER_ALLOW_LOCAL === "1",
    });
    console.log(
      `迁移完成，共 ${result.tables} 张表，${result.rows} 行。请关闭迁移模式并核对目标实例。`,
    );
  } catch {
    // Never print URLs, credentials, filenames, request bodies or SQL details.
    console.error("迁移未确认完成。请保持停写并按 docs/MIGRATION.md 排查后再切换。");
    process.exitCode = 1;
  }
}
