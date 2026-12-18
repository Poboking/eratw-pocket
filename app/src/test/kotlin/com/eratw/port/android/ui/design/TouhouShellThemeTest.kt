package com.eratw.port.android.ui.design

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TOUHOU 主题 P0 令牌/注册/对比度/旧主题快照的护面用例（design/ui-touhou.md §4、§9.1）。
 *
 * 覆盖：
 * 1. 19 个不透明参考色 + vermilionWash 派生值，与 §4.1 十六进制逐项对齐；
 * 2. 13 个 ShellColorSet 语义槽（含新增 raised/accentText/info/success）与 3 个 alpha；
 * 3. 8 个新间距、8 档字阶、6 档圆角、13 个动效时长 + 缓动引用；
 * 4. WCAG 2.1 实测对比度与配对白名单（paper/ink2/ink3、朱色限制、ink4 禁作文本）；
 * 5. TOUHOU 可由 `theme=touhou` 解析且默认/未知仍落 CLASSIC；
 * 6. CLASSIC/MODERN 旧字段快照逐字段不变（硬编码字面量，不引用被测常量）。
 */
class TouhouShellThemeTest {

    private val touhou = TouhouShellTheme.tokens

    // ---- 1. 参考色板 ----

    @Test
    fun touhouPalette_matchesDesignDoc() {
        val opaque = listOf(
            "void" to (Color(0xFF0E1413) to TouhouPalette.void),
            "field" to (Color(0xFF141C1A) to TouhouPalette.field),
            "panel" to (Color(0xFF1C2724) to TouhouPalette.panel),
            "panel2" to (Color(0xFF25322E) to TouhouPalette.panel2),
            "panel3" to (Color(0xFF2E3B37) to TouhouPalette.panel3),
            "paper" to (Color(0xFFEDEFE8) to TouhouPalette.paper),
            "ink2" to (Color(0xFFB4C2BC) to TouhouPalette.ink2),
            "ink3" to (Color(0xFF82958E) to TouhouPalette.ink3),
            "ink4" to (Color(0xFF5C6E68) to TouhouPalette.ink4),
            "wire" to (Color(0xFFEDEFE8) to TouhouPalette.wire),
            "vermilion" to (Color(0xFFD4442E) to TouhouPalette.vermilion),
            "vermilionHi" to (Color(0xFFE9694F) to TouhouPalette.vermilionHi),
            "vital" to (Color(0xFF8FBF9F) to TouhouPalette.vital),
            "amber" to (Color(0xFFC9A86E) to TouhouPalette.amber),
            "spirit" to (Color(0xFF7FA6B8) to TouhouPalette.spirit),
            "arcana" to (Color(0xFF9A8BB4) to TouhouPalette.arcana),
            "blush" to (Color(0xFFC9909B) to TouhouPalette.blush),
            "rust" to (Color(0xFFC06A5C) to TouhouPalette.rust),
            "sage" to (Color(0xFF9FB09A) to TouhouPalette.sage),
        )
        assertEquals("§4.1 应有 19 个不透明参考色", 19, opaque.size)
        opaque.forEach { (name, pair) ->
            assertColor(pair.first, pair.second, name)
        }

        // vermilionWash = 朱色 @0.13（§4.1），是派生洗色而不是第 20 个不透明色。
        assertColor(
            TouhouPalette.vermilion.copy(alpha = 0.13f),
            TouhouPalette.vermilionWash,
            "vermilionWash",
        )
        // Compose Color([Long]) 的通道按 8-bit 存储，copy(alpha=0.13f) 落 33/255；
        // 断言按 1/255 量化容差，语义仍是 §4.1 的 0.13。
        assertEquals(0.13f, TouhouPalette.vermilionWash.alpha, 1f / 255f + 1e-5f)
    }

