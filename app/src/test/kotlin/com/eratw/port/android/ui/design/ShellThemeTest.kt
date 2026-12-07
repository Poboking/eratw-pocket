package com.eratw.port.android.ui.design

import com.eratw.port.android.ui.EratwInk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [ShellTheme]（SKIN-1 L1 主题层）的恒等式与可分辨性闸。
 *
 * ## 这道闸防的是什么
 * 主题层最容易出的两种错都不报异常、只在屏上露馅：
 * 1. **经典档偷偷换了一份令牌集**：有人为了「干净」把 [ClassicShellTheme] 改成自己 new 一份
 *    [ShellTokenSet]，只要有一个字段抄错，不换皮的老用户就先看到像素漂移；
 * 2. **现代档其实与经典档一样**：建了个 MODERN 身份但值全是经典那批，换皮开关一拨毫无变化，
 *    看上去像「开关没接线」，实则是主题是空的。
 *
 * 所以这里只做两类断言：经典档**引用同一实例**（assertSame，不是逐字段等值就够 —— 逐字段
 * 等值允许「值相等但对象不同」，改一个常量两处不同步就漂了），以及现代档与经典档在
 * 卡面 / 描边 / 强调色 / 卡角 / 正文字阶**五项**都必须不同。
 *
 * ## 断言的是哪些行
 * 基准是 `ui/design/ShellTheme.kt`：[ClassicShellTheme]（:62）、[ModernShellTheme]（:73）、
 * [shellThemeOf]（:81）、[LocalShellTheme]（:92）、[currentShellTokens]（:112）、
 * [ProvideShellTheme]（:125），现代档取值函数 `modernShellTokenSet`（:169 起）。
 */
class ShellThemeTest {

    @Test
    fun classicThemeIsTheDefaultTokenSetInstance() {
        assertSame("经典档必须直接引用 DefaultShellTokenSet（两处各建一份迟早漂）", DefaultShellTokenSet, ClassicShellTheme.tokens)
        assertEquals("经典档身份", ShellThemeId.CLASSIC, ClassicShellTheme.id)
    }

    @Test
    fun shellThemeOfFallsBackToClassic() {
        assertSame("CLASSIC", ClassicShellTheme, shellThemeOf(ShellThemeId.CLASSIC))
        assertSame("MODERN", ModernShellTheme, shellThemeOf(ShellThemeId.MODERN))
        assertSame("null 必须回落经典档（开关没接上时不许炸）", ClassicShellTheme, shellThemeOf(null))
    }

    @Test
    fun classicAndModernAreDistinguishableOnFiveAxes() {
        val classic = ClassicShellTheme.tokens
        val modern = ModernShellTheme.tokens
        assertFalse("卡面色", classic.colors.surface == modern.colors.surface)
        assertFalse("描边色", classic.colors.border == modern.colors.border)
        assertFalse("强调色", classic.colors.accent == modern.colors.accent)
        assertFalse("卡角", classic.shape.cardRadius == modern.shape.cardRadius)
        assertFalse("正文字阶", classic.type.body.fontSize == modern.type.body.fontSize)
        // 反向：主题身份本身也不能是同一个
        assertFalse("身份", ClassicShellTheme.id == ModernShellTheme.id)
    }

    @Test
    fun modernKeepsSpaceAndMotionFromDefault() {
        val modern = ModernShellTheme.tokens
        assertSame("现代档不动间距（间距是 L3 版式责任）", DefaultShellTokenSet.space, modern.space)
        assertSame("现代档不动动效节奏", DefaultShellTokenSet.motion, modern.motion)
    }

    @Test
    fun modernColorsStillComeFromEratwInk() {
        val c = ModernShellTheme.tokens.colors
        assertEquals("surface", EratwInk.raised(), c.surface)
        assertEquals("surfaceAlt", EratwInk.panelAlt(), c.surfaceAlt)
        assertEquals("border", EratwInk.hairline(), c.border)
        assertEquals("accent", EratwInk.iconActive(), c.accent)
        // 语义四档不随皮肤漂：读的是同一个屏幕、同一份语料
        assertEquals("text", EratwInk.text(), c.text)
        assertEquals("textDim", EratwInk.textDim(), c.textDim)
        assertEquals("textMuted", EratwInk.textMuted(), c.textMuted)
        assertEquals("warn", EratwInk.warn(), c.warn)
        assertEquals("danger", EratwInk.danger(), c.danger)
        // alpha 三档与经典档必须不同（否则抬高后的卡面看不出分区）
        assertTrue("washAlpha", c.washAlpha != DefaultShellTokenSet.colors.washAlpha)
        assertTrue("hairlineAlpha", c.hairlineAlpha != DefaultShellTokenSet.colors.hairlineAlpha)
        assertTrue("pressAlpha", c.pressAlpha != DefaultShellTokenSet.colors.pressAlpha)
    }

    @Test
    fun themeSourceHasNoLiteralColors() {
        val source = sourceOf("ui/design/ShellTheme.kt")
        assertFalse("ShellTheme.kt 不许出现字面色值（换墨色只改 EratwInk 一处）：含 Color(0x", source.contains("Color(0x"))
        assertFalse("ShellTheme.kt 不许出现字面色值：含 argb(", source.contains("argb("))
        assertTrue("[现代档取值] 必须经 EratwInk 取色", source.contains("EratwInk.raised()"))
        assertTrue("必须声明 staticCompositionLocalOf 的主题位", source.contains("staticCompositionLocalOf<ShellTheme?>"))
    }

    @Test
    fun provideShellThemeProvidesBothLocals() {
        val source = sourceOf("ui/design/ShellTheme.kt")
        assertTrue("必须提供主题身份", source.contains("LocalShellTheme provides theme"))
        assertTrue("必须同时提供令牌集（否则只读令牌的组件读不到）", source.contains("LocalShellTokenSet provides theme.tokens"))
        assertTrue("唯一读取口径必须并两处来源", source.contains("LocalShellTokenSet.current ?: currentShellTheme().tokens"))
    }

    @Test
    fun localThemeIsStatic() {
        val name = LocalShellTheme.javaClass.name
        assertTrue(
            "LocalShellTheme 必须是 staticCompositionLocalOf（换皮 = 换子树，值不随帧变）：" + name,
            name.contains("StaticProvidableCompositionLocal"),
        )
    }

    private fun sourceOf(relative: String): String {
        val candidates = listOf(
            File("src/main/kotlin/com/eratw/port/android/" + relative),
            File("../app/src/main/kotlin/com/eratw/port/android/" + relative),
        )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: throw AssertionError("找不到源码：" + relative + "（候选 " + candidates.joinToString() + "）")
    }
}
