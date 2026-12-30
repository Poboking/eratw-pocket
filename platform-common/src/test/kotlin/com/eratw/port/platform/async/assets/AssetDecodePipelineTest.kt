package com.eratw.port.platform.async.assets

import com.kotera.port.core.host.async.AsyncCancelledException
import com.kotera.port.core.host.async.CancellationToken
import com.kotera.port.core.host.async.SessionCancellationToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AssetDecodePipeline] 纯 JVM 编排单测（ASYNC-C3 Decoder 拆层）。
 *
 * 用假 [BitmapFactoryPort] + 同步 [MainThreadHop] + `String` 产物（[AssetDecodePipeline]
 * 泛型 B=String）覆盖原 Android 解码器里全部可在 JVM 复现的分支：
 * 成功采样透传 / 复用判定 / 尺寸失配重建 / bounds null / decode null / decode 抛异常 /
 * hop 抛异常 / 三个检查点取消。Android 框架自身行为（真实像素、Handler 时序）不在此列。
 */
class AssetDecodePipelineTest {

    private class DecodeCall(val sample: Int, val reuse: Boolean)

    private class FakeFactory : BitmapFactoryPort {
        val boundsCalls = mutableListOf<ByteArray>()
        val decodeCalls = mutableListOf<DecodeCall>()
        var bounds: ImageBounds? = ImageBounds(200, 150)
        var boundsProvider: (() -> ImageBounds?)? = null
        var decodeThrow: Throwable? = null
        var resultProvider: ((sample: Int, reuse: Boolean) -> PortBitmap?)? = null

        override fun readBounds(bytes: ByteArray): ImageBounds? {
            boundsCalls += bytes
            return boundsProvider?.invoke() ?: bounds
        }

        override fun decodeScaled(bytes: ByteArray, sample: Int, reuse: Boolean): PortBitmap? {
            decodeCalls += DecodeCall(sample, reuse)
            decodeThrow?.let { throw it }
            val provider = resultProvider
            if (provider != null) return provider(sample, reuse)
            val b = bounds ?: error("bounds 未设置")
            return PortBitmap(b.width / sample, b.height / sample, "handle-$sample-$reuse")
        }
    }

    private fun pipeline(
        factory: BitmapFactoryPort,
        hop: MainThreadHop = MainThreadHop { it() },
        tokenProvider: (() -> CancellationToken?)? = null,
        targetWidth: Int = 100,
        targetHeight: Int = 75,
    ): AssetDecodePipeline<String> = AssetDecodePipeline(
        targetWidth = targetWidth,
        targetHeight = targetHeight,
        hop = hop,
        tokenProvider = tokenProvider,
        factory = factory,
        mapResult = { "mapped:${it.width}x${it.height}:${it.handle}" },
    )

    private val bytes = byteArrayOf(1, 2, 3)

    @Test
    fun `成功路径 采样值透传 首次不复用 产物经 map 输出`() {
        val factory = FakeFactory()

        val out = pipeline(factory).decode(bytes)

        assertEquals(1, factory.decodeCalls.size)
        assertEquals("采样率 200x150→100x75 应为 2", 2, factory.decodeCalls[0].sample)
        assertFalse("首次解码无复用位图", factory.decodeCalls[0].reuse)
        assertEquals("mapped:100x75:handle-2-false", out)
        assertEquals(1, factory.boundsCalls.size)
    }

    @Test
    fun `同尺寸第二次解码 复用判定为 true`() {
        val factory = FakeFactory()
        val p = pipeline(factory)

        p.decode(bytes)
        p.decode(bytes)

        assertEquals(listOf(false, true), factory.decodeCalls.map { it.reuse })
        assertEquals(listOf(2, 2), factory.decodeCalls.map { it.sample })
    }

    @Test
    fun `复用尺寸失配 置空重建 本次不复用 下次匹配再复用`() {
        val factory = FakeFactory()
        // 第一次返回与采样后尺寸（100x75）不符的位图，编排层记下 999x999。
        factory.resultProvider = { _, _ -> PortBitmap(999, 999, "wrong") }
        val p = pipeline(factory)

        p.decode(bytes) // 首次 reuse=false，存 999x999
        factory.resultProvider = null
        p.decode(bytes) // 与 999 失配 → reuse=false 并清空，存 100x75
        p.decode(bytes) // 尺寸匹配 → reuse=true

        assertEquals(listOf(false, false, true), factory.decodeCalls.map { it.reuse })
    }

