package com.eratw.port.android

/**
 * 首屏装载链的分段进度（纯计算，不依赖 Android 运行时）。
 *
 * ## 为什么要有这一层
 *
 * 玩家报「开局加载长到让人以为卡了」。解包段有 ticker 报数，但装载段从
 * `MainActivity.syncLoading` 那一拍起直到首帧，覆盖层明细一直停在「已落盘：N 条」，
 * `ShellUi` 只能靠一格闪烁表示还活着，几十秒里没有任何可核对的进展。
 * 而装载链自己是有逐段埋点的：`LoadTrace` 的 `samples` 记着 `start`、`program.`
 * 前缀的解码细段、`program`、`meta`、`modchain`、`session.*` 细段、`session`、`ready`。
 *
 * 本对象把这份**已有的阶段名序列**折算成分段档位与单调递增的比例，供覆盖层消费。
 * 它不加速装载、不隐藏慢页、不吞错误：阶段没到就是没到，未知阶段沿用上一档，
 * 绝不用「采样数除以猜出来的总数」编一个会倒退的百分比。
 *
 * ## 标尺（2026-12-09 重标定）
 *
 * 旧标尺把会话装配整段压进一个 `0.72` 的档位：玩家屏上「`17/24` 格、`[ 72% ]`
 * 停两分钟」就是这件事在覆盖层上的样子（0.2.488 玩家屏 2026-12-08，vivo V2520A，
 * 512 MiB 挡）。桌面 `:core-vm:deviceTierProbe` 在**设备挡**（`-Xmx512m`、
 * `flatStatements = false`）上的实测是：解码细段合计约 1.4 s、`meta` 解析 2.08 s、
 * **会话装配 11.78 s**，即 ready 之前有 77% 的时间在这一段里。
 *
 * 所以标尺按这份占比重排：解码 `0.02→0.20`、meta `0.20→0.36`、会话装配
 * `0.36→0.94`。覆盖层是 24 格（每格约 4.2%），会话段独占 13 格以上，子段每前进一步
 * 都可能点亮新格 —— 旧标尺下这一段总共只有 3 格可动。
 *
 * 比例只表达相对推进、不表达时间百分比：同一份产物在桌面上 3 g 挡与 512 MiB 挡的
 * 段间占比就不一样（会话装配 3.9 s vs 11.78 s），真机 ART 上还会再变。所以本文件的
 * 毫秒只用来定**首启缺省**；真机占比由 `LoadWeights` 自标定（见下节），不再靠桌面读数反推。
 *
 * ## 自标定权重（2026-12-09）
 *
 * 每次**成功**装载收尾（`ready` 之后）宿主把 `LoadTrace.stageMillis()`（相邻采样的
 * `atMs` 差 = 该段本机实测毫秒）落成 `filesDir/load-weights.txt`；下次装载前读回来折成
 * 千分权重交给本对象。于是「真机占比」不需要任何人工取证：跑过一次就按这台机器的
 * 真实占比走，`session.csv` 在 512 MiB ART 上被 GC 拉长的部分会自动占更宽的条。
 * 首次/读数不足（< 6 段 / 总时长 < 0.3 s / 缺 `session.csv`）⇒ 回落本文件缺省表。
 *
 * ## 会话段内的切片
 *
 * 会话装配自带逐段埋点（`GameSession` 构造里的 `stageMark`：`session.csv` /
 * `session.dims` / `session.runtime` …），宿主 `GameHost` 的 `stageMark = { trace.mark(it) }`
 * 把它们一路送进 `LoadTrace`，`onSample` 又把 `currentProgress()` 送给覆盖层 ——
 * 也就是说这些阶段名**早就到了门口**，只是旧折算只认 `meta` / `session` 两个字面量，
 * 其余全落进 `else -> Unit`。现在按桌面堆成分探针（`HeapCompositionProbeTest`，
 * 3 g 挡）的分段毫秒给每段一片千分权重，落在 [META_DONE] → [SESSION_CAP] 之间。
 *
 * `session`（会话装配完成）仍是唯一的满格点；所有子段压在 [SESSION_CAP] 之下，
 * 照 `DECODE_CAP < PROGRAM_DONE` 的同一条纪律。
 *
 * mod 链与 mod 专有段（`modchain` / `session.patches` / `session.patchwire` /
 * `session.csv.inject`）也各有一片：差し替え包/口上玩家会在 `session.csv.inject`
 * 处再走一遍 CSV 总装，那一段在旧折算里同样是不动的。这几段的份额同样由自标定接手
 * （开态装过一次就有本机读数），缺省值只是首启的估值。
 *
 * ## CSV 总装的段内细步
 *
 * 会话装配里最长的一段是基准 CSV 总装（30 多个数据单元），阶段名只能在整段结束时
 * 打一枚 `session.csv`。`GameSession` 的 `csvProgress` + `GameDataLoader.load(onStep)`
 * 把逐槽比例（0..1）经 `LoadTrace.noteCsvProgress` 送进来：`session.csv` 还没到的
 * 那几十秒里，[of] 用这个比例把当前位置放进 CSV 区间（`csv` + `csv.inject` 两片之和）中间，
 * 两趟都走完时恰好等于 `session.csv` 那一刻的位置，不会回跳。
 *
 * ## 口径
 *
 * - 里程碑定档：解码细段与 `program` 完成点归 PROGRAM，`meta` 归 META，
 *   `modchain` 与全部 `session.` 细段归 SESSION（会话装配进行中），`session` 归 SESSION，
 *   `ready` 归 STARTING。
 * - 单调：比例只取较大值、档位只按枚举序前进；`gc.` 与 `boot.` 交界采样、失败标记、
 *   表里没有的阶段一律不改档位也不倒退。
 * - 返回 null = 还没进入任何已知阶段，覆盖层保持解包段收尾时的原样。
 *
 * 无 C# 锚：移植侧自研的安卓装载壳（ADR-005 安卓适配）。
 */
