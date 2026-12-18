package com.eratw.port.render.wgpu

import com.eratw.port.render.ir.FrameIrSink
import com.eratw.port.render.ir.FrameSnapshot
import com.eratw.port.render.ir.PlatformLock
import com.eratw.port.render.ir.platformLock

/**
 * FrameIR 字节的**出口**：把 `:render-ir` 的 `FrameIrPump` 编好的帧接到 [WgpuRenderer]。
 *
 * **这里不重造线程模型**。「最新帧覆盖旧帧、编码串行、丢帧计数」全部由
 * [com.eratw.port.render.ir.FrameIrPump] 承担（commonMain、有单测、可脱离 Android 验证）；
 * 本类只做一次转发。`onFrame` 由泵线程调用，[WgpuRenderer.submit] 自身对线程安全，
 * 因此这里既不需要 `HandlerThread`，也不需要第二层邮箱。
 *
 * 接线形态：`FrameIrPump(encoder::encode, WgpuFrameSink(renderer)).start()` —— 泵负责
 * 「DrawCmd 快照 → FrameIR 字节」，本类负责「字节 → wgpu surface」。
 *
 * ## 计数为什么走锁而不是原子类
 *
 * `java.util.concurrent.atomic.AtomicLong` 与 `@Volatile` 都是 JVM-only：前者 commonMain 编不过，
 * 后者被 `devtools/check_common_purity.py` 判据三直接判红。这里三个计数都是「泵线程写、
 * 诊断线程读」的低频量，用同一把 [PlatformLock] 把写与快照读串起来即可 —— 跨端可移植，
 * 且 [snapshot] 能一次取齐三个值（不会读到「已提交 100 帧但 generation 还是上一代」的裂口）。
 */
class WgpuFrameSink(private val renderer: WgpuRenderer) : FrameIrSink {

    private val lock: PlatformLock = platformLock()

    private var submittedCount: Long = 0L

    private var rejectedCount: Long = 0L

    private var lastGenerationValue: Long = 0L

    /** 已成功交给原生的帧数。 */
    val submitted: Long get() = snapshot().submitted

    /** 原生拒绝的帧数（未 attach、FrameIR 解码失败、句柄失效）。 */
    val rejected: Long get() = snapshot().rejected

    /**
     * 最近一帧的 `generation`（取自 [FrameSnapshot]）。
     *
     * 用途是把「画面停在某帧」这类现象对到具体代数上：泵的 `droppedFrames` 说丢了多少，
     * 这里说最后成功上屏的是哪一代。
     */
    val lastGeneration: Long get() = snapshot().lastGeneration

    /** 三个计数一次取齐。 */
    fun snapshot(): WgpuFrameSinkStats = lock.lock().let {
        try {
            WgpuFrameSinkStats(submittedCount, rejectedCount, lastGenerationValue)
        } finally {
            lock.unlock()
        }
    }

    override fun onFrame(bytes: ByteArray, snapshot: FrameSnapshot) {
        val accepted = renderer.submit(bytes)
        lock.lock()
        try {
            lastGenerationValue = snapshot.generation
            if (accepted) submittedCount++ else rejectedCount++
        } finally {
            lock.unlock()
        }
    }
}

/** [WgpuFrameSink] 的只读计数快照。 */
data class WgpuFrameSinkStats(
    val submitted: Long,
    val rejected: Long,
    val lastGeneration: Long,
)
