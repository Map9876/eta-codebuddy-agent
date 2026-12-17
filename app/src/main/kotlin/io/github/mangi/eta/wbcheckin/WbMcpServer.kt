package io.github.mangi.eta.wbcheckin

import android.content.Context
import io.github.mangi.eta.agent.mcp.server.McpHttpResponse
import io.github.mangi.eta.agent.mcp.server.McpHttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress

/**
 * 本地 MCP Server：把 CDP 抓包暴露为标准 MCP 工具 `cdp_capture`，
 * 让 ETA 对话里的 AI 能直接调用"抓手机浏览器网络请求/DOM"并分析。
 *
 * 接入：在 ETA「MCP 服务器」里添加 http://127.0.0.1:8899/mcp（loopback，无需鉴权）。
 * 零改 ETA 核心代码，纯新增；复用 ETA 自带 McpHttpServer。
 */
internal class WbMcpServer(private val context: Context) {
    private var server: McpHttpServer? = null
    private val cdp = CdpCapture()
    @Volatile private var subscription: CdpCapture.Subscription? = null

    fun start(port: Int = 8899) {
        if (server != null) return
        server = McpHttpServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            port = port,
            handler = { req -> handle(req.body) },
        ).start()
    }

    fun stop() {
        server?.close()
        server = null
    }

    fun port(): Int = server?.port ?: 8899

    private fun handle(body: ByteArray): McpHttpResponse {
        val msg = runCatching { JSONObject(String(body, Charsets.UTF_8)) }
            .getOrDefault(JSONObject())
        val id = msg.opt("id") ?: JSONObject.NULL
        val method = msg.optString("method")
        val params = msg.optJSONObject("params") ?: JSONObject()

        val result: JSONObject = when (method) {
            "initialize" -> JSONObject()
                // 对齐 ETA 客户端 McpProtocolMode.LATEST = 2026-07-28。
                .put("protocolVersion", "2026-07-28")
                .put("capabilities", JSONObject().put("tools", JSONObject()))
                .put("serverInfo", JSONObject().put("name", "workbuddy-cdp").put("version", "1.0"))
            "notifications/initialized" -> return McpHttpResponse(202)
            "tools/list" -> JSONObject().put("tools", JSONArray()
                .put(toolSchema())
                .put(browserAgentSchema()))
            "tools/call" -> callTool(params)
            else -> return jsonRpcError(id, -32601, "Method not found: $method")
        }
        return McpHttpResponse(
            status = 200,
            body = JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString(),
        )
    }

    private fun toolSchema(): JSONObject = JSONObject()
        .put("name", "cdp_capture")
        .put(
            "description",
            "抓手机浏览器的网络请求与 DOM：连远程调试端口(9222)。action=list 列页面；action=capture 立即抓包；" +
                "action=begin 在对话页显示开始/结束抓包圆按钮（让用户先去浏览器操作）；action=end 隐藏圆按钮。" +
                "订阅模式：action=subscribe_start 先 Network.enable 持续监听（不主动 reload），用户操作浏览器后 action=subscribe_stop 取这段真实操作产生的请求。",
        )
        .put(
            "inputSchema",
            JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("action", JSONObject().put("type", "string").put("enum", JSONArray(listOf("list", "capture", "begin", "end", "subscribe_start", "subscribe_stop"))))
                        .put("page_url", JSONObject().put("type", "string").put("description", "capture 时按 URL 子串选目标页；省略则取第一个"))
                        .put("capture_ms", JSONObject().put("type", "integer").put("description", "抓包窗口毫秒，默认 6000")),
                )
                .put("required", JSONArray(listOf("action"))),
        )

    private fun browserAgentSchema(): JSONObject = JSONObject()
        .put("name", "browser_agent")
        .put(
            "description",
            "用 ADB/CDP 控制手机浏览器自动探索全站（把浏览器当手脚）。一次调用可执行多个动作，" +
                "按顺序在同一 CDP 会话里跑完。动作：navigate(打开url)、evaluate(执行JS并取值)、" +
                "click(selector 或 text 点击)、input(selector+value 输入)、scroll(y 滚动)、" +
                "dom(取完整DOM)、links(取所有a链接)、network(取本次网络请求)、foreground(把浏览器切前台)、screenshot(截图,需浏览器前台)。" +
                "DOM/JS/网络在后台可用；只有 screenshot 需浏览器在前台（可先 foreground）。探索网站流程：navigate→dom/links→click→dom...，最后 network 拿接口。" +
                "url_hint 用于在多标签页中选目标（URL 子串）。",
        )
        .put(
            "inputSchema",
            JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("url_hint", JSONObject().put("type", "string").put("description", "选目标标签页的 URL 子串；空则第一个"))
                        .put("actions", JSONObject()
                            .put("type", "array")
                            .put("description", "要执行的动作数组，按顺序执行")
                            .put("items", JSONObject()
                                .put("type", "object")
                                .put("properties", JSONObject()
                                    .put("action", JSONObject().put("type", "string").put("enum", JSONArray(listOf("navigate", "evaluate", "click", "input", "scroll", "dom", "links", "network", "foreground", "screenshot"))))
                                    .put("url", JSONObject().put("type", "string"))
                                    .put("expression", JSONObject().put("type", "string"))
                                    .put("selector", JSONObject().put("type", "string"))
                                    .put("text", JSONObject().put("type", "string"))
                                    .put("value", JSONObject().put("type", "string"))
                                    .put("y", JSONObject().put("type", "integer"))
                                )
                                .put("required", JSONArray(listOf("action"))))),
                )
                .put("required", JSONArray(listOf("actions"))),
        )

    private fun callTool(params: JSONObject): JSONObject {
        val name = params.optString("name")
        if (name == "browser_agent") {
            val args = params.optJSONObject("arguments") ?: JSONObject()
            val hint = args.optString("url_hint")
            val actions = JSONArray().also { arr ->
                (args.optJSONArray("actions") ?: JSONArray()).let { src ->
                    for (i in 0 until src.length()) arr.put(src.optJSONObject(i) ?: continue)
                }
            }
            if (actions.length() == 0) return toolError("actions 不能为空")
            val browser = CdpBrowser(context)
            val results = runBlocking { browser.run(hint, (0 until actions.length()).map { actions.getJSONObject(it) }) }
            val arr = JSONArray().also { a ->
                results.forEach { r ->
                    a.put(JSONObject()
                        .put("action", r.action)
                        .put("ok", r.ok)
                        .put("detail", r.detail)
                        // 图片太大，单独标记；文本数据直接带
                        .put("data", if (r.action == "screenshot") "[base64 jpeg ${r.data.length} chars]" else r.data))
                }
            }
            return toolText(JSONObject().put("results", arr).toString(2))
        }
        if (name != "cdp_capture") {
            return toolError("Unknown tool: $name")
        }
        val args = params.optJSONObject("arguments") ?: JSONObject()
        return when (args.optString("action")) {
            "begin" -> {
                // AI 调起抓包：显示圆按钮 + 打开右侧网页栏，让用户选页/操作（UI 与 AI 同一状态源）。
                WbCaptureSession.showButtons()
                WbCaptureSession.setDrawerOpen(true)
                toolText("{\"ok\":true,\"msg\":\"对话页已显示抓包按钮并展开右侧网页栏；用户点选网页后点绿色开始，去浏览器操作，再点红色结束\"}")
            }
            "end" -> {
                WbCaptureSession.hideButtons()
                WbCaptureSession.setDrawerOpen(false)
                toolText("{\"ok\":true,\"msg\":\"抓包按钮与网页栏已收起\"}")
            }
            "subscribe_start" -> {
                val pages = runBlocking { cdp.listPages() }
                if (pages.isEmpty()) return toolError("未发现页面：确认浏览器开了 9222")
                val hint = args.optString("page_url")
                val target = pages.firstOrNull { hint.isNotBlank() && it.url.contains(hint, true) } ?: pages.first()
                WbCaptureSession.selectPage(target.title.ifBlank { target.url }, target.url)
                WbCaptureSession.setConnection(true, pages.size)
                WbCaptureSession.showButtons()
                val ok = runBlocking { WbCaptureSession.startCapture() }
                if (!ok) return toolError("订阅失败")
                toolText("{\"ok\":true,\"msg\":\"已订阅 ${target.url}（对话页红色按钮会呼吸提示），现在去浏览器操作，完成后点红色按钮或调用 subscribe_stop\"}")
            }
            "subscribe_stop" -> {
                if (!WbCaptureSession.state.value.subscribing) return toolError("没有进行中的订阅")
                // autoSend=false：结果作为本次 tool 返回值给 AI，不重复往对话发一条。
                val result = runBlocking { WbCaptureSession.stopCapture(autoSend = false) }
                toolText(JSONObject().put("ok", true).put("analysis_prompt", result).toString(2))
            }
            "list" -> {
                val pages = runBlocking { cdp.listPages() }
                val arr = JSONArray().also { a ->
                    pages.forEach { p ->
                        a.put(JSONObject().put("title", p.title).put("url", p.url).put("id", p.id))
                    }
                }
                toolText(JSONObject().put("pages", arr).put("count", pages.size).toString(2))
            }
            "capture" -> {
                val pages = runBlocking { cdp.listPages() }
                if (pages.isEmpty()) return toolError("未发现页面：确认手机浏览器开了远程调试 9222")
                val hint = args.optString("page_url")
                val target = pages.firstOrNull { hint.isNotBlank() && it.url.contains(hint, ignoreCase = true) }
                    ?: pages.first()
                val ms = args.optLong("capture_ms", 6000L).coerceIn(1000L, 30000L)
                val res = runBlocking { cdp.capture(target, ms) }
                val events = JSONArray().also { a ->
                    res.events.take(200).forEach { e ->
                        a.put(
                            JSONObject()
                                .put("type", e.type)
                                .put("method", e.method)
                                .put("url", e.url)
                                .put("status", e.status)
                                .put("mime", e.mimeType),
                        )
                    }
                }
                toolText(
                    JSONObject()
                        .put("page", target.url)
                        .put("event_count", res.events.size)
                        .put("events", events)
                        .put("dom_snippet", res.domSnippet.take(8000))
                        .put("error", res.error)
                        .toString(2),
                )
            }
            else -> toolError("action 必须是 list 或 capture")
        }
    }

    private fun toolText(text: String): JSONObject = JSONObject().put(
        "content", JSONArray().put(JSONObject().put("type", "text").put("text", text)),
    )

    private fun toolError(text: String): JSONObject = toolText("{\"error\":\"$text\"}").put("isError", true)

    private fun jsonRpcError(id: Any, code: Int, message: String): McpHttpResponse = McpHttpResponse(
        status = 200,
        body = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("error", JSONObject().put("code", code).put("message", message))
            .toString(),
    )
}
