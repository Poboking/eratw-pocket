package com.eratw.port.android.hybrid

import com.kotera.port.core.screen.ScreenKey
import com.kotera.port.render.canvas.ConsoleGridMetrics
import com.kotera.port.render.frame.FragmentFrame
import com.kotera.port.render.frame.FragmentFrameSpec
import com.kotera.port.render.frame.FragmentSnapshot
import com.kotera.port.render.frame.FragmentSurfaceRegistry
import com.kotera.port.render.frame.HitPolicy
import com.kotera.port.render.frame.LayerClaim
import com.kotera.port.render.frame.LayerKind
import com.kotera.port.render.view.ConsoleScreen
import com.kotera.port.render.view.ScreenRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 整屏接管宿主的纯 JVM 钉子（HYBRID-OPEN-W4B A4 阶段 1）。
 *
 * 没有 Robolectric，也没有 Compose 运行时：每条断言都落在纯数据面 —— 控制器吐出的
 * [HybridOverlayState]、[HybridRenderController.isCoveringOriginalDraw] 的布尔读数、
 * 假接管方的调用计数，以及宿主层铺底判据这个纯函数。
 *
 * 2026-11-30 架构组定稿后，档位改成**推导输出**：控制器每帧从「面的 [SurfaceTakeover] 声明 +
 * 本帧是否真交付 BASE」推，[HybridRenderController.setTakeoverMode] 已收成 internal 且只留给
 * 关态收口/开闸基线。所以整屏场景一律走 [fullscreenDevice]：真实装配口
 * [HybridRenderController.attachTakeoverSurface] + [DeclaringSurface] 把宿主包成「声明
 * FULLSCREEN 的面」——宿主自己**不**声明整屏（它只是装配脚手架，生产声明者是 `.screens` 面），
 * 这一点由 [scaffoldingHostNeverDeclaresFullscreenEvenDeliveringBase] 反向钉住。
 */
class ScreenTakeoverHostTest {

    /** 100x20 视口、8x16 像素格的坐标桥快照（与既有控制器用例同口径）。 */
    private fun testMetrics(visibleRowBase: Int = 0): ConsoleGridMetrics = ConsoleGridMetrics(
        contentLeftPx = 0f,
        contentTopPx = 0f,
        cellWidthPx = 8f,
        lineHeightPx = 16f,
        visibleRowBase = visibleRowBase,
        viewportRows = 20,
        viewportCols = 100,
    )

    /** 单屏夹具：标题 + 双按钮 + 正文，提取器至少切出两片（BASE 声明有落点）。 */
    private fun menuScreen(): ConsoleScreen =
        ConsoleScreen(clientWidth = 40, maxLog = 200, heightLines = 10).apply {
            submit(
                listOf(
                    ScreenRows.textLine("【菜单】"),
                    ScreenRows.line(
                        ScreenRows.button("[－]", -1L),
                        ScreenRows.button("[＋]", 1L),
                    ),
                    ScreenRows.textLine("AAAAAAAA"),
                ),
            )
        }

    /** 长屏夹具：灌 10 行、窗口 3 行，可构造历史回看（非贴底）与回到底部。 */
    private fun longScreen(): ConsoleScreen =
        ConsoleScreen(clientWidth = 40, maxLog = 200, heightLines = 3).apply {
            submit((0 until 10).map { index -> ScreenRows.textLine("A" + index) })
        }

    /**
     * 整屏接管的标准装置：打开总开关 → 宿主装配 → 用 [DeclaringSurface] 把宿主包成声明
     * FULLSCREEN 的面。
     *
     * 这是生产 `.screens` 声明面的单测替身：装配口仍是 attachTakeoverSurface，声明从面里读，
     * 档位由每帧推展决定 —— 没有任何一处在写档位。
     *
     * @return 开态控制器与已装好的宿主
     */
    private fun fullscreenDevice(): Pair<HybridRenderController, ScreenTakeoverHost> {
        val controller = HybridRenderController()
        // 先开总闸再装配：attachTakeoverSurface 只在注册表开着时立即登记（否则等帧前声明绑定兜）。
        controller.setEnabled(true)
        val host = ScreenTakeoverHost(controller)
        host.attach()
        controller.attachTakeoverSurface(ScreenTakeoverHost.PACKAGE_ID, DeclaringSurface(host))
        return controller to host
    }

