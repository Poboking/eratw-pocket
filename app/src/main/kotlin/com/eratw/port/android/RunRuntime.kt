package com.eratw.port.android

import android.annotation.TargetApi
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.InputStream

/**
 * 从 `ApplicationExitInfo` 按**上一局 pid** 精确取退出档案与系统 trace 摘录（Android 适配层）。
 *
 * 与旧 [ErrorReportCollector.latestExitRow] 的区别（两个真机缺陷根修）：
 * 1. 旧路 `getHistoricalProcessExitReasons(pkg, 0, n)` 取全包最新一条 ⇒ 主进程死后 `:crash`
 *    崩溃屏进程退出（或系统随后预启动新进程又退出）的记录会把真正那一局顶掉；本类按
 *    `pid == birth.pid`、`timestamp >= birth.startWallMs - 容差` 与 `processName` 过滤。
 * 2. 旧路从不读 `ApplicationExitInfo.getTraceInputStream()` ⇒ `CRASH_NATIVE`/`SIGSEGV`/`ANR`
 *    只有一行系统码没有栈；本类对崩溃/ANR/信号类有界读取系统 tombstone / ANR trace。
 */
internal object SystemExitReader {

    private const val QUERY_MAX_COUNT = 8
    private const val MAX_TRACE_BYTES = 64 * 1024

    fun findExit(context: Context, birth: DeathClassifier.Birth): DeathClassifier.SystemExit? {
        if (Build.VERSION.SDK_INT < ExitForensics.API_R) return null
        return runCatching { queryExit(context, birth) }.getOrNull()
    }

    @TargetApi(Build.VERSION_CODES.R)
    private fun queryExit(context: Context, birth: DeathClassifier.Birth): DeathClassifier.SystemExit? {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val match = am?.getHistoricalProcessExitReasons(context.packageName, birth.pid, QUERY_MAX_COUNT)
            .orEmpty()
            .filter { info -> matchesBirth(info, birth) }
            .maxByOrNull { it.timestamp }
        return match?.let { info ->
            DeathClassifier.SystemExit(
                row = ProcessExitRow(
                    timestampMs = info.timestamp,
                    pid = info.pid,
                    reasonCode = info.reason,
                    status = info.status,
                    importance = info.importance,
                    pssKb = info.pss,
                    rssKb = info.rss,
                    description = info.description,
                ),
                processName = info.processName,
                traceText = if (wantsTrace(info.reason)) {
                    runCatching { readTrace(info) }.getOrNull()
                } else {
                    null
                },
            )
        }
    }

    @TargetApi(Build.VERSION_CODES.R)
    private fun matchesBirth(info: ApplicationExitInfo, birth: DeathClassifier.Birth): Boolean =
        DeathClassifier.matchesExit(info.pid, info.processName, info.timestamp, birth)

    private fun wantsTrace(reasonCode: Int): Boolean =
        reasonCode == ExitForensics.REASON_CRASH_NATIVE ||
            reasonCode == ExitForensics.REASON_CRASH ||
            reasonCode == ExitForensics.REASON_ANR ||
            reasonCode == ExitForensics.REASON_SIGNALED

    @TargetApi(Build.VERSION_CODES.R)
    private fun readTrace(info: ApplicationExitInfo): String? =
        info.traceInputStream?.use { input -> readBoundedUtf8(input) }

    private fun readBoundedUtf8(input: InputStream): String {
        val buffer = ByteArray(MAX_TRACE_BYTES)
        var read = 0
        while (read < MAX_TRACE_BYTES) {
            val n = input.read(buffer, read, MAX_TRACE_BYTES - read)
            if (n <= 0) break
            read += n
        }
        return String(buffer, 0, read, Charsets.UTF_8)
    }
}

/**
 * Run Ledger 进程入口与运行期票据协调（Application 进程内唯一初始化点）。
 *
 * - 初始化只在 `EratwApplication.onCreate`（主进程）发生一次：新建本局目录、同步归因所有尚未
 *   落 `verdict.txt` 的上一局目录、备好玩家提示卡文件，最后往**本局目录**写第一发 `boot` 采样。
 *   Activity 第几次 `onCreate`、从设置页恢复还是直接恢复进 `SettingsActivity` 都与归因无关 ——
 *   同进程根本不会再进 `begin`（`Application.onCreate` 一进程只走一次）。
 * - 运行期只写三种事实：`foreground` 前台位（仅 [AppForegroundGate] 跨边界写，供 API<30 兜底）、
 *   `clean-exit` 票据（主动 `exit(0)` 前）、`crash.claim` 票据（崩溃报告已落盘后）。不写任何
 *   四态状态机字符串，也绝不往上一局目录写运行数据。
 */
