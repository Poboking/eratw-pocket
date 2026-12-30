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
 * 根级 takeover 过装载器的口径（架构组裁决 1/2）：codec 认根属性且不拒载未知值，
 * 装载器解码后逐屏盖章，老侧车逐字节不变。
 *
 * 夹具直接取 `app/src/test/resources/decl/` 下的两份 .screens，走真实字节与真实 sha256。
 */
class ScreenManifestLoaderTakeoverTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun fullscreenFixtureStampsEveryScreen() {
        val bytes = resourceBytes(FULLSCREEN_FIXTURE)

        val loaded = loadBytes(FULLSCREEN_PACKAGE, bytes).getValue(FULLSCREEN_PACKAGE)

        assertEquals(FULLSCREEN, loaded.takeover)
        assertEquals(1, loaded.screens.size)
        assertTrue(loaded.screens.toString(), loaded.screens.all { it.takeover == FULLSCREEN })

        val again = ScreenManifestCodec.decode(ScreenManifestCodec.encode(loaded))
        assertEquals(FULLSCREEN, again.takeover)
    }

    @Test
    fun absentFixtureRoundTripsByteForByte() {
        val text = resourceBytes(ABSENT_FIXTURE).toString(Charsets.UTF_8)

        assertEquals(text, ScreenManifestCodec.encode(ScreenManifestCodec.decode(text)))
        val loaded = loadBytes(ABSENT_PACKAGE, text.toByteArray(Charsets.UTF_8)).getValue(ABSENT_PACKAGE)
        assertNull(loaded.takeover)
        assertTrue(loaded.screens.toString(), loaded.screens.all { it.takeover == null })
    }

    @Test
    fun unknownValueLoadsUndeclaredWithOneDiagnostic() {
        val text = resourceBytes(FULLSCREEN_FIXTURE).toString(Charsets.UTF_8)
            .replace("takeover=\"fullscreen\"", "takeover=\"bogus\"")
        val logs = ArrayList<String>()

        val loaded = loadBytes(FULLSCREEN_PACKAGE, text.toByteArray(Charsets.UTF_8), logs)
            .getValue(FULLSCREEN_PACKAGE)

        assertNull(loaded.takeover)
        assertTrue(loaded.screens.toString(), loaded.screens.all { it.takeover == null })
        assertEquals(1, logs.size)
        assertTrue(logs.single(), logs.single().startsWith("mod.render pkg=$FULLSCREEN_PACKAGE warn: "))
        assertTrue(logs.single(), logs.single().contains("takeover"))
    }

    @Test
    fun misplacedAttributeKeepsTrailingScreens() {
        val text = "RT2SCREENS/1\n" +
            "package " + MISPLACED_PACKAGE + "\n" +
            "count 2\n" +
            "screen takeover.aaa\nmatch * 4 0\n" + CLAIM + "\nend\n" +
            "takeover=\"fullscreen\"\n" +
            "screen takeover.zzz\nmatch * 4 0\n" + CLAIM + "\nend\n"
        val logs = ArrayList<String>()

        val loaded = loadBytes(MISPLACED_PACKAGE, text.toByteArray(Charsets.UTF_8), logs)
            .getValue(MISPLACED_PACKAGE)

        assertNull(loaded.takeover)
        assertEquals(listOf("takeover.aaa", "takeover.zzz"), loaded.screens.map { it.screenId })
        assertTrue(loaded.screens.toString(), loaded.screens.all { it.takeover == null })
        assertEquals(1, logs.size)
        assertTrue(logs.single(), logs.single().contains("位置非法"))
    }

    private fun loadBytes(
        packageId: String,
        bytes: ByteArray,
        logs: MutableList<String> = ArrayList(),
    ): Map<String, PackageScreenManifest> {
        File(temp.root, SIDECAR_NAME).writeBytes(bytes)
        val ref = ScreenManifestRef(SIDECAR_NAME, ScreenManifestLoader.sha256(bytes))
        val result = ScreenManifestLoader.load(temp.root, listOf(ScreenManifestSource(packageId, ref))) { logs += it }
        assertEquals(0, result.rejectedCount)
        return result.loaded
    }

    private fun resourceBytes(name: String): ByteArray {
        val stream = javaClass.classLoader?.getResourceAsStream(name)
        return requireNotNull(stream) { "缺测试资源 " + name }.use { it.readBytes() }
    }

    private companion object {
        const val FULLSCREEN = "fullscreen"
        const val FULLSCREEN_PACKAGE = "example.takeover_fullscreen"
        const val ABSENT_PACKAGE = "example.takeover_absent"
        const val MISPLACED_PACKAGE = "example.takeover_misplaced"
        const val FULLSCREEN_FIXTURE = "decl/takeover-fullscreen.screens"
        const val ABSENT_FIXTURE = "decl/takeover-absent.screens"
        const val SIDECAR_NAME = "fixture.screens"
        const val CLAIM = "claim panel \"\" -1 panel 10 swallow info_card 6"
    }
}
