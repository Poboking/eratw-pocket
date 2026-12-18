package com.eratw.port.platform.io

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [AtomicFile] 纯 JVM 单测：钉死「tmp+fsync+rename+bak」与「失败保留原档」两条验收。
 * 不碰 Android API（java.io / java.nio.file 在 JDK17 测试 JVM 上可用）。
 */
class AtomicFileTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    @Test
    fun `首次写入落正式档且不留 tmp 与 bak`() {
        val target = File(tmpDir.root, "save.sav")
        val bytes = "hello-save".toByteArray()

        val result = AtomicFile.write(target, bytes)

        assertTrue(target.isFile)
        assertArrayEquals(bytes, target.readBytes())
        assertFalse("成功后 tmp 必须清掉", File(tmpDir.root, "save.sav.tmp").exists())
        assertFalse("首次写没有旧档，不应产生 bak", File(tmpDir.root, "save.sav.bak").exists())
        assertFalse(result.replaced)
        assertEquals(null, result.backup)
    }

    @Test
    fun `覆盖写把上一版转成 bak 且正式档是新字节`() {
        val target = File(tmpDir.root, "save.sav")
        val oldBytes = "old-version".toByteArray()
        val newBytes = "new-version-bytes".toByteArray()
        AtomicFile.write(target, oldBytes)

        val result = AtomicFile.write(target, newBytes)

        assertArrayEquals(newBytes, target.readBytes())
        val bak = File(tmpDir.root, "save.sav.bak")
        assertTrue("旧档必须转成 .bak", bak.isFile)
        assertArrayEquals(oldBytes, bak.readBytes())
        assertTrue(result.replaced)
        assertEquals(bak, result.backup)
        assertFalse(File(tmpDir.root, "save.sav.tmp").exists())
    }

    @Test
    fun `tmp 写入失败时正式档保持不动`() {
        // 父路径是一个已存在的普通文件，导致「建目录 / 写 tmp」必然失败。
        val blocker = tmpDir.newFile("blocker")
        val target = File(blocker, "save.sav")
        val before = blocker.readBytes()

        val thrown = runCatching { AtomicFile.write(target, byteArrayOf(1, 2, 3)) }

        assertTrue("必须抛 IOException 而不是静默成功", thrown.isFailure)
        assertArrayEquals("阻断文件本身不得被改动", before, blocker.readBytes())
        assertFalse("失败不得产生正式档", target.exists())
    }

    @Test
    fun `rename 失败时原档保留且 tmp 被清理`() {
        // 把正式档做成一个目录：文件无法 rename 覆盖目录，Files.move 也会失败。
        val target = File(tmpDir.root, "save.sav")
        assertTrue(target.mkdir())
        val tmp = File(tmpDir.root, "save.sav.tmp")

        val thrown = runCatching { AtomicFile.write(target, byteArrayOf(9)) }

        assertTrue(thrown.isFailure)
        assertTrue("原目录必须原样保留", target.isDirectory)
        assertFalse("失败后 tmp 必须清理", tmp.exists())
    }
}