    @Test
    fun touhouColors_mapToShellColorSet() {
        val c = touhou.colors
        assertColor(TouhouPalette.field, c.surface, "surface")
        assertColor(TouhouPalette.panel, c.surfaceAlt, "surfaceAlt")
        assertColor(TouhouPalette.panel2, c.raised, "raised")
        assertColor(TouhouPalette.paper, c.text, "text")
        assertColor(TouhouPalette.ink2, c.textDim, "textDim")
        assertColor(TouhouPalette.ink3, c.textMuted, "textMuted")
        assertColor(TouhouPalette.vermilion, c.accent, "accent")
        assertColor(TouhouPalette.vermilionHi, c.accentText, "accentText")
        assertColor(TouhouPalette.amber, c.warn, "warn")
        assertColor(TouhouPalette.spirit, c.info, "info")
        assertColor(TouhouPalette.vital, c.success, "success")
        assertColor(TouhouPalette.rust, c.danger, "danger")

        // border = wire 源色 @ 0.34（§4.1：wire → border（带 alpha））。
        assertColor(TouhouPalette.wire.copy(alpha = 0.34f), c.border, "border")
        // 8-bit alpha 量化：0.34f 落 87/255 ≈ 0.34117648（字段 hairlineAlpha 仍是精确 0.34f）。
        assertEquals(0.34f, c.border.alpha, 1f / 255f + 1e-5f)

        assertEquals(0.08f, c.washAlpha, 1e-6f)
        assertEquals(0.34f, c.hairlineAlpha, 1e-6f)
        assertEquals(0.13f, c.pressAlpha, 1e-6f)

        // 派生函数与 alpha token 同步：wash/hairline/press 走同一套强度。
        assertColor(c.accent.copy(alpha = 0.08f), touhou.wash(c.accent), "wash")
        assertColor(c.accent.copy(alpha = 0.34f), touhou.hairline(c.accent), "hairline")
        assertColor(TouhouPalette.vermilionWash, touhou.press(c.accent), "press")

        // §9.1：ink4 不出现在任何文本 token 里。
        val textTokens = listOf(c.text, c.textDim, c.textMuted, c.accentText)
        textTokens.forEach { token ->
            assertFalse("ink4 不得充当文本 token", colorEquals(TouhouPalette.ink4, token))
        }
    }

    // ---- 2. 间距 / 字阶 / 形状 / 动效 ----

    @Test
    fun touhouSpacing_matchesDesignDoc() {
        val s = touhou.space
        assertDp(24f, s.screenMarginLand, "screenMarginLand")
        assertDp(16f, s.screenMarginPort, "screenMarginPort")
        assertDp(24f, s.sectionGap, "sectionGap")
        assertDp(12f, s.gutter, "gutter")
        assertDp(28f, s.sealSize, "sealSize")
        assertDp(2f, s.ruleWidth, "ruleWidth")
        assertDp(1f, s.sheenHeight, "sheenHeight")
        assertDp(44f, s.tabBarHeight, "tabBarHeight")

        // ShellSpace 新常量与令牌同值（单源）。
        assertDp(24f, ShellSpace.ScreenMarginLand, "ShellSpace.ScreenMarginLand")
        assertDp(16f, ShellSpace.ScreenMarginPort, "ShellSpace.ScreenMarginPort")
        assertDp(24f, ShellSpace.SectionGap, "ShellSpace.SectionGap")
        assertDp(12f, ShellSpace.Gutter, "ShellSpace.Gutter")
        assertDp(28f, ShellSpace.SealSize, "ShellSpace.SealSize")
        assertDp(2f, ShellSpace.RuleWidth, "ShellSpace.RuleWidth")
        assertDp(1f, ShellSpace.SheenHeight, "ShellSpace.SheenHeight")
        assertDp(44f, ShellSpace.TabBarHeight, "ShellSpace.TabBarHeight")

        // 沿用经典间距，触控下限仍是 48dp（小圆角不等于小命中的另一面）。
        assertSame(DefaultShellTokenSet.space, s)
        assertDp(48f, s.touchMin, "touchMin")
        assertDp(48f, s.rowMinHeight, "rowMinHeight")
    }

