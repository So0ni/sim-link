# API v1 契约

[openapi.json](openapi.json) 使用 OpenAPI 3.1，基地址为 `/api/v1`。它覆盖所有 v1 路由、请求体、认证方式和核心业务响应。没有响应模型的操作只声明成功状态。阅读规则、旧客户端降级、推送隐私与字段语义见 [API v1](../../docs/API-V1.md)。

使用 Node.js 24，从仓库根目录运行以下命令。

```sh
npm ci
npm --prefix services/api ci
npm run contracts
npm run contracts:check
```

- 服务端 [路由注册](../../services/api/src/routes.mjs) 提供路径和请求校验规则。[spec.mjs](../../scripts/contracts/spec.mjs) 收集这些定义，补充认证、参数和响应模型。只在开发期运行。
- [生成器](../../scripts/contracts/generate.mjs) 同步写入此目录、[Web 类型](../../apps/web/src/shared/api/contract.generated.ts) 和 [Android 请求类](../../gateways/android/app/src/main/java/dev/simlink/gateway/contract/ContractGenerated.kt)。提交生成结果。客户端可以独立构建，无需导入后端代码或在构建时拉取规范。
- `contracts:check` 比较生成内容、核对三端版本，并用临时数据库和 Fastify 注入请求验证主要响应。更改可选字段或空值时，同时检查旧版客户端的输入输出和错误路径。生成的类型不代替运行时校验。

## 移动端回归

[mobile.json](fixtures/mobile.json) 从独立测试库的 v1 响应提取，只有虚构数据。其中一条旧短信特意省略可选 simKey。根目录校验响应结构，Android JVM 与 iOS XCTest 在同一数据集上核对分组、发送目标、已读版本和空值。不要用真实库生成测试样本。
