package com.eratw.port.android

import com.kotera.port.core.save.SaveDiagnostics
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A-2 的第二半：事务过程残留（`<成员名>.<nano>.tmp` / `.bak`）的回收判据。
 *
 * 与资源面残留（`.assets.tmp-<nano>`）**形状不同**，故单独一张表、单独一条判据；这里钉四件事：
 * 1. 正式成员在场 + 过了时间窗 ⇒ 残留被清并留 `MOD_PKG_GC` 痕；
 * 2. 正式成员**不在场**（裸残留）⇒ 三条判据：`.tmp` 过 24 小时即清（暂存件无提交依据）；
 *    `.bak` 只在过 30 天窗**且该包在盘上已无任何成员**时判死，其余保留（旧版唯一副本安全线）；
 * 3. 名字形状不封闭（无 nano / nano 非数字 / 非成员后缀）⇒ 一律不碰；
 * 4. 目录里还有未收口 journal ⇒ 整轮跳过（回放没成功的现场不当垃圾清）。
 */
class ModTxResidueGcTest {

    private fun tempRoot(): File = Files.createTempDirectory("mod-tx-residue").toFile()

    private fun mods(root: File): File = File(root, "mods").apply { mkdirs() }

    private fun rt2(root: File): File = File(root, "mods/rt2").apply { mkdirs() }

    private fun age(file: File): File = agedBy(file, ModPackageInventory.RESIDUE_GC_MIN_AGE_MILLIS + 60_000L)

    /** 让 [file] 的 mtime 退到 [deltaMs] 毫秒之前（时间窗判据的注入面）。 */
    private fun agedBy(file: File, deltaMs: Long): File = file.apply {
        setLastModified(System.currentTimeMillis() - deltaMs)
    }

    private fun orphanBakWindow(): Long = ModRt2Paths.ORPHAN_BAK_GC_MIN_AGE_MILLIS

    private val packageId = "kojo-a1b2c3d4"

    private fun memberNames(): List<String> = ModPackageInventory.memberNames(packageId)

    /**
     * 造一个**完整包**（全部成员文件在场）。
     *
     * 必须完整：只有 `.sources` 的包会被 [ModPackageInventory.orphanishReason] 判成「缺容器与 manifest」
     * 的半成品并整套清掉，那样测的就不是残留清理而是孤儿判据了。
     */
    private fun livePackage(dir: File) {
        for (name in memberNames()) File(dir, name).writeText("LIVE")
    }

    private fun notesFor(name: String): List<String> =
        SaveDiagnostics.snapshot().filter { it.contains("MOD_PKG_GC") && it.contains(name) }

    // ------------------------------------------------------------------
    // 1. 正式成员在场 + 老残留 ⇒ 清掉并留痕
    // ------------------------------------------------------------------

    @Test
    fun `正式成员在场时——事务tmp与bak残留被清并留痕`() {
        SaveDiagnostics.clear()
        val root = tempRoot()
        val dir = rt2(root)
        livePackage(dir)
        val member = memberNames().first()
        val tmp = age(File(dir, "$member.111.tmp").apply { writeText("t") })
        val bak = age(File(dir, "$member.222.bak").apply { writeText("b") })

        ModPackageInventory.gcOrphans(dir, mods(root))

        assertFalse("tmp 残留应被清：$tmp", tmp.exists())
        assertFalse("bak 残留应被清：$bak", bak.exists())
        assertTrue("正式成员必须保留", File(dir, member).isFile)
        assertTrue("每件被清残留都要留痕：${notesFor(tmp.name)}", notesFor(tmp.name).isNotEmpty())
    }

    // ------------------------------------------------------------------
    // 2. 裸残留（正式名缺失）三条判据：旧 bak 判死 / 窗内保留 / 包还有成员时保留
    // ------------------------------------------------------------------

    @Test
    fun `裸bak——过30天窗且该包已无任何成员时判死清掉`() {
        SaveDiagnostics.clear()
        val root = tempRoot()
        val dir = rt2(root)
        val member = memberNames().first()
        val bak = agedBy(File(dir, "$member.333.bak").apply { writeText("ONLY-COPY") }, orphanBakWindow() + 60_000L)

        ModPackageInventory.gcOrphans(dir, mods(root))

        assertFalse("包已一点不剩、备份又超 30 天 ⇒ 已不可能组成可运行包，应清掉：$bak", bak.exists())
        assertTrue("清掉要留痕：${notesFor(bak.name)}", notesFor(bak.name).isNotEmpty())
    }