    @Test
    fun touhouType_matchesDesignDoc() {
        val t = touhou.type
        // 8 槽映射见 TouhouShellTokens.kt 的 TODO(verify)：标题/H1/H2 落 title/section/tab。
        assertType(30f, 38f, t.title, "title")
        assertType(24f, 32f, t.section, "section")
        assertType(18f, 26f, t.tab, "tab")
        assertType(14f, 20f, t.body, "body")
        assertType(12f, 18f, t.caption, "caption")
        assertType(11f, 16f, t.label, "label")
        assertType(10f, 14f, t.overline, "overline")
        assertType(34f, 38f, t.figure, "figure")

        // §4.2 和风标题字距 0.5。
        assertEquals(0.5f, t.title.letterSpacing.value, 1e-4f)
    }

    @Test
    fun touhouShape_matchesDesignDoc() {
        val sh = touhou.shape
        assertDp(4f, sh.cardRadius, "cardRadius")
        assertDp(2f, sh.insetRadius, "insetRadius")
        assertDp(2f, sh.chipRadius, "chipRadius")
        assertDp(1f, sh.barRadius, "barRadius")
        assertDp(2f, sh.tagRadius, "tagRadius")
        assertDp(8f, sh.sheetRadius, "sheetRadius")
        assertEquals(RoundedCornerShape(4.dp), sh.card)
        assertEquals(RoundedCornerShape(2.dp), sh.inset)
        assertEquals(RoundedCornerShape(2.dp), sh.chip)
        assertEquals(RoundedCornerShape(1.dp), sh.bar)
        assertEquals(RoundedCornerShape(2.dp), sh.tag)
        assertEquals(RoundedCornerShape(8.dp), sh.sheet)
    }

    @Test
    fun touhouMotion_matchesDesignDoc() {
        val m = touhou.motion
        assertEquals(110, m.quickMillis)
        assertEquals(90, m.quickOutMillis)
        assertEquals(180, m.contentMillis)
        assertEquals(220, m.disclosureMillis)
        assertEquals(200, m.pageInMillis)
        assertEquals(130, m.pageOutMillis)
        assertEquals(130, m.panelInMillis)
        assertEquals(110, m.panelOutMillis)
        assertEquals(40, m.staggerStepMillis)
        assertEquals(240, m.staggerEnterMillis)
        assertEquals(1400, m.sweepMillis)
        assertEquals(2600, m.glowBreathMillis)
        assertEquals(700, m.pulseMillis)

        // TODO(verify)：doc §4.6 未定义这 5 档的 TOUHOU 值，显式回落 ShellMotion 经典值。
        assertEquals(ShellMotion.ROW_EXPAND_MILLIS, m.rowExpandMillis)
        assertEquals(ShellMotion.CHEVRON_MILLIS, m.chevronMillis)
        assertEquals(ShellMotion.SEGMENT_MILLIS, m.segmentMillis)
        assertEquals(ShellMotion.ZONE_MILLIS, m.zoneMillis)
        assertEquals(ShellMotion.TURN_MILLIS, m.turnMillis)

        // 缓动不变：与既有 ShellMotion 同实例，不复制控制点。
        assertSame(ShellMotion.Emphasized, TouhouMotion.Emphasized)
        assertSame(ShellMotion.Standard, TouhouMotion.Standard)
        assertEquals(0f, TouhouMotion.Emphasized.transform(0f), 1e-4f)
        assertEquals(1f, TouhouMotion.Emphasized.transform(1f), 1e-4f)
        assertEquals(0f, TouhouMotion.Standard.transform(0f), 1e-4f)
        assertEquals(1f, TouhouMotion.Standard.transform(1f), 1e-4f)
    }

    // ---- 3. 对比度实测与配对白名单 ----

