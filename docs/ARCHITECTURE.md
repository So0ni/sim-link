# 工程架构 · 模块化单体

每套部署运行一套业务逻辑、一个 SQLite 数据库和同源 Web 静态资源。Docker 通过 Node.js、Fastify 与宿主机 HTTPS 代理运行。Cloudflare 使用 Workers、Static Assets 和一个 SQLite Durable Object。按业务能力划分代码归属，不按端口或容器拆分业务。一个功能的接口、权限、状态和持久化应能在明确的模块范围内理解。

## 当前目录与依赖

```text
gateways/android/          # Android SIM 网关，独占蜂窝收发和来电采集职责
apps/android/              # 随身 Android 原生客户端
apps/ios/                  # SwiftUI iPhone 客户端
packages/contracts/        # 生成的 API v1 规范和移动端共享测试样本

apps/web/src/
  main.tsx                 # 构建入口、tokens、生产/演示选择
  app/                     # 导航、会话门禁、页面装配
  features/
    auth/                  # 会话状态机、登录页面
    inbox/                 # 收件 API、分组模型、拉取 hook、列表详情
    devices/               # 设备 API、配对与撤销页面
    sims/                  # SIM 名称与号码编辑
    send/                  # 新建与回复共用的 Submission、草稿、状态查询
    calls/                 # 来电查询、查看回执与列表
    push/                  # 此安装实例的通知订阅与测试
  pwa/                     # 安装、静态缓存、更新与通知 Worker
  shared/ui/               # 页面品牌、刷新按钮
  shared/api/              # HTTP、Cookie/CSRF、错误分类
  demo/                    # 原型状态、虚构数据、模拟发送；仅显式演示构建

services/worker/
  src/index.mjs            # Worker 入口、单实例 Durable Object 与 Alarms
  src/http.mjs             # Fetch 适配，复用 API 请求校验
  src/storage.mjs          # SQL 与同步事务适配
  src/push.mjs             # Web Push、APNs、FCM 的 fetch 传输
  src/transfer.mjs         # 仅维护模式可用的迁移协议
  scripts/                 # 校验器和数据库结构生成、打包、离线部署检查

services/api/src/
  core.mjs                 # 两端共用的服务装配、健康检查和网关发现
  server.mjs               # 环境、监听、退出
  app.mjs                  # 依赖装配、生命周期
  routes.mjs               # v1 路由注册，供 Fastify 和契约生成共用
  platform/                # SQLite 迁移/连接、HTTP 策略、限流、密码学基础
  modules/
    auth/                  # credentials、service、HTTP policy、routes
    devices/               # service、routes
    inbox/                 # service、routes
    sims/                  # SIM 清单与备注
    commands/              # service 编排、lifecycle 状态转换、policy 规则、repository 持久化
    calls/                 # 来电存储、查询与归属补齐
    push/                  # VAPID、订阅与持久通知队列
  admin.mjs                # CLI 管理员初始化，调用 auth 能力
```

Web：`app → features → shared`。功能模型不访问 DOM/fetch/localStorage；请求集中在 feature API 或 auth controller，共享 HTTP 客户端只负责传输。业务页面不直接导入其他 feature 的内部状态；应用层负责组合。客户端不导入服务端源码，服务端不导入 Web 源码，Docker 只复制静态构建产物。

后端：`server → app → routes → service → platform`。route 负责 HTTP 参数、鉴权、响应；service 拥有业务规则、SQL 和事务。发件命令的写入集中于 commands/repository。设备撤销与 SIM 报告在各自事务中调用 app 注入的生命周期函数，先检查过期，再处理撤销或换卡。任一写入失败时整个事务回滚。其他模块的简单查询保留在所属 service。所有表结构迁移由 platform/store 统一排序执行，功能模块仅修改自己拥有的状态。

模块依赖通过 app 显式注入（数据库、时钟、服务和会话策略），不使用全局服务定位器。inbox 通过设备服务验证凭证，不直接查询 devices 表；设备模块不读取 sessions 表。通用 token/hash/scrypt 工具属于 platform，不能为了复用随机数而依赖管理员初始化逻辑。平台层不得反向导入业务模块。

## 原生客户端

两款使用端与浏览器共用 `/api/v1` 的管理员会话、阅读版本和命令编号。网关独立持有设备凭证。客户端不请求本机读取短信、读取通话记录或发送蜂窝短信的权限。设备注销与网关解绑是分开的操作。

