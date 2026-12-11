package com.eratw.port.platform.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * 缩略图缓存键：同一 [resource] 的不同 [maxSidePx]（LOD 目标边长）是不同条目，绝不互相顶替。
 *
 * app 侧的 RenderNodeView 按当前缩放档请求缩略图，同一张整图会以多个 LOD 同时存在；
 * 若只按资源名做键，低档缩略图会被高档请求顶掉（或反之），屏上就会出现模糊块。
 */
data class ThumbKey(val resource: String, val maxSidePx: Int)

/**
 * 一次解码的结果。
 *
 * @property value 交给缓存持有的对象（生产上是 [Bitmap]）。
 * @property byteCount 该对象在预算里占的字节数（[Bitmap.byteCount]，不是解码前文件大小）。
 */
data class ThumbDecoded<B>(val value: B, val byteCount: Int)

/**
 * 同步解码一个缩略图；返回 null 表示该资源不可得（文件不存在、坏图、超出本解码器支持面）。
 * 返回 null 的键会进失败负缓存，调用方应按 altText 占位处理，不要在 UI 线程重试。
 */
fun interface ThumbDecoder<B> {
    fun decode(resource: String, maxSidePx: Int): ThumbDecoded<B>?
}

/**
 * 缩略图内存缓存：按「资源名 + LOD 目标边长」缓存，未命中交给单个后台 worker 解码。
 *
 * 契约要点：
 * 1. UI 线程零文件 IO：[get] 命中直接返回，未命中只把键塞进队列并返回 null，解码只发生在后台
 *    daemon worker 线程上（首次未命中才启动该线程，没有请求就不起线程）；解码完成经
 *    [addDecodeListener] 回调通知（回调在 worker 线程）。
 * 2. 键是 [ThumbKey]（resource + maxSidePx）：同一资源不同 LOD 绝不共用条目。
 * 3. 预算按字节计，默认 [defaultBudgetBytes]（maxMemory / 32，夹在 8 MiB..32 MiB；512 MiB 堆
 *    正好 16 MiB）。该预算与 SpriteBitmapSource.DEFAULT_CACHE_BYTES（管上屏 sprite 帧的 32 MiB
 *    表）相互分离，互不挪用，也不许从那张表借额度。
 * 4. 不是 FragmentSurface 通道：本类只做缩略图的内存缓存与后台解码，不参与 FragmentSurface 的
 *    离屏绘制与 sprite 合成通道，也不持有 Canvas / RenderNode。
 * 5. 实现是纯 Kotlin 的按字节 LRU（LinkedHashMap accessOrder=true + synchronized）。契约要的是
 *    按字节 LRU 语义；android.util.LruCache 在 platform 纯 JVM 桩测下不可用（android.jar 桩把
 *    returnDefaultValues 打开后所有方法返回缺省值，逐出语义根本测不到），故用等价纯 Kotlin 实现。
 * 6. 逐出 / trim 拿掉的对象不立即回收：先进 DeferredRecycle 等 1s grace（防 Canvas 还在
 *    画被回收的 Bitmap 时崩），由 [drainRecycles] 或在 worker 循环里交给 recycler；
 *    **close 例外**：close 后 worker 停止、无人再 drain，故 close 在锁外立即 `drainAllAndRecycle`
 *    不等 grace（见 [close] KDoc），worker 退出前再补一次收干在途解码。
 * 7. 失败负缓存：解码返回 null 的键在 1s TTL 内 [get] 不再入队（避免坏资源反复解码的风暴），
 *    过期后允许重试。
 * 8. 线程安全：LRU 结构、pending 集合、监听器列表（CopyOnWriteArrayList）都并发安全；
 *    [close] 之后 [get] 恒返回 null 且不再起线程。
 * 9. 逐出时同步通知 [addEvictListener] 的监听器（删条目之后、调用线程上）：1s grace 只是启发式，
 *    不等于所有权移交；监听器让还持有位图的 UI 立刻丢引用，保证 grace 到期后的回收不会撞上绘制。
 *
 * @param maxBytes 字节预算，默认 [defaultBudgetBytes]；测试可注入很小的值验证逐出。
 * @param decoder 同步解码器（worker 线程调用）。
 * @param recycler 延迟回收器（等够 grace 才调，默认空实现，纯 JVM 测试不碰 Bitmap）。
 * @param clockMs 单调时钟（毫秒），负缓存 TTL 与 grace 都按它算，测试注入假时钟。
 */
