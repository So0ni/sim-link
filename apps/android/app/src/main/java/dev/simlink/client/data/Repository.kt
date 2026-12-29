package dev.simlink.client.data

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

// All access on the account's serial executor. Each API cursor advances independently.
internal class Repository(private val api: Api) {
    private val messages = linkedMapOf<Long, Message>()
    private val calls = mutableMapOf<Long, Call>()
    private var messageCursor = "0"
    private var readingCursor = "0"
    private var before: String? = null
    private var firstCalls = true
    private var data = Snapshot()

    fun snapshot(): Snapshot = data.copy(messages = messages.values.toList(), calls = calls.values.sortedByDescending { it.at }, moreCalls = before != null)

    private fun merge(message: Message) {
        val id = message.reading.sequence
        if ((messages[id]?.reading?.version ?: -1) <= message.reading.version) messages[id] = message
    }

    private fun reading(state: Reading) {
        val message = messages[state.sequence] ?: return
        merge(message.copy(reading = state))
    }

    private fun page(path: String, initial: String, field: String, consume: (JSONObject) -> Unit): String {
        var cursor = initial
        for (i in 1..20) {
            val page = api.request("$path?after=$cursor")
            val array = page.getJSONArray(field)
            for (j in 0 until array.length()) consume(array.getJSONObject(j))
            cursor = page.getString("nextCursor")
            if (array.length() < 100) break
        }
        return cursor
    }

    fun sync() {
        messageCursor = page("/messages", messageCursor, "messages") { merge(Message(it)) }
        readingCursor = page("/messages/reading", readingCursor, "states") { reading(Reading(it)) }
        val devices = api.request("/devices").getJSONArray("devices").rows(::Gateway)
        val sims = api.request("/sims").getJSONArray("sims").rows(::Sim)
        val commands = api.optional("/commands")?.getJSONArray("commands")?.rows(::Command)
        data = data.copy(sims = sims, devices = devices, commands = commands.orEmpty(), sendAvailable = commands != null)
        calls(false)
    }

    fun recoverable() {
        val devices = api.optional("/devices/recoverable")?.getJSONArray("devices")?.rows(::Gateway)
        data = data.copy(recoverable = devices.orEmpty())
    }

    fun mark(rows: List<Reading>, read: Boolean, confirmedRead: (Long) -> Unit = {}) {
        for (batch in rows.distinctBy { it.sequence }.chunked(100)) {
            val result = api.patch("/messages/reading", JSONObject().put("messages", JSONArray(batch.map { it.request() })).put("isRead", read))
            for (state in result.getJSONArray("states").rows(::Reading)) {
                reading(state)
                if (state.isRead && batch.any { it.sequence == state.sequence }) confirmedRead(state.sequence)
            }
            if (result.getJSONArray("conflicts").length() > 0) throw Notice("其他设备已修改阅读状态，已保留最新结果")
        }
    }

    private fun calls(more: Boolean) {
        val result = api.optional(if (more) "/calls?before=${before ?: return}" else "/calls")
        data = data.copy(callsAvailable = result != null)
        if (result == null) return
        val rows = result.getJSONArray("calls").rows(::Call)
        val gap = !firstCalls && !more && rows.isNotEmpty() && rows.none { it.id in calls }
        if (more || firstCalls || gap) {
            firstCalls = false
            before = result.str("nextCursor")
        }
        for (row in rows) calls[row.id] = row.copy(viewed = row.viewed || calls[row.id]?.viewed == true)
    }

    fun loadMore() = calls(true)

    fun viewCall(id: Long) {
        val call = calls[id] ?: return
        if (!call.viewed) {
            api.post("/calls/$id/view")
            calls[id] = call.copy(viewed = true)
        }
    }

    fun locate(kind: String, id: Long) {
        require(id > 0)
        if (kind == "call") {
            val row = Call(api.request("/calls/$id"))
            if (row.id == id) calls[id] = row
        } else {
            val row = api.request("/messages?after=${id - 1}").getJSONArray("messages").optJSONObject(0)?.let(::Message)
            if (row?.reading?.sequence != id) throw Notice("找不到对应短信")
            merge(row)
        }
    }

    fun accept(command: Command) {
        data = data.copy(commands = (listOf(command) + data.commands.filterNot { it.id == command.id }).take(200))
    }
}

internal class RequestConflict : IOException()

// Persist before crossing the network. A timeout, app restart or failed lookup never issues
// another POST by itself. Only explicit user verification can reuse the original request.
internal class Sender(private val api: Api, private val persist: (Attempt?) -> Unit) {
    fun submit(attempt: Attempt, verify: Boolean): Command {
        if (verify) {
            val existing = api.optional("/commands/request/${attempt.id}")
            if (existing != null) return acknowledged(attempt, existing)
        } else {
            persist(attempt)
        }
        val result = try {
            api.post("/commands", attempt.payload())
        } catch (e: Status) {
            if (e.code == 409 && e.reason == "idempotency_conflict") conflict()
            if (e.code in listOf(400, 403, 429) || (e.code == 409 && e.reason in setOf("sim_unavailable", "send_not_enabled"))) persist(null)
            throw e
        }
        return acknowledged(attempt, result)
    }

    private fun acknowledged(attempt: Attempt, json: JSONObject): Command {
        val command = Command(json)
        // A different response ID says nothing about the pending command. Only an exact
        // ID match with a different payload proves this particular submission was rejected.
        check(command.requestId == attempt.id)
        if (command.body != attempt.body || command.key.party != attempt.to || json.getString("simId") != attempt.simId) conflict()
        persist(null)
        return command
    }

    private fun conflict(): Nothing {
        persist(null)
        throw RequestConflict()
    }
}
