package com.eratw.port.android

/**
 * 上一局死亡的纯函数归因器（Run Ledger 架构的判词唯一真源，无 Android import，JVM 单测直接钉）。
 *
 * ## 为什么取代 `state.txt` 四态状态机
 *
 * 旧协议把「活进程当前前后台」「上一进程死时前后台」「崩溃报告在哪」三件事压进一个被运行期
 * 反复改写的字符串：设置页盖住游戏会写错状态、第二趟 `onCreate` 会把自己的 `running` 当上一局、
 * `background`/`stopped` 分支根本不查系统退出档案（`CRASH_NATIVE`/`SIGSEGV` 被当成后台回收吞掉）、
 * `REASON_LOW_MEMORY` 在前台被杀时漏判、系统最新退出记录还可能被 `:crash` 进程的退出顶掉。
 *
 * 本类只消费**不可变事实**：本局出生证（pid + 起始墙钟 + 主进程名）、我方写下的终局票据
 * （`clean-exit` 与 `crash.claim`）、按上一局 pid 过滤的系统退出档案（含重要性 importance 与
 * native tombstone/ANR trace 摘录），以及仅作低版本兜底的最后前台位。运行期任何生命周期回调
 * 都不参与死后判词。
 *
 * ## 判词顺序（固定优先级，测试逐格钉死）
 *
 * 1. `clean-exit` 票据在 ⇒ 我方主动退出，正常；
 * 2. `crash.claim` 且报告文件确实在盘 ⇒ 崩的当场已落报告，直接复用原文件给玩家弹卡，不重复落报；
 * 3. 系统退出档案（必须 pid 与起始时间匹配本局，排除 `:crash` 进程）：
 *    - `CRASH` / `CRASH_NATIVE` / `SIGNALED` 致命 native 信号 ⇒ 异常退出，附 trace 生成报告；
 *    - `ANR` ⇒ 异常退出，附 trace 生成报告；
 *    - `MemoryLimiter:AnonSwap` ⇒ 内存超限，刻意不豁免，生成报告；
 *    - [ExitForensics.isBenignExit]（包更新/用户停止/权限/OEM 管控词）⇒ 正常，不报；
 *    - `LOW_MEMORY` / `FREEZER` / `SIGNALED+SIGKILL` ⇒ 按退出时 `importance`：`> VISIBLE(200)`
 *      是后台回收不报，`<= VISIBLE(200)`（含停在设置页）是前台被杀，报；
 *    - `EXIT_SELF` 无票据：`code=0` 且 `importance > VISIBLE` 视为后台自行结束不报；其余（前台
 *      `exit(0)` 无票据或 `exit(2)` 非零码）宁报勿漏；
 *    - 其余未豁免原因（`UNKNOWN` / 空备注 `OTHER` 等）⇒ 宁报勿漏；
 * 4. 无系统档案（API < 30 或 ROM 未提供）：仅此处用最后前台位兜底 —— `false` 按后台正常回收，
 *    `true`/`null` 报异常退出（兜底永不压掉上面任何票据或系统确认的崩溃）。
 */
internal object DeathClassifier {

    // Linux 信号号（与 asm-generic/signal.h 一致；ExitForensics 内同名常量为 private，此处自留判词口径）。
    private const val SIGILL = 4
    private const val SIGABRT = 6
    private const val SIGBUS = 7
    private const val SIGFPE = 8
    private const val SIGKILL = 9
    private const val SIGSEGV = 11

    /** 自行退出的正常退出码（`EXIT_SELF` 且 `status == 0`）。 */
    private const val EXIT_CODE_ZERO = 0

    /** 系统退出时间戳相对进程出生墙钟允许的微小时钟误差（毫秒）。 */
    const val CLOCK_SKEW_MS = 5_000L

    private val FATAL_NATIVE_SIGNALS = setOf(SIGILL, SIGABRT, SIGBUS, SIGFPE, SIGSEGV)

    /** 一局进程不可变的出生证（落盘在该局自己的目录里，别局只读、永不改写）。 */
    data class Birth(
        val runId: String,
        val pid: Int,
        val processName: String,
        val startWallMs: Long,
        val buildStamp: String,
    )

    /** 从 `ApplicationExitInfo` 搬出的纯值快照（trace 已由 Android 侧有界读取）。 */
    data class SystemExit(
        val row: ProcessExitRow,
        val processName: String?,
        val traceText: String?,
    )

