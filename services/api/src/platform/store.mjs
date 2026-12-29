import { randomUUID } from "node:crypto";
import Database from "better-sqlite3";
import { mkdirSync } from "node:fs";
import { dirname } from "node:path";

export function openStore(path) {
  if (path !== ":memory:") mkdirSync(dirname(path), { recursive: true, mode: 0o700 });
  const db = new Database(path);
  db.pragma("journal_mode = WAL");
  db.pragma("foreign_keys = ON");
  db.pragma("busy_timeout = 5000");
  const version = db.pragma("user_version", { simple: true });
  if (version > 14) {
    db.close();
    throw new Error("Database is newer than this server");
  }
  if (version === 0)
    db.transaction(() => {
      db.exec(`
      CREATE TABLE admin (id INTEGER PRIMARY KEY CHECK(id=1), salt TEXT NOT NULL, password_hash TEXT NOT NULL);
      CREATE TABLE sessions (hash TEXT PRIMARY KEY, id TEXT UNIQUE NOT NULL, expires_at INTEGER NOT NULL, renewed_at INTEGER NOT NULL);
      CREATE TABLE pairings (hash TEXT PRIMARY KEY, expires_at INTEGER NOT NULL);
      CREATE TABLE devices (id TEXT PRIMARY KEY, name TEXT NOT NULL, token_hash TEXT UNIQUE NOT NULL, created_at INTEGER NOT NULL, revoked_at INTEGER);
      CREATE TABLE messages (sequence INTEGER PRIMARY KEY AUTOINCREMENT, device_id TEXT NOT NULL REFERENCES devices(id), event_id TEXT NOT NULL,
        sender TEXT NOT NULL, body TEXT NOT NULL, subscription_id INTEGER, received_at INTEGER NOT NULL, synced_at INTEGER NOT NULL,
        UNIQUE(device_id, event_id));
      CREATE TABLE limits (key TEXT PRIMARY KEY, count INTEGER NOT NULL, expires_at INTEGER NOT NULL);
      PRAGMA user_version = 1;
    `);
    })();
  if (version < 2)
    db.transaction(() => {
      // Messages retain their immutable source ID after device credentials are removed.
      const sequence =
        db.prepare("SELECT seq FROM sqlite_sequence WHERE name='messages'").get()?.seq ?? 0;
      db.exec(`
      ALTER TABLE devices ADD COLUMN last_seen_at INTEGER;
      CREATE TABLE messages_v2 (sequence INTEGER PRIMARY KEY AUTOINCREMENT, device_id TEXT NOT NULL, event_id TEXT NOT NULL,
        sender TEXT NOT NULL, body TEXT NOT NULL, subscription_id INTEGER, received_at INTEGER NOT NULL, synced_at INTEGER NOT NULL,
        UNIQUE(device_id, event_id));
      INSERT INTO messages_v2 SELECT * FROM messages;
      DROP TABLE messages;
      ALTER TABLE messages_v2 RENAME TO messages;
      DELETE FROM devices WHERE revoked_at IS NOT NULL;
      PRAGMA user_version = 2;
    `);
      db.prepare("UPDATE sqlite_sequence SET seq=MAX(seq, ?) WHERE name='messages'").run(sequence);
    })();
  if (version < 3)
    db.transaction(() => {
      db.exec(`
      CREATE TABLE sims (id TEXT PRIMARY KEY,device_id TEXT NOT NULL,local_key TEXT NOT NULL,
        subscription_id INTEGER NOT NULL,slot_index INTEGER NOT NULL,carrier TEXT NOT NULL,
        name TEXT NOT NULL DEFAULT '',phone_number TEXT NOT NULL DEFAULT '',state TEXT NOT NULL,reported_at INTEGER NOT NULL,
        UNIQUE(device_id,local_key));
      ALTER TABLE devices ADD COLUMN inventory_status TEXT;
      ALTER TABLE devices ADD COLUMN inventory_at INTEGER;
      ALTER TABLE messages ADD COLUMN sim_key TEXT;
      PRAGMA user_version=3;
    `);
    })();
  if (version < 4)
    db.transaction(() => {
      db.exec(`
      CREATE TABLE server_identity (singleton INTEGER PRIMARY KEY CHECK(singleton=1),id TEXT NOT NULL);
      CREATE TABLE installations (id TEXT PRIMARY KEY,device_id TEXT UNIQUE NOT NULL,name TEXT NOT NULL);
      ALTER TABLE pairings ADD COLUMN target_device_id TEXT;
      PRAGMA user_version=4;
    `);
      db.prepare("INSERT INTO server_identity VALUES(1,?)").run(randomUUID());
    })();
  if (version < 5)
    db.transaction(() => {
      db.exec(`
      ALTER TABLE messages ADD COLUMN is_read INTEGER NOT NULL DEFAULT 0 CHECK(is_read IN (0,1));
      ALTER TABLE messages ADD COLUMN read_version INTEGER NOT NULL DEFAULT 0;
      CREATE INDEX messages_read_version ON messages(read_version);
      CREATE TABLE reading_clock (singleton INTEGER PRIMARY KEY CHECK(singleton=1),version INTEGER NOT NULL);
      INSERT INTO reading_clock VALUES(1,0);
      PRAGMA user_version=5;
    `);
    })();
  if (version < 6)
    db.transaction(() => {
      db.exec(`
      ALTER TABLE devices ADD COLUMN send_capability INTEGER NOT NULL DEFAULT 0;
      ALTER TABLE devices ADD COLUMN send_capability_at INTEGER;
      CREATE TABLE commands (id TEXT PRIMARY KEY,request_id TEXT UNIQUE NOT NULL,device_id TEXT NOT NULL,
        sim_id TEXT NOT NULL,sim_key TEXT NOT NULL,subscription_id INTEGER NOT NULL,slot_index INTEGER NOT NULL,
        recipient TEXT NOT NULL,body TEXT NOT NULL,created_at INTEGER NOT NULL,expires_at INTEGER NOT NULL,
        state TEXT NOT NULL,wait_offline INTEGER NOT NULL,claim_request_id TEXT,claimed_at INTEGER,reported_at INTEGER,
        reason TEXT,parts TEXT,interrupted INTEGER NOT NULL DEFAULT 0,UNIQUE(device_id,claim_request_id));
      CREATE INDEX commands_pending ON commands(device_id,state,created_at);
      PRAGMA user_version=6;
    `);
    })();
  if (version < 7)
    db.transaction(() => {
      db.exec(`
      CREATE TABLE push_identity (singleton INTEGER PRIMARY KEY CHECK(singleton=1), public_key TEXT NOT NULL, private_key TEXT NOT NULL);
      CREATE TABLE push_subscriptions (id TEXT PRIMARY KEY, session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
        endpoint TEXT UNIQUE NOT NULL, p256dh TEXT NOT NULL, auth TEXT NOT NULL, created_at INTEGER NOT NULL);
      CREATE TABLE push_jobs (id TEXT PRIMARY KEY, subscription_id TEXT NOT NULL REFERENCES push_subscriptions(id) ON DELETE CASCADE,
        event_key TEXT NOT NULL, url TEXT NOT NULL, sender TEXT NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL,
        state TEXT NOT NULL DEFAULT 'pending', attempts INTEGER NOT NULL DEFAULT 0, next_at INTEGER NOT NULL,
        last_at INTEGER, result TEXT, UNIQUE(subscription_id,event_key));
      CREATE INDEX push_jobs_due ON push_jobs(state,next_at);
      PRAGMA user_version=7;
    `);
    })();
  if (version < 8)
    db.transaction(() => {
      db.exec(`CREATE TABLE login_failures (source TEXT PRIMARY KEY, failures INTEGER NOT NULL,
      blocked_until INTEGER NOT NULL, expires_at INTEGER NOT NULL);
      CREATE INDEX login_failures_expiry ON login_failures(expires_at);
      PRAGMA user_version=8;`);
    })();
  if (version < 9)
    db.transaction(() => {
      db.exec(`CREATE TABLE session_details (session_id TEXT PRIMARY KEY REFERENCES sessions(id) ON DELETE CASCADE,
      name TEXT NOT NULL, created_at INTEGER, last_active_at INTEGER);
      PRAGMA user_version=9;`);
    })();
  if (version < 10)
    db.transaction(() => {
      db.exec(`ALTER TABLE push_jobs ADD COLUMN accepted_at INTEGER;
      ALTER TABLE push_jobs ADD COLUMN worker_received_at INTEGER;
      ALTER TABLE push_jobs ADD COLUMN notification_shown_at INTEGER;
      PRAGMA user_version=10;`);
    })();
  if (version < 11)
    db.transaction(() => {
      db.exec(`ALTER TABLE push_subscriptions ADD COLUMN preview_length INTEGER NOT NULL DEFAULT 0 CHECK(preview_length BETWEEN 0 AND 200);
      PRAGMA user_version=11;`);
    })();
  if (version < 12)
    db.transaction(() => {
      db.exec(`CREATE TABLE calls (sequence INTEGER PRIMARY KEY AUTOINCREMENT, device_id TEXT NOT NULL,
      event_id TEXT NOT NULL, number TEXT, outcome TEXT NOT NULL, started_at INTEGER NOT NULL,
      duration_seconds INTEGER NOT NULL, sim_key TEXT, synced_at INTEGER NOT NULL, viewed_at INTEGER,
      UNIQUE(device_id,event_id));
      CREATE TABLE call_status (device_id TEXT PRIMARY KEY, enabled INTEGER NOT NULL, permission INTEGER NOT NULL,
      checked_at INTEGER, pending INTEGER NOT NULL, reported_at INTEGER NOT NULL);
      PRAGMA user_version=12;`);
    })();
  if (version < 13)
    db.transaction(() => {
      db.exec(`CREATE TABLE sim_history (
        source_id TEXT PRIMARY KEY REFERENCES sims(id),
        target_id TEXT NOT NULL REFERENCES sims(id),
        CHECK(source_id <> target_id)
      );
      PRAGMA user_version=13;`);
    })();
  if (version < 14)
    db.transaction(() => {
      db.exec(`CREATE TABLE native_subscriptions (
        id TEXT PRIMARY KEY,
        session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
        platform TEXT NOT NULL CHECK(platform IN ('apns','fcm')),
        token TEXT NOT NULL, created_at INTEGER NOT NULL,
        UNIQUE(platform,token), UNIQUE(session_id,platform)
      );
      CREATE TABLE native_jobs (
        subscription_id TEXT NOT NULL REFERENCES native_subscriptions(id) ON DELETE CASCADE,
        event_key TEXT NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL,
        action TEXT NOT NULL DEFAULT 'alert' CHECK(action IN ('alert','dismiss')),
        state TEXT NOT NULL DEFAULT 'pending', attempts INTEGER NOT NULL DEFAULT 0, next_at INTEGER NOT NULL,
        PRIMARY KEY(subscription_id,event_key)
      );
      CREATE INDEX native_jobs_due ON native_jobs(state,next_at);
      CREATE INDEX native_jobs_event ON native_jobs(event_key);
      PRAGMA user_version=14;`);
    })();
  return db;
}
