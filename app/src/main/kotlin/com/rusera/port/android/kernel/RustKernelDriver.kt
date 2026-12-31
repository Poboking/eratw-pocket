package com.rusera.port.android.kernel

import com.kotera.port.core.host.FontDisplayWidth
import com.kotera.port.core.host.LineBufferConsoleSink

open class RustKernelException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** 结构化错误类别码（`FAULT_CODE_*`，唯一分支依据）；-1 = 无结构化载荷（按文案处理）。 */
    var faultCode: Int = NO_FAULT_CODE
        private set

    /** RA2-A：结构化错误载荷（`FaultV2`，kind=16）；null = 仅有文案（旧事件或传输层错误）。 */
    internal var fault: KernelSessionWire.FaultWire? = null
        private set

    /** RA2-A：带结构化 Fault 构造（仅模块内驱动使用；对外只暴露 [faultCode]）。 */
    internal constructor(message: String, cause: Throwable?, fault: KernelSessionWire.FaultWire?) : this(message, cause) {
        this.fault = fault
        this.faultCode = fault?.code ?: NO_FAULT_CODE
    }

    private companion object {
        const val NO_FAULT_CODE = -1
    }
}

/**
 * Rust 会话 VM 线程驱动器（纯 JVM 类，不直接依赖 Android API，时钟由外部注入）。
 *
 * 线程契约：
 * - [run] 只在 VM 线程调用；`RustKernelSession` / JNI 句柄的所有 `call`/`drain`/`close` 都在这条线程发生。
 * - 其它线程只调用 [postInput] / [requestStop]（本地队列投递 + `notifyAll`，外加原生跨线程
 *   `abort` 置位 `Arc<AtomicBool>`）；除原生 `abort` 外的句柄操作仍绝不跨线程触碰。
 *
 * 循环节奏与 `eratw-realturn` 的 golden 口径一致：`submit_input` 入队 → `tick(now_ms)` 推进状态机 →
 * `SessionDisplay` 快照灌入 [sink]（经 [LineBufferConsoleSink.applyExternalFrame] 发布给渲染层）。
 * 等输入/等键时阻塞在监视器上（零空转耗电），由输入或 [requestStop] 唤醒。
 * 文本提交统一走 `Line(text)`（Rust 侧折叠为 `ImeCommit(text)` + `RETURN` 键）；
 * 不使用 `InputEvent::Cancel`（Rust 侧该事件不供给输入、保持原等待，推进不了任意键/回车等待）。
 */
internal class RustKernelDriverEnv(
    val erbcFilePath: String,
    val writeRootPath: String,
    val fontWidth: FontDisplayWidth,
    val clockMs: () -> Long,
    val onVmTick: () -> Unit = {},
)

