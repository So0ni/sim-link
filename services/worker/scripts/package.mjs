// Stage only the production build and public deployment files. Do not copy
// .dev.vars, Wrangler state, the local environment, or source maps.
import { copyFile, mkdir, readFile, readdir, rm, writeFile } from "node:fs/promises";
import { dirname, join, relative } from "node:path";
import pkg from "../package.json" with { type: "json" };
const dir = "release/deploy";
const cfg = JSON.parse(await readFile("wrangler.jsonc", "utf8"));
const assets = cfg.assets.directory;
delete cfg.$schema;
cfg.main = "service/worker.mjs";
cfg.assets.directory = "./public";
await rm(dir, { recursive: true, force: true });
await mkdir(join(dir, "public"), { recursive: true });
for (const f of await readdir(assets, { recursive: true, withFileTypes: true })) {
  if (f.isDirectory()) continue;
  const name = relative(assets, join(f.parentPath, f.name)).replaceAll("\\", "/");
  if (
    !f.isFile() ||
    !/^(index\.html|manifest\.webmanifest|sw\.js|assets\/[\w.-]+\.(css|js)|icons\/[\w.-]+\.(svg|png))$/.test(
      name,
    )
  )
    throw Error("Unexpected production asset");
  await mkdir(dirname(join(dir, "public", name)), { recursive: true });
  await copyFile(join(assets, name), join(dir, "public", name));
}
await mkdir(join(dir, "service"));
await copyFile("dist/worker.mjs", join(dir, cfg.main));
await copyFile("scripts/deploy.mjs", join(dir, "deploy.mjs"));
await writeFile(join(dir, "wrangler.jsonc"), JSON.stringify(cfg, null, 2));
await writeFile(
  join(dir, "package.json"),
  JSON.stringify(
    {
      name: "simlink-worker-deploy",
      private: true,
      version: pkg.version,
      engines: pkg.engines,
      scripts: { deploy: "node deploy.mjs", dev: "wrangler dev --local" },
      devDependencies: { wrangler: pkg.devDependencies.wrangler },
      overrides: pkg.overrides,
    },
    null,
    2,
  ),
);
for (const name of ["LICENSE", "THIRD_PARTY_NOTICES.md"])
  await copyFile("../../" + name, join(dir, name));
for (const name of ["README.md", ".dev.vars.example"]) await copyFile(name, join(dir, name));
