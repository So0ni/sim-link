package dev.simlink.gateway.sync

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import dev.simlink.gateway.platform.GatewayDatabase

internal data class QueueCounts(val pending: Int = 0, val blocked: Int = 0, val done: Int = 0) {
    fun summary() = "待同步 $pending · 需处理 $blocked · 已同步 $done"
}

class SyncQueue(context: Context) {
    private val db = GatewayDatabase.get(context).writableDatabase
    fun next(generation: String): UploadEvent? = db.rawQuery("SELECT m.id,m.address,m.body,m.sub_id,m.time,o.sim_key,o.manual_import FROM outbox o JOIN messages m ON m.id=o.event_id WHERE o.generation=? AND o.state='pending' AND m.outgoing=0 ORDER BY o.manual_import,o.rowid LIMIT 1", arrayOf(generation)).use { c ->
        if (!c.moveToFirst()) null else UploadEvent(c.getString(0), c.getString(1), c.getString(2), c.getInt(3), c.getLong(4), if (c.isNull(5)) null else c.getString(5), c.getInt(6) != 0)
    }
    fun ack(generation: String, event: UploadEvent, syncedAt: Long) {
        db.execSQL("UPDATE outbox SET state='done',synced_at=?,error=NULL WHERE generation=? AND event_id=? AND state='pending'", arrayOf<Any>(syncedAt, generation, event.id))
    }
    fun block(generation: String, event: UploadEvent, reason: String) {
        db.execSQL("UPDATE outbox SET state='blocked',error=? WHERE generation=? AND event_id=?", arrayOf(reason, generation, event.id))
    }
    fun retryBlocked(generation: String) {
        db.execSQL("UPDATE outbox SET state='pending',error=NULL WHERE generation=? AND state='blocked'", arrayOf(generation))
    }
    fun summary(generation: String): String = counts(generation).summary()
    internal fun counts(generation: String): QueueCounts = db.rawQuery("SELECT state,COUNT(*) FROM outbox WHERE generation=? GROUP BY state", arrayOf(generation)).use { c ->
        val counts = mutableMapOf<String, Int>()
        while (c.moveToNext()) counts[c.getString(0)] = c.getInt(1)
        QueueCounts(counts["pending"] ?: 0, counts["blocked"] ?: 0, counts["done"] ?: 0)
    }
    companion object {
        /** Called inside the same transaction that inserts a NEW incoming message. No historical enrollment. */
        fun enqueueReceived(db: SQLiteDatabase, id: String, simKey: String?, manual: Boolean = false) {
            db.execSQL("INSERT INTO outbox(event_id,generation,sim_key,manual_import) SELECT ?,generation,?,? FROM connection WHERE singleton=1", arrayOf<Any?>(id, simKey, if (manual) 1 else 0))
        }
    }
}
