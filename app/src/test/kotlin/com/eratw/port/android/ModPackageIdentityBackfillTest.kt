package com.eratw.port.android

import com.kotera.port.core.patch.ManifestCodec
import com.kotera.port.core.patch.ModuleDescriptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * C1 老盘身份台账回填（[ModPackageIdentityBackfill]）：C1 之前装的包没有 `.packid`，
 * 靠盘上残留的作者身份证据补写一次，让「作者改名重导」能落回老身份。
 *
 * 钉六件事：
 * 1. `.codeid`（代码包运行期身份）⇒ 回填；
 * 2. 纯资源载体 manifest 的 `displayName` + 磁盘身份交叉验证 ⇒ 回填；
 * 3. 普通 ERB 口上老包（无任何作者身份证据）⇒ 不回填（`packageId` 是磁盘身份，不能冒充当自述名）；
 * 4. 载体 `displayName` 与磁盘身份对不上 ⇒ 不猜；
 * 5. 自述名不唯一 / 台账已指向别的盘上身份 ⇒ 都不动盘；
 * 6. 幂等：第二次跑返回 0；且回填后 [ModPackageIdentity.resolve] 能落回老身份。
 */
class ModPackageIdentityBackfillTest {

    private fun tempDir(): File = Files.createTempDirectory("eratw-c1-backfill").toFile()

    private fun rt2In(root: File): File = File(File(root, "mods"), "rt2").apply { mkdirs() }

    private val declared = "eratw.legacy"

    private fun manifest(diskId: String, displayName: String = ""): ByteArray =
        ManifestCodec.encode(ModuleDescriptor(packageId = diskId, version = "1", displayName = displayName))

    private fun writeManifest(dir: File, diskId: String, displayName: String = "") {
        File(dir, diskId + ModPackageInventory.MANIFEST_EXTENSION).writeBytes(manifest(diskId, displayName))
    }

    private fun packIdOf(dir: File, diskId: String): String? =
        ModPackageIdentity.readDeclaredId(dir, diskId)

    // ------------------------------------------------------------------ 1. codeid 回填

    @Test
    fun `代码包老盘缺少台账——按codeid回填自述包名`() {
        val dir = rt2In(tempDir())
        val diskId = "kojo-a1b2c3d4"
        writeManifest(dir, diskId)
        ModCodeIdentity.write(dir, diskId, declared)

        assertEquals("应回填 1 条", 1, ModPackageIdentityBackfill.run(dir))
        assertEquals("台账内容 = codeid 声明的运行期身份", declared, packIdOf(dir, diskId))
    }

    // ------------------------------------------------------------------ 2. 载体 displayName 回填

    @Test
    fun `纯资源载体老盘缺少台账——按manifest自述名回填`() {
        val dir = rt2In(tempDir())
        // 载体磁盘身份 = 自述名的派生哈希（导入链口径）；交叉验证才允许回填。
        val diskId = ModPackageIds.forDeclaredPackageId(declared)
        writeManifest(dir, diskId, displayName = declared)
        File(dir, diskId + ModPackageInventory.SOURCES_EXTENSION).writeText("")
        File(dir, diskId + ModPackageInventory.ASSET_DIR_SUFFIX).mkdirs()

        assertEquals(1, ModPackageIdentityBackfill.run(dir))
        assertEquals(declared, packIdOf(dir, diskId))
    }

    // ------------------------------------------------------------------ 3. 普通老包不回填

    @Test
    fun `普通ERB老包没有作者身份证据——不回填`() {
        val dir = rt2In(tempDir())
        val diskId = "kojo-b2c3d4e5"
        writeManifest(dir, diskId)
        File(dir, diskId + ModPackageInventory.SOURCES_EXTENSION).writeText("A.ERB\n")
        File(dir, diskId + ModPackageInventory.MODULE_EXTENSION).writeText("x")

        assertEquals(0, ModPackageIdentityBackfill.run(dir))
        assertNull("manifest.packageId 是磁盘身份，不能冒充作者自述名", packIdOf(dir, diskId))
    }

