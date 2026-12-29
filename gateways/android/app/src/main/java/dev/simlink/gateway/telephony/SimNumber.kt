package dev.simlink.gateway.telephony

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager

fun normalizeSimNumber(raw: String?): String? = raw?.replace(Regex("[ ()-]"), "")?.takeIf { Regex("[+]?[0-9]{6,20}").matches(it) }

/** This is a user-visible suggestion only. Never include it in inventory or use it for routing. */
fun readSimNumber(context: Context, subscriptionId: Int): String? {
    if (context.checkSelfPermission(Manifest.permission.READ_PHONE_NUMBERS) != PackageManager.PERMISSION_GRANTED) {
        return null
    }
    return try {
        normalizeSimNumber(context.getSystemService(SubscriptionManager::class.java).getPhoneNumber(subscriptionId))
    } catch (_: Exception) {
        null
    }
}
