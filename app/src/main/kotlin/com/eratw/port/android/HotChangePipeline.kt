package com.eratw.port.android

import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * 口上包热变更的**链装配后台管线**（单飞 + 代号作废）。
 *
 * 为什么要有这一层：按盘面重建链（解码全部 `.erbm` + 链接全部模块）本来跑在 VM 线程的
 * 页边界，重连锁大时会把一次页切换拖成长任务。本管线把「装配」搬到独立的单线程上，
 * 由 [GameHost] 在页边界只做三件轻活：提交、取回、在 VM 线程发布视图并回填结果。
 *
 * ## 三条纪律
 *
 * - **单飞**：一个实例只用一个后台线程，任何时刻最多一个装配在跑（多次提交在队列里
 *   顺序执行）。
 * - **代号作废**：每次 [submit] 自增代号；只有调用方 [poll] 时代号仍是最新的结果才算数。
 *   期间盘面被再次改动（新请求入队）或会话关闭（[invalidate]/[close]）都会让旧结果
 *   作废，绝不让「基于旧盘面装配出的链」覆盖运行中视图。
 * - **留痕不跨线程**：装配期日志先缓冲在本次任务里，随 [Completed.logLines] 交回，
 *   由 VM 线程逐条写进诊断面 —— 后台线程不直接触碰诊断/日志出口。
 *
 * 装配动作由调用方以 lambda 注入（生产 = `ModChainAssembly.assembleWithCatalog`），
 * 本类不 import 装配实现，便于纯 JVM 定向测试。
 */
internal class HotChangePipeline {

    /** 一次后台装配的完成读数。 */
    class Completed(
        /** 提交时返回的代号；调用方用它判「是否已被新提交/关闭作废」。 */
        val generation: Long,
        /** 装配产物；null = 盘面已无模块（回 base 视图）。 */
        val outcome: ModChainAssemblyOutcome?,
        /** 装配抛出的异常；非 null 时 outcome 必为 null。 */
        val error: Throwable?,
        /** 装配期留痕行（按产生顺序），由调用方在 VM 线程落盘。 */
        val logLines: List<String>,
    )

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mod-hot-change").apply { isDaemon = true }
    }

    private val lock = Any()
    private var generation = 0L
    private var inFlight = false
    private var completed: Completed? = null

    /**
     * 提交一次装配，返回本次代号。若已有在飞任务，它仍会执行完，但结果因代号过期被丢弃
     * ——「最新提交胜出」。
     *
     * @param assembly 真正的装配动作；`logSink` 是本次任务的缓冲入口，调用方把它传给
     *   装配器（如 `ChainAssemblyInputs.copy(logSink = logSink)`）。
     */
    fun submit(assembly: (logSink: (String) -> Unit) -> ModChainAssemblyOutcome?): Long {
        val gen = synchronized(lock) {
            generation += 1
            inFlight = true
            completed = null
            generation
        }
        try {
            executor.execute {
                val lines = ArrayList<String>()
                val result = runCatching { assembly { lines += it } }
                val done = Completed(gen, result.getOrNull(), result.exceptionOrNull(), lines)
                synchronized(lock) {
                    // 只有「仍是最新代号」才落成可取的完成件；过期结果直接丢弃。
                    if (gen == generation) {
                        inFlight = false
                        completed = done
                    }
                }
            }
        } catch (e: RejectedExecutionException) {
            // 宿主已 close（executor 关停）：不再接受新装配。把失败收成完成件交给调用方，
            // 让它在 VM 线程统一回退并留痕，绝不把 inFlight 永久挂住。
            synchronized(lock) {
                if (gen == generation) {
                    inFlight = false
                    completed = Completed(gen, null, e, emptyList())
                }
            }
        }
        return gen
    }

    /** 是否仍有未完成的装配（页边界据此决定本拍能否提交新批次）。 */
    fun hasInFlight(): Boolean = synchronized(lock) { inFlight }

    /**
     * 取走一次「仍是最新代号」的完成件；还没完成 / 已被作废都返回 null。
     * 只在 [hasInFlight] 为 false 之后调用才有意义（完成件只在任务结束时落成）。
     */
    fun poll(): Completed? = synchronized(lock) {
        val done = completed
        if (done != null && done.generation == generation) {
            completed = null
            done
        } else {
            null
        }
    }

    /** 作废在飞与已完成结果（盘面被再次改动 / 会话关闭时调用）。 */
    fun invalidate() {
        synchronized(lock) {
            generation += 1
            inFlight = false
            completed = null
        }
    }

    /** 宿主生命终点：作废并关掉后台线程（在飞装配若仍持有引用，随其跑完自然释放）。 */
    fun close() {
        invalidate()
        executor.shutdownNow()
    }
}
