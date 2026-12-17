package io.github.mangi.eta.ui.components.chat

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.ui.components.pane.CaptureIcon
import io.github.mangi.eta.wbcheckin.WbCaptureSession
import kotlinx.coroutines.launch

/**
 * 对话页底部抓包圆按钮（对话式订阅，图标全自绘、无文字）：
 *  - 绿色：开始抓包（订阅选中网页的 Network），订阅中带呼吸动画，表示"去浏览器操作"。
 *  - 红色：结束并分析（取这段请求+DOM 生成分析消息发给 Agent）。
 * 未选中网页时绿按钮点击打开右侧网页栏去选页（由外层引导）。
 */
@Composable
internal fun CaptureFloatingButtons(onNeedPick: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val state by WbCaptureSession.state.collectAsState()
    // 选中网页或订阅中即显示按钮（无需等 AI 调 begin），MCP begin 也可强制显示。
    if (!state.buttonsVisible && state.selected == null && !state.subscribing) return

    val green = Color(0xFF2F9E44)
    val red = Color(0xFFE5484D)

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
        // 开始订阅（带呼吸动画表示"进行中"）
        val pulse by rememberInfiniteTransition().animateFloat(
            initialValue = 1f, targetValue = 1.08f,
            animationSpec = infiniteRepeatable(tween(700, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        )
        val recording = state.subscribing
        Box(
            modifier = Modifier
                .size(48.dp)
                .graphicsLayer { if (recording) { scaleX = pulse; scaleY = pulse } else { scaleX = 1f; scaleY = 1f } }
                .background(if (state.connected || recording) green else green.copy(alpha = 0.4f), CircleShape)
                .clickable {
                    scope.launch {
                        if (recording) return@launch // 已在订阅中
                        if (state.selected == null || !state.connected) { onNeedPick(); return@launch }
                        WbCaptureSession.startCapture()
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            CaptureIcon(Modifier.size(26.dp), Color.White)
        }
        Spacer(Modifier.width(12.dp))
        // 结束并分析
        Box(
            modifier = Modifier
                .size(48.dp)
                .background(if (recording) red else red.copy(alpha = 0.4f), CircleShape)
                .clickable(enabled = recording) {
                    scope.launch { WbCaptureSession.stopCapture(autoSend = true) }
                },
            contentAlignment = Alignment.Center,
        ) {
            StopIcon(Modifier.size(24.dp), Color.White)
        }
    }
}

@Composable
private fun StopIcon(modifier: Modifier, color: Color) {
    androidx.compose.foundation.Canvas(modifier) {
        val s = minOf(size.width, size.height)
        drawRoundRect(
            color = color,
            topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.26f, size.height * 0.26f),
            size = androidx.compose.ui.geometry.Size(s * 0.48f, s * 0.48f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(s * 0.08f),
        )
    }
}