class SpriteThumbCache<B>(
    maxBytes: Int = defaultBudgetBytes(),
    private val decoder: ThumbDecoder<B>,
    private val recycler: (B) -> Unit = {},
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val deferredRecycle = DeferredRecycle<B>(RECYCLE_GRACE_MS)
    private val evictListeners = CopyOnWriteArrayList<(ThumbKey) -> Unit>()
    private val cache = ThumbLru<B>(
        maxBytes = maxBytes,
        onEvict = { key, value ->
            deferredRecycle.add(value, clockMs())
            notifyListeners(evictListeners, key)
        },
        onDiscard = { value -> deferredRecycle.add(value, clockMs()) },
    )
    private val failures = FailedLookupCache(ttlMs = FAILURE_TTL_MS)
    private val queue = LinkedBlockingQueue<ThumbKey>()
    private val pending = ConcurrentHashMap.newKeySet<ThumbKey>()
    private val listeners = CopyOnWriteArrayList<(ThumbKey) -> Unit>()
    private val workerLock = Any()

    private val idleLock = ReentrantLock()
    private val idleSignal = idleLock.newCondition()

    /** worker 每轮收尾唤醒 [awaitIdleForTest] 的等待者（条件变量，不靠轮询 sleep）。 */
    private val signalIdle: () -> Unit = {
        idleLock.lock()
        try {
            idleSignal.signalAll()
        } finally {
            idleLock.unlock()
        }
    }

    @Volatile
    private var worker: Thread? = null

    @Volatile
    private var started = false

    @Volatile
    private var closed = false

    /** worker 线程是否启动过（[close] 之后仍保留这段历史，用于证明懒启动与「无请求不起线程」）。 */
    val workerStarted: Boolean
        get() = started

    /**
     * 读缓存：命中直接返回；未命中把键交给后台 worker 并返回 null（UI 线程零文件 IO）。
     *
     * 失败负缓存 TTL 内的键不再入队；同一键已在队列/解码中时也不重复入队。
     */
    fun get(resource: String, maxSidePx: Int): B? {
        if (closed) return null
        val key = ThumbKey(resource, maxSidePx)
        return cache.get(key) ?: run {
            synchronized(workerLock) {
                val eligible = !closed && !failures.shouldSkip(failureKeyOf(key), clockMs())
                if (eligible && pending.add(key)) {
                    queue.offer(key)
                    startWorker()
                }
            }
            null
        }
    }

    /** 只查缓存，不入队、不触发解码、也不触碰失败负缓存。 */
    fun peek(resource: String, maxSidePx: Int): B? = cache.get(ThumbKey(resource, maxSidePx))

    /** 注册解码完成回调，回调在 worker 线程执行；返回移除该监听的函数。 */
    fun addDecodeListener(listener: (ThumbKey) -> Unit): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    /**
     * 注册逐出回调：条目被 LRU 挤掉 / [trimCaches] / [close] 清空时，在条目删除之后于调用线程同步
     * 执行，参数是被逐出的 [ThumbKey]；返回移除该监听的函数。
     *
     * 用途是把「谁还在用这张图」显式交接：持有位图的 UI 收到回调立刻丢引用，1s grace 到期后的回收
     * 就不会撞上绘制。监听器抛出的异常被吞掉，不影响逐出，也不影响其它监听器。
     */
    fun addEvictListener(listener: (ThumbKey) -> Unit): () -> Unit {
        evictListeners.add(listener)
        return { evictListeners.remove(listener) }
    }

    /** 清空缓存；逐条通知 [addEvictListener] 的监听器，被拿掉的对象进延迟回收，不立即 recycle。 */
    fun trimCaches() {
        cache.evictAll()
    }

    /** 当前缓存占用的字节数（预算口径）。 */
    fun cacheBytes(): Int = cache.bytes()

    /** 把等够 grace 的对象交给 recycler；由调用方驱动，worker 每轮循环也会调一次。 */
    fun drainRecycles() {
        val ready = deferredRecycle.drain(clockMs())
        for (value in ready) {
            runCatching { recycler(value) }
        }
    }

    /**
     * 停 worker、清队列 / 缓存；清缓存时逐个通知 [addEvictListener]；之后 [get] 恒返回 null 且不再起线程。
     *
     * 回收收口（F-L-06）：`cache.evictAll()` 把全部位图放进 [DeferredRecycle]（1s grace），
     * 但 close 后 worker 已停、再无人调 [drainRecycles]，这些位图会一直占 native 内存直到 GC。
     * 故 close 在**锁外**（recycler 可能回调重入，不能持 workerLock）立即 `drainAllAndRecycle`
     * 不等 grace；worker 退出前还会补一次强制收干，兜住 close drain 之后才完成解码的在途条目。
     * 即：close 保证回收 close 时刻缓存内的全部位图（经注入 recycler），不保证 close 后新解码的。
     */
    fun close() {
        synchronized(workerLock) {
            if (closed) return
            closed = true
            worker?.interrupt()
        }
        queue.clear()
        pending.clear()
        listeners.clear()
        cache.evictAll()
        evictListeners.clear()
        // 锁外立即收干（drainAllAndRecycle 内部先出队再回调，recycler 重入不占队列锁）。
        deferredRecycle.drainAllAndRecycle { value -> runCatching { recycler(value) } }
        signalIdle()
    }

    /**
     * 等队列与 pending 都排空；仅测试用，超时返回 false。
     *
     * 走 ReentrantLock + Condition（worker 每轮收尾 signalAll），不靠轮询 sleep，
     * 所以桩测的等待耗时只取决于 worker 真正解码完的时刻。
     */
    fun awaitIdleForTest(timeoutMs: Long = DEFAULT_TEST_TIMEOUT_MS): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        idleLock.lock()
        try {
            while (queue.isNotEmpty() || pending.isNotEmpty()) {
                val left = deadline - System.nanoTime()
                if (left <= 0L) return false
                idleSignal.await(left, TimeUnit.NANOSECONDS)
            }
            return true
        } finally {
            idleLock.unlock()
        }
    }

    /** 调用方必须持有 workerLock（入队与 close 互斥）；无请求不启动，首次未命中才起线程。 */
    private val startWorker: () -> Unit = {
        if (!closed && !started) {
            started = true
            val thread = Thread({ workerLoop() }, WORKER_NAME)
            thread.isDaemon = true
            worker = thread
            thread.start()
        }
    }

    private fun workerLoop() {
        while (!closed) {
            val key = runCatching { queue.poll(POLL_MS, TimeUnit.MILLISECONDS) }.getOrNull()
            if (key != null) {
                val decoded = runCatching { decoder.decode(key.resource, key.maxSidePx) }.getOrNull()
                if (decoded == null || decoded.byteCount <= 0) {
                    failures.markFailed(failureKeyOf(key), clockMs())
                } else if (closed) {
                    deferredRecycle.add(decoded.value, clockMs())
                } else if (cache.put(key, decoded.value, decoded.byteCount)) {
                    notifyListeners(listeners, key)
                } else {
                    failures.markFailed(failureKeyOf(key), clockMs())
                }
                pending.remove(key)
            }
            drainRecycles()
            signalIdle()
        }
        // close 后 worker 退出前补一次强制收干：兜住 close() 自身 drain 之后才完成解码、
        // 走上面 `else if (closed) add` 入队的在途条目（F-L-06）。
        deferredRecycle.drainAllAndRecycle { value -> runCatching { recycler(value) } }
    }

    companion object {
        /**
         * 默认字节预算：maxMemory / 32，夹在 8 MiB..32 MiB；512 MiB 堆 = 16 MiB。
         *
         * 与 SpriteBitmapSource.DEFAULT_CACHE_BYTES 分离：那张表是上屏 sprite 帧的 32 MiB 额度，
         * 缩略图不能从中借粮，否则高档 LOD 一多就会把帧表挤爆。
         */
        fun defaultBudgetBytes(maxMemory: Long = Runtime.getRuntime().maxMemory()): Int {
            val share = maxMemory / BUDGET_DIVISOR
            return share.coerceIn(MIN_BUDGET_BYTES.toLong(), MAX_BUDGET_BYTES.toLong()).toInt()
        }

        private const val BUDGET_DIVISOR = 32
        private const val MIN_BUDGET_BYTES = 8 * 1024 * 1024
        private const val MAX_BUDGET_BYTES = 32 * 1024 * 1024
        private const val FAILURE_TTL_MS = 1_000L
        private const val RECYCLE_GRACE_MS = 1_000L
        private const val POLL_MS = 200L
        private const val DEFAULT_TEST_TIMEOUT_MS = 2_000L
        private const val WORKER_NAME = "sprite-thumb-decode"
    }
}

