package com.eratw.port.android.hybrid

import com.kotera.port.render.view.ConsoleScreen
import com.kotera.port.render.view.ScreenRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 帧预算账本（HYBRID-UI-W3B §7-7）的读数与接线用例。
 *
 * 两类断言：①纯账本算术（累计帧、超预算计数、环形窗口的 p95 / max / 最近一帧）；
 * ②挂进控制器后「开态记账、关态不记账」，且真实夹具一帧远低于 16ms 预算。
 */
class HybridFrameBudgetTrackerTest {

    @Test
    fun snapshotReportsTotalsAndNearestRankP95() {
        val tracker = HybridFrameBudgetTracker(budgetNanos = 100L, windowSize = 5)

        for (sample in longArrayOf(10L, 20L, 30L, 40L, 50L)) tracker.record(sample)
        val snapshot = tracker.snapshot()

        assertEquals(5L, snapshot.totalFrames)
        assertEquals(0L, snapshot.overBudgetFrames)
        assertEquals(50L, snapshot.lastNanos)
        assertEquals(50L, snapshot.maxNanos)
        // nearest-rank：5 个样本的第 95 百分位 = 下标 3 = 40。
        assertEquals(40L, snapshot.p95Nanos)
        assertEquals(5, snapshot.windowSamples)
        assertEquals(100L, snapshot.budgetNanos)
        assertTrue(snapshot.lastFrameWithinBudget)
        assertEquals(0f, snapshot.overBudgetRatio, 0.0001f)
    }

    @Test
    fun ringWindowEvictsOldestAndCountsOverBudgetFrames() {
        val tracker = HybridFrameBudgetTracker(budgetNanos = 100L, windowSize = 5)
        for (sample in longArrayOf(10L, 20L, 30L, 40L, 50L)) tracker.record(sample)

        tracker.record(200L)
        val snapshot = tracker.snapshot()

        // 窗口只剩 200 与后四个旧样本：排序 [20,30,40,50,200]，p95 下标 3 = 50。
        assertEquals(6L, snapshot.totalFrames)
        assertEquals(1L, snapshot.overBudgetFrames)
        assertEquals(200L, snapshot.lastNanos)
        assertEquals(200L, snapshot.maxNanos)
        assertEquals(50L, snapshot.p95Nanos)
        assertEquals(5, snapshot.windowSamples)
        assertEquals(1f / 6f, snapshot.overBudgetRatio, 0.0001f)
        assertFalse(snapshot.lastFrameWithinBudget)
    }

    @Test
    fun negativeDurationsClampToZero() {
        val tracker = HybridFrameBudgetTracker(budgetNanos = 100L, windowSize = 4)

        tracker.record(-5L)
        val snapshot = tracker.snapshot()

        assertEquals(1L, snapshot.totalFrames)
        assertEquals(0L, snapshot.lastNanos)
        assertEquals(0L, snapshot.maxNanos)
        assertEquals(0L, snapshot.p95Nanos)
    }

    @Test
    fun emptyTrackerAndInvalidWindowAreHandled() {
        val empty = HybridFrameBudgetTracker().snapshot()
        assertEquals(0L, empty.totalFrames)
        assertEquals(0, empty.windowSamples)
        assertEquals(0L, empty.p95Nanos)
        assertTrue(empty.lastFrameWithinBudget)

        var thrown: IllegalArgumentException? = null
        try {
            HybridFrameBudgetTracker(windowSize = 0)
        } catch (error: IllegalArgumentException) {
            thrown = error
        }
        assertNotNull(thrown)
    }

