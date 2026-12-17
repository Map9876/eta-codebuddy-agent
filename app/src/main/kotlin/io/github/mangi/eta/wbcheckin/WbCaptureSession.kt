package io.github.mangi.eta.wbcheckin

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 抓包会话：右侧页面栏、对话页圆按钮、MCP tool 三方共享的单一状态源。
 *
 * 流程（去文字、纯图标 UI）：连接 -> 选网页 -> 抓包 -> 结果直接作为消息发给 Agent。
 */
internal object WbCaptureSession {
    data class PageRef(val title: String, val url: String)

    data class State(
        val buttonsVisible: Boolean = false,   // MCP action=begin/end 控制的兼容显示
        val connected: Boolean = false,        // 9222 是否已连上（有页面）
        val pageCount: Int = 0,
        val selected: PageRef? = null,         // 当前选中的网页
        val capturing: Boolean = false,
        val drawerOpen: Boolean = false,       // 右侧抓包抽屉开关（由右上角顶栏图标控制）
        val lastResult: String = "",
        // 抓完立即把结果作为一条用户消息发给 Agent（深度结合，不用手点发送）
        val sendToAgent: String = "",
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    fun showButtons() { _state.value = _state.value.copy(buttonsVisible = true) }
    fun hideButtons() { _state.value = _state.value.copy(buttonsVisible = false, capturing = false) }
    fun setCapturing(v: Boolean) { _state.value = _state.value.copy(capturing = v) }
    fun setResult(text: String) { _state.value = _state.value.copy(lastResult = text, capturing = false) }

    /** 连接状态 + 页面数（探测结果）。 */
    fun setConnection(connected: Boolean, pageCount: Int) {
        _state.value = _state.value.copy(connected = connected, pageCount = pageCount)
    }

    /** 选中的一个网页。 */
    fun selectPage(title: String, url: String) {
        _state.value = _state.value.copy(selected = PageRef(title, url))
    }

    fun setDrawerOpen(v: Boolean) { _state.value = _state.value.copy(drawerOpen = v) }
    fun toggleDrawer() { _state.value = _state.value.copy(drawerOpen = !_state.value.drawerOpen) }

    /** 抓包完成：存结果并把文本放进 sendToAgent 供 UI 发一条消息给 Agent。 */
    fun finishCapture(result: String, autoSend: Boolean) {
        _state.value = _state.value.copy(
            lastResult = result,
            capturing = false,
            sendToAgent = if (autoSend) result else "",
        )
    }

    /** UI 消费 sendToAgent 后清空，避免重复发送。 */
    fun consumeSendToAgent(): String {
        val v = _state.value.sendToAgent
        if (v.isNotEmpty()) _state.value = _state.value.copy(sendToAgent = "")
        return v
    }

    /** 抓包结果 -> 发给 Agent 的消息：带明确的分析指令，Agent 收到即分析。 */
    fun buildAnalysisPrompt(res: CdpCapture.CaptureResult): String = buildString {
        append("请分析刚抓取的网页（网络请求 + DOM），说明网站结构、关键接口、以及可复刻的要点：\n")
        append("页面：${res.page.url}\n网络请求 ${res.events.size} 条\n")
        res.events.take(40).forEach { e -> append("${e.method} ${e.status} ${e.url}\n") }
        if (res.domSnippet.isNotBlank()) append("\nDOM:\n${res.domSnippet.take(3000)}")
    }
}
