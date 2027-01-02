package dev.simlink.gateway.recovery

import kotlin.math.abs

/** The SMSC clock describes sending. Inbox.DATE describes arrival at the phone. */
internal class Receipt(val subscription: Int, val sent: Long, val arrived: Long) {
    fun score(other: Receipt): Long? {
        if (subscription >= 0 && other.subscription >= 0 && subscription != other.subscription) return null
        val knownTime = sent > 0 && other.sent > 0
        val distance = if (knownTime) {
            // PDU timestamps are only precise to a second.
            abs(sent - other.sent).takeIf { it < 1000L }
        } else {
            // A few providers omit DATE_SENT. Old gateway rows only have the SMSC clock.
            val left = if (arrived > 0) arrived else sent
            val right = if (other.arrived > 0) other.arrived else other.sent
            if (left <= 0 || right <= 0) return null
            abs(left - right).takeIf { it <= 90_000L }
        } ?: return null
        return distance + (if (knownTime) 0L else 100_000L) +
            (if (subscription == other.subscription) 0L else 200_000L)
    }
}

internal class InboxRow(
    val id: Long,
    val address: String,
    val body: String,
    val subscription: Int,
    val receivedAt: Long,
    val sentAt: Long
) {
    val time get() = if (sentAt > 0) sentAt else receivedAt
    val clock get() = Receipt(subscription, sentAt, receivedAt)
    fun supported() = id > 0 && address.isNotBlank() && address.length <= 256 &&
        body.isNotBlank() && body.length <= 32768 && receivedAt > 0
}
