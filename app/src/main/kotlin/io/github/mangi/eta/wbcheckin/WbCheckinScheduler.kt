package io.github.mangi.eta.wbcheckin

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar

/**
 * 保底签到调度：用 AlarmManager 注册每天固定小时的周期闹钟。
 * - 开机 / 时间变更 / 应用更新由 [WbBootReceiver] 重新注册（天然满足"开机自启"）。
 * - 不使用 ETA 的 prompt 驱动定时任务——签到是纯 HTTP，不能依赖模型调用/联网可用性。
 */
internal object WbCheckinScheduler {
    const val ACTION_RUN = "io.github.mangi.eta.wbcheckin.RUN"
    private const val REQUEST_CODE = 0x5742 // 'WB'

    fun schedule(context: Context) {
        val store = WbTokenStore(context)
        if (!store.isEnabled()) {
            cancel(context)
            return
        }
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pendingIntent(context)
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, store.checkinHour())
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        // 若今天的时间点已过，设为明天（AlarmManager 的 RTC_WAKEUP 会自动跳到下一次）。
        val trigger = cal.timeInMillis
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, trigger, pi)
            }
        }
    }

    /** 立即试跑一次（供调试/用户点按）。 */
    fun runNow(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pendingIntent(context)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 800, pi)
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 800, pi)
            }
        }
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        runCatching { am.cancel(pendingIntent(context)) }
    }

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, WbBootReceiver::class.java).setAction(ACTION_RUN)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        return PendingIntent.getBroadcast(context, REQUEST_CODE, intent, flags)
    }
}
