package io.github.mangi.eta.wbcheckin

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast

/**
 * 跳转系统设置页：仿 Shizuku，直达开发者选项并高亮「无线调试」开关。
 * 没有公开的 WIRELESS_DEBUGGING_SETTINGS action，配对弹窗也没有 intent 入口，
 * 只能把用户送到开发者选项 + `:settings:fragment_args_key` 高亮无线调试条目。
 */
internal object WbSettingsNavigator {

    /** 开发者选项 → 高亮「无线调试」。 */
    fun openWirelessDebugging(context: Context): Boolean {
        // Shizuku 同款：NEW_TASK or CLEAR_TASK + fragment_args_key 高亮无线调试条目。
        val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
        }
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "开发者选项不可用，请先开启开发者选项", Toast.LENGTH_LONG).show()
            false
        }
    }

    /** 本应用详情页（电量/后台权限入口的落地点）。 */
    fun openAppDetails(context: Context) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = android.net.Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try { context.startActivity(intent) } catch (_: ActivityNotFoundException) {}
    }

    /** 电池优化白名单：引导把本 App 设为「不受电池优化」。 */
    fun openBatteryOptimization(context: Context) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val pkg = context.packageName
        val ignored = pm?.isIgnoringBatteryOptimizations(pkg) == true
        if (ignored) { openAppDetails(context); return }
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = android.net.Uri.parse("package:$pkg")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try { context.startActivity(intent) } catch (_: ActivityNotFoundException) { openAppDetails(context) }
    }
}
