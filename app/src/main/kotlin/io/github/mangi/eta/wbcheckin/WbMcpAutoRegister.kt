package io.github.mangi.eta.wbcheckin

import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.repository.McpServerRepository

/**
 * CDP MCP 自动接入：开启抓包时，把本地 MCP Server 自动注册进 ETA 的 MCP 列表，
 * 用户无需手动复制地址。关闭时自动移除（省电、不留残留）。
 */
internal object WbMcpAutoRegister {
    const val SERVER_ID = "wb-cdp-local"
    const val URL = "http://127.0.0.1:8899/mcp"

    suspend fun ensureRegistered() {
        val repo = McpServerRepository
        if (repo.serverById(SERVER_ID) == null) {
            repo.add(
                McpServerSetting(
                    id = SERVER_ID,
                    name = "WorkBuddy 抓包",
                    url = URL,
                    enabled = true,
                )
            )
        }
    }

    suspend fun remove() {
        runCatching { McpServerRepository.delete(SERVER_ID) }
    }
}
