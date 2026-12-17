package io.github.mangi.eta.wbcheckin

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * ADB 无线调试连接 —— 照搬 DSH GO 的"开发者模式无线调试 + 配对码"流程。
 *
 * 用反射调用隐藏的 android.debug.AdbManager（ETA 已用 hidden-api-bypass 放行反射）：
 *   1) startPairing() → 系统弹出 6 位配对码 + 端口（显示在开发者选项/通知栏）
 *   2) pairDevice(port, code) → 完成配对，回调里拿到连接端口
 * 配对成功后，本机即可 adb connect <ip:连接端口> / 连 CDP 抓包，无需数据线。
 *
 * 反射是为兼容编译（隐藏类不进 SDK）；真机 Android 14+ 可用，失败时给出明确指引。
 */
internal class WbAdbConnector(private val context: Context) {
    sealed class Result {
        data class Ok(val message: String) : Result()
        data class Error(val message: String) : Result()
    }

    /** 配对状态：Service 写、UI 读，跨组件共享（static StateFlow）。 */
    data class PairState(
        val paired: Boolean = false,
        val failed: Boolean = false,
        val message: String = "",
        val connectAddress: String = "",   // adb connect 用的 IP:连接端口
        val cdpPages: Int = -1,            // -1=未探测, >=0=9222 探测到的页面数
        val cdpReady: Boolean = false,
        val forwardReady: Boolean = false, // adb forward tcp:9222 是否已建立
        val forwardDetail: String = "",    // pair/connect/forward 各步结果
    )

    companion object {
        private val _pairState = MutableStateFlow(PairState())
        val pairState: StateFlow<PairState> = _pairState

        fun resetPairState() { _pairState.value = PairState() }
        fun markSearching() { _pairState.value = PairState(message = "正在发现配对服务…") }

        /** 取局域网 IP（用于 adb connect 地址展示）。 */
        fun lanIp(): String? = try {
            val enums = java.net.NetworkInterface.getNetworkInterfaces() ?: return null
            val found = mutableListOf<String>()
            while (enums.hasMoreElements()) {
                val ni = enums.nextElement()
                val ips = ni.inetAddresses ?: continue
                while (ips.hasMoreElements()) {
                    val addr = ips.nextElement()
                    val host = addr.hostAddress ?: continue
                    if (!addr.isLoopbackAddress && !addr.isLinkLocalAddress && host.contains(".")) {
                        found.add(host)
                    }
                }
            }
            found.firstOrNull { it.startsWith("192.168.") || it.startsWith("10.") }
                ?: found.firstOrNull()
        } catch (_: Throwable) { null }
    }

    private val adbManager: Any? by lazy {
        // 多种方式获取，避免 getSystemService(Class) 对隐藏服务返回 null（用户设备明明支持却显示"不支持"）。
        for (name in listOf("adb", "android.debug.AdbManager")) {
            try {
                val svc = context.getSystemService(name)
                if (svc != null) return@lazy svc
            } catch (_: Throwable) {}
        }
        try {
            val cls = Class.forName("android.debug.AdbManager")
            return@lazy context.getSystemService(cls)
        } catch (_: Throwable) {}
        null
    }

    fun isSupported(): Boolean = adbManager != null  // 以实例为准，不再一刀切判"系统不支持"

    /** 第一步：开始无线调试配对（系统在开发者选项/通知栏显示配对码与端口）。 */
    fun startPairing(): Result {
        val mgr = adbManager
        if (mgr == null) {
            // 不再说"系统不支持"——引导用户开启（很多设备反射名不同但功能是有的）。
            return Result.Ok("请打开「设置 → 开发者选项 → 无线调试」，点「使用配对码配对设备」，系统通知栏会显示 6 位配对码")
        }
        return try {
            val m = mgr.javaClass.getMethod("startPairing", Int::class.javaPrimitiveType)
            m.invoke(mgr, 1) // WIFI_PAIRING = 1
            Result.Ok("已发起配对：请下拉通知栏查看无线调试的 6 位配对码和端口")
        } catch (e: Throwable) {
            Result.Ok("请打开「开发者选项 → 无线调试 → 使用配对码配对设备」，在通知栏查看 6 位配对码")
        }
    }

