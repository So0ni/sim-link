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
        val (icon, headline, detail) = when (step) {
            GatewayStep.LOADING -> Triple(R.drawable.ic_sync, "正在读取状态…", "")
            GatewayStep.UNAVAILABLE -> Triple(R.drawable.ic_info, "连接状态不可用", snapshot.connection.overview)
            GatewayStep.CONNECT -> Triple(R.drawable.ic_dns, "连接你的服务器", "在网页「设备」中生成二维码，再用这部手机扫码配对。")
            GatewayStep.RESUME -> Triple(R.drawable.ic_sync, "同步已暂停", "新短信仍保存在本机。请检查服务器地址和配对状态。")
            GatewayStep.PERMISSIONS -> Triple(
                R.drawable.ic_verified_user,
                "完成短信权限设置",
                listOfNotNull(if (!receive) "接收短信" else null, if (!phone) "读取 SIM" else null).joinToString("、") + "尚未授权。"
            )
            GatewayStep.SIM -> Triple(R.drawable.ic_sim_card, "尚未识别 SIM", "请检查手机卡槽和系统中的 SIM 开关。")
            GatewayStep.MONITOR -> Triple(R.drawable.ic_sync, "已配对 · 自动同步已启用", "新短信先保存在本机，服务器确认后才计为已同步。")
        }
        panel.addView(gatewayStyle.statusHeading(icon, headline, attention))
        if (detail.isNotBlank()) panel.addView(label(detail, 14f, muted))
        if (snapshot.connection.paired && !snapshot.connection.failed) panel.addView(label(snapshot.connection.overview.substringAfter('\n', "").trim(), 14f))
        when (step) {
            GatewayStep.LOADING -> Unit
            GatewayStep.UNAVAILABLE -> panel.addView(action("重新读取", true) { loadRecords() })
            GatewayStep.CONNECT -> panel.addView(action("连接服务器", true) { connection() })
            GatewayStep.RESUME -> panel.addView(action("检查连接", true) { connection() })
            GatewayStep.PERMISSIONS -> panel.addView(action("设置权限", true) { navigate("权限") })
            GatewayStep.SIM -> panel.addView(action("查看 SIM 卡", true) { navigate("SIM") })
            GatewayStep.MONITOR -> panel.addView(action("查看同步状态") { connection() })
        }
        content.addView(panel)
        section("运行条件")
        row(R.drawable.ic_verified_user, "短信与 SIM 权限", "接收短信${if (receive) "已授权" else "未授权"} · 读取 SIM${if (phone) "已授权" else "未授权"}") { navigate("权限") }
        row(
            R.drawable.ic_sim_card,
            "SIM 卡",
            when {
                !phone -> "需要读取 SIM 权限"
                availableSims.isEmpty() -> "未识别到活动 SIM"
                else -> availableSims.joinToString("\n") { "卡槽 ${it.simSlotIndex + 1} · ${it.displayName}" }
            }
        ) { navigate(if (phone) "SIM" else "权限") }
        row(R.drawable.ic_battery_full, "后台运行", batterySummary()) { navigate("后台") }
        row(R.drawable.ic_sync, "来电同步", snapshot.calls.ifBlank { "正在读取…" }) { navigate("来电") }
        section("此设备")
        row(
            R.drawable.ic_dns,
            "服务器",
            when {
                !snapshot.loaded -> "正在读取…"
                snapshot.connection.failed -> "状态未知"
                else -> snapshot.connection.address
            }
        ) { connection() }
        val battery = activity.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        row(R.drawable.ic_smartphone, Build.MODEL, if (battery in 0..100) "当前电量 $battery%" else "电量暂时无法读取")
    }
    private fun batterySummary() = if (activity.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(activity.packageName)) "系统电池优化已豁免" else "系统电池优化已启用"
    fun settingsPage() {
        title("设置")
        section("网关")
        row(R.drawable.ic_dns, "服务器与同步", if (!snapshot.loaded || snapshot.connection.failed) "查看连接状态" else snapshot.connection.address) { connection() }
        row(R.drawable.ic_sync, "来电同步", snapshot.calls.substringBefore('\n').ifBlank { "正在读取…" }) { navigate("来电") }
        row(R.drawable.ic_sim_card, "SIM 卡", "查看卡槽、读取或填写本机号码") { navigate("SIM") }
        section("运行条件")
        row(R.drawable.ic_verified_user, "短信与 SIM 权限", "收件、SIM 识别与远程发送") { navigate("权限") }
        row(R.drawable.ic_battery_full, "后台运行", "电池优化与厂商设置") { navigate("后台") }
        section("关于")
        row(R.drawable.ic_info, "诊断与帮助", "查看设备信息与本机数据说明") { navigate("诊断") }
        text("SIMLink Gateway · ${BuildConfig.VERSION_NAME}", true)
    }
    fun diagnosticsPage() {
        title("诊断与帮助")
        row(R.drawable.ic_smartphone, "设备", "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}")
        row(R.drawable.ic_sync, "同步", snapshot.connection.overview)
        section("本机数据")
        text("本机记录保存在应用私有存储中，备份已关闭。卸载或清除存储会删除本地记录，服务端副本不受影响。", true)
        text("发送结果以系统回调为准，不自动重发实体短信。当前未请求送达报告。", true)
        if (BuildConfig.DEBUG) {
            section("开发调试")
            content.addView(action("本机测试发送") { navigate("发送") })
        }
    }
}
