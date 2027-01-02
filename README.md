# SIMLink

自托管的远程 SIM 工具。Android 留守手机收发短信、同步新来电记录，单体服务存储与转发事件。可以使用 iPhone、Android 客户端或 Web/PWA 访问同一个收件箱。

**0.9.1 · Alpha** 核心收件已有单台真机验证；新来电同步已完成模拟器验证并安装真机，真实来电、远程发件、手机 Web Push 和长期后台运行仍有待验收项目。不要将它作为唯一的短信接收或紧急通信方式。

## 选择安装包

| 使用位置 | 安装哪个应用 | 用途 |
| --- | --- | --- |
| 插 SIM 卡的留守手机 | [SIMLink Gateway](gateways/android/README.md) · Android 14+ | 配对网关，收取和发送蜂窝短信，可选同步新来电 |
| 随身 Android 手机 | [SIMLink](apps/android/README.md) · Android 14+ | 登录服务器，管理收件箱、会话、来电和网关 |
| 随身 iPhone | [SIMLink](apps/ios/README.md) · iOS 26+ | SwiftUI 与系统液态玻璃界面，用 Xcode 构建 |
| 桌面或移动浏览器 | [SIMLink Web](apps/web/README.md) | 直接打开服务器的 HTTPS 地址，支持安装为 PWA |

网关保留原包名 `dev.simlink.gateway`。Android 客户端使用 `dev.simlink.client`，两者可以同时安装。客户端使用服务器地址和管理员密码登录，配对码只给留守网关使用。

## 已实现

- Android 新短信持久化、断网补传和幂等同步；按设备和 SIM 区分来源。
- 原生客户端与 Web/PWA 共用短信和来电记录，支持 SIM 筛选、搜索、已读同步、新建短信和原卡回复。
- 持久登录、近期视图缓存、安装与更新入口。
- 指定 SIM 远程发件，排队一小时，未领取超时取消；结果未知不自动重发。
- Web Push 默认关闭。授权后默认仅显示发件人，正文预览可选。阅读或点击后尝试清除对应的系统通知，具体支持情况见 [PWA 说明](docs/PWA.md)。
- 配对、设备撤销、SIM 名称与电话号码备注。Android 可选读取本机号码，核对后再保存。
- 当前卡和历史记录分开筛选，可手动[关联同一张卡的旧记录](docs/SIM-MAPPING.md)，不改变发件目标。
- 新来电记录：已接、未接、拒接、拦截；支持复制号码及打开当前设备拨号器确认回拨，与短信复用同一 SIM 名称，系统无法识别归属时显示未知。
- 未接来电可通过 Web Push 提醒。iOS 和 Android 另支持可选的原生通知、按条清理和短信快捷回复。原生推送不携带号码和正文。

不包含 MMS/RCS、通话音频、多租户或验证码提取。Telegram、设备失联提醒尚未实现。

## 界面

以下截图使用虚构短信、测试号码与测试设备；它们展示界面，不代表真实双卡或蜂窝链路验收。

<img src="docs/images/messages.png" alt="虚构短信会话" width="280"> <img src="docs/images/devices.png" alt="测试设备与 SIM 管理" width="280">

## 快速部署

两种部署均提供 Web/PWA、API v1、网关发现、收发、来电、可选通知和持久化。无需分别安装不同版本的客户端。

| 部署 | 数据位置 | 适合 |
| --- | --- | --- |
| [Docker Compose](docs/DOCKER.md) | 自有服务器的 SQLite 卷 | 自己管理存储、域名和备份 |
| [Cloudflare Workers](services/worker/README.md) | Cloudflare SQLite Durable Object | 使用托管服务，无需单独的 VPS |

**已有数据切换平台时先看[双向迁移手册](docs/MIGRATION.md)。** 保留原域名、服务身份和配对，避免两个实例同时领取发件。两种部署都保存可读的短信正文，请保护账号、数据卷和备份。

### Cloudflare Workers

新建实例使用 Node.js 24，在仓库根目录用自己的域名运行。按 Wrangler 提示登录 Cloudflare 并设置初始密码。自定义域名需在 Cloudflare 绑定。登录成功后删除 `ADMIN_PASSWORD` Secret。升级原实例时去掉 `--init`。

```sh
npm run worker:deploy -- https://sim-link.your-subdomain.workers.dev --init
```

也可从 CI 下载 `simlink-worker` 预构建包。[Workers 说明](services/worker/README.md)包含本地测试、通知及配额注意事项。

### Docker Compose

需要 Docker Engine 与 Compose v2、一个 HTTPS 域名，以及现有反向代理或 Tunnel。后端和 Web 使用同一容器、同一域名，数据存于 SQLite 持久卷。

在仓库根目录：

```sh
cd services/api
cp .env.example .env
# 编辑 .env，将 PUBLIC_ORIGIN 改为自己的 HTTPS Origin，不带末尾斜杠。
docker compose up -d --build --wait
```

将域名转发至服务器的 `127.0.0.1:8787`。默认端口仅绑定回环；若代理位于另一个容器，需使用正确的容器网络，不能将代理容器的 localhost 当成宿主机。

