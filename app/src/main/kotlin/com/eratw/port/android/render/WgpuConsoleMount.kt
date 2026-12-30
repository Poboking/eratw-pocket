package com.eratw.port.android.render

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout
import com.kotera.port.render.canvas.CanvasConsoleView
import com.kotera.port.render.ir.FrameIrSink
import com.kotera.port.render.ir.FrameSnapshot
import com.kotera.port.render.wgpu.WgpuFrameSink
import com.kotera.port.render.wgpu.WgpuRenderer

/**
 * 把 wgpu 后端**挂**到现成控制台上的唯一装配口（宿主只调 [mount]/[unmount] 两下）。
 *
 * 分层（R14 后本类属 `:app` 壳层，正是任务里的「贴到哪」）：只做「建 SurfaceView →
 * 叠进父容器 → 给控制台装 sink」的装配，不碰绘制语义、不碰 `DrawCmd`、不碰 FrameIR ——
 * 数据面全在 `CanvasConsoleView.installFrameSink` 与 `:render-ir` 的 `FrameIrBridge`。
 * 控制台本身对 wgpu 一无所知，撤掉本类仍是原来的纯 Canvas 路径。
 *
 * 约束：
 * - [mount] 幂等，可在布局回调里反复调：控制台尚未布局（宽或高 ≤0）时返回 `false`；
 *   尺寸/位置变了**原位更新**（改 SurfaceView 布局参数 + `renderer.resize` + 重建帧桥），
 *   不拆原生会话：IME 弹出/收起、导航栏 insets 变化只改几何，重建整个 wgpu 会话会闪屏、
 *   重注册字体并重投显存资源，代价远高于一次 resize。父容器换了才拆桥重挂。
 * - 父容器必须是**会布局子视图**的 [FrameLayout]（壳层的 `ConsolePane` 就位为此提供）；
 *   其它类型直接返回 `false` —— Compose 的 `AndroidViewHolder` 只为它那一个子视图做
 *   测量/布局，往里插 SurfaceView 会永远停在 0×0，那种「静默黑屏」比拒装更难查。
 *
 * ## 运行时防呆（CONTRACT-CONVERGE-S4 P4-4）
 *
 * 本类把三件真机事实喂给 [WgpuRenderWatchdog]：attach 开始（含尺寸变更后的重建）、
 * 每帧提交的成败（泵线程）、surface 已就绪但原生会话建不起来（UI 线程探测）。任一条触到
 * 阈值就执行一次 [WgpuFallbackSequence] 退回 Canvas，并把 [blocked] 钉死 —— 此后
 * [mount] 恒返回 `false`，**不会再自动重建**（「降级后循环重建」正是要防的死循环）。
 *
 * 判定用掉的两个时刻源都来自注入的 [clock]（缺省 `SystemClock.uptimeMillis`），
 * 阈值边界因此在纯 JVM 单测里可逐毫秒复核。
 */
