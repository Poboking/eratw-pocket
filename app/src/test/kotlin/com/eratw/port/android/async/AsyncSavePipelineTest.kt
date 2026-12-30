package com.eratw.port.android.async

import com.kotera.port.core.async.EngineAsyncRuntime
import com.kotera.port.core.async.JobSystem
import com.kotera.port.core.async.SystemEngineClock
import com.kotera.port.core.async.VmMailbox
import com.kotera.port.core.host.NoopConsoleSink
import com.kotera.port.core.host.async.VmApplyContext
import com.kotera.port.core.vars.VariableStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * ASYNC-C 异步存档验收：
 * - quiesce=false 时**坚决不落盘**、不调用 snapshot、回调 QuiesceRejected；
 * - 成功路径 tmp+fsync+rename+bak，完成回调经邮箱命令在 VM 线程应用；
 * - snapshot 失败时不提交 IO、原档不动。
 */
class AsyncSavePipelineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // quiesce 的截止闸以 clock 为轴（ASYNC-C 单调截止闸），这里必须用真实时钟；
    // VirtualClock 不会自行前进，宽限期永远走不到截止 ⇒ 拒绝用例会退化成等待任务跑完。
    private val runtime = EngineAsyncRuntime(
        clock = SystemEngineClock(),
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

    private fun pumpMailbox(generation: Long = 1L): Int =
        runtime.pumpFrame(budgetMs = 2L, ctx = TestContext(generation))

    @Test
    fun `quiesce false 时不落盘不 snapshot 且回调拒绝`() {
        // 占住 io 单线程制造在飞任务，使 quiesce 的 awaitIdle(grace) 超时返回 false。
        val blocker = runtime.jobs.submitIo(1L) { Thread.sleep(800) }
        Thread.sleep(50)
        val target = File(tempFolder.root, "save.sav")
        var snapshotCalled = false
        val outcomes = mutableListOf<AsyncSaveOutcome>()
        val pipeline = AsyncSavePipeline(
            runtime = runtime,
            generationProvider = { 1L },
            diagnostics = null,
            quiesceGraceMs = 50L,
        )

        val immediate = pipeline.requestSave(
            target = target,
            snapshot = { snapshotCalled = true; byteArrayOf(1, 2, 3) },
            onDone = { outcomes.add(it) },
        )

        assertTrue("立即结局必须是 QuiesceRejected", immediate is AsyncSaveOutcome.QuiesceRejected)
        assertFalse("quiesce 失败坚决不落盘", target.exists())
        assertFalse("quiesce 失败不得执行 snapshot", snapshotCalled)
        assertTrue("回调必须收到 QuiesceRejected", outcomes.single() is AsyncSaveOutcome.QuiesceRejected)
        blocker.cancel()
    }

    @Test
    fun `成功存档原子落盘且第二次写把旧版转 bak 并经邮箱回调`() {
        val target = File(tempFolder.root, "save.sav")
        val pipeline = AsyncSavePipeline(runtime, generationProvider = { 1L })

        val firstDone = mutableListOf<AsyncSaveOutcome>()
        val first = pipeline.requestSave(target, snapshot = { "v1".toByteArray() }) { firstDone.add(it) }
        assertEquals(AsyncSaveOutcome.Dispatched, first)
        assertTrue(runtime.jobs.awaitIdle(2000))
        pumpMailbox(1L)

        assertTrue(target.isFile)
        assertArrayEquals("v1".toByteArray(), target.readBytes())
        val firstOutcome = firstDone.single()
        assertTrue(firstOutcome is AsyncSaveOutcome.Success)
        assertEquals(null, (firstOutcome as AsyncSaveOutcome.Success).backup)

        // 第二次覆盖写：旧版转 .bak，正式档是新字节。
        val secondDone = mutableListOf<AsyncSaveOutcome>()
        val second = pipeline.requestSave(target, snapshot = { "v2-longer-bytes".toByteArray() }) {
            secondDone.add(it)
        }
        assertEquals(AsyncSaveOutcome.Dispatched, second)
        assertTrue(runtime.jobs.awaitIdle(2000))
        pumpMailbox(1L)

        assertArrayEquals("v2-longer-bytes".toByteArray(), target.readBytes())
        val backup = File(tempFolder.root, "save.sav.bak")
        assertTrue("上一版必须转成 .bak", backup.isFile)
        assertArrayEquals("v1".toByteArray(), backup.readBytes())
        val secondOutcome = secondDone.single()
        assertTrue(secondOutcome is AsyncSaveOutcome.Success)
        assertEquals(backup, (secondOutcome as AsyncSaveOutcome.Success).backup)
    }

    @Test
    fun `snapshot 抛异常时不提交 IO 且原档保持不动`() {
        val target = File(tempFolder.root, "save.sav")
        target.writeBytes("old-version".toByteArray())
        val pipeline = AsyncSavePipeline(runtime, generationProvider = { 1L })
        val done = mutableListOf<AsyncSaveOutcome>()

        val immediate = pipeline.requestSave(
            target = target,
            snapshot = { throw IllegalStateException("snapshot boom") },
            onDone = { done.add(it) },
        )

        assertTrue(immediate is AsyncSaveOutcome.SnapshotFailed)
        assertArrayEquals("old-version".toByteArray(), target.readBytes())
        assertTrue(done.single() is AsyncSaveOutcome.SnapshotFailed)
        assertFalse(File(tempFolder.root, "save.sav.tmp").exists())
    }
}
