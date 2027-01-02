# Docker 与 Cloudflare Workers 双向迁移

适用于 SIMLink 0.9.1、服务端 SQLite v14，支持从 Docker 迁入 SQLite Durable Object，或从 Worker 导出到新 Docker 卷。**迁移期间只能有一端接收写入。** 先暂停客户端操作、网关同步和外部访问，等待在途发件、推送和上传结束，再制作最终快照。迁移不合并两份数据库，也不会同步快照之后的新增数据。

| 方向            | Worker 的 `TRANSFER_MODE` | CLI 子命令 | 目标要求                                          |
| --------------- | ------------------------- | ---------- | ------------------------------------------------- |
| Docker → Worker | `import`                  | `push`     | 全新 Durable Object，无管理员、业务数据或历史序列 |
| Worker → Docker | `export`                  | `pull`     | 新文件，恢复时使用未启动的空卷                    |

## 保留内容和边界

- 完整迁移 v14 的 21 张业务表，包括 `serverId`、管理员摘要、登录会话、设备与安装标识、配对令牌、SIM 历史、短信、已读时钟、来电、发件命令及其幂等键、Web Push 密钥、原生推送订阅、通知任务和限流记录。保留原始时间、行顺序和短信、来电自增序列，包括最高记录已删除的情况。
- 会话、配对码和发件命令沿用原来的有效期。未完成的命令和通知可能在启用目标后继续执行。不要为了验证迁移而重新提交状态未知的发件。
- 使用原 HTTPS 域名、端口和 `PUBLIC_ORIGIN` 完成正式切换，保留 Cookie、网关地址和 Web Push 所属的源。更换域名可能需要重新登录、更新网关连接和重新订阅通知。旧客户端不会自动发现新域名。
- 另行迁移代理配置、APNs/FCM 凭证及其他环境变量。数据库文件包含明文短信、来电号码和密钥，放在受控目录并加密备份。迁移请求和响应禁止缓存，关闭代理和调试工具对请求体、响应体、Cookie 和 Authorization 的记录。

## 准备

在受信任的机器上使用同一版本源码和 Node.js 24。下文以仓库根目录和 Bash 为例。先按[容器部署手册](DOCKER.md)或 [Worker 部署说明](../services/worker/README.md)准备目标运行环境。CLI 从源码执行，无需把数据库暴露成外网服务。旧数据库先在有备份的 Docker 环境升级到 v14，并确认已有管理员。

```bash
npm --prefix services/api ci
set +x
umask 077
worker_origin=https://sim.example.com
transfer_secret=$(openssl rand -hex 32)
```

将 `worker_origin` 改为本次维护时直达 Worker 的 HTTPS 源，不带路径或结尾斜杠，与此时 Worker 的 `PUBLIC_ORIGIN` 完全一致。允许临时维护域名，切换时改回正式域名。工具不跟随重定向。

1. 在目标 Worker 的配置中设置本次方向的 `TRANSFER_MODE` 并部署。可从源码根目录运行 `npm run worker:deploy -- "$worker_origin" --import`，导出时将参数换为 `--export`。导入时**不要设置 `ADMIN_PASSWORD`**，不要先初始化管理员。导出时保留现有绑定和同一个 Durable Object。确认选中正确的 Cloudflare 账号、Worker 和环境。
2. 将独立的随机值作为 Worker Secret `TRANSFER_SECRET`，保留同一终端中的 `transfer_secret` 供 CLI 使用。不要把它写入 Git、URL、命令参数或聊天中。下面的命令适用于已安装 Worker 依赖且已登录 Wrangler 的默认环境。

```bash
(cd services/worker && printf '%s' "$transfer_secret" | npx wrangler secret put TRANSFER_SECRET)
```

3. 等待维护部署生效，确认原有 API 和 `/healthz` 返回 503。维护模式会暂停业务与后台任务。只允许受控来源访问 `POST /_simlink/transfer`。该路径单独使用 Bearer 密钥，密钥长度为 32–256 个非空格可打印 ASCII 字符。管理员、Session 和设备凭证均不能代替迁移密钥。

## Docker → Worker

先隔离 Docker 的业务流量，确认没有在执行的任务。使用原有 Compose 项目创建包含 WAL 已提交数据的一致快照并停止原服务。下例为源码部署，预构建部署在 `docker.sh` 后加 `--prebuilt`，停止服务时也要选择原有的 Compose 文件及项目名。

