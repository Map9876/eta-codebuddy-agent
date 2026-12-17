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

        fun startIntent(ctx: Context) = Intent(ctx, WbPairingService::class.java).setAction(ACTION_START)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var nsd: NsdManager? = null
    private var discoverListener: NsdManager.DiscoveryListener? = null
    private var discoveredPort: Int = -1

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
                val port = intent.getIntExtra(PORT_KEY, -1)
                if (code.length >= 6 && port > 0) {
                    startForeground(NOTIFY_ID, workingNotification())
                    pair(port, code)
                }
            }
            ACTION_STOP -> { stopSelf() }
        }
        return START_STICKY
    }

    /** mDNS 发现 _adb-tls-pairing._tcp 的端口（与 Shizuku 一致）。 */
    private fun startMdnsDiscovery() {
        nsd = getSystemService(NsdManager::class.java)
        discoverListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, listenerId: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, listenerId: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                runCatching { nsd?.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        notifyInput(serviceInfo.port)
                    }
                }) }
            }
        }
        runCatching { nsd?.discoverServices("_adb-tls-pairing._tcp", NsdManager.PROTOCOL_DNS_SD, discoverListener) }
    }

    /** 发带 RemoteInput 的通知：用户在通知栏下拉输入配对码。 */
    private fun notifyInput(port: Int) {
        val remoteInput = RemoteInput.Builder(REPLY_KEY).setLabel("输入 6 位配对码").build()
        val replyIntent = Intent(this, WbPairingService::class.java).setAction(ACTION_REPLY).putExtra(PORT_KEY, port)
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

    /** 用系统 AdbManager.pairDevice 完成配对（反射，避免编译期隐藏 API）。 */
    private fun pair(port: Int, code: String) {
        scope.launch {
            val connector = WbAdbConnector(this@WbPairingService)
            val result = connector.pair(port, code)
            // 回调是异步的，稍等系统确认后读取真实配对状态（不再凭提交成功就报"配对成功"）。
            kotlinx.coroutines.delay(700)
            val state = WbAdbConnector.pairState.value
            val msg = when {
                state.paired -> "✅ 配对成功 · adb connect ${state.connectAddress}"
                state.failed -> "❌ ${state.message}"
                result is WbAdbConnector.Result.Ok -> "配对码已提交，等待系统确认（${result.message}）"
                else -> "❌ 配对失败：${(result as WbAdbConnector.Result.Error).message}"
            }
            val n = Notification.Builder(this@WbPairingService, CHANNEL)
                .setContentTitle("WorkBuddy 无线调试")
                .setContentText(msg)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .build()
            getSystemService(NotificationManager::class.java).notify(NOTIFY_ID, n)
            // 配对成功后自动探测本机 9222 CDP 端口是否就绪。
            if (state.paired) connector.probeCdp()
        }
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
        val listener = discoverListener
        val manager = nsd
        if (listener != null && manager != null) {
            // NsdManager 在部分 SDK stub 里 stopDiscovery 不可见，用反射保险。
            try {
                val m = manager.javaClass.getMethod("stopDiscovery", NsdManager.DiscoveryListener::class.java)
                m.invoke(manager, listener)
            } catch (_: Throwable) {}
        }
        super.onDestroy()
    }
}
