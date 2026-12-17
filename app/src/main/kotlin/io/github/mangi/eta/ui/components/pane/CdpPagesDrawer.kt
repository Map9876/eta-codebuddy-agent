package io.github.mangi.eta.ui.components.pane

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import io.github.mangi.eta.wbcheckin.CdpCapture
import io.github.mangi.eta.wbcheckin.WbCaptureSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 右侧滑出栏：9222 上打开的网页列表（图标 + 标题，无说明文字、无边缘把手）。
 *
 * 入口由右上角顶栏的抓包图标控制（WbCaptureSession.drawerOpen），不再有醒目的蓝色把手。
 * 打开期间每 2 秒自动探测；系统返回键只关闭抽屉，不退出 App。
 */
@Composable
internal fun CdpPagesDrawer(
    host: String = "127.0.0.1",
    port: Int = 9222,
    onPickPage: (title: String, url: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val capState by WbCaptureSession.state.collectAsState()
    val open = capState.drawerOpen
    val pages = remember { mutableStateListOf<CdpCapture.PageInfo>() }

    suspend fun refresh() {
        val list = withContext(Dispatchers.IO) { CdpCapture(host, port).listPages() }
        pages.clear(); pages.addAll(list)
        WbCaptureSession.setConnection(list.isNotEmpty(), list.size)
    }

    LaunchedEffect(open) {
        if (!open) return@LaunchedEffect
        while (open) {
            refresh()
            delay(2_000)
        }
    }

    // 返回键：抽屉打开时关闭抽屉（消费掉），不传给 App 退出。
    BackHandler(enabled = open) { WbCaptureSession.setDrawerOpen(false) }

    fun pickAndCapture(p: CdpCapture.PageInfo) {
        val title = p.title.ifBlank { p.url }
        onPickPage(title, p.url)
        WbCaptureSession.selectPage(title, p.url)
        WbCaptureSession.setDrawerOpen(false)
        scope.launch {
            WbCaptureSession.setCapturing(true)
            val res = withContext(Dispatchers.IO) { CdpCapture(host, port).capture(p, captureMs = 6_000) }
            val summary = buildString {
                append("页面：${res.page.url}\n网络请求 ${res.events.size} 条\n")
                res.events.take(40).forEach { e -> append("${e.method} ${e.status} ${e.url}\n") }
                if (res.domSnippet.isNotBlank()) append("\nDOM:\n${res.domSnippet.take(3000)}")
            }
            WbCaptureSession.finishCapture(summary, autoSend = true)
        }
    }

    AnimatedVisibility(
        visible = open,
        enter = slideInHorizontally { it },
        exit = slideOutHorizontally { it },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.4f))
                    .clickable { WbCaptureSession.setDrawerOpen(false) },
            )
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(300.dp)
                    .background(MiuixTheme.colorScheme.surface),
            ) {
                LazyColumn(modifier = Modifier.fillMaxSize().padding(10.dp)) {
                    items(pages) { p ->
                        val selected = capState.selected?.url == p.url
                        Card(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                .clickable { pickAndCapture(p) },
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PageIcon(Modifier.size(22.dp), MiuixTheme.colorScheme.primary)
                                Spacer(Modifier.size(10.dp))
                                Text(
                                    p.title.ifBlank { p.url },
                                    fontSize = 13.sp,
                                    color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (selected) CheckIcon(Modifier.size(18.dp), MiuixTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}
