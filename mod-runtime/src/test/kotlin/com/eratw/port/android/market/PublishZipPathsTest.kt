package com.eratw.port.android.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 发布侧 zip 形态规划的定向单测（零 IO）。
 *
 * 钉的是 2026-12-04 那个「选完口上 zip 什么反应都没有」的根因：发布面板原先只认市场容器
 * （`pack.json` + `files/…`），玩家手上真实的口上包是一层 `ERB` 目录加若干 .ERB 直接躺在 zip 根，于是
 * 一律被判「不像市场包」。这里逐形态钉住「内容根在哪、包内路径长什么样」。
 */
class PublishZipPathsTest {

    @Test
    fun `市场容器剥掉 files 前缀，清单不算内容`() {
        val plan = PublishZipPaths.plan(
            listOf("pack.json", "files/ERB/a.ERB", "files/CSV/b.csv"),
        )
        assertEquals("files", plan.root)
        assertEquals(listOf("ERB/a.ERB", "CSV/b.csv"), plan.files)
        assertEquals("pack.json", plan.manifest)
        // 读盘必须经 absolute 拼回内容根：直接 File(outDir, "ERB/a.ERB") 在有根形态上是空路径。
        assertEquals("files/ERB/a.ERB", PublishZipPaths.absolute(plan, "ERB/a.ERB"))
    }

    @Test
    fun `裸口上包原样当内容，ERB 语义目录不剥`() {
        val plan = PublishZipPaths.plan(listOf("ERB/a.ERB", "CSV/b.csv"))
        assertEquals("", plan.root)
        assertEquals(listOf("ERB/a.ERB", "CSV/b.csv"), plan.files)
        assertEquals(null, plan.manifest)
        assertEquals("ERB/a.ERB", PublishZipPaths.absolute(plan, "ERB/a.ERB"))

        // 只有一个 ERB 目录时也不能当「包装壳」剥掉：剥了会变成 a.ERB，装进游戏就错位。
        val single = PublishZipPaths.plan(listOf("ERB/a.ERB"))
        assertEquals("", single.root)
        assertEquals(listOf("ERB/a.ERB"), single.files)
    }

    @Test
    fun `单层包装目录剥掉，内容回到 ERB 层级`() {
        val plan = PublishZipPaths.plan(listOf("MY_KOJO/ERB/a.ERB", "MY_KOJO/CSV/b.csv"))
        assertEquals("MY_KOJO", plan.root)
        assertEquals(listOf("ERB/a.ERB", "CSV/b.csv"), plan.files)
        assertEquals("MY_KOJO/ERB/a.ERB", PublishZipPaths.absolute(plan, "ERB/a.ERB"))
    }

    @Test
    fun `包装壳里再套市场容器时内容根下探到壳内 files`() {
        val plan = PublishZipPaths.plan(
            listOf("OLD_PACK/pack.json", "OLD_PACK/files/ERB/a.ERB"),
        )
        assertEquals("OLD_PACK/files", plan.root)
        assertEquals(listOf("ERB/a.ERB"), plan.files)
        assertEquals("OLD_PACK/pack.json", plan.manifest)
        assertEquals("OLD_PACK/files/ERB/a.ERB", PublishZipPaths.absolute(plan, "ERB/a.ERB"))
    }

    @Test
    fun `压缩工具垃圾与根级清单都剔掉`() {
        val plan = PublishZipPaths.plan(
            listOf("__MACOSX/._a.ERB", ".DS_Store", "Thumbs.db", "pack.json", "ERB/a.ERB"),
        )
        assertEquals("", plan.root)
        assertEquals(listOf("ERB/a.ERB"), plan.files)
    }

    @Test
    fun `反斜杠与首尾斜杠归一，重复条目去重`() {
        val plan = PublishZipPaths.plan(
            listOf("\\ERB\\a.ERB", "/ERB/a.ERB/", "ERB/a.ERB"),
        )
        assertEquals("", plan.root)
        assertEquals(listOf("ERB/a.ERB"), plan.files)
    }

    @Test
    fun `空包给空规划，由调用侧翻成人话`() {
        val plan = PublishZipPaths.plan(listOf("", "/", "__MACOSX/._x"))
        assertTrue(plan.files.isEmpty())
    }
}
