package dev.simlink.client.ui

import dev.simlink.client.data.Gateway
import dev.simlink.client.data.Line
import dev.simlink.client.data.Sim
import dev.simlink.client.data.Snapshot
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageLabelsTest {
    @Test
    fun groupOncePerLocalDateAcrossYearBoundary() {
        val today = LocalDate.of(2026, 1, 1)
        assertNull(dayHeading(today, today, today))
        assertEquals("今天", dayHeading(today, today.minusDays(1), today))
        assertEquals("昨天", dayHeading(today.minusDays(1), null, today))
        assertEquals("2025/12/30", dayHeading(today.minusDays(2), null, today))
        assertEquals("1月1日", dayHeading(today, null, today.plusDays(2)))
    }

    @Test
    fun separateSameNameSendersWithoutDuplicatingSlotOrGateway() {
        val gateway = Gateway("a", "卧室", 0L, true, "online")
        val first = Sim("1", Line("a", "k1"), "active", "工作", "", "运营商", 1, null)
        val second = first.copy(id = "2", line = Line("b", "k2"), slot = 2)
        val data = Snapshot(sims = listOf(first, second), devices = listOf(gateway, gateway.copy(id = "b", name = "书房")))
        assertEquals("工作 · 卡槽 1 · 卧室", data.senderLabel(first))
        assertEquals("工作 · 卡槽 2 · 书房", data.senderLabel(second))
        assertEquals("运营商 · 卡槽 1 · 卧室", data.senderLabel(first.copy(name = "")))
    }
}
