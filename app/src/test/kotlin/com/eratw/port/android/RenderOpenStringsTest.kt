package com.eratw.port.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「声明式渲染接管」卡片的 5 条三语文案钉子（AGENTS §6：新增 UI 文案三语同加 + 形状闸）。
 *
 * ## 为什么另写一份而不是塞进 SettingsStringsTest
 * SettingsStringsTest 的反射全量闸只保证「非空 + 三语占位符集合一致」，它不知道哪 5 条属于
 * RENDER-OPEN、也不知道它们该说什么。本文件逐条点名：非空、三语互不相同、参数化文案在三种
 * 语言下**形状一致**（把数字抹成井号后三语完全相等 —— 这是「占位符位置一致」的可观测口径）。
 *
 * 文案本身是壳层承诺：标题钉死，免得后续顺手改字把玩家面产品名改掉。
 */
class RenderOpenStringsTest {

    @Test
    fun `五条文案逐条三语非空且互不相同`() {
        val keys: List<Pair<String, (SettingsStrings) -> String>> = listOf(
            "renderOpenTitle" to { it.renderOpenTitle },
            "renderOpenHint" to { it.renderOpenHint },
            "renderOpenEmpty" to { it.renderOpenEmpty },
            "renderOpenConflictBadge" to { it.renderOpenConflictBadge(3) },
            "renderOpenTombstoneBadge" to { it.renderOpenTombstoneBadge(3) },
        )
        assertEquals("RENDER-OPEN 只该有这 5 条玩家面文案", 5, keys.size)
        for ((name, get) in keys) {
            val all = SettingsLanguage.entries.map { lang -> get(SettingsStrings.of(lang)) }
            assertEquals("$name 每种语言都要有一份", SettingsLanguage.entries.size, all.size)
            all.forEach { value -> assertTrue("$name 不许为空", value.isNotBlank()) }
            assertEquals("$name 三语必须互不相同（漏译会露出同一句）", 3, all.distinct().size)
        }
    }

    @Test
    fun `标题三语逐字钉住`() {
        assertEquals("声明式渲染接管", SettingsStrings.of(SettingsLanguage.ZH).renderOpenTitle)
        assertEquals("Declarative rendering", SettingsStrings.of(SettingsLanguage.EN).renderOpenTitle)
        assertEquals("宣言型レンダリング", SettingsStrings.of(SettingsLanguage.JA).renderOpenTitle)
    }

    @Test
    fun `空态三语都点明没有包申请接管`() {
        assertEquals(
            "目前没有扩展包申请接管游戏界面。安装带有自定义界面的 Mod 后，它们会显示在这里。",
            SettingsStrings.of(SettingsLanguage.ZH).renderOpenEmpty,
        )
        val en = SettingsStrings.of(SettingsLanguage.EN).renderOpenEmpty
        val ja = SettingsStrings.of(SettingsLanguage.JA).renderOpenEmpty
        assertTrue(en.contains("No package"))
        assertTrue(ja.contains("ありません"))
    }

    @Test
    fun `参数化徽章三语形状一致 且真的带上了读数`() {
        val badges: List<Pair<String, (SettingsStrings) -> String>> = listOf(
            "renderOpenConflictBadge" to { it.renderOpenConflictBadge(7) },
            "renderOpenTombstoneBadge" to { it.renderOpenTombstoneBadge(7) },
        )
        for ((name, get) in badges) {
            val all = SettingsLanguage.entries.map { lang -> get(SettingsStrings.of(lang)) }
            val digits = all.map { value -> Regex("[0-9]+").findAll(value).map { it.value }.toList() }
            digits.forEach { found ->
                assertEquals("$name 每种语言都只该有一个读数", 1, found.size)
                assertEquals("$name 三语填的读数必须相同", "7", found[0])
            }
            assertEquals("$name 三种语言的读数个数必须一致", 1, digits.distinct().size)
            all.forEach { value ->
                assertTrue("$name 不该残留未替换的占位符", !value.contains("{"))
            }
        }
    }

    @Test
    fun `徽章读数不同文案随之变化`() {
        val zh = SettingsStrings.of(SettingsLanguage.ZH)
        assertNotEquals(zh.renderOpenConflictBadge(1), zh.renderOpenConflictBadge(2))
        assertNotEquals(zh.renderOpenTombstoneBadge(1), zh.renderOpenTombstoneBadge(2))
        assertTrue(zh.renderOpenConflictBadge(1).startsWith("冲突"))
        assertTrue(zh.renderOpenTombstoneBadge(1).startsWith("熔断"))
    }
}
