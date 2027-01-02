package dev.simlink.client.ui

import android.app.AlertDialog
import android.content.Intent
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.core.view.isNotEmpty
import dev.simlink.client.*
import dev.simlink.client.data.*
import dev.simlink.client.push.Messaging

internal fun MainActivity.login() {
    val body = content()
    body.gravity = Gravity.CENTER_VERTICAL
    body.put(ImageView(this).apply { setImageResource(R.drawable.mark) }, dp(60), dp(60))
    body.gap(20)
    body.put(label("SIMLink", 34, ink, true))
    if (state.stage == Stage.START) {
        body.gap(8)
        body.put(label("正在恢复会话…", 15, gray))
        return
    }
    if (state.stage == Stage.OFFLINE) {
        body.gap(8)
        body.put(label("暂时离线，已保留登录凭证", 15, amber))
        body.gap(24)
        body.put(label(state.origin, 16, ink, true))
        body.gap(20)
        body.put(action(if (state.writing) "正在连接…" else "重试连接", true) { model.authenticate(null, null) }.apply { isEnabled = !state.writing })
        body.gap(12)
        body.put(
            action("清除本机凭证", color = red) {
                confirm("清除本机凭证？", "本机会删除登录凭证和待核对的发件请求。此操作无法注销服务器会话或取消已提交的短信。", "清除") { model.forget() }
            }.apply { isEnabled = !state.writing }
        )
        return
    }
    body.gap(34)
    body.put(label("服务器地址 · HTTPS", 14, gray, true))
    body.gap(8)
    val server = body.put(
        field("服务器地址", "https://sim.example.com", loginAddress.ifBlank { state.origin }, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI) { loginAddress = it }.apply {
            loginAddress = text.toString()
            imeOptions = EditorInfo.IME_ACTION_NEXT
        }
    )
    body.gap(22)
    body.put(label("管理员密码", 14, gray, true))
    body.gap(8)
    val row = body.put(
        row().apply {
            setAddStatesFromChildren(true)
            background = inputSurface()
        }
    )
    val pwd = row.flex(
        field("管理员密码", "", password, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) { password = it }.apply {
            background = null
            imeOptions = EditorInfo.IME_ACTION_DONE
            setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
        }
    )
    lateinit var toggle: GlyphView
    toggle = row.button("显示密码", Glyph.EYE) {
        val show = pwd.transformationMethod != null
        val cursor = pwd.selectionStart
        pwd.transformationMethod = if (show) null else PasswordTransformationMethod.getInstance()
        pwd.setSelection(cursor.coerceIn(0, pwd.length()))
        toggle.setGlyph(if (show) Glyph.HIDE else Glyph.EYE)
        toggle.contentDescription = if (show) "隐藏密码" else "显示密码"
        toggle.tooltipText = toggle.contentDescription
    }.apply { background = null }
    if (state.problem.isNotBlank()) {
        body.put(label(state.problem, 14, red).pad(0, 10).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE })
    }
    fun submit() {
        if (state.writing) return
        try {
            origin(loginAddress)
        } catch (error: Notice) {
            server.requestFocus()
            server.error = error.message
            return
        }
        if (password.isBlank()) {
            pwd.requestFocus()
            pwd.error = "请输入管理员密码"
            return
        }
        model.authenticate(loginAddress, password)
    }
    pwd.setOnEditorActionListener { _, action, _ ->
        if (action != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
        submit()
        true
    }
    body.gap(26)
    body.put(action(if (state.writing) "正在登录…" else "登录", true, onClick = ::submit).apply { isEnabled = !state.writing })
}

private fun LinearLayout.section(title: String): LinearLayout {
    gap(12)
    put(context.label(title, 14, gray, true).pad(4, 8).apply { isAccessibilityHeading = true })
    return put(context.col().apply { background = context.shape(mist) })
}

private fun LinearLayout.entry(
    title: String,
    description: String = "",
    color: Int = ink,
    symbol: Glyph? = null,
    click: (() -> Unit)? = null
) {
    if (isNotEmpty()) rule()
    val row = put(context.row().pad(16, 14))
    if (symbol != null) {
        row.put(context.icon(symbol, blue, 21), context.dp(22), context.dp(22))
        row.gap(12)
    }
    val lines = row.flex(context.col())
    lines.put(context.label(title, 16, color, true))
    if (description.isNotBlank()) {
        lines.gap(4)
        lines.put(context.label(description, 14, gray))
    }
    if (click != null) {
        if (color == ink) {
            row.gap(8)
            row.put(context.icon(Glyph.NEXT, gray, 20), context.dp(20), context.dp(20))
        }
        row.tap(mist, 16, click)
    }
    row.minimumHeight = context.dp(if (description.isBlank()) 56 else 72)
}

