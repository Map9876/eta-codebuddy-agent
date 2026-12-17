package io.github.mangi.eta.wbcheckin

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import io.github.mangi.eta.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 签到执行器：遍历账号 → 必要时刷新 token → 真签到 → 写结果 + 通知。 */
internal object WbCheckinExecutor {
    suspend fun run(context: Context) = withContext(Dispatchers.IO) {
        val store = WbTokenStore(context)
        if (!store.isEnabled()) return@withContext
        val accounts = store.loadAccounts().accounts
        if (accounts.isEmpty()) return@withContext // 未导入账号：静默跳过，不制造假状态

        val client = WbCheckinClient()
        val lines = mutableListOf<String>()
        val sdf = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

        for (acct in accounts) {
            // 当天已有成功记录就不再请求接口，保留首次（多为自动）签到时间。
            store.successToday(acct.id)?.let { first ->
                lines += "${acct.displayName()} 今日已签到（$first）"
                continue
            }
            var current = acct
            // 1) 必要时刷新 token（rotation 写回）
            if (client.needsRefresh(current)) {
                val r = client.refresh(current)
                if (r.ok) {
                    current = r.account
                    store.updateAccount(current)
                } else {
                    store.recordResult(current.id, "REFRESH_FAIL ${sdf.format(Date())}")
                    lines += "${current.displayName()} 刷新失败：${r.msg}"
                    continue
                }
            }
            // 2) 真签到
            when (val res = client.checkin(current)) {
                is WbCheckinClient.CheckinResult.Ok -> {
                    store.recordResult(current.id, "OK ${sdf.format(Date())}")
                    lines += "${current.displayName()} 签到成功"
                }
                is WbCheckinClient.CheckinResult.Already -> {
                    store.recordResult(current.id, "ALREADY ${sdf.format(Date())}")
                    lines += "${current.displayName()} 今天已签到"
                }
                is WbCheckinClient.CheckinResult.Fail -> {
                    store.recordResult(current.id, "FAIL ${sdf.format(Date())}")
                    lines += "${current.displayName()} 签到失败：${res.msg}"
                }
            }
        }

        if (lines.isNotEmpty()) postNotification(context, lines.joinToString("\n"))
    }

    private fun WbAccount.displayName(): String =
        nickname.ifEmpty { email.ifEmpty { id.take(8) } }

    private fun postNotification(context: Context, text: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "wb_checkin"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                nm.createNotificationChannel(
                    NotificationChannel(channelId, "WorkBuddy 保底签到", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
        val n = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("WorkBuddy 保底签到")
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentText(text.lines().firstOrNull() ?: "")
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(0x5742, n) }
    }
}
