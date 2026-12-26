package dev.simlink.gateway

import dev.simlink.gateway.contract.CallStatusReport
import dev.simlink.gateway.contract.NumberConfirmation
import dev.simlink.gateway.telephony.SimMapping
import dev.simlink.gateway.telephony.SimObservation
import dev.simlink.gateway.telephony.SimSnapshot
import org.junit.Assert.*
import org.junit.Test

class ContractTest {
    @Test fun inventoryExcludesPhoneAndLocalRecoveryData() {
        val card = SimMapping("id", SimObservation(4, 0, "Test", 42), recoveryId = "local", sendAfter = 100)
        val item = SimSnapshot("available", listOf(card)).json().getJSONArray("sims").getJSONObject(0)
        assertEquals(setOf("key", "subscriptionId", "slotIndex", "carrier"), item.keys().asSequence().toSet())
        assertEquals(4, item.getInt("subscriptionId"))
        val number = NumberConfirmation(card.key, 4, 0, "+12025550101").json()
        assertEquals(setOf("key", "subscriptionId", "slotIndex", "phoneNumber"), number.keys().asSequence().toSet())
    }

    @Test fun unknownCheckTimeStaysExplicitlyNull() {
        val body = CallStatusReport(true, false, null, 0).json()
        assertTrue(body.has("checkedAt") && body.isNull("checkedAt"))
    }
}
