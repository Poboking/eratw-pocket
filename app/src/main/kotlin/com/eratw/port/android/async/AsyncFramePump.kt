package com.eratw.port.android.async

import com.kotera.port.core.async.EngineAsyncRuntime
import com.kotera.port.core.host.async.VmApplyContext

/**
 * GameHost 帧泵（ASYNC-C 第一期，验收点之一：2ms 预算 + 一帧一次 invalidate）。
 *
 * ## 线程归属与调用时机
 *
 * 只在 **VM 线程**调用 [pumpFrame]（GameHost 挂在 `midPageCheckpoint` 与回合边界
 * `onTurnBoundaryReached` 两个既有语句安全点）。`EngineAsyncRuntime.pumpFrame` 内部
 * 依次推进虚拟时钟、排空到期定时器、排空 [com.kotera.port.core.async.VmMailbox]，
 * 邮箱命令体在 VM 线程的语句边界应用。
 *
 * ## 预算与背压（不阻塞 UI 线程）
 *
 * - 墙钟预算 [budgetMs] = [EngineAsyncRuntime.FRAME_BUDGET_MS]（2ms）；
 * - 单次邮箱排空上限 [com.kotera.port.core.async.VmMailbox.MAX_PER_DRAIN]（64 条），
 *   超预算 / 超条数的命令**顺延下一帧**，邮箱不丢、不阻塞；
 * - 本类不做任何 UI 等待，UI 线程永远不会被帧泵卡住。
 *
 * ## invalidate 合并
 *
 * 本帧有命令被应用（`applied > 0`）时只调一次 [FrameInvalidateCoalescer.request]，
 * 由合并器把同一 UI 帧内的多次泵调用合成一次 `view.invalidate()`；
 * 绝不在每条命令应用后各 invalidate 一次。
 *
 * @param contextProvider 每帧取当前会话的 VM 上下文（会话切换后返回新 store/console/gen）；
 *        会话未装配时返回 null，本帧空转。
 */
internal class AsyncFramePump(
    private val runtime: EngineAsyncRuntime,
    private val contextProvider: () -> VmApplyContext?,
    private val coalescer: FrameInvalidateCoalescer,
    private val budgetMs: Long = EngineAsyncRuntime.FRAME_BUDGET_MS,
) {
    /**
     * 推进一帧。返回本帧实际应用的邮箱命令条数（0 = 无命令 / 无上下文）。
     * 任何异常都不允许逃出帧泵拖垮 VM 线程主循环：调用方（GameHost）再包一层 runCatching。
     */
    fun pumpFrame(): Int {
        val ctx = contextProvider() ?: return 0
        val applied = runtime.pumpFrame(budgetMs, ctx)
        if (applied > 0) {
            coalescer.request()
        }
        return applied
    }
}
