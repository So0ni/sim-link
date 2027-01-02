# API v1 · 服务端首个可运行切片

正文预览增量：`GET /api/v1/push` 的订阅新增 `previewLength`（默认 0，关闭）。`PATCH /api/v1/push/subscriptions/:id` 接收并返回 `{previewLength}`（整数 0–200），需当前会话、Origin 和 CSRF；非本会话订阅返回 404，非法长度返回 400。设置按订阅持久化。Web Push 保留原字段，新增可选 `preview`；新版 Worker 将原 `body` 的发件人提醒作为标题，`preview` 作为正文，校验会话失败不显示二者。Android 上传契约不变。SQLite v11 增量迁移，旧服务端不能直接打开 v11 数据库。

当前实现位于 `services/api`。同一服务托管 `/` Web 页面和静态资源；前端资源公开加载不赋予 API 权限，PWA 已接入持久登录、收件读取及配对管理。Android 核心真实收件链路已有真机验证，具体版本和未覆盖场景见 P1-ACCEPTANCE.md。默认传输为同源 HTTPS JSON；请求上限 128 KiB，JSON 字段严格校验。响应 `Cache-Control: no-store`。时间统一为 Unix 毫秒，所有错误为 `{ "error": "code" }`；401 表示身份失效、403 表示 Origin/CSRF 拒绝，网络错误不能被客户端解释为退出登录。

## 登录与会话

单管理员由容器/本地 CLI 一次性创建，无公开注册。浏览器写请求必须携带与 PUBLIC_ORIGIN 完全相符的 `Origin`；除登录外还须带会话 Cookie 和 `X-CSRF-Token`。不启用跨域 CORS。

| 方法 / 路径 | 输入 | 输出 / 行为 |
| --- | --- | --- |
| GET `/.well-known/sim-gateway` | 无 | name、apiVersion=1、serverVersion、capabilities=[sms.receive] |
| GET `/healthz` | 无 | status=ok，仅存活检查，不证明管理员或设备就绪 |
| POST `/api/v1/auth/login` | password（12–1024 字符） | csrfToken；设置持久 HttpOnly Cookie |
| GET `/api/v1/auth/session` | Cookie | id、expiresAt、csrfToken；不续期 |
| POST `/api/v1/auth/resume` | Cookie、CSRF、Origin | ok；前台恢复时调用，每日至多续期一次 |
| POST `/api/v1/auth/logout` | Cookie、CSRF、Origin | 撤销服务端会话，清除 Cookie |
| GET `/api/v1/auth/sessions` | Cookie | sessions：id、name、current、createdAt、expiresAt、lastActiveAt |
| DELETE `/api/v1/auth/sessions/:id` | Cookie、CSRF、Origin | 撤销指定网页会话 |

90 天不活跃过期，会话摘要与期限存 SQLite，普通服务重启不退出。GET 轮询、设备上传均不续期。csrfToken 只存客户端内存，需要时通过 session 恢复；不得将 Cookie 或设备凭证写入前端 localStorage。登录保护见下节；默认不信任转发 IP。会话显示名和精确最近使用时间尚未实现，lastActiveAt 是最近一次续期时间。

### 登录限流与代理（SQLite v8）

登录通过 Origin 与请求格式检查后，按来源 IP 限流。IPv4 使用完整地址，IPv4-mapped IPv6 归一化，IPv6 按 /64 聚合。15 分钟内累计 5 次密码失败触发 60 秒冷却，之后每次冷却结束再失败，冷却依次为 120、240、480、900 秒，最高 900 秒。拦截期间不延长冷却；校验成功清除该来源失败记录；触发冷却后的失败记录最后更新 24 小时后过期。来源摘要、失败次数、冷却时间持久化到 SQLite，重启不清零。全局每 60 秒最多开始 30 次密码校验（成功失败均计数），每进程最多同时 2 次；并发满额返回 2 秒等待，不排队占用资源。持续分布式攻击仍可占用全局额度；此保护不替代入口流量防护。

限流响应为 `429 {"error":"try_later"}`，`Retry-After` 响应头为剩余整数秒。第五次错误密码可直接返回 429；一般密码错误仍为 401。PWA 根据响应头倒计时并暂时禁用提交，刷新页面不能绕过服务端限制；已有会话和 Android 凭证不受登录冷却影响。旧 PWA 可继续处理 429，旧 APK 无需升级。

