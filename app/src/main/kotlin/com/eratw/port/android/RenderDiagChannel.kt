package com.eratw.port.android

import com.kotera.port.render.canvas.CanvasConsoleView
import java.lang.ref.WeakReference

/**
 * 渲染层诊断读数的**标记 + 报告期取数**通道（纯诊断、不改绘制语义、UI 线程零开销）。
 *
 * ## 要补的缺口
 * 端点 314 份报告里 7 份有 `slowui onDraw ms=`，最长 8438 ms，调用栈钉在
 * `CanvasConsoleView.drawTextPasses` / `drawText`，但报告里**没有任何帧内分解**：
 * `debugStats()` 的完整分解只挂在 DevTools 手动 `stats` 命令（release 包根本起不来），
 * 于是「8438 ms 慢在哪一段」只能靠猜。本通道把那份分解接进报告。
 *
 * ## 为什么 UI 线程一个字节都不许取数
 * 上一版在慢帧回调里直接调 `debugStats()`：它要拼一串约 600 字的读数，**还会把帧累加器
 * 清零**。慢帧本来就 > 300 ms，往它身上再压一次字符串构建与清零，属于「诊断自己拖慢被
 * 诊断的东西」，且把既有 `slowui` / 心跳 `dbgFrameCount` 不等判 / DevTools `stats` 的
 * 统计窗口一并冲掉。现在的口径：
 * - **UI 线程只写一个标记**：[markSlowFrame] 落 `(frameMs, pinnedAtMs)`，不碰 View、
 *   不拼串、不清任何计数器（一次小对象分配，慢帧 + 冷却封顶 1 发/秒）；
 * - **报告线程才取数**：[reportLines] 在生成报告时经 [attach] 装好的读数口读一次
 *   `debugStats()`。拿到的是**那一刻的窗口**（`f.frames` 会写明窗口帧数），不是慢帧那
 *   一刻的精确切片 —— 用窗口均值判「哪一段占大头」仍然成立。
 *
 * ## 为什么挂弱引用
 * 进程级 object 持有 Activity 的 View 就是一条泄漏边：[attach] 只存
 * [WeakReference]，[detach] 在 Activity 销毁时摘（与 `FrameTraceChannel.detach()`
 * 同一收口位置）。双壳交接窗口下 [detach] 只摘**自己**那一份，旧壳不许把新壳刚装好的
 * 读数口撬空。
 *
 * ## 零开销
 * 正常帧完全不进本类（钩子挂在 `slowFrameNotify`，> 300 ms 才调）；没有慢帧时
 * [reportLines] 只出一行「未捕获慢帧」，连读数口都不问。
 */
object RenderDiagChannel {

    /** 报告小节标题（与 [FrameTraceChannel.SECTION_TITLE] 同规格的独立小节）。 */
    const val SECTION_TITLE: String = "== 渲染诊断（最近一次慢帧的帧内分解）=="

    /** 从未标记过慢帧时写的那一行 —— 区分「没慢过」与「慢了但读数丢了」。 */
    const val NO_FRAME_LINE: String = "未捕获慢帧（onDraw 单帧 > ${SlowUiGate.FRAME_SLOW_MS} ms 才记）"

    /** 标记有了但本进程没有可用的读数口（本屏已销毁 / 尚未装配）。 */
    const val NO_PROBE_LINE: String = "最近慢帧已标记，但本进程没有可用的渲染读数口（本屏已销毁或未就绪）"

    /** 取数或拼装失败时的退化行（报告生成路径绝不许因诊断小节整份失败）。 */
    const val FAIL_LINE: String = "渲染诊断读数不可用"

    /** 字节 → MiB 的换算（与 `RuntimeDiagnostics.mib` 同一把尺）。 */
    private const val BYTES_PER_MIB = 1024L * 1024L

    /**
     * 一发慢帧的标记：只有两个标量。
     *
     * 单独成对象是为了让「帧钟 + 时刻」成对换手 —— 两个 volatile 字段分开写，报告线程
     * 可能读到上一发的帧钟配这一发的时刻。分配量 = 慢帧数（冷却封顶 1 发/秒）。
     */
    private class Mark(val frameMs: Long, val atElapsedMs: Long)

