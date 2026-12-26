package dev.simlink.gateway

import dev.simlink.gateway.telephony.*
import org.junit.Assert.*
import org.junit.Test

class SimMappingTest {
    private val first = SimObservation(1, 0, "Test", 22)
    private val one = SimMapping("one", first)
    private val two = SimMapping("two", SimObservation(2, 1, "Test"))
    private fun observe(previous: List<SimMapping>, current: List<SimObservation>, time: Long = 100) = reconcileSims(previous, current, time) { "new" }

    @Test fun carrierDisplayAndRegistrationDoNotRotateOrEraseKnownIdentity() {
        val legacy = one.copy(observation = first.copy(carrierId = null))
        assertEquals(one, observe(listOf(legacy), listOf(first)).single())
        val blank = observe(listOf(one), listOf(first.copy(carrier = "", carrierId = null))).single()
        assertEquals(one.copy(observation = first.copy(carrier = "")), blank)
        assertEquals("one", observe(listOf(blank), listOf(first.copy(carrier = "Localized"))).single().key)
    }

    @Test fun conflictingCarrierOrSubscriptionOrSlotAlwaysReplacesMapping() {
        val gap = observe(listOf(one), emptyList())
        for (changed in listOf(first.copy(subscriptionId = 2), first.copy(slotIndex = 1), first.copy(carrierId = 23))) {
            assertEquals("new", observe(gap, listOf(changed)).single().key)
        }
    }

    @Test fun repeatedAbsenceRetiresKeyEvenAcrossRestarts() {
        val gap = observe(listOf(one), emptyList())
        assertEquals(gap, observe(gap, emptyList(), 99 + SIM_GRACE_MS))
        val retired = observe(gap, emptyList(), 100 + SIM_GRACE_MS)
        assertTrue(retired.isEmpty())
        assertEquals("new", observe(retired, listOf(first)).single().key)
        assertEquals("new", observe(gap, listOf(first), 99).single().key)
        assertEquals("new", observe(gap, listOf(first), 100 + SIM_MAX_GAP_MS).single().key)
    }

    @Test fun transientLossDoesNotChangeOtherSimOrResumeOldCommands() {
        val gap = observe(listOf(one, two), listOf(two.observation))
        assertEquals(two, gap.first())
        assertFalse(gap.last().permitsCommand(101))
        val returned = observe(gap, listOf(first, two.observation), 200).first()
        assertEquals("one", returned.key)
        assertNotNull(returned.recoveryId)
        assertFalse(returned.permitsCommand(201))
        assertEquals(returned, observe(listOf(returned), listOf(first), 300).single())
        val acknowledged = returned.copy(recoveryId = null, sendAfter = 500)
        assertFalse(acknowledged.permitsCommand(499))
        assertFalse(acknowledged.permitsCommand(500))
        assertTrue(acknowledged.permitsCommand(501))
    }

    @Test fun listOrderDoesNotChangeDualSimIdentities() {
        assertEquals(listOf(two, one), observe(listOf(one, two), listOf(two.observation, first)))
    }

    @Test fun invalidPhoneCandidatesStayEmpty() {
        assertEquals("+12025550100", normalizeSimNumber(" +1 (202) 555-0100 "))
        assertEquals("01234567", normalizeSimNumber("0123 4567"))
        for (value in listOf(null, "", "unknown", "12345", "123456;99", "*123456#", "12+3456", "123456789012345678901")) {
            assertNull(normalizeSimNumber(value))
        }
    }
}
