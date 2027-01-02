package dev.simlink.client.ui

import android.app.AlertDialog
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import dev.simlink.client.*
import dev.simlink.client.data.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private fun MainActivity.submit(sim: Sim?, number: String, text: String) {
    val to = recipient(number)
    when {
        state.writing -> info("正在处理，请稍候")
        state.pending != null -> go(Detail.History)
        sim == null -> info("请选择发送 SIM")
        !data.canSend(sim) -> info("当前 SIM 无法发送")
        to == null -> page.findViewWithTag<EditText>("收件号码")?.apply {
            requestFocus()
            error = "请填写含国家区号的号码"
        }
        text.isBlank() -> page.findViewWithTag<EditText>(if (nav.detail == Detail.Compose) "短信正文" else "回复短信")?.apply {
            requestFocus()
            error = "请填写短信正文"
        }
        text.length > 1600 -> info("正文最多 1600 字")
        else -> {
            val attempt = Attempt(sim.id, to, text)
            confirm("确认发送短信？", "${data.senderLabel(sim)}\n$to\n\n$text\n\n短信可能收费，网关 1 小时内未领取将自动取消。", "确认发送") {
                if (data.sims.any { it.id == sim.id && it.line == sim.line && data.canSend(it) } && state.pending == null) {
                    model.submit(attempt, false)
                } else {
                    info("发送条件已变化，请检查原卡")
                }
            }
        }
    }
}

internal fun MainActivity.showConflict(attempt: Attempt) {
    // A verification after process death may no longer have the original composer.
    val inChat = nav.replies.any { (key, text) ->
        key.party == attempt.to && data.sim(key.line)?.id == attempt.simId && text == attempt.body
    }
    val inCompose = nav.simId == attempt.simId && recipient(nav.to) == attempt.to && nav.body == attempt.body
    val canRestore = !inChat && !inCompose && nav.to.isEmpty() && nav.body.isEmpty()
    if (canRestore) {
        nav.simId = attempt.simId
        nav.to = attempt.to
        nav.body = attempt.body
    }
    val hint = when {
        inChat || inCompose -> "原草稿已保留。"
        canRestore -> "原内容已还原到新建短信。"
        else -> "已保留你当前的草稿，可复制下方原文。"
    }
    dialog(
        AlertDialog.Builder(this).setTitle("发送请求编号冲突")
            .setMessage("服务器已用此编号记录了另一条短信。当前内容未提交，请核对发件记录后再决定是否发送。$hint\n\n${attempt.to}\n${attempt.body}")
            .setPositiveButton("核对发件记录") { _, _ -> go(Detail.History) }
            .setNeutralButton("复制正文") { _, _ -> copy(attempt.body) }
            .setNegativeButton("关闭", null)
    )
}

private fun MainActivity.commandDetails(command: Command) {
    val parts = command.parts.mapIndexed { i, part ->
        val result = when (part) {
            null -> "未确认"
            -1 -> "系统已发送"
            else -> "系统失败（$part）"
        }
        "第 ${i + 1} 段  $result"
    }.joinToString("\n")
    val details = listOf(
        command.key.party,
        data.label(command.key.line),
        "提交于 ${time(command.at,true)}",
        "领取截止 ${time(command.expiresAt,true)}",
        parts,
        command.body
    ).filter { it.isNotBlank() }.joinToString("\n\n")
    val builder = AlertDialog.Builder(this).setTitle(command.status).setMessage(details)
        .setNeutralButton("复制正文") { _, _ -> copy(command.body) }.setNegativeButton("关闭", null)
    if (command.state == "pending") {
        builder.setPositiveButton("取消发送") { _, _ ->
            confirm("取消这条短信？", "仅可取消尚未被网关领取的短信。", "确认取消") { model.cancel(command.id) }
        }
    }
    dialog(builder)
}

internal fun tone(command: Command?): Int = when (command?.state) {
    "sent" -> green
    "failed", "rejected" -> red
    "unknown", "partial", "pending", "claimed" -> amber
    else -> gray
}

private val clock = DateTimeFormatter.ofPattern("HH:mm")

