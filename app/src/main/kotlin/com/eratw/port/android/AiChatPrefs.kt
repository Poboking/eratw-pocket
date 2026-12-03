package com.eratw.port.android

import android.content.Context
import com.eratw.port.core.plugin.AiChatConfig

/**
 * AI 对话插件的配置面（app 侧，UI 线程读写；VM 线程只经 [AiChatRuntimeConfig] 读内存快照）。
 *
 * 三个字段按机密性分级：
 * - endpoint / model：非机密，明文存独立 prefs（`eratw_ai_chat`，不进 UiPrefs 主表）；
 * - apiKey：机密，委托 [AiChatSecrets] 走 Android Keystore 加密。
 *
 * 没有独立启用开关（2026-12-02 傻瓜化）：配置完整即生效，想临时停用就在游戏内点
 * `[AI对话:关闭]`（语料自带按钮）。未配置时适配器只给一行指路提示、不发请求。
 *
 * 与 `NativePluginData.configFields` 的 id（endpoint/apiKey/model）一一对应；设置页按
 * descriptor 的字段表渲染，读写统一走这里，避免两处各写一套键名。
 */
object AiChatPrefs {
    private const val PREFS = "eratw_ai_chat"
    private const val KEY_ENDPOINT = "endpoint"
    private const val KEY_MODEL = "model"
    private const val KEY_PROMPT_EXTRA = "prompt_extra"

    fun endpoint(context: Context): String =
        prefs(context).getString(KEY_ENDPOINT, "").orEmpty()

    fun setEndpoint(context: Context, value: String) {
        prefs(context).edit().putString(KEY_ENDPOINT, value).apply()
    }

    fun model(context: Context): String =
        prefs(context).getString(KEY_MODEL, "").orEmpty()

    fun setModel(context: Context, value: String) {
        prefs(context).edit().putString(KEY_MODEL, value).apply()
    }

    /**
     * 玩家自定义提示词（移植版扩展项；非机密，明文 prefs，多行文本）。
     * 非空时适配器把它追加到语料 prompt 末尾（见 core `AiChatConfig.promptExtra`）。
     */
    fun promptExtra(context: Context): String =
        prefs(context).getString(KEY_PROMPT_EXTRA, "").orEmpty()

    fun setPromptExtra(context: Context, value: String) {
        prefs(context).edit().putString(KEY_PROMPT_EXTRA, value).apply()
    }

    /**
     * 读完整配置（UI 或 IO 线程调用；**绝不在 VM 线程**：Keystore 解密会阻塞游戏循环）。
     * apiKey 来自加密存储。
     *
     * 三个字段一律 `trim()`：粘贴是最常见的输入方式，尾部空格/换行会让
     * 「端点必须是 https:// 开头」「密钥被服务商认成无效」这两类失败凭空出现，
     * 而玩家在输入框里根本看不出差别（2026-12-03 实测反馈）。
     */
    fun config(context: Context): AiChatConfig = AiChatConfig(
        endpoint = endpoint(context).trim(),
        apiKey = AiChatSecrets.readApiKey(context).trim(),
        model = model(context).trim(),
        promptExtra = promptExtra(context).trim(),
    )

    /**
     * UI 线程：把当前配置发布到 [AiChatRuntimeConfig] 内存快照。
     *
     * 设置页每次保存（服务商 / 地址 / 模型 / 密钥）后调用一次，VM 线程下一次 `ModelSet`
     * 就能取到新值 —— 玩家改完配置**不需要重开一局**。
     *
     * 线程：UI 或 IO 线程都可以（**绝不在 VM 线程**）；`refreshKey = true` 时内部经
     * [AiChatSecrets.readApiKey] 读 Keystore，调用方负责把它放到 IO 上（设置页保存按钮与
     * 测试连接各自 `withContext(Dispatchers.IO)`）。
     *
     * @param refreshKey 是否重读加密存储里的 apiKey。端点/模型是**逐键**回调的，每键都做一次
     *   Keystore 解密在低端机上会让输入法掉字（每次解密 1~5 ms，还带系统调用）；而 apiKey
     *   只在「保存密钥 / 清除密钥 / 测试连接落盘」这三处会变，那时才传 `true`，其余时刻复用
     *   快照里已有的密钥。开局装配走 [config] 全量读，所以设置页第一次发布时快照里已经有
     *   密钥（插件未启用时快照为空，但那时本就没有可用的 AI 对话）。
     */
    fun publishToRuntime(context: Context, refreshKey: Boolean = false) {
        val apiKey = if (refreshKey) {
            AiChatSecrets.readApiKey(context).trim()
        } else {
            // 逐键回调路径：复用快照里已有的密钥，不碰 Keystore。
            AiChatRuntimeConfig.current().apiKey
        }
        AiChatRuntimeConfig.publish(
            AiChatConfig(
                endpoint = endpoint(context).trim(),
                apiKey = apiKey,
                model = model(context).trim(),
                promptExtra = promptExtra(context).trim(),
            ),
        )
    }

    /**
     * 已有一份完整配置时直接发布（测试连接刚读过一遍，别再解密一次 Keystore）。
     *
     * 与上面那个重载分开是为了让「读一次、用一次」的路径显式化：调用方手里已有
     * [AiChatConfig] 时不该再触发一轮磁盘 + Keystore IO。
     */
    fun publishToRuntime(config: AiChatConfig) {
        AiChatRuntimeConfig.publish(config)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
