# SIMLink · Cloudflare Workers

一个 Worker 同源托管 Web/PWA 和 API v1。每套部署只使用一个 SQLite Durable Object，名称固定为 `primary`。Alarms 驱动待发过期、通知投递、重试和清理。无需创建 D1、KV、Queue 或常驻服务器。请先确认账号启用了 SQLite Durable Objects，检查请求、CPU、存储、行读写及外发配额。密码校验沿用 scrypt，勿假设免费计划必然足够。

**新建与迁移二选一。** 新实例首次部署使用 `--init`。迁入已有数据只用 `--import` 并按迁移手册操作，不初始化管理员。

## 部署

使用 Node.js 24。选择自己的 HTTPS 源，例如 `https://sim-link.your-subdomain.workers.dev`，替换下文示例，末尾不带斜杠。默认 Worker 名称为 `sim-link`，首次发布前核对账号和同名服务。使用自定义域名时，在 Cloudflare 中绑定该域名，将其设为唯一的 `PUBLIC_ORIGIN`，整个域名根路径由此服务接管。

### 使用预构建包

从 CI 的 `simlink-worker` 构件解压后在包目录执行。包内已包含 Web 和服务代码。

```sh
npm install
npx wrangler login
npm run deploy -- https://sim-link.your-subdomain.workers.dev --init
```

### 从源码部署

在仓库根目录执行。命令会按锁文件安装 API、Worker 和 Web 构建依赖，并生成生产资源。未登录时请按 Wrangler 提示登录，也可先在安装好依赖的 `services/worker` 运行 `npx wrangler login`。

```sh
npm run worker:deploy -- https://sim-link.your-subdomain.workers.dev --init
```

- 加上 `--dry-run` 仅构建并检查上传包，不部署或设置密钥。升级同一实例时去掉 `--init`，保留原 Worker 名称、账号、类名、迁移标签、绑定和域名。不要删除已部署的类或命名空间。
- `--init` 在发布后通过 Wrangler 的隐藏输入设置 `ADMIN_PASSWORD` Secret。请输入独立的 12 至 1024 字符密码。管理员仅在空库首次访问时创建，后续更改此 Secret 不会改密码。中断时可到 Worker 目录执行 `npx wrangler secret put ADMIN_PASSWORD`。未完成初始化时业务请求返回 503。
- 打开域名登录，检查 `/healthz` 返回 200、`/.well-known/sim-gateway` 显示同一服务标识，然后在「设备」创建配对码。**首次登录成功后**，在 Cloudflare 控制台删除 `ADMIN_PASSWORD` 并部署更改，或从 Worker 目录执行 `npx wrangler secret delete ADMIN_PASSWORD`。验证再次登录。数据库只保留加盐摘要。
- 部署脚本设置 `PUBLIC_ORIGIN` 并使用 `--keep-vars` 保留其他变量。源地址不匹配会返回 403。不要用全站缓存规则覆盖 `no-store`，也不要用交互式验证页面拦截客户端 API 或网关发现请求。

## 迁移与停用

同一部署命令可带 `--import` 或 `--export`，设置 `TRANSFER_MODE` 并停止业务与后台投递。迁移密钥需单独配置。完整步骤见仓库 `docs/MIGRATION.md`。导入仅允许空库，导出不覆盖本地文件。未完成的导入会在重启后继续阻断业务。

迁入核对完成后，从控制台删除 `TRANSFER_SECRET` 和 `TRANSFER_MODE`，部署更改并按原域名验收。普通升级会保留维护变量。迁出后将旧实例留在维护模式并撤销密钥，避免重复执行任务。不要让两个实例同时服务同一批设备。

## 通知

浏览器 Web Push 自动生成并持久保存 VAPID 密钥。管理员可在 Cloudflare 变量与机密中按需配置原生通道，更新后部署更改。

| 类型 | 设置 |
| --- | --- |
| APNs 变量 | `APNS_TEAM_ID`、`APNS_KEY_ID`、`APNS_TOPIC`、`APNS_ENVIRONMENT`，环境为 `development` 或 `production` |
| APNs Secret | `APNS_PRIVATE_KEY`，完整的 .p8 PEM 内容，保留换行 |
| FCM Secret | `FCM_SERVICE_ACCOUNT_JSON`，完整服务账号 JSON |

不配置原生通道时仍可登录、同步及收发。真实投递需签名客户端、设备授权、有效供应商凭证和可用的出站连接。验证 APNs 时还需核实到 Apple 的 HTTP/2 连接。浏览器推送依赖原始域名和系统支持。

## 本地开发

在源码根目录运行 `npm ci` 和 `npm run worker:prepare`。进入 `services/worker`，将 `.dev.vars.example` 复制为 `.dev.vars`，设置专用测试密码。运行 `npm run dev`，打开 `http://127.0.0.1:8787`。仅回环地址允许 HTTP。测试部署使用独立的 `.wrangler/state`，不要提交该目录。

在根目录运行 `npm run worker:check`，用 Miniflare 和 workerd 运行共享契约、竞争与重启、模拟通知、双向迁移测试，再检查 Wrangler 的本地资源绑定和上传包。测试只使用虚构数据，不会发布到 Cloudflare。

## 隐私

短信、来电号码、推送私钥等保存在 Cloudflare 托管的数据库内，应用没有额外加密短信字段。保护 Cloudflare 账号、API 令牌及离线快照。禁用请求体、授权头、Cookie 和响应体日志。上传涉及隐私的数据前确认托管位置与账号权限符合需要。