class WgpuConsoleMount(
    private val context: Context,
    private val versionCode: Long,
    /**
     * 降级记录落盘/上报的回调（宿主注入）。
     *
     * 名字必须与 `WgpuFallbackActions` 的同名抽象方法（`persistFallback` / `reportFallback`）
     * 区分开：若外层属性与匿名实现的 override 同名，override 体内直接写名字会先解析到
     * 成员自身（`this` 优先于外层类），形成 `runCatching` 也吞不住的无限自递归——0.2.494
     * 真机首启 `SIGSEGV` 的根因。改名后编译器层面不存在同名候选，重入无从发生。
     */
    private val onPersistFallback: (WgpuFallbackRecord) -> Unit,
    private val onReportFallback: (WgpuFallbackRecord) -> Unit,
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
    /**
     * 随包字体读取口（缺省读 APK assets；见 [WgpuBundledFonts]）。
     *
     * 是构造参数而不是硬编码 `context.assets`：注册动作要能脱离 `AssetManager` 单测
     * （JVM 上没有 Android assets，「注册了什么、按什么顺序、失败了怎么降级」必须可断言）。
     */
    private val fontReader: WgpuFontReader = WgpuAssetFontReader(context),
) {

    var surfaceView: WgpuSurfaceView? = null
        private set

    var renderer: WgpuRenderer? = null
        private set

    /**
     * 最近一次 attach 后的字体注册结果（只读诊断的读数口）；`null` = 还没有成功 attach 过。
     *
     * 每次 `attach` 都要重注册——原生会话换了新句柄，旧会话里的 font_id 映射不跟过来
     * （`WgpuRenderer.assetsLoaded` 归零是同一件事的另一面）。
     */
    var lastFontReport: WgpuFontReport? = null
        private set

    var sink: WgpuFrameSink? = null
        private set

    /** 已装桥时的视图几何：与当前控制台不一致 ⇒ 整桥重建（见类头）。 */
    private var mountedWidth = 0
    private var mountedHeight = 0
    private var mountedLeft = 0
    private var mountedTop = 0

    /** 防呆状态机：纯 Kotlin，事件由本类喂。 */
    private val watchdog = WgpuRenderWatchdog()

    /** 降级执行序（一次性）；首次降级时按当时的控制台构造。 */
    private var fallbackSequence: WgpuFallbackSequence? = null

    /** 已降级（或被外部判定粘滞）：此后任何 [mount] 都返回 false，绝不重建。 */
    @Volatile
    private var blocked = false

    /** 当前挂着的控制台（泵线程判定降级时要往它 post 回 UI 线程）。 */
    @Volatile
    private var console: CanvasConsoleView? = null

    private val firstFrameTimeout = Runnable { onFirstFrameTimeout() }

    private val attachProbe = Runnable { onAttachProbe() }

    /** 装上 wgpu 后端；已装且几何未变时直接返回 `true`，未布局或父容器不合规返回 `false`。 */
    fun mount(console: CanvasConsoleView, parent: ViewGroup): Boolean {
        val frameParent = parent as? FrameLayout
        // 降级后恒拒（不得自动循环重建）+ 父容器不是 FrameLayout（装上也永远是 0×0）。
        if (blocked || frameParent == null) return false
        // 未布局（宽或高 ≤0）时装不了：Surface 只能按控制台的实测像素铺。
        val laidOut = console.width > 0 && console.height > 0
        if (laidOut) remountIfStale(console, frameParent)
        return laidOut || surfaceView != null
    }

    /** 已装且父容器/几何都对 ⇒ 什么都不做；几何变化原位更新，父容器变了才拆旧桥重装。 */
    private fun remountIfStale(console: CanvasConsoleView, parent: FrameLayout) {
        val surface = surfaceView
        if (surface != null) {
            if (surface.parent !== parent) {
                unmount(console)
                mountNow(console, parent)
                return
            }
            val sameGeometry = console.width == mountedWidth && console.height == mountedHeight &&
                console.left == mountedLeft && console.top == mountedTop
            if (sameGeometry) return
            resizeMounted(console, surface)
            return
        }
        mountNow(console, parent)
    }

    /**
     * 几何变化时保留原生会话与 SurfaceView，只同步布局参数、画布尺寸与帧桥。
     *
     * `FrameIrBridge` 的宽高是构造期参数，尺寸变了必须换新桥；但 `WgpuRenderer` / 原生会话 /
     * KTX2 上传缝都继续沿用，显存里已上传的贴图与字体不会因为一次 IME 弹起而丢掉。
     * 仅位置变化时连帧桥都不必重建（尺寸没变），只挪 SurfaceView。
     */
    private fun resizeMounted(console: CanvasConsoleView, surface: WgpuSurfaceView) {
        val width = console.width
        val height = console.height
        val sizeChanged = width != mountedWidth || height != mountedHeight
        val params = surface.layoutParams as? FrameLayout.LayoutParams
        if (params != null) {
            params.width = width
            params.height = height
            params.leftMargin = console.left
            params.topMargin = console.top
            surface.layoutParams = params
        }
        mountedWidth = width
        mountedHeight = height
        mountedLeft = console.left
        mountedTop = console.top
        if (sizeChanged) {
            renderer?.resize(width, height)
            sink?.let { console.installFrameSink(WatchedFrameSink(it)) }
        }
        Log.i(
            TAG,
            "wgpu 几何原位更新：console=${width}x${height} at (${console.left},${console.top}) " +
                "sizeChanged=$sizeChanged（保留原生会话）",
        )
    }

    private fun mountNow(console: CanvasConsoleView, parent: FrameLayout) {
        val r = WgpuRenderer(console.width, console.height, RuseraWgpuPort())
        val surface = WgpuSurfaceView(context).apply {
            // 覆盖层只负责出图：不吃触摸、不抢焦点，命中/滚动仍归控制台。
            isClickable = false
            isFocusable = false
            // P4-6 前置：随包字体必须在**首帧 submit 之前**注册进原生会话。挂在 attach 成功的
            // 回调上而不是这里直接调：`registerFont` 走句柄（未 attach 恒 -1），而 attach 是
            // 异步的（surfaceCreated）；切后台再回来会重新 attach ⇒ 这也就是「每次会话都注册」。
            // 必须在 `renderer = r` **之前**赋值：setter 在 surface 已就绪时会当场 attach，
            // 并立刻回调 onRendererReady —— 晚一行就漏掉那条路径的最关键一次注册。
            onRendererReady = { readyRenderer ->
                Log.i(TAG, "wgpu 适配器：" + readyRenderer.diagnostics.adapterSummary())
                registerBundledFonts(readyRenderer)
                // 新 session 的 surface 是空画面：上一 session 的「已上屏字节」不能用于去重跳过首帧。
                sink?.resetDedup()
                // KTX2 上传缝跟着会话走：每次 attach 重装（同时清 sent/cache），新会话显存是空的。
                console.installKtx2Uploader { id, generation, bytes ->
                    readyRenderer.uploadKtx2(id, generation, bytes)
                }
                // 只有原生会话真正就绪、能收下帧了才停 Canvas 落笔：attach 之前（或失败时）
                // 控制台继续自己画，玩家不会看到 SurfaceView 没建起来的冻结帧。
                console.externalPresenting = true
                // 首帧闸只在原生会话真正就绪后起表：之前泵交来的帧会被未就绪拒绝，
                // 那不是「渲染失败」，不能让 3 次拒绝把 wgpu 永久踢回 Canvas。
                Log.i(TAG, "wgpu 原生会话就绪：开始首帧计时（${console.width}x${console.height}）")
                startFirstFrameWindow(console)
            }
            this.renderer = r
        }
        val params = FrameLayout.LayoutParams(console.width, console.height).apply {
            leftMargin = console.left
            topMargin = console.top
        }
        parent.addView(surface, VIEW_INDEX_BOTTOM, params)
        Log.i(
            TAG,
            "wgpu 挂载 SurfaceView：console=${console.width}x${console.height} " +
                "at (${console.left},${console.top}) parent=${parent.javaClass.simpleName}",
        )
        // 控制台仍在它上面收触摸/命中；停掉 Canvas 落笔（externalPresenting）延后到
        // onRendererReady：attach 之前控制台继续自行绘制，不出现冻结画面。

        surfaceView = surface
        renderer = r
        val frameSink = WgpuFrameSink(r)
        sink = frameSink
        this.console = console
        mountedWidth = console.width
        mountedHeight = console.height
        mountedLeft = console.left
        mountedTop = console.top
        // 先装 sink（帧泵启动），首帧窗口等 `onRendererReady` 回调再起表；
        // attach 探测独立周期运行，覆盖「surface 迟迟不就绪 / 原生 create 失败」。
        console.installFrameSink(WatchedFrameSink(frameSink))
        console.removeCallbacks(attachProbe)
        console.postDelayed(attachProbe, ATTACH_PROBE_DELAY_MS)
    }

    // ------------------------------------------------------------------
    // 随包字体（P4-6 前置）
    // ------------------------------------------------------------------

    /**
     * 一次 attach 成功后的字体注册（`WgpuSurfaceView.onRendererReady` 的唯一消费者）。
     *
     * 时序：`attach` → 本方法 → 泵线程的第一次 `submit`。原生侧没有注册任何字体时
     * `TextEngine.layout` 直接 fail-closed（整屏无字），所以这一步不是「锦上添花」，
     * 而是与 `attach` 同一档的前置条件。
     *
     * 失败**不抛**：一条字体注册把会话打死，比字丑严重得多。现场经 [lastFontReport]
     * 交给 `wgpu` 诊断命令（`WgpuRenderDiag`），logcat 侧由 [WgpuBundledFonts] 自己写 `Log.e`。
     */
    private fun registerBundledFonts(renderer: WgpuRenderer) {
        lastFontReport = WgpuBundledFonts.register(renderer, fontReader::read)
    }

    /**
     * 摘除后端并释放 Surface：控制台回到纯 Canvas 路径。幂等。
     *
     * 顺序与降级同一份实现（[WgpuFallbackActions] 的四步），只是不落盘、不上报：
     * 摘 sink（= 停泵）→ 卸会话 → 还呈现权 → 移除 SurfaceView。
     */
    fun unmount(console: CanvasConsoleView) {
        val actions = actionsFor(console)
        actions.stopTimers()
        actions.detachFrameSink()
        actions.unmountSurface()
        actions.restoreCanvasPresenting()
        actions.removeSurfaceView()
        watchdog.onDetached()
    }

    // ------------------------------------------------------------------
    // 防呆：事件 → 状态机 → 降级
    // ------------------------------------------------------------------

    /** 原生 attach 成功：重置首帧窗口并按剩余时长投递一次性计时器。 */
    private fun startFirstFrameWindow(console: CanvasConsoleView) {
        console.removeCallbacks(attachProbe)
        watchdog.onAttached(clock())
        console.removeCallbacks(firstFrameTimeout)
        val deadline = watchdog.firstFrameDeadlineMillis() ?: return
        console.postDelayed(firstFrameTimeout, (deadline - clock()).coerceAtLeast(0L))
    }

    private fun onFirstFrameTimeout() {
        if (blocked) return
        val verdict = watchdog.onFirstFrameDeadline(clock())
        if (verdict is WgpuVerdict.Degrade) degrade(verdict.reason)
    }

    private fun onAttachProbe() {
        if (blocked) return
        val surface = surfaceView
        val r = renderer
        val c = console
        if (surface == null || r == null || c == null || r.isReady) return
        // surface 还没建起来就不算 attach 失败：继续探测，等 SurfaceHolder 回调先到。
        if (surface.holder.surface.isValid) {
            Log.w(TAG, "wgpu attach 尚未就绪：${r.diagnostics.lastError().ifEmpty { "原生会话未建立" }}")
            val verdict = watchdog.onAttachFailed(clock())
            if (verdict is WgpuVerdict.Degrade) {
                degrade(verdict.reason)
                return
            }
        }
        c.removeCallbacks(attachProbe)
        c.postDelayed(attachProbe, ATTACH_PROBE_DELAY_MS)
    }

    /** 泵线程来的提交结论；触发阈值时回 UI 线程执行降级（视图只能在其所属线程动）。 */
    private fun onSubmitResult(accepted: Boolean) {
        if (blocked) return
        val wasFirstFrame = watchdog.firstFrameSeen
        val verdict = if (accepted) watchdog.onFrameSubmitted() else watchdog.onSubmitFailed()
        val view = console ?: return
        if (verdict is WgpuVerdict.Degrade) {
            view.post { degrade(verdict.reason) }
        } else if (accepted && !wasFirstFrame) {
            // 首帧成功只需撤一次计时器；后续帧不再往 UI 线程排任何东西。
            view.post { view.removeCallbacks(firstFrameTimeout) }
        }
    }

    /** 执行一次降级（幂等：`blocked` 先置位，任何后续事件都不再进状态机）。 */
    private fun degrade(reason: WgpuFallbackReason) {
        if (blocked) return
        val c = console
        if (c == null) {
            blocked = true
            return
        }
        blocked = true
        Log.w(TAG, "wgpu 运行时降级（versionCode=$versionCode reason=${reason.name}）：本进程改用 Canvas")
        val sequence = fallbackSequence ?: WgpuFallbackSequence(actionsFor(c)).also {
            fallbackSequence = it
        }
        sequence.degrade(WgpuFallbackRecord(versionCode, reason))
    }

    /** 降级四步 + 落盘 + 上报的落点；真机实现全在这里，顺序由 [WgpuFallbackSequence] 定。 */
    private fun actionsFor(c: CanvasConsoleView): WgpuFallbackActions = object : WgpuFallbackActions {
        override fun stopTimers() {
            c.removeCallbacks(firstFrameTimeout)
            c.removeCallbacks(attachProbe)
        }

        override fun detachFrameSink() {
            c.installFrameSink(null)
            c.installKtx2Uploader(null)
        }

        override fun unmountSurface() {
            runCatching { renderer?.detach() }
                .onFailure { Log.w(TAG, "wgpu 会话 detach 抛异常（继续摘表面）", it) }
            surfaceView?.renderer = null
        }

        override fun restoreCanvasPresenting() {
            c.externalPresenting = false
        }

        override fun removeSurfaceView() {
            surfaceView?.let { view -> (view.parent as? ViewGroup)?.removeView(view) }
            surfaceView = null
            renderer = null
            sink = null
            if (console === c) console = null
            mountedWidth = 0
            mountedHeight = 0
            mountedLeft = 0
            mountedTop = 0
        }

        override fun persistFallback(record: WgpuFallbackRecord) {
            runCatching { onPersistFallback(record) }
                .onFailure { Log.w(TAG, "wgpu 降级记录落盘失败（本进程内仍走 Canvas）", it) }
        }

        override fun reportFallback(record: WgpuFallbackRecord) {
            runCatching { onReportFallback(record) }
                .onFailure { Log.w(TAG, "wgpu 降级上报失败（不影响游戏）", it) }
        }
    }

    /**
     * 提交成败的观测层：`WgpuFrameSink` 只记计数、不回报布尔（`:render-wgpu` 不在本 lane
     * 授权面内），所以这里用「被拒计数在一次调用里有没有变」反推 —— 泵是单线程按序出帧，
     * 同一线程上读前后两个值即精确，且计数器本身仍由 sink 维护（诊断读数不受影响）。
     */
    private inner class WatchedFrameSink(private val delegate: WgpuFrameSink) : FrameIrSink {

        private var statsWindowStartNs = 0L
        private var statsFrames = 0
        private var statsDeduped = 0
        private var statsWallNs = 0L

        override fun onFrame(bytes: ByteArray, snapshot: FrameSnapshot) {
            val frameStartNs = System.nanoTime()
            val rejectedBefore = delegate.rejected
            val dedupedBefore = delegate.deduped
            val readyBefore = renderer?.isReady == true
            if (!readyBefore) delegate.resetDedup()
            delegate.onFrame(bytes, snapshot)
            recordFrameStats(frameStartNs, readyBefore, delegate.deduped != dedupedBefore)
            // 未 attach / 未就绪时的提交被拒是预期态，不是渲染失败：不喂给连续失败计数。
            if (!readyBefore) return
            val submitFailed = delegate.rejected != rejectedBefore
            onSubmitResult(accepted = !submitFailed)
            if (!submitFailed) {
                val stats = renderer?.diagnostics?.stats()
                if (stats != null && (stats.missingTextureIds.isNotEmpty() || stats.missingTextureIdsTruncated)) {
                    console?.onWgpuUploadReceipt(stats.missingTextureIds, stats.missingTextureIdsTruncated)
                }
            }
        }

        /** 每 5 秒一条性能读数：区分「重复帧空转」「CPU 准备慢」「GPU/上屏慢」。 */
        private fun recordFrameStats(frameStartNs: Long, ready: Boolean, deduped: Boolean) {
            if (!ready) return
            val now = System.nanoTime()
            if (statsWindowStartNs == 0L) statsWindowStartNs = now
            statsFrames++
            if (deduped) statsDeduped++
            statsWallNs += now - frameStartNs
            val elapsedNs = now - statsWindowStartNs
            if (elapsedNs < STATS_WINDOW_NS) return
            val elapsedMs = (elapsedNs / NS_PER_MS).coerceAtLeast(1L)
            val stats = renderer?.diagnostics?.stats()
            val fpsTenths = statsFrames * FPS_TENTHS_SCALE / elapsedMs
            val avgUs = statsWallNs / NS_PER_US / statsFrames
            Log.i(
                TAG,
                "wgpu 性能 ${elapsedMs}ms: frames=$statsFrames dedup=$statsDeduped " +
                    "fps=${fpsTenths / FPS_TENTHS_PER_FPS}.${fpsTenths % FPS_TENTHS_PER_FPS}" +
                    " submitAvgUs=$avgUs" +
                    if (stats != null) {
                        " cpuPrepareUs=${stats.cpuPrepareUs} gpuFrameUs=${stats.gpuFrameUs}" +
                            " drawCalls=${stats.drawCalls} instances=${stats.instances}" +
                            " glyphUploads=${stats.glyphUploads} imageBytes=${stats.imageBytes}" +
                            " imageFallbacks=${stats.imageFallbacks}" +
                            " rgba8=${stats.imageRgba8} etc2=${stats.imageEtc2}" +
                            " astc=${stats.imageAstc} bc7=${stats.imageBc7}"
                    } else {
                        ""
                    },
            )
            statsWindowStartNs = now
            statsFrames = 0
            statsDeduped = 0
            statsWallNs = 0L
        }
    }

    private companion object {
        /** 下沉到父容器最底层：控制台视图在上层接触摸，wgpu 面在下面出图。 */
        const val VIEW_INDEX_BOTTOM = 0

        /**
         * attach 探测延迟：surface 就绪后这么久还没有原生会话，就算一次 attach 失败。
         * 取首帧闸的一半 —— 单次探测判死太早（surface 回调本身要排到 UI 队列），
         * 太晚则失去「5 次熔断」的早期拦截意义。
         */
        const val ATTACH_PROBE_DELAY_MS: Long = 1500L

        /** 帧率/耗时诊断日志窗口：5 秒一条，够短能看交互响应，够长不刷爆 logcat。 */
        const val STATS_WINDOW_NS: Long = 5_000_000_000L

        const val NS_PER_MS: Long = 1_000_000L
        const val NS_PER_US: Long = 1_000L

        /** 帧数 × 1000 / 毫秒数 × 10 = 帧率 × 10（保留一位小数）。 */
        const val FPS_TENTHS_SCALE: Long = 10_000L
        const val FPS_TENTHS_PER_FPS: Long = 10L

        const val TAG = "EratwWgpuMount"
    }
}
