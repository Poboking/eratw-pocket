package com.eratw.port.android

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 盘面热更新（MODHOT-1）纯判定层的定向判据：事件名 → packageId、包指纹、静默窗合并。
 *
 * 装配层（`ModDirWatch`）依赖 `FileObserver`/`SystemClock`，JVM 单测构造即 `Stub!`；
 * 它只剩「按 [ModDiskFingerprint] 与 [ModDirChangeTracker] 的结论入队」三步转发，由
 * `ModHotChangeWiringTest` 的源码门钉住，不在本类重复。
 */
class ModDirChangeTrackerTest {

    // ---- 事件名 → packageId ----

    @Test
    fun `事件名按已知后缀剥出 packageId`() {
        assertEquals("kojo-aaaa", ModDiskFingerprint.packageIdOf("kojo-aaaa.manifest"))
        assertEquals("kojo-aaaa", ModDiskFingerprint.packageIdOf("kojo-aaaa.erbm"))
        assertEquals("kojo-aaaa", ModDiskFingerprint.packageIdOf("kojo-aaaa.assets"))
        assertEquals("kojo-aaaa", ModDiskFingerprint.packageIdOf("kojo-aaaa.settings"))
        assertEquals("kojo-aaaa", ModDiskFingerprint.packageIdOf("kojo-aaaa.assetmap"))
        // 点号是 packageId 的合法字符：只能按后缀剥，不能按第一个点切。
        assertEquals("kojo-a.b", ModDiskFingerprint.packageIdOf("kojo-a.b.erbm"))
        // 最长后缀优先：`.sources.sha256` 不能被当成 `.sources` 的兄弟。
        assertEquals("kojo-a.b", ModDiskFingerprint.packageIdOf("kojo-a.b.sources.sha256"))
    }

    @Test
    fun `在途件与未知后缀不算任何包`() {
        assertNull(ModDiskFingerprint.packageIdOf(null))
        assertNull(ModDiskFingerprint.packageIdOf(""))
        assertNull(ModDiskFingerprint.packageIdOf(".journal"))
        assertNull(ModDiskFingerprint.packageIdOf("kojo-aaaa.erbm.tmp"))
        assertNull(ModDiskFingerprint.packageIdOf("kojo-aaaa.journal"))
        assertNull(ModDiskFingerprint.packageIdOf("kojo-aaaa.erbm.part"))
    }

    // ---- 静默窗合并 ----

    @Test
    fun `未过静默窗的包不交付`() {
        val tracker = ModDirChangeTracker(windowMs = 900L)
        assertEquals("kojo-a", tracker.onEvent("kojo-a.erbm", nowMs = 1_000L))
        assertTrue(tracker.drain(nowMs = 1_899L).isEmpty())
        assertEquals(listOf("kojo-a"), tracker.drain(nowMs = 1_900L))
        // 交付即清：同一包不会重复交付。
        assertTrue(tracker.drain(nowMs = 5_000L).isEmpty())
    }

    @Test
    fun `反复写只算一次并从最后一次事件起算窗口`() {
        val tracker = ModDirChangeTracker(windowMs = 900L)
        tracker.onEvent("kojo-a.manifest", nowMs = 0L)
        tracker.onEvent("kojo-a.erbm", nowMs = 500L)
        tracker.onEvent("kojo-a.assetmap", nowMs = 800L)
        assertEquals(setOf("kojo-a"), tracker.pending())
        assertTrue(tracker.drain(nowMs = 1_500L).isEmpty())
        assertEquals(listOf("kojo-a"), tracker.drain(nowMs = 1_700L))
    }

    @Test
    fun `多包各自独立结算`() {
        val tracker = ModDirChangeTracker(windowMs = 100L)
        tracker.onEvent("kojo-a.erbm", nowMs = 0L)
        tracker.onEvent("kojo-b.erbm", nowMs = 50L)
        assertEquals(listOf("kojo-a"), tracker.drain(nowMs = 101L))
        assertEquals(listOf("kojo-b"), tracker.drain(nowMs = 151L))
    }

    @Test
    fun `无关事件不占窗`() {
        val tracker = ModDirChangeTracker(windowMs = 10L)
        assertNull(tracker.onEvent("kojo-a.erbm.tmp", nowMs = 0L))
        assertTrue(tracker.pending().isEmpty())
        assertTrue(tracker.drain(nowMs = 100L).isEmpty())
    }

    @Test
    fun `clear 丢弃在窗事件`() {
        val tracker = ModDirChangeTracker(windowMs = 10L)
        tracker.onEvent("kojo-a.erbm", nowMs = 0L)
        tracker.clear()
        assertTrue(tracker.drain(nowMs = 1_000L).isEmpty())
    }

    // ---- 指纹与完整性 ----

    @Test
    fun `指纹随成员长度或修改时间变化`() {
        val dir = createTempDir("modhot-fp")
        try {
            File(dir, "kojo-a.manifest").writeText("manifest")
            File(dir, "kojo-a.erbm").writeText("erbm")
            val first = ModDiskFingerprint.of(dir, "kojo-a")
            assertEquals("盘面未动，指纹必须稳定", first, ModDiskFingerprint.of(dir, "kojo-a"))

            File(dir, "kojo-a.erbm").writeText("erbm-v2-longer")
            val second = ModDiskFingerprint.of(dir, "kojo-a")
            assertFalse("换了容器，指纹必须变", first == second)

            File(dir, "kojo-a.settings").writeText("k=v")
            assertFalse(
                "设置侧车也是盘面的一部分",
                second == ModDiskFingerprint.of(dir, "kojo-a"),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `缺容器或 manifest 判半成品`() {
        val dir = createTempDir("modhot-incomplete")
        try {
            File(dir, "kojo-a.manifest").writeText("manifest")
            assertFalse(ModDiskFingerprint.isComplete(dir, "kojo-a"))
            File(dir, "kojo-a.erbm").writeText("erbm")
            assertTrue(ModDiskFingerprint.isComplete(dir, "kojo-a"))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun createTempDir(prefix: String): File {
        val dir = File.createTempFile(prefix, "")
        require(dir.delete() && dir.mkdirs()) { "无法建临时目录：$dir" }
        dir.deleteOnExit()
        return dir
    }
}