/**
 * 四段档位，与 [LoadProgress] 一样只在 app 模块内消费：上报口是 [GameHost.loadPhaseSink]
 * （构造后赋值的 `internal` 实例回调，不是 public 构造参数），宿主与定向单测都同模块，
 * 因此这两个值类型不对外暴露。
 */
internal enum class LoadPhase {
    PROGRAM,
    META,
    SESSION,
    STARTING,
}

/** 一次装载的当前档位与进度比例（0 到 1，单调递增）。 */
internal data class LoadProgress(
    val phase: LoadPhase,
    val fraction: Float,
)

internal object LoadPhaseProgress {
    private const val START_FRACTION = 0.02f
    private const val DECODE_FIRST = 0.05f
    private const val DECODE_STEP = 0.005f
    private const val DECODE_CAP = 0.18f
    private const val PROGRAM_DONE = 0.20f
    private const val META_DONE = 0.36f

    /**
     * 会话子段的推进上限：压在 [SESSION_DONE] 之下，会话没装完就不许显示装完。
     * 与 [DECODE_CAP] 压在 [PROGRAM_DONE] 之下是同一条纪律。
     */
    private const val SESSION_CAP = 0.92f
    private const val SESSION_DONE = 0.94f
    private const val READY = 0.97f

    /**
     * 会话装配内部各段在 [META_DONE]→[SESSION_CAP] 带内的份额（千分）。
     *
     * 基准是桌面 `HeapCompositionProbeTest`（3 g 挡）的分段毫秒：`session.csv` 2311 ms、
     * `session.dims` 741、`session.tables` 387、`session.runtime` 243、`session.keywords` 220、
     * `session.privatedims` 95、`session.config` 79、`session.save` 47、`session.store` 15、
     * `session.sidecar` 15、`session.hosts` 5、`session.tail` 1。
     * 份额只求「大头大、小头小」，不追求与毫秒逐位对应：真机占比由类头的自标定接手
     * （`LoadWeights` 每次成功装载后用本机实测毫秒重算这张表），这里只是首启缺省。
     *
     * 表外的 `session.` 阶段（含将来新加的）不改进度：宁可不走，也不编。
     * `session.stub=…` 是函数名清单（`GameSession` 把整串塞进阶段名），按前缀认、记 0。
     */
    // 表内份额（千分，来历见上一条 KDoc）：mod 链与 mod 专有段在前，其余按 `GameSession` 构造顺序。
    private const val PM_MODCHAIN = 60
    private const val PM_PATCHES = 20
    private const val PM_PATCHWIRE = 5
    private const val PM_CSV_INJECT = 120
    private const val PM_CSV = 400
    private const val PM_CONFIG = 20
    private const val PM_STORE = 10
    private const val PM_TABLES = 70
    private const val PM_DIMS = 160
    private const val PM_PRIVATEDIMS = 30
    private const val PM_KEYWORDS = 50
    private const val PM_SAVE = 20
    private const val PM_HOSTS = 10
    private const val PM_INTERN = 0
    private const val PM_COMPAT_AUDIT = 10
    private const val PM_RUNTIME = 60
    private const val PM_SIDECAR = 10
    private const val PM_TAIL = 10

