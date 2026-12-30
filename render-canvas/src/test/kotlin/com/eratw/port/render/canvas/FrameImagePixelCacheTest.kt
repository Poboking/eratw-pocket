package com.kotera.port.render.canvas

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * `FrameImagePixelCache`（帧图片 RGBA 影子缓存）的预算/LRU/淘汰口径。
 *
 * 钉的是 2026-12-23 真机 OOM 的直接根因：旧实现把每张 sprite 整幅工作表转成 RGBA 后永久常驻
 * Java 堆、只有 detach 才清；现在必须按字节封顶，且淘汰只丢字节（调用方据 `get` 返回 null
 * 现算重传，不能出现「淘汰后永久缺图」）。
 */
class FrameImagePixelCacheTest {

    private fun bytes(size: Int, fill: Byte = 0): ByteArray = ByteArray(size) { fill }

    @Test
    fun evicts_least_recently_used_when_over_budget() {
        val cache = FrameImagePixelCache(budgetBytes = 10)
        cache.put(1L, bytes(4, 1))
        cache.put(2L, bytes(4, 2))
        assertEquals(8L, cache.snapshot().bytes)
        // 读一下 1：它变成最近使用，下一个淘汰的应是 2。
        assertNotNull(cache.get(1L))
        cache.put(3L, bytes(4, 3))
        assertNotNull(cache.get(1L))
        assertNull(cache.get(2L), "最久未用的 2 应被逐出")
        assertNotNull(cache.get(3L))
        val snap = cache.snapshot()
        assertEquals(8L, snap.bytes)
        assertEquals(2L, snap.entries)
        assertEquals(1L, snap.evictions)
    }

    @Test
    fun put_same_id_replaces_without_double_count() {
        val cache = FrameImagePixelCache(budgetBytes = 10)
        val first = bytes(4, 1)
        val second = bytes(6, 2)
        cache.put(7L, first)
        assertSame(first, cache.get(7L))
        cache.put(7L, second)
        assertSame(second, cache.get(7L))
        assertEquals(6L, cache.snapshot().bytes)
        assertEquals(1L, cache.snapshot().entries)
        assertEquals(0L, cache.snapshot().evictions)
    }

    @Test
    fun newest_entry_survives_even_if_single_entry_exceeds_budget() {
        val cache = FrameImagePixelCache(budgetBytes = 4)
        cache.put(1L, bytes(8))
        assertEquals(8L, cache.snapshot().bytes, "刚放入的条目不能被自己挤掉")
        assertEquals(1L, cache.snapshot().entries)
        cache.put(2L, bytes(4))
        assertNull(cache.get(1L))
        assertNotNull(cache.get(2L))
        assertEquals(4L, cache.snapshot().bytes)
        assertEquals(1L, cache.snapshot().evictions)
    }

    @Test
    fun clear_drops_bytes_and_resets_evictions() {
        val cache = FrameImagePixelCache(budgetBytes = 4)
        cache.put(1L, bytes(4))
        cache.put(2L, bytes(4))
        assertTrue(cache.snapshot().evictions == 1L)
        cache.clear()
        val snap = cache.snapshot()
        assertEquals(0L, snap.bytes)
        assertEquals(0L, snap.entries)
        assertEquals(0L, snap.evictions)
        assertNull(cache.get(1L))
    }

    @Test
    fun default_budget_is_bounded_32_mib() {
        assertEquals(32L * 1024L * 1024L, FrameImagePixelCache.DEFAULT_BUDGET_BYTES)
    }
}
