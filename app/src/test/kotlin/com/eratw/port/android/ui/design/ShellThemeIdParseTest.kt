package com.eratw.port.android.ui.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 声明通道 wire 值 → 主题身份的唯一翻译点（SKIN-1 二期）。
 *
 * mod 包只能在 RT2SCREENS 根级写 `theme=<token>`，词表闭集在宿主这一侧。这里钉住四条：
 * 大小写不敏感、带引号可容错、空值/未知名字落 null（⇒ 经典档，不炸渲染）、
 * 已识别 token 经 [shellThemeOf] 拿到的是既有主题实例（不新建对象，避免同主题两份令牌）。
 */
class ShellThemeIdParseTest {

    @Test
    fun 小写wire值命中身份() {
        assertEquals(ShellThemeId.MODERN, shellThemeIdOf("modern"))
        assertEquals(ShellThemeId.CLASSIC, shellThemeIdOf("classic"))
    }

    @Test
    fun 大小写与引号容错() {
        assertEquals(ShellThemeId.MODERN, shellThemeIdOf("Modern"))
        assertEquals(ShellThemeId.MODERN, shellThemeIdOf(" \"MODERN\" "))
    }

    @Test
    fun 空值与未知名字落null() {
        assertNull(shellThemeIdOf(null))
        assertNull(shellThemeIdOf(""))
        assertNull(shellThemeIdOf("  "))
        assertNull(shellThemeIdOf("\"\""))
        assertNull(shellThemeIdOf("unknown"))
    }

    @Test
    fun 身份经既有回落取实例() {
        assertEquals(ModernShellTheme, shellThemeOf(shellThemeIdOf("modern")))
        assertEquals(ClassicShellTheme, shellThemeOf(shellThemeIdOf("classic")))
        assertEquals(ClassicShellTheme, shellThemeOf(shellThemeIdOf("unknown")))
    }
}
