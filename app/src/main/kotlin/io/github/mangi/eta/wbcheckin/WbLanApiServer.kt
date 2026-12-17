package io.github.mangi.eta.wbcheckin

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 本地局域网 OpenAI 兼容 API —— 把登录后的 WorkBuddy 能力暴露给同一 Wi-Fi 下的其它手机 Agent。
 *  - GET  /v1/models            → 标准 OpenAI 模型列表（对方 agent 自动拉取，不用逐个复制）
 *  - POST /v1/chat/completions  → 透传请求体到 WorkBuddy（用本机登录 token，对方 key 留空）
 *  - GET  /health               → 存活检查
 * 仅监听私网；无鉴权（key 可空），对方填 http://<本机IP>:8890/v1 即可。
 */
internal class WbLanApiServer(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun newPool() = Executors.newCachedThreadPool { r ->
        Thread(r, "wb-lan-api").apply { isDaemon = true }
    }
    @Volatile private var pool = newPool()
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()
    private var serverSocket: ServerSocket? = null
    private var running = false

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    companion object {
        const val PORT = 8890
        /** 取本机局域网 IP（优先 192.168.* / 10.* 私网 Wi-Fi）。 */
        fun lanIp(): String? = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.name.contains("dummy", true) }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { addr ->
                    val h = addr.hostAddress ?: return@firstOrNull false
                    (h.startsWith("192.168.") || h.startsWith("10.") || h.matches(Regex("172\\.(1[6-9]|2\\d|3[01])\\..*")))
                        && addr is java.net.Inet4Address
                }?.hostAddress
        } catch (_: Throwable) { null }

        fun endpoint(): String = "http://${lanIp() ?: "192.168.x.x"}:$PORT/v1"
    }

    fun start() {
        if (running) return
        try {
            // 每次启动都重建线程池：stop() 会 shutdownNow，复用已关闭的池会导致重启后 accept 循环起不来。
            pool.shutdownNow()
            pool = newPool()
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress("0.0.0.0", PORT))
            serverSocket = ss
            running = true
            pool.execute {
                while (running) {
                    try {
                        val client = ss.accept()
                        pool.execute { handleClient(client) }
                    } catch (_: Throwable) {
                        if (!running) break
                    }
                }
            }
        } catch (_: Throwable) {
            running = false
        }
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Throwable) {}
        serverSocket = null
        pool.shutdownNow()
    }

    fun isRunning() = running

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 130_000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            // 请求行
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val pathWithQuery = parts[1]
            val path = pathWithQuery.substringBefore('?')
            // 头
            val headers = mutableMapOf<String, String>()
            var line: String?
            while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                val idx = line!!.indexOf(':')
                if (idx > 0) headers[line!!.substring(0, idx).trim().lowercase()] =
                    line!!.substring(idx + 1).trim()
            }
            val len = headers["content-length"]?.toIntOrNull() ?: 0
            val body = CharArray(len).let { buf ->
                var total = 0
                while (total < len) {
                    val n = reader.read(buf, total, len - total)
                    if (n < 0) break
                    total += n
                }
                String(buf, 0, total)
            }

            when {
                path == "/health" -> sendJson(socket, 200, "{\"ok\":true}")
                path == "/v1/models" || path == "/models" -> handleModels(socket)
                path == "/v1/chat/completions" || path == "/chat/completions" -> handleChat(socket, body, headers)
                else -> sendJson(socket, 404, "{\"error\":{\"message\":\"Not found\"}}")
            }
        } catch (_: Throwable) {
        } finally {
            try { socket.close() } catch (_: Throwable) {}
        }
    }

    /** /v1/models：返回 WorkBuddy 模型列表（标准 OpenAI 格式）。 */
    private fun handleModels(socket: Socket) {
        val account = WbTokenStore(context).loadAccounts().accounts.firstOrNull()
        if (account == null) {
            sendJson(socket, 401, "{\"error\":{\"message\":\"not logged in\"}}")
            return
        }
        val models = runCatching { kotlinx.coroutines.runBlocking { WbModelSetup.fetchModels(account) } }
            .getOrDefault(emptyList())
        val data = JSONArray()
        val fallback = listOf(WbModelSetup.WbModel("hy3", "Hy3", "x0.00"), WbModelSetup.WbModel("deepseek-v4-pro", "Deepseek-V4-Pro", "x0.51"))
        (models.ifEmpty { fallback }).forEach { m ->
            data.put(JSONObject()
                .put("id", m.id)
                .put("object", "model")
                .put("created", System.currentTimeMillis() / 1000)
                .put("owned_by", "workbuddy"))
        }
        val resp = JSONObject()
            .put("object", "list")
            .put("data", data)
        sendJson(socket, 200, resp.toString())
    }

    /** /v1/chat/completions：透传到 WorkBuddy，用本机 token。 */
    private fun handleChat(socket: Socket, body: String, headers: Map<String, String>) {
        val account = WbTokenStore(context).loadAccounts().accounts.firstOrNull()
        if (account == null) {
            sendJson(socket, 401, "{\"error\":{\"message\":\"not logged in\"}}")
            return
        }
        val b = if (account.domain.contains("workbuddy.ai", true)) "https://www.workbuddy.ai" else "https://www.codebuddy.cn"
        val req = Request.Builder()
            .url("$b/v2/chat/completions")
            .apply {
                addHeader("Authorization", "Bearer ${account.accessToken}")
                addHeader("User-Agent", "CLI/2.63.2 CodeBuddy/2.63.2")
                addHeader("X-CodeBuddy-Request", "1")
                addHeader("Content-Type", "application/json")
                // 对方若是流式，要求上游也流式（SDK 期望）
                headers["accept"]?.let { addHeader("Accept", it) }
            }
            .post(body.toRequestBody(jsonMedia))
            .build()
        try {
            http.newCall(req).execute().use { resp ->
                val code = resp.code
                val respBody = resp.body ?: run {
                    sendJson(socket, 502, "{\"error\":{\"message\":\"empty upstream body\"}}")
                    return
                }
                val contentType = respBody.contentType()?.toString() ?: "application/json"
                socket.getOutputStream().use { out ->
                    out.write("HTTP/1.1 $code ${reason(code)}\r\n".toByteArray())
                    out.write("Content-Type: $contentType\r\n".toByteArray())
                    out.write("Connection: close\r\n\r\n".toByteArray())
                    // 流式 text/event-stream 逐块透传
                    respBody.byteStream().use { input ->
                        val buf = ByteArray(8192)
                        var n: Int
                        while (input.read(buf).also { n = it } > 0) {
                            out.write(buf, 0, n)
                            out.flush()
                        }
                    }
                    out.flush()
                }
            }
        } catch (e: Exception) {
            sendJson(socket, 502, "{\"error\":{\"message\":\"upstream error: ${e.message?.take(100)}\"}}")
        }
    }

    private fun sendJson(socket: Socket, code: Int, json: String) {
        try {
            socket.getOutputStream().use { out: OutputStream ->
                val bytes = json.toByteArray(Charsets.UTF_8)
                out.write("HTTP/1.1 $code ${reason(code)}\r\n".toByteArray())
                out.write("Content-Type: application/json; charset=utf-8\r\n".toByteArray())
                out.write("Content-Length: ${bytes.size}\r\n".toByteArray())
                out.write("Connection: close\r\n\r\n".toByteArray())
                out.write(bytes)
                out.flush()
            }
        } catch (_: Throwable) {}
    }

    private fun reason(code: Int) = when (code) {
        200 -> "OK"; 401 -> "Unauthorized"; 404 -> "Not Found"; 502 -> "Bad Gateway"
        else -> "OK"
    }
}
