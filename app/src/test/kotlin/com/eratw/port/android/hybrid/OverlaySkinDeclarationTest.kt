package com.eratw.port.android.hybrid

import com.eratw.port.android.ui.design.ClassicShellTheme
import com.eratw.port.android.ui.design.ModernShellTheme
import com.eratw.port.android.ui.design.ShellThemeId
import com.kotera.port.core.screen.ScreenKey
import com.kotera.port.render.canvas.ConsoleGridMetrics
import com.kotera.port.render.frame.FragmentFrame
import com.kotera.port.render.frame.FragmentSnapshot
import com.kotera.port.render.frame.HitPolicy
import com.kotera.port.render.frame.LayerClaim
import com.kotera.port.render.frame.LayerKind
import com.kotera.port.render.view.ConsoleScreen
import com.kotera.port.render.view.ScreenRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 覆盖层主题 = 美化包自己的声明，不是玩家设置（SKIN-1 二期，架构组 2026-12-02 契约 §1）。
 *
 * 口径与整屏接管档位同构（都是推导输出、不是输入）：包在 RT2SCREENS 根级写 `theme=<token>`，
 * 装配层把它归成 [ShellThemeId] 塞进 [HybridOverlayState.themeId]，[HybridOverlayHost] 再交给
 * [com.eratw.port.android.ui.design.ProvideShellTheme]。五条反向用例逐条锁死：
 *
 * 1. 只有一个包声明且在屏上 ⇒ 本帧状态带该身份（正常路径）；
 * 2. 没有包声明 ⇒ themeId 为 null（经典档，像素与通道上线前逐位一致）；
 * 3. 声明了主题但本帧没交付槽位 ⇒ 不染色（按本帧 active 推导，不按登记表）；
 * 4. 两个包各要各的主题 ⇒ 不猜、落 null，且诊断行同签名只报一次；
 * 5. 未知名字 ⇒ 落 null 并点名（词表闭集在壳层，作者写错要能看见）。
 *
 * 任一条被改回去（例如「按登记过的包染色」「多声明随便挑一个」「未知名字静默」），对应用例必红。
 */
class OverlaySkinDeclarationTest {

    /**
     * 一台可改主题声明的假面：交付层可配（null = 本帧不声明任何片段）。
     *
     * 主题声明（[SurfaceThemeDeclaring]）与交付层刻意分开：用例 3 靠「声明了主题但 claimLayer=null」
     * 制造「有声明没上屏」，这正是「按本帧 active 推导」的反向边界。
     *
     * @param packageId 包标识（诊断行里按此排序）
     * @param declaredTheme 根级 theme 的 wire 值（null = 没声明）
     * @param claimLayer 本帧声明的层（null = 空表）
     */
    private class SkinProbeSurface(
        val packageId: String,
        var declaredTheme: String?,
        private val claimLayer: LayerKind?,
    ) : HybridSlotSurface, SurfaceThemeDeclaring {

        override val theme: String?
            get() = declaredTheme

        override fun buildClaims(screenKey: ScreenKey, fragments: List<FragmentSnapshot>): List<LayerClaim> {
            val layer = claimLayer
            val first = fragments.firstOrNull()
            return if (layer == null || first == null) {
                emptyList()
            } else {
                listOf(
                    LayerClaim(
                        packageId = packageId,
                        fragmentId = first.id,
                        layer = layer,
                        hitPolicy = HitPolicy.SWALLOW,
                    ),
                )
            }
        }

        override fun renderSlots(frame: FragmentFrame): List<HybridFragmentSlot> {
            val layer = claimLayer ?: return emptyList()
            val rect = frame.fragment.rect
            return listOf(
                HybridFragmentSlot(
                    id = packageId + ":1",
                    rowStart = rect.rowStart + frame.visibleRowBase,
                    rowEnd = rect.rowEnd + frame.visibleRowBase,
                    colStart = rect.colStart,
                    colEnd = rect.colEnd,
                    swallowHit = true,
                    payload = HybridFragmentPayload.InfoCard(title = packageId, lines = emptyList()),
                    layer = layer,
                ),
            )
        }
    }

    /** 开态控制器 + 若干声明面（走生产同一条 registerSurface 装配口）。 */
    private fun controllerWith(vararg surfaces: SkinProbeSurface): HybridRenderController {
        val controller = HybridRenderController()
        controller.setEnabled(true)
        for (surface in surfaces) controller.registerSurface(surface.packageId, surface)
        return controller
    }

    /** 三行视口的 10 行历史屏，初始贴底（与接管档位用例同口径夹具）。 */
    private fun scrolledScreen(): ConsoleScreen =
        ConsoleScreen(clientWidth = 40, maxLog = 200, heightLines = 3).apply {
            submit((0 until 10).map { index -> ScreenRows.textLine("A" + index) })
        }

    /** 与屏同口径的坐标桥快照。 */
    private fun metricsOf(screen: ConsoleScreen): ConsoleGridMetrics = testMetrics(
        visibleRowBase = screen.visibleRowBase,
        viewportRows = screen.visibleRows().size,
        viewportCols = screen.clientWidth,
    )

