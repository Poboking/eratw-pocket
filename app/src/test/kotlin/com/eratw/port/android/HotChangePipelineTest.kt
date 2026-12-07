package com.eratw.port.android

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 热变更后台管线（[HotChangePipeline]）的判据：
 * - 装配在后台完成前 poll 为空、完成后返回与提交代号一致的完成件；
 * - [HotChangePipeline.invalidate] 让在飞结果作废；
 * - 多次提交时「最新代号胜出」，旧任务结果被丢弃。
 */
class HotChangePipelineTest {

    /** 等到「无在飞」后取一次完成件（后台完成会把 inFlight 置 false）。 */
    private fun awaitCompleted(pipeline: HotChangePipeline): HotChangePipeline.Completed? {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (!pipeline.hasInFlight()) return pipeline.poll()
            Thread.sleep(5)
        }
        return pipeline.poll()
    }

    @Test
    fun `完成后 poll 返回结果且代号匹配`() {
        val pipeline = HotChangePipeline()
        try {
            val gate = CountDownLatch(1)
            val generation = pipeline.submit { sink ->
                sink("line-1")
                gate.await(5, TimeUnit.SECONDS)
                null
            }
            assertTrue("装配未完成前 poll 必须为空", pipeline.poll() == null)
            assertTrue("提交后应处于在飞状态", pipeline.hasInFlight())
            gate.countDown()
            val done = awaitCompleted(pipeline)
            assertNotNull("完成件应可取到", done)
            assertEquals(generation, done!!.generation)
            assertNull("null 产物 = 盘面已无模块", done.outcome)
            assertNull(done.error)
            assertEquals(listOf("line-1"), done.logLines)
        } finally {
            pipeline.close()
        }
    }

    @Test
    fun `invalidate 作废在飞结果`() {
        val pipeline = HotChangePipeline()
        try {
            val gate = CountDownLatch(1)
            val finished = CountDownLatch(1)
            pipeline.submit {
                gate.await(5, TimeUnit.SECONDS)
                finished.countDown()
                null
            }
            pipeline.invalidate()
            gate.countDown()
            assertTrue("后台应已跑完", finished.await(5, TimeUnit.SECONDS))
            assertNull("作废后完成件不得可读", pipeline.poll())
            assertFalse(pipeline.hasInFlight())
        } finally {
            pipeline.close()
        }
    }

    @Test
    fun `最新提交胜出旧代号`() {
        val pipeline = HotChangePipeline()
        try {
            val firstStarted = CountDownLatch(1)
            val firstGate = CountDownLatch(1)
            pipeline.submit {
                firstStarted.countDown()
                firstGate.await(5, TimeUnit.SECONDS)
                null
            }
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
            val secondGate = CountDownLatch(1)
            val latest = pipeline.submit {
                secondGate.await(5, TimeUnit.SECONDS)
                null
            }
            firstGate.countDown()
            secondGate.countDown()
            val done = awaitCompleted(pipeline)
            assertEquals("只应保留最新一次提交的结果", latest, done?.generation)
        } finally {
            pipeline.close()
        }
    }

    @Test
    fun `close 后提交不抛异常且收成失败完成件`() {
        val pipeline = HotChangePipeline()
        pipeline.close()
        // 关停后的提交必须安全收敛：不抛异常、不留 inFlight、完成件带错误（调用方回退）。
        val generation = pipeline.submit { null }
        assertFalse(pipeline.hasInFlight())
        val done = pipeline.poll()
        assertNotNull(done)
        assertEquals(generation, done!!.generation)
        assertNotNull("关停后的提交应带错误而不是静默挂住", done.error)
    }
}
