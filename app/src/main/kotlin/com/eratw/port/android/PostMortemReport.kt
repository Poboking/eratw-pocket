package com.eratw.port.android

/**
 * 死后归因补报的正文行（纯 JVM、可单测）：判词 + 出生证 + 有界 trace 摘录 + 上一局轨迹尾。
 *
 * ## 行序与端点身份契约（改动前先看）
 *
 * - 报告类型由调用方固定传 `"上次异常退出"`（`worker.js` `kindCodeOf` 归 `x` 桶）。
 * - `ErrorReport` 对补充现场按 `takeLast(EXTRA_MAX_LINES = 80)` 截尾，故**轨迹 `t=` 行放在
 *   本函数返回值的末尾**，trace 摘录放它前面 —— 后面拼接的内存/心跳小节不会把轨迹整段挤掉，
 *   端点 `TRAIL_LINE_RE`（`^t=\d+ms`）与 `triage_reports.py` 照常拿到上一局水位曲线。
 * - trace 摘录只保留非空行、单行硬截 [MAX_TRACE_LINE_CHARS]（小于 core 的 400 字符单行闸）、
 *   最多 [MAX_TRACE_LINES] 行，绝不把整份 MB 级 tombstone 倒进报告。
 */
internal object PostMortemReport {

    const val REPORT_KIND = "上次异常退出"

    private const val MAX_TRACE_LINES = 24
    private const val MAX_TRACE_LINE_CHARS = 320
    private const val TRAIL_REPORT_LINES = 32
    private val TRAIL_LINE_RE = Regex("^t=\\d+ms")

    fun lines(
        verdict: DeathClassifier.Verdict,
        birth: DeathClassifier.Birth,
        trail: List<String>,
        stage: String?,
        systemExit: DeathClassifier.SystemExit?,
    ): List<String> {
        val out = ArrayList<String>(trail.size + MAX_TRACE_LINES)
        out += "上一局死后归因（Run Ledger）：${verdict.headline}"
        out += "判词依据：${verdict.detail}"
        out += "归因口径：本局 clean-exit / crash.claim 票据 + 按上一局 pid 匹配的系统退出档案" +
            "（CRASH_NATIVE/SIGSEGV/ANR 优先判异常；后台 LOW_MEMORY/SIGKILL 看 importance；" +
            "前后台界面切换不写状态文件）。"
        out += "上一局出生证：runId=${birth.runId} pid=${birth.pid} 进程=${birth.processName}" +
            " 起始墙钟=${birth.startWallMs} 构建=${birth.buildStamp}"
        val stageFlat = stage?.trim()?.replace('\n', ' ')?.takeIf { it.isNotBlank() }
        out += "上一局最后到达的装载阶段：" +
            (stageFlat?.let { PreviousRunSection.stageReading(it) ?: it } ?: "（无阶段记录）")
        val trace = traceExcerpt(systemExit?.traceText)
        if (trace.isNotEmpty()) {
            out += "上一局系统退出 trace 摘录（系统 tombstone / ANR trace，有界摘录）："
            out += trace
        }
        out += "上一局运行轨迹（旧在前，最多 $TRAIL_REPORT_LINES 行；三列口径同装载埋点，sys/lmk 是系统读数）："
        val trailLines = trail.filter { TRAIL_LINE_RE.containsMatchIn(it) }.takeLast(TRAIL_REPORT_LINES)
        if (trailLines.isEmpty()) {
            out += "（一条都没有 ⇒ 上一局死在早期或轨迹未落盘）"
        } else {
            out += trailLines
        }
        return out
    }

    /** trace 纯文本 → 有界非空行（前 [MAX_TRACE_LINES] 行，每行 ≤ [MAX_TRACE_LINE_CHARS]）。 */
    fun traceExcerpt(traceText: String?): List<String> {
        if (traceText.isNullOrBlank()) return emptyList()
        return traceText.lineSequence()
            .map { it.trim().replace('\r', ' ') }
            .filter { it.isNotEmpty() }
            .take(MAX_TRACE_LINES)
            .map { line -> if (line.length <= MAX_TRACE_LINE_CHARS) line else line.take(MAX_TRACE_LINE_CHARS) }
            .toList()
    }
}
