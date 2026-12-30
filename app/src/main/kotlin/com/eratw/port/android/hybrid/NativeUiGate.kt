package com.eratw.port.android.hybrid

import com.kotera.port.core.host.NativeUiRequest
import com.kotera.port.core.host.NativeUiResult
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * C 档宿主 UI 闸（CALLSHARP ALL 的 "ANDROID_UI" 的 app 侧对端）。
 *
 * 语义边界只有一条：**VM 线程进来阻塞、UI 线程回投结果**。闸本身不碰 Compose、不碰
 * 会话、不碰日志；[NativeUiHost] 只读 [pending] 与调 [complete]。
 *
 * - 一次只放一个在途请求：重入直接 [NativeUiResult.BUSY]，绝不在闸上排队（VM 线程只有
 *   一条，排队只会把两条等待链缠死）。
 * - 关态（未接线 / 混合 UI 关）立刻 [NativeUiResult.NOT_ENABLED]，同时把在途请求也唤醒成
 *   NOT_ENABLED —— 闸上的人不能因为开关被关就永远挂着。
 * - 超时用**绝对 deadline + Condition.await(remaining, MILLISECONDS)**，不轮询、不自旋；
 *   时钟经 [clockMs] 注入，单测可拨表。
 * - [close] 是宿主生命终点：唤醒等待者为 [NativeUiResult.CLOSED]，此后 [await] 立刻 CLOSED。
 *
 * 与 FragmentSurface 的 800ms 就绪等待是两回事：那是「等设备就位」，这是「等人按键」。
 */
class NativeUiGate(
    /** 单次等待上限（毫秒）。VM 侧 [com.kotera.port.core.fn.NativeUiMethod] 的缺省同值。 */
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    /**
     * 单调时钟（毫秒）。缺省用 [System.nanoTime] 换算。
     *
     * 刻意不用 `android.os.SystemClock.elapsedRealtime()`：纯 JVM 单测里 android.jar 桩会直接抛
     * `Method ... not mocked`，而本类除 StateFlow 外全是纯 JVM 语义，不该被一个时钟拖进 Robolectric。
     * nanoTime 同为单调、跨进程睡眠不倒退，超时判定的语义只需要「不倒退」这一条。
     */
    private val clockMs: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
) {
    private val lock = ReentrantLock()
    private val changed: Condition = lock.newCondition()
    private val pendingFlow = MutableStateFlow<NativeUiRequest?>(null)

    /** 当前在途请求（UI 侧订阅它决定画什么）；无在途 = null。 */
    val pending: StateFlow<NativeUiRequest?> = pendingFlow.asStateFlow()

    private var enabled = false
    private var closed = false
    private var waiting = false
    private var result: NativeUiResult? = null

    /** 开关混合 UI。关的瞬间：视图立刻撤下，在途请求唤醒为 NOT_ENABLED。 */
    fun setEnabled(enabled: Boolean) {
        lock.withLock {
            if (this.enabled == enabled) return
            this.enabled = enabled
            if (!enabled) {
                if (waiting) result = NativeUiResult(NativeUiResult.NOT_ENABLED)
                pendingFlow.value = null
                changed.signalAll()
            }
        }
    }

    fun isEnabled(): Boolean = lock.withLock { enabled }

    /** 是否有在途请求（诊断/测试用）。 */
    fun isBusy(): Boolean = lock.withLock { waiting }

    /**
     * VM 线程侧入口：投递 [request] 并阻塞到 UI 回投 / 超时 / 关态 / 关闸。
     *
     * 返回码语义见 [NativeUiResult]；超时与关态都会把在途状态清干净，晚到的 [complete]
     * 不会再命中（返回 false）。
     */
    fun await(request: NativeUiRequest, timeoutMs: Long = this.timeoutMs): NativeUiResult {
        val immediate = lock.withLock { beginLocked(request) }
        if (immediate != null) return immediate
        val deadline = clockMs() + timeoutMs.coerceAtLeast(0L)
        var blocked = false
        var outcome: NativeUiResult? = null
        try {
            while (outcome == null) {
                lock.withLock {
                    outcome = resolveLocked(deadline, blocked)
                    if (outcome == null) {
                        blocked = true
                        changed.await((deadline - clockMs()).coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                    }
                }
            }
        } catch (interrupted: InterruptedException) {
            lock.withLock { finishLocked() }
            Thread.currentThread().interrupt()
            outcome = NativeUiResult(NativeUiResult.CLOSED, waited = blocked)
        }
        return outcome ?: NativeUiResult(NativeUiResult.CLOSED, waited = blocked)
    }

    /** 投递（持锁）：关闸 / 关态 / 重入各自立刻给答案；成功登记返回 null 表示可以开始等。 */
    private fun beginLocked(request: NativeUiRequest): NativeUiResult? =
        when {
            closed -> NativeUiResult(NativeUiResult.CLOSED)
            !enabled -> NativeUiResult(NativeUiResult.NOT_ENABLED)
            waiting -> NativeUiResult(NativeUiResult.BUSY)
            else -> {
                waiting = true
                result = null
                pendingFlow.value = request
                null
            }
        }

    /** 等待循环每轮判定（持锁）：null = 继续等；非 null = 终局。 */
    private fun resolveLocked(deadline: Long, blocked: Boolean): NativeUiResult? {
        val done = result
        return when {
            done != null -> done.copy(waited = blocked).also { finishLocked() }
            closed -> NativeUiResult(NativeUiResult.CLOSED, waited = blocked).also { finishLocked() }
            !enabled -> NativeUiResult(NativeUiResult.NOT_ENABLED, waited = blocked).also { finishLocked() }
            !waiting -> NativeUiResult(NativeUiResult.CLOSED, waited = blocked)
            deadline - clockMs() <= 0L ->
                NativeUiResult(NativeUiResult.TIMEOUT, waited = blocked).also { finishLocked() }
            else -> null
        }
    }

    /**
     * UI 线程侧回投。没有在途请求（或闸已关）时返回 false 且不留痕 —— 这是「晚到的
     * complete 不许复活死请求」的判据。
     */
    fun complete(result: NativeUiResult): Boolean {
        lock.withLock {
            if (!waiting || closed) return false
            this.result = result
            waiting = false
            pendingFlow.value = null
            changed.signalAll()
            return true
        }
    }

    /** 宿主生命终点：唤醒等待者（CLOSED）、撤下视图；之后的 [await] 立即 CLOSED。 */
    fun close() {
        lock.withLock {
            if (closed) return
            closed = true
            pendingFlow.value = null
            changed.signalAll()
        }
    }

    private fun finishLocked() {
        waiting = false
        result = null
        pendingFlow.value = null
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = 30_000L
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}
