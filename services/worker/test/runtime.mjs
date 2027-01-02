import { Miniflare, convertV4MiniflareOptions } from "miniflare";
import { fileURLToPath } from "node:url";
export const origin = "https://sim.example";
export const password = "simulated-worker-password";
export function runtime(bindings = {}, options = {}) {
  return new Miniflare(
    convertV4MiniflareOptions({
      modules: true,
      scriptPath: fileURLToPath(new URL("../dist/worker.mjs", import.meta.url)),
      compatibilityDate: "2026-11-01",
      compatibilityFlags: ["nodejs_compat"],
      durableObjects: { SIMLINK: { className: "SimLinkStore", useSQLite: true } },
      bindings: { PUBLIC_ORIGIN: origin, ...bindings },
      outboundService: () => new Response("External requests forbidden in tests", { status: 502 }),
      ...options,
    }),
  );
}
