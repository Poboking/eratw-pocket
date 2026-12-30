package com.eratw.port.android

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import com.eratw.port.android.hybrid.SpriteThumbCacheHolder
import com.kotera.port.core.host.CBG_SLOT
import com.kotera.port.core.host.CbgPool
import com.kotera.port.core.host.GRAPHICS_SLOT
import com.kotera.port.core.host.GraphicsPool
import com.kotera.port.core.host.ImageLoadFailure
import com.kotera.port.core.host.MemoryBudget
import com.kotera.port.core.host.MemoryGovernor as CoreMemoryGovernor
import com.kotera.port.core.host.RuntimeAux
import com.kotera.port.core.host.SPRITE_SLOT
import com.kotera.port.core.host.SpriteEvictScratch
import com.kotera.port.core.host.SpritePool
import com.eratw.port.platform.image.SpriteBitmapSource
import com.eratw.port.platform.image.SpriteThumbCache
import com.kotera.port.render.canvas.CanvasConsoleView
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * 内存水位自救协调器（W1 自 GameHost 拆出）：把「堆 / 进程 / 系统三档水位判据 + 像素 /
 * 缓冲 / Native 三层回收 + 自救台账」从宿主里独立出去 —— 宿主只保留装配（实例化与读口注入）、
 * 公共 API 委托（`reclaimForBackgroundFootprint` / `trimGraphicsCaches` / `nativeCacheSnapshot` /
 * `reclaimDiagnosticsLine` / `requestStrongReclaim` 五口）与两个直调入口（回合边界
 * [releaseImagePixelsIfHeapHigh]、页中检查点 [drainReclaimRequests] + [pressureCheckpointReclaim]）。
 *
 * ## 线程口径（三分，调用方自证）
 * * **VM 线程专跑**：[releaseUnusedGraphics]（首行硬闸）及其全部内部路径、
 *   [releaseImagePixelsIfHeapHigh]（回合边界）、[drainReclaimRequests]（页中检查点）——
 *   图形池账本由 VM 语句流独占推进，回收必须与语句边界同步；
 * * **UI 线程专跑**：[reclaimForBackgroundFootprint]（onTrim 切后台入口，首行硬闸）——
 *   View 侧缓存只许主线程收；
 * * **跨线程安全**：池本体（SpritePool / GraphicsPool）自带 `@Synchronized` regime（见
 *   `GraphicsBuffer` 类 KDoc「回收侧会从 UI 线程遍历这张表」）；[releaseResourceImagePixels]
 *   的 sprite 像素 deferred 回收在**调用线程内直接执行**（池锁串行、scratch 仅锁内复用，
 *   VM/UI 两线程均可），其中 graphics 池 deferred 回收（[releaseGfxDeferredPixels]）仅 VM
 *   线程执行——UI 线程调用时只登记 [gfxSweepRequested]，由 VM 侧下一拍兑现。
 *
 * ## 与宿主的接缝
 * 宿主注入 [currentAux] / [graphicsFrames] / [heartbeat] / [saveCheckpointSignal] /
 * [saveCheckpointLedger] / [pngPayloadStatsLine] 六个读口与会话状态判据 [isBackground]；
 * 回收成果经 [onTurnReclaimSettled] 回流宿主的 HeapCensusPin 取证。判据真源在 `RunTrail`
 * （纯函数，RunWatch.kt），堆水位自救执行在 [HeapRescueRunner]（ExitForensics.kt）。
 */
