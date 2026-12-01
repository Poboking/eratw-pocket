package com.eratw.port.platform.image

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val UNIT_BYTES = 8
private const val MIB = 1024 * 1024
private const val FAILURE_TTL_MS = 1_000L
private const val RECYCLE_GRACE_MS = 1_000L

/**
 * `SpriteThumbCache` 的纯 JVM 契约测试：用 String 当缓存对象，不碰真 Bitmap。
 *
 * 覆盖点：LOD 键隔离、按字节预算逐出、延迟回收的 grace 边界、失败负缓存 TTL、
 * worker 懒启动、trim 清空 + 延迟回收、默认预算夹紧、inSampleSize 采样算子的下界语义，
 * 以及逐出监听器（键与次数、trim / close 触发、监听器异常隔离、移除后不再收到）。
 */
class SpriteThumbCacheTest {
    @Test
    fun `同资源不同 LOD 各自解码一次且互不共用`() {
        val calls = ConcurrentHashMap<ThumbKey, AtomicInteger>()
        val cache = SpriteThumbCache<String>(
            maxBytes = 1_000_000,
            decoder = countingDecoder(calls),
            clockMs = { 0L },
        )
        assertNull(cache.get("body", 64))
        assertNull(cache.get("body", 128))
        assertTrue("队列必须排空", cache.awaitIdleForTest())
        assertEquals(1, calls[ThumbKey("body", 64)]?.get() ?: 0)
        assertEquals(1, calls[ThumbKey("body", 128)]?.get() ?: 0)
        assertEquals("value-body-64", cache.peek("body", 64))
        assertEquals("value-body-128", cache.peek("body", 128))
        cache.close()
    }

    @Test
    fun `按字节预算逐出且守住上限`() {
        val cache = SpriteThumbCache<String>(
            maxBytes = 100,
            decoder = ThumbDecoder { resource, _ -> ThumbDecoded(resource, 60) },
            clockMs = { 0L },
        )
        assertNull(cache.get("old", 64))
        assertTrue(cache.awaitIdleForTest())
        assertEquals(60, cache.cacheBytes())
        assertNull(cache.get("fresh", 64))
        assertTrue(cache.awaitIdleForTest())
        assertTrue("预算必须守住", cache.cacheBytes() <= 100)
        assertEquals(60, cache.cacheBytes())
        assertNull("旧条目被逐出", cache.peek("old", 64))
        assertEquals("fresh", cache.peek("fresh", 64))
        cache.close()
    }

    @Test
    fun `逐出不立即回收过 grace 后才交 recycler`() {
        var now = 0L
        val recycled = CopyOnWriteArrayList<String>()
        val cache = SpriteThumbCache<String>(
            maxBytes = 100,
            decoder = ThumbDecoder { resource, _ -> ThumbDecoded(resource, 60) },
            recycler = { recycled += it },
            clockMs = { now },
        )
        assertNull(cache.get("first", 64))
        assertTrue(cache.awaitIdleForTest())
        assertNull(cache.get("second", 64))
        assertTrue(cache.awaitIdleForTest())
        assertEquals("逐出不得当场回收", 0, recycled.size)
        cache.drainRecycles()
        assertEquals("grace 未过不回收", 0, recycled.size)
        now = RECYCLE_GRACE_MS - 1
        cache.drainRecycles()
        assertEquals("差 1ms 仍不回收", 0, recycled.size)
        now = RECYCLE_GRACE_MS
        cache.drainRecycles()
        assertEquals(listOf("first"), recycled.toList())
        cache.close()
    }

    @Test
    fun `失败负缓存 TTL 内不重复解码`() {
        var now = 0L
        val calls = AtomicInteger()
        val cache = SpriteThumbCache<String>(
            maxBytes = 1_000_000,
            decoder = ThumbDecoder { _, _ ->
                calls.incrementAndGet()
                null
            },
            clockMs = { now },
        )
        assertNull(cache.get("broken", 64))
        assertTrue(cache.awaitIdleForTest())
        assertEquals(1, calls.get())
        now = FAILURE_TTL_MS - 1
        assertNull(cache.get("broken", 64))
        assertTrue(cache.awaitIdleForTest())
        assertEquals("TTL 内不再入队", 1, calls.get())
        now = FAILURE_TTL_MS
        assertNull(cache.get("broken", 64))
        assertTrue(cache.awaitIdleForTest())
        assertEquals("TTL 过后允许重试", 2, calls.get())
        cache.close()
    }

