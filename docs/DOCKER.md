# 用 Docker 部署 SIMLink

一个容器同时提供 Web、PWA 和 API。需要 Docker Engine、Docker Compose v2（支持 `up --wait`）、Bash 和已有的 HTTPS 反向代理或 Tunnel。服务器只在 `127.0.0.1:8787` 提供 HTTP，由代理将整个域名转发到该端口。不要缓存私有 API。

下文在 `services/api/` 执行。每个实例使用一个 Compose 项目。**已有部署沿用原目录、项目名、`.env`、覆盖文件及 `simlink-data:/data` 卷。** 以前用 `docker compose -p simlink` 的实例，应先执行 `export COMPOSE_PROJECT_NAME=simlink`。未指定项目名的实例继续使用原目录的默认值。

## 第一次启动

从源码启动，使用仓库根目录作为构建上下文。

```bash
cd services/api
./scripts/docker.sh init https://sim.example.com
./scripts/docker.sh up
./scripts/docker.sh admin
```

替换示例域名。`init` 只在没有 `.env` 时创建配置，已有部署跳过该步。`admin` 隐藏输入并要求确认，密码至少 12 个字符。管理员只能初始化一次。浏览器访问配置的 HTTPS 地址登录。

### 预构建镜像

镜像发布到 GHCR 后，也可以只将同一版本的 `compose.prebuilt.yaml`、`scripts/docker.sh` 和 `scripts/docker-database.mjs` 按原目录结构复制到服务器。以下标签仅作示例，先确认该版本已发布。私有包还需登录 GHCR 并具有读取权限。

```bash
./scripts/docker.sh --prebuilt init https://sim.example.com ghcr.io/so0ni/sim-link:v0.9.1
./scripts/docker.sh --prebuilt up
./scripts/docker.sh --prebuilt admin
```

- 新配置采用 `SIMLINK_PULL_POLICY=missing`，首次启动时拉取指定镜像。可将 `SIMLINK_IMAGE` 固定为 `ghcr.io/so0ni/sim-link@sha256:…`。原有预构建配置未设置拉取策略时仍为 `never`，可继续使用 `docker load` 导入的离线镜像。
- 可在 `.env` 调整 `SIMLINK_PORT` 和 `TRUSTED_PROXIES`。修改域名时保持 `PUBLIC_ORIGIN` 与浏览器访问的 HTTPS 源完全一致，不附路径或末尾斜杠。
- 使用原生通知时，保留 [APNs 和 FCM 配置](../services/api/README.md#081-原生通知sqlite-v14)。启动时带上相应选项，例如 `./scripts/docker.sh --prebuilt --apns --fcm up`。脚本仅组合这些标准覆盖文件，使用自定义 Compose 文件的实例应先核对最终配置。

## 在线备份

```bash
# 源码部署去掉 --prebuilt。可选参数为宿主机上的输出目录。
backup=$(./scripts/docker.sh --prebuilt backup)
printf '%s\n' "$backup"
(cd "$backup" && sha256sum -c SHA256SUMS)
```

备份要求 API 正在运行。脚本通过容器内 SQLite 在线备份接口读取包含 WAL 已提交事务的一致快照，检查完整性、外键和库版本。默认在 `services/api/backups/` 下创建独立目录（权限 700），内含 `simlink.sqlite` 和 `SHA256SUMS`（权限 600）。macOS 可用 `shasum -a 256 -c SHA256SUMS`。数据卷及备份位置各需为一份数据库预留空间。

快照包含明文短信、通话信息、管理员摘要、会话、设备绑定、发件状态、推送订阅和 VAPID 私钥。请加密后离机保存，限制访问。校验和只能检测损坏，务必从可信来源恢复。另行保护 `.env`、代理配置、APNs 和 FCM 密钥，并记录原始镜像版本或 digest。脚本不会导出这些外部文件。

## 在新卷恢复

恢复命令只接受上面生成的完整目录，拒绝正在运行的目标、非空卷、损坏的快照和高于当前镜像的数据库版本。恢复时读取已在本机的镜像。新主机先准备相同配置及原版本镜像，在线可运行 `docker compose -f compose.prebuilt.yaml pull --policy always api`，离线使用 `docker load`。源码部署先运行 `docker compose build api`。

```bash
# 指定全新项目。原实例及其卷保持不变。
export COMPOSE_PROJECT_NAME=simlink-recovered
./scripts/docker.sh --prebuilt restore "$backup"
```

恢复只写入目标卷，不启动服务。若失败，原实例不受影响。旧教程生成的 `.tar.gz` 归档需要按原有离线方式在隔离空卷中恢复，不能直接交给此脚本。切勿对已有数据执行 `docker compose down -v`。

**切换前先冻结旧实例的写入。** 快照之后的新数据不会自动合并。旧会话和设备凭证可能再次生效，快照中的待发命令和推送任务也可能恢复执行。核对恢复点，隔离公网、设备与外发网络后再演练，避免两份相同身份的服务同时接入。确认切换时停止原实例，为新项目保留同一域名和端口。

```bash
# 仍在新项目下，按原配置补上通知覆盖选项。
./scripts/docker.sh --prebuilt up
docker compose -f compose.prebuilt.yaml ps
curl --fail http://127.0.0.1:8787/healthz
```

核对 `/.well-known/sim-gateway` 中的 `serverId`、登录、原有设备和短信记录。保留旧卷直至验收完成。后续运维继续使用恢复后的项目名。

## 升级与回滚

1. 在原项目执行 `backup`，保存当前镜像引用和配置。
2. 源码部署切换到目标版本执行 `./scripts/docker.sh up`。预构建部署更新 `SIMLINK_IMAGE`，准备好镜像后执行 `./scripts/docker.sh --prebuilt up`。数据卷沿用原项目，数据库在启动时迁移。
3. 旧服务可能无法打开已迁移的库。回滚前先保留最新数据，然后用升级前的镜像和升级前的快照按上节恢复到新卷。

## 发布和验证

[镜像发布工作流](../.github/workflows/publish-image.yml) 支持手动触发或推送 `v主版本.次版本.补丁` 标签。普通分支推送不会发布。标签需要与 `services/api/package.json` 的版本一致。手动选择分支时只生成提交标识标签，选择匹配的发布标签还会生成同名版本标签。

两个原生 Linux runner 分别构建 amd64 和 arm64，使用本架构镜像运行 Compose 测试后上传 `sha-<完整提交>-amd64` 和 `sha-<完整提交>-arm64`。全部通过后合并为多架构 `sha-<完整提交>` 和适用的版本标签。工作流依赖仓库授予 `GITHUB_TOKEN` 的 `packages: write` 权限。首次发布需在 GitHub Packages 确认镜像可见性。

受管网络若使用自签代理，可在仓库根目录执行 `docker build --secret id=npm_ca,src=/path/to/ca.pem -f services/api/Dockerfile -t simlink-api:local .`。构建只在安装 npm 依赖时挂载指定 CA，保留 TLS 校验。

本地可用 Node.js 24 运行 `npm run test:compose`；已有本地镜像可指定 `SIMLINK_TEST_IMAGE=镜像名 npm run test:compose`。测试使用虚构数据、随机独立项目和专用卷，覆盖容器重建、在线快照、损坏数据拒绝、空卷恢复、禁止覆盖和恢复后的启动检查。
