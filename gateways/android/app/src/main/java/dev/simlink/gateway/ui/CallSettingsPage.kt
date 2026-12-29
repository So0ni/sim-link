package dev.simlink.gateway.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.LinearLayout
import dev.simlink.gateway.calls.*
import dev.simlink.gateway.sync.SyncScheduler

/** Uses the existing native gateway components; permission and opt-in remain separate. */
class CallSettingsPage(private val activity: Activity, private val content: LinearLayout, private val style: GatewayStyle) {
    fun draw() {
        val store = CallStore(activity)
        val config = store.settings()
        val permission = CallCollector.hasPermission(activity)
        content.addView(style.heading("来电同步"))
        val needsPermission = config?.enabled == true && !permission
        val panel = style.panel(if (needsPermission) style.warning else style.selected)
        val headline = when {
            config == null -> "先连接服务器"
            needsPermission -> "已启用 · 权限需要处理"
            config.enabled -> "来电同步已启用"
            else -> "来电同步未启用"
        }
        panel.addView(style.statusHeading(dev.simlink.gateway.R.drawable.ic_sync, headline, needsPermission))
        panel.addView(
            style.label(
                if (config?.enabled == true) {
                    store.summary()
                } else {
                    "启用后仅同步新来电，不导入历史通话。网页开启通知后可收到新未接提醒。"
                },
                14f,
                style.muted
            )
        )
        content.addView(panel)
        if (config == null) {
            content.addView(
                style.action("连接服务器", primary = true) {
                    activity.startActivity(Intent(activity, ConnectionActivity::class.java))
                }
            )
        }
        content.addView(style.section("访问权限"))
        content.addView(style.label(if (permission) "通话记录和电话状态权限已授予" else "需要通话记录和电话状态权限", 16f, bold = true))
        content.addView(style.label("授权和启用分开操作。SIMLink 不会接听或拨打电话，拒绝来电权限不影响短信收件。", 14f, style.muted))
        if (!permission && config != null) {
            content.addView(
                style.action("授权来电访问", primary = true) {
                    activity.requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_PHONE_STATE), 10)
                }
            )
        }
        if (config != null && (permission || config.enabled)) {
            content.addView(
                style.action(if (config.enabled) "关闭来电同步" else "启用来电同步", primary = permission && !config.enabled) {
                    store.enable(!config.enabled)
                    CallCaptureScheduler.request(activity)
                    SyncScheduler.schedule(activity)
                    activity.recreate()
                }
            )
        }
        if (config?.enabled == true && permission) {
            content.addView(
                style.action("检查并同步", primary = true) {
                    CallCaptureScheduler.request(activity)
                    SyncScheduler.schedule(activity)
                    android.widget.Toast.makeText(activity, "已安排检查，稍后刷新状态", android.widget.Toast.LENGTH_SHORT).show()
                }
            )
        }
        if (config?.enabled == true && store.blocked(config.generation) > 0) {
            content.addView(
                style.action("重试需处理记录") {
                    store.retryBlocked()
                    SyncScheduler.scheduleIncoming(activity)
                    activity.recreate()
                }
            )
        }
        content.addView(style.section("采集与保留"))
        content.addView(style.label("电话结束后检查记录，断网时先保存在本机；心跳和周期任务补查遗漏。关闭后停止采集与上传，已有记录保留。重新启用从当时开始采集，并继续上传原有待同步记录。", 14f, style.muted))
        content.addView(style.label("无法确认接收卡时显示“SIM 未知”。心跳成功不代表来电已同步。", 14f, style.muted))
        content.addView(style.action("打开应用权限设置") { activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}"))) })
    }
}
