package com.eratw.port.android.hybrid

import com.kotera.port.core.host.NativeUiRequest
import com.kotera.port.core.host.NativeUiResult
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [NativeUiGate] 的并发语义单测。
 *
 * 用例都走**真线程 + 真 Condition 等待**，不替身、不 sleep 定胜负：能证明的就是 VM 线程
 * 在闸上阻塞、UI 线程回投把它放出来，以及各条放弃路径（超时 / 关态 / 关闸 / 重入）的
 * 返回码与「在途状态是否留痕」。
 */
class NativeUiGateTest {
    private val request = NativeUiRequest(packageId = "ere", screenId = "ECHO", intArg = 7L)

    @Test
    fun `关态直接返回 NOT_ENABLED 且不留 pending`() {
        val gate = NativeUiGate()
        val result = gate.await(request, 5_000L)
        assertEquals(NativeUiResult.NOT_ENABLED, result.code)
        assertFalse("关态没真等，不许报 waited", result.waited)
        assertNull(gate.pending.value)
        assertFalse(gate.isBusy())
    }

    @Test
    fun `在途请求阻塞到 UI 回投 OK 并带回 intArg`() {
        val gate = NativeUiGate()
        gate.setEnabled(true)
        val slot = AtomicReference<NativeUiResult?>(null)
        val worker = Thread { slot.set(gate.await(request, 5_000L)) }
        worker.isDaemon = true
        worker.start()
        assertTrue("VM 线程应当停在闸上", awaitBusy(gate))
        assertEquals("ECHO", gate.pending.value?.screenId)
        assertEquals(7L, gate.pending.value?.intArg)
        assertTrue(gate.complete(NativeUiResult(NativeUiResult.OK, 7L)))
        worker.join(5_000L)
        assertFalse(worker.isAlive)
        val done = slot.get()
        assertNotNull(done)
        assertEquals(NativeUiResult.OK, done?.code)
        assertEquals(7L, done?.intValue)
        assertTrue("真阻塞到 UI 回投，waited 必须为 true", done?.waited == true)
        assertNull("回投之后不该再留着请求", gate.pending.value)
        assertFalse(gate.isBusy())
    }

    @Test
    fun `超时 50ms 返回 TIMEOUT 并清掉在途状态`() {
        val gate = NativeUiGate()
        gate.setEnabled(true)
        val started = System.nanoTime()
        val result = gate.await(request, 50L)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertEquals(NativeUiResult.TIMEOUT, result.code)
        assertTrue("超时也真等过，waited 必须为 true", result.waited)
        assertTrue("超时应当真的等过一段，而不是立刻返回：实测 " + elapsedMs + "ms", elapsedMs >= 40L)
        assertNull(gate.pending.value)
        assertFalse(gate.isBusy())
        assertFalse("超时后的晚到回投不许命中", gate.complete(NativeUiResult(NativeUiResult.OK)))
    }

    @Test
    fun `重入请求返回 BUSY 且不顶掉在途那一笔`() {
        val gate = NativeUiGate()
        gate.setEnabled(true)
        val slot = AtomicReference<NativeUiResult?>(null)
        val worker = Thread { slot.set(gate.await(request, 5_000L)) }
        worker.isDaemon = true
        worker.start()
        assertTrue(awaitBusy(gate))

        val second = NativeUiRequest(packageId = "ere", screenId = "OTHER", intArg = 99L)
        val rejected = gate.await(second, 5_000L)
        assertEquals(NativeUiResult.BUSY, rejected.code)
        assertFalse("重入立刻拒绝，没真等", rejected.waited)
        assertEquals("在途那一笔必须原样保留", "ECHO", gate.pending.value?.screenId)

        assertTrue(gate.complete(NativeUiResult(NativeUiResult.OK, 1L)))
        worker.join(5_000L)
        assertEquals(NativeUiResult.OK, slot.get()?.code)
        assertEquals(1L, slot.get()?.intValue)
    }

    @Test
    fun `close 唤醒等待者返回 CLOSED 且之后立即 CLOSED`() {
        val gate = NativeUiGate()
        gate.setEnabled(true)
        val slot = AtomicReference<NativeUiResult?>(null)
        val worker = Thread { slot.set(gate.await(request, 5_000L)) }
        worker.isDaemon = true
        worker.start()
        assertTrue(awaitBusy(gate))
        gate.close()
        worker.join(5_000L)
        assertFalse(worker.isAlive)
        assertEquals(NativeUiResult.CLOSED, slot.get()?.code)
        assertTrue("被 close 唤醒的那笔真等过", slot.get()?.waited == true)
        assertNull(gate.pending.value)

        val afterClose = gate.await(request, 5_000L)
        assertEquals(NativeUiResult.CLOSED, afterClose.code)
        assertFalse("close 之后立刻返回，不算等待", afterClose.waited)
    }

    @Test
    fun `setEnabled(false) 唤醒等待者返回 NOT_ENABLED 并撤下 pending`() {
        val gate = NativeUiGate()
        gate.setEnabled(true)
        val slot = AtomicReference<NativeUiResult?>(null)
        val worker = Thread { slot.set(gate.await(request, 5_000L)) }
        worker.isDaemon = true
        worker.start()
        assertTrue(awaitBusy(gate))
        gate.setEnabled(false)
        worker.join(5_000L)
        assertFalse(worker.isAlive)
        assertEquals(NativeUiResult.NOT_ENABLED, slot.get()?.code)
        assertTrue("被关闸唤醒的那笔真等过", slot.get()?.waited == true)
        assertNull(gate.pending.value)
        assertFalse(gate.isBusy())
    }

    @Test
    fun `没有在途请求时 complete 返回 false`() {
        val gate = NativeUiGate()
        assertFalse(gate.complete(NativeUiResult(NativeUiResult.OK)))
        gate.setEnabled(true)
        assertFalse(gate.complete(NativeUiResult(NativeUiResult.FAILED)))
        assertNull(gate.pending.value)
    }

    @Test
    fun `注入时钟可直接把等待判超时`() {
        var tick = 0L
        val gate = NativeUiGate(timeoutMs = 50L, clockMs = { tick += 100L; tick })
        gate.setEnabled(true)
        val started = System.nanoTime()
        val result = gate.await(request, 50L)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertEquals(NativeUiResult.TIMEOUT, result.code)
        assertTrue("应当靠注入时钟判死，而不是真等 50ms：实测 " + elapsedMs + "ms", elapsedMs < 40L)
    }

    @Test
    fun `resolve 只认已登记屏幕`() {
        assertNotNull(NativeUiScreens.resolve("ECHO"))
        assertNull(NativeUiScreens.resolve("NOPE"))
        assertNull(NativeUiScreens.resolve(""))
    }

    @Test
    fun `ECHO 屏确认回 OK 加 intArg 取消回 FAILED`() {
        val echo = NativeUiScreens.resolve("ECHO")
        assertNotNull(echo)
        val confirmed = echo!!.confirm(NativeUiRequest("ere", "ECHO", 7L))
        assertEquals(NativeUiResult.OK, confirmed.code)
        assertEquals(7L, confirmed.intValue)
        val cancelled = echo.cancel(NativeUiRequest("ere", "ECHO", 7L))
        assertEquals(NativeUiResult.FAILED, cancelled.code)
    }

    private fun awaitBusy(gate: NativeUiGate, timeoutMs: Long = 5_000L): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (gate.isBusy()) return true
            Thread.sleep(2L)
        }
        return gate.isBusy()
    }
}
