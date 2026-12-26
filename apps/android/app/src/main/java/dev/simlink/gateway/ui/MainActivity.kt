package dev.simlink.gateway.ui

import dev.simlink.gateway.R
import dev.simlink.gateway.BuildConfig
import dev.simlink.gateway.data.*
import dev.simlink.gateway.telephony.*

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.os.PowerManager
import android.os.BatteryManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.*
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean

/** Local gateway UI; connection and sync own networking and credentials. */
open class MainActivity : ComponentActivity() {
    private val gatewayStyle by lazy { GatewayStyle(this) }
    private val blue get() = gatewayStyle.blue
    private val ink get() = gatewayStyle.ink
    private val muted get() = gatewayStyle.muted
    private lateinit var root: LinearLayout
    private lateinit var content: LinearLayout
    private var renderedPage = ""
    private var scrollView: ScrollView? = null
    private val topPages = listOf("运行", "短信", "设置")
    private val history = mutableListOf<String>()
    private val positions = mutableMapOf<String, Int>()
    private var messageFilter = "全部"
    private var loaded = false
    private var connectionFailed = false
    private var messageStates = emptyList<String>()
    private var page = "运行"
    private var draftAddress = ""
    private var draftBody = ""
    private var selectedSub = -1
    private var selectedSlot = -1
    private var availableSims: List<SubscriptionInfo> = emptyList()
    private val handler = Handler(Looper.getMainLooper())
    private var records: List<LocalMessage> = emptyList()
    private var loadError: String? = null
    private var statusNotice: String? = null
    private var paired = false
    private var syncEnabled = false
    private var serverAddress = "尚未连接"
    private var callsOverview = ""
    private var connectionOverview = "正在读取服务器状态…"
    private val refresh = object : Runnable {
        override fun run() { loadRecords(); handler.postDelayed(this, 2000) }
    }

