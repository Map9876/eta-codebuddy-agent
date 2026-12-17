package io.github.mangi.eta.ui.components.pane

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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
 * 抓包网页抽屉：独立 [Dialog] 窗口（不嵌进会话侧栏的 Layout，避免 measurable 错位）。
 *
 * 由 WbCaptureSession.drawerOpen 控制显隐。打开后每 2 秒自动探测 9222 页面；
 * 点某个网页 -> 抓包 -> 结果直接作为消息发给 Agent 分析。
 * 全 Canvas 自绘图标，无文字说明、无 emoji、无软件图标。
 */
@Composable
internal fun CdpPagesDrawer(host: String = "127.0.0.1", port: Int = 9222) {
    val capState by WbCaptureSession.state.collectAsState()
    if (!capState.drawerOpen) return

    val scope = rememberCoroutineScope()
    val pages = remember { mutableStateListOf<CdpCapture.PageInfo>() }

    LaunchedEffect(Unit) {
        while (capState.drawerOpen) {
            val list = withContext(Dispatchers.IO) { CdpCapture(host, port).listPages() }
            pages.clear(); pages.addAll(list)
            WbCaptureSession.setConnection(list.isNotEmpty(), list.size)
            delay(2_000)
        }
    }

    Dialog(
        onDismissRequest = { WbCaptureSession.setDrawerOpen(false) },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = true),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 点外部关闭
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable { WbCaptureSession.setDrawerOpen(false) },
            )
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(320.dp)
                    .background(MiuixTheme.colorScheme.surface)
                    .clickable(enabled = false) {},
            ) {
                LazyColumn(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                    items(pages) { p ->
                        val selected = capState.selected?.url == p.url
                        Card(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                .clickable {
                                    WbCaptureSession.selectPage(p.title.ifBlank { p.url }, p.url)
                                    WbCaptureSession.setDrawerOpen(false)
                                    scope.launch {
                                        WbCaptureSession.setCapturing(true)
                                        val res = withContext(Dispatchers.IO) { CdpCapture(host, port).capture(p, captureMs = 6_000) }
                                        WbCaptureSession.finishCapture(WbCaptureSession.buildAnalysisPrompt(res), autoSend = true)
                                    }
                                },
                        ) {
                            Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                PageIcon(Modifier.size(24.dp), MiuixTheme.colorScheme.primary)
                                Spacer(Modifier.size(12.dp))
                                Text(
                                    p.title.ifBlank { p.url },
                                    fontSize = 14.sp,
                                    color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (selected) CheckIcon(Modifier.size(20.dp), MiuixTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}
