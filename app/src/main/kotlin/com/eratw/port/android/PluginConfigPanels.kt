package com.eratw.port.android

import androidx.compose.runtime.Composable
import com.kotera.port.core.compat.NativePluginDescriptor

/**
 * 插件配置面板注册表（PLUGIN-ASSEMBLY 的 app 侧展示面）。
 *
 * 骨架 [PluginPolicyCard] 只调这两个入口，**不含任何插件名**：
 * - [displayName]：插件 id → 本档展示名（设置页配置卡标题）；
 * - [Panel]：插件 id → 该插件的配置面 Composable。
 *
 * 261220 换代后 AI 对话补丁的配置权威回到游戏内 `[AI/TTS设置]` 菜单（`global.sav`），
 * 设置页不再放接口/密钥/模型输入面，只留一段说明把玩家指到游戏内菜单；不再有需要跨
 * 回收保存的密钥草稿或测试连接状态，故原先的 `PluginPanelHost` / `CoroutineScope`
 * 外提机制一并撤掉（加新插件要专属交互时再按需引入，不预置死管道）。
 *
 * 未映射的 id **直接炸**：清单新增条目漏补三语文案属于验收红（AGENTS.md §6），
 * 不让裸 id 上屏冒充文案。
 */
internal object PluginConfigPanels {

    /** 插件 id → 展示名（三语）。 */
    fun displayName(id: String, lang: SettingsLanguage): String = when (id) {
        NATIVE_PLUGIN_AI_CHAT -> when (lang) {
            SettingsLanguage.ZH -> "AI 对话补丁"
            SettingsLanguage.EN -> "AI Chat Patch"
            SettingsLanguage.JA -> "AI 対話パッチ"
        }
        else -> error("插件 $id 未映射展示名（补三语文案键）")
    }

    /**
     * 插件 id → 该插件的配置面。
     *
     * 未登记专属面板的插件走 [GenericExtensionPanel] 兜底（按清单 `configFields` 出只读说明），
     * 不静默空白。新增扩展要专属交互时，在这里加一行 + 用 [ExtensionSection] 组装。
     */
    @Composable
    fun Panel(plugin: NativePluginDescriptor, lang: SettingsLanguage) {
        when (plugin.id) {
            NATIVE_PLUGIN_AI_CHAT -> AiChatPatchPanel(lang)
            else -> GenericExtensionPanel(plugin, lang)
        }
    }

    /** AI 对话补丁面板：只说明配置在游戏内哪里，不再提供宿主侧输入面。 */
    @Composable
    private fun AiChatPatchPanel(lang: SettingsLanguage) {
        ExtensionSection(
            title = displayName(NATIVE_PLUGIN_AI_CHAT, lang),
            hint = when (lang) {
                SettingsLanguage.ZH ->
                    "接口地址、密钥、模型与语音朗读都在游戏内「AI/TTS设置」菜单里配置，保存在全局存档中；" +
                        "随包附带的公用密钥位于 plugins/AiKeyBuiltin.txt。"
                SettingsLanguage.EN ->
                    "Endpoint, API key, model and speech settings are configured in the in-game " +
                        "\"AI/TTS Settings\" menu and stored in the global save; the bundled shared key " +
                        "lives in plugins/AiKeyBuiltin.txt."
                SettingsLanguage.JA ->
                    "API アドレス・キー・モデル・音声読み上げはゲーム内の「AI/TTS設定」メニューで設定し、" +
                        "グローバルセーブに保存されます。同梱の共用キーは plugins/AiKeyBuiltin.txt にあります。"
            },
        )
    }
}
