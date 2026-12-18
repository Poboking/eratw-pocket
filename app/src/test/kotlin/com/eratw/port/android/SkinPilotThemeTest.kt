package com.eratw.port.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 试点屏（NEWGAME_CUSTOM = CUSTOM_TERMINAL）吃到主题令牌的**源码形状闸**（SKIN-1 L1）。
 *
 * ## 这道闸防的是什么
 * 主题层最怕「组件换了、调用点没换」：令牌集通过 CompositionLocal 下发，片段只要还有一处直读
 * `EratwInk` / `ShellType` 常量，换皮时那一处就跟不上，屏上会同时存在两套配色，事后极难定位
 * 是谁没接。所以这里不测像素，只钉两条**结构性**事实：
 * 1. 试点片段只经 [currentShellTokens] 取色/字阶，直读墨色与字阶的引用数必须为 0；
 * 2. 主题的注入点在 [HybridOverlaySlot] 一处，且必须留在「关态提前 return」**之后**
 *    —— 主题节点也是 Compose 节点，挪到守卫之前就把「关态零成本」悄悄破了。
 *
 * ## 断言的是哪些行
 * `hybrid/HybridPilotFragments.kt`（pilotTokens）、`hybrid/HybridOverlayHost.kt:41` 起的
 * HybridOverlaySlot（theme 参数）、:81 起的 HybridOverlayHost（守卫在 :89，ProvideShellTheme 在 :94）、
 * 以及 `ui/design/ShellTag.kt` / `ShellStepper.kt` / `ShellProgress.kt` 三处 `tokens` 缺省参数。
 */
class SkinPilotThemeTest {

    @Test
    fun pilotFragmentsOnlyReadTokens() {
        val source = sourceOf("hybrid/HybridPilotFragments.kt")
        assertTrue("五个片段必须经唯一口径取令牌", source.contains("currentShellTokens()"))
        assertEquals("片段内不许再直读墨色常量（换皮会漏一处）", 0, countOf(source, "EratwInk."))
        assertEquals("片段内不许再直读字阶常量", 0, countOf(source, "ShellType."))
        assertEquals("片段内不许再直读间距常量（间距随令牌走）", 0, countOf(source, "ShellSpace."))
        assertTrue("步进器必须与片段同源取令牌", source.contains("ShellStepper("))
        assertTrue(
            "ShellTag 必须收到片段令牌",
            source.contains("ShellTag(text = payload.label, tone = tokens.colors.warn, tokens = tokens)"),
        )
    }

    @Test
    fun overlayHostInjectsThemeAfterIdleGuard() {
        val source = sourceOf("hybrid/HybridOverlayHost.kt")
        assertTrue("唯一装配入口必须接受主题参数（缺省跟随时可为空）", source.contains("theme: ShellTheme? = null"))
        assertTrue(
            "未显式指定主题时必须按 overlayThemeOf 的回落链取当前主题",
            source.contains("overlayThemeOf(theme, state.themeId, currentShellTheme())"),
        )
        assertTrue("缺省 = 经典档（关态/未接线 = 改造前像素）", source.contains("HybridOverlaySlot("))
        val guard = source.indexOf("if (!state.enabled || state.slots.isEmpty() || state.metrics == null) return")
        // SKIN-1 L3：主题节点改由 ProvidePilotSkin 下发（内部仍调 ProvideShellTheme，
        // 只是多了一层「按屏指纹抑制」）—— 这一处锚跟着装配点走，别钉在旧函数名上。
        val provide = source.indexOf("ProvidePilotSkin(screenKey = state.screenKey, theme = theme)")
        assertTrue("必须保留关态提前 return", guard >= 0)
        assertTrue("必须以 ProvidePilotSkin 下发主题", provide >= 0)
        assertTrue("关态 return 必须在主题节点之前（否则关态也建一棵树）", guard < provide)
        assertTrue("铺底色必须来自令牌集", source.contains("tokens.colors.surface"))
        assertEquals("铺底不许再直读墨色", 0, countOf(source, "EratwInk."))
    }

    @Test
    fun sharedWidgetsAcceptThemeTokens() {
        // 需要「局部预览 / 显式一套值」的两件给 tokens 缺省参数；步进器只留组合位自读
        // （多一个显式参数就多一种传错值的机会，且会顶到 LongParameterList 阈值）。
        for (relative in listOf("ui/design/ShellTag.kt", "ui/design/ShellProgress.kt")) {
            val source = sourceOf(relative)
            assertTrue(
                relative + " 必须加 tokens 缺省参数（缺省 = 现状）",
                source.contains("tokens: ShellTokenSet = currentShellTokens()"),
            )
        }
        assertTrue(
            "ShellStepper 必须自读当前令牌集",
            sourceOf("ui/design/ShellStepper.kt").contains("val tokens = currentShellTokens()"),
        )
        val progress = sourceOf("ui/design/ShellProgress.kt")
        assertTrue("骨架行也必须可换皮", progress.contains("tokens: ShellTokenSet = currentShellTokens()"))
        assertTrue("细带圆角必须走令牌", progress.contains("clip(tokens.shape.bar)"))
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