    @Test
    fun `裸bak——不足30天窗时保留（给玩家自己改名救回留余地）`() {
        SaveDiagnostics.clear()
        val root = tempRoot()
        val dir = rt2(root)
        val member = memberNames().first()
        // 过了 24h 在途窗、但远不足 30 天：必须按「旧版唯一副本」保留。
        val bak = agedBy(File(dir, "$member.444.bak").apply { writeText("ONLY-COPY") }, 2L * 24L * 60L * 60L * 1000L)

        ModPackageInventory.gcOrphans(dir, mods(root))

        assertTrue(".bak 不足 30 天必须保留", bak.isFile)
        assertTrue("不该留删除痕：${SaveDiagnostics.snapshot()}", notesFor(bak.name).isEmpty())
    }

    @Test
    fun `裸bak——该包在盘上还有别的成员时保留（包没删净，备份仍可能配回）`() {
        SaveDiagnostics.clear()
        val root = tempRoot()
        val dir = rt2(root)
        livePackage(dir)
        // 只缺覆盖侧车这一件可选件：包本身仍是完整包，不能因「包删净」判据把它的备份判死。
        File(dir, packageId + ModPackageInventory.ASSETMAP_EXTENSION).delete()
        val member = packageId + ModPackageInventory.ASSETMAP_EXTENSION
        val bak = agedBy(File(dir, "$member.555.bak").apply { writeText("OLD-ASSETMAP") }, orphanBakWindow() + 60_000L)

        ModPackageInventory.gcOrphans(dir, mods(root))

        assertTrue("包还有成员在场 ⇒ 备份不许按超期判死", bak.isFile)
        assertTrue("完整包必须保留", File(dir, packageId + ModPackageInventory.MODULE_EXTENSION).isFile)
    }

    @Test
    fun `裸tmp——过24小时在途窗即清（暂存件无提交依据）`() {
        SaveDiagnostics.clear()
        val root = tempRoot()
        val dir = rt2(root)
        val member = memberNames().first()
        val tmp = age(File(dir, "$member.666.tmp").apply { writeText("t") })

        ModPackageInventory.gcOrphans(dir, mods(root))

        assertFalse("暂存件没有 journal 就没有任何路径消费它，过在途窗即清", tmp.exists())
    }

    // ------------------------------------------------------------------
    // 2b. 整包删除时残留跟随清（半成品判死 / 显式卸载两条调用面）
    // ------------------------------------------------------------------

    @Test
    fun `半成品被判整包删——它的事务残留跟随清掉`() {
        SaveDiagnostics.clear()
        val root = tempRoot()
        val dir = rt2(root)
        // 缺 manifest 的 kojo- 包 = 半成品：包级判据整套删，残留不该留成孤儿。
        File(dir, packageId + ModPackageInventory.SOURCES_EXTENSION).writeText("A.ERB\n")
        File(dir, packageId + ModPackageInventory.MODULE_EXTENSION).writeText("HALF-BAKED")
        val moduleName = packageId + ModPackageInventory.MODULE_EXTENSION
        val residue = File(dir, "$moduleName.777.bak").apply { writeText("STAGE") }

        ModPackageInventory.gcOrphans(dir, mods(root))

        assertFalse("半成品容器应被删", File(dir, moduleName).exists())
        assertFalse("残留不该留成永久孤儿（窗内也要跟随包删除）", residue.exists())
    }

