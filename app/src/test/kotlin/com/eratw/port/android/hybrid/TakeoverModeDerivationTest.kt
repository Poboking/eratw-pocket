package com.eratw.port.android.hybrid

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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 整屏接管档位的推导钉子（HYBRID-OPEN-W4B W4B，架构组 2026-11-30 定稿口径）。
 *
 * 口径：档位是**推导输出**，不是外部可写的输入 ——「谁有权整屏接管」= 面自己的
 * [SurfaceTakeover] 声明；「什么时候真接管」= 唯一声明方本帧真的交付了 BASE 槽位。
 * 五条反向用例逐条锁死这条推导：
 *
 * 1. 单面声明 FULLSCREEN 且交付 BASE ⇒ 判据 true（原版绘制让出）；
 * 2. 声明 FULLSCREEN 但本帧没交 BASE（空声明 / 只交 PANEL）⇒ OVERLAY，不空白；
 * 3. 声明 NONE 的面交付 BASE ⇒ 仍 OVERLAY（最容易被「有 BASE 就升档」误升的一条）；
 * 4. 两面同时声明 FULLSCREEN ⇒ OVERLAY + 诊断行只有一条；
 * 5. 面不再声明（或 detach）⇒ 同一次 syncFrame 就降回 OVERLAY，判据当帧转 false。
 *
 * 任一条口径被改回去（例如「有 BASE 交付就升档」「多声明随便挑一个升档」「降档留到下一帧」），
 * 对应用例必红。屏与帧推进照抄 [TakeoverScrollHandoffTest] 的同口径夹具（一次性 10 行历史屏 +
 * [testMetrics] 坐标桥快照），不另造第二套装置。
 */
class TakeoverModeDerivationTest {