iOS 使用 SwiftUI、URLSession、Keychain 和 SwiftData。Android 客户端使用 Kotlin、原生 View、ViewModel、OkHttp 与 Android Keystore。两端拒绝将凭证跟随重定向发送到其他站点。每次发件先保存原请求编号，再发送命令。提交结果不确定时，用户可以找回并核对原请求，不能在后台生成另一条指令。

两端解码器均加载 [同一组虚构响应](../packages/contracts/fixtures/mobile.json) 运行测试。覆盖同一号码使用不同卡、旧版消息缺少 simKey、空来电号码以及包含未知分段的发件结果。根目录契约测试同时验证这些字段与 OpenAPI 一致。

## 原生通知

Web Push 和原生通知共用短信及未接来电的入库时机。原生订阅绑定管理员登录会话。写入短信或未接来电时，服务端在同一个 SQLite 事务中保存待投递任务。供应商请求由独立的队列消费者在事务外执行。模块 `native-push` 使用 APNs HTTP/2 或 FCM HTTP v1，没有新常驻服务。服务器密钥以外部文件加载，Compose 用独立覆盖文件挂载。

已读或已查看的回执会抑制尚未提交的原生提醒，已经提交的按同一事件标识排队静默清理。系统可能推迟或丢弃静默消息。前台核对仍以服务端阅读状态为准。删除会话会级联删除原生订阅与任务。

## 真实功能与原型隔离

默认 `npm run dev`、`build`、`build:client` 和 Docker 均使用真实 API。`dev:demo` / `build:demo` 显式启用 VITE_SIMLINK_DEMO=1。生产构建排除 demo 模块；网络失败不回退到虚构数据、不采用 localStorage 演示登录标记。原型保留用于设计回归，不代表已实现业务。

当前生产入口展示登录/会话、收件、设备列表、配对二维码、心跳推断在线和解绑清理。不显示虚构在线状态、模拟发送成功或本地已读冒充跨端同步。阅读状态独立版本同步已实现；新短信 Web Push 和远程发件首版已实现、真机专项待验收；SIM持久映射及安装身份已实现，详见 SIM-MAPPING.md 与 DEVICE-IDENTITY.md。

## 异步与权限边界

- 会话状态为 restoring / guest / ready / unavailable。初次启动先核实会话；已登录后回到前台在原界面重验证，短时网络失败保留已加载内容和 Cookie，明确 401 才清理私密页面并回到登录。
- CSRF 只在内存；Cookie 由浏览器管理。session GET 不续期，仅前台 resume 续期。退出失败需提示，不能只清 UI 而谎称服务端退出成功。
- HTTP 客户端及会话 controller 使用代次隔离，旧请求不能使新登录失效，晚到恢复不能复活已退出会话。私密页面卸载时取消收件请求并丢弃内存短信。
- 收件以服务端 sequence 增量拉取并去重；receivedAt 决定会话时间顺序，补传不会伪装成新接收。会话分组为 deviceId + (simKey，旧消息无此字段时回退 subscriptionId) + sender，未知订阅明确显示未知，不把订阅号当卡槽或长期身份。
- 页面在可见且联网时定期读取，每次请求完成约 5 秒后继续，失败退避最长 60 秒，恢复前台/联网立即检查；每轮最多 20 页，下一轮继续。近期视图使用会话隔离的本地缓存，服务端确认会话后恢复；退出/401 清除；Service Worker仅缓存构建时静态外壳白名单，见PWA.md。
- 配对令牌只在当前页面内存展示，过期自动隐藏，离开页面清除。不在 URL、日志或 localStorage 保存。

## 协议与扩展方式

[API v1](API-V1.md) 记录协议语义。[开发工具](../scripts/contracts/spec.mjs) 从服务端路由提取请求 Schema，补齐主要响应，生成 [OpenAPI、Web 类型与 Android 请求类](../packages/contracts/README.md)。三端构建互相独立。新增可选能力时保留旧请求格式，为旧服务端提供降级路径。

Web 的 Messaging 在已验证会话中共享 SIM 和发件视图。收件、来电、发件通过 useForegroundRefresh 串行刷新同一资源。Submission 为每份草稿保留一次提交，只有用户主动核对且服务器明确返回找不到原请求时，才用原编号重提。切换页面不清除草稿，退出会话后释放。草稿不进本地快照。

