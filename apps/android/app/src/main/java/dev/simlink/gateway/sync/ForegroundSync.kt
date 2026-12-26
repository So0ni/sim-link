package dev.simlink.gateway.sync

import android.content.Context
import dev.simlink.gateway.connection.RequestCancellation
import java.util.concurrent.atomic.AtomicBoolean

/** Never queue a second foreground run behind a blocked network request. */
internal class ForegroundSync(private val context: Context) {
    private val running = AtomicBoolean(false)
    fun poll() {
        if (!running.compareAndSet(false, true)) return
        NetworkIo.executor.execute {
            try {
                SyncRunner(context).run(RequestCancellation())
            } catch (_: Exception) {
                // Durable queues are picked up by the next foreground or scheduled run.
            } finally {
                running.set(false)
            }
        }
    }
}