`TRUSTED_PROXIES` 为显式逗号分隔 IP/CIDR 白名单，默认空。只有可信代理链上的 X-Forwarded-For 可用于来源判定，从右向左遇到首个不可信地址即停止；不信任所有代理、跳数或客户端任意 CF-Connecting-IP。代理必须覆盖或正确追加实际客户端地址，源站应限制为代理可达。部署步骤见后端 README。SQLite v8 新增 login_failures；升级前备份，旧服务端不能直接打开升级后的数据库。

## 配对和撤销

1. 已登录网页 POST `/api/v1/pairings`（CSRF/Origin），获得 `{ pairingToken, expiresAt, server, apiVersion: 1 }`。有效 5 分钟，一次性，令牌 256 位随机，不是短数字码。Web 本地生成配对二维码；也保留手动输入完整令牌。
2. Android 确认服务器域名后 POST `/api/v1/device/pair`：`{ pairingToken, name, apiVersion: 1 }`，获得 `{ deviceId, deviceToken, apiVersion: 1 }`。原子消费令牌；重复/过期均返回 400 pairing_invalid_or_expired，避免泄漏额外信息。
3. 配对请求全局每分钟 20 次；创建令牌每分钟 10 次。限流记录持久化，重启不清空；满额返回 429 try_later，响应 Retry-After 给出剩余等待秒数。
4. Android 用受保护存储保存 deviceToken，之后请求带 `Authorization: Bearer <deviceToken>`。浏览器会话与设备令牌不能互用。
5. GET `/api/v1/devices`（Cookie）列出 id/name/createdAt/revokedAt；DELETE `/api/v1/devices/:id`（CSRF/Origin）立即撤销设备后续上传，保留已有短信。

配对响应丢失时，令牌可能已消费；重新生成配对令牌，管理员可撤销遗留设备。服务端不保存可恢复的明文设备令牌，也不把永久凭证放入 URL。

## 收件持久化协议

Android 必须先本地持久化事件及 eventId，再上传；网络重试携带完全相同的 eventId 与字段。POST `/api/v1/device/messages`（设备 Bearer）：

```json
{
  "eventId": "example-local-event-uuid",
  "sender": "Example",
  "body": "Fictional message",
  "subscriptionId": 1,
  "receivedAt": 1790640000000
}
```

字段：eventId 1–128 字符；sender 1–256 字符；body 0–32768 字符；subscriptionId 非负 32 位整数或 null（未知）；receivedAt 非负整数且不超过服务端当前时间 5 分钟。时间偏差失败需修复时钟，不擅自改写原收件时间。subscriptionId 仅为设备当次观测，不是永久 SIM 身份，不用于跨换卡远程发件。

从 0.8.2 起，手动补录的上传和重试带可选请求头 `X-SIMLink-Import: manual`。服务端仍要求设备凭证，首次写入按未读处理，但不创建 Web Push、APNs 或 FCM 提醒。请求头不参与事件去重，重复上传不能补发或撤回提醒，也不会重置已读状态。其他请求头值返回 400。实时收件和自动补漏不带该头，沿用原时效规则，超过一小时的短信不再提醒。

旧网关可以照常上传。旧服务端会忽略这个请求头，最近一小时的手动补录仍可能触发提醒。需要静默补录时，请先升级服务端并确保反向代理转发该头。

提交 SQLite 事务后才返回 `{ eventId, sequence, syncedAt, duplicate }`；Android 仅收到匹配 ACK 后标记已同步。同设备同 eventId 同内容返回原 ACK（duplicate=true）；字段变化返回 409 event_conflict，不覆盖旧正文。不同设备事件 ID 空间独立。401 停止重试并提示重新配对；400/409 保留队列并提示处理；网络/5xx 可退避重试，不丢弃事件。换服务器时旧队列不得自动迁移。

