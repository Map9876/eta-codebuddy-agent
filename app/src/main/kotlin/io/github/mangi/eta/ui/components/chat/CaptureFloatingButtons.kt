package io.github.mangi.eta.ui.components.chat

import android.widget.Toast
import androidx.compose.foundation.Image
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.wbcheckin.CdpCapture
import io.github.mangi.eta.wbcheckin.WbCaptureSession
import kotlinx.coroutines.launch

/**
 * 对话页底部的程序化抓包圆按钮：由 MCP tool action=begin 显示、action=end 隐藏。
 * 点「开始抓包」→ 固定窗口抓一次并把结果存 WbCaptureSession.lastResult（AI 可读取）；
 * 点「结束抓包」→ 隐藏按钮。
 */
@Composable
internal fun CaptureFloatingButtons() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val state by WbCaptureSession.state.collectAsState()
    if (!state.buttonsVisible) return

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
        CaptureCircleButton(color = Color(0xFF2F6FEB), label = "开始抓包") {
            scope.launch {
                WbCaptureSession.setCapturing(true)
                val pages = CdpCapture().listPages()
                if (pages.isNotEmpty()) {
                    val res = CdpCapture().capture(pages.first(), captureMs = 6_000)
                    val summary = buildString {
                        append("页面 ${res.page.url}\n网络事件 ${res.events.size} 条\n")
                        res.events.take(30).forEach { e -> append("${e.method} ${e.status} ${e.url}\n") }
                        if (res.domSnippet.isNotBlank()) append("\nDOM:\n${res.domSnippet.take(2000)}")
                    }
                    WbCaptureSession.setResult(summary)
                    Toast.makeText(context, "抓包完成：${res.events.size} 条请求已记录，点发送让 AI 分析", Toast.LENGTH_LONG).show()
                } else {
                    WbCaptureSession.setResult("无页面：请用 Kimi 打开网页并确认远程调试开启")
                    Toast.makeText(context, "无页面：请用 Kimi 打开网页并确认远程调试开启", Toast.LENGTH_LONG).show()
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        CaptureCircleButton(color = Color(0xFFE5484D), label = "结束抓包") {
            WbCaptureSession.hideButtons()
        }
    }
}

@Composable
private fun CaptureCircleButton(color: Color, label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .background(color, CircleShape)
            .clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_notification),
            contentDescription = label,
            modifier = Modifier.size(22.dp),
        )
    }
}
