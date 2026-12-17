package io.github.mangi.eta.wbcheckin

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 程序化抓包会话状态：对话页底部圆按钮与 MCP tool 共享。
 * - buttonsVisible：是否显示「开始/结束抓包」圆按钮（由 MCP tool action=begin/end 触发）
 * - capturing：是否正在抓包窗口内
 * - lastResult：最近一次抓包结果摘要（交 AI / 展示）
 */
internal object WbCaptureSession {
    data class State(
        val buttonsVisible: Boolean = false,
        val capturing: Boolean = false,
        val lastResult: String = "",
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    fun showButtons() { _state.value = _state.value.copy(buttonsVisible = true) }
    fun hideButtons() { _state.value = _state.value.copy(buttonsVisible = false, capturing = false) }
    fun setCapturing(v: Boolean) { _state.value = _state.value.copy(capturing = v) }
    fun setResult(text: String) { _state.value = _state.value.copy(lastResult = text, capturing = false) }
}
