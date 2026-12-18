package com.eratw.port.platform.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 生命周期计数面（MEMBUDGET-1 / W1 第二批）。
 *
 * 断的是「事件记没记对」，不涉及 Android：本类纯 Kotlin，`:platform` 的 JVM 单测直接进。
 */
class LifecycleCountersTest {

    /** 同键第二次解码才计「重复解」：这正回答「重复加载同一文件是否重复分配」。 */
    @Test
    fun `重复解码按键去重计数`() {
        val c = LifecycleCounters()
        c.onDecode("立绘/白玉楼_01")
        c.onDecode("立绘/白玉楼_01")
        c.onDecode("立绘/白玉楼_02")
        val s = c.snapshot()
        assertEquals(3L, s.decodeAttempts)
        assertEquals("只有第二次同名算重复", 1L, s.repeatDecodes)
        assertEquals(2, s.trackedKeys)
    }

    /** 逐出、回收、跳过三列各走各的，不互相稀释。 */
    @Test
    fun `逐出与回收分别记`() {
        val c = LifecycleCounters()
        c.onSheetEvict()
        c.onSheetEvict()
        c.onDemotedEvict()
        c.onRecycle(alreadyRecycled = false)
        c.onRecycle(alreadyRecycled = true)
        val s = c.snapshot()
        assertEquals(2L, s.sheetEvictions)
        assertEquals(1L, s.demotedEvictions)
        assertEquals(1L, s.recycles)
        assertEquals(1L, s.recycleSkipped)
    }

    /** 跨表双持单独一列：它是「同资源两份 native 位图」的唯一证据。 */
    @Test
    fun `跨表双持单独计数`() {
        val c = LifecycleCounters()
        c.onCrossTableHold()
        assertEquals(1L, c.snapshot().crossTableHolds)
        assertEquals("双持不是解码事件", 0L, c.snapshot().decodeAttempts)
    }

    /** 键集封顶：玩十几个小时也不许无界增长。 */
    @Test
    fun `键集封顶后剔最旧`() {
        val c = LifecycleCounters(keyMemory = 3)
        repeat(5) { i -> c.onDecode("res-$i") }
        val s = c.snapshot()
        assertEquals("超出上限必须剔旧", 3, s.trackedKeys)
        assertEquals("计数不因剔旧而丢", 5L, s.decodeAttempts)
        // 被剔掉的 res-0 再解一次，已不在键集里 ⇒ **不**算重复（这就是「有限记忆」的代价，写清楚）。
        c.onDecode("res-0")
        assertEquals("键被剔旧后不再算重复（有限记忆的已知代价）", 0L, c.snapshot().repeatDecodes)
    }

    /** 非法上限当场拒绝（构造期），不许静默跑成零记忆。 */
    @Test
    fun `非法上限在构造期就炸`() {
        var threw = false
        runCatching { LifecycleCounters(keyMemory = 0) }.onFailure { threw = true }
        assertTrue("keyMemory=0 必须拒绝", threw)
    }

    /** 诊断行把六列都带上，待回收张数由调用方传入（队列在本类之外）。 */
    @Test
    fun `诊断行包含全部列`() {
        val c = LifecycleCounters()
        c.onDecode("a")
        c.onDecode("a")
        c.onSheetEvict()
        c.onRecycle(alreadyRecycled = false)
        c.onCrossTableHold()
        val line = c.describe(pendingRecycle = 2)
        assertTrue(line, line.contains("dec=2"))
        assertTrue(line, line.contains("rep=1"))
        assertTrue(line, line.contains("evict=1+0"))
        assertTrue(line, line.contains("rec=1/0"))
        assertTrue(line, line.contains("xhold=1"))
        assertTrue(line, line.contains("pend=2"))
    }
}
