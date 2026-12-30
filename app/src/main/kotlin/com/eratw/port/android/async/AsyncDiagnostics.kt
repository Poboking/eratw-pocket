package com.eratw.port.android.async

import com.kotera.port.core.async.EngineAsyncRuntime
import com.kotera.port.core.async.JobHandle
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * 异步引擎心跳诊断快照（ASYNC-C 第一期，Heartbeat 三件套）。
 *
 * 不新造遥测框架：本类只做**读数聚合**，结果经 [line] 拼成一行，由 GameHost 接到既有
 * 诊断面（Logcat `Log.i` 节流输出 + `ErrorReportCollector` 报告行 `asyncHeartbeatReportLine`）。
 *
 * ## 三件套对应关系
 *
 * 1. **cancel 后仍有 job 存活**：[AsyncHeartbeatSnapshot.survivingJobs] 取
 *    `JobSystem.activeTasks()`（权威计数，含在跑与排队）；[oldestJobAgeMs] 是 app 侧
 *    登记句柄的最老存活年龄（best-effort，见下「已知口径」）。
 * 2. **mailbox 积压**：[mailboxDepth] 取 `VmMailbox.size()`；[oldestMailboxAgeMs] 是 app 侧
 *    成功投递时间戳 FIFO 队首年龄（best-effort）；[mailboxDroppedThisFrame] 是本帧
 *    `droppedStale` 增量（本帧被丢弃的过期命令数）。
 * 3. **stale 计数**：[staleTotal] 取 `VmMailbox.droppedStale()` 累计值（generation 过期被丢弃）。
 *
 * ## 已知口径（P0 公开面限制，TODO 给 B 路）
 *
 * - `JobSystem` / `VmMailbox` 的 P0 公开面**不暴露单条任务/信封的入队时间戳**，因此
 *   「最老 job 年龄 / 最老条目年龄」只能覆盖 **app 侧自己提交/投递** 的对象（存档 IO、
 *   存档完成回调）。权威的全量最老年龄需要 core-async 在 P1 暴露（B 路 EngineScope 落地时补）。
 * - 计数（activeTasks / size / droppedStale）是 core-async 原子量，权威可信。
 *
 * 线程：`trackJob` / `noteMailboxPost` 可由 IO 线程调用（并发容器）；`frameBegin/frameEnd/
 * snapshot/line` 由 VM 线程在帧泵前后调用。
 */
internal class AsyncDiagnostics(
    private val runtime: EngineAsyncRuntime,
    private val nowNanos: () -> Long = System::nanoTime,
) {
    /** 快照数据类；字段含义见类 KDoc。 */
    data class Snapshot(
        val survivingJobs: Int,
        val oldestJobAgeMs: Long?,
        val mailboxDepth: Int,
        val oldestMailboxAgeMs: Long?,
        val mailboxDroppedThisFrame: Long,
        val staleTotal: Long,
        val accepting: Boolean,
    )

    /** app 侧提交的 job 句柄 → 提交单调时钟（纳秒）。 */
    private val trackedJobs = ConcurrentHashMap<JobHandle, Long>()

    /** app 侧成功 post 进邮箱的时间戳 FIFO；与邮箱 FIFO 同序，帧末按排空条数弹掉。 */
    private val mailboxPostNanos = ConcurrentLinkedQueue<Long>()

    private var staleBeforeFrame: Long = 0L
    private var mailboxBeforeFrame: Int = 0
    private var lastDroppedThisFrame: Long = 0L

    /** 登记一个 app 侧提交的 job（存档 IO 等），返回原句柄便于调用方继续 cancel。 */
    fun trackJob(handle: JobHandle): JobHandle {
        trackedJobs[handle] = nowNanos()
        return handle
    }

    /** 记录一次成功的邮箱投递（仅在 `VmMailbox.post` 返回 true 后调用）。 */
    fun noteMailboxPost() {
        mailboxPostNanos.add(nowNanos())
    }

    /** 帧泵前调用：记录 stale 累计与邮箱深度基线。 */
    fun frameBegin() {
        staleBeforeFrame = runtime.mailbox.droppedStale()
        mailboxBeforeFrame = runtime.mailbox.size()
    }

    /**
     * 帧泵后调用：算本帧 stale 丢弃增量，并按邮箱深度差弹掉已消费的投递时间戳
     * （深度差 = 应用条数 + 过期丢弃条数，FIFO 顺序一致）。
     */
    fun frameEnd() {
        val staleNow = runtime.mailbox.droppedStale()
        lastDroppedThisFrame = (staleNow - staleBeforeFrame).coerceAtLeast(0L)
        val consumed = (mailboxBeforeFrame - runtime.mailbox.size()).coerceAtLeast(0)
        repeat(consumed) { mailboxPostNanos.poll() }
        // 顺手清理已完成的 job 账本，避免长局无限增长。
        val iterator = trackedJobs.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().key.isDone) iterator.remove()
        }
    }

    /** 取当前快照（不依赖帧边界，调试面板可随时调）。 */
    fun snapshot(): Snapshot {
        val now = nowNanos()
        var oldestJobAge: Long? = null
        trackedJobs.forEach { (handle, startedAt) ->
            if (!handle.isDone) {
                val ageMs = (now - startedAt) / NANOS_PER_MS
                if (oldestJobAge == null || ageMs > oldestJobAge!!) oldestJobAge = ageMs
            }
        }
        val oldestMailboxAge = mailboxPostNanos.peek()?.let { (now - it) / NANOS_PER_MS }
        return Snapshot(
            survivingJobs = runtime.jobs.activeTasks(),
            oldestJobAgeMs = oldestJobAge,
            mailboxDepth = runtime.mailbox.size(),
            oldestMailboxAgeMs = oldestMailboxAge,
            mailboxDroppedThisFrame = lastDroppedThisFrame,
            staleTotal = runtime.mailbox.droppedStale(),
            accepting = runtime.isAccepting,
        )
    }

    /** 一行可读诊断，接 Logcat / 错误报告；空值显示 `-`。 */
    fun line(): String {
        val s = snapshot()
        return buildString {
            append("async jobs=").append(s.survivingJobs)
            append(" oldestJob=").append(s.oldestJobAgeMs?.toString() ?: "-").append("ms")
            append(" mailbox=").append(s.mailboxDepth)
            append(" oldestMail=").append(s.oldestMailboxAgeMs?.toString() ?: "-").append("ms")
            append(" dropFrame=").append(s.mailboxDroppedThisFrame)
            append(" stale=").append(s.staleTotal)
            append(" accepting=").append(if (s.accepting) "1" else "0")
        }
    }

    /**
     * 取消所有 app 侧登记且**尚未开始**的 job 句柄，返回取消条数。
     *
     * P0 语义（[JobHandle.cancel]）：只取消排队中的任务，**不强杀在跑任务**；
     * 在跑的存档 IO 由 `JobSystem` io 单线程协作退出（任务体不响应中断时会跑完）。
     * 玩家横带点击取消入口调本方法 + 取消当前会话令牌；协作式取消待 B 路 EngineScope。
     */
    fun cancelTrackedJobs(): Int {
        var cancelled = 0
        trackedJobs.keys.forEach { handle ->
            if (!handle.isDone) {
                handle.cancel()
                cancelled++
            }
        }
        return cancelled
    }

    private companion object {
        const val NANOS_PER_MS: Long = 1_000_000L
    }
}
