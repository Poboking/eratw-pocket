package com.eratw.port.android

import androidx.compose.runtime.Composable
import com.eratw.port.core.compat.NativePluginDescriptor
import kotlinx.coroutines.CoroutineScope

/**
 * 插件配置面板的**跨回收状态容器**（屏级持有）。
 *
 * 设置页是 `LazyVerticalStaggeredGrid`：卡片滚出视口就会被回收，卡内 `remember` 随之销毁。
 * 密钥草稿、进行中的测试、上一次结果都必须活过回收 —— 与 `modQuery` / `modBatchSelection`
 * 外提同一条纪律。
 *
 * 容器按 [pluginId] 存 `Any`，**不认识任何具体插件的类型**：加插件不需要改这里，也不需要
 * 改 `PluginPolicyCard` 的签名（重构前它直接收了 `AiChatCardState`，加第二个插件就得改）。
 */
internal class PluginPanelHost {

    private val states = HashMap<String, Any>()

    /** 取（必要时创建）某个插件面板的状态对象；同一 [pluginId] 全程同一实例。 */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> state(pluginId: String, create: () -> T): T =
        states.getOrPut(pluginId) { create() } as T
}

/**
 * 插件配置面板注册表（PLUGIN-ASSEMBLY 的 app 侧展示面）。
 *
 * 骨架 [PluginPolicyCard] 只调这两个入口，**不含任何插件名**：
 * - [displayName]：插件 id → 本档展示名（禁载列表与配置卡共用）；
 * - [Panel]：插件 id → 该插件的配置面 Composable。
 *
 * 加一个插件 = 清单加一条 + [NativePluginWiring] 加适配器 + 这里加一个分支，设置页骨架
 * 零改动（`specs/native-plugins.input.yaml` 头部承诺的"不改设置页骨架"由此成立）。
 *
 * 未映射的 id **直接炸**：清单新增条目漏补三语文案键属于验收红（AGENTS.md §6），
 * 不让裸 id 上屏冒充文案。
 */
internal object PluginConfigPanels {

    /** 插件 id → 展示名。 */
    fun displayName(id: String, lang: SettingsLanguage): String = when (id) {
        NATIVE_PLUGIN_AI_CHAT -> AiChatCopy.of(lang).name
        else -> error("插件 $id 未映射展示名（补三语文案键）")
    }

    /**
     * 插件 id → 该插件的配置面。
     *
     * 未登记专属面板的插件走 [GenericExtensionPanel] 兜底（按清单 `configFields` 出只读说明），
     * **不再静默空白** —— 装了扩展却什么都没有，玩家会判成「扩展坏了」。
     * 新增扩展要专属交互时，在这里加一行 + 用 [ExtensionSection]/[ExtensionField] 组装。
     */
    @Composable
    fun Panel(
        plugin: NativePluginDescriptor,
        lang: SettingsLanguage,
        host: PluginPanelHost,
        scope: CoroutineScope,
    ) {
        when (plugin.id) {
            NATIVE_PLUGIN_AI_CHAT -> AiChatSettingsCard(plugin, lang, host, scope)
            else -> GenericExtensionPanel(plugin, lang)
        }
    }
}