internal fun MainActivity.settings() {
    header("设置")
    val body = content()
    val heading = body.put(row().pad(0, 4))
    heading.put(ImageView(this).apply { setImageResource(R.drawable.mark) }, dp(52), dp(52))
    heading.gap(14)
    val lines = heading.flex(col())
    lines.put(label("SIMLink", 20, ink, true))
    lines.gap(3)
    lines.put(label(state.origin, 14, gray))
    val account = body.section("账户")
    account.entry("登录设备", symbol = Glyph.PHONE) { model.sessions() }
    account.entry("隐私与安全", symbol = Glyph.LOCK) {
        dialog(
            AlertDialog.Builder(this).setTitle("隐私与安全")
                .setMessage("仅从服务器同步记录，不读取本机 SIM、短信或通话记录。\n\n历史记录仅缓存在内存中。登录凭证和待核对的发件请求在本机加密保存，不保存密码。")
                .setPositiveButton("关闭", null)
        )
    }
    val push = body.section("通知")
    when {
        !Messaging.configured(this) -> push.entry("推送通知", "此版本未配置 FCM", symbol = Glyph.BELL)
        state.subscription -> {
            push.entry("通知已注册", "隐藏短信正文和号码", symbol = Glyph.BELL)
            push.entry("发送测试通知", color = blue) { model.testPush() }
            push.entry("关闭通知", color = red) { model.stopPush() }
        }
        else -> push.entry("开启短信与未接来电通知", "需服务器支持 FCM 和系统授权", symbol = Glyph.BELL) { allowNotifications() }
    }
    push.entry("系统通知设置", symbol = Glyph.OPTIONS) {
        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }
    body.gap(24)
    body.put(
        action("退出登录", color = red) {
            confirm("退出登录？", "退出将清除本机登录凭证、缓存和草稿，已提交的发件仍可能执行。", "退出") { model.logout() }
        }
    )
    body.gap(14)
    body.put(label("Android · ${BuildConfig.VERSION_NAME}", 13, gray).apply { gravity = Gravity.CENTER })
    body.gap(16)
}

internal fun MainActivity.sessions(rows: List<Browser>) {
    val sessions = rows.sortedByDescending { it.current }
    val titles = sessions.map { row -> row.name + (if (row.current) "（当前）" else "") + "\n最近活动  " + time(row.last, true) }
    dialog(
        AlertDialog.Builder(this).setTitle("登录设备").setItems(titles.toTypedArray()) { _, index ->
            val item = sessions[index]
            if (item.current) {
                info("请在设置中退出当前账户")
            } else {
                confirm("退出该设备？", "${item.name}\n关联会话和通知将失效。", "确认退出") { model.signOut(item.id) }
            }
        }.setNegativeButton("关闭", null)
    )
}

private fun MainActivity.simDialog(sim: Sim) {
    val fields = col().pad(24, 10)
    fields.put(label("SIM 名称", 14, gray))
    fields.gap(6)
    val name = fields.put(field("SIM 名称", "例如工作卡", sim.name).apply { filters = arrayOf(InputFilter.LengthFilter(40)) })
    fields.gap(16)
    fields.put(label("号码备注", 14, gray))
    fields.gap(6)
    val number = fields.put(field("号码备注", "选填", sim.number, InputType.TYPE_CLASS_PHONE))
    val builder = AlertDialog.Builder(this).setTitle("编辑 SIM").setView(ScrollView(this).apply { addView(fields) }).setNegativeButton("取消", null).setPositiveButton("保存", null)
    val sheet = dialog(builder)
    sheet.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val phone = number.text.toString().trim()
        if (phone.isNotEmpty() && !phone.replace(Regex("[ ()-]"), "").matches(Regex("\\+?[0-9]{6,20}"))) {
            number.error = "请输入 6 至 20 位号码"
            return@setOnClickListener
        }
        model.edit(sim.id, name.text.toString().trim(), phone)
        sheet.dismiss()
    }
}