internal class MemoryGovernor(
    private val context: Context,
    private val viewProvider: () -> CanvasConsoleView,
    private val onVmThread: () -> Boolean,
    private val onMainThread: () -> Boolean,
    private val isBackground: () -> Boolean,
    private val currentAux: () -> RuntimeAux?,
    private val graphicsFrames: () -> SpriteBitmapSource?,
    private val heartbeat: () -> Heartbeat?,
    private val saveCheckpointSignal: () -> CheckpointSignal,
    private val saveCheckpointLedger: () -> String,
    private val pngPayloadStatsLine: () -> String,
    private val onTurnReclaimSettled: (usedMiB: Long, maxMiB: Long) -> Unit,) {

    /** 动态视图读口：`GameHost.reattachView` 换绑后逐次取新值（弹窗/Toast/Context 自动跟随新壳）。 */
    private val view: CanvasConsoleView get() = viewProvider()

    // =========================================================================
    // 1. 回收请求旗标与暂存复用盘（跨线程登记 → VM 侧兑现）
    // =========================================================================

    @Volatile
    private var gfxSweepRequested = false

    @Volatile
    private var strongReclaimRequested = false

    private val csvBudgetEvictScratch = SpriteEvictScratch(CoreMemoryGovernor::noteGuardedGid)
    private val resourceImageEvictScratch = SpriteEvictScratch(CoreMemoryGovernor::noteGuardedGid)
    private val compositedEvictScratch = SpriteEvictScratch(CoreMemoryGovernor::noteGuardedGid)
    private val releaseGuardScratch = SpriteEvictScratch(CoreMemoryGovernor::noteGuardedGid)
    private val cbgGuardScratch = SpriteEvictScratch(CoreMemoryGovernor::noteGuardedGid)
    private val shedGuardScratch = SpriteEvictScratch(CoreMemoryGovernor::noteGuardedGid)
    private val shedInProgress = AtomicBoolean(false)

    init {
        val armed = DecodeShed.parseLedgerEnabled(System.getProperty(DecodeShed.LEDGER_SWITCH_PROPERTY))
        CoreMemoryGovernor.ledger.enabled = armed
        if (armed) {
            Log.i(
                TAG,
                "mem.ledger 已武装（${DecodeShed.LEDGER_SWITCH_PROPERTY}=true；前置=当前 A2 接线 + " +
                    "oom-fix-b B 相 + 验收；护单=isGuarded/在屏/CBG，屏外可逐缓冲）",
            )
        }
        CoreMemoryGovernor.registerShedHook(::shedForDecodeGate)
    }

    private var lastImageReleaseAtMs = -1L
    private var lastUnusedReleaseAtMs = -1L

    /** W3：上一次落地的 native 缩比（per-mille）；`-1` = 还没落地过。只在 band 变化时才动额度。 */
    @Volatile
    private var lastNativeScalePermille = -1

    /** W3 读数：当前落地的 native 缩比（`-1` = 本进程还没落地过，等价于没缩）。 */
    internal fun nativeScalePermilleReadout(): Int = lastNativeScalePermille

    private val foregroundFootprintHits = AtomicLong(0L)
    private val backgroundFootprintHits = AtomicLong(0L)
    private val backgroundHeapRescueHits = AtomicLong(0L)
    private val footprintFreedMiB = AtomicLong(0L)

    @Volatile
    private var lastBackgroundFootprintLine: String = ""

    @Volatile
    private var lastBackgroundHeapLine: String = ""

    private data class LimiterReadout(
        val config: MemoryLimiterConfig.DeviceConfig?,
        val diagnostics: String,
    )

    private val limiterReadout: LimiterReadout by lazy {
        val (config, diagnostics) = MemoryLimiterConfig.readDeviceWithDiagnostics()
        LimiterReadout(config, diagnostics)
    }

    private val memoryLimiterDevice: MemoryLimiterConfig.DeviceConfig?
        get() = limiterReadout.config

    private val heapRescue = HeapRescueRunner(
        evict = { releaseResourceImagePixels() },
        recycleBuffers = {
            val released = releaseUnusedGraphics(usePixelBudget = true, minPixels = BUDGET_REAP_MIN_PIXELS)
            released.buffers to released.bytes
        },
        trimNative = { trimGraphicsCaches(deep = true) },
        checkpoint = saveCheckpointSignal,
    )

    // =========================================================================
    // 2. 三层回收通道（像素 / 缓冲 / 合成图）与水位自救入口
    // =========================================================================

    fun releaseResourceImagePixels(): Long {
        val aux = currentAux() ?: return 0L
        var pixels = evictBytesOrZero("trim.release") {
            aux.peek<SpritePool>(SpriteBitmapSource.SLOT_SPRITE)
                ?.evictDeferredPixels(scratch = resourceImageEvictScratch) ?: 0L
        }
        if (onVmThread()) {
            gfxSweepRequested = false
            pixels += releaseGfxDeferredPixels(aux)
        } else {
            gfxSweepRequested = true
        }
        val mib = bytesToMiB(pixels)
        if (pixels > 0) Log.i(TAG, "trim.release freed=${mib}MiB（像素 $pixels 条，退回未解码态）")
        return mib
    }

    private fun releaseGfxDeferredPixels(aux: RuntimeAux): Long =
        aux.peek<GraphicsPool>(GRAPHICS_SLOT)?.evictDeferredPixels() ?: 0L

    fun requestStrongReclaim() {
        strongReclaimRequested = true
    }

    internal fun releaseUnusedGraphics(
        usePixelBudget: Boolean = false,
        minPixels: Int = MIN_UNUSED_RELEASE_PIXELS,
    ): GraphicsPool.ReleaseResult {
        if (!onVmThread()) return GraphicsPool.ReleaseResult(0, 0L)
        val aux = currentAux() ?: return GraphicsPool.ReleaseResult(0, 0L)
        val gfx = aux.peek<GraphicsPool>(GRAPHICS_SLOT) ?: return GraphicsPool.ReleaseResult(0, 0L)

        val cbgFilled = runCatching { cbgProtectedGuardsInto(aux, gfx, cbgGuardScratch) }.isSuccess
        if (!cbgFilled) return GraphicsPool.ReleaseResult(0, 0L)

        val guardedCount = runCatching {
            releaseGuardScratch.clear()
            releaseGuardScratch.copyGuardsFrom(cbgGuardScratch)
            aux.peek<SpritePool>(SpriteBitmapSource.SLOT_SPRITE)?.addReferencedGuards(releaseGuardScratch)
            releaseGuardScratch.guardCount()
        }.getOrNull() ?: return GraphicsPool.ReleaseResult(0, 0L)

        val result = gfx.releaseUnused(
            releaseGuardScratch,
            minPixels,
            if (usePixelBudget) gfx.pixelBudgetBytes() else null,
        )
        if (result.buffers > 0) {
            Log.i(
                TAG,
                "trim.unused buffers=${result.buffers} freed=${bytesToMiB(result.bytes)}MiB" +
                    "（保留 $guardedCount 个在引用中的缓冲）",
            )
        }
        val thirdTierBytes = evictCompositedSpritesIfOverBudget(aux, gfx, cbgGuardScratch)
        return if (thirdTierBytes > 0L) {
            GraphicsPool.ReleaseResult(result.buffers, result.bytes + thirdTierBytes)
        } else {
            result
        }
    }

    private fun cbgProtectedGuardsInto(
        aux: RuntimeAux,
        gfx: GraphicsPool,
        target: SpriteEvictScratch,
    ) {
        target.clear()
        val cbg = aux.peek<CbgPool>(CBG_SLOT) ?: return
        // 引用面由拥有它的类自己给（`CbgPool.addReferencedGuards`）：**图层 gid ∪ 取色图 gid**。
        // 本处在 2026-12-08 之前只扫 `cbg.layers`，`buttonMapGid` 这个池级字段就漏在名单外
        // —— 92% 档会把 CBG 按钮的取色图 dispose 掉，按下态从此静默失效（详见该函数 KDoc）。
        cbg.addReferencedGuards(gfx, target)
    }

    private fun evictCompositedSpritesIfOverBudget(
        aux: RuntimeAux,
        gfx: GraphicsPool,
        keep: SpriteEvictScratch,
    ): Long {
        val sprites = aux.peek<SpritePool>(SpriteBitmapSource.SLOT_SPRITE) ?: return 0L
        val budget = gfx.pixelBudgetBytes()
        val resident = gfx.residentBytes()
        val (usedMiB, maxMiB) = heapSnapshotMiB()
        if (!RunTrail.shouldEvictCompositedSprites(usedMiB, maxMiB, resident, budget)) return 0L

        val evicted = runCatching {
            sprites.evictCompositedSpritesWithinBudget(resident, budget, keep, scratch = compositedEvictScratch)
        }.getOrElse {
            logEvictFailure("trim.sprites", it)
            return 0L
        }
        val budgetLabel = if (budget == Long.MAX_VALUE) "不可知" else "${bytesToMiB(budget)}MiB"
        // native 像素额度（2026-12-08）：这一档的「先搬 native」成不成，取决于额度还剩多少。
        // 不把这两个数打出来，现场只能看到「无可逐出」而不知道是被额度闸拦下的。
        val nativeMiB = bytesToMiB(gfx.nativeResidentBytes())
        val nativeBudget = gfx.nativeBudgetBytes()
        val nativeBudgetLabel = if (nativeBudget == Long.MAX_VALUE) "不可知" else "${bytesToMiB(nativeBudget)}MiB"
        // `sprites == 0` 不再等于「什么都没做」：2026-12-08 起这一档先搬 native（像素离开
        // Java 堆、名字不摘），那种收场是 names=0 而 freed>0 —— 判据要两条一起看，
        // 否则报告上会把「这一档刚救了 149 MiB」写成「无可逐出」。
        if (evicted.sprites == 0 && evicted.pixels == 0L) {
            Log.i(
                TAG,
                "trim.sprites 无可逐出（驻留=${bytesToMiB(resident)}MiB 预算=$budgetLabel" +
                    " native=$nativeMiB/$nativeBudgetLabel MiB" +
                    " 保留 ${keep.guardCount()} 个在引用中的缓冲）",
            )
            return 0L
        }
        val freedBytes = evicted.pixels * BYTES_PER_PIXEL
        val freedMiB = bytesToMiB(freedBytes)
        Log.i(
            TAG,
            "trim.sprites names=${evicted.sprites} freed=${freedMiB}MiB used=${usedMiB}MiB/$maxMiB" +
                " native=$nativeMiB/$nativeBudgetLabel MiB",
        )
        RunWatch.forceSample(
            context,
            "trim.sprites n=${evicted.sprites} freed=${freedMiB}MiB" +
                " used=${usedMiB}MiB/$maxMiB resident=${bytesToMiB(resident)}MiB budget=$budgetLabel" +
                " native=$nativeMiB/$nativeBudgetLabel MiB",
            heartbeat(),
        )
        return freedBytes
    }

    internal fun drainReclaimRequests(samplePrefix: String, whereLabel: String): Boolean {
        val strong = strongReclaimRequested
        val sweep = gfxSweepRequested
        if (!strong && !sweep) return false
        strongReclaimRequested = false
        if (strong) {
            gfxSweepRequested = false
            val freedPixels = releaseResourceImagePixels()
            val released = releaseUnusedGraphics()
            val now = SystemClock.elapsedRealtime()
            lastImageReleaseAtMs = now
            lastUnusedReleaseAtMs = now
            val (usedMiB, maxMiB) = heapSnapshotMiB()
            val nativeMiB = nativeHeapMiB(fallback = -1L)
            RunWatch.forceSample(
                context,
                "$samplePrefix.strong freed=${freedPixels}MiB" +
                    " n=${released.buffers} freedBuf=${bytesToMiB(released.bytes)}MiB" +
                    " used=${usedMiB}MiB/$maxMiB nativeHeap=${nativeMiB}MiB",
            )
            return true
        }
        val aux = currentAux()
        val freed = if (aux != null) releaseGfxDeferredPixels(aux) else 0L
        if (freed > 0L) {
            val freedMiB = bytesToMiB(freed)
            Log.i(TAG, "trim.release.deferred freed=${freedMiB}MiB（${whereLabel}兑现）")
            RunWatch.forceSample(context, "$samplePrefix.deferred freed=${freedMiB}MiB")
        }
        return false
    }

    fun releaseImagePixelsIfHeapHigh() {
        if (drainReclaimRequests("sys", "回合边界")) return

        currentAux()?.let { budgetAux ->
            val gfxResident = budgetAux.peek<GraphicsPool>(GRAPHICS_SLOT)?.residentBytes() ?: 0L
            val freedPixels = evictBytesOrZero("budget.csv") {
                budgetAux.peek<SpritePool>(SpriteBitmapSource.SLOT_SPRITE)
                    ?.evictDeferredPixelsWithinSharedBudget(gfxResident, scratch = csvBudgetEvictScratch)
                    ?: 0L
            }
            if (freedPixels > 0L) {
                val freedMiB = pixelsToMiB(freedPixels)
                Log.i(TAG, "budget.csv freed=${freedMiB}MiB（像素 $freedPixels 条，退回未解码态，回合边界）")
                RunWatch.forceSample(context, "turn.budgetcsv freed=${freedMiB}MiB")
                journalEvict(freedMiB)
            }
        }

        run {
            val pssMiB = processPssMiB()
            val totalRamMiB = deviceTotalRamMiB()
            val device = memoryLimiterDevice
            val budget = RunTrail.memoryLimiterBudgetMiB(totalRamMiB, visible = true, config = device?.sets)
            if (RunTrail.shouldReclaimForProcessFootprint(pssMiB, budget)) {
                lastImageReleaseAtMs = SystemClock.elapsedRealtime()
                val freed = releaseResourceImagePixels()
                foregroundFootprintHits.incrementAndGet()
                footprintFreedMiB.addAndGet(freed)
                RunWatch.forceSample(
                    context,
                    "turn.pssfootprint pss=${pssMiB}MiB budget=${budget}MiB" +
                        " ram=${totalRamMiB}MiB src=${device?.origin?.label ?: "estimate"}" +
                        " freed=${freed}MiB",
                )
                journalEvict(freed)
            }
            // W3 的唯一「常驻心跳」：回合边界这一发已经付过 PSS 与总内存的读数成本，
            // 顺手落一次跨域水位（档未变时 `applyNativeWaterLevel` 直接返回，零动作）。
            // 不挂在这里的话，`pressureCheckpointReclaim` / `onTrim` 只在堆紧或系统压力时
            // 才被调用 ⇒ 「堆还空、PSS 已贴线」那一相位（native 位图涨满）永远看不到缩比。
            runCatching { applyNativeWaterLevel(pssMiB, totalRamMiB) }
                .onFailure { Log.w(TAG, "跨域水位落地失败（回合回收不受影响）", it) }
        }

        val (used, max) = heapSnapshotMiB()
        val now = SystemClock.elapsedRealtime()
        if (RunTrail.shouldReleaseImagePixels(used, max, now - lastImageReleaseAtMs)) {
            lastImageReleaseAtMs = now
            val freed = releaseResourceImagePixels()
            if (freed > 0L) RunWatch.forceSample(context, "turn.trim used=${used}MiB/$max")
            journalEvict(freed)

            val capped = releaseUnusedGraphics(usePixelBudget = true, minPixels = BUDGET_REAP_MIN_PIXELS)
            if (capped.buffers > 0) {
                val freedMiB = bytesToMiB(capped.bytes)
                RunWatch.forceSample(
                    context,
                    "turn.trim.budget n=${capped.buffers} freed=${freedMiB}MiB used=${used}MiB/$max",
                )
                journalEvict(freedMiB)
            }
        }
        if (RunTrail.shouldReleaseUnusedGraphics(used, max, now - lastUnusedReleaseAtMs)) {
            lastUnusedReleaseAtMs = now
            val r = releaseUnusedGraphics()
            if (r.buffers > 0) {
                val freedMiB = bytesToMiB(r.bytes)
                RunWatch.forceSample(
                    context,
                    "turn.trim.unused n=${r.buffers} freed=${freedMiB}MiB used=${used}MiB/$max",
                )
                journalEvict(freedMiB)
            }
        }

        val sysAvail = RunWatch.systemAvailMiB()
        val lmkLine = RunWatch.lowMemoryLineMiB(context)
        if (RunTrail.shouldReleaseImagePixelsForSystemPressure(sysAvail, lmkLine, now - lastImageReleaseAtMs)) {
            lastImageReleaseAtMs = now
            val freed = releaseResourceImagePixels()
            RunWatch.forceSample(context, "turn.syslow freed=${freed}MiB")
            journalEvict(freed)
        }
        if (RunTrail.shouldReleaseUnusedForSystemPressure(sysAvail, lmkLine, now - lastUnusedReleaseAtMs)) {
            lastUnusedReleaseAtMs = now
            val r = releaseUnusedGraphics()
            val freedMiB = bytesToMiB(r.bytes)
            RunWatch.forceSample(context, "turn.syscrit n=${r.buffers} freed=${freedMiB}MiB")
            journalEvict(freedMiB)
        }

        onTurnReclaimSettled(used, max)
    }

    private fun journalEvict(freedMiB: Long) {
        if (freedMiB <= 0L) return
        EventJournal.record("resource.evict", mapOf("freedMiB" to freedMiB.toString()))
    }

    fun reclaimForBackgroundFootprint(): Long {
        if (!onMainThread()) {
            Log.w(TAG, "bg.pssfootprint 非 UI 线程调用：跳过（View 缓存只许主线程收）")
            return 0L
        }
        val pssFreed = runCatching { reclaimByProcessFootprint() }
            .onFailure { Log.w(TAG, "bg.pssfootprint 进程总量档失败（继续走堆水位档）", it) }
            .getOrDefault(0L)
        val heapFreed = runCatching { reclaimByHeapWatermark() }
            .onFailure { Log.w(TAG, "bg.heaptop 堆水位档失败（不影响游戏）", it) }
            .getOrDefault(0L)
        return pssFreed + heapFreed
    }

    private fun reclaimByHeapWatermark(): Long {
        if (!onMainThread()) return 0L
        val (usedMiB, maxMiB) = heapSnapshotMiB()
        val background = isBackground()
        val outcome = heapRescue.maybeRescue(
            usedMiB = usedMiB,
            maxMiB = maxMiB,
            background = background,
            nowMs = SystemClock.elapsedRealtime(),
        ) ?: return 0L
        backgroundHeapRescueHits.incrementAndGet()
        val freedMiB = outcome.freedImageMiB + outcome.freedBufferMiB
        footprintFreedMiB.addAndGet(freedMiB)
        lastBackgroundHeapLine = outcome.trailLine()
        Log.i(TAG, "bg.heaptop $lastBackgroundHeapLine")
        runCatching { RunWatch.forceSample(context, outcome.trailLine()) }
        journalEvict(freedMiB)
        return freedMiB
    }

    private fun reclaimByProcessFootprint(): Long {
        if (!onMainThread()) {
            Log.w(TAG, "bg.pssfootprint 非 UI 线程调用：跳过（View 缓存只许主线程收）")
            return 0L
        }
        val pssMiB = processPssMiB()
        val totalRamMiB = deviceTotalRamMiB()
        val config = limiterReadout.config?.sets
        if (!RunTrail.shouldReclaimForBackgroundFootprint(pssMiB, totalRamMiB, config)) return 0L
        val freed = runCatching { releaseResourceImagePixels() }.getOrDefault(0L)
        runCatching { trimGraphicsCaches(deep = true) }
            .onFailure { Log.w(TAG, "bg.pssfootprint native 缓存清理失败（继续）", it) }
        backgroundFootprintHits.incrementAndGet()
        footprintFreedMiB.addAndGet(freed)
        val budget = RunTrail.memoryLimiterBudgetMiB(totalRamMiB, visible = false, config = config)
        val src = limiterReadout.config?.origin?.label ?: "estimate"
        lastBackgroundFootprintLine =
            "pss=${pssMiB}MiB budget=${budget}MiB ram=${totalRamMiB}MiB src=$src freed=${freed}MiB"
        Log.i(TAG, "bg.pssfootprint $lastBackgroundFootprintLine")
        journalEvict(freed)
        return freed
    }

    internal fun reclaimDiagnosticsLine(): String {
        val payload = pngPayloadStatsLine()
        val lastBg = lastBackgroundFootprintLine.ifEmpty { "未命中" }
        val heapDump = runCatching { ProfilingTriggers.ledgerLine(context.filesDir) }.getOrNull()
            ?: "自动堆转储台账：暂无投递"
        return "自救台账：前台进程档 ${foregroundFootprintHits.get()} 次 / " +
            "后台堆水位档 ${backgroundHeapRescueHits.get()} 次（末次=${lastBackgroundHeapLine.ifEmpty { "未命中" }}） / " +
            "后台进程档 ${backgroundFootprintHits.get()} 次 / " +
            "累计收回 ${footprintFreedMiB.get()}MiB；" +
            "${saveCheckpointLedger()}；" +
            "MemoryLimiter src=${limiterReadout.config?.origin?.label ?: "estimate"} " +
            "读表=${limiterReadout.diagnostics}；后台末次=$lastBg；" +
            "$payload；$heapDump"
    }

    /** 页中检查点的回收判据（宿主 midPageCheckpoint 用；判据真源 RunTrail，冷却位在本文本内）。 */
    internal fun reclaimDueAt(usedMiB: Long, maxMiB: Long, nowMs: Long): Boolean =
        RunTrail.shouldReleaseImagePixels(usedMiB, maxMiB, nowMs - lastImageReleaseAtMs)

    /** 页中检查点命中后的回收执行（与回合边界末段同口径，采样前缀不同、不记 EventJournal）。 */
    internal fun pressureCheckpointReclaim(usedMiB: Long, maxMiB: Long, nowMs: Long) {
        lastImageReleaseAtMs = nowMs
        val freed = releaseResourceImagePixels()
        if (freed > 0L) {
            RunWatch.forceSample(context, "midpage.trim freed=${freed}MiB used=${usedMiB}MiB/$maxMiB")
        }
        if (RunTrail.shouldReleaseUnusedGraphics(usedMiB, maxMiB, nowMs - lastUnusedReleaseAtMs)) {
            lastUnusedReleaseAtMs = nowMs
            val capped = releaseUnusedGraphics(usePixelBudget = true, minPixels = BUDGET_REAP_MIN_PIXELS)
            if (capped.buffers > 0) {
                RunWatch.forceSample(
                    context,
                    "midpage.trim.budget n=${capped.buffers}" +
                        " freed=${bytesToMiB(capped.bytes)}MiB used=${usedMiB}MiB/$maxMiB",
                )
            }
        }
        // W3：同一拍顺带落一次跨域水位（band 没变就零成本返回，见 applyNativeWaterLevel）。
        runCatching { applyNativeWaterLevel() }
            .onFailure { Log.w(TAG, "跨域水位落地失败（回收不受影响）", it) }
    }

    /**
     * W3 跨域总账的**宿主接线**：把进程 PSS 水位换成一份 [MemoryBudget.Reading]，
     * 由 `MemoryBudget.nativeScaleFor` 出缩比，落到两个 native owner：
     * [GraphicsPool.applyNativeScale]（像素住所）与 [SpriteBitmapSource.applyNativeScale]
     * （两张大位图缓存）。
     *
     * ## 分母从哪来（这是「不拍脑袋」的唯一出处）
     *
     * 分母**不是**我们编的比例，而是平台自己给这台机器上的可见进程定的 PSS 上限：取 OEM 的
     * lmkd 档位表（`/vendor/etc/memory-limiter-config.xml`，读不到回 `/system/etc/...`，由
     * [MemoryLimiterConfig] 解析）里按总内存选中的那一档，与 `turn.pssfootprint` 判式**同一个
     * 入口**（[visiblePssBudgetMiB] → `RunTrail.memoryLimiterBudgetMiB(visible = true)`）。
     * 读不到档位表 / 这一档不适用 ⇒ `pssCalibrated = false` ⇒ [MemoryBudget.pssFillOf] 返回
     * `-1` ⇒ 缩比恒 1000，**机制不生效**（与 W3 之前逐字相同），绝不拿假分母制造
     * 「看起来在治理」的动作。
     *
     * ## 为什么只看 PSS、不看 Java 堆
     *
     * 见 `MemoryBudget.nativeScaleFor` 的 KDoc：Java 堆紧的时刻恰恰要把像素**搬去** native，
     * 缩 native 额度就是把唯一的降级出口堵死（0.2.488 映姫 那批 514 张正是这个形状）。
     *
     * ## 频次
     *
     * band 未变 ⇒ 直接返回（`lastNativeScalePermille` 比对），不碰任何缓存；band 变了才
     * `resize` + 日志 + 采样。调用点三处：**回合边界** [releaseImagePixelsIfHeapHigh]
     * （复用那一发已经付过成本的 PSS / 总内存读数，是唯一常驻心跳 —— 否则「堆还空、PSS
     * 已贴线」那一相位永远看不到缩比）、页中检查点 [pressureCheckpointReclaim]、`onTrim`
     * 的 [trimGraphicsCaches]。
     *
     * @return 本次生效的缩比（per-mille，1000 = 原样）
     */
    internal fun applyNativeWaterLevel(
        pssMiB: Long = processPssMiB(),
        totalRamMiB: Long = deviceTotalRamMiB(),
    ): Int {
        val ceilingMiB = visiblePssBudgetMiB(totalRamMiB)?.takeIf { it > 0L }
        val reading = MemoryBudget.Reading(
            heapUsed = -1L,
            heapMax = -1L,
            pssBytes = if (pssMiB > 0L) pssMiB * BYTES_PER_MIB else -1L,
            processCeilingBytes = ceilingMiB?.let { it * BYTES_PER_MIB } ?: -1L,
            pssCalibrated = ceilingMiB != null,
        )
        val permille = MemoryBudget.nativeScaleFor(MemoryBudget.pssFillOf(reading))
        if (permille == lastNativeScalePermille) return permille
        lastNativeScalePermille = permille
        val pool = currentAux()?.peek<GraphicsPool>(GRAPHICS_SLOT)
        val pixelBudget = runCatching { pool?.applyNativeScale(permille) }.getOrNull()
        val caches = runCatching { graphicsFrames()?.applyNativeScale(permille) }.getOrNull()
        val line = "native.scale p=$permille" +
            " pss=${pssMiB}MiB/${ceilingMiB?.let { "${it}MiB" } ?: "未标定"}" +
            " px=${pixelBudget?.let { "${bytesToMiB(it)}MiB" } ?: "?"}" +
            " sheet=${caches?.let { "${bytesToMiB(it.first.toLong())}MiB" } ?: "?"}" +
            " demoted=${caches?.let { "${bytesToMiB(it.second.toLong())}MiB" } ?: "?"}"
        Log.i(TAG, "trim.water $line")
        RunWatch.forceSample(context, line, heartbeat())
        return permille
    }

    /**
     * 进程级 PSS 的**分母**：平台给本进程（前台可见态）的可驻留上限。
     *
     * 与 [releaseImagePixelsIfHeapHigh] 里那条 `turn.pssfootprint` 判式**同一个入口**
     * （[RunTrail.memoryLimiterBudgetMiB]，`visible = true`）：设备档位表读得到就用厂商值，
     * 读不到回落 AOSP 标准档；`null` = 这一档不适用（RAM 落在表外或无配置），此时
     * W3 水位**不生效**（缩比恒满分），不拿估算分母制造假动作。
     *
     * 为什么不写成 `totalRam - memVisible`：`memVisible` 是**平台对单个可见进程的 PSS 上限**
     * （同一张表的 `memNotVisible` 就是切后台那一相位用的），不是「留给系统的剩余量」；
     * 拿总内存减它得出的分母动辄是 5–6 GB，填充率永远趋 0 ⇒ 机制等于关掉。
     */
    private fun visiblePssBudgetMiB(totalRamMiB: Long): Long? =
        RunTrail.memoryLimiterBudgetMiB(totalRamMiB, visible = true, config = memoryLimiterDevice?.sets)

    internal fun trimGraphicsCaches(deep: Boolean): NativeTrimReadout {
        val before = nativeCacheSnapshot()
        graphicsFrames()?.trimCaches()
        runCatching { view.releaseMemoryCaches(deep) }
            .onFailure { Log.w(TAG, "内存压力：本屏位图交还失败（继续）", it) }
        // 缩略图表与帧表 / 本屏位图相互独立（各有预算，见 SpriteThumbCache 类 KDoc）：
        // 只收已建实例；currentOrNull 不懒建，内存压力时刻绝不再要一份新预算。
        NativeTrimPlan.trimThumbs(SpriteThumbCacheHolder.currentOrNull())
        // W3：`onTrim` 也落一次跨域水位（深收之后 band 往往已经变了，早一拍缩比能少一次抖动）。
        runCatching { applyNativeWaterLevel() }
            .onFailure { Log.w(TAG, "跨域水位落地失败（回收不受影响）", it) }
        val readout = NativeTrimReadout(before, nativeCacheSnapshot(), deep)
        Log.i(TAG, "trim.graphics deep=$deep viewFreed=${readout.viewFreedMiB()}MiB${readout.suffix()}")
        return readout
    }

    internal fun nativeCacheSnapshot(): NativeCacheSnapshot =
        NativeCacheSnapshot(
            bitmapCacheMiB = runCatching { bytesToMiB((graphicsFrames()?.cacheBytes() ?: 0).toLong()) }
                .getOrDefault(0L),
            viewMiB = runCatching { bytesToMiB(view.viewBitmapCacheBytes()) }.getOrDefault(0L),
            nativeAllocMiB = nativeHeapMiB(fallback = 0L),
            thumbsMiB = NativeTrimPlan.thumbsMiB(SpriteThumbCacheHolder.currentOrNull()),
        )

    private fun heapSnapshotMiB(): Pair<Long, Long> {
        val rt = Runtime.getRuntime()
        val usedMiB = (rt.totalMemory() - rt.freeMemory()) / BYTES_PER_MIB
        val maxMiB = rt.maxMemory() / BYTES_PER_MIB
        return usedMiB to maxMiB
    }

    private fun nativeHeapMiB(fallback: Long = 0L): Long =
        runCatching { Debug.getNativeHeapAllocatedSize() / BYTES_PER_MIB }.getOrDefault(fallback)

    private fun processPssMiB(): Long {
        val pssKib = runCatching { Debug.getPss() }.getOrDefault(-1)
        return if (pssKib > 0L) pssKib / KIB_PER_MIB else -1L
    }

    private fun deviceTotalRamMiB(): Long = runCatching {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mem = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mem)
        mem.totalMem / BYTES_PER_MIB
    }.getOrDefault(-1L)

    private fun bytesToMiB(bytes: Long): Long = if (bytes <= 0L) 0L else bytes / BYTES_PER_MIB

    private fun pixelsToMiB(pixels: Long): Long = (pixels * BYTES_PER_PIXEL) / BYTES_PER_MIB

    private inline fun evictBytesOrZero(label: String, block: () -> Long): Long =
        runCatching(block).getOrElse {
            logEvictFailure(label, it)
            0L
        }

    private fun logEvictFailure(label: String, t: Throwable) {
        if (t is ImageLoadFailure) {
            Log.w(
                TAG,
                "$label 图片降级失败（reason=${t.reason} resource=${t.resource} " +
                    "peak=${t.peak} available=${t.available} shed=${t.shedBytes}），本次按未释放降级",
            )
        } else {
            Log.w(TAG, "$label 回收闸自身抛掷，跳过这一发：${t.javaClass.name}", t)
        }
    }

    /**
     * DecodeGate 逐出入口：shed 可能在解码 worker（非 VM）或 GraphicsPool.get 持锁的 VM
     * 路径里进入。非 VM 不碰池（GraphicsPool 仅 VM 可改）；VM 持锁时只退 deferred 像素，
     * 不调用会 dispose 当前 protect 缓冲的 releaseUnused；CAS 防重入与跨线程互锁。
     */
    private fun shedForDecodeGate(wanted: Long): Long {
        if (wanted <= 0L) return 0L
        val onVm = runCatching { onVmThread() }.getOrDefault(false)
        if (!onVm) {
            Log.i(TAG, "trim.shed 非 VM 线程进入（wanted=${bytesToMiB(wanted)}MiB），按只读口径返回 0")
            return 0L
        }
        if (!shedInProgress.compareAndSet(false, true)) {
            Log.i(TAG, "trim.shed 重入（wanted=${bytesToMiB(wanted)}MiB），返回 0 避免递归")
            return 0L
        }
        return try {
            runCatching {
                val aux = currentAux() ?: return@runCatching 0L
                val gfx = aux.peek<GraphicsPool>(GRAPHICS_SLOT) ?: return@runCatching 0L
                DecodeShed.shed(aux, gfx, shedGuardScratch, wanted) { message, error ->
                    if (error == null) Log.i(TAG, message) else Log.w(TAG, message, error)
                }
            }.getOrElse {
                logEvictFailure("trim.shed", it)
                0L
            }
        } finally {
            shedInProgress.set(false)
        }
    }

    companion object {
        private const val TAG = "GameHost"
        private const val BYTES_PER_PIXEL = 4L
        private const val KIB_PER_MIB = 1024L
        private const val BYTES_PER_MIB = 1024L * 1024L
        private const val MIN_UNUSED_RELEASE_PIXELS = 256 * 256
        internal const val BUDGET_REAP_MIN_PIXELS = 64 * 64
    }
}

