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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 滚动交接的钉子（HYBRID-OPEN-W4B Lane A / A3，Stage 1）。
 *
 * 验收 ③ 三条行为的纯 JVM 行为断言：
 * 1. 非贴底时 BASE 层挂起（不铺槽位、命中一并挂起），但声明与交付照旧；
 * 2. 滚回底部后**下一帧**恢复，不需要第三帧；
 * 3. 释放接管（关总开关）后不留槽位，重开仍处于非贴底时也不许误铺。
 *
 * 所有用例都显式传帧号（syncFrame 的第二参数是函数键，第三参数是发布代数），用代数递增
 * 表达「下一帧」；不 sleep、不读墙钟。滚动一律照生产路径
 * （render-canvas 的 CanvasConsoleView.scrollRows）在改 viewport 偏移后立刻
 * screen.refresh()，否则屏缓存里的可见行基址不会更新，脏键看不出版本差异。
 *
 * 挂起判据是屏的 viewport.atBottom（与原版 ScrollBar.Value == Maximum 同源），
 * 不是 visibleRowBase：贴底时 visibleRowBase 也可能非零。
 */
class TakeoverScrollHandoffTest {

    /** 基线：贴底时 BASE 槽位存在，归一后铺满视口，命中闸吞掉槽位左上角。 */
    @Test
    fun `贴底时 BASE 槽位存在且命中闸吞掉点击`() {
        val screen = scrolledScreen()
        val surface = BaseProbeSurface(PACKAGE_ID)
        val controller = enabledController(PACKAGE_ID to surface)
        assertTrue(screen.viewport.atBottom)

        val state = controller.syncFrame(screen, SCROLL_KEY, 1L, metricsOf(screen))

        assertTrue(state.enabled)
        assertEquals(1, state.slots.size)
        val slot = state.slots.single()
        assertEquals(LayerKind.BASE, slot.layer)
        val placed = state.placedSlots()
        assertEquals(1, placed.size)
        assertEquals(screen.visibleRowBase, placed.single().slot.rowStart)
        assertTrue(controller.interceptHit(hitRowOf(surface, screen), hitColOf(surface)))
        assertEquals(1, surface.renderCalls)
    }

    /** 非贴底：下一帧 BASE 挂起（槽位为空、命中全放行），但声明与交付不摘除。 */
    @Test
    fun `上翻后下一帧 BASE 槽位挂起但声明仍在`() {
        val screen = scrolledScreen()
        val surface = BaseProbeSurface(PACKAGE_ID)
        val controller = enabledController(PACKAGE_ID to surface)
        controller.syncFrame(screen, SCROLL_KEY, 1L, metricsOf(screen))
        val hitRow = hitRowOf(surface, screen)

        screen.viewport.scrollUp(3)
        screen.refresh()
        assertFalse(screen.viewport.atBottom)

        val suspended = controller.syncFrame(screen, SCROLL_KEY, 2L, metricsOf(screen))

        assertTrue(suspended.enabled)
        assertTrue(suspended.slots.isEmpty())
        assertTrue(suspended.placedSlots().isEmpty())
        val report = requireNotNull(controller.lastDeliveryReport())
        assertEquals(1, report.resolved.size)
        assertEquals(1, report.delivered)
        assertEquals(LayerKind.BASE, report.resolved.single().claim.layer)
        assertFalse(controller.interceptHit(hitRow, 0))
        assertFalse(controller.interceptHit(hitRow + 1, 0))
    }

