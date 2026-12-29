package dev.simlink.client.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import dev.simlink.client.*
import dev.simlink.client.data.*

internal fun MainActivity.header(title: String, detail: Boolean = false, subtitle: String? = null): LinearLayout {
    val bar = page.put(row().pad(18, 12))
    if (detail) {
        bar.button("返回", Glyph.BACK) { returnToList() }
        bar.gap(12)
    }
    val text = bar.flex(col())
    text.put(label(title, if (detail) 19 else 30, ink, true, if (detail) 2 else 1).apply { isAccessibilityHeading = true })
    if (subtitle != null) {
        text.gap(3)
        text.put(label(subtitle, 13, gray, false, 2))
    }
    return bar
}

internal fun MainActivity.content(): LinearLayout {
    val scroll = page.flex(
        ScrollView(this).apply {
            tag = "scroll"
            isFillViewport = true
        }
    )
    val content = col().pad(20, 12)
    scroll.addView(content, fill, wrap)
    return content
}

internal fun MainActivity.empty(title: String, description: String, icon: Glyph = Glyph.CHAT): View = col().pad(26, 38).apply {
    gravity = Gravity.CENTER
    put(round(icon), dp(60), dp(60))
    gap(18)
    put(label(title, 19, ink, true).apply { gravity = Gravity.CENTER })
    gap(8)
    put(label(description, 14, gray).apply { gravity = Gravity.CENTER })
    gap(18)
    put(action("刷新") { model.refresh() }, wrap)
}

internal class Rows<T>(initial: List<T>, private val build: (T) -> View) : BaseAdapter() {
    var values = initial
        set(value) {
            field = value
            notifyDataSetChanged()
        }
    override fun getCount() = values.size
    override fun getItem(index: Int) = values[index]
    override fun getItemId(index: Int) = index.toLong()
    override fun getView(index: Int, old: View?, parent: ViewGroup): View = build(values[index])
}

internal fun MainActivity.list(chat: Boolean = false): ListView = ListView(this).apply {
    tag = if (chat)"chat" else "list"
    divider = ColorDrawable(line)
    dividerHeight = if (chat) 0 else 1
    isVerticalScrollBarEnabled = false
    selector = ColorDrawable(0)
    isSaveEnabled = false
}

private fun MainActivity.filters(filter: Filters, phone: Boolean, apply: () -> Unit) {
    if (filter.line != null && filter.line != "history" && data.sims.none { it.id == filter.line && it.active }) filter.line = null
    val container = page.put(row().pad(18, 0))
    val search = container.flex(row().apply { background = shape(mist, 18) })
    search.gap(14)
    search.put(icon(Glyph.SEARCH, gray, 19), dp(20), dp(20))
    lateinit var clear: View
    val field = search.flex(
        field("搜索", if (phone)"搜索来电号码" else "搜索号码或内容", filter.query) {
            clear.visibility = if (it.isEmpty()) View.GONE else View.VISIBLE
            filter.query = it
            apply()
        }.apply { background = null }
    )
    clear = search.button("清除搜索", Glyph.CLOSE) { field.setText("") }
    clear.visibility = if (filter.query.isEmpty()) View.GONE else View.VISIBLE
    container.gap(8)
    val toggle = container.put(
        action(if (phone)"未接" else "未读", filter.only) {
            filter.only = !filter.only
            drawPage()
        }
    )
    toggle.isSelected = filter.only
    val rail = page.put(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false })
    val tabs = row().pad(8, 0)
    rail.addView(tabs)
    fun tab(id: String?, title: String) {
        val selected = id == filter.line
        val item = tabs.put(
            col().tap {
                filter.line = id
                drawPage()
            }
        )
        item.isSelected = selected
        item.contentDescription = title
        val text = item.put(label(title, 15, if (selected)blue else gray, selected, 1).pad(12, 13), wrap)
        text.maxWidth = dp(200)
        text.minHeight = dp(48)
        item.put(View(this).apply { if (selected) background = shape(blue, 3) }, fill, dp(3))
        if (selected) rail.post { rail.scrollTo((item.left - dp(16)).coerceAtLeast(0), 0) }
    }
    tab(null, "全部")
    data.sims.filter { it.active }.forEach { tab(it.id, data.label(it)) }
    if (data.sims.any { !it.active } || data.messages.any { data.sim(it.key.line) == null } || data.calls.any { data.sim(it.line) == null }) tab("history", "历史与未知")
    page.rule()
}

