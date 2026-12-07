package com.eratw.port.android

/**
 * 冷启时从盘上抢救下来的「上一轮（真正崩掉的那一局）」现场。
 *
 * ## 为什么必须有这一节（2026-12-05 玩家报告实证）
 *
 * 玩家说「没玩几分钟就崩，清了后台也一样」，交上来的报告却是：75 秒、零个回合、装载期
 * 一行都没跑完。原因不在判读，在**采样面**：[RunWatch.beginProcess] 一进冷启就把上一轮的
 * 现场读进内存交给脏退出报告，随后 `forceSample("boot")` 把 `trail.txt` **整份覆盖**。
 * 玩家崩溃之后要开游戏、再进设置页点「运行诊断」，才能导出这份文件 —— 那时盘上早就是
 * 崩溃后这一趟新进程的轨迹了。**能重复发生的死（一次会话崩好几次）反而最容易被这层覆盖
 * 吃掉**：导出的是最后一次冷启，而不是任何一次死。
 *
 * 所以 [RunWatch.beginProcess] 现在会在覆盖之前把上一轮的 `state.txt` / `trail.txt` /
 * `stage.txt` 挪成 `*.prev.txt`，本类只做判读与排版（纯 JVM、可单测）：
 * 报告里 [TITLE] 一节与下面的 `[运行轨迹]` 节并列，一眼能看出「死的这局」与「导出这趟」。
 */
internal data class PreviousRun(
    /** 上一轮的收尾标记（`state.prev.txt`）；null = 盘上没有。 */
    val state: String?,
    /** 上一轮的轨迹（`trail.prev.txt`，旧在前）；空 = 上一层连一行都没写下来。 */
    val trail: List<String>,
    /** 上一轮最后到达的装载阶段（`stage.prev.txt`）；null = 没有这一行（旧构建或死在第一段之前）。 */
    val stage: String?,
) {

    /** 三份文件都没有 ⇒ 没有可讲的东西（首次安装 / 归档写入失败），调用方整节不出现。 */
    val isEmpty: Boolean
        get() = state.isNullOrBlank() && trail.isEmpty() && stage.isNullOrBlank()
}

/** [PreviousRun] 的纯判读与排版（无 Android 依赖，`RunDiagnosticsTest` 直接锁）。 */
internal object PreviousRunSection {

    /** 报告里这一节的标题。 */
    const val TITLE = "[上一轮（崩溃的那一局）]"

    /** 节内固定行数（说明 / 收尾 / 阶段 / 是否跑过 / 读数 / 判读 / 轨迹表头 / 空轨迹占位）。 */
    private const val SECTION_HEAD_LINES = 12

    /** 装载/装配期（还没跑到第一页脚本）的阶段名 → 人话；表外阶段名原样回，不猜。 */
    private val STAGE_LABELS = mapOf(
        "handoff" to "等上一局让出堆",
        "start" to "装载线程启动",
        "preflight" to "堆预检",
        "program" to "解码程序产物 (program.erbc)",
        "meta" to "解析侧车元数据",
        "modchain" to "Mod 链装配",
        "session" to "会话装配",
        "ready" to "装载完成、首屏就绪",
    )

    /** 上一轮轨迹里「真的跑过脚本」的相位前缀。 */
    private fun isTurnPhase(phase: String): Boolean =
        phase.startsWith("turn") || phase.startsWith("longturn")