internal object RunRuntime {

    private const val TAG = "EratwRunLedger"
    private const val UNATTACHED_DIR_NAME = "unattached"

    private val lock = Any()

    @Volatile
    private var currentRunDir: File? = null

    @Volatile
    private var currentBirth: DeathClassifier.Birth? = null

    @Volatile
    private var pendingExitNoticeFile: File? = null

    @Volatile
    private var lastWrittenForeground: Boolean? = null

    /** 本局目录（供 [RunWatch] 之外的读侧定位；正常路径 [begin] 已设好）。 */
    fun currentRunDirectory(context: Context): File =
        currentRunDir ?: File(RunLedger.rootDir(context.filesDir), UNATTACHED_DIR_NAME)

    /** 进程冷启入口（在 `Application.onCreate` 主线程、第一帧之前调用一次）。 */
    fun begin(context: Context) {
        val appContext = context.applicationContext ?: context
        val notice: File?
        synchronized(lock) {
            val birth = newBirth(appContext)
            val runDir = RunLedger.createRun(appContext.filesDir, birth)
            currentBirth = birth
            currentRunDir = runDir
            RunWatch.attachRunDirectory(runDir)
            notice = runCatching { PriorRunClassifier.classifyPending(appContext, birth.runId) }
                .onFailure { Log.w(TAG, "上一局归因流程异常（游戏照常启动）", it) }
                .getOrNull()
            pendingExitNoticeFile = notice
        }
        runCatching { ErrorReportUploader.uploadPendingAsync(appContext) }
        runCatching { RunWatch.forceSample(appContext, "boot") }
        if (notice != null) Log.i(TAG, "上一轮异常退出报告已备好待提示：${notice.name}")
    }

    /** 取走待递给玩家的上一局报告文件（一次性：取走后置空，Activity 重建不会重复弹卡）。 */
    fun consumeExitNoticeFile(): File? = synchronized(lock) {
        val file = pendingExitNoticeFile
        pendingExitNoticeFile = null
        file
    }

    /** 我方主动 `Runtime.exit(0)` 前写本局 `clean-exit` 票据；写失败只降级为交系统档案判。 */
    fun markCleanExit(reason: String) {
        val dir = currentRunDir
        if (dir == null) {
            Log.w(TAG, "本局 run 目录未就绪，clean-exit 票据跳过（交系统退出档案判）")
            return
        }
        runCatching {
            if (!RunTickets.writeCleanExit(dir, reason, System.currentTimeMillis())) {
                Log.w(TAG, "clean-exit 票据写入失败（交系统退出档案判）")
            }
        }.onFailure { Log.w(TAG, "clean-exit 票据异常", it) }
    }

    /** 崩溃兜底报告真落盘后写本局 `crash.claim` 票据（内容 = 报告文件名）。 */
    fun markCrashClaim(errorName: String, reportName: String) {
        val dir = currentRunDir
        if (dir == null) {
            Log.w(TAG, "本局 run 目录未就绪，crash.claim 票据跳过（下次交系统档案判）")
            return
        }
        runCatching {
            if (!RunTickets.writeCrashClaim(dir, reportName, errorName)) {
                Log.w(TAG, "crash.claim 票据写入失败（下次交系统退出档案判）")
            }
        }.onFailure { Log.w(TAG, "crash.claim 票据异常", it) }
    }

    /** 仅由 [AppForegroundGate] 跨前后台边界调用：记录本局最后前台位（供低版本兜底参考）。 */
    fun recordForeground(foreground: Boolean) {
        if (lastWrittenForeground == foreground) return
        val dir = currentRunDir
        if (dir == null) return
        runCatching {
            if (RunTickets.writeForeground(dir, foreground)) lastWrittenForeground = foreground
        }.onFailure { Log.w(TAG, "前台位记录失败（不影响游戏）", it) }
    }