网页 GET `/api/v1/messages?after=0`（Cookie）返回 `{ messages, nextCursor }`，按 sequence 升序每页最多 100 条；每条包含 sequence/deviceId/eventId/sender/body/subscriptionId/receivedAt/syncedAt、simKey、isRead（boolean）、readVersion（非负整数）。nextCursor 使用不透明字符串处理；拉取至空页。本阶段为追加收件流，不实现搜索、删除、通知或发件；阅读状态另走下述独立增量流。Android 的本地 outgoing 记录不得通过本接口伪装为 incoming。

## 交付边界

- 已实现：本文件列出的服务端接口、数据库 v1、容器部署与测试。
- Android 已实现：服务器连接页、Keystore 凭证、绑定配对 generation 的持久 outbox、JobScheduler 及匹配 ACK 后确认。自动补漏限于本次启用并授权后的系统收件箱。历史短信可在网关预览并确认后手动补入。已有本地记录和旧配对队列不自动转移。
- PWA 已接入：真实登录/前台会话恢复、配对管理、读取收件流；跨浏览器已读/未读同步已接入；发件、通知和 iOS 真机体验待验证。
- 真机下一步：明确选择测试后端，验证断网补传、重启和去重；不能把接口测试当成真实短信闭环。
- 用户已决定：当前小米发送确认框仅记录为机型限制，不继续专门适配或调查，不阻塞 P1。


内网调试例外：服务端显式 ALLOW_INSECURE_HTTP=1 可接受指定 HTTP PUBLIC_ORIGIN；Android 仅 Debug APK 在用户显式选中后接受 HTTP，Release 仍强制 HTTPS。HTTP Cookie 不带 Secure，Origin/CSRF 与接口鉴权保持不变；详细配置见服务端 README。


## 配对二维码 v1

二维码为 UTF-8 JSON 文本，不是 URL，不包含长期 deviceToken：

```json
{
  "type": "simlink.pairing",
  "version": 1,
  "apiVersion": 1,
  "server": "https://sim.example.com",
  "pairingToken": "<43-character-base64url-token>",
  "expiresAt": 1790000000000
}
```

expiresAt 为 Unix 毫秒，以配对接口返回值为准。Web 五分钟到期后移除展示；隐藏二维码不等于撤销尚未使用的配对码。Android 限制载荷 4096 字符，校验类型、版本、origin、令牌和过期时间，扫描只填表；用户确认目标地址后才连接。HTTP 仍需 Debug 手动同意，Release 拒绝。相机扫描由 ZXing 在设备本地完成，无外部二维码生成服务。


### 凭证生命周期说明

`pairingToken` 仅用于一次设备注册，服务端原子消费后生成新的独立 256 位随机 `deviceToken`，两者不是同一值。后续设备接口仅接受 `deviceToken`；服务器保存其 SHA-256 哈希，Android Keystore 加密保存原值。每个设备独立，可单独撤销。它是认证用 Bearer 令牌，不是双方消息加密密钥；服务器身份验证与传输加密使用 HTTPS/TLS。HTTP 调试不因持有 token 而获得加密。此版本未实现自动密钥轮换或应用层双向签名。


## 心跳与解除配对（API v1 增量）

`POST /api/v1/device/heartbeat`：设备 Bearer 鉴权，JSON `{}`，返回 `{ receivedAt }`（服务器 Unix 毫秒）。不接收客户端时间，不含短信正文。成功收件上传（含幂等重放）也更新最近联系时间。

`GET /api/v1/devices` 新增 `lastSeenAt`（可空）、`presence`（unknown/online/offline）、`serverTime`。从未收到心跳/短信为 unknown；35 分钟内有联系为 online，否则 offline。状态是最近联系推断，不保证设备此刻可达。旧客户端字段仍兼容，`revokedAt` 在有效设备列表中为 null。

`POST /api/v1/device/unpair`：设备 Bearer 鉴权，JSON `{}`，返回 `{ ok: true }`；删除该设备凭证与设备条目，保留短信。重复请求返回 401，Android 视为凭证已经失效，继续清除本机配置。管理端 `DELETE /api/v1/devices/:id` 同样移除条目并保留短信。

SQLite v2 为设备添加 last_seen_at，并将短信来源 ID 改为独立历史标识（不再外键依赖有效设备表），保留消息序号和游标；迁移删除 revoked_at 非空的旧设备。后端不能推断旧版只在本机解绑的设备，需由管理员移除。上线前备份；v1 服务器不能直接打开 v2 数据库。


