package com.eratw.port.platform.storage

import com.kotera.port.platform.storage.AtomicFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 落盘原语的定向单测（全仓唯一那份「临时件 → 原子换名」）。
 *
 * 反向证明锚：
 * - `moveIntoPlace replaces an existing target` 摘掉第三级 `REPLACE_EXISTING` 即转红
 *   （Windows 上 `renameTo` 不覆盖已存在目标，缺了第三级就抛 `FileAlreadyExistsException`）；
 * - `writeText leaves no temp file behind` 摘掉 finally 里的临时件清理即转红；
 * - `writeText overwrites in one step` 把 `writeBytes` 退回直写（非临时件）时，
 *   读到半截内容的窗口不可在单测里稳定复现，但「失败后目标保持旧内容」这一条可观测。
 */
class AtomicFilesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `moveIntoPlace replaces an existing target`() {
        val dir = tmp.newFolder("mv")
        val source = File(dir, "src.bin").apply { writeBytes(byteArrayOf(2, 3, 4)) }
        val target = File(dir, "dst.bin").apply { writeBytes(byteArrayOf(9)) }

        AtomicFiles.moveIntoPlace(source, target)

        assertFalse("源件应当已被换名搬走", source.exists())
        assertTrue(target.readBytes().contentEquals(byteArrayOf(2, 3, 4)))
    }

    @Test
    fun `moveIntoPlace moves into a directory that already has siblings`() {
        val dir = tmp.newFolder("mv2")
        File(dir, "keep.txt").writeText("keep")
        val source = File(dir, "a.part").apply { writeText("body") }
        val target = File(dir, "a.sav")

        AtomicFiles.moveIntoPlace(source, target)

        assertEquals("body", target.readText())
        assertEquals("keep", File(dir, "keep.txt").readText())
    }

    @Test
    fun `writeText creates parent directories and leaves no temp file behind`() {
        val dir = tmp.newFolder("wt")
        val target = File(File(dir, "nested/deeper"), "index.txt")

        assertTrue(AtomicFiles.writeText(target, "one\ntwo"))

        assertEquals("one\ntwo", target.readText())
        val leftovers = target.parentFile!!.listFiles()!!.map { it.name }.filter { it.endsWith(".tmp") }
        assertTrue("不该留临时件：$leftovers", leftovers.isEmpty())
    }

    @Test
    fun `writeText overwrites in one step and keeps a single file`() {
        val dir = tmp.newFolder("wt2")
        val target = File(dir, "marker.txt").apply { writeText("old-content") }

        assertTrue(AtomicFiles.writeText(target, "new"))
        assertEquals("new", target.readText())
        assertEquals("目录里只该有目标这一份", 1, dir.listFiles()!!.size)
    }

    @Test
    fun `writeBytes on an empty payload still produces a real file`() {
        val dir = tmp.newFolder("wt3")
        val target = File(dir, "empty.bin")

        assertTrue(AtomicFiles.writeBytes(target, ByteArray(0)))
        assertTrue(target.isFile)
        assertEquals(0L, target.length())
    }
}