private fun MainActivity.bubble(item: Bubble, previous: Bubble?): View {
    val sent = item.command != null
    val row = col().pad(18, 7)
    val zone = ZoneId.systemDefault()
    val at = Instant.ofEpochMilli(item.at).atZone(zone)
    val date = at.toLocalDate()
    val before = previous?.let { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }
    dayHeading(date, before, LocalDate.now(zone))?.let { title ->
        row.put(label(title, 13, gray, true).pad(0, 10).apply { gravity = Gravity.CENTER })
    }
    row.gravity = if (sent) Gravity.END else Gravity.START
    val sms = item.sms
    val text = label(item.body.ifEmpty { "空短信" }, 16, ink).pad(15, 12)
    text.tag = "bubble"
    row.put(text, wrap)
    text.maxWidth = ((page.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) * .82f).toInt().coerceAtMost(dp(560))
    text.tap(if (sent) light else 0xfff1f3f6.toInt(), 19) {
        if (item.command != null) {
            commandDetails(item.command)
        } else {
            dialog(
                AlertDialog.Builder(this).setTitle(time(item.at, true)).setItems(arrayOf("复制正文", "标为未读")) { _, i ->
                    if (i == 0) {
                        copy(item.body)
                    } else if (sms != null) {
                        nav.seen.add(sms.reading.sequence)
                        model.mark(listOf(sms.reading), false)
                    }
                }
            )
        }
    }
    text.setOnLongClickListener {
        copy(item.body)
        true
    }
    row.gap(5)
    val stamp = clock.format(at)
    val meta = if (sent) "$stamp · ${item.command.status}" else stamp
    row.put(label(meta, 13, tone(item.command)).pad(4, 0).apply { gravity = row.gravity }, wrap)
    row.tag = item
    return row
}

// Only rows intersecting a visible detail are marked. Never reverse a later manual unread
// change from another client during the same visit.
internal fun MainActivity.inspect(list: ListView) {
    if (!list.isShown || !hasWindowFocus() || state.writing || nav.detail !is Detail.Chat) return
    val rows = (0 until list.childCount).mapNotNull { index ->
        val view = list.getChildAt(index)
        val body = (view as? ViewGroup)?.findViewWithTag<TextView>("bubble") ?: return@mapNotNull null
        if (view.top + body.top >= list.height || view.top + body.bottom <= 0) return@mapNotNull null
        val row = (view.tag as? Bubble)?.sms?.reading ?: return@mapNotNull null
        row.takeIf { nav.seen.add(it.sequence) && !it.isRead }
    }
    if (rows.isNotEmpty()) model.mark(rows, true)
}

internal fun MainActivity.conversation(key: ThreadKey, atEnd: Boolean) {
    val thread = data.conversations.find { it.key == key }
    val title = thread?.title ?: key.party
    header(title, true, data.label(key.line)).button("复制号码", Glyph.COPY) { copy(title) }
    page.rule()
    if (thread == null) {
        page.flex(empty("未找到会话", "此记录可能已超出发件历史窗口"))
        return
    }
    val list = page.flex(list(true))
    list.isStackFromBottom = true
    list.adapter = Rows(thread.timeline.indices.toList()) { index ->
        bubble(thread.timeline[index], thread.timeline.getOrNull(index - 1))
    }
    val jump = nav.jumpTo
    nav.jumpTo = null
    if (jump != null) {
        val index = thread.timeline.indexOfFirst { it.sms?.reading?.sequence == jump }
        if (index >= 0) list.setSelectionFromTop(index, dp(24))
    } else if (atEnd) {
        list.setSelection(thread.timeline.lastIndex)
    }
    list.setOnScrollListener(object : AbsListView.OnScrollListener {
        override fun onScrollStateChanged(view: AbsListView?, state: Int) = Unit
        override fun onScroll(view: AbsListView?, first: Int, count: Int, total: Int) {
            list.post { inspect(list) }
        }
    })
    page.rule()
    val sim = data.sim(key.line)
    val reason = when {
        state.pending != null -> return
        !data.sendAvailable -> "服务器暂不支持发送短信"
        recipient(key.party) == null -> "此号码不支持短信回复"
        sim == null -> "不能确认原 SIM，回复已停用"
        !sim.active -> "原 SIM 不在用，无法回复"
        !data.canSend(sim) -> "请在网关开启远程发送"
        else -> null
    }
    if (reason != null) {
        page.put(label(reason, 14, gray).pad(16).apply { gravity = Gravity.CENTER })
        return
    }
    val bar = page.put(row().pad(16, 10))
    val field = bar.flex(
        field("回复短信", "回复", nav.replies[key].orEmpty()) { nav.replies[key] = it }.apply {
            setSingleLine(false)
            minLines = 1
            maxLines = 5
            filters = arrayOf(InputFilter.LengthFilter(1600))
        }
    )
    bar.gap(10)
    val send = bar.button("使用原 SIM 发送", Glyph.SEND, true) { submit(sim, key.party, field.text.toString()) }
    fun updateSend() {
        send.isEnabled = field.text.isNotBlank()
        send.alpha = if (send.isEnabled) 1f else 0.45f
    }
    field.doAfterTextChanged { updateSend() }
    updateSend()
    if (nav.focusReply) {
        nav.focusReply = false
        keyboard(field)
    }
}

