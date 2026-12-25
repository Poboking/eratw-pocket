package com.eratw.port.android

import java.io.File
import java.io.FileOutputStream

/**
 * Run Ledger 纯文件层（无 Android import，JVM 单测用临时目录直接钉）。
 *
 * ## 布局
 *
 * `filesDir/eratw-runs/<pid>-<startWallMs>/`（`runId` 严格 `^\d+-\d+$`，杜绝路径拼接穿越）：
 * - `birth`：不可变出生证（`key=value` 行），建成后本进程与别局都不再改写；
 * - `trail.txt` / `stage.txt` / `mem.txt`：本局自己的轨迹/阶段/快照（由 [RunWatch] 写本局目录），
 *   下一局新建自己的目录 ⇒ **从根上不可能再把上一局现场整份覆盖掉**（旧 `prev_*` 三件套删除）；
 * - `foreground`：本局最后已知前台位（`1`/`0`），只由 [AppForegroundGate] 跨边界写，仅作 API<30
 *   且无系统退出档案时的末位兜底参考，**永不**参与覆盖票据或系统档案的判词；
 * - `clean-exit`：我方主动 `Runtime.exit(0)` 前的票据（存在即正常退出）；
 * - `crash.claim`：崩溃兜底报告落盘成功后的票据（记报告文件名，直接指向文件，不拼字符串协议）；
 * - `verdict.txt`：新进程冷启归因一次后落盘的判词（幂等：有它就不再对该局重复归因/重复落报）。
 *
 * 所有写盘失败返回 `false`、读失败返回 `null`，由调用方记日志降级，绝不把取证故障升级成游戏崩溃。
 */
internal object RunLedger {

    const val ROOT_DIR_NAME = "eratw-runs"
    const val BIRTH_FILE = "birth"
    const val FOREGROUND_FILE = "foreground"
    const val CLEAN_EXIT_FILE = "clean-exit"
    const val CRASH_CLAIM_FILE = "crash.claim"
    const val VERDICT_FILE = "verdict.txt"

    /** 保留最近几局目录（含当前局）：够覆盖「连崩几局 + 中间夹一次后台预启动短命进程」。 */
    const val KEEP_RUNS = 5

    private val RUN_ID_RE = Regex("^\\d+-\\d+$")

    data class RunRef(val dir: File, val birth: DeathClassifier.Birth)

    fun rootDir(filesDir: File): File = File(filesDir, ROOT_DIR_NAME)

    /** 建本局目录、写出生证与初始前台位（进程尚未有可见界面，初值 `0`），并裁剪更老的历史局。 */
    fun createRun(filesDir: File, birth: DeathClassifier.Birth): File {
        val dir = File(rootDir(filesDir), birth.runId)
        if (!RUN_ID_RE.matches(birth.runId)) return dir
        dir.mkdirs()
        RunTickets.writeTextAtomic(File(dir, BIRTH_FILE), renderBirth(birth))
        RunTickets.writeTextAtomic(File(dir, FOREGROUND_FILE), "0")
        pruneOlderRuns(filesDir, keepDirName = birth.runId, keep = KEEP_RUNS)
        return dir
    }

    fun readBirth(dir: File): DeathClassifier.Birth? =
        RunTickets.readKeyValues(File(dir, BIRTH_FILE))
            ?.takeIf { RUN_ID_RE.matches(dir.name) }
            ?.let { map ->
                val pid = map["pid"]?.toIntOrNull()
                val wall = map["wall"]?.toLongOrNull()
                if (pid != null && wall != null) {
                    DeathClassifier.Birth(
                        runId = dir.name,
                        pid = pid,
                        processName = map["process"].orEmpty(),
                        startWallMs = wall,
                        buildStamp = map["build"].orEmpty(),
                    )
                } else {
                    null
                }
            }