    /**
     * 报告期取到的读数。
     *
     * @param stats [CanvasConsoleView.debugStats] 的全文（含 f. 帧分解、行缓存与 planner 计数）
     * @param viewBytes [CanvasConsoleView.viewBitmapCacheBytes] 的本屏位图驻留字节
     */
    data class Probe(val stats: String, val viewBytes: Long)

    /** 最近一发慢帧标记。UI 线程写、报告线程读，只做引用的原子换手。 */
    @Volatile
    private var mark: Mark? = null

    /** 装配期挂上的本屏 View（弱引用，见类文档「为什么挂弱引用」）。 */
    @Volatile
    private var viewRef: WeakReference<CanvasConsoleView>? = null

    /** 单测专用读数口：JVM 上构造不出 Android View，用它替身。 */
    @Volatile
    private var testProbe: (() -> Probe)? = null

    /**
     * **UI 线程**：记一发慢帧。只落两个标量，不碰 View、不拼串、不清任何计数器。
     *
     * 调用方必须已经过 [SlowUiGate.shouldPin] 冷却（[MainActivity.pinSlowUi] 的
     * `onPinned` 回调就是这一处），否则每帧一发会让标记对象按帧分配。
     *
     * @param pinnedAtMs 钉发时刻（`elapsedRealtime`，调用方已算好，本函数不再读钟）
     */
    fun markSlowFrame(frameMs: Long, pinnedAtMs: Long) {
        mark = Mark(frameMs, pinnedAtMs)
    }

    /** 装配本屏读数口（进程级、弱引用）。同一壳重复装配无副作用。 */
    fun attach(view: CanvasConsoleView) {
        viewRef = WeakReference(view)
    }

    /** 摘掉**本壳自己**的读数口：只弱引用相等才摘，旧壳不许撬新壳。 */
    fun detach(view: CanvasConsoleView) {
        if (viewRef?.get() === view) viewRef = null
    }

    /**
     * 报告小节的正文（进「补充现场」尾窗，两条报告路共用）。
     *
     * **取数发生在这里**：只有生成报告时才问一次 `debugStats()`，因此本函数绝不许从
     * UI 线程的渲染路径调用（报告生成本身就是重活，一次字符串构建可忽略）。
     * `debugStats()` 读后清零 —— 这一发会把 UI 线程的统计窗口收走，属于「报告时刻的
     * 一次性采样」，频率比慢帧回调低两个量级。
     *
     * 任何异常退化成 [FAIL_LINE]，绝不抛。
     */
    fun reportLines(): List<String> = runCatching {
        val m = mark
        if (m == null) {
            listOf("", SECTION_TITLE, NO_FRAME_LINE)
        } else {
            val probe = probeNow()
            if (probe == null) {
                listOf(
                    "",
                    SECTION_TITLE,
                    NO_PROBE_LINE,
                    "最近慢帧 t=${m.atElapsedMs}ms onDraw=${m.frameMs}ms",
                )
            } else {
                val mib = probe.viewBytes / BYTES_PER_MIB
                listOf(
                    "",
                    SECTION_TITLE,
                    "最近慢帧 t=${m.atElapsedMs}ms onDraw=${m.frameMs}ms 本屏位图=${mib}MiB",
                    probe.stats,
                )
            }
        }
    }.getOrElse { listOf("", SECTION_TITLE, FAIL_LINE) }

    /** 报告期取数：单测替身优先，否则问弱引用里的本屏 View。 */
    private fun probeNow(): Probe? {
        testProbe?.let { return it() }
        val view = viewRef?.get() ?: return null
        return Probe(view.debugStats(), view.viewBitmapCacheBytes())
    }

    /** 单测专用：注入读数口替身（免在 JVM 上构造 Android View）。 */
    internal fun installProbeForTest(probe: (() -> Probe)?) {
        testProbe = probe
    }

    /** 单测专用：清空标记与替身（用例之间不得互相串味）。 */
    internal fun resetForTest() {
        mark = null
        testProbe = null
    }

    /** 当前标记（单测与 DevTools 读数用；生产只在 [reportLines] 内部读）。 */
    internal fun markForTest(): Pair<Long, Long>? = mark?.let { it.frameMs to it.atElapsedMs }
}