    @Test
    fun `整包删除跟随清残留——有未收口journal时整轮跳过`() {
        SaveDiagnostics.clear()
        val root = tempRoot()
        val dir = rt2(root)
        val moduleName = packageId + ModPackageInventory.MODULE_EXTENSION
        val residue = File(dir, "$moduleName.888.bak").apply { writeText("STAGE") }
        val journal = ModArtifactJournal.write(
            dir,
            ModArtifactJournal.Record(
                ModArtifactJournal.STATE_BEGIN,
                listOf(ModArtifactJournal.Entry(moduleName, "$moduleName.888.bak", hadOld = true)),
            ),
        )

        assertEquals("有 journal ⇒ 交给回放，跟随删除必须为 0", 0, cleanTransactionResiduesOf(dir, packageId))
        assertTrue("有 journal 时残留不许动", residue.isFile)

        journal.delete()
        assertEquals("无 journal ⇒ 整包删除跟随清残留", 1, cleanTransactionResiduesOf(dir, packageId))
        assertFalse("无 journal 时残留应被跟随清掉", residue.exists())
    }

    // ------------------------------------------------------------------
    // 3. 形状不封闭 ⇒ 不碰
    // ------------------------------------------------------------------

    @Test
    fun `形状不封闭——不误删`() {
        SaveDiagnostics.clear()
        val root = tempRoot()
        val dir = rt2(root)
        livePackage(dir)
        val member = memberNames().first()
        val survivors = listOf(
            "$member.tmp", // 没有 nano 段
            "$member..tmp", // nano 为空
            "$member.12a.tmp", // nano 非数字
            "$member.555.tmp.extra", // 后缀不封闭
            "eratw.foo.1.tmp", // 非 kojo- 成员
            "kojo-x.unknown.1.tmp", // 成员后缀不认识
        )
        for (name in survivors) age(File(dir, name).apply { writeText("x") })

        ModPackageInventory.gcOrphans(dir, mods(root))

        for (name in survivors) assertTrue("形状不封闭不许碰：$name", File(dir, name).isFile)
    }

    // ------------------------------------------------------------------
    // 4. 有未收口 journal ⇒ 先回放再判孤儿，包不被当半成品删
    // ------------------------------------------------------------------

    @Test
    fun `目录里有未收口journal时——先回放收口 完整包不被当半成品删`() {
        SaveDiagnostics.clear()
        val root = tempRoot()
        val dir = rt2(root)
        // 崩溃现场：容器与 manifest 已搬成 .bak、正式名缺失（正是「缺件」形状）。
        val moduleName = packageId + ModPackageInventory.MODULE_EXTENSION
        val manifestName = packageId + ModPackageInventory.MANIFEST_EXTENSION
        File(dir, "$moduleName.777.bak").writeText("OLD-MODULE")
        File(dir, "$manifestName.777.bak").writeText("OLD-MANIFEST")
        File(dir, packageId + ModPackageInventory.SOURCES_EXTENSION).writeText("src")
        val entries = listOf(
            ModArtifactJournal.Entry(moduleName, "$moduleName.777.bak", hadOld = true),
            ModArtifactJournal.Entry(manifestName, "$manifestName.777.bak", hadOld = true),
        )
        val journal = ModArtifactJournal.write(
            dir,
            ModArtifactJournal.Record(ModArtifactJournal.STATE_BEGIN, entries),
        )

        ModPackageInventory.gcOrphans(dir, mods(root))

        assertTrue("回放后容器必须回到正式名", File(dir, moduleName).isFile)
        assertTrue("回放后 manifest 必须回到正式名", File(dir, manifestName).isFile)
        assertFalse("journal 必须被回放收口", journal.exists())
        assertTrue("完整包不许被孤儿判据删掉", File(dir, packageId + ModPackageInventory.SOURCES_EXTENSION).isFile)
    }

    // ------------------------------------------------------------------
    // 5. 回归：资源面残留形状不受本次改动影响（两套形状不互相吞）
    // ------------------------------------------------------------------

    @Test
    fun `资源面残留形状照旧——不被事务残留判据抢走`() {
        SaveDiagnostics.clear()
        val root = tempRoot()
        val dir = rt2(root)
        val assetResidue = File(dir, "$packageId.assets.tmp-101").apply {
            mkdirs()
            File(this, "payload.bin").writeBytes(byteArrayOf(1))
            age(this)
        }

        ModPackageInventory.gcOrphans(dir, mods(root))

        assertFalse("资源面残留仍归资源面判据清理", assetResidue.exists())
        assertTrue(
            "留痕要说成资源面残留：${notesFor(assetResidue.name)}",
            notesFor(assetResidue.name).any { it.contains("资源面残留目录已删除") },
        )
    }
}
