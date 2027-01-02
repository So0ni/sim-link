# SIMLink Android 客户端

日常随身手机使用这个原生客户端，安装包名为 `dev.simlink.client`。装有实体卡或 eSIM 的留守手机使用 [SIMLink Gateway](../../gateways/android/README.md)。两者可以安装在同一台设备上。客户端通过 [API v1](../../docs/API-V1.md) 访问自托管服务器，不读取本机 SIM、短信或通话记录，也不保存网关凭证。

## 使用

1. 输入服务器的 HTTPS 地址和管理员密码，例如 `https://sim.example.com`。应用只接受站点根地址，拒绝跳转到其他地址。
2. 在「设备」中查看已配对的网关。新网关可扫描一次性二维码或手动填写配对码。更换网关安装时使用对应设备的「恢复配对」。
3. 在「短信」中搜索号码或正文，按 SIM 或未读状态筛选。没有结果时可点「清除筛选」返回完整列表。进入会话后只同步可见短信的已读状态。长按会话可复制或修改阅读状态。历史卡关联只影响筛选。
4. 新建短信时选择发送 SIM，填写带国家区号的完整号码和正文，点「预览短信」核对网关、卡槽和收件人。回复只使用原网关的原卡，号码、SIM 身份或授权不明确时不可发送。确认发送可能产生运营商费用。
5. 「发件记录」可查看最近 200 条命令，尚未领取时可取消。提交中断后，点顶部「核对原请求」进入发件记录，再核对原号码和正文。核对会先查询原编号，只有服务器明确返回未找到，才按用户本次确认继续使用原编号和内容提交。未知结果不会自动重发。若服务器明确告知原编号已被不同内容占用，应用会提示核对发件记录并保留草稿。
6. 在「来电」查看详情并筛选未接电话。「用本机拨号」仅打开系统拨号界面。来电记录需要网关开启同步，不传输通话音频。

应用在前台自动增量同步，网络故障时退避重试。历史内容与草稿仅缓存在当前进程的内存中。会话 Cookie、订阅标识及未确认的发件请求由 Android Keystore 的 AES-GCM 密钥加密，保存在不参与备份的目录中。写请求携带 Origin 和 CSRF 令牌。每次启动都会先验证会话。离线时可以保留凭证并重试，或明确选择清除本机凭证。离线清除无法撤销服务器会话，请从其他已登录设备管理会话。

## 构建与验证

使用 JDK 25、Android SDK 37 和仓库内的 Gradle Wrapper。最低运行环境为 Android 14（API 34）。在完整仓库的 `apps/android` 目录执行以下命令，单测会读取 [跨端样本](../../packages/contracts/fixtures/mobile.json)。

```sh
./gradlew ktlintCheck :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
```

调试安装包位于 `app/build/outputs/apk/debug/app-debug.apk`。发布包需用自己的签名密钥签名。默认 APK 不依赖 Firebase 或 Google Play 服务，未启用原生推送的服务器也支持登录和前台同步。

## 可选 FCM 通知

在 Firebase 中为 `dev.simlink.client` 注册 Android 应用。把该项目的 Android 客户端配置写入本机的 `app/src/fcm/res/values/firebase.xml`。该文件已被 Git 忽略。将下列占位内容替换为客户端配置文件中的实际值。

```xml
<resources>
    <string name="google_app_id" translatable="false">mobilesdk_app_id</string>
    <string name="google_api_key" translatable="false">current_key</string>
    <string name="gcm_defaultSenderId" translatable="false">project_number</string>
    <string name="project_id" translatable="false">project_id</string>
</resources>
```

服务器需启用同一项目的 FCM 通道。服务账号私钥仅在服务器上配置，切勿打包进客户端。为客户端 API 密钥设置适用的包名与签名限制。使用下面的命令构建可选版本。

```sh
./gradlew -Psimlink.fcm=true ktlintCheck :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
```

在支持 Google Play 服务的设备上进入「设置」，主动开启通知并授予系统权限，再点「发送测试通知」。应用会核对服务器能力并绑定当前登录会话。令牌轮换后将在前台同步时重新注册。通知只显示事件类型，点击后按会话和事件编号加载详情。通知内回复需要解锁，内容会填入会话草稿，核对原卡、号码及正文后方可发送。其他设备完成阅读或查看后，静默通知或前台状态核对会撤下对应提醒。

仅编译带 FCM 的 APK 可以不提供配置文件，此时界面会提示未配置。实际推送、锁屏回复和短信回执需要在设备、网关及服务器配置齐备后联调。