    @Test
    fun contrast_measuredRatiosMatchDesignDoc() {
        // 期望值 = 按 WCAG 2.1 相对亮度公式对 §4.1 十六进制实测（保留 3 位）。
        val rows = listOf(
            TouhouPalette.paper to listOf(14.960, 13.269, 11.505),
            TouhouPalette.ink2 to listOf(9.402, 8.339, 7.231),
            TouhouPalette.ink3 to listOf(5.483, 4.863, 4.217),
            TouhouPalette.ink4 to listOf(3.209, 2.846, 2.468),
            TouhouPalette.vermilion to listOf(3.854, 3.418, 2.964),
            TouhouPalette.vermilionHi to listOf(5.450, 4.834, 4.191),
            TouhouPalette.vital to listOf(8.359, 7.414, 6.429),
            TouhouPalette.amber to listOf(7.689, 6.820, 5.913),
            TouhouPalette.spirit to listOf(6.648, 5.896, 5.113),
            TouhouPalette.arcana to listOf(5.555, 4.927, 4.272),
            TouhouPalette.blush to listOf(6.563, 5.821, 5.047),
            TouhouPalette.rust to listOf(4.508, 3.998, 3.466),
            TouhouPalette.sage to listOf(7.558, 6.704, 5.812),
        )
        val bgs = listOf(TouhouPalette.field, TouhouPalette.panel, TouhouPalette.panel2)
        rows.forEach { (fg, expected) ->
            bgs.forEachIndexed { i, bg ->
                assertEquals(
                    "对比度实测",
                    expected[i],
                    TouhouContrast.ratio(fg, bg),
                    0.003,
                )
            }
        }

        // 公式自检：同色 1:1、黑白 21:1。
        assertEquals(1.0, TouhouContrast.ratio(TouhouPalette.paper, TouhouPalette.paper), 1e-9)
        assertEquals(21.0, TouhouContrast.ratio(Color.White, Color.Black), 1e-6)
    }

    @Test
    fun contrast_requiredThresholdsHold() {
        fun r(fg: Color, bg: Color) = TouhouContrast.ratio(fg, bg)
        val field = TouhouPalette.field
        val panel = TouhouPalette.panel
        val panel2 = TouhouPalette.panel2

        // §9.1：paper/ink2 对 field/panel/panel2 ≥ 4.5；ink3 对 field/panel ≥ 4.5。
        listOf(TouhouPalette.paper, TouhouPalette.ink2).forEach { fg ->
            listOf(field, panel, panel2).forEach { bg ->
                assertTrue("${fg} 对 ${bg} 应达 AA 正文", r(fg, bg) >= 4.5)
            }
        }
        assertTrue(r(TouhouPalette.ink3, field) >= 4.5)
        assertTrue(r(TouhouPalette.ink3, panel) >= 4.5)

        // §9.1：朱色只用于 ≥3:1 的大字/图形；vermilion 永不达 4.5（不得当小字）。
        assertTrue(r(TouhouPalette.vermilion, field) >= 3.0)
        assertTrue(r(TouhouPalette.vermilion, panel) >= 3.0)
        assertTrue(r(TouhouPalette.vermilion, field) < 4.5)
        assertTrue(r(TouhouPalette.vermilion, panel) < 4.5)
        assertTrue(r(TouhouPalette.vermilionHi, field) >= 4.5)
        assertTrue(r(TouhouPalette.vermilionHi, panel) >= 4.5)
        assertTrue(r(TouhouPalette.vermilionHi, panel2) >= 3.0)

        // ink4 仅装饰：在 panel 上不到 3:1，且没有出现在任何文本 token 里。
        assertTrue(r(TouhouPalette.ink4, panel) < 3.0)
    }

