package com.eratw.port.android

import kotlin.reflect.KProperty1
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「声明能力」四条三语文案的形状闸（AGENTS §6：新增玩家可见文案三档同加、同步形状闸计数）。
 *
 * 既有 [SettingsStringsModTest] 已贴 detekt LargeClass 阈值（本波禁改阈值 / 禁 baseline / 禁
 * suppress），所以新条目的形状闸单独成文件，复用 [CopyShapeGate] 的四条共享判据；参数化句式
 * 那条（`modCodePermissionsUnknownFormat` 是私有字段）走公开渲染口
 * [SettingsStrings.modCodePermissionsUnknown] 验槽位灌满。
 *
 * 表级聚合闸核对过：`SettingsStringsTest` 用反射 + `all.size > 100` 的下界判据，没有「总键数
 * 精确等于 N」的聚合断言（各段计数都在各自的段级闸里）⇒ 加这四条不需要同步别处的常量。
 */
class SettingsStringsModPermissionsTest {

    private val copies: List<SettingsStrings> = SettingsLanguage.entries.map { SettingsStrings.of(it) }

    private val keys: Map<String, KProperty1<SettingsStrings, String>> = mapOf(
        "modCodePermissionsLabel" to SettingsStrings::modCodePermissionsLabel,
        "modCodePermissionsNone" to SettingsStrings::modCodePermissionsNone,
        "modCodePermissionsUnreadable" to SettingsStrings::modCodePermissionsUnreadable,
    )

    @Test
    fun `键清单要逐条点名（现有 3 条公开字段 + 1 条参数化句式）`() {
        assertEquals("新增文案条目数变了：表与形状闸必须同步", 3, keys.size)
    }

    @Test
    fun `每条非空且三语两两不同`() {
        CopyShapeGate.assertNonEmptyAndDistinct(copies, keys)
    }

    @Test
    fun `槽位与换行三语同形`() {
        CopyShapeGate.assertSlotsAndNewlinesAligned(copies, keys)
    }

    @Test
    fun `语言自证`() {
        CopyShapeGate.assertLanguageSelfEvident(copies, keys)
    }

    @Test
    fun `参数化句式灌满未识别名字后不留槽位`() {
        for (copy in copies) {
            val rendered = copy.modCodePermissionsUnknown("future-cap")
            assertTrue(rendered, rendered.contains("future-cap"))
            assertFalse("灌满后仍留槽位：" + rendered, rendered.contains("{"))
            val plainEntries = listOf(
                copy.modCodePermissionsLabel,
                copy.modCodePermissionsNone,
                copy.modCodePermissionsUnreadable,
            )
            for (text in plainEntries) {
                assertFalse("非参数化条目不该带槽位：" + text, text.contains("{"))
            }
        }
    }
}
