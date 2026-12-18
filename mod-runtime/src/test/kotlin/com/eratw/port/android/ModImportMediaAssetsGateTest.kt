package com.eratw.port.android

import com.eratw.port.android.ModImportMediaAssets.MediaTarget
import com.eratw.port.android.ModImportMediaAssets.Staged
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files

/**
 * 媒体面就位闸定向用例：[Staged.commit] 在把文件移入 gameRoot 前做 canonical 前缀复核，
 * 与 writeEntry 同口径 fail-closed；合法嵌套路径行为不变。
 */
class ModImportMediaAssetsGateTest {

    private fun mkDir(prefix: String): File = Files.createTempDirectory(prefix).toFile()

    @Test
    fun `就位目标逃出 gameRoot 时 commit fail-closed 且不外泄文件`() {
        val gameRoot = mkDir("rv1b-root-")
        val rt2Dir = mkDir("rv1b-rt2-")
        val tmpDir = mkDir("rv1b-tmp-")
        val target = MediaTarget("pkg", "dir", gameRoot, rt2Dir)
        val escaped = listOf("../outside.png")
        val staged = Staged(tmpDir, target, "dir", escaped, 1)

        try {
            staged.commit()
            fail("逃逸路径应抛 IOException")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("媒体资源路径逃逸"))
        }

        assertFalse(File(gameRoot, "outside.png").exists())
        assertFalse(File(gameRoot.parentFile, "outside.png").exists())
    }

    @Test
    fun `合法嵌套路径就位成功且清单落盘`() {
        val gameRoot = mkDir("rv1b-root-")
        val rt2Dir = mkDir("rv1b-rt2-")
        val tmpDir = mkDir("rv1b-tmp-")
        val target = MediaTarget("pkg", "dir", gameRoot, rt2Dir)
        val relative = "resources/mod/dir/a.png"
        val source = File(tmpDir, relative)
        source.parentFile?.mkdirs()
        FileOutputStream(source).use { it.write("data".toByteArray()) }

        val staged = Staged(tmpDir, target, "dir", listOf(relative), 1)
        staged.commit()

        val placed = File(gameRoot, relative)
        assertTrue(placed.isFile)
        assertEquals("data", String(placed.readBytes()))
        val manifest = File(rt2Dir, "pkg.media")
        assertTrue(manifest.isFile)
        assertTrue(manifest.readText(Charsets.UTF_8).contains(relative))
    }
}
