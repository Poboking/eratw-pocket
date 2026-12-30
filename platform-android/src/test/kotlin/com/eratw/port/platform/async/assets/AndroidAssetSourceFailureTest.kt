package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.resource.AssetKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [AndroidAssetSource] 失败路径与路径形态单测（ASYNC-C3 Source 端口补测）。
 *
 * 正常命中 / `..` 越根 / 未知 mount 诊断 / 缺失抛类型化异常在 [AndroidAssetSourceTest]；
 * 本类补：AssetBytesReader 抛异常折成 null（不穿透端口边界），以及绝对路径 / 盘符 / 冒号 /
 * 目录形态一律判缺失（路径安全复用 core-vm `SoundResourcePaths.resolve`）。
 */
class AndroidAssetSourceFailureTest {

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
    fun `AssetBytesReader 抛异常被折成 null 不穿透 readBytes 与 read`() {
        val reader = AssetBytesReader { throw RuntimeException("READER_BOOM") }
        val src = source(reader = reader)
        val key = AssetKey(AssetSourceMounts.ASSETS, "x.png")

        assertNull("reader 异常必须折成 null（不抛过端口边界）", src.readBytes(key))

        try {
            src.read(key)
            fail("core-async 非空 read 契约下应抛 AssetSourceNotFoundException")
        } catch (e: AssetSourceNotFoundException) {
            assertTrue(e.message!!.contains("assets::x.png"))
        }
    }

    @Test
    fun `绝对路径 盘符 冒号 目录形态 均判缺失 正常相对路径仍命中`() {
        val mods = temp.newFolder("mods")
        File(mods, "real.bin").writeBytes(byteArrayOf(1, 2, 3))
        File(mods, "subdir").mkdirs()
        val src = source(fileRoots = mapOf(AssetSourceMounts.MODS to mods))

        val badPaths = listOf(
            "/etc/passwd",          // 根相对绝对路径
            "\\Windows\\system32\\x", // Windows 反斜杠绝对路径
            "C:/Windows/x",        // 盘符
            "C:\\Windows\\x",       // 盘符 + 反斜杠
            "real.bin:stream",     // NTFS 数据流冒号
            "subdir/",              // 尾分隔符目录形态
            "subdir",               // 已存在目录（无尾分隔符，isFile=false）
        )
        badPaths.forEach { path ->
            assertNull("路径形态必须判缺失：$path",
                src.readBytes(AssetKey(AssetSourceMounts.MODS, path)))
        }

        assertArrayEquals(
            "正常相对路径必须仍能命中（回归）",
            byteArrayOf(1, 2, 3),
            src.readBytes(AssetKey(AssetSourceMounts.MODS, "real.bin")),
        )
    }
}