    private val SESSION_SLICES_PM: Map<String, Int> = mapOf(
        // mod 链装配：宿主在交给 GameSession 之前打的那一枚，关态/空表约 0
        "modchain" to PM_MODCHAIN,
        "session.patches" to PM_PATCHES,
        "session.patchwire" to PM_PATCHWIRE,
        // 第二趟 CSV 总装（只在 mod CSV 注入计划非空时走）
        "session.csv.inject" to PM_CSV_INJECT,
        "session.csv" to PM_CSV,
        "session.config" to PM_CONFIG,
        "session.store" to PM_STORE,
        "session.tables" to PM_TABLES,
        "session.dims" to PM_DIMS,
        "session.privatedims" to PM_PRIVATEDIMS,
        "session.keywords" to PM_KEYWORDS,
        "session.save" to PM_SAVE,
        "session.hosts" to PM_HOSTS,
        "session.intern" to PM_INTERN,
        "session.compatAudit" to PM_COMPAT_AUDIT,
        "session.runtime" to PM_RUNTIME,
        "session.sidecar" to PM_SIDECAR,
        "session.tail" to PM_TAIL,
    )

    /** 缺省权重表的只读门面：宿主用它读/写自标定表（`LoadWeights`），首启以它兜底。 */
    internal val defaultSlicesPm: Map<String, Int> get() = SESSION_SLICES_PM

    /** 段名 → 份额；表外的 `session.stub=…` 前缀记 0，其余 null = 不认识。 */
    private fun sessionSlicePermille(table: Map<String, Int>, stage: String): Int? = when {
        table.containsKey(stage) -> table[stage]
        stage.startsWith("session.stub") -> 0
        else -> null
    }

    /** 档位只允许按枚举序前进；阶段乱序上报时不许把进度条拨回去。 */
    private fun advance(current: LoadPhase?, next: LoadPhase): LoadPhase =
        if (current == null || next.ordinal > current.ordinal) next else current

    /** 一步折算的结果：[phase] = 要切的档位，[fraction] = 比例候选，[decode] = 是否算一个解码细段。 */
    private class Step(val phase: LoadPhase, val fraction: Float, val decode: Boolean = false)

    /**
     * 会话子段累加器：把「走到哪一段」与「CSV 那一片从哪开始、还剩多宽」记在一处。
     *
     * 单拎出来是为了让 [of] 只留一条循环：CSV 的两趟装载（基准 + 注入计划）与「无计划时把
     * inject 那片并进 csv」都在这里收口，回调侧不需要知道权重表。
     */
    private class SessionWalk(private val table: Map<String, Int>) {
        /** 已累积的会话份额（千分）。 */
        var permille = 0
            private set

        private var csvPermille = 0
        private var csvClosed = false
        private var injectSeen = false

        /** CSV 之前的累计份额（= 累计减去 CSV 两片）。 */
        val beforeCsv: Int get() = permille - csvPermille

        /** CSV 区间宽度（csv + csv.inject 两片）。 */
        val csvRegionPm: Int get() = (table[STAGE_CSV] ?: 0) + (table[STAGE_CSV_INJECT] ?: 0)

        val closed: Boolean get() = csvClosed

        /** 认得的会话子段 → 累加并返回 true；表外段（`session.stub=…` 之外的新段）→ false。 */
        fun accept(stage: String): Boolean {
            val slice = sessionSlicePermille(table, stage) ?: return false
            permille += slice
            when (stage) {
                STAGE_CSV_INJECT -> {
                    injectSeen = true
                    csvPermille += slice
                }
                STAGE_CSV -> closeCsv(slice)
                else -> Unit
            }
            return true
        }

