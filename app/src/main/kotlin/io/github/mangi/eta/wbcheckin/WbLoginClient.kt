package io.github.mangi.eta.wbcheckin

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * WorkBuddy 扫码登录 —— 完整移植自 codebuddy2apip/wb-plugin/oauth.py 的 OAuth 设备流。
 * 不再让用户导入 JSON：用户在页面点"扫码登录"→ 展示二维码(authUrl) → 轮询拿到 token → 自动存入私有存储。
 *
 * 端点（与 cmd/login/main.go 完全一致）：
 *   POST {base}/v2/plugin/auth/state?platform=CLI   → {state, authUrl}
 *   GET  {base}/v2/plugin/auth/token?state=<state>  → {accessToken, refreshToken, expiresIn, domain}
 *   GET  {base}/v2/plugin/login/account?state=<state>（Bearer）→ {uid, enterpriseId, nickname}
 */
internal class WbLoginClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS).build()

    data class StartResult(val ok: Boolean, val state: String, val authUrl: String, val realm: String, val error: String = "")
    sealed class PollResult {
        data class Pending(val message: String) : PollResult()
        data class Done(val account: WbAccount) : PollResult()
        data class Error(val message: String) : PollResult()
    }

    private fun base(realm: String) = if (realm == "global") "https://www.workbuddy.ai" else "https://copilot.tencent.com"
    private fun origin(realm: String) = if (realm == "global") "https://www.workbuddy.ai" else "https://www.codebuddy.cn"

    private fun headers(realm: String, token: String = "") = mapOf(
        "Content-Type" to "application/json",
        "Accept" to "application/json",
        "X-Requested-With" to "XMLHttpRequest",
        "User-Agent" to UA,
        "Origin" to origin(realm),
        "Referer" to origin(realm) + "/",
    ) + if (token.isNotEmpty()) mapOf("Authorization" to "Bearer $token") else emptyMap()

    private fun call(realm: String, method: String, path: String, body: String? = null, token: String = ""): Pair<Int, JSONObject> {
        val req = Request.Builder().url(base(realm) + path).apply {
            headers(realm, token).forEach { (k, v) -> addHeader(k, v) }
            if (method == "POST") post((body ?: "{}").toRequestBody(JSON_MEDIA))
            else get()
        }.build()
        return try {
            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                resp.code to runCatching { JSONObject(text) }.getOrDefault(JSONObject())
            }
        } catch (e: Exception) {
            -1 to JSONObject().put("_err", (e.message ?: e.javaClass.simpleName).take(200))
        }
    }

    /** 第一步：申请 state + authUrl（二维码内容）。 */
    suspend fun start(realmRaw: String): StartResult = withContext(Dispatchers.IO) {
        val realm = if (realmRaw.lowercase() in setOf("global", "ai", "intl", "overseas")) "global" else "cn"
        val (code, doc) = call(realm, "POST", "/v2/plugin/auth/state?platform=CLI")
        if (code < 0) return@withContext StartResult(false, "", "", realm, doc.optString("_err", "网络错误"))
        if (code >= 400 || doc.optInt("code", -1) != 0) {
            return@withContext StartResult(false, "", "", realm, "申请 state 失败：HTTP $code ${doc.optString("msg")}")
        }
        val data = doc.optJSONObject("data") ?: return@withContext StartResult(false, "", "", realm, "响应缺少 data")
        val state = data.optString("state")
        val authUrl = data.optString("authUrl")
        if (state.isEmpty() || authUrl.isEmpty()) {
            return@withContext StartResult(false, "", "", realm, "响应缺少 state / authUrl")
        }
        StartResult(true, state, authUrl, realm)
    }

    /** 轮询：第二步拿 token + 第三步取账号信息。 */
    suspend fun poll(state: String, realm: String): PollResult = withContext(Dispatchers.IO) {
        val (code, doc) = call(realm, "GET", "/v2/plugin/auth/token?state=" + java.net.URLEncoder.encode(state, "UTF-8"))
        if (code < 0) return@withContext PollResult.Pending("网络抖动，继续等待")
        if (code >= 500) return@withContext PollResult.Error("上游错误 HTTP $code")
        if (code >= 400 || doc.optInt("code", -1) != 0) {
            val msg = doc.optString("msg").ifEmpty { "等待扫码 / 确认登录…" }
            return@withContext PollResult.Pending(msg)
        }
        val tok = doc.optJSONObject("data") ?: return@withContext PollResult.Pending("等待扫码 / 确认登录…")
        val access = tok.optString("accessToken")
        if (access.isEmpty()) return@withContext PollResult.Pending("等待扫码 / 确认登录…")

        val (st2, adoc) = call(realm, "GET", "/v2/plugin/login/account?state=" + java.net.URLEncoder.encode(state, "UTF-8"), token = access)
        val acct = if (st2 == 200 && adoc.optInt("code", -1) == 0) adoc.optJSONObject("data") ?: JSONObject() else JSONObject()
        val uid = acct.optString("uid")
        if (uid.isEmpty()) return@withContext PollResult.Error("已拿到 token 但取不到 uid，请重试")

        val expiresIn = tok.optLong("expiresIn", 5184000L)
        val account = WbAccount(
            id = uid,
            uid = uid,
            domain = tok.optString("domain").ifEmpty { if (realm == "global") "workbuddy.ai" else "codebuddy.cn" },
            accessToken = access,
            refreshToken = tok.optString("refreshToken"),
            tokenType = "Bearer",
            enterpriseId = acct.optString("enterpriseId"),
            nickname = acct.optString("nickname"),
            expiresAt = System.currentTimeMillis() + expiresIn * 1000,
        )
        PollResult.Done(account)
    }

    companion object {
        private const val UA = "CLI/2.63.2 CodeBuddy/2.63.2"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
