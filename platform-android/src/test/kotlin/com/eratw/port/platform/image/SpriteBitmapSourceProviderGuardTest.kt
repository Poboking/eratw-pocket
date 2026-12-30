package com.eratw.port.platform.image

import android.graphics.Bitmap
import com.kotera.port.core.host.RuntimeAux
import com.eratw.port.platform.async.assets.SceneImageProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * ASYNC-P2 旁路守卫：[SpriteBitmapSource] 注入 [SceneImageProvider] 后，按名取图必须
 * 全部走 provider，legacy 直解计数 [SpriteBitmapSource.legacyDecodeCount] 恒为 0。
 *
 * 纯 JVM 口径（`unitTests.isReturnDefaultValues = true`）：provider 是假实现，不碰像素；
 * `frameOf` 在 provider 非 null 时先问 provider，未就绪返回 null（与既有「帧拿不到」同口径），
 * 不得再进 `requestFileDecode` / `decodeFileResource`。另含一条缺省对照：provider==null 时
 * legacy 支确实会自增计数，证明守卫读数不是恒 0 的死指标。
 */
class SpriteBitmapSourceProviderGuardTest {

    private val sources = ArrayList<SpriteBitmapSource>()
    private val roots = ArrayList<File>()

    @After
    fun tearDown() {
        for (s in sources) runCatching { s.close() }
        for (r in roots) runCatching { r.deleteRecursively() }
    }

    private class FakeProvider : SceneImageProvider<Bitmap> {
        val bitmapCalls = AtomicInteger(0)
        val requestCalls = AtomicInteger(0)
        override fun bitmap(resource: String): Bitmap? {
            bitmapCalls.incrementAndGet()
            return null
        }
        override fun request(resource: String) {
            requestCalls.incrementAndGet()
        }
    }

    private fun newSource(provider: SceneImageProvider<Bitmap>?): SpriteBitmapSource {
        val root = File(System.getProperty("java.io.tmpdir"), "eratw-p2-guard-${System.nanoTime()}")
        root.mkdirs()
        roots.add(root)
        val src = if (provider != null) {
            SpriteBitmapSource(RuntimeAux(), GameImageFiles(root), imageProvider = provider)
        } else {
            SpriteBitmapSource(RuntimeAux(), GameImageFiles(root))
        }
        sources.add(src)
        return src
    }

    @Test
    fun `provider 注入后连续取图 legacy 直解计数恒零 且每次都问 provider`() {
        val provider = FakeProvider()
        val src = newSource(provider)

        val n = 5
        repeat(n) { i ->
            val frame = src.frameOf("guard-res-$i")
            assertNull("provider 未就绪时这帧没有像素（同既有缺图口径）", frame)
        }
        assertEquals("每次 frameOf 都必须先问 provider", n, provider.bitmapCalls.get())
        assertEquals("生产注入 provider 后不得触发任何 legacy 按名直解", 0L, src.legacyDecodeCount())

        // 预取同样收口到 provider.request，不排本类解码槽。
        src.prefetchAsync("guard-prefetch")
        assertEquals(1, provider.requestCalls.get())
        assertEquals(0L, src.legacyDecodeCount())
    }

    @Test
    fun `provider 缺省时 legacy 直解支计数会增长 证明守卫读数有效`() {
        val src = newSource(null)
        src.frameOf("legacy-missing-resource")

        val deadline = System.nanoTime() + 5_000_000_000L
        while (src.legacyDecodeCount() == 0L && System.nanoTime() < deadline) {
            Thread.sleep(5)
        }
        assertTrue(
            "provider==null 的既有直解支应进入 decodeFileResource 并自增计数（对照用例）",
            src.legacyDecodeCount() >= 1L,
        )
    }
}
