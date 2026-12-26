package dev.simlink.gateway.connection

import android.content.Context
import dev.simlink.gateway.BuildConfig
import dev.simlink.gateway.contract.NumberConfirmation
import dev.simlink.gateway.telephony.SimInventory
import dev.simlink.gateway.telephony.SimMapping

enum class NumberResult { SAVED, CHANGED, CONFLICT, UNSUPPORTED, UNKNOWN }

/** A single explicit confirmation. Never enqueue numbers for background retries or a new pairing. */
internal class SimNumberSync(private val context: Context) {
    fun confirm(expected: Connection, mapping: SimMapping, phone: String): NumberResult {
        return try {
            val current = SimInventory(context).refresh().sims.singleOrNull { it.key == mapping.key }
            val binding = ConnectionStore(context).current()
            if (current == null || current.recoveryId != mapping.recoveryId ||
                current.sendAfter != mapping.sendAfter ||
                current.observation.subscriptionId != mapping.observation.subscriptionId ||
                current.observation.slotIndex != mapping.observation.slotIndex ||
                binding == null || !binding.enabled || binding.generation != expected.generation ||
                binding.server != expected.server || binding.deviceId != expected.deviceId
            ) {
                return NumberResult.CHANGED
            }
            val body = NumberConfirmation(current.key, current.observation.subscriptionId, current.observation.slotIndex, phone).json()
            GatewayApi(binding.server, allowHttp = BuildConfig.DEBUG).confirmNumber(body, binding.token())
            NumberResult.SAVED
        } catch (error: ApiFailure) {
            when (error.status) {
                409 -> NumberResult.CONFLICT
                404 -> NumberResult.UNSUPPORTED
                401 -> NumberResult.CHANGED
                else -> NumberResult.UNKNOWN
            }
        } catch (_: Exception) {
            NumberResult.UNKNOWN
        }
    }
}
