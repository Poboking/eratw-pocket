package com.eratw.port.android.render

import com.kotera.port.render.wgpu.TextRunBounds
import com.kotera.port.render.wgpu.WgpuRenderer
import com.kotera.port.render.wgpu.WgpuStats
import java.io.File
import java.lang.ref.WeakReference

/**
 * wgpu 会话的**只读诊断面**（CONTRACT-CONVERGE-S4 §9 裁决 3 的后半：「只读诊断 / PixelCopy 取数」）。
 *
 * ## 它填的缺口
 *
 * `WgpuRenderer.diagnostics` 已经能读 `adapterSummary` / `lastStats` / `lastTextGeometry` /
 * `lastError`，但那是一组 Kotlin API：**真机上没人能调**。P4-2 的八项用例里第 8 项要的正是
 * 这四项读数 + 「屏幕上到底是什么样」，而 s4-flip 当时的结论是「P4-3 Android 侧无读数路径」。
 * 本对象把读数接到既有 `DevToolsHost` 命令通道（`wgpu` 命令），取帧走 [WgpuFrameCapture]。
 *
 * ## 为什么是弱引用 + 装配期挂载
 *
 * 与 `RenderDiagChannel` 同一条纪律：进程级 object 钉住 Activity 就是一条泄漏边。
 * `WgpuConsoleMount` 在 `MainActivity.installWgpuPresenter` 里建、在 `onDestroy` 里摘，
 * 两处各问一次 [attach] / [detach]，旧壳不许把新壳刚挂上的读数口撬空。
 *
 * ## 线程
 *
 * [readout] 跑在 DevTools daemon 线程：`WgpuRenderer` 的每次读都经 `WgpuHandle.borrow`
 * 取锁（与泵线程的 submit 互斥），所以读到的是**某一帧的一致快照**而不是撕裂的中间态。
 * [capture] 内部把 PixelCopy 发到主线程再阻塞等回执，也同样可以从 daemon 线程调。
 *
 * 只读：不 attach/detach、不 submit、不 resize、不 registerFont，任何一步都不改会话。
 */
object WgpuRenderDiag : WgpuDiagProbe {

    /** 装配期挂上的挂载器（弱引用，见类文档）。 */
    @Volatile
    private var ref: WeakReference<WgpuConsoleMount>? = null

    /** 文本几何只打前几条：一屏几十条 run 全打会把 out.txt 撑成流水账。 */
    private const val TEXT_RUNS_SHOWN: Int = 3

    /** 装配读数口（`MainActivity.installWgpuPresenter`；同一壳重复装配无副作用）。 */
    fun attach(mount: WgpuConsoleMount) {
        ref = WeakReference(mount)
    }

    /** 摘掉**本壳自己**的读数口：只弱引用相等才摘。 */
    fun detach(mount: WgpuConsoleMount) {
        if (ref?.get() === mount) ref = null
    }

    /**
     * 一行一节的只读读数（多行文本，直接进 `out.txt`）。
     *
     * 未装配 / 已降级回 Canvas 时**不是错误**，如实写「本进程没有 wgpu 会话」——
     * 这与「装了但读不到」是两种现场，读数必须能区分。
     */
    override fun readout(): String {
        val mount = ref?.get()
            ?: return "（本进程没有 wgpu 装配：BuildConfig.eratwWgpuRender=false，或已粘滞降级回 Canvas）"
        val renderer = mount.renderer
            ?: return "（wgpu 装配器在，但当前没有会话：未布局 / 已 unmount / 已降级回 Canvas）"
        val surface = mount.surfaceView
        val head = buildString {
            append("wgpu 会话 ready=").append(renderer.isReady)
            if (surface != null) {
                append(" surface=").append(surface.width).append('x').append(surface.height)
                append(" valid=").append(surface.holder.surface.isValid)
            } else {
                append(" surface=（无 SurfaceView）")
            }
            append(" assets=").append(if (renderer.assetsLoaded) "loaded" else "empty")
        }
        return listOf(
            head,
            "adapter: " + renderer.diagnostics.adapterSummary().ifEmpty { "（空：未就绪或原生没给摘要）" },
            "fonts: " + (mount.lastFontReport?.summaryLine() ?: "（尚未注册：会话还没 attach 成功过一次）"),
            statsLine(renderer),
            textGeometryLine(renderer),
            "lastError: " + renderer.diagnostics.lastError().ifEmpty { "（空）" },
        ).joinToString("\n")
    }

    /** 抓一帧到 dev 目录（API 26+、仅 debug 包，判据全在 [WgpuFrameCapture.refusal]）。 */
    override fun capture(): String {
        val mount = ref?.get() ?: return "（本进程没有 wgpu 装配：没有可抓的 SurfaceView）"
        val surface = mount.surfaceView ?: return "（当前没有 SurfaceView：未挂上或已降级回 Canvas）"
        val dir = File(surface.context.getExternalFilesDir(null), DEV_DIR_REL).apply { mkdirs() }
        return WgpuFrameCapture.capture(surface, File(dir, FRAME_NAME))
    }

