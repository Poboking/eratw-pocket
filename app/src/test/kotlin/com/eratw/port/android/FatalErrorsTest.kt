package com.eratw.port.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/**
 * 「Error 不许被折成失败面」判据的定向单测。
 *
 * 反向证明锚：`wrapped out of memory is recognised` 把判据退回「只看最外层类型」
 * （`t is VirtualMachineError`）即转红；`rethrowIfFatal rethrows the same instance`
 * 把 `throw t` 换成 `throw RuntimeException(t)` 即转红（崩溃处理器要靠原始实例取场景）。
 */
class FatalErrorsTest {

    @Test
    fun `wrapped out of memory is recognised`() {
        val wrapped = IOException("补丁产物编码失败：Java heap space", OutOfMemoryError("Java heap space"))
        assertTrue(FatalErrors.isResourceExhaustion(wrapped))
        assertTrue(FatalErrors.isResourceExhaustion(OutOfMemoryError()))
        assertTrue("爆栈同属 VirtualMachineError", FatalErrors.isResourceExhaustion(StackOverflowError()))
    }

    @Test
    fun `ordinary failures are not resource exhaustion`() {
        assertFalse(FatalErrors.isResourceExhaustion(IOException("timeout")))
        assertFalse(FatalErrors.isResourceExhaustion(RuntimeException("boom", IllegalStateException("inner"))))
        assertFalse("ThreadDeath 不归这一族", FatalErrors.isResourceExhaustion(ThreadDeath()))
    }

    @Test
    fun `rethrowIfFatal rethrows the same instance`() {
        val oom = OutOfMemoryError("heap")
        val wrapped = IOException("转译层", oom)
        try {
            FatalErrors.rethrowIfFatal(wrapped)
            fail("资源耗尽必须原样抛回")
        } catch (t: Throwable) {
            assertEquals("必须是同一个实例，崩溃处理器才拿得到原始现场", wrapped, t)
        }
    }

    @Test
    fun `rethrowIfFatal lets ordinary failures through`() {
        val plain = IOException("timeout")
        FatalErrors.rethrowIfFatal(plain)
        // 返回即正确：普通异常留在本层折成失败面
        assertFalse(FatalErrors.isResourceExhaustion(plain))
    }

    @Test
    fun `cause walk finds the deepest match`() {
        val root = OutOfMemoryError("root")
        val mid = IllegalStateException("mid", root)
        val top = IOException("top", mid)
        val found = top.findLastCauseOfType<OutOfMemoryError>()
        assertNotNull(found)
        assertEquals("root", found!!.message)
        assertNull(top.findLastCauseOfType<StackOverflowError>())
    }

    @Test
    fun `cause walk finds the outermost match first`() {
        val top = IOException("top", IllegalStateException("mid", OutOfMemoryError("root")))
        assertEquals("top", top.findFirstCauseOfType<IOException>()!!.message)
    }

    @Test
    fun `cause walk is depth bounded`() {
        var node: Throwable = OutOfMemoryError("too deep")
        repeat(20) { node = IOException("layer$it", node) }
        assertNull("超出深度的根因不再下钻（防 initCause 自环）", node.findLastCauseOfType<OutOfMemoryError>())
        assertFalse(FatalErrors.isResourceExhaustion(node))
    }
}
