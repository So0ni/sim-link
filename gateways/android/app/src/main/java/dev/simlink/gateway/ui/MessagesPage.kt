package dev.simlink.gateway.ui

import android.Manifest
import android.app.Activity
import android.view.Gravity
import android.widget.*
import dev.simlink.gateway.R
import dev.simlink.gateway.data.GatewaySnapshot
import dev.simlink.gateway.data.MessageWindow
import dev.simlink.gateway.telephony.SendState
import dev.simlink.gateway.telephony.summarizeSend
import java.text.DateFormat
import java.util.Date

internal class MessagesPage(
    activity: Activity,
    content: LinearLayout,
    gatewayStyle: GatewayStyle,
    navigate: (String) -> Unit,
    private val snapshot: GatewaySnapshot,
    private val statusNotice: String?,
    private val loadRecords: () -> Unit,
    private val browse: (MessageWindow) -> Unit
) : GatewayPage(activity, content, gatewayStyle, navigate) {
    fun draw() {
        content.addView(
            LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(gatewayStyle.heading("短信"), LinearLayout.LayoutParams(0, -2, 1f))
                addView(action("短信补漏") { navigate("短信补漏") }, LinearLayout.LayoutParams(-2, -2))
            }
        )
        val window = snapshot.window
        val filter = mapOf("全部" to null, "收件" to false, "发件" to true)
        val selected = filter.entries.first { it.value == window.outgoing }.key
        content.addView(gatewayStyle.filter(filter.keys.toList(), selected) { browse(MessageWindow(filter[it])) })
        if (window.boundaries.isNotEmpty()) {
            content.addView(
                LinearLayout(activity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(label("第 ${window.boundaries.size + 1} 页", 14f, muted), LinearLayout.LayoutParams(0, -2, 1f))
                    addView(action("回到最新") { browse(MessageWindow(window.outgoing)) }, LinearLayout.LayoutParams(-2, -2))
                }
            )
        }
        statusNotice?.let { text(it) }
        snapshot.loadError?.let {
            content.addView(label(it, 14f, gatewayStyle.danger))
            content.addView(action("重新读取") { loadRecords() })
        }
        val shown = snapshot.records
        if (!snapshot.loaded) {
            text("正在读取本机记录…", true)
        } else if (shown.isEmpty() && snapshot.loadError == null) {
            val box = gatewayStyle.panel()
            val sent = window.outgoing == true
            box.addView(gatewayStyle.statusHeading(R.drawable.ic_mail, if (sent) "暂无发件记录" else "暂无短信"))
            if (!sent && !granted(Manifest.permission.RECEIVE_SMS)) {
                box.addView(action("设置接收权限", true) { navigate("权限") })
            }
            content.addView(box)
        }
        val stamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        val now = System.currentTimeMillis()
        shown.forEach { m ->
            val box = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, dp(10))
            }
            val subscription = if (m.subId >= 0) "订阅 ${m.subId}" else "SIM 未知"
            val state = if (m.outgoing) summarizeSend(m.results, m.interrupted, now - m.time) else null
            val tone = when {
                state != null -> when (state) {
                    SendState.SENT -> gatewayStyle.success
                    SendState.FAILED -> gatewayStyle.danger
                    SendState.UNKNOWN, SendState.PARTIAL -> gatewayStyle.warningText
                    SendState.PROCESSING -> blue
                }
                m.syncState == "done" -> gatewayStyle.success
                m.syncState in listOf("blocked", "detached") -> gatewayStyle.warningText
                else -> muted
            }
            val address = if (m.outgoing) "发给 ${m.address}" else m.address
            val status = m.status(now).removePrefix("已在手机接收 · ")
            box.addView(
                LinearLayout(activity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(gatewayStyle.label(address, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
                    addView(
                        label(status, 14f, tone).apply {
                            gravity = Gravity.END
                            maxWidth = activity.resources.displayMetrics.widthPixels / 2
                        },
                        LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) }
                    )
                }
            )
            box.addView(label(m.body).apply { setTextIsSelectable(true) })
            box.addView(label("${stamp.format(Date(m.time))} · $subscription", 14f, muted))
            if (state == SendState.UNKNOWN || state == SendState.PARTIAL) {
                box.addView(label("请与收件人核对，不会自动重发。", 14f, gatewayStyle.warningText))
            }
            content.addView(box)
            content.addView(gatewayStyle.divider())
        }
        if (snapshot.hasOlder || window.boundaries.isNotEmpty()) {
            val pager = LinearLayout(activity).apply { setPadding(0, dp(12), 0, 0) }
            if (window.boundaries.isNotEmpty()) {
                pager.addView(
                    action("较新") { browse(window.copy(boundaries = window.boundaries.dropLast(1))) },
                    LinearLayout.LayoutParams(0, -2, 1f)
                )
            }
            if (snapshot.hasOlder) {
                pager.addView(
                    action("更早") { browse(window.copy(boundaries = window.boundaries + shown.last().rowId)) },
                    LinearLayout.LayoutParams(0, -2, 1f).apply { if (pager.childCount > 0) marginStart = dp(12) }
                )
            }
            content.addView(pager)
        }
    }
}
