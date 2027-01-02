package dev.simlink.gateway.ui

import android.Manifest
import android.app.Activity
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.widget.*
import dev.simlink.gateway.BuildConfig
import dev.simlink.gateway.R
import dev.simlink.gateway.data.GatewaySnapshot

internal class DashboardPages(
    activity: Activity,
    content: LinearLayout,
    gatewayStyle: GatewayStyle,
    navigate: (String) -> Unit,
    private val snapshot: GatewaySnapshot,
    private val loadRecords: () -> Unit
) : GatewayPage(activity, content, gatewayStyle, navigate) {
    fun statusPage() {
        title("运行状态")
        val receive = granted(Manifest.permission.RECEIVE_SMS)
        val phone = granted(Manifest.permission.READ_PHONE_STATE)
        val availableSims = readSims()
        val step = gatewayStep(snapshot.loaded, snapshot.connection.failed, snapshot.connection.paired, snapshot.connection.enabled, receive, phone, availableSims.isNotEmpty())
        val attention = step in listOf(GatewayStep.RESUME, GatewayStep.UNAVAILABLE, GatewayStep.SIM)
        val panel = gatewayStyle.panel(if (attention) gatewayStyle.warning else gatewayStyle.selected)
        val (icon, headline) = when (step) {
            GatewayStep.LOADING -> R.drawable.ic_sync to "正在读取状态…"
            GatewayStep.UNAVAILABLE -> R.drawable.ic_info to "连接状态不可用"
            GatewayStep.CONNECT -> R.drawable.ic_dns to "尚未配对"
            GatewayStep.RESUME -> R.drawable.ic_sync to "同步已暂停"
            GatewayStep.PERMISSIONS -> R.drawable.ic_verified_user to "需要授权"
            GatewayStep.SIM -> R.drawable.ic_sim_card to "未识别到 SIM 卡"
            GatewayStep.MONITOR -> R.drawable.ic_sync to "自动同步已开启"
        }
        panel.addView(gatewayStyle.statusHeading(icon, headline, attention))
        val permissions = when {
            !receive && !phone -> "接收短信和读取 SIM 待授权"
            !receive -> "接收短信待授权"
            !phone -> "读取 SIM 待授权"
            else -> "已授权"
        }
        val detail = when (step) {
            GatewayStep.UNAVAILABLE -> snapshot.connection.overview
            GatewayStep.CONNECT -> "在网页「设备」中添加这部手机"
            GatewayStep.RESUME -> "新短信暂存本机"
            GatewayStep.PERMISSIONS -> permissions
            GatewayStep.SIM -> "检查卡槽和系统 SIM 开关"
            GatewayStep.MONITOR -> snapshot.connection.address
            else -> ""
        }
        if (detail.isNotBlank()) panel.addView(label(detail, 14f, muted))
        if (snapshot.connection.paired && !snapshot.connection.failed) {
            panel.addView(gatewayStyle.queueSummary(snapshot.connection.queue))
            val notice = snapshot.connection.notice
            if (notice.isNotEmpty()) panel.addView(label(notice, 14f, muted))
        }
        when (step) {
            GatewayStep.LOADING -> Unit
            GatewayStep.UNAVAILABLE -> panel.addView(action("重新读取", true) { loadRecords() })
            GatewayStep.CONNECT -> panel.addView(action("连接服务器", true) { connection() })
            GatewayStep.RESUME -> panel.addView(action("检查连接", true) { connection() })
            GatewayStep.PERMISSIONS -> panel.addView(action("设置权限", true) { navigate("权限") })
            GatewayStep.SIM -> panel.addView(action("查看 SIM 卡", true) { navigate("SIM") })
            GatewayStep.MONITOR -> panel.addView(action("服务器与同步") { connection() })
        }
        content.addView(panel)
        section("运行条件")
        row(R.drawable.ic_verified_user, "短信与 SIM 权限", permissions) { navigate("权限") }
        row(
            R.drawable.ic_sim_card,
            "SIM 卡",
            when {
                !phone -> "未授权"
                availableSims.isEmpty() -> "未识别到 SIM 卡"
                else -> availableSims.joinToString("\n") { "卡槽 ${it.simSlotIndex + 1} · ${it.displayName}" }
            }
        ) { navigate(if (phone) "SIM" else "权限") }
        row(R.drawable.ic_battery_full, "后台运行", batterySummary()) { navigate("后台") }
        row(R.drawable.ic_sync, "来电同步", snapshot.calls.ifBlank { "正在读取…" }) { navigate("来电") }
        section("此设备")
        if (step != GatewayStep.MONITOR && step != GatewayStep.CONNECT) {
            row(R.drawable.ic_dns, "服务器", if (snapshot.connection.failed) "状态未知" else snapshot.connection.address) { connection() }
        }
        val battery = activity.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        row(R.drawable.ic_smartphone, Build.MODEL, if (battery in 0..100) "电量 $battery%" else "电量未知")
    }
    private fun batterySummary() = if (activity.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(activity.packageName)) "已豁免电池优化" else "受电池优化限制"
    fun settingsPage() {
        title("设置")
        section("网关")
        row(R.drawable.ic_dns, "服务器与同步", if (!snapshot.loaded || snapshot.connection.failed) "查看连接状态" else snapshot.connection.address) { connection() }
        row(R.drawable.ic_mail, "短信补漏", if (granted(Manifest.permission.READ_SMS)) "" else "未授权读取短信") { navigate("短信补漏") }
        row(R.drawable.ic_sync, "来电同步", snapshot.calls.substringBefore('\n').ifBlank { "正在读取…" }) { navigate("来电") }
        row(R.drawable.ic_sim_card, "SIM 卡", "卡槽与本机号码") { navigate("SIM") }
        section("运行条件")
        row(R.drawable.ic_verified_user, "短信与 SIM 权限", "收件与远程发送") { navigate("权限") }
        row(R.drawable.ic_battery_full, "后台运行", batterySummary()) { navigate("后台") }
        section("关于")
        row(R.drawable.ic_info, "诊断与帮助", "") { navigate("诊断") }
        text("SIMLink Gateway · ${BuildConfig.VERSION_NAME}", true)
    }
    fun diagnosticsPage() {
        title("诊断与帮助")
        row(R.drawable.ic_smartphone, "设备", "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}")
        row(R.drawable.ic_sync, "同步", snapshot.connection.overview)
        section("本机数据")
        text("本机记录不备份。卸载或清除存储会删除本机记录，服务器副本保留。", true)
        section("发件状态")
        text("按系统回调显示发送结果，不请求送达报告，不自动重发。", true)
        if (BuildConfig.DEBUG) {
            section("开发调试")
            content.addView(action("本机测试发送") { navigate("发送") })
        }
    }
}
