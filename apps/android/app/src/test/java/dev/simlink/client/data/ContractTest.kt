package dev.simlink.client.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContractTest {
    @Test
    fun clientKeepsOriginalMappingAndUnknownResults() {
        val stream = checkNotNull(javaClass.getResourceAsStream("/mobile.json"))
        val fixture = JSONObject(stream.bufferedReader().use { it.readText() })
        val messages = fixture.getJSONArray("messages").rows(::Message)
        val commands = fixture.getJSONArray("commands").rows(::Command)
        val sims = fixture.getJSONArray("sims").rows(::Sim)
        val device = Gateway(fixture.getJSONArray("devices").getJSONObject(0))
        val call = Call(fixture.getJSONArray("calls").getJSONObject(0))
        assertTrue(device.sending)
        assertEquals(3, Snapshot(messages = messages, commands = commands).conversations.size)
        assertEquals(messages.first().key, commands.single().key)
        assertEquals("unknown", commands.single().state)
        assertEquals(listOf(-1, null), commands.single().parts)
        assertEquals(sims.first().id, sims.last().target)
        assertFalse(sims.last().active)
        assertTrue(messages[1].reading.isRead)
        assertEquals(3, messages.last().key.line.legacy)
        assertNull(call.number)
        assertFalse(call.viewed)
    }
}
