package com.kotera.port.render.canvas

/**
 * 帧图片 RGBA 影子缓存（`CanvasConsoleView.frameImagePixels` 的本体）：textureId → RGBA8 字节。
 *
 * 为什么要有预算：一张 1080×540 的立绘工作表转成 RGBA 是 2.33 MiB；wgpu 图片通道在
 * 「立绘更新」这类逐页刷出上百张图的流程里，旧实现按 textureId 把每张整幅工作表永久留在
 * Java 堆（只有 detach 才清），把 512 MiB 堆顶到 492 MiB 后，编码侧一次 ByteBuf 翻倍扩容
 * 直接 OOM（2026-12-23 真机报告）。这里按字节封顶做 LRU 淘汰，淘汰只丢字节、不改位图身份。
 *
 * 线程模型：内部一把锁。`onDraw`（UI 线程）读写、图形通路摘除（`detachGraphics` 清表）、
 * 诊断读数（任意线程）取快照都走同一把锁，避免 `LinkedHashMap` 并发迭代出问题。
 */
internal class FrameImagePixelCache(private val budgetBytes: Long = DEFAULT_BUDGET_BYTES) {

    private val lock = Any()

    /** accessOrder = true：读取即刷新 LRU 次序。 */
    private val pixels = LinkedHashMap<Long, ByteArray>(INITIAL_CAPACITY, LOAD_FACTOR, true)

    private var bytes: Long = 0L

    private var evictions: Long = 0L

    /** 取像素（命中即刷新 LRU）；不在缓存返回 null（调用方据此现算重传）。 */
    fun get(id: Long): ByteArray? = synchronized(lock) { pixels[id] }

    /** 放入像素并按预算淘汰最久未用条目（刚放入的 [id] 不淘汰，即使它单独就超预算）。 */
    fun put(id: Long, rgba: ByteArray) {
        synchronized(lock) {
            val previous = pixels.put(id, rgba)
            if (previous != null) bytes -= previous.size.toLong()
            bytes += rgba.size.toLong()
            trimLocked(id)
        }
    }

    /** 清空（会话摘除图形通路）；累计逐出计数归零。 */
    fun clear() {
        synchronized(lock) {
            pixels.clear()
            bytes = 0L
            evictions = 0L
        }
    }

    /** 只读快照：当前字节 / 条目数 / 累计逐出次数（会话内累计）。 */
    fun snapshot(): FrameImageCacheStats = synchronized(lock) {
        FrameImageCacheStats(bytes, pixels.size.toLong(), evictions)
    }

    private fun trimLocked(newestId: Long) {
        val it = pixels.entries.iterator()
        while (bytes > budgetBytes && pixels.size > 1 && it.hasNext()) {
            val eldest = it.next()
            if (eldest.key == newestId) break
            it.remove()
            bytes -= eldest.value.size.toLong()
            evictions++
        }
    }

    companion object {
        const val DEFAULT_BUDGET_BYTES: Long = 32L * 1024L * 1024L
        private const val INITIAL_CAPACITY = 16
        private const val LOAD_FACTOR = 0.75f
    }
}

/** [FrameImagePixelCache] 的只读读数（诊断 / `LiveSetCensus` 用）。 */
class FrameImageCacheStats(
    val bytes: Long,
    val entries: Long,
    val evictions: Long,
)
