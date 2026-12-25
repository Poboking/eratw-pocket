package com.eratw.port.android

/**
 * 「上一轮」现场（Run Ledger 架构）：直接来自上一局自己的目录与冷启时落盘的归因判词。
 *
 * 旧实现靠冷启把共享的 `state.txt` / `trail.txt` / `stage.txt` 复制成 `*.prev.txt`，既与
 * 本进程覆盖写抢先后，也只在冷启那一刻留一份快照。现在每一局写自己的 `eratw-runs/<runId>/`
 * 目录，判词落在同目录 `verdict.txt` —— 导出这份诊断时原样读回，与当前这一趟轨迹严格分开。
 */
internal data class PreviousRun(
    /** 冷启归因判词是否异常（决定节标题用「异常退出」还是普通「上一局」）。 */
    val verdictAbnormal: Boolean,
    /** 归因判词标题（来自 `DeathClassifier.Verdict.headline`）。 */
    val verdictHeadline: String,
    /** 归因判词依据（含系统退出原因/信号/重要性读数）。 */
    val verdictDetail: String,
    /** 上一局轨迹（旧在前）；空 = 该局没留下轨迹。 */
    val trail: List<String>,
    /** 上一局最后装载阶段；null = 没有阶段记录。 */
    val stage: String?,
) {
    /** 判词是否已落盘（`verdict.txt` 缺失/损坏时为空标题 ⇒ 判词未知，不能按 `verdictAbnormal=false` 当成正常）。 */
    val verdictKnown: Boolean
        get() = verdictHeadline.isNotBlank()

    val isEmpty: Boolean
        get() = trail.isEmpty() && stage.isNullOrBlank() && !verdictKnown
}

/** [PreviousRun] 的纯判读与排版（无 Android 依赖，单测直接锁）。 */
internal object PreviousRunSection {

    /** 上一轮属异常收场时的节标题（包括 native 崩、ANR、前台被杀等，不统称「崩溃」）。 */
    const val TITLE = "[上一轮（异常退出的那一局）]"

    /** 正常收场（主动退出 / 后台正常回收 / 良性系统判词）时的节标题。 */
    const val TITLE_NORMAL = "[上一轮（上一局）]"

    private const val SECTION_HEAD_LINES = 14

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

    private fun isTurnPhase(phase: String): Boolean =
        phase.startsWith("turn") || phase.startsWith("longturn")

    /** 节正文（第一行是 [title]）。没有的内容如实写「没有」，绝不拿当前进程读数去补。 */
    fun lines(previous: PreviousRun): List<String> {
        val summary = RunDiagnostics.summarize(previous.trail)
        val turns = summary.samples.count { isTurnPhase(it.phase) }
        val lines = ArrayList<String>(previous.trail.size + SECTION_HEAD_LINES)
        lines += title(previous)
        lines += "说明：本节来自上一局自己的 run 目录与冷启归因判词；下面 `[运行轨迹]` 那一节是" +
            "导出这份报告的这一趟（导出时仍在运行的进程），两者互不混读。"
        lines += "上一轮归因判词：${previous.verdictHeadline.ifBlank { "（上一局判词未落盘）" }}"
        if (previous.verdictDetail.isNotBlank()) {
            lines += "上一轮判词依据：${previous.verdictDetail}"
        }
        lines += "上一轮最后到达的装载阶段：" +
            (stageReading(previous.stage) ?: "（没有阶段记录：死在写第一段之前或未跑到）")
        lines += "上一轮是否跑过脚本：" + when {
            turns > 0 -> "跑过（轨迹里有 $turns 行回合边界）"
            previous.trail.isEmpty() -> "无法判断（上一轮没有留下轨迹）"
            else -> "一页都没跑（轨迹里没有任何回合边界行）⇒ 死在装载 / 装配期或开局早期"
        }
        lines += "上一轮读数：${RunDiagnostics.headline(summary)}"
        lines += verdictLine(previous, summary)
        lines += "上一轮轨迹（旧在前，最多 ${RunTrail.MAX_LINES} 行）："
        if (previous.trail.isEmpty()) {
            lines += "（一条都没有）"
        } else {
            lines += previous.trail.takeLast(RunTrail.MAX_LINES)
        }
        return lines
    }

    fun title(previous: PreviousRun): String =
        if (previous.verdictAbnormal) TITLE else TITLE_NORMAL

    /** 只有已归因且异常收场才附资源水位判读；判词未落盘时绝不印「非异常退出」替未知局洗白或定罪。 */
    fun verdictLine(previous: PreviousRun, summary: TrailSummary): String =
        when {
            !previous.verdictKnown ->
                "上一轮判读：尚未归因（上一局判词未落盘，不作正常或异常推断）"
            previous.verdictAbnormal ->
                "上一轮资源水位判读：" +
                    "${RunDiagnostics.modeTitle(RunDiagnostics.classify(summary))}（仅水位分类，死因以上方判词为准）"
            else ->
                "上一轮判读：非异常退出（主动退出或系统正常回收，详见上方归因判词）"
        }

    /**
     * `stage.txt` 原文 → 人话；空/读不出给 null。
     * `gc.<段>` 是下一段大分配之前的强制 GC，保留它挂在哪个阶段上。
     */
    fun stageReading(stage: String?): String? {
        val raw = stage?.trim()?.replace('\n', ' ')?.takeIf { it.isNotBlank() } ?: return null
        val name = raw.removePrefix("stage=").substringBefore(' ')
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