internal fun MainActivity.compose() {
    header("新建短信", true)
    val body = content()
    val choices = data.sims.filter { it.active }
    val selected = choices.find { it.id == nav.simId }
    val unavailable = when {
        !data.sendAvailable -> "服务器暂不支持发送短信"
        state.initialSync -> "正在同步 SIM…"
        choices.isEmpty() -> "暂无在用 SIM"
        selected == null && nav.simId != null -> "原卡已停用，请重新选择"
        selected != null && !data.canSend(selected) -> "请在网关开启远程发送"
        else -> null
    }
    body.put(label("发送 SIM", 14, gray, true))
    body.gap(8)
    val choice = body.put(
        row().pad(14, 13).tap(mist, 16) {
            val titles = choices.map { sim ->
                data.senderLabel(sim) + if (data.canSend(sim)) "" else "（未开启发送）"
            }
            dialog(
                AlertDialog.Builder(this).setTitle("选择发送 SIM").setSingleChoiceItems(titles.toTypedArray(), choices.indexOf(selected)) { dialog, i ->
                    nav.simId = choices[i].id
                    dialog.dismiss()
                    drawPage(true)
                }
            )
        }
    )
    choice.put(icon(Glyph.SIM), dp(24), dp(24))
    choice.gap(10)
    choice.isEnabled = choices.isNotEmpty()
    choice.flex(label(selected?.let { data.label(it) } ?: "选择 SIM", 16, if (selected != null) ink else gray))
    if (choice.isEnabled) choice.put(icon(Glyph.NEXT, gray), dp(22), dp(22))
    if (unavailable != null) body.put(label(unavailable, 14, amber).pad(0, 6))
    body.gap(22)
    body.put(label("收件号码", 14, gray, true))
    body.gap(8)
    body.put(field("收件号码", "+1 202 555 0100", nav.to, InputType.TYPE_CLASS_PHONE) { nav.to = it })
    body.gap(22)
    val heading = body.put(row())
    heading.flex(label("短信正文", 14, gray, true))
    fun lengthLabel(text: String) = "${text.length} / 1600"
    val count = heading.put(label(lengthLabel(nav.body), 13, gray))
    body.gap(8)
    body.put(
        field("短信正文", "", nav.body) {
            nav.body = it
            count.text = lengthLabel(it)
        }.apply {
            setSingleLine(false)
            minLines = 6
            maxLines = 10
            gravity = Gravity.TOP or Gravity.START
            filters = arrayOf(InputFilter.LengthFilter(1600))
        }
    )
    body.gap(24)
    val review = body.put(
        action("预览短信", true) {
            if (selected == null) choice.performClick() else submit(selected, nav.to, nav.body)
        }
    )
    if (unavailable != null || state.pending != null) {
        review.isEnabled = false
        review.setTextColor(gray)
        review.background = shape(mist, 16)
    }
}

internal fun MainActivity.history() {
    header("发件记录", true, "最近 200 条").button("刷新状态", Glyph.REFRESH) { model.refresh() }
    val pending = state.pending
    if (pending != null) {
        val box = page.put(col().pad(18, 14).apply { background = shape(attention) })
        box.put(label("发送结果未确认", 16, amber, true))
        box.gap(6)
        box.put(label("${pending.to}   ·   ${data.sims.find { it.id == pending.simId }?.title ?: "原 SIM"}", 14))
        box.gap(6)
        box.put(label(pending.body, 14, gray, false, 2))
        box.gap(8)
        box.put(
            action("核对原请求") {
                confirm("核对原请求？", "查询原发送编号，仅在服务端明确没有记录时，使用相同编号和内容继续提交。\n\n${pending.to}\n${pending.body}", "核对并继续") {
                    model.submit(pending, true)
                }
            }
        )
    }
    if (data.commands.isEmpty()) {
        if (pending == null) page.flex(empty("暂无发件", icon = Glyph.OUTBOX))
        return
    }
    page.flex(
        list().apply {
            adapter = Rows(data.commands) { cmd ->
                val card = col().pad(20, 16).tap { commandDetails(cmd) }
                val head = card.put(row())
                head.flex(label(cmd.key.party, 16, ink, true))
                head.put(label(time(cmd.at), 13, gray))
                card.gap(8)
                card.put(label(cmd.body, 15, gray, false, 2))
                card.gap(7)
                val meta = card.put(row())
                meta.flex(label(data.label(cmd.key.line), 13, gray, false, 2))
                meta.gap(8)
                meta.put(
                    label(cmd.status, 14, tone(cmd), true).apply {
                        maxWidth = resources.displayMetrics.widthPixels * 3 / 5
                        gravity = Gravity.END
                    }
                )
                card
            }
        }
    )
}
