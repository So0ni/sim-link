package dev.simlink.gateway.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import dev.simlink.gateway.BuildConfig
import dev.simlink.gateway.R
import dev.simlink.gateway.data.GatewaySnapshot
import dev.simlink.gateway.data.MessageWindow
import dev.simlink.gateway.recovery.SmsRecovery

private const val READ_SMS_REQUEST = 42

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
    private var page = "运行"
    private var askingReadSms = false
    private val model by lazy { androidx.lifecycle.ViewModelProvider(this)[GatewayViewModel::class.java] }
    private val draft get() = model.draft
    private var snapshot = GatewaySnapshot()
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        page = state?.getString("page") ?: "运行"
        history.addAll(state?.getStringArrayList("history").orEmpty())
        state?.getString("filter")?.let {
            model.browse(MessageWindow(it.toBooleanStrictOrNull(), state.getLongArray("boundaries")?.toList().orEmpty()))
        }
        positions[page] = state?.getInt("scroll") ?: 0
        intent.getStringExtra("connection_notice")?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
        draft.address = state?.getString("address").orEmpty()
        draft.body = state?.getString("body").orEmpty()
        draft.sub = state?.getInt("sub", -1) ?: -1
        draft.slot = state?.getInt("slot", -1) ?: -1
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (page !in topPages) {
                        backToParent()
                    } else if (page != "运行") {
                        navigate("运行")
                    } else {
                        finish()
                    }
                }
            }
        )
        model.snapshots.observe(this) { next ->
            val previous = snapshot
            snapshot = next
            val changed = when (page) {
                "运行", "诊断", "设置" -> previous.connection != next.connection || previous.calls != next.calls || previous.loaded != next.loaded
                "来电" -> previous.calls != next.calls
                "短信" -> previous != next
                else -> false
            }
            if (changed) draw()
        }
        model.sendNotice.observe(this) { if (page == "短信") draw() }
        model.recovery.changes.observe(this) { if (page == "短信补漏") draw() }
        model.recovery.requestRead.observe(this) { if (it) requestDefaultPermission() }
        setContentView(root)
        root.requestApplyInsets()
        draw()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("connection_notice")?.let {
            Toast.makeText(this, it, Toast.LENGTH_LONG).show()
            history.clear()
            page = "运行"
        }
        draw()
    }
    override fun onResume() {
        super.onResume()
        dev.simlink.gateway.calls.CallCaptureScheduler.wake(applicationContext)
        // prepareDefault also schedules a silent inbox check when access is granted.
        model.recovery.prepare()
        model.resume()
        // Permission/role settings may have changed while away. Re-read instead of assuming success.
        dev.simlink.gateway.sync.SyncScheduler.schedule(applicationContext)
        draw()
    }
    override fun onPause() {
        captureDraft()
        model.pause()
        super.onPause()
    }
    override fun onSaveInstanceState(out: Bundle) {
        captureDraft()
        out.putStringArrayList("history", ArrayList(history))
        out.putString("filter", snapshot.window.outgoing.toString())
        out.putLongArray("boundaries", snapshot.window.boundaries.toLongArray())
        out.putInt("scroll", scrollView?.scrollY ?: 0)
        out.putString("page", page)
        out.putString("address", draft.address)
        out.putString("body", draft.body)
        out.putInt("sub", draft.sub)
        out.putInt("slot", draft.slot)
        super.onSaveInstanceState(out)
    }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == READ_SMS_REQUEST) {
            askingReadSms = false
            if (canReadSms()) SmsRecovery.wake(applicationContext)
        }
        draw()
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) requestDefaultPermission()
    }
    private fun canReadSms() = checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
    private fun requestDefaultPermission() {
        if (model.recovery.requestRead.value != true) return
        if (page in topPages) requestReadSms() else model.recovery.consumePrompt()
    }
    private fun requestReadSms() {
        if (!hasWindowFocus() || isFinishing || isDestroyed ||
            !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        ) {
            return
        }
        model.recovery.consumePrompt()
        if (!canReadSms() && !askingReadSms) {
            askingReadSms = true
            requestPermissions(arrayOf(Manifest.permission.READ_SMS), READ_SMS_REQUEST)
        }
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun label(text: String, size: Float = 16f, color: Int = ink) = gatewayStyle.label(text, size, color)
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
        root.findViewWithTag<EditText>("address")?.let { draft.address = it.text.toString() }
        root.findViewWithTag<EditText>("body")?.let { draft.body = it.text.toString() }
    }
    private fun draw() {
        if (!::root.isInitialized) return
        captureDraft()
        if (renderedPage.isNotEmpty()) positions[renderedPage] = scrollView?.scrollY ?: 0
        val previousScroll = positions[page] ?: 0
        renderedPage = page
        model.recovery.show(page == "短信补漏")
        root.removeAllViews()
        val subpage = page !in topPages
        if (subpage) {
            root.addView(
                LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(4), dp(20), dp(4))
                    addView(
                        ImageButton(this@MainActivity).apply {
                            setImageResource(R.drawable.ic_arrow_back)
                            imageTintList = android.content.res.ColorStateList.valueOf(muted)
                            contentDescription = "返回${history.lastOrNull() ?: "设置"}"
                            setBackgroundColor(Color.TRANSPARENT)
                            setOnClickListener { backToParent() }
                        },
                        LinearLayout.LayoutParams(dp(48), dp(48))
                    )
                    addView(
                        label(history.lastOrNull() ?: "设置", 16f, blue).apply {
                            minHeight = dp(48)
                            minWidth = dp(48)
                            gravity = Gravity.CENTER_VERTICAL
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            setOnClickListener { backToParent() }
                        }
                    )
                }
            )
        } else {
            root.addView(gatewayStyle.brand().apply { setPadding(dp(20), dp(12), dp(20), dp(8)) })
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            accessibilityPaneTitle = page
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), dp(24))
        }
        scrollView = scroll
        scroll.addView(content)
        scroll.post { scroll.scrollTo(0, previousScroll) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val dashboard = DashboardPages(this, content, gatewayStyle, ::navigate, snapshot, model::reload)
        when (page) {
            "运行" -> dashboard.statusPage()
            "短信" -> MessagesPage(this, content, gatewayStyle, ::navigate, snapshot, model.sendNotice.value, model::reload) {
                model.browse(it)
                scrollView?.scrollTo(0, 0)
            }.draw()
            "发送" -> if (BuildConfig.DEBUG) TestMessagePage(this, content, gatewayStyle, ::navigate, draft, ::dispatch).draw() else dashboard.settingsPage()
            "短信补漏" -> SmsRecoveryPage(this, content, gatewayStyle, ::navigate, model.recovery, ::requestReadSms).draw()
            "权限" -> setupPages().permissionsPage()
            "后台" -> setupPages().backgroundPage()
            "SIM" -> SimSettingsPage(this, content, gatewayStyle).draw()
            "来电" -> CallSettingsPage(this, content, gatewayStyle).draw()
            "诊断" -> dashboard.diagnosticsPage()
            else -> dashboard.settingsPage()
        }
        if (subpage) return
        root.addView(gatewayStyle.divider())
        val nav = LinearLayout(this).apply { gravity = Gravity.CENTER }
        listOf("运行" to R.drawable.ic_home, "短信" to R.drawable.ic_mail, "设置" to R.drawable.ic_settings).forEach { (name, icon) ->
            nav.addView(gatewayStyle.navigation(name, icon, page == name) { navigate(name) }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(nav)
    }
    private fun setupPages() = GatewaySetupPages(this, content, gatewayStyle, ::navigate)
    private fun dispatch(number: String, body: String, sub: Int, slot: Int) {
        if (!model.sendTest(number, body, sub, slot)) return
        model.browse(MessageWindow(outgoing = true))
        navigate("短信")
        draft.address = ""
        draft.body = ""
    }
}
