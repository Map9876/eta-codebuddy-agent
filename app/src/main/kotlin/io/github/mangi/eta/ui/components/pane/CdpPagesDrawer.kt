package io.github.mangi.eta.ui.components.pane

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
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
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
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
 * 抓包网页右侧栏：作为主内容Box的 overlay 子元素渲染（不是 Layout 的独立 measurable，也不是 Dialog）。
 * 这样不会有"大白屏/布局错位/点击无反应"，也不是单独页面。
 *
 * 按来源/域名分组列出页面（类似 chrome://inspect 按浏览器分组），自绘图标，无 emoji。
 * 打开期间每 2 秒自动刷新；点某页 -> 选中 -> 动画收起 -> 那条网页 becomes 抓包目标。
 */
@Composable
internal fun CdpPagesDrawer(
    host: String = "127.0.0.1",
    port: Int = 9222,
    onPickPage: (title: String, url: String) -> Unit = { _, _ -> },
) {
    val capState by WbCaptureSession.state.collectAsState()
    val scope = rememberCoroutineScope()
    val pages = remember { mutableStateListOf<CdpCapture.PageInfo>() }

    // 浏览器选择栏打开时，系统返回键只收起这个页面(抽屉)，不关闭 APP。
    BackHandler(enabled = capState.drawerOpen) {
        WbCaptureSession.setDrawerOpen(false)
    }

    LaunchedEffect(capState.drawerOpen) {
        if (!capState.drawerOpen) return@LaunchedEffect
        while (capState.drawerOpen) {
            val list = withContext(Dispatchers.IO) { CdpCapture(host, port).listPages() }
            pages.clear(); pages.addAll(list)
            WbCaptureSession.setConnection(list.isNotEmpty(), list.size)
            delay(2_000)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = capState.drawerOpen,
            enter = slideInHorizontally { it },
            exit = slideOutHorizontally { it },
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // 右侧面板（不铺满整屏，右侧 320dp）
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .width(320.dp)
                        .background(MiuixTheme.colorScheme.surface)
                        // 系统状态栏(时间/WiFi/信号)与底部导航栏安全区：内容不进入系统栏区域，避免重叠。
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .clickable(enabled = false) {},
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, top = 12.dp, end = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "浏览器页面",
                            fontSize = 15.sp,
                            color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        // 顶部关闭按钮：点击退出这个页面(收起抽屉)，不是关闭 APP。
                        GlassIconButton(onClick = { WbCaptureSession.setDrawerOpen(false) }) {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                                contentDescription = "关闭浏览器页面",
                                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                    if (pages.isEmpty()) {
                        EmptyCaptureHint()
                    }
                    LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
                        // 按 host 分组，模拟 chrome://inspect 的浏览器分组
                        val groups = pages.groupBy { hostOf(it.url) }
                        groups.forEach { (groupHost, groupPages) ->
                            item(key = "h_$groupHost") {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp)) {
                                    PageIcon(Modifier.size(18.dp), MiuixTheme.colorScheme.primary)
                                    Spacer(Modifier.size(8.dp))
                                    Text(groupHost, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            groupPages.forEach { p ->
                                item(key = p.id) {
                                    val selected = capState.selected?.url == p.url
                                    Card(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                            .clickable {
                                                val title = p.title.ifBlank { p.url }
                                                WbCaptureSession.selectPage(title, p.url, hostOf(p.url))
                                                // 选中即把抓包目标填入对话草稿（用户可见的 A->B 反馈），再收起抽屉
                                                onPickPage(title, p.url)
                                                WbCaptureSession.setDrawerOpen(false)
                                            },
                                    ) {
                                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                            PageIcon(Modifier.size(22.dp), if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                            Spacer(Modifier.size(10.dp))
                                            Text(
                                                p.title.ifBlank { p.url },
                                                fontSize = 13.sp,
                                                color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis,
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
        }
    }
}

/** 无页面时：自绘浏览器+箭头图标 + 极简提示，避免白屏、不堆文字。 */
@Composable
private fun EmptyCaptureHint() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BrowserArrowIcon(Modifier.size(64.dp), MiuixTheme.colorScheme.onSurfaceVariantSummary)
        Spacer(Modifier.size(12.dp))
        Text("打开浏览器访问网页后自动出现", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
    }
}

private fun hostOf(url: String): String = runCatching {
    val s = url.substringAfter("://").substringBefore("/").substringBefore("?")
    s.ifBlank { "本地页面" }
}.getOrDefault("未知来源")
