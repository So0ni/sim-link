package dev.simlink.client.push

import android.content.Context

@Suppress("UNUSED_PARAMETER")
internal object Messaging {
    fun configured(context: Context): Boolean = false
    fun token(): String = error("未配置 FCM")
    fun disable() = Unit
}