    @Test
    fun contrast_approvedPairsAreSafe() {
        val surfaces = setOf(TouhouPalette.field, TouhouPalette.panel, TouhouPalette.panel2)
        val pairs = TouhouContrast.approvedPairs
        assertEquals(35, pairs.size)
        assertEquals("配对不应重复", pairs.size, pairs.toSet().size)

        pairs.forEach { pair ->
            val ratio = TouhouContrast.ratio(pair.foreground, pair.background)
            assertTrue(
                "配对 ${pair.foreground} on ${pair.background} 实测 $ratio 低于门槛 ${pair.minimumRatio}",
                ratio >= pair.minimumRatio - 1e-9,
            )
            assertTrue("背景必须是三级面之一", pair.background in surfaces)
            assertFalse("ink4 仅装饰，不得进配对白名单", pair.foreground in TouhouContrast.decorationOnly)
            if (pair.usage == TouhouColorUsage.SMALL_TEXT) {
                assertFalse("朱色永不用于正文小字", colorEquals(touhou.colors.accent, pair.foreground))
                if (colorEquals(pair.background, TouhouPalette.panel2)) {
                    // §4.9 末行取严：panel2 上小字正文只批 paper / ink2（TODO(verify) 见类注释）。
                    assertTrue(
                        "panel2 小字正文只允许 paper / ink2",
                        colorEquals(pair.foreground, TouhouPalette.paper) ||
                            colorEquals(pair.foreground, TouhouPalette.ink2),
                    )
                }
            }
        }

        // 明确禁止的组合：vermilion 对 panel2 不足 3:1，也不在小字白名单里；ink4 永不入表。
        assertTrue(TouhouContrast.ratio(TouhouPalette.vermilion, TouhouPalette.panel2) < 3.0)
        assertFalse(
            pairs.any {
                colorEquals(it.foreground, TouhouPalette.vermilion) &&
                    colorEquals(it.background, TouhouPalette.panel2)
            },
        )
        assertFalse(pairs.any { it.foreground in TouhouContrast.decorationOnly })
        assertEquals(setOf(TouhouPalette.ink4), TouhouContrast.decorationOnly)
    }

    // ---- 4. 主题注册与回落 ----

    @Test
    fun themeRegistration_touhouIsOptionalAndUnknownFallsBack() {
        assertEquals(3, ShellThemeId.entries.size)
        assertEquals(ShellThemeId.TOUHOU, shellThemeIdOf("touhou"))
        assertEquals(ShellThemeId.TOUHOU, shellThemeIdOf("TOUHOU"))
        assertEquals(ShellThemeId.TOUHOU, shellThemeIdOf("\"Touhou\""))
        assertEquals(ShellThemeId.TOUHOU, shellThemeIdOf("  touhou  "))
        assertEquals(ShellThemeId.CLASSIC, shellThemeIdOf("classic"))
        assertEquals(ShellThemeId.MODERN, shellThemeIdOf("modern"))

        assertNull(shellThemeIdOf(null))
        assertNull(shellThemeIdOf(""))
        assertNull(shellThemeIdOf("\"\""))
        assertNull(shellThemeIdOf("not-a-theme"))

        // 显式 TOUHOU 才拿 TOUHOU；默认/未知/旧值仍落 CLASSIC（不改默认主题）。
        assertSame(TouhouShellTheme, shellThemeOf(ShellThemeId.TOUHOU))
        assertSame(TouhouShellTheme, shellThemeOf(shellThemeIdOf("touhou")))
        assertSame(ClassicShellTheme, shellThemeOf(null))
        assertSame(ClassicShellTheme, shellThemeOf(shellThemeIdOf("not-a-theme")))
        assertSame(ClassicShellTheme, shellThemeOf(ShellThemeId.CLASSIC))
        assertSame(ModernShellTheme, shellThemeOf(ShellThemeId.MODERN))
        assertEquals(ShellThemeId.TOUHOU, TouhouShellTheme.id)
        assertSame(touhou, TouhouShellTheme.tokens)
        assertFalse(shellThemeOf(null).tokens === touhou)
    }

    // ---- 5. 旧主题快照（硬编码字面量，逐字段不变）----

    @Test
    fun classicSnapshot_unchanged() {
        val t = ClassicShellTheme.tokens
        assertSame(DefaultShellTokenSet, ClassicShellTheme.tokens)
        assertEquals(ShellThemeId.CLASSIC, ClassicShellTheme.id)
        assertClassicColors(t.colors)
        assertClassicSpace(t.space)
        assertClassicType(t.type)
        assertClassicShape(t.shape)
        assertClassicMotion(t.motion)
    }