/**
 * A2 接线的纯 JVM 可测部分（app 定向单测不碰 Android stub）。
 *
 * `shed(wanted)` 只释放 GraphicsPool 中未被护单表引用的已建缓冲，不调用任何解码/编码；
 * 返回按 residentBytes 差值计的实际释放字节。护单来源 = SpritePool 引用、CBG 在屏图元、
 * 以及 core [CoreMemoryGovernor.guardedGids] 的进程级镜像（跨面共享，边界见报告）。
 * 约束：调用方已保证在 VM 线程。正常路径只 dispose 屏外无护单且无文件源的缓冲；若本方法
 * 在 GraphicsPool.get 的持锁路径内被调（`Thread.holdsLock(gfx)`），改走
 * `evictDeferredPixels()`，不 dispose 当前 protect 缓冲。
 */
internal object DecodeShed {
    /**
     * 宿主武装开关：JVM 系统属性，未设置/空/0/false/off/no = false（默认关）。
     *
     * 武装前置：本 A2 接线 + oom-fix-b B 相零分配 + 验收；未武装时 DecodeGate 只记账不拒，
     * 既有路径逐字不变。护单语义：`isGuarded(gid)` 读 core 全局镜像，shed 另收 SpritePool
 * 引用（具名/动画/CSV 父图）与 CbgPool 在屏层和按钮图；正常路径下在屏/被护缓冲整条跳过，
 * 屏外无护单且无文件源的缓冲才 dispose；持锁路径只退可重解的 deferred 像素、不 dispose。
     */
    internal const val LEDGER_SWITCH_PROPERTY = "eratw.memory.ledger"
    private const val TAG_BYTES = 1024L * 1024L