internal fun MainActivity.devices() {
    val bar = header("设备")
    bar.button("刷新", Glyph.REFRESH) { model.refresh() }
    bar.gap(10)
    bar.button("配对新网关", Glyph.PLUS, true) { model.pair(null) }
    val body = content()
    if (data.devices.isEmpty() && !state.initialSync) {
        if (state.problem.isNotEmpty()) {
            body.put(empty("暂时无法加载", icon = Glyph.PHONE))
        } else {
            body.put(empty("尚未配对网关", "使用 SIMLink Gateway 扫码配对", Glyph.PHONE, "配对新网关") { model.pair(null) })
        }
    }
    for (device in data.devices) {
        val head = body.put(row().pad(0, 8))
        head.put(round(Glyph.PHONE), dp(50), dp(50))
        head.gap(12)
        val text = head.flex(col())
        text.put(label(device.name, 20, ink, true))
        text.gap(3)
        val last = if (device.last > 0) " · ${time(device.last)}" else ""
        text.put(label(device.contact + last, 14, if (device.presence == "offline") amber else gray))
        body.gap(10)
        body.put(col().pad(16, 0).apply { background = shape(mist) }).valueRow(
            "远程发送",
            if (device.sending) "已开启" else "未开启或未授权",
            if (device.sending) green else gray
        )
        val cards = data.sims.filter { it.line.device == device.id }
        val simList = body.section("SIM 卡")
        if (cards.isEmpty()) simList.entry("尚未上报卡片", "请在网关检查权限")
        for (sim in cards) {
            val detail = buildList {
                add(sim.status)
                if (sim.name.isNotBlank() || sim.number.isNotBlank()) add("卡槽 ${sim.slot}")
                if (sim.number.isNotBlank() && sim.number != sim.title) add(sim.number)
            }
            simList.entry(sim.title, detail.joinToString(" · "), symbol = Glyph.SIM) { simDialog(sim) }
            if (sim.state == "inactive") {
                val target = cards.find { it.id == sim.target }
                val choices = cards.filter { it.active }
                if (target != null) {
                    simList.entry("取消关联 · ${target.title}", color = blue) {
                        confirm("取消关联？", "${sim.title} 的历史记录将从 ${target.title} 的筛选结果中移除。原短信保留。", "取消关联") {
                            model.link(sim.id, null)
                        }
                    }
                } else if (choices.isNotEmpty()) {
                    simList.entry("关联历史记录", color = blue) {
                        dialog(
                            AlertDialog.Builder(this).setTitle("选择当前 SIM").setItems(choices.map { data.label(it) }.toTypedArray()) { _, i ->
                                confirm("确认关联？", "关联仅改变筛选范围，不改变发件目标。", "关联") { model.link(sim.id, choices[i].id) }
                            }
                        )
                    }
                }
            }
        }
        body.gap(14)
        val controls = body.put(row())
        controls.flex(action("恢复配对") { model.pair(device.id) })
        controls.gap(12)
        controls.flex(
            action("解除配对", color = red) {
                confirm("解除与 ${device.name} 的配对？", "网关凭证会立即失效，未领取的任务将取消，历史记录保留。", "解除配对") { model.revoke(device.id) }
            }
        )
        body.gap(24)
    }
    if (data.recoverable.isNotEmpty()) {
        val recover = body.section("可恢复的安装")
        for (device in data.recoverable) recover.entry(device.name, "生成专属恢复码") { model.pair(device.id) }
    }
}

internal fun MainActivity.invitation(invite: Invitation) {
    val delay = invite.expiresAt - System.currentTimeMillis()
    if (delay <= 0) {
        info("配对码已过期")
        return
    }
    val body = col().pad(22, 8)
    body.put(label("用网关扫码，仅限一次，请勿分享。", 14, gray))
    body.put(
        ImageView(this).apply {
            contentDescription = "一次性配对二维码"
            setImageBitmap(invite.bitmap)
            adjustViewBounds = true
        },
        fill,
        dp(224)
    )
    body.put(label(state.origin, 14, ink, true))
    body.gap(8)
    body.put(label("有效至 " + time(invite.expiresAt), 14, gray))
    val sheet = dialog(
        AlertDialog.Builder(this).setTitle("配对网关").setView(ScrollView(this).apply { addView(body) })
            .setNegativeButton("关闭", null).setPositiveButton("复制配对码") { _, _ ->
                if (invite.expiresAt > System.currentTimeMillis()) copy(invite.token)
            }
    )
    body.postDelayed({ if (sheet.isShowing) sheet.dismiss() }, delay.coerceAtMost(300000L))
}
