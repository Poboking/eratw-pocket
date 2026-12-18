package com.eratw.port.android

/**
 * 「主题」设置项的三语文案表（ZH / EN / JA）。
 *
 * ## 为什么独立成表
 *
 * [SettingsStrings] 的构造函数参数已贴着 JVM 方法描述符「一个方法最多 255 个参数槽」的上限
 * （见 [PlayerStatsCopy] 的头注），新增文案一律另起小表，语言只经 [SettingsLanguage] 单路取。
 *
 * ## 形状闸
 *
 * 字段数 = 8 枚文案（title / hint + 三档各自的 label / hint）+ lang = 9 个实例字段，
 * 由 `ThemeCopyShapeTest` 逐项钉住：条目数、三档非空、三语互不相同、ZH 档是中文、
 * EN 档零汉字、JA 档不得整句英文。改表必须同步改那张闸的计数。
 */
data class ThemeCopy(
    val lang: SettingsLanguage,
    /** 卡片标题。 */
    val title: String,
    /** 卡片说明。 */
    val hint: String,
    /** 经典档显示名。 */
    val classicLabel: String,
    /** 经典档一句话说明。 */
    val classicHint: String,
    /** 现代档显示名。 */
    val modernLabel: String,
    /** 现代档一句话说明。 */
    val modernHint: String,
    /** TOUHOU 档（「幻想郷」）显示名。 */
    val touhouLabel: String,
    /** TOUHOU 档一句话说明。 */
    val touhouHint: String,
) {
    companion object {

        private val ZH = ThemeCopy(
            SettingsLanguage.ZH,
            "主题",
            "切换壳层的配色、字阶与圆角；设置保存后立即生效，游戏画面不受影响。",
            "经典",
            "默认外观：墨色面板与中等圆角。",
            "现代",
            "抬高的卡面、更大的圆角与字阶。",
            "幻想乡",
            "墨绿底、朱红强调与和风字阶。",
        )

        private val EN = ThemeCopy(
            SettingsLanguage.EN,
            "Theme",
            "Switch the shell's colors, type scale and corner radii. " +
                "Changes apply immediately and do not affect the game screen.",
            "Classic",
            "The default look: ink panels and medium corners.",
            "Modern",
            "Elevated cards with larger corners and type.",
            "Gensokyo",
            "Deep green, vermilion accents and a Japanese type scale.",
        )

        private val JA = ThemeCopy(
            SettingsLanguage.JA,
            "テーマ",
            "シェルの配色・文字サイズ・角丸を切り替えます。変更は保存後すぐに反映され、ゲーム画面には影響しません。",
            "クラシック",
            "既定の外観：墨色のパネルと中程度の角丸。",
            "モダン",
            "カードを一段高く、角丸と文字を大きめに。",
            "幻想郷",
            "深緑の地に朱の差し色、和風の文字階層。",
        )

        /** 与设置页 `text.lang` 同源的单路取值；不认识的值回落 [SettingsLanguage.DEFAULT]。 */
        fun of(lang: SettingsLanguage): ThemeCopy = when (lang) {
            SettingsLanguage.ZH -> ZH
            SettingsLanguage.EN -> EN
            SettingsLanguage.JA -> JA
        }
    }
}