    // 旧 12 个颜色字段与 3 个 alpha（ShellTokenSet.kt 改造前原值）。
    private fun assertClassicColors(c: ShellColorSet) {
        assertColor(Color(0xFF262626), c.surface, "classic.surface")
        assertColor(Color(0xFF1B1B1B), c.surfaceAlt, "classic.surfaceAlt")
        assertColor(Color(0xFF3A3A3A), c.border, "classic.border")
        assertColor(Color(0xFFEDEDED), c.text, "classic.text")
        assertColor(Color(0xFFB0B0B0), c.textDim, "classic.textDim")
        assertColor(Color(0xFF8A8A8A), c.textMuted, "classic.textMuted")
        assertColor(Color(0xFF9FC79F), c.accent, "classic.accent")
        assertColor(Color(0xFFFFB060), c.warn, "classic.warn")
        assertColor(Color(0xFFE86E7A), c.danger, "classic.danger")
        assertEquals(0.045f, c.washAlpha, 1e-6f)
        assertEquals(0.35f, c.hairlineAlpha, 1e-6f)
        assertEquals(0.12f, c.pressAlpha, 1e-6f)
    }

    // 旧 16 个间距字段。
    private fun assertClassicSpace(s: ShellSpaceSet) {
        assertDp(16f, s.cardStart, "classic.cardStart")
        assertDp(14f, s.cardEnd, "classic.cardEnd")
        assertDp(12f, s.cardVertical, "classic.cardVertical")
        assertDp(3f, s.accentBar, "classic.accentBar")
        assertDp(8f, s.cardGap, "classic.cardGap")
        assertDp(10f, s.groupGap, "classic.groupGap")
        assertDp(48f, s.rowMinHeight, "classic.rowMinHeight")
        assertDp(48f, s.touchMin, "classic.touchMin")
        assertDp(40f, s.hudIconSlot, "classic.hudIconSlot")
        assertDp(12f, s.rowPadding, "classic.rowPadding")
        assertDp(24f, s.dialogPadding, "classic.dialogPadding")
        assertDp(20f, s.dialogTop, "classic.dialogTop")
        assertDp(8f, s.dialogBottom, "classic.dialogBottom")
        assertDp(12f, s.dialogRowGap, "classic.dialogRowGap")
        assertDp(14f, s.dialogButtonPadding, "classic.dialogButtonPadding")
        assertDp(1f, s.hairline, "classic.hairline")
    }

    // 旧 8 档字阶。
    private fun assertClassicType(ty: ShellTypeSet) {
        assertType(16f, 22f, ty.title, "classic.title")
        assertType(15f, 21f, ty.section, "classic.section")
        assertType(14f, 20f, ty.body, "classic.body")
        assertType(12f, 18f, ty.caption, "classic.caption")
        assertType(11f, 16f, ty.label, "classic.label")
        assertType(13f, 18f, ty.tab, "classic.tab")
        assertType(10f, 14f, ty.overline, "classic.overline")
        assertType(18f, 24f, ty.figure, "classic.figure")
    }

    // 旧 6 个圆角。
    private fun assertClassicShape(sh: ShellShapeSet) {
        assertDp(14f, sh.cardRadius, "classic.cardRadius")
        assertDp(10f, sh.insetRadius, "classic.insetRadius")
        assertDp(9f, sh.chipRadius, "classic.chipRadius")
        assertDp(2f, sh.barRadius, "classic.barRadius")
        assertDp(4f, sh.tagRadius, "classic.tagRadius")
        assertDp(24f, sh.sheetRadius, "classic.sheetRadius")
        assertEquals(RoundedCornerShape(14.dp), sh.card)
        assertEquals(RoundedCornerShape(10.dp), sh.inset)
        assertEquals(RoundedCornerShape(9.dp), sh.chip)
        assertEquals(RoundedCornerShape(2.dp), sh.bar)
        assertEquals(RoundedCornerShape(4.dp), sh.tag)
        assertEquals(RoundedCornerShape(24.dp), sh.sheet)
    }

    // 旧 15 个动效时长。
    private fun assertClassicMotion(m: ShellMotionSet) {
        assertEquals(120, m.quickMillis)
        assertEquals(100, m.quickOutMillis)
        assertEquals(200, m.contentMillis)
        assertEquals(240, m.disclosureMillis)
        assertEquals(220, m.rowExpandMillis)
        assertEquals(200, m.chevronMillis)
        assertEquals(190, m.segmentMillis)
        assertEquals(180, m.zoneMillis)
        assertEquals(220, m.pageInMillis)
        assertEquals(140, m.pageOutMillis)
        assertEquals(140, m.panelInMillis)
        assertEquals(120, m.panelOutMillis)
        assertEquals(420, m.turnMillis)
        assertEquals(1500, m.sweepMillis)
        assertEquals(620, m.pulseMillis)
    }

