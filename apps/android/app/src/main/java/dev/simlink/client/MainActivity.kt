package dev.simlink.client

import android.Manifest
import android.app.AlertDialog
import android.app.RemoteInput
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.PersistableBundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import dev.simlink.client.data.*
import dev.simlink.client.push.Event
import dev.simlink.client.ui.*

internal class MainActivity : ComponentActivity() {
    val model by lazy { ViewModelProvider(this)[ClientModel::class.java] }
    val nav get() = model.nav
    val state get() = model.screen
    val data get() = state.data
    private val root by lazy { col() }
    val page by lazy { col() }
    private val progress by lazy { ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true } }
    var loginAddress = ""
    var password = ""
    private var shownTab: Tab? = null
    private var previous: Screen? = null
    private var sheet: AlertDialog? = null
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (nav.detail != null) nav.detail = null else nav.tab = Tab.INBOX
            drawPage()
        }
    }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) model.enablePush() else info("通知权限未开启，可在系统设置中调整")
    }
    fun allowNotifications() = permission.launch(Manifest.permission.POST_NOTIFICATIONS)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        root.setOnApplyWindowInsetsListener { view, insets ->
            val edges = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
            insets
        }
        root.put(progress, fill, dp(3))
        root.flex(page)
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, back)
        if (savedInstanceState == null) intent?.let(::receive)
        model.state.observe(this) { screen ->
            val old = previous
            previous = screen
            progress.visibility = if (screen.writing || screen.initialSync) View.VISIBLE else View.INVISIBLE
            if (old?.stage != screen.stage || screen.initialSync != old.initialSync || screen.pending !== old.pending || screen.problem != old.problem ||
                old.subscription != screen.subscription || screen.data !== old.data || (screen.stage != Stage.ACTIVE && old.writing != screen.writing)
            ) {
                drawPage(old?.stage == screen.stage)
            } else if (old.writing && !screen.writing) {
                (page.findViewWithTag<ListView>("chat") as? ListView)?.let { list -> list.post { inspect(list) } }
            }
            deliver()
        }
        model.effects.observe(this) { effect ->
            if (effect == null) return@observe
            model.effects.value = null
            when (effect) {
                is Effect.Info -> info(effect.text)
                is Effect.Conflict -> showConflict(effect.attempt)
                is Effect.Sent -> {
                    val submitted = effect.attempt
                    if (effect.owner != Detail.Compose && nav.replies[effect.key] == submitted.body) nav.replies.remove(effect.key)
                    if (effect.owner !is Detail.Chat && nav.body == submitted.body && nav.simId == submitted.simId && recipient(nav.to) == submitted.to) {
                        nav.body = ""
                        nav.to = ""
                        nav.simId = null
                    }
                    if (nav.detail == effect.owner) {
                        nav.open(effect.key)
                        drawPage()
                    } else {
                        info("已提交，详见发件记录")
                    }
                }
                is Effect.Pair -> invitation(effect.invitation)
                is Effect.Browsers -> sessions(effect.rows)
                is Effect.Open -> openEvent(effect)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && nav.detail is Detail.Chat) page.findViewWithTag<ListView>("chat")?.let { list -> list.post { inspect(list) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
        deliver()
    }
    private fun receive(intent: Intent) {
        val event = Event.parse(intent.getStringExtra("session"), intent.getStringExtra("event"), intent.getBooleanExtra("reply", false)) ?: return
        val draft = if (event.reply) RemoteInput.getResultsFromIntent(intent)?.getCharSequence("draft")?.toString() else null
        nav.requested = event to draft
    }
    private fun deliver() {
        val (event, draft) = nav.requested ?: return
        if (state.stage == Stage.START || state.stage == Stage.OFFLINE || state.writing) return
        nav.requested = null
        if (state.subscription && event.session == state.session) model.open(event, draft)
    }
    private fun openEvent(effect: Effect.Open) {
        val event = effect.event
        if (event.session != state.session) return
        when (event.kind) {
            "message" -> {
                val key = data.messages.find { it.reading.sequence == event.sequence }?.key ?: return
                nav.open(key, event.sequence, event.reply)
                val text = effect.draft
                if (!text.isNullOrBlank()) {
                    if (text.length > 1600) {
                        info("短信超过 1600 字，请缩短后重试")
                    } else if (key.line.key == null || recipient(key.party) == null) {
                        info("原 SIM 或号码不可用于回复")
                    } else if (!nav.replies[key].isNullOrEmpty()) {
                        confirm("替换已有草稿？", "通知中的内容尚未发送。", "使用新草稿") {
                            nav.replies[key] = text
                            drawPage()
                        }
                    } else {
                        nav.replies[key] = text
                        info("请核对号码和原卡，确认后发送")
                    }
                }
            }
            "call" -> {
                nav.tab = Tab.CALLS
                nav.detail = Detail.Phone(event.sequence ?: return)
                model.view(event.sequence ?: return)
            }
            else -> {
                nav.tab = Tab.SETTINGS
                nav.detail = null
            }
        }
        drawPage()
    }

    override fun onStart() {
        super.onStart()
        model.onStart()
    }
    override fun onStop() {
        model.onStop()
        super.onStop()
    }
    override fun onDestroy() {
        sheet?.dismiss()
        super.onDestroy()
    }

    fun drawPage(keep: Boolean = false) {
        val toTab = nav.tab.takeIf { nav.detail == null && state.stage == Stage.ACTIVE }
        val fromTab = shownTab
        if (state.stage == Stage.ACTIVE && fromTab != null && toTab != fromTab) {
            page.findViewWithTag<ListView>("list")?.let { list ->
                nav.scroll[fromTab] = list.firstVisiblePosition to (list.getChildAt(0)?.top ?: 0)
            }
        }
        shownTab = toTab
        val focus = if (keep) currentFocus as? EditText else null
        val old = if (keep) page.findViewWithTag<ListView>("list") ?: page.findViewWithTag<ListView>("chat") else null
        val at = old?.firstVisiblePosition ?: 0
        val top = old?.getChildAt(0)?.top ?: 0
        val end = old?.let { it.tag == "chat" && it.lastVisiblePosition == it.count - 1 && (it.getChildAt(it.childCount - 1)?.bottom ?: 0) <= it.height + dp(12) } == true
        val scroll = if (keep) page.findViewWithTag<ScrollView>("scroll")?.scrollY else null
        if (!keep) getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(page.windowToken, 0)
        page.removeAllViews()
        back.isEnabled = state.stage == Stage.ACTIVE && (nav.detail != null || nav.tab != Tab.INBOX)
        if (state.stage != Stage.ACTIVE) {
            sheet?.dismiss()
            login()
            return
        }
        password = ""
        if (state.problem.isNotEmpty()) page.put(label(state.problem + " · 重试", 14, amber, true).pad(18, 10).tap(attention, 0) { model.refresh() })
        if (state.pending != null && nav.detail != Detail.History) {
            val banner = page.put(row().pad(18, 10).tap(attention, 0) { go(Detail.History) })
            banner.flex(label("发送结果未确认", 14, amber, true))
            banner.gap(8)
            banner.put(label("核对原请求", 14, blue, true))
            banner.put(icon(Glyph.NEXT, blue, 18), dp(18), dp(18))
        }
        when (val d = nav.detail) {
            is Detail.Chat -> conversation(d.key, old == null || end)
            is Detail.Phone -> callDetail(d.id)
            Detail.Compose -> compose()
            Detail.History -> history()
            null -> {
                when (nav.tab) {
                    Tab.INBOX -> inbox()
                    Tab.CALLS -> calls()
                    Tab.DEVICES -> devices()
                    Tab.SETTINGS -> settings()
                }
                bottomBar()
            }
        }
        if (toTab != null && toTab != fromTab) {
            nav.scroll[toTab]?.let { (index, offset) ->
                page.findViewWithTag<ListView>("list")?.setSelectionFromTop(index, offset)
            }
        }
        if (old != null && !end) page.findViewWithTag<ListView>(old.tag)?.setSelectionFromTop(at, top)
        if (scroll != null) page.findViewWithTag<ScrollView>("scroll")?.let { v -> v.post { v.scrollTo(0, scroll) } }
        focus?.tag?.let { tag ->
            page.findViewWithTag<EditText>(tag)?.let { field ->
                field.requestFocus()
                field.setSelection(focus.selectionStart.coerceIn(0, field.length()))
            }
        }
    }
    fun go(detail: Detail) {
        nav.detail = detail
        drawPage()
    }
    fun returnToList() {
        nav.detail = null
        drawPage()
    }
    fun info(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
    fun copy(value: String) {
        val clip = ClipData.newPlainText("SIMLink", value)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
    }
    fun dialog(builder: AlertDialog.Builder): AlertDialog {
        sheet?.dismiss()
        val alert = builder.create()
        alert.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        sheet = alert
        alert.show()
        return alert
    }
    fun confirm(title: String, description: String, accept: String, action: () -> Unit) {
        dialog(
            AlertDialog.Builder(this).setTitle(title).setMessage(description).setNegativeButton("取消", null)
                .setPositiveButton(accept) { _, _ -> action() }
        )
    }
    fun keyboard(field: EditText) {
        field.post {
            field.requestFocus()
            getSystemService(InputMethodManager::class.java)?.showSoftInput(field, 0)
        }
    }

    private fun bottomBar() {
        page.rule()
        val bar = page.put(row().pad(6, 6))
        val unread = data.messages.count { !it.reading.isRead }
        for (item in Tab.entries) {
            val selected = nav.tab == item
            val shade = if (selected) blue else gray
            val glyph = when (item) {
                Tab.INBOX -> Glyph.CHAT
                Tab.CALLS -> Glyph.CALL
                Tab.DEVICES -> Glyph.PHONE
                Tab.SETTINGS -> Glyph.OPTIONS
            }
            val count = if (item == Tab.INBOX) unread else 0
            val button = bar.flex(
                col().pad(0, 2).tap {
                    if (selected) {
                        page.findViewWithTag<ListView>("list")?.setSelection(0)
                        page.findViewWithTag<ScrollView>("scroll")?.smoothScrollTo(0, 0)
                    } else {
                        nav.tab = item
                        drawPage()
                    }
                    if (item == Tab.DEVICES) model.refresh()
                }
            )
            button.gravity = Gravity.CENTER
            button.asChoice(selected)
            button.contentDescription = if (count == 0) item.title else "${item.title}，$count 条未读"
            val pill = button.put(FrameLayout(this), dp(64), wrap)
            val symbol = icon(glyph, shade, 22)
            if (selected) symbol.background = shape(light, 16)
            pill.addView(symbol, FrameLayout.LayoutParams(dp(54), dp(32), Gravity.CENTER))
            if (count > 0) {
                val badge = label(if (count > 99) "99+" else count.toString(), 13, paper, true).pad(5, 0)
                badge.gravity = Gravity.CENTER
                badge.minWidth = dp(19)
                badge.minHeight = dp(19)
                badge.background = shape(blue, 12)
                badge.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                pill.addView(badge, FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.END))
            }
            button.gap(3)
            button.put(label(item.title, 13, shade, selected), wrap)
        }
    }
}
