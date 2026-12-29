package dev.simlink.gateway.telephony

data class SimObservation(
    val subscriptionId: Int,
    val slotIndex: Int,
    val carrier: String,
    val carrierId: Int? = null
)

data class SimMapping(
    val key: String,
    val observation: SimObservation,
    val missingSince: Long? = null,
    val recoveryId: String? = null,
    val sendAfter: Long = 0
) {
    fun permitsCommand(createdAt: Long): Boolean = missingSince == null && recoveryId == null && createdAt > sendAfter
}

internal const val SIM_GRACE_MS = 120_000L
internal const val SIM_MAX_GAP_MS = 86_400_000L

/** Return persisted rows. Missing rows must never be published as available or used for delivery. */
fun reconcileSims(
    previous: List<SimMapping>,
    current: List<SimObservation>,
    now: Long,
    newKey: () -> String
): List<SimMapping> {
    val result = current.map { observation ->
        val old = previous.singleOrNull {
            val prior = it.observation
            (it.missingSince == null || now - it.missingSince in 0 until SIM_MAX_GAP_MS) &&
                prior.subscriptionId == observation.subscriptionId && prior.slotIndex == observation.slotIndex &&
                (prior.carrierId == null || observation.carrierId == null || prior.carrierId == observation.carrierId)
        }
        if (old == null) {
            SimMapping(newKey(), observation)
        } else {
            old.copy(
                // carrierName is localized, may be blank during registration and is not an identity.
                observation = observation.copy(carrierId = observation.carrierId ?: old.observation.carrierId),
                missingSince = null,
                recoveryId = if (old.missingSince != null) newKey() else old.recoveryId
            )
        }
    }
    val missing = previous.mapNotNull { row ->
        // A subscription or slot already taken by a different mapping is a replacement, not a gap.
        if (current.any { it.subscriptionId == row.observation.subscriptionId || it.slotIndex == row.observation.slotIndex }) {
            return@mapNotNull null
        }
        val since = row.missingSince
        when {
            since == null -> row.copy(missingSince = now)
            now - since in 0 until SIM_GRACE_MS -> row
            else -> null // a second confirmed absence outside the grace period retires the key
        }
    }
    return result + missing
}