/** 失败负缓存的键：resource 与 LOD 一起决定，不同 LOD 的坏图互不影响。 */
private fun failureKeyOf(key: ThumbKey): String = key.resource + "|" + key.maxSidePx

/** 逐个通知监听器：单个监听器抛异常不能拖垮调用方（worker 或 UI 线程），后续监听器照常。 */
private fun notifyListeners(listeners: List<(ThumbKey) -> Unit>, key: ThumbKey) {
    for (listener in listeners) {
        runCatching { listener(key) }
    }
}

/**
 * 按字节计预算的纯 Kotlin LRU：访问序即 LinkedHashMap 的 accessOrder，逐出从最久未访问开始。
 *
 * 契约要的是按字节 LRU 语义；android.util.LruCache 在纯 JVM 桩测下不可用（android.jar 桩打开
 * returnDefaultValues 后所有方法只返回缺省值），故用等价纯 Kotlin 实现：逐出把（键, 值）交给调用方
 * 做延迟回收与监听器通知，同键被顶替的旧值只回收不通知。
 */
private class ThumbLru<B>(
    private val maxBytes: Int,
    private val onEvict: (ThumbKey, B) -> Unit,
    private val onDiscard: (B) -> Unit,
) {
    private class Entry<B>(val value: B, val bytes: Int)

    private val entries = LinkedHashMap<ThumbKey, Entry<B>>(INITIAL_CAPACITY, LOAD_FACTOR, true)
    private var usedBytes = 0

    fun get(key: ThumbKey): B? = synchronized(this) { entries[key]?.value }

    fun bytes(): Int = synchronized(this) { usedBytes }

    /**
     * 放入一条，按字节预算逐出最久未访问的条目（包括「自己太大、放进去就被逐出」的情况）。
     *
     * @return 新条目最终是否留在缓存里；false 表示它超出预算已被立刻逐出，调用方应按失败处理。
     */
    fun put(key: ThumbKey, value: B, byteCount: Int): Boolean {
        val evicted = ArrayList<Pair<ThumbKey, B>>()
        val replaced = ArrayList<B>()
        val retained = synchronized(this) {
            entries.put(key, Entry(value, byteCount))?.let { previous ->
                usedBytes -= previous.bytes
                replaced += previous.value
            }
            usedBytes += byteCount
            val eldest = entries.entries.iterator()
            while (usedBytes > maxBytes && eldest.hasNext()) {
                val entry = eldest.next()
                eldest.remove()
                usedBytes -= entry.value.bytes
                evicted += entry.key to entry.value.value
            }
            entries.containsKey(key)
        }
        for (old in replaced) onDiscard(old)
        for ((evictedKey, evictedValue) in evicted) onEvict(evictedKey, evictedValue)
        return retained
    }

    fun evictAll() {
        val evicted = synchronized(this) {
            val snapshot = entries.map { it.key to it.value.value }
            entries.clear()
            usedBytes = 0
            snapshot
        }
        for ((evictedKey, evictedValue) in evicted) onEvict(evictedKey, evictedValue)
    }

    private companion object {
        private const val INITIAL_CAPACITY = 16
        private const val LOAD_FACTOR = 0.75f
    }
}