    /**
     * 口径 1：唯一声明方在屏上 ⇒ 状态带现代身份，且正常路径不刷日志。
     *
     * 反证「推导没接进状态构造」（themeId 会一直是 null）与「每帧都报一条」（日志非空即红）。
     */
    @Test
    fun 单包声明现代主题则本帧状态带现代身份() {
        val screen = scrolledScreen()
        val surface = SkinProbeSurface("skin.sole", "modern", LayerKind.PANEL)
        val controller = controllerWith(surface)
        val logs = mutableListOf<String>()
        controller.asModRenderSink { line -> logs += line }

        val state = controller.syncFrame(screen, "SKIN", 1L, metricsOf(screen))

        assertEquals(1, state.slots.size)
        assertEquals(ShellThemeId.MODERN, state.themeId)
        assertTrue("正常路径不该刷皮肤日志：" + logs, logs.isEmpty())
    }

    /**
     * 口径 2：没有任何包声明 ⇒ null（经典档）。这条就是「通道上线前逐位不变」的钉子：
     * 旧包侧车没有 theme 属性，推导必须落 null，壳层据此拿 [ClassicShellTheme]。
     */
    @Test
    fun 没有包声明主题时落经典档() {
        val screen = scrolledScreen()
        val surface = SkinProbeSurface("skin.classic", null, LayerKind.PANEL)
        val controller = controllerWith(surface)

        val state = controller.syncFrame(screen, "SKIN", 1L, metricsOf(screen))

        assertEquals(1, state.slots.size)
        assertNull(state.themeId)
    }

    /**
     * 口径 3：声明了主题但本帧没交付槽位 ⇒ 不染色。
     *
     * 反证「按登记表染色」：登记过就算的话，这里会拿到 MODERN；按本帧 active 推导则必须 null。
     */
    @Test
    fun 声明了主题但本帧没上屏的包不染色() {
        val screen = scrolledScreen()
        val idle = SkinProbeSurface("skin.idle", "modern", claimLayer = null)
        val plain = SkinProbeSurface("skin.plain", null, LayerKind.PANEL)
        val controller = controllerWith(idle, plain)

        val state = controller.syncFrame(screen, "SKIN", 1L, metricsOf(screen))

        assertEquals(1, state.slots.size)
        assertEquals("skin.plain:1", state.slots.single().id)
        assertNull(state.themeId)
    }

    /**
     * 口径 4：两包各要各的主题 ⇒ 不猜、落 null，诊断行同签名只报一次。
     *
     * 两层认领（PANEL + DECOR）保证两块都真的上屏；若误按包名排序取第一个，themeId 会变成
     * MODERN/CLASSIC 之一（本用例红）。第二帧同签名再报一条也红。
     */
    @Test
    fun 两包主题冲突落经典档且诊断只报一次() {
        val screen = scrolledScreen()
        val modern = SkinProbeSurface("skin.a", "modern", LayerKind.PANEL)
        val classic = SkinProbeSurface("skin.b", "classic", LayerKind.DECOR)
        val controller = controllerWith(modern, classic)
        val logs = mutableListOf<String>()
        controller.asModRenderSink { line -> logs += line }

        val state = controller.syncFrame(screen, "SKIN", 1L, metricsOf(screen))

        assertEquals(2, state.slots.size)
        assertNull(state.themeId)
        val skinLogs = logs.filter { it.contains("hybrid.skin") }
        assertEquals(1, skinLogs.size)
        assertTrue(skinLogs.single(), skinLogs.single().contains("skin.a=modern"))
        assertTrue(skinLogs.single(), skinLogs.single().contains("skin.b=classic"))

        // 同一冲突签名不重复刷屏。
        controller.syncFrame(screen, "SKIN", 2L, metricsOf(screen))
        assertEquals(1, logs.count { it.contains("hybrid.skin") })
    }

    /**
     * 口径 5：未知名字 ⇒ null + 点名日志。
     *
     * 反证「未知名字静默当没声明」（日志会缺）与「未知名字抛异常」（syncFrame 直接炸）。
     */
    @Test
    fun 未知主题名字落经典档并点名() {
        val screen = scrolledScreen()
        val surface = SkinProbeSurface("skin.bogus", "bogus", LayerKind.PANEL)
        val controller = controllerWith(surface)
        val logs = mutableListOf<String>()
        controller.asModRenderSink { line -> logs += line }

        val state = controller.syncFrame(screen, "SKIN", 1L, metricsOf(screen))

        assertNull(state.themeId)
        val skinLogs = logs.filter { it.contains("hybrid.skin") }
        assertEquals(1, skinLogs.size)
        assertTrue(skinLogs.single(), skinLogs.single().contains("bogus"))
        assertTrue(skinLogs.single(), skinLogs.single().contains("unknown"))
    }

    /**
     * 装配口：显式传进来的主题永远优先（宿主/测试需要钉档时不再看声明），
     * 没传则按声明身份回落，身份缺失落经典 —— 三条一起钉，避免「传了也被声明覆盖」。
     */
    @Test
    fun 装配口显式主题优先于声明身份() {
        assertSame(ModernShellTheme, overlayThemeOf(ModernShellTheme, ShellThemeId.CLASSIC))
        assertSame(ModernShellTheme, overlayThemeOf(null, ShellThemeId.MODERN))
        assertSame(ClassicShellTheme, overlayThemeOf(null, null))
    }
}
