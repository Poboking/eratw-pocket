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
 * ASYNC-C 心跳诊断三件套：
 * ① cancel 后存活 job 数量 + 最老 job 年龄；
 * ② mailbox 深度 + 最老条目年龄 + 本帧丢弃计数；
 * ③ stale 累计计数。
 */
class AsyncDiagnosticsTest {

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
    fun `stale 累计与本帧丢弃计数正确`() {
        val diagnostics = AsyncDiagnostics(runtime)
        diagnostics.frameBegin()
        repeat(4) { runtime.mailbox.post(VmCommand { }, generation = 99L) }
        repeat(2) { runtime.mailbox.post(VmCommand { }, generation = 1L) }

        runtime.pumpFrame(budgetMs = 2L, ctx = TestContext(1L))
        diagnostics.frameEnd()

        val snapshot = diagnostics.snapshot()
        assertEquals(4L, snapshot.staleTotal)
        assertEquals(4L, snapshot.mailboxDroppedThisFrame)
        assertEquals(0, snapshot.mailboxDepth)
    }

    @Test
    fun `mailbox 深度与最老条目年龄`() {
        var nowNanos = 1_000_000_000L
        val diagnostics = AsyncDiagnostics(runtime) { nowNanos }

        runtime.mailbox.post(VmCommand { }, generation = 1L)
        diagnostics.noteMailboxPost()
        nowNanos += 1_500_000_000L // 1500ms 后

        val snapshot = diagnostics.snapshot()
        assertEquals(1, snapshot.mailboxDepth)
        assertEquals(1500L, snapshot.oldestMailboxAgeMs)
    }

    @Test
    fun `存活 job 计数与最老 job 年龄`() {
        var nowNanos = 0L
        val diagnostics = AsyncDiagnostics(runtime) { nowNanos }
        val handle = runtime.jobs.submitIo(1L) { Thread.sleep(300) }
        diagnostics.trackJob(handle)

        nowNanos = 1_200L * 1_000_000L // 注入时钟前进 1200ms（job 真实在跑）

        val snapshot = diagnostics.snapshot()
        assertTrue("在跑 job 必须被计数", snapshot.survivingJobs >= 1)
        assertEquals(1200L, snapshot.oldestJobAgeMs)

        runtime.jobs.awaitIdle(2000)
    }

    @Test
    fun `cancelTrackedJobs 只取消尚未开始的排队句柄`() {
        val diagnostics = AsyncDiagnostics(runtime)
        val blocker = runtime.jobs.submitIo(1L) { Thread.sleep(500) }
        Thread.sleep(50)
        val queued = runtime.jobs.submitIo(1L) { }
        diagnostics.trackJob(queued)

        val cancelled = diagnostics.cancelTrackedJobs()

        assertEquals(1, cancelled)
        assertTrue("排队句柄取消后应为 done", queued.isDone)
        blocker.cancel()
    }
}
