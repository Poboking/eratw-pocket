package com.eratw.port.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DeathClassifier] 全决策矩阵与 [PostMortemReport] 排版契约单测（纯 JVM）。
 *
 * 每一条都直接对应一类历史误报或漏报根因；改动分支判据而不改测试会红，撤掉关键判据
 * 本矩阵也会红（反证面在交付说明中列出）。
 */
class DeathClassifierTest {

    private val birth = DeathClassifier.Birth(
        runId = "$PID_MAIN-$START_WALL",
        pid = PID_MAIN,
        processName = MAIN_PROCESS,
        startWallMs = START_WALL,
        buildStamp = "test-stamp",
    )

    private fun row(
        reason: Int,
        importance: Int = IMPORTANCE_FG,
        status: Int = 0,
        desc: String? = null,
    ): ProcessExitRow = ProcessExitRow(
        timestampMs = START_WALL + AFTER_BIRTH_MS,
        pid = PID_MAIN,
        reasonCode = reason,
        status = status,
        importance = importance,
        pssKb = PSS_KB,
        rssKb = RSS_KB,
        description = desc,
    )

    private fun sys(row: ProcessExitRow, trace: String? = null): DeathClassifier.SystemExit =
        DeathClassifier.SystemExit(row = row, processName = MAIN_PROCESS, traceText = trace)

    private fun classify(
        clean: Boolean = false,
        crashReport: String? = null,
        exit: DeathClassifier.SystemExit? = null,
        lastFg: Boolean? = true,
    ): DeathClassifier.Verdict = DeathClassifier.classify(
        DeathClassifier.Evidence(
            birth = birth,
            cleanExit = clean,
            crashReportName = crashReport,
            systemExit = exit,
            lastForeground = lastFg,
        ),
    )

    @Test
    fun `clean-exit 票据优先级最高且不受崩溃档案或前台位干扰`() {
        val v = classify(
            clean = true,
            crashReport = REPORT_NAME,
            exit = sys(row(ExitForensics.REASON_CRASH_NATIVE, status = SIGSEGV)),
            lastFg = true,
        )
        assertEquals(DeathClassifier.Kind.CLEAN_EXIT, v.kind)
        assertFalse(v.abnormal)
        assertEquals(DeathClassifier.ReportMode.NONE, v.reportMode)
    }

    @Test
    fun `crash claim 有报告文件时复用原报告不重复生成`() {
        val v = classify(
            crashReport = REPORT_NAME,
            exit = sys(row(ExitForensics.REASON_CRASH, status = 0)),
        )
        assertEquals(DeathClassifier.Kind.CRASH_REPORTED, v.kind)
        assertTrue(v.abnormal)
        assertEquals(DeathClassifier.ReportMode.REUSE_CRASH_REPORT, v.reportMode)
        assertEquals(REPORT_NAME, v.existingReportName)
    }

    @Test
    fun `crash claim 报告文件丢失时不静默吞掉而是看系统档案补报`() {
        val v = classify(
            crashReport = null, // 调用方已验证盘上文件不存在，传 null
            exit = sys(row(ExitForensics.REASON_CRASH_NATIVE, status = SIGSEGV)),
        )
        assertEquals(DeathClassifier.Kind.NATIVE_CRASH, v.kind)
        assertEquals(DeathClassifier.ReportMode.GENERATE_POST_MORTEM, v.reportMode)
    }

    @Test
    fun `CRASH 与 CRASH_NATIVE 与 ANR 均报且附 trace`() {
        assertEquals(
            DeathClassifier.Kind.NATIVE_CRASH,
            classify(exit = sys(row(ExitForensics.REASON_CRASH_NATIVE, status = SIGSEGV))).kind,
        )
        assertEquals(
            DeathClassifier.Kind.JAVA_CRASH_UNCLAIMED,
            classify(exit = sys(row(ExitForensics.REASON_CRASH))).kind,
        )
        val anr = classify(exit = sys(row(ExitForensics.REASON_ANR), trace = "main thread stack"))
        assertEquals(DeathClassifier.Kind.ANR, anr.kind)
        assertTrue(anr.abnormal)
        assertEquals(DeathClassifier.ReportMode.GENERATE_POST_MORTEM, anr.reportMode)
    }

    @Test
    fun `致命信号崩溃即使在后台 importance 也报异常`() {
        for (sig in listOf(SIGILL, SIGABRT, SIGBUS, SIGFPE, SIGSEGV)) {
            val v = classify(
            exit = sys(row(ExitForensics.REASON_SIGNALED, importance = IMPORTANCE_BG, status = sig)),
        )
            assertEquals(DeathClassifier.Kind.NATIVE_CRASH, v.kind)
            assertTrue(v.abnormal)
        }
    }

