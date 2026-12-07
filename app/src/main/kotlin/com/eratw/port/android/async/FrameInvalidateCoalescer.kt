package com.eratw.port.android.async

import java.util.concurrent.atomic.AtomicBoolean

/**
 * 「一帧最多一次 invalidate」合并器（ASYNC-C 第一期，验收点之一）。
 *
 * ## 契约
 *
 * - **VM 线程**在帧泵排空到命令后调 [request]；本类不碰 Android View，只把真正的重绘
 *   经 [postToUi] 切到 UI 线程（生产侧传 `view::post`）。
 * - 同一 UI 帧内多次 [request] 只调度**一次** [postToUi]：闸门 `scheduled` 在 post 执行时
 *   复位，因此下一个 UI 帧的泵调用仍能再次触发。
 * - 不做任何阻塞等待：VM 线程只做一次 CAS，绝不等待 UI 线程（玩家路径不阻塞）。
 *
 * 与 [AsyncFramePump] 的分工：泵保证「一次 pumpFrame 有应用就 request 一次」，
 * 本类保证「同一 UI 帧内多次 pump 调用合并成一次 `view.invalidate()`」。
 */
internal class FrameInvalidateCoalescer(
    private val postToUi: (Runnable) -> Unit,
    private val invalidate: () -> Unit,
) {
    private val scheduled = AtomicBoolean(false)

    /** 请求一次 UI 重绘；同一帧内重复调用被合并。 */
    fun request() {
        if (scheduled.compareAndSet(false, true)) {
            postToUi {
                scheduled.set(false)
                invalidate()
            }
        }
    }
}
