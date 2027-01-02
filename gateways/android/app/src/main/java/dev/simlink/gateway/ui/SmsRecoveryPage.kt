package dev.simlink.gateway.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import dev.simlink.gateway.R
import dev.simlink.gateway.recovery.RecoveryPreview
import dev.simlink.gateway.recovery.RecoveryStatus
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal class SmsRecoveryPage(
    activity: Activity,
    content: LinearLayout,
    gatewayStyle: GatewayStyle,
    navigate: (String) -> Unit,
    private val model: SmsRecoveryModel,
    private val requestRead: () -> Unit
) : GatewayPage(activity, content, gatewayStyle, navigate) {
    private val screen = checkNotNull(model.changes.value)
    private val permission = granted(Manifest.permission.READ_SMS)

    fun draw() {
        title("短信补漏")
        val status = screen.status
        if (status == null) {
            text(screen.error ?: "正在读取…", true)
            if (screen.error != null) content.addView(action("重试") { model.refresh() })
            return
        }
        if (status.generation == null) {
            text("尚未配对", true)
            content.addView(action("连接服务器", true) { connection() })
            return
        }
        text(status.server, true)
        if (!permission) {
            val panel = gatewayStyle.panel(gatewayStyle.selected)
            panel.addView(gatewayStyle.statusHeading(R.drawable.ic_verified_user, "需要读取短信权限"))
            panel.addView(label(if (status.enabled) "授权后自动补传漏收的新短信。" else "授权后可检查系统收件箱。", 14f, muted))
            panel.addView(action("允许读取短信", true) { requestRead() })
            content.addView(panel)
            row(R.drawable.ic_settings, "打开权限设置", "") {
                activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)))
            }
        }
        if (permission || status.enabled) autoSection(status)
        if (!status.active) {
            row(R.drawable.ic_dns, "同步已暂停", "检查服务器连接") { connection() }
        }
        if (status.active && permission) manualSection()
        screen.error?.let {
            content.addView(label(it, 14f, gatewayStyle.danger).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE })
        }
    }

    private fun autoSection(status: RecoveryStatus) {
        val enabled = permission && status.enabled
        val checked = if (status.checkedAt > 0) "上次检查 ${time(status.checkedAt)}" else "尚未检查"
        val panel = gatewayStyle.panel()
        if (permission) {
            panel.addView(
                gatewayStyle.toggle("自动补漏", enabled, screen.busy == null && (status.active || enabled)) {
                    if (enabled) {
                        model.toggle(status, false)
                    } else {
                        AlertDialog.Builder(activity).setTitle("开启自动补漏？")
                            .setMessage("从现在起，自动检查系统收件箱，将漏收的新短信和发件人号码上传至\n${status.server}")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("开启") { _, _ -> model.toggle(status, true) }.show()
                    }
                }
            )
        } else {
            panel.addView(action("关闭自动补漏") { model.toggle(status, false) }.apply { isEnabled = screen.busy == null })
        }
        if (enabled || status.checkedAt > 0) panel.addView(label(checked, 14f, muted))
        if (enabled && status.notice.isNotBlank()) panel.addView(label(status.notice, 14f, muted))
        content.addView(panel)
    }

    private fun manualSection() {
        section("手动补漏")
        val filter = gatewayStyle.filter(listOf("24 小时", "7 天", "自定义"), screen.range) { model.select(it) }
        if (screen.busy != null) repeat(filter.childCount) { filter.getChildAt(it).isEnabled = false }
        content.addView(filter)
        if (screen.range == "自定义") {
            val dates = LinearLayout(activity)
            dates.addView(dateField("开始日期", screen.first, true), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
            dates.addView(dateField("结束日期", screen.last, false), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
            content.addView(dates)
        }
        if (screen.busy != null) {
            content.addView(action(screen.busy) {}.apply { isEnabled = false })
            return
        }
        val preview = screen.preview
        val result = screen.result
        if (preview != null || result != null) {
            val panel = gatewayStyle.panel(gatewayStyle.selected)
            panel.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            when {
                preview != null -> {
                    panel.addView(gatewayStyle.statusHeading(R.drawable.ic_mail, "待补入 ${preview.missing} 条"))
                    panel.addView(label("共 ${preview.total} 条 · 已有 ${preview.existing} 条 · 跳过 ${preview.skipped} 条", 14f, muted))
                    if (preview.missing > 0) panel.addView(action("补入 ${preview.missing} 条", true) { confirm(preview) })
                }
                result != null -> {
                    panel.addView(gatewayStyle.statusHeading(R.drawable.ic_mail, "已补入 ${result.added} 条"))
                    panel.addView(label("已有 ${result.existing} 条 · 跳过 ${result.skipped} 条", 14f, muted))
                    if (result.added > 0) panel.addView(label("已加入同步队列", 14f, muted))
                }
            }
            content.addView(panel)
        }
        content.addView(action("预览补漏", preview == null && result == null) { model.preview() })
    }

    private fun confirm(preview: RecoveryPreview) {
        AlertDialog.Builder(activity).setTitle("补入 ${preview.missing} 条短信？")
            .setMessage(
                "${time(preview.start)} 至 ${time(preview.end)}\n${preview.server}\n\n" +
                    "将上传发件人号码和短信正文，可能包含配对前的私密短信。上传后无法撤回。旧版服务器可能推送近 1 小时的短信。"
            )
            .setNegativeButton("取消", null)
            .setPositiveButton("确认补入") { _, _ -> model.apply(preview) }.show()
    }

    private fun dateField(title: String, day: LocalDate, start: Boolean) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val caption = label(title, 14f, muted)
        addView(caption)
        val picker = action(day.toString()) { chooseDate(start) }
        picker.isEnabled = screen.busy == null
        picker.contentDescription = "$title $day"
        picker.textSize = 14f
        picker.setPadding(dp(4), dp(8), dp(4), dp(8))
        addView(picker, LinearLayout.LayoutParams(-1, -2))
    }

    private fun chooseDate(start: Boolean) {
        if (screen.busy != null) return
        val selected = if (start) screen.first else screen.last
        val picker = DatePickerDialog(activity, { _, year, month, day ->
            val date = LocalDate.of(year, month + 1, day)
            val first = if (start) date else screen.first
            val last = if (start) screen.last.coerceIn(first, first.plusDays(30)) else date
            model.select("自定义", first, last)
        }, selected.year, selected.monthValue - 1, selected.dayOfMonth)
        val zone = ZoneId.systemDefault()
        if (!start) picker.datePicker.minDate = screen.first.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = if (start) LocalDate.now() else minOf(screen.first.plusDays(30), LocalDate.now())
        picker.datePicker.maxDate = end.atStartOfDay(zone).toInstant().toEpochMilli()
        picker.show()
    }

    private fun time(value: Long) = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(value))
}
