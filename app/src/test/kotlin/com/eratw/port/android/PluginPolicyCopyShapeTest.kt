package com.eratw.port.android

import kotlin.reflect.KProperty1
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [PluginPolicyCopy]（插件策略域**通用**三语表）的形状闸——判据复用 [CopyShapeGate]。
 *
 * 本表现在只放「通用」文案（卡标题 / 缺省档说明 / 启用档说明 / 禁载状态词）；
 * 插件专属文案按插件分段（[AiChatCopy]），各自的形状闸是 `AiChatCopyShapeTest`。
 * 这条分界就是本测试存在的意义：谁往通用表里塞插件专属键，这里的计数立刻红。
 */
class PluginPolicyCopyShapeTest {

    private val copies = listOf(PluginPolicyCopy.ZH, PluginPolicyCopy.EN, PluginPolicyCopy.JA)

    /** 全部键的显式清单（改名必须跟着改这里——形状闸只认列出来的键）。 */
    private val keys: Map<String, KProperty1<PluginPolicyCopy, String>> = mapOf(
        "title" to PluginPolicyCopy::title,
        "intro" to PluginPolicyCopy::intro,
        // 启用档（禁载表为空）替换 intro 的说明，防「已整体禁载」下面空无一物再接配置卡。
        "introActive" to PluginPolicyCopy::introActive,
        "disabled" to PluginPolicyCopy::disabled,
    )

    @Test
    fun `三档条目数相等且与显式键清单对账`() {
        // data class 的 toString 逐个列构造属性：1 个 lang + 4 条键 = 5 个 '='。
        assertEquals(4, keys.size)
        CopyShapeGate.assertKeyCount("PluginPolicyCopy", copies, keys, expectedPerCopy = 5)
    }

    @Test
    fun `每条非空且三档两两不同`() {
        CopyShapeGate.assertNonEmptyAndDistinct(copies, keys)
    }

    @Test
    fun `带读数的句子三档同形（槽位序列与换行数对齐）`() {
        CopyShapeGate.assertSlotsAndNewlinesAligned(copies, keys)
    }

    @Test
    fun `灌满读数后不留任何槽位`() {
        CopyShapeGate.assertNoSlotResidue(copies, keys) { _, template, _ -> template }
    }

    @Test
    fun `语言自证（EN 无汉字、ZH 每条有汉字、JA 每条有假名或汉字）`() {
        CopyShapeGate.assertLanguageSelfEvident(copies, keys)
    }

    @Test
    fun `of 只按设置语言取单例且不串档`() {
        assertEquals(PluginPolicyCopy.ZH, PluginPolicyCopy.of(SettingsLanguage.ZH))
        assertEquals(PluginPolicyCopy.EN, PluginPolicyCopy.of(SettingsLanguage.EN))
        assertEquals(PluginPolicyCopy.JA, PluginPolicyCopy.of(SettingsLanguage.JA))
        assertEquals(SettingsLanguage.ZH, PluginPolicyCopy.ZH.lang)
        assertEquals(SettingsLanguage.EN, PluginPolicyCopy.EN.lang)
        assertEquals(SettingsLanguage.JA, PluginPolicyCopy.JA.lang)
    }
}