    /** 一次死后归因的全部输入。`crashReportName` 仅在文件名合法且报告文件在盘时非 null。 */
    data class Evidence(
        val birth: Birth,
        val cleanExit: Boolean,
        val crashReportName: String?,
        val systemExit: SystemExit?,
        val lastForeground: Boolean?,
    )

    enum class ReportMode {
        NONE,
        REUSE_CRASH_REPORT,
        GENERATE_POST_MORTEM,
    }

    enum class Kind {
        CLEAN_EXIT,
        CRASH_REPORTED,
        NATIVE_CRASH,
        JAVA_CRASH_UNCLAIMED,
        ANR,
        BENIGN_EXIT,
        MEMORY_LIMITER_KILL,
        KILLED_FOREGROUND,
        BACKGROUND_RECLAIMED,
        BACKGROUND_SELF_EXIT,
        UNCLAIMED_EXIT,
        FALLBACK_BACKGROUND_EXIT,
        FALLBACK_FOREGROUND_EXIT,
    }

    /**
     * 归因判词（可整体持久化到 `verdict` 文件，供设置页导出时原样读回）。
     *
     * @property abnormal 是否属于异常退出（决定导出报告里上一轮标题与「死因判读」行给不给）
     */
    data class Verdict(
        val kind: Kind,
        val abnormal: Boolean,
        val reportMode: ReportMode,
        val headline: String,
        val detail: String,
        val existingReportName: String? = null,
    )

    fun classify(evidence: Evidence): Verdict = when {
        evidence.cleanExit -> normal(
            Kind.CLEAN_EXIT,
            "主动正常退出（clean-exit 票据）",
            "本局目录存在 clean-exit 票据（玩家结束应用或失败重启在 exit(0) 前写入），非异常退出。",
        )
        evidence.crashReportName != null -> Verdict(
            kind = Kind.CRASH_REPORTED,
            abnormal = true,
            reportMode = ReportMode.REUSE_CRASH_REPORT,
            headline = "崩溃兜底已认领并落报告",
            detail = "本局 crash.claim 指向报告 ${evidence.crashReportName}，直接复用原报告给玩家提示，不重复落第二份。",
            existingReportName = evidence.crashReportName,
        )
        evidence.systemExit != null -> classifySystemExit(evidence.systemExit)
        else -> when (evidence.lastForeground) {
            false -> normal(
                Kind.FALLBACK_BACKGROUND_EXIT,
                "后台退出（无系统档案，按前台位兜底）",
                "系统未给出匹配本局 pid 的退出记录（API<30 或 ROM 未提供），本局最后前台位为后台，按正常回收处理。",
            )
            true -> reportable(
                Kind.FALLBACK_FOREGROUND_EXIT,
                "疑似前台异常退出（无系统档案，按前台位兜底）",
                "系统未给出匹配本局 pid 的退出记录（API<30 或 ROM 未提供），本局最后前台位为前台，按异常退出兜底。",
            )
            null -> reportable(
                Kind.FALLBACK_FOREGROUND_EXIT,
                "疑似异常退出（无系统档案且前台位缺失）",
                "系统未给出退出记录且本局前台位文件缺失，按宁报勿漏兜底（不压掉票据/崩溃判据，只作末位参考）。",
            )
        }
    }

    private fun classifySystemExit(exit: SystemExit): Verdict {
        val row = exit.row
        return when (row.reasonCode) {
            ExitForensics.REASON_CRASH_NATIVE -> reportable(
                Kind.NATIVE_CRASH,
                "native 崩溃（${ExitForensics.signalText(row.status)}）",
                withRow(row, "native 层崩溃（Java 未捕获异常处理器接不到），已附系统 trace 摘录供定位"),
            )
            ExitForensics.REASON_CRASH -> reportable(
                Kind.JAVA_CRASH_UNCLAIMED,
                "Java 崩溃且本机兜底未认领报告",
                withRow(row, "系统记为 CRASH(4) 但本局无有效 crash.claim（兜底自身 OOM 或早于安装点），补落报告"),
            )
            ExitForensics.REASON_ANR -> reportable(
                Kind.ANR,
                "应用无响应（ANR）被系统终止",
                withRow(row, "系统判词 ANR(6)，已附系统 trace 摘录（含主线程栈时可直接定位卡点）"),
            )
            ExitForensics.REASON_SIGNALED -> classifySignaled(row)
            ExitForensics.REASON_LOW_MEMORY,
            ExitForensics.REASON_FREEZER,
            -> classifyReclaim(row, ExitForensics.reasonName(row.reasonCode))
            else -> classifyOther(row)
        }
    }

