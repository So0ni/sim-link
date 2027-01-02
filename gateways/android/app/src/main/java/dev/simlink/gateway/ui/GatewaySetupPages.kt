package dev.simlink.gateway.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Toast
import dev.simlink.gateway.R
import dev.simlink.gateway.commands.RemoteSendSettings
import dev.simlink.gateway.connection.Connection
import dev.simlink.gateway.connection.ConnectionStore
import dev.simlink.gateway.data.LocalIo
import dev.simlink.gateway.sync.SyncScheduler

internal class GatewaySetupPages(
    activity: Activity,
    content: LinearLayout,
    gatewayStyle: GatewayStyle,
    navigate: (String) -> Unit
) : GatewayPage(activity, content, gatewayStyle, navigate) {
    private fun permissionRow(name: String, permission: String, primary: Boolean = false) {
        val allowed = granted(permission)
        val line = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            addView(gatewayStyle.label(name, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            if (allowed) {
                addView(label("已授权", 14f, gatewayStyle.success))
            } else {
                val button = action("授权", primary) { activity.requestPermissions(arrayOf(permission), 10) }
                button.contentDescription = "授权$name"
                addView(button, LinearLayout.LayoutParams(-2, -2))
            }
        }
        content.addView(line)
        content.addView(gatewayStyle.divider())
    }

    private fun openSettings() {
        activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)))
    }

    fun permissionsPage() {
        title("短信与 SIM 权限")
        section("收件")
        permissionRow("接收短信", Manifest.permission.RECEIVE_SMS, true)
        permissionRow("读取 SIM", Manifest.permission.READ_PHONE_STATE, granted(Manifest.permission.RECEIVE_SMS))
        row(R.drawable.ic_mail, "短信补漏", if (granted(Manifest.permission.READ_SMS)) "已授权读取短信" else "未授权读取短信") { navigate("短信补漏") }
        section("远程发送")
        permissionRow("发送短信", Manifest.permission.SEND_SMS)
        val remote = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        content.addView(remote)
        loadRemote(remote)
        section("系统设置")
        row(R.drawable.ic_settings, "应用权限", "") { openSettings() }
    }

    private fun visible() = content.isAttachedToWindow && !activity.isDestroyed && !activity.isFinishing

    private fun loadRemote(panel: LinearLayout) {
        val app = activity.applicationContext
        LocalIo.executor.execute {
            val state = runCatching { ConnectionStore(app).current() to RemoteSendSettings(app).optedIn() }
            activity.runOnUiThread {
                if (!visible()) return@runOnUiThread
                panel.removeAllViews()
                val (current, enabled) = state.getOrElse {
                    panel.addView(action("重新读取") { loadRemote(panel) })
                    return@runOnUiThread
                }
                if (current == null) {
                    panel.addView(action("连接服务器") { connection() })
                    return@runOnUiThread
                }
                val ready = granted(Manifest.permission.SEND_SMS) && granted(Manifest.permission.READ_PHONE_STATE)
                panel.addView(
                    gatewayStyle.toggle("允许远程发送", enabled, enabled || ready) {
                        if (enabled) {
                            saveRemote(panel, current, false)
                        } else {
                            AlertDialog.Builder(activity).setTitle("允许远程发送短信？")
                                .setMessage("${current.server}\n\n服务器可通过本机 SIM 发送短信，可能产生运营商费用。超过 1 小时未领取的任务会取消。")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("允许发送") { _, _ -> saveRemote(panel, current, true) }.show()
                        }
                    }
                )
                if (!ready) panel.addView(label("需要发送短信和读取 SIM 权限", 14f, muted))
            }
        }
    }

    private fun saveRemote(panel: LinearLayout, current: Connection, enable: Boolean) {
        if (!visible()) return
        panel.getChildAt(0).isEnabled = false
        val app = activity.applicationContext
        LocalIo.executor.execute {
            val result = runCatching {
                val paired = ConnectionStore(app).current()
                check(paired?.generation == current.generation && paired.server == current.server)
                RemoteSendSettings(app).setEnabled(enable)
                SyncScheduler.schedule(app)
            }
            activity.runOnUiThread {
                if (visible()) {
                    if (result.isFailure) Toast.makeText(activity, "未能保存，请检查连接", Toast.LENGTH_SHORT).show()
                    loadRemote(panel)
                }
            }
        }
    }

    fun backgroundPage() {
        title("后台运行")
        val unrestricted = activity.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(activity.packageName)
        row(R.drawable.ic_battery_full, "电池优化", if (unrestricted) "已豁免" else "未豁免") {
            activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
        row(R.drawable.ic_settings, "应用设置", "自启动与后台耗电限制") { openSettings() }
        text("重启后请解锁一次。强行停止应用会中断同步。", true)
    }
}