    @Test
    fun `worker 懒启动且 close 后不再起线程`() {
        val cache = SpriteThumbCache<String>(
            maxBytes = 1_000_000,
            decoder = ThumbDecoder { resource, _ -> ThumbDecoded(resource, UNIT_BYTES) },
            clockMs = { 0L },
        )
        assertFalse("新实例不得提前起线程", cache.workerStarted)
        assertNull(cache.get("never", 64))
        assertTrue("首次 get 命中未命中都要起线程", cache.workerStarted)
        assertTrue(cache.awaitIdleForTest())
        cache.close()
        assertNull("close 后 get 恒为 null", cache.get("other", 64))
        assertTrue(cache.workerStarted)

        val untouched = SpriteThumbCache<String>(
            maxBytes = 1_000_000,
            decoder = ThumbDecoder { resource, _ -> ThumbDecoded(resource, UNIT_BYTES) },
            clockMs = { 0L },
        )
        untouched.close()
        assertFalse("从未 get 则 close 后仍不起线程", untouched.workerStarted)
    }

    @Test
    fun `trimCaches 清空缓存且走延迟回收`() {
        var now = 0L
        val recycled = CopyOnWriteArrayList<String>()
        val cache = SpriteThumbCache<String>(
            maxBytes = 1_000_000,
            decoder = ThumbDecoder { resource, _ -> ThumbDecoded(resource, 60) },
            recycler = { recycled += it },
            clockMs = { now },
        )
        assertNull(cache.get("a", 64))
        assertTrue(cache.awaitIdleForTest())
        assertNull(cache.get("b", 128))
        assertTrue(cache.awaitIdleForTest())
        assertTrue(cache.cacheBytes() > 0)
        cache.trimCaches()
        assertEquals(0, cache.cacheBytes())
        assertNull(cache.peek("a", 64))
        assertNull(cache.peek("b", 128))
        assertEquals("trim 不得当场回收", 0, recycled.size)
        now = RECYCLE_GRACE_MS - 1
        cache.drainRecycles()
        assertEquals(0, recycled.size)
        now = RECYCLE_GRACE_MS
        cache.drainRecycles()
        assertEquals(setOf("a", "b"), recycled.toSet())
        cache.close()
    }

    @Test
    fun `默认预算夹在八到三十二 MiB`() {
        assertEquals(16 * MIB, SpriteThumbCache.defaultBudgetBytes(512L * MIB))
        assertEquals(8 * MIB, SpriteThumbCache.defaultBudgetBytes(64L * MIB))
        assertEquals(8 * MIB, SpriteThumbCache.defaultBudgetBytes(0L))
        assertEquals(32 * MIB, SpriteThumbCache.defaultBudgetBytes(4096L * MIB))
    }

    @Test
    fun `inSampleSize 是二的幂且缩略图最长边不低于目标档`() {
        assertEquals(1, BitmapThumbDecoder.sampleSizeFor(1000, 800, 512))
        assertEquals(4, BitmapThumbDecoder.sampleSizeFor(4000, 3000, 512))
        assertEquals(1, BitmapThumbDecoder.sampleSizeFor(4000, 3000, 3000))
        assertEquals(32, BitmapThumbDecoder.sampleSizeFor(4000, 3000, 64))
        assertEquals(1, BitmapThumbDecoder.sampleSizeFor(0, 0, 64))
        assertTrue(BitmapThumbDecoder.sampleSizeFor(4000, 3000, 512) and 1 == 0)
    }

    @Test
    fun `decoder 返回 null 时 get 不抛且不污染缓存`() {
        var now = 0L
        val calls = AtomicInteger()
        val cache = SpriteThumbCache<String>(
            maxBytes = 1_000_000,
            decoder = ThumbDecoder { resource, _ ->
                if (resource == "missing") {
                    calls.incrementAndGet()
                    null
                } else {
                    ThumbDecoded("value-" + resource, 40)
                }
            },
            clockMs = { now },
        )
        assertNull(cache.get("good", 64))
        assertTrue(cache.awaitIdleForTest())
        assertEquals(40, cache.cacheBytes())
        // 资源不存在 / CSV 工作表子区域：解码器只给 null，get 必须返 null、不抛
        assertNull(cache.get("missing", 64))
        assertTrue(cache.awaitIdleForTest())
        assertEquals(1, calls.get())
        assertEquals("失败不得增长缓存", 40, cache.cacheBytes())
        assertNull(cache.peek("missing", 64))
        assertEquals("失败不得顶掉已有条目", "value-good", cache.peek("good", 64))
        // 失败负缓存按现有设计：TTL 内不再入队，过期后允许重试
        now = FAILURE_TTL_MS - 1
        assertNull(cache.get("missing", 64))
        assertTrue(cache.awaitIdleForTest())
        assertEquals(1, calls.get())
        now = FAILURE_TTL_MS
        assertNull(cache.get("missing", 64))
        assertTrue(cache.awaitIdleForTest())
        assertEquals(2, calls.get())
        cache.close()
    }