    /** 全部「别的局」（按起始墙钟新→旧排序）；非本格式目录名或无出生证的目录忽略。 */
    fun listPriorRuns(filesDir: File, currentRunId: String): List<RunRef> =
        rootDir(filesDir).listFiles()
            ?.asSequence()
            ?.filter { it.isDirectory && it.name != currentRunId && RUN_ID_RE.matches(it.name) }
            ?.mapNotNull { dir -> readBirth(dir)?.let { birth -> RunRef(dir, birth) } }
            ?.sortedByDescending { it.birth.startWallMs }
            ?.toList()
            .orEmpty()

    fun readTrail(runDir: File): List<String> =
        RunTickets.readText(File(runDir, RunTrail.TRAIL_FILE))
            ?.lineSequence()
            ?.map { it.trimEnd('\r') }
            ?.filter { it.isNotBlank() }
            ?.toList()
            ?.takeLast(RunTrail.MAX_LINES)
            .orEmpty()

    fun readStage(runDir: File): String? = RunTickets.readText(File(runDir, RunTrail.STAGE_FILE))

    private fun pruneOlderRuns(filesDir: File, keepDirName: String, keep: Int) {
        val older = rootDir(filesDir).listFiles()
            ?.filter { it.isDirectory && it.name != keepDirName && RUN_ID_RE.matches(it.name) }
            ?.sortedByDescending { it.name.substringAfter('-').toLongOrNull() ?: 0L }
            .orEmpty()
        older.drop((keep - 1).coerceAtLeast(0)).forEach { dir ->
            runCatching { dir.deleteRecursively() }
        }
    }

    private fun renderBirth(birth: DeathClassifier.Birth): String =
        "pid=${birth.pid}\nprocess=${flat(birth.processName)}\nwall=${birth.startWallMs}\n" +
            "build=${flat(birth.buildStamp)}\n"

    private fun flat(value: String): String =
        value.replace('\n', ' ').replace('\r', ' ').take(MAX_FIELD_CHARS)

    private const val MAX_FIELD_CHARS = 240
}

/**
 * Run Ledger 票据与原子小文件读写（与 [RunLedger] 拆开，控制单对象函数数）。
 */
internal object RunTickets {

    const val REPORT_FILE_PREFIX = "eratw-report-"

    private const val DEFAULT_MAX_BYTES = 64 * 1024
    private const val MAX_REPORT_NAME_CHARS = 200
    private const val MAX_REASON_CHARS = 120

