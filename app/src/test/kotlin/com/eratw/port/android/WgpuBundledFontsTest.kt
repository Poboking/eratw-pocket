package com.eratw.port.android

import com.eratw.port.android.render.WgpuBundledFonts
import com.kotera.port.render.wgpu.WgpuNativePort
import com.kotera.port.render.wgpu.WgpuRenderer
import com.kotera.port.render.wgpu.WgpuSurface
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 随包字体注册的定向单测（CONTRACT-CONVERGE-S4 §9 裁决 3 / P4-6 前置）。
 *
 * 钉四件事：
 * 1. **注册表本身**与桌面 `registerBundledFonts` 逐项同源（家族名 + assets 路径 + 顺序）；
 * 2. 注册**发生在 attach 之后**（原生句柄就绪才有 font_id），且顺序 = 登记表顺序
 *    （`Saitamaar` 首位 ⇒ 原生 `default_font`）；
 * 3. 三条失败路径都能拿到**人读原因**而不是静默 0：会话未就绪 / assets 缺失 / 字节过小（LFS 指针）；
 * 4. 三款字体真在 APK assets 里、且是**真实字体**而不是 LFS 指针文本（像素级判据只能真机给，
 *    但「文件在不在、像不像字体」在 JVM 上就能判死 —— 这正是历史踩过的坑）。
 *
 * 渲染器用**可注入的假端口**（`WgpuRenderer(port = …)` 本就是这个形状），因此不需要真机、
 * 不需要 `AssetManager`、不碰 `.so`：注册语义是纯 Kotlin 的一层。
 */
class WgpuBundledFontsTest {

    /**
     * 空日志口：JVM 上 `android.util.Log` 是 not-mocked 桩（调用即抛），所以日志改为注入。
     * 这里刻意**不**断言日志内容 —— 人读原因一律经 `WgpuFontReport.failure` 断言，
     * 日志只是它的一次转写，别让测试同时钉两份文案。
     */
    private val noLog: (Boolean, String) -> Unit = { _, _ -> }

    // ---- 注册表：与桌面逐项同源 ---------------------------------------------

    @Test
    fun `登记表与旧渲染层九族与路径一致且Sarasa在首位`() {
        val entries = WgpuBundledFonts.ENTRIES

        assertEquals(
            listOf(
                "Sarasa Mono SC", "Unifont", "Eratw WenKai Mono", "Maple Mono CN",
                "Eratw Xiaolai Mono", "Saitamaar", "MisakiGothic", "Fusion Pixel 12px", "Ark Pixel 12px",
            ),
            entries.map { it.family },
        )
        assertEquals(
            listOf(
                "fonts/sarasa-mono-sc-subset.ttf",
                "fonts/unifont-subset.ttf",
                "fonts/lxgw-wenkai-mono-subset.ttf",
                "fonts/maple-mono-cn-subset.ttf",
                "fonts/xiaolai-mono-subset.ttf",
                "fonts/saitamaar-subset.ttf",
                "fonts/misaki-gothic.ttf",
                "fonts/fusion-pixel-12px-subset.ttf",
                "fonts/ark-pixel-12px-subset.ttf",
            ),
            entries.map { it.asset },
        )
    }

    // ---- 成功路径：顺序 / 家族名 / 字节 --------------------------------------

    @Test
    fun `attach之后按登记顺序注册九款字体且字节原样进端口`() {
        val port = FakeWgpuPort()
        val renderer = WgpuRenderer(64, 64, port)
        renderer.attach(FakeSurface)
        val bytes = ByteArray(200_000) { (it % 251).toByte() }

        val report = WgpuBundledFonts.register(renderer, read = { bytes }, log = noLog)

        assertTrue(report.ok)
        assertEquals(WgpuBundledFonts.ENTRIES.size, report.registered)
        assertEquals(
            WgpuBundledFonts.ENTRIES.map { it.family },
            port.fontFamilies,
        )
        assertEquals(List(WgpuBundledFonts.ENTRIES.size) { 200_000 }, port.fontSizes)
        // 顺序证据：create 必须排在第一条 registerFont 之前（否则 font_id 恒 -1）。
        assertTrue(port.calls.indexOf("create") < port.calls.indexOf("registerFont:Sarasa Mono SC"))
        // font_id 原样回到报告里（诊断读数要它）。
        assertEquals(WgpuBundledFonts.ENTRIES.indices.toList(), report.entries.map { it.fontId })
    }

