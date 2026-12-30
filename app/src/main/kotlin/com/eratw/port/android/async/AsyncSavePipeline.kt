package com.eratw.port.android.async

import com.kotera.port.core.async.EngineAsyncRuntime
import com.kotera.port.core.async.JobHandle
import com.kotera.port.core.host.async.VmCommand
import com.eratw.port.platform.io.AtomicFile
import java.io.File

/**
 * 一次异步存档的结局。
 *
 * 立即返回的结局（VM 线程同步拿到）：[Dispatched] / [QuiesceRejected] / [SnapshotFailed]；
 * IO 完成后经邮箱命令在 VM 线程回调的结局：[Success] / [Failed]。
 */
sealed class AsyncSaveOutcome {
    /** 已通过 quiesce 闸、snapshot 完成，IO 任务已提交（结果稍后经 onDone 回来）。 */
    data object Dispatched : AsyncSaveOutcome()

    /** quiesce(generation) 返回 false：宽限期内没停稳，本次存档**放弃、未落盘**（调用方给玩家提示）。 */
    data object QuiesceRejected : AsyncSaveOutcome()

    /** VM 线程 snapshot() 抛异常：未提交 IO，原档不动。 */
    data class SnapshotFailed(val reason: String) : AsyncSaveOutcome()

    /** IO 原子落盘成功；[backup] 是上一版备份（首次写为 null）。 */
    data class Success(val target: File, val backup: File?) : AsyncSaveOutcome()

    /** IO 落盘失败；[AtomicFile] 保证正式档保持调用前状态。 */
    data class Failed(val target: File, val reason: String) : AsyncSaveOutcome()
}

/**
 * 生产快照提供者：由宿主装配 core-vm 序列化（app 侧见 [SaveSnapshot]），供管线免传 lambda。
 *
 * 契约：[produce] 只在 **VM 线程**被管线调用，只做内存序列化并返回与同步存档同格式的字节，
 * **绝不落盘**（tmp/fsync/rename/bak 全在 io 线程的 [AtomicFile.write] 内完成）。
 */
internal fun interface AsyncSaveSnapshotProducer {
    fun produce(): ByteArray
}

/**
 * 异步存档管线（ASYNC-C 第一期，验收点：quiesce=false 坚决不落盘）。
 *
 * ## 线程模型（架构铁律 1/2/3）
 *
 * 1. **VM 线程**调 [requestSave]：先 `runtime.quiesce(generation)` 静默屏障，
 *    通过后在 VM 线程执行 [snapshot]（读 `VariableStore`，工作线程绝不碰）；
 * 2. 字节交给 `JobSystem` 的 **io 单线程**：[AtomicFile.write] 做 tmp+fsync+rename+bak；
 * 3. IO 完成后把结果封装成 [VmCommand] 投进 `VmMailbox`，由 VM 线程在帧泵 drain 时
 *    于语句边界应用（顺序 = 入队序号，代际不符被邮箱丢弃）。
 *
 * ## 失败语义
 *
 * - quiesce false：**不 snapshot、不提交 IO、不写任何字节**，返回 [AsyncSaveOutcome.QuiesceRejected]，
 *   由 GameHost 给玩家一行可见提示（不许静默丢档）；
 * - snapshot 失败：不提交 IO，原档不动；
 * - IO 失败：[AtomicFile] 在最终 rename 前失败都保留原档，回调 [AsyncSaveOutcome.Failed]；
 * - 邮箱满/运行时已关：完成结果无法回 VM 线程，只复位在飞标志，**绝不阻塞 IO 线程**。
 *
 * ## 代际
 *
 * 每个操作带 `generation`（取自 [generationProvider]，GameHost 在会话关闭/读档/切场景时 ++）。
 * 旧代际的完成命令由 `VmMailbox` 丢弃，旧结果不会应用到新会话。
 *
 * ## 生产快照生产者
 *
 * 管线本体不依赖 core-vm 序列化：构造时可注入 [AsyncSaveSnapshotProducer]（app 侧由
 * [SaveSnapshot] 用 core-vm 公开的 `SaveCapture.normal` / `SaveCapture.global` 加
 * `SaveCodec.write` 装配，其内部即生产路 `emitNormal` / `emitGlobal` 的同一段序），
 * 调用方即可用两参重载 `requestSave(target, onDone)` 免传 lambda；既有三参重载
 * `requestSave(target, snapshot, onDone)` 保留给测试与特殊档型。
 *
 * 生产者契约：**只在 VM 线程执行、只做序列化、绝不落盘**——落盘是 io 单线程上
 * [AtomicFile.write] 的职责，生产者不得碰文件系统。
 *
 * GameHost 会话级生产者的装配调用点由 P2 接线（本路不改 GameHost，见交付报告）。
 */
