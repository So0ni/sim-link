package dev.simlink.gateway.recovery

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import dev.simlink.gateway.platform.GatewayDatabase

internal data class RecoveryStatus(
    val generation: String? = null,
    val server: String = "",
    val enabled: Boolean = false,
    val checkedAt: Long = 0,
    val notice: String = "",
    val active: Boolean = false
)

internal class RecoveryPreview(
    val generation: String,
    val server: String,
    val start: Long,
    val end: Long,
    val total: Int,
    val missing: Int,
    val existing: Int,
    val skipped: Int,
    val fingerprint: ByteArray
)

internal data class RecoveryResult(val added: Int, val existing: Int, val skipped: Int)
internal class RecoveryException(message: String) : Exception(message)
internal data class Scan(
    val generation: String,
    val since: Long,
    val after: Long,
    val page: Long,
    val started: Long,
    val checked: Long
)

internal class RecoveryStore(private val db: SQLiteDatabase) {
    constructor(context: Context) : this(GatewayDatabase.get(context).writableDatabase)
    private val receipts = ReceiptStore(db)

    fun status(): RecoveryStatus = db.rawQuery(
        """SELECT c.generation,c.server,r.enabled,r.checked_at,r.notice,c.enabled
           FROM connection c LEFT JOIN sms_recovery r ON c.generation=r.generation WHERE c.singleton=1""",
        null
    ).use {
        if (!it.moveToFirst()) {
            RecoveryStatus()
        } else {
            RecoveryStatus(
                it.getString(0),
                it.getString(1),
                it.getInt(2) == 1,
                it.getLong(3),
                it.getString(4).orEmpty(),
                it.getInt(5) == 1
            )
        }
    }

    private inline fun <T> write(block: () -> T): T {
        db.beginTransactionNonExclusive()
        try {
            val result = block()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    fun requireConnection(generation: String, server: String? = null, enabled: Boolean = true): RecoveryStatus {
        val current = status()
        if (current.generation != generation || (server != null && current.server != server)) {
            throw RecoveryException("配对已更换，请重新检查")
        }
        if (enabled && !current.active) throw RecoveryException("请先恢复服务器同步")
        return current
    }

    fun initialize(permitted: Boolean = true): Boolean = write {
        val current = status()
        if (!current.active) return@write false
        val generation = current.generation ?: return@write false
        db.execSQL(
            "INSERT OR IGNORE INTO sms_recovery(generation,enabled,since_at) VALUES(?,1,?)",
            arrayOf<Any>(generation, if (permitted) System.currentTimeMillis() else 0L)
        )
        permissionChanged(permitted)
        status().enabled
    }

    fun setEnabled(generation: String, server: String, enabled: Boolean) = write {
        val current = requireConnection(generation, server, enabled)
        if (current.enabled != enabled || !enabled) {
            db.execSQL(
                "INSERT OR REPLACE INTO sms_recovery(generation,enabled,since_at) VALUES(?,?,?)",
                arrayOf<Any>(generation, if (enabled) 1 else 0, System.currentTimeMillis())
            )
        }
    }

    // A zero start means "waiting for permission". Do not catch up a period of denied access.
    fun permissionChanged(granted: Boolean) {
        val current = scan() ?: return
        if ((current.since > 0) == granted) return
        db.execSQL(
            """UPDATE sms_recovery SET since_at=?,cursor=0,page=0,started_at=0,checked_at=0,notice=''
               WHERE generation=? AND enabled=1 AND since_at=?""",
            arrayOf<Any>(if (granted) System.currentTimeMillis() else 0L, current.generation, current.since)
        )
    }

    fun scan(): Scan? = db.rawQuery(
        """SELECT r.generation,r.since_at,r.cursor,r.page,r.started_at,r.checked_at FROM sms_recovery r
           JOIN connection c ON r.generation=c.generation WHERE c.enabled=1 AND r.enabled=1""",
        null
    ).use { if (it.moveToFirst()) Scan(it.getString(0), it.getLong(1), it.getLong(2), it.getLong(3), it.getLong(4), it.getLong(5)) else null }

    fun saveBatch(scan: Scan, rows: List<InboxRow>, sims: Map<Int, String>, started: Long = System.currentTimeMillis(), permitted: () -> Boolean): RecoveryResult? = write {
        if (scan.since == 0L || scan != scan()) return@write null
        if (!permitted()) {
            permissionChanged(false)
            return@write null
        }
        val counts = receipts.reconcile(rows, manual = false, preview = false, active = sims, since = scan.since)
        val notice = when {
            counts.skipped > 0 -> "补回 ${counts.added} 条，跳过 ${counts.skipped} 条"
            counts.added > 0 -> "补回 ${counts.added} 条"
            else -> ""
        }
        val last = rows.lastOrNull()?.id ?: scan.page
        val more = rows.size == PAGE_SIZE
        val firstPageAt = scan.started.takeIf { it > 0 } ?: started
        db.execSQL(
            """UPDATE sms_recovery SET cursor=?,page=?,started_at=?,checked_at=?,notice=? WHERE generation=?""",
            arrayOf<Any>(
                if (more) scan.after else maxOf(scan.after, last),
                if (more) last else 0L,
                if (more) firstPageAt else 0L,
                if (more) scan.checked else firstPageAt,
                notice,
                scan.generation
            )
        )
        counts
    }

    fun failed(scan: Scan, message: String) {
        db.execSQL(
            "UPDATE sms_recovery SET notice=? WHERE generation=? AND since_at=? AND cursor=? AND enabled=1",
            arrayOf<Any>(message, scan.generation, scan.since, scan.after)
        )
    }

    fun preview(generation: String, start: Long, end: Long, rows: List<InboxRow>): RecoveryPreview {
        val fingerprint = fingerprint(rows)
        return write {
            val current = requireConnection(generation)
            val result = receipts.reconcile(rows, manual = true, preview = true, active = emptyMap())
            RecoveryPreview(generation, current.server, start, end, rows.size, result.added, result.existing, result.skipped, fingerprint)
        }
    }

    fun apply(preview: RecoveryPreview, rows: List<InboxRow>, sims: Map<Int, String>, permitted: () -> Boolean): RecoveryResult {
        if (!preview.fingerprint.contentEquals(fingerprint(rows))) throw RecoveryException("收件箱已变化，请重新检查")
        return write {
            requireConnection(preview.generation, preview.server)
            if (!permitted()) throw RecoveryException("请允许读取短信")
            val counts = receipts.reconcile(rows, manual = true, preview = false, active = sims)
            if (counts.added > preview.missing) throw RecoveryException("待补录数量已变化，请重新检查")
            counts
        }
    }
}
