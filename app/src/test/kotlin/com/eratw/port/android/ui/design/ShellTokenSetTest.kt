package com.eratw.port.android.ui.design

import androidx.compose.ui.graphics.Color
import com.eratw.port.android.ui.EratwInk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DefaultShellTokenSet] 与既有五份令牌单例**逐项对拍**（SKIN-1 ⑤ 的零视觉回归闸）。
 *
 * ## 这道闸防的是什么
 * 新令牌集的价值全在「不换皮时与老常量画出同一批像素」。一旦有人把默认集里的某一项抄成字面量
 * （尤其 [ShellTint] 的三枚私有 alpha，只能手写），就会出现「改常量不改令牌」的静默漂移：
 * 老组件像素变了、新节点树没变，屏上看不出是谁不对，事后极难定位。所以本测试不测行为，
 * 只做**恒等式点名**：每一项都断言 `默认集值 == 既有常量`，一个字段都不放过。
 *
 * ## 断言的是哪些行
 * 基准是 `ui/design/ShellTokens.kt` 的 [ShellShape]（:20 起的 6 半径 + 6 Shape）、
 * [ShellSpace]（16 个 Dp）、[ShellType]（8 档 TextStyle）、[ShellTint]（3 枚 alpha 与 3 个函数），
 * 以及 `ui/design/ShellMotion.kt` 的 15 个时长常量。
 *
 * 三枚 alpha 无法直接读（[ShellTint] 里是 private），改为**用同一枚颜色各洗一遍比结果**：
 * `accent.copy(alpha = 默认集强度)` 必须与 [ShellTint.wash] 逐位相等 —— 这等价于断言强度相等，
 * 且不依赖对方内部字段的可视性。
 */
class ShellTokenSetTest {

    private val tokens: ShellTokenSet = DefaultShellTokenSet

    @Test
    fun colorSetMatchesEratwInkAndTint() {
        val c = tokens.colors
        assertEquals("surface", EratwInk.panel(), c.surface)
        assertEquals("surfaceAlt", EratwInk.panelAlt(), c.surfaceAlt)
        assertEquals("border", EratwInk.border(), c.border)
        assertEquals("text", EratwInk.text(), c.text)
        assertEquals("textDim", EratwInk.textDim(), c.textDim)
        assertEquals("textMuted", EratwInk.textMuted(), c.textMuted)
        assertEquals("accent", EratwInk.accent(), c.accent)
        assertEquals("warn", EratwInk.warn(), c.warn)
        assertEquals("danger", EratwInk.danger(), c.danger)
    }

    @Test
    fun spaceSetMatchesShellSpaceOneByOne() {
        val s = tokens.space
        assertEquals("CardStart", ShellSpace.CardStart, s.cardStart)
        assertEquals("CardEnd", ShellSpace.CardEnd, s.cardEnd)
        assertEquals("CardVertical", ShellSpace.CardVertical, s.cardVertical)
        assertEquals("AccentBar", ShellSpace.AccentBar, s.accentBar)
        assertEquals("CardGap", ShellSpace.CardGap, s.cardGap)
        assertEquals("GroupGap", ShellSpace.GroupGap, s.groupGap)
        assertEquals("RowMinHeight", ShellSpace.RowMinHeight, s.rowMinHeight)
        assertEquals("TouchMin", ShellSpace.TouchMin, s.touchMin)
        assertEquals("HudIconSlot", ShellSpace.HudIconSlot, s.hudIconSlot)
        assertEquals("RowPadding", ShellSpace.RowPadding, s.rowPadding)
        assertEquals("DialogPadding", ShellSpace.DialogPadding, s.dialogPadding)
        assertEquals("DialogTop", ShellSpace.DialogTop, s.dialogTop)
        assertEquals("DialogBottom", ShellSpace.DialogBottom, s.dialogBottom)
        assertEquals("DialogRowGap", ShellSpace.DialogRowGap, s.dialogRowGap)
        assertEquals("DialogButtonPadding", ShellSpace.DialogButtonPadding, s.dialogButtonPadding)
        assertEquals("Hairline", ShellSpace.Hairline, s.hairline)
    }

    @Test
    fun typeSetMatchesShellTypeOneByOne() {
        val t = tokens.type
        assertEquals("Title", ShellType.Title, t.title)
        assertEquals("Section", ShellType.Section, t.section)
        assertEquals("Body", ShellType.Body, t.body)
        assertEquals("Caption", ShellType.Caption, t.caption)
        assertEquals("Label", ShellType.Label, t.label)
        assertEquals("Tab", ShellType.Tab, t.tab)
        assertEquals("Overline", ShellType.Overline, t.overline)
        assertEquals("Figure", ShellType.Figure, t.figure)
    }

