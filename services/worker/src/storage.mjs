import { randomUUID } from "node:crypto";
import { ddl, version } from "../generated/schema.mjs";

// Keep service transactions synchronous. No request or network await is allowed
// inside transactionSync; output gates hold responses until the writes commit.
export function openDurableStore(storage) {
  const sql = storage.sql;
  function exec(statement, ...values) {
    return sql.exec(statement, ...values).toArray();
  }
  if (!exec("SELECT 1 FROM sqlite_schema WHERE name='_sl_schema'").length) {
    storage.transactionSync(() => {
      exec("CREATE TABLE _sl_schema (version INTEGER NOT NULL)");
      for (const statement of ddl) exec(statement);
      // Avoid scanning command and notification history on each write.
      exec("CREATE INDEX _sl_pending ON commands(expires_at) WHERE state='pending'");
      exec("CREATE INDEX _sl_web_cleanup ON push_jobs(created_at) WHERE state!='pending'");
      exec("CREATE INDEX _sl_native_cleanup ON native_jobs(created_at)");
      exec("INSERT INTO server_identity VALUES(1,?)", randomUUID());
      exec("INSERT INTO reading_clock VALUES(1,0)");
      exec("INSERT INTO _sl_schema VALUES(?)", version);
    });
  }
  if (exec("SELECT version FROM _sl_schema")[0]?.version !== version) {
    throw Error("Incompatible Durable Object schema");
  }
  return {
    exec,
    prepare(statement) {
      return {
        all: (...args) => exec(statement, ...args),
        get: (...args) => exec(statement, ...args)[0],
        run(...args) {
          exec(statement, ...args);
          // Capture both before the next statement, including nested transactions.
          return exec("SELECT changes() AS changes, last_insert_rowid() AS lastInsertRowid")[0];
        },
      };
    },
    transaction(fn) {
      return (...args) => storage.transactionSync(() => fn(...args));
    },
  };
}
