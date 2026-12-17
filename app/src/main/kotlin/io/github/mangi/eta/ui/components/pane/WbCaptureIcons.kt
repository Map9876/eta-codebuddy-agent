package io.github.mangi.eta.ui.components.pane

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke

/** 全部图标用 Canvas 路径自绘：无 emoji、无 drawable、无软件图标。 */

/** 连接：两枚相扣的链环。connected=true 时闭合高亮，false 时断开灰。 */
@Composable
internal fun LinkIcon(modifier: Modifier, color: Color, connected: Boolean) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val s = minOf(w, h)
        val r = s * 0.17f
        val gap = s * 0.05f
        val cy = h / 2f
        // 左环
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.08f, cy - r),
            size = androidx.compose.ui.geometry.Size(s * 0.46f, r * 2f),
            cornerRadius = CornerRadius(r),
            style = Stroke(width = s * 0.09f),
        )
        // 右环
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.46f, cy - r),
            size = androidx.compose.ui.geometry.Size(s * 0.46f, r * 2f),
            cornerRadius = CornerRadius(r),
            style = Stroke(width = s * 0.09f),
        )
        // 未连接：中间画断口斜线
        if (!connected) {
            drawLine(color, Offset(w * 0.42f, cy - r * 0.8f), Offset(w * 0.58f, cy + r * 0.8f), strokeWidth = s * 0.07f, cap = StrokeCap.Round)
        }
    }
}

/** 抓包：一只眼睛 + 中心准星，表示"抓取页面网络"。 */
@Composable
internal fun CaptureIcon(modifier: Modifier, color: Color) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val s = minOf(w, h)
        val cx = w / 2f; val cy = h / 2f
        val eyeW = s * 0.78f; val eyeH = s * 0.44f
        // 眼形（两条对称弧拼成的杏仁）
        val path = Path().apply {
            moveTo(cx - eyeW / 2f, cy)
            quadraticBezierTo(cx, cy - eyeH * 1.6f, cx + eyeW / 2f, cy)
            quadraticBezierTo(cx, cy + eyeH * 1.6f, cx - eyeW / 2f, cy)
            close()
        }
        drawPath(path, color, style = Stroke(width = s * 0.08f))
        // 瞳孔
        drawCircle(color, radius = s * 0.12f, center = Offset(cx, cy))
    }
}

/** 页面：一张带折角的纸/ globe 风格圆 + 经纬线，表示"一个网页"。 */
@Composable
internal fun PageIcon(modifier: Modifier, color: Color) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val s = minOf(w, h)
        val cx = w / 2f; val cy = h / 2f
        val r = s * 0.38f
        drawCircle(color, radius = r, center = Offset(cx, cy), style = Stroke(width = s * 0.075f))
        // 竖中线
        drawLine(color, Offset(cx, cy - r), Offset(cx, cy + r), strokeWidth = s * 0.055f)
        // 横线
        drawLine(color, Offset(cx - r, cy), Offset(cx + r, cy), strokeWidth = s * 0.055f)
        // 椭圆纬线
        drawOval(
            color,
            topLeft = Offset(cx - r * 0.55f, cy - r),
            size = androidx.compose.ui.geometry.Size(r * 1.1f, r * 2f),
            style = Stroke(width = s * 0.055f),
        )
    }
}

/** 远程连接：一个节点向外发散信号，连接时高亮。 */
@Composable
internal fun RemoteStatusIcon(modifier: Modifier, color: Color, connected: Boolean) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val cx = w / 2f; val cy = h * 0.66f
        val sw = if (connected) size.minDimension * 0.085f else size.minDimension * 0.06f
        // 底部节点
        drawCircle(color, radius = size.minDimension * 0.07f, center = Offset(cx, cy))
        // 三条发散弧（自上辐射）
        val arcs = listOf(size.minDimension * 0.19f, size.minDimension * 0.31f, size.minDimension * 0.43f)
        arcs.forEach { r ->
            drawArc(
                color = color,
                startAngle = 210f,
                sweepAngle = 120f,
                useCenter = false,
                topLeft = Offset(cx - r, cy - r),
                size = androidx.compose.ui.geometry.Size(r * 2f, r * 2f),
                style = Stroke(width = sw, cap = StrokeCap.Round),
            )
        }
    }
}

/** 浏览器窗口 + 向右箭头：引导"去浏览器打开网页"。 */
@Composable
internal fun BrowserArrowIcon(modifier: Modifier, color: Color) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val s = minOf(w, h)
        // 窗口
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.08f, h * 0.12f),
            size = androidx.compose.ui.geometry.Size(s * 0.62f, s * 0.56f),
            cornerRadius = CornerRadius(s * 0.07f),
            style = Stroke(width = s * 0.06f),
        )
        drawLine(color, Offset(w * 0.08f, h * 0.27f), Offset(w * 0.70f, h * 0.27f), strokeWidth = s * 0.05f)
        // 箭头
        val ay = h * 0.78f
        drawLine(color, Offset(w * 0.42f, ay), Offset(w * 0.92f, ay), strokeWidth = s * 0.07f, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.74f, ay - s * 0.12f), Offset(w * 0.92f, ay), strokeWidth = s * 0.07f, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.74f, ay + s * 0.12f), Offset(w * 0.92f, ay), strokeWidth = s * 0.07f, cap = StrokeCap.Round)
    }
}

/** 对勾：选中态标记。 */
@Composable
internal fun CheckIcon(modifier: Modifier, color: Color) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        drawLine(
            color,
            Offset(w * 0.2f, h * 0.52f),
            Offset(w * 0.45f, h * 0.75f),
            strokeWidth = h * 0.09f, cap = StrokeCap.Round,
        )
        drawLine(
            color,
            Offset(w * 0.45f, h * 0.75f),
            Offset(w * 0.82f, h * 0.28f),
            strokeWidth = h * 0.09f, cap = StrokeCap.Round,
        )
    }
}
