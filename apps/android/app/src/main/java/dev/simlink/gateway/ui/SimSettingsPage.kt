package dev.simlink.gateway.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import dev.simlink.gateway.R
import dev.simlink.gateway.connection.Connection
import dev.simlink.gateway.connection.ConnectionStore
import dev.simlink.gateway.connection.NumberResult
import dev.simlink.gateway.connection.SimNumberSync
import dev.simlink.gateway.data.LocalIo
import dev.simlink.gateway.sync.NetworkIo
import dev.simlink.gateway.telephony.SimInventory
import dev.simlink.gateway.telephony.SimMapping
import dev.simlink.gateway.telephony.normalizeSimNumber
import dev.simlink.gateway.telephony.readSimNumber

class SimSettingsPage(
    private val activity: Activity,
    private val content: LinearLayout,
    private val style: GatewayStyle
) {
    private val app = activity.applicationContext
    private fun granted(permission: String) = activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    private fun visible() = !activity.isDestroyed && !activity.isFinishing && content.isAttachedToWindow
    private fun note(text: String) = style.label(text, 14f, style.muted)

    fun draw() {
        content.removeAllViews()
        content.addView(style.heading("SIM 卡"))
        val progress = note("正在检查卡槽…")
        content.addView(progress)
        LocalIo.executor.execute {
            val snapshot = runCatching { SimInventory(app).refresh() }.getOrNull()
            val connection = runCatching { ConnectionStore(app).current() }.getOrNull()
            val cards = snapshot?.sims.orEmpty().sortedBy { it.observation.slotIndex }
                .map { it to readSimNumber(app, it.observation.subscriptionId) }
            activity.runOnUiThread {
                if (!visible() || progress.parent != content) return@runOnUiThread
                content.removeView(progress)
                when {
                    snapshot?.status == "permission_required" -> {
                        content.addView(note("请先允许读取 SIM，以区分不同卡槽。"))
                        request("授权读取 SIM", Manifest.permission.READ_PHONE_STATE)
                    }
                    snapshot?.status != "available" -> content.addView(note("暂时无法读取卡槽，请稍后重试。"))
                    cards.isEmpty() -> content.addView(note("未识别到活动 SIM，请检查卡槽和系统中的 SIM 开关。"))
                    else -> {
                        content.addView(note("号码仅用于显示。请先核对，确认后才会保存到已配对的服务器。"))
                        val canRead = granted(Manifest.permission.READ_PHONE_NUMBERS)
                        cards.forEach { (mapping, number) -> card(mapping, connection, canRead, number.takeIf { canRead }) }
                        if (!canRead) {
                            content.addView(style.section("自动读取本机号码"))
                            content.addView(note("可选。运营商可能没有提供号码。跳过授权也能手动填写，不影响短信收发。"))
                            request("允许读取本机号码", Manifest.permission.READ_PHONE_NUMBERS)
                        }
                        if (connection?.enabled != true) {
                            content.addView(note("配对并开启同步后，可将号码保存到网页。"))
                        } else {
                            content.addView(note("已有号码可在网页的「设备」中修改。换卡后请重新核对。"))
                        }
                    }
                }
                content.addView(style.action("重新检查") { draw() })
            }
        }
    }

    private fun request(label: String, permission: String) {
        content.addView(style.action(label, primary = true) { activity.requestPermissions(arrayOf(permission), 10) })
        content.addView(
            style.action("打开应用权限设置") {
                activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)))
            }
        )
    }

    private fun card(mapping: SimMapping, connection: Connection?, canRead: Boolean, number: String?) {
        val sim = mapping.observation
        val title = "卡槽 ${sim.slotIndex + 1} · ${sim.carrier.ifBlank { "运营商未知" }}"
        val panel = style.panel()
        panel.addView(style.statusHeading(R.drawable.ic_sim_card, title))
        panel.addView(note("系统订阅 ${sim.subscriptionId}"))
        panel.addView(
            style.label(
                when {
                    number != null -> "系统号码  $number"
                    canRead -> "系统未提供可用号码"
                    else -> "尚未授权读取号码"
                }
            )
        )
        if (connection?.enabled == true) {
            val feedback = note("").apply {
                visibility = View.GONE
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            lateinit var action: android.widget.Button
            action = style.action(if (number == null) "手动填写号码" else "核对并保存号码", primary = number != null) {
                confirm(title, connection, number) { phone ->
                    action.isEnabled = false
                    feedback.visibility = View.VISIBLE
                    feedback.text = "正在保存…"
                    NetworkIo.executor.execute {
                        val result = SimNumberSync(app).confirm(connection, mapping, phone)
                        activity.runOnUiThread {
                            if (!visible() || !panel.isAttachedToWindow) return@runOnUiThread
                            action.isEnabled = result != NumberResult.SAVED
                            feedback.setTextColor(if (result == NumberResult.SAVED) style.success else style.warningText)
                            feedback.text = when (result) {
                                NumberResult.SAVED -> "已保存。可在网页的「设备」中查看。"
                                NumberResult.CHANGED -> "连接或卡片已变化，请重新检查。"
                                NumberResult.CONFLICT -> "卡片尚未同步或已有其他号码，请在网页「设备」中核对。"
                                NumberResult.UNSUPPORTED -> "服务器不支持此功能，请更新服务器或在网页填写。"
                                NumberResult.UNKNOWN -> "未能确认保存结果，请先在网页查看。"
                            }
                        }
                    }
                }
            }
            panel.addView(action)
            panel.addView(feedback)
        }
        content.addView(panel)
    }

    private fun confirm(title: String, connection: Connection, number: String?, submit: (String) -> Unit) {
        val field = style.decorateField(EditText(activity)).apply {
            hint = "输入本机号码"
            contentDescription = "本机号码"
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            inputType = InputType.TYPE_CLASS_PHONE
            setText(number.orEmpty())
        }
        val box = LinearLayout(activity).apply {
            setPadding(style.dp(24), style.dp(12), style.dp(24), 0)
            addView(field)
        }
        val dialog = AlertDialog.Builder(activity).setTitle(title)
            .setMessage("请核对本机号码。将保存到 ${connection.server}，不会覆盖已有的其他号码。")
            .setView(box).setNegativeButton("取消", null).setPositiveButton("确认保存", null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = normalizeSimNumber(field.text.toString())
            if (value == null) {
                field.error = "请输入 6 至 20 位数字，可带 + 区号"
                field.requestFocus()
            } else {
                dialog.dismiss()
                if (visible()) submit(value)
            }
        }
    }
}
