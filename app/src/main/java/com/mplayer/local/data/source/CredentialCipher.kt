package com.mplayer.local.data.source

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 凭证字段落盘加密(评审修复 A1):Android Keystore AES/GCM,密钥不出安全硬件。
 *
 * 可用性铁律:**任何 Keystore 异常都不得阻断配置读写主路径** ——
 * - 加密失败 → 降级存明文(安全性退一步,功能绝不塌);
 * - 解密失败(锁屏凭据被清除导致密钥失效等)→ 返回空串,视为未配置,用户重填即可;
 * - 旧明文值(无 [PREFIX] 前缀)原样返回,升级无感,下次保存自然转为密文。
 *
 * 密文格式:`enc:v1:` + Base64(iv) + `:` + Base64(ciphertext),iv 12B/tag 128b。
 * 密文随系统备份迁移无泄漏意义(密钥不随备份走,恢复后解密失败即回未配置态)。
 */
object CredentialCipher {

    private const val KEY_ALIAS = "mplayer_cred_aes"
    private const val PREFIX = "enc:v1:"
    private const val GCM_TAG_BITS = 128
    private const val IV_BYTES = 12

    @Volatile
    private var cachedKey: SecretKey? = null

    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return plain
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, obtainKey())
            val iv = cipher.iv // GCM: init 自动生成 12B 随机 iv
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            PREFIX + Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(ct, Base64.NO_WRAP)
        } catch (_: Exception) {
            plain // 降级明文,不阻断主路径
        }
    }

    fun decrypt(stored: String): String {
        if (!stored.startsWith(PREFIX)) return stored // 旧明文/明文降级值原样返回
        return try {
            val parts = stored.removePrefix(PREFIX).split(":")
            if (parts.size != 2) return ""
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ct = Base64.decode(parts[1], Base64.NO_WRAP)
            if (iv.size != IV_BYTES) return ""
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, obtainKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            "" // 密钥失效等 → 视为未配置,用户重填
        }
    }

    private fun obtainKey(): SecretKey {
        cachedKey?.let { return it }
        synchronized(this) {
            cachedKey?.let { return it }
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            // AndroidKeyStore 的 KeyGenerator 在 generateKey() 时已按 alias 落库,
            // 无需(也不应)再 setEntry —— 重复写会抛异常,白白触发降级路径
            val key = (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: generateKey()
            cachedKey = key
            return key
        }
    }

    private fun generateKey(): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
        }.generateKey()
}
