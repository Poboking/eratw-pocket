package com.eratw.port.android

import com.eratw.port.android.ui.design.ClassicShellTheme
import com.eratw.port.android.ui.design.DefaultShellTokenSet
import com.eratw.port.android.ui.design.ModernShellTheme
import com.eratw.port.android.ui.design.PilotSkin
import com.eratw.port.android.ui.design.PilotSkinScope
import com.eratw.port.android.ui.design.ShellThemeId
import com.eratw.port.android.ui.design.ShellTint
import com.eratw.port.android.ui.design.UnscopedPilotSkin
import com.eratw.port.android.ui.design.pilotScopedTheme
import com.eratw.port.android.ui.design.pilotSkinActivates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 试点屏整屏重制的**作用域闸 + 零回归 + 零新色**判据（SKIN-1 L3）。
 *
 * ## 这道闸钉的三件事
 * 1. **经典档逐值不变**：没人声明主题（或宿主还没带屏指纹）时，[pilotScopedTheme] 给出的必须是
 *    同一个 [ClassicShellTheme]，其令牌**同一实例**就是 [DefaultShellTokenSet] —— 不是「相等的另
 *    一份」，否则任何一次字段漂移都会以「像素差一格」的形式漏进经典档；
 * 2. **作用域抑制**：非试点屏即使树上挂着现代主题，也回落经典主题且不重排；离开试点屏即复原；
 * 3. **零新色 / 缺令牌传递**：新增的卡面套件不出现字面色值、不直读墨色常量，也不收 `tokens` 形参
 *    （令牌只经组合链下发，这是缺口 ⑤ 的验收口径）；试点片段五个入口都以 [pilotSkinActive] 分支
 *    在**前**、旧版式在**后**（顺序反了就等于经典档也被重排）。
 *
 * ## 断言的是哪些行
 * [pilotScopedTheme] / [pilotSkinActivates] / [PilotSkin.normalize] 的判定表（纯函数，可直接打表），
 * 以及 `ui/design/ShellPilotSkin.kt`、`ui/design/ShellPilotPanels.kt`、`hybrid/HybridPilotFragments.kt`
 * 三份源码的形状。为什么形状也算断言：本波不许引入 Compose UI 测试基建（app 模块无 ui-test 依赖），
 * 能用纯函数钉住的用纯函数，剩下的「结构不许退化」用源码形状钉 —— 与既有的 SkinPilotThemeTest 同口径。
 */
class ShellPilotSkinTest {

    @Test
    fun classicThemeIsTheSameValuesAsDefaultTokens() {
        // ① 经典主题的令牌集必须**就是**默认集（同一实例，不是复制品）。
        assertSame("经典主题必须直接持有默认令牌集", DefaultShellTokenSet, ClassicShellTheme.tokens)
        assertEquals("经典档主题 id", ShellThemeId.CLASSIC, ClassicShellTheme.id)
        // ② 逐值复核：五个子集都在数据类上比，字段漂一个就红。
        val tokens = pilotScopedTheme(screenKey = "SHOW_SHOP", theme = ModernShellTheme).tokens
        assertEquals("墨色与强度必须与默认集逐值相同", DefaultShellTokenSet.colors, tokens.colors)
        assertEquals("间距必须与默认集逐值相同", DefaultShellTokenSet.space, tokens.space)
        assertEquals("字阶必须与默认集逐值相同", DefaultShellTokenSet.type, tokens.type)
        assertEquals("形状必须与默认集逐值相同", DefaultShellTokenSet.shape, tokens.shape)
        assertEquals("动效必须与默认集逐值相同", DefaultShellTokenSet.motion, tokens.motion)
        // ③ 三枚派生色必须与**常量档**（ShellTint）逐位相同 —— 这条才是真正跨路径的比对：
        //    换皮路径经令牌集算出洗色，老组件经 ShellTint 算出洗色，两条路必须同像素。
        //    注意不能直接比 alpha 的浮点原值：Compose 的 Color 把 alpha 量化到 8 bit，
        //    0.045f 取回来是 11/255 = 0.043137256 —— 比原值必然不等，那是误报。
        val accent = tokens.colors.accent
        assertEquals("洗色必须与常量档逐位相同", ShellTint.wash(accent), tokens.wash(accent))
        assertEquals("发丝线必须与常量档逐位相同", ShellTint.hairline(accent), tokens.hairline(accent))
        assertEquals("按压叠色必须与常量档逐位相同", ShellTint.press(accent), tokens.press(accent))
    }

