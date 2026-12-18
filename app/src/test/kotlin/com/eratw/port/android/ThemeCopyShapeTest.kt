package com.eratw.port.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ThemeCopy] 的形状闸：条目数、三语、三档非空、语言字形约束。
 *
 * 改表必须同步改这里的计数（AGENTS §6.2）。
 */
class ThemeCopyShapeTest {

    @Test
    fun everyLanguageHasSameShape() {
        val copies = SettingsLanguage.entries.map { ThemeCopy.of(it) }
        assertEquals(SettingsLanguage.entries.size, copies.size)
        assertEquals(SettingsLanguage.entries.size, 3)

        val fields = ThemeCopy::class.java.declaredFields
            .filter { !it.isSynthetic && !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }
        // 9 字段 = lang + 8 枚文案（title / hint / 3 档 × (label + hint)）。
        assertEquals(9, fields.size)

        copies.forEach { copy ->
            assertEquals(ShellCopyFields, listOf(
                copy.title, copy.hint,
                copy.classicLabel, copy.classicHint,
                copy.modernLabel, copy.modernHint,
                copy.touhouLabel, copy.touhouHint,
            ).map { it.isNotBlank() })
        }
        copies.forEach { copy ->
            copy.strings().forEach { assertTrue("空文案：$copy", it.isNotBlank()) }
        }
    }

    @Test
    fun threeLanguagesAreDistinct() {
        val sets = SettingsLanguage.entries.map { lang ->
            ThemeCopy.of(lang).strings().toSet()
        }
        assertEquals(3, sets.toSet().size)
        assertTrue(sets[0].intersect(sets[1]).isEmpty())
        assertTrue(sets[0].intersect(sets[2]).isEmpty())
        assertTrue(sets[1].intersect(sets[2]).isEmpty())
    }

    @Test
    fun zhIsChineseEnHasNoHanJaHasKana() {
        val zh = ThemeCopy.of(SettingsLanguage.ZH)
        val en = ThemeCopy.of(SettingsLanguage.EN)
        val ja = ThemeCopy.of(SettingsLanguage.JA)

        // ZH：标题与三档显示名为中文（含汉字）。
        assertTrue(zh.title.any { it in '\u4E00'..'\u9FFF' })
        assertTrue(zh.classicLabel.any { it in '\u4E00'..'\u9FFF' })
        assertTrue(zh.modernLabel.any { it in '\u4E00'..'\u9FFF' })
        assertTrue(zh.touhouLabel.any { it in '\u4E00'..'\u9FFF' })

        // EN：全部文案零汉字、零假名。
        en.strings().forEach { s ->
            assertFalse("EN 混入汉字：$s", s.any { it in '\u4E00'..'\u9FFF' })
            assertFalse("EN 混入假名：$s", s.any { it in '\u3040'..'\u30FF' })
        }

        // JA：标题与三档显示名带假名或汉字，且不等于 ZH/EN。
        assertTrue(ja.title.any { it in '\u3040'..'\u30FF' })
        assertTrue(ja.modernLabel.any { it in '\u3040'..'\u30FF' })
        assertFalse(ja.title == zh.title || ja.title == en.title)
        assertFalse(ja.modernLabel == zh.modernLabel || ja.modernLabel == en.modernLabel)
        assertFalse(ja.touhouLabel == zh.touhouLabel || ja.touhouLabel == en.touhouLabel)
    }

    @Test
    fun ofIsKeyedByLanguage() {
        SettingsLanguage.entries.forEach { lang ->
            assertEquals(lang, ThemeCopy.of(lang).lang)
        }
    }

    private fun ThemeCopy.strings(): List<String> = listOf(
        title, hint,
        classicLabel, classicHint,
        modernLabel, modernHint,
        touhouLabel, touhouHint,
    )

    private companion object {
        val ShellCopyFields = listOf(true, true, true, true, true, true, true, true)
    }
}
