package com.eratw.port.android.hybrid

import android.graphics.Bitmap
import com.eratw.port.platform.image.SpriteThumbCache
import com.eratw.port.platform.image.ThumbDecoder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * [SpriteThumbCacheHolder] 的纯 JVM 生命周期闸：不碰 Bitmap 像素。
 *
 * 为什么不用 Robolectric：本对象只做「谁装、谁摘、什么时候建」的记账，解码器一次都不会被真正
 * 调用到出图（fake decoder 恒返 null）；把它拖进 Android 运行时既慢又测不到新增语义。
 * 真实解码与逐出语义归 platform 侧 SpriteThumbCache 自己的用例。
 */
class SpriteThumbCacheHolderTest {

    @Before
    fun setUp() {
        SpriteThumbCacheHolder.resetForTest()
    }

    @After
    fun tearDown() {
        SpriteThumbCacheHolder.resetForTest()
    }

    /** 未安装：只读口与懒建口都必须是 null（壳层没接这一路时图片槽走 altText 占位）。 */
    @Test
    fun uninstalledHolderReturnsNull() {
        assertNull(SpriteThumbCacheHolder.currentOrNull())
        assertNull(SpriteThumbCacheHolder.currentOrCreate())
    }

    /** install 只登记工厂、不预建：内存压力路径读 currentOrNull 时不该凭空多出 16 MiB。 */
    @Test
    fun installDoesNotPrebuildAndCreatesOnce() {
        val built = AtomicInteger(0)
        SpriteThumbCacheHolder.install(Any()) {
            built.incrementAndGet()
            fakeCache()
        }
        assertNull("install 之后、首个请求之前不该有实例", SpriteThumbCacheHolder.currentOrNull())

        val first = SpriteThumbCacheHolder.currentOrCreate()
        assertNotNull(first)
        assertSame(first, SpriteThumbCacheHolder.currentOrNull())
        assertSame("第二次请求必须复用同一实例", first, SpriteThumbCacheHolder.currentOrCreate())
        assertEquals("工厂只该被调一次", 1, built.get())
    }

    /** 并发首用（多个 ImageSlot 同帧组合）只能建一个：@Volatile + synchronized 双检。 */
    @Test
    fun concurrentFirstUseBuildsSingleInstance() {
        val built = AtomicInteger(0)
        SpriteThumbCacheHolder.install(Any()) {
            built.incrementAndGet()
            Thread.sleep(CREATE_WINDOW_MS)
            fakeCache()
        }
        val workers = CONCURRENT_CALLERS
        val gate = CountDownLatch(1)
        val done = CountDownLatch(workers)
        val got = Collections.synchronizedList(mutableListOf<SpriteThumbCache<Bitmap>?>())
        repeat(workers) {
            Thread {
                gate.await()
                got += SpriteThumbCacheHolder.currentOrCreate()
                done.countDown()
            }.start()
        }
        gate.countDown()
        assertTrue("并发首用应在 5s 内全部返回", done.await(5, TimeUnit.SECONDS))
        assertEquals("并发首用只许建一个", 1, built.get())
        assertEquals(workers, got.size)
        assertTrue("所有调用方拿到同一实例", got.all { it === got[0] })
        assertNotNull(got[0])
    }

    /** 懒建不等于起线程：workerStarted 只在第一次 get 之后才翻真。 */
    @Test
    fun workerThreadStartsOnlyOnFirstGet() {
        SpriteThumbCacheHolder.install(Any()) { fakeCache() }
        val cache = SpriteThumbCacheHolder.currentOrCreate()
        assertNotNull(cache)
        assertFalse("只建实例不该起解码线程", cache!!.workerStarted)

        cache.get("any", THUMB_SIDE_PX)
        assertTrue("首次未命中必须起后台 worker", cache.workerStarted)
        cache.awaitIdleForTest()
    }

    /** 认主：别人的 uninstall 不生效，后装的口子不会被前一个 owner 的卸载顺手抹掉。 */
    @Test
    fun uninstallByOtherOwnerIsIgnored() {
        val owner = Any()
        SpriteThumbCacheHolder.install(owner) { fakeCache() }
        val cache = SpriteThumbCacheHolder.currentOrCreate()
        assertNotNull(cache)

        SpriteThumbCacheHolder.uninstall(Any())
        assertSame("别人摘不掉当前口子", cache, SpriteThumbCacheHolder.currentOrNull())
        assertNotNull(SpriteThumbCacheHolder.currentOrCreate())
    }

    /** 本人卸载：两个读口都归 null，旧实例就地 close（之后 get 恒 null，不再起线程）。 */
    @Test
    fun ownerUninstallClearsAndClosesInstance() {
        val owner = Any()
        SpriteThumbCacheHolder.install(owner) { fakeCache() }
        val cache = SpriteThumbCacheHolder.currentOrCreate()
        assertNotNull(cache)

        SpriteThumbCacheHolder.uninstall(owner)
        assertNull(SpriteThumbCacheHolder.currentOrNull())
        assertNull("卸载后没人安装了，懒建必须是 null", SpriteThumbCacheHolder.currentOrCreate())
        assertNull("closed 之后 get 恒 null", cache!!.get("any", THUMB_SIDE_PX))
        assertFalse("close 后不该再起 worker", cache.workerStarted)
    }

    /** 换主：旧实例被关、新工厂生效（宿主重装时序里「先装新的再卸旧的」也不能把新口子带走）。 */
    @Test
    fun reinstallSwitchesOwnerAndClosesOldInstance() {
        val oldOwner = Any()
        val newOwner = Any()
        SpriteThumbCacheHolder.install(oldOwner) { fakeCache() }
        val old = SpriteThumbCacheHolder.currentOrCreate()
        assertNotNull(old)

        SpriteThumbCacheHolder.install(newOwner) { fakeCache() }
        assertNull("换主后旧实例作废，等新主首次请求再建", SpriteThumbCacheHolder.currentOrNull())

        SpriteThumbCacheHolder.uninstall(oldOwner)
        assertNotNull("旧 owner 卸载不该抹掉新主", SpriteThumbCacheHolder.currentOrCreate())
        assertNull("旧实例已被 close", old!!.get("any", THUMB_SIDE_PX))
    }

    /** resetForTest：清空认主与实例，供用例之间隔离。 */
    @Test
    fun resetClearsInstanceAndFactory() {
        SpriteThumbCacheHolder.install(Any()) { fakeCache() }
        assertNotNull(SpriteThumbCacheHolder.currentOrCreate())
        SpriteThumbCacheHolder.resetForTest()
        assertNull(SpriteThumbCacheHolder.currentOrNull())
        assertNull(SpriteThumbCacheHolder.currentOrCreate())
    }

    /** 恒不解出图的 fake 解码器：本组用例只测生命周期，不碰 Bitmap 像素。 */
    private fun fakeCache(): SpriteThumbCache<Bitmap> =
        SpriteThumbCache(maxBytes = FAKE_BUDGET_BYTES, decoder = ThumbDecoder { _, _ -> null })

    private companion object {
        private const val FAKE_BUDGET_BYTES = 1 shl 20
        private const val THUMB_SIDE_PX = 64
        private const val CREATE_WINDOW_MS = 20L
        private const val CONCURRENT_CALLERS = 8
    }
}
