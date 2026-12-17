package io.github.mangi.eta.wbcheckin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 接收：
 * - 系统开机 / 时间变更 / 应用更新 → 重新注册签到闹钟（开机自启关键）；
 * - 签到闹钟触发 → 后台协程执行签到（真打接口，不依赖模型）。
 */
class WbBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.TIME_SET", // 与 Manifest intent-filter 一致（Kotlin 无对应常量）
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManagerAction.LOCKED_BOOT_COMPLETED -> {
                WbCheckinScheduler.schedule(context.applicationContext)
            }
            WbCheckinScheduler.ACTION_RUN -> {
                val pending = goAsync()
                CoroutineScope(SupervisorJob()).launch {
                    try {
                        WbCheckinExecutor.run(context.applicationContext)
                    } finally {
                        pending.finish()
                        // 执行完重新排下一次（防止某些 ROM 的 setExact 只触发一次）。
                        WbCheckinScheduler.schedule(context.applicationContext)
                    }
                }
            }
        }
    }

    private object AlarmManagerAction {
        const val LOCKED_BOOT_COMPLETED = "android.intent.action.LOCKED_BOOT_COMPLETED"
    }
}
