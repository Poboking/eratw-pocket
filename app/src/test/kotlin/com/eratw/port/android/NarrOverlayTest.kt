package com.eratw.port.android

import com.eratw.port.android.narr.NarrOverlay
import com.eratw.port.android.narr.NarrPretranslation
import com.eratw.port.android.narr.NarrTranslationCache
import com.eratw.port.android.narr.NarrTranslator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 叙事译文叠层链路测试（NARR-1 批次 2b/2c = CONTRACT-NARR1-FAMILY 批次 2 判据）。
 *
 * 钉四件事：① 叠层命中/miss 语义（miss = null 放行原串，离线档静默回退链活）；
 * ② 缓存按包隔离（分片查询与 evict 语义）+ 合并视图供热路径 O(1) 查询；
 * ③ 导入期批量预译填充口（OfflineTranslator 恒零填充 = 显式 no-op，链路通电但线上零行为）；
 * ④ 空串译文不计入 + evict 后合并视图同步摘键（仅本包持有的键）。
 */
class NarrOverlayTest {

    @Test
    fun `叠层命中返回译文 miss 返回 null`() {
        val cache = NarrTranslationCache()
        val overlay = NarrOverlay(cache)
        cache.fill("pkg.kojo", mapOf("原文片段" to "译文片段"))

        assertEquals("命中 = 译文", "译文片段", overlay.apply("原文片段"))
        assertNull("miss = null（引擎放行原串）", overlay.apply("没有的原文"))
    }

    @Test
    fun `缓存按包隔离 evict 后合并视图同步摘键`() {
        val cache = NarrTranslationCache()
        cache.fill("pkg.kojo", mapOf("原文" to "甲包译文"))
        cache.fill("pkg.other", mapOf("原文" to "乙包译文"))

        // 分片查询按包隔离；合并视图（热路径）见到的是任一包的译文（键 = 完整原文，语义无歧义）。
        assertEquals("甲包译文", cache.lookup("pkg.kojo", "原文"))
        assertEquals("乙包译文", cache.lookup("pkg.other", "原文"))
        assertEquals(2, cache.sizeOf("pkg.kojo") + cache.sizeOf("pkg.other"))

        // evict 甲包：合并视图仍持有乙包的键（另一包还持有 ⇒ 不摘）。
        cache.evict("pkg.kojo")
        assertNull("甲包分片已摘", cache.lookup("pkg.kojo", "原文"))
        assertEquals("乙包仍持有", "乙包译文", cache.lookupAny("原文"))

        // evict 乙包：最后持有者摘除 ⇒ 合并视图清键，叠层回退原文。
        cache.evict("pkg.other")
        assertNull("卸载即回退", NarrOverlay(cache).apply("原文"))
    }

    @Test
    fun `离线档预译恒零填充 静默回退链通电`() {
        val cache = NarrTranslationCache()
        val filled = NarrPretranslation.fill(
            cache,
            "pkg.kojo",
            setOf("油炸跳蛋的原文", "另一条原文"),
            NarrTranslator.Offline(),
        )

        assertEquals("离线档 = 恒 miss，零填充", 0, filled)
        assertEquals(0, cache.sizeOf("pkg.kojo"))
        assertNull("静默回退：线上零行为", NarrOverlay(cache).apply("油炸跳蛋的原文"))
    }

    @Test
    fun `预译填充后叠层命中 批量缺失项不入缓存`() {
        val cache = NarrTranslationCache()
        val filled = NarrPretranslation.fill(
            cache,
            "pkg.kojo",
            setOf("条目甲", "条目乙", "条目丙"),
            NarrTranslator { originals ->
                mapOf("条目甲" to "译文甲", "条目乙" to "")
            },
        )

        assertEquals("空串译文不计入（空 = 忽略语义）", 1, filled)
        assertEquals(1, cache.sizeOf("pkg.kojo"))
        assertEquals("译文甲", NarrOverlay(cache).apply("条目甲"))
        assertNull("空串译文 = miss 回退原文", NarrOverlay(cache).apply("条目乙"))
        assertNull("翻译器缺席项 = miss", NarrOverlay(cache).apply("条目丙"))
    }

    @Test
    fun `clear 全清`() {
        val cache = NarrTranslationCache()
        cache.fill("pkg.kojo", mapOf("原文" to "译文"))
        cache.fill("pkg.other", mapOf("原文二" to "译文乙"))
        cache.clear()

        assertEquals(0, cache.sizeOf("pkg.kojo") + cache.sizeOf("pkg.other"))
        assertTrue("合并视图同步清空", cache.lookupAny("原文") == null && cache.lookupAny("原文二") == null)
    }
}