    private fun classifySignaled(row: ProcessExitRow): Verdict = when {
        row.status in FATAL_NATIVE_SIGNALS -> reportable(
            Kind.NATIVE_CRASH,
            "native 信号崩溃（${ExitForensics.signalText(row.status)}）",
            withRow(row, "进程被致命 native 信号杀死（SIGSEGV/SIGABRT/SIGBUS 等），按异常退出补报并附 trace"),
        )
        row.status == SIGKILL -> classifyReclaim(row, "SIGKILL(9)")
        else -> reportable(
            Kind.UNCLAIMED_EXIT,
            "未豁免信号终止（信号 ${row.status}）",
            withRow(row, "收到不在已知崩溃/回收词表内的信号，宁报勿漏"),
        )
    }

    private fun classifyReclaim(row: ProcessExitRow, label: String): Verdict {
        val impName = ExitForensics.importanceName(row.importance)
        return if (row.importance > ExitForensics.IMPORTANCE_VISIBLE) {
            normal(
                Kind.BACKGROUND_RECLAIMED,
                "后台被系统正常回收（$label）",
                withRow(row, "退出时重要度 $impName 高于可见档（importance > VISIBLE），属后台系统管控，不报异常退出"),
            )
        } else {
            reportable(
                Kind.KILLED_FOREGROUND,
                "前台/可见期间被系统杀死（$label）",
                withRow(row, "退出时重要度 $impName 处于前台/可见档（含停在设置页界面），非普通后台回收，需关注内存压力"),
            )
        }
    }

    private fun classifyOther(row: ProcessExitRow): Verdict = when {
        ExitForensics.isMemoryLimiterKill(row.description) -> reportable(
            Kind.MEMORY_LIMITER_KILL,
            "MemoryLimiter 按进程总量终止",
            withRow(row, "Android 17 MemoryLimiter 终止（刻意不豁免的内存超限信号），方向为降常驻与进程口径回收"),
        )
        ExitForensics.isBenignExit(row) -> normal(
            Kind.BENIGN_EXIT,
            "系统明确判为非缺陷退出（${ExitForensics.reasonName(row.reasonCode)}）",
            withRow(row, "用户主动停止/划任务/包更新/权限变更或 ROM 管控判词（o-stop/o-kill/SPEG 等），不报异常退出"),
        )
        row.reasonCode == ExitForensics.REASON_EXIT_SELF -> classifySelfExit(row)
        else -> reportable(
            Kind.UNCLAIMED_EXIT,
            "系统记为未豁免退出（${ExitForensics.reasonName(row.reasonCode)}）",
            withRow(row, ExitForensics.verdict(row)),
        )
    }

    private fun classifySelfExit(row: ProcessExitRow): Verdict =
        if (row.status == EXIT_CODE_ZERO && row.importance > ExitForensics.IMPORTANCE_VISIBLE) {
            normal(
                Kind.BACKGROUND_SELF_EXIT,
                "后台自行退出（code=0，无票据）",
                withRow(row, "进程在不可见后台以 code=0 结束（常见于返回键关 Activity 后空进程回收或划任务），不报异常退出"),
            )
        } else {
            reportable(
                Kind.UNCLAIMED_EXIT,
                "自行退出且无 clean-exit 票据（EXIT_SELF code=${row.status}）",
                withRow(row, "退出码非 0 或在可见前台退出且没有 clean-exit 票据，宁报勿漏（如崩溃兜底失败后的 exit(2)）"),
            )
        }

    /** 系统退出档案是否属于本局（pid 精确匹配 + 时间戳在出生之后 + 主进程名一致，排除 `:crash`）。 */
    fun matchesExit(pid: Int, processName: String?, timestampMs: Long, birth: Birth): Boolean =
        pid == birth.pid &&
            timestampMs >= birth.startWallMs - CLOCK_SKEW_MS &&
            (processName.isNullOrEmpty() || processName == birth.processName)

    private fun withRow(row: ProcessExitRow, explanation: String): String =
        "$explanation。系统退出档案：原因=${ExitForensics.reasonName(row.reasonCode)} " +
            "状态=${ExitForensics.statusText(row.reasonCode, row.status)} " +
            "重要度=${ExitForensics.importanceName(row.importance)} pid=${row.pid} " +
            "PSS=${row.pssKb}KiB RSS=${row.rssKb}KiB"

    private fun normal(kind: Kind, headline: String, detail: String): Verdict =
        Verdict(kind, false, ReportMode.NONE, headline, detail)

    private fun reportable(kind: Kind, headline: String, detail: String): Verdict =
        Verdict(kind, true, ReportMode.GENERATE_POST_MORTEM, headline, detail)
}
