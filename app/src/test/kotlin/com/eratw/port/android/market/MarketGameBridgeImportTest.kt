package com.eratw.port.android.market

import com.eratw.port.android.BaseCompileContext
import com.eratw.port.android.BaseCompileContextSource
import com.eratw.port.android.ModImportController
import com.eratw.port.android.ModImportFailureKind
import com.eratw.port.android.ModImportOutcome
import com.eratw.port.android.ModPackageInventory
import com.eratw.port.android.ModRuntimeAssembly
import com.eratw.port.android.installedManifestOf
import com.eratw.port.android.installedPackageIds
import com.kotera.port.core.compile.PatchCompiler
import com.kotera.port.core.loader.BootMetadata
import com.kotera.port.core.save.sha256Hex
import com.kotera.port.platform.storage.ModStore
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [MarketGameBridge] 源态市场包「下载后装进游戏」链路的端到端回归（合成 base 上下文 + 真编译链）。
 *
 * 钉四件根因：
 * 1. 市场 `pack.json` 的 `version` / `requires` 落到产物 manifest，缺依赖走 C2 前置体检拒装；
 * 2. 两个不同市场包提供同名源时不再因 `declaredId` 双 null 被误判同包互覆；
 * 3. 历史台账若已有两行共享同一 `packageId`，卸载一个键不删另一个仍在引用的游戏产物；
 * 4. `.assets/` 与 `Chara*.csv` 随包落盘，且自定义资源前缀不连坐丢失市场 `version`。
 */
class MarketGameBridgeImportTest {

    @Test
    fun `市场版本与 requires 落入产物清单 缺依赖拒装且零落盘`() {
        val sandbox = Sandbox()
        try {
            val basePack = sandbox.installPack(
                id = "mkt.base",
                version = VERSION_234,
                files = mapOf("ERB/MktBase.ERB" to erbOf("MKT_BASE_FN", 1)),
            )
            val okBase = sandbox.bridge.importInstalled(basePack, modRuntimeEnabled = true)
            assertTrue("基础包导入失败：$okBase", okBase is MarketBridgeOutcome.Ok)
            val basePackageId = (okBase as MarketBridgeOutcome.Ok).packageId
            val baseManifest = installedManifestOf(sandbox.rt2Dir, basePackageId)
            assertEquals(VERSION_234, baseManifest?.version)

            val missingDep = sandbox.installPack(
                id = "mkt.needdep",
                version = VERSION_100,
                files = mapOf("ERB/MktDep.ERB" to erbOf("MKT_DEP_FN", 2)),
                requires = listOf("completely.missing.dep"),
            )
            val depFail = sandbox.bridge.importInstalled(missingDep, modRuntimeEnabled = true)
            val failure = assertImportFailure(depFail, ModImportFailureKind.DEPENDENCY)
            assertTrue("拒装文案应点名缺失依赖：${failure.message}", "completely.missing.dep" in failure.message)
            assertNull(sandbox.ledger.lookup("kojo-pack", "mkt.needdep"))
            assertFalse(File(sandbox.modsDir, "MktDep.ERB").exists())
            assertEquals(setOf(basePackageId), installedPackageIds(sandbox.rt2Dir))

            val goodDep = sandbox.installPack(
                id = "mkt.gooddep",
                version = VERSION_110,
                files = mapOf("ERB/MktGoodDep.ERB" to erbOf("MKT_GOOD_DEP_FN", 3)),
                requires = listOf(basePackageId),
            )
            val okDep = sandbox.bridge.importInstalled(goodDep, modRuntimeEnabled = true)
            assertTrue("依赖已满足时应装成功：$okDep", okDep is MarketBridgeOutcome.Ok)
            val depPackageId = (okDep as MarketBridgeOutcome.Ok).packageId
            val depManifest = installedManifestOf(sandbox.rt2Dir, depPackageId)
            assertEquals(VERSION_110, depManifest?.version)
            assertEquals(listOf(basePackageId), depManifest?.requires)
        } finally {
            sandbox.close()
        }
    }

