// Executed inside the API image by docker.sh. Only SQLite bytes go to backup stdout.
import { createHash } from "node:crypto";
import { createReadStream, createWriteStream } from "node:fs";
import { link, mkdtemp, readdir, rm } from "node:fs/promises";
import { pipeline } from "node:stream/promises";
import Database from "better-sqlite3";
import { openStore } from "./src/platform/store.mjs";

process.umask(0o077);
const [operation, expected] = process.argv.slice(1);
const database = "/data/simlink.sqlite";
const readOnly = { readonly: true, fileMustExist: true };

function verify(file) {
  const db = new Database(file, readOnly);
  try {
    db.pragma("trusted_schema = OFF");
    if (db.pragma("integrity_check", { simple: true }) !== "ok" ||
        db.pragma("foreign_key_check", { simple: true }) !== undefined)
      throw new Error("SQLite consistency check failed.");
    const version = db.pragma("user_version", { simple: true });
    const current = openStore(":memory:");
    try {
      if (version < 1 || version > current.pragma("user_version", { simple: true }))
        throw new Error("Incompatible database version.");
    } finally {
      current.close();
    }
    for (const table of ["admin", "devices", "messages", "sessions"]) {
      if (!db.prepare("SELECT 1 FROM sqlite_schema WHERE type='table' AND name=?").get(table))
        throw new Error("Not a SIMLink database.");
    }
  } finally {
    db.close();
  }
}

async function backup(file) {
  const db = new Database(database, readOnly);
  try {
    // SQLite's online backup API reads committed pages, including the active WAL.
    await db.backup(file);
  } finally {
    db.close();
  }
  verify(file);
  await pipeline(createReadStream(file), process.stdout);
}

async function restore(file, directory) {
  const hash = createHash("sha256");
  async function* verifyStream(source) {
    for await (const chunk of source) {
      hash.update(chunk);
      yield chunk;
    }
  }
  await pipeline(process.stdin, verifyStream, createWriteStream(file, { flags: "wx", mode: 0o600 }));
  if (hash.digest("hex") !== expected) throw new Error("Backup checksum mismatch.");
  verify(file);
  const entries = await readdir("/data");
  if (entries.length !== 1 || "/data/" + entries[0] !== directory)
    throw new Error("Destination changed while restoring.");
  // Same filesystem, atomic create-only. A concurrent database cannot be overwritten.
  await link(file, database);
}

if (process.env.DATABASE_PATH !== database) throw new Error("Unsupported database path.");
if (operation !== "backup" && operation !== "restore") throw new Error("Unknown operation.");
if (operation === "restore" && (await readdir("/data")).length)
  throw new Error("Refusing to restore into a non-empty /data volume.");
const directory = await mkdtemp("/data/.simlink-");
try {
  const file = directory + "/simlink.sqlite";
  if (operation === "backup") await backup(file);
  else await restore(file, directory);
} finally {
  await rm(directory, { recursive: true, force: true });
}