/**
 * 生产用缩略图工厂：Bitmap 解码 + 逐出即延迟 recycle。
 *
 * 预算走 [SpriteThumbCache.defaultBudgetBytes] 默认档（约 16 MiB），与 SpriteBitmapSource 的
 * 帧缓存额度相互独立。
 */
fun newBitmapThumbCache(files: GameImageFiles): SpriteThumbCache<Bitmap> =
    SpriteThumbCache(decoder = BitmapThumbDecoder(files), recycler = { bitmap -> bitmap.recycle() })

/**
 * 从整图资源名解出缩略图的解码器。
 *
 * 只支持整图资源名（GameImageFiles 能按名定位到的单张图片）；**不支持 CSV 工作表子区域**——
 * 子区域缩略图必须按裁切矩形从原表里切，而本解码器只有文件级采样，返回整张表会丢失裁切区域，
 * 故对这类资源一律返回 null，由调用方用 altText 占位（不猜测、不返回错图）。
 *
 * 解码分两趟：先用 inJustDecodeBounds 只量宽高，再按 2 的幂算 inSampleSize 真正解码；采样后
 * 最长边不小于 maxSidePx（宁可轻微过采样，也不让缩略图低于目标档），**不整图解码再
 * createScaledBitmap**（那会同时占满整图内存并多一次全图拷贝）。任何异常都兜住返回 null。
 */
