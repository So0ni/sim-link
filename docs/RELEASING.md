# 发布与开源准备

0.9.1 使用现有 API v1、服务端 SQLite v14、网关 SQLite v9。发布前运行 `npm run check`、`npm run worker:check` 和 `npm --prefix services/api run test:compose`，检查构件中没有运行数据库或密钥。CI 仅上传 Worker 构件。GHCR 需要显式触发镜像工作流或发布与服务端版本一致的标签。部署与数据切换分开执行，参见 [Docker](DOCKER.md)、[Workers](../services/worker/README.md)、[迁移手册](MIGRATION.md)。

0.8.2 沿用服务端 SQLite v14，建议先升级服务端以抑制手动补录的通知。网关包名不变，使用原签名覆盖安装，SQLite v8 自动升级到 v9。旧版网关不能直接打开 v9，请勿通过卸载或清除数据回退。

当前为 Alpha，已配置 GitHub 远程与 CI，尚未发布正式签名 APK / 公共容器镜像。这里记录可复用步骤，私人环境、签名文件和会话交接记录保留在仓库外。

## 当前准备情况

- [x] MIT、自有代码与第三方资产说明。
- [x] 根 README、贡献、安全、隐私和更新记录；Issue / PR 模板。
- [x] 当前树排除交接文档、运行数据和原始 QA 截图；公开截图使用人工复核的虚构数据。
- [x] CI 覆盖 API、Web、两个 Android 模块、iPhone 模拟器及隔离 Compose 验证；Actions 固定 commit SHA，Dependabot 定期更新。
- [x] 历史中的交接、原始 QA 截图及已识别私人环境信息已清理；个人作者/提交者邮箱已替换为非个人占位邮箱。
- [ ] 检查私密漏洞报告和分支保护。
- [ ] 完整第三方/传递依赖许可核对与发行包声明。
- [ ] 正式 APK 签名密钥、签名构建及升级安装验证。
- [ ] 真实手机 Push、远程发件与后台验收，升级及备份恢复演练。
- [ ] 管理员密码恢复功能；短信保留期管理另行排期。

尚未勾选的事项不能在 README、发布页或徽章中标为通过。Alpha 可以列出已知缺口；正式稳定版需完成对应验收。

## 私人历史与首次公开

已对现有 Git 历史执行清理，保留有意义的开发提交，不需要从源码包重新建仓。交接文档和原始 QA 截图已从历史移除；开发域名、私人 IP、本机用户路径与部署路径已替换为通用示例。作者名称保留，个人邮箱改为 `contributors@example.invalid`；本仓库后续提交暂使用该占位邮箱，配置个人 GitHub 身份时应使用自己的 GitHub noreply 地址。

旧历史及临时快照仅备份在被忽略的本地私有目录，不随仓库推送。应用生成的旧快照引用及旧 reflog 已清理，避免继续保留被移除的数据。历史改写导致 commit ID 改变；验收文档中的旧镜像标签仍记录当时实际部署版本，不要求线上镜像同时改名。

公开时推送审查后的 `main` 分支，不使用包含本地工具引用的镜像推送。此轮完成的是已知私人信息和常见密钥标记检查，不替代完整安全审计；发现真实凭证仍须先撤销/轮换。

## 本地发布检查

按各模块 README 安装固定依赖并执行检查。工作流见 `.github/workflows/ci.yml`。`scripts/check-public-repo.py` 检查当前被跟踪文件、常见私钥/token 和文档链接，不代替完整历史扫描、图片复核或漏洞审计。

```sh
python3 scripts/check-public-repo.py
npm --prefix services/api test
npm --prefix apps/web run typecheck
npm --prefix apps/web test
npm --prefix apps/web run test:sites
npm --prefix apps/web run build
gateways/android/gradlew -p gateways/android :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
npm --prefix services/api run test:compose
```

Compose 检查使用独立项目/临时数据，不要将测试脚本改为指向个人服务的数据卷。发布前从干净 clone 按公开步骤重建；不能依赖本地 `node_modules`、SDK 路径或未跟踪脚本。

## APK 与容器发行

当前 Gradle 的 Release 构建未配置签名，产物不能作为正式可安装包宣传。建立正式签名流程时：

- 密钥离线生成并备份，密码与密钥通过受保护的构建环境提供，不写进 Git、命令参数或日志。
- 固定 applicationId，递增 versionCode，保留同一签名身份；已装 Debug 包不能假定能直接覆盖为正式签名包。
- 用 `apksigner verify --verbose` 验证签名，安装验证权限、配对及升级后的数据保留，再发布 APK 和 SHA-256。
- 容器先验证支持的目标架构，再发布有版本号的镜像及 digest，不宣称未构建/测试的架构可用。
- 附第三方许可、兼容矩阵、数据库版本、升级与回滚说明；不把 Debug 产物当正式发行版。

## 升级、备份与恢复

按 [后端 README](../services/api/README.md) 创建停写一致性备份。升级前记录镜像版本和数据库 `user_version`；降级旧服务不能直接读取新版本数据库。

恢复演练使用独立新卷：停止测试服务，将备份（含 WAL）解包至该卷，确认 UID/GID 和权限，用备份对应版本启动；检查完整性、短信数量、设备、会话以及推送身份，再验证升级。恢复后凭证仍可能有效，演练环境不应联系真实 Android 或投递真实通知。完成演练后只清理演练卷，保留源备份和生产卷。

## 本轮本地验证记录（2026-09-29）

API 29/29、Web 30/30、Sites 4/4，Web typecheck/build 通过；Android JVM 检查、lintDebug、Debug/未签名 Release 构建通过；隔离 Compose 构建、鉴权、配对、收件、发件 mock、容器重建持久化检查通过。Docker 发行内容已增加项目许可证与第三方说明。

当前树检查及其临时仓库反例（交接文件、断链、私钥标记）通过；CI YAML 已解析，Actions 引用核对官方远程 tag 对应 commit。未在 GitHub Runner 执行，不称为远程 CI 已通过。没有修改生产服务或使用真实短信。

## 原生使用端检查

分别在 `apps/android` 和 `gateways/android` 运行 Gradle 验证，并核对输出包名及签名。不要使用客户端 APK 覆盖网关。旧网关升级必须沿用原签名。iOS 从仓库中的 [XcodeGen 工程定义](../apps/ios/project.yml) 生成项目，在 Xcode 26 运行模拟器和 Release 构建。签名、描述文件和供应商凭证属于部署者的私有配置。

将测试设备与日常设备分离。先核对登录、撤销、同号码不同 SIM、失联期间的原请求核对、未接来电及新旧客户端混用。真实手机安装、推送和蜂窝收发需要由部署者另行验收。