    internal fun parseLedgerEnabled(raw: String?): Boolean =
        raw?.trim()?.lowercase() in setOf("1", "true", "on", "yes")

    internal fun shed(
        aux: RuntimeAux,
        gfx: GraphicsPool,
        guardFace: SpriteEvictScratch,
        wanted: Long,
        onLog: (String, Throwable?) -> Unit,
    ): Long {
        if (wanted <= 0L) return 0L
        val before = gfx.residentBytes()
        if (before <= 0L) return 0L
        if (Thread.holdsLock(gfx)) {
            val pixels = gfx.evictDeferredPixels()
            val after = gfx.residentBytes()
            val freed = (before - after).coerceAtLeast(0L)
            onLog(
                "trim.shed deferred-only wanted=${wanted / TAG_BYTES}MiB freed=${freed / TAG_BYTES}MiB " +
                    "pixels=$pixels（持 GraphicsPool 锁，跳过缓冲 dispose）",
                null,
            )
            return freed
        }
        guardFace.clear()
        aux.peek<SpritePool>(SPRITE_SLOT)?.addReferencedGuards(guardFace)
        aux.peek<CbgPool>(CBG_SLOT)?.addReferencedGuards(gfx, guardFace)
        for (gid in CoreMemoryGovernor.guardedGids()) {
            gfx.peek(gid)?.let { guardFace.addGuard(it) }
        }
        val target = (before - wanted.coerceAtLeast(1L)).coerceAtLeast(0L)
        if (target >= before) return 0L
        val released = gfx.releaseUnused(guardFace, 1, target)
        val after = gfx.residentBytes()
        val freed = (before - after).coerceAtLeast(0L)
        onLog(
            "trim.shed wanted=${wanted / TAG_BYTES}MiB freed=${freed / TAG_BYTES}MiB " +
                "buffers=${released.buffers} guards=${guardFace.guardCount()} resident=${after / TAG_BYTES}MiB",
            null,
        )
        return freed
    }
}

