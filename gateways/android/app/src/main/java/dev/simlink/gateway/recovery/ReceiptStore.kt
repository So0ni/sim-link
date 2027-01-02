package dev.simlink.gateway.recovery

import android.database.sqlite.SQLiteDatabase
import dev.simlink.gateway.sync.SyncQueue
import java.util.UUID

/** All joins, source links and outbox writes run inside the caller's SQLite transaction. */
internal class ReceiptStore(private val db: SQLiteDatabase) {
    private fun find(
        address: String,
        body: String,
        clock: Receipt,
        fromProvider: Boolean,
        claimed: Set<String> = emptySet(),
        since: Long = 0L
    ): String? {
        // Only opposite, unclaimed sources are eligible. A v8 message has no receipt yet.
        val eligible = if (fromProvider) "r.provider_id IS NULL" else "r.provider_id IS NOT NULL AND r.pdu_id IS NULL"
        return db.rawQuery(
            """SELECT m.id,m.sub_id,m.time,r.observed_at,r.sent_at,r.received_at
               FROM messages m LEFT JOIN sms_receipts r ON r.event_id=m.id
               WHERE m.outgoing=0 AND m.address=? AND m.body=? AND $eligible
               ORDER BY m.rowid""",
            arrayOf(address, body)
        ).use { cursor ->
            var best: String? = null
            var score = Long.MAX_VALUE
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                if (id in claimed) continue
                val other = if (fromProvider) {
                    Receipt(cursor.getInt(1), cursor.getLong(2), cursor.getLong(3))
                } else {
                    Receipt(cursor.getInt(1), cursor.getLong(4), cursor.getLong(5))
                }
                if (since > 0 && (clock.sent <= 0 || other.sent <= 0) &&
                    (other.arrived.takeIf { it > 0 } ?: other.sent) < since
                ) {
                    continue
                }
                val candidate = clock.score(other) ?: continue
                if (candidate < score) {
                    score = candidate
                    best = id
                    if (score == 0L) break
                }
            }
            best
        }
    }

    /** A scan may have reached SQLite before Android delivered the corresponding PDU. */
    fun broadcast(id: String, address: String, body: String, sub: Int, sent: Long, observed: Long, simKey: String?): Boolean {
        if (db.rawQuery(
                "SELECT 1 FROM messages WHERE id=? UNION ALL SELECT 1 FROM sms_receipts WHERE pdu_id=? LIMIT 1",
                arrayOf(id, id)
            ).use { it.moveToFirst() }
        ) {
            return false
        }
        val since = RecoveryStore(db).scan()?.since ?: 0L
        val match = find(address, body, Receipt(sub, sent, observed), false, since = since)
        if (match != null) {
            db.execSQL("UPDATE sms_receipts SET pdu_id=?,observed_at=? WHERE event_id=?", arrayOf<Any>(id, observed, match))
            return false
        }
        insert(id, address, body, sub, sent, simKey, false)
        db.execSQL("INSERT INTO sms_receipts(event_id,pdu_id,observed_at) VALUES(?,?,?)", arrayOf<Any>(id, id, observed))
        return true
    }

    private fun insert(id: String, address: String, body: String, sub: Int, time: Long, key: String?, manual: Boolean) {
        db.execSQL(
            "INSERT INTO messages(id,address,body,sub_id,time,outgoing) VALUES(?,?,?,?,?,0)",
            arrayOf<Any>(id, address, body, sub, time)
        )
        SyncQueue.enqueueReceived(db, id, key, manual)
    }

    private fun linked(row: InboxRow) = db.rawQuery(
        "SELECT 1 FROM sms_receipts WHERE provider_id=? AND received_at=?",
        arrayOf(row.id.toString(), row.receivedAt.toString())
    ).use { it.moveToFirst() }

    private fun link(row: InboxRow, eventId: String, broadcast: Boolean) {
        // Existing broadcasts from before v9 have the PDU hash as their original event ID.
        db.execSQL(
            "INSERT OR IGNORE INTO sms_receipts(event_id,pdu_id) VALUES(?,?)",
            arrayOf(eventId, if (broadcast) eventId else null)
        )
        db.execSQL(
            "UPDATE sms_receipts SET provider_id=?,received_at=?,sent_at=? WHERE event_id=?",
            arrayOf<Any>(row.id, row.receivedAt, row.sentAt, eventId)
        )
    }

    /** A subscription number by itself is insufficient evidence of a historical SIM identity. */
    private fun simKey(row: InboxRow, active: Map<Int, String>): String? {
        val key = active[row.subscription] ?: return null
        return db.rawQuery(
            """SELECT local_key FROM sim_mappings
               WHERE local_key=? AND sub_id=? AND missing_since IS NULL AND seen_since<=?""",
            arrayOf(key, row.subscription.toString(), row.receivedAt.toString())
        ).use { if (it.moveToFirst()) key else null }
    }

    fun reconcile(rows: List<InboxRow>, manual: Boolean, preview: Boolean, active: Map<Int, String>, since: Long = 0L): RecoveryResult {
        val claimed = mutableSetOf<String>()
        val matches = mutableMapOf<Long, String>()
        val missing = mutableListOf<InboxRow>()
        var skipped = 0
        // Match exact card evidence before ambiguous records, then insert in provider order.
        for (row in rows.sortedBy { it.subscription < 0 }) {
            if (!row.supported()) {
                skipped++
                continue
            }
            if (linked(row)) continue
            val known = find(row.address, row.body, row.clock, true, claimed, since)
            if (known != null) {
                claimed.add(known)
                matches[row.id] = known
            } else {
                missing.add(row)
            }
        }
        if (!preview) {
            for (row in rows) matches[row.id]?.let { link(row, it, true) }
            for (row in missing.sortedBy { it.id }) {
                val id = UUID.randomUUID().toString()
                insert(id, row.address, row.body, row.subscription, row.time, simKey(row, active), manual)
                link(row, id, false)
            }
        }
        return RecoveryResult(missing.size, rows.size - missing.size - skipped, skipped)
    }
}