    @Test
    fun `bounds 为 null 抛 AssetDecodeException 不进 hop 不调 decode`() {
        val factory = FakeFactory().apply { bounds = null }
        var hopCalled = false
        val p = pipeline(factory, hop = MainThreadHop { hopCalled = true; it() })

        val ex = assertThrows(AssetDecodeException::class.java) { p.decode(bytes) }
        assertTrue(ex.message!!.contains("无法读取图片尺寸"))
        assertTrue(factory.decodeCalls.isEmpty())
        assertFalse(hopCalled)
    }

    @Test
    fun `decodeScaled 返回 null 抛异常并清空复用 下一次不复用`() {
        val factory = FakeFactory()
        val p = pipeline(factory)
        p.decode(bytes) // 成功，reusable=100x75

        factory.resultProvider = { _, _ -> null }
        assertThrows(AssetDecodeException::class.java) { p.decode(bytes) } // 本次尝试 reuse=true 后失败清空

        factory.resultProvider = null
        p.decode(bytes) // 失败清空后 reuse=false

        assertEquals(listOf(false, true, false), factory.decodeCalls.map { it.reuse })
    }

    @Test
    fun `decodeScaled 抛异常包装为 AssetDecodeException 带 cause 并清空复用`() {
        val factory = FakeFactory()
        val p = pipeline(factory)
        p.decode(bytes)

        factory.decodeThrow = RuntimeException("DECODE_BOOM")
        val ex = assertThrows(AssetDecodeException::class.java) { p.decode(bytes) }
        assertTrue(ex.message!!.contains("BitmapFactory 解码异常"))
        assertTrue(ex.cause is RuntimeException)
        assertEquals("DECODE_BOOM", ex.cause!!.message)

        factory.decodeThrow = null
        p.decode(bytes) // 失败清空后下一次不复用

        assertEquals(listOf(false, true, false), factory.decodeCalls.map { it.reuse })
    }

    @Test
    fun `hop 自身抛异常包装为 AssetDecodeException`() {
        val factory = FakeFactory()
        val p = pipeline(factory, hop = MainThreadHop { throw IllegalStateException("HOP_BOOM") })

        val ex = assertThrows(AssetDecodeException::class.java) { p.decode(bytes) }
        assertTrue(ex.message!!.contains("主线程解码 hop 异常"))
        assertEquals("HOP_BOOM", ex.cause!!.message)
        assertTrue(factory.decodeCalls.isEmpty())
    }

    @Test
    fun `入口即取消 不读尺寸不进 hop`() {
        val token = SessionCancellationToken().apply { cancel("入口取消") }
        val factory = FakeFactory().apply { boundsProvider = { error("取消后不应读尺寸") } }
        var hopCalled = false
        val p = pipeline(
            factory,
            hop = MainThreadHop { hopCalled = true; it() },
            tokenProvider = { token },
        )

        val ex = assertThrows(AsyncCancelledException::class.java) { p.decode(bytes) }
        assertEquals("入口取消", ex.reason)
        assertTrue(factory.boundsCalls.isEmpty())
        assertFalse(hopCalled)
    }

    @Test
    fun `读尺寸后取消 不进 hop 不调 decode`() {
        val token = SessionCancellationToken()
        val factory = FakeFactory().apply {
            boundsProvider = { token.cancel("读尺寸后取消"); ImageBounds(200, 150) }
        }
        var hopCalled = false
        val p = pipeline(
            factory,
            hop = MainThreadHop { hopCalled = true; it() },
            tokenProvider = { token },
        )

        assertThrows(AsyncCancelledException::class.java) { p.decode(bytes) }
        assertTrue(factory.decodeCalls.isEmpty())
        assertFalse(hopCalled)
    }

    @Test
    fun `hop 内取消 不调 decodeScaled`() {
        val token = SessionCancellationToken()
        val factory = FakeFactory()
        val hop = MainThreadHop { block ->
            token.cancel("hop 内取消")
            block()
        }
        val p = pipeline(factory, hop = hop, tokenProvider = { token })

        assertThrows(AsyncCancelledException::class.java) { p.decode(bytes) }
        assertTrue(factory.decodeCalls.isEmpty())
    }
}