初始化唯一管理员，以下命令使用 Bash，密码至少 12 字符：

```bash
read -r -s -p '管理员密码: ' simlink_password
printf '\n'
printf '%s' "$simlink_password" | docker compose exec -T api node src/admin.mjs
unset simlink_password
```

打开自己的 HTTPS 地址登录，然后进入「设备」创建一次性配对凭证。没有默认密码或公开注册。详细配置、macOS 输入方式、小内存服务器部署和备份见 [后端说明](services/api/README.md)。

### 从旧版升级

1. 按[备份说明](services/api/README.md)保存一致的数据卷副本，保留原有环境配置和域名。
2. 重新构建并启动服务。0.9.1 沿用 0.8.1 和 0.8.2 的服务端 SQLite v14。更早的数据库首次启动时自动迁移。无需清库或重新配对。回退到不支持 v14 的旧镜像时，需恢复升级前备份。
3. 在浏览器接受 PWA 更新，或重新打开全部窗口。使用同一签名覆盖安装网关，保留配对、消息和队列，网关本地库自动升级到 v9。勿卸载或清除数据。
4. 在随身手机上安装客户端并登录。原生推送默认关闭，按需配置 [APNs 或 FCM](services/api/README.md)。不配置时可正常前台同步，浏览器仍可用 Web Push。

## Android 留守网关安装与配对

要求 Android 14+。当前尚未提供正式签名的发行 APK；请按 [Android 构建说明](gateways/android/README.md) 本地构建并安装 Debug APK，或按 [发布说明](docs/RELEASING.md) 配置自己的 Release 签名。

1. 打开 SIMLink Gateway 的服务器连接入口，扫描或输入客户端生成的配对凭证，核对域名后确认。
2. 按需授予接收短信与读取 SIM 权限，使用一条新收到的测试短信验证同步。
3. 远程发送默认关闭，需在 Android 主动启用并授予发送权限。
4. 来电同步默认关闭。在 Android「设置 → 来电同步」授予通话记录和电话状态权限，再主动启用；只采集本次启用后开始的来电，不导入历史或补采关闭期间的记录。
5. iPhone 可从 Safari 将站点添加到主屏幕。PWA 更新完成后，在「设置 → 此设备通知」主动开启并测试通知。

来电权限拒绝不影响短信；此功能不会转发通话音频，也不会让留守手机自动拨号。详见 [来电行为](docs/CALLS.md) 和 [验收记录](docs/CALLS-ACCEPTANCE.md)。

首次进入已配对的网关时会申请读取短信权限。允许后，网关每次打开都会静默检查系统收件箱，并在开机和后台同步时尝试补漏。拒绝后仍可通过原接收权限收取新短信。

之前漏收的短信可从「短信 → 短信补漏」选择 24 小时、7 天或自定义日期，预览后确认补入。手动操作可能包含配对前的短信，请核对服务器与日期。请先升级服务端，避免旧服务端对最近的手动补录发出通知。详见[补漏说明](gateways/android/README.md#短信补漏)。

配对前的短信不自动导入。更换服务器、恢复绑定和旧队列处理见 [设备身份](docs/DEVICE-IDENTITY.md)。

## 可靠性与隐私边界

- 后台处理受 Android 和厂商省电策略影响，不保证即时发送或永久在线；个别机型可能要求系统发送确认。
- “已发送”指系统发送回调成功，不代表对端已送达；未知或部分发送不会自动整条重试。
- 真实远程发送、手机 Push 显示和长时间锁屏待机仍待专项验证，详见 [当前计划](docs/PLAN.md)。
- 服务端短信与来电记录为明文 SQLite；浏览器会缓存近期短信等视图，退出/401 清理，来电数据仅留在页面内存。Web 短信推送显示发件人，可能出现在锁屏；未接来电推送不含号码。
- 备份包含凭证相关数据和推送私钥，需保护并在升级前创建备份；`docker compose down -v` 会删除数据。
- 当前没有短信自动保留期清理和管理员密码恢复命令。忘记密码时不要删除数据库来“重置”。

详见 [数据与隐私](docs/PRIVACY.md)、[安全策略](SECURITY.md)、[PWA](docs/PWA.md) 和 [Web Push](docs/WEB-PUSH.md)。

## 开发与贡献

- [API / Docker](services/api/README.md)：Node.js、Fastify、SQLite。
- [Web/PWA](apps/web/README.md)：React、TypeScript、Vite。
- [Android 网关](gateways/android/README.md)：Kotlin、原生 View、平台短信 API。
- [架构](docs/ARCHITECTURE.md)、[API 契约](docs/API-V1.md)、[产品行为](docs/UX.md)。

仓库根目录的 `npm run check` 使用 Node.js 24，检查[生成契约](packages/contracts/README.md)、代码格式、API 和 Web。首次运行请按贡献说明安装三处依赖。

开发流程见 [CONTRIBUTING.md](CONTRIBUTING.md)，版本记录见 [CHANGELOG.md](CHANGELOG.md)。CI 验证 Web/API、Workers、网关、Android 客户端、iOS 模拟器和 Docker。

## 许可证

项目采用 [MIT](LICENSE)。第三方组件保留各自许可证，来源说明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
