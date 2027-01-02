package dev.simlink.gateway.recovery

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import dev.simlink.gateway.sync.SyncScheduler
import dev.simlink.gateway.telephony.SimInventory
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Reading the provider must never occupy the broadcast receiver or the network executor. */
internal object SmsRecovery {
    val executor = Executors.newSingleThreadExecutor()
    private val queued = AtomicBoolean(false)
    private const val MAX_RANGE = 32L * 86_400_000

    private fun granted(context: Context) = context.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
    private fun requirePermission(context: Context) {
        if (!granted(context)) {
            RecoveryStore(context).permissionChanged(false)
            throw RecoveryException("请允许读取短信")
        }
    }

    fun status(context: Context) = RecoveryStore(context).status()

    /** Called on the foreground screen. No permission dialogs from a receiver or scheduled job. */
    fun prepareDefault(context: Context): Boolean {
        val permitted = granted(context)
        if (!RecoveryStore(context).initialize(permitted)) return false
        val prefs = context.getSharedPreferences("sms_recovery", Context.MODE_PRIVATE)
        val first = !prefs.getBoolean("requested", false)
        if (first) prefs.edit().putBoolean("requested", true).commit()
        if (permitted) {
            wake(context)
            return false
        }
        return first
    }

    fun setEnabled(context: Context, generation: String, enabled: Boolean, server: String) {
        if (enabled) requirePermission(context)
        RecoveryStore(context).setEnabled(generation, server, enabled)
        if (enabled) wake(context)
    }

    fun preview(context: Context, generation: String, start: Long, end: Long): RecoveryPreview {
        requirePermission(context)
        val store = RecoveryStore(context)
        store.requireConnection(generation)
        val until = minOf(end, System.currentTimeMillis() + 1)
        if (start < 0 || until <= start || until - start > MAX_RANGE) throw RecoveryException("请检查日期范围，单次最多 31 天")
        val rows = SystemInbox(context.contentResolver).read(start, until, 0)
        requirePermission(context)
        return store.preview(generation, start, until, rows)
    }

    private fun activeSims(context: Context): Map<Int, String> = runCatching {
        SimInventory(context).refresh().sims.associate { it.observation.subscriptionId to it.key }
    }.getOrDefault(emptyMap())

    fun applyPreview(context: Context, preview: RecoveryPreview): RecoveryResult {
        requirePermission(context)
        val store = RecoveryStore(context)
        store.requireConnection(preview.generation, preview.server)
        val rows = SystemInbox(context.contentResolver).read(preview.start, preview.end, 0)
        val result = try {
            store.apply(preview, rows, activeSims(context)) { granted(context) }
        } finally {
            if (!granted(context)) store.permissionChanged(false)
        }
        if (result.added > 0) schedule(context)
        return result
    }

    private fun schedule(context: Context) {
        // This is only a hint. The transaction already persisted the complete outbox.
        runCatching { SyncScheduler.scheduleIncoming(context) }
    }

    fun wake(context: Context) {
        if (!queued.compareAndSet(false, true)) return
        val app = context.applicationContext
        executor.execute {
            queued.set(false)
            runCatching { scan(app) }
        }
    }

    fun scan(context: Context) {
        val store = RecoveryStore(context)
        val permitted = granted(context)
        store.permissionChanged(permitted)
        if (!permitted) return
        val settings = store.scan()?.takeIf { it.since > 0 } ?: return
        val started = System.currentTimeMillis()
        try {
            val rows = SystemInbox(context.contentResolver).read(settings.since, null, settings.page, settings)
            val sims = if (rows.isEmpty()) emptyMap() else activeSims(context)
            val result = store.saveBatch(settings, rows, sims, started) { granted(context) } ?: return
            if (result.added > 0) schedule(context)
            // Yield to UI/opt-out between pages. Every completed page has its own durable cursor.
            if (rows.size == PAGE_SIZE) wake(context)
        } catch (_: SecurityException) {
            if (granted(context)) store.failed(settings, "请检查读取短信权限") else store.permissionChanged(false)
        } catch (_: Exception) {
            store.failed(settings, "检查未完成，稍后自动重试")
        }
    }
}
