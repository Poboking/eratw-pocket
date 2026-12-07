package com.eratw.port.android.hybrid

import com.eratw.port.platform.image.SpriteThumbCache
import com.eratw.port.platform.image.ThumbDecoded
import com.eratw.port.platform.image.ThumbDecoder
import com.eratw.port.platform.image.ThumbKey
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 图片槽与缩略图缓存之间的**逐出通知**契约（纯 JVM，不碰 Bitmap）。
 *
 * 为什么需要这组用例：[RenderNodeView] 的 ImageSlot 把「手上的位图」挂在缓存条目上，
 * 而缓存逐出后还会等 1 s 宽限才 recycle。没有逐出通知时，重组可能整个落在宽限之后，
 * 手上那份已被回收的位图交给 Canvas 就是 `trying to use a recycled bitmap` 崩溃。
 * 屏上这一条链路（回调线程、键匹配、注销）只能在真机/Compose 里验，但**回调报什么键、
 * 注销后还报不报**是纯数据语义，可以在 JVM 上钉死：槽位按 resource + maxSidePx 匹配，
 * 差一个字段就会「逐出了却不通知」或者「别人家的条目抖我一次重组」。
 */
class SpriteThumbEvictWiringTest {

    private fun cache(): SpriteThumbCache<Int> = SpriteThumbCache(
        maxBytes = 16 * 1024 * 1024,
        decoder = ThumbDecoder { _, _ -> ThumbDecoded(1, 1024 * 1024) },
    )

    /** 逐出通知报的是**被逐出条目自己的键**（resource + LOD），槽位据此判断是不是自己那条。 */
    @Test
    fun evictListenerReportsEvictedKey() {
        val cache = cache()
        val events = CopyOnWriteArrayList<ThumbKey>()
        val remove = cache.addEvictListener { events += it }
        try {
            assertNull(cache.get("city/street.png", 64))
            assertTrue("先解出条目", cache.awaitIdleForTest())
            assertEquals("解出不等于逐出", 0, events.size)
            cache.trimCaches()
            assertEquals("trim 必须逐条通知", 1, events.size)
            assertEquals("resource", "city/street.png", events[0].resource)
            assertEquals("LOD 也要报，不同档互不共用条目", 64, events[0].maxSidePx)
        } finally {
            remove()
            cache.close()
        }
    }

    /** 注销后不再收到通知：槽位离开组合（onDispose）后不该再被别人的逐出抖醒。 */
    @Test
    fun removeStopsNotifications() {
        val cache = cache()
        val events = CopyOnWriteArrayList<ThumbKey>()
        val remove = cache.addEvictListener { events += it }
        try {
            assertNull(cache.get("city/street.png", 64))
            assertTrue(cache.awaitIdleForTest())
            remove()
            cache.trimCaches()
            assertEquals("已注销的监听不该再被调用", 0, events.size)
        } finally {
            cache.close()
        }
    }

    /** 逐出后同一个键可以重新入队：槽位重组时 get 未命中会重新要一份，不该被失败负缓存拦住。 */
    @Test
    fun evictedKeyCanBeRequestedAgain() {
        val cache = cache()
        try {
            assertNull(cache.get("city/street.png", 64))
            assertTrue(cache.awaitIdleForTest())
            cache.trimCaches()
            assertEquals("逐出后账面归零", 0, cache.cacheBytes())
            assertEquals("逐出不是失败，必须允许重新入队", null, cache.get("city/street.png", 64))
            assertTrue("重新解码应成功（缓存里又有条目）", cache.awaitIdleForTest())
            assertTrue("账面应重新增长", cache.cacheBytes() > 0)
        } finally {
            cache.close()
        }
    }
}