    /**
     * 这一节的正文（第一行是 [TITLE]）。
     *
     * 只写盘上真有的东西：没有任何一项就整节不出现（[PreviousRun.isEmpty]），
     * 每一列读不出来就如实写「没有」，绝不拿本趟的读数去补。
     */
    fun lines(previous: PreviousRun): List<String> {
        val summary = RunDiagnostics.summarize(previous.trail)
        val turns = summary.samples.count { isTurnPhase(it.phase) }
        val lines = ArrayList<String>(previous.trail.size + SECTION_HEAD_LINES)
        lines += TITLE
        lines += "说明：本节是冷启时从盘上挪出来的**上一轮**现场；下面 `[运行轨迹]` 那一节描述的是" +
            "导出这份报告的**这一趟**（崩溃之后新起的进程），它不能当作上一轮的死因。"
        lines += "上一轮收尾标记：${stateVerdict(previous.state)}"
        lines += "上一轮最后到达的装载阶段：${stageReading(previous.stage) ?: "（没有阶段记录：旧构建没写 stage.txt，或死在写第一段之前）"}"
        lines += "上一轮是否跑过脚本：" + when {
            turns > 0 -> "跑过（轨迹里有 $turns 行回合边界）"
            previous.trail.isEmpty() -> "无法判断（上一轮连一行轨迹都没留下）"
            else -> "一页都没跑（轨迹里没有任何回合边界行）⇒ 死在装载 / 装配期"
        }
        lines += "上一轮读数：${RunDiagnostics.headline(summary)}"
        lines += "上一轮死因判读：${RunDiagnostics.modeTitle(RunDiagnostics.classify(summary))}"
        lines += "上一轮轨迹（旧在前，最多 ${RunTrail.MAX_LINES} 行；节选完即全部，不再追加本趟行）："
        if (previous.trail.isEmpty()) {
            lines += "（一条都没有）"
        } else {
            lines += previous.trail.takeLast(RunTrail.MAX_LINES)
        }
        return lines
    }

    /**
     * 收尾标记的人话判读（与 [RunTrail] 的状态机同一套判据，不另立一份）。
     *
     * 这一行是「死的这局到底有没有走收尾」的唯一出口：`running` = 没人写过收尾（系统杀 /
     * native 崩 / 兜底自己也分配失败）；`background` = 退后台后被系统正常回收；
     * `stopped crash=` = 崩溃兜底认领过并留了报告名。
     */
    fun stateVerdict(state: String?): String {
        val raw = state?.trim()?.replace('\n', ' ')?.takeIf { it.isNotBlank() }
            ?: return "（盘上没有上一轮的收尾标记）"
        return when {
            RunTrail.isDirtyExit(raw) ->
                "$raw ⇒ 没有收尾标记（首词 running）：死在没人写收尾的地方（系统杀 / native 崩 / 兜底自身分配失败）"
            RunTrail.isBackgroundDeath(raw) ->
                "$raw ⇒ 退到后台后被系统回收（正常管控，不是异常退出）"
            raw.startsWith("${RunTrail.MARK_STOPPED} ") -> {
                val report = RunTrail.crashReportName(raw)
                if (report != null) "$raw ⇒ 崩溃兜底认领过，当场那份报告是 $report" else "$raw ⇒ 走到了已知收尾点"
            }
            raw.startsWith(RunTrail.MARK_CONSUMED) -> "$raw ⇒ 已认账的脏退出（补报过一次「上次异常退出」）"
            else -> raw
        }
    }

    /**
     * `stage.txt` 原文 → 人话；空/读不出给 null。
     *
     * 只做「名字 + 时刻 + 表内释义」，不改判：`gc.` 前缀那种段内采样照原样带出来
     * （它恰好是「哪一段最吃堆」的读数）。
     */
    fun stageReading(stage: String?): String? {
        val raw = stage?.trim()?.replace('\n', ' ')?.takeIf { it.isNotBlank() } ?: return null
        val name = raw.removePrefix("stage=").substringBefore(' ')
        // `gc.<段>` 是「下一段大分配之前的强制 GC」（`LoadTrace.forceGc`），不是独立的一段：
        // 判读时保留它挂在哪个阶段上，否则「哪一段最吃堆」这条读数就丢了。
        val isGc = name.startsWith("gc.")
        val label = STAGE_LABELS[name] ?: STAGE_LABELS[name.removePrefix("gc.")]
        return when {
            isGc && label != null -> "$raw ⇒ $label 之前的 GC 采样"
            isGc -> "$raw ⇒ 段内 GC 采样"
            label != null -> "$raw ⇒ $label"
            else -> raw
        }
    }
}