Web 收件流继续使用游标增量轮询，无新接口：可见且联网时，每次请求完成约 5 秒后再请求；每轮最多 20 页，隐藏暂停，重新可见/联网立即检查。请求失败保留游标、列表和登录态（401 除外），退避最长 60 秒。此机制不提供后台系统通知，不表示已实现 Web Push。

## SIM 清单、用户号码和历史关联（SQLite v13）

能力 `sim.inventory`。设备 Bearer 鉴权 `POST /api/v1/device/sims`：

```json
{"status":"available","sims":[{"key":"00000000-0000-4000-8000-000000000001","subscriptionId":1,"slotIndex":0,"carrier":"Example Mobile"}]}
```

status 为 available / permission_required / unavailable；后两者 sims 必须为空。最多 16 项，key 与 subscriptionId 各自不能重复，key 为 36 字符小写 UUID 格式，slotIndex 从 0 开始。完整清单替换当前在用状态，历史记录保留；同一 key 不允许改变订阅编号或卡槽（409）。成功返回 `{ok:true,serverTime}`，时间为服务端毫秒时间戳。旧服务器可能省略 serverTime，恢复卡片时可取心跳的 receivedAt。上报不会覆盖名称和号码。可用清单中缺失的卡转为 inactive，对应 pending 命令以 sim_changed 拒绝。清单无法读取时，原 active 转为 unknown，原 inactive 保持不变。

浏览器会话 `GET /api/v1/sims` 返回 `{sims:[{id,deviceId,simKey,subscriptionId,slotIndex,carrier,name,phoneNumber,state,reportedAt,historyTargetId}]}`；state 为 active / inactive / unknown / detached，表示最后上报状态，不等于当前可发送。`PATCH /api/v1/sims/:id` 需 Origin/CSRF，body `{name,phoneNumber}`，备注 0–40 字符、号码输入 0–32 字符，规范化后可空或为可选 + 与 6–20 位数字。400 无效输入、404 记录不存在。号码不用于自动合并设备或历史数据。

新增两个可独立发现的能力，均返回 `{ok:true}`。缺少相应接口的旧服务端可能返回 404。

- `sim.number.v1` 对应设备 Bearer 鉴权的 `POST /api/v1/device/sims/number`，请求体为 `{key,subscriptionId,slotIndex,phoneNumber}`。用户逐卡确认后发送，号码不可为空，格式与 Web 相同。仅当前设备的在用映射、订阅及卡槽都匹配且号码为空或相同时允许写入。格式无效返回 400，凭证无效返回 401，映射或已有号码冲突返回 409 `sim_or_number_changed`。
- `sim.history.v1` 对应浏览器会话及 Origin、CSRF 校验的 `PATCH /api/v1/sims/:id/history`。请求体为 `{targetId}`，使用服务器 SIM 行 ID。仅允许同一已配对设备的 inactive 来源关联 active 目标，null 表示取消。来源不存在返回 404，条件不符返回 409 `invalid_history_target`。GET 清单中的 historyTargetId 默认为 null。恢复活动的来源自动解除关联。关联只用于短信和来电视图，不参与命令领取、历史 key 或会话重写。

设备收件接口增加可选 `simKey`，与事件其他字段一同参与重试冲突检查；提供 simKey 时 subscriptionId 不得为 null。浏览器消息返回 simKey（旧记录为 null）。设备列表增加 inventoryStatus、inventoryAt（未上报为 null）。映射与升级边界见 [SIM-MAPPING.md](SIM-MAPPING.md)。

## 安装身份与恢复（0.3.1-p1）

能力 `device.identity`；well-known 增加持久 `serverId`。配对请求允许可选 installationId（36 字符小写 UUID），响应增加 serverId。旧客户端不带 installationId 的新设备配对仍兼容。

- `POST /device/identity`：设备 Bearer；body `{installationId,deviceId,serverId?}`。deviceId 必须匹配凭证，已提供 serverId 必须匹配当前数据库。第一次通过有效旧凭证登记安装身份；响应 `{installationId,deviceId,serverId}`。错误凭证 401、身份冲突 409。重复同一登记幂等。
- `POST /devices/:id/pairing`：管理员 Cookie、Origin/CSRF，生成绑定指定设备的五分钟单次恢复邀请，响应沿用配对二维码格式。只能针对已配对设备或已登记的可恢复安装；不存在返回 404。
- `GET /devices/recoverable`：管理员会话；返回已解绑但保留安装身份的 `{devices:[{id,name}]}`，不包含有效凭证，不混入正常设备列表。

