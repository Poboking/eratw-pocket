package com.eratw.port.android

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 叙事译文叠层开关（NARR-1 批次 2c）的**玩家面接线哨兵**。
 *
 * 照 `ModRuntimeSwitchWiringTest` 的口径：闸本体（[UiPrefs] 读写层 + `GameHost(narrTranslationEnabled=)`
 * + `MainActivity` 单路读数 + 设置页开关行）任一环掉了当场红。不测行为（SettingsActivity 挂在
 * Android 运行时上），只钉源码形状；缺省值 = 关（试点、数据源未接），改缺省必须先改这里。
 */
class NarrTranslationSwitchWiringTest {

    private fun sourceOf(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/com/eratw/port/android/$name"),
            File("../app/src/main/kotlin/com/eratw/port/android/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 $name（试了 ${candidates.joinToString { it.path }}）")
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }

    @Test
    fun `缺省是关`() {
        assertFalse("叙事译文叠层缺省必须为关（试点，数据源未接）", UiPrefs.DEFAULT_NARR_TRANSLATION_ENABLED)
    }

    @Test
    fun `设置页开关接到读写层`() {
        val settings = sourceOf("SettingsActivity.kt")
        assertTrue(
            "设置页必须在 UI 线程读一次开关现状",
            settings.contains(
                "var narrTranslationEnabled by remember { mutableStateOf(UiPrefs.narrTranslationEnabled(context)) }",
            ),
        )
        assertTrue(
            "开关把新值写回偏好表",
            settings.contains("UiPrefs.setNarrTranslationEnabled(context, enabled)"),
        )
        assertTrue(
            "开关行必须用真文案（不许内联字面量）",
            settings.contains("title = text.narrTranslationTitle") &&
                settings.contains("hint = text.narrTranslationHint"),
        )
        assertTrue(
            "开关行接成组 SwitchUi（值 + 写点）",
            settings.contains("narrTranslation = SwitchUi(") &&
                settings.contains("checked = narrTranslationEnabled,") &&
                settings.contains("narrTranslationEnabled = enabled"),
        )
    }

    @Test
    fun `单路读数与宿主接线`() {
        val main = sourceOf("MainActivity.kt")
        assertTrue(
            "装配期在 VM 线程，读数只在 MainActivity 取一次",
            main.contains("narrTranslationEnabled = UiPrefs.narrTranslationEnabled(this),"),
        )
        val host = sourceOf("GameHost.kt")
        assertTrue(
            "宿主构造参数缺省为 false（关态零接触）",
            host.contains("private val narrTranslationEnabled: Boolean = false,"),
        )
        assertTrue(
            "会话装配点必须按开关挂/不挂叠层（挂 NarrOverlayRuntime.overlay，关侧保持 null）",
            host.contains("fresh.console.narrTextTransform =") &&
                host.contains("if (narrTranslationEnabled)") &&
                host.contains("NarrOverlayRuntime.overlay"),
        )
    }

    @Test
    fun `文案表三语条目在表`() {
        val strings = sourceOf("SettingsStrings.kt")
        assertTrue(strings.contains("val narrTranslationTitle: String = tr("))
        assertTrue(strings.contains("val narrTranslationHint: String = tr("))
    }
}
