package com.eratw.port.android

import com.kotera.port.core.mod.DeclaredPermissions
import com.kotera.port.core.mod.ModPermission
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * dex 包内 `manifest.json` 的 permissions 解析（路 B S4「只登记不强制」）。
 *
 * 两条判据分开钉：①**没有 permissions 的包与改前逐字段一致**（装载链要看的四个键不许被这个
 * 增量动到）；②各种声明形态（数组 / 分隔字符串 / 空数组 / 错类型 / 非字符串项 / 未知名字）都
 * 只影响 [DexPackageMeta.declaredPermissions]，不影响身份字段与入口——即「不拒包」。
 */
class ModDexPermissionsMetaTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val pkg = "com.example.demo"

    private val entry = "com.example.demo.DemoMod"

    private fun manifest(extra: String = ""): String =
        "{\"packageId\":\"" + pkg + "\",\"version\":\"1.2.3\",\"compiledSurface\":1," +
            "\"entrypoint\":\"" + entry + "\"" + extra + "}"

    private fun metaOf(json: String): DexPackageMeta = parseDexPackageMeta(json.toByteArray(Charsets.UTF_8))

    @Test
    fun `没有 permissions 字段时装载面四个键与改前一致`() {
        val meta = metaOf(manifest())
        assertEquals(pkg, meta.packageId)
        assertEquals("1.2.3", meta.version)
        assertEquals(1, meta.compiledSurface ?: -1)
        assertEquals(entry, meta.entrypoint)
        assertEquals(DeclaredPermissions.EMPTY, meta.declaredPermissions)
    }

    @Test
    fun `permissions 数组收进枚举且身份字段不变`() {
        val meta = metaOf(manifest(",\"permissions\":[\"network\",\"files\",\"future-cap\"]"))
        assertEquals(listOf(ModPermission.NETWORK, ModPermission.FILES), meta.declaredPermissions.known)
        assertEquals(listOf("future-cap"), meta.declaredPermissions.unknown)
        assertEquals(pkg, meta.packageId)
        assertEquals(entry, meta.entrypoint)
    }

    @Test
    fun `permissions 字符串形态按分隔符切分`() {
        val meta = metaOf(manifest(",\"permissions\":\"network, foreground_service\""))
        assertEquals(
            listOf(ModPermission.NETWORK, ModPermission.FOREGROUND_SERVICE),
            meta.declaredPermissions.known,
        )
    }

    @Test
    fun `空数组与错类型按未声明处理且不拒包`() {
        val extras = listOf(
            ",\"permissions\":[]",
            ",\"permissions\":7",
            ",\"permissions\":{}",
            ",\"permissions\":null",
            ",\"permissions\":\"\"",
        )
        for (extra in extras) {
            val meta = metaOf(manifest(extra))
            assertEquals("$extra 必须当未声明处理", DeclaredPermissions.EMPTY, meta.declaredPermissions)
            assertEquals("$extra 不许连坐身份字段", pkg, meta.packageId)
            assertEquals("$extra 不许连带入口", entry, meta.entrypoint)
        }
    }

    @Test
    fun `数组里的非字符串项丢弃而不是整条作废`() {
        val meta = metaOf(manifest(",\"permissions\":[\"network\",7,{\"a\":1},true]"))
        assertEquals(listOf(ModPermission.NETWORK), meta.declaredPermissions.known)
        assertTrue(meta.declaredPermissions.unknown.isEmpty())
        assertEquals(entry, meta.entrypoint)
    }

    @Test
    fun `坏 JSON 与缺条目仍是全 null 元数据`() {
        assertNull(parseDexPackageMeta(null).packageId)
        val broken = parseDexPackageMeta("{not json".toByteArray(Charsets.UTF_8))
        assertNull(broken.packageId)
        assertNull(broken.entrypoint)
        assertEquals(DeclaredPermissions.EMPTY, broken.declaredPermissions)
    }

    // -----------------------------------------------------------------
    // 设置页只读口：从产物 zip 直读声明（与装载链同一解析单源）
    // -----------------------------------------------------------------

    private fun zipFile(name: String, entries: Map<String, String>): File {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((entryName, payload) in entries) {
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(payload.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return temp.newFile(name).also { it.writeBytes(out.toByteArray()) }
    }

    @Test
    fun `从产物 zip 读到声明`() {
        val file = zipFile("a.mod", mapOf(DEX_MANIFEST_ENTRY_NAME to manifest(",\"permissions\":[\"audio\"]")))
        val declared = readDeclaredPermissions(file)
        assertNotNull(declared)
        assertEquals(listOf(ModPermission.AUDIO), declared?.known)
    }

    @Test
    fun `有 manifest 但没声明读成未声明而不是读不到`() {
        val declared = readDeclaredPermissions(zipFile("b.mod", mapOf(DEX_MANIFEST_ENTRY_NAME to manifest())))
        assertEquals(DeclaredPermissions.EMPTY, declared)
    }

    @Test
    fun `读不到时返回 null 而不是未声明`() {
        assertNull("没有产物", readDeclaredPermissions(null))
        assertNull("包内没有 manifest.json", readDeclaredPermissions(zipFile("c.mod", mapOf("other.txt" to "x"))))
        val garbage = temp.newFile("d.mod").also { it.writeBytes(byteArrayOf(1, 2, 3)) }
        assertNull("不是 zip 的字节", readDeclaredPermissions(garbage))
    }

    @Test
    fun `超过体积上限的产物按读不到处理而不是整包拉进堆`() {
        // 稀疏文件：只占目录项不占盘（判据是 length()，不读内容）。
        val huge = temp.newFile("e.mod")
        RandomAccessFile(huge, "rw").use { it.setLength(65L * 1024L * 1024L) }
        assertNull("超限产物", readDeclaredPermissions(huge))
    }
}