    // ------------------------------------------------------------------ 4. 交叉验证不过不回填

    @Test
    fun `载体显示名与磁盘身份对不上——不猜不回填`() {
        val dir = rt2In(tempDir())
        val diskId = "kojo-c3d4e5f6"
        // displayName 是自述名，但磁盘身份不是它的派生哈希 ⇒ 侧车被改过 / 手放件。
        writeManifest(dir, diskId, displayName = declared)
        File(dir, diskId + ModPackageInventory.SOURCES_EXTENSION).writeText("")
        File(dir, diskId + ModPackageInventory.ASSET_DIR_SUFFIX).mkdirs()

        assertEquals(0, ModPackageIdentityBackfill.run(dir))
        assertNull(packIdOf(dir, diskId))
    }

    // ------------------------------------------------------------------ 5. 唯一性

    @Test
    fun `两个老包自述同名——都不回填（身份唯一性不猜）`() {
        val dir = rt2In(tempDir())
        val first = "kojo-d4e5f6a7"
        val second = "kojo-e5f6a7b8"
        for (diskId in listOf(first, second)) {
            writeManifest(dir, diskId)
            ModCodeIdentity.write(dir, diskId, declared)
        }

        assertEquals(0, ModPackageIdentityBackfill.run(dir))
        assertNull(packIdOf(dir, first))
        assertNull(packIdOf(dir, second))
    }

    @Test
    fun `自述名已被别的盘上身份占用——不覆盖`() {
        val dir = rt2In(tempDir())
        val mapped = "kojo-f6a7b8c9"
        val stale = "kojo-a7b8c9d0"
        ModPackageIdentity.record(dir, mapped, declared)
        writeManifest(dir, stale)
        ModCodeIdentity.write(dir, stale, declared)

        assertEquals(0, ModPackageIdentityBackfill.run(dir))
        assertEquals("既有台账仍是自述名 → 原盘上身份", declared, packIdOf(dir, mapped))
        assertNull(packIdOf(dir, stale))
    }

    // ------------------------------------------------------------------ 6. 幂等 + 与 resolve 接线

    @Test
    fun `回填幂等——第二次跑不再写盘`() {
        val dir = rt2In(tempDir())
        val diskId = "kojo-b8c9d0e1"
        writeManifest(dir, diskId)
        ModCodeIdentity.write(dir, diskId, declared)

        assertEquals(1, ModPackageIdentityBackfill.run(dir))
        assertEquals("已有台账 ⇒ 第二次 0", 0, ModPackageIdentityBackfill.run(dir))
    }

    @Test
    fun `回填后resolve落回老身份——改名重导不再派新生份`() {
        val dir = rt2In(tempDir())
        val oldDiskId = "kojo-c9d0e1f2"
        writeManifest(dir, oldDiskId)
        File(dir, oldDiskId + ModPackageInventory.SOURCES_EXTENSION).writeText("OLD.ERB\n")
        ModCodeIdentity.write(dir, oldDiskId, declared)

        // resolve 内部先回填台账，再按自述名命中 ⇒ 应复用老盘上身份，而不是落到本次内容哈希。
        val resolution = ModPackageIdentity.resolve(
            rt2Dir = dir,
            contentId = "kojo-deadbeef",
            declaredId = declared,
            sourceNames = listOf("RENAMED.ERB"),
        )
        val resolved = resolution as? ModPackageIdentity.Resolution.Resolved
            ?: throw AssertionError("应落定身份，实为 $resolution")
        assertEquals("必须复用老盘上身份", oldDiskId, resolved.diskId)
        assertTrue("复用命中 ⇒ reused = true", resolved.reused)
        assertEquals("resolve 顺手把台账补上了", declared, packIdOf(dir, oldDiskId))
    }

    @Test
    fun `无rt2目录——安全返回0`() {
        val missing = File(tempDir(), "no-such-rt2")
        assertEquals(0, ModPackageIdentityBackfill.run(missing))
        assertFalse(missing.exists())
    }
}