Android 的 MainActivity 管理导航和生命周期。GatewayViewModel 驱动页面快照与前台刷新，GatewayReader 在本地执行器中读取展示数据，ForegroundSync 负责触发已有同步链路。页面拿不到设备密钥。测试短信草稿仅驻留内存，恢复页面不会自动提交。

当前通知使用独立 push 模块，在收件事务中写入持久 outbox，异步投递 Web Push，不在收件路由中调用外部服务；Telegram 尚未实现。远程发件使用 commands 模块，实现领取/取消/过期和结果语义；不把 receive 的去重直接套到蜂窝 exactly-once。只有确有第二个消费者时才提取共享模块，不提前建立空泛的插件框架。

Android 网关按 ui、connection、sync、telephony、recovery、commands、calls、data、platform 分包。recovery 串行读取系统收件箱，广播和补漏共用本地收件关联与 outbox 事务。根包旧 Activity/Receiver 仅保留稳定组件名。SyncEngine 通过窄接口注入持久化和上传，JVM 可测；SyncRunner 负责 Android/HTTP 适配，JobService 负责调度生命周期。具体语义见 [Android P1](../gateways/android/docs/P1-SYNC.md)。配对与上传代码已实现且已本地部署；真实短信端到端、断网补传、短时锁屏同步/心跳及重启恢复已有用户确认；长期待机及专项兼容仍待验证，见 P1-ACCEPTANCE.md。

## 双运行环境

Node 端在 `app.mjs` 注入本地数据库、推送传输与定时器。Workers 只打包 `core.mjs` 和可移植的服务代码。构建阶段从相同的路由声明预编译 Ajv 校验器，并从空白 v14 数据库提取建表语句。Worker 禁用 `PRAGMA user_version`，使用私有表 `_sl_schema` 标明版本。升级数据库结构时必须同时实现云端迁移并复测导入导出。

Worker 的 `fetch` 使用固定的 `primary` 实例。业务事务通过 `transactionSync` 同步完成，网络发送在入库后由 Alarm 处理。根据下一条命令、通知、重试和清理时间安排唤醒。没有待处理任务时停止唤醒。维护期间只接受带独立密钥的迁移请求，普通 API 和后台投递均暂停。跨平台迁移不复制 Worker 内部表。

## 验证与变更约束

后端接口回归覆盖鉴权、配对竞争、幂等与持久化；Web 模型测试覆盖异步会话与分组；浏览器验证真实登录、刷新、详情、退出及响应式；Compose 验证实际构建和重建持久化。演示数据只用于独立测试库，不上传真实短信。每次扩展记录已实现的端、兼容策略和未验证的真机行为。

SIM inventory and immutable message mapping: [SIM-MAPPING.md](SIM-MAPPING.md). API business ownership: modules/sims; Android observation: telephony/SimInventory; Web editing and labels: features/sims.

### P2 远程发送

API新增 `modules/commands`，负责SQLite v6的持久命令、幂等、条件领取/取消与分段结果合并。Web `features/send` 使用同源API，发件记录与收件阅读游标分离；草稿仅内存。Android `commands` 处理当前配对的显式发送开关、持久领取游标和一次性执行记录，调用既有telephony/SmsSender；GatewayDatabase v5保留旧数据。SyncRunner复用网络执行器汇报/领取，前台15秒检查，后台不承诺即时性。无新常驻服务或依赖；旧Android兼容收件，新客户端遇旧服务端发送路由404跳过。

### 新来电同步

后端 `modules/calls` 的 service 拥有数据事务、routes 拥有 HTTP schema/认证，推送仍由 push 模块处理。Web `features/calls` 分为 API 类型/请求、纯合并模型、轮询 hook、页面与局部样式。Android `calls` 拥有系统记录采集、持久进度和事件上传；`sync` 保留唯一完整同步入口与共用 incoming-event 加急任务；UI 留在 `ui/CallSettingsPage`。不把来电伪装成短信，不增加网络常驻服务或第二套心跳。来电读取不依赖网络，心跳总窗口保持原限制。行为/兼容与字段见 [CALLS](CALLS.md)。

来电 SIM 解析集中于 Android `telephony/CallSimResolver` / `CallSimPolicy`，复用 `SimInventory`，不建立另一套卡身份。`calls/CallCollector` 读取来源事实，`CallStore` 原子保存归属补齐与重传，`CallSync` 使用带归属条件的 ACK 防止并发丢失。后端 calls service 处理单向补齐与设备归属验证；细节见 [来电规格](CALLS.md)。
