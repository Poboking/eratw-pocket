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
    val perfLog: (String) -> Unit = {},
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

    // —— 性能采样（每 5s 汇总一行；输入响应逐笔记录）——
    private var perfWindowNanos = System.nanoTime()
    private var perfTicks = 0
    private var perfTickNanos = 0L
    private var perfTickMaxNanos = 0L
    private var perfDrains = 0
    private var perfDrainNanos = 0L
    private var perfDisplays = 0
    private var perfDisplayNanos = 0L
    private var perfDisplayMaxNanos = 0L
    private var perfMaps = 0
    private var perfMapNanos = 0L
    private var perfApplies = 0
    private var perfApplyNanos = 0L
    private var perfParks = 0
    @Volatile
    private var pendingSinceNanos = 0L

    fun postInput(text: String) {
        synchronized(lock) {
            if (pending.isEmpty() && actions.isEmpty()) pendingSinceNanos = System.nanoTime()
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
            if (pending.isEmpty() && actions.isEmpty()) pendingSinceNanos = System.nanoTime()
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
            val perfLoadBegan = System.nanoTime()
            session.load(env.erbcFilePath, env.writeRootPath, sink.clientWidth)
            val perfLoadDone = System.nanoTime()
            env.perfLog("session.load ${(perfLoadDone - perfLoadBegan) / 1_000_000}ms")
            // 首帧前：反复 tick 直到有内容 / 终局 / 超时；无内容且没终局就按等待形态歇一拍再来。
            val deadline = env.clockMs() + READY_TIMEOUT_MS
            var hasContent = false
            var finished = false
            var active = true
            var startupTicks = 0
            while (active) {
                startupTicks++
                val tickBegan = System.nanoTime()
                val st = session.tick(env.clockMs())
                val tickTook = System.nanoTime() - tickBegan
                perfTicks++
                perfTickNanos += tickTook
                if (tickTook > perfTickMaxNanos) perfTickMaxNanos = tickTook
                val drainBegan = System.nanoTime()
                // 正常 tick 的回复信封已捎带 Fault；只有进入 FAULT 态才需要额外 drain，
                // 避免每拍一次无谓 JNI 事件批编码/解码（WAIT 轮询与动画帧都走这里）。
                val drained = if (st.state == KernelSessionWire.STATE_FAULT) session.drainFaultEvent() else null
                perfDrains++
                perfDrainNanos += System.nanoTime() - drainBegan
                val faultWire = drained?.wire ?: session.consumeLastFaultV2()
                val fault = drained?.message ?: session.consumeLastFault()
                val frame = refreshDisplayIfChanged(st, force = true)
                // 有可渲染内容即可交给界面：除控制台序号/结果值外，首帧本身（标题页文本或输入项）
                // 已经是可见画面；旧实现漏判 frame 内容，导致首拍空等满 READY_TIMEOUT_MS 才 onReady。
                val frameHasContent = frame.lines.isNotEmpty() || frame.options.isNotEmpty()
                if (st.consoleSeq > 0L || st.hasValue != 0 || frameHasContent) hasContent = true
                if (st.state == KernelSessionWire.STATE_FINISHED || st.state == KernelSessionWire.STATE_FAULT) finished = true
                if (fault != null || faultWire != null || st.state == KernelSessionWire.STATE_FAULT) {
                    throw RustKernelException(fault ?: faultWire?.message ?: "Rust 会话启动期进入 Fault 状态", null, faultWire)
                }
                if (!hasContent && !finished && st.budgetExhausted == 0) {
                    val wait = nextWaitMs(frame, false, env.clockMs()).coerceAtLeast(MIN_PARK_MS)
                    val left = (deadline - env.clockMs()).coerceAtLeast(MIN_PARK_MS)
                    // 无内容阶段只做短轮询（50ms 上限）：旧实现把 WAIT_INPUT 的 Long.MAX_VALUE
                    // 截成整段 15s 启动 deadline，直接白睡 15 秒才交给界面。
                    parkUntilWake(wait.coerceAtMost(left).coerceAtMost(50L))
                }
                active = !stopRequested && !(hasContent || finished) && env.clockMs() < deadline
            }
            env.perfLog("startup ticks=$startupTicks tickTotal=${perfTickNanos / 1_000_000}ms")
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
        val inputSince = pendingSinceNanos
        if (touched) {
            synchronized(lock) {
                if (pending.isEmpty() && actions.isEmpty()) pendingSinceNanos = 0L
            }
        }
        if (stopRequested) return false
        val tickBegan = System.nanoTime()
        // 长任务分片：每拍最多执行 30 万条语句后让出返回驱动层，避免单次 JNI tick 独占
        // VM 线程数百毫秒；中间拍只续跑不刷帧，输入队列在拍间立刻被驱动层收取，总耗时不变。
        val st = session.tick(activeNow, TICK_SLICE_INSTRUCTIONS)
        val tickTook = System.nanoTime() - tickBegan
        val deltaExec = if (st.executed >= lastSessionExecuted) st.executed - lastSessionExecuted else st.executed
        lastSessionExecuted = st.executed
        if (tickTook > 25_000_000L) {
            env.perfLog(
                "tick slice=%.1fms exec=%d state=%d exh=%d".format(
                    tickTook / 1e6, deltaExec, st.state, st.budgetExhausted,
                ),
            )
        }
        perfTicks++
        perfTickNanos += tickTook
        if (tickTook > perfTickMaxNanos) perfTickMaxNanos = tickTook
        val drainBegan = System.nanoTime()
        val drained = if (st.state == KernelSessionWire.STATE_FAULT) session.drainFaultEvent() else null
        perfDrains++
        perfDrainNanos += System.nanoTime() - drainBegan
        val faultWire = drained?.wire ?: session.consumeLastFaultV2()
        val fault = drained?.message ?: session.consumeLastFault()
        // 预算耗尽但状态仍为 Running：这只是同一逻辑拍的中间态，驱动会立即续跑下一 tick。
        // 此时若先 refreshDisplay 会把半成品画面解码/排版/上屏一遍（白耗 ~150ms 且闪中间页），
        // 直接合并到续跑后的最终等待帧再显示；输入延迟日志也累计到最终帧一起报。
        val intermediate = st.state == KernelSessionWire.STATE_RUNNING && st.budgetExhausted != 0
        if (touched && inputSince != 0L) {
            pendingInputStartNs = inputSince
            pendingInputTickNs = 0L
            pendingInputSlices = 0
            pendingInputExec = 0L
        }
        if (pendingInputStartNs != 0L) {
            pendingInputSlices++
            pendingInputExec += deltaExec
        }
        if (intermediate) {
            if (pendingInputStartNs != 0L) pendingInputTickNs += tickTook
        } else {
            val frame = refreshDisplayIfChanged(st, force = touched)
            if (pendingInputStartNs != 0L) {
                pendingInputTickNs += tickTook
                val totalMs = (System.nanoTime() - pendingInputStartNs) / 1_000_000.0
                env.perfLog(
                    "input->apply %.1fms (tick=%.1f slices=%d exec=%d display=%.1f map=%.1f apply=%.1f seq=${st.consoleSeq} state=${st.state})".format(
                        totalMs, pendingInputTickNs / 1e6, pendingInputSlices, pendingInputExec,
                        lastDisplayNs / 1e6, lastMapNs / 1e6, lastApplyNs / 1e6,
                    ),
                )
                pendingInputStartNs = 0L
                pendingInputTickNs = 0L
                pendingInputSlices = 0
                pendingInputExec = 0L
            }
            if (fault != null || faultWire != null || st.state == KernelSessionWire.STATE_FAULT) {
                throw RustKernelException(fault ?: faultWire?.message ?: "Rust 会话进入 Fault 状态", null, faultWire)
            }
            env.onVmTick()
            val running = st.state != KernelSessionWire.STATE_FINISHED
            if (running) {
                val waitMs = nextWaitMs(frame, st.budgetExhausted != 0, activeNow)
                perfParks++
                perfMaybeFlush()
                parkUntilWake(waitMs)
            }
            return running
        }
        if (fault != null || faultWire != null || st.state == KernelSessionWire.STATE_FAULT) {
            throw RustKernelException(fault ?: faultWire?.message ?: "Rust 会话进入 Fault 状态", null, faultWire)
        }
        env.onVmTick()
        perfParks++
        perfMaybeFlush()
        parkUntilWake(nextWaitMs(lastFrame, true, activeNow))
        return true
    }

    private var pendingInputStartNs = 0L
    private var pendingInputTickNs = 0L
    private var pendingInputSlices = 0
    private var pendingInputExec = 0L
    private var lastSessionExecuted = 0L

    private var lastDisplayNs = 0L
    private var lastMapNs = 0L
    private var lastApplyNs = 0L

    private fun perfMaybeFlush() {
        val now = System.nanoTime()
        val elapsed = now - perfWindowNanos
        if (elapsed < 5_000_000_000L) return
        perfWindowNanos = now
        val ms = 1e6
        env.perfLog(
            "5s: ticks=${perfTicks} tick=${perfTickNanos / ms / perfTicks.coerceAtLeast(1)}ms" +
                "(max=${perfTickMaxNanos / ms}ms) drain=${perfDrains} drainAvg=${perfDrainNanos / ms / perfDrains.coerceAtLeast(1)}ms" +
                " displays=${perfDisplays} displayAvg=${perfDisplayNanos / ms / perfDisplays.coerceAtLeast(1)}ms" +
                "(max=${perfDisplayMaxNanos / ms}ms) maps=${perfMaps} mapAvg=${perfMapNanos / ms / perfMaps.coerceAtLeast(1)}ms" +
                " applies=${perfApplies} applyAvg=${perfApplyNanos / ms / perfApplies.coerceAtLeast(1)}ms parks=${perfParks}",
        )
        perfWindowNanos = now
        perfTicks = 0; perfTickNanos = 0L; perfTickMaxNanos = 0L
        perfDrains = 0; perfDrainNanos = 0L
        perfDisplays = 0; perfDisplayNanos = 0L; perfDisplayMaxNanos = 0L
        perfMaps = 0; perfMapNanos = 0L
        perfApplies = 0; perfApplyNanos = 0L
        perfParks = 0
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
        val displayBegan = System.nanoTime()
        val frame = session.display()
        val displayNs = System.nanoTime() - displayBegan
        lastDisplayNs = displayNs
        perfDisplays++
        perfDisplayNanos += displayNs
        if (displayNs > perfDisplayMaxNanos) perfDisplayMaxNanos = displayNs
        val mapBegan = System.nanoTime()
        val lines = RustDisplayMapper.toDisplayLines(frame, env.fontWidth)
        val mapNs = System.nanoTime() - mapBegan
        lastMapNs = mapNs
        perfMaps++
        perfMapNanos += mapNs
        val applyBegan = System.nanoTime()
        sink.applyExternalFrame(lines, frame.clientWidth, frame.generation)
        val applyNs = System.nanoTime() - applyBegan
        lastApplyNs = applyNs
        perfApplies++
        perfApplyNanos += applyNs
        lastFrame = frame
        appliedConsoleSeq = st.consoleSeq
        appliedState = st.state
        appliedWaitKind = st.waitKind
        appliedWaitGen = st.waitGen
        return frame
    }

    private fun parkUntilWake(waitMs: Long) {
        if (waitMs <= 0L) {
            Thread.yield()
        } else {
            synchronized(lock) {
                if (pending.isEmpty() && actions.isEmpty() && !stopRequested) {
                    try {
                        if (waitMs == Long.MAX_VALUE) lock.wait() else lock.wait(waitMs)
                    } catch (_: InterruptedException) {
                        // close() interrupt 或外部唤醒：回到循环顶查 stopRequested / 队列
                    }
                }
            }
        }
    }

    companion object {
        private const val READY_TIMEOUT_MS = 15_000L
        private const val MIN_PARK_MS = 10L
        private const val PAUSE_POLL_MS = 50L
        /** 长任务每拍语句预算：约数十毫秒一片，拍间检查输入/停止/暂停并让出线程。 */
        private const val TICK_SLICE_INSTRUCTIONS = 300_000L

        /** 计算下一次 tick 前的最长休眠毫秒；0 表示立即继续 tick（Running 或预算耗尽继续步进）。 */
        fun nextWaitMs(
            frame: KernelSessionWire.SessionDisplay?,
            budgetExhausted: Boolean,
            nowMs: Long,
        ): Long = when {
            budgetExhausted || frame == null -> 0L
            frame.waitKind == KernelSessionWire.WAIT_TIME -> {
                val rem = frame.waitUntilMs - nowMs
                if (rem <= 0L) 0L else rem
            }
            frame.state == KernelSessionWire.STATE_RUNNING -> 0L
            frame.waitKind == KernelSessionWire.WAIT_INPUT ||
                frame.waitKind == KernelSessionWire.WAIT_OPENING_MENU -> {
                // 输入等待只在有真实超时 deadline 时定时唤醒；无限等待直接挂起，
                // 由输入投递/停止/ptt 的 notifyAll 唤醒（消除 250ms 轮询空转）。
                if (frame.waitUntilMs > nowMs) frame.waitUntilMs - nowMs else Long.MAX_VALUE
            }
            else -> 50L
        }
    }
}
