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

internal class TestMessagePage(
    activity: Activity,
    content: LinearLayout,
    gatewayStyle: GatewayStyle,
    navigate: (String) -> Unit,
    private val draft: TestDraft,
    private val dispatch: (String, String, Int, Int) -> Unit
) : GatewayPage(activity, content, gatewayStyle, navigate) {
    private fun permissionRow(name: String, permission: String, explanation: String) {
        text("$name · ${if (granted(permission)) "已授予" else "未授予"}")
        text(explanation, true)
        if (!granted(permission)) content.addView(action("授权$name") { activity.requestPermissions(arrayOf(permission), 10) })
    }
    fun draw() {
        title("发送测试短信")
        text("将通过实体 SIM 发送，可能产生运营商费用。只向你自己的测试号码发送。", true)
        permissionRow("发送短信", Manifest.permission.SEND_SMS, "本机测试会真实发送；远程发送需在权限页单独启用。")
        val availableSims = readSims()
        text("发送 SIM")
        val spinner = Spinner(activity).apply {
            minimumHeight = dp(48)
            contentDescription = "选择发送 SIM"
        }
        val labels = listOf("请选择 SIM") + availableSims.map { "卡槽 ${it.simSlotIndex + 1} · ${it.displayName} · 订阅 ${it.subscriptionId}" }
        spinner.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, labels)
        val previous = availableSims.indexOfFirst { it.subscriptionId == draft.sub && it.simSlotIndex == draft.slot }
        if (previous < 0) {
            draft.sub = -1
            draft.slot = -1
        }
        spinner.setSelection(previous + 1)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {
                draft.sub = -1
                draft.slot = -1
            }
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                draft.sub = availableSims.getOrNull(position - 1)?.subscriptionId ?: -1
                draft.slot = availableSims.getOrNull(position - 1)?.simSlotIndex ?: -1
            }
        }
        content.addView(spinner)
        if (availableSims.isEmpty()) text("请先在运行页授予读取 SIM 权限，并检查 SIM。", true)
        val address = gatewayStyle.decorateField(EditText(activity)).apply {
            tag = "address"
            hint = "+65 8123 4567"
            contentDescription = "收件号码（含国家区号）"
            inputType = InputType.TYPE_CLASS_PHONE
            minHeight = dp(48)
            setText(draft.address)
        }
        text("收件号码（含国家区号）")
        content.addView(address)
        val body = gatewayStyle.decorateField(EditText(activity)).apply {
            tag = "body"
            hint = "输入测试短信"
            contentDescription = "短信正文"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4
            gravity = Gravity.TOP
            setText(draft.body)
        }
        text("短信正文")
        content.addView(body)
        content.addView(
            action("使用所选 SIM 发送", true) {
                draft.address = address.text.toString()
                draft.body = body.text.toString()
                val number = normalizedRecipient(draft.address)
                when {
                    number == null -> {
                        address.error = "请输入带国家区号的完整号码"
                        address.requestFocus()
                    }
                    draft.body.isBlank() -> {
                        body.error = "请输入短信正文"
                        body.requestFocus()
                    }
                    draft.sub < 0 -> Toast.makeText(activity, "请先选择发送 SIM", Toast.LENGTH_LONG).show()
                    !granted(Manifest.permission.SEND_SMS) -> Toast.makeText(activity, "请先授予发送权限", Toast.LENGTH_LONG).show()
                    else -> dispatch(number, draft.body, draft.sub, draft.slot)
                }
            }
        )
        content.addView(action("返回短信") { navigate("短信") })
    }
}
