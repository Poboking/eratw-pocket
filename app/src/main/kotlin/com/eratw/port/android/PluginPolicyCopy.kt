package com.eratw.port.android

/**
 * 插件装配域的**通用**玩家面文案表（PLUGIN-ASSEMBLY，三语；2026-12-04 解耦重构后
 * 不再含禁载文案——ERB 禁载是编译期主人显式配置，运行期设置页不展示）。
 *
 * ## 为什么单独一张表
 *
 * [SettingsStrings] 的私有构造器已有 252 个文案参数，JVMS 4.3.3 规定方法参数总数
 * （含 this）不得超过 255 —— 早期把四条键并进大表，app 定向单测直接在类加载期抛
 * `ClassFormatError: Too many arguments in method signature`。故本卡自成一表；
 * 日后给设置页加键也别再往大表塞，先走独立域表。
 *
 * ## 只放通用文案
 *
 * 本表只回答「这张卡叫什么、启用了什么」。**某个插件自己的配置面文案不属于这里** ——
 * 按插件分段（如 [PluginConfigPanels] 内的各插件面板），加第二个插件时不往同一张表堆键。
 * 插件展示名同样由面板注册表 [PluginConfigPanels.displayName] 分发，本表不为任何
 * 具体插件留键。
 *
 * ## 三条硬规矩（与 [ResourcePackCopy] 同口径）
 *
 * 1. **取语言只有一条路**：[of] 只吃 [SettingsLanguage]，壳层从 `SettingsStrings.lang`
 *    取好一次往里传；本表不碰 SharedPreferences、不判系统 Locale。
 * 2. **玩家面不内联字面量**：卡片只消费本表的键或插件分段表的键。
 * 3. **三语同加**：漏一档 `of` 的 when 与三档实例对不上，编译或形状闸必红。
 *
 * @property lang 这一组对应的设置页语言
 */
data class PluginPolicyCopy(
    val lang: SettingsLanguage,

    /** 设置页 Mod 档卡片标题。 */
    val title: String,
    /** 卡片说明：本版启用了哪些插件、配置从哪来。 */
    val intro: String,
) {
    companion object {

        /** 与设置页同源取语言：不许在策略侧再造一套语言判定。 */
        fun of(lang: SettingsLanguage): PluginPolicyCopy = when (lang) {
            SettingsLanguage.ZH -> ZH
            SettingsLanguage.EN -> EN
            SettingsLanguage.JA -> JA
        }

        /** 简体中文：玩家面底稿。 */
        val ZH: PluginPolicyCopy = PluginPolicyCopy(
            lang = SettingsLanguage.ZH,
            title = "扩展插件",
            intro = "当前版本已启用以下扩展插件。它们由移植开发组或受信任的作者提供；相关功能在游戏内完成配置后调用外部 AI 服务。未配置服务信息时，不会发送网络请求。",
        )

        /** English：与 [ZH] 逐条同形，措辞另写。 */
        val EN: PluginPolicyCopy = PluginPolicyCopy(
            lang = SettingsLanguage.EN,
            title = "Extensions",
            intro = "The extensions below are enabled in this build: they are provided by the port " +
                "team or trusted authors, and their scripts call the external model API once " +
                "configured in game. With nothing configured, no network request is made",
        )

        /** 日本語：与 [ZH] 逐条同形，措辞另写。 */
        val JA: PluginPolicyCopy = PluginPolicyCopy(
            lang = SettingsLanguage.JA,
            title = "拡張プラグイン",
            intro = "本版では以下の拡張プラグインが有効です：移植開発チームまたは信頼された作者が提供し、" +
                "関連スクリプトはゲーム内で設定した後に外部モデル API を呼び出します。未設定の場合、通信は行われません",
        )
    }
}