已知 installationId 使用普通邀请码返回 409，必须由管理员生成指定恢复邀请；不同 installationId 不得消费原安装的恢复邀请。成功恢复保留 deviceId、名称、SIM 与短信，轮换 token 并使其他恢复邀请失效。明确解绑取消未消费的恢复邀请，但保留安装恢复索引。完整语义见 [设备身份](DEVICE-IDENTITY.md)。

## 阅读状态（SQLite v5）

单管理员共享、按消息存储。旧记录和新收件均默认 `isRead=false, readVersion=0`，不猜测历史是否读过。与 Android 的系统已读、上传 ACK、送达无关；Android 上传协议和 ACK 不变，既有安装无需同时升级。旧 Web 可继续读取新增字段。

- GET `/api/v1/messages/reading?after=0`：Cookie 鉴权，返回 `{states:[{sequence,isRead,readVersion}],nextCursor}`。独立于新增短信游标，按全局递增 readVersion 升序，每页最多100项；只返回已修改消息的最新状态，不是审计日志。默认版本0由收件页携带，独立流不重复发出。游标校验同收件流；不从 PATCH 返回值推进轮询游标。
- PATCH `/api/v1/messages/reading`：Cookie + 同源 Origin + CSRF，设备 Bearer 不可用。请求 `{isRead:boolean,messages:[{sequence,readVersion}]}`，1–100个不同消息 ID。版本为调用者最后确认的版本，每项比较后更新。成功接受的项（包括同值写入）获得独立递增版本；过时项保持原状态。返回200 `{states:[...当前状态],conflicts:[...冲突消息ID]}`，可部分成功；客户端展示冲突并让用户确认后重试，不自动覆盖。重复ID/无效字段400；任一消息不存在404且整批不写。鉴权沿用现有401/403策略。
- 服务端事务持久化状态和全局时钟。重复收件不改变阅读状态。只更新明确列出的消息，新到消息不被旧请求整会话清空。
- Web 独立推进两个游标，各轮最多20页。分页间状态可再次前移，后续页仍能发现；客户端按每条消息版本合并，保留未加载消息的状态直到对应收件页到达，丢弃较旧响应。页签卸载取消请求并丢弃私密内存；写入结果不确定时由后续轮询校准。

升级前备份数据库及 WAL（或使用 SQLite backup）；不以旧服务打开 v5 数据库。新 Web 需要 v5 后端，同一容器构建部署；旧 Android 无需修改。

## P2 远程发送（2026-09-29，能力 `sms.send.v1`）

服务端SQLite v6，保留既有消息、阅读版本与会话。先升级服务端，再升级Android 0.4.0-p2/code9。旧Android不必同步升级：仍可收件，但发送能力默认关闭。新Android连接旧服务端时发送能力路由404会跳过远程发送，不影响原收件上传。无需修改既有heartbeat或SIM上报body。

浏览器端均使用已有持久会话；所有写请求需Origin/CSRF：

- `POST /api/v1/commands`：`{requestId,simId,recipient,body}`。requestId是调用方UUID，simId来自SIM清单，号码必须国际格式 `+[1-9][0-9]{6,14}`（去除空白、括号与短横线），正文1–1600字符且非全空白，旧版可选waitOffline布尔仍接受但忽略，不参与幂等内容比较。成功200返回命令。不可变目标包括deviceId、simKey、subscriptionId、slotIndex；服务器时间起1小时有效。发送能力必须已启用且SIM最后上报active；统一允许离线排队，不再要求60秒内的能力上报；普通heartbeat不代表可即时领取。409包括`idempotency_conflict`、`sim_unavailable`、`send_not_enabled`；400无效输入，429频率限制（每分钟30次）。同requestId相同规范化内容返回原命令，不续期；不同内容409。
- `GET /api/v1/commands`：`{commands:[...]}`，最近200条，按提交时间倒序。独立于收件sequence/阅读游标，不将发件标成入站或用户已读。当前无历史分页。
- `GET /api/v1/commands/request/:requestId`：查询原请求，404表示未找到。提交超时需先查询；若未找到且用户继续，重用原requestId及完全相同内容，不创建新键。
- `POST /api/v1/commands/:id/cancel`：只有pending可取消（已cancelled幂等），404不存在，409已领取或结束；领取/取消在数据库事务内竞争。设备撤销会取消尚未领取命令，保留历史。

