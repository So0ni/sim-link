package dev.simlink.gateway.data

import android.content.Context
import dev.simlink.gateway.calls.CallStore
import dev.simlink.gateway.connection.ConnectionStore
import dev.simlink.gateway.sync.QueueCounts
import dev.simlink.gateway.sync.SyncQueue

/** Contains display data only, never a Connection or its credentials. */
internal data class ConnectionSummary(
    val paired: Boolean = false,
    val enabled: Boolean = false,
    val failed: Boolean = false,
    val address: String = "尚未连接",
    val overview: String = "正在读取服务器状态…",
    val queue: QueueCounts = QueueCounts(),
    val notice: String = ""
)

internal data class GatewaySnapshot(
    val loaded: Boolean = false,
    val connection: ConnectionSummary = ConnectionSummary(),
    val calls: String = "",
    val window: MessageWindow = MessageWindow(),
    val hasOlder: Boolean = false,
    val records: List<LocalMessage> = emptyList(),
    val messageStates: List<String> = emptyList(),
    val loadError: String? = null
)

/** Read on LocalIo. A transient read failure preserves the last visible message list. */
internal class GatewayReader(private val context: Context) {
    fun read(previous: GatewaySnapshot, window: MessageWindow = previous.window): GatewaySnapshot {
        val messages = runCatching { MessageStore.get(context).page(window) }
        val records = messages.getOrNull()?.take(MESSAGE_PAGE_SIZE) ?: previous.records
        val now = System.currentTimeMillis()
        return GatewaySnapshot(
            loaded = true,
            connection = runCatching { connection() }.getOrElse {
                ConnectionSummary(failed = true, overview = "无法读取连接状态，请检查本机存储")
            },
            calls = runCatching { CallStore(context).summary() }.getOrDefault("无法读取来电状态"),
            window = if (messages.isSuccess) window else previous.window,
            hasOlder = messages.getOrNull()?.let { it.size > MESSAGE_PAGE_SIZE } ?: previous.hasOlder,
            records = records,
            messageStates = records.map { it.status(now) },
            loadError = if (messages.isFailure) "无法读取本地记录，请检查手机存储空间。" else null
        )
    }

    private fun connection(): ConnectionSummary {
        val current = ConnectionStore(context).current()
            ?: return ConnectionSummary(overview = "尚未配对 · 短信仅保存在本机")
        val status = if (current.enabled) "已配对" else "同步已暂停"
        val queue = SyncQueue(context).counts(current.generation)
        return ConnectionSummary(
            paired = true,
            enabled = current.enabled,
            address = current.server,
            overview = "$status · ${current.server}\n${queue.summary()}\n${current.notice}",
            queue = queue,
            notice = current.notice
        )
    }
}
