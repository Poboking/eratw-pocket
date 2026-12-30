package com.eratw.port.platform.async.assets

import com.kotera.port.core.host.async.AsyncCancelledException
import com.kotera.port.core.host.async.SessionCancellationToken
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AndroidBitmapAssetDecoder] 薄绑定 + 取消检查点的纯 JVM 单测（ASYNC-C3 Decoder 拆层）。
 *
 * 编排分支全在 [AssetDecodePipelineTest]；本类只钉薄绑定本身：
 * 1. 已取消 token 在入口检查点立即抛，不碰 [BitmapFactoryPort] 与 UI hop；
 * 2. 未取消时 compute 段通过后确实进入注入的 UI 线程 hop（两步分离），hop 异常经编排层包装。
 *
 * Bitmap 创建 / inBitmap 复用 / Handler hop 本体是真机面（android.jar 桩下 Bitmap 不可实例化、
 * BitmapFactory 恒 null），不在此列。
 */
class AndroidBitmapAssetDecoderCancellationTest {

    private class FakeFactory : BitmapFactoryPort {
        var bounds: ImageBounds? = ImageBounds(200, 150)
        var decodeCalled = false

        override fun readBounds(bytes: ByteArray): ImageBounds? = bounds

        override fun decodeScaled(bytes: ByteArray, sample: Int, reuse: Boolean): PortBitmap? {
            decodeCalled = true
            return PortBitmap(100, 75, "fake-bitmap")
        }
    }

    @Test
    fun `已取消 token 在入口检查点立即抛 不进入读尺寸与UI hop`() {
        val token = SessionCancellationToken().apply { cancel("玩家点击横带取消") }
        var hopCalled = false
        val factory = FakeFactory()

        val decoder = AndroidBitmapAssetDecoder(
            mainThreadHop = MainThreadHop {
                hopCalled = true
                error("取消后不应进入 UI hop")
            },
            tokenProvider = { token },
            factory = factory,
        )

        val ex = assertThrows(AsyncCancelledException::class.java) {
            runBlocking { decoder.decode(byteArrayOf(1, 2, 3)) }
        }
        assertTrue(ex.message!!.contains("玩家点击横带取消"))
        assertTrue("UI hop 不得被调用", !hopCalled)
        assertTrue("尺寸读取不得被调用", !factory.decodeCalled)
    }

    @Test
    fun `未取消时 compute 段后进入 UI 线程 hop 两步分离`() {
        val token = SessionCancellationToken() // 未取消
        var hopCalled = false
        val factory = FakeFactory()
        val decoder = AndroidBitmapAssetDecoder(
            targetWidth = 100,
            targetHeight = 100,
            mainThreadHop = MainThreadHop {
                hopCalled = true
                throw IllegalStateException("HOP_REACHED")
            },
            tokenProvider = { token },
            factory = factory,
        )

        val ex = assertThrows(AssetDecodeException::class.java) {
            runBlocking { decoder.decode(byteArrayOf(1, 2, 3)) }
        }
        assertTrue("hop 异常应被编排层包装为 AssetDecodeException",
            ex.message!!.contains("主线程解码 hop 异常"))
        assertEquals("HOP_REACHED", ex.cause!!.message)
        assertTrue("compute 段通过后必须进入 UI hop", hopCalled)
    }
}
