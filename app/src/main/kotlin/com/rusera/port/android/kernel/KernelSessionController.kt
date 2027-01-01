package com.rusera.port.android.kernel

import com.kotera.port.core.host.FontDisplayWidth
import com.kotera.port.core.host.LineBufferConsoleSink
import java.io.File

/**
 * 内核主链（Rust VM）在 app 壳层的**唯一装配点与生命周期所有者**（CONTRACT-RUST-ALL §1.6）。
 *
 * 落点判据（铁律 11「不许每个调用点都记得做 X」）：本类之前这些职责散落 [com.eratw.port.android.GameHost]
 * 的 24 处调用点 —— 每处都得先判 `rustDriver != null` 再走 Rust 分支、否则回落 Kotlin 会话。
 * 现在「本进程现在是内核主链还是 Kotlin 主链」只有本类一份判断，壳层只剩装配调用与渲染/UI 装配。
 *
 * ## 分层边界（不越界的三条硬约束）
 * 1. **不 import 渲染/UI 类型**：本类只认 [LineBufferConsoleSink] 这个既有 sink 抽象，帧内容由
 *    driver 经 `applyExternalFrame` 发布，本类不碰 `ConsoleFeed` / `CanvasConsoleView` /
 *    `ConsoleScreen`。渲染桥的挂/摘仍归壳层，由 [start] 的两个回调在正确时刻驱动。
 * 2. **不 import 错误屏/文案面**：内核故障原样交还给调用方（[KernelRunResult.fault]），
 *    由壳层按 `runtimeFaultAction` 分派 —— 错误面单向（契约 §1.5）。
 * 3. **线程契约原样保留**（见 [RustKernelDriver] 类头）：`load/tick/display/close` 只在
 *    [start] 所在的 VM 线程发生；其它线程只有 `postInput` / `postSessionAction` /
 *    `requestStop` 三条路（本地队列 + notifyAll + 原生跨线程 `abort`）。
 *
 * ## 单实例
 * 一个 [com.eratw.port.android.GameHost] 持有一个本类实例、跨局复用：句柄槽由
 * [KernelSessionHandles] 承载，装配/输入/查询三面共享同一份，不会出现「输入面看到旧 driver、
 * 查询面看到新 console」的半装配窗口。
 */
internal class KernelSessionController {

    /** 驱动/控制台/所有权槽：三面（本类 / [input] / [query]）共用一份。 */
    val handles = KernelSessionHandles()

    /** 入力面（提交、原语值、映射色、文本框镜像、热更配置）。 */
    val input = KernelSessionInput(handles)

    /** 只读查询面（等待态、发布代数、选项、尾窗、世代闸）。 */
    val query = KernelSessionQuery(handles)

    /** 本进程是否正有一局内核会话在跑（VM 线程侧 `driver.run` 未退）。 */
    val isDriving: Boolean get() = handles.driver != null

    /** 驱动与控制台 sink 是否都在位 —— 渲染桥重挂（`reattachView`）的判据。 */
    val isAttached: Boolean get() = handles.driver != null && handles.console != null

    /**
     * 内核是否接管过本进程的一局。**只置位、不复位**（与改动前 `rustKernelOwned` 逐位等价）：
     * `canBackToTitle` / `backToTitle` 靠它判断「会话已死但内核仍在，可重开一局」。
     */
    val hasOwnerSession: Boolean get() = handles.owned

    /** 当前内核控制台 sink（只读；壳层装配渲染桥用，帧仍由 sink 自己的发布口出去）。 */
    val consoleSink: LineBufferConsoleSink? get() = handles.console

    /**
     * 是否走内核主链：未被标记文件 / `rusera.kernel.boot=0` 关闭，且 erbc 产物在位。
     * Rusera 内核作为默认主链，不再被 Mod 运行时开关阻挡（原生库缺失或首帧前失败时壳层回退 Kotlin 主链）。
     */
    fun shouldStart(programFile: File, metaFile: File, filesDir: File): Boolean {
        val erbcReady = programFile.isFile && metaFile.isFile
        val enabled = !File(filesDir, RUST_KERNEL_OFF_FILE).exists() && KernelBoot.isEnabled()
        return enabled && erbcReady
    }

