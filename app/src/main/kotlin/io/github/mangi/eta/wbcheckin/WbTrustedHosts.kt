package io.github.mangi.eta.wbcheckin

import android.content.Context

/**
 * 远程控制的"首次信任"库：host -> TLS 证书 SHA-256 指纹。
 *
 * 设计：
 * - 首次连接陌生 host 时在 UI 弹窗确认，确认后存 host+证书指纹；
 * - 之后同一 host 且证书指纹一致 -> 静默直连（零摩擦）；
 * - host 相同但证书指纹变了（域名被接管/中间人）-> 视为不信任，强制重新确认。
 *
 * host 统一规范化为 scheme://host[:port]（小写、去尾斜杠、去 path/query），
 * 避免 `https://x.cnb.run/` 与 `https://x.cnb.run` 被当成两个 host。
 * 存的是 SharedPreferences 明文（非密钥，仅是域名+公钥指纹，可公开），不涉及敏感信息。
 */
internal class WbTrustedHosts(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("wb_trusted_hosts", Context.MODE_PRIVATE)

    fun fingerprint(host: String): String? = prefs.getString(key(host), null)

    fun isTrusted(host: String): Boolean = fingerprint(host) != null

    /** 已信任且证书指纹一致（忽略大小写与冒号差异）。 */
    fun matches(host: String, certFingerprint: String): Boolean {
        val stored = fingerprint(host) ?: return false
        return canonical(stored) == canonical(certFingerprint)
    }

    fun trust(host: String, certFingerprint: String) {
        prefs.edit().putString(key(host), canonical(certFingerprint)).commit()
    }

    fun remove(host: String) {
        prefs.edit().remove(key(host)).commit()
    }

    private fun key(host: String) = normalize(host)

    companion object {
        /** 把 deeplink 的 host 参数规范成 scheme://authority（小写、无 path/query/尾斜杠）。 */
        fun normalize(raw: String): String {
            var s = raw.trim()
            val schemeEnd = s.indexOf("://")
            val scheme = if (schemeEnd >= 0) s.substring(0, schemeEnd).lowercase() else "https"
            val rest = if (schemeEnd >= 0) s.substring(schemeEnd + 3) else s
            val authority = rest.substringBefore("/").substringBefore("?").substringBefore("#")
            return "$scheme://${authority.lowercase()}"
        }

        /** 指纹规范化：去空格/冒号、转大写，便于显示值与存储值比较。 */
        fun canonical(fp: String): String = fp.uppercase().replace(":", "").replace(" ", "")
    }
}