    @Test
    fun `同名源跨市场包身份冲突拒导不互覆 同市场包改源名重导落回原身份`() {
        val sandbox = Sandbox()
        try {
            val packA = sandbox.installPack(
                id = "mkt.alpha",
                version = VERSION_100,
                files = mapOf("ERB/SHARED_KOJO.ERB" to erbOf("MKT_ALPHA_FN", 11)),
            )
            val okA = sandbox.bridge.importInstalled(packA, modRuntimeEnabled = true)
            assertTrue("A 应装成功：$okA", okA is MarketBridgeOutcome.Ok)
            val pkgA = (okA as MarketBridgeOutcome.Ok).packageId
            val erbmA = File(sandbox.rt2Dir, pkgA + ModPackageInventory.MODULE_EXTENSION)
            val erbmBytesBefore = erbmA.readBytes()
            val archivedA = File(sandbox.modsDir, "SHARED_KOJO.ERB").readText()

            val packB = sandbox.installPack(
                id = "mkt.beta",
                version = VERSION_100,
                files = mapOf("ERB/SHARED_KOJO.ERB" to erbOf("MKT_BETA_FN", 22)),
            )
            val resB = sandbox.bridge.importInstalled(packB, modRuntimeEnabled = true)
            val failB = assertImportFailure(resB, ModImportFailureKind.IDENTITY)
            assertTrue("冲突拒导应点名源主名：${failB.message}", "SHARED_KOJO.ERB" in failB.message)
            assertEquals(archivedA, File(sandbox.modsDir, "SHARED_KOJO.ERB").readText())
            assertArrayEquals(erbmBytesBefore, erbmA.readBytes())
            assertNull(sandbox.ledger.lookup("kojo-pack", "mkt.beta"))
            assertNotNull(sandbox.ledger.lookup("kojo-pack", "mkt.alpha"))

            val packA2 = sandbox.installPack(
                id = "mkt.alpha",
                version = VERSION_110,
                files = mapOf("ERB/RENAMED_ALPHA.ERB" to erbOf("MKT_ALPHA_FN_V2", 12)),
            )
            val okA2 = sandbox.bridge.importInstalled(packA2, modRuntimeEnabled = true)
            assertTrue("同市场包改名重导应成功：$okA2", okA2 is MarketBridgeOutcome.Ok)
            val newId = (okA2 as MarketBridgeOutcome.Ok).packageId
            assertEquals("同名作者包映射应复用原磁盘身份", pkgA, newId)
            assertEquals(VERSION_110, installedManifestOf(sandbox.rt2Dir, pkgA)?.version)
        } finally {
            sandbox.close()
        }
    }

    @Test
    fun `台账两键共享同一 packageId 时卸载其一不删另一仍引用的游戏产物`() {
        val sandbox = Sandbox()
        try {
            val sharedId = "kojo-legacyshared"
            val fileA = File(sandbox.rt2Dir, sharedId + ModPackageInventory.SOURCES_EXTENSION)
            val fileM = File(sandbox.rt2Dir, sharedId + ModPackageInventory.MANIFEST_EXTENSION)
            val fileM2 = File(sandbox.rt2Dir, sharedId + ModPackageInventory.MODULE_EXTENSION)
            sandbox.rt2Dir.mkdirs()
            fileA.writeText("SHARED_LEGACY.ERB\n")
            fileM.writeText("manifest-placeholder")
            fileM2.writeBytes(byteArrayOf(1, 2, 3))
            val now = 1L
            sandbox.ledger.upsert(MarketImportRecord("kojo-pack", "mkt.lega", VERSION_100, sharedId, now))
            sandbox.ledger.upsert(MarketImportRecord("kojo-pack", "mkt.legb", VERSION_100, sharedId, now))

            val syncA = sandbox.bridge.syncUninstalled("kojo-pack", "mkt.lega", 0)
            assertEquals(BridgeSyncOutcome.Cleaned(sharedId), syncA)
            assertTrue("另一市场键仍引用时产物不能被删", fileA.isFile && fileM.isFile && fileM2.isFile)
            assertNull(sandbox.ledger.lookup("kojo-pack", "mkt.lega"))
            assertNotNull(sandbox.ledger.lookup("kojo-pack", "mkt.legb"))

            val syncB = sandbox.bridge.syncUninstalled("kojo-pack", "mkt.legb", 0)
            assertEquals(BridgeSyncOutcome.Cleaned(sharedId), syncB)
            assertFalse("最后一个引用键卸载后产物应清掉", fileA.exists() || fileM.exists() || fileM2.exists())
            assertNull(sandbox.ledger.lookup("kojo-pack", "mkt.legb"))
        } finally {
            sandbox.close()
        }
    }

