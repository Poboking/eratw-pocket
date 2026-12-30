package com.eratw.port.android

import com.kotera.port.core.code.CodeBuilder
import com.kotera.port.core.code.Opcode
import com.kotera.port.core.code.SlotAddr
import com.kotera.port.core.mod.CompiledModule
import com.kotera.port.core.mod.ErbModuleContainer
import com.kotera.port.core.mod.ErbResourceInput
import com.kotera.port.core.mod.ModResourceStore
import com.kotera.port.core.patch.ManifestCodec
import com.kotera.port.core.patch.ModuleDescriptor
import com.kotera.port.core.proc.FuncMeta
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * EMBED v2 装配接线端到端钉（lane-embedwire 判据 1，app 面）：装配链 [ModChainAssembly]
 * 的 `decodeFile` 解码产物（含 v2 内嵌资源索引）随 [ModChainAssemblyOutcome.embeddedModules]
 * 与 [MOD_EMBEDDED_MODULES_SLOT] 槽到 [ModRuntimeAssembly.attach]，在 `ModResourceStore`
 * 建立之后注入资源面 —— attach 后 `apiFor` 走内嵌段，detach 后回落磁盘通道；
 * 槽缺席（旁路装配 / 直调 attach）= 不注入，行为与接线前逐字一致（反向证明）。
 *
 * 夹具复用 `ModChainLifecycleAuditFixtures`（真 base + 真 manifest + 签名段侧车），在其上
 * 追加一个带段的 `mod.res` 包（生产三参 encode 面出字节）：夹具既有的 `mod.a` 保持 v2 无段
 * = 混合装配同趟覆盖「有段注入 + 无段 no-op」两分支。
 */
class ModEmbedWireAssemblyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `装配链接线_decodeFile产物随outcome与槽走_attach注入apiFor取件`() {
        val root = tmp.newFolder("embedwire")
        writeChainFixtures(root)
        val plain = "embedded-payload".toByteArray()
        val diskBytes = "from-disk-channel".toByteArray()
        writeResPackage(root, plain)
        writeDiskAsset(root, "embed/readme.txt", diskBytes)
        writeDiskAsset(root, "disk-only.txt", "disk-only".toByteArray())

        val out = outcome(root)
        assertEquals(
            "装配链两容器都随 outcome 携带（mod.a + mod.res）",
            2,
            out.embeddedModules.size,
        )
        val withSection = out.embeddedModules.single { it.packageId == RES_PKG }
        val index = checkNotNull(withSection.resources) { "v2 有段解码产物必带资源索引" }
        assertEquals(listOf("embed/readme.txt"), index.keys())
        val withoutSection = out.embeddedModules.single { it.packageId == "mod.a" }
        assertNull("v2 无段 = resources null（混合装配的 no-op 分支）", withoutSection.resources)

