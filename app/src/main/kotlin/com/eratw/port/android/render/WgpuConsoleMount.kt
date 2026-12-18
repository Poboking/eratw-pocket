package com.eratw.port.android.render

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout
import com.eratw.port.render.canvas.CanvasConsoleView
import com.eratw.port.render.ir.FrameIrSink
import com.eratw.port.render.ir.FrameSnapshot
import com.eratw.port.render.wgpu.WgpuFrameSink
import com.eratw.port.render.wgpu.WgpuRenderer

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
 *   尺寸/位置变了由本类拆掉旧桥重建（`FrameIrBridge` 的宽高是构造期参数，与视图行缓存
 *   同一条重建纪律，不做「resize 后继续用旧桥」的半新半旧态）。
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

    /** 已装且父容器/几何都对 ⇒ 什么都不做；否则拆旧桥再装。 */
    private fun remountIfStale(console: CanvasConsoleView, parent: FrameLayout) {
        val surface = surfaceView
        if (surface != null) {
            val sameParent = surface.parent === parent
            val sameGeometry = console.width == mountedWidth && console.height == mountedHeight &&
                console.left == mountedLeft && console.top == mountedTop
            if (sameParent && sameGeometry) return
            unmount(console)
        }
        mountNow(console, parent)
    }

    private fun mountNow(console: CanvasConsoleView, parent: FrameLayout) {
        val r = WgpuRenderer(console.width, console.height)
        val surface = WgpuSurfaceView(context).apply {
            // 覆盖层只负责出图：不吃触摸、不抢焦点，命中/滚动仍归控制台。
            isClickable = false
            isFocusable = false
            // P4-6 前置：随包字体必须在**首帧 submit 之前**注册进原生会话。挂在 attach 成功的
            // 回调上而不是这里直接调：`registerFont` 走句柄（未 attach 恒 -1），而 attach 是
            // 异步的（surfaceCreated）；切后台再回来会重新 attach ⇒ 这也就是「每次会话都注册」。
            // 必须在 `renderer = r` **之前**赋值：setter 在 surface 已就绪时会当场 attach，
            // 并立刻回调 onRendererReady —— 晚一行就漏掉那条路径的最关键一次注册。
            onRendererReady = { readyRenderer -> registerBundledFonts(readyRenderer) }
            this.renderer = r
        }
        val params = FrameLayout.LayoutParams(console.width, console.height).apply {
            leftMargin = console.left
            topMargin = console.top
        }
        parent.addView(surface, VIEW_INDEX_BOTTOM, params)
        // 控制台仍在它上面收触摸/命中，但不再落笔（M1 去双绘的唯一开关）。
        console.externalPresenting = true

        surfaceView = surface
        renderer = r
        val frameSink = WgpuFrameSink(r)
        sink = frameSink
        this.console = console
        mountedWidth = console.width
        mountedHeight = console.height
        mountedLeft = console.left
        mountedTop = console.top
        // 防呆：先起首帧窗口再装 sink —— 反了会漏掉「第一帧落在窗口起点之前」那一支，
        // 也会让 attach 前的提交计数在 [WgpuRenderWatchdog.onAttached] 里被白白清掉。
        startFirstFrameWindow(console)
        console.installFrameSink(WatchedFrameSink(frameSink))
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

    /** attach 开始：重置首帧窗口并按剩余时长投递一次性计时器。 */
    private fun startFirstFrameWindow(console: CanvasConsoleView) {
        watchdog.onAttached(clock())
        console.removeCallbacks(firstFrameTimeout)
        val deadline = watchdog.firstFrameDeadlineMillis() ?: return
        console.postDelayed(firstFrameTimeout, (deadline - clock()).coerceAtLeast(0L))
        // attach 探测：surface 已就绪却久久没有原生会话 = create/attach 失败（熔断的输入）。
        console.removeCallbacks(attachProbe)
        console.postDelayed(attachProbe, ATTACH_PROBE_DELAY_MS)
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
        if (surface == null || r == null || r.isReady) return
        // surface 还没建起来就不算 attach 失败：那还是「面没到」，首帧闸会兜底。
        if (surface.holder.surface.isValid) {
            val verdict = watchdog.onAttachFailed(clock())
            if (verdict is WgpuVerdict.Degrade) degrade(verdict.reason)
        }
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

        override fun onFrame(bytes: ByteArray, snapshot: FrameSnapshot) {
            val rejectedBefore = delegate.rejected
            delegate.onFrame(bytes, snapshot)
            onSubmitResult(accepted = delegate.rejected == rejectedBefore)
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

        const val TAG = "EratwWgpuMount"
    }
}
