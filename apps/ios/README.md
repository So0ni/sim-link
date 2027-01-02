# SIMLink · iPhone 客户端

Swift 6 与 SwiftUI，最低 iOS 26。主界面采用系统标签栏、大标题、原生搜索和 Liquid Glass 输入控件。iPhone 通过已登录的 API v1 会话访问自托管服务。实际收发短信仍由已配对的 [Android 网关](../../gateways/android/README.md) 完成，iPhone 无需读取本机短信。

## 构建与测试

使用 Xcode 26、对应的 iOS 26 模拟器以及 XcodeGen。请保留仓库目录结构。生成项目时，macOS 自带的 sips 从现有 Web 图标生成应用图标，测试目标还会读取仓库中的共享契约样本。项目文件和生成的 PNG 都不需要提交。

在仓库根目录运行下列命令。如已安装 XcodeGen，跳过第一行。

```sh
brew install xcodegen
cd apps/ios
xcodegen generate
xcodebuild -project SIMLink.xcodeproj -scheme SIMLink \
  -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
xcodebuild -project SIMLink.xcodeproj -scheme SIMLink \
  -destination 'platform=iOS Simulator,name=iPhone 17' CODE_SIGNING_ALLOWED=NO test
```

本机模拟器名称不同，可通过 `xcrun simctl list devices available` 选择已安装的设备。测试目标包含 API 样本、模拟 URLSession 登录和发件中断后重启核对、号码与 SIM 隔离、阅读版本、通知路由和加密缓存测试。界面测试仅在 XCTest 中使用虚构数据，用 UIHostingController 生成登录、收件、会话、新建短信、设备、来电和设置截图，作为测试附件保存。

真机安装请打开生成的 SIMLink.xcodeproj，选择自己的签名团队和唯一 Bundle ID。默认项目可直接测试普通登录、收发和同步，不要求 APNs。切换 Bundle ID 会建立独立的本地存储。

## 使用与升级

1. 输入自托管实例的 HTTPS Origin 和管理员密码。应用不会跟随重定向，不允许忽略证书错误或通过明文 HTTP 传输凭证。
2. 已有配对、SIM、短信、来电和命令沿用服务端数据。首次使用可在「设备」创建配对二维码或恢复已有网关。配对码保留五分钟，扫描前请核对地址。
3. 远程发送需在留守手机显式启用。新建短信需要选择可发送的 SIM 和国际号码。回复只使用原始设备及 SIM，历史关联不改变发件目标。提交后若连接中断，保留原始请求。点「核对并继续」并确认后，应用先查询原编号，只有服务器明确返回 404 时才按原参数继续提交。若同一编号已用于不同内容，恢复原草稿并提示核对，绝不自动重发。
4. 前台按增量游标同步收件和阅读状态，发件列表显示最近 200 条，来电可按需向前翻页。查看来电只写查看状态，选择回拨会打开此 iPhone 的电话功能。

账户 Cookie 和本地加密密钥位于解锁后才能访问的设备专属 Keychain，管理员密码不落盘。SwiftData 使用会话专属密钥加密最近记录和待核对的发件请求。已打开页面遇短暂断网会保留内容。冷启动先验证会话，验证失败不展示历史数据。清空最近缓存不会丢失待核对请求。退出登录会撤销服务端会话并清理本机数据。若离线时仅移除本机登录，应在另一客户端撤销对应会话。

## 可选的 APNs 推送与快捷回复

在该目录运行 `xcodegen generate --spec project-apns.yml` 生成带推送权限的工程。需要支持 Push Notifications 的苹果开发者团队、已启用该能力的 App ID 和匹配的签名配置。Debug 默认使用 development 环境，Release 使用 production。配置自托管服务端的 APNs topic 与应用最终 Bundle ID 保持一致，环境与签名匹配。APNs 私钥仅保存在服务端。具体配置见 [API 服务说明](../../services/api/README.md)。

在「设置 → 通知与快捷回复」主动开启，并允许系统通知。注册成功后可发测试通知。点击消息会校验当前会话及事件编号，再向服务端请求记录。长按短信通知选择「回复」后需解锁，文本导入原会话草稿，核对原卡、号码并按发送按钮后才会提交。通知内容不作为发送目标。冲突草稿需要明确确认后才替换。

已读、查看和退出登录都会清理对应通知。其他设备已读时，系统可通过静默通知触发清理，前台也会核对。后台唤醒时间由 iOS 决定。服务端未配置 APNs 或运行旧版本时，普通前台同步仍然可用。

真机验收应包含签名注册、推送服务的开发与生产环境匹配、锁屏通知、不同设备阅读同一条短信、回复时换卡以及重复点击。模拟器截图和虚构样本无法覆盖真实蜂窝发送与 APNs 投递。