    @Test
    fun `良性系统判词与 OEM 管控词不报异常退出`() {
        val benignReasons = listOf(
            ExitForensics.REASON_USER_REQUESTED,
            ExitForensics.REASON_USER_STOPPED,
            ExitForensics.REASON_PACKAGE_STATE_CHANGE,
            ExitForensics.REASON_PACKAGE_UPDATED,
            ExitForensics.REASON_PERMISSION_CHANGE,
        )
        for (code in benignReasons) {
            assertFalse(classify(exit = sys(row(code, importance = IMPORTANCE_BG))).abnormal)
        }
        val oemOther = classify(
            exit = sys(
                row(ExitForensics.REASON_OTHER, importance = IMPORTANCE_FG, desc = OEM_O_STOP),
            ),
        )
        assertEquals(DeathClassifier.Kind.BENIGN_EXIT, oemOther.kind)
        val speg = classify(
            exit = sys(row(ExitForensics.REASON_EXIT_SELF, desc = "stop com.eratw.port.android due to SPEG")),
        )
        assertFalse(speg.abnormal)
    }

    @Test
    fun `MemoryLimiter 判词后台也不豁免`() {
        val v = classify(
            exit = sys(
                row(ExitForensics.REASON_OTHER, importance = IMPORTANCE_BG, desc = "MemoryLimiter:AnonSwap"),
            ),
        )
        assertEquals(DeathClassifier.Kind.MEMORY_LIMITER_KILL, v.kind)
        assertTrue(v.abnormal)
    }

    @Test
    fun `LOW_MEMORY 与 SIGKILL 与 FREEZER 按 importance 区分前后台 200 边界`() {
        for (reason in listOf(ExitForensics.REASON_LOW_MEMORY, ExitForensics.REASON_FREEZER)) {
            assertTrue(classify(exit = sys(row(reason, importance = IMPORTANCE_FG))).abnormal)
            assertTrue(classify(exit = sys(row(reason, importance = IMPORTANCE_VISIBLE))).abnormal)
            val bg = classify(exit = sys(row(reason, importance = IMPORTANCE_BG)))
            assertEquals(DeathClassifier.Kind.BACKGROUND_RECLAIMED, bg.kind)
            assertFalse(bg.abnormal)
        }
        assertTrue(
            classify(
                exit = sys(row(ExitForensics.REASON_SIGNALED, importance = IMPORTANCE_FG, status = SIGKILL)),
            ).abnormal,
        )
        assertFalse(
            classify(
                exit = sys(row(ExitForensics.REASON_SIGNALED, importance = IMPORTANCE_BG, status = SIGKILL)),
            ).abnormal,
        )
    }

    @Test
    fun `设置页被杀时若系统记 importance 前台则不再被 background 字符串掩盖`() {
        // 停在设置页：旧 state.txt 写 background；本架构 state 文件不存在，importance 前台 ⇒ 照报。
        val v = classify(exit = sys(row(ExitForensics.REASON_LOW_MEMORY, importance = IMPORTANCE_FG)), lastFg = false)
        assertEquals(DeathClassifier.Kind.KILLED_FOREGROUND, v.kind)
        assertTrue(v.abnormal)
    }

    @Test
    fun `EXIT_SELF 无票据按退出码与前后台判`() {
        val bgZero = classify(
            exit = sys(row(ExitForensics.REASON_EXIT_SELF, importance = IMPORTANCE_BG)),
        )
        assertEquals(DeathClassifier.Kind.BACKGROUND_SELF_EXIT, bgZero.kind)
        assertFalse(bgZero.abnormal)
        assertTrue(
            classify(
                exit = sys(row(ExitForensics.REASON_EXIT_SELF, importance = IMPORTANCE_FG)),
            ).abnormal,
        )
        val exit2 = classify(
            exit = sys(row(ExitForensics.REASON_EXIT_SELF, importance = IMPORTANCE_BG, status = EXIT_CODE_TWO)),
        )
        assertEquals(DeathClassifier.Kind.UNCLAIMED_EXIT, exit2.kind)
        assertTrue(exit2.abnormal)
    }

    @Test
    fun `未知原因与空备注 OTHER 与未识别信号宁报勿漏`() {
        assertTrue(classify(exit = sys(row(ExitForensics.REASON_UNKNOWN))).abnormal)
        assertTrue(classify(exit = sys(row(ExitForensics.REASON_OTHER, desc = null))).abnormal)
        assertTrue(
            classify(
                exit = sys(row(ExitForensics.REASON_SIGNALED, importance = IMPORTANCE_BG, status = SIGUSR1)),
            ).abnormal,
        )
    }