    @Test
    fun `Surface重建后重新注册拿到新的font_id`() {
        val port = FakeWgpuPort()
        val renderer = WgpuRenderer(64, 64, port)
        val bytes = ByteArray(200_000)

        renderer.attach(FakeSurface)
        val first = WgpuBundledFonts.register(renderer, read = { bytes }, log = noLog)
        // 切后台再回前台 = detach + 新 attach（新原生会话，字体映射不跟过来）。
        renderer.detach()
        renderer.attach(FakeSurface)
        val second = WgpuBundledFonts.register(renderer, read = { bytes }, log = noLog)

        assertTrue(first.ok)
        assertTrue(second.ok)
        assertEquals(WgpuBundledFonts.ENTRIES.size * 2, port.calls.count { it.startsWith("registerFont:") })
    }

    // ---- 失败路径：都要有人读原因 -------------------------------------------

    @Test
    fun `会话未attach时不注册且原因指向时序`() {
        val port = FakeWgpuPort()
        val renderer = WgpuRenderer(64, 64, port)

        val report = WgpuBundledFonts.register(renderer, read = { ByteArray(200_000) }, log = noLog)

        assertFalse(report.ok)
        assertEquals(0, port.fontFamilies.size)
        assertTrue(report.failure.contains("会话未就绪"))
        assertTrue(report.entries.all { it.fontId < 0 })
    }

    @Test
    fun `assets缺失时该条失败其余照常注册`() {
        val port = FakeWgpuPort()
        val renderer = WgpuRenderer(64, 64, port)
        renderer.attach(FakeSurface)

        val missingAsset = WgpuBundledFonts.ENTRIES.last().asset
        val report = WgpuBundledFonts.register(
            renderer,
            read = { asset -> if (asset == missingAsset) null else ByteArray(200_000) },
            log = noLog,
        )

        assertFalse(report.ok)
        assertEquals(WgpuBundledFonts.ENTRIES.size - 1, report.registered)
        assertEquals(WgpuBundledFonts.ENTRIES.dropLast(1).map { it.family }, port.fontFamilies)
        assertTrue(report.failure.contains("Ark Pixel 12px"))
        assertTrue(report.failure.contains("assets 缺失"))
    }

    @Test
    fun `LFS指针大小被当场判死而不是当字体塞给原生`() {
        val port = FakeWgpuPort()
        val renderer = WgpuRenderer(64, 64, port)
        renderer.attach(FakeSurface)
        // 未 smudge 的 LFS 指针 ≈ 132 B：历史上编译期一声不响、进游戏整屏方框。
        val pointer = "version https://git-lfs.github.com/spec/v1\n".toByteArray()

        val report = WgpuBundledFonts.register(renderer, read = { pointer }, log = noLog)

        assertEquals(0, report.registered)
        assertEquals(0, port.fontFamilies.size)
        assertTrue(report.failure.contains("低于"))
    }

    @Test
    fun `原生拒收时把lastError带进原因`() {
        val port = FakeWgpuPort(rejectFonts = true)
        val renderer = WgpuRenderer(64, 64, port)
        renderer.attach(FakeSurface)

        val report = WgpuBundledFonts.register(renderer, read = { ByteArray(200_000) }, log = noLog)

        assertFalse(report.ok)
        assertTrue(report.failure.contains("原生拒收"))
        assertTrue(report.failure.contains("字形表读不出"))
    }

    // ---- 随包实体：文件真在、且不是 LFS 指针 --------------------------------

