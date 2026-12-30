package com.eratw.port.android

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.kotera.port.core.plugin.PluginKeyVaultPort
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/**
 * 密钥封装端口的 Android 实现：Android Keystore AES-256-GCM（对齐上游 DPAPI 的
 * 「本机本账户可解、换机换账户解不开」语义）。
 *
 * - 密钥材料在 Keystore 里（别名 [KEYSTORE_ALIAS]），不落盘、不进 APK；
 * - 密文 = Base64(IV(12B) || AES-GCM 密文+Tag)，写进游戏的 `global.sav`（ERB 的
 *   `模型Key` / `AICHAT_PRESET_KEY:*` 槽位）；
 * - **明文补零到至少 [MIN_PLAIN_BYTES] 字节**再加密：ERB `AI_KEY_SYNC` 用
 *   `STRLENS(SRC_KEY) < 120` 判断「这是旧存档遗留的明文 key」；Keystore 密文天然比
 *   DPAPI 短（51 字符 key 的密文 Base64 仅约 108 字符），不补长的话，一旦某天解不开
 *   （如恢复备份后 Keystore 密钥失效），ERB 会把密文当明文重新封一遍并覆盖存档。
 *   补到 64 字节后 Base64 至少 124 字符，稳稳越过 120 阈值，解不开时走 `AI_KEY_BAD` 提示重填。
 * - 解不开一律返回空串（不抛）：跨机导入的 PC `global.sav` 里的 DPAPI 密文、损坏密文、
 *   系统升级后 Keystore 密钥失效都走同一条 fail-closed 路径，由 ERB 显示「密钥失效，请重新填写」。
 */
internal class AndroidPluginKeyVault : PluginKeyVaultPort {

    override fun seal(plain: String): String {
        if (plain.isEmpty()) return ""
        return runCatching {
            val payload = padPlain(plain.toByteArray(Charsets.UTF_8))
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val iv = cipher.iv
            val cipherText = cipher.doFinal(payload)
            Base64.encodeToString(iv + cipherText, Base64.NO_WRAP)
        }.getOrDefault("")
    }

    override fun unprotect(cipher: String): String {
        val trimmed = cipher.trim()
        if (trimmed.isEmpty()) return ""
        return runCatching {
            val raw = Base64.decode(trimmed, Base64.DEFAULT)
            require(raw.size > IV_BYTES)
            val iv = raw.copyOfRange(0, IV_BYTES)
            val cipherText = raw.copyOfRange(IV_BYTES, raw.size)
            val decoder = Cipher.getInstance(TRANSFORMATION)
            decoder.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(GCM_TAG_BITS, iv))
            val plainBytes = decoder.doFinal(cipherText)
            val end = plainBytes.indexOfLast { it != 0.toByte() } + 1
            if (end <= 0) "" else String(plainBytes, 0, end, Charsets.UTF_8)
        }.getOrDefault("")
    }

    private fun padPlain(bytes: ByteArray): ByteArray =
        if (bytes.size >= MIN_PLAIN_BYTES) bytes else bytes.copyOf(MIN_PLAIN_BYTES)

    /**
     * 取（必要时生成）Keystore 密钥。
     *
     * `@Synchronized` 防并发首次生成：两个线程同时看到 `getKey() == null` 会各生成一次
     * 同名密钥，后生成的覆盖先生成的，前一份密文从此解不开。
     */
    @Synchronized
    private fun key(): java.security.Key {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        keyStore.getKey(KEYSTORE_ALIAS, null)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(AES_KEY_BITS)
            .build()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            .apply { init(spec) }
            .generateKey()
        return keyStore.getKey(KEYSTORE_ALIAS, null)
            ?: error("Android Keystore 生成密钥后仍读不到：$KEYSTORE_ALIAS")
    }

    private companion object {
        const val KEYSTORE_ALIAS = "eratw_ai_key_vault"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val GCM_TAG_BITS = 128
        const val AES_KEY_BITS = 256
        /** 明文最少字节数：保证密文 Base64 长度 ≥ 120 字符（ERB 明文/密文判别阈值）。 */
        const val MIN_PLAIN_BYTES = 64
    }
}
