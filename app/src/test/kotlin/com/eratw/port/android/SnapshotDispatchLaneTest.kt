package com.eratw.port.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 真机报告 2026-12-27-141522 的根修钉（`onTrimMemory → RunWatch.forceSample → snapshot →
 * PssSampler.sample → Debug.getMemoryInfo` 把主线程卡了 1894ms）。
 *
 * [SnapshotDispatchLane] 是 `forceSample` 投递快照的载体：这里钉住「任务不在调用线程跑、
 * 单线程有序、任务抛异常不毒死车道、线程是 daemon」四条，缺一条主线程就可能在内存压力下
 * 再次代 `Debug.getMemoryInfo` 的 binder 等秒级。
 */
class SnapshotDispatchLaneTest {

    @Test
    fun submitRunsTaskOffCallerThreadOnDaemonLane() {
        val lane = SnapshotDispatchLane()
        val done = CountDownLatch(1)
        val runner = AtomicReference<Thread>()
        assertTrue(lane.submit {
            runner.set(Thread.currentThread())
            done.countDown()
        })
        assertTrue("任务 5s 内未执行", done.await(5, TimeUnit.SECONDS))
        val thread = runner.get()
        assertNotEquals("快照任务跑在调用线程上", Thread.currentThread(), thread)
        assertEquals("eratw-mem-snapshot", thread.name)
        assertTrue("车道线程必须是 daemon（不许拖住进程退出）", thread.isDaemon)
    }

    @Test
    fun submitReturnsWithoutWaitingForRunningTaskAndKeepsOrder() {
        val lane = SnapshotDispatchLane()
        val gate = CountDownLatch(1)
        val started = CountDownLatch(1)
        val secondRan = CountDownLatch(1)
        val order = mutableListOf<Int>()

        assertTrue(lane.submit {
            order.add(1)
            started.countDown()
            // 挡住车道：submit 若在调用线程等任务结束，这一步就回不来。
            gate.await(5, TimeUnit.SECONDS)
        })
        assertTrue("首任务 5s 内未开始", started.await(5, TimeUnit.SECONDS))
        assertTrue(lane.submit {
            order.add(2)
            secondRan.countDown()
        })
        assertFalse("第二任务越过被挡住的首任务执行了", secondRan.await(200, TimeUnit.MILLISECONDS))
        gate.countDown()
        assertTrue("第二任务 5s 内未执行", secondRan.await(5, TimeUnit.SECONDS))
        // 第二条跑完时第一条必然已完成（同车道串行）；等 order 长度稳定到 2。
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (order.size < 2 && System.nanoTime() < deadline) Thread.sleep(5)
        assertEquals(listOf(1, 2), order)
    }

    @Test
    fun failingTaskDoesNotPoisonLane() {
        val lane = SnapshotDispatchLane()
        assertTrue(lane.submit { error("模拟采样/写盘失败") })
        val done = CountDownLatch(1)
        assertTrue(lane.submit { done.countDown() })
        assertTrue("抛异常后的下一任务没跑起来（车道被毒死）", done.await(5, TimeUnit.SECONDS))
    }
}
