package dev.simlink.client.data

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal fun JSONObject.str(name: String): String? = if (isNull(name)) null else getString(name)

internal fun <T> JSONArray.rows(parse: (JSONObject) -> T): List<T> = List(length()) { parse(getJSONObject(it)) }

internal fun recipient(value: String): String? = value.replace(Regex("[()\\s-]"), "")
    .takeIf { it.matches(Regex("\\+[1-9][0-9]{6,14}")) }

internal fun dialable(value: String?): String? = value?.replace(Regex("[()\\s-]"), "")
    ?.takeIf { it.matches(Regex("\\+?[0-9]{3,40}")) }

internal data class Line(val device: String, val key: String?, val legacy: Int? = null) {
    companion object {
        fun parse(json: JSONObject): Line {
            val key = json.str("simKey")
            return Line(json.getString("deviceId"), key, if (key == null && !json.isNull("subscriptionId")) json.getInt("subscriptionId") else null)
        }
    }
}

internal data class ThreadKey(val line: Line, val party: String)
internal data class Reading(val sequence: Long, val isRead: Boolean, val version: Long) {
    constructor(json: JSONObject) : this(json.getLong("sequence"), json.getBoolean("isRead"), json.getLong("readVersion"))
    fun request(): JSONObject = JSONObject().put("sequence", sequence).put("readVersion", version)
}

internal data class Message(val key: ThreadKey, val sender: String, val body: String, val at: Long, val reading: Reading) {
    constructor(json: JSONObject) : this(
        ThreadKey(Line.parse(json), json.getString("sender").let { recipient(it) ?: it }),
        json.getString("sender"),
        json.getString("body"),
        json.getLong("receivedAt"),
        Reading(json)
    )
}

internal data class Sim(
    val id: String,
    val line: Line,
    val state: String,
    val name: String,
    val number: String,
    val carrier: String,
    val slot: Int,
    val target: String?
) {
    constructor(json: JSONObject) : this(
        json.getString("id"),
        Line.parse(json),
        json.getString("state"),
        json.getString("name"),
        json.getString("phoneNumber"),
        json.getString("carrier"),
        json.getInt("slotIndex") + 1,
        json.str("historyTargetId")
    )
    val title: String get() = name.ifBlank { number.ifBlank { "${carrier.ifBlank { "SIM" }} · 卡槽 $slot" } }
    val active: Boolean get() = state == "active"
    val status: String get() = when (state) {
        "active" -> "在用"
        "inactive" -> "历史"
        "detached" -> "已解绑"
        else -> "状态未知"
    }
}

internal data class Gateway(val id: String, val name: String, val last: Long, val sending: Boolean, val presence: String) {
    constructor(json: JSONObject) : this(
        json.getString("id"),
        json.getString("name"),
        json.optLong("lastSeenAt"),
        json.optInt("sendCapability") == 1,
        json.optString("presence")
    )
    val contact: String get() = when (presence) {
        "online" -> "近期有联系"
        "offline" -> "长时间未通信"
        else -> "暂无通信记录"
    }
}

internal data class Command(
    val id: String,
    val requestId: String,
    val key: ThreadKey,
    val body: String,
    val state: String,
    val reason: String?,
    val at: Long,
    val expiresAt: Long,
    val parts: List<Int?>
) {
    constructor(json: JSONObject) : this(
        json.getString("id"), json.getString("requestId"), ThreadKey(Line.parse(json), json.getString("recipient")), json.getString("body"),
        json.getString("state"), json.str("reason"), json.getLong("createdAt"), json.getLong("expiresAt"),
        json.getJSONArray("parts").let { parts -> List(parts.length()) { if (parts.isNull(it)) null else parts.getInt(it) } }
    )
    val status: String get() = when (state) {
        "pending" -> "等待手机处理"
        "claimed" -> "已领取，等待结果"
        "sent" -> "已发送 · 暂无送达报告"
        "failed" -> "发送失败"
        "partial" -> "部分分段已发送，请核对"
        "cancelled" -> when (reason) {
            "expired" -> "已超时取消"
            "device_revoked" -> "网关已解绑，已取消"
            else -> "已取消"
        }
        "rejected" -> when (reason) {
            "sim_changed" -> "SIM 已变更，未发送"
            "permission_required" -> "网关未授权，未发送"
            else -> "网关拒绝，未发送"
        }
        else -> "结果未知，可能已发送"
    }
}