    @Test
    fun `自定义资源前缀与角色模板随包落盘 市场版本不被前缀冲突连坐`() {
        val sandbox = Sandbox()
        try {
            val authorMeta = "{\"schema\":1,\"version\":\"9.9.9\",\"packageId\":\"author.custom\",\"requires\":[]}"
            val pack = sandbox.installPack(
                id = "mkt.withassets",
                version = VERSION_310,
                files = mapOf(
                    "ERB/MktAsset.ERB" to erbOf("MKT_ASSET_FN", 5),
                    "author.custom.assets/pic.txt" to "img-payload".toByteArray(),
                    "CharaMkt.csv" to "1,test\n".toByteArray(),
                    "eratw-pack.json" to authorMeta.toByteArray(),
                ),
            )
            val outcome = sandbox.bridge.importInstalled(pack, modRuntimeEnabled = true)
            assertTrue("带资源包应装成功：$outcome", outcome is MarketBridgeOutcome.Ok)
            val pkgId = (outcome as MarketBridgeOutcome.Ok).packageId
            assertEquals(VERSION_310, installedManifestOf(sandbox.rt2Dir, pkgId)?.version)
            val asset = File(sandbox.rt2Dir, "$pkgId.assets/pic.txt")
            assertTrue("资源未落盘到本包 .assets 目录：${asset.absolutePath}", asset.isFile)
            assertEquals("img-payload", asset.readText())
            val charaDir = File(sandbox.rt2Dir, "$pkgId.chara")
            assertTrue("角色模板目录未落盘", charaDir.isDirectory && (charaDir.listFiles()?.isNotEmpty() == true))
            assertTrue("本包导入成功后应清 .off 启用", File(sandbox.rt2Dir, "$pkgId.off").let { !it.exists() })
        } finally {
            sandbox.close()
        }
    }

    @Test
    fun `市场与作者 requires 取并集且作者坏 requires 不被洗白`() {
        val sandbox = Sandbox()
        try {
            val authorMeta = "{\"schema\":1,\"version\":\"1.0.0\",\"requires\":[\"author.only.dep\"]}"
            val bothPack = sandbox.installPack(
                id = "mkt.uniondep",
                version = VERSION_100,
                files = mapOf(
                    "ERB/MktUnion.ERB" to erbOf("MKT_UNION_FN", 7),
                    "eratw-pack.json" to authorMeta.toByteArray(),
                ),
                requires = listOf("market.only.dep"),
            )
            val unionFail = sandbox.bridge.importInstalled(bothPack, modRuntimeEnabled = true)
            val failure = assertImportFailure(unionFail, ModImportFailureKind.DEPENDENCY)
            assertTrue("应同时点名两边依赖：${failure.message}", "author.only.dep" in failure.message)
            assertTrue("应同时点名市场依赖：${failure.message}", "market.only.dep" in failure.message)

            val badAuthorMeta = "{\"schema\":1,\"version\":\"1.0.0\",\"requires\":\"broken\"}"
            val badPack = sandbox.installPack(
                id = "mkt.badrequires",
                version = VERSION_100,
                files = mapOf(
                    "ERB/MktBadReq.ERB" to erbOf("MKT_BAD_REQ_FN", 8),
                    "eratw-pack.json" to badAuthorMeta.toByteArray(),
                ),
            )
            val badFail = sandbox.bridge.importInstalled(badPack, modRuntimeEnabled = true)
            assertImportFailure(badFail, ModImportFailureKind.DEPENDENCY)
            assertEquals(emptySet<String>(), installedPackageIds(sandbox.rt2Dir))
        } finally {
            sandbox.close()
        }
    }

    @Test
    fun `卸载后生效动作判定 非口上包置重开口上包走热摘除`() {
        val cleaned = BridgeSyncOutcome.Cleaned("pkg.one")
        assertEquals(
            MarketUninstallEffect.HOT_REMOVE,
            marketUninstallEffect(MarketContract.KIND_KOJO, "pkg.one", cleaned),
        )
        assertEquals(
            MarketUninstallEffect.RESTART_PENDING,
            marketUninstallEffect(MarketContract.KIND_MOD, null, cleaned),
        )
        assertEquals(
            MarketUninstallEffect.RESTART_PENDING,
            marketUninstallEffect(MarketContract.KIND_KOJO, null, cleaned),
        )
        assertEquals(
            MarketUninstallEffect.NONE,
            marketUninstallEffect(
                MarketContract.KIND_MOD,
                null,
                BridgeSyncOutcome.Kept(BridgeSyncOutcome.Cause.GamesAbsent),
            ),
        )
        assertEquals(MarketUninstallEffect.NONE, marketUninstallEffect(MarketContract.KIND_MOD, null, null))
    }

