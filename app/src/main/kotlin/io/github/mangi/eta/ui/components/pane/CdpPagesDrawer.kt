package io.github.mangi.eta.ui.components.pane

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.wbcheckin.CdpCapture
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 右侧滑出栏：列出 9222 上浏览器打开的所有页面（等价 chrome://inspect 的页面列表），
 * 点选某页 → 把「/网页抓包【标题】」回填到输入框，并 toast 提示回输入框发送。
 *
 * 作为 overlay 叠在主内容之上，不改动左侧会话栏的 Layout measure/place 逻辑。
 * 入口：右边缘一个**可见的抓包手柄**（之前是透明热区，用户看不到）。
 */
@Composable
internal fun CdpPagesDrawer(
    host: String = "127.0.0.1",
    port: Int = 9222,
    onPickPage: (title: String, url: String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    val pages = remember { mutableStateListOf<CdpCapture.PageInfo>() }
    var hint by remember { mutableStateOf("") }

    fun refresh() {
        scope.launch {
            val list = CdpCapture(host, port).listPages()
            pages.clear(); pages.addAll(list)
            hint = if (list.isEmpty()) {
                "尚未检测到浏览器页面。请打开 Kimi 浏览器并访问任意网页，本页会自动识别，无需重新配对 ADB。"
            } else ""
        }
    }

    // 打开期间每 3 秒自动监测一次：Kimi 一打开网页，列表会自动出现，不用手动刷新/重连。
    LaunchedEffect(open) {
        if (!open) return@LaunchedEffect
        while (open) {
            refresh()
            kotlinx.coroutines.delay(3_000)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 可见的右边缘抓手：默认显示，点开抽屉；也从右向左滑打开。
        if (!open) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 4.dp)
                    .width(28.dp)
                    .height(96.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.78f))
                    .clickable { open = true }
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures { change, dragAmount ->
                            if (dragAmount < -12) { open = true; change.consume() }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "抓\n包",
                    fontSize = 13.sp,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    lineHeight = 16.sp,
                )
            }
        }

        AnimatedVisibility(
            visible = open,
            enter = slideInHorizontally { it },
            exit = slideOutHorizontally { it },
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // 遮罩：点空白关闭
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.4f))
                        .clickable { open = false },
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .width(320.dp)
                        .background(MiuixTheme.colorScheme.surface),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("浏览器页面", fontSize = 15.sp, color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f))
                        Text("关闭", fontSize = 13.sp, color = Color(0xFF2F6FEB),
                            modifier = Modifier.clickable { open = false }.padding(4.dp))
                    }
                    Text("刷新", fontSize = 13.sp, color = Color(0xFF2F6FEB),
                        modifier = Modifier.padding(horizontal = 12.dp).clickable { refresh() })
                    if (pages.isEmpty()) {
                        // 空状态：直接引导去浏览器操作，并给出抓包控制按钮。
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                "请打开 Kimi 浏览器抓包",
                                fontSize = 15.sp, color = Color(0xFF2F6FEB),
                            )
                            Text(
                                "1. 打开 Kimi 并访问目标网页\n2. 列表会自动出现（每 3 秒监测）\n3. 点页面填入对话，点发送即可让 AI 分析",
                                fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                lineHeight = 18.sp,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFF2F9E44))
                                        .clickable {
                                            io.github.mangi.eta.wbcheckin.WbCaptureSession.showButtons()
                                            Toast.makeText(context, "抓包按钮已显示在对话输入框上方", Toast.LENGTH_SHORT).show()
                                            open = false
                                        }
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                ) { Text("开始抓包", fontSize = 13.sp, color = Color.White) }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFFE5484D))
                                        .clickable {
                                            io.github.mangi.eta.wbcheckin.WbCaptureSession.hideButtons()
                                            Toast.makeText(context, "抓包已结束", Toast.LENGTH_SHORT).show()
                                            open = false
                                        }
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                ) { Text("结束抓包", fontSize = 13.sp, color = Color.White) }
                            }
                            if (hint.isNotEmpty()) {
                                Text(hint, fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                        }
                    } else if (hint.isNotEmpty()) {
                        Text(hint, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(12.dp))
                    }
                    LazyColumn(modifier = Modifier.fillMaxSize().padding(8.dp)) {
                        items(pages) { p ->
                            Card(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                    .clickable {
                                        onPickPage(p.title.ifBlank { p.url }, p.url)
                                        open = false
                                        Toast.makeText(
                                            context,
                                            "已填入输入框「/网页抓包】」，点发送即可分析该页面",
                                            Toast.LENGTH_LONG,
                                        ).show()
                                    },
                            ) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(p.title.ifBlank { "(无标题)" }, fontSize = 13.sp,
                                        color = MiuixTheme.colorScheme.onSurface, maxLines = 2,
                                        overflow = TextOverflow.Ellipsis)
                                    Spacer(Modifier.height(4.dp))
                                    Text(p.url, fontSize = 11.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
