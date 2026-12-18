package com.eratw.port.android.render

/**
 * 一次降级的原因。写进 `UiPrefs.KEY_WGPU_FALLBACK`，也是上报事件里唯一的区分字段。
 *
 * 值的名字是**持久化格式**（偏好表里存的就是它）：改名等于让老记录作废，避免手滑。
 */
enum class WgpuFallbackReason {

    /** attach 后 [WgpuRenderWatchdog.FIRST_FRAME_TIMEOUT_MS] 内没有任何成功帧（黑屏/一直不出图）。 */
    FIRST_FRAME_TIMEOUT,

    /** 同一句柄连续 [WgpuRenderWatchdog.MAX_CONSECUTIVE_SUBMIT_FAILURES] 次 submit 被拒。 */
    SUBMIT_FAILURES,

    /** [WgpuRenderWatchdog.ATTACH_FAILURE_WINDOW_MS] 窗口内 attach 失败达到
     *  [WgpuRenderWatchdog.MAX_ATTACH_FAILURES_PER_WINDOW] 次（Surface 反复建不起来）。 */
    ATTACH_FAILURES,
}

/**
 * 一次降级的持久化记录：`versionCode + reason`。
 *
 * 两个字段都要：`versionCode` 判粘滞的边界（同版本不再试、升级后重试一次），`reason` 是
 * 复盘唯一线索（没有它，线上只知道「降过级」，不知道是哪条阈值动的手）。
 */
data class WgpuFallbackRecord(
    val versionCode: Long,
    val reason: WgpuFallbackReason,
)

/**
 * wgpu 呈现后端的运行时防呆状态机（CONTRACT-CONVERGE-S4 P4-4）。
 *
 * ## 为什么要有它
 *
 * S4 把 wgpu 从开发者调试位翻成玩家缺省路径，但玩家装上的包**撤回不了**：没有应用商店，
 * 也没有服务端强制下线已安装包的能力（见 S4 契约 §4.1）。所以第一道防线必须在客户端：
 * 一旦 wgpu 路径在真机上表现为「黑屏 / 一直不出图 / 每帧提交都被拒 / Surface 反复建不起来」，
 * 本 versionCode 内**当场退回 Canvas**并记一笔，此后冷启直接走 Canvas，不再拿玩家当试错样本。
 *
 * ## 纯状态机
 *
 * 本文件不 import 任何 `android.*`（也不依赖 `:render-wgpu` / `:render-ir` 类型），
 * 全部输入是「事件 + 当前时刻」，全部输出是 [WgpuVerdict]。时刻由调用方传进来（
 * `SystemClock.uptimeMillis()`），因此阈值边界可在纯 JVM 单测里逐毫秒钉死。
 * 真机接线在 `WgpuConsoleMount`（喂事件、执行 [WgpuFallbackSequence]）。
 *
 * ## 三条阈值（缺省值即合同值，构造参数只为单测压边界）
 *
 * 1. 首帧超时：[FIRST_FRAME_TIMEOUT_MS]（3000 ms）内没有任何**成功**帧 ⇒ 降级。
 * 2. 连续 submit 失败：同一句柄连续 [MAX_CONSECUTIVE_SUBMIT_FAILURES]（3）次被拒 ⇒ 降级；
 *    中间只要有一帧成功就清零（这是「连续」而不是「累计」）。
 * 3. attach 熔断：[ATTACH_FAILURE_WINDOW_MS]（60 s）滑动窗口内 attach 失败
 *    [MAX_ATTACH_FAILURES_PER_WINDOW]（5）次 ⇒ 降级。窗口外的那几次不计 —— 否则一局打半天
 *    攒够 5 次偶发失败就会被无辜踢回 Canvas。
 *
 * ## 线程
 *
 * submit 事件来自泵线程（`FrameIrSink.onFrame`），attach / 计时器事件来自 UI 线程。
 * 全部入口 `@Synchronized`：状态只有几个整数，锁竞争只发生在每帧一次的自增上，
 * 相对一帧几百微秒的原生提交可忽略。
 *
 * ## 一旦降级不再回头
 *
 * [degrade] 置位 [reason] 后所有入口都只返回 [WgpuVerdict.Keep]（等价于「已熔断，别再判」）；
 * 调用方据此**不得**再自动重建 —— 粘滞与冷启动门禁见 [isStickyFallback]。
 */