internal data class NativeCacheSnapshot(
    val bitmapCacheMiB: Long,
    val viewMiB: Long,
    val nativeAllocMiB: Long,
    /** 缩略图缓存账面（MiB）；null = 本进程没建过缩略图缓存（未安装 / 从未请求过）。 */
    val thumbsMiB: Float? = null,
)

internal class NativeTrimReadout(
    val before: NativeCacheSnapshot,
    val after: NativeCacheSnapshot,
    val deep: Boolean,
) {
    fun suffix(): String = NativeTrimPlan.readoutLine(before, after, deep)

    fun viewFreedMiB(): Long =
        if (before.viewMiB >= after.viewMiB) before.viewMiB - after.viewMiB else 0L
}

internal object NativeTrimPlan {
    private const val BYTES_PER_MIB = 1024L * 1024L
    private const val SPRITE_MIB = 1024f * 1024f
    private const val ONE_DECIMAL_SCALE = 10f

    private val DEEP_LEVELS = setOf(
        ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
        ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
        ComponentCallbacks2.TRIM_MEMORY_MODERATE,
        ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
    )

    fun isDeep(level: Int): Boolean = level in DEEP_LEVELS

    fun readoutLine(before: NativeCacheSnapshot, after: NativeCacheSnapshot, deep: Boolean): String =
        buildString {
            append(" bitmap=").append(before.bitmapCacheMiB).append("->").append(after.bitmapCacheMiB).append("MiB")
            append(" view=").append(before.viewMiB).append("->").append(after.viewMiB).append("MiB")
            append(" native=").append(before.nativeAllocMiB).append("->").append(after.nativeAllocMiB).append("MiB")
            // 缩略图段只在「本进程建过」时出现：null 硬写 0 会让取证读成「收了 0 MiB」。
            if (before.thumbsMiB != null || after.thumbsMiB != null) {
                append(" thumbs=").append(thumbsText(before.thumbsMiB))
                    .append("->").append(thumbsText(after.thumbsMiB)).append("MiB")
            }
            if (deep) append(" deep")
        }

