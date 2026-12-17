package io.github.mangi.eta.wbcheckin

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * CDP 抓包引擎 —— 连手机浏览器的 remote-debugging 端口（默认 9222），
 * 列出页面、抓网络请求与响应、取 DOM，结果结构化交 AI 分析。
 *
 * 设计原则（对应用户诉求）：
 * - 纯机械代码，不依赖模型调用；ETA 可在对话里把它当 tool 结果使用。
 * - 只抓"选中目标页"的数据，不镜像全部流量（省流量）。
 * - 连接层 self-contained：OkHttp WebSocket，无额外依赖。
 *
 * 真机前提：手机 Kimi/Chrome 浏览器以 --remote-debugging-port=9222 启动，
 * 或 root 下 adb forward / 直连其 remote-debugging unix socket。容器无 KVM，需真机验证。
 */
internal class CdpCapture(
    private val debugHost: String = "127.0.0.1",
    private val debugPort: Int = 9222,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build(),
) {
    data class PageInfo(val id: String, val title: String, val url: String, val webSocketDebuggerUrl: String)

    data class NetworkEvent(
        val type: String,          // request / response
        val url: String,
        val method: String = "",
        val status: Int = 0,
        val mimeType: String = "",
        val timeMs: Long = System.currentTimeMillis(),
    )

    data class CaptureResult(
        val page: PageInfo,
        val events: List<NetworkEvent>,
        val domSnippet: String,
        val error: String? = null,
    )

    /** 列出浏览器打开的所有页面（GET /json/list）。 */
    suspend fun listPages(): List<PageInfo> = withContext(Dispatchers.IO) {
        val url = "http://$debugHost:$debugPort/json/list"
        try {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val arr = JSONArray(resp.body?.string().orEmpty())
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val type = o.optString("type")
                    if (type != "page") return@mapNotNull null
                    PageInfo(
                        id = o.optString("id"),
                        title = o.optString("title"),
                        url = o.optString("url"),
                        webSocketDebuggerUrl = o.optString("webSocketDebuggerUrl"),
                    )
                }
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * 抓指定页面的网络请求 + DOM。
     * @param captureMs 抓包时长窗口（毫秒）
     */
    suspend fun capture(page: PageInfo, captureMs: Long = 6_000): CaptureResult = withContext(Dispatchers.IO) {
        if (page.webSocketDebuggerUrl.isBlank()) {
            return@withContext CaptureResult(page, emptyList(), "", "页面没有 webSocketDebuggerUrl（Chrome 136+ 可能不暴露）")
        }
        val events = ConcurrentHashMap<Int, NetworkEvent>()
        val seq = AtomicInteger(0)
        val domReady = CompletableDeferred<String>()
        val closed = CompletableDeferred<Unit>()
        val sendLock = Any()

        val listener = object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                send(ws, sendLock, seq, "Network.enable", null)
                send(ws, sendLock, seq, "DOM.enable", null)
                send(ws, sendLock, seq, "DOM.getDocument", JSONObject().put("depth", 4))
            }

            override fun onMessage(ws: WebSocket, text: String) {
                val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
                val method = msg.optString("method")
                val params = msg.optJSONObject("params") ?: JSONObject()
                when (method) {
                    "Network.requestWillBeSent" -> {
                        val req = params.optJSONObject("request") ?: return
                        val id = msg.optInt("id", seq.incrementAndGet())
                        events[id] = NetworkEvent(
                            type = "request",
                            url = req.optString("url"),
                            method = req.optString("method"),
                            mimeType = req.optString("type"),
                        )
                    }
                    "Network.responseReceived" -> {
                        val resp = params.optJSONObject("response") ?: return
                        val reqId = params.optString("requestId")
                        val hash = reqId.hashCode()
                        events[hash] = NetworkEvent(
                            type = "response",
                            url = resp.optString("url"),
                            status = resp.optInt("status"),
                            mimeType = resp.optString("mimeType"),
                        )
                    }
                    "DOM.documentUpdated" -> {
                        send(ws, sendLock, seq, "DOM.getOuterHTML", null)
                    }
                }
                // DOM.getDocument / getOuterHTML 的响应
                if (msg.has("result")) {
                    val result = msg.optJSONObject("result") ?: return
                    val html = result.optString("outerHTML")
                    if (html.isNotEmpty() && !domReady.isCompleted) {
                        domReady.complete(html.take(20_000))
                    }
                }
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                if (!closed.isCompleted) closed.complete(Unit)
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (!domReady.isCompleted) domReady.complete("")
                if (!closed.isCompleted) closed.complete(Unit)
            }
        }

        // Chrome 111+ 校验 WebSocket Origin：不带会被 403。
        // 真机 Kimi/Chrome 调试端口同样适用——这里带一个本地 origin 过校验。
        val request = Request.Builder()
            .url(page.webSocketDebuggerUrl)
            .header("Origin", "http://$debugHost:$debugPort")
            .build()
        val ws = client.newWebSocket(request, listener)
        val dom = runCatching { withTimeout(4_000) { domReady.await() } }.getOrDefault("")
        kotlinx.coroutines.delay(captureMs)
        runCatching { ws.close(1000, "done") }
        val sorted = events.values.sortedBy { it.timeMs }
        CaptureResult(page, sorted, dom)
    }

    /**
     * 订阅式抓包：连上后只发 Network.enable 持续累积事件，不主动 reload。
     * 用法：开始订阅 → 用户在浏览器里操作（打开页面/点击/滑动）→ stop() 取这段真实操作产生的请求。
     * 这对应「先订阅，操作完再通知抓刚才这段」的需求。
     */
    fun subscribe(page: PageInfo): Subscription {
        val events = ConcurrentHashMap<Int, NetworkEvent>()
        val seq = AtomicInteger(0)
        val sendLock = Any()
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        val wsHolder = arrayOfNulls<WebSocket>(1)
        val domRef = arrayOf("")
        val listener = object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                wsHolder[0] = ws
                // 订阅网络 + 取当前 DOM，不主动 reload（抓真实用户操作）。
                send(ws, sendLock, seq, "Network.enable", null)
                send(ws, sendLock, seq, "DOM.enable", null)
                send(ws, sendLock, seq, "DOM.getDocument", JSONObject().put("depth", 5))
            }
            override fun onMessage(ws: WebSocket, text: String) {
                val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
                // DOM 结果（getDocument/getOuterHTML 响应）
                if (msg.has("result")) {
                    val r = msg.optJSONObject("result")
                    val html = r?.optString("outerHTML").orEmpty()
                    if (html.isNotBlank()) domRef[0] = html.take(20_000)
                        .let { if (domRef[0].isBlank()) it else domRef[0] }
                    val root = r?.optJSONObject("root")
                    val nodeId = root?.optInt("nodeId", -1) ?: -1
                    if (nodeId > 0) send(ws, sendLock, seq, "DOM.getOuterHTML", JSONObject().put("nodeId", nodeId))
                }
                when (msg.optString("method")) {
                    "Network.requestWillBeSent" -> {
                        val req = msg.optJSONObject("params")?.optJSONObject("request") ?: return
                        val id = msg.optInt("id", seq.incrementAndGet())
                        events[id] = NetworkEvent(
                            type = "request", url = req.optString("url"),
                            method = req.optString("method"), mimeType = req.optString("type"),
                        )
                    }
                    "Network.responseReceived" -> {
                        val resp = msg.optJSONObject("params")?.optJSONObject("response") ?: return
                        val key = msg.optJSONObject("params")?.optString("requestId").hashCode()
                        events[key] = NetworkEvent(
                            type = "response", url = resp.optString("url"),
                            status = resp.optInt("status"), mimeType = resp.optString("mimeType"),
                        )
                    }
                }
            }
            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) { closed.set(true) }
        }
        val request = Request.Builder()
            .url(page.webSocketDebuggerUrl)
            .header("Origin", "http://$debugHost:$debugPort")
            .build()
        client.newWebSocket(request, listener)
        return Subscription(page, events, wsHolder, closed, domRef)
    }

    inner class Subscription internal constructor(
        val page: PageInfo,
        private val events: ConcurrentHashMap<Int, NetworkEvent>,
        private val wsHolder: Array<WebSocket?>,
        private val closed: java.util.concurrent.atomic.AtomicBoolean,
        private val domRef: Array<String> = arrayOf(""),
    ) {
        val isAlive: Boolean get() = !closed.get() && wsHolder[0] != null
        suspend fun stop(): CaptureResult = withContext(Dispatchers.IO) {
            runCatching { wsHolder[0]?.close(1000, "done") }
            closed.set(true)
            CaptureResult(page, events.values.sortedBy { it.timeMs }, domRef[0])
        }
    }

    private fun send(ws: WebSocket, lock: Any, seq: AtomicInteger, method: String, params: JSONObject?) {
        synchronized(lock) {
            val msg = JSONObject().put("id", seq.incrementAndGet()).put("method", method)
            if (params != null) msg.put("params", params)
            runCatching { ws.send(msg.toString()) }
        }
    }
}