    /** 设置页导出「上一轮」节：读最近一局自己的目录与已落盘判词，与当前进程目录完全分开。 */
    fun previousRunForDiagnostics(context: Context): PreviousRun? {
        val currentId = currentBirth?.runId.orEmpty()
        val latest = RunLedger.listPriorRuns(context.filesDir, currentId)
            .firstOrNull { it.birth.runId != currentId }
            ?: return null
        val stored = RunVerdictStore.read(latest.dir)
        return PreviousRun(
            verdictAbnormal = stored?.abnormal ?: false,
            verdictHeadline = stored?.headline.orEmpty(),
            verdictDetail = stored?.detail.orEmpty(),
            trail = RunLedger.readTrail(latest.dir),
            stage = RunLedger.readStage(latest.dir),
        )
    }

    private fun newBirth(context: Context): DeathClassifier.Birth {
        val pid = android.os.Process.myPid()
        val wall = System.currentTimeMillis()
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { Application.getProcessName() }.getOrNull()
        } else {
            null
        }.takeIf { !it.isNullOrBlank() } ?: context.packageName
        return DeathClassifier.Birth(
            runId = "$pid-$wall",
            pid = pid,
            processName = processName,
            startWallMs = wall,
            buildStamp = BuildConfig.eratwBuildStamp,
        )
    }
}

/** 冷启时逐个归因未落 `verdict.txt` 的历史局（旧→新），返回最新一份需要提示玩家的报告文件。 */
internal object PriorRunClassifier {

    private const val TAG = "EratwRunLedger"

    fun classifyPending(context: Context, currentRunId: String): File? {
        val priors = RunLedger.listPriorRuns(context.filesDir, currentRunId)
            .filter { !RunVerdictStore.hasVerdict(it.dir) }
            .sortedBy { it.birth.startWallMs }
        var notice: File? = null
        for (ref in priors) {
            val report = runCatching { classifyOne(context, ref) }
                .onFailure { Log.w(TAG, "归因上一局失败：${ref.dir.name}", it) }
                .getOrNull()
            if (report != null) notice = report
        }
        return notice
    }

    private fun classifyOne(context: Context, ref: RunLedger.RunRef): File? {
        val dir = ref.dir
        val cleanExit = File(dir, RunLedger.CLEAN_EXIT_FILE).isFile
        val crashName = RunTickets.readCrashReportName(dir)
            ?.takeIf { File(ErrorReportCollector.reportDir(context), it).isFile }
        // 票据已直接给出判词时不必再查系统档案（省 binder 与 tombstone 读取）；其余情况必查。
        val systemExit = if (cleanExit || crashName != null) null else SystemExitReader.findExit(context, ref.birth)
        val verdict = DeathClassifier.classify(
            DeathClassifier.Evidence(
                birth = ref.birth,
                cleanExit = cleanExit,
                crashReportName = crashName,
                systemExit = systemExit,
                lastForeground = RunTickets.readForeground(dir),
            ),
        )
        val reportFile = when (verdict.reportMode) {
            DeathClassifier.ReportMode.NONE -> null
            DeathClassifier.ReportMode.REUSE_CRASH_REPORT ->
                crashName?.let { name -> File(ErrorReportCollector.reportDir(context), name) }
            DeathClassifier.ReportMode.GENERATE_POST_MORTEM ->
                writePostMortemReport(context, ref, verdict, systemExit)
        }
        RunVerdictStore.write(dir, verdict, reportFile?.name, System.currentTimeMillis())
        runCatching {
            EventJournal.record(
                "run_verdict",
                mapOf("kind" to verdict.kind.name, "abnormal" to verdict.abnormal.toString()),
            )
        }
        Log.i(TAG, "上一局归因 ${ref.birth.runId}：${verdict.kind} abnormal=${verdict.abnormal}")
        return if (verdict.abnormal && reportFile != null && reportFile.isFile) reportFile else null
    }

    private fun writePostMortemReport(
        context: Context,
        ref: RunLedger.RunRef,
        verdict: DeathClassifier.Verdict,
        systemExit: DeathClassifier.SystemExit?,
    ): File? {
        runCatching { CrashForensics.dumpRuntimeSnapshotIfEnabled(context, null) }
        val details = PostMortemReport.lines(
            verdict,
            ref.birth,
            RunLedger.readTrail(ref.dir),
            RunLedger.readStage(ref.dir),
            systemExit,
        )
        val active = loadActivePackageSnapshot(context.filesDir)
        val kind = reportKind(PostMortemReport.REPORT_KIND, active, details.joinToString("\n"))
        return ErrorReportCollector.collect(context, null, kind, null, details, null)
    }
}
