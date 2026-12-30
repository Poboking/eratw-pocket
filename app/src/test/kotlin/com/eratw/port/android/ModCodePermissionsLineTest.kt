package com.eratw.port.android

import com.kotera.port.core.mod.DeclaredPermissions
import com.kotera.port.core.mod.ModPermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 概览卡「声明能力」行的拼装（路 B S4）。
 *
 * 只钉展示口径：已知能力位原文拼接、未知名字带「未识别」标注、**未声明与读不到是两句话**、
 * 整行照「标签：值」句式。装载判定不在这里（本行不参与任何闸）。
 */
class ModCodePermissionsLineTest {

    private val zh: SettingsStrings = SettingsStrings.of(SettingsLanguage.ZH)
    private val en: SettingsStrings = SettingsStrings.of(SettingsLanguage.EN)
    private val ja: SettingsStrings = SettingsStrings.of(SettingsLanguage.JA)

    private fun row(declared: DeclaredPermissions?): ModCodeRow = ModCodeRow(
        packageId = "com.example.demo",
        versions = 1,
        bytes = 10L,
        trusted = true,
        dexLoaderEnabled = true,
        declaredPermissions = declared,
    )

    @Test
    fun `已知与未知能力拼成一行原文`() {
        val value = modCodePermissionsValue(
            zh,
            row(DeclaredPermissions(listOf(ModPermission.NETWORK, ModPermission.FILES), listOf("future-cap"))),
        )
        assertEquals("network、files、future-cap（未识别，原样保留）", value)
    }

    @Test
    fun `只有未知能力时也照原文显示`() {
        val value = modCodePermissionsValue(zh, row(DeclaredPermissions(emptyList(), listOf("future-cap"))))
        assertEquals("future-cap（未识别，原样保留）", value)
    }

    @Test
    fun `未声明与读不到是两句话`() {
        val none = modCodePermissionsValue(zh, row(DeclaredPermissions.EMPTY))
        val unreadable = modCodePermissionsValue(zh, row(null))
        assertEquals(zh.modCodePermissionsNone, none)
        assertEquals(zh.modCodePermissionsUnreadable, unreadable)
        assertNotEquals("未声明不许显示成读不到（会指错排查方向）", none, unreadable)
    }

    @Test
    fun `整行是标签冒号值句式`() {
        val line = modCodePermissionsLine(zh, row(DeclaredPermissions(listOf(ModPermission.AUDIO))))
        assertEquals(zh.modManageDetailLine(zh.modCodePermissionsLabel, "audio"), line)
        assertTrue("行首必须是标签：" + line, line.startsWith(zh.modCodePermissionsLabel))
    }

    @Test
    fun `三语都渲染成非空且互不相同`() {
        val rows = listOf(
            row(DeclaredPermissions(listOf(ModPermission.NETWORK), listOf("future-cap"))),
            row(DeclaredPermissions.EMPTY),
            row(null),
        )
        for (text in listOf(zh, en, ja)) {
            for (r in rows) {
                val line = modCodePermissionsLine(text, r)
                assertTrue(line.isNotBlank())
                assertFalse("占位符必须灌满：" + line, line.contains("{"))
            }
        }
        assertEquals(3, setOf(zh.modCodePermissionsLabel, en.modCodePermissionsLabel, ja.modCodePermissionsLabel).size)
        assertEquals(3, setOf(zh.modCodePermissionsNone, en.modCodePermissionsNone, ja.modCodePermissionsNone).size)
        val unreadableCopies = setOf(
            zh.modCodePermissionsUnreadable,
            en.modCodePermissionsUnreadable,
            ja.modCodePermissionsUnreadable,
        )
        assertEquals("三种语言不许共用同一句「读不到」（否则等于只翻了一档）", 3, unreadableCopies.size)
    }
}
