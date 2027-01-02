package dev.simlink.gateway.ui

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import dev.simlink.gateway.recovery.*
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

internal data class RecoveryScreen(
    val status: RecoveryStatus? = null,
    val range: String = "24 小时",
    val first: LocalDate = LocalDate.now(),
    val last: LocalDate = LocalDate.now(),
    val preview: RecoveryPreview? = null,
    val result: RecoveryResult? = null,
    val busy: String? = null,
    val error: String? = null
) {
    fun interval(now: Long): Pair<Long, Long>? {
        if (range != "自定义") return (now - (if (range == "7 天") 7L else 1L) * 86_400_000L) to now
        val zone = ZoneId.systemDefault()
        if (ChronoUnit.DAYS.between(first, last) !in 0L..30L || last > LocalDate.now(zone)) return null
        return first.atStartOfDay(zone).toInstant().toEpochMilli() to last.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    }
}

/** Owned by GatewayViewModel. A preview lives only in memory and only for the current page and pairing. */
internal class SmsRecoveryModel(private val app: Application) {
    private val main = Handler(Looper.getMainLooper())
    private val current = MutableLiveData(RecoveryScreen())
    val changes: LiveData<RecoveryScreen> = current
    private var screen: RecoveryScreen
        get() = checkNotNull(current.value)
        set(value) {
            if (value != current.value) current.value = value
        }
    private val prompt = MutableLiveData(false)
    val requestRead: LiveData<Boolean> = prompt
    private var visible = false
    private var session = 0
    private var refreshing = false

    fun prepare() {
        SmsRecovery.executor.execute {
            try {
                val request = SmsRecovery.prepareDefault(app)
                if (request) main.post { prompt.value = true }
            } catch (_: Exception) {
                // Startup stays silent. Explicit recovery actions surface errors.
            }
        }
    }

    fun consumePrompt() {
        prompt.value = false
    }

    fun show(active: Boolean) {
        if (visible == active) return
        visible = active
        session++
        if (active) refresh() else screen = RecoveryScreen()
    }

    fun refresh() {
        if (!visible || refreshing || screen.busy != null) return
        refreshing = true
        val token = session
        SmsRecovery.executor.execute {
            val status = try {
                SmsRecovery.status(app)
            } catch (_: Exception) {
                null
            }
            main.post {
                refreshing = false
                if (token != session) {
                    refresh()
                } else if (screen.busy == null) {
                    val previous = screen.status
                    screen = when {
                        status == null -> RecoveryScreen(error = "无法读取补漏状态")
                        previous?.generation != status.generation || previous?.server != status.server ||
                            previous.active != status.active -> RecoveryScreen(status)
                        else -> screen.copy(status = status)
                    }
                }
            }
        }
    }

    fun select(range: String, first: LocalDate = screen.first, last: LocalDate = screen.last) {
        if (screen.busy == null) screen = RecoveryScreen(screen.status, range, first, last)
    }

    fun toggle(status: RecoveryStatus, enable: Boolean) {
        val generation = status.generation ?: return
        if (screen.status?.generation != generation || status.server != screen.status?.server) return
        run("正在更新…") { before ->
            SmsRecovery.setEnabled(app, generation, enable, status.server)
            before.copy(status = SmsRecovery.status(app))
        }
    }

    fun preview() {
        val generation = screen.status?.generation ?: return
        val interval = screen.interval(System.currentTimeMillis())
        if (interval == null) {
            screen = screen.copy(error = "请选择连续的 1–31 天")
            return
        }
        run("正在检查收件箱…") { before ->
            val preview = SmsRecovery.preview(app, generation, interval.first, interval.second)
            if (preview.server == before.status?.server) {
                before.copy(preview = preview, result = null)
            } else {
                before.copy(error = "服务器已变更，请重新预览", preview = null)
            }
        }
    }

    fun apply(preview: RecoveryPreview) {
        if (preview !== screen.preview) return
        run("正在补入…") { before ->
            val result = SmsRecovery.applyPreview(app, preview)
            before.copy(result = result, preview = null)
        }
    }

    private fun run(message: String, task: (RecoveryScreen) -> RecoveryScreen) {
        if (!visible || screen.busy != null) return
        val token = session
        val before = screen.copy(error = null)
        screen = before.copy(busy = message)
        SmsRecovery.executor.execute {
            val next = try {
                task(before)
            } catch (e: Exception) {
                val error = (e as? RecoveryException)?.message ?: "操作失败，请重试"
                before.copy(error = error, preview = null, result = null)
            }
            main.post {
                if (token == session) {
                    screen = next
                    refresh()
                }
            }
        }
    }
}
