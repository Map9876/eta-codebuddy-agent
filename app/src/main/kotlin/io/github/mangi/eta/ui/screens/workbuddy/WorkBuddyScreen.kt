package io.github.mangi.eta.ui.screens.workbuddy

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.wbcheckin.WbAccountStore
import io.github.mangi.eta.wbcheckin.WbAdbConnector
import io.github.mangi.eta.wbcheckin.WbCheckinClient
import io.github.mangi.eta.wbcheckin.WbCheckinExecutor
import io.github.mangi.eta.wbcheckin.WbCheckinScheduler
import io.github.mangi.eta.wbcheckin.WbLanApiServer
import io.github.mangi.eta.wbcheckin.WbLoginClient
import io.github.mangi.eta.wbcheckin.WbMcpServer
import io.github.mangi.eta.wbcheckin.WbModelSetup
import io.github.mangi.eta.wbcheckin.WbPairingService
import io.github.mangi.eta.wbcheckin.WbQrCode
import io.github.mangi.eta.wbcheckin.WbTokenStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * WorkBuddy 面板 —— 基于 ETA 原生 UI，极简、紧凑，主要用 UI 表达状态。
 */
@Composable
internal fun WorkBuddyScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { WbTokenStore(context) }
    val loginClient = remember { WbLoginClient() }
    val adb = remember { WbAdbConnector(context) }
    val checkinClient = remember { WbCheckinClient() }

    var accounts by remember { mutableStateOf(store.loadAccounts().accounts) }
    val results = WbTokenStore.resultsCache.collectAsState().value
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var qrUrl by remember { mutableStateOf("") }
    var pendingState by remember { mutableStateOf("") }
    var pendingRealm by remember { mutableStateOf("cn") }
    var credits by remember { mutableStateOf<WbCheckinClient.CreditInfo?>(null) }
    var models by remember { mutableStateOf<List<WbModelSetup.WbModel>>(emptyList()) }
    var modelMsg by remember { mutableStateOf("") }
    var adbMsg by remember { mutableStateOf("") }
    var pairCode by remember { mutableStateOf("") }
    var mcpOn by remember { mutableStateOf(false) }
    var lanOn by remember { mutableStateOf(false) }
    val lanServer = remember { WbLanApiServer(context.applicationContext) }
    var toast by remember { mutableStateOf("") }
    var dialogMessage by remember { mutableStateOf<String?>(null) }
    var dataTick by remember { mutableIntStateOf(1) } // 进入即拉一次；登录/签到后 +1，避免重组反复拉网络
    var history by remember { mutableStateOf(store.history()) }
    var bgHealth by remember { mutableStateOf(io.github.mangi.eta.wbcheckin.WbBackgroundHealth.check(context)) }
    // 配对需要通知栏输入 6 位配对码；权限结果回来后再真正启动配对服务。
    var pendingPairStart by remember { mutableStateOf(false) }
    fun startPairingServiceAndJump() {
        runCatching { context.startForegroundService(WbPairingService.startIntent(context)) }
        val jumped = io.github.mangi.eta.wbcheckin.WbSettingsNavigator.openWirelessDebugging(context)
        adbMsg = if (jumped)
            "已跳转系统「无线调试」：打开开关 → 点「使用配对码配对设备」→ 通知栏输入 6 位码"
        else
            "请到 设置→开发者选项→无线调试，打开后点「使用配对码配对设备」"
    }
    val notifyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        bgHealth = io.github.mangi.eta.wbcheckin.WbBackgroundHealth.check(context)
        if (pendingPairStart) startPairingServiceAndJump()
        pendingPairStart = false
    }
    fun beginPairFlow() {
        WbAdbConnector.resetPairState()
        adbMsg = ""
        val granted = android.os.Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) {
            pendingPairStart = true
            notifyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        pendingPairStart = false
        startPairingServiceAndJump()
    }
    val pairState by WbAdbConnector.pairState.collectAsState()
    // 配对成功后自动探测本机 9222 CDP（Service 已探测过则跳过）。
    LaunchedEffect(pairState.paired) {
        if (pairState.paired && pairState.cdpPages < 0) adb.probeCdp()
    }
    // 断线回落：进入页面即检查，之后每 5 秒巡检；forward/9222 断了就把状态置回未就绪。
    LaunchedEffect(Unit) {
        while (true) {
            adb.healthCheck()
            delay(5_000)
        }
    }

    fun refreshAccounts() {
        accounts = store.loadAccounts().accounts
        history = store.history()
        dataTick++ // 触发一次积分/模型刷新
    }

    fun copy(text: String, label: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        toast = "$label 已复制"
    }

    // 仅登录/签到后拉一次积分+模型（dataTick 控制），不随重组反复请求。
    LaunchedEffect(dataTick) {
        bgHealth = io.github.mangi.eta.wbcheckin.WbBackgroundHealth.check(context)
        if (dataTick == 0) return@LaunchedEffect
        val acc = store.loadAccounts().accounts.firstOrNull() ?: return@LaunchedEffect
        credits = checkinClient.queryCredits(acc)
        models = WbModelSetup.fetchModels(acc)
    }

    // 二维码轮询登录。
    LaunchedEffect(pendingState) {
        if (pendingState.isEmpty()) return@LaunchedEffect
        var attempts = 0
        while (attempts < 150 && pendingState.isNotEmpty()) {
            delay(2_000)
            when (val r = loginClient.poll(pendingState, pendingRealm)) {
                is WbLoginClient.PollResult.Pending -> Unit
                is WbLoginClient.PollResult.Done -> {
                    val cur = store.loadAccounts().accounts.toMutableList()
                    val idx = cur.indexOfFirst { it.id == r.account.id }
                    if (idx >= 0) cur[idx] = r.account else cur.add(r.account)
                    store.saveAccounts(WbAccountStore(cur))
                    WbCheckinScheduler.schedule(context)
                    pendingState = ""; qrUrl = ""; qrBitmap = null
                    refreshAccounts()
                    scope.launch { WbCheckinExecutor.run(context) }
                    break
                }
                is WbLoginClient.PollResult.Error -> { pendingState = ""; qrBitmap = null; break }
            }
            attempts++
        }
    }

    fun startLogin(realm: String) {
        scope.launch {
            val r = loginClient.start(realm)
            if (r.ok) {
                pendingState = r.state; pendingRealm = r.realm; qrUrl = r.authUrl
                qrBitmap = WbQrCode.encode(r.authUrl) // authUrl 本身就是二维码内容
            } else toast = r.error
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    ScaffoldPage(title = "WorkBuddy", onBack = onBack) {
        // ===== 状态卡：积分（大数字）+ 签到绿点（UI 表达，无长文） =====
        item(key = "status") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val ok = results.values.any { it.startsWith("OK") || it.startsWith("ALREADY") }
                        Box(Modifier.size(12.dp).background(if (ok) StatusSuccess else Color.Gray, CircleShape))
                        Spacer(Modifier.width(8.dp))
                        Text("签到", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurface)
                        Spacer(Modifier.weight(1f))
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                "总量 ${credits?.total ?: "—"}  ·  剩余 ${credits?.remain ?: "—"}",
                                fontSize = 13.sp, fontWeight = FontWeight.Medium, color = StatusSuccess,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // ===== 后台保活：通知权限 + 电池优化，未开则一键直达设置 =====
        item(key = "bg_health") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(9.dp).background(
                            if (bgHealth.allGood) StatusSuccess else Color(0xFFE5484D), CircleShape))
                        Spacer(Modifier.width(6.dp))
                        Text("后台保活", fontSize = 15.sp, color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f))
                    }
                    Text(bgHealth.hint, fontSize = 12.sp,
                        color = if (bgHealth.allGood) StatusSuccess else Color(0xFFE5484D))
                    if (!bgHealth.allGood) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!bgHealth.notificationGranted && android.os.Build.VERSION.SDK_INT >= 33) {
                                TextButton("开通知", onClick = {
                                    notifyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }, colors = ButtonDefaults.textButtonColors())
                            }
                            if (bgHealth.batteryOptimized) {
                                TextButton("电池设置", onClick = {
                                    io.github.mangi.eta.wbcheckin.WbSettingsNavigator.openBatteryOptimization(context)
                                }, colors = ButtonDefaults.textButtonColors())
                            }
                            TextButton("应用设置", onClick = {
                                io.github.mangi.eta.wbcheckin.WbSettingsNavigator.openAppDetails(context)
                            }, colors = ButtonDefaults.textButtonColors())
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // ===== 登录：二维码（直接显示）+ 链接点击复制 =====
        if (accounts.isEmpty()) {
            item(key = "login") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton("扫码登录 CN", onClick = { startLogin("cn") }, colors = ButtonDefaults.textButtonColors())
                            TextButton("扫码登录 Global", onClick = { startLogin("global") }, colors = ButtonDefaults.textButtonColors())
                        }
                        qrBitmap?.let { bmp ->
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "登录二维码",
                                modifier = Modifier.size(180.dp).align(Alignment.CenterHorizontally)
                                    .clip(RoundedCornerShape(8.dp)).background(Color.White),
                            )
                        }
                        if (qrUrl.isNotEmpty()) {
                            Text(
                                "点此复制登录链接（用浏览器打开扫码）",
                                fontSize = 13.sp, color = Color(0xFF2F6FEB),
                                modifier = Modifier.fillMaxWidth().clickable { copy(qrUrl, "登录链接") }
                                    .padding(8.dp),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }

        // ===== 已登录：一键配置模型 + 模型费率列表 =====
        if (accounts.isNotEmpty()) {
            item(key = "models") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("接入 WorkBuddy AI", fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                color = MiuixTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                            TextButton("一键配置", onClick = {
                                scope.launch {
                                    val acc = accounts.first()
                                    val ms = models.ifEmpty { WbModelSetup.fetchModels(acc) }
                                    modelMsg = WbModelSetup.apply(acc, ms).getOrDefault("配置失败")
                                }
                            }, colors = ButtonDefaults.textButtonColors(), modifier = Modifier.width(88.dp))
                        }
                        if (modelMsg.isNotEmpty()) Text(modelMsg, fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        models.forEach { m ->
                            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                Text(m.name, fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurface,
                                    softWrap = true)
                                Text("费率 ${m.credits}", fontSize = 12.sp, color = StatusSuccess)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            item(key = "checkin") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val todayDone = results.values.any { v ->
                                val s = v.substringBefore(" ")
                                (s.startsWith("OK") || s.startsWith("ALREADY")) && v.contains(
                                    java.text.SimpleDateFormat("MM-dd", java.util.Locale.getDefault()).format(java.util.Date()))
                            }
                            Box(Modifier.size(9.dp).background(if (todayDone) StatusSuccess else Color.Gray, CircleShape))
                            Spacer(Modifier.width(6.dp))
                            Text(if (todayDone) "今日已签到" else "今日未签到", fontSize = 14.sp,
                                color = if (todayDone) StatusSuccess else MiuixTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f))
                            TextButton("签到", onClick = {
                                val first = accounts.firstOrNull()?.let { store.successToday(it.id) }
                                if (first != null) {
                                    // 已有当天成功记录：只弹窗提示，不再请求接口、不刷新历史时间。
                                    dialogMessage = "今日已签到\n首次签到：$first\n记录已保留，不重复刷新"
                                } else {
                                    scope.launch {
                                        WbCheckinExecutor.run(context)
                                        history = store.history(); dataTick++
                                        dialogMessage = "签到已执行，请查看上方状态"
                                    }
                                }
                            }, colors = ButtonDefaults.textButtonColors(), modifier = Modifier.width(64.dp))
                        }
                        // 过往签到历史（最近 5 条），用绿/灰点表达成功与否
                        history.take(5).forEach { line ->
                            val parts = line.split("|")
                            if (parts.size >= 3) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                                    Box(Modifier.size(6.dp).background(
                                        if (parts[2].startsWith("OK") || parts[2].startsWith("ALREADY")) StatusSuccess else Color.Gray,
                                        CircleShape))
                                    Spacer(Modifier.width(6.dp))
                                    Text("${parts[0]}  ${parts[1].take(10)}", fontSize = 11.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }

        // ===== ADB 无线调试：配对 → 通知栏输入配对码 → App 显示结果/接口 → 自动连 CDP 9222 =====
        item(key = "adb") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(9.dp).background(
                            if (pairState.paired) StatusSuccess
                            else if (pairState.failed) Color(0xFFE5484D) else Color.Gray, CircleShape))
                        Spacer(Modifier.width(6.dp))
                        Text("无线调试", fontSize = 15.sp, color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f))
                        TextButton(if (pairState.paired) "更换设备" else "开启 ADB 配对", onClick = {
                            beginPairFlow()
                        }, colors = ButtonDefaults.textButtonColors(), modifier = Modifier.width(100.dp))
                    }
                    when {
                        pairState.paired -> {
                            Text(
                                if (pairState.forwardReady) "ADB 已连接 · CDP 通道已就绪（9222）" else pairState.message,
                                fontSize = 13.sp, color = if (pairState.forwardReady) StatusSuccess else Color(0xFFE5484D))
                            if (pairState.forwardDetail.isNotEmpty()) {
                                Text(pairState.forwardDetail, fontSize = 11.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp))
                            }
                            if (pairState.connectAddress.isNotEmpty()) {
                                Text(
                                    pairState.connectAddress,
                                    fontSize = 12.sp, color = Color(0xFF2F6FEB),
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        copy(pairState.connectAddress, "CDP 地址")
                                    }.padding(4.dp),
                                )
                            }
                            Text(
                                if (pairState.cdpReady) "CDP 已连通 · ${pairState.cdpPages} 个页面（抓包工具可直接用）"
                                else "正在自动监测 Kimi：打开浏览器并访问任意网页即会自动识别，无需重新配对",
                                fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton("检测 CDP", onClick = {
                                    scope.launch { adb.probeCdp() }
                                }, colors = ButtonDefaults.textButtonColors())
                                TextButton("自检 adb", onClick = {
                                    scope.launch {
                                        val r = io.github.mangi.eta.wbcheckin.WbAdbBridge(context).selfTest()
                                        dialogMessage = when (r) {
                                            is io.github.mangi.eta.wbcheckin.WbAdbBridge.Result.Ok ->
                                                "adb 自检通过\n${r.output.take(200)}"
                                            is io.github.mangi.eta.wbcheckin.WbAdbBridge.Result.Err ->
                                                "adb 自检失败\n${r.message.take(300)}"
                                        }
                                    }
                                }, colors = ButtonDefaults.textButtonColors())
                            }
                        }
                        pairState.failed -> Text(pairState.message, fontSize = 12.sp,
                            color = Color(0xFFE5484D))
                        pairState.message.isNotEmpty() -> Text(pairState.message, fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        adbMsg.isNotEmpty() -> Text(adbMsg, fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!pairState.paired) {
                            TextButton("自检 adb 二进制", onClick = {
                                scope.launch {
                                    val r = io.github.mangi.eta.wbcheckin.WbAdbBridge(context).selfTest()
                                    dialogMessage = when (r) {
                                        is io.github.mangi.eta.wbcheckin.WbAdbBridge.Result.Ok ->
                                            "adb 自检通过\n${r.output.take(200)}"
                                        is io.github.mangi.eta.wbcheckin.WbAdbBridge.Result.Err ->
                                            "adb 自检失败\n${r.message.take(300)}"
                                    }
                                }
                            }, colors = ButtonDefaults.textButtonColors())
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // ===== CDP MCP 按需开关（默认关，省电） =====
        item(key = "mcp") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("抓包工具(CDP)", fontSize = 15.sp, color = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f))
                    TextButton(if (mcpOn) "关闭" else "开启", onClick = {
                        scope.launch {
                            val app = context.applicationContext as? EtaApp
                            if (mcpOn) {
                                app?.stopWbMcp()
                                mcpOn = false
                            } else if (app?.startWbMcp() == true) {
                                mcpOn = true // 已自动注册到 ETA MCP 列表，无需手动复制地址
                            }
                        }
                    }, colors = ButtonDefaults.textButtonColors())
                }
            }
        }

        // ===== 局域网 API：把本机 WorkBuddy 暴露给同 Wi-Fi 的其它 Agent =====
        item(key = "lanapi") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("局域网 API", fontSize = 15.sp, color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f))
                        TextButton(if (lanOn) "关闭" else "开启", onClick = {
                            if (lanOn) {
                                lanServer.stop(); lanOn = false
                            } else {
                                lanServer.start(); lanOn = lanServer.isRunning()
                                if (!lanOn) toast = "启动失败：端口 8890 被占用或权限问题"
                            }
                        }, colors = ButtonDefaults.textButtonColors())
                    }
                    if (lanOn) {
                        // endpoint 一行，点击复制；模型让对方从 /v1/models 自动拉取；key 留空。
                        Text(
                            WbLanApiServer.endpoint(),
                            fontSize = 13.sp, color = Color(0xFF2F6FEB),
                            modifier = Modifier.fillMaxWidth().clickable {
                                copy(WbLanApiServer.endpoint(), "API地址")
                            }.padding(8.dp),
                        )
                        Text(
                            "点地址复制 · 填到别的 Agent 的 API 地址 · Key 留空 · 模型自动拉取",
                            fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        if (toast.isNotEmpty()) {
            item(key = "toast") {
                Text(toast, fontSize = 12.sp, color = StatusSuccess,
                    modifier = Modifier.fillMaxWidth().padding(8.dp), textAlign = TextAlign.Center)
            }
        }
    }
        // ===== 弹窗：已签到 / 签到结果（不重复刷新历史时间） =====
        val dialog = dialogMessage
        if (dialog != null) {
            Box(
                modifier = Modifier.fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable { dialogMessage = null },
                contentAlignment = Alignment.Center,
            ) {
                Card(modifier = Modifier.padding(32.dp)) {
                    Column(
                        Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(dialog, fontSize = 15.sp, color = MiuixTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center)
                        TextButton("知道了", onClick = {
                            dialogMessage = null
                            io.github.mangi.eta.wbcheckin.WbErrorHint.clear()
                        },
                            colors = ButtonDefaults.textButtonColors())
                    }
                }
            }
        }
    }
}
