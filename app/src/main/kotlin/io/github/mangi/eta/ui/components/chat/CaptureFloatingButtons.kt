package io.github.mangi.eta.ui.components.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.ui.components.pane.CaptureIcon
import io.github.mangi.eta.ui.components.pane.LinkIcon
import io.github.mangi.eta.wbcheckin.CdpCapture
import io.github.mangi.eta.wbcheckin.WbCaptureSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 对话页底部的两个抓包圆按钮（图标全部 Canvas 自绘，无文字、无软件图标）：
 *  - 连接：探测 9222，有页面即视为连上；连上后可点右侧栏选网页。
 *  - 抓包：对选中的网页抓包，结果直接作为消息发给 Agent（深度结合，无需手点发送）。
 */
@Composable
internal fun CaptureFloatingButtons() {
    val scope = rememberCoroutineScope()
    val state by WbCaptureSession.state.collectAsState()
    if (!state.buttonsVisible) return

    val green = Color(0xFF2F9E44)
    val red = Color(0xFFE5484D)
    val linkTint = if (state.connected) green else Color(0xFF9AA0A6)

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
        CaptureCircleButton(
            tint = linkTint,
            label = "连接",
            enabled = true,
            connected = state.connected,
        ) {
            scope.launch {
                val pages = withContext(Dispatchers.IO) { CdpCapture().listPages() }
                WbCaptureSession.setConnection(pages.isNotEmpty(), pages.size)
            }
        }
        Spacer(Modifier.width(12.dp))
        CaptureCircleButton(
            tint = red,
            label = "抓包",
            enabled = state.connected,
            connected = false,
        ) {
            scope.launch {
                WbCaptureSession.setCapturing(true)
                val pages = withContext(Dispatchers.IO) { CdpCapture().listPages() }
                val target = state.selected?.url?.let { sel -> pages.firstOrNull { it.url.contains(sel) || sel.contains(it.url) } }
                    ?: pages.firstOrNull()
                if (target != null) {
                    val res = withContext(Dispatchers.IO) { CdpCapture().capture(target, captureMs = 6_000) }
                    val summary = buildString {
                        append("页面：${res.page.url}\n网络请求 ${res.events.size} 条\n")
                        res.events.take(40).forEach { e -> append("${e.method} ${e.status} ${e.url}\n") }
                        if (res.domSnippet.isNotBlank()) append("\nDOM:\n${res.domSnippet.take(3000)}")
                    }
                    WbCaptureSession.finishCapture(summary, autoSend = true)
                } else {
                    WbCaptureSession.setConnection(false, 0)
                    WbCaptureSession.setCapturing(false)
                }
            }
        }
    }
}

@Composable
private fun CaptureCircleButton(tint: Color, label: String, enabled: Boolean, connected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .background(if (enabled) tint else tint.copy(alpha = 0.38f), CircleShape)
            .clickable(enabled = enabled, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (label == "连接") {
            LinkIcon(Modifier.size(26.dp), Color.White, connected = connected)
        } else {
            CaptureIcon(Modifier.size(26.dp), Color.White)
        }
    }
}
