import { mkdirSync, writeFileSync } from "node:fs";
import Ajv from "ajv";
import standalone from "ajv/dist/standalone/index.js";
import { openStore } from "../../api/src/platform/store.mjs";
import { routes } from "../src/routes.mjs";

mkdirSync("generated", { recursive: true });
// Never embed database contents, generated server IDs or default credentials.
const db = openStore(":memory:");
try {
  const version = db.pragma("user_version", { simple: true });
  if (version !== 14) throw Error("Review Durable Object migrations before changing SQLite schema");
  const ddl = db
    .prepare(
      `SELECT sql FROM sqlite_schema WHERE name NOT LIKE 'sqlite_%'
    AND sql IS NOT NULL ORDER BY rowid`,
    )
    .all()
    .map((row) => row.sql);
  writeFileSync(
    "generated/schema.mjs",
    `export const version = ${version};\nexport const ddl = ${JSON.stringify(ddl, null, 2)};\n`,
  );
} finally {
  db.close();
}

// Compile all Ajv validators at build time. Dynamic code generation is not
// available in Workers and a hand-written second copy would drift from Node.
const ajv = new Ajv({ code: { source: true }, strict: false, ownProperties: true });
const validators = {};
for (const route of routes(null, {})) {
  for (const [field, schema] of Object.entries(route.schema)) {
    if (!["body", "headers"].includes(field))
      throw Error("Unsupported validation target: " + field);
    const key = [route.method, route.path, field].join(" ");
    ajv.addSchema(schema, key);
    validators[key] = key;
  }
}
writeFileSync("generated/validators.cjs", standalone(ajv, validators));
