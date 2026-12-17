package io.github.mangi.eta.wbcheckin

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 远程控制的会话 token 用 Android Keystore 加密保存：
 * 密钥材料不落明文、不可导出，只有本 App 能解密。deeplink 不再携带 token。
 */
internal class WbRemoteKeyStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("wb_remote_secure", Context.MODE_PRIVATE)

    fun getToken(): String? = decrypt()

    fun saveToken(token: String) = encrypt(token.trim())

    /** host 非密钥（就是中继域名），明文存，供 App 重启后自动恢复长轮询。 */
    fun getHost(): String? = prefs.getString(KEY_HOST, null)

    fun saveHost(host: String) { prefs.edit().putString(KEY_HOST, host.trim()).commit() }

    fun clear() = prefs.edit().remove(KEY).remove(KEY_HOST).commit()

    private fun decrypt(): String? {
        val encoded = prefs.getString(KEY, null) ?: return null
        return runCatching {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            if (payload.size <= IV_BYTES) return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, payload, 0, IV_BYTES))
            String(cipher.doFinal(payload, IV_BYTES, payload.size - IV_BYTES), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun encrypt(plain: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val payload = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(KEY, Base64.encodeToString(payload, Base64.NO_WRAP)).commit()
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
            generateKey()
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "eta_remote_control_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val KEY = "session_token"
        const val KEY_HOST = "session_host"
    }
}
