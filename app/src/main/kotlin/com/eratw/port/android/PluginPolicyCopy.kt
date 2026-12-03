package com.eratw.port.android

/**
 * 补丁/插件策略域的**通用**玩家面文案表（PLUGIN-POLICY，2026-11-07，三语）。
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
 * 本表只回答「这张卡叫什么、为什么禁载、启用了什么」。**某个插件自己的配置面文案
 * 不属于这里** —— 按插件分段（如 [AiChatCopy]），加第二个插件时不往同一张表堆键。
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
    /** 卡片说明（**仅缺省档**）：为什么这些补丁被整体禁载、禁载后还有没有影响。 */
    val intro: String,
    /** 卡片说明（**仅启用档**，禁载表为空时替代 [intro]）：本版启用了哪些插件、配置从哪来。 */
    val introActive: String,
    /** 每个目录条目后面的状态词（整体禁载，不是停用某个方法）。 */
    val disabled: String,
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
            title = "补丁兼容性",
            intro = "以下游戏自带补丁在本版已整体禁载（其脚本不会装载）——相关报错不会再出现，游戏其余部分不受影响",
            introActive = "本版已启用下列插件：相关脚本会按下方设置调用外部模型接口；未填写配置时不会发起任何网络请求",
            disabled = "已整体禁载",
        )

        /** English：与 [ZH] 逐条同形，措辞另写。 */
        val EN: PluginPolicyCopy = PluginPolicyCopy(
            lang = SettingsLanguage.EN,
            title = "Patch compatibility",
            intro = "These bundled patches are excluded entirely - their ERB scripts are never loaded; " +
                "related errors are gone and nothing else is affected",
            introActive = "The plugins below are enabled in this build: their scripts call the external " +
                "model API with the settings below. With nothing configured, no network request is made",
            disabled = "Fully excluded",
        )

        /** 日本語：与 [ZH] 逐条同形，措辞另写。 */
        val JA: PluginPolicyCopy = PluginPolicyCopy(
            lang = SettingsLanguage.JA,
            title = "パッチ互換性",
            intro = "以下の同梱パッチは本版でスクリプトごと読み込みを無効化しています——" +
                "関連エラーは表示されず、他の機能には影響しません",
            introActive = "本版では以下のプラグインが有効です：関連スクリプトは下記の設定で外部モデル API を" +
                "呼び出します。未設定の場合、通信は行われません",
            disabled = "読み込み無効",
        )
    }
}