```bash
backup=$(cd services/api && ./scripts/docker.sh backup) &&
(cd "$backup" && sha256sum -c SHA256SUMS) &&
(cd services/api && docker compose stop api) &&
TRANSFER_SECRET="$transfer_secret" node services/api/scripts/transfer.mjs \
  push "$backup/simlink.sqlite" "$worker_origin"
```

逐条检查返回状态，任一步失败即停止。不要复制正在运行的数据库主文件来代替快照。校验源库和迁移参数后，CLI 固定一个只读事务，先计算整份数据的摘要，再分页上传。每页最多 64 行、约 768 KiB，每个请求上限 1 MiB。Worker 在单个事务内写入本页并回读校验，随后保存进度。只有总摘要、各表行数、序列、身份和外键全部通过校验，才会移除未完成标记。

迁移完成后保持 Docker 停止，按下方切换步骤启用 Worker。无需再初始化管理员。

## Worker → Docker

Worker 保持 `export` 模式。选择有足够空间、支持硬链接且仅本人可访问的本地目录。下面的命令生成与 Docker 恢复脚本兼容的备份目录。macOS 可将 `sha256sum` 换为 `shasum -a 256`。

```bash
backup=$(mktemp -d "$HOME/simlink-restore.XXXXXXXX") &&
TRANSFER_SECRET="$transfer_secret" node services/api/scripts/transfer.mjs \
  pull "$backup/simlink.sqlite" "$worker_origin" &&
(cd "$backup" && sha256sum simlink.sqlite > SHA256SUMS && sha256sum -c SHA256SUMS)
```

CLI 分页下载，在私有临时目录中校验并构建 v14 数据库。全部验证通过后才以权限 600 发布目标文件。已有文件、同名 WAL、SHM 或回滚日志都会阻止覆盖。校验和用于检测文件损坏，恢复只使用可信快照。

按[空卷恢复步骤](DOCKER.md#在新卷恢复)准备同版本镜像、配置和独立项目。以下命令只写入空卷。确认 `COMPOSE_PROJECT_NAME` 没有指向旧实例。

```bash
export COMPOSE_PROJECT_NAME=simlink-recovered
(cd services/api && ./scripts/docker.sh restore "$backup")
```

先让旧 Worker 保持维护状态并撤销公网流量，再启用 Docker。若继续保留 Worker 数据作回退，保持其业务和后台任务停用，删除迁移密钥。单独撤销域名无法阻止已经调度的任务。

## 切换、重试和回退

- **启用目标。** 对导入成功的 Worker，删除 `TRANSFER_SECRET` 和 `TRANSFER_MODE` 并部署正常配置。对从 Worker 迁出的旧实例，先删除 `TRANSFER_SECRET`，保持 `TRANSFER_MODE=export` 直到安全停用。执行 `unset transfer_secret`。确认普通部署无法访问迁移路径，再将原域名指向唯一的活动实例。
- **验收。** 核对 `/healthz`、`/.well-known/sim-gateway` 的 `serverId`、原会话、原网关、短信和来电历史、发件状态及通知设置。检查原设备成功同步后再恢复正常流量。保留隔离的旧库和离机备份。
- **上传中断。** 使用同一份未更改的快照和同一个目标重新执行 `push`，CLI 会验证检查点并续传。导入中途即使误删维护配置，未完成标记仍会阻止业务和导出。不要手动删除标记或修改数据。换快照或放弃失败导入时，改用全新空实例。
- **最后一次确认丢失。** 如果重试报告失败且无法判断是否完成，暂不启用业务。将目标改为 `export`，用 `pull` 下载到新目录并比对原快照的业务数据、身份与序列。未完成的导入不能导出。SQLite 物理文件的校验和不必相同。
- **下载中断。** 保持源端停写，向新的空路径重新执行 `pull`。中断时若留下 `.simlink-transfer-*` 临时目录，将其作为敏感数据保护，确认对应进程已退出再清理。
- **回退。** 若目标尚未接收新数据，先隔离它，再恢复旧实例。若目标已接收数据，先停写并从目标生成新快照，按反方向迁移到空实例。直接切回旧库可能丢失新短信、恢复已撤销凭证或重复执行待发命令。

本地调试仅可对虚构数据使用显式 `TRANSFER_ALLOW_LOCAL=1`，需要 CLI 和 Worker 两端同时开启，只允许 `127.0.0.1` 或 `[::1]` 的 HTTP 地址。生产环境使用 HTTPS。