    @Test
    fun shapeSetMatchesShellShapeOneByOne() {
        val sh = tokens.shape
        assertEquals("CardRadius", ShellShape.CardRadius, sh.cardRadius)
        assertEquals("InsetRadius", ShellShape.InsetRadius, sh.insetRadius)
        assertEquals("ChipRadius", ShellShape.ChipRadius, sh.chipRadius)
        assertEquals("BarRadius", ShellShape.BarRadius, sh.barRadius)
        assertEquals("TagRadius", ShellShape.TagRadius, sh.tagRadius)
        assertEquals("SheetRadius", ShellShape.SheetRadius, sh.sheetRadius)
        assertEquals("Card", ShellShape.Card, sh.card)
        assertEquals("Inset", ShellShape.Inset, sh.inset)
        assertEquals("Chip", ShellShape.Chip, sh.chip)
        assertEquals("Bar", ShellShape.Bar, sh.bar)
        assertEquals("Tag", ShellShape.Tag, sh.tag)
        assertEquals("Sheet", ShellShape.Sheet, sh.sheet)
    }

    @Test
    fun motionSetMatchesShellMotionOneByOne() {
        val m = tokens.motion
        assertEquals("QUICK_MILLIS", ShellMotion.QUICK_MILLIS, m.quickMillis)
        assertEquals("QUICK_OUT_MILLIS", ShellMotion.QUICK_OUT_MILLIS, m.quickOutMillis)
        assertEquals("CONTENT_MILLIS", ShellMotion.CONTENT_MILLIS, m.contentMillis)
        assertEquals("DISCLOSURE_MILLIS", ShellMotion.DISCLOSURE_MILLIS, m.disclosureMillis)
        assertEquals("ROW_EXPAND_MILLIS", ShellMotion.ROW_EXPAND_MILLIS, m.rowExpandMillis)
        assertEquals("CHEVRON_MILLIS", ShellMotion.CHEVRON_MILLIS, m.chevronMillis)
        assertEquals("SEGMENT_MILLIS", ShellMotion.SEGMENT_MILLIS, m.segmentMillis)
        assertEquals("ZONE_MILLIS", ShellMotion.ZONE_MILLIS, m.zoneMillis)
        assertEquals("PAGE_IN_MILLIS", ShellMotion.PAGE_IN_MILLIS, m.pageInMillis)
        assertEquals("PAGE_OUT_MILLIS", ShellMotion.PAGE_OUT_MILLIS, m.pageOutMillis)
        assertEquals("PANEL_IN_MILLIS", ShellMotion.PANEL_IN_MILLIS, m.panelInMillis)
        assertEquals("PANEL_OUT_MILLIS", ShellMotion.PANEL_OUT_MILLIS, m.panelOutMillis)
        assertEquals("TURN_MILLIS", ShellMotion.TURN_MILLIS, m.turnMillis)
        assertEquals("SWEEP_MILLIS", ShellMotion.SWEEP_MILLIS, m.sweepMillis)
        assertEquals("PULSE_MILLIS", ShellMotion.PULSE_MILLIS, m.pulseMillis)
    }

    @Test
    fun tintStrengthsMatchShellTintBitForBit() {
        val accent = Color(0xFF4F9BE8)
        assertEquals("wash", ShellTint.wash(accent), tokens.wash(accent))
        assertEquals("hairline", ShellTint.hairline(accent), tokens.hairline(accent))
        assertEquals("press", ShellTint.press(accent), tokens.press(accent))
        assertEquals("washAlpha", 0.045f, tokens.colors.washAlpha, 0f)
        assertEquals("hairlineAlpha", 0.35f, tokens.colors.hairlineAlpha, 0f)
        assertEquals("pressAlpha", 0.12f, tokens.colors.pressAlpha, 0f)
    }

    @Test
    fun localIsStaticAndFieldsAreVal() {
        // staticCompositionLocalOf 的运行时类型带 Static 前缀，直接按类名核：
        // androidx 把 StaticProvidableCompositionLocal 标了 internal，引用不到类型本身。
        val localClass = LocalShellTokenSet.javaClass.name
        assertTrue(
            "LocalShellTokenSet 必须是 staticCompositionLocalOf（换皮 = 换子树，值不随帧变）：" +
                localClass,
            localClass.contains("StaticProvidableCompositionLocal"),
        )
        val f = ShellTokenSet::class.java.getDeclaredField("colors")
        assertTrue("令牌集字段必须是 val（不可变）", java.lang.reflect.Modifier.isFinal(f.modifiers))
    }
}
