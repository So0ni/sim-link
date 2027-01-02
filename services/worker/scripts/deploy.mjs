// Wrangler prompts for any secrets. Never put a password in arguments or the bundle.
import { spawnSync } from "node:child_process";
import { createRequire } from "node:module";
import { dirname, join } from "node:path";
const args = process.argv.slice(2);
const [origin, ...flags] = args;
const modes = flags.filter((x) => ["--init", "--import", "--export"].includes(x));
if (
  !URL.canParse(origin) ||
  new URL(origin).origin !== origin ||
  new URL(origin).protocol !== "https:" ||
  modes.length > 1 ||
  flags.some((x) => x !== "--dry-run" && !modes.includes(x))
) {
  console.error(
    "Usage: npm run deploy -- https://your-worker.example [--init | --import | --export] [--dry-run]",
  );
  process.exit(2);
}
const cli = join(
  dirname(createRequire(import.meta.url).resolve("wrangler/package.json")),
  "bin/wrangler.js",
);
function run(...cmd) {
  const child = spawnSync(process.execPath, [cli, ...cmd], { stdio: "inherit" });
  if (child.status !== 0) process.exit(child.status ?? 1);
}
const dry = flags.includes("--dry-run");
const mode = modes[0]?.slice(2);
const deploy = ["deploy", "--keep-vars", "--var", "PUBLIC_ORIGIN:" + origin];
if (mode === "import" || mode === "export") deploy.push("--var", "TRANSFER_MODE:" + mode);
if (dry) deploy.push("--dry-run", "--outdir", ".wrangler/dry-run");
run(...deploy);
if (!dry && mode === "init") {
  console.log("为新实例设置初始管理员密码，长度为 12 至 1024 个字符。已有管理员不会被覆盖。");
  run("secret", "put", "ADMIN_PASSWORD");
  console.log("首次登录后请删除 ADMIN_PASSWORD Secret。");
}
