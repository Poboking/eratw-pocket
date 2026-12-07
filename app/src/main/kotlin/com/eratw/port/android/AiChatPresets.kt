package com.eratw.port.android

/**
 * AI 对话的**预设服务商**（app 侧产品面数据，不进 core、不进清单）。
 *
 * 为什么要预设：原版语料要求玩家手填 `模型API` / `模型Key` / `模型名称` 三个技术参数，
 * 对普通玩家等于不可用。这里把常见 OpenAI 兼容服务的完整端点与常用模型名内置成一条
 * 预设，玩家只需选一个 + 粘贴密钥（2026-12-02 傻瓜化）。
 *
 * 品牌名不做翻译（`DeepSeek` / `OpenAI` / `SiliconFlow` 三语同形），只有「自定义」这一档
 * 走 [PluginPolicyCopy.presetCustom] 三语文案 —— 避免为品牌名硬造三种译名。
 *
 * 端点语义 = **完整的 chat completions URL**（[HttpsChatTransport] 直接 POST，不再拼路径）。
 */
data class AiChatPreset(
    /** 稳定 id（选中态比对用，不上屏）。 */
    val id: String,
    /** 品牌名；[custom] 档为空串，由文案表补「自定义」。 */
    val label: String,
    /** 完整 chat completions 端点；[custom] 档为空串（玩家自填）。 */
    val endpoint: String,
    /** 预填模型名；[custom] 档为空串。 */
    val model: String,
    /** 是否为「自定义」档（不预填任何值，也不参与端点回显匹配）。 */
    val custom: Boolean = false,
)

object AiChatPresets {

    val DEEPSEEK = AiChatPreset(
        id = "deepseek",
        label = "DeepSeek",
        endpoint = "https://api.deepseek.com/v1/chat/completions",
        model = "deepseek-chat",
    )

    val OPENAI = AiChatPreset(
        id = "openai",
        label = "OpenAI",
        endpoint = "https://api.openai.com/v1/chat/completions",
        model = "gpt-4o-mini",
    )

    val SILICONFLOW = AiChatPreset(
        id = "siliconflow",
        label = "SiliconFlow",
        endpoint = "https://api.siliconflow.cn/v1/chat/completions",
        model = "Qwen/Qwen2.5-7B-Instruct",
    )

    val CUSTOM = AiChatPreset(id = "custom", label = "", endpoint = "", model = "", custom = true)

    /** 展示序（自定义永远最后）。 */
    val ALL: List<AiChatPreset> = listOf(DEEPSEEK, OPENAI, SILICONFLOW, CUSTOM)

    /**
     * 按当前端点回显选中态：与某条预设逐字相等（忽略大小写与首尾空白）即选中该条，
     * 否则落到「自定义」。空端点也算自定义（玩家还没选过）。
     */
    fun match(endpoint: String): AiChatPreset {
        val trimmed = endpoint.trim()
        if (trimmed.isEmpty()) return CUSTOM
        return ALL.firstOrNull { !it.custom && it.endpoint.equals(trimmed, ignoreCase = true) } ?: CUSTOM
    }
}