    /**
     * 一台可改声明的假面：交付层固定可配（null = 本帧不声明任何片段）。
     *
     * 声明与交付刻意分开：用例 2 靠「声明 FULLSCREEN 但 claimLayer=null」制造「有声明没交付」，
     * 用例 3 靠「NONE + BASE」制造「有交付没声明」，这正是推导口径的两个反向边界。
     *
     * @param packageId 包标识（诊断行里按此排序）
     * @param declaredTakeover 当前声明（用例可中途改它模拟摘面/重新声明）
     * @param claimLayer 本帧声明的层（null = 空表）
     */
    private class DerivationProbeSurface(
        val packageId: String,
        var declaredTakeover: SurfaceTakeover,
        private val claimLayer: LayerKind?,
    ) : HybridSlotSurface, SurfaceTakeoverDeclaring {

        override val takeover: SurfaceTakeover
            get() = declaredTakeover

        var claimsCalls: Int = 0
            private set

        var renderCalls: Int = 0
            private set

        var lastFragment: FragmentSnapshot? = null
            private set

        override fun buildClaims(screenKey: ScreenKey, fragments: List<FragmentSnapshot>): List<LayerClaim> {
            claimsCalls += 1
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
            renderCalls += 1
            lastFragment = frame.fragment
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

    /** 开态控制器 + 若干接管宿主面（走生产同一条 attachTakeoverSurface 装配口）。 */
    private fun controllerWith(vararg surfaces: DerivationProbeSurface): HybridRenderController {
        val controller = HybridRenderController()
        controller.setEnabled(true)
        for (surface in surfaces) controller.attachTakeoverSurface(surface.packageId, surface)
        return controller
    }

    /** 三行视口的 10 行历史屏，初始贴底（与滚动交接用例同口径）。 */
    private fun scrolledScreen(): ConsoleScreen =
        ConsoleScreen(clientWidth = 40, maxLog = 200, heightLines = 3).apply {
            submit((0 until 10).map { index -> ScreenRows.textLine("A" + index) })
        }

    /** 与屏同口径的坐标桥快照：基址取屏缓存值，视口行数取可见行数，列数取屏宽。 */
    private fun metricsOf(screen: ConsoleScreen): ConsoleGridMetrics = testMetrics(
        visibleRowBase = screen.visibleRowBase,
        viewportRows = screen.visibleRows().size,
        viewportCols = screen.clientWidth,
    )

    /**
     * 命中点（快照行）：最近一次交付片段矩形的首行 + 本帧可见行基址。
     *
     * 与 [TakeoverScrollHandoffTest] 同口径：命中闸吃的是快照行（内部只减一次 visibleRowBase），
     * 而 BASE 槽位会被归一成整视口，所以不能拿槽位行去点。
     */
    private fun hitRowOf(surface: DerivationProbeSurface, screen: ConsoleScreen): Int =
        requireNotNull(surface.lastFragment) { "假面尚未收到任何片段" }.rect.rowStart + screen.visibleRowBase

    /** 命中列：同一片段的首列。 */
    private fun hitColOf(surface: DerivationProbeSurface): Int =
        requireNotNull(surface.lastFragment) { "假面尚未收到任何片段" }.rect.colStart

    /**
     * 口径 1：唯一声明 FULLSCREEN 的面本帧交了 BASE ⇒ 升整屏档、判据 true、BASE 槽归一成整视口。
     *
     * 反证「升档只看声明不看交付」与「判据只看档位不看交付」两侧：这里两者都为真，改任一侧
     * 成 false 本用例立刻红（判据断言 + 槽位矩形断言）。
     */
    @Test
    fun singleFullscreenDeclarationCoveringBaseSuppressesOriginalDraw() {
        val screen = scrolledScreen()
        assertTrue(screen.viewport.atBottom)
        val surface = DerivationProbeSurface("pkg.sole", SurfaceTakeover.FULLSCREEN, LayerKind.BASE)
        val controller = controllerWith(surface)
        val metrics = metricsOf(screen)

        val state = controller.syncFrame(screen, "DERIVE", 1L, metrics)

        assertEquals(TakeoverMode.FULLSCREEN, state.takeoverMode)
        assertTrue(controller.isCoveringOriginalDraw())
        val slot = state.slots.single()
        assertEquals(LayerKind.BASE, slot.layer)
        assertEquals(metrics.visibleRowBase, slot.rowStart)
        assertEquals(metrics.visibleRowBase + metrics.viewportRows, slot.rowEnd)
        assertEquals(0, slot.colStart)
        assertEquals(metrics.viewportCols, slot.colEnd)
        assertEquals(1, surface.renderCalls)
        assertTrue(controller.interceptHit(hitRowOf(surface, screen), hitColOf(surface)))
    }

    /**
     * 口径 2：声明 FULLSCREEN 但本帧没有 BASE 交付 ⇒ OVERLAY 且判据 false（不空白）。
     *
     * 两个子场景各开一台控制器（共用一个屏）：空声明（不交任何片段）与只交 PANEL。若把推导
     * 改成「有声明就升档」，两个子场景都会变 FULLSCREEN 并让原版绘制让出 —— 空屏。
     */
    @Test
    fun fullscreenDeclarationWithoutBaseDeliveryStaysOverlay() {
        val screen = scrolledScreen()

        val silent = DerivationProbeSurface("pkg.silent", SurfaceTakeover.FULLSCREEN, null)
        val silentController = controllerWith(silent)
        val silentState = silentController.syncFrame(screen, "DERIVE", 1L, metricsOf(screen))

        assertEquals(TakeoverMode.OVERLAY, silentState.takeoverMode)
        assertFalse(silentController.isCoveringOriginalDraw())
        assertTrue(silentState.slots.isEmpty())
        assertEquals(0, silent.renderCalls)

        val panel = DerivationProbeSurface("pkg.panel", SurfaceTakeover.FULLSCREEN, LayerKind.PANEL)
        val panelController = controllerWith(panel)
        val panelState = panelController.syncFrame(screen, "DERIVE", 1L, metricsOf(screen))

        assertEquals(TakeoverMode.OVERLAY, panelState.takeoverMode)
        assertFalse(panelController.isCoveringOriginalDraw())
        assertEquals(LayerKind.PANEL, panelState.slots.single().layer)
        assertEquals(1, panel.renderCalls)
    }

    /**
     * 口径 3：声明 NONE 的面交付 BASE ⇒ 仍是 OVERLAY，但 BASE 真上屏、命中真被吞。
     *
     * 最容易被误升的一条：交付侧看起来和「合法整屏接管」一模一样。走普通 [registerSurface]
     * 而不是 attach（NONE 声明的绑定会在帧末被当作「不再声明」摘掉），否则测的就变成解绑路径。
     */
    @Test
    fun noneDeclarationDeliveringBaseStaysOverlay() {
        val screen = scrolledScreen()
        val surface = DerivationProbeSurface("pkg.none", SurfaceTakeover.NONE, LayerKind.BASE)
        val controller = HybridRenderController()
        controller.setEnabled(true)
        controller.registerSurface(surface.packageId, surface)

        val state = controller.syncFrame(screen, "DERIVE", 1L, metricsOf(screen))

        assertEquals(TakeoverMode.OVERLAY, state.takeoverMode)
        assertFalse(controller.isCoveringOriginalDraw())
        assertEquals(1, state.slots.count { it.layer == LayerKind.BASE })
        assertEquals(1, surface.renderCalls)
        // 同一帧里 BASE 真的进了状态、命中闸也真的在吞：档位仍不许升。
        assertTrue(controller.interceptHit(hitRowOf(surface, screen), hitColOf(surface)))
    }

    /**
     * 口径 4：两个面同时声明 FULLSCREEN ⇒ OVERLAY + 诊断行只报一次。
     *
     * 反证「多声明随便挑一个升档」（若按包名排序取第一个，就会发现覆盖整屏且诊断行不出现），
     * 以及「多声明每帧刷一条」（第二帧同签名再报就红）。
     */
    @Test
    fun twoFullscreenDeclarationsStayOverlayAndLogOnce() {
        val screen = scrolledScreen()
        val first = DerivationProbeSurface("multi.a", SurfaceTakeover.FULLSCREEN, LayerKind.BASE)
        val second = DerivationProbeSurface("multi.b", SurfaceTakeover.FULLSCREEN, LayerKind.BASE)
        val logs = mutableListOf<String>()
        val controller = controllerWith(first, second)
        controller.asModRenderSink { line -> logs += line }

        val state = controller.syncFrame(screen, "DERIVE", 1L, metricsOf(screen))

        assertEquals(TakeoverMode.OVERLAY, state.takeoverMode)
        assertFalse(controller.isCoveringOriginalDraw())
        // 仲裁只会有一个赢家：BASE 槽位只有一块，但档位仍不许升。
        assertEquals(1, state.slots.count { it.layer == LayerKind.BASE })
        val takeoverLogs = logs.filter { it.contains("hybrid.takeover pkg=multi") }
        assertEquals(1, takeoverLogs.size)
        val diagnostic = takeoverLogs.single()
        assertTrue(diagnostic.contains("multi.a"))
        assertTrue(diagnostic.contains("multi.b"))

        // 同一多声明签名不重复刷屏。
        controller.syncFrame(screen, "DERIVE", 2L, metricsOf(screen))
        assertEquals(1, logs.count { it.contains("hybrid.takeover pkg=multi") })
    }

    /**
     * 口径 5：降档同帧恢复 —— 面不再声明 ⇒ 同一帧就 OVERLAY / 判据 false；重新声明 ⇒ 一帧升回；
     * detach ⇒ 同帧判据 false 且不留 BASE 槽位。
     *
     * 反证「降档留到下一帧」（改回声明后第一帧仍 FULLSCREEN 就红）与「detach 后槽位/档位滞留」。
     */
    @Test
    fun unregisteringDeclaringSurfaceDowngradesInOneFrame() {
        val screen = scrolledScreen()
        val surface = DerivationProbeSurface("pkg.drop", SurfaceTakeover.FULLSCREEN, LayerKind.BASE)
        val controller = controllerWith(surface)

        val upgraded = controller.syncFrame(screen, "DERIVE", 1L, metricsOf(screen))
        assertEquals(TakeoverMode.FULLSCREEN, upgraded.takeoverMode)
        assertTrue(controller.isCoveringOriginalDraw())

        // 面不再声明 FULLSCREEN：本帧末就从注册表摘掉，档位同帧降回 OVERLAY。
        surface.declaredTakeover = SurfaceTakeover.NONE
        val flipped = controller.syncFrame(screen, "DERIVE", 2L, metricsOf(screen))
        assertEquals(TakeoverMode.OVERLAY, flipped.takeoverMode)
        assertFalse(controller.isCoveringOriginalDraw())
        assertEquals(0, controller.surfaceCount())
        assertTrue(controller.isTakeoverRegistered(surface.packageId))

        // 重新声明：一帧又升回整屏（升档不靠外部写档）。
        surface.declaredTakeover = SurfaceTakeover.FULLSCREEN
        val again = controller.syncFrame(screen, "DERIVE", 3L, metricsOf(screen))
        assertEquals(TakeoverMode.FULLSCREEN, again.takeoverMode)
        assertTrue(controller.isCoveringOriginalDraw())

        // detach（摘面）⇒ 同一次 syncFrame 后判据 false、档位 OVERLAY、不留 BASE 槽位。
        assertTrue(controller.detachTakeoverSurface(surface.packageId))
        assertFalse(controller.isTakeoverRegistered(surface.packageId))
        val dropped = controller.syncFrame(screen, "DERIVE", 4L, metricsOf(screen))
        assertEquals(TakeoverMode.OVERLAY, dropped.takeoverMode)
        assertFalse(controller.isCoveringOriginalDraw())
        assertTrue(dropped.slots.isEmpty())
        assertEquals(0, controller.surfaceCount())
    }
}
