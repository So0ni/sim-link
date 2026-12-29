package dev.simlink.client.data

import android.content.Context
import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import dev.simlink.client.push.*
import org.json.JSONObject

internal class Invitation(val bitmap: Bitmap, val token: String, val expiresAt: Long)
internal data class Browser(val id: String, val name: String, val current: Boolean, val last: Long) {
    constructor(data: JSONObject) : this(data.getString("id"), data.getString("name"), data.getBoolean("current"), data.optLong("lastActiveAt"))
}

// Bound to exactly one authenticated session. All methods run on the model's serial executor.
internal class Connection(private val context: Context, val api: HttpApi, initial: Account) {
    private val vault = Vault(context)
    val notifications = Notifications(context)
    val repo = Repository(api)
    var account = initial
        private set

    fun persist(pending: Attempt? = account.pending, subscription: String? = account.subscription) {
        val updated = Account(api.server, api.cookie, account.session, subscription, pending)
        vault.save(updated)
        account = updated
    }

    fun resume() {
        val session = api.request("/auth/session")
        if (session.getString("id") != account.session) throw Status(401)
        api.post("/auth/resume")
        if (api.cookie != account.cookie) persist()
    }

    fun registerPush() {
        val id = Registration.ensure(api, account.session, account.subscription)
        if (id != account.subscription) persist(subscription = id)
    }

    fun disablePush() {
        val id = account.subscription ?: return
        try {
            api.remove("/push/native/$id")
        } catch (e: Status) {
            if (e.code != 404) throw e
        }
        persist(subscription = null)
        stopPush()
    }

    fun stopPush() {
        Registration.invalidate()
        notifications.clear()
        Messaging.disable()
    }

    fun reconcile() {
        if (account.subscription == null) return
        // Token replacement drops the prior subscription's jobs. Check those tags first,
        // even if this build or the server no longer offers FCM.
        try {
            notifications.reconcile(api)
        } catch (e: Exception) {
            if (e is Status && e.code == 401) throw e
        }
        if (Messaging.configured(context)) registerPush()
    }

    fun send(attempt: Attempt, verify: Boolean): Command {
        if (verify) check(account.pending?.id == attempt.id) else check(account.pending == null)
        return Sender(api) { persist(pending = it) }.submit(attempt, verify).also(repo::accept)
    }

    fun pair(id: String?): Invitation {
        val data = api.post(if (id == null) "/pairings" else "/devices/$id/pairing")
        check(data.getString("server") == api.server && data.getInt("apiVersion") == 1)
        val payload = data.put("type", "simlink.pairing").put("version", 1)
        val code = QRCodeWriter().encode(payload.toString(), BarcodeFormat.QR_CODE, 640, 640)
        val pixels = IntArray(code.width * code.height) { if (code[it % code.width, it / code.width]) 0xff101828.toInt() else 0xffffffff.toInt() }
        return Invitation(
            Bitmap.createBitmap(pixels, code.width, code.height, Bitmap.Config.ARGB_8888),
            data.getString("pairingToken"),
            data.getLong("expiresAt")
        )
    }
}
