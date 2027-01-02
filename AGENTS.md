# SIMLink 工作约定

## 项目与范围

SIMLink 是开源、自托管的远程 SIM 工具：Android 留守端收发短信并同步可选的新来电记录，后端存储和路由事件，iOS、Android 客户端和 Web/PWA 提供日常访问。优先低维护成本与可靠短信闭环。默认单管理员、单体后端；不自行扩展微服务、旧 Android 兼容、MMS/RCS 或电话音频桥接。

开始工作时结合 docs/PLAN.md、验收记录和实际文件判断工程状态，不把规划或设计稿当成已实现的功能。

## 目录与指令

- `services/worker/`：Cloudflare 部署与迁移，参见 [Workers 说明](services/worker/README.md)。业务逻辑和 API v1 请求校验复用 `services/api/src`。涉及共享逻辑时同时执行两端测试。
- `services/api/`：后端。修改前读取 [后端约定](services/api/AGENTS.md)。
- `gateways/android/`：留守端。修改前读取 [Android 约定](gateways/android/AGENTS.md)。
- `design/`：设计资产、tokens、组件规格。修改前读取 [设计约定](design/AGENTS.md)。
- `docs/`：产品范围和行为规格。
- `apps/android/` 和 `apps/ios/`：与网关独立的原生客户端。使用 API v1 会话，禁止持有网关的设备凭证。参见两端 README。
- `apps/web/`：React + TypeScript PWA 与隔离的设计原型。修改前读取 [Web 约定](apps/web/AGENTS.md)，运行命令见模块 README。

修改任何目录前检查路径上的子 AGENTS.md；从根目录启动也要主动读取相关模块约定。子文件只补充本模块差异，不复制根文件。新增目录只有存在独立规则时才增加子文件。

## 按任务读取上下文

- 工程模块与依赖：[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。
- 范围、架构、阶段：[docs/PLAN.md](docs/PLAN.md)。区分已确认要求与建议默认值。
- 页面、认证、同步、发件状态：[docs/UX.md](docs/UX.md) 中相关章节。
- UI 工作：[design/README.md](design/README.md) 及涉及的组件、token、方向稿。
- 来电采集、通知与兼容：[docs/CALLS.md](docs/CALLS.md)，验证范围见 [来电验收](docs/CALLS-ACCEPTANCE.md)。

无需每次全文读取所有文档。用户当前明确要求优先于旧规划；发现相互矛盾时解决并同步相关规范，不让实现各自猜测。图片是视觉参照，不能推翻行为规格或状态真实性。

## 跨端修改流程

1. 定位需求及相关契约，检查后端、PWA、Android、存储和通知消费者的影响。
2. 修改 API、事件或命令时明确字段、错误、状态和兼容策略；既有 Android 安装不能依赖与服务端同时升级。
3. 更新所有受影响消费者，或记录明确的兼容/分阶段交付方式。代码同仓不意味着必须同时部署。
4. 执行与变更相关的检查，更新有变化的规格与运行说明。

跨端协议语义见 `docs/API-V1.md`，生成规则见 `packages/contracts/README.md`。修改路由或响应模型后执行 `npm run contracts` 与 `npm run contracts:check`。客户端只依赖生成产物和公开接口。

## 不可混淆的产品语义

- PWA 默认持久登录，网络失败不是登录失效；网页会话与 Android 凭证分离。
- 推送可全部关闭，短信访问仍正常；默认通知不含短信正文。
- 在线、SIM 可用、权限、已同步、已发送、已送达、用户已读分别表达。
- 发送结果未知不自动重发，过期未执行命令不补执行；发件目标 SIM 必须明确。
- 来电同步需显式启用，只采集启用后开始的入站电话；查看记录不等于回拨，未验证的 SIM 归属保持未知。来电权限失败不得阻塞短信。
- 测试/演示只用虚构短信、来电与凭证；日志、提交和截图不包含真实 OTP、正文、来电号码或密钥。

## 验证与交付

先查实际 manifest、构建文件、脚本和模块 README，再运行存在的命令。工程状态见 docs/PLAN.md，真机验收见 docs/P1-ACCEPTANCE.md，命令以各模块 README 为准。不编造测试/构建命令，也不为文档变更安装工程依赖。

检查按影响选择：文档验证链接/一致性，tokens 验证格式/颜色组合，行为修改验证关键路径，契约变化验证消费者与兼容性。没有工具或真机时说明缺口；不把静态图、模拟器结果或成功编译描述为真实短信验证。

交付说明改动、完成的验证及尚未验证部分。保持变更聚焦，保留无关现有工作。AGENTS.md 仅记录稳定工作约定；具体任务状态、完整产品细节和设计参数留在相应文档中。工程初始化或命令变化时更新本模块约定，不保留失效示例。

会话交接文件（如 `docs/HANDOFF.md`）和本地运维档案属于临时产物，不提交 Git。稳定需求、工程状态、可复用操作分别归入规格、计划和模块 README。公开截图仅放 `docs/images/`，须使用虚构数据并人工检查。
