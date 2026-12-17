package io.github.mangi.eta.wbcheckin

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 抓包会话（对话式订阅）：
 *  选网页 -> 点绿色"开始抓包" -> [订阅 Network.enable 持续记录] -> 用户去浏览器操作 ->
 *  回来点红色"结束并分析" -> 取这段真实操作产生的请求+DOM -> 作为消息发给 Agent 分析。
 *
 * 侧栏、对话页圆按钮、MCP tool 三方共享这一状态源。
 */
internal object WbCaptureSession {
    data class PageRef(val title: String, val url: String, val browser: String = "")

    data class State(
        val buttonsVisible: Boolean = false,  // MCP begin/end 控制的圆按钮显隐
        val connected: Boolean = false,
        val pageCount: Int = 0,
        val selected: PageRef? = null,      // 选中的网页（抓包目标）
        val subscribing: Boolean = false,   // 正在订阅（用户去浏览器操作）
        val capturing: Boolean = false,     // 兼容旧字段
        val drawerOpen: Boolean = false,
        val lastResult: String = "",
        // 抓完立即作为一条用户消息发给 Agent
        val sendToAgent: String = "",
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var cdp: CdpCapture? = null
    private var subscription: CdpCapture.Subscription? = null

    fun setConnection(connected: Boolean, pageCount: Int) {
        _state.value = _state.value.copy(connected = connected, pageCount = pageCount)
    }

    fun selectPage(title: String, url: String, browser: String = "") {
        _state.value = _state.value.copy(selected = PageRef(title, url, browser))
    }

    fun setDrawerOpen(v: Boolean) { _state.value = _state.value.copy(drawerOpen = v) }
    fun toggleDrawer() { _state.value = _state.value.copy(drawerOpen = !_state.value.drawerOpen) }
    fun setCapturing(v: Boolean) { _state.value = _state.value.copy(capturing = v) }
    fun showButtons() { _state.value = _state.value.copy(buttonsVisible = true) }
    fun hideButtons() { _state.value = _state.value.copy(buttonsVisible = false, subscribing = false) }

    /** 开始订阅：对选中页 Network.enable 持续记录（不主动 reload）。返回结果供调用方提示。 */
    suspend fun startCapture(): Boolean = withContext(Dispatchers.IO) {
        val sel = _state.value.selected ?: return@withContext false
        val engine = CdpCapture()
        // 用 URL 精确定位选中页（列表可能刷新，id 会变）
        val pages = engine.listPages()
        val target = pages.firstOrNull { it.url == sel.url || it.url.contains(sel.url) || sel.url.contains(it.url) }
            ?: pages.firstOrNull()
            ?: return@withContext false
        subscription?.let { runCatching { it.stop() } }
        subscription = engine.subscribe(target)
        cdp = engine
        _state.value = _state.value.copy(subscribing = true, selected = sel.copy(url = target.url))
        true
    }

    /** 结束订阅：取这段操作的请求+DOM，生成分析消息发给 Agent。 */
    suspend fun stopCapture(autoSend: Boolean = true): String = withContext(Dispatchers.IO) {
        val sub = subscription
        subscription = null
        val prompt = if (sub != null) {
            val res = sub.stop()
            buildAnalysisPrompt(res)
        } else {
            "抓包结束（未捕获到网络请求）。"
        }
        _state.value = _state.value.copy(
            subscribing = false,
            capturing = false,
            lastResult = prompt,
            sendToAgent = if (autoSend) prompt else "",
        )
        prompt
    }

    /** 直接抓一次（固定窗口），用于没走订阅的兼容路径。 */
    suspend fun captureOnce(captureMs: Long = 6_000): String = withContext(Dispatchers.IO) {
        val sel = _state.value.selected
        val engine = CdpCapture()
        val pages = engine.listPages()
        val target = if (sel != null) pages.firstOrNull { it.url == sel.url || sel.url.contains(it.url) } ?: pages.firstOrNull()
                     else pages.firstOrNull()
        if (target == null) {
            _state.value = _state.value.copy(connected = false, pageCount = 0)
            return@withContext ""
        }
        val res = engine.capture(target, captureMs)
        val prompt = buildAnalysisPrompt(res)
        _state.value = _state.value.copy(lastResult = prompt, sendToAgent = prompt)
        prompt
    }

    fun consumeSendToAgent(): String {
        val v = _state.value.sendToAgent
        if (v.isNotEmpty()) _state.value = _state.value.copy(sendToAgent = "")
        return v
    }

    /**
     * 抓包结果 -> 发给 Agent 的消息：明确要求"分析这个链接"，让 Agent 主动用 cdp_capture 工具
     * 对 URL 抓包/取 DOM 后再分析，而不是只被动看这条消息里可能为空的旧数据。
     */
    fun buildAnalysisPrompt(res: CdpCapture.CaptureResult): String {
        val url = res.page.url
        return buildString {
            append("请分析这个网站：$url\n")
            append("用 cdp_capture 工具对它抓包（action=capture，page_url 传此链接）拿到真实网络请求和 DOM，")
            append("然后说明：网站结构、关键接口（含请求方法/参数/返回）、以及可复刻的要点。\n")
            if (res.events.isNotEmpty()) {
                append("\n已附带本次抓到的 ${res.events.size} 条请求（供参考，若不足请自己再抓）：\n")
                res.events.take(60).forEach { e -> append("${e.method} ${e.status} ${e.url}\n") }
            }
            if (res.domSnippet.isNotBlank()) append("\nDOM:\n${res.domSnippet.take(4000)}")
        }
    }
}
