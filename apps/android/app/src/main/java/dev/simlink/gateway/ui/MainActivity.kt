package dev.simlink.gateway.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import dev.simlink.gateway.BuildConfig
import dev.simlink.gateway.R
import dev.simlink.gateway.data.GatewaySnapshot
import dev.simlink.gateway.telephony.SendState
import dev.simlink.gateway.telephony.normalizedRecipient
import dev.simlink.gateway.telephony.summarizeSend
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
    private var page = "运行"
    private val model by lazy { androidx.lifecycle.ViewModelProvider(this)[GatewayViewModel::class.java] }
    private val draft get() = model.draft
    private var snapshot = GatewaySnapshot()
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        page = state?.getString("page") ?: "运行"
        history.addAll(state?.getStringArrayList("history").orEmpty())
        messageFilter = state?.getString("filter") ?: "全部"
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
        out.putString("filter", messageFilter)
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
        draw()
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
        root.removeAllViews()
        val header = gatewayStyle.brand().apply { setPadding(dp(20), dp(12), dp(20), dp(8)) }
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
                    addView(label(history.lastOrNull() ?: "设置", 16f, blue))
                }
            )
        } else {
            root.addView(header)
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
            "短信" -> MessagesPage(this, content, gatewayStyle, ::navigate, snapshot, messageFilter, model.sendNotice.value, model::reload) {
                messageFilter = it
                scrollView?.scrollTo(0, 0)
                draw()
            }.draw()
            "发送" -> if (BuildConfig.DEBUG) TestMessagePage(this, content, gatewayStyle, ::navigate, draft, ::dispatch).draw() else dashboard.settingsPage()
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
    private fun setupPages() = GatewaySetupPages(this, content, gatewayStyle)
    private fun dispatch(number: String, body: String, sub: Int, slot: Int) {
        if (!model.sendTest(number, body, sub, slot)) return
        messageFilter = "发件"
        navigate("短信")
        draft.address = ""
        draft.body = ""
    }
}