    /**
     * 纯 Rust 内核主链（**只在 VM 线程调用**）：打开 `librusera_kernel_ffi` 句柄，经统一 wire
     * `SessionLoad` 走 Rust `SessionBootSpec` 生产装配并驱动 tick/输入循环，直到 QUIT /
     * 停止请求 / Fault。
     *
     * 三个失败方向的返回值就是壳层要的全部信息（不再回调进错误屏）：
     * - 原生库缺失 / open 失败 → [KernelRunResult.booted] = false，壳层打一行日志并回落 Kotlin 主链
     *   （此时**没有**产生任何副作用：句柄槽未动、`onBootstrapped` 未调 —— 图形帧源不会建第二份）；
     * - 产出首帧前失败 → `tookOver` = false + [KernelRunResult.fault]，壳层按装载期收口；
     * - 接管后 Fault → `tookOver` = true + fault，壳层按执行期收口（会话保留那一族）。
     *
     * @param spec 装配参数（产物路径 / 写根 / 列数 / 字体度量 / 堆软预算）
     * @param clockMs 单调时钟（生产传 `SystemClock.uptimeMillis`；注入式与 [RustKernelDriverEnv] 同源）
     * @param onVmTick 每拍回调（生产 = 心跳 `markVm`；VM 线程上执行）
     * @param onBootstrapped bootstrap 成功后的第一回调 —— 壳层在这里建图形帧源（CSV/资源表装配重，
     *   必须晚于 bootstrap 才不浪费：bootstrap 失败就不建）。改动前同序（先 bootstrap 再 `installRustGraphics`）。
     * @param onReady 首个可见帧就绪回调（收到 sink 与「至首帧耗时 ms」）；壳层在这里做 `trace.mark`、
     *   `view.post` 挂渲染桥、放 `onConsoleReady`。
     * @return 见 [KernelRunResult]；无论哪条路径退出，句柄槽都已在此刻清回 null（幂等）
     */
    fun start(
        spec: KernelStartSpec,
        clockMs: () -> Long,
        onVmTick: () -> Unit,
        onBootstrapped: () -> Unit,
        onReady: (LineBufferConsoleSink, Long) -> Unit,
    ): KernelRunResult {
        val handle = KernelBoot.bootstrap(
            KernelBootConfig(
                gameRoot = spec.writeRoot.absolutePath,
                heapSoftLimitBytes = spec.heapSoftLimitBytes,
            ).encode(),
        ) ?: return KernelRunResult.NOT_BOOTED
        onBootstrapped()
        val session = RustKernelSession(KernelBootTransport(handle))
        val sink = LineBufferConsoleSink(
            clientWidth = spec.columns.coerceIn(MIN_COLUMNS, MAX_COLUMNS),
            scriptFontSize = SCRIPT_FONT,
            frameGateEnabled = false,
        )
        val driver = RustKernelDriver(
            session,
            sink,
            RustKernelDriverEnv(
                erbcFilePath = spec.programFile.absolutePath,
                writeRootPath = spec.writeRoot.absolutePath,
                fontWidth = spec.fontWidth,
                clockMs = clockMs,
                onVmTick = onVmTick,
                perfLog = { android.util.Log.i("RuseraPerf", it) },
            ),
        )
        var started = false
        handles.driver = driver
        handles.console = sink
        val beganMs = clockMs()
        // 单出口：成功与 Fault 两条收尾形状一致（只是 fault 槽不同），句柄槽一律在 finally 清回。
        val result = try {
            driver.run {
                started = true
                handles.owned = true
                onReady(sink, clockMs() - beganMs)
            }
            KernelRunResult(booted = true, tookOver = started, fault = null)
        } catch (fault: RustKernelException) {
            KernelRunResult(booted = true, tookOver = started, fault = fault)
        } finally {
            handles.driver = null
            handles.console = null
        }
        return result
    }

    /**
     * 「回到标题」重开内核会话前的槽复位（**UI 线程**，新 VM 线程起之前）：
     * 清 driver / console / 文本框镜像三槽，含持有的旧 [RustTextBoxHost]（它的 `postAction`
     * 绑的是旧 driver，留着只会把镜像写回已关闭的会话）。与改动前 `relaunchRustSession` 的三行
     * 置空逐位等价；`owned` 不动（它记的是「接管过」，不是「正在跑」）。
     */
    fun resetForRelaunch() {
        handles.driver = null
        handles.console = null
        handles.textBox = null
    }

    /** 后台满 30 秒冻结（跨线程安全，驱动器内部只置标志 + notifyAll；无 driver 时 no-op）。 */
    fun setBackgroundPaused(paused: Boolean) {
        handles.driver?.setBackgroundPaused(paused)
    }

    /** 请求停止（**任意线程**：本地队列唤醒 + 原生跨线程 `abort`；无 driver 时 no-op）。 */
    fun requestStop() {
        handles.driver?.requestStop()
    }