private fun <T> MainActivity.filtered(
    filter: Filters,
    phone: Boolean,
    items: List<T>,
    match: (T, String) -> Boolean,
    build: (T) -> View
) {
    val rows = Rows<T>(emptyList(), build)
    val list = list()
    val hasFilter = { filter.line != null || filter.only || filter.query.isNotBlank() }
    val frame = FrameLayout(this)
    val placeholder = FrameLayout(this)
    fun reload() {
        rows.values = items.filter { match(it, filter.query.trim()) }
        list.setSelection(0)
        placeholder.removeAllViews()
        if (rows.count == 0) {
            val heading = when {
                hasFilter() -> "没有匹配的记录"
                phone -> if (data.callsAvailable) "暂无来电" else "服务器暂不支持来电"
                else -> "暂无短信"
            }
            val helper = when {
                hasFilter() -> "试试其他关键词或切换 SIM 范围"
                data.devices.isEmpty() -> "前往「设备」配对一台留守网关"
                phone -> "在网关开启来电同步后，新来电会显示在这里"
                else -> "网关收到的新短信会自动同步到这里"
            }
            placeholder.addView(empty(heading, helper, if (phone)Glyph.CALL else Glyph.CHAT))
        }
    }
    filters(filter, phone, ::reload)
    page.flex(frame)
    frame.addView(list, fill, fill)
    frame.addView(placeholder, fill, wrap)
    if (phone && data.moreCalls) list.addFooterView(action("加载更早来电") { model.more() })
    list.adapter = rows
    reload()
}

internal fun MainActivity.inbox() {
    val bar = header("短信")
    bar.button("刷新", Glyph.REFRESH) { model.refresh() }
    bar.gap(8)
    bar.button("发件记录", Glyph.OUTBOX) { go(Detail.History) }
    bar.gap(8)
    bar.button("新建短信", Glyph.COMPOSE, true) { go(Detail.Compose) }
    val f = nav.inbox
    filtered(f, false, data.conversations, { thread, q ->
        data.matches(thread.key.line, f.line) && (!f.only || thread.unread.isNotEmpty()) && thread.contains(q)
    }) { thread ->
        val unread = thread.unread.size
        val q = f.query.trim()
        val preview = if (q.isEmpty() || thread.title.contains(q, true)) thread.last else thread.timeline.lastOrNull { it.body.contains(q, true) } ?: thread.last
        val view = row().pad(18, 14).tap {
            nav.open(thread.key, if (q.isNotEmpty()) preview.sms?.reading?.sequence else null)
            drawPage()
        }
        val avatar = thread.title.trim().let { value ->
            val digits = value.filter(Char::isDigit)
            if (digits.length >= 5) digits.takeLast(2) else value.take(1).uppercase()
        }
        view.put(
            label(avatar, 17, if (unread > 0) blue else gray, true, 1).apply {
                gravity = Gravity.CENTER
                background = shape(if (unread > 0) light else mist, 24)
            },
            dp(46),
            dp(46)
        )
        view.gap(13)
        val lines = view.flex(col())
        val head = lines.put(row())
        head.flex(label(thread.title, 17, ink, unread > 0, 1))
        head.gap(8)
        head.put(label(time(preview.at), 12, if (unread > 0) blue else gray))
        lines.gap(5)
        lines.put(label((if (preview.command != null)"我： " else "") + preview.body.ifBlank { "空短信" }, 15, gray, false, 2))
        lines.gap(6)
        val meta = lines.put(row())
        meta.flex(label(data.label(thread.key.line), 12, gray, false, 1))
        if (unread > 0) {
            meta.put(
                label(if (unread > 99)"99+" else unread.toString(), 12, paper, true).pad(7, 2).apply {
                    background = shape(blue, 12)
                    contentDescription = "$unread 条未读"
                }
            )
        }
        view.setOnLongClickListener {
            val items = thread.timeline.mapNotNull { it.sms?.reading }
            val titles = mutableListOf("复制正文", "复制号码")
            if (items.isNotEmpty()) titles.add(if (unread > 0)"标为已读" else "标为未读")
            dialog(
                AlertDialog.Builder(this).setTitle(thread.title).setItems(titles.toTypedArray()) { _, i ->
                    when (i) {
                        0 -> copy(preview.body)
                        1 -> copy(thread.title)
                        else -> if (unread > 0) model.mark(thread.unread, true) else model.mark(listOf(items.last()), false)
                    }
                }
            )
            true
        }
        view
    }
}

