package com.eratw.port.android

import kotlin.reflect.KProperty1
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [NativeUiCopy] 的三语形状闸（照 PlayerStatsCopyTest / CopyShapeGate 同一套判据）。
 *
 * 判据两条硬约束：
 * 1. 三语 key 集合相等 —— 三档是同一 data class 的实例，[CopyShapeGate.assertKeyCount] 按
 *    构造属性计数对账，谁只在一档加文案就红；
 * 2. 条目数**硬编码为 3** —— 改表不改这里的读数也红（AGENTS 文案表约定 §6.2）。
 */
class NativeUiCopyShapeTest {

    /** 显式键清单：加一条文案就得在这里点名，并把 assertKeyCount 的期望数一起改。 */
    private val keys: Map<String, KProperty1<NativeUiCopy, String>> = mapOf(
        "nativeUiTitle" to NativeUiCopy::nativeUiTitle,
        "nativeUiConfirm" to NativeUiCopy::nativeUiConfirm,
        "nativeUiCancel" to NativeUiCopy::nativeUiCancel,
    )

    private val copies = SettingsLanguage.entries.map { NativeUiCopy.of(it) }

    @Test
    fun `三档键数一致且条目数硬编码为 3`() {
        // lang + 标题 + 确认 + 取消 = 4 枚构造属性；文案里不许出现等号（会污染计数）。
        CopyShapeGate.assertKeyCount("NativeUiCopy", copies, keys, 4)
        assertEquals("条目数变了：表与形状闸必须同步", 3, keys.size)
    }

    @Test
    fun `三档每条非空且两两不同文`() {
        CopyShapeGate.assertNonEmptyAndDistinct(copies, keys)
    }

    @Test
    fun `槽位与换行三档对齐且灌满后无残留`() {
        CopyShapeGate.assertSlotsAndNewlinesAligned(copies, keys)
        // 纯静态短文案，一条槽位都没有：fill 即恒等映射。
        CopyShapeGate.assertNoSlotResidue(copies, keys) { _, template, _ -> template }
    }

    @Test
    fun `EN 不混汉字 ZH 有底稿 JA 不是英文`() {
        CopyShapeGate.assertLanguageSelfEvident(copies, keys)
    }

    @Test
    fun `按设置语言单路取到对应档位`() {
        assertEquals(SettingsLanguage.ZH, NativeUiCopy.of(SettingsLanguage.ZH).lang)
        assertEquals(SettingsLanguage.EN, NativeUiCopy.of(SettingsLanguage.EN).lang)
        assertEquals(SettingsLanguage.JA, NativeUiCopy.of(SettingsLanguage.JA).lang)
        assertEquals("原生界面", copies[0].nativeUiTitle)
        assertEquals("Native UI", copies[1].nativeUiTitle)
        assertEquals("ネイティブUI", copies[2].nativeUiTitle)
        assertEquals("确定", copies[0].nativeUiConfirm)
        assertEquals("決定", copies[2].nativeUiConfirm)
    }
}