        val game = session(root, out.plan)
        try {
            val store = game.store
            out.installCatalogSlot(store)
            assertSame(
                "写侧挂装配产物同一实例（共享引用，不重算）",
                out.embeddedModules,
                checkNotNull(store.aux.peek<ModEmbeddedModules>(MOD_EMBEDDED_MODULES_SLOT)).modules,
            )

            val logs = mutableListOf<String>()
            val modSession = checkNotNull(attach(root, store, logs, catalog = out.catalog)) {
                "开态 attach 必须产出运行时；logs=$logs"
            }
            try {
                val resources = checkNotNull(modSession.host.resources) { "attach 内已建立资源面" }
                // 有段包：apiFor 切内嵌段视图（段面为单一真相，磁盘同名/异名不参与）。
                val embedded = resources.apiFor(RES_PKG)
                assertEquals(listOf("embed/readme.txt"), embedded.keys())
                assertBytes(plain, embedded.open("embed/readme.txt"), "取件 = 段内明文（sha16 取件期判）")
                // 无段包：apiFor 保持磁盘通道（no-op 分支）。
                assertEquals(emptyList<String>(), resources.apiFor("mod.a").keys())

                // 卸载/回滚对称面：detach 后 apiFor 回落磁盘通道（回落语义在 apiFor 层；
                // context 级视图在 install 期冻结，与 ModContextFaces 的既有口径一致）。
                resources.detachEmbeddedResources(RES_PKG)
                val disk = resources.apiFor(RES_PKG)
                assertEquals(listOf("disk-only.txt", "embed/readme.txt"), disk.keys())
                assertBytes(diskBytes, disk.open("embed/readme.txt"), "detach 后同名回落磁盘副本")
            } finally {
                modSession.shutdown()
            }
        } finally {
            game.close()
        }
    }

    /** 反向证明：不写槽（旁路装配形态）时 attach 不注入，apiFor 保持磁盘通道。 */
    @Test
    fun `槽缺席时attach不注入_apiFor保持磁盘通道`() {
        val root = tmp.newFolder("embedwire-noslot")
        writeChainFixtures(root)
        writeResPackage(root, "no-slot-payload".toByteArray())
        writeDiskAsset(root, "embed/readme.txt", "from-disk-channel".toByteArray())

        val out = outcome(root)
        val game = session(root, out.plan)
        try {
            val store = game.store
            // 刻意不调 installCatalogSlot（撤掉 A 面写侧，同审计测试的反证形态）。
            assertNull(
                "反向证明前提：不写槽时槽必须缺席",
                store.aux.peek<ModEmbeddedModules>(MOD_EMBEDDED_MODULES_SLOT),
            )
            val logs = mutableListOf<String>()
            val modSession = checkNotNull(attach(root, store, logs, catalog = out.catalog)) { logs.toString() }
            try {
                val resources = checkNotNull(modSession.host.resources)
                assertEquals(
                    "槽缺席 = 不注入（apiFor 保持磁盘通道）",
                    listOf("embed/readme.txt"),
                    resources.apiFor(RES_PKG).keys(),
                )
                assertEquals(
                    "from-disk-channel",
                    resources.apiFor(RES_PKG).open("embed/readme.txt")?.decodeToString(),
                )
            } finally {
                modSession.shutdown()
            }
        } finally {
            game.close()
        }
    }

    // ---- 夹具 ----

    /** 带段包（`mod.res`）：manifest 无 override，容器经生产三参 encode 面写入资源段。 */
    private fun writeResPackage(root: File, plain: ByteArray) {
        val rt2 = File(root, "mods/rt2")
        File(rt2, "$RES_PKG.manifest").writeBytes(
            ManifestCodec.encode(ModuleDescriptor(packageId = RES_PKG)),
        )
        val b = CodeBuilder()
        val entry = b.declareFunction("X", b.here(), arity = 0, slotCount = 1)
        b.emit(Opcode._RET, SlotAddr.NONE, 0, 0, 0)
        File(rt2, "$RES_PKG.erbm").writeBytes(
            ErbModuleContainer.encode(
                CompiledModule(
                    RES_PKG,
                    b.build(entry),
                    listOf(FuncMeta(index = 0, key = "X")),
                    emptyMap(),
                ),
                allowSuperCalls = true,
                resourceInputs = listOf(ErbResourceInput("embed/readme.txt", plain)),
            ),
        )
    }

    private fun writeDiskAsset(root: File, name: String, content: ByteArray) {
        val file = File(File(root, "mods/rt2"), RES_PKG + ModResourceStore.ASSET_DIR_SUFFIX + "/" + name)
        file.parentFile?.mkdirs()
        file.writeBytes(content)
    }

    private fun assertBytes(expected: ByteArray, actual: ByteArray?, message: String) {
        assertTrue(
            "$message（期望 ${expected.size} 字节，实为 ${actual?.size ?: "null"}）",
            actual != null && expected.contentEquals(actual),
        )
    }

    private companion object {
        const val RES_PKG = "mod.res"
    }
}
