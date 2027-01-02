package dev.simlink.gateway.recovery

import android.content.ContentResolver
import android.database.Cursor
import android.provider.Telephony.Sms
import java.io.DataOutputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

internal const val PAGE_SIZE = 100
private const val MANUAL_LIMIT = 2000

internal class SystemInbox(private val resolver: ContentResolver) {
    fun read(start: Long, end: Long?, after: Long, scan: Scan? = null): List<InboxRow> {
        val args = mutableListOf(start.toString(), after.toString())
        var selection = "date>=? AND _id>?"
        if (scan != null && scan.after > 0) {
            // Some SMS providers reuse _id after deletion. Revisit recent arrivals as well
            // as all new IDs, paginating both sets together so a burst can't starve either.
            selection += " AND (_id>? OR date>=?)"
            args.add(scan.after.toString())
            args.add((scan.checked - 600_000L).toString())
        }
        if (end != null) {
            selection += " AND date<?"
            args.add(end.toString())
        }
        val required = arrayOf("_id", "address", "body", "date")
        fun query(columns: Array<String>) = resolver.query(
            Sms.Inbox.CONTENT_URI,
            columns,
            selection,
            args.toTypedArray(),
            "_id ASC"
        )

        // Keep a usable subscription when only DATE_SENT is missing, and vice versa.
        fun optional(vararg columns: String) = try {
            query(required + columns)
        } catch (_: IllegalArgumentException) {
            null
        }
        val cursor = optional("date_sent", "sub_id") ?: optional("sub_id") ?: optional("date_sent")
            ?: query(required) ?: throw RecoveryException("系统收件箱暂不可用")
        return cursor.use { rows ->
            val id = rows.getColumnIndexOrThrow("_id")
            val address = rows.getColumnIndexOrThrow("address")
            val body = rows.getColumnIndexOrThrow("body")
            val date = rows.getColumnIndexOrThrow("date")
            val sent = rows.getColumnIndex("date_sent")
            val sub = rows.getColumnIndex("sub_id")
            val result = mutableListOf<InboxRow>()
            var chars = 0
            while (rows.moveToNext()) {
                val receivedAt = rows.getLong(date)
                val sourceId = rows.getLong(id)
                if (receivedAt < start || sourceId <= after || (end != null && receivedAt >= end)) continue
                if (result.isNotEmpty() && result.last().id >= sourceId) throw RecoveryException("系统收件箱顺序异常")
                val content = rows.getString(body).orEmpty()
                val sender = rows.getString(address).orEmpty()
                chars += content.length + sender.length
                if (end != null && (result.size == MANUAL_LIMIT || chars > 2_000_000)) {
                    throw RecoveryException("短信较多，请缩短日期范围")
                }
                val subscription = rows.optional(sub)?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt() ?: -1
                val timestamp = rows.optional(sent)?.takeIf { it > 0 && it <= receivedAt + 300_000L } ?: 0L
                result.add(InboxRow(sourceId, sender, content, subscription, receivedAt, timestamp))
                if (end == null && result.size == PAGE_SIZE) break
            }
            result
        }
    }

    private fun Cursor.optional(column: Int) = if (column == -1 || isNull(column)) null else getLong(column)
}

/** Re-read before commit. No bodies or addresses are retained in the preview or saved UI state. */
internal fun fingerprint(rows: List<InboxRow>): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    DataOutputStream(DigestOutputStream(OutputStream.nullOutputStream(), digest)).use { stream ->
        for (row in rows) {
            stream.writeLong(row.id)
            stream.writeLong(row.receivedAt)
            stream.writeLong(row.sentAt)
            stream.writeInt(row.subscription)
            for (value in listOf(row.address, row.body)) {
                stream.writeInt(value.length)
                stream.writeChars(value)
            }
        }
    }
    return digest.digest()
}
