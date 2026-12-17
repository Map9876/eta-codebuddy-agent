package io.github.mangi.eta.wbcheckin

import android.content.Context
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
 * CDP 浏览器自动化引擎 —— 让 Agent 把手机浏览器当"手脚"：打开网页、点击、输入、滚动、
 * 读 DOM、取链接、抓网络请求，从而自动探索全站。等价于把 agent-browser 的能力搬到手机本地浏览器。
 *
 * 关键约束（真机实测口径）：
 * - DOM / Runtime.evaluate / 网络请求：后台也能做（CDP 直接操作渲染进程，不依赖窗口可见）。
 * - 截图（Page.captureScreenshot）与真实坐标点击（Input.dispatchMouseEvent）：需页面在前台可见，
 *   否则拿到空白/不生效。因此探索主力用 DOM/JS，截图走 select 前台的短暂窗口。
 *
 * 连接：复用 adb forward 的 9222（或浏览器自身 --remote-debugging-port）。纯 OkHttp，无额外依赖。
 */
internal class CdpBrowser(
    private val context: Context? = null,
    private val debugHost: String = "127.0.0.1",
    private val debugPort: Int = 9222,
) {
    data class ActionResult(
        val ok: Boolean,
        val action: String,
        val detail: String = "",
        val data: String = "",
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

    /** 一次 CDP 会话：维持 WebSocket，用 id->Deferred 关联命令与响应。 */
    private class Session(val ws: WebSocket) {
        val seq = AtomicInteger(0)
        val pending = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()
        @Volatile var closed = false

        fun send(method: String, params: JSONObject? = null): CompletableDeferred<JSONObject> {
            val id = seq.incrementAndGet()
            val d = CompletableDeferred<JSONObject>()
            pending[id] = d
            val msg = JSONObject().put("id", id).put("method", method)
            if (params != null) msg.put("params", params)
            ws.send(msg.toString())
            return d
        }

        suspend fun call(method: String, params: JSONObject? = null, timeoutMs: Long = 8_000): JSONObject =
            withTimeout(timeoutMs) { send(method, params).await() }
    }

    /** 列出可连接的页面（type=page）。 */
    suspend fun listPages(): List<CdpCapture.PageInfo> = CdpCapture(debugHost, debugPort).listPages()

    /** 选目标页：优先 URL 子串匹配，否则第一个 page。 */
    private fun pick(pages: List<CdpCapture.PageInfo>, urlHint: String): CdpCapture.PageInfo? =
        if (urlHint.isNotBlank()) pages.firstOrNull { it.url.contains(urlHint, true) } ?: pages.firstOrNull()
        else pages.firstOrNull()

    /**
     * 执行一串 CDP 动作（在一次会话内跑完，避免每条命令重连）。
     * actions: navigate/click/input/scroll/evaluate/dom/links/screenshot/network
     */
    suspend fun run(urlHint: String, actions: List<JSONObject>): List<ActionResult> = withContext(Dispatchers.IO) {
        val pages = listPages()
        val target = pick(pages, urlHint)
            ?: return@withContext listOf(ActionResult(false, "connect", "未发现页面：确认浏览器开了 9222"))
        if (target.webSocketDebuggerUrl.isBlank()) {
            return@withContext listOf(ActionResult(false, "connect", "页面无 webSocketDebuggerUrl"))
        }

        val pending = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()
        val seq = AtomicInteger(0)
        val events = JSONArray()
        var session: WebSocket? = null
        var domText = ""

        fun send(method: String, params: JSONObject?): CompletableDeferred<JSONObject> {
            val id = seq.incrementAndGet()
            val d = CompletableDeferred<JSONObject>()
            pending[id] = d
            val msg = JSONObject().put("id", id).put("method", method)
            if (params != null) msg.put("params", params)
            session?.send(msg.toString()) ?: d.completeExceptionally(IllegalStateException("ws not ready"))
            return d
        }
        suspend fun call(method: String, params: JSONObject? = null, timeoutMs: Long = 8_000): JSONObject =
            withTimeout(timeoutMs) { send(method, params).await() }

        val opened = CompletableDeferred<Unit>()
        val listener = object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) { session = ws; opened.complete(Unit) }
            override fun onMessage(ws: WebSocket, text: String) {
                val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
                if (msg.has("id")) {
                    pending.remove(msg.optInt("id"))?.complete(msg)
                } else {
                    when (msg.optString("method")) {
                        "Network.requestWillBeSent" -> events.put(
                            JSONObject().put("t", "req")
                                .put("m", msg.optJSONObject("params")?.optJSONObject("request")?.optString("method"))
                                .put("u", msg.optJSONObject("params")?.optJSONObject("request")?.optString("url")),
                        )
                        "Network.responseReceived" -> events.put(
                            JSONObject().put("t", "resp")
                                .put("s", msg.optJSONObject("params")?.optJSONObject("response")?.optInt("status"))
                                .put("u", msg.optJSONObject("params")?.optJSONObject("response")?.optString("url")),
                        )
                    }
                }
            }
            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (!opened.isCompleted) opened.completeExceptionally(t)
                pending.values.forEach { it.completeExceptionally(t) }
            }
        }
        val req = Request.Builder().url(target.webSocketDebuggerUrl)
            .header("Origin", "http://$debugHost:$debugPort").build()
        client.newWebSocket(req, listener)
        runCatching { withTimeout(8_000) { opened.await() } }.getOrElse {
            return@withContext listOf(ActionResult(false, "connect", "CDP 连接失败：${it.message}"))
        }

        val results = mutableListOf<ActionResult>()
        try {
            // 全程开网络监听（后台可用）
            runCatching { call("Network.enable") }
            runCatching { call("DOM.enable") }
            runCatching { call("Runtime.enable") }

            for (a in actions) {
                val op = a.optString("action")
                val r = when (op) {
                    "foreground" -> {
                        // 把浏览器切到前台（截图/真实坐标点击需要）。优先用当前 CDP 页 URL 推断包名。
                        val pkg = a.optString("package").ifBlank { guessBrowserPackage(pages) }
                        val ok = if (context != null && pkg.isNotBlank()) {
                            runCatching {
                                val bridge = WbAdbBridge(context)
                                if (bridge.isAvailable()) {
                                    bridge.exec("shell", "monkey", "-p", pkg, "1") is WbAdbBridge.Result.Ok
                                } else false
                            }.getOrDefault(false)
                        } else false
                        ActionResult(ok, "foreground", if (ok) "已把 $pkg 切到前台" else "前台失败：用 monkey 拉起 $pkg 未成功（可手动切到浏览器）")
                    }
                    "navigate" -> {
                        val url = a.optString("url")
                        val resp = call("Page.navigate", JSONObject().put("url", url))
                        ActionResult(resp.has("result"), "navigate", "已打开 $url")
                    }
                    "evaluate" -> {
                        val expr = a.optString("expression")
                        val resp = call("Runtime.evaluate", JSONObject()
                            .put("expression", expr).put("returnByValue", true).put("awaitPromise", true))
                        val value = resp.optJSONObject("result")?.optJSONObject("result")?.opt("value")
                        val text = when (value) {
                            is String -> value
                            is JSONObject, is JSONArray -> value.toString()
                            else -> value?.toString().orEmpty()
                        }
                        ActionResult(true, "evaluate", data = text.take(20000))
                    }
                    "click" -> {
                        // 用 JS 点击（后台可用，优先）；selector 或 text
                        val sel = a.optString("selector")
                        val text = a.optString("text")
                        val expr = if (sel.isNotBlank()) {
                            "(()=>{const e=document.querySelector(${js(sel)});if(!e)return 'no element';e.click();return 'clicked';})()"
                        } else {
                            "(()=>{const e=[...document.querySelectorAll('a,button,[role=button]')].find(x=>x.innerText?.includes(${js(text)}));if(!e)return 'no element';e.click();return 'clicked';})()"
                        }
                        val resp = call("Runtime.evaluate", JSONObject().put("expression", expr).put("returnByValue", true))
                        val v = resp.optJSONObject("result")?.optJSONObject("result")?.optString("value")
                        ActionResult(v == "clicked", "click", v.orEmpty())
                    }
                    "input" -> {
                        val sel = a.optString("selector"); val value = a.optString("value")
                        val expr = "(()=>{const e=document.querySelector(${js(sel)});if(!e)return 'no element';" +
                            "const p=e.tagName==='TEXTAREA'?'value':(e.getAttribute('contenteditable')!==null?'innerText':'value');" +
                            "e[p]=${js(value)};e.dispatchEvent(new Event('input',{bubbles:true}));return 'input';})()"
                        val resp = call("Runtime.evaluate", JSONObject().put("expression", expr).put("returnByValue", true))
                        ActionResult(true, "input", resp.optJSONObject("result")?.optJSONObject("result")?.optString("value").orEmpty())
                    }
                    "scroll" -> {
                        val y = a.optInt("y", 600)
                        call("Runtime.evaluate", JSONObject().put("expression", "window.scrollBy(0,$y)"))
                        ActionResult(true, "scroll", "滚动 $y")
                    }
                    "dom" -> {
                        val resp = call("DOM.getDocument", JSONObject().put("depth", -1))
                        val nodeId = resp.optJSONObject("result")?.optJSONObject("root")?.optInt("nodeId", -1) ?: -1
                        val html = if (nodeId > 0) {
                            call("DOM.getOuterHTML", JSONObject().put("nodeId", nodeId))
                                .optJSONObject("result")?.optString("outerHTML").orEmpty()
                        } else ""
                        domText = html
                        ActionResult(html.isNotBlank(), "dom", data = html.take(30000))
                    }
                    "links" -> {
                        val expr = "JSON.stringify([...document.querySelectorAll('a[href]')].map(a=>({t:a.innerText.trim().slice(0,80),u:a.href})).filter(x=>x.u))"
                        val resp = call("Runtime.evaluate", JSONObject().put("expression", expr).put("returnByValue", true))
                        val v = resp.optJSONObject("result")?.optJSONObject("result")?.optString("value").orEmpty()
                        ActionResult(true, "links", data = v.take(30000))
                    }
                    "network" -> ActionResult(true, "network", data = events.toString().take(30000))
                    "screenshot" -> {
                        // 需要前台：截图失败时明确返回错误，调用方可提示切前台
                        val resp = runCatching { call("Page.captureScreenshot", JSONObject().put("format", "jpeg").put("quality", 60), 6_000) }
                            .getOrNull()
                        val data = resp?.optJSONObject("result")?.optString("data").orEmpty()
                        ActionResult(data.isNotBlank(), "screenshot",
                            if (data.isBlank()) "截图失败：浏览器需在前台可见" else "截图成功",
                            data = data)
                    }
                    else -> ActionResult(false, op, "未知动作 $op")
                }
                results += r
            }
        } finally {
            runCatching { session?.close(1000, "done") }
        }
        results
    }

    private fun js(s: String) = JSONObject.quote(s)

    /** 从 CDP 页 URL / 版本信息推断浏览器包名（Kimi / 华为 / Chrome 常见值）。 */
    private fun guessBrowserPackage(pages: List<CdpCapture.PageInfo>): String {
        val any = pages.firstOrNull()?.url.orEmpty()
        return when {
            any.contains("kiwi", true) -> "com.kiwibrowser.browser"
            any.contains("huawei", true) -> "com.huawei.browser"
            any.contains("chrome", true) -> "com.android.chrome"
            else -> "com.kiwibrowser.browser" // 本机主力是 Kimi
        }
    }
}
