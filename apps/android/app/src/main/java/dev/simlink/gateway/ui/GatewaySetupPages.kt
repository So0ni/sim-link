package dev.simlink.gateway.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.LinearLayout
import dev.simlink.gateway.R

/** Configuration pages have no networking or message-store access. */
class GatewaySetupPages(
    private val activity: Activity,
    private val content: LinearLayout,
    private val gatewayStyle: GatewayStyle
) {
    private fun title(value: String) {
        content.addView(gatewayStyle.heading(value))
    }
    private fun text(value: String, muted: Boolean = false) {
        content.addView(gatewayStyle.label(value, if (muted) 14f else 16f, if (muted) gatewayStyle.muted else gatewayStyle.ink))
    }
    private fun section(value: String) {
        content.addView(gatewayStyle.section(value))
    }
    private fun action(value: String, block: () -> Unit) = gatewayStyle.action(value, block = block)
    private fun row(icon: Int, title: String, detail: String, block: (() -> Unit)? = null) {
        content.addView(gatewayStyle.row(icon, title, detail, block))
        content.addView(gatewayStyle.divider())
    }
    private fun granted(permission: String) = activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    private fun permissionRow(name: String, permission: String, explanation: String) {
        content.addView(gatewayStyle.row(R.drawable.ic_verified_user, "$name · ${if (granted(permission)) "已授予" else "未授予"}", explanation))
        if (!granted(permission)) {
            content.addView(
                gatewayStyle.action(
                    "授权$name",
                    primary = permission == Manifest.permission.RECEIVE_SMS ||
                        (permission == Manifest.permission.READ_PHONE_STATE && granted(Manifest.permission.RECEIVE_SMS))
                ) { activity.requestPermissions(arrayOf(permission), 10) }
            )
        }
    }
    private fun openSettings() {
        activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")))
    }
    private fun batterySummary() = if (activity.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(activity.packageName)) "系统电池优化已豁免" else "系统电池优化已启用"
    fun permissionsPage() {
        title("短信与 SIM 权限")
        val count = listOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_PHONE_STATE).count { granted(it) }
        val panel = gatewayStyle.panel(gatewayStyle.selected)
        panel.addView(gatewayStyle.statusHeading(R.drawable.ic_verified_user, "必要权限 · $count / 2"))
        panel.addView(
            gatewayStyle.label(
                if (count == 2) {
                    "两项权限均已授予。请用一条新短信核对网页上的收件记录。"
                } else {
                    "允许接收短信和读取 SIM，才能在网页中区分不同卡片的新短信。"
                },
                14f,
                gatewayStyle.muted
            )
        )
        content.addView(panel)
        permissionRow("接收短信", Manifest.permission.RECEIVE_SMS, "接收授权后到达的新短信，不读取系统历史。")
        content.addView(gatewayStyle.divider())
        permissionRow("读取 SIM", Manifest.permission.READ_PHONE_STATE, "识别卡槽，将收到的短信与对应 SIM 关联。")
        section("远程发送 · 可选")
        permissionRow("发送短信", Manifest.permission.SEND_SMS, "允许已配对服务器提交发件，使用实体 SIM，可能产生运营商费用。")
        val remote = dev.simlink.gateway.commands.RemoteSendSettings(activity)
        text("手机在前台时约每 15 秒检查一次。后台可能延迟，1 小时内未领取的任务将自动取消。系统可能要求确认发送。", true)
        if (dev.simlink.gateway.connection.ConnectionStore(activity).current() == null) {
            text("请先连接服务器，再启用远程发送。", true)
        } else if (!remote.optedIn() && (!granted(Manifest.permission.SEND_SMS) || !granted(Manifest.permission.READ_PHONE_STATE))) {
            text("远程发送未开启。授权发送短信和读取 SIM 后，可在这里主动开启。", true)
        } else {
            text(
                when {
                    remote.allowed() -> "远程发送已启用，所需权限已授予。"
                    remote.optedIn() -> "已打开开关，但仍缺少必要权限，暂时无法发送。"
                    else -> "远程发送未开启。"
                }
            )
            content.addView(
                gatewayStyle.action(if (remote.optedIn()) "关闭远程发送" else "启用远程发送") {
                    remote.setEnabled(!remote.optedIn())
                    dev.simlink.gateway.sync.SyncScheduler.schedule(activity)
                    activity.recreate()
                }
            )
        }
        section("系统设置")
        row(R.drawable.ic_settings, "应用权限", "权限被拒绝时，可在系统设置中调整") { openSettings() }
    }
    fun backgroundPage() {
        title("后台运行")
        text("让手机在锁屏后仍有机会接收并同步短信。", true)
        section("系统状态")
        row(R.drawable.ic_battery_full, "电池优化", batterySummary()) {
            activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
        section("厂商设置")
        text("在应用设置中检查自启动和后台耗电限制。不同手机选项不同，需要你手动确认。")
        content.addView(action("打开应用设置") { openSettings() })
        text("应用无法自动确认厂商设置。重启后先解锁一次；强行停止应用会中断后台工作。", true)
    }
}
