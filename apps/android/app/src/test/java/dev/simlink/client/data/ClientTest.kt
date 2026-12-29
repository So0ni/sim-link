package dev.simlink.client.data

import dev.simlink.client.push.Event
import dev.simlink.client.push.Registration
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ClientTest {
    private val fixture: JSONObject
        get() = JSONObject(checkNotNull(javaClass.getResourceAsStream("/mobile.json")).bufferedReader().use { it.readText() })

    private val command get() = fixture.getJSONArray("commands").getJSONObject(0)
    private fun attempt() = Attempt(command.getString("simId"), command.getString("recipient"), command.getString("body"), command.getString("requestId"))
    private class Fake(private val handler: (String, String, JSONObject?) -> JSONObject) : Api {
        override fun request(path: String, method: String, payload: JSONObject?) = handler(path, method, payload)
    }

    @Test
    fun acceptsOnlyBareHttpsOrigins() {
        assertEquals("https://sim.test", origin(" https://SIM.test:443/ "))
        for (url in listOf("http://example.test", "https://admin:pass@sim.test", "https://example.test/path", "https://sim.test/?token=1", "https://sim.test/#/inbox")) {
            assertThrows(Notice::class.java) { origin(url) }
        }
    }

    @Test
    fun explicitInternationalNumbersOnly() {
        assertEquals("+12025550108", recipient("+1 (202) 555-0108"))
        for (target in listOf("12025550108", "Service", "*123#", "+01", "+1234567890123456")) assertNull(recipient(target))
        assertNull(dialable("123#"))
        assertNull(dialable(null))
        assertThrows(IllegalArgumentException::class.java) { Attempt("sim", "+12025550108", " ") }
        assertThrows(IllegalArgumentException::class.java) { Attempt("sim", "+12025550108", "x".repeat(1601)) }
    }

    @Test
    fun lostAckRestoresOriginalKeyAndDoesNotPostAgain() {
        var saved: Attempt? = null
        val first = Sender(
            Fake { path, method, body ->
                assertEquals("/commands", path)
                assertEquals("POST", method)
                assertEquals(saved!!.id, body!!.getString("requestId"))
                throw IOException("lost")
            }
        ) { saved = it }
        assertThrows(IOException::class.java) { first.submit(attempt(), false) }
        val persisted = Account("https://sim.test", "fixture", "id", pending = saved)
        val restored = Account(JSONObject(persisted.json().toString())).pending!!
        assertEquals(saved!!.payload().toString(), restored.payload().toString())
        val retry = Sender(
            Fake { path, method, payload ->
                assertEquals("/commands/request/${restored.id}", path)
                assertEquals("GET", method)
                assertNull(payload)
                command
            }
        ) { saved = it }
        assertEquals("unknown", retry.submit(restored, true).state)
        assertNull(saved)
    }

    @Test
    fun retryOnlyOnExplicitNotFoundWithUnchangedPayload() {
        val original = attempt()
        var pending: Attempt? = original
        for (code in listOf(403, 429, 500)) {
            val sender = Sender(
                Fake { _, method, _ ->
                    assertEquals("GET", method)
                    throw Status(code)
                }
            ) { pending = it }
            assertThrows(Status::class.java) { sender.submit(original, true) }
            assertSame(original, pending)
        }
        var posted = 0
        val sender = Sender(
            Fake { _, method, body ->
                if (method == "GET") throw Status(404)
                posted++
                assertEquals(original.payload().toString(), body!!.toString())
                command
            }
        ) { pending = it }
        sender.submit(original, true)
        assertEquals(1, posted)
        assertNull(pending)
    }

    @Test
    fun mismatchedServerCommandNeverClearsPending() {
        var pending: Attempt? = null
        val sender = Sender(Fake { _, _, _ -> command.put("requestId", "wrong") }) { pending = it }
        val original = attempt()
        assertThrows(IllegalStateException::class.java) { sender.submit(original, false) }
        assertSame(original, pending)
    }

    @Test
    fun historyAssociationDoesNotChangeReplyTarget() {
        val data = Snapshot(
            sims = fixture.getJSONArray("sims").rows(::Sim),
            devices = fixture.getJSONArray("devices").rows(::Gateway)
        )
        val active = data.sims.first()
        val historical = data.sims.last()
        assertTrue(data.canSend(active))
        assertFalse(data.canSend(historical))
        assertTrue(data.matches(historical.line, active.id))
        assertEquals(historical, data.sim(historical.line))
        assertNull(data.sim(active.line.copy(device = "other")))
        assertNull(data.sim(Line(active.line.device, null, 2)))
        assertFalse(data.copy(sendAvailable = false).canSend(active))
    }

    @Test
    fun olderReadingPageNeverRollsBackAnAcknowledgedChange() {
        val initial = fixture.getJSONArray("messages").getJSONObject(0)
        val state = Reading(initial).request().put("readVersion", 4).put("isRead", true)
        var refreshed = false
        val repo = Repository(
            Fake { path, method, body ->
                when (path.substringBefore('?')) {
                    "/messages" -> {
                        assertEquals(if (refreshed) "/messages?after=1" else "/messages?after=0", path)
                        JSONObject().put("messages", JSONArray().put(initial)).put("nextCursor", "1")
                    }
                    "/messages/reading" -> if (method == "PATCH") {
                        assertTrue(body!!.getBoolean("isRead"))
                        assertEquals(0, body.getJSONArray("messages").getJSONObject(0).getInt("readVersion"))
                        JSONObject().put("states", JSONArray().put(state)).put("conflicts", JSONArray())
                    } else {
                        val rows = JSONArray()
                        if (refreshed) rows.put(Reading(initial).request().put("readVersion", 2).put("isRead", false))
                        JSONObject().put("nextCursor", "0").put("states", rows)
                    }
                    "/commands", "/calls" -> throw Status(404)
                    else -> fixture
                }
            }
        )
        repo.sync()
        repo.mark(repo.snapshot().messages.map { it.reading }, true)
        refreshed = true
        repo.sync()
        assertEquals(Reading(state), repo.snapshot().messages.single().reading)
        assertFalse(repo.snapshot().callsAvailable)
        assertFalse(repo.snapshot().sendAvailable)
    }

    @Test
    fun notificationEventsUseDistinctKindsAndStableIds() {
        assertNull(Event.parse(null, "message:1", true))
        for (key in listOf("message:0", "call:-1", "message:1?after", "other:2")) assertNull(Event.parse("session", key, true))
        assertTrue(Event.parse("session", "message:12", true)!!.reply)
        assertFalse(Event.parse("session", "call:12", true)!!.reply)
        val repo = Repository(
            Fake { path, _, _ ->
                assertEquals("/messages?after=7", path)
                fixture
            }
        )
        assertThrows(Notice::class.java) { repo.locate("message", 8) }
        assertTrue(repo.snapshot().messages.isEmpty())
    }

    @Test
    fun largeReadsAreDeduplicatedAndSplit() {
        val batches = mutableListOf<Int>()
        val repo = Repository(
            Fake { _, _, payload ->
                batches.add(payload!!.getJSONArray("messages").length())
                JSONObject().put("states", JSONArray()).put("conflicts", JSONArray())
            }
        )
        val list = (1L..206L).map { Reading(it, false, 0) }
        repo.mark(list + list, true)
        assertEquals(listOf(100, 100, 6), batches)
    }

    @Test
    fun conflictRejectsTheSubmissionButNeverIssuesASecondPost() {
        val request = attempt()
        var pending: Attempt? = null
        var posts = 0
        val sender = Sender(
            Fake { _, method, _ ->
                if (method == "POST") {
                    posts++
                    throw Status(409, reason = "idempotency_conflict")
                }
                command.put("simId", "another-sim")
            }
        ) { pending = it }
        assertThrows(RequestConflict::class.java) { sender.submit(request, false) }
        assertNull(pending)
        pending = request
        assertThrows(RequestConflict::class.java) { sender.submit(request, true) }
        assertNull(pending)
        assertEquals(1, posts)
    }

    @Test
    fun unknownConflictDoesNotMasqueradeAsDefinitiveRejection() {
        val original = attempt()
        var pending: Attempt? = null
        for (reason in listOf("sim_unavailable", "send_not_enabled", null)) {
            val sender = Sender(Fake { _, _, _ -> throw Status(409, reason = reason) }) { pending = it }
            assertThrows(Status::class.java) { sender.submit(original, false) }
            assertSame(if (reason == null) original else null, pending)
        }
    }

    @Test
    fun loginAdoptsOneSessionAndCleansUpOnlyNewlyIssuedCookies() {
        val paths = mutableListOf<String>()
        var failAt = ""
        val api = Fake { path, _, _ ->
            paths.add(path)
            if (failAt == path) throw IOException("unavailable")
            JSONObject().put("id", "fresh")
        }
        val login = "/auth/login"
        val session = "/auth/session"
        val logout = "/auth/logout"
        assertEquals("fresh", api.login("fixture") { it })
        assertEquals(listOf(login, session), paths)
        for (failure in listOf(login, session, "keystore")) {
            paths.clear()
            failAt = failure
            assertThrows(IOException::class.java) {
                api.login("fixture") { throw IOException("keystore") }
            }
            assertEquals(if (failure == login) listOf(login) else listOf(login, session, logout), paths)
        }
    }

    @Test
    fun partialConflictStillDismissesOnlyConfirmedReadNotifications() {
        val confirmed = mutableListOf<Long>()
        val rows = listOf(Reading(1, false, 1), Reading(2, false, 1))
        val repo = Repository(
            Fake { _, _, _ ->
                val states = rows.map { it.request().put("isRead", it.sequence == 1L).put("readVersion", 2) }
                JSONObject().put("states", JSONArray(states)).put("conflicts", JSONArray().put(2))
            }
        )
        assertThrows(Notice::class.java) { repo.mark(rows, true) { confirmed.add(it) } }
        assertEquals(listOf(1L), confirmed)
    }

    @Test
    fun tokenRotationDoesNotTrustUnpersistedRegistration() {
        var posts = 0
        val api = Fake { path, _, _ ->
            when (path) {
                "/push/native" -> JSONObject().put("fcm", true)
                "/push/native/register" -> {
                    posts++
                    JSONObject().put("id", "new-id")
                }
                else -> error("Unexpected request")
            }
        }
        Registration.invalidate()
        for (old in listOf("old-id", "old-id", "new-id")) {
            assertEquals("new-id", Registration.ensure(api, "session", old) { "token" })
        }
        assertEquals(2, posts)
        Registration.invalidate()
    }
}