    /**
     * 整屏档：控制器判据为 true，且本帧真的交出了一块 BASE 槽位（不是只挂了个档位）。
     *
     * 断言刻意落在两处：判据（宿主拿去抑制原版绘制的唯一入口）与槽位层（BASE 槽位真的进了
     * state，否则「抑制原版 + 没有接管块」就是空屏）。BASE 矩形由控制器的 normalizeBase 改写成
     * 整视口，所以这里同时钉住行/列口径。
     */
    @Test
    fun fullscreenCoversOriginalDrawAndDeliversBaseSlot() {
        val (controller, host) = fullscreenDevice()
        val screen = menuScreen()
        val state = controller.syncFrame(screen, "MENU", 1L, testMetrics())

        assertTrue(controller.isCoveringOriginalDraw())
        assertEquals(TakeoverMode.FULLSCREEN, state.takeoverMode)
        assertTrue(state.enabled)
        val baseSlot = state.slots.singleOrNull { it.layer == LayerKind.BASE }
        assertNotNull(baseSlot)
        val slot = requireNotNull(baseSlot)
        assertEquals(0, slot.rowStart)
        assertEquals(20, slot.rowEnd)
        assertEquals(0, slot.colStart)
        assertEquals(100, slot.colEnd)
        assertTrue(controller.interceptHit(0, 0))
        assertEquals("eratw.builtin.takeover", ScreenTakeoverHost.PACKAGE_ID)
        assertTrue(controller.isTakeoverRegistered(host.packageId))

        // 每帧交接只读 visibleRowBase：交回的快照行基址被记下，屏幕的滚动状态一个字节都不动。
        assertTrue(host.onFrame(FragmentFrameSpec(visibleRowBase = 7)))
        assertEquals(7, host.visibleRowBase)
        assertEquals(0, screen.visibleRowBase)
    }

    /**
     * 非贴底：BASE 被挂起 ⇒ 判据翻 false 且本帧没有 BASE 槽位；滚回底部 ⇒ 恢复 true。
     *
     * 这是「原版被抑制 + 接管块被挂起 = 空屏」那条死的正面钉子：判据必须跟着 BASE 的实际交付走，
     * 不许只读档位。scrollUp 只动 Viewport（滚动单一真值源），宿主不持有任何滚动状态。
     */
    @Test
    fun scrollingBackSuspendsBaseAndDropsCoverage() {
        val (controller, host) = fullscreenDevice()
        val screen = longScreen()
        assertTrue(screen.viewport.atBottom)
        val first = controller.syncFrame(screen, "SCROLL", 1L, testMetrics(screen.visibleRowBase))
        assertTrue(controller.isCoveringOriginalDraw())
        assertEquals(TakeoverMode.FULLSCREEN, first.takeoverMode)
        assertTrue(first.slots.any { it.layer == LayerKind.BASE })

        screen.viewport.scrollUp(3)
        screen.refresh()
        assertFalse(screen.viewport.atBottom)
        val suspended = controller.syncFrame(screen, "SCROLL", 2L, testMetrics(screen.visibleRowBase))
        assertFalse(controller.isCoveringOriginalDraw())
        assertEquals(TakeoverMode.OVERLAY, suspended.takeoverMode)
        assertFalse(suspended.slots.any { it.layer == LayerKind.BASE })
        assertFalse(controller.interceptHit(0, 0))

        screen.viewport.scrollDown(3)
        screen.refresh()
        assertTrue(screen.viewport.atBottom)
        val restored = controller.syncFrame(screen, "SCROLL", 3L, testMetrics(screen.visibleRowBase))
        assertTrue(controller.isCoveringOriginalDraw())
        assertEquals(TakeoverMode.FULLSCREEN, restored.takeoverMode)
        assertTrue(restored.slots.any { it.layer == LayerKind.BASE })
        // 绑定表在挂起帧里不许丢：下一个贴底帧还得靠它重新登记。
        assertTrue(controller.isTakeoverRegistered(host.packageId))
    }

