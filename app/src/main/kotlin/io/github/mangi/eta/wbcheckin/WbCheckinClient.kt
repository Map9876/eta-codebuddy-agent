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
 * WorkBuddy 签到 HTTP 客户端 —— 逐口径移植自 codebuddy2apip/wb-plugin/daily_tasks.py。
 *
 * 关键口径（不要随意改，都是上游踩过的坑）：
 * - realm 分流：域名含 workbuddy.ai → global（无 /v2 前缀），否则 cn（带 /v2）。
 * - _common_headers 必带 X-CodeBuddy-Request:1（官方客户端风控闸门头）。
 * - refresh：POST /v2/plugin/auth/token/refresh，X-Refresh-Token + X-Auth-Refresh-Source:plugin；
 *   刷新响应 rotation 会返回全新的 access+refresh，必须都写回。
 * - checkin：global POST /billing/meter/daily-checkin；cn POST /v2/billing/meter/daily-checkin。
 * - 幂等码 10001/14001 = 今天已签到。
 */
internal class WbCheckinClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    sealed class CheckinResult {
        data class Ok(val msg: String) : CheckinResult()
        data class Already(val msg: String) : CheckinResult()
        data class Fail(val msg: String) : CheckinResult()
    }

    data class RefreshResult(val ok: Boolean, val msg: String, val account: WbAccount)

    private fun base(domain: String): String =
        if (domain.contains("workbuddy.ai", ignoreCase = true)) "https://www.workbuddy.ai"
        else "https://www.codebuddy.cn"

    private fun isGlobal(domain: String): Boolean =
        domain.contains("workbuddy.ai", ignoreCase = true)

    private fun commonHeaders(base: String, global: Boolean, uid: String): Map<String, String> =
        buildMap {
            put("X-Requested-With", "XMLHttpRequest")
            put("Origin", base)
            put("Referer", "$base/")
            put("User-Agent", UA)
            put("X-CodeBuddy-Request", "1")
            put("Accept-Language", if (global) "en-US" else "zh-CN")
            put("X-User-Id", uid)
            put("Content-Type", "application/json")
            put("Accept", "application/json")
        }

    /** 刷新 token；成功返回带新 token 的账号（含 rotation 写回）。 */
    suspend fun refresh(account: WbAccount): RefreshResult = withContext(Dispatchers.IO) {
        val b = base(account.domain)
        val g = isGlobal(account.domain)
        val headers = commonHeaders(b, g, account.id).toMutableMap().apply {
            put("X-Refresh-Token", account.refreshToken)
            put("X-Auth-Refresh-Source", "plugin")
            if (account.enterpriseId.isNotEmpty()) put("X-Enterprise-Id", account.enterpriseId)
        }
        val (code, body) = post("$b/v2/plugin/auth/token/refresh", "{}", headers)
        if (code == 200 && codeOf(body) in setOf(null, 0)) {
            val tok = body.optJSONObject("data")
                ?: body.optJSONObject("token")
                ?: body
            val at = tok.optString("accessToken").ifEmpty { tok.optString("access_token") }
            if (at.isEmpty()) return@withContext RefreshResult(false, "响应里没有 accessToken", account)

            val rt = tok.optString("refreshToken").ifEmpty { tok.optString("refresh_token") }
                .ifEmpty { account.refreshToken } // rotation：新 refresh 必写回，否则链断裂
            val now = System.currentTimeMillis()
            var exp = account.expiresAt
            val expRaw = tok.optLong("expiresAt", 0L)
            if (expRaw > 0) {
                exp = if (expRaw < 10_000_000_000L) expRaw * 1000 else expRaw
            } else {
                val expIn = tok.optLong("expiresIn", 0L)
                if (expIn > 0) exp = now + expIn * 1000
            }
            val updated = account.copy(
                accessToken = at,
                refreshToken = rt,
                expiresAt = exp,
                refreshedAt = now,
            )
            val msg = if (rt != account.refreshToken) "已刷新（含新 refresh token）" else "已刷新（响应未带新 refresh token）"
            return@withContext RefreshResult(true, msg, updated)
        }
        RefreshResult(false, "HTTP $code code=${codeOf(body)} ${msgOf(body)}", account)
    }

    fun needsRefresh(account: WbAccount): Boolean {
        if (account.expiresAt <= 0) return true
        return (account.expiresAt - System.currentTimeMillis()) < REFRESH_WINDOW_MS
    }

    /** 真签到。 */
    suspend fun checkin(account: WbAccount): CheckinResult = withContext(Dispatchers.IO) {
        val b = base(account.domain)
        val g = isGlobal(account.domain)
        val headers = commonHeaders(b, g, account.id).toMutableMap().apply {
            put("Authorization", "Bearer ${account.accessToken}")
        }
        // realm 路由：global 无 /v2，cn 带 /v2。
        val path = if (g) "/billing/meter/daily-checkin" else "/v2/billing/meter/daily-checkin"
        val (code, body) = post("$b$path", "{}", headers, retry = 1)
        val c = codeOf(body)
        if (code == 200 && c in setOf(null, 0)) return@withContext CheckinResult.Ok("签到成功")
        if (c in ALREADY_CODES) return@withContext CheckinResult.Already("今天已签到")
        CheckinResult.Fail("HTTP $code code=$c ${msgOf(body)}")
    }

    /**
     * 查询积分/资源余量：get-user-resource。
     * 响应结构（实测）：Response.Data.TotalDosage 或 Response.Data.Accounts[].CapacityRemain。
     * 这里做宽松解析：优先取 TotalDosage，再取各账户 CapacityRemain 求和。
     */
    data class CreditInfo(val total: String, val remain: String)

    suspend fun queryCredits(account: WbAccount): CreditInfo? = withContext(Dispatchers.IO) {
        val b = base(account.domain)
        val g = isGlobal(account.domain)
        val headers = commonHeaders(b, g, account.id).toMutableMap().apply {
            put("Authorization", "Bearer ${account.accessToken}")
        }
        val path = if (g) "/billing/meter/get-user-resource" else "/v2/billing/meter/get-user-resource"
        val bodyJson = "{\"PageNumber\":1,\"PageSize\":100,\"ProductCode\":\"p_tcaca\",\"Status\":[0,3]," +
            "\"PackageEndTimeRangeBegin\":\"2006-01-02 15:04:05\",\"PackageEndTimeRangeEnd\":\"2106-01-02 15:04:05\"}"
        val (code, doc) = post("$b$path", bodyJson, headers, retry = 1)
        if (code != 200) return@withContext null
        // 实际响应是 {"data":{"Response":{"Data":{TotalDosage, Accounts[...]}}}}}，需逐层下钻。
        val data = doc.optJSONObject("Response")?.optJSONObject("Data")
            ?: doc.optJSONObject("data")?.optJSONObject("Response")?.optJSONObject("Data")
            ?: doc.optJSONObject("data")?.optJSONObject("Data")
            ?: doc.optJSONObject("data")
            ?: return@withContext null

        // 积分带小数！用 BigDecimal 按原始字符串累加，避免 Double 精度误差和小数被抹掉。
        // CapacitySize=总量 / CapacityRemain=剩余 / CapacityUsed=已用；TotalDosage 是「已用剂量」不当总量。
        val accounts = data.optJSONArray("Accounts") ?: data.optJSONArray("accounts")
        var sizeSum = java.math.BigDecimal.ZERO
        var remainSum = java.math.BigDecimal.ZERO
        var hasSize = false
        var hasRemain = false
        if (accounts != null) {
            for (i in 0 until accounts.length()) {
                val a = accounts.optJSONObject(i) ?: continue
                val size = a.opt("CapacitySize") ?: a.opt("capacitySize")
                toDecimal(size)?.let { sizeSum = sizeSum.add(it); hasSize = true }
                val cap = a.opt("CapacityRemain") ?: a.opt("capacityRemain")
                toDecimal(cap)?.let { remainSum = remainSum.add(it); hasRemain = true }
            }
        }
        // 已用剂量：用户实际消耗（如 327.97）。TotalDosage 是「已用」，不是总量。
        val usedDec = toDecimal(data.opt("TotalDosage")) ?: java.math.BigDecimal.ZERO
        // 总量 = 剩余 + 已用（用户实际可用的总额），不再把所有账户 CapacitySize 求和——
        // 那会把各产品/过期账户叠加导致虚高（显示 3000+ 而实际可用仅 1121.03）。
        val totalDec = remainSum.add(usedDec)
        val total = if (hasRemain) formatNum(totalDec) else "—"
        // remain = 可用积分（用户真正能花的，如 1121.03）。
        val remain = if (hasRemain) formatNum(remainSum) else "—"
        CreditInfo(total, remain)
    }

    /** 按原始字符串转 BigDecimal，保留上游给的小数位。 */
    private fun toDecimal(v: Any?): java.math.BigDecimal? = when (v) {
        is java.math.BigDecimal -> v
        is Number -> runCatching { java.math.BigDecimal(v.toString()) }.getOrNull()
        is String -> runCatching { java.math.BigDecimal(v.trim()) }.getOrNull()
        else -> null
    }

    /** 原样显示：去掉尾部无意义的 0，但保留真实小数（如 1300.5 不被抹成 1300）。 */
    private fun formatNum(v: java.math.BigDecimal): String {
        val plain = v.stripTrailingZeros().toPlainString()
        return if (v.toDouble() >= 10000) {
            val w = v.divide(java.math.BigDecimal(10000), 2, java.math.RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString()
            "${w}万"
        } else plain
    }

    /** POST JSON；网络异常重试一次；失败返回 code=-1。 */
    private fun post(url: String, json: String, headers: Map<String, String>, retry: Int = 1): Pair<Int, JSONObject> {
        var lastCode = -1
        var lastBody = JSONObject()
        repeat(retry + 1) { attempt ->
            try {
                val body = json.toRequestBody(JSON_MEDIA)
                val req = Request.Builder().url(url).post(body).apply {
                    headers.forEach { (k, v) -> addHeader(k, v) }
                }.build()
                http.newCall(req).execute().use { resp ->
                    lastCode = resp.code
                    val text = resp.body?.string().orEmpty()
                    lastBody = runCatching { JSONObject(text) }
                        .getOrDefault(JSONObject().put("_raw", text.take(300)))
                }
                if (lastCode > 0) return@repeat // 传输层成功即不重试（业务码交给上层判断）
            } catch (e: Exception) {
                lastCode = -1
                lastBody = JSONObject().put("_transport", (e.message ?: e.javaClass.simpleName).take(300))
            }
            if (attempt < retry) Thread.sleep(800)
        }
        return lastCode to lastBody
    }

    private fun codeOf(body: JSONObject): Int? {
        val c = body.opt("code")
        if (c is Int) return c
        val err = body.optJSONObject("error") ?: return null
        val d = err.optJSONObject("data") ?: return null
        val dc = d.opt("code")
        return if (dc is Int) dc else null
    }

    private fun msgOf(body: JSONObject): String {
        body.optString("_transport").takeIf { it.isNotEmpty() }?.let { return it }
        val err = body.optJSONObject("error")
        err?.optJSONObject("data")?.optString("msg")?.takeIf { it.isNotEmpty() }?.let { return it.take(120) }
        err?.optString("message")?.takeIf { it.isNotEmpty() }?.let { return it.take(120) }
        return body.optString("_raw").take(120)
    }

    companion object {
        private const val UA = "CLI/2.63.2 CodeBuddy/2.63.2"
        private const val REFRESH_WINDOW_MS = 2L * 3600 * 1000
        private val ALREADY_CODES = setOf(10001, 14001)
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
