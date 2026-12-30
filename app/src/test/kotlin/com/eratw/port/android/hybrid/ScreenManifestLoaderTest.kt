package com.eratw.port.android.hybrid

import com.kotera.port.core.patch.ScreenManifestRef
import com.kotera.port.render.api.FragmentClaimDecl
import com.kotera.port.render.api.FragmentRole
import com.kotera.port.render.api.PackageScreenManifest
import com.kotera.port.render.api.RenderContent
import com.kotera.port.render.api.RenderDecl
import com.kotera.port.render.api.RenderTemplate
import com.kotera.port.render.api.ScreenManifestCodec
import com.kotera.port.render.api.ScreenMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * ScreenManifestLoader 的纯 JVM 钉子（HYBRID-OPEN-W4A 任务 C）。
 *
 * 全部用例在 [TemporaryFolder] 里造侧车，走真实字节 + 真实 sha256，不桩文件系统：
 * 装载器的闸序（存在性 → 摘要 → 解码 → 包名 → 结构 → 同包去重）每一步都要能单独判红。
 */
class ScreenManifestLoaderTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun validSidecarIsLoadedWithItsScreens() {
        val ref = writeScreens("$PACKAGE_ID.screens", ScreenManifestCodec.encode(manifest()))

        val result = ScreenManifestLoader.load(temp.root, listOf(source(ref)))