    /** 滚回底部：刷新后的**第一帧**就恢复槽位与命中，不得拖到第三帧。 */
    @Test
    fun `滚回底部后下一帧恢复 BASE 槽位与命中`() {
        val screen = scrolledScreen()
        val surface = BaseProbeSurface(PACKAGE_ID)
        val controller = enabledController(PACKAGE_ID to surface)
        controller.syncFrame(screen, SCROLL_KEY, 1L, metricsOf(screen))

        screen.viewport.scrollUp(3)
        screen.refresh()
        val suspended = controller.syncFrame(screen, SCROLL_KEY, 2L, metricsOf(screen))
        assertTrue(suspended.slots.isEmpty())

        screen.viewport.scrollDown(3)
        screen.refresh()
        assertTrue(screen.viewport.atBottom)

        val restored = controller.syncFrame(screen, SCROLL_KEY, 3L, metricsOf(screen))

        assertEquals(1, restored.slots.size)
        val slot = restored.slots.single()
        assertEquals(LayerKind.BASE, slot.layer)
        assertEquals(screen.visibleRowBase, slot.rowStart)
        assertEquals(1, restored.placedSlots().size)
        assertTrue(controller.interceptHit(hitRowOf(surface, screen), hitColOf(surface)))
    }

    /** 上翻状态下释放接管：状态归 OFF、命中放行、不再产槽；登记面仍在册（关态不摘声明）。 */
    @Test
    fun `上翻时释放接管后不再留槽位`() {
        val screen = scrolledScreen()
        val surface = BaseProbeSurface(PACKAGE_ID)
        val controller = enabledController(PACKAGE_ID to surface)
        controller.syncFrame(screen, SCROLL_KEY, 1L, metricsOf(screen))
        val hitRow = hitRowOf(surface, screen)

        screen.viewport.scrollUp(3)
        screen.refresh()
        assertFalse(screen.viewport.atBottom)
        controller.syncFrame(screen, SCROLL_KEY, 2L, metricsOf(screen))

        val released = controller.setEnabled(false)

        assertSame(HybridOverlayState.OFF, released)
        assertSame(HybridOverlayState.OFF, controller.state)
        assertNull(controller.lastDeliveryReport())
        assertTrue(controller.state.slots.isEmpty())
        assertTrue(controller.state.placedSlots().isEmpty())
        assertFalse(controller.interceptHit(hitRow, 0))

        val rendersBeforeOff = surface.renderCalls
        val offFrame = controller.syncFrame(screen, SCROLL_KEY, 3L, metricsOf(screen))

        assertSame(HybridOverlayState.OFF, offFrame)
        assertTrue(offFrame.slots.isEmpty())
        assertFalse(controller.interceptHit(hitRow, 0))
        assertEquals(rendersBeforeOff, surface.renderCalls)
        assertEquals(1, controller.surfaceCount())
    }

    /** 释放后重开且屏仍在非贴底：BASE 保持挂起；再贴底后下一帧恢复。 */
    @Test
    fun `释放后重开且仍非贴底不误铺再贴底后恢复`() {
        val screen = scrolledScreen()
        val surface = BaseProbeSurface(PACKAGE_ID)
        val controller = enabledController(PACKAGE_ID to surface)
        controller.syncFrame(screen, SCROLL_KEY, 1L, metricsOf(screen))

        screen.viewport.scrollUp(3)
        screen.refresh()
        controller.syncFrame(screen, SCROLL_KEY, 2L, metricsOf(screen))
        controller.setEnabled(false)
        controller.setEnabled(true)

        val reopened = controller.syncFrame(screen, SCROLL_KEY, 3L, metricsOf(screen))

        assertFalse(screen.viewport.atBottom)
        assertTrue(reopened.enabled)
        assertTrue(reopened.slots.isEmpty())
        assertEquals(1, requireNotNull(controller.lastDeliveryReport()).resolved.size)
        assertFalse(controller.interceptHit(hitRowOf(surface, screen), 0))

        screen.viewport.snapToBottom()
        screen.refresh()
        assertTrue(screen.viewport.atBottom)

        val restored = controller.syncFrame(screen, SCROLL_KEY, 4L, metricsOf(screen))

        assertEquals(1, restored.slots.size)
        assertTrue(controller.interceptHit(hitRowOf(surface, screen), hitColOf(surface)))
    }

