package dev.simlink.gateway.ui

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import dev.simlink.gateway.BuildConfig
import dev.simlink.gateway.data.GatewayReader
import dev.simlink.gateway.data.GatewaySnapshot
import dev.simlink.gateway.data.LocalIo
import dev.simlink.gateway.data.MessageWindow
import dev.simlink.gateway.sync.ForegroundSync
import dev.simlink.gateway.telephony.SmsSender
import java.util.concurrent.atomic.AtomicBoolean

internal class TestDraft {
    var address = ""
    var body = ""
    var sub = -1
    var slot = -1
}

internal class GatewayViewModel(app: Application) : AndroidViewModel(app) {
    private val reader = GatewayReader(app)
    private val sync = ForegroundSync(app)
    private val handler = Handler(Looper.getMainLooper())
    private val current = MutableLiveData(GatewaySnapshot())
    val snapshots: LiveData<GatewaySnapshot> = current
    private val notice = MutableLiveData<String>()
    val sendNotice: LiveData<String> = notice
    val draft = TestDraft()
    val recovery = SmsRecoveryModel(app)
    private var reading = false
    private val refresh = object : Runnable {
        override fun run() {
            reload()
            recovery.refresh()
            handler.postDelayed(this, 2000)
        }
    }
    private val poll = object : Runnable {
        override fun run() {
            sync.poll()
            handler.postDelayed(this, 15000)
        }
    }

    fun resume() {
        pause()
        handler.post(refresh)
        handler.post(poll)
    }

    fun pause() {
        handler.removeCallbacks(refresh)
        handler.removeCallbacks(poll)
    }
    override fun onCleared() = pause()

    private var window = MessageWindow()
    fun browse(next: MessageWindow) {
        if (next == window) return
        window = next
        reload()
    }

    fun reload() {
        if (reading) return
        reading = true
        val previous = checkNotNull(current.value)
        val requested = window
        LocalIo.executor.execute {
            val next = runCatching { reader.read(previous, requested) }
            handler.post {
                reading = false
                if (window != requested) reload() else next.onSuccess { if (it != previous) current.value = it }
            }
        }
    }

    fun sendTest(number: String, body: String, sub: Int, slot: Int): Boolean {
        if (!BuildConfig.DEBUG || !sending.compareAndSet(false, true)) return false
        notice.value = "正在提交本机发送…"
        LocalIo.executor.execute {
            val result = runCatching { SmsSender.send(getApplication(), sub, slot, number, body) }
            handler.post {
                sending.set(false)
                notice.value = if (result.isSuccess) {
                    "已记录发送请求。以下状态以系统回调为准。"
                } else {
                    if (draft.address.isEmpty() && draft.body.isEmpty()) {
                        draft.address = number
                        draft.body = body
                    }
                    "未提交发送。请检查权限、SIM 和本地存储，草稿已保留。"
                }
                reload()
            }
        }
        return true
    }
    companion object {
        private val sending = AtomicBoolean(false)
    }
}