internal class AsyncSavePipeline(
    private val runtime: EngineAsyncRuntime,
    private val generationProvider: () -> Long,
    private val diagnostics: AsyncDiagnostics? = null,
    private val quiesceGraceMs: Long = EngineAsyncRuntime.QUIESCE_GRACE_MS,
    private val snapshotProducer: AsyncSaveSnapshotProducer? = null,
) {
    /**
     * 是否有存档 IO 在飞（横带取消入口据此判断是否消费点击）。
     *
     * **判据是 IO 任务本身**，不是手工记账的布尔：[JobHandle.isDone] 由线程池给出单一真值，
     * 因此不存在「完成回执被邮箱按代际丢弃 / 邮包满被丢」之后标志永久卡真的可能
     * （旧写法 `inFlight = false` 只写在 VmCommand 里，丢掉即泄漏）。
     */
    @Volatile
    private var inFlightHandle: JobHandle? = null

    val isInFlight: Boolean get() = inFlightHandle?.isDone == false

    /**
     * 请求一次异步存档。**只允许 VM 线程调用**（snapshot 读 VariableStore）。
     *
     * @param target 正式存档文件（原子写目标）
     * @param snapshot VM 线程上产出与既有存档格式完全一致的字节
     * @param onDone 完成回调；立即失败（quiesce/snapshot）在本调用线程同步回调，
     *        IO 成功/失败经邮箱命令在 VM 线程回调
     * @return 立即结局（[AsyncSaveOutcome.Dispatched] 表示已提交 IO）
     */
    fun requestSave(
        target: File,
        snapshot: () -> ByteArray,
        onDone: (AsyncSaveOutcome) -> Unit = {},
    ): AsyncSaveOutcome {
        val generation = generationProvider()

        // 1. 静默屏障：false = 宽限期内仍有在飞任务/邮箱未空，放弃本次存档。
        val quiet = try {
            runtime.quiesce(generation, quiesceGraceMs)
        } catch (t: Throwable) {
            false
        }
        if (!quiet) {
            runtime.resume()
            val outcome = AsyncSaveOutcome.QuiesceRejected
            onDone(outcome)
            return outcome
        }

        // 2. VM 线程 snapshot（VariableStore / 控制台只允许 VM 线程碰）。
        val bytes = try {
            snapshot()
        } catch (t: Throwable) {
            runtime.resume()
            val outcome = AsyncSaveOutcome.SnapshotFailed(
                "${t.javaClass.simpleName}:${t.message.orEmpty()}",
            )
            onDone(outcome)
            return outcome
        }

        // 3. IO 单线程串行落盘（JobSystem 唯一 io 池，天然消灭并发写）。
        val handle: JobHandle = runtime.jobs.submitIo(generation) {
            val outcome: AsyncSaveOutcome = try {
                val result = AtomicFile.write(target, bytes)
                AsyncSaveOutcome.Success(result.target, result.backup)
            } catch (t: Throwable) {
                AsyncSaveOutcome.Failed(target, "${t.javaClass.simpleName}:${t.message.orEmpty()}")
            } finally {
                // 存档 IO 结束后重新放行新任务（quiesce 曾把 accepting 置 false）。
                runtime.resume()
            }
            // 结果回 VM 线程；回不去（邮箱满/运行时已关/代际已换）也不影响在飞判据 ——
            // 标志由 JobHandle 派生，任务收尾即自动落回 false。
            runtime.mailbox.post(VmCommand { _ -> onDone(outcome) }, generation)
        }
        inFlightHandle = handle
        diagnostics?.trackJob(handle)
        return AsyncSaveOutcome.Dispatched
    }

    /**
     * 免传 snapshot lambda 的重载：使用构造时注入的 [snapshotProducer] 产出字节。
     *
     * 生产者只在 VM 线程执行、只做序列化、绝不落盘；未注入生产者时按 snapshot 失败收口
     * （[AsyncSaveOutcome.SnapshotFailed]），不提交 IO。其余 quiesce / 原子落盘 / 邮箱回调
     * 语义与三参 [requestSave] 完全一致。
     */
    fun requestSave(
        target: File,
        onDone: (AsyncSaveOutcome) -> Unit = {},
    ): AsyncSaveOutcome = requestSave(
        target = target,
        snapshot = {
            val producer = snapshotProducer
                ?: error("AsyncSavePipeline 未注入 snapshotProducer；请改用 requestSave(target, snapshot, onDone)")
            producer.produce()
        },
        onDone = onDone,
    )

    /**
     * 读档前的 quiesce 闸（ASYNC-C 第一期只交付闸门与语义，读档 IO 接线待 A 路）。
     *
     * @return true = 已停稳可安全读档；false = 放弃本次读档（调用方给玩家可见提示）。
     * 无论成败都 `resume()` 恢复放行，避免 accepting 永久关闭。
     */
    fun gateQuiesceForLoad(generation: Long): Boolean {
        val quiet = try {
            runtime.quiesce(generation, quiesceGraceMs)
        } catch (t: Throwable) {
            false
        }
        runtime.resume()
        return quiet
    }
}
