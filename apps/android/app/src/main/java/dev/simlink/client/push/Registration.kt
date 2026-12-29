package dev.simlink.client.push

import dev.simlink.client.data.*
import org.json.JSONObject

internal object Registration {
    @Volatile private var checked: Pair<String, String>? = null
    fun invalidate() {
        checked = null
    }
    fun ensure(api: Api, session: String, current: String?, token: () -> String = Messaging::token): String {
        if (current != null && checked == (session to current)) return current
        if (api.optional("/push/native")?.optBoolean("fcm") != true) throw Notice("此服务器未启用 FCM 通知")
        val payload = JSONObject().put("platform", "fcm").put("token", token())
        val id = api.post("/push/native/register", payload).getString("id")
        // The server atomically replaces this session's previous registration.
        checked = session to id
        return id
    }
}
