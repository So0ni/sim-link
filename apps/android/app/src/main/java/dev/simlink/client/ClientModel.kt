package dev.simlink.client

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import dev.simlink.client.data.*
import dev.simlink.client.push.Event
import dev.simlink.client.push.Messaging
import dev.simlink.client.push.Notifications
import dev.simlink.client.push.Registration
import java.util.concurrent.Executors
import org.json.JSONObject

internal enum class Stage { START, LOGIN, OFFLINE, ACTIVE }
internal data class Screen(
    val stage: Stage = Stage.START,
    val origin: String = "",
    val session: String = "",
    val data: Snapshot = Snapshot(),
    val subscription: Boolean = false,
    val pending: Attempt? = null,
    val problem: String = "",
    val syncing: Boolean = false,
    val writing: Boolean = false,
    val initialSync: Boolean = false
)

internal sealed interface Effect {
    class Info(val text: String) : Effect
    class Conflict(val attempt: Attempt) : Effect
    class Sent(val key: ThreadKey, val attempt: Attempt, val owner: Detail?) : Effect
    class Pair(val invitation: Invitation) : Effect
    class Browsers(val rows: List<Browser>) : Effect
    class Open(val event: Event, val draft: String?) : Effect
}

internal class ClientModel(private val app: Application) : AndroidViewModel(app) {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val vault = Vault(app)
    private val mutable = MutableLiveData(Screen())
    val state: LiveData<Screen> = mutable
    val screen get() = checkNotNull(mutable.value)
    val effects = MutableLiveData<Effect?>()
    val nav = Navigation()
    private var connection: Connection? = null
    private var polling = false
    private var failures = 0
    private var renew = true
    private val poll = Runnable { refresh() }

    init {
        authenticate(null, null)
    }

    fun onStart() {
        polling = true
        renew = true
        if (screen.stage == Stage.ACTIVE) refresh()
    }

    fun onStop() {
        polling = false
        main.removeCallbacks(poll)
    }

    override fun onCleared() {
        onStop()
        io.shutdownNow()
    }

    fun authenticate(input: String?, password: String?) {
        if (screen.writing) return
        mutable.value = screen.copy(writing = true, problem = "")
        io.execute {
            var saved: Account? = null
            try {
                val current = if (input == null) {
                    saved = vault.load()
                    if (saved == null) {
                        main.post { mutable.value = Screen(Stage.LOGIN) }
                        return@execute
                    }
                    Connection(app, HttpApi(saved.server, saved.cookie), saved).also { it.resume() }
                } else {
                    val api = HttpApi(origin(input))
                    api.login(requireNotNull(password)) { id ->
                        Connection(app, api, Account(api.server, api.cookie, id)).also { it.persist() }
                    }
                }
                val account = current.account
                connection = current
                main.post {
                    mutable.value = Screen(Stage.ACTIVE, account.server, account.session, subscription = account.subscription != null, pending = account.pending, initialSync = true)
                    renew = false
                    if (polling) refresh()
                }
            } catch (e: Exception) {
                val expired = e is Status && e.code == 401
                if (expired && saved != null) {
                    clearCredentials()
                }
                main.post {
                    val stage = if (saved != null && !expired) Stage.OFFLINE else Stage.LOGIN
                    mutable.value = Screen(stage, input ?: saved?.server.orEmpty(), problem = if (expired && input != null) "密码不正确，请重试" else failure(e))
                }
            }
        }
    }

    private fun clearCredentials() {
        vault.save(null)
        Registration.invalidate()
        Messaging.disable()
        Notifications(app).clear()
    }

    fun forget() {
        if (screen.stage != Stage.OFFLINE || screen.writing) return
        mutable.value = screen.copy(writing = true)
        io.execute {
            clearCredentials()
            main.post {
                nav.reset()
                mutable.value = Screen(Stage.LOGIN)
            }
        }
    }