    /**
     * 释放接管：关总闸 ⇒ 档位回 OFF、状态是关态单例、命中全放行、注册表条目释放；再开闸后
     * 一帧即可恢复 —— 钉住「档位与注册/释放绑定在控制器一处」，没有调用点需要自己记得释放。
     */
    @Test
    fun releasingTakeoverReturnsToOffAndReopensInOneFrame() {
        val (controller, host) = fullscreenDevice()
        val screen = menuScreen()
        controller.syncFrame(screen, "MENU", 1L, testMetrics())
        assertTrue(controller.interceptHit(0, 0))

        val off = controller.setEnabled(false)
        assertSame(HybridOverlayState.OFF, off)
        assertSame(HybridOverlayState.OFF, controller.state)
        assertEquals(TakeoverMode.OFF, controller.takeoverMode)
        assertFalse(controller.isCoveringOriginalDraw())
        assertFalse(controller.interceptHit(0, 0))
        assertFalse(controller.interceptHit(5, 5))
        assertFalse(controller.registry.enabled)
        assertEquals(0, controller.registry.claimCount())
        assertTrue(host.isAttached)
        assertTrue(controller.isTakeoverRegistered(host.packageId))

        controller.setEnabled(true)
        val reopened = controller.syncFrame(screen, "MENU", 1L, testMetrics())
        assertTrue(controller.isCoveringOriginalDraw())
        assertEquals(TakeoverMode.FULLSCREEN, reopened.takeoverMode)
        assertTrue(reopened.slots.any { it.layer == LayerKind.BASE })
        assertTrue(controller.interceptHit(0, 0))
    }

    /** 关态缺省：档位 OFF 时一帧都不许碰接管方（零声明、零交付、零槽位）。 */
    @Test
    fun defaultOffModeNeverTouchesSurfaces() {
        val controller = HybridRenderController()
        val counting = TakeoverCountingSurface("pkg.count")
        controller.registerSurface(counting.packageId, counting)
        val host = ScreenTakeoverHost(controller)
        host.attach()

        assertEquals(TakeoverMode.OFF, controller.takeoverMode)
        val state = controller.syncFrame(menuScreen(), "MENU", 1L, testMetrics())

        assertSame(HybridOverlayState.OFF, state)
        assertEquals(0, counting.claimsCalls)
        assertEquals(0, counting.renderCalls)
        assertTrue(counting.lastFragments.isEmpty())
        assertFalse(controller.isCoveringOriginalDraw())
    }

    /**
     * 混合阶段异常自兜（沿用控制器既有范式）：注册表时钟抛异常 ⇒ 本帧降级 OFF 且**不外抛**，
     * 宿主判据随之为 false；同一坏帧不在下一帧反复重试（失败计数不累计第二次）。
     */
    @Test
    fun exceptionInTheHybridStageDegradesToOffWithoutEscaping() {
        val registry = FragmentSurfaceRegistry(clockMs = { error("时钟炸了") })
        val controller = HybridRenderController(registry)
        // 新口径下没有「外部强设档」这条路：开总闸（registry.enabled）后宿主才会真的进注册表、
        // 本帧才会有候选片段送进注册表 —— 时钟异常才有机会在交付相位抛出。
        controller.setEnabled(true)
        val host = ScreenTakeoverHost(controller)
        host.attach()
        val screen = menuScreen()

        val first = controller.syncFrame(screen, "MENU", 1L, testMetrics())
        assertSame(HybridOverlayState.OFF, first)
        assertSame(HybridOverlayState.OFF, controller.state)
        assertEquals(1, controller.failureCount())
        assertEquals("IllegalStateException", controller.lastFailureName())
        assertFalse(controller.isCoveringOriginalDraw())

        val secondFrame = controller.syncFrame(screen, "MENU", 1L, testMetrics())
        assertSame(HybridOverlayState.OFF, secondFrame)
        assertEquals(1, controller.failureCount())
        assertFalse(controller.isCoveringOriginalDraw())
    }