    @Test
    fun `mod-pack 形态拒因映射三语文案非空且各语独立`() {
        val problem = MarketPackBuilder.DraftProblem(
            code = "manifest-invalid",
            detail = "detail",
            reason = MarketPackBuilder.DraftProblem.Reason.MOD_PACK_SHAPE,
            field = MarketPackBuilder.DraftProblem.Field.KIND,
            args = emptyList(),
        )
        val texts = listOf(MarketPublishCopy.ZH, MarketPublishCopy.EN, MarketPublishCopy.JA).map { copy ->
            problemText(copy, problem).also { assertEquals(copy.problemModPackShape, it); assertTrue(it.isNotBlank()) }
        }
        assertEquals(3, texts.toSet().size)
    }

    private fun assertImportFailure(outcome: MarketBridgeOutcome, kind: ModImportFailureKind): ModImportOutcome.Failed {
        assertTrue("期望 ImportFailed($kind)，实际 $outcome", outcome is MarketBridgeOutcome.ImportFailed)
        val failed = (outcome as MarketBridgeOutcome.ImportFailed).failure
        assertEquals("失败信息：${failed.message}", kind, failed.kind)
        return failed
    }

    private fun erbOf(functionName: String, value: Int): ByteArray =
        "@$functionName\nRETURN $value\n".toByteArray(Charsets.UTF_8)

    private class Sandbox {
        val root: File = kotlin.io.path.createTempDirectory("mkt-bridge-test").toFile()
        val marketRoot: File = File(root, "market").apply { mkdirs() }
        val gameRoot: File = File(root, "game").apply { mkdirs() }
        val modsDir: File = ModStore.modsDirFor(gameRoot)
        val rt2Dir: File get() = ModRuntimeAssembly.manifestDirFor(gameRoot)
        val verifier = MarketVerifierImpl()
        val ledger = MarketImportsLedger(File(marketRoot, MarketImportsLedger.FILE_NAME))

        private val baseSource = BaseCompileContextSource {
            BaseCompileContext(
                BootMetadata(),
                PatchCompiler.BaseCounts(0, 0, 0, 0, 0, 0),
                "0".repeat(64),
                csvDir = null,
            )
        }

        val bridge = MarketGameBridge(
            marketRoot = marketRoot,
            gameRoot = gameRoot,
            controllerFactory = { dir ->
                ModImportController(ModStore(ModStore.modsDirFor(dir)), baseSource, dir)
            },
            verifier = verifier,
        )

        fun installPack(
            kind: String = MarketContract.KIND_KOJO,
            id: String,
            version: String,
            files: Map<String, ByteArray>,
            requires: List<String> = emptyList(),
        ): InstalledPack {
            val packDir = File(marketRoot, "packs/$kind/$id/$version")
            val relFiles = files.toSortedMap()
            for ((rel, bytes) in relFiles) {
                val target = File(packDir, "files/$rel")
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
            }
            val filesJson = relFiles.entries.joinToString(separator = ",") { (rel, bytes) ->
                val p = "files/$rel"
                "{\"path\":\"$p\",\"bytes\":${bytes.size},\"sha256\":\"${hexSha(bytes)}\"}"
            }
            val requiresJson = requires.joinToString(separator = ",", prefix = "[", postfix = "]") { "\"$it\"" }
            val manifestText = """
                {
                  "schema": ${MarketContract.SCHEMA_VERSION},
                  "kind": "$kind",
                  "id": "$id",
                  "version": "$version",
                  "name": "$id",
                  "author": "tester",
                  "license": "MIT",
                  "redistribute": true,
                  "minAppVersion": "0.2.0",
                  "requires": $requiresJson,
                  "files": [$filesJson]
                }
            """.trimIndent()
            assertTrue(verifier.parsePackManifest(manifestText) is MarketParseResult.Ok)
            File(packDir, MarketContract.MANIFEST_FILE).writeText(manifestText, Charsets.UTF_8)
            return InstalledPack(
                kind = kind,
                id = id,
                version = version,
                name = id,
                author = "tester",
                license = "MIT",
                installedAtMs = 1L,
                containerSha256 = null,
                contentDigest = null,
                fileCount = files.size,
                bytes = files.values.sumOf { it.size.toLong() },
            )
        }

        fun close() {
            root.deleteRecursively()
        }

        private fun hexSha(bytes: ByteArray): String = sha256Hex(bytes)
    }

    private companion object {
        const val VERSION_100 = "1.0.0"
        const val VERSION_110 = "1.1.0"
        const val VERSION_234 = "2.3.4"
        const val VERSION_310 = "3.1.0"
    }
}