class WgpuRenderWatchdog(
    private val firstFrameTimeoutMs: Long = FIRST_FRAME_TIMEOUT_MS,
    private val maxConsecutiveSubmitFailures: Int = MAX_CONSECUTIVE_SUBMIT_FAILURES,
    private val maxAttachFailuresPerWindow: Int = MAX_ATTACH_FAILURES_PER_WINDOW,
    private val attachFailureWindowMs: Long = ATTACH_FAILURE_WINDOW_MS,
) {

    /** 未 attach 时的哨兵（`uptimeMillis` 可能为 0，不能用 0 表示「没有」）。 */
    private var attachedAtMillis: Long = NOT_ATTACHED

    private var firstFrameSeenValue: Boolean = false

    private var consecutiveSubmitFailuresValue: Int = 0

    /** 窗口内 attach 失败的时刻（滑动窗口，只留窗口内的）。 */
    private val attachFailureTimes: ArrayDeque<Long> = ArrayDeque()

    private var degradedReason: WgpuFallbackReason? = null

    /** 是否已熔断降级（true = 调用方必须已在走 Canvas 路径且不得再重建）。 */
    val isDegraded: Boolean
        get() = degradedReason != null

    /** 降级原因（未降级为 null）；`@Synchronized` getter 与写在同一把锁下。 */
    val reason: WgpuFallbackReason?
        @Synchronized get() = degradedReason

    /** attach 之后是否已见过成功帧（首帧闸的唯一判据）。 */
    val firstFrameSeen: Boolean
        @Synchronized get() = firstFrameSeenValue

    /** 连续 submit 失败计数（诊断读数；成功一帧即清零）。 */
    val consecutiveSubmitFailures: Int
        @Synchronized get() = consecutiveSubmitFailuresValue

    /**
     * 一次 attach（新建渲染器并绑定 surface）开始。重置本轮的「首帧未见 + 连续失败」，
     * 并把首帧窗口的起点钉在 [nowMillis] —— 尺寸变更/重建后重新计时是刻意的：
     * 新桥、新会话，玩家看到的仍是「这一面什么时候出图」。
     */
    @Synchronized
    fun onAttached(nowMillis: Long): WgpuVerdict {
        if (isDegraded) return WgpuVerdict.Keep
        attachedAtMillis = nowMillis
        firstFrameSeenValue = false
        consecutiveSubmitFailuresValue = 0
        return WgpuVerdict.Keep
    }

    /** attach 结束（正常摘除 / 尺寸变更拆桥）：停表，不再判首帧超时。 */
    @Synchronized
    fun onDetached() {
        attachedAtMillis = NOT_ATTACHED
        firstFrameSeenValue = false
        consecutiveSubmitFailuresValue = 0
    }

    /** 一次成功提交：首帧闸作废，连续失败清零。 */
    @Synchronized
    fun onFrameSubmitted(): WgpuVerdict {
        if (isDegraded) return WgpuVerdict.Keep
        firstFrameSeenValue = true
        consecutiveSubmitFailuresValue = 0
        return WgpuVerdict.Keep
    }

    /** 一次被拒的提交（`WgpuRenderer.submit` 返回 false）。 */
    @Synchronized
    fun onSubmitFailed(): WgpuVerdict {
        if (isDegraded) return WgpuVerdict.Keep
        consecutiveSubmitFailuresValue++
        return if (consecutiveSubmitFailuresValue < maxConsecutiveSubmitFailures) {
            WgpuVerdict.Keep
        } else {
            degrade(WgpuFallbackReason.SUBMIT_FAILURES)
        }
    }

    /**
     * 一次 attach 失败（surface 已就绪、原生会话却没建起来）。
     *
     * @param nowMillis 失败时刻；窗口按它滑动。
     */
    @Synchronized
    fun onAttachFailed(nowMillis: Long): WgpuVerdict {
        if (isDegraded) return WgpuVerdict.Keep
        pruneAttachFailures(nowMillis)
        attachFailureTimes.addLast(nowMillis)
        return if (attachFailureTimes.size < maxAttachFailuresPerWindow) {
            WgpuVerdict.Keep
        } else {
            degrade(WgpuFallbackReason.ATTACH_FAILURES)
        }
    }

    /**
     * 首帧计时器到点（壳层按 [firstFrameDeadlineMillis] 投递一次）。
     *
     * 边界：`now - attach >= timeout` 即降级 —— 「3000 ms **内**没有任何成功帧」的反面，
     * 所以 2999 ms 放行、3000 ms 与 3001 ms 都判降。
     */
    @Synchronized
    fun onFirstFrameDeadline(nowMillis: Long): WgpuVerdict {
        if (isDegraded) return WgpuVerdict.Keep
        val attachedAt = attachedAtMillis
        val waitingFirstFrame = attachedAt != NOT_ATTACHED && !firstFrameSeenValue
        val expired = waitingFirstFrame && nowMillis - attachedAt >= firstFrameTimeoutMs
        return if (expired) {
            degrade(WgpuFallbackReason.FIRST_FRAME_TIMEOUT)
        } else {
            WgpuVerdict.Keep
        }
    }

    /**
     * 首帧计时器该在哪个时刻到点；无需计时（未 attach / 已见首帧 / 已降级）返回 null。
     *
     * 壳层用它投递 `postDelayed`：状态机不持有 Handler，也不认识任何线程设施。
     */
    @Synchronized
    fun firstFrameDeadlineMillis(): Long? = when {
        degradedReason != null -> null
        attachedAtMillis == NOT_ATTACHED -> null
        firstFrameSeenValue -> null
        else -> attachedAtMillis + firstFrameTimeoutMs
    }

    /** 窗口内 attach 失败次数（诊断读数；顺带把过期项剪掉）。 */
    @Synchronized
    fun attachFailuresInWindow(nowMillis: Long): Int {
        pruneAttachFailures(nowMillis)
        return attachFailureTimes.size
    }

    private fun degrade(reason: WgpuFallbackReason): WgpuVerdict {
        degradedReason = reason
        return WgpuVerdict.Degrade(reason)
    }

    /** 只留 `(now - window, now]` 内的失败时刻；窗口外的不再计入熔断。 */
    private fun pruneAttachFailures(nowMillis: Long) {
        while (attachFailureTimes.isNotEmpty()) {
            val oldest = attachFailureTimes.first()
            if (nowMillis - oldest <= attachFailureWindowMs) return
            attachFailureTimes.removeFirst()
        }
    }

    companion object {

        /** 首帧超时：attach 后这么久没有任何成功帧就判死（合同 §2 P4-4 阈值 1）。 */
        const val FIRST_FRAME_TIMEOUT_MS: Long = 3000L

        /** 同一句柄连续这么多次 submit 被拒就判死（阈值 2）。 */
        const val MAX_CONSECUTIVE_SUBMIT_FAILURES: Int = 3

        /** attach 熔断窗口（阈值 3）。 */
        const val ATTACH_FAILURE_WINDOW_MS: Long = 60_000L

        /** 窗口内 attach 失败达到这个数就判死（阈值 3）。 */
        const val MAX_ATTACH_FAILURES_PER_WINDOW: Int = 5

        /** 「没 attach 过」的哨兵。 */
        const val NOT_ATTACHED: Long = -1L

        /**
         * 冷启动门禁：同 versionCode 内降级过 ⇒ 这次启动**不许**再建 wgpu 渲染器；
         * versionCode 升级（含回退包）⇒ 记录失效，允许重试一次。
         *
         * 为什么按 versionCode 而不是 versionName：侧载分发里同一 versionName 可以有多个
         * 构建（回退包就靠 versionCode 递增），玩家能装的判据只有 versionCode。
         *
         * @param storedVersionCode `KEY_WGPU_FALLBACK` 里记的 versionCode（无记录传 null）
         * @param currentVersionCode 本机当前 versionCode
         */
        fun isStickyFallback(storedVersionCode: Long?, currentVersionCode: Long): Boolean =
            storedVersionCode != null && storedVersionCode > 0L &&
                currentVersionCode > 0L && storedVersionCode == currentVersionCode
    }
}

