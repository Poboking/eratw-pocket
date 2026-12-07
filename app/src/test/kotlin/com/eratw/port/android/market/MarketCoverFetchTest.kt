package com.eratw.port.android.market

import com.eratw.port.android.ModUiImageDecoder
import com.eratw.port.android.ModUiImageFailure
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E1 市场封面真接线的判据（2026-11-30）。
 *
 * 分两层：
 * 1. **纯逻辑**（本类主体）：URL 可取性、有界读取、解码守卫、LRU 缓存——全部 JVM 可测，
 *    取决于 `ModUiImage` 已有的注入缝，不需要 Robolectric，也不碰网络。
 * 2. **接线形状**（[MarketCoverWiringTest]）：`MarketUi` 的封面位必须真的走 `MarketCoverImage`，
 *    且失败支仍回落到占位（`Image` 只在 Ready 分支出现）。
 *
 * 真机上的真实网络取图与 `BitmapFactory` 解码留在 📱（`TODO(verify)`），与 `ModUiImage`
 * 的同一口径——JVM 单测环境没有 Robolectric，`Bitmap` 不可实例化。
 */
class MarketCoverFetchTest {

    // ------------------------------------------------------------------
    // URL 可取性
    // ------------------------------------------------------------------

    @Test
    fun onlyHttpAndHttpsAreFetchable() {
        assertTrue(MarketCoverFetch.isFetchable("http://example.com/a.png"))
        assertTrue(MarketCoverFetch.isFetchable("https://example.com/a.png"))
        assertTrue("大小写不敏感", MarketCoverFetch.isFetchable("HTTPS://EXAMPLE.COM/A.PNG"))
        assertFalse("空串不取", MarketCoverFetch.isFetchable(""))
        assertFalse("空白不取", MarketCoverFetch.isFetchable("   "))
        assertFalse("相对路径不取", MarketCoverFetch.isFetchable("covers/a.png"))
        assertFalse("file:// 不取（FileUriExposed 入口）", MarketCoverFetch.isFetchable("file:///sdcard/a.png"))
        assertFalse("content:// 不取", MarketCoverFetch.isFetchable("content://media/a.png"))
        assertFalse("无 scheme 不取", MarketCoverFetch.isFetchable("example.com/a.png"))
    }

    // ------------------------------------------------------------------
    // 有界读取：超上限立刻停手，不把超大响应整份读进堆
    // ------------------------------------------------------------------

    @Test
    fun readBoundedStopsAtTheCap() {
        val cap = 8
        val exact = MarketCoverFetch.readBounded(ByteArrayInputStream(ByteArray(cap) { 1 }), cap)
        assertEquals("恰好上限必须读全", cap, exact?.size)

        var reads = 0
        val hostile: InputStream = object : InputStream() {
            override fun read(): Int {
                reads++
                return 7
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                reads++
                // 永远「还有更多」：读取方必须自己在上限处停手。
                for (i in off until off + len) b[i] = 7
                return len
            }
        }
        assertNull("超过上限必须返回 null（不读完）", MarketCoverFetch.readBounded(hostile, cap))
        assertTrue("必须在超限后立刻停手，实际读了 $reads 次", reads <= 4)

        assertEquals("空流 = 0 字节（不是 null）", 0, MarketCoverFetch.readBounded(ByteArrayInputStream(ByteArray(0)))!!.size)
    }

    // ------------------------------------------------------------------
    // 解码守卫：与 ModUiImageLoader 逐条同形
    // ------------------------------------------------------------------