    @Test
    fun `九款字体在随包目录里且是真实字体文件`() {
        for (entry in WgpuBundledFonts.ENTRIES) {
            val file = fontFile(entry.asset)
            assertTrue("缺随包字体：${entry.asset}（APK 里就没有可注册的字节）", file.isFile)
            assertTrue(
                "${entry.asset} 只有 ${file.length()} B：LFS 指针未 smudge？",
                file.length() > WgpuBundledFonts.MIN_PLAUSIBLE_BYTES,
            )
            val head = file.inputStream().use { s -> ByteArray(4).also { s.read(it) } }
            assertTrue(
                "${entry.asset} 的文件头不是 sfnt（OTTO/true/0x00010000）：${head.joinToString(" ")}",
                isSfnt(head),
            )
        }
    }

    /** sfnt 家族的文件头：`0x00010000`（TrueType）、`OTTO`（CFF 轮廓）、`true`/`ttcf`（Apple/集合）。 */
    private fun isSfnt(head: ByteArray): Boolean {
        val u32 = ((head[0].toInt() and 0xFF) shl 24) or ((head[1].toInt() and 0xFF) shl 16) or
            ((head[2].toInt() and 0xFF) shl 8) or (head[3].toInt() and 0xFF)
        val tag = String(head, Charsets.US_ASCII)
        return u32 == 0x00010000 || tag == "OTTO" || tag == "true" || tag == "ttcf"
    }

    /**
     * 随包字体文件：app assets 与 Kotera `:render` 资源（`render-canvas` 的 syncRenderFonts
     * 会把后者同步进库 assets 合并入 APK；仓库里只存一份源，不重复拷贝）。
     */
    private fun fontFile(asset: String): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            for (rel in listOf(
                "app/src/main/assets",
                "src/main/assets",
                "Kotera/render/src/main/resources",
                "render/src/jvmMain/resources",
                "src/jvmMain/resources",
            )) {
                val candidate = File(File(dir, rel), asset)
                if (candidate.isFile) return candidate
            }
            dir = dir.parentFile
        }
        return File("src/main/assets/$asset").absoluteFile
    }

    private object FakeSurface : WgpuSurface

    /**
     * 记录型假端口：只实现字体与句柄语义，逐帧面全给「成功但无用」的值。
     *
     * `registerFont` 的返回码规则照真货：句柄无效 ⇒ `-1`；`rejectFonts` ⇒ `-1`（模拟原生
     * 字形表读不出，此时 `lastError` 给一条可读原因，验「失败原因要带 lastError」）。
     */
    private class FakeWgpuPort(private val rejectFonts: Boolean = false) : WgpuNativePort {

        val calls = mutableListOf<String>()
        val fontFamilies = mutableListOf<String>()
        val fontSizes = mutableListOf<Int>()
        private var nextHandle = 1L

        override fun create(surface: WgpuSurface, widthPx: Int, heightPx: Int): Long {
            calls += "create"
            return nextHandle++
        }

        override fun destroy(handle: Long) {
            calls += "destroy"
        }

        override fun registerFont(handle: Long, family: String, ttf: ByteArray): Int {
            calls += "registerFont:$family"
            if (handle <= 0L || rejectFonts) return -1
            fontFamilies += family
            fontSizes += ttf.size
            return fontFamilies.size - 1
        }

        override fun uploadAssets(handle: Long, bundle: ByteArray): IntArray = intArrayOf(0, 0, 0)

        override fun setTexturePolicy(handle: Long, format: Int): Int = 0

        override fun uploadKtx2(handle: Long, textureId: Long, generation: Int, ktx2: ByteArray): Int = 0

        override fun submitFrame(handle: Long, frameIr: ByteArray): Int = 0

        override fun readPixels(handle: Long): ByteArray? = ByteArray(0)

        override fun setPost(handle: Long, fx: FloatArray): Int = 0

        override fun resize(handle: Long, widthPx: Int, heightPx: Int) = Unit

        override fun lastStats(handle: Long): LongArray? = LongArray(15)

        override fun lastTextGeometry(handle: Long): FloatArray? = FloatArray(0)

        override fun lastError(handle: Long): String? =
            if (rejectFonts) "字形表读不出" else null

        override fun adapterSummary(handle: Long): String = "fake-adapter"
    }
}