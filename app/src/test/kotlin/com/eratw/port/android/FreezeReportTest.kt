package com.eratw.port.android

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DAY4-FREEZE 取证文件的形状与滚动单测（纯 JVM：只用 `java.io.File`，不碰 Android API）。
 *
 * 钉三件事：
 * 1. **七节齐全**：缺读数写 `?`，不许留空行（空行读起来像「采到了但没内容」）；
 * 2. **截断可见**：超过 [FreezeReport.MAX_BYTES] 必须带 `truncated` 标记，不静默丢内容；
 * 3. **滚动**：目录内只留最新 [FreezeReport.MAX_FILES] 份，`.tmp` 残留清掉。
 */
class FreezeReportTest {

    private fun tempDir(): File =
        File.createTempFile("freeze-test", "").let { f ->
            f.delete()
            f.mkdirs()
            f
        }

    @Test
    fun `七节齐全时按固定顺序渲染且首行带墙钟与冻结时长`() {
        val text = FreezeReport.render(
            wallClockMs = 1_700_000_000_000L,
            atMs = 123_456L,
            uiAgeMs = 1_800L,
            sections = FreezeReport.Sections(
                timeline = listOf("day=4 turn=settle"),
                mainThread = listOf("main state=RUNNABLE | a <- b"),
                vm = listOf("eratw-vm state=WAITING | c"),
                decode = listOf("dec=12 rep=1 pend=0"),
                memory = listOf("heap 420/512 (82%)"),
                gc = listOf("gc count=41 timeMs=8120"),
                threads = listOf("main state=RUNNABLE | a"),
            ),
        )
        assertTrue("首行必须是报告标题", text.startsWith(FreezeReport.HEADER))
        assertTrue("首行要带墙钟/相对时刻/冻结时长", text.contains("wall=1700000000000 atMs=123456 uiFrozen=1800ms"))
        var lastIndex = -1
        for (name in FreezeReport.SECTION_NAMES) {
            val at = text.indexOf("[$name]")
            assertTrue("缺节：$name", at > lastIndex)
            lastIndex = at
        }
        assertTrue(text.contains("day=4 turn=settle"))
        assertTrue(text.contains("gc count=41 timeMs=8120"))
    }

    @Test
    fun `没有读数的节写问号而不是留空行`() {
        val text = FreezeReport.render(
            wallClockMs = 1L,
            atMs = 2L,
            uiAgeMs = 3L,
            sections = FreezeReport.Sections(timeline = listOf("day=?"), memory = listOf("  ")),
        )
        val memorySection = text.substringAfter("[内存]")
        val gcSection = memorySection.substringAfter("[GC]")
        assertTrue("空节必须写 ?", memorySection.lines().any { it.trim() == "?" })
        assertTrue("GC 没采也必须写 ?", gcSection.lines().any { it.trim() == "?" })
    }

    @Test
    fun `超过体积上限要截断并显式标注`() {
        val huge = (1..5_000).map { "thread-$it state=RUNNABLE | a <- b <- c" }
        val text = FreezeReport.render(1L, 2L, 3L, FreezeReport.Sections(threads = huge))
        assertTrue("必须标 truncated", text.endsWith("truncated\n"))
        // 上限是 **UTF-8 字节**：中文线程名 1 char 3 B，按 char 算会把 64 KB 放大三倍。
        val bytes = text.toByteArray(Charsets.UTF_8).size
        assertTrue("截断后字节数不得超上限：$bytes", bytes <= FreezeReport.MAX_BYTES)
    }

    @Test
    fun `中文多的报告也按字节截而不是按字符截`() {
        // 每行 40 个汉字 ≈ 121 B；2_000 行 ≈ 242 KB，若按 char 截只有 64 K char 的 1/3 量级，
        // 这条用例存在的意义就是钉住「64 KB 是字节帽」。
        val huge = (1..2_000).map { "线程-$it 状态=运行中 栈帧=甲 乙 丙 丁 戊 己 庚 辛" }
        val text = FreezeReport.render(1L, 2L, 3L, FreezeReport.Sections(threads = huge))
        assertTrue("必须标 truncated", text.endsWith("truncated\n"))
        assertTrue(
            "中文行的字节数必须仍在上限内：${text.toByteArray(Charsets.UTF_8).size}",
            text.toByteArray(Charsets.UTF_8).size <= FreezeReport.MAX_BYTES,
        )
    }

    @Test
    fun `写盘后目录只留最新八份且 tmp 被清掉`() {
        val dir = tempDir()
        try {
            for (i in 1..12) {
                val f = FreezeReport.write(dir, "report-$i", wallClockMs = 1_000L + i)
                assertNotNull("第 $i 份必须写成功", f)
                // 人工把 mtime 拉开，保证「最新」判据可预测（同毫秒写入时 mtime 可能相同）。
                f!!.setLastModified(1_000_000L + i)
            }
            File(dir, "freeze-dead.tmp").writeText("junk")
            FreezeReport.prune(dir)
            assertEquals(FreezeReport.MAX_FILES, FreezeReport.count(dir))
            assertTrue("最旧的应被删", !File(dir, "freeze-1001.txt").exists())
            assertTrue("tmp 必须清掉", !File(dir, "freeze-dead.tmp").exists())
            assertTrue("最新的必须还在", File(dir, "freeze-1012.txt").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `目录不可写时返回空而不抛`() {
        val notADir = File.createTempFile("freeze-file", ".txt")
        try {
            assertNull("不可写时必须返回空值而不是抛", FreezeReport.write(notADir, "x", 1L))
        } finally {
            notADir.delete()
        }
    }
}