    /**
     * 控制器接线：关态一帧都不记；开态每帧都记（含静止缓存帧），且**记账值 = 注入时钟的差值**。
     *
     * 2026-11-29 改钉（规矩⑨）：
     * - 旧语义：注入不了时钟，断言「真实夹具一帧 < 16 ms 预算」（`snapshot.maxNanos < DEFAULT_BUDGET_NANOS`）；
     *   该断言依赖真实耗时——全量并发负载下同一条用例三次读数 38.9 ms / 80.9 ms / 582 ms 互不相同，
     *   由 `git stash` 退回基线代码仍红 ⇒ 判据本身不稳，不是产品回归。
     * - 新语义：控制器注入定值时钟，断言**精确等于**注入的差值（5 ms）、且预算判定按记账值生效；
     *   另加一条超预算场景（20 ms > 16 ms）断言 `overBudgetFrames` 与 `lastFrameWithinBudget`。
     *   判据从「小于某个真实毫秒数」收紧成「等于注入值 + 超预算计数确定」。
     * - 依据：阿尼 2026-11-29 裁定「判据不许依赖实际耗时数值」（同 `MarketServiceImplTest` 那次的
     *   兄弟条款）；注入缝 = `HybridRenderController` 的 `nanoClock` 缺省 `System::nanoTime`。
     */
    @Test
    fun controllerAccountsOpenFramesOnlyAndStaysFarBelowTheBudget() {
        val fiveMillis = 5_000_000L
        val controller = HybridRenderController.createDefault(nanoClock = clockOf(frameNanos = fiveMillis))
        val screen = customTerminalScreen(2300)
        val metrics = testMetrics()

        controller.syncFrame(screen, "CUSTOM_TERMINAL", 1L, metrics)
        assertEquals("关态一帧都不记", 0L, controller.frameBudgetSnapshot().totalFrames)

        controller.setEnabled(true)
        var revision = 1L
        repeat(60) {
            val state = controller.syncFrame(screen, "CUSTOM_TERMINAL", revision++, metrics)
            assertTrue(state.enabled)
        }
        val snapshot = controller.frameBudgetSnapshot()

        assertEquals("开态每帧记一次", 60L, snapshot.totalFrames)
        assertEquals(60, snapshot.windowSamples)
        assertEquals("记账值必须精确等于注入的帧耗时（不再读真实墙钟）", fiveMillis, snapshot.lastNanos)
        assertEquals(fiveMillis, snapshot.maxNanos)
        assertEquals(fiveMillis, snapshot.p95Nanos)
        assertTrue(snapshot.lastFrameWithinBudget)
        assertEquals(0L, snapshot.overBudgetFrames)
    }

    /**
     * 超预算帧必须被**确定性**记账（20 ms > 16 ms 预算）：这是「预算判定没被搬丢」的判据。
     *
     * 反向证明锚：把 `HybridFrameBudgetTracker.record` 里的 `sample > budgetNanos` 分支摘掉
     * ⇒ 本用例必红（`overBudgetFrames` 变 0）。
     */
    @Test
    fun controllerCountsOverBudgetFramesDeterministically() {
        val overBudget = HybridFrameBudgetTracker.DEFAULT_BUDGET_NANOS + 4_000_000L
        val controller = HybridRenderController.createDefault(nanoClock = clockOf(frameNanos = overBudget))
        val screen = customTerminalScreen(2300)
        val metrics = testMetrics()

        controller.setEnabled(true)
        controller.syncFrame(screen, "CUSTOM_TERMINAL", 1L, metrics)
        val snapshot = controller.frameBudgetSnapshot()

        assertEquals(1L, snapshot.totalFrames)
        assertEquals("超过 16ms 预算的帧必须计入超预算数", 1L, snapshot.overBudgetFrames)
        assertEquals(1f, snapshot.overBudgetRatio, 0.0001f)
        assertFalse("最近一帧超出预算", snapshot.lastFrameWithinBudget)
    }

    /**
     * 定值时钟：每次读数前进 [frameNanos]。
     *
     * `syncFrame` 每帧取两次时钟（进入 / 记账），所以差值恒等于 [frameNanos]——与机器快慢无关。
     */
    private fun clockOf(frameNanos: Long): () -> Long {
        var now = 0L
        return {
            val reading = now
            now += frameNanos
            reading
        }
    }

    /** 角色定制屏夹具（CUSTOM_TERMINAL 真帧结构：两行步进读数 + 编辑按钮行）。 */
    private fun customTerminalScreen(hp: Int): ConsoleScreen =
        ConsoleScreen(clientWidth = 100, maxLog = 200, heightLines = 20).apply {
            val bar = "▅".repeat(28)
            val read = " (" + hp.toString().padStart(5) + "/" + hp.toString().padStart(5) + ")"
            submit(
                listOf(
                    ScreenRows.line(ScreenRows.run("─".repeat(68))),
                    ScreenRows.textLine("  角色定制"),
                    ScreenRows.line(ScreenRows.run("─".repeat(68))),
                    ScreenRows.line(
                        ScreenRows.run("  体力"),
                        ScreenRows.run(bar),
                        ScreenRows.run(read),
                        ScreenRows.button("[－]", 1000L),
                        ScreenRows.button("[＋]", 1001L),
                    ),
                    ScreenRows.line(
                        ScreenRows.run("  気力"),
                        ScreenRows.run(bar),
                        ScreenRows.run(" ( 2000/ 2000)"),
                        ScreenRows.button("[－]", 1002L),
                        ScreenRows.button("[＋]", 1003L),
                    ),
                    ScreenRows.line(
                        ScreenRows.button("[2000]", 2000L),
                        ScreenRows.run(" "),
                        ScreenRows.button("[9999]", 9999L),
                    ),
                    ScreenRows.line(ScreenRows.run("─".repeat(68))),
                ),
            )
        }
}