    fun reportSuffix(snapshot: NativeCacheSnapshot): String {
        val base = "本屏位图 ${snapshot.viewMiB} MiB（native：整屏保留面 + 背景烘焙面 + 行缓存 24 MiB + 行池 6 MiB）/ " +
            "进程 native 驻留 ${snapshot.nativeAllocMiB} MiB（Debug.getNativeHeapAllocatedSize）"
        val thumbs = snapshot.thumbsMiB ?: return base
        return base + " / 缩略图 ${thumbsText(thumbs)} MiB（SpriteThumbCache 独立预算）"
    }

    /**
     * 缩略图缓存账面（MiB）；null = 本进程没建过缩略图缓存（未安装 / 从未请求过）。
     *
     * 与 [trimThumbs] 共用同一口径：只读 [SpriteThumbCache.cacheBytes]，不触发解码、不创建实例。
     * 形参取 `SpriteThumbCache<*>` 而非固定 Bitmap：本函数只调两个与元素类型无关的方法，
     * 定向单测才能用纯 JVM 的 fake 缓存钉住「null 不崩 / trim 后账面下降」。
     */
    fun thumbsMiB(cache: SpriteThumbCache<*>?): Float? =
        cache?.let { it.cacheBytes() / SPRITE_MIB }

    /** 收缩略图缓存；null 时什么也不做 —— 内存压力路径绝不顺手创建（见 [thumbsMiB]）。 */
    fun trimThumbs(cache: SpriteThumbCache<*>?) {
        cache?.trimCaches()
    }

    /** 账面数值一档一位小数；null 记 "-"（三段读数里唯一允许缺席的段）。 */
    private fun thumbsText(value: Float?): String =
        if (value == null) "-" else ((value * ONE_DECIMAL_SCALE).roundToInt() / ONE_DECIMAL_SCALE).toString()

    fun miB(bytes: Long): Long = if (bytes <= 0L) 0L else bytes / BYTES_PER_MIB
}
