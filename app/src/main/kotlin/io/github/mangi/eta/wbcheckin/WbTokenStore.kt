package io.github.mangi.eta.wbcheckin

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.experimental.xor
import org.json.JSONArray
import java.security.MessageDigest

/**
 * 保底签到账号存储：写入应用私有 SharedPreferences。
 *
 * 安全说明：mode_private 的 SharedPreferences 位于 /data/data/<pkg>/ 下，普通应用无法读取；
 * root 前提下本就"无限权限"，这里主要防止明文落进可被推送的仓库 / 备份。
 * 若追求更高安全，可后续替换为 android.security.keystore + EncryptedSharedPreferences
 * （ETA 当前未引入 security-crypto 依赖，先在模块内做轻量混淆，不增加体积）。
 */
internal class WbTokenStore(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 真正读盘（仅 primeCache / 更新时调用）。 */
    private fun lastResultsFromDisk(): Map<String, String> =
        (prefs.all[KEY_LAST_RESULTS] as? String)?.let { raw ->
            runCatching {
                decode(raw).split("\n").mapNotNull { line ->
                    val p = line.split("|", limit = 2)
                    if (p.size == 2) p[0] to p[1] else null
                }.toMap()
            }.getOrDefault(emptyMap())
        } ?: emptyMap()

    fun loadAccounts(): WbAccountStore {
        val raw = prefs.getString(KEY_ACCOUNTS, null) ?: return WbAccountStore(emptyList())
        return runCatching {
            WbAccountStore.fromJsonArray(JSONArray(decode(raw)))
        }.getOrDefault(WbAccountStore(emptyList()))
    }

    /** 整体替换账号库（从 accounts.json 导入时调用）。 */
    fun saveAccounts(store: WbAccountStore) {
        prefs.edit().putString(KEY_ACCOUNTS, encode(store.toJsonArray().toString())).apply()
    }

    /** 就地更新单个账号（刷新后写回新 access/refresh token，rotation 关键）。 */
    fun updateAccount(updated: WbAccount) {
        val current = loadAccounts().accounts.toMutableList()
        val idx = current.indexOfFirst { it.id == updated.id }
        if (idx >= 0) {
            current[idx] = updated
            saveAccounts(WbAccountStore(current))
        }
    }

    fun isEnabled(): Boolean = prefs.getBoolean(KEY_ENABLED, true)
    fun setEnabled(enabled: Boolean) = prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()

    fun checkinHour(): Int = prefs.getInt(KEY_CHECKIN_HOUR, DEFAULT_HOUR)
    fun setCheckinHour(hour: Int) = prefs.edit().putInt(KEY_CHECKIN_HOUR, hour.coerceIn(0, 23)).apply()

    /** forward_server scheme 参数：浏览器请求转发目标域名。 */
    fun forwardServer(): String? = prefs.getString(KEY_FORWARD_SERVER, null)
    fun saveForwardServer(host: String) = prefs.edit().putString(KEY_FORWARD_SERVER, host).apply()

    /** 上次签到记录：读内存缓存，不读盘（侧边栏重组高频调用）。 */
    fun lastResults(): Map<String, String> = resultsCache.value

    fun recordResult(id: String, status: String) {
        val merged = resultsCache.value.toMutableMap()
        merged[id] = status
        _resultsCache.value = merged // 立即更新 UI
        val raw = merged.map { "${it.key}|${it.value}" }.joinToString("\n")

        // 追加签到历史（最近 30 条）：日期|账号|状态
        val day = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        val today = day.take(5) // MM-dd
        val hist = (prefs.all[KEY_HISTORY] as? String)?.let { runCatching { decode(it) }.getOrDefault("") } ?: ""
        val lines = hist.lines().filter { it.isNotBlank() }.toMutableList()

        val success = status.startsWith("OK") || status.startsWith("ALREADY")
        val alreadySuccessToday = lines.any { line ->
            val p = line.split("|", limit = 3)
            p.size >= 3 && p[0].startsWith(today) && p[1] == id &&
                (p[2].startsWith("OK") || p[2].startsWith("ALREADY"))
        }
        // 同一账号当天已有成功记录就不再追加，保留首次成功时间（便于观察是否是自动签到）。
        if (!(success && alreadySuccessToday)) {
            lines.add("$day|$id|$status")
        }
        val newHist = lines.takeLast(30).joinToString("\n")
        prefs.edit()
            .putString(KEY_LAST_RESULTS, encode(raw))
            .putString(KEY_HISTORY, encode(newHist))
            .apply()
    }

    /** 当天是否已成功签到：返回首次成功时间（MM-dd HH:mm），否则 null。 */
    fun successToday(id: String): String? {
        val today = java.text.SimpleDateFormat("MM-dd", java.util.Locale.getDefault()).format(java.util.Date())
        return history().firstNotNullOfOrNull { line ->
            val p = line.split("|", limit = 3)
            if (p.size >= 3 && p[0].startsWith(today) && p[1] == id &&
                (p[2].startsWith("OK") || p[2].startsWith("ALREADY"))) p[0] else null
        }
    }

    /** 签到历史（最近 N 条），每行 "日期|账号|状态"。 */
    fun history(): List<String> {
        val raw = (prefs.all[KEY_HISTORY] as? String)?.let { runCatching { decode(it) }.getOrDefault("") } ?: ""
        return raw.lines().filter { it.isNotBlank() }
    }

    // ---- 轻量混淆：防肩窥/防误提交明文，非强加密 ----
    private fun encode(plain: String): String {
        val bytes = plain.toByteArray(Charsets.UTF_8)
        val key = obfuscationKey()
        val xored = ByteArray(bytes.size) { (bytes[it] xor key[it % key.size].toByte()).toByte() }
        return Base64.encodeToString(xored, Base64.NO_WRAP)
    }

    private fun decode(cipher: String): String {
        val xored = Base64.decode(cipher, Base64.NO_WRAP)
        val key = obfuscationKey()
        val bytes = ByteArray(xored.size) { (xored[it] xor key[it % key.size].toByte()).toByte() }
        return String(bytes, Charsets.UTF_8)
    }

    private fun obfuscationKey(): ByteArray {
        // 基于包名 + 应用私有目录的确定性串；不依赖设备硬件 ID（避免权限问题）。
        val seed = (context.packageName + context.applicationInfo.dataDir)
        val md5 = MessageDigest.getInstance("MD5").digest(seed.toByteArray(Charsets.UTF_8))
        return (md5 + md5).copyOfRange(0, 32) // 32 字节循环密钥
    }

    companion object {
        // 签到结果内存缓存：侧边栏重组只读这里，绝不每次读盘（否则侧边栏动画/滑动会卡）。
        private val _resultsCache = MutableStateFlow<Map<String, String>>(emptyMap())
        val resultsCache: StateFlow<Map<String, String>> = _resultsCache
        @Volatile private var cacheLoaded = false

        /** 供 App 启动时一次性加载。 */
        fun primeCache(context: Context) {
            if (cacheLoaded) return
            cacheLoaded = true
            _resultsCache.value = WbTokenStore(context).lastResultsFromDisk()
        }

        private const val PREFS_NAME = "wb_checkin_prefs"
        private const val KEY_ACCOUNTS = "accounts"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_CHECKIN_HOUR = "checkin_hour"
        private const val KEY_LAST_RESULTS = "last_results"
        private const val KEY_HISTORY = "checkin_history"
        private const val KEY_FORWARD_SERVER = "forward_server"
        private const val DEFAULT_HOUR = 9
    }
}