设备端使用独立Bearer凭证，无浏览器Cookie：

- `POST /api/v1/device/send-capability`：`{enabled:boolean}` → `{ok:true}`。Android仅在当前配对已主动启用远程发送，且SEND_SMS/READ_PHONE_STATE已授予时上报true；否则false。设备列表增量字段sendCapability（0/1）、sendCapabilityAt（服务端时间）。重配会清零能力。
- `POST /api/v1/device/commands/claim`：`{requestId:UUID}` → `{command:null|命令,serverTime}`。Android在联网领取前持久化requestId，响应丢失重试同键只返回同一领取；新键不再领取已claimed的任务。仅领取本设备pending且未过期、目标映射active的命令；已变化映射记rejected/sim_changed。没有“租约超时重新入队”。空响应不绑定任务。
- `POST /api/v1/device/commands/:id/result`：`{claimRequestId,rejection,parts,interrupted}` → 命令。rejection为null或permission_required/sim_changed/expired/connection_changed/execution_interrupted；执行前确定未发送可拒绝。parts为最多32项整数或null，未拒绝时至少1项，-1为Android RESULT_OK，其他整数为系统发送失败码，null未收到结果。第一次确认的非空结果不可改，后续空值不撤销已有结果，长度不可改变；晚到回执可以完善未知结果。404非本设备/无命令，409领取键或结果冲突。interrupted标记调用边界异常，不触发重发。

命令返回：id、requestId、deviceId、simId、simKey、subscriptionId、slotIndex、recipient、body、createdAt、expiresAt、claimRequestId（未领取null）、claimedAt、reportedAt、serverTime、state、reason、parts、interrupted。所有API仍no-store。时间轴只展示服务端接收/领取/报告时间；没有伪造蜂窝提交或对端送达时间。

状态：pending等待手机；claimed只证明领取；领取后120秒无结果投影为unknown。pending超时为cancelled、reason=expired，后台每30秒清理，读取/领取时也检查截止时间，claimed不因过期冒充“未发送”。全部分段成功为sent，无送达报告；全部明确失败为failed，成功与失败混合为partial，其余为unknown；cancelled和rejected均表示未发送。既有任务保留原expiresAt，不延长历史任务；既有expired仍可读。过期检查同时在服务端领取与Android蜂窝提交前执行；Android以响应serverTime计算剩余时间，减去完整请求耗时与本机单调时钟经过时间，不依赖手机墙上时钟。

Android先持久化领取游标，再领取；收到命令后在同一事务保留不可重入执行记录并推进游标，随后校验配对、权限、逻辑SIM与有效期。每个分段先落盘再调用SmsManager。已有执行记录绝不再次调用蜂窝发送；重启只补报已存分段，没有本地发送记录的执行中断记拒绝。网络重传的是命令/回执，不是短信。不能承诺蜂窝exactly-once。

## Web Push（2026-09-29）