internal fun MainActivity.calls() {
    header("来电").button("刷新", Glyph.REFRESH) { model.refresh() }
    val f = nav.calls
    filtered(f, true, data.calls, { call, q ->
        data.matches(call.line, f.line) && (!f.only || call.kind == "missed") && call.title.contains(q, true)
    }) { call ->
        val tone = if (call.kind == "missed") red else blue
        val view = row().pad(18, 15).tap {
            go(Detail.Phone(call.id))
            if (!call.viewed) model.view(call.id)
        }
        view.put(round(Glyph.CALL, tone), dp(46), dp(46))
        view.gap(13)
        val lines = view.flex(col())
        val head = lines.put(row())
        head.flex(label(call.title, 17, if (tone == red) red else ink, !call.viewed, 1))
        head.gap(8)
        head.put(label(time(call.at), 12, gray))
        lines.gap(6)
        lines.put(label(call.status + "   ·   " + data.label(call.line), 14, gray, false, 1))
        view
    }
}

internal fun MainActivity.callDetail(id: Long) {
    header("通话详情", true)
    val body = content()
    val call = data.calls.find { it.id == id } ?: run {
        body.put(empty("没有找到来电", "请刷新后重试"))
        return
    }
    val tone = if (call.kind == "missed") red else blue
    body.gravity = Gravity.CENTER_HORIZONTAL
    body.gap(18)
    body.put(round(Glyph.CALL, tone), dp(72), dp(72))
    body.gap(18)
    body.put(
        label(call.title, 23, ink, true).apply {
            gravity = Gravity.CENTER
            setTextIsSelectable(true)
        }
    )
    body.gap(8)
    body.put(label(call.status, 16, tone, true), wrap)
    body.gap(26)
    val summary = body.put(col().pad(18).apply { background = shape(mist) })
    summary.put(label(data.label(call.line), 16, ink, true))
    summary.gap(8)
    summary.put(label(time(call.at, true), 14, gray))
    if (call.kind == "incoming") {
        summary.gap(6)
        summary.put(label("通话时长  ${call.seconds / 60} 分 ${call.seconds % 60} 秒", 14, gray))
    }
    body.gap(24)
    if (call.number != null) {
        val number = dialable(call.number)
        if (number != null) {
            body.put(
                action("用本机拨号", true) {
                    runCatching { startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))) }.onFailure { info("此设备没有拨号应用") }
                }
            )
            body.gap(12)
        }
        val sim = data.sim(call.line)
        val to = recipient(call.number)
        if (sim != null && to != null && data.canSend(sim)) {
            body.put(
                action("用原 SIM 发短信") {
                    fun newText() {
                        nav.simId = sim.id
                        nav.to = to
                        nav.body = ""
                        nav.tab = Tab.INBOX
                        go(Detail.Compose)
                    }
                    if (nav.body.isNotEmpty()) confirm("替换草稿？", "新建短信中还有未发送内容。", "替换", ::newText) else newText()
                }
            )
            body.gap(12)
        }
        body.put(action("复制号码") { copy(call.number) })
    }
}