        assertEquals(0, result.rejectedCount)
        val loaded = result.loaded.getValue(PACKAGE_ID)
        assertEquals(PACKAGE_ID, loaded.packageId)
        val decl = loaded.screens.single()
        assertEquals("s1", decl.screenId)
        assertEquals(FUNCTION, decl.match.function)
        assertEquals(1, decl.claims.size)
    }

    @Test
    fun tamperedSha256IsRejected() {
        val text = ScreenManifestCodec.encode(manifest())
        File(temp.root, "$PACKAGE_ID.screens").writeBytes(text.toByteArray(Charsets.UTF_8))
        val ref = ScreenManifestRef("$PACKAGE_ID.screens", ZERO_SHA)

        val result = ScreenManifestLoader.load(temp.root, listOf(source(ref)))

        assertEquals(0, result.loaded.size)
        assertEquals(1, result.rejectedCount)
        assertTrue(result.rejected.getValue(PACKAGE_ID).startsWith("sha256 不符"))
    }

    @Test
    fun missingSidecarFileIsRejected() {
        val ref = ScreenManifestRef("$PACKAGE_ID.screens", ZERO_SHA)

        val result = ScreenManifestLoader.load(temp.root, listOf(source(ref)))

        assertEquals(0, result.loaded.size)
        assertEquals(1, result.rejectedCount)
        assertTrue(result.rejected.getValue(PACKAGE_ID).contains("缺侧车文件"))
    }

    @Test
    fun sidecarPackageMismatchIsRejected() {
        val text = ScreenManifestCodec.encode(manifest(packageId = "pkg.other"))
        val ref = writeScreens("$PACKAGE_ID.screens", text)

        val result = ScreenManifestLoader.load(temp.root, listOf(source(ref)))

        assertEquals(0, result.loaded.size)
        val reason = result.rejected.getValue(PACKAGE_ID)
        assertTrue(reason.contains("侧车包名不符"))
        assertTrue(reason.contains("pkg.other"))
    }

    @Test
    fun countMismatchIsRejectedAsFormatError() {
        val text = header(count = 2) + block(screenId = "s1", claimLine = VALID_CLAIM_LINE)
        val ref = writeScreens("$PACKAGE_ID.screens", text)

        val result = ScreenManifestLoader.load(temp.root, listOf(source(ref)))

        assertEquals(0, result.loaded.size)
        val reason = result.rejected.getValue(PACKAGE_ID)
        assertTrue(reason.contains("第 3 行"))
        assertTrue(reason.contains("count 与实际屏数不符"))
    }

    @Test
    fun structuralViolationIsRejectedAfterDecode() {
        val text = header(count = 1) + block(screenId = "s1", claimLine = CLAIM_LINE_WITH_SUFFIX)
        val ref = writeScreens("$PACKAGE_ID.screens", text)

        val result = ScreenManifestLoader.load(temp.root, listOf(source(ref)))

        assertEquals(0, result.loaded.size)
        assertTrue(result.rejected.getValue(PACKAGE_ID).contains("roleSuffix"))
    }

    @Test
    fun duplicatePackageKeepsFirstSidecarOnly() {
        val first = writeScreens("$PACKAGE_ID.a.screens", ScreenManifestCodec.encode(manifest(screenId = "s1")))
        val second = writeScreens("$PACKAGE_ID.b.screens", ScreenManifestCodec.encode(manifest(screenId = "s2")))

        val result = ScreenManifestLoader.load(temp.root, listOf(source(first), source(second)))

        assertEquals(1, result.loaded.size)
        assertEquals(1, result.rejectedCount)
        assertEquals("s1", result.loaded.getValue(PACKAGE_ID).screens.single().screenId)
        assertTrue(result.rejected.getValue(PACKAGE_ID).contains("同包重复"))
    }

    @Test
    fun rejectionIsReportedThroughLogSink() {
        val logs = ArrayList<String>()
        val ref = ScreenManifestRef("$PACKAGE_ID.screens", ZERO_SHA)

        val result = ScreenManifestLoader.load(temp.root, listOf(source(ref))) { logs += it }

        assertEquals(1, result.rejectedCount)
        assertEquals(1, logs.size)
        assertTrue(logs.single().startsWith("mod.render pkg=$PACKAGE_ID fail-closed: "))
        assertTrue(logs.single().contains("缺侧车文件"))
    }

    @Test
    fun successfulLoadKeepsLogSinkSilent() {
        val logs = ArrayList<String>()
        val ref = writeScreens("$PACKAGE_ID.screens", ScreenManifestCodec.encode(manifest()))

        ScreenManifestLoader.load(temp.root, listOf(source(ref))) { logs += it }

        assertTrue(logs.isEmpty())
    }

    @Test
    fun sha256MatchesHandComputedLowercaseHex() {
        val abc = ScreenManifestLoader.sha256("abc".toByteArray(Charsets.UTF_8))
        val empty = ScreenManifestLoader.sha256(ByteArray(0))

        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", abc)
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", empty)
        assertEquals(64, abc.length)
        assertEquals(abc.lowercase(), abc)
    }

    @Test
    fun hudNodeSidecarIsRejectedWithFileNameNodeAndReason() {
        val text = header(count = 1) + block(screenId = "hud", claimLine = VALID_CLAIM_LINE)
        val ref = writeScreens("$PACKAGE_ID.screens", text)
        val logs = ArrayList<String>()

        val result = ScreenManifestLoader.load(temp.root, listOf(source(ref))) { logs += it }

        assertEquals(0, result.loaded.size)
        assertEquals(1, result.rejectedCount)
        val reason = result.rejected.getValue(PACKAGE_ID)
        assertTrue(reason, reason.contains("$PACKAGE_ID.screens"))
        assertTrue(reason, reason.contains("第 4 行"))
        assertTrue(reason, reason.contains("hud 为预留字段"))
        assertEquals(1, logs.size)
        assertTrue(logs.single(), logs.single().contains("$PACKAGE_ID.screens"))
        assertTrue(logs.single(), logs.single().contains("hud 为预留字段"))
    }

    @Test
    fun manifestWithoutHudNodeLoadsAndSnapshotHudStaysEmpty() {
        val ref = writeScreens("$PACKAGE_ID.screens", ScreenManifestCodec.encode(manifest()))

        val result = ScreenManifestLoader.load(temp.root, listOf(source(ref)))

        assertEquals(0, result.rejectedCount)
        assertEquals(PACKAGE_ID, result.loaded.getValue(PACKAGE_ID).packageId)
        val snapshot = ScreenStateSnapshotBuilder { "zh" }.build(screen = null, functionKey = null)
        assertTrue(snapshot.hud.isEmpty())
    }

    private fun writeScreens(name: String, text: String): ScreenManifestRef {
        val bytes = text.toByteArray(Charsets.UTF_8)
        File(temp.root, name).writeBytes(bytes)
        return ScreenManifestRef(name, ScreenManifestLoader.sha256(bytes))
    }

    private fun source(ref: ScreenManifestRef): ScreenManifestSource =
        ScreenManifestSource(PACKAGE_ID, ref)

    private fun manifest(packageId: String = PACKAGE_ID, screenId: String = "s1"): PackageScreenManifest =
        PackageScreenManifest(
            packageId = packageId,
            screens = listOf(
                RenderDecl(
                    screenId = screenId,
                    match = ScreenMatch(FUNCTION),
                    claims = listOf(
                        FragmentClaimDecl(
                            role = FragmentRole.STATUS,
                            content = RenderContent.Template(RenderTemplate.STATUS_BAR),
                        ),
                    ),
                ),
            ),
        )

    private fun header(count: Int): String =
        ScreenManifestCodec.MAGIC + "\npackage " + PACKAGE_ID + "\ncount " + count + "\n"

    private fun block(screenId: String, claimLine: String): String =
        "screen " + screenId + "\nmatch " + FUNCTION + " 1 0\n" + claimLine + "\nend\n"



    private companion object {
        const val PACKAGE_ID = "pkg.loader"
        const val FUNCTION = "MENU"
        const val ZERO_SHA = "0000000000000000000000000000000000000000000000000000000000000000"
        const val VALID_CLAIM_LINE = "claim status \"\" -1 panel 0 swallow status_bar 8"
        const val CLAIM_LINE_WITH_SUFFIX = "claim status \"x\" -1 panel 0 swallow status_bar 8"
    }
}
