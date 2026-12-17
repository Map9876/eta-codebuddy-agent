package io.github.mangi.eta.wbcheckin

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 远程控制连接状态（全局，供左侧栏显示）。connected=true 表示已连上中继服务器。 */
internal object WbRemoteStatus {
    data class Status(val connected: Boolean = false, val host: String = "")

    private val _state = MutableStateFlow(Status())
    val state: StateFlow<Status> = _state

    fun connected(host: String) { _state.value = Status(true, host) }
    fun disconnected() { _state.value = Status() }
}