    /** `lastStats` 的 15 项（顺序 = [WgpuStats] 字段序 = 原生 15-long 的 ABI）。 */
    private fun statsLine(renderer: WgpuRenderer): String {
        val s = renderer.diagnostics.stats()
        return "stats(15): instances=${s.instances} drawCalls=${s.drawCalls}" +
            " instanceBytes=${s.instanceBytes} cpuPrepareUs=${s.cpuPrepareUs}" +
            " gpuFrameUs=${s.gpuFrameUs} glyphUploads=${s.glyphUploads}" +
            " atlasFill=${s.atlasFill} imageBytes=${s.imageBytes}" +
            " imageBaseBytes=${s.imageBaseBytes} imagePeakBytes=${s.imagePeakBytes}" +
            " imageFallbacks=${s.imageFallbacks} rgba8=${s.imageRgba8}" +
            " etc2=${s.imageEtc2} astc=${s.imageAstc} bc7=${s.imageBc7}"
    }

    /** `lastTextGeometry`：条数 + 前 [TEXT_RUNS_SHOWN] 条（`runIndex x0,y0-x1,y1`）。 */
    private fun textGeometryLine(renderer: WgpuRenderer): String {
        val runs: List<TextRunBounds> = renderer.diagnostics.textGeometry()
        if (runs.isEmpty()) return "textGeometry: 0 runs（本帧没有文本 / 未就绪）"
        val head = runs.take(TEXT_RUNS_SHOWN).joinToString(" ") { r: TextRunBounds ->
            "#${r.runIndex}[${r.x0},${r.y0}-${r.x1},${r.y1}]"
        }
        return "textGeometry: ${runs.size} runs $head"
    }
}

/** 诊断读数的落点目录名（与 `DevToolsHost` 的 `DEV_DIR_REL` 同一处 `files/eratw/dev`）。 */
internal const val DEV_DIR_REL: String = "eratw/dev"

/** 抓帧文件名（固定名 = 反复抓帧不堆垃圾；adb 侧路径可预测）。 */
internal const val FRAME_NAME: String = "wgpu-frame.png"

/**
 * 诊断读数口（可替身：JVM 上没有 SurfaceView/AssetManager，命令解析与降级文本才能单测）。
 *
 * 生产实现只有一个 = [WgpuRenderDiag]；`WgpuDiagCommand` 的测试注入假实现。
 */
interface WgpuDiagProbe {

    /** 只读读数（多行文本）。 */
    fun readout(): String

    /** 抓帧（返回一行结果文本，**不抛**）。 */
    fun capture(): String
}

/**
 * `wgpu` 命令的解析与降级（`DevToolsHost.execute` 的唯一分支）。
 *
 * 命令集刻意极小：`wgpu`（读数）/ `wgpu png`（抓帧）。多一个子命令就要多一处「真机怎么用」的
 * 说明书，而本波要的是**能取到数**，不是把 DevTools 做成 IDE。
 *
 * 三条硬口径：① 纯文本返回、绝不抛（通道抛出会让轮询线程那一轮只剩 `EXC …`）；
 * ② 未知子命令回 usage，不猜；③ 降级一律说明「为什么读不到」，不返回空串。
 */
object WgpuDiagCommand {

    /** 命令名（`DevToolsHost.execute` 的 when 分支与单测共用这一个常数）。 */
    const val NAME: String = "wgpu"

    /** 子命令用法行（不带参/参不认识/异常兜底都把这一行带出去）。 */
    const val USAGE: String = "用法: wgpu | wgpu png（读数：adapter/stats15/textGeometry/lastError/fonts；png=PixelCopy 抓帧，仅 debug 包）"

    /**
     * 读数口。生产恒为 [WgpuRenderDiag]；单测用 `installProbeForTest` 换假实现
     * （同 `RenderDiagChannel.installProbeForTest` 的口径）。
     */
    @Volatile
    private var probe: WgpuDiagProbe = WgpuRenderDiag

    /**
     * 执行一条 `wgpu` 子命令。
     *
     * @param arg 命令名之后的余部（`""` = 读数、`png` = 抓帧）
     */
    fun execute(arg: String): String = try {
        when (arg.trim().lowercase()) {
            "" -> probe.readout()
            "png" -> probe.capture()
            "help", "?" -> USAGE
            else -> "$USAGE（收到: $arg）"
        }
    } catch (t: Throwable) {
        // 命令面绝不抛（同 LockWatchCommand）：诊断自己炸掉是最不该发生的事。
        "wgpu 诊断不可用：${t.javaClass.simpleName}: ${t.message}\n$USAGE"
    }

    /** 单测专用：换读数口替身（`null` = 还原到 [WgpuRenderDiag]）。 */
    internal fun installProbeForTest(replacement: WgpuDiagProbe?) {
        probe = replacement ?: WgpuRenderDiag
    }
}