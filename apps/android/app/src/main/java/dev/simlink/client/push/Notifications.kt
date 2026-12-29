package dev.simlink.client.push

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import dev.simlink.client.MainActivity
import dev.simlink.client.R
import dev.simlink.client.data.*
import org.json.JSONArray
import org.json.JSONObject

internal data class Event(val session: String, val key: String, val reply: Boolean) {
    val kind get() = key.substringBefore(':')
    val sequence get() = key.substringAfter(':').toLongOrNull()
    companion object {
        fun parse(session: String?, key: String?, reply: Boolean): Event? {
            if (session.isNullOrEmpty() || key == null || !key.matches(Regex("((message|call):[1-9][0-9]{0,15}|test:[0-9a-f-]{36})"))) return null
            return Event(session, key, reply && key.startsWith("message:"))
        }
    }
}

internal class Notifications(private val context: Context) {
    private val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))

    fun show(session: String, key: String) {
        val event = Event.parse(session, key, false) ?: return
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        manager.createNotificationChannel(NotificationChannel("updates", "短信与来电", NotificationManager.IMPORTANCE_HIGH))
        fun open(reply: Boolean): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
                .setIdentifier("$session/$key/$reply")
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("session", session).putExtra("event", key).putExtra("reply", reply)
            val mode = if (reply) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE
            return PendingIntent.getActivity(context, 0, intent, mode or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val title = when (event.kind) {
            "message" -> "收到新短信"
            "call" -> "有一通未接来电"
            else -> "测试通知"
        }
        val notification = Notification.Builder(context, "updates")
            .setContentTitle(title).setContentText("打开 SIMLink 查看")
            .setSmallIcon(R.drawable.ic_alert).setColor(0xff0866e6.toInt())
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true).setContentIntent(open(false))
        if (event.kind == "message") {
            val input = RemoteInput.Builder("draft").setLabel("回复内容 · 将打开应用确认").build()
            notification.addAction(
                Notification.Action.Builder(null, "回复", open(true))
                    .setAuthenticationRequired(true).addRemoteInput(input).setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY).build()
            )
        }
        manager.notify(key, 1, notification.build())
    }

    fun close(key: String) = manager.cancel(key, 1)
    fun clear() = manager.cancelAll()
    fun reconcile(api: Api) {
        val keys = manager.activeNotifications.mapNotNull { it.tag }.filter { it.startsWith("call:") || it.startsWith("message:") }
        for (batch in keys.distinct().chunked(100)) {
            val dismiss = api.post("/push/notifications/status", JSONObject().put("tags", JSONArray(batch))).getJSONArray("dismiss")
            for (index in 0 until dismiss.length()) {
                val key = dismiss.getString(index)
                if (key in batch) close(key)
            }
        }
    }
}
