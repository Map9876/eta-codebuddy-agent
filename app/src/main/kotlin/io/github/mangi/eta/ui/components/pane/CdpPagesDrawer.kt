package io.github.mangi.eta.ui.components.pane

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
 * 点选某页 → 把「/网页抓包【标题】」回填到输入框，触发 Agent 对该页抓包分析。
 *
 * 实现约束：作为 overlay 叠在主内容之上，不改动左侧会话栏的 Layout measure/place 逻辑。
 * 触发：屏幕右边缘细长热区点击，或从右边缘向左滑。
 */
@Composable
internal fun CdpPagesDrawer(
    host: String = "127.0.0.1",
    port: Int = 9222,
    onPickPage: (title: String, url: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    val pages = remember { mutableStateListOf<CdpCapture.PageInfo>() }
    var hint by remember { mutableStateOf("") }

    fun refresh() {
        scope.launch {
            hint = "正在读取 9222 页面…"
            val list = CdpCapture(host, port).listPages()
            pages.clear(); pages.addAll(list)
            hint = if (list.isEmpty()) "无页面：请用 Kimi 打开网页并确认远程调试开启" else ""
        }
    }

    LaunchedEffect(open) { if (open) refresh() }

    Box(modifier = Modifier.fillMaxSize()) {
        // 右边缘热区：点击打开；从右向左滑也打开。平时只占很窄一条，不挡内容。
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(14.dp)
                .fillMaxHeight()
                .background(Color.Transparent)
                .clickable { open = true }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, dragAmount ->
                        if (dragAmount < -12) { open = true; change.consume() }
                    }
                },
        )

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
                    if (hint.isNotEmpty()) {
                        Text(hint, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(12.dp))
                    }
                    LazyColumn(modifier = Modifier.fillMaxSize().padding(8.dp)) {
                        items(pages) { p ->
                            Card(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                    .clickable {
                                        onPickPage(
                                            p.title.ifBlank { p.url },
                                            p.url,
                                        )
                                        open = false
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