    @Test
    fun modernSnapshot_unchanged() {
        val t = ModernShellTheme.tokens
        assertEquals(ShellThemeId.MODERN, ModernShellTheme.id)

        // 旧 12 个颜色字段与 3 个 alpha。
        val c = t.colors
        assertColor(Color(0xFF2A2A2A), c.surface, "modern.surface")
        assertColor(Color(0xFF1B1B1B), c.surfaceAlt, "modern.surfaceAlt")
        assertColor(Color(0xFF454545), c.border, "modern.border")
        assertColor(Color(0xFFEDEDED), c.text, "modern.text")
        assertColor(Color(0xFFB0B0B0), c.textDim, "modern.textDim")
        assertColor(Color(0xFF8A8A8A), c.textMuted, "modern.textMuted")
        assertColor(Color(0xFFB9D3B9), c.accent, "modern.accent")
        assertColor(Color(0xFFFFB060), c.warn, "modern.warn")
        assertColor(Color(0xFFE86E7A), c.danger, "modern.danger")
        assertEquals(0.06f, c.washAlpha, 1e-6f)
        assertEquals(0.45f, c.hairlineAlpha, 1e-6f)
        assertEquals(0.14f, c.pressAlpha, 1e-6f)

        // MODERN 的间距/动效就是经典实例（不经主题字段改写）。
        assertSame(DefaultShellTokenSet.space, t.space)
        assertSame(DefaultShellTokenSet.motion, t.motion)

        // 现代档 8 档字阶（ShellTheme.kt 原值）。
        val ty = t.type
        assertType(17f, 23f, ty.title, "modern.title")
        assertType(15f, 21f, ty.section, "modern.section")
        assertType(15f, 22f, ty.body, "modern.body")
        assertType(12f, 19f, ty.caption, "modern.caption")
        assertType(12f, 17f, ty.label, "modern.label")
        assertType(13f, 19f, ty.tab, "modern.tab")
        assertType(10f, 14f, ty.overline, "modern.overline")
        assertType(19f, 25f, ty.figure, "modern.figure")

        // 现代档 6 个圆角（KDoc / design §4.4 意图值：18/12/12/3/6/28）。
        // 2026-12-18 修复常量初始化顺序缺陷：MODERN_*_RADIUS 原声明在 ModernShellTheme 之后，
        // 顶层属性按声明顺序进 <clinit>，modernShellTokenSet() 读到的半径实为 0.dp；常量已挪到
        // ModernShellTheme 之前，此断言钉住修复后的意图值。
        val sh = t.shape
        assertDp(18f, sh.cardRadius, "modern.cardRadius")
        assertDp(12f, sh.insetRadius, "modern.insetRadius")
        assertDp(12f, sh.chipRadius, "modern.chipRadius")
        assertDp(3f, sh.barRadius, "modern.barRadius")
        assertDp(6f, sh.tagRadius, "modern.tagRadius")
        assertDp(28f, sh.sheetRadius, "modern.sheetRadius")
        assertEquals(RoundedCornerShape(18.dp), sh.card)
        assertEquals(RoundedCornerShape(12.dp), sh.inset)
        assertEquals(RoundedCornerShape(12.dp), sh.chip)
        assertEquals(RoundedCornerShape(3.dp), sh.bar)
        assertEquals(RoundedCornerShape(6.dp), sh.tag)
        assertEquals(RoundedCornerShape(28.dp), sh.sheet)
    }

    // ---- 6. 新增字段的旧构造点缺省值 ----