    /**
     * 宿主层免铺底判据（纯函数）：只有 FULLSCREEN 档不铺不透明 BASE 底色，其余档位保持「不透字」。
     *
     * 直接把语义钉在函数上，而不是给 HybridOverlayHost 做源码哨兵 —— 后者只在改字面量时才红。
     */
    @Test
    fun takeoverPaintsOpaqueBaseOnlyOutsideFullscreen() {
        assertTrue(takeoverPaintsOpaqueBase(TakeoverMode.OFF))
        assertTrue(takeoverPaintsOpaqueBase(TakeoverMode.OVERLAY))
        assertFalse(takeoverPaintsOpaqueBase(TakeoverMode.FULLSCREEN))
    }

    /**
     * 总开关不许降档：已在 FULLSCREEN 时 setEnabled(true) 保持整屏档（设置页每次 onResume
     * 都会调总开关，若它会静默打回 OVERLAY，整屏接管就永远活不过一次回前台）。
     */
    @Test
    fun totalSwitchOnKeepsFullscreenMode() {
        val (controller, _) = fullscreenDevice()
        val screen = menuScreen()
        val first = controller.syncFrame(screen, "MENU", 1L, testMetrics())
        assertEquals(TakeoverMode.FULLSCREEN, first.takeoverMode)
        assertTrue(controller.isCoveringOriginalDraw())

        controller.setEnabled(true)
        assertEquals(TakeoverMode.FULLSCREEN, controller.takeoverMode)
        val again = controller.syncFrame(screen, "MENU", 1L, testMetrics())
        assertTrue(controller.isCoveringOriginalDraw())
        assertEquals(TakeoverMode.FULLSCREEN, again.takeoverMode)

        controller.setEnabled(false)
        assertEquals(TakeoverMode.OFF, controller.takeoverMode)
        assertSame(HybridOverlayState.OFF, controller.state)
        assertFalse(controller.isCoveringOriginalDraw())
    }

    /**
     * 宿主**不**声明整屏：只装配、不包装饰时，即便它按 BASE 交付了整块槽位，档位也必须留在
     * OVERLAY、判据 false。
     *
     * 这条反向钉住「档位不是脚手架自带的」：生产声明者是 `.screens` 面的 takeover 根属性，
     * 若哪天有人图省事让 ScreenTakeoverHost 自己声明 FULLSCREEN，本用例立刻红（mode 变
     * FULLSCREEN、判据变 true、onFrame 变 true）。
     */
    @Test
    fun scaffoldingHostNeverDeclaresFullscreenEvenDeliveringBase() {
        val controller = HybridRenderController()
        controller.setEnabled(true)
        val host = ScreenTakeoverHost(controller)
        host.attach()

        assertEquals(SurfaceTakeover.NONE, host.takeover)

        val state = controller.syncFrame(menuScreen(), "MENU", 1L, testMetrics())

        assertTrue(state.slots.any { it.layer == LayerKind.BASE })
        assertEquals(TakeoverMode.OVERLAY, state.takeoverMode)
        assertFalse(controller.isCoveringOriginalDraw())
        assertFalse(host.onFrame(FragmentFrameSpec(visibleRowBase = 5)))
        assertEquals(5, host.visibleRowBase)
    }
}

/**
 * 只记账不画东西的接管方（关态零调用用例用）。
 *
 * @param packageId 声明里的包标识
 */
private class TakeoverCountingSurface(val packageId: String) : HybridSlotSurface {

    var claimsCalls: Int = 0
        private set

    var renderCalls: Int = 0
        private set

    var lastFragments: List<FragmentSnapshot> = emptyList()
        private set

    override fun buildClaims(screenKey: ScreenKey, fragments: List<FragmentSnapshot>): List<LayerClaim> {
        claimsCalls += 1
        lastFragments = fragments
        return fragments.take(1).map { fragment ->
            LayerClaim(
                packageId = packageId,
                fragmentId = fragment.id,
                layer = LayerKind.PANEL,
                hitPolicy = HitPolicy.FORWARD,
            )
        }
    }

    override fun renderSlots(frame: FragmentFrame): List<HybridFragmentSlot> {
        renderCalls += 1
        return emptyList()
    }
}