    private fun dispatch(background: Boolean = false, task: Connection.() -> Effect?) {
        val current = screen
        if (current.stage != Stage.ACTIVE || current.writing || (background && current.syncing)) return
        mutable.value = if (background) current.copy(syncing = true) else current.copy(writing = true)
        io.execute {
            val c = connection ?: return@execute
            if (c.account.session != current.session) return@execute
            val result = runCatching { c.task() }
            val error = result.exceptionOrNull()
            if ((error is Status && error.code == 401) || connection == null) {
                connection = null
                vault.save(null)
                c.stopPush()
                main.post {
                    effects.value = null
                    nav.reset()
                    mutable.value = Screen(Stage.LOGIN, current.origin, problem = error?.let(::failure).orEmpty())
                }
                return@execute
            }
            val data = c.repo.snapshot()
            val account = c.account
            main.post {
                val previous = screen
                val problem = if (background) error?.let(::failure).orEmpty() else previous.problem
                mutable.value = previous.copy(
                    data = if (previous.data == data) previous.data else data,
                    pending = account.pending,
                    subscription = account.subscription != null,
                    problem = problem,
                    initialSync = previous.initialSync && !background,
                    syncing = if (background) false else previous.syncing,
                    writing = if (background) previous.writing else false
                )
                if (background) {
                    failures = if (error == null) 0 else (failures + 1).coerceAtMost(4)
                    main.removeCallbacks(poll)
                    if (polling) main.postDelayed(poll, (5000L shl failures).coerceAtMost(60000L))
                }
                if (error != null && !background) {
                    effects.value = Effect.Info(if (account.pending != null) "发送结果待核对，请勿重复提交" else failure(error))
                } else {
                    result.getOrNull()?.let { effects.value = it }
                }
            }
        }
    }

    fun refresh() {
        if (screen.writing) {
            main.removeCallbacks(poll)
            if (polling) main.postDelayed(poll, 1000)
            return
        }
        if (screen.syncing) return
        val resume = renew
        renew = false
        val devices = nav.tab == Tab.DEVICES
        dispatch(true) {
            if (resume) resume()
            repo.sync()
            if (devices) repo.recoverable()
            try {
                reconcile()
            } catch (e: Exception) {
                if (e is Status && e.code == 401) throw e
            }
            null
        }
    }
    fun logout() = dispatch {
        api.post("/auth/logout")
        connection = null
        null
    }
    fun mark(rows: List<Reading>, read: Boolean) = dispatch {
        repo.mark(rows, read) { notifications.close("message:$it") }
        null
    }
    fun view(id: Long) = dispatch {
        repo.viewCall(id)
        notifications.close("call:$id")
        null
    }
    fun more() = dispatch {
        repo.loadMore()
        null
    }
    fun submit(attempt: Attempt, verify: Boolean) {
        val owner = nav.detail
        dispatch {
            try {
                Effect.Sent(send(attempt, verify).key, attempt, owner)
            } catch (_: RequestConflict) {
                Effect.Conflict(attempt)
            }
        }
    }
    fun cancel(id: String) = dispatch {
        repo.accept(Command(api.post("/commands/$id/cancel")))
        Effect.Info("已取消")
    }
    fun pair(id: String?) = dispatch { Effect.Pair(pair(id)) }
    fun revoke(id: String) = dispatch {
        api.remove("/devices/$id")
        repo.sync()
        repo.recoverable()
        Effect.Info("已解除配对")
    }
    fun edit(id: String, name: String, number: String) = dispatch {
        api.patch("/sims/$id", JSONObject().put("name", name).put("phoneNumber", number))
        repo.sync()
        Effect.Info("SIM 信息已保存")
    }
    fun link(id: String, target: String?) = dispatch {
        api.patch("/sims/$id/history", JSONObject().put("targetId", target ?: JSONObject.NULL))
        repo.sync()
        Effect.Info(if (target == null) "已取消关联" else "已关联历史记录")
    }
    fun sessions() = dispatch { Effect.Browsers(api.request("/auth/sessions").getJSONArray("sessions").rows(::Browser)) }
    fun signOut(id: String) = dispatch {
        api.remove("/auth/sessions/$id")
        Effect.Info("已退出该设备")
    }
    fun enablePush() = dispatch {
        registerPush()
        Effect.Info("通知已启用")
    }
    fun stopPush() = dispatch {
        disablePush()
        Effect.Info("通知已关闭")
    }
    fun testPush() = dispatch {
        api.post("/push/native/${account.subscription ?: return@dispatch null}/test")
        Effect.Info("测试通知已排队")
    }
    fun open(event: Event, draft: String?) = dispatch {
        check(event.session == account.session && account.subscription != null)
        event.sequence?.let { repo.locate(event.kind, it) }
        notifications.close(event.key)
        Effect.Open(event, draft)
    }
}
