package dev.simlink.client.data

import dev.simlink.client.BuildConfig
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal class Status(val code: Int, val retry: Int? = null, val reason: String? = null) : IOException("HTTP $code")
internal class Notice(override val message: String) : IOException(message)

internal fun failure(problem: Throwable): String = when (problem) {
    is Notice -> problem.message
    is Status -> when (problem.code) {
        400 -> "请求内容有误，请检查输入"
        401 -> "登录已失效，请重新登录"
        403 -> "请求被拒绝，请检查服务器地址"
        404 -> "记录不存在，或服务器版本较旧"
        409 -> "状态已变化，请刷新后重试"
        429 -> problem.retry?.let { "请求频繁，请在 $it 秒后重试" } ?: "操作频繁，请稍后再试"
        503 -> "服务暂不可用，请检查服务器配置"
        else -> "请求失败（${problem.code}），请稍后再试"
    }
    else -> "暂时无法连接，请检查网络及服务器地址"
}

internal fun origin(input: String): String {
    val url = input.trim().toHttpUrlOrNull()
    if (url == null || !url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.encodedPath != "/" || url.query != null || url.fragment != null
    ) {
        throw Notice("请输入完整的 HTTPS 地址，不要包含账号、路径或参数")
    }
    return url.toString().removeSuffix("/")
}

internal interface Api {
    fun request(path: String, method: String = "GET", payload: JSONObject? = null): JSONObject
}

internal class HttpApi(val server: String, var cookie: String = "") : Api {
    private var csrf = ""
    init {
        require(server == origin(server))
    }

    override fun request(path: String, method: String, payload: JSONObject?): JSONObject {
        val request = Request.Builder().url("$server/api/v1$path")
            .header("User-Agent", "SIMLink/${BuildConfig.VERSION_NAME} (Android)")
            .header("Origin", server)
            .header("Cache-Control", "no-store")
        if (cookie.isNotBlank()) request.header("Cookie", cookie)
        if (csrf.isNotBlank() && method != "GET") request.header("X-CSRF-Token", csrf)
        val body = payload?.toString()?.toRequestBody("application/json".toMediaType())
            ?: if (method == "POST") ByteArray(0).toRequestBody() else null
        request.method(method, body)
        client.newCall(request.build()).execute().use { response ->
            if (!response.isSuccessful) {
                val reason = runCatching { JSONObject(response.peekBody(4096).string()).str("error") }.getOrNull()
                throw Status(response.code, response.header("Retry-After")?.toIntOrNull(), reason)
            }
            val json = JSONObject(response.body.string())
            if (path == "/auth/login" || path == "/auth/resume") {
                response.headers("Set-Cookie").firstOrNull { it.startsWith("__Host-simlink=") }
                    ?.let { cookie = it.substringBefore(';') }
                if (cookie.isBlank()) throw Notice("服务器未返回安全会话，请确认 HTTPS 配置")
            }
            if (path == "/auth/login" || path == "/auth/session") csrf = json.getString("csrfToken")
            return json
        }
    }
    private companion object {
        val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(18, TimeUnit.SECONDS).build()
    }
}

internal fun Api.post(path: String, payload: JSONObject? = null): JSONObject = request(path, "POST", payload)
internal fun Api.patch(path: String, payload: JSONObject): JSONObject = request(path, "PATCH", payload)
internal fun Api.remove(path: String): JSONObject = request(path, "DELETE")
internal fun Api.optional(path: String): JSONObject? = try {
    request(path)
} catch (e: Status) {
    if (e.code != 404) throw e
    null
}

// This only owns a freshly issued login. A failed restore must not revoke an existing session.
internal fun <T> Api.login(password: String, adopt: (String) -> T): T {
    post("/auth/login", JSONObject().put("password", password))
    try {
        return adopt(request("/auth/session").getString("id"))
    } catch (problem: Exception) {
        runCatching { post("/auth/logout") }
        throw problem
    }
}