/** [WgpuRenderWatchdog] 的一次判定结论。 */
sealed interface WgpuVerdict {

    /** 继续用 wgpu（未触发任何阈值）。 */
    data object Keep : WgpuVerdict

    /** 已熔断：调用方必须执行一次 [WgpuFallbackSequence.degrade]，此后不得再自动重建。 */
    data class Degrade(val reason: WgpuFallbackReason) : WgpuVerdict
}

/**
 * 降级的落点。抽取成接口只为让**调用顺序**能在纯 JVM 单测里逐条钉死：
 * 真机上这些步骤分散在控制台、SurfaceView、父容器与偏好表之间，顺序错了就是
 * 「泵线程还在往已清空的行表提交」或「SurfaceView 留在屏上盖住 Canvas」。
 *
 * 顺序即合同（S4 §2 P4-4 / §5.2）：
 * 停计时器 → 摘 FrameIrSink（= 停泵）→ 卸 wgpu 会话 → 恢复 `externalPresenting=false`
 * → 移除 SurfaceView → 落盘 → 上报一次。
 */
interface WgpuFallbackActions {

    /** 停首帧计时器与 attach 探测（此后不再有任何定时回调碰这台 mount）。 */
    fun stopTimers()

    /** 摘 FrameIrSink：`CanvasConsoleView.installFrameSink(null)` 内部会停掉泵线程。 */
    fun detachFrameSink()

