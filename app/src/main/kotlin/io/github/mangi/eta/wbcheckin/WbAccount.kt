package io.github.mangi.eta.wbcheckin

import org.json.JSONObject

/**
 * WorkBuddy 账号模型，字段对齐 codebuddy2apip/.wb-switch-state/accounts.json。
 * 仅保留签到 + 刷新所需字段，敏感 token 只存本机私有存储。
 */
internal data class WbAccount(
    val id: String,
    val uid: String,
    val domain: String,
    val email: String = "",
    val nickname: String = "",
    val accessToken: String,
    val refreshToken: String,
    val tokenType: String = "Bearer",
    val enterpriseId: String = "",
    val expiresAt: Long = 0L,        // 毫秒
    val refreshExpiresAt: Long = 0L, // 毫秒
    val refreshedAt: Long = 0L,
    val variant: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("uid", uid)
        put("domain", domain)
        put("email", email)
        put("nickname", nickname)
        put("access_token", accessToken)
        put("refresh_token", refreshToken)
        put("token_type", tokenType)
        put("enterpriseId", enterpriseId)
        put("expiresAt", expiresAt)
        put("refreshExpiresAt", refreshExpiresAt)
        put("refreshedAt", refreshedAt)
        put("variant", variant)
    }

    companion object {
        fun fromJson(o: JSONObject): WbAccount = WbAccount(
            id = o.optString("id"),
            uid = o.optString("uid"),
            domain = o.optString("domain"),
            email = o.optString("email"),
            nickname = o.optString("nickname"),
            accessToken = o.optString("access_token"),
            refreshToken = o.optString("refresh_token"),
            tokenType = o.optString("token_type").ifEmpty { "Bearer" },
            enterpriseId = o.optString("enterpriseId"),
            expiresAt = o.optLong("expiresAt"),
            refreshExpiresAt = o.optLong("refreshExpiresAt"),
            refreshedAt = o.optLong("refreshedAt"),
            variant = o.optString("variant"),
        )
    }
}

/** 账号库（可以从 accounts.json 导入，也可运行时更新） */
internal data class WbAccountStore(val accounts: List<WbAccount>) {
    fun toJsonArray(): org.json.JSONArray = org.json.JSONArray().also { arr ->
        accounts.forEach { arr.put(it.toJson()) }
    }

    companion object {
        fun fromJsonArray(arr: org.json.JSONArray): WbAccountStore = WbAccountStore(
            (0 until arr.length()).mapNotNull { i ->
                runCatching { WbAccount.fromJson(arr.getJSONObject(i)) }.getOrNull()
            },
        )
    }
}