    @Test
    fun nonPilotScreenSuppressesModernTheme() {
        val otherScreens = listOf("SHOW_SHOP", "SHOW_USERCOM", "STATUS", "TRAIN", "", null)
        for (screen in otherScreens) {
            val scoped = pilotScopedTheme(screenKey = screen, theme = ModernShellTheme)
            assertSame("非试点屏必须回落经典主题：" + screen, ClassicShellTheme, scoped)
            assertFalse("非试点屏不许重排：" + screen, pilotSkinActivates(screen, ModernShellTheme))
            val scope = PilotSkinScope(screenKey = screen, theme = ModernShellTheme)
            assertFalse("作用域在非试点屏必须为关：" + screen, scope.active)
            assertFalse("非试点屏不是试点屏：" + screen, scope.pilotScreen)
        }
    }

    @Test
    fun pilotScreenKeepsDeclaredThemeAndActivates() {
        val variants = listOf(
            "CUSTOM_TERMINAL",
            "NEWGAME_CUSTOM",
            "custom_terminal",
            "  NewGame_Custom  ",
            "\"CUSTOM_TERMINAL\"",
        )
        for (raw in variants) {
            assertTrue("必须认作试点屏：" + raw, PilotSkin.isPilotScreen(raw))
            assertSame(
                "试点屏必须原样保留声明来的主题：" + raw,
                ModernShellTheme,
                pilotScopedTheme(screenKey = raw, theme = ModernShellTheme),
            )
            assertTrue("试点屏 + 现代档必须启用重排：" + raw, pilotSkinActivates(raw, ModernShellTheme))
            assertTrue("作用域在试点屏必须为开：" + raw, PilotSkinScope(raw, ModernShellTheme).active)
        }
        // 试点屏 + 经典档 = 不重排，但也不是「被抑制」（两种状态分开才排得清故障）。
        val classicScope = PilotSkinScope("CUSTOM_TERMINAL", ClassicShellTheme)
        assertTrue("试点屏判定不随主题变", classicScope.pilotScreen)
        assertFalse("经典档不重排（像素零差的验收口径）", classicScope.active)
        assertSame(
            "试点屏 + 经典档必须原样下发经典主题",
            ClassicShellTheme,
            pilotScopedTheme("CUSTOM_TERMINAL", ClassicShellTheme),
        )
    }

    @Test
    fun unscopedAndNormalizeRules() {
        // 未接线（屏指纹为 null）= 一律不重排：宁可不换皮，也不在不知道是哪张屏时动版式。
        assertNull("缺省作用域必须没有屏指纹", UnscopedPilotSkin.screenKey)
        assertFalse("缺省作用域必须不重排", UnscopedPilotSkin.active)
        assertFalse("缺省作用域不算试点屏", UnscopedPilotSkin.pilotScreen)
        assertSame("缺省作用域的主题必须是经典档", ClassicShellTheme, UnscopedPilotSkin.theme)
        assertSame("null 屏指纹必须回落经典主题", ClassicShellTheme, pilotScopedTheme(null, ModernShellTheme))
        assertFalse("null 屏指纹不许重排", pilotSkinActivates(null, ModernShellTheme))
        // 归一：空串 / 未知名 / 大小写 / 引号都不会误命中。
        assertEquals("空指针归一为空串", "", PilotSkin.normalize(null))
        assertEquals("纯空白归一为空串", "", PilotSkin.normalize("   "))
        assertFalse("空串不是试点屏", PilotSkin.isPilotScreen(""))
        assertFalse("未知屏不是试点屏", PilotSkin.isPilotScreen("NEWGAME"))
        assertTrue("两边空白必须裁掉", PilotSkin.isPilotScreen(" custom_terminal\t"))
    }

    @Test
    fun pilotKitReadsTokensFromCompositionInsteadOfParameters() {
        val source = sourceOf("ui/design/ShellPilotPanels.kt")
        // 缺口 ⑤：卡面套件全部自读令牌，不接受 tokens 形参（多一个形参就多一种传错一套值的写法）。
        assertFalse(
            "卡面套件不许收 tokens 形参（缺口 ⑤ 的验收口径）",
            source.contains("tokens: ShellTokenSet"),
        )
        assertTrue("卡面套件必须自读当前令牌集", source.contains("currentShellTokens()"))
        assertEquals("卡面套件不许直读墨色常量", 0, countOf(source, "EratwInk."))
        assertEquals("卡面套件不许写字面色值", 0, countOf(source, "Color(0x"))
        // 现代档只重组既有墨色：令牌集本身也不许出现字面色值（零新色字面量的真正落点）。
        val themeSource = sourceOf("ui/design/ShellTheme.kt")
        assertEquals("令牌集里不许出现字面色值", 0, countOf(themeSource, "Color(0x"))
    }