    private val pngMagic: ByteArray = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0)

    private fun decoderReturning(value: String?): ModUiImageDecoder<String> =
        ModUiImageDecoder { _, _ -> value }

    @Test
    fun decodeGuardsMatchTheImageLoaderOrder() {
        val ok = decodeCoverBytes(pngMagic, decoderReturning("IMG"))
        assertEquals("合法容器 + 解码成功 ⇒ Ready", "IMG", (ok as MarketCoverDecode.Ready).image)

        assertEquals(
            ModUiImageFailure.MISSING,
            (decodeCoverBytes(null, decoderReturning("IMG")) as MarketCoverDecode.Placeholder).reason,
        )
        assertEquals(
            ModUiImageFailure.EMPTY,
            (decodeCoverBytes(ByteArray(0), decoderReturning("IMG")) as MarketCoverDecode.Placeholder).reason,
        )
        assertEquals(
            ModUiImageFailure.TOO_LARGE,
            (decodeCoverBytes(pngMagic, decoderReturning("IMG"), maxBytes = 4) as MarketCoverDecode.Placeholder).reason,
        )
        assertEquals(
            "非 PNG/JPEG/WebP 魔数必须在解码器之前被挡住",
            ModUiImageFailure.UNSUPPORTED_FORMAT,
            (
                decodeCoverBytes("not an image at all".toByteArray(), decoderReturning("IMG"))
                    as MarketCoverDecode.Placeholder
            ).reason,
        )
        assertEquals(
            "解码器返回 null ⇒ DECODE_FAILED",
            ModUiImageFailure.DECODE_FAILED,
            (decodeCoverBytes(pngMagic, decoderReturning(null)) as MarketCoverDecode.Placeholder).reason,
        )
        val oom = decodeCoverBytes(pngMagic, ModUiImageDecoder<String> { _, _ -> throw OutOfMemoryError("boom") })
        assertEquals(
            "OOM 必须当降级（不许上抛）",
            ModUiImageFailure.OUT_OF_MEMORY,
            (oom as MarketCoverDecode.Placeholder).reason,
        )
        val corrupt = decodeCoverBytes(pngMagic, ModUiImageDecoder<String> { _, _ -> error("bad bytes") })
        assertEquals(
            ModUiImageFailure.DECODE_FAILED,
            (corrupt as MarketCoverDecode.Placeholder).reason,
        )
    }

    // ------------------------------------------------------------------
    // LRU 缓存
    // ------------------------------------------------------------------

    @Test
    fun cacheIsLruAndBounded() {
        val cache = MarketCoverCache<String>(capacity = 2)
        cache.put("a", "A")
        cache.put("b", "B")
        // 访问序 LRU：`get("a")` 之后 a 变成最近使用，b 才是最久未用。
        assertEquals("A", cache.get("a"))
        cache.put("c", "C")
        assertEquals("容量 2 + 访问序 ⇒ 最久未用的 b 被挤掉", null, cache.get("b"))
        assertEquals("刚被读过的 a 必须留下（访问序，不是插入序）", "A", cache.get("a"))
        assertEquals("C", cache.get("c"))
        assertEquals(2, cache.size())
    }

    @Test
    fun cacheRejectsNonPositiveCapacity() {
        var thrown: IllegalArgumentException? = null
        try {
            MarketCoverCache<String>(capacity = 0)
        } catch (error: IllegalArgumentException) {
            thrown = error
        }
        assertTrue("容量 0 必须构造期拒绝", thrown != null)
    }
}

/**
 * E1 接线形状闸：封面位必须真的走取图路径，失败支必须回落到占位。
 *
 * 钉的是「接线没被退回占位框」这件事——单靠 [MarketCoverFetchTest] 测不出调用点被摘掉。
 * 也钉「没引第三方图片库」：E1 的选型理由（dex 增量 0 / 离线可构建）一旦被偷偷改成拉库，
 * 本用例会点名。
 */
class MarketCoverWiringTest {

    private fun sourceOf(relative: String): String {
        val candidates = listOf(File(relative), File("../app/$relative"))
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("找不到 $relative（试了 ${candidates.map { it.path }}）")
    }

    @Test
    fun marketCoverBoxGoesThroughTheRealLoader() {
        val ui = sourceOf("src/main/kotlin/com/eratw/port/android/market/MarketUi.kt")
        assertTrue(
            "封面位必须仍以 MarketCover.decision 判可取性（不许绕过判据直连取图）",
            ui.contains("MarketCover.decision(row.entry.coverUrl)"),
        )
        assertTrue(
            "可取分支必须交给 MarketCoverImage 真取图（不是只写「待加载」）",
            // 钉接线而不是钉排版：调用可以因换行被拆成 `MarketCoverImage(` + 下一行 `url = …`。
            Regex("""MarketCoverImage\(\s*url\s*=\s*decision\.url""").containsMatchIn(ui),
        )
        val loader = sourceOf("src/main/kotlin/com/eratw/port/android/market/MarketCoverImage.kt")
        assertTrue("加载器必须真发 HTTP 请求", loader.contains("HttpURLConnection"))
        assertTrue("加载器必须在 IO 线程取字节", loader.contains("withContext(Dispatchers.IO)"))
        assertTrue(
            "只有 Ready 才允许上 Image",
            loader.contains("val ready = state as? MarketCoverRenderState.Ready"),
        )
        assertTrue(
            "成功支才上 Image（失败/加载中必须走 fallback）",
            // 仍钉「ready 非空才 Image」这个语义，但不钉 `when ->` 的旧写法。
            Regex("""if \(ready != null\) \{\s*Image\(""").containsMatchIn(loader),
        )
    }

    @Test
    fun noThirdPartyImageLibraryIsPulledIn() {
        val gradleFiles = listOf(
            "build.gradle.kts",
            "app/build.gradle.kts",
            "../build.gradle.kts",
            "../app/build.gradle.kts",
        ).mapNotNull { path -> File(path).takeIf { it.isFile } }
        assertTrue("至少要找到 app 的构建脚本", gradleFiles.isNotEmpty())
        gradleFiles.forEach { file ->
            val text = file.readText().lowercase()
            assertFalse(
                "E1 封面选了「零依赖 + 复用 ModUiImage 解码器」路线（体积 0 / 离线可构建）；" +
                    "若真要引图片库，须先改本用例并写明理由：${file.path}",
                text.contains("coil") || text.contains("glide") || text.contains("picasso"),
            )
        }
    }
}
