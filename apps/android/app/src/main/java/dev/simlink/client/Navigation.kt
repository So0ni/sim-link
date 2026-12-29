package dev.simlink.client

import dev.simlink.client.data.*

internal enum class Tab(val title: String) { INBOX("短信"), CALLS("来电"), DEVICES("设备"), SETTINGS("设置") }

internal sealed interface Detail {
    data class Chat(val key: ThreadKey) : Detail
    data class Phone(val id: Long) : Detail
    data object Compose : Detail
    data object History : Detail
}

internal class Filters {
    var query = ""
    var line: String? = null
    var only = false
}

internal class Navigation {
    var tab = Tab.INBOX
    var detail: Detail? = null
    val inbox = Filters()
    val calls = Filters()
    val replies = mutableMapOf<ThreadKey, String>()
    var simId: String? = null
    var to = ""
    var body = ""
    val seen = mutableSetOf<Long>()
    var focusReply = false
    var jumpTo: Long? = null
    var requested: Pair<dev.simlink.client.push.Event, String?>? = null
    val scroll = mutableMapOf<Tab, Pair<Int, Int>>()

    fun open(key: ThreadKey, sequence: Long? = null, focus: Boolean = false) {
        tab = Tab.INBOX
        detail = Detail.Chat(key)
        seen.clear()
        jumpTo = sequence
        focusReply = focus
    }

    fun reset() {
        tab = Tab.INBOX
        detail = null
        for (filter in listOf(inbox, calls)) {
            filter.line = null
            filter.only = false
            filter.query = ""
        }
        replies.clear()
        to = ""
        body = ""
        simId = null
        requested = null
        seen.clear()
        scroll.clear()
        jumpTo = null
        focusReply = false
    }
}
