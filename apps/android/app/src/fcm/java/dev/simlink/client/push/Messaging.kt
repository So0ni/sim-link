package dev.simlink.client.push

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dev.simlink.client.data.Vault
import java.util.concurrent.TimeUnit

internal object Messaging {
    fun configured(context: Context) = FirebaseApp.getApps(context).isNotEmpty()
    fun token(): String = Tasks.await(FirebaseMessaging.getInstance().token, 12, TimeUnit.SECONDS)
    fun disable() {
        runCatching { FirebaseMessaging.getInstance().deleteToken() }
    }
}

class IncomingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        val account = runCatching { Vault(this).load() }.getOrNull() ?: return
        if (account.subscription == null || message.data["sessionId"] != account.session) return
        val key = message.data["eventKey"] ?: return
        val notifications = Notifications(this)
        if (message.data["action"] == "dismiss") {
            notifications.close(key)
        } else {
            notifications.show(account.session, key)
        }
    }

    // Tokens rotate independently. The foreground session also reconciles the latest token.
    override fun onNewToken(token: String) {
        Registration.invalidate()
    }
}
