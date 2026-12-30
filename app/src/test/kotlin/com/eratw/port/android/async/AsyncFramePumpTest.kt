package com.eratw.port.android.async

import com.kotera.port.core.async.EngineAsyncRuntime
import com.kotera.port.core.async.JobSystem
import com.kotera.port.core.async.VmMailbox
import com.kotera.port.core.async.VirtualClock
import com.kotera.port.core.host.NoopConsoleSink
import com.kotera.port.core.host.async.VmApplyContext
import com.kotera.port.core.host.async.VmCommand
import com.kotera.port.core.vars.VariableStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ASYNC-C 帧泵验收：2ms 预算 / 单次 ≤64 条 / 超预算顺延 / 一帧一次 invalidate 合并 /
 * 旧代际 stale 丢弃。全部用真实 P0 运行时（VirtualClock + 单线程 JobSystem + VmMailbox），
 * 不碰 Android。
 */
class AsyncFramePumpTest {

    private val runtime = EngineAsyncRuntime(
        clock = VirtualClock(),
        jobs = JobSystem(computeThreads = 1),
        mailbox = VmMailbox(),
    )

    @After
    fun tearDown() {
        runtime.close()
    }

    private class TestContext(override val generation: Long) : VmApplyContext {
        override val console = NoopConsoleSink
        override val store = VariableStore()
    }

    @Test
    fun `一帧应用 N 条命令只调度一次 invalidate`() {
        var invalidations = 0
        val posted = mutableListOf<Runnable>()
        val coalescer = FrameInvalidateCoalescer(
            postToUi = { posted.add(it) },
            invalidate = { invalidations++ },
        )
        val pump = AsyncFramePump(runtime, contextProvider = { TestContext(1L) }, coalescer = coalescer)
        val applied = mutableListOf<Int>()
        repeat(10) { i ->
            runtime.mailbox.post(VmCommand { applied.add(i) }, 1L)
        }

        val appliedCount = pump.pumpFrame()

        assertEquals(10, appliedCount)
        assertEquals((0 until 10).toList(), applied)
        assertEquals("一帧只允许一次 UI post", 1, posted.size)
        assertEquals("post 尚未执行前不得 invalidate", 0, invalidations)
        posted.forEach { it.run() }
        assertEquals(1, invalidations)
    }

    @Test
    fun `同一 UI 帧内多次 request 合并成一次 invalidate 且下一帧复位`() {
        var invalidations = 0
        val posted = mutableListOf<Runnable>()
        val coalescer = FrameInvalidateCoalescer(
            postToUi = { posted.add(it) },
            invalidate = { invalidations++ },
        )

        coalescer.request()
        coalescer.request()
        coalescer.request()
        assertEquals(1, posted.size)
        posted.forEach { it.run() }
        assertEquals(1, invalidations)

        // UI 帧结束、闸门复位后，下一帧可再次触发。
        coalescer.request()
        assertEquals(2, posted.size)
        posted.last().run()
        assertEquals(2, invalidations)
    }

    @Test
    fun `超预算命令顺延下一帧且单次排空不超过 64 条`() {
        val coalescer = FrameInvalidateCoalescer(postToUi = {}, invalidate = {})
        val pump = AsyncFramePump(
            runtime,
            contextProvider = { TestContext(1L) },
            coalescer = coalescer,
            budgetMs = 2L,
        )
        // 每条命令模拟 5ms 工作量，远超 2ms 帧预算。
        repeat(100) {
            runtime.mailbox.post(VmCommand { Thread.sleep(5) }, 1L)
        }

        val first = pump.pumpFrame()
        assertTrue("首帧至少应用 1 条（预算 0 也不饿死）", first >= 1)
        assertTrue("单次排空上限 64 条", first <= VmMailbox.MAX_PER_DRAIN)
        assertTrue("超预算必须顺延，邮箱仍有积压", runtime.mailbox.size() > 0)

        val second = pump.pumpFrame()
        assertTrue("第二帧可继续排空", second >= 1)
        assertTrue("顺延过程中邮箱总量下降", runtime.mailbox.size() < 100)
    }

    @Test
    fun `旧代际命令被丢弃并计入 stale 计数`() {
        val coalescer = FrameInvalidateCoalescer(postToUi = {}, invalidate = {})
        val pump = AsyncFramePump(runtime, contextProvider = { TestContext(2L) }, coalescer = coalescer)
        repeat(5) { runtime.mailbox.post(VmCommand { }, generation = 1L) }
        repeat(3) { runtime.mailbox.post(VmCommand { }, generation = 2L) }

        val applied = pump.pumpFrame()

        assertEquals(3, applied)
        assertEquals(5L, runtime.mailbox.droppedStale())
        assertTrue(runtime.mailbox.isEmpty())
    }
}