    private var commandPollRunning = false
    private val commandPoll = object : Runnable {
        override fun run() {
            if (!commandPollRunning) {
                commandPollRunning = true
                dev.simlink.gateway.sync.NetworkIo.executor.execute {
                    try { dev.simlink.gateway.sync.SyncRunner(applicationContext).run(dev.simlink.gateway.connection.RequestCancellation()) }
                    catch (_: Exception) { /* Durable queues retry on the next poll. */ }
                    finally { runOnUiThread { commandPollRunning = false } }
                }
            }
            handler.postDelayed(this,15000)
        }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        page = state?.getString("page") ?: "运行"
        history.addAll(state?.getStringArrayList("history").orEmpty())
        messageFilter = state?.getString("filter") ?: "全部"
        positions[page] = state?.getInt("scroll") ?: 0
        intent.getStringExtra("connection_notice")?.let { Toast.makeText(this,it,Toast.LENGTH_LONG).show() }
        draftAddress = state?.getString("address").orEmpty()
        draftBody = state?.getString("body").orEmpty()
        selectedSub = state?.getInt("sub", -1) ?: -1
        selectedSlot = state?.getInt("slot", -1) ?: -1
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (page !in topPages) backToParent()
                else if (page != "运行") navigate("运行") else finish()
            }
        })
        setContentView(root)
        root.requestApplyInsets()
        draw()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("connection_notice")?.let { Toast.makeText(this,it,Toast.LENGTH_LONG).show(); history.clear(); page = "运行" }
        draw()
    }
    override fun onResume() {
        super.onResume()
        dev.simlink.gateway.calls.CallCaptureScheduler.wake(applicationContext)
        handler.removeCallbacks(refresh)
        handler.post(refresh)
        handler.removeCallbacks(commandPoll)
        handler.post(commandPoll)
        // Permission/role settings may have changed while away. Re-read instead of assuming success.
        dev.simlink.gateway.sync.SyncScheduler.schedule(applicationContext)
        draw()
    }
    override fun onPause() { captureDraft(); handler.removeCallbacks(refresh); handler.removeCallbacks(commandPoll); super.onPause() }
    override fun onSaveInstanceState(out: Bundle) {
        captureDraft()
        out.putStringArrayList("history", ArrayList(history))
        out.putString("filter", messageFilter)
        out.putInt("scroll", scrollView?.scrollY ?: 0)
        out.putString("page", page); out.putString("address", draftAddress); out.putString("body", draftBody)
        out.putInt("sub", selectedSub); out.putInt("slot", selectedSlot)
        super.onSaveInstanceState(out)
    }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        draw()
    }
    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun label(text: String, size: Float = 16f, color: Int = ink) = gatewayStyle.label(text,size,color)
    private fun action(title: String, primary: Boolean = false, block: () -> Unit) = gatewayStyle.action(title,primary,block=block)
    private fun title(text: String) { content.addView(gatewayStyle.heading(text)) }
    private fun text(value: String, mutedText: Boolean = false) { content.addView(label(value, if (mutedText) 14f else 16f, if (mutedText) muted else ink)) }
    private fun navigate(next: String) {
        if (page == next) {
            scrollView?.smoothScrollTo(0, 0)
            return
        }
        if (next in topPages) history.clear() else history.add(page)
        page = next
        draw()
    }
    private fun backToParent() {
        page = history.removeLastOrNull() ?: "设置"
        draw()
    }
    private fun captureDraft() {
        root.findViewWithTag<EditText>("address")?.let { draftAddress = it.text.toString() }
        root.findViewWithTag<EditText>("body")?.let { draftBody = it.text.toString() }
    }
    private fun loadRecords() {
        LocalIo.executor.execute {
            val result = runCatching { MessageStore.get(this).recent() }
            var currentConnection: dev.simlink.gateway.connection.Connection? = null
            val overview = runCatching {
                val c = dev.simlink.gateway.connection.ConnectionStore(applicationContext).current()
                currentConnection = c
                if (c == null) "尚未配对 · 短信仅保存在本机" else
                    "${if (c.enabled) "已配对" else "同步已暂停"} · ${c.server}\n${dev.simlink.gateway.sync.SyncQueue(applicationContext).summary(c.generation)}\n${c.notice}"
            }
            val callSummary = runCatching { dev.simlink.gateway.calls.CallStore(applicationContext).summary() }.getOrDefault("无法读取来电状态")
            handler.post {
                if (isDestroyed || isFinishing) return@post
                val callChanged = callsOverview != callSummary
                callsOverview = callSummary
                val summary = overview.getOrDefault("无法读取连接状态，请检查本机存储")
                val connectionChanged = !loaded || summary != connectionOverview
                loaded = true
                connectionFailed = overview.isFailure
                connectionOverview = summary
                paired = currentConnection != null
                syncEnabled = currentConnection?.enabled == true
                serverAddress = currentConnection?.server ?: "尚未连接"
                val next = result.getOrDefault(records)
                val now = System.currentTimeMillis()
                val states = next.map { it.status(now) }
                val changed = next != records || states != messageStates || (result.isFailure != (loadError != null))
                records = next
                messageStates = states
                loadError = if (result.isFailure) "无法读取本地记录，请检查手机存储空间。" else null
                if (page in listOf("运行", "诊断", "设置") && (connectionChanged || callChanged)) draw()
                if (page == "来电" && callChanged) draw()
                if (page == "短信" && (changed || connectionChanged)) draw()
            }
        }
    }
    private fun draw() {
        if (!::root.isInitialized) return
        captureDraft()
        if (renderedPage.isNotEmpty()) positions[renderedPage] = scrollView?.scrollY ?: 0
        val previousScroll = positions[page] ?: 0
        renderedPage = page
        root.removeAllViews()
        val header = gatewayStyle.brand().apply { setPadding(dp(20), dp(12), dp(20), dp(8)) }
        val subpage = page !in topPages
        if (subpage) {
            root.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8),dp(4),dp(20),dp(4))
                addView(ImageButton(this@MainActivity).apply {
                    setImageResource(R.drawable.ic_arrow_back); imageTintList = android.content.res.ColorStateList.valueOf(muted)
                    contentDescription = "返回${history.lastOrNull() ?: "设置"}"; setBackgroundColor(Color.TRANSPARENT)
                    setOnClickListener { backToParent() }
                },LinearLayout.LayoutParams(dp(48),dp(48)))
                addView(label(history.lastOrNull() ?: "设置",16f,blue))
            })
        } else root.addView(header)
        val scroll = ScrollView(this).apply { isFillViewport = true; accessibilityPaneTitle = page }
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), dp(24)) }
        scrollView = scroll
        scroll.addView(content)
        scroll.post { scroll.scrollTo(0, previousScroll) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        when (page) {
            "运行" -> statusPage(); "短信" -> messagesPage()
            "发送" -> if (BuildConfig.DEBUG) composePage() else settingsPage()
            "权限" -> setupPages().permissionsPage(); "后台" -> setupPages().backgroundPage(); "SIM" -> SimSettingsPage(this, content, gatewayStyle).draw()
            "来电" -> CallSettingsPage(this,content,gatewayStyle).draw()
            "诊断" -> diagnosticsPage(); else -> settingsPage()
        }
        if (subpage) return
        root.addView(gatewayStyle.divider())
        val nav = LinearLayout(this).apply { gravity = Gravity.CENTER }
        listOf("运行" to R.drawable.ic_home, "短信" to R.drawable.ic_mail, "设置" to R.drawable.ic_settings).forEach { (name, icon) ->
            nav.addView(gatewayStyle.navigation(name,icon,page == name) { navigate(name) },LinearLayout.LayoutParams(0,-2,1f))
        }
        root.addView(nav)
    }
    private fun setupPages() = GatewaySetupPages(this,content,gatewayStyle)
    private fun section(name: String) { content.addView(gatewayStyle.section(name)) }
    private fun row(icon: Int, title: String, detail: String, block: (() -> Unit)? = null) {
        content.addView(gatewayStyle.row(icon,title,detail,block)); content.addView(gatewayStyle.divider())
    }
    private fun connection() { startActivity(Intent(this, ConnectionActivity::class.java)) }
    private fun permissionRow(name: String, permission: String, explanation: String) {
        text("$name · ${if (granted(permission)) "已授予" else "未授予"}")
        text(explanation, true)
        if (!granted(permission)) content.addView(action("授权$name") { requestPermissions(arrayOf(permission), 10) })
    }
    private fun readSims(): List<SubscriptionInfo> = if (!granted(Manifest.permission.READ_PHONE_STATE)) emptyList() else
        try { getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList.orEmpty().sortedBy { it.simSlotIndex } }
        catch (_: SecurityException) { emptyList() }

    private fun statusPage() {
        title("运行状态")
        val receive = granted(Manifest.permission.RECEIVE_SMS)
        val phone = granted(Manifest.permission.READ_PHONE_STATE)
        availableSims = readSims()
        val step = gatewayStep(loaded, connectionFailed, paired, syncEnabled, receive, phone, availableSims.isNotEmpty())
        val attention = step in listOf(GatewayStep.RESUME, GatewayStep.UNAVAILABLE, GatewayStep.SIM)
        val panel = gatewayStyle.panel(if (attention) gatewayStyle.warning else gatewayStyle.selected)
        val (icon, headline, detail) = when (step) {
            GatewayStep.LOADING -> Triple(R.drawable.ic_sync, "正在读取状态…", "")
            GatewayStep.UNAVAILABLE -> Triple(R.drawable.ic_info, "连接状态不可用", connectionOverview)
            GatewayStep.CONNECT -> Triple(R.drawable.ic_dns, "连接你的服务器", "在网页「设备」中生成二维码，再用这部手机扫码配对。")
            GatewayStep.RESUME -> Triple(R.drawable.ic_sync, "同步已暂停", "新短信仍保存在本机。请检查服务器地址和配对状态。")
            GatewayStep.PERMISSIONS -> Triple(R.drawable.ic_verified_user, "完成短信权限设置",
                listOfNotNull(if (!receive) "接收短信" else null, if (!phone) "读取 SIM" else null).joinToString("、") + "尚未授权。")
            GatewayStep.SIM -> Triple(R.drawable.ic_sim_card, "尚未识别 SIM", "请检查手机卡槽和系统中的 SIM 开关。")
            GatewayStep.MONITOR -> Triple(R.drawable.ic_sync, "已配对 · 自动同步已启用", "新短信先保存在本机，服务器确认后才计为已同步。")
        }
        panel.addView(gatewayStyle.statusHeading(icon, headline, attention))
        if (detail.isNotBlank()) panel.addView(label(detail, 14f, muted))
        if (paired && !connectionFailed) panel.addView(label(connectionOverview.substringAfter('\n', "").trim(), 14f))
        when (step) {
            GatewayStep.LOADING -> Unit
            GatewayStep.UNAVAILABLE -> panel.addView(action("重新读取", true) { loadRecords() })
            GatewayStep.CONNECT -> panel.addView(action("连接服务器", true) { connection() })
            GatewayStep.RESUME -> panel.addView(action("检查连接", true) { connection() })
            GatewayStep.PERMISSIONS -> panel.addView(action("设置权限", true) { navigate("权限") })
            GatewayStep.SIM -> panel.addView(action("查看 SIM 卡", true) { navigate("SIM") })
            GatewayStep.MONITOR -> panel.addView(action("查看同步状态") { connection() })
        }
        content.addView(panel)
        section("运行条件")
        row(R.drawable.ic_verified_user, "短信与 SIM 权限", "接收短信${if (receive) "已授权" else "未授权"} · 读取 SIM${if (phone) "已授权" else "未授权"}") { navigate("权限") }
        row(R.drawable.ic_sim_card, "SIM 卡", when {
            !phone -> "需要读取 SIM 权限"
            availableSims.isEmpty() -> "未识别到活动 SIM"
            else -> availableSims.joinToString("\n") { "卡槽 ${it.simSlotIndex + 1} · ${it.displayName}" }
        }) { navigate(if (phone) "SIM" else "权限") }
        row(R.drawable.ic_battery_full, "后台运行", batterySummary()) { navigate("后台") }
        row(R.drawable.ic_sync, "来电同步", callsOverview.ifBlank { "正在读取…" }) { navigate("来电") }
        section("此设备")
        row(R.drawable.ic_dns, "服务器", when {
            !loaded -> "正在读取…"
            connectionFailed -> "状态未知"
            else -> serverAddress
        }) { connection() }
        val battery = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        row(R.drawable.ic_smartphone, Build.MODEL, if (battery in 0..100) "当前电量 $battery%" else "电量暂时无法读取")
    }
    private fun batterySummary() = if (getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) "系统电池优化已豁免" else "系统电池优化已启用"
    private fun messagesPage() {
        title("短信")
        text("本机最近 100 条记录 · 不读取系统历史短信", true)
        content.addView(gatewayStyle.filter(listOf("全部", "收件", "发件"), messageFilter) {
            messageFilter = it
            scrollView?.scrollTo(0, 0)
            draw()
        })
        statusNotice?.let { text(it) }
        loadError?.let {
            content.addView(label(it, 14f, gatewayStyle.danger))
            content.addView(action("重新读取") { loadRecords() })
        }
        val shown = records.filter {
            when (messageFilter) {
                "收件" -> !it.outgoing
                "发件" -> it.outgoing
                else -> true
            }
        }
        if (!loaded) text("正在读取本机记录…", true)
        else if (shown.isEmpty() && loadError == null) {
            val box = gatewayStyle.panel()
            val sent = messageFilter == "发件"
            box.addView(gatewayStyle.statusHeading(R.drawable.ic_mail, if (sent) "暂无发件记录" else "暂无短信"))
            box.addView(label(if (sent) "通过此手机提交的发件会显示在这里。" else "授权后收到的新短信会显示在这里。", 14f, muted))
            if (!sent && !granted(Manifest.permission.RECEIVE_SMS)) {
                box.addView(action("设置接收权限", true) { navigate("权限") })
            }
            content.addView(box)
        }
        if (shown.any { it.outgoing }) text("结果未确认或部分成功时，请先与收件人核对。不会自动重发。", true)
        val stamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        val now = System.currentTimeMillis()
        shown.forEach { m ->
            val box = gatewayStyle.panel(if (m.outgoing) gatewayStyle.selected else gatewayStyle.subtle)
            val subscription = if (m.subId >= 0) "订阅 ${m.subId}" else "SIM 归属未知"
            box.addView(gatewayStyle.label("${if (m.outgoing) "发给" else "来自"} ${m.address}", bold = true))
            box.addView(label("${stamp.format(Date(m.time))} · $subscription", 13f, muted))
            box.addView(label(m.body).apply { setTextIsSelectable(true) })
            val tone = when {
                m.outgoing -> when (summarizeSend(m.results, m.interrupted, now - m.time)) {
                    SendState.SENT -> gatewayStyle.success
                    SendState.FAILED -> gatewayStyle.danger
                    SendState.UNKNOWN, SendState.PARTIAL -> gatewayStyle.warningText
                    SendState.PROCESSING -> blue
                }
                m.syncState == "done" -> gatewayStyle.success
                m.syncState in listOf("blocked", "detached") -> gatewayStyle.warningText
                else -> muted
            }
            box.addView(label(m.status(now), 14f, tone))
            content.addView(box)
        }
    }
    private fun composePage() {
        title("发送测试短信")
        text("将通过实体 SIM 发送，可能产生运营商费用。只向你自己的测试号码发送。", true)
        permissionRow("发送短信", Manifest.permission.SEND_SMS, "本机测试会真实发送；远程发送需在权限页单独启用。")
        availableSims = readSims()
        text("发送 SIM")
        val spinner = Spinner(this).apply { minimumHeight = dp(48); contentDescription = "选择发送 SIM" }
        val labels = listOf("请选择 SIM") + availableSims.map { "卡槽 ${it.simSlotIndex + 1} · ${it.displayName} · 订阅 ${it.subscriptionId}" }
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        val previous = availableSims.indexOfFirst { it.subscriptionId == selectedSub && it.simSlotIndex == selectedSlot }
        if (previous < 0) { selectedSub = -1; selectedSlot = -1 }
        spinner.setSelection(previous + 1)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) { selectedSub = -1; selectedSlot = -1 }
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedSub = availableSims.getOrNull(position - 1)?.subscriptionId ?: -1
                selectedSlot = availableSims.getOrNull(position - 1)?.simSlotIndex ?: -1
            }
        }
        content.addView(spinner)
        if (availableSims.isEmpty()) text("请先在运行页授予读取 SIM 权限，并检查 SIM。", true)
        val address = gatewayStyle.decorateField(EditText(this)).apply {
            tag = "address"; hint = "+65 8123 4567"; contentDescription = "收件号码（含国家区号）"
            inputType = InputType.TYPE_CLASS_PHONE; minHeight = dp(48); setText(draftAddress)
        }
        text("收件号码（含国家区号）"); content.addView(address)
        val body = gatewayStyle.decorateField(EditText(this)).apply {
            tag = "body"; hint = "输入测试短信"; contentDescription = "短信正文"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4; gravity = Gravity.TOP; setText(draftBody)
        }
        text("短信正文"); content.addView(body)
        content.addView(action("使用所选 SIM 发送", true) {
            captureDraft()
            val number = normalizedRecipient(draftAddress)
            when {
                number == null -> { address.error = "请输入带国家区号的完整号码"; address.requestFocus() }
                draftBody.isBlank() -> { body.error = "请输入短信正文"; body.requestFocus() }
                selectedSub < 0 -> Toast.makeText(this, "请先选择发送 SIM", Toast.LENGTH_LONG).show()
                !granted(Manifest.permission.SEND_SMS) -> Toast.makeText(this, "请先授予发送权限", Toast.LENGTH_LONG).show()
                else -> dispatch(number, draftBody, selectedSub, selectedSlot)
            }
        })
        content.addView(action("返回短信") { navigate("短信") })
    }
    private fun dispatch(number: String, body: String, sub: Int, slot: Int) {
        if (!sendInProgress.compareAndSet(false, true)) return
        val app = applicationContext
        // Leave the form immediately to guard double taps; retain input if preflight fails.
        statusNotice = "正在提交本机发送…"
        messageFilter = "发件"; navigate("短信")
        draftAddress = ""; draftBody = ""
        LocalIo.executor.execute {
            val result = runCatching { SmsSender.send(app, sub, slot, number, body) }
            sendInProgress.set(false)
            handler.post {
                if (isDestroyed || isFinishing) return@post
                if (result.isSuccess) {
                    statusNotice = "已记录发送请求。以下状态以系统回调为准。"
                } else {
                    if (draftAddress.isEmpty() && draftBody.isEmpty()) { draftAddress = number; draftBody = body }
                    statusNotice = "未提交发送。请检查权限、SIM 和本地存储，草稿已保留。"
                }
                loadRecords()
                if (page == "短信") draw()
            }
        }
    }
    private fun settingsPage() {
        title("设置")
        section("网关")
        row(R.drawable.ic_dns,"服务器与同步",if (!loaded || connectionFailed) "查看连接状态" else serverAddress) { connection() }
        row(R.drawable.ic_sync,"来电同步",callsOverview.substringBefore('\n').ifBlank { "正在读取…" }) { navigate("来电") }
        row(R.drawable.ic_sim_card,"SIM 卡","查看卡槽、读取或填写本机号码") { navigate("SIM") }
        section("运行条件")
        row(R.drawable.ic_verified_user,"短信与 SIM 权限","收件、SIM 识别与远程发送") { navigate("权限") }
        row(R.drawable.ic_battery_full,"后台运行","电池优化与厂商设置") { navigate("后台") }
        section("关于")
        row(R.drawable.ic_info,"诊断与帮助","查看设备信息与本机数据说明") { navigate("诊断") }
        text("SIMLink Gateway · ${BuildConfig.VERSION_NAME}",true)
    }
    private fun diagnosticsPage() {
        title("诊断与帮助")
        row(R.drawable.ic_smartphone,"设备","${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}")
        row(R.drawable.ic_sync,"同步",connectionOverview)
        section("本机数据")
        text("本机记录保存在应用私有存储中，备份已关闭。卸载或清除存储会删除本地记录，服务端副本不受影响。",true)
        text("发送结果以系统回调为准，不自动重发实体短信。当前未请求送达报告。",true)
        if (BuildConfig.DEBUG) {
            section("开发调试")
            content.addView(action("本机测试发送") { navigate("发送") })
        }
    }
    private fun openSettings() { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
    companion object { private val sendInProgress = AtomicBoolean(false) }
}
