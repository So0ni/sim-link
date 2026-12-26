package dev.simlink.gateway.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import dev.simlink.gateway.BuildConfig
import dev.simlink.gateway.R
import dev.simlink.gateway.data.GatewaySnapshot
import dev.simlink.gateway.telephony.SendState
import dev.simlink.gateway.telephony.normalizedRecipient
import dev.simlink.gateway.telephony.summarizeSend
import java.text.DateFormat
import java.util.Date

internal class MessagesPage(
    activity: Activity,
    content: LinearLayout,
    gatewayStyle: GatewayStyle,
    navigate: (String) -> Unit,
    private val snapshot: GatewaySnapshot,
    private val messageFilter: String,
    private val statusNotice: String?,
    private val loadRecords: () -> Unit,
    private val selectFilter: (String) -> Unit
) : GatewayPage(activity, content, gatewayStyle, navigate) {
    fun draw() {
        title("短信")
        text("本机最近 100 条记录 · 不读取系统历史短信", true)
        content.addView(
            gatewayStyle.filter(listOf("全部", "收件", "发件"), messageFilter) {
                selectFilter(it)
            }
        )
        statusNotice?.let { text(it) }
        snapshot.loadError?.let {
            content.addView(label(it, 14f, gatewayStyle.danger))
            content.addView(action("重新读取") { loadRecords() })
        }
        val shown = snapshot.records.filter {
            when (messageFilter) {
                "收件" -> !it.outgoing
                "发件" -> it.outgoing
                else -> true
            }
        }
        if (!snapshot.loaded) {
            text("正在读取本机记录…", true)
        } else if (shown.isEmpty() && snapshot.loadError == null) {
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
}
