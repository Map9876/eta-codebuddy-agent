package io.github.mangi.eta.wbcheckin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.lang.reflect.Proxy

/**
 * ADB 无线调试配对 —— 照搬 Shizuku 的交互：前台服务 + mDNS 发现配对端口 +
 * 通知栏 RemoteInput（用户直接在通知栏下拉输入 6 位配对码，不在 App 内输入）。
 * 配对协议用系统 AdbManager.pairDevice（API34+），省去自实现 SPAKE2。
 */
class WbPairingService : Service() {
    companion object {
        const val ACTION_START = "wb.pairing.START"
        const val ACTION_REPLY = "wb.pairing.REPLY"
        const val ACTION_STOP = "wb.pairing.STOP"
        private const val CHANNEL = "wb_adb_pairing"
        private const val NOTIFY_ID = 0x5743
        private const val REPLY_KEY = "wb_pair_code"
        private const val PORT_KEY = "wb_pair_port"
        private const val CONNECT_PORT_KEY = "wb_connect_port"

        fun startIntent(ctx: Context) = Intent(ctx, WbPairingService::class.java).setAction(ACTION_START)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var nsd: NsdManager? = null
    private val discoverListeners = mutableListOf<NsdManager.DiscoveryListener>()
    @Volatile private var discoveredPairPort: Int = -1
    @Volatile private var discoveredConnectPort: Int = -1

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "WorkBuddy 无线调试配对", NotificationManager.IMPORTANCE_HIGH)
                    .apply { setShowBadge(false) }
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                WbAdbConnector.resetPairState()
                WbAdbConnector.markSearching()
                startForeground(NOTIFY_ID, searchingNotification())
                startMdnsDiscovery()
            }
            ACTION_REPLY -> {
                val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY_KEY)?.toString().orEmpty()
                val pairPort = intent.getIntExtra(PORT_KEY, -1)
                val connectPort = intent.getIntExtra(CONNECT_PORT_KEY, discoveredConnectPort)
                if (code.length >= 6 && pairPort > 0) {
                    startForeground(NOTIFY_ID, workingNotification())
                    establish(pairPort, code, connectPort)
                }
            }
            ACTION_STOP -> { stopSelf() }
        }
        return START_STICKY
    }

    /** mDNS 同时发现配对端口(_adb-tls-pairing)与连接端口(_adb-tls-connect)（与 Shizuku 一致）。 */
    private fun startMdnsDiscovery() {
        nsd = getSystemService(NsdManager::class.java)
        discoverService("_adb-tls-pairing._tcp") { port ->
            discoveredPairPort = port
            notifyInput(port)
        }
        discoverService("_adb-tls-connect._tcp") { port ->
            discoveredConnectPort = port
        }
    }

    private fun discoverService(type: String, onPort: (Int) -> Unit) {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, listenerId: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, listenerId: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                runCatching { nsd?.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        onPort(serviceInfo.port)
                    }
                }) }
            }
        }
        discoverListeners += listener
        runCatching { nsd?.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    /** 发带 RemoteInput 的通知：用户在通知栏下拉输入配对码。 */
    private fun notifyInput(port: Int) {
        val remoteInput = RemoteInput.Builder(REPLY_KEY).setLabel("输入 6 位配对码").build()
        val replyIntent = Intent(this, WbPairingService::class.java).setAction(ACTION_REPLY)
            .putExtra(PORT_KEY, port)
            .putExtra(CONNECT_PORT_KEY, discoveredConnectPort)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_UPDATE_CURRENT
        val pi = PendingIntent.getService(this, 1, replyIntent, flags)
        val action = Notification.Action.Builder(null, "输入配对码", pi).addRemoteInput(remoteInput).build()
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("WorkBuddy 无线调试配对")
            .setContentText("端口 $port · 下拉输入 6 位配对码")
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .addAction(action)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIFY_ID, n)
    }

    /** 完整链路：adb pair → connect → forward tcp:9222，成功后探测 CDP。 */
    private fun establish(pairPort: Int, code: String, connectPortArg: Int) {
        scope.launch {
            val connector = WbAdbConnector(this@WbPairingService)
            // 连接端口的 mDNS 发现可能略晚于配对码输入，短等补齐。
            var connectPort = connectPortArg
            if (connectPort <= 0) {
                repeat(15) {
                    if (discoveredConnectPort > 0) { connectPort = discoveredConnectPort; return@repeat }
                    kotlinx.coroutines.delay(300)
                }
            }
            if (connectPort <= 0) {
                val state = WbAdbConnector.pairState.value.copy(
                    failed = true, message = "未发现 adb 连接端口，请在开发者选项保持无线调试页面打开"
                )
                notifyResult(state.message)
                return@launch
            }

            val state = connector.establishBridge(pairPort, code, connectPort)
            notifyResult(
                if (state.forwardReady) "✅ CDP 通道就绪 · 127.0.0.1:9222（浏览器需已开远程调试）"
                else "⚠️ ${state.message} · ${state.forwardDetail.takeLast(160)}"
            )
            // 探测浏览器页面：0 个页面说明浏览器没开远程调试或未打开网页。
            connector.probeCdp()
            notifyResult(
                if (WbAdbConnector.pairState.value.cdpReady)
                    "✅ CDP 已连通 · 抓包工具可用（${WbAdbConnector.pairState.value.cdpPages} 个页面）"
                else "⚠️ 9222 已转发但无页面：请用 Kimi 打开网页并确认远程调试开启"
            )
        }
    }

    private fun notifyResult(msg: String) {
        val n = Notification.Builder(this@WbPairingService, CHANNEL)
            .setContentTitle("WorkBuddy 无线调试")
            .setContentText(msg)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIFY_ID, n)
    }

    private fun searchingNotification(): Notification = Notification.Builder(this, CHANNEL)
        .setContentTitle("WorkBuddy 无线调试")
        .setContentText("正在发现配对服务…请先在开发者选项点「使用配对码配对设备」")
        .setSmallIcon(android.R.drawable.stat_sys_warning)
        .build()

    private fun workingNotification(): Notification = Notification.Builder(this, CHANNEL)
        .setContentTitle("WorkBuddy 无线调试")
        .setContentText("正在配对…")
        .setSmallIcon(android.R.drawable.stat_sys_warning)
        .build()

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        val manager = nsd
        discoverListeners.forEach { listener ->
            if (manager != null) {
                // NsdManager 在部分 SDK stub 里 stopDiscovery 不可见，用反射保险。
                try {
                    val m = manager.javaClass.getMethod("stopDiscovery", NsdManager.DiscoveryListener::class.java)
                    m.invoke(manager, listener)
                } catch (_: Throwable) {}
            }
        }
        discoverListeners.clear()
        super.onDestroy()
    }
}