class BitmapThumbDecoder(private val files: GameImageFiles) : ThumbDecoder<Bitmap> {
    override fun decode(resource: String, maxSidePx: Int): ThumbDecoded<Bitmap>? {
        if (maxSidePx <= 0) return null
        val file = runCatching { files.locateForDebug(resource) }.getOrNull()
        val bitmap = file?.let { target ->
            val size = measureSize(target)
            size?.let { decodeSampled(target, it, maxSidePx) }
        }
        return bitmap?.let { ThumbDecoded(it, it.byteCount) }
    }

    /** 只量宽高，不解码像素；返回 null 表示不是可解码的位图。 */
    private fun measureSize(file: File): IntArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(file.absolutePath, bounds) }
        val width = bounds.outWidth
        val height = bounds.outHeight
        return if (width > 0 && height > 0) intArrayOf(width, height) else null
    }

    /** 带 inSampleSize 的采样解码；inScaled=false 避免系统再按密度缩放一次。 */
    private fun decodeSampled(file: File, size: IntArray, maxSidePx: Int): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = sampleSizeFor(size[0], size[1], maxSidePx)
        }
        return runCatching { BitmapFactory.decodeFile(file.absolutePath, options) }.getOrNull()
    }

    companion object {
        /**
         * 算 2 的幂 inSampleSize，使 max(w, h) / sample 不小于 maxSidePx。
         *
         * 例：4000x3000 取 512 档 -> sample=4（解码后 1000x750，仍不低于 512）；取 2000 档 -> 1。
         */
        internal fun sampleSizeFor(width: Int, height: Int, maxSidePx: Int): Int {
            val longest = maxOf(width, height)
            var sample = 1
            if (longest > 0 && maxSidePx > 0) {
                while (longest / (sample * 2) >= maxSidePx) {
                    sample *= 2
                }
            }
            return sample
        }
    }
}
