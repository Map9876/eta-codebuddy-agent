package io.github.mangi.eta.wbcheckin

import android.util.Base64
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 远程控制的端到端加密：从 deeplink 传入的 token 派生 AES-256 密钥，
 * 命令与结果都用 AES-256-GCM 加密（带 IV + 认证标签），无 token 无法访问/伪造。
 * 中继服务端只做密文转发，看不到明文（零知识中继）。
 */
internal object WbCrypto {
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val IV_BYTES = 12

    /** token → 32 字节密钥（SHA-256），双方用同一 token 得到同一密钥。 */
    private fun key(token: String): SecretKeySpec {
        val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
        return SecretKeySpec(digest, "AES")
    }

    /** 加密：返回 Base64(IV(12) + ciphertext+tag)。 */
    fun encrypt(plain: String, token: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(token))
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val payload = ByteArray(iv.size + ct.size)
        System.arraycopy(iv, 0, payload, 0, iv.size)
        System.arraycopy(ct, 0, payload, iv.size, ct.size)
        return Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    /** 解密：输入 Base64(IV + ciphertext+tag)。失败返回 null（认证失败=被篡改或无权限）。 */
    fun decrypt(payloadB64: String, token: String): String? = try {
        val payload = Base64.decode(payloadB64, Base64.NO_WRAP)
        if (payload.size <= IV_BYTES) null else {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE, key(token),
                GCMParameterSpec(GCM_TAG_BITS, payload, 0, IV_BYTES),
            )
            String(cipher.doFinal(payload, IV_BYTES, payload.size - IV_BYTES), Charsets.UTF_8)
        }
    } catch (_: Throwable) { null }
}