    companion object {
        /** `view.windowColumns()` 取不到时的列数回落档（与改动前 `RUST_DEFAULT_COLUMNS` 同值）。 */
        const val DEFAULT_COLUMNS = 199

        private const val MIN_COLUMNS = 40
        private const val MAX_COLUMNS = 600
        private const val SCRIPT_FONT = 18
        private const val RUST_KERNEL_OFF_FILE = "rust-kernel.off"
        private const val HEAP_DIVISOR = 2L
        private const val HEAP_MIN_BYTES = 1024L * 1024L * 1024L
        private const val HEAP_MAX_BYTES = 2048L * 1024L * 1024L

        /**
         * 内核堆软预算：下限 1 GiB、上限 2 GiB（只约束 VM 跟踪的脚本堆申请，不含 mmap 映射页）。
         * Rust VM 的变量/字符串都存在 native 堆，与 ART 的 Java 堆上限无关；eraTW 进入正式回合时
         * 仅 Variables 一类就要提交约 512 MiB（实测 536,869,418 B），把 ART maxMemory/2 当下限会
         * 在开局立刻 OOM（`class=2 requested=… limit=536870912`）。
         */
        fun heapSoftLimitFor(maxMemoryBytes: Long): Long =
            (maxMemoryBytes / HEAP_DIVISOR).coerceIn(HEAP_MIN_BYTES, HEAP_MAX_BYTES)
    }
}

/**
 * 内核主链的共享句柄槽（装配 / 入力 / 查询三面共用一份）。
 *
 * 为什么单独立类：三面各自成类（每类函数数守住 detekt `TooManyFunctions` 默认档）却必须读写
 * **同一份** driver / console / ownership —— 拆成三份字段就会造出「入力面看到旧 driver、
 * 查询面看到新 console」的半装配窗口（改前是 GameHost 的四个私有字段，同源但判断散在同类的
 * 每一处调用点里）。
 *
 * 线程：字段全部 `@Volatile`；`driver` / `console` 只在 VM 线程写
 * （[KernelSessionController.start] 的置位与 finally 清位）与 UI 线程写
 * （[KernelSessionController.resetForRelaunch]，新线程起之前），其余线程只读。
 */
internal class KernelSessionHandles {
    @Volatile
    var driver: RustKernelDriver? = null

    @Volatile
    var console: LineBufferConsoleSink? = null

    /** 内核是否接管过本进程的一局（只置位不复位，见 [KernelSessionController.hasOwnerSession]）。 */
    @Volatile
    var owned: Boolean = false

    /** 文本框镜像宿主（懒建，随 [KernelSessionController.resetForRelaunch] 清）。 */
    @Volatile
    var textBox: RustTextBoxHost? = null
}

/**
 * 一次内核会话的装配参数（[KernelSessionController.start] 的唯一入参形态）。
 *
 * 收成数据类而不是六个位置参：detekt `LongParameterList` 默认档（构造 7 / 函数 6）不由本波放宽
 * （契约 §4 禁改阈值），而 per-run 的时钟与心跳回调属**跑期**参数、放 [KernelSessionController.start]
 * 上，装配参数留在这里。
 *
 * @param programFile erbc 产物（`<gameRoot>/erbc.v1/program.erbc`）
 * @param writeRoot 游戏根（Rust 侧 write_root 与 KernelConfig.gameRoot 同源）
 * @param columns 目标列数（`view.windowColumns()` 的读数；[KernelSessionController.start] 内夹档）
 * @param fontWidth 字符宽规则（`view.fontDisplayWidth`，行模型折行用）
 * @param heapSoftLimitBytes 内核堆软上限（生产走 [KernelSessionController.heapSoftLimitFor]）
 */
internal class KernelStartSpec(
    val programFile: File,
    val writeRoot: File,
    val columns: Int,
    val fontWidth: FontDisplayWidth,
    val heapSoftLimitBytes: Long,
)

/**
 * 内核主链一次运行的结果（壳层据此决定「回落 Kotlin / 收口哪一族 / 正常退出」）。
 *
 * @param booted bootstrap 是否成功（false = 原生库缺失 / open 失败，壳层回落 Kotlin 主链）
 * @param tookOver 是否产出过首帧可见画面（= 改动前 `tryStartRustKernel` 的返回值 `started`）
 * @param fault 内核 Fault（null = 正常结束或停止请求）
 */
internal class KernelRunResult(
    val booted: Boolean,
    val tookOver: Boolean,
    val fault: RustKernelException?,
) {
    companion object {
        /** bootstrap 失败：未产生任何副作用（句柄槽未动、onBootstrapped 未调）。 */
        val NOT_BOOTED = KernelRunResult(booted = false, tookOver = false, fault = null)
    }
}