    /** 同目录写 `.tmp` 再 rename 原子替换；rename 覆盖失败退化为删旧重命名。绝不抛。 */
    fun writeTextAtomic(file: File, text: String): Boolean = runCatching {
        val parent = file.parentFile ?: return@runCatching false
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) return@runCatching false
        val tmp = File(parent, file.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
            runCatching { out.fd.sync() }
        }
        if (tmp.renameTo(file)) return@runCatching true
        file.delete()
        if (tmp.renameTo(file)) return@runCatching true
        tmp.delete()
        false
    }.getOrDefault(false)

    /** 有界读文件头部（缺文件/IO 异常 → null）。 */
    fun readText(file: File, maxBytes: Int = DEFAULT_MAX_BYTES): String? = runCatching {
        if (!file.isFile) return@runCatching null
        val bytes = file.inputStream().use { input ->
            val buffer = ByteArray(maxBytes)
            var read = 0
            while (read < maxBytes) {
                val n = input.read(buffer, read, maxBytes - read)
                if (n <= 0) break
                read += n
            }
            buffer.copyOf(read)
        }
        String(bytes, Charsets.UTF_8)
    }.getOrNull()

    /** `key=value` 行 → 映射（值可含 `=`，按首个 `=` 切）；文件缺失/空 ⇒ null。 */
    fun readKeyValues(file: File): Map<String, String>? {
        val text = readText(file)?.takeIf { it.isNotBlank() } ?: return null
        val out = LinkedHashMap<String, String>()
        for (raw in text.lineSequence()) {
            val at = raw.indexOf('=')
            if (at > 0) out[raw.substring(0, at).trim()] = raw.substring(at + 1).trim()
        }
        return if (out.isEmpty()) null else out
    }

    fun writeCleanExit(runDir: File, reason: String, wallMs: Long): Boolean {
        val flatReason = reason.replace('\n', ' ').replace('\r', ' ').take(MAX_REASON_CHARS)
        return writeTextAtomic(File(runDir, RunLedger.CLEAN_EXIT_FILE), "$flatReason wall=$wallMs\n")
    }

    fun writeCrashClaim(runDir: File, reportName: String, errorName: String): Boolean =
        validReportName(reportName)?.let { name ->
            val flatError = errorName.replace('\n', ' ').replace('\r', ' ').take(MAX_REASON_CHARS)
            writeTextAtomic(File(runDir, RunLedger.CRASH_CLAIM_FILE), "report=$name\nerror=$flatError\n")
        } ?: false

    fun readCrashReportName(runDir: File): String? =
        readKeyValues(File(runDir, RunLedger.CRASH_CLAIM_FILE))?.get("report")?.let(::validReportName)

    fun writeForeground(runDir: File, foreground: Boolean): Boolean {
        val token = if (foreground) "1" else "0"
        val file = File(runDir, RunLedger.FOREGROUND_FILE)
        if (readText(file)?.trim() == token) return true
        return writeTextAtomic(file, "$token\n")
    }

    fun readForeground(runDir: File): Boolean? = when (readText(File(runDir, RunLedger.FOREGROUND_FILE))?.trim()) {
        "1" -> true
        "0" -> false
        else -> null
    }

    /** 报告文件名安全闸：固定前缀、`.txt` 结尾、无路径分隔符与 `..`、长度有界。 */
    fun validReportName(name: String?): String? {
        val candidate = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val ok = candidate.length <= MAX_REPORT_NAME_CHARS &&
            candidate.startsWith(REPORT_FILE_PREFIX) &&
            candidate.endsWith(".txt") &&
            !candidate.contains('/') &&
            !candidate.contains('\\') &&
            !candidate.contains("..")
        return if (ok) candidate else null
    }
}

/** `verdict.txt` 的落盘与读回（纯值，供设置页「上一轮」节原样展示，不再按状态字符串猜）。 */
internal object RunVerdictStore {

    data class Stored(
        val abnormal: Boolean,
        val headline: String,
        val detail: String,
        val reportName: String?,
    )

    fun write(runDir: File, verdict: DeathClassifier.Verdict, reportName: String?, wallMs: Long): Boolean {
        val flatHead = verdict.headline.replace('\n', ' ').replace('\r', ' ')
        val flatDetail = verdict.detail.replace('\n', ' ').replace('\r', ' ')
        val text = "kind=${verdict.kind.name}\nabnormal=${verdict.abnormal}\n" +
            "headline=$flatHead\ndetail=$flatDetail\nreport=${reportName ?: "-"}\nwall=$wallMs\n"
        return RunTickets.writeTextAtomic(File(runDir, RunLedger.VERDICT_FILE), text)
    }

    fun hasVerdict(runDir: File): Boolean = File(runDir, RunLedger.VERDICT_FILE).isFile

    fun read(runDir: File): Stored? =
        RunTickets.readKeyValues(File(runDir, RunLedger.VERDICT_FILE))?.let { map ->
            val abnormal = when (map["abnormal"]) {
                "true" -> true
                "false" -> false
                else -> null
            }
            val headline = map["headline"]?.takeIf { it.isNotBlank() }
            if (abnormal != null && headline != null) {
                Stored(
                    abnormal = abnormal,
                    headline = headline,
                    detail = map["detail"].orEmpty(),
                    reportName = map["report"]?.takeIf { it != "-" }?.let(RunTickets::validReportName),
                )
            } else {
                null
            }
        }
}
