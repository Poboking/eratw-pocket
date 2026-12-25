package com.eratw.port.android.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [MarketDraftCheck] 的 `mod-pack` 成品包形态闸回归：
 * 玩家一键发布会把「Python 补丁脚本 + patched ERB」这类源材料选成 `mod-pack`（PR #8 实例），
 * 上架后桥按 `ModFinC3PackagedImport` 合同缺根级 `.manifest + .erbm` 两件套必拒。
 * 判定面与 [MarketPackBuilder.build] 共用同一闸，作者点上传前就能看到原因。
 */
class MarketDraftModPackTest {

    @Test
    fun `mod-pack 缺两件套或只有补丁脚本时预检与 build 双拒`() {
        val draft = draftOf(MarketContract.KIND_MOD)
        val files = listOf(
            MarketPackBuilder.SourceFile("apply_patch.py", "print(1)".toByteArray()),
            MarketPackBuilder.SourceFile("patched/ERB/x.ERB", "@X\nRETURN 1".toByteArray()),
        )
        val problem = MarketDraftCheck.currentProblem(draft, files)
        assertNotNull(problem)
        assertEquals(MarketPackBuilder.DraftProblem.Reason.MOD_PACK_SHAPE, problem!!.reason)
        assertEquals(ProblemCodes.MANIFEST_INVALID, problem.code)
        assertTrue(runCatching { MarketPackBuilder.build(draft, files) }.exceptionOrNull() is MarketPackBuilder.Invalid)
    }

    @Test
    fun `mod-pack 两件套在子目录或主名不一致时拒`() {
        val draft = draftOf(MarketContract.KIND_MOD)
        val inSubdir = listOf(
            MarketPackBuilder.SourceFile("dist/demo.manifest", byteArrayOf(1)),
            MarketPackBuilder.SourceFile("dist/demo.erbm", byteArrayOf(2)),
        )
        val mismatched = listOf(
            MarketPackBuilder.SourceFile("a.manifest", byteArrayOf(1)),
            MarketPackBuilder.SourceFile("b.erbm", byteArrayOf(2)),
        )
        assertEquals(
            MarketPackBuilder.DraftProblem.Reason.MOD_PACK_SHAPE,
            MarketDraftCheck.currentProblem(draft, inSubdir)?.reason,
        )
        assertEquals(
            MarketPackBuilder.DraftProblem.Reason.MOD_PACK_SHAPE,
            MarketDraftCheck.currentProblem(draft, mismatched)?.reason,
        )
    }

    @Test
    fun `mod-pack 混带 ERB 源时拒 正常两件套放行`() {
        val draft = draftOf(MarketContract.KIND_MOD)
        val mixed = listOf(
            MarketPackBuilder.SourceFile("demo.manifest", byteArrayOf(1)),
            MarketPackBuilder.SourceFile("demo.erbm", byteArrayOf(2)),
            MarketPackBuilder.SourceFile("src/Demo.ERB", "@DEMO\nRETURN 1".toByteArray()),
        )
        assertEquals(
            MarketPackBuilder.DraftProblem.Reason.MOD_PACK_SHAPE,
            MarketDraftCheck.currentProblem(draft, mixed)?.reason,
        )
        val clean = listOf(
            MarketPackBuilder.SourceFile("my.mod.MANIFEST", byteArrayOf(1)),
            MarketPackBuilder.SourceFile("my.mod.erbm", byteArrayOf(2)),
            MarketPackBuilder.SourceFile("README.txt", "说明".toByteArray()),
        )
        assertNull(MarketDraftCheck.currentProblem(draft, clean))
        assertEquals(3, MarketPackBuilder.build(draft, clean).fileCount)
    }

    @Test
    fun `kojo-pack 源码包不受 mod-pack 形态闸影响`() {
        val draft = draftOf(MarketContract.KIND_KOJO)
        val files = listOf(MarketPackBuilder.SourceFile("ERB/口上.ERB", "@K\nRETURN 1".toByteArray()))
        assertNull(MarketDraftCheck.currentProblem(draft, files))
    }

    private fun draftOf(kind: String) = MarketPackBuilder.Draft(
        id = "shape.test.pack",
        version = "1.0.0",
        name = "形态测试包",
        author = "tester",
        license = "MIT",
        minAppVersion = "0.2.480",
        kind = kind,
    )
}
