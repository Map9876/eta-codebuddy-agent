package io.github.mangi.eta

import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Handler
import android.os.Looper
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import io.github.mangi.eta.agent.browser.BrowserSessionRegistry
import io.github.mangi.eta.agent.mcp.server.McpServerHostSettingsRepository
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AppStrings
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 模块 UI 进程的 Application。
 *
 * 在进程启动时注册 [XposedServiceHelper] 监听器，框架会通过 XposedProvider 推送 binder，
 * 随后 UI 即可拿到 [XposedService] 写入 RemotePreferences，跨进程同步到各 hook 进程。
 */
class EtaApp : Application(), XposedServiceHelper.OnServiceListener {

    /** 仅主进程创建；`:voice` / `:recognition` 等辅助进程保持为 null。 */
    internal var container: AppContainer? = null
        private set

    /** WorkBuddy CDP 抓包 MCP Server（暴露 cdp_capture 给对话 AI）。按需启动，默认关闭省电。 */
    internal var wbMcpServer: io.github.mangi.eta.wbcheckin.WbMcpServer? = null
        private set

    /** 开启 CDP 抓包 MCP（用户点用时调用），并自动注册进 ETA 的 MCP 列表。 */
    suspend fun startWbMcp(): Boolean = runCatching {
        if (wbMcpServer == null) {
            wbMcpServer = io.github.mangi.eta.wbcheckin.WbMcpServer(this).also { it.start() }
        }
        io.github.mangi.eta.wbcheckin.WbMcpAutoRegister.ensureRegistered()
        true
    }.getOrDefault(false)

    /** 关闭 CDP 抓包 MCP（省电），并自动从 MCP 列表移除。 */
    suspend fun stopWbMcp() {
        wbMcpServer?.stop()
        wbMcpServer = null
        io.github.mangi.eta.wbcheckin.WbMcpAutoRegister.remove()
    }

    interface ServiceStateListener {
        fun onServiceStateChanged(service: XposedService?)
    }

    override fun onCreate() {
        super.onCreate()
        AppStrings.init(this)
        Prefs.initLocal(this)
        // WorkBuddy 保底签到：主进程注册每天定时闹钟；开机/时间变更由 WbBootReceiver 重排。
        // 纯 HTTP + AlarmManager，不依赖 Agent Runtime 或模型调用。
        if (!AppProcessPolicy.shouldInitializeFullRuntime(Application.getProcessName(), packageName)) {
            return
        }
        container = AppContainer(this).also(AppContainer::initialize)
        McpServerHostSettingsRepository.init(this)
        XposedServiceHelper.registerListener(this)
        // WorkBuddy 保底签到：主进程注册每天定时闹钟（纯 HTTP + AlarmManager，不依赖模型）。
        runCatching {
            io.github.mangi.eta.wbcheckin.WbTokenStore.primeCache(this) // 一次性加载签到状态到内存
            io.github.mangi.eta.wbcheckin.WbCheckinScheduler.schedule(this)
        }
        // CDP 抓包 MCP Server 全自动启动（无需手动开关）：对话 AI 始终可用 cdp_capture 抓包。
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob()).launch {
            startWbMcp()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            BrowserSessionRegistry.releaseIdlePages()
        }
    }

    override fun onServiceBind(service: XposedService) {
        serviceInstance = service
        Prefs.reconcileAgentPreferences(service)
        dispatch(service)
    }

    override fun onServiceDied(service: XposedService) {
        // 只有当前持有的 service 死亡时才清空并派发 null；
        // 多 framework 场景下死掉的可能是已被替换的旧实例，无需影响 UI。
        if (serviceInstance === service) {
            serviceInstance = null
            dispatch(null)
        }
    }

    companion object {
        @Volatile
        var serviceInstance: XposedService? = null
            private set

        private val listeners = CopyOnWriteArraySet<ServiceStateListener>()
        private val mainHandler = Handler(Looper.getMainLooper())

        fun addServiceStateListener(listener: ServiceStateListener, notifyImmediately: Boolean) {
            listeners.add(listener)
            if (notifyImmediately) {
                dispatchTo(listener, serviceInstance)
            }
        }

        fun removeServiceStateListener(listener: ServiceStateListener) {
            listeners.remove(listener)
        }

        private fun dispatch(service: XposedService?) {
            listeners.forEach { dispatchTo(it, service) }
        }

        private fun dispatchTo(listener: ServiceStateListener, service: XposedService?) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                listener.onServiceStateChanged(service)
            } else {
                mainHandler.post {
                    if (listeners.contains(listener)) {
                        listener.onServiceStateChanged(service)
                    }
                }
            }
        }
    }
}