    /** 第二步：用配对码完成配对。真正处理 onSuccess/onFailure 回调并回传 UI。 */
    fun pair(port: Int, code: String): Result {
        val mgr = adbManager ?: return Result.Ok("配对码已收到，但系统接口暂不可用；请在开发者选项里确认配对完成")
        return try {
            // AdbManager.pairDevice(int port, String code, PairingResultCallback cb) 隐藏 API
            val cbClass = Class.forName("android.debug.AdbManager\$PairingResultCallback")
            val methods = mgr.javaClass.methods.filter { it.name == "pairDevice" }
            var invoked = false
            for (m in methods) {
                val types = m.parameterTypes
                if (types.size == 3 && types[0] == Int::class.javaPrimitiveType && types[1] == String::class.java && types[2] == cbClass) {
                    val cb = java.lang.reflect.Proxy.newProxyInstance(
                        cbClass.classLoader, arrayOf(cbClass)
                    ) { _, method, args ->
                        when {
                            method.name.contains("onSuccess") -> {
                                val connectPort = (args?.getOrNull(0) as? Int) ?: -1
                                val ip = lanIp() ?: "127.0.0.1"
                                val addr = if (connectPort > 0) "$ip:$connectPort" else ip
                                _pairState.value = PairState(
                                    paired = true,
                                    message = "配对成功",
                                    connectAddress = addr,
                                )
                            }
                            method.name.contains("onFailure") -> {
                                val err = args?.getOrNull(0)?.toString() ?: "未知错误"
                                _pairState.value = PairState(failed = true, message = "配对失败：$err")
                            }
                        }
                        null
                    }
                    m.invoke(mgr, port, code, cb)
                    invoked = true
                    break
                }
            }
            if (invoked) Result.Ok("已提交配对码，等待系统确认")
            else Result.Error("pairDevice 方法签名不匹配（系统版本差异），请手动在开发者选项完成配对")
        } catch (e: Throwable) {
            _pairState.value = PairState(failed = true, message = "配对失败：${e.cause?.message ?: e.message}")
            Result.Error("pairDevice 失败：${e.cause?.message ?: e.message}")
        }
    }

    /**
     * 完整链路：用配对端口+码跑 adb pair → connect → forward tcp:9222。
     * 浏览器 CDP 是抽象 socket，只有 adbd 能连；adb forward 把它转成 App 可连的 9222。
     */
    suspend fun establishBridge(pairPort: Int, code: String, connectPort: Int): PairState = withContext(Dispatchers.IO) {
        val bridge = WbAdbBridge(context)
        if (!bridge.isAvailable()) {
            _pairState.value = _pairState.value.copy(
                failed = true, message = "adb 不可用：nativeLibraryDir 未就绪"
            )
            return@withContext _pairState.value
        }
        _pairState.value = _pairState.value.copy(message = "正在建立 adb 通道（pair → connect → forward）…")
        val r = bridge.establish(pairPort, code, connectPort)
        val next = _pairState.value.copy(
            paired = true,
            failed = false,
            forwardReady = r.ok,
            forwardDetail = r.detail,
            connectAddress = "127.0.0.1:${WbAdbBridge.CDP_PORT}",
            message = if (r.ok) "CDP 通道已就绪（9222）" else "forward 未完成，请看下方详情",
        )
        _pairState.value = next
        next
    }

    /**
     * 健康检查：只判断「浏览器有没有页面」，绝不再用 adb listForwards 判断通道。
     *
     * 关键修复（用户实测）：无线调试的 adb connect 端口会随系统变化，listForwards
     * 连的是旧端口（如 localhost:38469），失败就误判成"通道断开→请重新配对"。
     * 但用户其实配对好了、只是没打开 Kimi。配对状态一旦成功就必须一直保持信任，
     * 没页面只说明浏览器还没开网页 -> 提示等待并自动监测，绝不提示重连 ADB。
     */
    suspend fun healthCheck(): PairState = withContext(Dispatchers.IO) {
        val cur = _pairState.value
        if (!cur.paired) return@withContext cur // 没配对过才需要引导，配对后永不回退
        val pages = CdpCapture().listPages()
        val next = if (pages.isNotEmpty()) {
            cur.copy(
                forwardReady = true,
                cdpReady = true,
                cdpPages = pages.size,
                message = "CDP 已连通",
            )
        } else {
            // 9222 没页面 = 浏览器没打开网页，不是通道断开。保持配对/forward 状态。
            cur.copy(
                forwardReady = true,
                cdpReady = false,
                cdpPages = 0,
                message = "已连接，等待 Kimi 打开浏览器（自动监测中）",
            )
        }
        _pairState.value = next
        next
    }

    /** 探测本机 9222 CDP 页面：纯粹更新页面数，不动配对/forward 状态。 */
    suspend fun probeCdp(): PairState = withContext(Dispatchers.IO) {
        val pages = CdpCapture().listPages()
        val cur = _pairState.value
        val next = cur.copy(
            cdpPages = pages.size,
            cdpReady = pages.isNotEmpty(),
            forwardReady = true,
            message = if (pages.isNotEmpty()) "CDP 已连通"
                      else "已连接，等待 Kimi 打开浏览器（自动监测中）",
        )
        _pairState.value = next
        next
    }
}