internal data class Call(val id: Long, val line: Line, val number: String?, val kind: String, val at: Long, val seconds: Int, val viewed: Boolean) {
    constructor(json: JSONObject) : this(
        json.getLong("sequence"),
        Line.parse(json),
        json.str("number"),
        json.getString("outcome"),
        json.getLong("startedAt"),
        json.getInt("durationSeconds"),
        !json.isNull("viewedAt")
    )
    val title: String get() = number ?: "号码未提供"
    val status: String get() = when (kind) {
        "incoming" -> "已接来电"
        "missed" -> "未接来电"
        "rejected" -> "已拒接"
        "blocked" -> "已拦截"
        else -> "未知来电"
    }
}

internal class Attempt(val simId: String, val to: String, val body: String, val id: String = UUID.randomUUID().toString()) {
    init {
        require(simId.isNotBlank() && recipient(to) == to && body.isNotBlank() && body.length <= 1600)
    }
    constructor(json: JSONObject) : this(json.getString("simId"), json.getString("recipient"), json.getString("body"), json.getString("requestId"))
    fun payload(): JSONObject = JSONObject().put("simId", simId).put("recipient", to).put("body", body).put("requestId", id)
}

internal data class Bubble(val key: ThreadKey, val at: Long, val body: String, val sms: Message? = null, val command: Command? = null)

internal data class Conversation(val key: ThreadKey, val timeline: List<Bubble>) {
    val last get() = timeline.last()
    val title get() = timeline.firstNotNullOfOrNull { it.sms?.sender } ?: key.party
    val unread get() = timeline.mapNotNull { it.sms?.reading?.takeUnless { r -> r.isRead } }
    fun contains(text: String): Boolean = title.contains(text, true) || key.party.contains(text, true) || timeline.any { it.body.contains(text, true) }
}

internal data class Snapshot(
    val messages: List<Message> = emptyList(),
    val commands: List<Command> = emptyList(),
    val calls: List<Call> = emptyList(),
    val moreCalls: Boolean = false,
    val sims: List<Sim> = emptyList(),
    val devices: List<Gateway> = emptyList(),
    val recoverable: List<Gateway> = emptyList(),
    val callsAvailable: Boolean = true,
    val sendAvailable: Boolean = true
) {
    val conversations: List<Conversation> by lazy {
        (messages.map { Bubble(it.key, it.at, it.body, sms = it) } + commands.map { Bubble(it.key, it.at, it.body, command = it) })
            .groupBy { it.key }.map { (key, values) -> Conversation(key, values.sortedBy { it.at }) }.sortedByDescending { it.last.at }
    }
    fun sim(line: Line): Sim? = line.key?.let { sims.singleOrNull { it.line == line } }
    fun matches(line: Line, filter: String?): Boolean {
        val sim = sim(line)
        return when (filter) {
            null -> true
            "history" -> sim?.active != true
            else -> sim != null && (sim.id == filter || sim.target == filter)
        }
    }
    fun canSend(sim: Sim): Boolean = sendAvailable && sim.active && devices.any { it.id == sim.line.device && it.sending }
    fun label(sim: Sim): String = if (sims.count { it.title == sim.title } > 1) {
        "${sim.title} · ${devices.find { it.id == sim.line.device }?.name ?: "历史设备"} / ${sim.slot}"
    } else {
        sim.title
    }
    fun label(line: Line): String = sim(line)?.let { label(it) + if (it.active) "" else " · ${it.status}" } ?: "SIM 未知"
}
