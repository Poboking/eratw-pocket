package com.eratw.port.android

/**
 * 「原生 UI 接管屏」（C 档 CALLSHARP 的 ANDROID_UI）的玩家可见文案表（三语）。
 *
 * 域边界：只放这类屏**玩家会读到的字**（标题、确认、取消）。屏的语义（点确认回投什么码）
 * 不在这里，归 NativeUiScreenSpec；技术读数（screenId / intArg）属于诊断面，不进表。
 *
 * 三语齐备是**编译期**保证：三档是同一个 data class 的三个实例，[of] 的 when 对
 * [SettingsLanguage] 穷举，枚举加一档就编译不过；键集合相等同样由 data class 保证
 * （少写一枚构造参数，三个实例一起红）。运行期的形状闸见 NativeUiCopyShapeTest
 * （三语 key 集合相等 + 条目数硬编码 3）。
 *
 * 取语言只有一条路：壳层用 [of] 吃 [SettingsLanguage]（经 UiPrefs.settingsLanguage 的单路
 * 取值），非主线程不许自己判 Locale（AGENTS 文案表约定 §6）。
 */
data class NativeUiCopy(
    val lang: SettingsLanguage,
    /** 原生屏标题（如 ANDROID_UI 的回显屏）。 */
    val nativeUiTitle: String,
    /** 确认按钮。 */
    val nativeUiConfirm: String,
    /** 取消按钮。 */
    val nativeUiCancel: String,
) {
    companion object {
        private val ZH = NativeUiCopy(
            lang = SettingsLanguage.ZH,
            nativeUiTitle = "原生界面",
            nativeUiConfirm = "确定",
            nativeUiCancel = "取消",
        )

        private val EN = NativeUiCopy(
            lang = SettingsLanguage.EN,
            nativeUiTitle = "Native UI",
            nativeUiConfirm = "OK",
            nativeUiCancel = "Cancel",
        )

        private val JA = NativeUiCopy(
            lang = SettingsLanguage.JA,
            nativeUiTitle = "ネイティブUI",
            nativeUiConfirm = "決定",
            nativeUiCancel = "キャンセル",
        )

        /** 与设置页同一路取语言；不认识的值回落 [SettingsLanguage.DEFAULT]。 */
        fun of(lang: SettingsLanguage): NativeUiCopy = when (lang) {
            SettingsLanguage.ZH -> ZH
            SettingsLanguage.EN -> EN
            SettingsLanguage.JA -> JA
        }
    }
}