    @Test
    fun `无系统档案兜底只看前台位且永不压掉票据`() {
        assertEquals(
            DeathClassifier.Kind.FALLBACK_BACKGROUND_EXIT,
            classify(exit = null, lastFg = false).kind,
        )
        assertFalse(classify(exit = null, lastFg = false).abnormal)
        assertTrue(classify(exit = null, lastFg = true).abnormal)
        assertTrue(classify(exit = null, lastFg = null).abnormal)
        assertEquals(DeathClassifier.Kind.CLEAN_EXIT, classify(clean = true, exit = null, lastFg = true).kind)
        // 有良性系统档案时，即使前台位文件误写 true 也听系统档案的。
        assertFalse(
            classify(exit = sys(row(ExitForensics.REASON_USER_REQUESTED)), lastFg = true).abnormal,
        )
    }

    @Test
    fun `matchesExit 只认本局 pid 排除 crash 进程与早于出生的记录`() {
        assertTrue(
            DeathClassifier.matchesExit(PID_MAIN, MAIN_PROCESS, START_WALL + AFTER_BIRTH_MS, birth),
        )
        assertTrue(DeathClassifier.matchesExit(PID_MAIN, null, START_WALL, birth))
        // 不同 pid（:crash 进程退出记录）不匹配
        assertFalse(
            DeathClassifier.matchesExit(
                PID_OTHER,
                "$MAIN_PROCESS:crash",
                START_WALL + AFTER_BIRTH_MS,
                birth,
            ),
        )
        // 同主进程名但 pid 不是本局（别的进程或 pid 复用）不匹配
        assertFalse(
            DeathClassifier.matchesExit(PID_OTHER, MAIN_PROCESS, START_WALL + AFTER_BIRTH_MS, birth),
        )
        // pid 复用但 processName 是 :crash 后缀不匹配
        assertFalse(
            DeathClassifier.matchesExit(
                PID_MAIN,
                "$MAIN_PROCESS:crash",
                START_WALL + AFTER_BIRTH_MS,
                birth,
            ),
        )
        // 早于本局出生的上一进程同 pid 残留记录不匹配
        assertFalse(
            DeathClassifier.matchesExit(
                PID_MAIN,
                MAIN_PROCESS,
                START_WALL - TOO_OLD_SKEW_MS,
                birth,
            ),
        )
    }

    @Test
    fun `补报正文保留 t 轨迹行且 trace 有界单行不超 core 上限`() {
        val longLine = "x".repeat(1000)
        val bigTrace = (1..500).joinToString("\n") { if (it == 1) longLine else "#$it pc 000$it" }
        val manyTrail = (1..100).map { "t=${it * 10}ms used=10MiB max=512MiB native=5MiB turn" }
        val v = classify(exit = sys(row(ExitForensics.REASON_CRASH_NATIVE, status = SIGSEGV), trace = bigTrace))
        val exit = sys(row(ExitForensics.REASON_CRASH_NATIVE, status = SIGSEGV), bigTrace)
        val lines = PostMortemReport.lines(v, birth, manyTrail, "stage=ready t=900ms", exit)
        val tLines = lines.filter { Regex("^t=\\d+ms").containsMatchIn(it) }
        assertTrue(tLines.isNotEmpty())
        assertEquals(32, tLines.size)
        assertTrue(lines.all { it.length < 400 })
        val traceExcerpt = PostMortemReport.traceExcerpt(bigTrace)
        assertEquals(24, traceExcerpt.size)
        assertEquals(320, traceExcerpt.first().length)
        assertNull(PostMortemReport.traceExcerpt("  \n ").firstOrNull())
    }

    companion object {
        private const val PID_MAIN = 4242
        private const val PID_OTHER = 9999
        private const val START_WALL = 1_700_000_000_000L
        private const val AFTER_BIRTH_MS = 10_000L
        private const val TOO_OLD_SKEW_MS = 20_000L
        private const val IMPORTANCE_FG = 100
        private const val IMPORTANCE_VISIBLE = 200
        private const val IMPORTANCE_BG = 400
        private const val SIGILL = 4
        private const val SIGABRT = 6
        private const val SIGBUS = 7
        private const val SIGFPE = 8
        private const val SIGKILL = 9
        private const val SIGUSR1 = 10
        private const val SIGSEGV = 11
        private const val PSS_KB = 100_000L
        private const val RSS_KB = 150_000L
        private const val MAIN_PROCESS = "com.eratw.port.android"
        private const val REPORT_NAME = "eratw-report-20261223-160528.txt"
        private const val OEM_O_STOP = "[UNKNOWN] stop com.eratw.port.android due to o-stop(40)"
        private const val EXIT_CODE_TWO = 2
    }
}
