package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.resource.AssetKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [AndroidAssetSource] 纯 JVM 单测（ASYNC-C2 Source 端口）。
 *
 * AssetManager 不可在纯 JVM 构造，故 assets 分支经 [AssetBytesReader] 假实现注入；
 * 文件系统分支用 TemporaryFolder 真盘。覆盖：FS 命中 / 缺失返回 null 不抛、
 * mount 路由到 assets 与 file 两条分支、未知 mount 诊断、路径穿越拒绝。
 */
class AndroidAssetSourceTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val diagnostics = mutableListOf<String>()

    private fun source(
        reader: AssetBytesReader? = null,
        fileRoots: Map<String, File> = emptyMap(),
    ): AndroidAssetSource = AndroidAssetSource(
        assetReader = reader,
        fileRoots = fileRoots,
        diagnosticSink = { diagnostics += it },
    )

    @Test
    fun `文件系统源命中 返回字节`() {
        val mods = temp.newFolder("mods")
        val file = File(mods, "sub/a.bin")
        file.parentFile.mkdirs()
        val payload = byteArrayOf(1, 2, 3, 4)
        file.writeBytes(payload)

        val src = source(fileRoots = mapOf(AssetSourceMounts.MODS to mods))
        val got = src.readBytes(AssetKey(AssetSourceMounts.MODS, "sub/a.bin"))

        assertArrayEquals(payload, got)
    }

    @Test
    fun `文件系统源缺失 readBytes 返回 null 且 read 抛类型化异常不穿透`() {
        val mods = temp.newFolder("mods")
        val src = source(fileRoots = mapOf(AssetSourceMounts.MODS to mods))

        assertNull("缺失文件 readBytes 必须返回 null（不抛）",
            src.readBytes(AssetKey(AssetSourceMounts.MODS, "nope.bin")))

        try {
            src.read(AssetKey(AssetSourceMounts.MODS, "nope.bin"))
            fail("core-async 非空 read 契约下缺失应抛 AssetSourceNotFoundException")
        } catch (e: AssetSourceNotFoundException) {
            assertTrue(e.message!!.contains("mods::nope.bin"))
        }
    }

    @Test
    fun `assets mount 路由到 AssetManager reader`() {
        val payload = "apk-bytes".toByteArray()
        val reader = AssetBytesReader { path -> if (path == "x.png") payload else null }
        // 即使 fileRoots 里也有 assets 目录，assets mount 必须优先走 reader。
        val assetsDir = temp.newFolder("assets")
        val src = source(
            reader = reader,
            fileRoots = mapOf(AssetSourceMounts.ASSETS to assetsDir),
        )

        val got = src.read(AssetKey(AssetSourceMounts.ASSETS, "x.png"))
        assertArrayEquals(payload, got)
    }

    @Test
    fun `assets 源未装配或缺失 返回 null 不抛`() {
        val src = source(reader = null)
        assertNull(src.readBytes(AssetKey(AssetSourceMounts.ASSETS, "missing.png")))
        assertTrue("未装配 AssetManager 应记诊断", diagnostics.any { it.contains("未装配 AssetManager") })

        val reader = AssetBytesReader { null }
        val src2 = source(reader = reader)
        assertNull(src2.readBytes(AssetKey(AssetSourceMounts.ASSETS, "missing.png")))
    }

    @Test
    fun `未知 mount 返回 null 并诊断 不假装命中`() {
        val src = source(fileRoots = emptyMap())
        val key = AssetKey("weird-mount", "a.bin")

        assertNull(src.readBytes(key))
        assertTrue(diagnostics.any { it.contains("未知 mount=weird-mount") })
    }

    @Test
    fun `文件系统路径穿越被拒绝 不读根外文件`() {
        val mods = temp.newFolder("mods")
        val outside = File(temp.root, "escape.txt")
        outside.writeText("secret")
        val src = source(fileRoots = mapOf(AssetSourceMounts.MODS to mods))

        val got = src.readBytes(AssetKey(AssetSourceMounts.MODS, "../escape.txt"))

        assertNull("逃出 mods 根的相对路径必须判缺失", got)
        assertEquals("根外文件不得被读取/改动", "secret", outside.readText())
    }

    @Test
    fun `patch 与 resources 挂载各自路由到对应文件根`() {
        val patch = temp.newFolder("patch")
        val resources = temp.newFolder("resources")
        File(patch, "p.dat").writeBytes(byteArrayOf(9))
        File(resources, "r.dat").writeBytes(byteArrayOf(8))

        val src = source(
            fileRoots = mapOf(
                AssetSourceMounts.PATCH to patch,
                AssetSourceMounts.RESOURCES to resources,
            ),
        )

        assertArrayEquals(byteArrayOf(9), src.readBytes(AssetKey(AssetSourceMounts.PATCH, "p.dat")))
        assertArrayEquals(byteArrayOf(8), src.readBytes(AssetKey(AssetSourceMounts.RESOURCES, "r.dat")))
        assertFalse("未配置的 sound 根应缺失",
            src.readBytes(AssetKey(AssetSourceMounts.SOUND, "s.wav")) != null)
    }
}