    @Test
    fun pilotScopeStaysAheadOfClassicLayout() {
        val source = sourceOf("hybrid/HybridPilotFragments.kt")
        // 四个**面板类**片段（状态栏 / 步进器 / 按钮组 / 信息卡）必须以作用域判据分支；
        // 装饰徽标（DecorBadge）故意不分支：它铺在 DECOR 透明层上，套卡面会把下面的原版像素挡掉，
        // 它的「换皮」只体现为 ShellTag 吃到的令牌（见片段文件里的 KDoc）。
        assertEquals("面板类片段都必须以作用域判据分支", 4, countOf(source, "if (pilotSkinActive())"))
        assertEquals("装饰徽标不应分支（DECOR 层必须透出原版像素）", 1, countOf(source, "fun HybridDecorBadgeFragment"))
        assertEquals(
            "片段不许再把令牌当形参往下传（缺口 ⑤）",
            0,
            countOf(source, "tokens: ShellTokenSet"),
        )
        // 公开片段只做分流：作用域判据在**前**，现代卡面与经典版式都在**后**（顺序反了等于经典档
        // 也被重排）。按函数区域切片而不是全局 indexOf —— 三个片段拆成「公开片段 + 两个私有实现」
        // 以后，全局第一个旧版式内距已经不落在第一个片段里了，全局下标比不出分支先后。
        val lanes = listOf(
            Triple("HybridStatusBarFragment", "PilotStatusBarCard", "ClassicStatusBar"),
            Triple("HybridStepperFragment", "PilotStepperCard", "ClassicStepper"),
            Triple("HybridButtonGroupFragment", "PilotButtonGroupCard", "ClassicButtonGroup"),
            Triple("HybridInfoCardFragment", "PilotInfoCard", "ClassicInfoCard"),
        )
        for ((entry, modern, classic) in lanes) {
            val body = regionOf(source, entry)
            val guard = body.indexOf("if (pilotSkinActive())")
            assertTrue(entry + " 必须以作用域判据分支", guard >= 0)
            assertTrue(entry + " 必须调用现代卡面 " + modern, body.indexOf(modern + "(") > guard)
            assertTrue(entry + " 必须回落到经典版式 " + classic, body.indexOf(classic + "(") > guard)
            // 两档各成一个函数，公开片段才不会被执行分支撑成两百行（detekt LongMethod 口径）。
            assertEquals(modern + " 必须独立成私有 Composable", 1, countOf(source, "private fun " + modern + "("))
            assertEquals(classic + " 必须独立成私有 Composable", 1, countOf(source, "private fun " + classic + "("))
        }
        assertTrue("子件必须自读令牌", source.contains("currentShellTokens()"))
    }

    /** 取某个函数从声明到下一个 [androidx.compose.runtime.Composable] 之间的源码区域。 */
    private fun regionOf(source: String, functionName: String): String {
        val at = source.indexOf("fun " + functionName + "(")
        if (at < 0) throw AssertionError("找不到函数：" + functionName)
        val next = source.indexOf("@Composable", at + 1)
        return if (next < 0) source.substring(at) else source.substring(at, next)
    }

    @Test
    fun pilotScopeLocalFallsBackToUnscoped() {
        // 组合链缺省 = 未接线作用域：读方拿到的就是 UnscopedPilotSkin，不需要每个调用点各兜一次。
        // 组合位本身只能在组合里读（本模块没有 Compose UI 测试基建），所以这里钉两件事：
        // ① 缺省值的形状 —— 只有一处 staticCompositionLocalOf，且缺省就是 UnscopedPilotSkin；
        // ② 缺省值的行为 —— 屏指纹 null ⇒ 经典主题且不重排（与上面的纯函数判定同源）。
        val source = sourceOf("ui/design/ShellPilotSkin.kt")
        assertTrue(
            "LocalPilotSkin 必须用 staticCompositionLocalOf 且缺省为未接线作用域",
            source.contains("val LocalPilotSkin = staticCompositionLocalOf { UnscopedPilotSkin }"),
        )
        assertTrue(
            "ProvidePilotSkin 必须同时下发抑制后的主题与作用域",
            source.contains("ProvideShellTheme(theme = scopedTheme)") &&
                source.contains("LocalPilotSkin provides scope"),
        )
        assertTrue(
            "未接线作用域必须由空屏指纹构造",
            source.contains("PilotSkinScope(screenKey = null, theme = ClassicShellTheme)"),
        )
    }

    /** 非重叠子串计数（源码形状断言用，避免依赖正则转义）。 */
    private fun countOf(source: String, needle: String): Int {
        var from = 0
        var hits = 0
        while (true) {
            val at = source.indexOf(needle, from)
            if (at < 0) return hits
            hits++
            from = at + needle.length
        }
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
