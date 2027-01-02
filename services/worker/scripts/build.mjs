import { build } from "esbuild";
await build({
  entryPoints: ["src/index.mjs"],
  outfile: "dist/worker.mjs",
  bundle: true,
  platform: "node",
  define: { "process.env.ECE_KEYLOG": "undefined" },
  format: "esm",
  target: "es2022",
  external: ["cloudflare:workers"],
  banner: {
    js: 'import { createRequire } from "node:module"; const require = createRequire("/worker.mjs");',
  },
  logLevel: "info",
});
