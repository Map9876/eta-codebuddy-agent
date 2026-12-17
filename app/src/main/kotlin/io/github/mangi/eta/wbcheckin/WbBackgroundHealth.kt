package io.github.mangi.eta.wbcheckin

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat

/**
 * 后台保活健康检测：判断系统是否允许本 App 后台运行（通知权限 + 电池优化）。
 * 国产 ROM 上这两项没开，切后台后进程被冻结/杀掉，会导致对话中断、定时签到失效。
 * 检测到缺失时用通知/引导弹窗提示用户去设置页打开，而不是让用户自己翻设置。
 */
internal object WbBackgroundHealth {

    data class Status(
        val notificationGranted: Boolean,
        val batteryOptimized: Boolean,   // true = 仍受电池优化限制（坏）
        val allGood: Boolean,
        val hint: String,
    )

    fun check(context: Context): Status {
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else true

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val optimized = pm?.isIgnoringBatteryOptimizations(context.packageName) != true

        val problems = mutableListOf<String>()
        if (!notification) problems += "通知权限未开（无法常驻提示/后台通知）"
        if (optimized) problems += "电池优化未豁免（切后台会被冻结，对话/签到中断）"

        return Status(
            notificationGranted = notification,
            batteryOptimized = optimized,
            allGood = problems.isEmpty(),
            hint = if (problems.isEmpty()) "后台运行正常" else problems.joinToString("；"),
        )
    }
}