        /**
         * `session.csv` 到了：细段比例从此不再生效。
         *
         * 无注入计划的装载只会跑一趟基准 CSV，`session.csv.inject` 那片永远不会出现。不在这里
         * 并片的话，细段读满（区间含 inject）的位置会比 csv 标记更高，此后 config / store /
         * tables 几段全被 maxOf 冻住 —— 越修越像卡死，正好反过来。
         */
        fun closeCsv(slice: Int) {
            csvClosed = true
            csvPermille += slice
            if (!injectSeen) {
                val injectPm = table[STAGE_CSV_INJECT] ?: 0
                permille += injectPm
                csvPermille += injectPm
            }
        }
    }

    /** 会话段内的比例：累计份额 / 总份额，折算到 [META_DONE]..[SESSION_CAP]。 */
    private fun sessionFraction(permille: Float, totalPm: Int): Float {
        val within = (permille / totalPm.toFloat()).coerceAtMost(1f)
        return META_DONE + (SESSION_CAP - META_DONE) * within
    }

    /** 单段折算；null = 这一行不进状态（交界采样、未知阶段、表外会话子段）。 */
    private fun stepOf(
        stage: String,
        decodeSteps: Int,
        walk: SessionWalk,
        totalPm: Int,
    ): Step? = when {
        stage == "start" || stage == "handoff" || stage == "preflight" ->
            Step(LoadPhase.PROGRAM, START_FRACTION)
        stage.startsWith("program.") -> Step(
            LoadPhase.PROGRAM,
            (DECODE_FIRST + (decodeSteps + 1) * DECODE_STEP).coerceAtMost(DECODE_CAP),
            decode = true,
        )
        stage == "program" -> Step(LoadPhase.PROGRAM, PROGRAM_DONE)
        stage == "meta" -> Step(LoadPhase.META, META_DONE)
        stage == "session" -> Step(LoadPhase.SESSION, SESSION_DONE)
        stage == "ready" -> Step(LoadPhase.STARTING, READY)
        else -> if (walk.accept(stage)) {
            Step(LoadPhase.SESSION, sessionFraction(walk.permille.toFloat(), totalPm))
        } else {
            null
        }
    }

    /**
     * CSV 细段比例折算：`session.csv` 还没到之前，用逐槽比例把位置放进 CSV 区间中间。
     *
     * 区间 = csv + csv.inject 两片（计划路径的第二趟也在这段里跑）：无计划一趟靠
     * [SessionWalk.closeCsv] 并片补平，有计划的第二趟靠 inject 标记补平，两侧都落在 csv
     * 标记的同一位置，所以细段读数与标记位置相等，不回跳、也不冻住后续段。
     */
    private fun csvFraction(walk: SessionWalk, ratio: Float?, totalPm: Int): Float {
        if (ratio == null || walk.closed || walk.permille == 0) return 0f
        val inCsv = walk.beforeCsv.toFloat() + walk.csvRegionPm * ratio.coerceIn(0f, 1f)
        return sessionFraction(inCsv, totalPm)
    }

    /**
     * @param csvRatio 会话段内 CSV 总装的逐槽进度（0..1；`GameSession` 的 `csvProgress` 经
     *   `LoadTrace.noteCsvProgress` 送进来）。null（缺省）= 没有细段读数，只按阶段名折算。
     * @param slices 会话子段权重（千分）。null（缺省）= 本文件的缺省表；宿主会把上次成功装载
     *   的实测毫秒折成权重覆盖进来（`LoadWeights`），首启/无读数时回落缺省表。
     */
    fun of(
        stages: List<String>,
        csvRatio: Float? = null,
        slices: Map<String, Int>? = null,
    ): LoadProgress? {
        val table = slices ?: SESSION_SLICES_PM
        val totalPm = table.values.sum().coerceAtLeast(1)
        val walk = SessionWalk(table)
        var phase: LoadPhase? = null
        var fraction = 0f
        var decodeSteps = 0
        for (stage in stages) {
            val step = stepOf(stage, decodeSteps, walk, totalPm) ?: continue
            if (step.decode) decodeSteps++
            phase = advance(phase, step.phase)
            fraction = maxOf(fraction, step.fraction)
        }
        val csv = csvFraction(walk, csvRatio, totalPm)
        if (csv > 0f) phase = advance(phase, LoadPhase.SESSION)
        return phase?.let { LoadProgress(it, maxOf(fraction, csv)) }
    }

    private const val STAGE_CSV = "session.csv"
    private const val STAGE_CSV_INJECT = "session.csv.inject"
}
