package io.github.mangi.eta.wbcheckin

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 对话连接类错误提示（跨模块信号）：当对话因网络/后台被杀中断时，
 * 由 AgentAppState 报告，WorkBuddy 页订阅后弹出"去电量设置开后台运行"的引导框。
 */
internal object WbErrorHint {
    data class Hint(val message: String, val code: String)

    private val _hint = MutableStateFlow<Hint?>(null)
    val hint: StateFlow<Hint?> = _hint

    /** 判定是否连接类错误（网络/中断/网关），排除业务错误码。 */
    fun isConnectionError(err: String?): Boolean {
        if (err.isNullOrBlank()) return false
        val lower = err.lowercase()
        // 命中这些视为连接类（后台被杀/网络断），触发后台保活引导。
        return listOf(
            "502", "503", "504", "timeout", "timed out", "connection", "connect",
            "network", "中断", "断开", "eof", "socket", "stream", "unavailable",
        ).any { lower.contains(it) }
    }

    fun reportConnectionError(err: String) {
        _hint.value = Hint(
            message = "对话连接中断（可能是后台被系统冻结或网络波动）。\n\n请在手机「设置 → 应用 → 电量/后台」里允许本 App 后台运行、自启动，并关闭电池优化。",
            code = "CONNECTION",
        )
    }

    fun clear() { _hint.value = null }
}