    /** 同一代数连续两帧：直接回缓存状态，不重复提取、不重复交付（幂等）。 */
    @Test
    fun `同一代数连续两帧不重复交付`() {
        val screen = scrolledScreen()
        val surface = BaseProbeSurface(PACKAGE_ID)
        val controller = enabledController(PACKAGE_ID to surface)

        val first = controller.syncFrame(screen, SCROLL_KEY, 7L, metricsOf(screen))
        val rendersAfterFirst = surface.renderCalls
        val claimsAfterFirst = surface.claimsCalls

        val second = controller.syncFrame(screen, SCROLL_KEY, 7L, metricsOf(screen))

        assertSame(first, second)
        assertEquals(first.slots, second.slots)
        assertEquals(rendersAfterFirst, surface.renderCalls)
        assertEquals(claimsAfterFirst, surface.claimsCalls)
    }
}

/** 用例统一用的页面函数键（脏键之一，跨帧保持不变）。 */
private const val SCROLL_KEY = "SCROLL"

/** 被测包标识。 */
private const val PACKAGE_ID = "pkg.scroll.base"

/**
 * 三行视口的 10 行历史屏，初始贴底。
 *
 * 10 行 > 视口 3 行，scrollUp(3) 之后 offset 仍小于上限，能稳定构造「历史回看」中间态。
 */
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
 * 不用槽位的 rowStart：BASE 槽位会被控制器归一成整视口，而命中闸用的是片段原矩形；
 * 用归一后的行去点，会在片段矩形不覆盖视口首行时误判成 false。
 */
private fun hitRowOf(surface: BaseProbeSurface, screen: ConsoleScreen): Int {
    val fragment = requireNotNull(surface.lastFragment) { "假接管方尚未收到任何片段" }
    return fragment.rect.rowStart + screen.visibleRowBase
}

/** 命中点（半角格列）：取同一片段矩形的首列，避免首片段不在 0 列时误判成放行。 */
private fun hitColOf(surface: BaseProbeSurface): Int =
    requireNotNull(surface.lastFragment) { "假接管方尚未收到任何片段" }.rect.colStart

/**
 * 只声明 BASE 一片的假接管方：每次 renderSlots 都产一个与片段同矩形的 BASE 槽位。
 *
 * 与既有控制器用例里的假面同口径（声明 + 交付都记账），但独立实现，因为那个是私有的。
 * renderCalls 用来验证「同代数不重复交付」与「关态零交付」。
 *
 * @param packageId 声明里的包标识（与本文件常量一致）
 */
private class BaseProbeSurface(
    private val packageId: String,
) : HybridSlotSurface {

    /** buildClaims 被调次数（每帧重算声明）。 */
    var claimsCalls: Int = 0
        private set

    /** renderSlots 被调次数（只有真正交付到才算）。 */
    var renderCalls: Int = 0
        private set

    /** 最近一次交付到的片段（命中点按它的矩形取，与命中闸同口径）。 */
    var lastFragment: FragmentSnapshot? = null
        private set

    override fun buildClaims(screenKey: ScreenKey, fragments: List<FragmentSnapshot>): List<LayerClaim> {
        claimsCalls += 1
        val first = fragments.firstOrNull() ?: return emptyList()
        return listOf(
            LayerClaim(
                packageId = packageId,
                fragmentId = first.id,
                layer = LayerKind.BASE,
                hitPolicy = HitPolicy.SWALLOW,
            ),
        )
    }

    override fun renderSlots(frame: FragmentFrame): List<HybridFragmentSlot> {
        renderCalls += 1
        lastFragment = frame.fragment
        val rect = frame.fragment.rect
        return listOf(
            HybridFragmentSlot(
                id = "scroll-base:1",
                rowStart = rect.rowStart + frame.visibleRowBase,
                rowEnd = rect.rowEnd + frame.visibleRowBase,
                colStart = rect.colStart,
                colEnd = rect.colEnd,
                swallowHit = true,
                payload = HybridFragmentPayload.InfoCard(title = "BASE", lines = emptyList()),
                layer = LayerKind.BASE,
            ),
        )
    }
}