    @Test
    fun newFields_haveBackwardCompatibleDefaults() {
        // 旧 12 参构造 ShellColorSet：新 4 字段自动回落（surface / accent / accent / accent）。
        val legacyColors = ShellColorSet(
            surface = Color(0xFF111111),
            surfaceAlt = Color(0xFF121212),
            border = Color(0xFF131313),
            text = Color(0xFF141414),
            textDim = Color(0xFF151515),
            textMuted = Color(0xFF161616),
            accent = Color(0xFF171717),
            warn = Color(0xFF181818),
            danger = Color(0xFF191919),
            washAlpha = 0.01f,
            hairlineAlpha = 0.02f,
            pressAlpha = 0.03f,
        )
        assertColor(Color(0xFF111111), legacyColors.raised, "default.raised")
        assertColor(Color(0xFF171717), legacyColors.accentText, "default.accentText")
        assertColor(Color(0xFF171717), legacyColors.info, "default.info")
        assertColor(Color(0xFF171717), legacyColors.success, "default.success")

        // 旧 16 参构造 ShellSpaceSet：8 个新字段回落到 ShellSpace 新常量。
        val legacySpace = ShellSpaceSet(
            cardStart = 1.dp, cardEnd = 2.dp, cardVertical = 3.dp, accentBar = 4.dp,
            cardGap = 5.dp, groupGap = 6.dp, rowMinHeight = 7.dp, touchMin = 8.dp,
            hudIconSlot = 9.dp, rowPadding = 10.dp, dialogPadding = 11.dp, dialogTop = 12.dp,
            dialogBottom = 13.dp, dialogRowGap = 14.dp, dialogButtonPadding = 15.dp, hairline = 16.dp,
        )
        assertDp(24f, legacySpace.screenMarginLand, "default.screenMarginLand")
        assertDp(16f, legacySpace.screenMarginPort, "default.screenMarginPort")
        assertDp(24f, legacySpace.sectionGap, "default.sectionGap")
        assertDp(12f, legacySpace.gutter, "default.gutter")
        assertDp(28f, legacySpace.sealSize, "default.sealSize")
        assertDp(2f, legacySpace.ruleWidth, "default.ruleWidth")
        assertDp(1f, legacySpace.sheenHeight, "default.sheenHeight")
        assertDp(44f, legacySpace.tabBarHeight, "default.tabBarHeight")

        // 旧 15 参构造 ShellMotionSet：3 个新字段回落到 ShellMotion 经典常量。
        val legacyMotion = ShellMotionSet(
            quickMillis = 1, quickOutMillis = 2, contentMillis = 3, disclosureMillis = 4,
            rowExpandMillis = 5, chevronMillis = 6, segmentMillis = 7, zoneMillis = 8,
            pageInMillis = 9, pageOutMillis = 10, panelInMillis = 11, panelOutMillis = 12,
            turnMillis = 13, sweepMillis = 14, pulseMillis = 15,
        )
        assertEquals(ShellMotion.STAGGER_STEP_MILLIS, legacyMotion.staggerStepMillis)
        assertEquals(ShellMotion.STAGGER_ENTER_MILLIS, legacyMotion.staggerEnterMillis)
        assertEquals(ShellMotion.GLOW_BREATH_MILLIS, legacyMotion.glowBreathMillis)
    }

    // ---- helpers ----

    private fun assertColor(expected: Color, actual: Color, label: String) {
        assertEquals("$label red", expected.red, actual.red, 1e-4f)
        assertEquals("$label green", expected.green, actual.green, 1e-4f)
        assertEquals("$label blue", expected.blue, actual.blue, 1e-4f)
        assertEquals("$label alpha", expected.alpha, actual.alpha, 1e-4f)
    }

    private fun colorEquals(a: Color, b: Color): Boolean =
        a.red == b.red && a.green == b.green && a.blue == b.blue && a.alpha == b.alpha

    private fun assertDp(expected: Float, actual: Dp, label: String) {
        assertEquals("$label dp", expected, actual.value, 1e-3f)
    }

    private fun assertType(size: Float, lineHeight: Float, style: TextStyle, label: String) {
        assertEquals("$label fontSize", size, style.fontSize.value, 1e-3f)
        assertEquals("$label lineHeight", lineHeight, style.lineHeight.value, 1e-3f)
    }
}