新增管理员会话 `/api/v1/push` 接口，订阅归属当前会话，写操作使用现有 Origin/CSRF 策略；Android 协议不变。字段、限流、状态与兼容边界见 [Web Push 接口](WEB-PUSH.md#接口)。

### 网页登录会话列表

`GET /api/v1/auth/sessions` 仅返回未过期会话，当前会话置顶，其余按最近访问排序。`name` 为 User-Agent 推断的粗粒度系统/浏览器描述，不保存原始 User-Agent 或 IP，不代表硬件唯一身份。`current` 为布尔值；`createdAt` 是本次密码登录创建会话的时间；`lastActiveAt` 在登录或显式前台 `/auth/resume` 时更新，普通 API 读取、通知和轮询不更新。时间单位为毫秒。

SQLite v9 新增独立会话元数据表；旧会话保留有效凭证，未记录的时间为 null，前台恢复只补最近访问，不推测初次登录时间。续期与元数据更新在同一事务中，不能复活已撤销会话。注销级联清除该会话的元数据、推送订阅及待发通知，不影响 Android 凭证和短信。新增响应字段兼容既有客户端；Android 无需升级。


## 未读总数与通知诊断（2026-09-30，SQLite v10）

- `GET /api/v1/messages/summary`：管理员会话，响应 `{sessionId,csrfToken,unreadCount}`。count统计服务端所有`is_read=0`短信，不受分页、SIM筛选、500条缓存限制；未登录401。csrfToken沿用auth/session的会话CSRF机制；响应no-store。
- `GET /api/v1/push`：保留原lastDelivery，新增每订阅最近10条`deliveries`。每条包含`id,state,attempts,createdAt,attemptedAt,acceptedAt,workerReceivedAt,notificationShownAt,result`。后3项未知为null。创建/尝试/受理使用服务端毫秒时钟，Worker收到/显示调用完成为客户端回报的毫秒时钟，不作端到端精确时延或用户已看见的证明。无endpoint、密钥、号码、正文。
- `POST /api/v1/push/jobs/:id/receipt`：管理员会话 + Origin/CSRF；body `{receivedAt,shownAt}`，非负安全整数毫秒，shownAt可null。只允许当前会话所属订阅的job，未知/跨会话404；每会话每分钟120次限制。首次非空回报保留，重复回报幂等，回报不改变通知状态或短信阅读状态。

推送payload新增非敏感随机`jobId`供诊断关联，旧Worker忽略新字段。新Worker遇summary404回退旧auth/session校验并不更新角标；旧服务不支持阶段回报时忽略回报失败。推荐先升级后端，再接受PWA更新；Android收件/发送接口不变，可独立升级。

SQLite v10仅为push_jobs增加三个可空阶段时间字段，保留短信、VAPID、订阅、队列、会话；升级前一致性备份。旧服务器拒绝打开v10，回滚需配合备份恢复，不能只更换镜像。

通信状态展示补充（2026-10-01）：presence 的 online/offline/unknown 字段及 35 分钟阈值不变；PWA 将 offline 显示为“长时间未通信”，不是已证实网络断开。独立心跳唤醒继续使用原 POST /device/heartbeat，不修改短信及命令契约。

## 新来电同步（2026-10-02，SQLite v12）

未接来电 Web Push 的 `body` 用作提醒标题，`preview` 用作通知正文，包含来电号码或“号码未提供”，独立于短信 `previewLength` 设置。沿用 Worker 会话验证与详情链接，不新增数据库字段。

发现能力新增 `calls.receive.v1`。旧接口不变；推荐服务端先升级。Android 0.5.1 起通过官方电话账户接口复用短信 simKey；无法确认时仍为 null。

设备 Bearer `POST /api/v1/device/calls`，全部字段必填：

```json
{"eventId":"fictional-call-1","number":"+12025550147","outcome":"missed","startedAt":1000,"durationSeconds":0,"simKey":null}
```

`eventId` 1–128 字符；number 为 null 或 1–256 字符；outcome 为 incoming/missed/rejected/blocked；startedAt 非负安全整数毫秒（不得超过服务端时间 5 分钟）；durationSeconds 为 0–31536000 整数；simKey 为 null 或 36 字符 UUID 形状字符串。结果 `{eventId,sequence,syncedAt,duplicate}`；按 deviceId/eventId 唯一，同内容重放返回原 ACK。simKey 允许从 null 单向补齐为该设备已上报的 key，保留原序号、同步/查看时间且不重复通知；null 重放不擦除已知 key。其他业务字段变化或已知 key 改为另一 key 返回 409 event_conflict。提供尚未归属该设备的 key 返回可重试 503 service_unavailable，设备需先上报 SIM 清单。事务提交后 ACK，并在同一事务内按时效为新 missed 创建私密推送任务。

设备 Bearer `POST /api/v1/device/calls/status`：`{enabled:boolean,permission:boolean,checkedAt:number|null,pending:number}`，checkedAt 非负毫秒，不得超过服务器 5 分钟，pending 非负安全整数；返回 `{ok:true}`。状态为最近上报快照，不代表实时可用。未上报与 false 不混淆。

浏览器 Cookie：

- `GET /api/v1/calls?before=<cursor>`：按 sequence 倒序每页最多 100，省略 before 从最新上传开始。返回 `{calls,nextCursor}`，尾页 nextCursor=null。每条含 sequence/deviceId/eventId/number/outcome/startedAt/durationSeconds/simKey/syncedAt/viewedAt；Web 按 startedAt 排序已加载记录。
- `GET /api/v1/calls/:id`：单条详情，未知 404 call_not_found。
- `POST /api/v1/calls/:id/view`：Cookie + Origin/CSRF；只将首次 viewedAt 写为服务端当前时间，重复幂等，不修改通话结果；返回 `{ok:true}`。
- `GET /api/v1/calls/status`：`{devices:[{deviceId,name,enabled,permission,checkedAt,pending,reportedAt}]}`；enabled/permission 为 0/1，未上报字段为 null。

网络错误保留队列；400/409 阻塞单条，401/403 停止连接，旧服务端 404 保留来电队列但不影响短信。来电权限拒绝仅禁用系统记录读取。历史来电在设备撤销后保留，凭证立即失效。通知、查看状态、系统通话结果、设备心跳互不推断。详情见 [来电设计](CALLS.md)。

## 0.7.0 通知核对

`POST /api/v1/push/notifications/status` 需要当前网页会话、同源 Origin 和 CSRF。发现文档声明能力 `push.notifications.status.v1`。该查询不会标记已读或改变推送任务。

请求示例

```json
{"tags":["message:15","call:8"]}
```

响应示例

```json
{"dismiss":["message:15"]}
```

每批 1 至 100 个不同的标识，类型为 message 或 call，后接冒号和不含前导零的正整数序号。只返回当前会话订阅曾入队、仍有任务记录、且对应短信已读或来电已查看的标识。忽略未知序号、其他会话的任务及未读事件。无效输入返回 400，缺少登录返回 401，同源或 CSRF 校验失败返回 403。旧服务端返回 404 时本地已读清理仍可工作。

机器可读规范和生成方式见 [契约目录](../packages/contracts/README.md)。

## 0.8.1 原生通知与客户端登录

客户端使用与 PWA 相同的管理员登录、会话恢复、续期和注销接口，独立保存本机 Cookie。请求仅发往用户确认的 HTTPS Origin。写请求使用该 Origin 和 `X-CSRF-Token`。原生 User-Agent 用于显示粗略的平台名称，不影响权限。旧网关的 Bearer 凭证不能访问这些端点。

下列路径均位于 `/api/v1`。能力标识 `push.native.v1` 表示存在这组接口。旧服务端 404 时继续前台同步。

| 方法与路径 | 请求 | 成功响应 |
| --- | --- | --- |
| `GET /push/native` | 当前登录会话 | `{"apns":false,"fcm":false}`，两个布尔值独立指示配置状态 |
| `POST /push/native/register` | `platform` 取 `apns` 或 `fcm`，`token` 为 APNs 十六进制或 FCM 注册令牌 | `{"id":"…"}`。同一会话、平台和令牌重复注册沿用原 ID |
| `DELETE /push/native/{id}` | 本会话持有的订阅 | `{"ok":true}` |
| `POST /push/native/{id}/test` | 本会话持有的订阅 | `{"ok":true}`，只代表测试通知已入队 |

未登录返回 401，Origin 或 CSRF 无效返回 403，非本人订阅或已失效 ID 返回 404，令牌格式不正确返回 400，未启用的通道注册或测试返回 503。平台令牌轮换或迁移到新会话会清除旧任务。生产配置见[服务端说明](../services/api/README.md)。

APNs 自定义字段或 FCM data 含 `sessionId` 和 `eventKey`。事件键取 `message:序号`、`call:序号` 或 `test:UUID`。仅静默清理附加 `action=dismiss`。客户端先核对会话，再读取原记录。序号相同的短信和来电分别处理。核对接口 `POST /push/notifications/status` 同时识别原生和网页订阅。快捷回复沿用 `POST /commands` 与原请求幂等规则，拒绝跨卡、失效会话及无法核实的号码。
