package io.github.mangi.eta.ui.components

import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.wbcheckin.WbTrustedHosts
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 首次连接陌生 host 的信任确认弹窗。
 *
 * 告警图标完全用 Canvas 自绘（橙色圆底 + 白色三角 + 感叹号），不使用 emoji。
 * 文案直白说明后果："连接后，你的对话记录会发送给此域名"。域名等宽、点击复制；
 * 证书指纹小字灰显。确认后由调用方把 host+指纹写入信任库。
 */
@Composable
internal fun WbTrustHostDialog(
    show: Boolean,
    host: String,
    certFingerprint: String?,
    onCancel: () -> Unit,
    onTrust: () -> Unit,
) {
    var retainedHost by remember { mutableStateOf(host) }
    var retainedFp by remember { mutableStateOf(certFingerprint) }
    if (show) {
        retainedHost = host
        retainedFp = certFingerprint
    }
    val normalized = WbTrustedHosts.normalize(retainedHost)

    GlassDialog(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        title = null,
        onDismissRequest = onCancel,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            WarningBadge()

            Text(
                text = "信任这个服务器？",
                style = MiuixTheme.textStyles.title3,
                color = MiuixTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "连接后，你在此应用中的对话记录会发送给这个域名。请确认它是你自己的服务器，陌生域名可能是钓鱼网站。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                textAlign = TextAlign.Center,
                lineHeight = 19.sp,
            )

            CopyableDomain(domain = normalized)

            val fpValue = retainedFp
            if (!fpValue.isNullOrBlank()) {
                Text(
                    text = "证书指纹  ${prettifyFingerprint(fpValue)}",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                )
            }

            DialogActions(
                confirmText = "信任并连接",
                onCancel = onCancel,
                onConfirm = onTrust,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** 橙色圆底 + 自绘白色警告三角 + 感叹号，带轻微入场缩放动画。 */
@Composable
private fun WarningBadge() {
    val enter by animateFloatAsState(targetValue = 1f, animationSpec = tween(240))
    val orange = Color(0xFFFF8A2B)
    val orangeSoft = Color(0x33FF8A2B)
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(72.dp)) {
        Canvas(modifier = Modifier.size((64 * enter).dp)) {
            val c = Offset(size.width / 2f, size.height / 2f)
            drawCircle(color = orangeSoft, radius = size.minDimension / 2f)
            drawCircle(color = orange, radius = size.minDimension / 2f - 3.dp.toPx(), style = Stroke(width = 2.5.dp.toPx()))
            // 警告三角
            val tri = Path().apply {
                moveTo(c.x, c.y - 17.dp.toPx())
                lineTo(c.x + 19.dp.toPx(), c.y + 14.dp.toPx())
                lineTo(c.x - 19.dp.toPx(), c.y + 14.dp.toPx())
                close()
            }
            drawPath(path = tri, color = orange, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
            // 感叹号：竖线 + 点
            drawLine(
                color = Color.White,
                start = Offset(c.x, c.y - 5.dp.toPx()),
                end = Offset(c.x, c.y + 4.dp.toPx()),
                strokeWidth = 3.dp.toPx(),
                cap = StrokeCap.Round,
            )
            drawCircle(color = Color.White, radius = 2.dp.toPx(), center = Offset(c.x, c.y + 9.dp.toPx()))
        }
    }
}

/** 域名等宽显示，点击复制并 toast 提示（手机端必须给点击复制路径）。 */
@Composable
private fun CopyableDomain(domain: String) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var copied by remember(domain) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) { delay(1200); copied = false }
    }
    val bg = MiuixTheme.colorScheme.surfaceContainer
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .drawBehind { drawRect(bg) }
            .clickable {
                @Suppress("DEPRECATION")
                clipboard.setText(AnnotatedString(domain))
                Toast.makeText(context, "域名已复制", Toast.LENGTH_SHORT).show()
                copied = true
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(
            text = if (copied) "已复制" else domain,
            style = MiuixTheme.textStyles.body2,
            color = if (copied) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
            fontFamily = FontFamily.Monospace,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

/** 把 64 位 hex 指纹折成两行、每两字符一组，便于肉眼核对。 */
private fun prettifyFingerprint(fp: String): String {
    val canon = WbTrustedHosts.canonical(fp)
    return canon.chunked(2).joinToString(":").chunked(48).joinToString("\n")
}
