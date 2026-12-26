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

internal open class GatewayPage(
    protected val activity: Activity,
    protected val content: LinearLayout,
    protected val gatewayStyle: GatewayStyle,
    protected val navigate: (String) -> Unit
) {
    protected val blue get() = gatewayStyle.blue
    protected val ink get() = gatewayStyle.ink
    protected val muted get() = gatewayStyle.muted
    protected fun granted(permission: String) = activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    protected fun dp(n: Int) = gatewayStyle.dp(n)
    protected fun label(text: String, size: Float = 16f, color: Int = ink) = gatewayStyle.label(text, size, color)
    protected fun action(title: String, primary: Boolean = false, block: () -> Unit) = gatewayStyle.action(title, primary, block = block)
    protected fun title(text: String) {
        content.addView(gatewayStyle.heading(text))
    }
    protected fun text(value: String, mutedText: Boolean = false) {
        content.addView(label(value, if (mutedText) 14f else 16f, if (mutedText) muted else ink))
    }
    protected fun section(name: String) {
        content.addView(gatewayStyle.section(name))
    }
    protected fun row(icon: Int, title: String, detail: String, block: (() -> Unit)? = null) {
        content.addView(gatewayStyle.row(icon, title, detail, block))
        content.addView(gatewayStyle.divider())
    }
    protected fun connection() {
        activity.startActivity(Intent(activity, ConnectionActivity::class.java))
    }
    protected fun readSims(): List<SubscriptionInfo> = if (!granted(Manifest.permission.READ_PHONE_STATE)) {
        emptyList()
    } else {
        try {
            activity.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList.orEmpty().sortedBy { it.simSlotIndex }
        } catch (_: SecurityException) {
            emptyList()
        }
    }
}
