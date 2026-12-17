package io.github.mangi.eta.wbcheckin

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 远程 Agent 控制客户端：只主动向中继发起 HTTPS 长轮询，不接受任何入站连接（不暴露端口）。
 * 命令用 AES-256-GCM 加密（WbCrypto），中继零知识转发；token 鉴权（X-Auth-Token）。
 * 前端/静态资源/API 一律不通过中继提供——中继只转发加密的 cmd/result。
 */
internal class WbRemoteClient(
    private val host: String,
    private val token: String,
    private val handler: CommandHandler,
) {
    /** 命令处理器：由 UI 层实现，把命令映射到 Agent 能力。 */
    interface CommandHandler {
        /** 返回 JSON 字符串作为结果明文（会被引擎加密后回传）。 */
        suspend fun handle(action: String, payload: JSONObject): String
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS) // 长轮询需 > 服务端等待时间
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    @Volatile private var running = false

    fun start() {
        if (running) return
        running = true
        scope.launch {
            while (running) {
                try { pollOnce() } catch (_: Throwable) { delay(3_000) }
            }
        }
    }

    fun stop() { running = false }

    private suspend fun pollOnce() = withContext(Dispatchers.IO) {
        val url = "$host/phone/poll"
        val req = Request.Builder().url(url).header("X-Auth-Token", token).get().build()
        val cmd = http.newCall(req).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) { running = false; return@withContext }
            if (resp.code == 204) return@withContext
            if (!resp.isSuccessful) return@withContext
            val body = resp.body?.string().orEmpty()
            runCatching { JSONObject(body) }.getOrNull()
        } ?: return@withContext

        val id = cmd.optString("id")
        val enc = cmd.optString("payload") // AES-GCM 密文（Base64）
        val plain = WbCrypto.decrypt(enc, token) ?: run {
            // 解密失败（无权限/篡改）：回传错误（也加密），不执行。
            val err = WbCrypto.encrypt("{\"ok\":false,\"error\":\"decrypt_failed\"}", token)
            postResult(id, err)
            return@withContext
        }
        val obj = runCatching { JSONObject(plain) }.getOrNull() ?: return@withContext
        val action = obj.optString("action")
        val payload = obj.optJSONObject("params") ?: JSONObject()
        val resultPlain = handler.handle(action, payload)
        val resultEnc = WbCrypto.encrypt(resultPlain, token)
        postResult(id, resultEnc)
    }

    private suspend fun postResult(id: String, encrypted: String) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("id", id).put("payload", encrypted).toString().toRequestBody(jsonType)
        val req = Request.Builder().url("$host/phone/result")
            .header("X-Auth-Token", token).post(body).build()
        http.newCall(req).execute().use { }
    }

    companion object {
        /**
         * 探测 host 的 TLS 证书指纹（叶证书 DER 的 SHA-256，冒号分隔大写 hex）。
         * 用于 TOFU 信任确认：首次连接显示给用户核对，之后比对是否变化。
         * 返回 null 表示无法取得（非 HTTPS / 网络失败 / 无证书）。
         */
        suspend fun probeCertFingerprint(host: String): String? = withContext(Dispatchers.IO) {
            val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).build()
            val url = "${WbTrustedHosts.normalize(host)}/health"
            val req = Request.Builder().url(url).head().build()
            client.newCall(req).execute().use { resp ->
                val cert = resp.handshake?.peerCertificates?.firstOrNull() ?: return@withContext null
                val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
                return@withContext digest.joinToString(":") { "%02X".format(it) }
            }
        }

        /**
         * 用一次性配对码换取会话 token（前端 URL 不携带密钥）。
         * @param host 中继域名（来自 deeplink 的 host 参数，可公开）
         * @param pairCode 一次性配对码（来自 deeplink 的 pair 参数）
         * @return token，失败返回 null
         */
        suspend fun exchangeToken(host: String, pairCode: String): String? = withContext(Dispatchers.IO) {
            val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).build()
            val body = JSONObject().put("code", pairCode).toString().toRequestBody(jsonType())
            val req = Request.Builder().url("$host/pair/exchange").post(body).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                runCatching { JSONObject(resp.body?.string().orEmpty()).optString("token") }
                    .getOrNull()?.takeIf { it.isNotBlank() }
            }
        }

        private fun jsonType() = "application/json; charset=utf-8".toMediaType()
    }
}
