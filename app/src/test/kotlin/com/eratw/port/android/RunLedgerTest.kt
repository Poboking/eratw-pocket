package com.eratw.port.android

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [RunLedger] / [RunTickets] / [RunVerdictStore] 纯 JVM 文件流单测。
 *
 * 钉死 Run Ledger 相对旧 `state.txt` + `*.prev.txt` 协议的核心不变量：
 * - 每局只写自己的目录，后一局写 trail/stage/boot **绝不覆盖前一局**现场；
 * - 票据按局隔离，文件名安全闸拒绝路径穿越；
 * - `verdict.txt` 落盘后幂等（下次筛选未处理局时跳过），裁剪只删超窗的旧局目录、不碰外来目录。
 */
class RunLedgerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun birth(pid: Int, wall: Long): DeathClassifier.Birth = DeathClassifier.Birth(
        runId = "$pid-$wall",
        pid = pid,
        processName = "com.eratw.port.android",
        startWallMs = wall,
        buildStamp = "build-$pid",
    )

    private fun trailLines(tag: String, count: Int = 3): List<String> =
        (1..count).map { "t=${it * 100}ms used=${10 + it}MiB max=512MiB native=5MiB $tag-$it" }

    @Test
    fun `每局写各自目录 后一局写盘不覆盖前一局轨迹阶段与出生证`() {
        val filesDir = tmp.root
        val b1 = birth(PID_1, WALL_1)
        val b2 = birth(PID_2, WALL_2)
        val dir1 = RunLedger.createRun(filesDir, b1)
        val trail1 = trailLines("turnA")
        assertTrue(RunTrail.writeTrailFile(File(dir1, RunTrail.TRAIL_FILE), trail1))
        assertTrue(RunTrail.writeTextFile(File(dir1, RunTrail.STAGE_FILE), "stage=program t=50ms"))

        val dir2 = RunLedger.createRun(filesDir, b2)
        assertTrue(dir1 != dir2)
        assertTrue(RunTrail.writeTrailFile(File(dir2, RunTrail.TRAIL_FILE), trailLines("bootB")))
        assertTrue(RunTrail.writeTextFile(File(dir2, RunTrail.STAGE_FILE), "stage=ready t=10ms"))

        // 上一局的 trail / stage / birth 原样还在，没有 prev_* 拷贝这一多余动作。
        assertEquals(trail1, RunLedger.readTrail(dir1))
        assertEquals("stage=program t=50ms", RunLedger.readStage(dir1))
        assertEquals(b1, RunLedger.readBirth(dir1))
        assertEquals(b2, RunLedger.readBirth(dir2))
        assertFalse(File(dir1, "trail.prev.txt").exists())
        assertFalse(File(dir2, "state.txt").exists())
    }

    @Test
    fun `listPriorRuns 排除本局与非规范目录并按新到旧排序`() {
        val filesDir = tmp.root
        val dir1 = RunLedger.createRun(filesDir, birth(PID_1, WALL_1))
        val b2 = birth(PID_2, WALL_2)
        val dir2 = RunLedger.createRun(filesDir, b2)
        val dir3 = RunLedger.createRun(filesDir, birth(PID_3, WALL_3))
        // 外来目录与无出生证目录一律不当作一局
        File(RunLedger.rootDir(filesDir), "unattached").mkdirs()
        File(RunLedger.rootDir(filesDir), "12345-67890").mkdirs() // 没有 birth 文件

        val priors = RunLedger.listPriorRuns(filesDir, b2.runId)
        assertEquals(listOf(dir3, dir1), priors.map { it.dir })
        assertTrue(dir2.name !in priors.map { it.dir.name })
        assertEquals(listOf(dir3, dir2), RunLedger.listPriorRuns(filesDir, dir1.name).map { it.dir })
    }

    @Test
    fun `裁剪只保留最近 KEEP_RUNS 局且不碰外来目录`() {
        val filesDir = tmp.root
        val root = RunLedger.rootDir(filesDir)
        val sentinel = File(root, "keep-me-not-a-run").apply { mkdirs() }
        var lastDir = File(root, "placeholder")
        for (i in 1..8) {
            lastDir = RunLedger.createRun(filesDir, birth(1000 + i, WALL_1 + i * 10_000L))
        }
        val remaining = root.listFiles().orEmpty().filter { it.isDirectory && Regex("^\\d+-\\d+$").matches(it.name) }
        assertEquals(RunLedger.KEEP_RUNS, remaining.size)
        assertTrue(lastDir.isDirectory)
        assertTrue(sentinel.isDirectory)
        // 最老两局已被裁掉
        assertFalse(File(root, "1001-${WALL_1 + 10_000L}").exists())
    }

    @Test
    fun `票据按局隔离 clean-exit 与 crash claim 往返正确`() {
        val filesDir = tmp.root
        val dirA = RunLedger.createRun(filesDir, birth(PID_1, WALL_1))
        val dirB = RunLedger.createRun(filesDir, birth(PID_2, WALL_2))

        assertFalse(File(dirA, RunLedger.CLEAN_EXIT_FILE).isFile)
        assertTrue(RunTickets.writeCleanExit(dirA, "exitButton", WALL_1 + 5000L))
        assertTrue(File(dirA, RunLedger.CLEAN_EXIT_FILE).isFile)
        assertFalse(File(dirB, RunLedger.CLEAN_EXIT_FILE).isFile)

        val reportName = "eratw-report-20261223-120000.txt"
        assertTrue(RunTickets.writeCrashClaim(dirB, reportName, "java.lang.OutOfMemoryError"))
        assertEquals(reportName, RunTickets.readCrashReportName(dirB))
        assertNull(RunTickets.readCrashReportName(dirA))
    }

    @Test
    fun `报告文件名安全闸拒绝路径穿越与非法名`() {
        assertEquals("eratw-report-a.txt", RunTickets.validReportName("eratw-report-a.txt"))
        assertNull(RunTickets.validReportName("../eratw-report-a.txt"))
        assertNull(RunTickets.validReportName("eratw-report-../x.txt"))
        assertNull(RunTickets.validReportName("eratw-report-a/b.txt"))
        assertNull(RunTickets.validReportName("eratw-report-a\\b.txt"))
        assertNull(RunTickets.validReportName("evil.txt"))
        assertNull(RunTickets.validReportName("eratw-report-a.bin"))
        assertNull(RunTickets.validReportName("eratw-report-" + "x".repeat(250) + ".txt"))

        val dir = RunLedger.createRun(tmp.root, birth(PID_1, WALL_1))
        assertFalse(RunTickets.writeCrashClaim(dir, "../evil.txt", "err"))
        assertNull(RunTickets.readCrashReportName(dir))
    }

    @Test
    fun `verdict 落盘往返与幂等标记及损坏降级`() {
        val dir = RunLedger.createRun(tmp.root, birth(PID_1, WALL_1))
        assertFalse(RunVerdictStore.hasVerdict(dir))
        val verdict = DeathClassifier.classify(
            DeathClassifier.Evidence(
                birth = RunLedger.readBirth(dir)!!,
                cleanExit = false,
                crashReportName = null,
                systemExit = DeathClassifier.SystemExit(
                    row = ProcessExitRow(WALL_1 + 9000L, PID_1, ExitForensics.REASON_ANR, 0, 100, 1000L, 2000L, null),
                    processName = "com.eratw.port.android",
                    traceText = null,
                ),
                lastForeground = false,
            ),
        )
        val reportName = "eratw-report-20261223-130000.txt"
        assertTrue(RunVerdictStore.write(dir, verdict, reportName, WALL_1 + 20_000L))
        assertTrue(RunVerdictStore.hasVerdict(dir))
        val back = RunVerdictStore.read(dir)!!
        assertTrue(back.abnormal)
        assertEquals(verdict.headline, back.headline)
        assertEquals(verdict.detail, back.detail)
        assertEquals(reportName, back.reportName)

        // 模拟调用方筛选未处理局：已有 verdict 的被排除
        assertTrue(RunLedger.listPriorRuns(tmp.root, "other-run").none { !RunVerdictStore.hasVerdict(it.dir) })

        File(dir, RunLedger.VERDICT_FILE).writeText("abnormal=maybe\nheadline=x\n")
        assertNull(RunVerdictStore.read(dir))
    }

    @Test
    fun `前台位读写与幂等去重`() {
        val dir = RunLedger.createRun(tmp.root, birth(PID_1, WALL_1))
        assertEquals(false, RunTickets.readForeground(dir))
        assertTrue(RunTickets.writeForeground(dir, true))
        assertEquals(true, RunTickets.readForeground(dir))
        assertTrue(RunTickets.writeForeground(dir, true))
        assertEquals(true, RunTickets.readForeground(dir))
        assertTrue(RunTickets.writeForeground(dir, false))
        assertEquals(false, RunTickets.readForeground(dir))
        assertNull(RunTickets.readForeground(File(tmp.root, "does-not-exist")))
    }

    @Test
    fun `readTrail 有界只取最后 MAX_LINES 行`() {
        val dir = RunLedger.createRun(tmp.root, birth(PID_1, WALL_1))
        val lines = (1..100).map { "t=${it}ms used=1MiB max=1MiB native=0MiB turn" }
        assertTrue(RunTrail.writeTrailFile(File(dir, RunTrail.TRAIL_FILE), lines))
        val read = RunLedger.readTrail(dir)
        assertEquals(RunTrail.MAX_LINES, read.size)
        assertTrue(read.last().startsWith("t=100ms"))
    }

    companion object {
        private const val PID_1 = 1001
        private const val PID_2 = 1002
        private const val PID_3 = 1003
        private const val WALL_1 = 1_700_000_000_000L
        private const val WALL_2 = 1_700_000_100_000L
        private const val WALL_3 = 1_700_000_200_000L
    }
}