internal class RustKernelDriver(
    private val session: RustKernelSession,
    private val sink: LineBufferConsoleSink,
    private val env: RustKernelDriverEnv,
) {
    private val lock = Object()
    private val pending = ArrayDeque<String>()
    private val actions = ArrayDeque<(RustKernelSession) -> Unit>()

    @Volatile
    private var stopRequested = false

    @Volatile
    private var backgroundPaused = false

    @Volatile
    var lastFrame: KernelSessionWire.SessionDisplay? = null
        private set

    /** 最近一次 tick 报告的单调等待世代（供壳层「同一等待只补一次 skip」去重）。 */
    @Volatile
    var lastWaitGen: Long = 0L
        private set

    // 已上屏帧对应的游标/状态/等待类型/等待世代：无变更拍跳过全量 OP_SESSION_DISPLAY 序列化。
    // waitGen 必需：背靠背两个 INPUT 之间可能没有任何控制台输出，state/waitKind/consoleSeq 均不变。
    private var appliedConsoleSeq: Long = -1L
    private var appliedState: Int = -1
    private var appliedWaitKind: Int = -1
    private var appliedWaitGen: Long = -1L

    fun postInput(text: String) {
        synchronized(lock) {
            pending.addLast(text)
            lock.notifyAll()
        }
    }

    fun requestStop() {
        stopRequested = true
        // 原生跨线程中止（只写共享原子标志、不解引用会话内存）：立即打断正在跑的 SessionTick，
        // 不必等单拍 2,000,000 条指令预算耗尽；后续 drain/close 仍在 owner VM 线程 finally 中完成。
        session.abort()
        synchronized(lock) { lock.notifyAll() }
    }

    /** 后台满 30 秒冻结（`GameHost.setBackgroundPaused` 同源）：冻结 VM tick 与有效时钟推进。 */
    fun setBackgroundPaused(paused: Boolean) {
        backgroundPaused = paused
        synchronized(lock) { lock.notifyAll() }
    }

    /** 在 VM owner 线程执行的非文本会话动作（文本框镜像、原语值/映射色提交等）。 */
    fun postSessionAction(action: (RustKernelSession) -> Unit) {
        synchronized(lock) {
            actions.addLast(action)
            lock.notifyAll()
        }
    }

    /**
     * 阻塞运行直到脚本 QUIT / Finished、收到 [requestStop] 或发生不可恢复 Fault（抛出异常）。
     * 无论哪条路径退出都在 VM 线程本线程关闭内核句柄。
     */
    fun run(onReady: () -> Unit) {
        try {
            session.load(env.erbcFilePath, env.writeRootPath, sink.clientWidth)
            // 首帧前：反复 tick 直到有内容 / 终局 / 超时；无内容且没终局就按等待形态歇一拍再来。
            val deadline = env.clockMs() + READY_TIMEOUT_MS
            var hasContent = false
            var finished = false
            var active = true
            while (active) {
                val st = session.tick(env.clockMs())
                val drained = session.drainFaultEvent()
                val faultWire = drained?.wire ?: session.consumeLastFaultV2()
                val fault = drained?.message ?: session.consumeLastFault()
                val frame = refreshDisplayIfChanged(st, force = true)
                hasContent = frame.lines.isNotEmpty() || frame.options.isNotEmpty()
                finished = st.state == KernelSessionWire.STATE_FINISHED || st.state == KernelSessionWire.STATE_FAULT
                if (fault != null || faultWire != null || st.state == KernelSessionWire.STATE_FAULT) {
                    throw RustKernelException(fault ?: faultWire?.message ?: "Rust 会话启动期进入 Fault 状态", null, faultWire)
                }
                if (!hasContent && !finished && st.budgetExhausted == 0) {
                    parkUntilWake(nextWaitMs(frame, false, env.clockMs()).coerceAtLeast(MIN_PARK_MS))
                }
                active = !stopRequested && !(hasContent || finished) && env.clockMs() < deadline
            }
            onReady()
            driveLoop()
        } finally {
            runCatching { session.close() }
        }
    }

    private fun driveLoop() {
        var running = true
        var pauseBeganMs = -1L
        var clockOffsetMs = 0L
        while (running && !stopRequested) {
            val now = env.clockMs()
            if (backgroundPaused) {
                if (pauseBeganMs < 0L) pauseBeganMs = now
                waitWhilePaused()
            } else {
                if (pauseBeganMs >= 0L) {
                    clockOffsetMs += now - pauseBeganMs
                    pauseBeganMs = -1L
                }
                running = stepOnce(now - clockOffsetMs)
            }
        }
    }

    /** 后台冻结期：按 [PAUSE_POLL_MS] 轮询复查 paused / stop，被投递唤醒即回循环顶。 */
    private fun waitWhilePaused() {
        synchronized(lock) {
            if (!stopRequested) {
                try {
                    lock.wait(PAUSE_POLL_MS)
                } catch (_: InterruptedException) {
                    // 外部唤醒后回到循环顶复查 paused / stop
                }
            }
        }
    }

    /**
     * 前进一拍：投递 → tick → 取 Fault → 刷帧 → 等待下拍。返回 false 表示会话结束或已请求停止
     * （停止时由循环条件统一收口，不在这里抛）。
     */
    private fun stepOnce(activeNow: Long): Boolean {
        val batch: List<String>
        val actionBatch: List<(RustKernelSession) -> Unit>
        synchronized(lock) {
            batch = pending.toList()
            pending.clear()
            actionBatch = actions.toList()
            actions.clear()
        }
        for (text in batch) session.submitText(text, activeNow)
        for (action in actionBatch) action(session)
        val touched = batch.isNotEmpty() || actionBatch.isNotEmpty()
        if (stopRequested) return false
        val st = session.tick(activeNow)
        val drained = session.drainFaultEvent()
        val faultWire = drained?.wire ?: session.consumeLastFaultV2()
        val fault = drained?.message ?: session.consumeLastFault()
        val frame = refreshDisplayIfChanged(st, force = touched)
        if (fault != null || faultWire != null || st.state == KernelSessionWire.STATE_FAULT) {
            throw RustKernelException(fault ?: faultWire?.message ?: "Rust 会话进入 Fault 状态", null, faultWire)
        }
        env.onVmTick()
        val running = st.state != KernelSessionWire.STATE_FINISHED
        if (running) parkUntilWake(nextWaitMs(frame, st.budgetExhausted != 0, activeNow))
        return running
    }

    private fun refreshDisplayIfChanged(
        st: KernelSessionWire.SessionState,
        force: Boolean,
    ): KernelSessionWire.SessionDisplay {
        lastWaitGen = st.waitGen
        val changed = st.consoleSeq != appliedConsoleSeq ||
            st.state != appliedState ||
            st.waitKind != appliedWaitKind ||
            st.waitGen != appliedWaitGen
        val prev = lastFrame
        if (!changed && !force && prev != null) return prev
        val frame = session.display()
        lastFrame = frame
        appliedConsoleSeq = st.consoleSeq
        appliedState = st.state
        appliedWaitKind = st.waitKind
        appliedWaitGen = st.waitGen
        sink.applyExternalFrame(RustDisplayMapper.toDisplayLines(frame, env.fontWidth), frame.clientWidth, frame.generation)
        return frame
    }

    private fun parkUntilWake(waitMs: Long) {
        if (waitMs <= 0L) {
            Thread.yield()
        } else {
            synchronized(lock) {
                if (pending.isEmpty() && actions.isEmpty() && !stopRequested) {
                    try {
                        lock.wait(waitMs)
                    } catch (_: InterruptedException) {
                        // close() interrupt 或外部唤醒：回到循环顶查 stopRequested / 队列
                    }
                }
            }
        }
    }

    companion object {
        private const val INPUT_REARM_MS = 250L
        private const val TIME_SLICE_MS = 50L
        private const val IDLE_PARK_MS = 50L
        private const val READY_TIMEOUT_MS = 15_000L
        private const val MIN_PARK_MS = 10L
        private const val PAUSE_POLL_MS = 50L

        /** 计算下一次 tick 前的最长休眠毫秒；0 表示立即继续 tick（Running 或预算耗尽继续步进）。 */
        fun nextWaitMs(
            frame: KernelSessionWire.SessionDisplay?,
            budgetExhausted: Boolean,
            nowMs: Long,
        ): Long = when {
            budgetExhausted || frame == null -> 0L
            frame.waitKind == KernelSessionWire.WAIT_TIME -> {
                val rem = frame.waitUntilMs - nowMs
                if (rem <= 0L) 0L else rem.coerceAtMost(TIME_SLICE_MS)
            }
            frame.state == KernelSessionWire.STATE_RUNNING -> 0L
            frame.waitKind == KernelSessionWire.WAIT_INPUT ||
                frame.waitKind == KernelSessionWire.WAIT_OPENING_MENU -> {
                val rem = frame.waitUntilMs - nowMs
                if (frame.waitUntilMs > nowMs) rem.coerceAtMost(INPUT_REARM_MS) else INPUT_REARM_MS
            }
            else -> IDLE_PARK_MS
        }
    }
}
