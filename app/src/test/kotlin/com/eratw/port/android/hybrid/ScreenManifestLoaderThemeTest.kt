package com.eratw.port.android.hybrid

import com.kotera.port.core.patch.ScreenManifestRef
import com.kotera.port.render.api.PackageScreenManifest
import com.kotera.port.render.api.ScreenManifestCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 根级 theme 过装载器的口径（与 takeover 同一条裁决）：codec 认根属性并归一，装载器解码后
 * **逐屏盖章**成 [com.kotera.port.render.api.RenderDecl.theme]，老侧车一个字段都不变。
 *
 * 为什么盖章而不是让渲染面自己回头读根属性：装配行
 * `manifest.screens.forEach { sink.declare(packageId, it) }` 只往上送屏声明，根级意图在装载器
 * 里就分发掉，渲染面与装配层谁都不用记得再补一次（否则就是「每个调用点都得记得」的耦合泄漏）。
 *
 * 四条：v2 主题逐屏可见、v2 省略主题落 null、老 v1 侧车保持全 null、v1 写主题整包拒载点名升 v2。
 */
class ScreenManifestLoaderThemeTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun v2主题逐屏盖章且往返保持() {
        val bytes = themedText("modern").toByteArray(Charsets.UTF_8)

        val loaded = loadBytes(THEMED_PACKAGE, bytes).getValue(THEMED_PACKAGE)

        assertEquals("modern", loaded.theme)
        assertEquals(listOf("skin.aaa", "skin.zzz"), loaded.screens.map { it.screenId })
        assertTrue(loaded.screens.toString(), loaded.screens.all { it.theme == "modern" })
        assertEquals(themedText("modern"), ScreenManifestCodec.encode(loaded))
    }

    @Test
    fun v2省略主题时落null且再编码退回v1() {
        val text = "RT2SCREENS/2\n" +
            "package " + THEMED_PACKAGE + "\n" +
            "count 1\n" +
            "screen skin.aaa\nmatch * 4 0\n" + CLAIM + "\nend\n"

        val loaded = loadBytes(THEMED_PACKAGE, text.toByteArray(Charsets.UTF_8)).getValue(THEMED_PACKAGE)

        assertNull(loaded.theme)
        assertTrue(loaded.screens.toString(), loaded.screens.all { it.theme == null })
        assertTrue(ScreenManifestCodec.encode(loaded).startsWith(ScreenManifestCodec.MAGIC + "\n"))
    }

    @Test
    fun 老v1侧车主题保持全null() {
        val stream = javaClass.classLoader?.getResourceAsStream(ABSENT_FIXTURE)
        val bytes = requireNotNull(stream) { "缺测试资源 " + ABSENT_FIXTURE }.use { it.readBytes() }

        val loaded = loadBytes(ABSENT_PACKAGE, bytes).getValue(ABSENT_PACKAGE)

        assertNull(loaded.theme)
        assertTrue(loaded.screens.toString(), loaded.screens.all { it.theme == null })
        // 老包逐字节不变（与 takeover 侧车的同一条断言）。
        assertEquals(bytes.toString(Charsets.UTF_8), ScreenManifestCodec.encode(loaded))
    }

    @Test
    fun 未知名字原样保留给壳层判定() {
        val bytes = themedText("bogus").toByteArray(Charsets.UTF_8)

        val loaded = loadBytes(THEMED_PACKAGE, bytes).getValue(THEMED_PACKAGE)

        assertEquals("bogus", loaded.theme)
    }

    @Test
    fun v1侧车写主题整包拒载并点名升v2() {
        val text = themedText("modern").replaceFirst(ScreenManifestCodec.MAGIC_V2, ScreenManifestCodec.MAGIC)
        File(temp.root, SIDECAR_NAME).writeBytes(text.toByteArray(Charsets.UTF_8))
        val ref = ScreenManifestRef(SIDECAR_NAME, ScreenManifestLoader.sha256(text.toByteArray(Charsets.UTF_8)))
        val logs = ArrayList<String>()

        val sources = listOf(ScreenManifestSource(THEMED_PACKAGE, ref))
        val result = ScreenManifestLoader.load(temp.root, sources) { logs += it }

        assertEquals(1, result.rejectedCount)
        assertTrue(result.loaded.isEmpty())
        assertTrue(logs.toString(), logs.any { it.contains("RT2SCREENS/2") })
    }

    private fun themedText(theme: String): String = "RT2SCREENS/2\n" +
        "package " + THEMED_PACKAGE + "\n" +
        "count 2\n" +
        "theme=\"" + theme + "\"\n" +
        "screen skin.aaa\nmatch * 4 0\n" + CLAIM + "\nend\n" +
        "screen skin.zzz\nmatch * 4 0\n" + CLAIM + "\nend\n"

    private fun loadBytes(
        packageId: String,
        bytes: ByteArray,
        logs: MutableList<String> = ArrayList(),
    ): Map<String, PackageScreenManifest> {
        File(temp.root, SIDECAR_NAME).writeBytes(bytes)
        val ref = ScreenManifestRef(SIDECAR_NAME, ScreenManifestLoader.sha256(bytes))
        val result = ScreenManifestLoader.load(temp.root, listOf(ScreenManifestSource(packageId, ref))) { logs += it }
        assertEquals(result.rejected.toString(), 0, result.rejectedCount)
        return result.loaded
    }

    private companion object {
        const val THEMED_PACKAGE = "example.skin_themed"
        const val ABSENT_PACKAGE = "example.takeover_absent"
        const val ABSENT_FIXTURE = "decl/takeover-absent.screens"
        const val SIDECAR_NAME = "fixture.screens"
        const val CLAIM = "claim panel \"\" -1 panel 10 swallow info_card 6"
    }
}