    /** 卸 wgpu 会话（`WgpuRenderer.detach`）并断开 SurfaceView 的渲染器引用。 */
    fun unmountSurface()

    /** 把呈现权还给控制台（`externalPresenting = false`，背景/落笔随之恢复）。 */
    fun restoreCanvasPresenting()

    /** 从父容器移除 SurfaceView（残留覆盖层会一直盖住 Canvas）。 */
    fun removeSurfaceView()

    /** 写 `UiPrefs.KEY_WGPU_FALLBACK`（versionCode + reason）。 */
    fun persistFallback(record: WgpuFallbackRecord)

    /** 上报一次（通道不可用即静默；不含任何个人信息）。 */
    fun reportFallback(record: WgpuFallbackRecord)
}

/**
 * 降级动作的**唯一**执行序（一次性）。
 *
 * 幂等语义是「只做一次」而不是「可重复执行」：第二次 [degrade] 直接返回 false 且不碰任何
 * 步骤 —— 这条正是「降级后不得自动循环重建」的落点。控件侧的二次防线是
 * `WgpuConsoleMount` 的 blocked 闸（`mount` 在降级后恒返回 false）。
 */
class WgpuFallbackSequence(private val actions: WgpuFallbackActions) {

    /** 是否已经执行过（true 后不再有任何动作）。 */
    var isExecuted: Boolean = false
        private set

    /**
     * 按合同顺序执行一次降级。
     *
     * @return true = 本次真的执行了；false = 之前已经执行过（调用方无需再做任何事）
     */
    fun degrade(record: WgpuFallbackRecord): Boolean {
        if (isExecuted) return false
        isExecuted = true
        actions.stopTimers()
        actions.detachFrameSink()
        actions.unmountSurface()
        actions.restoreCanvasPresenting()
        actions.removeSurfaceView()
        actions.persistFallback(record)
        actions.reportFallback(record)
        return true
    }
}
