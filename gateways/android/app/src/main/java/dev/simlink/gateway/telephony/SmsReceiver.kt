package dev.simlink.gateway.telephony

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SubscriptionManager
import dev.simlink.gateway.data.LocalIo
import dev.simlink.gateway.data.MessageStore
import dev.simlink.gateway.sync.SyncDiagnostics
import dev.simlink.gateway.sync.SyncScheduler
import java.security.MessageDigest

open class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)?.toList().orEmpty()
        if (messages.isEmpty()) return
        SyncDiagnostics.record(SyncDiagnostics.Phase.SMS_RECEIVED)
        // OEM broadcasts may omit subscription. Preserve unknown; never guess the default SIM.
        @Suppress("DEPRECATION")
        val subscription = intent.extras?.get(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX)
            ?: intent.extras?.get("subscription")
        val subId = (subscription as? Number)?.toInt() ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
        val observedAt = System.currentTimeMillis()
        val first = messages.first()
        val address = first.displayOriginatingAddress ?: "未知发件人"
        val body = messages.joinToString("") { it.displayMessageBody.orEmpty() }
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(subId.toString().toByteArray())
        messages.forEach { digest.update(it.pdu) }
        val id = digest.digest().joinToString("") { "%02x".format(it) }
        val pending = goAsync()
        LocalIo.executor.execute {
            try {
                val created = MessageStore.get(context).insert(id, address, body, subId, first.timestampMillis, false, observedAt = observedAt)
                SyncDiagnostics.record(if (created) SyncDiagnostics.Phase.SMS_STORED else SyncDiagnostics.Phase.SMS_DUPLICATE)
                runCatching { SyncScheduler.scheduleSms(context) }
                    .onFailure { SyncDiagnostics.record(SyncDiagnostics.Phase.SMS_SCHEDULE_REJECTED) }
            } finally {
                pending.finish()
            }
        }
    }
}

open class SentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("message_id") ?: return
        val index = intent.getIntExtra("part_index", -1)
        if (index < 0) return
        val result = resultCode
        val pending = goAsync()
        LocalIo.executor.execute {
            try {
                MessageStore.get(context).result(id, index, result)
                SyncScheduler.schedule(context)
            } finally {
                pending.finish()
            }
        }
    }
}