    @Test
    fun `逐出触发逐出监听器且键正确恰好一次`() {
        val evictedKeys = CopyOnWriteArrayList<ThumbKey>()
        val cache = SpriteThumbCache<String>(
            maxBytes = 100,
            decoder = ThumbDecoder { resource, _ -> ThumbDecoded(resource, 60) },
            clockMs = { 0L },
        )
        cache.addEvictListener { evictedKeys += it }
        assertNull(cache.get("first", 64))
        assertTrue(cache.awaitIdleForTest())
        assertNull(cache.get("second", 64))
        assertTrue(cache.awaitIdleForTest())
        assertEquals("键必须是被逐出的那个", listOf(ThumbKey("first", 64)), evictedKeys.toList())
        assertEquals("second", cache.peek("second", 64))
        cache.close()
    }

    @Test
    fun `trimCaches 全清逐个通知逐出监听器`() {
        val evictedKeys = CopyOnWriteArrayList<ThumbKey>()
        val cache = SpriteThumbCache<String>(
            maxBytes = 1_000_000,
            decoder = ThumbDecoder { resource, _ -> ThumbDecoded(resource, 60) },
            clockMs = { 0L },
        )
        assertNull(cache.get("a", 64))
        assertTrue(cache.awaitIdleForTest())
        assertNull(cache.get("b", 128))
        assertTrue(cache.awaitIdleForTest())
        cache.addEvictListener { evictedKeys += it }
        cache.trimCaches()
        assertEquals(setOf(ThumbKey("a", 64), ThumbKey("b", 128)), evictedKeys.toSet())
        assertEquals("每个条目恰好一次", 2, evictedKeys.size)
        assertEquals(0, cache.cacheBytes())
        cache.close()
    }

    @Test
    fun `close 通知逐出监听器`() {
        val evictedKeys = CopyOnWriteArrayList<ThumbKey>()
        val cache = SpriteThumbCache<String>(
            maxBytes = 1_000_000,
            decoder = ThumbDecoder { resource, _ -> ThumbDecoded(resource, 60) },
            clockMs = { 0L },
        )
        cache.addEvictListener { evictedKeys += it }
        assertNull(cache.get("a", 64))
        assertTrue(cache.awaitIdleForTest())
        cache.close()
        assertEquals(listOf(ThumbKey("a", 64)), evictedKeys.toList())
    }

    @Test
    fun `逐出监听器抛异常不影响逐出`() {
        val seen = AtomicInteger()
        val cache = SpriteThumbCache<String>(
            maxBytes = 100,
            decoder = ThumbDecoder { resource, _ -> ThumbDecoded(resource, 60) },
            clockMs = { 0L },
        )
        cache.addEvictListener { throw IllegalStateException("listener boom") }
        cache.addEvictListener { seen.incrementAndGet() }
        assertNull(cache.get("first", 64))
        assertTrue(cache.awaitIdleForTest())
        assertNull(cache.get("second", 64))
        assertTrue(cache.awaitIdleForTest())
        assertEquals("后一个监听器仍被调用", 1, seen.get())
        assertNull("抛异常不得阻断逐出", cache.peek("first", 64))
        assertEquals("second", cache.peek("second", 64))
        assertEquals(60, cache.cacheBytes())
        cache.close()
    }

    @Test
    fun `去掉逐出监听后不再收到通知`() {
        val seen = AtomicInteger()
        val cache = SpriteThumbCache<String>(
            maxBytes = 100,
            decoder = ThumbDecoder { resource, _ -> ThumbDecoded(resource, 60) },
            clockMs = { 0L },
        )
        val remove = cache.addEvictListener { seen.incrementAndGet() }
        remove()
        assertNull(cache.get("first", 64))
        assertTrue(cache.awaitIdleForTest())
        assertNull(cache.get("second", 64))
        assertTrue(cache.awaitIdleForTest())
        cache.trimCaches()
        assertEquals(0, seen.get())
        cache.close()
    }

    private fun countingDecoder(calls: ConcurrentHashMap<ThumbKey, AtomicInteger>): ThumbDecoder<String> =
        ThumbDecoder { resource, maxSidePx ->
            val key = ThumbKey(resource, maxSidePx)
            calls.getOrPut(key) { AtomicInteger() }.incrementAndGet()
            val value = "value-" + resource + "-" + maxSidePx
            ThumbDecoded(value, UNIT_BYTES)
        }
}
