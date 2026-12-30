package com.eratw.port.android

import com.kotera.port.core.host.DaemonFailure
import com.kotera.port.core.host.SingleDaemonSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * FEEL1/L2：**直接接线**的端到端判据——凡走 [SingleDaemonSlot] 的 daemon 非预期死亡，
 * 不需要任何宿主装配，就能从 core 侧留痕环（`drainCapturedFailures`）到达报告行
 * （[ErrorReportCollector.drainDaemonDeathLines]）。
 *
 * 与 `ErrorReportDaemonDeathTest`（钉 app 侧环本身）和 core-vm 的
 * `SingleDaemonSlotCaptureTest`（钉 core 侧环本身）分工不同：本类钉的是**两层之间的那根线**——
 * ① 真起一条会死的守护线程（非伪造记录），报告行里的线程名/代次/类名/消息/栈顶全部来自
 * 死那一刻的读数；② 取一次即清跨两层成立（app drain 之后 core 环与 app 环都空，第二份报告不重播）；
 * ③ core 环灌满超过 app 环容量时，转移被 app 侧 [ErrorReportCollector.MAX_DAEMON_DEATH_LINES]
 * 闸门收口（满丢最旧，§0 第 10 条：任何新表都要有写死容量）。
 *
 * 环是进程级状态：起手把两层都清一遍（app 侧 drain 会顺带走空 core 环，再显式
 * [SingleDaemonSlot.clearCapturedFailures] 兜底），避免同 JVM 内其它用例串味。
 *
 * **等死用定序，不用墙钟**（2026-11-30 改）：原来靠 `waitUntil(2_000){ !slot.isRunning }`
 * 轮询——判据变成「这条 `MIN_PRIORITY` 守护线程多久拿到时间片」。同一份源码在本机重活并发时
 * 三次跑出 3/0、3/0、1 红（`daemon 被 body 异常带死：2000ms 内未成立`），与
 * `HybridFrameBudgetTrackerTest` 是同一类病：**判据不许依赖实际耗时**。
 * 现在改用 [SingleDaemonSlot.awaitDeath]（`join` 定序）：它返回时线程已死是事实，且 JVM 保证
 * uncaught handler 在线程终止前跑完 ⇒ 返回后环里的内容是最终读数，不再有「再等一会儿」。
 * 上限只用来兜「句柄卡死」，不承担判定：摘掉 `captureDeath(gen, e)`（core-vm
 * `SingleDaemonSlot.kt:102`）后本类确定性红，与等待时长无关。
 */
class ErrorReportDaemonWiringTest {

    @Before
    fun clearResidue() {
        ErrorReportCollector.drainDaemonDeathLines()
        SingleDaemonSlot.clearCapturedFailures()
    }

    @Test
    fun `槽内线程非预期死亡_不经宿主装配直接出声在报告行`() {
        val slot = SingleDaemonSlot<Any>("eratw-wire-test")
        try {
            assertTrue(slot.start({ Any() }, { throw RuntimeException("轮询崩了") }))
            assertTrue("daemon 被 body 异常带死", slot.awaitDeath(DEATH_JOIN_MS))

            val lines = ErrorReportCollector.drainDaemonDeathLines()
            assertEquals("1 行小节头 + 1 行留痕", 2, lines.size)
            assertTrue(lines[0], lines[0].startsWith("后台守护线程非预期死亡"))
            val row = lines[1]
            assertTrue(row, row.contains("[eratw-wire-test]"))
            assertTrue(row, row.contains("第1代"))
            assertTrue(row, row.contains("java.lang.RuntimeException：轮询崩了"))
            assertTrue("行尾带栈顶帧：$row", row.contains("@"))

            // 取一次即清要跨两层：core 环与 app 环都已被这一发 drain 带走。
            assertEquals(emptyList<String>(), ErrorReportCollector.drainDaemonDeathLines())
            assertEquals(emptyList<DaemonFailure>(), SingleDaemonSlot.drainCapturedFailures())
        } finally {
            slot.stop()
        }
    }

    @Test
    fun `定长记录渲染_空消息不带悬空冒号`() {
        val withMsg = DaemonFailure(
            threadName = "eratw-x",
            generation = 3,
            errorClass = "java.lang.IllegalStateException",
            message = "消息在此",
            topFrame = "com.Foo.loop(Foo.kt:42)",
        )
        assertEquals(
            "[eratw-x] 第3代 java.lang.IllegalStateException：消息在此 @ com.Foo.loop(Foo.kt:42)",
            ErrorReportCollector.daemonDeathRowText(withMsg),
        )
        val noMsg = DaemonFailure(
            threadName = "eratw-x",
            generation = 1,
            errorClass = "java.lang.IllegalStateException",
            message = "",
            topFrame = "无栈可读",
        )
        val line = ErrorReportCollector.daemonDeathRowText(noMsg)
        assertEquals("[eratw-x] 第1代 java.lang.IllegalStateException @ 无栈可读", line)
        // 类名后紧跟冒号 = 拼 null 的痕迹，读的人会以为消息真是空串。
        assertTrue(line, !line.contains("IllegalStateException："))
    }

    @Test
    fun `core环超过app环容量_转移被app闸收口`() {
        val n = ErrorReportCollector.MAX_DAEMON_DEATH_LINES + 2
        // 逐条起、逐条等死透：core 环（容量 8）里攒 n 条旧在前的记录，全部一次转移。
        (1..n).forEach { i ->
            val slot = SingleDaemonSlot<Any>("eratw-flood-$i")
            assertTrue(slot.start({ Any() }, { throw RuntimeException("洪水$i") }))
            assertTrue("eratw-flood-$i 带死", slot.awaitDeath(DEATH_JOIN_MS))
        }
        val lines = ErrorReportCollector.drainDaemonDeathLines()
        assertEquals(
            "小节头 + 至多 MAX_DAEMON_DEATH_LINES 行：app 环是第二道容量闸",
            ErrorReportCollector.MAX_DAEMON_DEATH_LINES + 1,
            lines.size,
        )
        val kept = lines.drop(1).joinToString("|")
        assertTrue("最旧的被 app 环挤出：$kept", !kept.contains("洪水1"))
        assertTrue("最新的必须出声：$kept", kept.contains("洪水$n"))
    }

    private companion object {
        /**
         * `join` 上限：**只兜「句柄卡死」，不承担判定**。
         *
         * 取 10 s 的理由：生产里这条线程是 `MIN_PRIORITY`（`SingleDaemonSlot.kt:99`，与调试轮询一致），
         * 重活并发时被压到秒级拿时间片是常态；判据是 join 返回后环里的内容，等待本身不再断言任何耗时。
         * 上限太紧就退回到「用墙钟赌调度」，本用例 2026-11-30 就是这么红的。
         */
        const val DEATH_JOIN_MS: Long = 10_000L
    }
}
