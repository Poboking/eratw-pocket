package com.eratw.port.android.ui.design

import com.eratw.port.android.hybrid.overlayThemeOf
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 主题接线的纯函数闸：玩家可选主题（TOUHOU）在试点作用域抑制与混合覆盖层两条链上都要透传，
 * 旧行为（MODERN 只在试点屏生效、CLASSIC 原样）不变。
 */
class ShellThemeWiringTest {

    @Test
    fun pilotScopedTheme_passesTouhouThroughEveryScreen() {
        // TOUHOU 是玩家整体换皮：试点屏、非试点屏、未接线一律原样透传。
        assertSame(TouhouShellTheme, pilotScopedTheme(null, TouhouShellTheme))
        assertSame(TouhouShellTheme, pilotScopedTheme("SHOP", TouhouShellTheme))
        assertSame(TouhouShellTheme, pilotScopedTheme("NEWGAME_CUSTOM", TouhouShellTheme))
        assertSame(TouhouShellTheme, pilotScopedTheme("\"custom_terminal\"", TouhouShellTheme))
    }

    @Test
    fun pilotScopedTheme_suppressesOnlyModernOffPilotScreens() {
        assertSame(ModernShellTheme, pilotScopedTheme("NEWGAME_CUSTOM", ModernShellTheme))
        assertSame(ModernShellTheme, pilotScopedTheme("CUSTOM_TERMINAL", ModernShellTheme))
        assertSame(ClassicShellTheme, pilotScopedTheme(null, ModernShellTheme))
        assertSame(ClassicShellTheme, pilotScopedTheme("SHOP", ModernShellTheme))
        assertSame(ClassicShellTheme, pilotScopedTheme(null, ClassicShellTheme))
        assertSame(ClassicShellTheme, pilotScopedTheme("SHOP", ClassicShellTheme))
    }

    @Test
    fun overlayThemeOf_priorityDeclaredThenModThenShell() {
        // 显式优先于一切。
        assertSame(ModernShellTheme, overlayThemeOf(ModernShellTheme, ShellThemeId.TOUHOU, ClassicShellTheme))
        // 作者声明身份优先于玩家主题（mod 指定主题时仍按 mod）。
        assertSame(TouhouShellTheme, overlayThemeOf(null, ShellThemeId.TOUHOU, ModernShellTheme))
        assertSame(ClassicShellTheme, overlayThemeOf(null, ShellThemeId.CLASSIC, TouhouShellTheme))
        // 没声明 ⇒ 跟随壳层当前主题（玩家设置页所选）。
        assertSame(TouhouShellTheme, overlayThemeOf(null, null, TouhouShellTheme))
        assertSame(ModernShellTheme, overlayThemeOf(null, null, ModernShellTheme))
        // 壳层缺省 ⇒ 经典档（旧行为）。
        assertSame(ClassicShellTheme, overlayThemeOf(null, null))
    }
}
