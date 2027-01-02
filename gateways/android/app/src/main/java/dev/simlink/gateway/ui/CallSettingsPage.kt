package dev.simlink.gateway.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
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
            needsPermission -> "缺少权限"
            config.enabled -> "已启用"
            else -> "未启用"
        }
        panel.addView(style.statusHeading(dev.simlink.gateway.R.drawable.ic_sync, headline, needsPermission))
        if (config?.enabled == true) panel.addView(style.label(store.summary(), 14f, style.muted))
        content.addView(panel)
        if (config == null) {
            content.addView(
                style.action("连接服务器", primary = true) {
                    activity.startActivity(Intent(activity, ConnectionActivity::class.java))
                }
            )
        }
        content.addView(style.section("访问权限"))
        content.addView(style.label(if (permission) "已授权通话记录和电话状态" else "需要通话记录和电话状态权限", 14f, style.muted))
        if (!permission && config != null) {
            content.addView(
                style.action("授权来电访问", primary = true) {
                    activity.requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_PHONE_STATE), 10)
                }
            )
        }
        if (config != null && (permission || config.enabled)) {
            fun update(enabled: Boolean) {
                if (!content.isAttachedToWindow || store.settings()?.generation != config.generation) return
                store.enable(enabled)
                CallCaptureScheduler.request(activity)
                SyncScheduler.schedule(activity)
                activity.recreate()
            }
            content.addView(
                style.action(if (config.enabled) "关闭来电同步" else "启用来电同步", primary = permission && !config.enabled) {
                    if (config.enabled) {
                        update(false)
                    } else {
                        AlertDialog.Builder(activity).setTitle("启用来电同步？")
                            .setMessage("将同步新来电的号码、时间和通话状态，并续传之前待同步的记录。不会导入历史通话。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("启用") { _, _ -> update(true) }.show()
                    }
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
        if (config?.enabled == true) content.addView(style.label("关闭后停止采集和上传，保留已有记录。", 14f, style.muted))
        content.addView(style.action("打开应用权限设置") { activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))) })
    }
}
