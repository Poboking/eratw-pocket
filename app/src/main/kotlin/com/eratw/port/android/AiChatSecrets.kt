package com.eratw.port.android

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/**
 * AI 对话插件的 API key 安全存储（app 侧，Android Keystore + AES-GCM）。
 *
 * 设计纪律：
 * - **只有 apiKey 加密**，endpoint / model 非机密，由 [AiChatPrefs] 存独立明文 prefs；
 * - 密钥存在 Android Keystore（别名固定），**仅支持 API 23+**；API 21/22 上拒绝写入、
 *   读出空串（宁可功能不可用也不退化成明文存储），设置页据此显示「需要 Android 6.0+」；
 * - 密文写独立 SharedPreferences 文件（`eratw_ai_chat_secrets`），**不进** UiPrefs 主表，
 *   免得被诊断导出 / 上报通道带走；
 * - 读写都只在 UI 线程调用（由 MainActivity / 设置页调用），装配线程只吃构造期快照。
 */
object AiChatSecrets {
    /** 是否支持安全存储（API 23+ 才有 KeyGenParameterSpec；低版本一律不碰明文）。 */
    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M

    /** 已存密钥的可读性（设置页据此区分「没填过」与「填过但读不出来」）。 */
    enum class KeyState {
        /** 没填过（或 API 21/22 不支持安全存储）。 */
        NONE,

        /** 有密文且能正常解密。 */
        READABLE,

        /** 有密文但解不开：系统升级 / 恢复备份 / 清除凭据后 Keystore 密钥已失效。 */
        UNREADABLE,
    }

    /**
     * 探测已存密钥状态（只读，不把明文交给调用方）。
     *
     * 为什么要单独一个入口：[readApiKey] 是 fail-closed 的，读不出来与「没填过」都返回空串，
     * 设置页就分不清「玩家还没填」和「填过、但系统把密钥弄丢了」。后者在部分机型系统升级、
     * 恢复备份、清理安全凭据之后会发生（`AEADBadTagException` / `KeyStoreException`），
     * 玩家看到空输入框只会以为自己没保存过，然后再也连不上 —— 这属于「静默失败」，必须显式提示。
     */
    fun readState(context: Context): KeyState {
        if (!supported) return KeyState.NONE
        val encoded = prefs(context).getString(KEY_API, null)
        return when {
            encoded.isNullOrEmpty() -> KeyState.NONE
            runCatching { decrypt(encoded) }.isSuccess -> KeyState.READABLE
            else -> KeyState.UNREADABLE
        }
    }

    private const val PREFS = "eratw_ai_chat_secrets"
    private const val KEY_API = "api_key_enc"
    private const val KEYSTORE_ALIAS = "eratw_ai_chat_key"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    /** GCM 认证标签长度（bit）：Android Keystore 标准 128。 */
    private const val GCM_TAG_BITS = 128
    /** AES 密钥长度（bit）。 */
    private const val AES_KEY_BITS = 256

    /**
     * 读 apiKey；无存储 / 解密失败返回空串（不把异常抛到设置页）。
     *
     * 失败即关（fail-closed）而不是抛出：本方法的调用点包括**开局装配**（`AiChatPrefs.config`
     * → 运行期快照）与设置页每次按键保存 —— 一条 Keystore 异常从那里冒出去，
     * 玩家看到的是「启动失败屏」而不是「AI 对话不可用」。部分机型在系统升级 / 恢复备份后
     * 会出现密钥失效（`IOException` / `KeyStoreException` / `AEADBadTagException`），
     * 一律按「没有密钥」处理，由设置页提示玩家重新粘贴（2026-12-03 加固）。
     */
    fun readApiKey(context: Context): String {
        if (!supported) return ""
        val encoded = prefs(context).getString(KEY_API, null) ?: return ""
        return runCatching { decrypt(encoded) }.getOrDefault("")
    }

    /** 写 apiKey（空串 = 清除）。返回是否成功；失败时设置页应提示用户。 */
    fun writeApiKey(context: Context, apiKey: String): Boolean {
        if (!supported) return false
        return try {
            if (apiKey.isEmpty()) {
                prefs(context).edit().remove(KEY_API).apply()
            } else {
                prefs(context).edit().putString(KEY_API, encrypt(apiKey)).apply()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun encrypt(plain: String): String {
        val secretKey = key()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val cipherText = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + cipherText, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val raw = Base64.decode(encoded, Base64.NO_WRAP)
        require(raw.size > IV_BYTES)
        val iv = raw.copyOfRange(0, IV_BYTES)
        val cipherText = raw.copyOfRange(IV_BYTES, raw.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(cipherText), Charsets.UTF_8)
    }

    /**
     * 取（必要时生成）Keystore 密钥；API 23+ 由系统保护。
     *
     * `@Synchronized` 不是防「读」而是防**并发首次生成**：两个线程同时走到 `getKey() == null`
     * 会各生成一次同名密钥，后生成的把先生成的覆盖掉 —— 先生成的那份密文从此解不开
     * （表现为玩家保存成功、重开游戏后密钥失效）。首次生成只在「设置页保存密钥」与
     * 「开局装配读密钥」撞车时可能并发，概率低但后果是永久性的，加锁成本可忽略。
     */
    @Synchronized
    private fun key(): java.security.Key {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        ks.getKey(KEYSTORE_ALIAS, null)?.let { return it }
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
        return ks.getKey(KEYSTORE_ALIAS, null)
            ?: error("Android Keystore 生成密钥后仍读不到：$KEYSTORE_ALIAS")
    }
}
