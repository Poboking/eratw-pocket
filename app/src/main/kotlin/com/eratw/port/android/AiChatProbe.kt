package com.eratw.port.android

import android.content.Context
import com.eratw.port.core.plugin.ChatTransportException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 设置页「测试连接」的**纯 IO 主体**（不碰 Compose state、不碰主线程）。
 *
 * ## 为什么独立成一个对象
 *
 * 重构前它是 `SettingsActivity` 里的两个 `private suspend fun`，并且：
 * - 自己 new 了一套 `HttpsChatTransport` + `TimeoutGuardedTransport`，与 `MainActivity`
 *   的生产装配各写一份（测试 20 s / 生产 60 s，参数必然漂移）；
 * - `writeApiKey` / `readState` 直接在**主线程**跑 Keystore。
 *
 * 现在走 [NativePluginWiring.transportOf]（清单 `transportId` 的唯一消费点，只换超时档），
 * 整段在 [Dispatchers.IO] 上执行，调用方只负责把结果写回 state 与上屏。
 */
internal object AiChatProbe {

    /** 测试用的极短 prompt：只要服务商肯回一句，就证明端点/密钥/模型三件都对。 */
    private const val TEST_PROMPT = "ping"

    /**
     * 一次测试的全部结果。
     *
     * [keySaved] / [keyUnreadable] 回传给 UI 更新输入面（清草稿、收旧红字），
     * [outcome] 是玩家看到的那一行。
     */
    data class Result(
        val outcome: AiChatTestOutcome,
        val keySaved: Boolean,
        val keyUnreadable: Boolean,
    )

    /**
     * 发一次 ping 并翻成结果行；**不抛异常**（调用方只负责上屏）。
     *
     * 顺序有意义：草稿密钥先落盘 → 再读**已保存配置**（与游戏内 `ModelSet` 同一条读路径，
     * 测的就是玩家真正会用的那份值）→ 发布运行期快照 → 发请求。
     */
    suspend fun run(context: Context, draftKey: String, copy: AiChatCopy): Result =
        withContext(Dispatchers.IO) {
            val draft = draftKey.trim()
            val keySaved = draft.isEmpty() || AiChatSecrets.writeApiKey(context, draft)
            val unreadable = AiChatSecrets.readState(context) == AiChatSecrets.KeyState.UNREADABLE
            val config = AiChatPrefs.config(context)
            val ready = keySaved && config.isComplete
            // 配置齐备就先发布运行期快照：即使这次请求失败（多半是网络/密钥问题），
            // 玩家回游戏也不必重开一局才能用上刚填的端点/模型。
            // 直接发布刚读到的 config（里面已含刚落盘的密钥），不再重复解密一次 Keystore。
            if (ready) AiChatPrefs.publishToRuntime(config)
            when {
                !keySaved -> Result(short(copy.keyWriteFailed), keySaved = false, keyUnreadable = unreadable)
                !ready -> Result(short(copy.needConfig), keySaved = true, keyUnreadable = unreadable)
                else -> Result(request(config, copy), keySaved = true, keyUnreadable = unreadable)
            }
        }

    /** 真正发请求那一段；失败按 core 的错误码翻三语（**不再拼接 core 的中文异常消息**）。 */
    private fun request(config: com.eratw.port.core.plugin.AiChatConfig, copy: AiChatCopy): AiChatTestOutcome {
        val transport = testTransport()
            ?: return AiChatTestOutcome(ok = false, message = copy.errBadArgument)
        return try {
            transport.complete(config.endpoint, config.apiKey, config.model, TEST_PROMPT)
            AiChatTestOutcome(ok = true, message = copy.testOk)
        } catch (e: ChatTransportException) {
            AiChatTestOutcome(
                ok = false,
                message = copy.testFailedPrefix + copy.errorText(e.failure, e.httpStatus),
            )
        }
    }

    /** 与游戏内同一条装配路径，只换超时档（清单 transportId 的唯一消费点仍是一处）。 */
    private fun testTransport(): com.eratw.port.core.plugin.ChatTransport? =
        NativePluginWiring.transportIdOf(NATIVE_PLUGIN_AI_CHAT)?.let { transportId ->
            NativePluginWiring.transportOf(
                transportId,
                ChatTimeoutProfile.CONNECTION_TEST,
                slowHint = null,
            )
        }

    private fun short(message: String): AiChatTestOutcome = AiChatTestOutcome(ok = false, message = message)
}
